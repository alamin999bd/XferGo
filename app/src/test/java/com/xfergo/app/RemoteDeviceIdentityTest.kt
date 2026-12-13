package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class RemoteDeviceIdentityTest {
    private fun testKeyPair() = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    @Test fun verifiesChallengeSignedByStableIdentityKey() {
        val pair = testKeyPair()
        val challenge = ByteArray(32) { it.toByte() }
        val signer = Signature.getInstance("SHA256withECDSA").apply {
            initSign(pair.private)
            update(challenge)
        }
        val publicKey = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(pair.public.encoded)
        val signature = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(signer.sign())

        assertTrue(RemoteDeviceIdentity.verifyChallenge(publicKey, challenge, signature))
    }

    @Test fun rejectsChangedChallengeAndSignature() {
        val pair = testKeyPair()
        val challenge = ByteArray(32) { (it + 1).toByte() }
        val signer = Signature.getInstance("SHA256withECDSA").apply {
            initSign(pair.private)
            update(challenge)
        }
        val publicKey = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(pair.public.encoded)
        val signature = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(signer.sign())

        val changed = challenge.clone().also { it[0] = (it[0] + 1).toByte() }
        assertFalse(RemoteDeviceIdentity.verifyChallenge(publicKey, changed, signature))
        assertFalse(RemoteDeviceIdentity.verifyChallenge(publicKey, challenge, "invalid"))
    }

    @Test fun rejectsShortChallengeAndOversizedEncodedValues() {
        assertFalse(RemoteDeviceIdentity.verifyChallenge("AA", ByteArray(8), "AA"))
        assertFalse(RemoteDeviceIdentity.verifyChallenge("A".repeat(1025), ByteArray(32), "AA"))
        assertFalse(RemoteDeviceIdentity.verifyChallenge("AA", ByteArray(32), "A".repeat(257)))
    }

    @Test fun fingerprintIsStableAndUsesSha256Hex() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val first = RemoteDeviceIdentity.fingerprint(bytes)
        assertEquals(first, RemoteDeviceIdentity.fingerprint(bytes))
        assertEquals(64, first.length)
        assertTrue(first.matches(Regex("[0-9a-f]{64}")))
    }
}
