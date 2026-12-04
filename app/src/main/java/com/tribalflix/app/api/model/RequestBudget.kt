package com.tribalflix.app.api.model

/**
 * The hard limits the resolver enforces.
 *
 * **Stage 3.** The constants only — the enforcement is the resolver's
 * (Stage 7). A "bound" derived from data is not a limit: an unexpectedly
 * large response could push the request count past anything the plan
 * predicted, so these are fixed numbers the code checks.
 */
object RequestBudget {
    /** Resolution-specific resource queries in one resolution. */
    const val MAX_RESOLUTION_QUERIES = 4
    /** Caption requests in one resolution — one per distinct surviving resource. */
    const val MAX_CAPTION_REQUESTS = 4
    /** Resource-recovery requests in one resolution — one per placeholder. */
    const val MAX_RECOVERY_REQUESTS = 4
    /**
     * Total LOGICAL API operations for one resolver operation,
     * across every class. See the note below — this is NOT a cap on
     * physical HTTP attempts.
     */
    const val MAX_TOTAL_OPERATIONS = 16
}
