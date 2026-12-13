package com.xfergo.app

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Versioned resume negotiation payload for the encrypted WebRTC DataChannel.
 *
 * Offsets are receiver-confirmed durable byte counts, one per manifest entry.
 * This codec does not itself persist files or authorize a resume; callers must
 * verify the peer/session, obtain fresh receiver approval, and reconcile storage.
 */
internal object RemoteResumeProtocol {
    private const val MARKER = 0x58465253 // XFRS
    private const val VERSION = 1
    private const val DIGEST_BYTES = 32
    private const val FIXED_BYTES = 4 + 1 + 1 + 16 + DIGEST_BYTES + 2
    const val MAX_FILES = RemoteTransferManifest.MAX_FILES
    const val MAX_FRAME_BYTES = FIXED_BYTES + MAX_FILES * 8

    enum class Kind(val wire: Int) {
        REQUEST(1), ACCEPT(2), REJECT(3);

        companion object {
            fun fromWire(value: Int): Kind =
                entries.firstOrNull { it.wire == value }
                    ?: throw IllegalArgumentException("Unknown remote resume message")
        }
    }

    data class Checkpoint(
        val transferId: String,
        val manifestSha256: String,
        val committedOffsets: List<Long>
    )

    fun create(manifest: RemoteTransferManifest.Manifest, offsets: List<Long>): Checkpoint {
        validateManifest(manifest)
        require(offsets.size == manifest.files.size) { "Remote resume file count mismatch" }
        offsets.forEachIndexed { index, offset ->
            require(offset in 0L..manifest.files[index].size) { "Remote resume offset is outside the file" }
        }
        return Checkpoint(manifest.transferId, sha256(RemoteTransferManifest.encode(manifest)), offsets.toList())
    }

    fun encode(kind: Kind, checkpoint: Checkpoint, manifest: RemoteTransferManifest.Manifest): ByteArray {
        validateManifest(manifest)
        require(checkpoint.transferId == manifest.transferId) { "Remote resume transfer ID mismatch" }
        val expectedDigest = sha256(RemoteTransferManifest.encode(manifest))
        require(checkpoint.manifestSha256 == expectedDigest) { "Remote resume manifest fingerprint mismatch" }
        require(checkpoint.committedOffsets.size == manifest.files.size) { "Remote resume file count mismatch" }
        checkpoint.committedOffsets.forEachIndexed { index, offset ->
            require(offset in 0L..manifest.files[index].size) { "Remote resume offset is outside the file" }
        }
        val bytes = ByteArrayOutputStream(FIXED_BYTES + checkpoint.committedOffsets.size * 8)
        DataOutputStream(bytes).use { out ->
            val id = UUID.fromString(checkpoint.transferId)
            out.writeInt(MARKER)
            out.writeByte(VERSION)
            out.writeByte(kind.wire)
            out.writeLong(id.mostSignificantBits)
            out.writeLong(id.leastSignificantBits)
            out.write(hexToBytes(checkpoint.manifestSha256))
            out.writeShort(checkpoint.committedOffsets.size)
            checkpoint.committedOffsets.forEach(out::writeLong)
        }
        return bytes.toByteArray().also {
            require(it.size <= MAX_FRAME_BYTES) { "Remote resume frame is too large" }
        }
    }

    fun decode(bytes: ByteArray, manifest: RemoteTransferManifest.Manifest): Pair<Kind, Checkpoint> {
        validateManifest(manifest)
        require(bytes.size in (FIXED_BYTES + 8)..MAX_FRAME_BYTES) { "Invalid remote resume frame size" }
        return try {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            require(input.readInt() == MARKER) { "Invalid remote resume marker" }
            require(input.readUnsignedByte() == VERSION) { "Unsupported remote resume version" }
            val kind = Kind.fromWire(input.readUnsignedByte())
            val transferId = UUID(input.readLong(), input.readLong()).toString()
            val digest = ByteArray(DIGEST_BYTES).also(input::readFully).toHex()
            val count = input.readUnsignedShort()
            require(count == manifest.files.size && count in 1..MAX_FILES) { "Remote resume file count mismatch" }
            val offsets = List(count) { input.readLong() }
            require(input.available() == 0) { "Unexpected trailing remote resume data" }
            require(transferId == manifest.transferId) { "Remote resume transfer ID mismatch" }
            require(digest == sha256(RemoteTransferManifest.encode(manifest))) {
                "Remote resume manifest fingerprint mismatch"
            }
            offsets.forEachIndexed { index, offset ->
                require(offset in 0L..manifest.files[index].size) { "Remote resume offset is outside the file" }
            }
            kind to Checkpoint(transferId, digest, offsets)
        } catch (e: java.io.EOFException) {
            throw IllegalArgumentException("Truncated remote resume message", e)
        }
    }

    private fun validateManifest(manifest: RemoteTransferManifest.Manifest) {
        // Reuse the canonical manifest validator and bound the count before allocation.
        require(manifest.files.size in 1..MAX_FILES) { "Invalid remote resume file count" }
        RemoteTransferManifest.encode(manifest)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun hexToBytes(value: String): ByteArray {
        require(value.length == DIGEST_BYTES * 2 && value.all { it in "0123456789abcdef" }) {
            "Invalid remote resume manifest fingerprint"
        }
        return ByteArray(DIGEST_BYTES) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}
