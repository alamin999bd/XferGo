package com.xfergo.app

/**
 * Returns whether the receiver has enough currently available storage for a transfer.
 * Both values come from file sizes / StatFs and must be non-negative.
 */
internal fun storageRequirementFits(requiredBytes: Long, availableBytes: Long): Boolean {
    require(requiredBytes >= 0L) { "Required storage cannot be negative" }
    require(availableBytes >= 0L) { "Available storage cannot be negative" }
    return requiredBytes <= availableBytes
}
