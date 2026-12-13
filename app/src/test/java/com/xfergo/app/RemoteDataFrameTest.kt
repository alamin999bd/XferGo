package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test

class RemoteDataFrameTest {
    private val transferId = "123e4567-e89b-12d3-a456-426614174000"

    @Test
    fun encodesAndDecodesChunk() {
        val payload = ByteArray(32_000) { (it % 251).toByte() }
        val decoded = RemoteDataFrame.decode(
            RemoteDataFrame.encode(RemoteDataFrame.Chunk(transferId, 3, 64_000L, payload))
        )
        assertEquals(transferId, decoded.transferId)
        assertEquals(3, decoded.fileIndex)
        assertEquals(64_000L, decoded.offset)
        assertArrayEquals(payload, decoded.payload)
    }

    @Test
    fun rejectsOversizedAndTruncatedFrames() {
        assertThrows(IllegalArgumentException::class.java) {
            RemoteDataFrame.encode(RemoteDataFrame.Chunk(transferId, 0, 0L, ByteArray(RemoteDataFrame.MAX_CHUNK_BYTES + 1)))
        }
        val valid = RemoteDataFrame.encode(RemoteDataFrame.Chunk(transferId, 0, 0L, byteArrayOf(1, 2)))
        assertThrows(IllegalArgumentException::class.java) {
            RemoteDataFrame.decode(valid.copyOf(valid.size - 1))
        }
    }

    @Test
    fun rejectsInvalidHeaderAndMetadata() {
        val valid = RemoteDataFrame.encode(RemoteDataFrame.Chunk(transferId, 0, 0L, byteArrayOf(1)))
        val badMarker = valid.copyOf().also { it[0] = 0 }
        assertThrows(IllegalArgumentException::class.java) { RemoteDataFrame.decode(badMarker) }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteDataFrame.encode(RemoteDataFrame.Chunk(transferId, 100, 0L, byteArrayOf(1)))
        }
    }
}
