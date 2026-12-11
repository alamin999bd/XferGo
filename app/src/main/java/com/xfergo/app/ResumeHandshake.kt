package com.xfergo.app

import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

/**
 * Strict authenticated-TLS resume negotiation payload.
 *
 * Callers must complete TLS pinning, PIN verification and receiver approval before
 * exchanging these records.
 */
internal object ResumeHandshake {
    private const val MARKER = 0x58465248 // XFRH
    private const val VERSION = 1
    private const val MAX_FILES = 100
    private const val MAX_NAME_LENGTH = 240
    private const val MAX_REASON_LENGTH = 512

    enum class Decision(val wireValue: Int) {
        START_NEW(0), RESUME(1), REJECT(2), COMPLETE(3);

        companion object {
            fun fromWire(value: Int): Decision =
                entries.firstOrNull { it.wireValue == value }
                    ?: throw IllegalArgumentException("Unknown resume decision")
        }
    }

    data class FileIdentity(
        val index: Int,
        val name: String,
        val size: Long,
        val sha256Hex: String
    )

    data class Request(
        val transferId: String,
        val receiverFingerprint: String,
        val files: List<FileIdentity>
    )

    data class Response(
        val decision: Decision,
        val transferId: String,
        val fileIndex: Int,
        val offset: Long,
        val reason: String = ""
    )

    fun writeRequest(output: DataOutputStream, request: Request) {
        validateRequest(request)
        output.writeInt(MARKER)
        output.writeShort(VERSION)
        output.writeUTF(request.transferId)
        output.writeUTF(request.receiverFingerprint)
        output.writeInt(request.files.size)
        request.files.forEach { file ->
            output.writeInt(file.index)
            output.writeUTF(file.name)
            output.writeLong(file.size)
            output.writeUTF(file.sha256Hex)
        }
        output.flush()
    }

    fun readRequest(input: DataInputStream): Request {
        require(input.readInt() == MARKER) { "Invalid resume handshake marker" }
        require(input.readUnsignedShort() == VERSION) { "Unsupported resume handshake version" }
        val transferId = input.readUTF()
        val fingerprint = input.readUTF()
        val count = input.readInt()
        require(count in 1..MAX_FILES) { "Invalid resume file count" }
        val files = List(count) {
            FileIdentity(input.readInt(), input.readUTF(), input.readLong(), input.readUTF())
        }
        return Request(transferId, fingerprint, files).also(::validateRequest)
    }

    fun writeResponse(output: DataOutputStream, response: Response, request: Request) {
        validateResponse(response, request)
        output.writeInt(MARKER)
        output.writeShort(VERSION)
        output.writeByte(response.decision.wireValue)
        output.writeUTF(response.transferId)
        output.writeInt(response.fileIndex)
        output.writeLong(response.offset)
        output.writeUTF(response.reason)
        output.flush()
    }

    fun readResponse(input: DataInputStream, request: Request): Response {
        require(input.readInt() == MARKER) { "Invalid resume response marker" }
        require(input.readUnsignedShort() == VERSION) { "Unsupported resume response version" }
        val response = Response(
            decision = Decision.fromWire(input.readUnsignedByte()),
            transferId = input.readUTF(),
            fileIndex = input.readInt(),
            offset = input.readLong(),
            reason = input.readUTF()
        )
        validateResponse(response, request)
        return response
    }

    private fun validateRequest(request: Request) {
        require(isCanonicalUuid(request.transferId)) { "Invalid resume transfer ID" }
        require(request.receiverFingerprint.length in 32..128 &&
            request.receiverFingerprint.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' }) {
            "Invalid receiver fingerprint"
        }
        require(request.files.size in 1..MAX_FILES) { "Invalid resume file count" }
        request.files.forEachIndexed { expectedIndex, file ->
            require(file.index == expectedIndex) { "Resume files must have sequential indexes" }
            require(file.name.isNotBlank() && file.name.length <= MAX_NAME_LENGTH &&
                !file.name.contains('/') && !file.name.contains('\\') &&
                file.name.none { it.code < 32 || it.code == 127 }) { "Unsafe resume file name" }
            require(file.size >= 0L) { "Invalid resume file size" }
            require(file.sha256Hex.matches(Regex("[0-9a-f]{64}"))) { "Invalid resume file digest" }
        }
    }

    private fun validateResponse(response: Response, request: Request) {
        validateRequest(request)
        require(response.transferId == request.transferId) { "Resume transfer ID mismatch" }
        when (response.decision) {
            Decision.START_NEW -> {
                require(response.fileIndex == 0 && response.offset == 0L && response.reason.isEmpty()) {
                    "Invalid start-new response"
                }
            }
            Decision.RESUME -> {
                require(response.fileIndex in request.files.indices) { "Invalid resume file index" }
                require(response.offset in 0L..request.files[response.fileIndex].size) {
                    "Resume offset exceeds declared file size"
                }
                require(response.reason.isEmpty()) { "Unexpected resume response reason" }
            }
            Decision.COMPLETE -> {
                require(response.fileIndex == request.files.size && response.offset == 0L && response.reason.isEmpty()) {
                    "Invalid completed-transfer response"
                }
            }
            Decision.REJECT -> {
                require(response.fileIndex == -1 && response.offset == 0L) { "Invalid rejection response" }
                require(response.reason.isNotBlank() && response.reason.length <= MAX_REASON_LENGTH &&
                    response.reason.none { it.code < 32 && it != '\t' }) { "Invalid resume rejection reason" }
            }
        }
    }

    private fun isCanonicalUuid(value: String): Boolean =
        value == value.lowercase() &&
            runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
}
