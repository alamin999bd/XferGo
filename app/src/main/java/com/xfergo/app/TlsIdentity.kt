package com.xfergo.app

import android.content.Context
import android.security.KeyPairGeneratorSpec
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * Device-local TLS identity for XferGo LAN sessions.
 *
 * The private key is generated and retained by AndroidKeyStore. The peer must
 * pin the displayed SHA-256 certificate fingerprint before a TLS socket is used.
 * This class deliberately does not provide a trust-all fallback.
 */
object TlsIdentity {
    private const val KEY_ALIAS = "xfergo_lan_tls_identity"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val TLS_PROTOCOL = "TLS"

    @Synchronized
    fun ensureIdentity(context: Context): X509Certificate {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val now = System.currentTimeMillis()
        val existingCertificate = keyStore.getCertificate(KEY_ALIAS) as? X509Certificate
        val identityUsable = keyStore.isKeyEntry(KEY_ALIAS) &&
            existingCertificate != null &&
            isCertificateValidAt(existingCertificate, now)
        if (!identityUsable) {
            // Rotate an expired, not-yet-valid or incomplete identity before opening
            // the receiver socket. Peers will pin the newly displayed fingerprint.
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
            val spec = KeyPairGeneratorSpec.Builder(context.applicationContext)
                .setAlias(KEY_ALIAS)
                .setSubject(X500Principal("CN=XferGo LAN"))
                .setSerialNumber(BigInteger.valueOf(now))
                .setStartDate(Date(now - 60_000L))
                .setEndDate(Date(now + 365L * 24 * 60 * 60 * 1000))
                .setKeyType("RSA")
                .setKeySize(2048)
                .build()
            KeyPairGenerator.getInstance("RSA", KEYSTORE_PROVIDER).apply {
                initialize(spec)
                generateKeyPair()
            }
        }
        return keyStore.getCertificate(KEY_ALIAS) as? X509Certificate
            ?: error("XferGo TLS certificate is unavailable")
    }

    internal fun isCertificateValidAt(certificate: X509Certificate, nowMillis: Long): Boolean =
        nowMillis >= certificate.notBefore.time && nowMillis < certificate.notAfter.time

    fun fingerprint(certificate: X509Certificate): String =
        MessageDigest.getInstance("SHA-256")
            .digest(certificate.encoded)
            .joinToString(":") { byte -> "%02X".format(byte) }

    fun serverContext(context: Context): SSLContext {
        ensureIdentity(context)
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val keyManagers = KeyManagerFactory.getInstance(
            KeyManagerFactory.getDefaultAlgorithm()
        ).apply { init(keyStore, null) }
        return SSLContext.getInstance(TLS_PROTOCOL).apply {
            init(keyManagers.keyManagers, null, SecureRandom())
        }
    }

    fun pinnedClientContext(expectedFingerprint: String): SSLContext {
        require(expectedFingerprint.matches(Regex("(?i)([0-9a-f]{2}:){31}[0-9a-f]{2}"))) {
            "Invalid receiver certificate fingerprint"
        }
        val expected = expectedFingerprint.replace(":", "").uppercase()
        val trustManager = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                throw java.security.cert.CertificateException("Client certificates are not used")
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isEmpty()) {
                    throw java.security.cert.CertificateException("Missing receiver certificate")
                }
                val certificate = chain[0]
                certificate.checkValidity()
                val actual = fingerprint(certificate).replace(":", "")
                if (!MessageDigest.isEqual(
                        actual.toByteArray(Charsets.US_ASCII),
                        expected.toByteArray(Charsets.US_ASCII)
                    )
                ) {
                    throw java.security.cert.CertificateException("Receiver fingerprint does not match")
                }
            }
        }
        return SSLContext.getInstance(TLS_PROTOCOL).apply {
            init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        }
    }
}
