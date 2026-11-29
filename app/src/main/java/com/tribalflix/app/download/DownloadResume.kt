package com.tribalflix.app.download

/**
 * The parts of an HTTP response that decide how a download body may be used.
 *
 * Deliberately free of OkHttp types so the validation rules can be exercised
 * by plain JVM unit tests.
 */
data class ResponseHead(
    val status: Int,
    val headers: Map<String, String>
) {
    /** Case-insensitive header lookup. */
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /** The declared body length, or null when the server did not declare one. */
    val contentLength: Long?
        get() = header("Content-Length")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

    /** The parsed Content-Range header, or null when absent or malformed. */
    val contentRange: ParsedRange?
        get() = ContentRangeParser.parse(header("Content-Range"))
}

/**
 * A parsed `Content-Range` header.
 *
 * @param total the resource size, or null when the server declared it
 *   unknown (`*`). A null total is NOT zero — it means "not declared", and
 *   the caller must resolve it separately rather than compare against a
 *   fabricated number.
 */
data class ParsedRange(
    val start: Long,
    val end: Long,
    val total: Long?
) {
    /** The number of bytes this range covers. */
    val declaredLength: Long get() = end - start + 1
}

/** Parses `Content-Range: bytes <start>-<end>/<total>`. */
object ContentRangeParser {

    /**
     * Parses the header, returning null when it is absent, malformed, or
     * describes an impossible range.
     *
     * Rejected as malformed:
     *  - anything that is not `bytes <start>-<end>/<total>`,
     *  - a negative or non-numeric start/end,
     *  - `end < start` (an impossible range),
     *  - a total that is not a positive number or `*`,
     *  - `end >= total` when the total is known (the range extends beyond the
     *    resource).
     */
    fun parse(header: String?): ParsedRange? {
        if (header.isNullOrBlank()) return null
        val text = header.trim()
        if (!text.startsWith("bytes ", ignoreCase = true)) return null
        val body = text.substring("bytes ".length).trim()
        val slash = body.indexOf('/')
        if (slash <= 0) return null
        val rangePart = body.substring(0, slash).trim()
        val totalPart = body.substring(slash + 1).trim()
        if (totalPart.isEmpty()) return null

        val dash = rangePart.indexOf('-')
        if (dash <= 0) return null
        val startText = rangePart.substring(0, dash).trim()
        val endText = rangePart.substring(dash + 1).trim()

        val start = startText.toLongOrNull() ?: return null
        val end = endText.toLongOrNull() ?: return null
        if (start < 0 || end < 0) return null
        if (end < start) return null

        val total: Long? = if (totalPart == "*") {
            null
        } else {
            val parsed = totalPart.toLongOrNull() ?: return null
            if (parsed <= 0) return null
            // A range that reaches past the end of the resource is impossible.
            if (end >= parsed) return null
            parsed
        }

        return ParsedRange(start = start, end = end, total = total)
    }
}

/**
 * What the download engine should do with a response body.
 *
 * Every decision is made from the response HEADERS alone. No branch of this
 * type permits writing bytes before the headers have been validated — a
 * rejected response never reaches the file at all.
 */
sealed class ResumeDecision {

    /** Where the body must be written. */
    abstract val writeOffset: Long

    /** Whether the partial file must be truncated before writing. */
    abstract val truncatePartial: Boolean

    /** The number of body bytes the response declares, or null if undeclared. */
    abstract val expectedBodyLength: Long?

    /** The total size of the resource, or null when it is not known yet. */
    abstract val expectedTotal: Long?

    /** A human-readable explanation, persisted on the download row. */
    abstract val reason: String?

    /**
     * The validator to send in `If-Range` with the resume request, or null.
     *
     * Present only when the response confirms the resource is unchanged, so
     * the server itself can refuse to serve a partial of different bytes.
     */
    abstract val ifRangeValue: String?

    /**
     * Write the whole body from byte zero.
     *
     * Used when no offset was requested (offset 0) and the server answered
     * with the complete resource.
     */
    data class FreshWrite(
        override val expectedBodyLength: Long?,
        override val expectedTotal: Long?,
        override val reason: String? = null,
        override val ifRangeValue: String? = null
    ) : ResumeDecision() {
        override val writeOffset: Long get() = 0L
        override val truncatePartial: Boolean get() = true
    }

    /**
     * Append the body at [offset], which must be exactly the offset that was
     * requested and exactly where the partial file currently ends.
     */
    data class AppendAt(
        override val writeOffset: Long,
        override val expectedBodyLength: Long?,
        override val expectedTotal: Long?,
        override val reason: String? = null,
        override val ifRangeValue: String? = null
    ) : ResumeDecision() {
        override val truncatePartial: Boolean get() = false
    }

    /**
     * The server ignored the Range request and sent the whole resource.
     *
     * The existing partial bytes are discarded and the body is written from
     * zero. This is the only path that throws away partial progress, and it
     * does so precisely because the server is about to send those bytes again.
     */
    data class RestartFromZero(
        override val expectedBodyLength: Long?,
        override val expectedTotal: Long?,
        override val reason: String,
        override val ifRangeValue: String? = null
    ) : ResumeDecision() {
        override val writeOffset: Long get() = 0L
        override val truncatePartial: Boolean get() = true
    }

    /**
     * The response must not be used.
     *
     * No bytes are written, the partial file is left exactly as it was, and
     * the reason is recorded on the download row.
     */
    data class Reject(override val reason: String) : ResumeDecision() {
        override val writeOffset: Long get() = 0L
        override val truncatePartial: Boolean get() = false
        override val expectedBodyLength: Long? get() = null
        override val expectedTotal: Long? get() = null
        override val ifRangeValue: String? get() = null
    }

    /**
     * The same decision with a known total.
     *
     * Used when the total was unknown from the response headers and was
     * resolved by the separate probe request. The decision to write is
     * unchanged; only the value the completion check compares against is
     * filled in.
     */
    fun withTotal(total: Long): ResumeDecision = when (this) {
        is FreshWrite -> copy(expectedTotal = total)
        is AppendAt -> copy(expectedTotal = total)
        is RestartFromZero -> copy(expectedTotal = total)
        is Reject -> this
    }
}

/**
 * Decides how a response body may be used, from the headers alone.
 *
 * The rules, in full:
 *
 *  - offset 0, HTTP 200: fresh write.
 *  - offset 0, HTTP 206: accepted only with a valid Content-Range starting
 *    at byte 0.
 *  - offset > 0, HTTP 206: accepted only when the Content-Range starts at
 *    exactly the requested offset.
 *  - offset > 0, HTTP 200: the server ignored the Range request, so the
 *    partial is truncated and the transfer restarts from zero.
 *  - HTTP 416: rejected.
 *  - Any other status: rejected.
 *  - A malformed or mismatched Content-Range: rejected.
 *  - A total that contradicts the total already known for this download:
 *    rejected — the resource changed underneath the transfer.
 *  - A range that extends past a known total: rejected.
 *  - On HTTP 206, a Content-Length that disagrees with the range length:
 *    rejected.
 *
 * **Resource identity.** A resume is only safe when the bytes already on
 * disk belong to the resource this response serves. The size check above is
 * an additional check, NOT proof of identity: two different encodes of the
 * same title can have identical lengths.
 *
 * The identity rules are:
 *  - when a validator was stored for this download, the response's own
 *    validator must match it, otherwise the response is rejected;
 *  - when the response carries a validator and the stored one does not, the
 *    stored one is adopted — the server has now identified the resource;
 *  - when the response carries NO validator at all, there is nothing to
 *    compare, so a resume at a non-zero offset is NOT safe: the partial may
 *    belong to different bytes. The transfer restarts from zero instead.
 */
object ResumePolicy {

    /**
     * @param requestedOffset the offset the request asked for, derived from
     *   the length of the partial file.
     * @param head the response headers.
     * @param knownTotal the total recorded for this download from an earlier
     *   response, or null when nothing is known yet.
     * @param storedValidator the validator recorded for this download from
     *   the initial response, or null when there is none.
     */
    fun decide(
        requestedOffset: Long,
        head: ResponseHead,
        knownTotal: Long? = null,
        storedValidator: ResourceValidator = ResourceValidator.NONE
    ): ResumeDecision {
        require(requestedOffset >= 0) { "requestedOffset must not be negative" }

        val responseValidator = ResourceValidator.from(head)

        return when (head.status) {
            200 -> {
                val length = head.contentLength
                if (requestedOffset > 0L) {
                    // The server answered with the whole resource instead of
                    // the requested range. It may be the same bytes or not,
                    // so the partial is discarded and the body is written
                    // from zero. This is the safe reading of a 200 to a
                    // resume request: never append.
                    ResumeDecision.RestartFromZero(
                        expectedBodyLength = length,
                        expectedTotal = length ?: knownTotal,
                        reason = "server ignored the Range request; restarted from zero",
                        ifRangeValue = responseValidator.ifRangeValue
                    )
                } else {
                    ResumeDecision.FreshWrite(
                        expectedBodyLength = length,
                        expectedTotal = length ?: knownTotal,
                        ifRangeValue = responseValidator.ifRangeValue
                    )
                }
            }

            206 -> {
                val range = head.contentRange
                    ?: return ResumeDecision.Reject(
                        "HTTP 206 without a valid Content-Range header"
                    )

                if (range.start != requestedOffset) {
                    return ResumeDecision.Reject(
                        "HTTP 206 Content-Range starts at ${range.start}, " +
                            "expected $requestedOffset"
                    )
                }

                if (range.total != null && knownTotal != null && range.total != knownTotal) {
                    return ResumeDecision.Reject(
                        "resource size changed during download " +
                            "(${range.total} != $knownTotal)"
                    )
                }

                val declaredLength = range.declaredLength
                val contentLength = head.contentLength
                if (contentLength != null && contentLength != declaredLength) {
                    return ResumeDecision.Reject(
                        "Content-Length $contentLength does not match " +
                            "Content-Range length $declaredLength"
                    )
                }

                // The validator check. A stored validator that the response
                // contradicts means the resource changed and the partial
                // cannot be continued.
                if (storedValidator.isUsable && responseValidator.isUsable &&
                    !storedValidator.matches(responseValidator)
                ) {
                    return ResumeDecision.Reject(
                        "the resource changed during the download " +
                            "(validator mismatch)"
                    )
                }

                // No validator on either side: the bytes cannot be
                // attributed, so a non-zero offset cannot be continued.
                if (requestedOffset > 0L && !responseValidator.isUsable &&
                    !storedValidator.isUsable
                ) {
                    return ResumeDecision.RestartFromZero(
                        expectedBodyLength = declaredLength,
                        expectedTotal = range.total ?: knownTotal,
                        reason = "the server sent no resource validator; " +
                            "restarted from zero rather than combine bytes",
                        ifRangeValue = null
                    )
                }

                val total = range.total ?: knownTotal
                if (requestedOffset > 0L) {
                    ResumeDecision.AppendAt(
                        writeOffset = requestedOffset,
                        expectedBodyLength = declaredLength,
                        expectedTotal = total,
                        ifRangeValue = responseValidator.ifRangeValue
                    )
                } else {
                    ResumeDecision.FreshWrite(
                        expectedBodyLength = declaredLength,
                        expectedTotal = total,
                        ifRangeValue = responseValidator.ifRangeValue
                    )
                }
            }

            416 -> ResumeDecision.Reject(
                "HTTP 416: the requested range is not satisfiable"
            )

            else -> ResumeDecision.Reject("unexpected HTTP status ${head.status}")
        }
    }
}
