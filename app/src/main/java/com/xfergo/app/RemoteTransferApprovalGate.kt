package com.xfergo.app

import java.util.concurrent.atomic.AtomicReference

/**
 * One-shot receiver decision for a remote transfer manifest.
 * Payload reception is forbidden until the receiver explicitly approves.
 */
internal class RemoteTransferApprovalGate {
    enum class State { IDLE, WAITING_FOR_APPROVAL, APPROVED, TRANSFERRING, DECLINED, CANCELLED, COMPLETED, FAILED }

    private val state = AtomicReference(State.IDLE)

    fun requestApproval(): Boolean =
        state.compareAndSet(State.IDLE, State.WAITING_FOR_APPROVAL)

    fun approve(): Boolean =
        state.compareAndSet(State.WAITING_FOR_APPROVAL, State.APPROVED)

    fun decline(): Boolean =
        state.compareAndSet(State.WAITING_FOR_APPROVAL, State.DECLINED)

    fun beginTransfer(): Boolean =
        state.compareAndSet(State.APPROVED, State.TRANSFERRING)

    fun complete(): Boolean =
        state.compareAndSet(State.TRANSFERRING, State.COMPLETED)

    fun fail(): Boolean {
        while (true) {
            val current = state.get()
            if (current in terminalStates || current == State.IDLE) return false
            if (state.compareAndSet(current, State.FAILED)) return true
        }
    }

    fun cancel(): Boolean {
        while (true) {
            val current = state.get()
            if (current in terminalStates || current == State.IDLE) return false
            if (state.compareAndSet(current, State.CANCELLED)) return true
        }
    }

    fun mayAcceptPayload(): Boolean = state.get() == State.TRANSFERRING
    fun currentState(): State = state.get()

    companion object {
        private val terminalStates = setOf(
            State.DECLINED, State.CANCELLED, State.COMPLETED, State.FAILED
        )
    }
}
