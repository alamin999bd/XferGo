package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test

class RemotePairingQrTest {
    @Test
    fun roundTripsShortLivedRemoteCredentials() {
        val credentials = RemoteSessionSecurity.createCredentials(1_000L)
        val payload = RemotePairingQr.payload(credentials, 1_001L)
        val parsed = RemotePairingQr.parse(payload, 1_001L)
        assertEquals(credentials, parsed)
    }

    @Test
    fun rejectsWrongSchemeUnexpectedFieldsAndExpiredQr() {
        val credentials = RemoteSessionSecurity.createCredentials(1_000L)
        val payload = RemotePairingQr.payload(credentials, 1_001L)
        assertThrows(IllegalArgumentException::class.java) {
            RemotePairingQr.parse(payload.replace("xfergo://remote", "https://remote"), 1_001L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemotePairingQr.parse("$payload&extra=1", 1_001L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemotePairingQr.parse(payload, 1_181L)
        }
    }
}
