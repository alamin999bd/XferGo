package com.xfergo.app

import java.io.File
import java.security.MessageDigest

/**
 * Validates a persisted receiver checkpoint against an authenticated resume request.
 * The caller must already have completed TLS pinning, PIN verification and user approval.
 */
internal class ReceiverResumeCoordinator(
    private val receivedDirectory: File,
    private val manifestStore: ResumeManifestStore,
    private val receiverFingerprint: String
) {
    data class Inspection(
        val response: ResumeHandshake.Response,
        val manifest: ResumeManifest? = null,
        val partialFile: File? = null,
        val committedPrefixSha256: ByteArray? = null
    )

    fun inspect(request: ResumeHandshake.Request): Inspection {
        val empty = Inspection(
            ResumeHandshake.Response(
                ResumeHandshake.Decision.START_NEW, request.transferId, 0, 0L
            )
        )
        val manifest = manifestStore.load(request.transferId) ?: return empty
        return try {
            require(sameDigest(
                request.receiverFingerprint.toByteArray(Charsets.UTF_8),
                receiverFingerprint.toByteArray(Charsets.UTF_8)
            )) { "Resume request targets a different receiver identity" }
            require(sameDigest(
                manifest.receiverFingerprint.toByteArray(Charsets.UTF_8),
                receiverFingerprint.toByteArray(Charsets.UTF_8)
            )) {
                "Resume belongs to a different receiver identity"
            }
            val source = request.files.getOrNull(manifest.fileIndex)
                ?: error("Resume file index is not present in the request")
            require(source.index == manifest.fileIndex) { "Resume file index mismatch" }
            require(source.name == manifest.fileName) { "Resume file name mismatch" }
            require(source.size == manifest.fileSize) { "Resume file size mismatch" }
            require(source.sha256Hex == manifest.sourceSha256Hex) { "Resume source content identity mismatch" }

            val root = receivedDirectory.canonicalFile
            require(root.isDirectory) { "Received folder is unavailable" }

            if (manifest.completed) return inspectCompleted(request, manifest, root)

            val partial = File(root, manifest.partialFileName).canonicalFile
            require(partial.parentFile == root && partial.name == manifest.partialFileName) {
                "Resume partial path is invalid"
            }
            if (!partial.isFile && manifest.committedOffset == manifest.fileSize) {
                // The process may die after the verified .part file is atomically renamed,
                // but before the completed checkpoint is committed. Recover that narrow
                // crash window by locating the intended final name and verifying its digest.
                val finalized = findFinalizedCandidate(root, manifest)
                if (finalized != null) {
                    val promoted = manifest.copy(
                        updatedAtMillis = System.currentTimeMillis(),
                        completed = true,
                        completedFileName = finalized.name
                    )
                    manifestStore.save(promoted)
                    return inspectCompleted(request, promoted, root)
                }
            }

            val writer = DurableChunkWriter(partial, manifestStore, manifest)
            val prefixHash = writer.recoverAndVerify()
            Inspection(
                response = ResumeHandshake.Response(
                    ResumeHandshake.Decision.RESUME,
                    request.transferId,
                    manifest.fileIndex,
                    manifest.committedOffset
                ),
                manifest = manifest,
                partialFile = partial,
                committedPrefixSha256 = prefixHash
            )
        } catch (error: Exception) {
            Inspection(
                response = ResumeHandshake.Response(
                    ResumeHandshake.Decision.REJECT,
                    request.transferId,
                    -1,
                    0L,
                    (error.message ?: "Saved transfer cannot be resumed").take(512)
                )
            )
        }
    }

    private fun inspectCompleted(
        request: ResumeHandshake.Request,
        manifest: ResumeManifest,
        root: File
    ): Inspection {
        val completed = File(root, manifest.completedFileName).canonicalFile
        require(completed.parentFile == root && completed.name == manifest.completedFileName) {
            "Completed file path is invalid"
        }
        require(completed.isFile && completed.length() == manifest.fileSize) {
            "Previously completed file is missing or has changed size"
        }
        require(MessageDigest.isEqual(hashFile(completed), decodeHex(manifest.sourceSha256Hex))) {
            "Previously completed file failed integrity verification"
        }
        val nextIndex = manifest.fileIndex + 1
        if (nextIndex == request.files.size) {
            return Inspection(
                ResumeHandshake.Response(
                    ResumeHandshake.Decision.COMPLETE, request.transferId, request.files.size, 0L
                )
            )
        }
        val next = request.files[nextIndex]
        val partialName = ".xfergo-" + java.util.UUID.randomUUID().toString() + ".part"
        val nextPartial = File(root, partialName)
        require(nextPartial.createNewFile()) { "Could not create next resume checkpoint" }
        val nextManifest = ResumeManifest(
            transferId = request.transferId,
            fileIndex = nextIndex,
            fileName = next.name,
            fileSize = next.size,
            committedOffset = 0L,
            receiverFingerprint = receiverFingerprint,
            partialFileName = partialName,
            updatedAtMillis = System.currentTimeMillis(),
            sourceSha256Hex = next.sha256Hex
        )
        try {
            manifestStore.save(nextManifest)
        } catch (error: Exception) {
            nextPartial.delete()
            throw error
        }
        return Inspection(
            ResumeHandshake.Response(
                ResumeHandshake.Decision.RESUME, request.transferId, nextIndex, 0L
            ),
            manifest = nextManifest,
            partialFile = nextPartial,
            committedPrefixSha256 = MessageDigest.getInstance("SHA-256").digest()
        )
    }

    private fun findFinalizedCandidate(root: File, manifest: ResumeManifest): File? {
        val safeName = LocalTransferEngine.safeReceivedFileName(manifest.fileName)
        val dot = safeName.lastIndexOf('.').takeIf { it > 0 }
        val base = if (dot == null) safeName else safeName.substring(0, dot)
        val extension = if (dot == null) "" else safeName.substring(dot)
        val collisionPattern = Regex(
            "^" + Regex.escape(base) + " \\([1-9][0-9]*\\)" + Regex.escape(extension) + "$"
        )
        val candidates = root.listFiles()?.filter { file ->
            file.isFile && (file.name == safeName || collisionPattern.matches(file.name)) &&
                file.length() == manifest.fileSize
        } ?: emptyList()
        val expectedDigest = decodeHex(manifest.sourceSha256Hex)
        return candidates.firstOrNull { candidate ->
            MessageDigest.isEqual(hashFile(candidate), expectedDigest)
        }
    }

    private fun decodeHex(value: String): ByteArray = ByteArray(value.length / 2) { index ->
        value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

    private fun hashFile(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest()
    }

    companion object {
        fun sameDigest(first: ByteArray, second: ByteArray): Boolean =
            MessageDigest.isEqual(first, second)
    }
}
