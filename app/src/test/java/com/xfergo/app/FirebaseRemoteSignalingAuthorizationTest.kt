package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test

class FirebaseRemoteSignalingAuthorizationTest {
    @Test
    fun hostObservesGuestCandidatesButNotItsOwnRole() {
        assertTrue(
            FirebaseRemoteSignaling.canObserveCandidates(
                FirebaseRemoteSignaling.PeerRole.GUEST, "owner-uid", "owner-uid"
            )
        )
        assertFalse(
            FirebaseRemoteSignaling.canObserveCandidates(
                FirebaseRemoteSignaling.PeerRole.HOST, "owner-uid", "owner-uid"
            )
        )
    }

    @Test
    fun guestObservesHostCandidatesButNotGuestRole() {
        assertTrue(
            FirebaseRemoteSignaling.canObserveCandidates(
                FirebaseRemoteSignaling.PeerRole.HOST, "owner-uid", "guest-uid"
            )
        )
        assertFalse(
            FirebaseRemoteSignaling.canObserveCandidates(
                FirebaseRemoteSignaling.PeerRole.GUEST, "owner-uid", "guest-uid"
            )
        )
    }
}
