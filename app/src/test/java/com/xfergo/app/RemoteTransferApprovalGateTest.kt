package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test

class RemoteTransferApprovalGateTest {
    @Test
    fun payloadIsBlockedUntilReceiverApprovesAndTransferStarts() {
        val gate = RemoteTransferApprovalGate()
        assertFalse(gate.mayAcceptPayload())
        assertTrue(gate.requestApproval())
        assertFalse(gate.mayAcceptPayload())
        assertTrue(gate.approve())
        assertFalse(gate.mayAcceptPayload())
        assertTrue(gate.beginTransfer())
        assertTrue(gate.mayAcceptPayload())
        assertTrue(gate.complete())
        assertFalse(gate.mayAcceptPayload())
    }

    @Test
    fun approvalDecisionIsOneShotAndDeclineIsTerminal() {
        val gate = RemoteTransferApprovalGate()
        assertTrue(gate.requestApproval())
        assertTrue(gate.decline())
        assertFalse(gate.approve())
        assertFalse(gate.beginTransfer())
        assertFalse(gate.mayAcceptPayload())
    }

    @Test
    fun cancellationAndFailureAreTerminal() {
        val cancelled = RemoteTransferApprovalGate()
        cancelled.requestApproval()
        assertTrue(cancelled.cancel())
        assertFalse(cancelled.approve())

        val failed = RemoteTransferApprovalGate()
        failed.requestApproval()
        assertTrue(failed.fail())
        assertFalse(failed.beginTransfer())
    }
}
