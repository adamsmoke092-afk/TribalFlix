package com.tribalflix.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the fresh-source restart.
 *
 * The defect these guard against: the restart reset the source but left the
 * previous transfer's `totalBytes` in place. The stale size was then compared
 * against the new response and could reject a perfectly good download with
 * "resource size changed during download".
 */
class DownloadRestartTest {

    private fun head(
        status: Int,
        contentRange: String? = null,
        contentLength: String? = null,
        etag: String? = null
    ): ResponseHead {
        val headers = LinkedHashMap<String, String>()
        contentRange?.let { headers["Content-Range"] = it }
        contentLength?.let { headers["Content-Length"] = it }
        etag?.let { headers["ETag"] = it }
        return ResponseHead(status = status, headers = headers)
    }

    /**
     * The old total must not be able to reject a newly resolved resource.
     *
     * With the total reset to zero, the policy has no "known total" to
     * compare against, so a response declaring a different size is accepted
     * rather than rejected.
     */
    @Test
    fun `an old total cannot reject a newly resolved resource`() {
        // The previous transfer was 1000 bytes. The newly resolved source
        // serves a different encode of 2000 bytes.
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(status = 206, contentRange = "bytes 0-1999/2000", contentLength = "2000"),
            knownTotal = null,
            storedValidator = ResourceValidator.NONE
        )

        assertTrue(decision is ResumeDecision.FreshWrite)
        assertEquals(2000L, decision.expectedTotal)
    }

    @Test
    fun `a stale total would have rejected the new resource`() {
        // The same response, but with the stale total still in place. This
        // documents the failure the reset prevents.
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(status = 206, contentRange = "bytes 0-1999/2000", contentLength = "2000"),
            knownTotal = 1000L,
            storedValidator = ResourceValidator.NONE
        )

        assertTrue(decision is ResumeDecision.Reject)
    }

    @Test
    fun `a restart starts from byte zero`() {
        // After a restart the partial is gone, so the reconciliation reports
        // an offset of zero even though the old row recorded progress.
        val reconciliation = DownloadReconciler.reconcile(
            partLength = 0L,
            recordedBytes = 5000L,
            knownTotal = 1000L
        )

        assertEquals(0L, reconciliation.offset)
        assertEquals(0L, reconciliation.recordedBytes)
    }

    @Test
    fun `a restart does not reuse the old validator`() {
        // The validators described the old resource. The restart clears them
        // in the same statement that clears the size, so a later resume
        // cannot compare against a validator from a different resource.
        //
        // A fresh row therefore starts with no validator, and the policy
        // will not authorise a resume against it.
        val afterRestart = ResourceValidator.NONE

        assertFalse(afterRestart.isUsable)

        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(status = 206, contentRange = "bytes 500-999/1000", contentLength = "500"),
            knownTotal = null,
            storedValidator = afterRestart
        )

        assertTrue(decision is ResumeDecision.RestartFromZero)
    }

    @Test
    fun `a fresh source with no validator is accepted at offset zero`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(status = 200, contentLength = "2000"),
            knownTotal = null,
            storedValidator = ResourceValidator.NONE
        )

        assertTrue(decision is ResumeDecision.FreshWrite)
        assertEquals(2000L, decision.expectedTotal)
    }
}
