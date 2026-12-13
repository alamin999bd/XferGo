package com.xfergo.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Stable per-install identity for remote resume authorization.
 *
 * Unlike a WebRTC DTLS certificate, this Android Keystore key survives new
 * PeerConnections and process restarts. The public key is safe to exchange;
 * the private key never leaves Android Keystore.
 */
internal object RemoteDeviceIdentity {
    private const val KEY_ALIAS = "xfergo_remote_device_identity_v1"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
    private const val MAX_CHALLENGE_BYTES = 256
    private const val MAX_PUBLIC_KEY_CHARS = 1024
    private const val MAX_SIGNATURE_CHARS = 256

    data class Identity(
        val publicKeyBase64: String,
        val fingerprint: String
    )

    @Synchronized
    fun getOrCreate(context: Context): Identity {
        val store = java.security.KeyStore.getInstance(KEYSTORE).apply { load(null) }
        if (!store.containsAlias(KEY_ALIAS)) {
            val generator = KeyPairGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_EC, KEYSTORE
            )
            generator.initialize(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
                )
                    .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build()
            )
            generator.generateKeyPair()
        }
        val certificate = store.getCertificate(KEY_ALIAS)
            ?: error("Remote device identity certificate is unavailable")
        val publicKey = certificate.publicKey
        require(publicKey is ECPublicKey) { "Stored remote device identity has an invalid key type" }
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(publicKey.encoded)
        return Identity(encoded, fingerprint(publicKey.encoded))
    }

    fun signChallenge(challenge: ByteArray): String {
        require(challenge.size in 32..MAX_CHALLENGE_BYTES) { "Invalid remote identity challenge" }
        val store = java.security.KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val privateKey = store.getKey(KEY_ALIAS, null) as? java.security.PrivateKey
            ?: error("Remote device identity is not initialized")
        val signer = Signature.getInstance(SIGNATURE_ALGORITHM)
        signer.initSign(privateKey)
        signer.update(challenge)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign())
    }

    fun verifyChallenge(publicKeyBase64: String, challenge: ByteArray, signatureBase64: String): Boolean {
        if (publicKeyBase64.length !in 1..MAX_PUBLIC_KEY_CHARS ||
            signatureBase64.length !in 1..MAX_SIGNATURE_CHARS ||
            challenge.size !in 32..MAX_CHALLENGE_BYTES
        ) return false
        return runCatching {
            val keyBytes = Base64.getUrlDecoder().decode(publicKeyBase64)
            val signatureBytes = Base64.getUrlDecoder().decode(signatureBase64)
            require(keyBytes.size <= 512 && signatureBytes.size <= 128)
            val publicKey = KeyFactory.getInstance("EC")
                .generatePublic(X509EncodedKeySpec(keyBytes))
            require(publicKey is ECPublicKey && publicKey.params.curve.field.fieldSize == 256 &&
                publicKey.params.order.bitLength() == 256) { "Remote identity key must use P-256" }
            val verifier = Signature.getInstance(SIGNATURE_ALGORITHM)
            verifier.initVerify(publicKey)
            verifier.update(challenge)
            verifier.verify(signatureBytes)
        }.getOrDefault(false)
    }

    fun fingerprint(encodedPublicKey: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(encodedPublicKey)
            .joinToString("") { "%02x".format(it) }
}
