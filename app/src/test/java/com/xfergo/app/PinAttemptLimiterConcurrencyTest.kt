package com.xfergo.app

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinAttemptLimiterConcurrencyTest {
    @Test
    fun parallelWrongPinsShareOneAtomicFiveAttemptLockout() {
        val limiter = TransferAdmission.PinAttemptLimiter()
        val workerCount = 20
        val ready = CountDownLatch(workerCount)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(workerCount)

        try {
            val attempts = (0 until workerCount).map {
                executor.submit<String> {
                    ready.countDown()
                    check(start.await(3, TimeUnit.SECONDS))
                    try {
                        limiter.verify("000000", "123456", 1_800_000_000_000L)
                        "UNEXPECTED_SUCCESS"
                    } catch (error: SecurityException) {
                        error.message.orEmpty()
                    }
                }
            }

            assertTrue("All attempts should reach the start barrier",
                ready.await(3, TimeUnit.SECONDS))
            start.countDown()
            val messages = attempts.map { it.get(5, TimeUnit.SECONDS) }

            assertEquals("Exactly four attempts precede the fifth-attempt lockout",
                4, messages.count { it.contains("attempt(s) remaining") })
            assertEquals("Exactly one attempt should activate the lockout",
                1, messages.count { it.contains("locked for 60 seconds") })
            assertEquals("All later parallel attempts must observe the shared lockout",
                workerCount - 5, messages.count { it.contains("Try again in 60 seconds") })
            assertEquals("No attempt may bypass PIN verification",
                workerCount, messages.size)
        } finally {
            start.countDown()
            executor.shutdownNow()
        }
    }
}
