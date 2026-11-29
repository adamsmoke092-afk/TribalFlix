package com.tribalflix.app.download

/**
 * The validator that identifies the resource behind a download.
 *
 * A validator is what makes a resume SAFE. Without one, the bytes already on
 * disk cannot be attributed to the resource a freshly resolved URL now
 * serves, and appending to them would combine two different files.
 *
 * Two headers can act as a validator:
 *  - a STRONG `ETag` (one that does not begin with `W/`), which identifies
 *    the exact bytes;
 *  - `Last-Modified`, used when there is no strong ETag.
 *
 * A weak ETag (`W/"..."`) explicitly does NOT guarantee byte-for-byte
 * identity, so it is never used as a validator — not for `If-Range`, and not
 * for the comparison that decides whether a resumed response is acceptable.
 *
 * **The MovieBox CDN's support for ETag, Last-Modified and If-Range is not
 * established.** The reference implementation never inspects those headers.
 * Every rule here therefore has a safe fallback: when there is no usable
 * validator, the download restarts from byte zero rather than combining
 * bytes from potentially different resources.
 */
data class ResourceValidator(
    /** The raw ETag header value, or null. May be weak. */
    val etag: String?,

    /** The raw Last-Modified header value, or null. */
    val lastModified: String?
) {
    /** The strong ETag, or null when there is none or it is weak. */
    val strongEtag: String?
        get() = etag?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith(WEAK_PREFIX, ignoreCase = true) }

    /** Whether the ETag is present but weak, and so unusable. */
    val hasWeakEtagOnly: Boolean
        get() = etag?.trim()?.takeIf { it.isNotEmpty() }?.startsWith(WEAK_PREFIX, ignoreCase = true) == true &&
            strongEtag == null

    /** The value to send in an `If-Range` header, or null when there is none. */
    val ifRangeValue: String?
        get() = strongEtag ?: lastModified?.trim()?.takeIf { it.isNotEmpty() }

    /** True when this validator can be used to check a resumed response. */
    val isUsable: Boolean
        get() = ifRangeValue != null

    /**
     * Whether this validator and [other] describe the same resource.
     *
     * Two validators are compared only when both sides carry a comparable
     * value. A missing value on either side is not evidence of a difference,
     * so it is not treated as one — but it also cannot confirm a match.
     */
    fun matches(other: ResourceValidator): Boolean {
        val mine = strongEtag
        val theirs = other.strongEtag
        if (mine != null && theirs != null) return mine == theirs
        val myDate = lastModified?.trim()?.takeIf { it.isNotEmpty() }
        val theirDate = other.lastModified?.trim()?.takeIf { it.isNotEmpty() }
        if (myDate != null && theirDate != null) return myDate == theirDate
        // Nothing comparable on both sides: the check cannot confirm a
        // match, so it must not report one either.
        return false
    }

    companion object {
        const val WEAK_PREFIX = "W/"

        /** The validator carried by a response's headers, if any. */
        fun from(head: ResponseHead): ResourceValidator =
            ResourceValidator(
                etag = head.header("ETag"),
                lastModified = head.header("Last-Modified")
            )

        /** No validator at all. */
        val NONE = ResourceValidator(null, null)
    }
}
