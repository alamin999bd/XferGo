package com.xfergo.app

import java.io.Closeable
import java.util.UUID

/**
 * Owns independent approval/cancellation/socket state for concurrent receive sessions.
 * Registry lifecycle mutations are serialized so shutdown cannot race with admission.
 */
internal class ReceiverSessionRegistry(
    private val capacity: ReceiverSessionCapacity = ReceiverSessionCapacity()
) : Closeable {
    internal class Session internal constructor(
        val id: String,
        private val permit: ReceiverSessionCapacity.Permit
    ) : Closeable {
        val approval = ReceiverApprovalGate()
        @Volatile private var cancelled = false
        @Volatile private var socket: Closeable? = null

        @Synchronized
        fun attachSocket(value: Closeable) {
            socket = value
            if (cancelled) closeSocket(value)
        }

        fun approve(accepted: Boolean): Boolean =
            if (isCancelled()) false else approval.approve(accepted)

        @Synchronized
        fun cancel(): Boolean {
            if (cancelled) return false
            cancelled = true
            approval.cancel()
            closeSocket(socket)
            return true
        }

        private fun closeSocket(value: Closeable?) {
            if (value == null) return
            if (value is java.net.Socket) {
                // SSLSocket.close() may wait for TLS shutdown while another thread is in I/O.
                // Never block the UI/session-cancel caller on that shutdown.
                Thread({ runCatching { value.close() } }, "XferGo-Session-Socket-Close")
                    .apply { isDaemon = true; start() }
            } else {
                runCatching { value.close() }
            }
        }

        @Synchronized
        fun isCancelled(): Boolean = cancelled

        override fun close() {
            cancel()
            permit.close()
        }
    }

    private val lock = Any()
    private val sessions = LinkedHashMap<String, Session>()
    private var closed = false

    fun open(id: String = UUID.randomUUID().toString()): Session? = synchronized(lock) {
        if (closed || sessions.containsKey(id)) return@synchronized null
        val permit = capacity.tryAcquire() ?: return@synchronized null
        Session(id, permit).also { sessions[id] = it }
    }

    fun find(id: String): Session? = synchronized(lock) { sessions[id] }

    fun finish(id: String): Boolean = synchronized(lock) {
        val session = sessions.remove(id) ?: return@synchronized false
        session.close()
        true
    }

    fun activeCount(): Int = synchronized(lock) { sessions.size }

    override fun close() {
        val toClose = synchronized(lock) {
            if (closed) return
            closed = true
            capacity.close()
            sessions.values.toList().also { sessions.clear() }
        }
        toClose.forEach { it.close() }
    }
}
