package com.xfergo.app

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class ReceiverSessionCapacityTest {
    @Test
    fun admitsAtMostTwoConcurrentSessionsByDefault() {
        val capacity = ReceiverSessionCapacity()
        val first = capacity.tryAcquire()
        val second = capacity.tryAcquire()
        assertNotNull(first)
        assertNotNull(second)
        assertNull(capacity.tryAcquire())
        assertEquals(2, capacity.activeCount())
        first!!.close()
        assertEquals(1, capacity.activeCount())
        val third = capacity.tryAcquire()
        assertNotNull(third)
        second!!.close()
        third!!.close()
        assertEquals(0, capacity.activeCount())
    }

    @Test
    fun closedCapacityRejectsNewSessionsButExistingPermitCanRelease() {
        val capacity = ReceiverSessionCapacity(1)
        val permit = capacity.tryAcquire()
        capacity.close()
        assertNull(capacity.tryAcquire())
        assertEquals(1, capacity.activeCount())
        permit!!.close()
        assertEquals(0, capacity.activeCount())
    }

    @Test
    fun permitCanBeClosedMoreThanOnceWithoutUnderflow() {
        val capacity = ReceiverSessionCapacity(1)
        val permit = capacity.tryAcquire()!!
        permit.close()
        permit.close()
        assertEquals(0, capacity.activeCount())
        assertNotNull(capacity.tryAcquire())
    }

    @Test
    fun parallelAdmissionNeverExceedsConfiguredCapacity() {
        val capacity = ReceiverSessionCapacity(2)
        val ready = CountDownLatch(8)
        val start = CountDownLatch(1)
        val admitted = AtomicInteger()
        val permits = java.util.Collections.synchronizedList(
            mutableListOf<ReceiverSessionCapacity.Permit>()
        )
        val workers = List(8) {
            Thread {
                ready.countDown()
                start.await()
                capacity.tryAcquire()?.let {
                    admitted.incrementAndGet()
                    permits += it
                }
            }.apply { start() }
        }
        ready.await()
        start.countDown()
        workers.forEach { it.join(2_000) }
        assertEquals(2, admitted.get())
        assertEquals(2, capacity.activeCount())
        permits.forEach { it.close() }
        assertEquals(0, capacity.activeCount())
    }

    @Test
    fun invalidCapacityIsRejected() {
        try {
            ReceiverSessionCapacity(0)
            fail("Expected invalid capacity to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
