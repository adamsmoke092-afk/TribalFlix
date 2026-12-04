package com.tribalflix.app.api.model

import org.json.JSONObject

/**
 * The subject models — what one search result or one subject's details
 * carry.
 *
 * **Stage 3.** Plain data classes with no behaviour. The field names and
 * the fallbacks are the reference's, copied exactly from `search.py:37–41`
 * (the search result) and `search.py:60–74` (the details).
 *
 * `director`, `stars`, `audios` and `prints` are **not** given typed fields:
 * `FINDINGS.md:192` lists them, but **the reference never parses any of
 * them** and no fixture yet shows their shape, so a typed field would be
 * an invention. They remain reachable verbatim through [SubjectDetails.raw],
 * so no information is lost.
 */

/** One search result — a subject, projected. */
data class SubjectSummary(
    val subjectId: String,
    val title: String?,            // title | name          (search.py:39)
    val posterUrl: String?,        // cover.url             (playlist.py:47)
    val subjectType: Int,          // subjectType | stype    (search.py:40)
    val year: Int?,                // releaseDate[:4] | year (search.py:41)
    val rating: Double?,           // imdbRatingValue | rating (search.py:65)
    val seriesSeasonCount: Int?,   // seNum | season         (search.py:46)
    /**
     * The subject object, verbatim — every field the API sent, including
     * ones this model does not name. Present so "the feed preserves the
     * nested data" (§5.4.3) is literally true rather than aspirational.
     */
    val raw: JSONObject? = null
)

/** One subject's details. */
data class SubjectDetails(
    val subjectId: String,
    val title: String?,
    val posterUrl: String?,        // cover.url
    val year: Int?,
    val rating: Double?,
    val synopsis: String?,         // description | intro   (search.py:74)
    val durationSeconds: Long?,    // the raw API value     (search.py:66)
    val durationMinutes: Int?,     // durationSeconds / 60  (search.py:67)
    val genres: List<String>,      // genre | genres, list or scalar (search.py:68)
    val subjectType: Int,
    /** The whole subject object, verbatim. */
    val raw: JSONObject
)
