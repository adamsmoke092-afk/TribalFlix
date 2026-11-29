package com.tribalflix.app.download

/**
 * The outcome of reconciling the partial file on disk against the row in the
 * database.
 *
 * The FILE is authoritative. The database row is a cache of progress, never
 * the source of truth for the resume offset: after a crash the two can
 * disagree in either direction, and only the file knows which bytes really
 * exist.
 */
data class Reconciliation(
    /** The offset the next request must ask for. Always the file's length. */
    val offset: Long,

    /** The length of the partial file at the time of reconciliation. */
    val partLength: Long,

    /** The `downloadedBytes` value the row should now hold. */
    val recordedBytes: Long,

    /**
     * True when the partial file is unusable and must be discarded before a
     * fresh transfer starts.
     */
    val discardPartial: Boolean,

    /** A human-readable explanation, persisted on the download row. */
    val reason: String?
)

/**
 * Reconciles the partial file against the stored progress.
 *
 * Rules:
 *  - the partial file's length IS the resume offset;
 *  - a missing partial file means the offset is zero, whatever the row says;
 *  - a partial file larger than the known total is unusable and is discarded;
 *  - the row's `downloadedBytes` is corrected to the file's length in every
 *    case, so a stale database value can never be used as an offset.
 */
object DownloadReconciler {

    /**
     * @param partLength length of the partial file in bytes (0 when absent).
     * @param recordedBytes the `downloadedBytes` value stored on the row.
     * @param knownTotal the total size of the resource if it is known.
     */
    fun reconcile(
        partLength: Long,
        recordedBytes: Long,
        knownTotal: Long?
    ): Reconciliation {
        require(partLength >= 0) { "partLength must not be negative" }
        require(recordedBytes >= 0) { "recordedBytes must not be negative" }

        if (partLength == 0L) {
            // No partial file (or an empty one): the only safe offset is zero.
            // A row claiming progress with no bytes on disk is stale — the
            // file was deleted or lost — and that offset must not be used.
            val reason = if (recordedBytes > 0L) {
                "partial file is missing; restarting from zero"
            } else {
                null
            }
            return Reconciliation(
                offset = 0L,
                partLength = 0L,
                recordedBytes = 0L,
                discardPartial = false,
                reason = reason
            )
        }

        if (knownTotal != null && knownTotal > 0L && partLength > knownTotal) {
            // The partial is larger than the whole resource: it cannot be a
            // prefix of it, so it must not be continued.
            return Reconciliation(
                offset = 0L,
                partLength = partLength,
                recordedBytes = 0L,
                discardPartial = true,
                reason = "partial file is larger than the expected total; restarting from zero"
            )
        }

        // The file wins. The row may lag (the process died before the last
        // progress write) or lead (the file lost bytes); either way the row
        // is corrected to the file's length.
        val reason = if (recordedBytes != partLength) {
            "progress corrected from $recordedBytes to $partLength bytes"
        } else {
            null
        }
        return Reconciliation(
            offset = partLength,
            partLength = partLength,
            recordedBytes = partLength,
            discardPartial = false,
            reason = reason
        )
    }
}
