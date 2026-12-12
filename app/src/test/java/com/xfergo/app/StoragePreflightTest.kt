package com.xfergo.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoragePreflightTest {
    @Test
    fun acceptsWhenAvailableStorageExactlyMatchesRequirement() {
        assertTrue(storageRequirementFits(512L, 512L))
    }

    @Test
    fun acceptsWhenAvailableStorageExceedsRequirement() {
        assertTrue(storageRequirementFits(512L, 513L))
    }

    @Test
    fun rejectsWhenAvailableStorageIsBelowRequirement() {
        assertFalse(storageRequirementFits(513L, 512L))
    }

    @Test
    fun acceptsZeroByteRequirementWithZeroAvailableBytes() {
        assertTrue(storageRequirementFits(0L, 0L))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeRequiredStorage() {
        storageRequirementFits(-1L, 100L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeAvailableStorage() {
        storageRequirementFits(100L, -1L)
    }
}
