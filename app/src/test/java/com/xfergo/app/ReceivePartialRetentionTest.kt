package com.xfergo.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceivePartialRetentionTest {
    @Test
    fun keepsPartialFilesWithinSevenDayResumeWindow() {
        val now = 1_800_000_000_000L
        val sixDaysAgo = now - 6L * 24L * 60L * 60L * 1000L
        assertFalse(isAbandonedReceivePartialExpired(sixDaysAgo, now))
    }

    @Test
    fun expiresPartialFilesOnlyAfterSevenDays() {
        val now = 1_800_000_000_000L
        val eightDaysAgo = now - 8L * 24L * 60L * 60L * 1000L
        assertTrue(isAbandonedReceivePartialExpired(eightDaysAgo, now))
    }

    @Test
    fun doesNotDeleteFilesWithFutureOrUnknownTimestamps() {
        val now = 1_800_000_000_000L
        assertFalse(isAbandonedReceivePartialExpired(now + 1L, now))
        assertFalse(isAbandonedReceivePartialExpired(0L, now))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveRetention() {
        isAbandonedReceivePartialExpired(1L, 10L, 0L)
    }
}
