package com.xfergo.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class TransferAdmissionSocketTest {
    private data class ExchangeResult(
        val error: Throwable?,
        val nonceConsumed: Boolean
    )

    private fun exchange(
        presentedPin: String,
        qrNonce: String,
        headerWriter: (DataOutputStream) -> Unit,
        expectedQrNonce: String? = "fresh-qr-nonce",
        expiry: Long? = 2_000_000_000L,
        expectAck: Boolean
    ): ExchangeResult {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val consumed = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val thread = Thread {
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    TransferAdmission.authenticate(
                        input, output, "123456",
                        TransferAdmission.PinAttemptLimiter(),
                        expectedQrNonce, expiry, consumed, 100,
                        nowEpochSeconds = 1_900_000_000L
                    )
                }
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                runCatching { server.close() }
            }
        }
        thread.start()

        Socket("127.0.0.1", server.localPort).use { socket ->
            socket.soTimeout = 5_000
            val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            output.writeInt(0x58464731)
            output.writeUTF(qrNonce)
            output.writeUTF(presentedPin)
            headerWriter(output)
            output.flush()
            if (expectAck) {
                assertEquals(TransferProtocol.VERSIONED_HEADER_ACK, input.readUnsignedByte())
            }
        }
        thread.join(5_000)
        assertFalse("Admission server thread timed out", thread.isAlive)
        return ExchangeResult(failure.get(), consumed.get())
    }

    @Test
    fun acceptsPinnedTlsPreconditionedPeerWithCorrectPinAndConsumesQrOnlyAfterValidHeader() {
        val result = exchange(
            presentedPin = "123456",
            qrNonce = "fresh-qr-nonce",
            headerWriter = {
                TransferProtocol.writeVersionedHeader(
                    it, 1,
                    TransferProtocol.CHUNKED_TRANSFER_CAPABILITY or
                        TransferProtocol.RESUME_HANDSHAKE_CAPABILITY,
                    maxFiles = 100
                )
            },
            expectAck = true
        )
        assertNull(result.error)
        assertTrue(result.nonceConsumed)
    }

    @Test
    fun rejectsIncorrectPinBeforeAcknowledgingOrConsumingQrNonce() {
        val result = exchange(
            presentedPin = "000000",
            qrNonce = "fresh-qr-nonce",
            headerWriter = {
                TransferProtocol.writeVersionedHeader(it, 1, maxFiles = 100)
            },
            expectAck = false
        )
        assertTrue(result.error is SecurityException)
        assertFalse(result.nonceConsumed)
    }

    @Test
    fun malformedProtocolHeaderDoesNotConsumeValidQrNonce() {
        val result = exchange(
            presentedPin = "123456",
            qrNonce = "fresh-qr-nonce",
            headerWriter = { it.writeInt(12345) },
            expectAck = false
        )
        assertTrue(result.error is IllegalArgumentException)
        assertFalse(result.nonceConsumed)
    }

    @Test
    fun rejectsExpiredQrBeforeReadingPinOrProtocolHeader() {
        val result = exchange(
            presentedPin = "123456",
            qrNonce = "fresh-qr-nonce",
            headerWriter = { },
            expiry = 1_800_000_000L,
            expectAck = false
        )
        assertTrue(result.error is IllegalArgumentException)
        assertFalse(result.nonceConsumed)
    }

    @Test
    fun rejectsQrNonceFromAnotherReceiverSession() {
        val result = exchange(
            presentedPin = "123456",
            qrNonce = "stale-or-forged-nonce",
            headerWriter = { },
            expectAck = false
        )
        assertTrue(result.error is IllegalArgumentException)
        assertFalse(result.nonceConsumed)
    }

    @Test
    fun replayedQrIsRejectedBeforeVersionedHeaderAcknowledgement() {
        val bytes = java.io.ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeInt(0x58464731)
            output.writeUTF("fresh-qr-nonce")
            output.writeUTF("123456")
            TransferProtocol.writeVersionedHeader(output, 1, maxFiles = 100)
        }
        val response = java.io.ByteArrayOutputStream()
        val consumed = AtomicBoolean(true)
        try {
            TransferAdmission.authenticate(
                DataInputStream(java.io.ByteArrayInputStream(bytes.toByteArray())),
                DataOutputStream(response),
                "123456",
                TransferAdmission.PinAttemptLimiter(),
                "fresh-qr-nonce",
                2_000_000_000L,
                consumed,
                100,
                nowEpochSeconds = 1_900_000_000L
            )
            fail("Replayed QR must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected: the nonce was already consumed by the first pairing.
        }
        assertEquals("Replay must not receive a protocol ACK", 0, response.size())
        assertTrue(consumed.get())
    }

    @Test
    fun concurrentValidConnectionsCanConsumeSingleQrNonceOnlyOnce() {
        val consumed = AtomicBoolean(false)
        val limiter = TransferAdmission.PinAttemptLimiter()
        val ready = java.util.concurrent.CountDownLatch(2)
        val start = java.util.concurrent.CountDownLatch(1)
        val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val attempts = (0 until 2).map {
                executor.submit<Pair<Boolean, Int>> {
                    val request = java.io.ByteArrayOutputStream()
                    DataOutputStream(request).use { output ->
                        output.writeInt(0x58464731)
                        output.writeUTF("fresh-qr-nonce")
                        output.writeUTF("123456")
                        TransferProtocol.writeVersionedHeader(output, 1, maxFiles = 100)
                    }
                    val response = java.io.ByteArrayOutputStream()
                    ready.countDown()
                    check(start.await(3, java.util.concurrent.TimeUnit.SECONDS))
                    try {
                        TransferAdmission.authenticate(
                            DataInputStream(java.io.ByteArrayInputStream(request.toByteArray())),
                            DataOutputStream(response),
                            "123456",
                            limiter,
                            "fresh-qr-nonce",
                            2_000_000_000L,
                            consumed,
                            100,
                            nowEpochSeconds = 1_900_000_000L
                        )
                        true to response.size()
                    } catch (_: IllegalArgumentException) {
                        false to response.size()
                    }
                }
            }
            assertTrue("Both peers should be ready",
                ready.await(3, java.util.concurrent.TimeUnit.SECONDS))
            start.countDown()
            val results = attempts.map { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals("Exactly one peer may consume the QR nonce", 1, results.count { it.first })
            assertEquals("Exactly one peer must be rejected", 1, results.count { !it.first })
            assertEquals("Only the winning peer receives a protocol ACK", 1,
                results.count { it.second == 1 })
            assertEquals("Nonce remains consumed after the winning admission", true, consumed.get())
        } finally {
            start.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun acceptsLegacyHeaderWithoutSendingVersionedAcknowledgement() {
        val bytes = java.io.ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeInt(0x58464731)
            output.writeUTF("")
            output.writeUTF("123456")
            output.writeInt(2)
        }
        val response = java.io.ByteArrayOutputStream()
        val header = TransferAdmission.authenticate(
            DataInputStream(java.io.ByteArrayInputStream(bytes.toByteArray())),
            DataOutputStream(response),
            "123456",
            TransferAdmission.PinAttemptLimiter(),
            null,
            null,
            AtomicBoolean(false),
            100
        )
        assertTrue(header.isLegacy)
        assertEquals(2, header.fileCount)
        assertEquals("Legacy peers do not receive a v2 ACK", 0, response.size())
    }
}
