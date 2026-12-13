package com.xfergo.app

import java.net.URI

/**
 * Remote QR carries only a short-lived bearer pairing capability.
 * It contains no IP address, file metadata, or file bytes.
 */
internal object RemotePairingQr {
    fun payload(
        credentials: RemoteSessionSecurity.Credentials,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L
    ): String {
        RemoteSessionSecurity.requireValidSession(
            credentials.sessionId, credentials.secret, credentials.expiresAtEpochSeconds, nowEpochSeconds
        )
        return "xfergo://remote?v=1&id=${credentials.sessionId}&secret=${credentials.secret}&exp=${credentials.expiresAtEpochSeconds}"
    }

    fun parse(
        raw: String,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L
    ): RemoteSessionSecurity.Credentials {
        val uri = URI(raw)
        require(uri.scheme == "xfergo" && uri.host == "remote" && uri.path.isNullOrEmpty()) {
            "Unrecognized remote pairing QR"
        }
        val parts = uri.rawQuery.orEmpty().split("&").filter { it.isNotBlank() }
        require(parts.size == 4) { "Remote pairing QR must contain exactly four fields" }
        val params = linkedMapOf<String, String>()
        parts.forEach { part ->
            val separator = part.indexOf('=')
            require(separator > 0) { "Invalid remote pairing QR field" }
            val key = part.substring(0, separator)
            require(!params.containsKey(key)) { "Duplicate remote pairing QR field" }
            params[key] = part.substring(separator + 1)
        }
        require(params.keys == setOf("v", "id", "secret", "exp")) { "Missing or unexpected remote QR fields" }
        require(params["v"] == "1") { "Unsupported remote QR version" }
        val sessionId = params["id"] ?: error("Missing remote session ID")
        val secret = params["secret"] ?: error("Missing remote session secret")
        val expiry = params["exp"]?.toLongOrNull() ?: error("Invalid remote QR expiry")
        RemoteSessionSecurity.requireValidSession(sessionId, secret, expiry, nowEpochSeconds)
        return RemoteSessionSecurity.Credentials(sessionId, secret, expiry)
    }
}
