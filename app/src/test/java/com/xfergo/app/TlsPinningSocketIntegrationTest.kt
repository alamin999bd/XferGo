package com.xfergo.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.fail
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TlsPinningSocketIntegrationTest {
    private data class TestIdentity(
        val keyPair: KeyPair,
        val certificate: X509Certificate
    )

    private fun createIdentity(): TestIdentity {
        val generator = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val pair = generator.generateKeyPair()
        val subject = X500Name("CN=XferGo TLS Integration Test")
        val now = System.currentTimeMillis()
        val builder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger(160, SecureRandom()).abs().add(BigInteger.ONE),
            Date(now - 60_000L),
            Date(now + 60L * 60L * 1000L),
            subject,
            pair.public
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(pair.private)
        val certificate = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        certificate.checkValidity()
        certificate.verify(pair.public)
        return TestIdentity(pair, certificate)
    }

    private fun serverContext(identity: TestIdentity): SSLContext {
        val password = "test-only-password".toCharArray()
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            load(null, password)
            setKeyEntry("xfergo-test", identity.keyPair.private, password, arrayOf(identity.certificate))
        }
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, password)
        }
        return SSLContext.getInstance("TLS").apply {
            init(keyManagers.keyManagers, null, SecureRandom())
        }
    }

    private fun runLoopbackHandshake(expectedFingerprint: String): String {
        val identity = createIdentity()
        val server = serverContext(identity)
        val listener = server.serverSocketFactory.createServerSocket(
            0, 1, InetAddress.getByName("127.0.0.1")
        ) as SSLServerSocket
        val serverFailure = AtomicReference<Throwable?>(null)
        val thread = Thread {
            try {
                listener.accept().use { rawSocket ->
                    val socket = rawSocket as SSLSocket
                    socket.startHandshake()
                    socket.getOutputStream().write("TLS_PIN_OK".toByteArray(Charsets.US_ASCII))
                    socket.getOutputStream().flush()
                }
            } catch (error: Throwable) {
                serverFailure.set(error)
            } finally {
                runCatching { listener.close() }
            }
        }
        thread.start()
        try {
            val clientContext = TlsIdentity.pinnedClientContext(expectedFingerprint)
            clientContext.socketFactory.createSocket("127.0.0.1", listener.localPort).use { socket ->
                (socket as SSLSocket).startHandshake()
                val result = socket.getInputStream().readNBytes(10).toString(Charsets.US_ASCII)
                thread.join(5_000L)
                assertTrue("TLS server thread timed out", !thread.isAlive)
                assertEquals(null, serverFailure.get())
                return result
            }
        } finally {
            runCatching { listener.close() }
            thread.join(5_000L)
        }
    }

    @Test
    fun pinnedFingerprintCompletesRealTlsLoopbackHandshake() {
        val identity = createIdentity()
        val fingerprint = TlsIdentity.fingerprint(identity.certificate)
        // Build a fresh matching server identity for the actual socket handshake.
        val result = runLoopbackHandshakeWithIdentity(fingerprint, identity)
        assertEquals("TLS_PIN_OK", result)
    }

    @Test
    fun mismatchedFingerprintFailsBeforeApplicationProtocolData() {
        val identity = createIdentity()
        val wrongFingerprint = TlsIdentity.fingerprint(createIdentity().certificate)
        val listener = serverContext(identity).serverSocketFactory.createServerSocket(
            0, 1, InetAddress.getByName("127.0.0.1")
        ) as SSLServerSocket
        val serverFailure = AtomicReference<Throwable?>(null)
        val thread = Thread {
            try {
                listener.accept().use { (it as SSLSocket).startHandshake() }
            } catch (error: Throwable) {
                serverFailure.set(error)
            } finally {
                runCatching { listener.close() }
            }
        }
        thread.start()
        try {
            val socket = TlsIdentity.pinnedClientContext(wrongFingerprint)
                .socketFactory.createSocket("127.0.0.1", listener.localPort) as SSLSocket
            var rejected = false
            try {
                socket.startHandshake()
            } catch (_: SSLHandshakeException) {
                rejected = true
            } finally {
                runCatching { socket.close() }
            }
            assertTrue("A different receiver certificate must be rejected", rejected)
            thread.join(5_000L)
            assertTrue("TLS server thread timed out", !thread.isAlive)
            assertNotNull(serverFailure.get())
        } finally {
            runCatching { listener.close() }
            thread.join(5_000L)
        }
    }

    private fun runLoopbackHandshakeWithIdentity(
        expectedFingerprint: String,
        identity: TestIdentity
    ): String {
        val listener = serverContext(identity).serverSocketFactory.createServerSocket(
            0, 1, InetAddress.getByName("127.0.0.1")
        ) as SSLServerSocket
        val serverFailure = AtomicReference<Throwable?>(null)
        val thread = Thread {
            try {
                listener.accept().use { rawSocket ->
                    val socket = rawSocket as SSLSocket
                    socket.startHandshake()
                    socket.getOutputStream().write("TLS_PIN_OK".toByteArray(Charsets.US_ASCII))
                    socket.getOutputStream().flush()
                }
            } catch (error: Throwable) {
                serverFailure.set(error)
            } finally {
                runCatching { listener.close() }
            }
        }
        thread.start()
        try {
            TlsIdentity.pinnedClientContext(expectedFingerprint).socketFactory
                .createSocket("127.0.0.1", listener.localPort).use { raw ->
                    val socket = raw as SSLSocket
                    socket.startHandshake()
                    val bytes = socket.getInputStream().readNBytes(10)
                    thread.join(5_000L)
                    assertTrue("TLS server thread timed out", !thread.isAlive)
                    assertEquals(null, serverFailure.get())
                    return bytes.toString(Charsets.US_ASCII)
                }
        } finally {
            runCatching { listener.close() }
            thread.join(5_000L)
        }
    }

    private fun runTlsPinPinAndApprovalExchange(receiverAccepts: Boolean): Boolean {
        val identity = createIdentity()
        val fingerprint = TlsIdentity.fingerprint(identity.certificate)
        val listener = serverContext(identity).serverSocketFactory.createServerSocket(
            0, 1, InetAddress.getByName("127.0.0.1")
        ) as SSLServerSocket
        val serverFailure = AtomicReference<Throwable?>(null)
        val serverPhase = AtomicReference("waiting for accept")
        val receivedPayload = AtomicReference<ByteArray?>(null)
        val thread = Thread {
            try {
                listener.accept().use { raw ->
                    val socket = raw as SSLSocket
                    socket.soTimeout = 15_000
                    serverPhase.set("TLS handshake")
                    socket.startHandshake()
                    serverPhase.set("reading authenticated header")
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    val header = TransferAdmission.authenticate(
                        input, output, "123456",
                        TransferAdmission.PinAttemptLimiter(),
                        null, null, AtomicBoolean(false), 100
                    )
                    serverPhase.set("reading file metadata")
                    check(header.fileCount == 1)
                    val fileName = input.readUTF()
                    val fileSize = input.readLong()
                    check(fileName == "approval-test.bin" && fileSize == 3L)
                    serverPhase.set("waiting for receiver decision")
                    val gate = ReceiverApprovalGate()
                    // This represents the receiver UI callback completing its one-shot decision.
                    gate.approve(receiverAccepts)
                    val accepted = gate.await(1, java.util.concurrent.TimeUnit.SECONDS)
                    output.writeBoolean(accepted)
                    output.flush()
                    serverPhase.set(if (accepted) "reading approved payload" else "closing declined transfer")
                    if (accepted) {
                        val bytes = ByteArray(fileSize.toInt())
                        input.readFully(bytes)
                        receivedPayload.set(bytes)
                        check(bytes.contentEquals(byteArrayOf(0x41, 0x42, 0x43)))
                    }
                }
            } catch (error: Throwable) {
                serverFailure.set(error)
            } finally {
                runCatching { listener.close() }
            }
        }
        thread.start()
        try {
            TlsIdentity.pinnedClientContext(fingerprint).socketFactory
                .createSocket("127.0.0.1", listener.localPort).use { raw ->
                    val socket = raw as SSLSocket
                    socket.soTimeout = 15_000
                    socket.startHandshake()
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    output.writeInt(0x58464731)
                    output.writeUTF("")
                    output.writeUTF("123456")
                    TransferProtocol.writeVersionedHeader(output, 1, maxFiles = 100)
                    output.flush()
                    assertEquals(TransferProtocol.VERSIONED_HEADER_ACK, input.readUnsignedByte())
                    output.writeUTF("approval-test.bin")
                    output.writeLong(3L)
                    output.flush()
                    val accepted = input.readBoolean()
                    if (accepted) {
                        output.write(byteArrayOf(0x41, 0x42, 0x43))
                        output.flush()
                    }
                    // Close the client first so the TLS close_notify exchange cannot deadlock
                    // against the server thread while the test waits for it to finish.
                    socket.close()
                    thread.join(10_000L)
                    assertTrue("Combined TLS/PIN/approval server timed out at " + serverPhase.get() + "; stack=" + thread.stackTrace.joinToString(" <- "), !thread.isAlive)
                    assertEquals(null, serverFailure.get())
                    if (accepted) {
                        assertTrue(receivedPayload.get()?.contentEquals(byteArrayOf(0x41, 0x42, 0x43)) == true)
                    } else {
                        assertEquals(null, receivedPayload.get())
                    }
                    return accepted
                }
        } finally {
            runCatching { listener.close() }
            thread.join(5_000L)
        }
    }

    @Test
    fun tlsPinnedPinAuthenticatedReceiverApprovalAllowsPayload() {
        assertTrue(runTlsPinPinAndApprovalExchange(receiverAccepts = true))
    }

    @Test
    fun tlsPinnedPinAuthenticatedReceiverDeclineSendsNoPayload() {
        assertTrue(!runTlsPinPinAndApprovalExchange(receiverAccepts = false))
    }

    @Test
    fun pinnedTlsPinApprovalAndResumeHandshakeContinueFromDurableCheckpoint() {
        val root = java.nio.file.Files.createTempDirectory("xfergo-secure-resume").toFile()
        val received = java.io.File(root, "Received").apply { mkdirs() }
        val metadata = java.io.File(root, "resume-metadata").apply { mkdirs() }
        val store = ResumeManifestStore(metadata)
        val identity = createIdentity()
        val fingerprint = TlsIdentity.fingerprint(identity.certificate)
        val transferId = java.util.UUID.randomUUID().toString()
        val source = ByteArray(900) { index -> (index % 239).toByte() }
        val sourceHash = java.security.MessageDigest.getInstance("SHA-256").digest(source)
            .joinToString("") { "%02x".format(it) }
        val request = ResumeHandshake.Request(
            transferId,
            fingerprint,
            listOf(ResumeHandshake.FileIdentity(0, "secure-resume.bin", source.size.toLong(), sourceHash))
        )
        val firstChunkSize = 400
        val listener = serverContext(identity).serverSocketFactory.createServerSocket(
            0, 2, InetAddress.getByName("127.0.0.1")
        ) as SSLServerSocket
        val failure = AtomicReference<Throwable?>(null)
        val serverPhase = AtomicReference("waiting for first secure connection")

        val receiverThread = Thread {
            try {
                repeat(2) { connectionIndex ->
                    listener.accept().use { raw ->
                        val socket = raw as SSLSocket
                        socket.soTimeout = 15_000
                        serverPhase.set("TLS handshake #$connectionIndex")
                        socket.startHandshake()
                        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                        val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                        val header = TransferAdmission.authenticate(
                            input, output, "123456",
                            TransferAdmission.PinAttemptLimiter(),
                            null, null, AtomicBoolean(false), 100
                        )
                        check(header.fileCount == 1)
                        check(header.capabilities and TransferProtocol.RESUME_HANDSHAKE_CAPABILITY != 0)
                        val receivedTransferId = input.readUTF()
                        check(receivedTransferId == transferId)
                        check(input.readUTF() == "secure-resume.bin")
                        check(input.readLong() == source.size.toLong())

                        val approval = ReceiverApprovalGate()
                        approval.approve(true)
                        output.writeBoolean(approval.await(2, java.util.concurrent.TimeUnit.SECONDS))
                        output.flush()

                        val receivedRequest = ResumeHandshake.readRequest(input)
                        check(receivedRequest == request)
                        val coordinator = ReceiverResumeCoordinator(received, store, fingerprint)
                        val inspection = coordinator.inspect(receivedRequest)
                        if (connectionIndex == 0) {
                            check(inspection.response.decision == ResumeHandshake.Decision.START_NEW)
                            ResumeHandshake.writeResponse(output, inspection.response, receivedRequest)
                            val partialName = ".xfergo-$transferId.part"
                            val partial = java.io.File(received, partialName)
                            check(partial.createNewFile())
                            val manifest = ResumeManifest(
                                transferId, 0, "secure-resume.bin", source.size.toLong(), 0L,
                                fingerprint, partialName, System.currentTimeMillis(), sourceHash
                            )
                            store.save(manifest)
                            val writer = DurableChunkWriter(partial, store, manifest)
                            val firstFrame = TransferChunkFrame.read(input)
                            check(firstFrame.offset == 0L && firstFrame.fileIndex == 0)
                            check(firstFrame.bytes.size == firstChunkSize)
                            writer.append(0L, firstFrame.bytes)
                            serverPhase.set("first durable chunk committed")
                        } else {
                            check(inspection.response.decision == ResumeHandshake.Decision.RESUME)
                            check(inspection.response.offset == firstChunkSize.toLong())
                            ResumeHandshake.writeResponse(output, inspection.response, receivedRequest)
                            val manifest = inspection.manifest ?: error("Resume manifest missing")
                            val partial = inspection.partialFile ?: error("Resume partial file missing")
                            val writer = DurableChunkWriter(partial, store, manifest)
                            writer.recoverAndVerify()
                            val nextFrame = TransferChunkFrame.read(input)
                            check(nextFrame.offset == firstChunkSize.toLong())
                            check(nextFrame.fileIndex == 0)
                            writer.append(nextFrame.offset, nextFrame.bytes)
                            val senderDigest = ByteArray(32)
                            input.readFully(senderDigest)
                            val actualDigest = java.security.MessageDigest.getInstance("SHA-256")
                                .digest(partial.readBytes())
                            check(java.security.MessageDigest.isEqual(senderDigest, actualDigest))
                            check(java.security.MessageDigest.isEqual(
                                java.security.MessageDigest.getInstance("SHA-256").digest(source),
                                actualDigest
                            ))
                            val finalFile = java.io.File(received, "secure-resume.bin")
                            check(partial.renameTo(finalFile))
                            val latest = store.load(transferId) ?: error("Completed manifest missing")
                            store.save(latest.copy(
                                committedOffset = source.size.toLong(),
                                updatedAtMillis = System.currentTimeMillis(),
                                completed = true,
                                completedFileName = finalFile.name
                            ))
                            serverPhase.set("resumed file verified and finalized")
                        }
                    }
                }
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                runCatching { listener.close() }
            }
        }
        receiverThread.start()

        fun connectAndAuthenticate(sendFirstChunk: Boolean) {
            TlsIdentity.pinnedClientContext(fingerprint).socketFactory
                .createSocket("127.0.0.1", listener.localPort).use { raw ->
                    val socket = raw as SSLSocket
                    socket.soTimeout = 15_000
                    socket.startHandshake()
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    output.writeInt(0x58464731)
                    output.writeUTF("")
                    output.writeUTF("123456")
                    TransferProtocol.writeVersionedHeader(
                        output, 1,
                        TransferProtocol.CHUNKED_TRANSFER_CAPABILITY or
                            TransferProtocol.RESUME_HANDSHAKE_CAPABILITY,
                        maxFiles = 100
                    )
                    output.flush()
                    assertEquals(TransferProtocol.VERSIONED_HEADER_ACK, input.readUnsignedByte())
                    output.writeUTF(transferId)
                    output.writeUTF("secure-resume.bin")
                    output.writeLong(source.size.toLong())
                    output.flush()
                    assertTrue(input.readBoolean())
                    ResumeHandshake.writeRequest(output, request)
                    val response = ResumeHandshake.readResponse(input, request)
                    if (sendFirstChunk) {
                        assertEquals(ResumeHandshake.Decision.START_NEW, response.decision)
                        TransferChunkFrame.write(output, TransferChunkFrame.Frame(
                            transferId, 0, 0L, source.copyOfRange(0, firstChunkSize)
                        ))
                    } else {
                        assertEquals(ResumeHandshake.Decision.RESUME, response.decision)
                        assertEquals(firstChunkSize.toLong(), response.offset)
                        TransferChunkFrame.write(output, TransferChunkFrame.Frame(
                            transferId, 0, firstChunkSize.toLong(),
                            source.copyOfRange(firstChunkSize, source.size)
                        ))
                        output.write(java.security.MessageDigest.getInstance("SHA-256").digest(source))
                    }
                    output.flush()
                }
        }

        connectAndAuthenticate(sendFirstChunk = true)
        connectAndAuthenticate(sendFirstChunk = false)
        receiverThread.join(15_000L)
        assertTrue(
            "Secure resume receiver timed out at " + serverPhase.get() + "; stack=" +
                receiverThread.stackTrace.joinToString(" <- "),
            !receiverThread.isAlive
        )
        failure.get()?.let { throw AssertionError("Secure resume socket test failed", it) }
        val finalFile = java.io.File(received, "secure-resume.bin")
        assertTrue(finalFile.isFile)
        assertArrayEquals(source, finalFile.readBytes())
        assertTrue(store.load(transferId)?.completed == true)
        root.deleteRecursively()
    }

    @Test
    fun legacyPeerFallbackReconnectsWithSamePinnedCertificateAndWithoutQrNonce() {
        val identity = createIdentity()
        val fingerprint = TlsIdentity.fingerprint(identity.certificate)
        val listener = serverContext(identity).serverSocketFactory.createServerSocket(
            0, 2, InetAddress.getByName("127.0.0.1")
        ) as SSLServerSocket
        val serverFailure = AtomicReference<Throwable?>(null)
        val receivedNonce = AtomicReference<String?>(null)
        val thread = Thread {
            try {
                listener.accept().use { raw ->
                    val socket = raw as SSLSocket
                    socket.soTimeout = 10_000
                    socket.startHandshake()
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    check(input.readInt() == 0x58464731)
                    receivedNonce.set(input.readUTF())
                    check(input.readUTF() == "123456")
                    val firstHeader = TransferProtocol.readHeader(input, 100)
                    check(!firstHeader.isLegacy)
                    // Simulate an older receiver closing when it cannot parse the v2 marker.
                }
                listener.accept().use { raw ->
                    val socket = raw as SSLSocket
                    socket.soTimeout = 10_000
                    socket.startHandshake()
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    check(input.readInt() == 0x58464731)
                    val retryNonce = input.readUTF()
                    check(retryNonce.isEmpty())
                    check(input.readUTF() == "123456")
                    val legacyHeader = TransferProtocol.readHeader(input, 100)
                    check(legacyHeader.isLegacy && legacyHeader.fileCount == 1)
                    check(input.readUTF() == "legacy-fallback.bin")
                    check(input.readLong() == 1L)
                    output.writeBoolean(true)
                    output.flush()
                    check(input.readUnsignedByte() == 0x7F)
                }
            } catch (error: Throwable) {
                serverFailure.set(error)
            } finally {
                runCatching { listener.close() }
            }
        }
        thread.start()

        fun openPinned(): SSLSocket {
            val socket = TlsIdentity.pinnedClientContext(fingerprint).socketFactory
                .createSocket("127.0.0.1", listener.localPort) as SSLSocket
            socket.soTimeout = 10_000
            socket.startHandshake()
            return socket
        }

        val negotiated = SenderProtocolNegotiator.negotiate(
            initialSocket = openPinned(),
            fileCount = 1,
            pin = "123456",
            pairingNonce = "single-use-qr-nonce",
            reconnectPinned = ::openPinned,
            checkActive = {}
        )
        assertFalse(negotiated.useChunkedProtocol)
        negotiated.socket.use { socket ->
            negotiated.output.writeUTF("legacy-fallback.bin")
            negotiated.output.writeLong(1L)
            negotiated.output.flush()
            assertTrue(negotiated.input.readBoolean())
            negotiated.output.writeByte(0x7F)
            negotiated.output.flush()
        }
        thread.join(10_000L)
        assertTrue("Legacy fallback receiver timed out", !thread.isAlive)
        assertEquals("single-use-qr-nonce", receivedNonce.get())
        assertEquals(null, serverFailure.get())
        listener.close()
    }

    @Test
    fun tlsIdentityValidityCheckRejectsNotYetValidAndExpiredCertificates() {
        val certificate = createIdentity().certificate
        assertTrue(TlsIdentity.isCertificateValidAt(certificate, certificate.notBefore.time))
        assertFalse(TlsIdentity.isCertificateValidAt(certificate, certificate.notBefore.time - 1L))
        assertFalse(TlsIdentity.isCertificateValidAt(certificate, certificate.notAfter.time))
    }

    @Test
    fun invalidVersionedAcknowledgementDoesNotTriggerLegacyDowngrade() {
        val identity = createIdentity()
        val fingerprint = TlsIdentity.fingerprint(identity.certificate)
        val listener = serverContext(identity).serverSocketFactory.createServerSocket(
            0, 1, InetAddress.getByName("127.0.0.1")
        ) as SSLServerSocket
        val serverFailure = AtomicReference<Throwable?>(null)
        val thread = Thread {
            try {
                listener.accept().use { raw ->
                    val socket = raw as SSLSocket
                    socket.startHandshake()
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    check(input.readInt() == 0x58464731)
                    input.readUTF()
                    input.readUTF()
                    val header = TransferProtocol.readHeader(input, 100)
                    check(!header.isLegacy)
                    output.writeByte(0x00)
                    output.flush()
                }
            } catch (error: Throwable) {
                serverFailure.set(error)
            } finally {
                runCatching { listener.close() }
            }
        }
        thread.start()
        val initial = TlsIdentity.pinnedClientContext(fingerprint).socketFactory
            .createSocket("127.0.0.1", listener.localPort) as SSLSocket
        initial.startHandshake()
        var reconnectCalled = false
        try {
            SenderProtocolNegotiator.negotiate(
                initial, 1, "123456", null,
                reconnectPinned = {
                    reconnectCalled = true
                    throw AssertionError("Invalid ACK must never downgrade")
                },
                checkActive = {}
            )
            fail("Invalid protocol ACK must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected: only pre-ACK EOF permits the legacy fallback.
        } finally {
            runCatching { initial.close() }
        }
        thread.join(10_000L)
        assertFalse(thread.isAlive)
        assertFalse(reconnectCalled)
        assertEquals(null, serverFailure.get())
        listener.close()
    }

    @Test
    fun twoPinnedTlsSendersCompleteIndependentVerifiedTransfersConcurrently() {
        val identity = createIdentity()
        val fingerprint = TlsIdentity.fingerprint(identity.certificate)
        val listener = serverContext(identity).serverSocketFactory.createServerSocket(
            0, 2, InetAddress.getByName("127.0.0.1")
        ) as SSLServerSocket
        val registry = ReceiverSessionRegistry()
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        val accepted = java.util.concurrent.CountDownLatch(2)
        val finished = java.util.concurrent.CountDownLatch(2)
        val received = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        val failure = AtomicReference<Throwable?>(null)
        val acceptor = Thread {
            try {
                repeat(2) {
                    val socket = listener.accept() as SSLSocket
                    val dispatched = dispatchAcceptedReceiverSocket(socket, registry, workers) { peer, session ->
                        try {
                            peer.soTimeout = 15_000
                            (peer as SSLSocket).startHandshake()
                            val input = DataInputStream(BufferedInputStream(peer.inputStream))
                            val output = DataOutputStream(BufferedOutputStream(peer.outputStream))
                            val header = TransferAdmission.authenticate(
                                input, output, "123456",
                                TransferAdmission.PinAttemptLimiter(),
                                null, null, AtomicBoolean(false), 100
                            )
                            check(header.fileCount == 1)
                            val name = input.readUTF()
                            val size = input.readLong()
                            check(name in setOf("peer-a.bin", "peer-b.bin"))
                            check(size in 1..1_000_000)
                            val approval = ReceiverApprovalGate()
                            approval.approve(true)
                            output.writeBoolean(approval.await(2, java.util.concurrent.TimeUnit.SECONDS))
                            output.flush()
                            val payload = ByteArray(size.toInt())
                            input.readFully(payload)
                            val senderDigest = ByteArray(32)
                            input.readFully(senderDigest)
                            val actual = java.security.MessageDigest.getInstance("SHA-256").digest(payload)
                            check(java.security.MessageDigest.isEqual(senderDigest, actual))
                            check(received.putIfAbsent(name, payload) == null)
                        } catch (error: Throwable) {
                            if (!session.isCancelled()) failure.compareAndSet(null, error)
                        } finally {
                            finished.countDown()
                        }
                    }
                    check(dispatched) { "Concurrent session capacity exhausted or worker rejected" }
                    accepted.countDown()
                }
            } catch (error: Throwable) {
                failure.compareAndSet(null, error)
            }
        }.apply { isDaemon = true; start() }

        val payloads = mapOf(
            "peer-a.bin" to ByteArray(256_123) { (it % 251).toByte() },
            "peer-b.bin" to ByteArray(311_777) { ((it * 7) % 253).toByte() }
        )
        val start = java.util.concurrent.CountDownLatch(1)
        val senders = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val futures = payloads.map { (name, payload) ->
                senders.submit {
                    start.await()
                    TlsIdentity.pinnedClientContext(fingerprint).socketFactory
                        .createSocket("127.0.0.1", listener.localPort).use { raw ->
                            val socket = raw as SSLSocket
                            socket.soTimeout = 15_000
                            socket.startHandshake()
                            val input = DataInputStream(BufferedInputStream(socket.inputStream))
                            val output = DataOutputStream(BufferedOutputStream(socket.outputStream))
                            output.writeInt(0x58464731)
                            output.writeUTF("")
                            output.writeUTF("123456")
                            TransferProtocol.writeVersionedHeader(output, 1, maxFiles = 100)
                            output.flush()
                            assertEquals(TransferProtocol.VERSIONED_HEADER_ACK, input.readUnsignedByte())
                            output.writeUTF(name)
                            output.writeLong(payload.size.toLong())
                            output.flush()
                            assertTrue(input.readBoolean())
                            output.write(payload)
                            output.write(java.security.MessageDigest.getInstance("SHA-256").digest(payload))
                            output.flush()
                        }
                }
            }
            start.countDown()
            futures.forEach { it.get(25, java.util.concurrent.TimeUnit.SECONDS) }
            assertTrue("Receiver did not admit both TLS peers", accepted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("Concurrent TLS sessions did not finish", finished.await(20, java.util.concurrent.TimeUnit.SECONDS))
            failure.get()?.let { throw AssertionError("Concurrent TLS transfer failed", it) }
            assertEquals(2, received.size)
            payloads.forEach { (name, expected) ->
                assertArrayEquals("Integrity mismatch for $name", expected, received[name])
            }
        } finally {
            runCatching { listener.close() }
            registry.close()
            senders.shutdownNow()
            workers.shutdownNow()
            acceptor.join(5_000)
        }
    }


    @Test
    fun cancellingOnePinnedTlsTransferDoesNotInterruptOtherSender() {
        val identity = createIdentity()
        val fingerprint = TlsIdentity.fingerprint(identity.certificate)
        val listener = serverContext(identity).serverSocketFactory.createServerSocket(
            0, 2, InetAddress.getByName("127.0.0.1")
        ) as SSLServerSocket
        val registry = ReceiverSessionRegistry()
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        val ready = java.util.concurrent.CountDownLatch(2)
        val releaseSenders = java.util.concurrent.CountDownLatch(1)
        val finished = java.util.concurrent.CountDownLatch(2)
        val sessions = java.util.concurrent.ConcurrentHashMap<String, ReceiverSessionRegistry.Session>()
        val received = AtomicReference<ByteArray?>(null)
        val failure = AtomicReference<Throwable?>(null)
        val acceptor = Thread {
            try {
                repeat(2) {
                    val socket = listener.accept() as SSLSocket
                    val dispatched = dispatchAcceptedReceiverSocket(socket, registry, workers) { peer, session ->
                        try {
                            // The test deliberately holds both senders at a barrier for up to 50s.
                            // Keep the receiver read timeout beyond that barrier to avoid flaky resets.
                            peer.soTimeout = 60_000
                            (peer as SSLSocket).startHandshake()
                            val input = DataInputStream(BufferedInputStream(peer.inputStream))
                            val output = DataOutputStream(BufferedOutputStream(peer.outputStream))
                            val header = TransferAdmission.authenticate(
                                input, output, "123456",
                                TransferAdmission.PinAttemptLimiter(),
                                null, null, AtomicBoolean(false), 100
                            )
                            check(header.fileCount == 1)
                            val name = input.readUTF()
                            val size = input.readLong()
                            check(name in setOf("cancel-me.bin", "keep-going.bin"))
                            check(size == 128_000L)
                            sessions[name] = session
                            val approval = ReceiverApprovalGate()
                            approval.approve(true)
                            output.writeBoolean(approval.await(2, java.util.concurrent.TimeUnit.SECONDS))
                            output.flush()
                            ready.countDown()
                            val payload = ByteArray(size.toInt())
                            input.readFully(payload)
                            val digest = ByteArray(32)
                            input.readFully(digest)
                            val actual = java.security.MessageDigest.getInstance("SHA-256").digest(payload)
                            check(java.security.MessageDigest.isEqual(digest, actual))
                            if (name == "keep-going.bin") received.set(payload)
                            output.writeByte(0x5A)
                            output.flush()
                        } catch (error: Throwable) {
                            if (!session.isCancelled()) failure.compareAndSet(null, error)
                            ready.countDown()
                        } finally {
                            finished.countDown()
                        }
                    }
                    check(dispatched) { "Concurrent session capacity exhausted or worker rejected" }
                }
            } catch (error: Throwable) {
                failure.compareAndSet(null, error)
            }
        }.apply { isDaemon = true; start() }

        val payload = ByteArray(128_000) { (it * 13 % 251).toByte() }
        val senders = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val clients = listOf("cancel-me.bin", "keep-going.bin").map { name ->
                senders.submit<Boolean> {
                    TlsIdentity.pinnedClientContext(fingerprint).socketFactory
                        .createSocket("127.0.0.1", listener.localPort).use { raw ->
                            val socket = raw as SSLSocket
                            socket.soTimeout = 15_000
                            socket.startHandshake()
                            val input = DataInputStream(BufferedInputStream(socket.inputStream))
                            val output = DataOutputStream(BufferedOutputStream(socket.outputStream))
                            output.writeInt(0x58464731)
                            output.writeUTF("")
                            output.writeUTF("123456")
                            TransferProtocol.writeVersionedHeader(output, 1, maxFiles = 100)
                            output.flush()
                            assertEquals(TransferProtocol.VERSIONED_HEADER_ACK, input.readUnsignedByte())
                            output.writeUTF(name)
                            output.writeLong(payload.size.toLong())
                            output.flush()
                            assertTrue(input.readBoolean())
                            if (!releaseSenders.await(50, java.util.concurrent.TimeUnit.SECONDS)) {
                                error("Test did not release sender")
                            }
                            try {
                                output.write(payload)
                                output.write(java.security.MessageDigest.getInstance("SHA-256").digest(payload))
                                output.flush()
                                val completionAck = runCatching { input.readUnsignedByte() }.getOrNull()
                                if (completionAck == 0x5A) {
                                    true
                                } else if (name == "cancel-me.bin") {
                                    false
                                } else {
                                    error("Unaffected sender did not receive the verified completion ACK")
                                }
                            } catch (io: java.io.IOException) {
                                if (name == "cancel-me.bin") false else throw io
                            }
                        }
                }
            }
            assertTrue("Both TLS senders should reach the approved transfer state", ready.await(45, java.util.concurrent.TimeUnit.SECONDS))
            val cancelled = sessions["cancel-me.bin"] ?: error("Cancellable session not registered")
            assertTrue("First session should cancel independently", cancelled.cancel())
            releaseSenders.countDown()
            val outcomes = clients.map { it.get(60, java.util.concurrent.TimeUnit.SECONDS) }
            assertFalse("Cancelled sender must not complete its payload", outcomes[0])
            assertTrue("Unaffected sender must complete its payload", outcomes[1])
            assertTrue("Both receiver workers should finish", finished.await(30, java.util.concurrent.TimeUnit.SECONDS))
            failure.get()?.let { throw AssertionError("Concurrent cancellation affected receiver", it) }
            assertArrayEquals(payload, received.get())
        } finally {
            releaseSenders.countDown()
            runCatching { listener.close() }
            registry.close()
            senders.shutdownNow()
            workers.shutdownNow()
            acceptor.join(5_000)
        }
    }

    @Test
    fun concurrentWrongFingerprintPeerIsRejectedWithoutAffectingPinnedSender() {
        val identity = createIdentity()
        val fingerprint = TlsIdentity.fingerprint(identity.certificate)
        val wrongFingerprint = TlsIdentity.fingerprint(createIdentity().certificate)
        val listener = serverContext(identity).serverSocketFactory.createServerSocket(
            0, 2, InetAddress.getByName("127.0.0.1")
        ) as SSLServerSocket
        val registry = ReceiverSessionRegistry()
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        val accepted = java.util.concurrent.CountDownLatch(2)
        val finished = java.util.concurrent.CountDownLatch(2)
        val received = AtomicReference<ByteArray?>(null)
        val failure = AtomicReference<Throwable?>(null)
        val acceptor = Thread {
            try {
                repeat(2) {
                    val socket = listener.accept() as SSLSocket
                    val dispatched = dispatchAcceptedReceiverSocket(socket, registry, workers) { peer, session ->
                        var tlsHandshakeCompleted = false
                        try {
                            peer.soTimeout = 15_000
                            (peer as SSLSocket).startHandshake()
                            tlsHandshakeCompleted = true
                            val input = DataInputStream(BufferedInputStream(peer.inputStream))
                            val output = DataOutputStream(BufferedOutputStream(peer.outputStream))
                            val header = TransferAdmission.authenticate(
                                input, output, "123456",
                                TransferAdmission.PinAttemptLimiter(),
                                null, null, AtomicBoolean(false), 100
                            )
                            check(header.fileCount == 1)
                            val name = input.readUTF()
                            val size = input.readLong()
                            check(name == "trusted-peer.bin")
                            check(size in 1..1_000_000)
                            val approval = ReceiverApprovalGate()
                            approval.approve(true)
                            output.writeBoolean(approval.await(2, java.util.concurrent.TimeUnit.SECONDS))
                            output.flush()
                            val payload = ByteArray(size.toInt())
                            input.readFully(payload)
                            val senderDigest = ByteArray(32)
                            input.readFully(senderDigest)
                            val actual = java.security.MessageDigest.getInstance("SHA-256").digest(payload)
                            check(java.security.MessageDigest.isEqual(senderDigest, actual))
                            check(received.compareAndSet(null, payload))
                            output.writeByte(0x5A)
                            output.flush()
                        } catch (error: Throwable) {
                            // The sender-side pinning assertion is authoritative. Server-side
                            // TLS providers may report different SSLException subclasses or
                            // close without a deterministic rejection notification.
                            val rejectedDuringTls = !tlsHandshakeCompleted && error is java.io.IOException
                            if (!rejectedDuringTls && !session.isCancelled()) {
                                failure.compareAndSet(null, error)
                            }
                        } finally {
                            finished.countDown()
                        }
                    }
                    check(dispatched) { "Receiver could not dispatch one of the concurrent peers" }
                    accepted.countDown()
                }
            } catch (error: Throwable) {
                failure.compareAndSet(null, error)
            }
        }.apply { isDaemon = true; start() }

        val payload = ByteArray(287_321) { ((it * 13) % 251).toByte() }
        val senders = java.util.concurrent.Executors.newFixedThreadPool(2)
        val start = java.util.concurrent.CountDownLatch(1)
        try {
            val badSender = senders.submit<Boolean> {
                start.await()
                val socket = TlsIdentity.pinnedClientContext(wrongFingerprint)
                    .socketFactory.createSocket("127.0.0.1", listener.localPort) as SSLSocket
                try {
                    socket.soTimeout = 15_000
                    socket.startHandshake()
                    false
                } catch (_: SSLHandshakeException) {
                    true
                } finally {
                    runCatching { socket.close() }
                }
            }
            val trustedSender = senders.submit {
                start.await()
                TlsIdentity.pinnedClientContext(fingerprint).socketFactory
                    .createSocket("127.0.0.1", listener.localPort).use { raw ->
                        val socket = raw as SSLSocket
                        socket.soTimeout = 15_000
                        socket.startHandshake()
                        val input = DataInputStream(BufferedInputStream(socket.inputStream))
                        val output = DataOutputStream(BufferedOutputStream(socket.outputStream))
                        output.writeInt(0x58464731)
                        output.writeUTF("")
                        output.writeUTF("123456")
                        TransferProtocol.writeVersionedHeader(output, 1, maxFiles = 100)
                        output.flush()
                        assertEquals(TransferProtocol.VERSIONED_HEADER_ACK, input.readUnsignedByte())
                        output.writeUTF("trusted-peer.bin")
                        output.writeLong(payload.size.toLong())
                        output.flush()
                        assertTrue(input.readBoolean())
                        output.write(payload)
                        output.write(java.security.MessageDigest.getInstance("SHA-256").digest(payload))
                        output.flush()
                        assertEquals(0x5A, input.readUnsignedByte())
                    }
            }
            start.countDown()
            assertTrue("Bad-fingerprint sender was not rejected by TLS pinning", badSender.get(20, java.util.concurrent.TimeUnit.SECONDS))
            trustedSender.get(25, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue("Receiver did not dispatch both concurrent peers", accepted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("Both receiver workers did not finish", finished.await(15, java.util.concurrent.TimeUnit.SECONDS))
            failure.get()?.let { throw AssertionError("Bad-fingerprint peer affected receiver processing", it) }
            assertArrayEquals("Trusted peer payload must remain intact", payload, received.get())
        } finally {
            start.countDown()
            runCatching { listener.close() }
            registry.close()
            senders.shutdownNow()
            workers.shutdownNow()
            acceptor.join(5_000)
        }
    }

}
