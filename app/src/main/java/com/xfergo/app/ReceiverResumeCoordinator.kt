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
            val partial = File(root, manifest.partialFileName).canonicalFile
            require(partial.parentFile == root && partial.name == manifest.partialFileName) {
                "Resume partial path is invalid"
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

    companion object {
        fun sameDigest(first: ByteArray, second: ByteArray): Boolean =
            MessageDigest.isEqual(first, second)
    }
}
