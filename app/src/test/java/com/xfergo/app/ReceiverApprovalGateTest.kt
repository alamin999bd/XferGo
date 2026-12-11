package com.xfergo.app

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ReceiverApprovalGateTest {
    @Test
    fun explicitApprovalAllowsTransfer() {
        val gate = ReceiverApprovalGate()
        assertTrue(gate.approve(true))
        assertTrue(gate.await(1, TimeUnit.SECONDS))
    }

    @Test
    fun explicitDeclineRejectsTransfer() {
        val gate = ReceiverApprovalGate()
        assertTrue(gate.approve(false))
        assertFalse(gate.await(1, TimeUnit.SECONDS))
    }

    @Test
    fun cancellationCompletesPendingApprovalAsDeclined() {
        val gate = ReceiverApprovalGate()
        assertTrue(gate.cancel())
        assertFalse(gate.await(1, TimeUnit.SECONDS))
    }

    @Test
    fun onlyFirstDecisionCanWin() {
        val gate = ReceiverApprovalGate()
        assertTrue(gate.approve(false))
        assertFalse(gate.approve(true))
        assertFalse(gate.await(1, TimeUnit.SECONDS))
    }

    @Test
    fun approvalWaitTimesOutWhenUserDoesNotDecide() {
        val gate = ReceiverApprovalGate()
        try {
            gate.await(1, TimeUnit.MILLISECONDS)
            fail("Expected approval timeout")
        } catch (_: java.util.concurrent.TimeoutException) {
            // Expected: no payload is accepted without an explicit decision.
        }
    }

    @Test
    fun concurrentApprovalAndCancellationHaveExactlyOneWinner() {
        val gate = ReceiverApprovalGate()
        val start = CountDownLatch(1)
        val outcomes = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        val approval = Thread {
            start.await()
            outcomes += gate.approve(true)
        }
        val cancellation = Thread {
            start.await()
            outcomes += gate.cancel()
        }
        approval.start()
        cancellation.start()
        start.countDown()
        approval.join(2_000)
        cancellation.join(2_000)
        assertEquals(2, outcomes.size)
        assertEquals(1, outcomes.count { it })
        gate.await(1, TimeUnit.SECONDS)
    }
}
