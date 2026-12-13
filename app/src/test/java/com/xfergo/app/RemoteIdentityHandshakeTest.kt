package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class RemoteIdentityHandshakeTest {
    private fun keyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

    private fun identity(pair: KeyPair): RemoteDeviceIdentity.Identity =
        RemoteDeviceIdentity.Identity(
            Base64.getUrlEncoder().withoutPadding().encodeToString(pair.public.encoded),
            RemoteDeviceIdentity.fingerprint(pair.public.encoded)
        )

    private fun signer(pair: KeyPair): (ByteArray) -> String = { challenge ->
        val signature = Signature.getInstance("SHA256withECDSA").apply {
            initSign(pair.private)
            update(challenge)
        }.sign()
        Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
    }

    @Test fun bothPeersAuthenticateStableKeysWithMutualProof() {
        val hostPair = keyPair()
        val guestPair = keyPair()
        val hostOut = mutableListOf<ByteArray>()
        val guestOut = mutableListOf<ByteArray>()
        var hostPeer: String? = null
        var guestPeer: String? = null
        val host = RemoteIdentityHandshake(
            RemoteIdentityHandshake.Role.HOST, identity(hostPair), signer(hostPair),
            { hostOut += it; true }, { hostPeer = it }
        )
        val guest = RemoteIdentityHandshake(
            RemoteIdentityHandshake.Role.GUEST, identity(guestPair), signer(guestPair),
            { guestOut += it; true }, { guestPeer = it }
        )

        host.start()
        guest.start()
        assertTrue(guest.consume(hostOut.removeAt(0)))
        assertTrue(host.consume(guestOut.removeAt(0)))
        assertEquals(1, hostOut.size)
        assertEquals(1, guestOut.size)
        assertTrue(guest.consume(hostOut.removeAt(0)))
        assertTrue(host.consume(guestOut.removeAt(0)))

        assertTrue(host.isAuthenticated())
        assertTrue(guest.isAuthenticated())
        assertEquals(guestPair.public.encoded.let(RemoteDeviceIdentity::fingerprint), hostPeer)
        assertEquals(hostPair.public.encoded.let(RemoteDeviceIdentity::fingerprint), guestPeer)
    }

    @Test fun rejectsTamperedIdentityProof() {
        val hostPair = keyPair()
        val guestPair = keyPair()
        val hostOut = mutableListOf<ByteArray>()
        val guestOut = mutableListOf<ByteArray>()
        val host = RemoteIdentityHandshake(
            RemoteIdentityHandshake.Role.HOST, identity(hostPair), signer(hostPair),
            { hostOut += it; true }, {}
        )
        val guest = RemoteIdentityHandshake(
            RemoteIdentityHandshake.Role.GUEST, identity(guestPair), signer(guestPair),
            { guestOut += it; true }, {}
        )
        host.start()
        guest.start()
        guest.consume(hostOut.removeAt(0))
        host.consume(guestOut.removeAt(0))
        val proof = RemoteControlFrame.decode(hostOut.removeAt(0))
        val altered = proof.payload.clone().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        val tampered = RemoteControlFrame.encode(proof.copy(payload = altered))
        try {
            guest.consume(tampered)
            fail("Tampered proof must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected: proof verification rejects altered bytes.
        }
        assertFalse(guest.isAuthenticated())
    }

    @Test fun rejectsDuplicateOrSameRoleHello() {
        val pair = keyPair()
        val out = mutableListOf<ByteArray>()
        val host = RemoteIdentityHandshake(
            RemoteIdentityHandshake.Role.HOST, identity(pair), signer(pair),
            { out += it; true }, {}
        )
        host.start()
        val sameRoleHello = RemoteControlFrame.encode(
            RemoteControlFrame.Message(
                RemoteControlFrame.Type.IDENTITY_HELLO,
                "00000000-0000-0000-0000-000000000000",
                java.io.ByteArrayOutputStream().also { raw ->
                    java.io.DataOutputStream(raw).use { data ->
                        data.writeByte(RemoteIdentityHandshake.Role.HOST.wireValue)
                        data.write(ByteArray(32) { 7 })
                        data.writeUTF(identity(pair).publicKeyBase64)
                    }
                }.toByteArray()
            )
        )
        try {
            host.consume(sameRoleHello)
            fail("Same role must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
