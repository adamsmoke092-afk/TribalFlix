package com.tribalflix.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [ResourceValidator] and the validator rules in [ResumePolicy].
 *
 * Pure JVM — no network, no Android.
 */
class ResourceValidatorTest {

    private fun head(
        status: Int,
        contentRange: String? = null,
        contentLength: String? = null,
        etag: String? = null,
        lastModified: String? = null
    ): ResponseHead {
        val headers = LinkedHashMap<String, String>()
        contentRange?.let { headers["Content-Range"] = it }
        contentLength?.let { headers["Content-Length"] = it }
        etag?.let { headers["ETag"] = it }
        lastModified?.let { headers["Last-Modified"] = it }
        return ResponseHead(status = status, headers = headers)
    }

    // ---------------------------------------------------------------------
    // The validator itself
    // ---------------------------------------------------------------------

    @Test
    fun `a strong etag is used as the if-range value`() {
        val validator = ResourceValidator(etag = "\"abc123\"", lastModified = null)

        assertEquals("\"abc123\"", validator.strongEtag)
        assertEquals("\"abc123\"", validator.ifRangeValue)
        assertTrue(validator.isUsable)
    }

    @Test
    fun `a weak etag is never used as a validator`() {
        val validator = ResourceValidator(etag = "W/\"abc123\"", lastModified = null)

        assertNull(validator.strongEtag)
        assertNull(validator.ifRangeValue)
        assertFalse(validator.isUsable)
        assertTrue(validator.hasWeakEtagOnly)
    }

    @Test
    fun `last modified is the fallback when there is no strong etag`() {
        val validator = ResourceValidator(
            etag = null,
            lastModified = "Wed, 21 Oct 2026 07:28:00 GMT"
        )

        assertEquals("Wed, 21 Oct 2026 07:28:00 GMT", validator.ifRangeValue)
        assertTrue(validator.isUsable)
    }

    @Test
    fun `last modified is the fallback when the etag is weak`() {
        val validator = ResourceValidator(
            etag = "W/\"abc\"",
            lastModified = "Wed, 21 Oct 2026 07:28:00 GMT"
        )

        assertEquals("Wed, 21 Oct 2026 07:28:00 GMT", validator.ifRangeValue)
    }

    @Test
    fun `a strong etag is preferred over last modified`() {
        val validator = ResourceValidator(
            etag = "\"strong\"",
            lastModified = "Wed, 21 Oct 2026 07:28:00 GMT"
        )

        assertEquals("\"strong\"", validator.ifRangeValue)
    }

    @Test
    fun `no headers at all means no validator`() {
        val validator = ResourceValidator.from(head(200))

        assertFalse(validator.isUsable)
        assertNull(validator.ifRangeValue)
    }

    @Test
    fun `matching validators match`() {
        val a = ResourceValidator(etag = "\"abc\"", lastModified = null)
        val b = ResourceValidator(etag = "\"abc\"", lastModified = null)

        assertTrue(a.matches(b))
    }

    @Test
    fun `different validators do not match`() {
        val a = ResourceValidator(etag = "\"abc\"", lastModified = null)
        val b = ResourceValidator(etag = "\"xyz\"", lastModified = null)

        assertFalse(a.matches(b))
    }

    @Test
    fun `validators with nothing comparable do not match`() {
        // A missing value is not evidence of a match, so it must not report
        // one.
        val a = ResourceValidator(etag = "\"abc\"", lastModified = null)
        val b = ResourceValidator(etag = null, lastModified = null)

        assertFalse(a.matches(b))
    }

    @Test
    fun `last modified values are compared when there is no etag`() {
        val a = ResourceValidator(etag = null, lastModified = "date-a")
        val same = ResourceValidator(etag = null, lastModified = "date-a")
        val different = ResourceValidator(etag = null, lastModified = "date-b")

        assertTrue(a.matches(same))
        assertFalse(a.matches(different))
    }

    // ---------------------------------------------------------------------
    // The policy
    // ---------------------------------------------------------------------

    @Test
    fun `a matching validator allows the resume to be appended`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(
                status = 206,
                contentRange = "bytes 500-999/1000",
                contentLength = "500",
                etag = "\"abc\""
            ),
            knownTotal = 1000L,
            storedValidator = ResourceValidator(etag = "\"abc\"", lastModified = null)
        )

        assertTrue(decision is ResumeDecision.AppendAt)
        assertEquals(500L, decision.writeOffset)
    }

    @Test
    fun `a changed validator rejects the response`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(
                status = 206,
                contentRange = "bytes 500-999/1000",
                contentLength = "500",
                etag = "\"different\""
            ),
            knownTotal = 1000L,
            storedValidator = ResourceValidator(etag = "\"abc\"", lastModified = null)
        )

        assertTrue(decision is ResumeDecision.Reject)
    }

    @Test
    fun `a response with no validator and no stored validator restarts from zero`() {
        // Without a validator the bytes on disk cannot be attributed to the
        // resource, so they must not be combined with the new body.
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(
                status = 206,
                contentRange = "bytes 500-999/1000",
                contentLength = "500"
            ),
            knownTotal = 1000L,
            storedValidator = ResourceValidator.NONE
        )

        assertTrue(decision is ResumeDecision.RestartFromZero)
        assertEquals(0L, decision.writeOffset)
    }

    @Test
    fun `a stored validator with a response that has none is not a mismatch`() {
        // The server stopped sending the header. That is not proof the
        // resource changed, so the stored validator is used for the check.
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(
                status = 206,
                contentRange = "bytes 500-999/1000",
                contentLength = "500"
            ),
            knownTotal = 1000L,
            storedValidator = ResourceValidator(etag = "\"abc\"", lastModified = null)
        )

        assertTrue(decision is ResumeDecision.AppendAt)
    }

    @Test
    fun `a weak etag alone does not authorise a resume`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(
                status = 206,
                contentRange = "bytes 500-999/1000",
                contentLength = "500",
                etag = "W/\"abc\""
            ),
            knownTotal = 1000L,
            storedValidator = ResourceValidator.NONE
        )

        // A weak etag is not a validator, so the resume is not safe.
        assertTrue(decision is ResumeDecision.RestartFromZero)
    }

    @Test
    fun `a 200 answer to a resume restarts from zero`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(status = 200, contentLength = "1000", etag = "\"abc\""),
            knownTotal = 1000L,
            storedValidator = ResourceValidator(etag = "\"abc\"", lastModified = null)
        )

        assertTrue(decision is ResumeDecision.RestartFromZero)
        assertEquals(0L, decision.writeOffset)
    }

    @Test
    fun `a 200 answer at offset zero is a fresh write`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(status = 200, contentLength = "1000")
        )

        assertTrue(decision is ResumeDecision.FreshWrite)
    }

    @Test
    fun `an inconsistent total is rejected even with a matching validator`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 500L,
            head = head(
                status = 206,
                contentRange = "bytes 500-999/2000",
                contentLength = "500",
                etag = "\"abc\""
            ),
            knownTotal = 1000L,
            storedValidator = ResourceValidator(etag = "\"abc\"", lastModified = null)
        )

        assertTrue(decision is ResumeDecision.Reject)
    }

    @Test
    fun `the if-range value is carried on the decision`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(status = 200, contentLength = "1000", etag = "\"abc\"")
        )

        assertEquals("\"abc\"", decision.ifRangeValue)
    }

    @Test
    fun `a weak etag is not carried as an if-range value`() {
        val decision = ResumePolicy.decide(
            requestedOffset = 0L,
            head = head(status = 200, contentLength = "1000", etag = "W/\"abc\"")
        )

        assertNull(decision.ifRangeValue)
    }
}
