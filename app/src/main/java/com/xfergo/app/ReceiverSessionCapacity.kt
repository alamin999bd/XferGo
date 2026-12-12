package com.xfergo.app

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Small, thread-safe admission gate for receiver sessions.
 * A permit represents one active transfer and must be closed exactly once.
 */
internal class ReceiverSessionCapacity(
    private val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT
) {
    companion object {
        const val DEFAULT_MAX_CONCURRENT = 2
    }

    private var activeSessions = 0
    private var closed = false

    init {
        require(maxConcurrent > 0) { "Maximum concurrent sessions must be positive" }
    }

    @Synchronized
    fun tryAcquire(): Permit? {
        if (closed || activeSessions >= maxConcurrent) return null
        activeSessions++
        return Permit(this)
    }

    @Synchronized
    fun activeCount(): Int = activeSessions

    @Synchronized
    fun close() {
        closed = true
    }

    @Synchronized
    private fun release() {
        check(activeSessions > 0) { "No active receiver session to release" }
        activeSessions--
    }

    internal class Permit internal constructor(
        private val owner: ReceiverSessionCapacity
    ) : AutoCloseable {
        private val released = AtomicBoolean(false)

        override fun close() {
            if (released.compareAndSet(false, true)) owner.release()
        }
    }
}
