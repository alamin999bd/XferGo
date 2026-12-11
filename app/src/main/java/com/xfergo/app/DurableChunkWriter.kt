package com.xfergo.app

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * Persists receiver chunks in strict order: bytes -> fsync -> atomic manifest checkpoint.
 * Network framing and peer authorization remain the responsibility of LocalTransferEngine.
 */
internal class DurableChunkWriter(
    private val partialFile: File,
    private val manifestStore: ResumeManifestStore,
    initialManifest: ResumeManifest
) {
    @Volatile private var currentManifest: ResumeManifest = initialManifest
    init {
        require(partialFile.name == currentManifest.partialFileName) { "Partial file does not match manifest" }
        require(currentManifest.committedOffset in 0L..currentManifest.fileSize)
        require(!currentManifest.completed) { "Completed file cannot accept additional chunks" }
    }

    fun recoverAndVerify(): ByteArray {
        require(partialFile.isFile) { "Resume partial file is missing" }
        RandomAccessFile(partialFile, "rw").use { file ->
            require(file.length() >= currentManifest.committedOffset) {
                "Partial file is shorter than the last committed checkpoint"
            }
            file.setLength(currentManifest.committedOffset)
            file.fd.sync()
        }
        return hashPrefix(partialFile, currentManifest.committedOffset)
    }

    @Synchronized
    fun append(expectedOffset: Long, bytes: ByteArray, length: Int = bytes.size): ResumeManifest {
        require(length in 1..bytes.size) { "Invalid chunk length" }
        require(length <= CHUNK_SIZE) { "Chunk exceeds 1 MiB limit" }
        val current = manifestStore.load(currentManifest.transferId)
            ?: error("Resume manifest is missing or invalid")
        require(current == currentManifest) {
            "Resume manifest changed; reload the committed checkpoint before writing"
        }
        require(expectedOffset == current.committedOffset) { "Chunk offset does not match committed checkpoint" }
        val nextOffset = Math.addExact(expectedOffset, length.toLong())
        require(nextOffset <= current.fileSize) { "Chunk exceeds declared file size" }
        require(partialFile.isFile) { "Resume partial file is missing" }

        RandomAccessFile(partialFile, "rw").use { file ->
            require(file.length() == expectedOffset) {
                "Partial file length does not match committed checkpoint"
            }
            file.seek(expectedOffset)
            file.write(bytes, 0, length)
            file.fd.sync()
        }

        val updated = current.copy(
            committedOffset = nextOffset,
            updatedAtMillis = System.currentTimeMillis()
        )
        manifestStore.save(updated)
        currentManifest = updated
        return updated
    }

    private fun hashPrefix(file: File, length: Long): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            var remaining = length
            while (remaining > 0L) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                require(read > 0) { "Could not read committed partial data" }
                digest.update(buffer, 0, read)
                remaining -= read
            }
        }
        return digest.digest()
    }

    companion object {
        const val CHUNK_SIZE = 1024 * 1024
    }
}
