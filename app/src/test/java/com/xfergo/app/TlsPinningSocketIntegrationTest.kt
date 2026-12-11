package com.xfergo.app

import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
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
}
