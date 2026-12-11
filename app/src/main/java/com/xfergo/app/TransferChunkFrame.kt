package com.xfergo.app

import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

/**
 * Bounded wire frame for one durable-transfer chunk.
 *
 * This codec is groundwork only: LocalTransferEngine does not advertise or consume
 * chunked-transfer capability until both network endpoints are integrated.
 */
internal object TransferChunkFrame {
    const val MARKER: Int = 0x58464331 // XFC1
    const val MAX_CHUNK_BYTES: Int = 1024 * 1024
    const val MAX_FILE_INDEX: Int = 99

    data class Frame(
        val transferId: String,
        val fileIndex: Int,
        val offset: Long,
        val bytes: ByteArray
    )

    fun write(output: DataOutputStream, frame: Frame) {
        validate(frame)
        output.writeInt(MARKER)
        output.writeUTF(frame.transferId)
        output.writeInt(frame.fileIndex)
        output.writeLong(frame.offset)
        output.writeInt(frame.bytes.size)
        output.write(frame.bytes)
        output.flush()
    }

    fun read(input: DataInputStream): Frame {
        require(input.readInt() == MARKER) { "Invalid chunk frame marker" }
        val transferId = input.readUTF()
        val fileIndex = input.readInt()
        val offset = input.readLong()
        val length = input.readInt()
        require(length in 1..MAX_CHUNK_BYTES) { "Invalid chunk frame length" }
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return Frame(transferId, fileIndex, offset, bytes).also(::validate)
    }

    private fun validate(frame: Frame) {
        require(isCanonicalUuid(frame.transferId)) { "Invalid transfer ID" }
        require(frame.fileIndex in 0..MAX_FILE_INDEX) { "Invalid file index" }
        require(frame.offset >= 0L) { "Invalid chunk offset" }
        require(frame.bytes.size in 1..MAX_CHUNK_BYTES) { "Invalid chunk size" }
    }

    private fun isCanonicalUuid(value: String): Boolean =
        value == value.lowercase() &&
            runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
}
