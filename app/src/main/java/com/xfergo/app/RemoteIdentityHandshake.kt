package com.xfergo.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * Mutual proof-of-possession for stable per-install keys.
 * The hello exchange is bound to both role-tagged nonces and both public keys.
 * The WebRTC DTLS fingerprint remains transport-only and is never a device identity.
 */
internal class RemoteIdentityHandshake(
    private val role: Role,
    private val identity: RemoteDeviceIdentity.Identity,
    private val sign: (ByteArray) -> String,
    private val sendFrame: (ByteArray) -> Boolean,
    private val onAuthenticated: (String) -> Unit
) {
    enum class Role(val wireValue: Int) { HOST(1), GUEST(2) }

    private data class Hello(val role: Role, val nonce: ByteArray, val publicKey: String)

    private val localNonce = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes)
    private var started = false
    private var localHelloSent = false
    private var remoteHello: Hello? = null
    private var localProofSent = false
    private var remoteProofVerified = false
    private var authenticated = false

    @Synchronized
    fun start() {
        if (started) return
        started = true
        val payload = encodeHello(Hello(role, localNonce, identity.publicKeyBase64))
        check(sendIdentityFrame(RemoteControlFrame.Type.IDENTITY_HELLO, payload)) {
            "Could not send stable device identity"
        }
        localHelloSent = true
        maybeSendProof()
    }

    /** Returns true only when this frame belongs to the identity handshake. */
    @Synchronized
    fun consume(bytes: ByteArray): Boolean {
        require(bytes.size >= 6) { "Remote identity frame is truncated" }
        val marker = java.nio.ByteBuffer.wrap(bytes).int
        if (marker != RemoteControlFrame.MARKER) return false
        val message = RemoteControlFrame.decode(bytes)
        if (message.type != RemoteControlFrame.Type.IDENTITY_HELLO &&
            message.type != RemoteControlFrame.Type.IDENTITY_PROOF
        ) return false
        check(started) { "Remote identity message arrived before the channel opened" }
        check(!authenticated) { "Unexpected identity message after authentication" }
        require(message.transferId == SESSION_FRAME_ID) { "Remote identity session marker mismatch" }
        when (message.type) {
            RemoteControlFrame.Type.IDENTITY_HELLO -> {
                require(remoteHello == null) { "Duplicate remote identity hello" }
                val hello = decodeHello(message.payload)
                require(hello.role != role) { "Remote peer claimed the same pairing role" }
                require(hello.role != if (role == Role.HOST) Role.HOST else Role.GUEST)
                remoteHello = hello
                maybeSendProof()
            }
            RemoteControlFrame.Type.IDENTITY_PROOF -> {
                require(remoteHello != null && localProofSent) { "Remote identity proof arrived too early" }
                require(!remoteProofVerified) { "Duplicate remote identity proof" }
                val transcript = transcriptDigest()
                val signature = message.payload.toString(Charsets.US_ASCII)
                require(RemoteDeviceIdentity.verifyChallenge(remoteHello!!.publicKey, transcript, signature)) {
                    "Remote device identity proof is invalid"
                }
                remoteProofVerified = true
                completeIfReady()
            }
            else -> Unit
        }
        return true
    }

    @Synchronized
    fun isAuthenticated(): Boolean = authenticated

    @Synchronized
    fun remoteFingerprint(): String? =
        if (authenticated) remoteHello?.let {
            RemoteDeviceIdentity.fingerprint(Base64.getUrlDecoder().decode(it.publicKey))
        } else null

    private fun maybeSendProof() {
        if (!started || !localHelloSent || remoteHello == null || localProofSent) return
        val signature = sign(transcriptDigest())
        val payload = signature.toByteArray(Charsets.US_ASCII)
        check(sendIdentityFrame(RemoteControlFrame.Type.IDENTITY_PROOF, payload)) {
            "Could not send stable device identity proof"
        }
        localProofSent = true
        completeIfReady()
    }

    private fun completeIfReady() {
        if (authenticated || !localProofSent || !remoteProofVerified) return
        val fingerprint = RemoteDeviceIdentity.fingerprint(
            Base64.getUrlDecoder().decode(remoteHello!!.publicKey)
        )
        authenticated = true
        onAuthenticated(fingerprint)
    }

    private fun transcriptDigest(): ByteArray {
        val remote = requireNotNull(remoteHello)
        val host = if (role == Role.HOST) Hello(role, localNonce, identity.publicKeyBase64) else remote
        val guest = if (role == Role.GUEST) Hello(role, localNonce, identity.publicKeyBase64) else remote
        val bytes = ByteArrayOutputStream().also { raw ->
            DataOutputStream(raw).use { out ->
                out.writeUTF("XferGo stable remote identity v1")
                out.writeByte(Role.HOST.wireValue)
                out.write(host.nonce)
                out.writeUTF(host.publicKey)
                out.writeByte(Role.GUEST.wireValue)
                out.write(guest.nonce)
                out.writeUTF(guest.publicKey)
            }
        }.toByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes)
    }

    private fun sendIdentityFrame(type: RemoteControlFrame.Type, payload: ByteArray): Boolean =
        sendFrame(RemoteControlFrame.encode(RemoteControlFrame.Message(type, SESSION_FRAME_ID, payload)))

    private fun encodeHello(value: Hello): ByteArray =
        ByteArrayOutputStream().also { raw ->
            DataOutputStream(raw).use { out ->
                out.writeByte(value.role.wireValue)
                out.write(value.nonce)
                out.writeUTF(value.publicKey)
            }
        }.toByteArray()

    private fun decodeHello(payload: ByteArray): Hello {
        require(payload.size in (1 + NONCE_BYTES + 3)..MAX_HELLO_BYTES) { "Invalid remote identity hello size" }
        return DataInputStream(ByteArrayInputStream(payload)).use { input ->
            val roleValue = input.readUnsignedByte()
            val peerRole = Role.entries.firstOrNull { it.wireValue == roleValue }
                ?: error("Invalid remote identity role")
            val nonce = ByteArray(NONCE_BYTES).also(input::readFully)
            val publicKey = input.readUTF()
            require(input.read() == -1) { "Unexpected remote identity hello data" }
            require(publicKey.length in 1..MAX_PUBLIC_KEY_CHARS) { "Invalid remote identity public key size" }
            val decoded = Base64.getUrlDecoder().decode(publicKey)
            require(decoded.size in 64..512) { "Invalid remote identity public key" }
            Hello(peerRole, nonce, publicKey)
        }
    }

    companion object {
        private const val NONCE_BYTES = 32
        private const val MAX_PUBLIC_KEY_CHARS = 1024
        private const val MAX_HELLO_BYTES = 1200
        private const val SESSION_FRAME_ID = "00000000-0000-0000-0000-000000000000"
    }
}
