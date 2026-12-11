package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test

class PinAttemptLimiterTest {
    @Test
    fun fifthIncorrectPinStartsSixtySecondLockout() {
        val limiter = TransferAdmission.PinAttemptLimiter()
        val now = 1_800_000_000_000L
        repeat(4) {
            try {
                limiter.verify("000000", "123456", now)
                fail("Incorrect PIN must be rejected")
            } catch (error: SecurityException) {
                assertTrue(error.message!!.contains("attempt"))
            }
        }
        try {
            limiter.verify("000000", "123456", now)
            fail("Fifth incorrect PIN must trigger lockout")
        } catch (error: SecurityException) {
            assertTrue(error.message!!.contains("60 seconds"))
        }
        try {
            limiter.ensureAllowed(now + 59_999L)
            fail("Receiver must remain locked before 60 seconds")
        } catch (_: SecurityException) {
            // Expected.
        }
        limiter.ensureAllowed(now + 60_000L)
    }

    @Test
    fun correctPinResetsPreviousFailedAttempts() {
        val limiter = TransferAdmission.PinAttemptLimiter()
        val now = 1_800_000_000_000L
        repeat(4) {
            try {
                limiter.verify("000000", "123456", now)
                fail("Incorrect PIN must be rejected")
            } catch (_: SecurityException) {
                // Expected.
            }
        }
        limiter.verify("123456", "123456", now)
        repeat(4) {
            try {
                limiter.verify("000000", "123456", now + 1L)
                fail("Incorrect PIN must be rejected")
            } catch (error: SecurityException) {
                assertFalse("A reset counter must not lock out on the fourth retry",
                    error.message!!.contains("60 seconds"))
            }
        }
    }

    @Test
    fun lockoutCountdownUsesRemainingWholeSecondsAndExpiresAtBoundary() {
        val limiter = TransferAdmission.PinAttemptLimiter()
        val now = 1_800_000_000_000L
        repeat(5) {
            try {
                limiter.verify("000000", "123456", now)
            } catch (_: SecurityException) {
                // Expected.
            }
        }
        try {
            limiter.ensureAllowed(now + 1_500L)
            fail("Lockout must remain active")
        } catch (error: SecurityException) {
            assertTrue(error.message!!.contains("59 seconds"))
        }
        limiter.ensureAllowed(now + 60_000L)
        limiter.verify("123456", "123456", now + 60_000L)
    }
}
