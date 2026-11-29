package com.tribalflix.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [ResumePolicy] and [ContentRangeParser].
 *
 * These drive the rules that decide whether a response body may be written.
 * Pure JVM — no network, no Android.
 */
class DownloadResumeTest {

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

    // ---------------------------------------------------------------------
    // Offset 0
    // ---------------------------------------------------------------------

    @Test
    fun `offset zero with http 200 is a fresh write`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(200, contentLength = "1000")
        )

        assertTrue(decision is ResumeDecision.FreshWrite)
        assertEquals(0L, decision.writeOffset)
        assertTrue(decision.truncatePartial)
        assertEquals(1000L, decision.expectedTotal)
    }

    @Test
    fun `offset zero with http 206 and a valid range starting at zero is a fresh write`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(206, contentRange = "bytes 0-99/1000", contentLength = "100")
        )

        assertTrue(decision is ResumeDecision.FreshWrite)
        assertEquals(0L, decision.writeOffset)
        assertEquals(100L, decision.expectedBodyLength)
        assertEquals(1000L, decision.expectedTotal)
    }

    @Test
    fun `offset zero with http 206 and no content range is rejected`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(206, contentLength = "100")
        )

        assertTrue(decision is ResumeDecision.Reject)
    }

    @Test
    fun `offset zero with http 206 and a malformed content range is rejected`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(206, contentRange = "bytes not-a-range")
        )

        assertTrue(decision is ResumeDecision.Reject)
    }

    @Test
    fun `offset zero with http 206 whose range starts elsewhere is rejected`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(206, contentRange = "bytes 50-99/1000", contentLength = "50")
        )

        assertTrue(decision is ResumeDecision.Reject)
    }

    // ---------------------------------------------------------------------
    // Offset greater than zero
    // ---------------------------------------------------------------------

    @Test
    fun `a matching http 206 appends at the requested offset when a validator authorises it`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(
                206,
                contentRange = "bytes 500-999/1000",
                contentLength = "500",
                etag = "\"abc\""
            ),
            storedValidator = ResourceValidator(etag = "\"abc\"", lastModified = null)
        )

        assertTrue(decision is ResumeDecision.AppendAt)
        assertEquals(500L, decision.writeOffset)
        assertTrue(!decision.truncatePartial)
        assertEquals(500L, decision.expectedBodyLength)
        assertEquals(1000L, decision.expectedTotal)
    }

    @Test
    fun `an http 206 with no validator restarts from zero`() {
        // Without a validator the bytes on disk cannot be attributed to the
        // resource, so they must not be combined with the new body.
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(206, contentRange = "bytes 500-999/1000", contentLength = "500")
        )

        assertTrue(decision is ResumeDecision.RestartFromZero)
        assertEquals(0L, decision.writeOffset)
    }

    @Test
    fun `an http 206 whose range starts at the wrong offset is rejected`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(
                206,
                contentRange = "bytes 400-999/1000",
                contentLength = "600",
                etag = "\"abc\""
            ),
            storedValidator = ResourceValidator(etag = "\"abc\"", lastModified = null)
        )

        assertTrue(decision is ResumeDecision.Reject)
    }

    @Test
    fun `an http 200 after a range request restarts from zero`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(200, contentLength = "1000", etag = "\"abc\""),
            storedValidator = ResourceValidator(etag = "\"abc\"", lastModified = null)
        )

        assertTrue(decision is ResumeDecision.RestartFromZero)
        assertEquals(0L, decision.writeOffset)
        assertTrue(decision.truncatePartial)
        assertEquals(1000L, decision.expectedTotal)
    }

    @Test
    fun `http 416 is rejected`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(416, contentRange = "bytes */1000")
        )

        assertTrue(decision is ResumeDecision.Reject)
    }

    @Test
    fun `an unexpected status is rejected`() {
        assertTrue(
            ResumePolicy.decide(0L, head(500)) is ResumeDecision.Reject
        )
        assertTrue(
            ResumePolicy.decide(0L, head(404)) is ResumeDecision.Reject
        )
        assertTrue(
            ResumePolicy.decide(0L, head(302)) is ResumeDecision.Reject
        )
    }

    // ---------------------------------------------------------------------
    // Header consistency
    // ---------------------------------------------------------------------

    @Test
    fun `a content length that disagrees with the range length is rejected`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(206, contentRange = "bytes 0-99/1000", contentLength = "42")
        )

        assertTrue(decision is ResumeDecision.Reject)
    }

    @Test
    fun `a content length matching the range length is accepted`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(206, contentRange = "bytes 0-99/1000", contentLength = "100")
        )

        assertTrue(decision is ResumeDecision.FreshWrite)
    }

    @Test
    fun `a range that extends past a known total is rejected`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(206, contentRange = "bytes 0-1000/1000")
        )

        assertTrue(decision is ResumeDecision.Reject)
    }

    @Test
    fun `a total that contradicts the known total is rejected`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(206, contentRange = "bytes 0-99/2000"),
            knownTotal = 1000L
        )

        assertTrue(decision is ResumeDecision.Reject)
    }

    @Test
    fun `a total that matches the known total is accepted`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(206, contentRange = "bytes 0-99/1000"),
            knownTotal = 1000L
        )

        assertTrue(decision is ResumeDecision.FreshWrite)
    }

    @Test
    fun `an unknown total is treated as unknown and not as a number`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(206, contentRange = "bytes 0-99/*")
        )

        assertTrue(decision is ResumeDecision.FreshWrite)
        assertNull(decision.expectedTotal)
        assertEquals(100L, decision.expectedBodyLength)
    }

    @Test
    fun `an unknown total can be filled in later without changing the decision`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(
                206,
                contentRange = "bytes 500-999/*",
                etag = "\"abc\""
            ),
            storedValidator = ResourceValidator(etag = "\"abc\"", lastModified = null)
        )

        val filled = decision.withTotal(1000L)

        assertTrue(filled is ResumeDecision.AppendAt)
        assertEquals(500L, filled.writeOffset)
        assertEquals(1000L, filled.expectedTotal)
    }

    @Test
    fun `a rejected decision is never turned into a write by a total`() {
        val decision = ResumePolicy.decide(0L, head(416))

        val filled = decision.withTotal(1000L)

        assertTrue(filled is ResumeDecision.Reject)
    }

    // ---------------------------------------------------------------------
    // Content-Range parsing
    // ---------------------------------------------------------------------

    @Test
    fun `a valid content range parses`() {
        val parsed = ContentRangeParser.parse("bytes 100-199/1000")

        assertEquals(100L, parsed?.start)
        assertEquals(199L, parsed?.end)
        assertEquals(1000L, parsed?.total)
        assertEquals(100L, parsed?.declaredLength)
    }

    @Test
    fun `an unknown total parses as null`() {
        val parsed = ContentRangeParser.parse("bytes 0-99/*")

        assertEquals(0L, parsed?.start)
        assertEquals(99L, parsed?.end)
        assertNull(parsed?.total)
    }

    @Test
    fun `malformed content ranges do not parse`() {
        assertNull(ContentRangeParser.parse(null))
        assertNull(ContentRangeParser.parse(""))
        assertNull(ContentRangeParser.parse("bytes"))
        assertNull(ContentRangeParser.parse("bytes 100-199"))
        assertNull(ContentRangeParser.parse("items 100-199/1000"))
        assertNull(ContentRangeParser.parse("bytes abc-def/1000"))
        assertNull(ContentRangeParser.parse("bytes 100-199/abc"))
    }

    @Test
    fun `an impossible range does not parse`() {
        // end before start
        assertNull(ContentRangeParser.parse("bytes 200-100/1000"))
        // a total of zero
        assertNull(ContentRangeParser.parse("bytes 0-0/0"))
    }

    @Test
    fun `a range reaching past the total does not parse`() {
        assertNull(ContentRangeParser.parse("bytes 0-1000/1000"))
    }

    @Test
    fun `header lookup is case insensitive`() {
        val head = ResponseHead(
            status = 206,
            headers = mapOf("content-range" to "bytes 0-99/1000")
        )

        assertEquals(1000L, head.contentRange?.total)
    }
}
