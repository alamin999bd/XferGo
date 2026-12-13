package com.xfergo.app

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Durable receiver-side storage for WebRTC resume checkpoints.
 *
 * A checkpoint offset is published only after the corresponding partial file has
 * been fsynced. Restore is bound to both the local installation and the verified
 * stable remote peer identity. This store does not grant receiver approval.
 */
internal class RemoteDurableCheckpointStore(
    private val root: File,
    private val maxTransfers: Int = 20,
    private val retentionMillis: Long = 7L * 24L * 60L * 60L * 1000L,
    private val maxRetainedBytes: Long = 10L * 1024L * 1024L * 1024L
) {
    data class Snapshot(
        val transferId: String,
        val localDeviceFingerprint: String,
        val remotePeerFingerprint: String,
        val manifestSha256: String,
        val offsets: List<Long>,
        val partialFiles: List<File>,
        val updatedAtMillis: Long
    )

    init {
        require(maxTransfers in 1..100)
        require(retentionMillis > 0L)
        require(maxRetainedBytes > 0L)
        if (!root.exists() && !root.mkdirs()) error("Could not create remote checkpoint directory")
        require(root.isDirectory)
    }

    @Synchronized
    fun create(
        manifest: RemoteTransferManifest.Manifest,
        localDeviceFingerprint: String,
        remotePeerFingerprint: String
    ): Snapshot {
        validateManifest(manifest)
        validateFingerprint(localDeviceFingerprint)
        validateFingerprint(remotePeerFingerprint)
        cleanupExpired()
        val directory = transferDirectory(manifest.transferId)
        require(!directory.exists()) { "A checkpoint already exists for this transfer" }
        if (recordDirectories().size >= maxTransfers) error("Too many saved remote transfers")
        require(directory.mkdirs()) { "Could not create remote checkpoint folder" }
        try {
            val files = manifest.files.indices.map { index ->
                File(directory, partialName(index)).also {
                    require(it.createNewFile()) { "Could not create remote partial file" }
                }
            }
            val snapshot = Snapshot(
                manifest.transferId,
                localDeviceFingerprint,
                remotePeerFingerprint,
                manifestDigest(manifest),
                List(manifest.files.size) { 0L },
                files,
                System.currentTimeMillis()
            )
            persist(snapshot)
            return snapshot
        } catch (error: Exception) {
            directory.deleteRecursively()
            throw error
        }
    }

    /** Write one sequential chunk; the returned offset is durable on disk. */
    @Synchronized
    fun append(
        manifest: RemoteTransferManifest.Manifest,
        localDeviceFingerprint: String,
        remotePeerFingerprint: String,
        fileIndex: Int,
        offset: Long,
        payload: ByteArray
    ): Snapshot {
        require(payload.isNotEmpty() && payload.size <= RemoteDataFrame.MAX_CHUNK_BYTES)
        require(fileIndex in manifest.files.indices)
        val current = load(manifest, localDeviceFingerprint, remotePeerFingerprint)
            ?: error("No valid saved checkpoint exists")
        require(offset == current.offsets[fileIndex]) { "Remote chunk offset is not the committed offset" }
        require(payload.size.toLong() <= manifest.files[fileIndex].size - offset) {
            "Remote chunk exceeds declared file size"
        }
        require((0 until fileIndex).all { current.offsets[it] == manifest.files[it].size } &&
            (fileIndex + 1 until manifest.files.size).all { current.offsets[it] == 0L }) {
            "Remote files must be committed sequentially"
        }

        val partial = current.partialFiles[fileIndex]
        require(retainedBytes() <= maxRetainedBytes - payload.size.toLong()) {
            "Remote checkpoint storage limit reached"
        }
        RandomAccessFile(partial, "rw").use { handle ->
            require(handle.length() == offset) { "Remote partial file length does not match its checkpoint" }
            handle.seek(offset)
            handle.write(payload)
            handle.fd.sync()
        }
        val nextOffsets = current.offsets.toMutableList()
        nextOffsets[fileIndex] = offset + payload.size
        val updated = current.copy(offsets = nextOffsets, updatedAtMillis = System.currentTimeMillis())
        persist(updated)
        return updated
    }

    /** Load only if identity matches; uncommitted tails are truncated before reuse. */
    @Synchronized
    fun load(
        manifest: RemoteTransferManifest.Manifest,
        localDeviceFingerprint: String,
        remotePeerFingerprint: String
    ): Snapshot? {
        validateManifest(manifest)
        validateFingerprint(localDeviceFingerprint)
        validateFingerprint(remotePeerFingerprint)
        val directory = transferDirectory(manifest.transferId)
        val record = File(directory, RECORD_NAME)
        if (!record.isFile) return null
        val value = try {
            DataInputStream(FileInputStream(record)).use { input ->
                require(input.readInt() == MAGIC && input.readInt() == VERSION)
                val id = input.readUTF()
                val localFingerprint = input.readUTF()
                val peerFingerprint = input.readUTF()
                val digest = input.readUTF()
                val updated = input.readLong()
                val count = input.readInt()
                require(count in 1..RemoteTransferManifest.MAX_FILES)
                val offsets = List(count) { input.readLong() }
                require(input.read() == -1)
                Snapshot(id, localFingerprint, peerFingerprint, digest, offsets,
                    offsets.indices.map { File(directory, partialName(it)) }, updated)
            }
        } catch (_: Exception) {
            directory.deleteRecursively()
            return null
        }

        // A mismatched caller must not be able to destroy another receiver's saved data.
        if (value.transferId != manifest.transferId ||
            value.localDeviceFingerprint != localDeviceFingerprint ||
            value.remotePeerFingerprint != remotePeerFingerprint ||
            value.manifestSha256 != manifestDigest(manifest) ||
            value.offsets.size != manifest.files.size
        ) return null

        return try {
            require(value.updatedAtMillis > 0L)
            require(value.offsets.indices.all { i -> value.offsets[i] in 0L..manifest.files[i].size })
            val canonicalDirectory = directory.canonicalFile
            value.partialFiles.forEachIndexed { index, partial ->
                require(partial.canonicalFile.parentFile == canonicalDirectory)
                require(partial.isFile)
                require(partial.length() >= value.offsets[index])
                RandomAccessFile(partial, "rw").use { it.setLength(value.offsets[index]); it.fd.sync() }
            }
            value
        } catch (_: Exception) {
            directory.deleteRecursively()
            null
        }
    }

    @Synchronized
    fun delete(transferId: String): Boolean {
        if (!isCanonicalUuid(transferId)) return false
        val directory = transferDirectory(transferId)
        return !directory.exists() || directory.deleteRecursively()
    }

    @Synchronized
    fun cleanupExpired(nowMillis: Long = System.currentTimeMillis()): Int {
        var removed = 0
        recordDirectories().forEach { directory ->
            val updated = runCatching {
                DataInputStream(FileInputStream(File(directory, RECORD_NAME))).use { input ->
                    require(input.readInt() == MAGIC && input.readInt() == VERSION)
                    input.readUTF()
                    input.readUTF()
                    input.readUTF()
                    input.readUTF()
                    input.readLong()
                }
            }.getOrNull()
            if (updated == null || nowMillis < updated || nowMillis - updated > retentionMillis) {
                if (directory.deleteRecursively()) removed++
            }
        }
        return removed
    }

    private fun persist(snapshot: Snapshot) {
        val directory = transferDirectory(snapshot.transferId)
        val temp = File(directory, ".$RECORD_NAME.${UUID.randomUUID()}.tmp")
        try {
            val raw = FileOutputStream(temp)
            try {
                val out = DataOutputStream(raw)
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                out.writeUTF(snapshot.transferId)
                out.writeUTF(snapshot.localDeviceFingerprint)
                out.writeUTF(snapshot.remotePeerFingerprint)
                out.writeUTF(snapshot.manifestSha256)
                out.writeLong(snapshot.updatedAtMillis)
                out.writeInt(snapshot.offsets.size)
                snapshot.offsets.forEach(out::writeLong)
                out.flush()
                raw.fd.sync()
            } finally {
                raw.close()
            }
            Files.move(temp.toPath(), File(directory, RECORD_NAME).toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun validateManifest(manifest: RemoteTransferManifest.Manifest) {
        RemoteTransferManifest.encode(manifest)
    }

    private fun validateFingerprint(value: String) {
        require(
            value.matches(Regex("(?i)[0-9a-f]{64}")) ||
                value.matches(Regex("(?i)([0-9a-f]{2}:){31}[0-9a-f]{2}"))
        ) {
            "Invalid device identity fingerprint"
        }
    }

    private fun manifestDigest(manifest: RemoteTransferManifest.Manifest): String =
        MessageDigest.getInstance("SHA-256").digest(RemoteTransferManifest.encode(manifest))
            .joinToString("") { "%02x".format(it) }

    private fun transferDirectory(id: String): File {
        require(isCanonicalUuid(id))
        return File(root, id)
    }

    private fun recordDirectories() = root.listFiles()?.filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) } ?: emptyList()

    private fun retainedBytes(): Long {
        var total = 0L
        recordDirectories().forEach { directory ->
            directory.listFiles()?.filter { it.isFile && !Files.isSymbolicLink(it.toPath()) && it.name.endsWith(".part") }?.forEach { file ->
                total = Math.addExact(total, file.length())
            }
        }
        return total
    }

    private fun partialName(index: Int) = "remote-$index.part"
    private fun isCanonicalUuid(value: String) =
        value == value.lowercase() && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    companion object {
        private const val MAGIC = 0x58465243 // XFRC
        private const val VERSION = 2
        private const val RECORD_NAME = "checkpoint.bin"
    }
}
