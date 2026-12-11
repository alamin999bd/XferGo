package com.xfergo.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TransferChunkFrameTest {
    private val id = "123e4567-e89b-12d3-a456-426614174000"

    @Test
    fun roundTripsChunkFrame() {
        val payload = ByteArray(4096) { (it % 251).toByte() }
        val bytes = ByteArrayOutputStream()
        TransferChunkFrame.write(
            DataOutputStream(bytes),
            TransferChunkFrame.Frame(id, 2, 1024L, payload)
        )
        val decoded = TransferChunkFrame.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        assertEquals(id, decoded.transferId)
        assertEquals(2, decoded.fileIndex)
        assertEquals(1024L, decoded.offset)
        assertArrayEquals(payload, decoded.bytes)
    }

    @Test
    fun acceptsMaximumOneMiBChunk() {
        val payload = ByteArray(TransferChunkFrame.MAX_CHUNK_BYTES) { 7 }
        val bytes = ByteArrayOutputStream()
        TransferChunkFrame.write(DataOutputStream(bytes), TransferChunkFrame.Frame(id, 0, 0L, payload))
        val decoded = TransferChunkFrame.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        assertEquals(payload.size, decoded.bytes.size)
    }

    @Test
    fun rejectsNonCanonicalTransferId() {
        val frame = TransferChunkFrame.Frame(UUID.fromString(id).toString().uppercase(), 0, 0L, byteArrayOf(1))
        assertThrows(IllegalArgumentException::class.java) {
            TransferChunkFrame.write(DataOutputStream(ByteArrayOutputStream()), frame)
        }
    }

    @Test
    fun rejectsInvalidFileIndexAndOffset() {
        assertThrows(IllegalArgumentException::class.java) {
            TransferChunkFrame.write(DataOutputStream(ByteArrayOutputStream()),
                TransferChunkFrame.Frame(id, 100, 0L, byteArrayOf(1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            TransferChunkFrame.write(DataOutputStream(ByteArrayOutputStream()),
                TransferChunkFrame.Frame(id, 0, -1L, byteArrayOf(1)))
        }
    }

    @Test
    fun rejectsOversizedDeclaredLengthBeforeAllocatingPayload() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use {
            it.writeInt(TransferChunkFrame.MARKER)
            it.writeUTF(id)
            it.writeInt(0)
            it.writeLong(0L)
            it.writeInt(TransferChunkFrame.MAX_CHUNK_BYTES + 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TransferChunkFrame.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        }
    }

    @Test
    fun rejectsWrongFrameMarker() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { it.writeInt(0) }
        assertThrows(IllegalArgumentException::class.java) {
            TransferChunkFrame.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        }
    }
}
