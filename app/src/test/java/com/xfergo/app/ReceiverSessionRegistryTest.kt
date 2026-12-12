package com.xfergo.app

import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ReceiverSessionRegistryTest {
    private class TrackingCloseable : Closeable {
        @Volatile var closed = false
        override fun close() { closed = true }
    }

    @Test
    fun sessionsHaveIndependentApprovalAndCancellation() {
        val registry = ReceiverSessionRegistry()
        val first = registry.open("first")!!
        val second = registry.open("second")!!
        assertTrue(first.approve(true))
        assertTrue(second.approve(false))
        assertTrue(first.approval.await(1, TimeUnit.SECONDS))
        assertFalse(second.approval.await(1, TimeUnit.SECONDS))
        assertTrue(first.cancel())
        assertFalse(second.isCancelled())
        registry.finish("first")
        assertEquals(1, registry.activeCount())
        registry.finish("second")
        assertEquals(0, registry.activeCount())
    }

    @Test
    fun cancellingOneSessionClosesOnlyItsSocket() {
        val registry = ReceiverSessionRegistry()
        val first = registry.open("first")!!
        val second = registry.open("second")!!
        val firstSocket = TrackingCloseable()
        val secondSocket = TrackingCloseable()
        first.attachSocket(firstSocket)
        second.attachSocket(secondSocket)
        first.cancel()
        assertTrue(firstSocket.closed)
        assertFalse(secondSocket.closed)
        registry.close()
        assertTrue(secondSocket.closed)
    }

    @Test
    fun rejectsThirdSessionUntilOnePermitIsReleased() {
        val registry = ReceiverSessionRegistry()
        val first = registry.open("first")!!
        val second = registry.open("second")!!
        assertNull(registry.open("third"))
        registry.finish("first")
        assertNotNull(registry.open("third"))
        registry.finish("second")
        registry.finish("third")
    }

    @Test
    fun duplicateSessionIdDoesNotLeakCapacity() {
        val registry = ReceiverSessionRegistry()
        assertNotNull(registry.open("same"))
        assertNull(registry.open("same"))
        assertEquals(1, registry.activeCount())
        registry.finish("same")
        assertEquals(0, registry.activeCount())
        assertNotNull(registry.open("same"))
    }

    @Test
    fun shutdownClosesEverySessionAndRejectsNewOnes() {
        val registry = ReceiverSessionRegistry()
        val first = registry.open("first")!!
        val second = registry.open("second")!!
        val a = TrackingCloseable()
        val b = TrackingCloseable()
        first.attachSocket(a)
        second.attachSocket(b)
        registry.close()
        assertTrue(a.closed)
        assertTrue(b.closed)
        assertEquals(0, registry.activeCount())
        assertNull(registry.open("third"))
    }

    @Test
    fun cancellationBeforeSocketAttachClosesSocketWhenAttachedLater() {
        val registry = ReceiverSessionRegistry()
        val session = registry.open("late")!!
        session.cancel()
        val socket = TrackingCloseable()
        session.attachSocket(socket)
        assertTrue(socket.closed)
        registry.finish("late")
    }

    @Test
    fun parallelOpenNeverExceedsCapacity() {
        val registry = ReceiverSessionRegistry()
        val ready = CountDownLatch(8)
        val start = CountDownLatch(1)
        val accepted = java.util.Collections.synchronizedList(mutableListOf<ReceiverSessionRegistry.Session>())
        val threads = List(8) {
            Thread {
                ready.countDown()
                start.await()
                registry.open()?.let { accepted += it }
            }.apply { start() }
        }
        assertTrue(ready.await(2, TimeUnit.SECONDS))
        start.countDown()
        threads.forEach { it.join(2_000) }
        assertEquals(2, accepted.size)
        assertEquals(2, registry.activeCount())
        registry.close()
    }
}
