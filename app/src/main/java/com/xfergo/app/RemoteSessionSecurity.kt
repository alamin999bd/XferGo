package com.xfergo.app

import java.security.SecureRandom
import java.util.Base64

/**
 * Validation and credential primitives shared by remote WebRTC signaling.
 * The database stores these opaque session identifiers, never file bytes.
 */
internal object RemoteSessionSecurity {
    const val SESSION_TTL_SECONDS = 180L
    const val MAX_SDP_CHARS = 32 * 1024
    const val MAX_ICE_CANDIDATE_CHARS = 4 * 1024

    private val random = SecureRandom()
    private val tokenPattern = Regex("^[A-Za-z0-9_-]{43}$")

    data class Credentials(
        val sessionId: String,
        val secret: String,
        val expiresAtEpochSeconds: Long
    )

    fun createCredentials(nowEpochSeconds: Long = System.currentTimeMillis() / 1000L): Credentials {
        require(nowEpochSeconds > 0L) { "Invalid current time" }
        return Credentials(
            sessionId = randomToken(),
            secret = randomToken(),
            expiresAtEpochSeconds = nowEpochSeconds + SESSION_TTL_SECONDS
        )
    }

    fun isValidToken(value: String): Boolean = tokenPattern.matches(value)

    fun isValidExpiry(
        expiresAtEpochSeconds: Long,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L
    ): Boolean = nowEpochSeconds > 0L &&
        expiresAtEpochSeconds >= nowEpochSeconds &&
        expiresAtEpochSeconds <= nowEpochSeconds + SESSION_TTL_SECONDS

    fun requireValidSession(
        sessionId: String,
        secret: String,
        expiresAtEpochSeconds: Long,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L
    ) {
        require(isValidToken(sessionId)) { "Invalid remote session ID" }
        require(isValidToken(secret)) { "Invalid remote session secret" }
        require(isValidExpiry(expiresAtEpochSeconds, nowEpochSeconds)) { "Remote pairing session expired or has an invalid lifetime" }
    }

    fun hashSecret(secret: String): String {
        require(isValidToken(secret)) { "Invalid remote session secret" }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(secret.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun constantTimeEquals(first: String, second: String): Boolean {
        return java.security.MessageDigest.isEqual(
            first.toByteArray(Charsets.UTF_8),
            second.toByteArray(Charsets.UTF_8)
        )
    }

    fun requireValidSdp(sdp: String) {
        require(sdp.isNotBlank() && sdp.length <= MAX_SDP_CHARS) { "Invalid or oversized WebRTC session description" }
        require(sdp.startsWith("v=0")) { "Unrecognized WebRTC session description" }
    }

    fun requireValidIceCandidate(candidate: String) {
        require(candidate.isNotBlank() && candidate.length <= MAX_ICE_CANDIDATE_CHARS) { "Invalid or oversized ICE candidate" }
        require(candidate.startsWith("candidate:")) { "Unrecognized ICE candidate" }
    }

    private fun randomToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
