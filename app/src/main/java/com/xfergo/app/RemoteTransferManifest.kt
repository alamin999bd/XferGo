package com.xfergo.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

/**
 * Manifest sent over the encrypted WebRTC DataChannel after connection setup.
 * It deliberately contains filenames only on the peer-to-peer channel, never in Firebase.
 */
internal object RemoteTransferManifest {
    private const val MARKER = 0x58464D31 // XFM1
    private const val VERSION = 1
    const val MAX_FILES = 100
    const val MAX_MANIFEST_BYTES = 32 * 1024
    private val digestPattern = Regex("^[0-9a-f]{64}$")

    data class FileEntry(val name: String, val size: Long, val sha256: String)
    data class Manifest(val transferId: String, val files: List<FileEntry>)

    fun encode(manifest: Manifest): ByteArray {
        validate(manifest)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            val id = UUID.fromString(manifest.transferId)
            output.writeInt(MARKER)
            output.writeInt(VERSION)
            output.writeLong(id.mostSignificantBits)
            output.writeLong(id.leastSignificantBits)
            output.writeInt(manifest.files.size)
            manifest.files.forEach { file ->
                output.writeUTF(file.name)
                output.writeLong(file.size)
                output.writeUTF(file.sha256)
            }
        }
        return bytes.toByteArray().also {
            require(it.size <= MAX_MANIFEST_BYTES) { "Remote file manifest is too large" }
        }
    }

    fun decode(bytes: ByteArray): Manifest {
        require(bytes.size in 33..MAX_MANIFEST_BYTES) { "Invalid remote manifest size" }
        val inputBytes = ByteArrayInputStream(bytes)
        val input = DataInputStream(inputBytes)
        require(input.readInt() == MARKER) { "Invalid remote manifest marker" }
        require(input.readInt() == VERSION) { "Unsupported remote manifest version" }
        val transferId = UUID(input.readLong(), input.readLong()).toString()
        val count = input.readInt()
        require(count in 1..MAX_FILES) { "Invalid remote manifest file count" }
        val files = ArrayList<FileEntry>(count)
        repeat(count) {
            files += FileEntry(input.readUTF(), input.readLong(), input.readUTF())
        }
        require(inputBytes.available() == 0) { "Unexpected trailing remote manifest data" }
        return Manifest(transferId, files).also(::validate)
    }

    private fun validate(manifest: Manifest) {
        require(runCatching { UUID.fromString(manifest.transferId).toString() == manifest.transferId }.getOrDefault(false)) {
            "Invalid remote manifest transfer ID"
        }
        require(manifest.files.size in 1..MAX_FILES) { "Invalid remote manifest file count" }
        manifest.files.forEach { file ->
            require(file.name.isNotBlank() && file.name.length <= 255) { "Invalid remote filename" }
            require(file.name != "." && file.name != "..") { "Invalid remote filename" }
            require(file.name.none { it == '/' || it == '\\' || it.code < 32 || it.code == 127 }) {
                "Remote filename contains an unsafe character"
            }
            require(file.size >= 0L) { "Invalid remote file size" }
            require(digestPattern.matches(file.sha256)) { "Invalid remote file SHA-256" }
        }
    }
}
