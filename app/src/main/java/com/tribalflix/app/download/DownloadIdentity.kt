package com.tribalflix.app.download

/**
 * The identity of a single download.
 *
 * A download is uniquely identified by four things:
 *  - the MovieBox subject id (the title),
 *  - the season number (0 for a movie),
 *  - the episode number (0 for a movie),
 *  - the resolution/quality.
 *
 * The title is deliberately NOT part of the identity. Display titles are not
 * unique ("The Office" exists twice), they change, and two different subjects
 * can share one — so a title-derived key silently merges downloads.
 *
 * The four components are stored as separate database columns; [key] is the
 * machine form used as the Room primary key.
 */
data class DownloadIdentity(
    val subjectId: String,
    val season: Int,
    val episode: Int,
    val resolution: String
) {

    /**
     * A collision-safe encoding of the four components.
     *
     * The components are joined with a length prefix rather than a bare
     * delimiter. A delimiter join is ambiguous when a component can contain
     * the delimiter: `("a|1", 2, 3, "4")` and `("a", 1, 2, "3|4")` both
     * render as `a|1|2|3|4` and would be treated as the same download. The
     * length prefix makes the encoding injective — the byte length of a
     * component is written before the component itself, so the boundaries are
     * always recoverable.
     *
     * [season] and [episode] are bounded non-negative integers with no
     * separator characters, so they need no escaping.
     *
     * The `mb1:` prefix leaves room to change the scheme later without
     * colliding with keys written by an earlier version.
     */
    val key: String
        get() = buildString {
            append(KEY_PREFIX)
            // The length is in characters, matching what the parser reads
            // back. Using the byte length here would make a subject id with
            // a non-ASCII character parse to the wrong string.
            append(subjectId.length)
            append(':')
            append(subjectId)
            append(':')
            append(season)
            append(':')
            append(episode)
            append(':')
            append(resolution)
        }

    /** True when this identity refers to a specific episode rather than a movie. */
    val isEpisode: Boolean
        get() = season > 0 || episode > 0

    /**
     * A deterministic 64-bit suffix derived from the canonical [key].
     *
     * Two different identities therefore get two different suffixes, which is
     * what makes a file name derived from them collision-safe: the readable
     * part of a name (title, season, episode, resolution) is not unique —
     * two subjects can share a title, and the sanitiser maps different titles
     * onto the same string.
     *
     * The hash is taken over the canonical key, so it is stable across
     * devices and across runs: the same download always produces the same
     * file name, with no database lookup and no dependence on what else
     * happens to exist.
     */
    val shortHash: String
        get() = sha256Hex(key).take(HASH_HEX_LENGTH)

    companion object {
        const val KEY_PREFIX = "mb1:"

        /** Longest accepted subject id — MovieBox ids are 19-digit integers. */
        const val MAX_SUBJECT_ID_LENGTH = 64

        /** Longest accepted resolution label, e.g. "1080p". */
        const val MAX_RESOLUTION_LENGTH = 8

        /** Resolution labels look like `1080p`, `720`, `unknown`. */
        private val RESOLUTION_PATTERN = Regex("^[A-Za-z0-9]{1,8}p?$")

        /** Hex characters of the identity hash kept in a file name: 64 bits. */
        const val HASH_HEX_LENGTH = 16

        private val HEX_DIGITS = "0123456789abcdef".toCharArray()

        /**
         * The SHA-256 of [value], as lowercase hex.
         *
         * `MessageDigest` ships with the platform, so this adds no dependency.
         * SHA-256 is required by every Android release, so the lookup cannot
         * fail in practice; if it somehow does, the failure is loud rather
         * than silently degrading to a weaker hash.
         */
        internal fun sha256Hex(value: String): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
            val out = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val b = digest[i].toInt() and 0xff
                out[i * 2] = HEX_DIGITS[b ushr 4]
                out[i * 2 + 1] = HEX_DIGITS[b and 0x0f]
            }
            return String(out)
        }

        /**
         * Builds an identity, validating every component.
         *
         * @throws IllegalArgumentException when a component is invalid. A bad
         *   component must fail loudly here rather than produce a key that
         *   silently merges two different downloads.
         */
        fun of(
            subjectId: String,
            season: Int,
            episode: Int,
            resolution: String
        ): DownloadIdentity {
            val id = subjectId.trim()
            require(id.isNotEmpty()) { "subjectId must not be blank" }
            require(id.length <= MAX_SUBJECT_ID_LENGTH) {
                "subjectId must be at most $MAX_SUBJECT_ID_LENGTH characters"
            }
            require(season >= 0) { "season must not be negative (was $season)" }
            require(episode >= 0) { "episode must not be negative (was $episode)" }
            val res = resolution.trim()
            require(res.isNotEmpty()) { "resolution must not be blank" }
            require(res.length <= MAX_RESOLUTION_LENGTH) {
                "resolution must be at most $MAX_RESOLUTION_LENGTH characters"
            }
            require(RESOLUTION_PATTERN.matches(res)) {
                "resolution '$res' must match ${RESOLUTION_PATTERN.pattern}"
            }
            return DownloadIdentity(id, season, episode, res)
        }

        /**
         * Parses a [key] back into its components.
         *
         * Returns null when the key is malformed. Used by tests to prove the
         * encoding round-trips.
         */
        fun parse(key: String): DownloadIdentity? {
            if (!key.startsWith(KEY_PREFIX)) return null
            var cursor = KEY_PREFIX.length
            val subjectId = readLengthPrefixed(key, cursor) ?: return null
            // The cursor sits on the separator that follows the subject id,
            // so the season starts one character further on.
            cursor = subjectId.second
            if (cursor >= key.length || key[cursor] != ':') return null
            cursor++
            val season = readUntil(key, cursor, ':') ?: return null
            cursor = season.second
            val episode = readUntil(key, cursor, ':') ?: return null
            cursor = episode.second
            val resolution = key.substring(cursor)
            if (resolution.isEmpty()) return null
            return try {
                DownloadIdentity(
                    subjectId = subjectId.first,
                    season = season.first.toInt(),
                    episode = episode.first.toInt(),
                    resolution = resolution
                )
            } catch (e: NumberFormatException) {
                null
            }
        }

        /** Reads `<charLength>:<value>` starting at [cursor]; returns value and the new cursor. */
        private fun readLengthPrefixed(key: String, cursor: Int): Pair<String, Int>? {
            val separator = key.indexOf(':', cursor)
            if (separator <= cursor) return null
            val length = key.substring(cursor, separator).toIntOrNull() ?: return null
            if (length < 0) return null
            val valueStart = separator + 1
            val valueEnd = valueStart + length
            if (valueEnd > key.length) return null
            return key.substring(valueStart, valueEnd) to valueEnd
        }

        /** Reads up to the next [delimiter]; returns value and the cursor after it. */
        private fun readUntil(key: String, cursor: Int, delimiter: Char): Pair<String, Int>? {
            val end = key.indexOf(delimiter, cursor)
            if (end < 0) return null
            return key.substring(cursor, end) to (end + 1)
        }
    }
}
