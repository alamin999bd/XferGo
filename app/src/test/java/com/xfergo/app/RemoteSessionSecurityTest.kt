package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test

class RemoteSessionSecurityTest {
    @Test
    fun createsIndependentHighEntropyCredentialsWithThreeMinuteExpiry() {
        val first = RemoteSessionSecurity.createCredentials(1_000L)
        val second = RemoteSessionSecurity.createCredentials(1_000L)
        assertTrue(RemoteSessionSecurity.isValidToken(first.sessionId))
        assertTrue(RemoteSessionSecurity.isValidToken(first.secret))
        assertEquals(1_180L, first.expiresAtEpochSeconds)
        assertNotEquals(first.sessionId, second.sessionId)
        assertNotEquals(first.secret, second.secret)
    }

    @Test
    fun acceptsOnlyCurrentShortLivedSession() {
        val credentials = RemoteSessionSecurity.createCredentials(1_000L)
        RemoteSessionSecurity.requireValidSession(
            credentials.sessionId, credentials.secret, credentials.expiresAtEpochSeconds, 1_001L
        )
        assertFalse(RemoteSessionSecurity.isValidExpiry(1_181L, 1_000L))
        assertFalse(RemoteSessionSecurity.isValidExpiry(999L, 1_000L))
    }

    @Test
    fun rejectsMalformedTokensAndExpiredSession() {
        assertFalse(RemoteSessionSecurity.isValidToken("short"))
        assertThrows(IllegalArgumentException::class.java) {
            RemoteSessionSecurity.requireValidSession("short", "short", 1_100L, 1_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteSessionSecurity.requireValidSession(
                "A".repeat(43), "B".repeat(43), 999L, 1_000L
            )
        }
    }

    @Test
    fun hashesSecretsAndComparesWithoutChangingTheirMeaning() {
        val credentials = RemoteSessionSecurity.createCredentials(1_000L)
        val hash = RemoteSessionSecurity.hashSecret(credentials.secret)
        assertEquals(64, hash.length)
        assertTrue(RemoteSessionSecurity.constantTimeEquals(hash, hash))
        assertFalse(RemoteSessionSecurity.constantTimeEquals(hash, "0".repeat(64)))
    }

    @Test
    fun validatesBoundedWebRtcDescriptionsAndCandidates() {
        RemoteSessionSecurity.requireValidSdp("v=0\r\no=- 1 1 IN IP4 127.0.0.1")
        RemoteSessionSecurity.requireValidIceCandidate("candidate:1 1 UDP 1 192.0.2.1 9 typ host")
        assertThrows(IllegalArgumentException::class.java) {
            RemoteSessionSecurity.requireValidSdp("not-sdp")
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteSessionSecurity.requireValidIceCandidate("candidate:" + "x".repeat(5_000))
        }
    }
}
