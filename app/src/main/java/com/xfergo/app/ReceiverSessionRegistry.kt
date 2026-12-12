package com.xfergo.app

import java.io.Closeable
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns independent approval/cancellation/socket state for concurrent receive sessions.
 * Network admission is bounded by ReceiverSessionCapacity.
 */
internal class ReceiverSessionRegistry(
    private val capacity: ReceiverSessionCapacity = ReceiverSessionCapacity()
) : Closeable {
    internal class Session internal constructor(
        val id: String,
        private val permit: ReceiverSessionCapacity.Permit
    ) : Closeable {
        val approval = ReceiverApprovalGate()
        private val cancelled = AtomicBoolean(false)
        @Volatile private var socket: Closeable? = null

        fun attachSocket(value: Closeable) {
            socket = value
            if (cancelled.get()) runCatching { value.close() }
        }

        fun approve(accepted: Boolean): Boolean =
            if (cancelled.get()) false else approval.approve(accepted)

        fun cancel(): Boolean {
            val changed = cancelled.compareAndSet(false, true)
            approval.cancel()
            runCatching { socket?.close() }
            return changed
        }

        fun isCancelled(): Boolean = cancelled.get()

        override fun close() {
            cancel()
            permit.close()
        }
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val closed = AtomicBoolean(false)

    fun open(id: String = UUID.randomUUID().toString()): Session? {
        if (closed.get()) return null
        val permit = capacity.tryAcquire() ?: return null
        val session = Session(id, permit)
        if (closed.get() || sessions.putIfAbsent(id, session) != null) {
            session.close()
            return null
        }
        if (closed.get() && sessions.remove(id, session)) {
            session.close()
            return null
        }
        return session
    }

    fun find(id: String): Session? = sessions[id]

    fun finish(id: String): Boolean {
        val session = sessions.remove(id) ?: return false
        session.close()
        return true
    }

    fun activeCount(): Int = sessions.size

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        sessions.values.toList().forEach { session ->
            if (sessions.remove(session.id, session)) session.close()
        }
        capacity.close()
    }
}
