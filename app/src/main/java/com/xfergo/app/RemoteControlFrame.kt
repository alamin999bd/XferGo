package com.xfergo.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Small control messages for the WebRTC DataChannel handshake.
 * A manifest is carried here, while Firebase remains metadata-only signaling.
 */
internal object RemoteControlFrame {
    const val MARKER = 0x58464331 // XFC1
    const val VERSION: Byte = 1
    const val MAX_PAYLOAD_BYTES = RemoteTransferManifest.MAX_MANIFEST_BYTES
    private const val HEADER_BYTES = 4 + 1 + 1 + 16 + 4

    enum class Type(val wireValue: Byte) {
        MANIFEST(1), APPROVED(2), DECLINED(3), CANCELLED(4), COMPLETED(5), ERROR(6), IDENTITY_HELLO(7), IDENTITY_PROOF(8), RESUME_REQUEST(9), RESUME_RESPONSE(10);

        companion object {
            fun fromWire(value: Byte): Type =
                entries.firstOrNull { it.wireValue == value }
                    ?: throw IllegalArgumentException("Unknown remote control message type")
        }
    }

    data class Message(val type: Type, val transferId: String, val payload: ByteArray = byteArrayOf())

    fun encode(message: Message): ByteArray {
        validate(message)
        val id = UUID.fromString(message.transferId)
        return ByteBuffer.allocate(HEADER_BYTES + message.payload.size)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(MARKER)
            .put(VERSION)
            .put(message.type.wireValue)
            .putLong(id.mostSignificantBits)
            .putLong(id.leastSignificantBits)
            .putInt(message.payload.size)
            .put(message.payload)
            .array()
    }

    fun decode(bytes: ByteArray): Message {
        require(bytes.size in HEADER_BYTES..(HEADER_BYTES + MAX_PAYLOAD_BYTES)) {
            "Invalid remote control frame size"
        }
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        require(input.int == MARKER) { "Invalid remote control frame marker" }
        require(input.get() == VERSION) { "Unsupported remote control frame version" }
        val type = Type.fromWire(input.get())
        val transferId = UUID(input.long, input.long).toString()
        val length = input.int
        require(length in 0..MAX_PAYLOAD_BYTES && length == input.remaining()) {
            "Invalid remote control payload length"
        }
        val payload = ByteArray(length)
        input.get(payload)
        return Message(type, transferId, payload).also(::validate)
    }

    fun encodeResumeOffsets(offsets: List<Long>): ByteArray {
        require(offsets.size in 1..RemoteTransferManifest.MAX_FILES)
        require(offsets.all { it >= 0L })
        return ByteBuffer.allocate(4 + offsets.size * 8).order(ByteOrder.BIG_ENDIAN)
            .putInt(offsets.size).also { buffer -> offsets.forEach(buffer::putLong) }.array()
    }

    fun decodeResumeOffsets(payload: ByteArray): List<Long> {
        require(payload.size in 12..(4 + RemoteTransferManifest.MAX_FILES * 8))
        val input = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val count = input.int
        require(count in 1..RemoteTransferManifest.MAX_FILES && payload.size == 4 + count * 8)
        return List(count) { input.long.also { require(it >= 0L) } }
    }

    private fun validate(message: Message) {
        require(runCatching { UUID.fromString(message.transferId).toString() == message.transferId }.getOrDefault(false)) {
            "Invalid remote control transfer ID"
        }
        require(message.payload.size <= MAX_PAYLOAD_BYTES) { "Remote control payload is too large" }
        when (message.type) {
            Type.MANIFEST -> {
                val manifest = RemoteTransferManifest.decode(message.payload)
                require(manifest.transferId == message.transferId) { "Remote manifest transfer ID mismatch" }
            }
            Type.ERROR -> require(message.payload.isNotEmpty() && message.payload.size <= 512) {
                "Invalid remote error message"
            }
            Type.IDENTITY_HELLO -> require(
                message.transferId == "00000000-0000-0000-0000-000000000000" &&
                    message.payload.size in 36..1200
            ) { "Invalid remote identity hello frame" }
            Type.IDENTITY_PROOF -> require(
                message.transferId == "00000000-0000-0000-0000-000000000000" &&
                    message.payload.size in 1..256
            ) { "Invalid remote identity proof frame" }
            Type.RESUME_REQUEST -> require(message.payload.isEmpty()) {
                "Unexpected payload for remote resume request"
            }
            Type.RESUME_RESPONSE -> decodeResumeOffsets(message.payload)
            Type.APPROVED, Type.DECLINED, Type.CANCELLED, Type.COMPLETED ->
                require(message.payload.isEmpty()) { "Unexpected payload for remote control decision" }
        }
    }
}
