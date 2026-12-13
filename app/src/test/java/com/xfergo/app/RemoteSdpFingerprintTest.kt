package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test

class RemoteSdpFingerprintTest {
    private val fingerprint = (0..31).joinToString(":") { "%02X".format(it) }

    @Test fun extractsAndNormalizesSha256Fingerprint() {
        val sdp = """
            v=0
            o=- 123 2 IN IP4 127.0.0.1
            s=-
            t=0 0
            a=fingerprint:sha-256 $fingerprint
            m=application 9 UDP/DTLS/SCTP webrtc-datachannel
        """.trimIndent()
        assertEquals(fingerprint, RemoteSdpFingerprint.extractSha256(sdp))
    }

    @Test fun acceptsRepeatedIdenticalMediaFingerprints() {
        val sdp = """
            a=fingerprint:sha-256 $fingerprint
            m=audio 9 UDP/TLS/RTP/SAVPF 111
            a=fingerprint:sha-256 $fingerprint
            m=application 9 UDP/DTLS/SCTP webrtc-datachannel
        """.trimIndent()
        assertEquals(fingerprint, RemoteSdpFingerprint.extractSha256(sdp))
    }

    @Test fun rejectsMissingFingerprint() {
        try {
            RemoteSdpFingerprint.extractSha256("v=0\no=- 1 1 IN IP4 127.0.0.1")
            fail("SDP without fingerprint was accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsConflictingFingerprints() {
        val other = "FF:" + fingerprint.substringAfter(':')
        try {
            RemoteSdpFingerprint.extractSha256(
                "a=fingerprint:sha-256 $fingerprint\na=fingerprint:sha-256 $other"
            )
            fail("Conflicting fingerprints were accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsMalformedFingerprintAndOversizedSdp() {
        try {
            RemoteSdpFingerprint.extractSha256("a=fingerprint:sha-256 00:11")
            fail("Malformed fingerprint was accepted")
        } catch (_: IllegalArgumentException) { }
        try {
            RemoteSdpFingerprint.extractSha256("x".repeat(256 * 1024 + 1))
            fail("Oversized SDP was accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun normalizeRejectsNonSha256Values() {
        try {
            RemoteSdpFingerprint.normalizeSha256("00:11:22")
            fail("Short fingerprint was accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
