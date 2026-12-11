package com.xfergo.app

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** One-shot, thread-safe receiver decision for a single incoming transfer. */
internal class ReceiverApprovalGate {
    private val decision = CompletableFuture<Boolean>()

    fun approve(accepted: Boolean): Boolean = decision.complete(accepted)

    fun await(timeout: Long, unit: TimeUnit): Boolean {
        require(timeout > 0L) { "Approval timeout must be positive" }
        return decision.get(timeout, unit)
    }

    fun cancel(): Boolean = decision.complete(false)
}
