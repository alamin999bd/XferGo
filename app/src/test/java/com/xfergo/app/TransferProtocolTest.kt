package com.xfergo.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferProtocolTest {
    private fun input(block: (DataOutputStream) -> Unit): DataInputStream {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use(block)
        return DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
    }

    @Test
    fun acceptsLegacyHeaderAtMinimumAndMaximumCounts() {
        for (count in listOf(1, 100)) {
            val header = TransferProtocol.readHeader(input { it.writeInt(count) }, 100)
            assertEquals(count, header.fileCount)
            assertEquals(1, header.version)
            assertTrue(header.isLegacy)
        }
    }

    @Test
    fun readsVersionedHeaderWithoutCapabilities() {
        val stream = input { TransferProtocol.writeVersionedHeader(it, 3, maxFiles = 100) }
        val header = TransferProtocol.readHeader(stream, 100)
        assertEquals(2, header.version)
        assertEquals(0, header.capabilities)
        assertEquals(3, header.fileCount)
        assertFalse(header.isLegacy)
    }

    @Test
    fun rejectsUnknownInitialHeaderValue() {
        val stream = input { it.writeInt(101) }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TransferProtocol.readHeader(stream, 100)
        }
    }

    @Test
    fun rejectsUnsupportedProtocolVersion() {
        val stream = input {
            it.writeInt(TransferProtocol.NEGOTIATION_MARKER)
            it.writeShort(99)
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TransferProtocol.readHeader(stream, 100)
        }
    }

    @Test
    fun rejectsUnknownCapabilityFlags() {
        val stream = input {
            it.writeInt(TransferProtocol.NEGOTIATION_MARKER)
            it.writeShort(TransferProtocol.CURRENT_VERSION)
            it.writeInt(4)
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TransferProtocol.readHeader(stream, 100)
        }
    }

    @Test
    fun acceptsChunkedTransferCapability() {
        val stream = input {
            TransferProtocol.writeVersionedHeader(
                it, 2, TransferProtocol.CHUNKED_TRANSFER_CAPABILITY, maxFiles = 100
            )
        }
        val header = TransferProtocol.readHeader(stream, 100)
        assertEquals(TransferProtocol.CHUNKED_TRANSFER_CAPABILITY, header.capabilities)
    }

    @Test
    fun acceptsResumeHandshakeCapability() {
        val capabilities = TransferProtocol.CHUNKED_TRANSFER_CAPABILITY or
            TransferProtocol.RESUME_HANDSHAKE_CAPABILITY
        val stream = input {
            TransferProtocol.writeVersionedHeader(it, 1, capabilities, maxFiles = 100)
        }
        assertEquals(capabilities, TransferProtocol.readHeader(stream, 100).capabilities)
    }

    @Test
    fun rejectsResumeCapabilityWithoutChunkedTransfer() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TransferProtocol.writeVersionedHeader(
                DataOutputStream(ByteArrayOutputStream()),
                1,
                TransferProtocol.RESUME_HANDSHAKE_CAPABILITY,
                maxFiles = 100
            )
        }
        val stream = input {
            it.writeInt(TransferProtocol.NEGOTIATION_MARKER)
            it.writeShort(TransferProtocol.CURRENT_VERSION)
            it.writeInt(TransferProtocol.RESUME_HANDSHAKE_CAPABILITY)
            it.writeInt(1)
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TransferProtocol.readHeader(stream, 100)
        }
    }

    @Test
    fun rejectsVersionedFileCountOutsideBounds() {
        val stream = input {
            it.writeInt(TransferProtocol.NEGOTIATION_MARKER)
            it.writeShort(TransferProtocol.CURRENT_VERSION)
            it.writeInt(0)
            it.writeInt(101)
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TransferProtocol.readHeader(stream, 100)
        }
    }

    @Test
    fun writerRejectsUnsupportedCapabilities() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TransferProtocol.writeVersionedHeader(DataOutputStream(ByteArrayOutputStream()), 1, 4, 100)
        }
    }
}
