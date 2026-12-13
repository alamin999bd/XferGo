package com.xfergo.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Binary frame for file chunks carried by a WebRTC DataChannel.
 * The codec is deliberately independent of LAN sockets so the same validation
 * rules can be tested without opening a network connection.
 */
internal object RemoteDataFrame {
    const val MARKER = 0x58465231 // XFR1
    const val VERSION: Byte = 1
    const val CHUNK_TYPE: Byte = 1
    const val MAX_CHUNK_BYTES = 48 * 1024
    private const val HEADER_BYTES = 4 + 1 + 1 + 16 + 4 + 8 + 4

    data class Chunk(
        val transferId: String,
        val fileIndex: Int,
        val offset: Long,
        val payload: ByteArray
    )

    fun encode(chunk: Chunk): ByteArray {
        validate(chunk)
        val uuid = UUID.fromString(chunk.transferId)
        return ByteBuffer.allocate(HEADER_BYTES + chunk.payload.size)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(MARKER)
            .put(VERSION)
            .put(CHUNK_TYPE)
            .putLong(uuid.mostSignificantBits)
            .putLong(uuid.leastSignificantBits)
            .putInt(chunk.fileIndex)
            .putLong(chunk.offset)
            .putInt(chunk.payload.size)
            .put(chunk.payload)
            .array()
    }

    fun decode(bytes: ByteArray): Chunk {
        require(bytes.size in (HEADER_BYTES + 1)..(HEADER_BYTES + MAX_CHUNK_BYTES)) { "Invalid remote frame size" }
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        require(input.int == MARKER) { "Invalid remote frame marker" }
        require(input.get() == VERSION) { "Unsupported remote frame version" }
        require(input.get() == CHUNK_TYPE) { "Unsupported remote frame type" }
        val transferId = UUID(input.long, input.long).toString()
        val fileIndex = input.int
        val offset = input.long
        val length = input.int
        require(length in 1..MAX_CHUNK_BYTES && length == input.remaining()) { "Invalid remote chunk length" }
        val payload = ByteArray(length)
        input.get(payload)
        return Chunk(transferId, fileIndex, offset, payload).also(::validate)
    }

    private fun validate(chunk: Chunk) {
        require(runCatching { UUID.fromString(chunk.transferId).toString() == chunk.transferId }.getOrDefault(false)) {
            "Invalid remote transfer ID"
        }
        require(chunk.fileIndex in 0..99) { "Invalid remote file index" }
        require(chunk.offset >= 0L) { "Invalid remote chunk offset" }
        require(chunk.payload.size in 1..MAX_CHUNK_BYTES) { "Invalid remote chunk size" }
    }
}
