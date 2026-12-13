package com.xfergo.app

/**
 * Extracts the WebRTC remote DTLS certificate identity from SDP.
 *
 * The returned SHA-256 fingerprint can bind a persisted resume checkpoint to
 * the same remote peer certificate. Callers must still rely on WebRTC's DTLS
 * verification and must never treat this parser as peer authentication.
 */
internal object RemoteSdpFingerprint {
    private val fingerprintLine = Regex(
        """^a=fingerprint:sha-256\\s+((?:[0-9A-Fa-f]{2}:){31}[0-9A-Fa-f]{2})\\s*$""",
        RegexOption.IGNORE_CASE
    )

    fun extractSha256(sdp: String): String {
        require(sdp.isNotBlank() && sdp.length <= MAX_SDP_CHARS) { "Invalid remote SDP" }
        val fingerprints = sdp.lineSequence().mapNotNull { line ->
            fingerprintLine.matchEntire(line.trim())?.groupValues?.get(1)
                ?.uppercase()
        }.distinct().toList()
        require(fingerprints.isNotEmpty()) { "Remote SDP has no SHA-256 DTLS fingerprint" }
        require(fingerprints.size == 1) { "Remote SDP contains conflicting DTLS fingerprints" }
        return fingerprints.single()
    }

    fun normalizeSha256(value: String): String {
        require(value.matches(Regex("(?i)([0-9a-f]{2}:){31}[0-9a-f]{2}"))) {
            "Invalid SHA-256 DTLS fingerprint"
        }
        return value.uppercase()
    }

    private const val MAX_SDP_CHARS = 256 * 1024
}
