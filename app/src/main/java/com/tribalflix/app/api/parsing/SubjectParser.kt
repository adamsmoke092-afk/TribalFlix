package com.tribalflix.app.api.parsing

import com.tribalflix.app.api.model.SubjectDetails
import com.tribalflix.app.api.model.SubjectSummary
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger

/**
 * The subject rules — one subject's summary, a search-result collection and
 * one subject's details.
 *
 * **Stage 5.** Pure: a parsed body in, a typed model out. No network, no
 * I/O, no mutable global state, no client and no repository (§4.1 — the
 * transport retrieves, the parsing layer interprets).
 *
 * The field names and the fallbacks are the reference's, copied from
 * `search.py:37–74` and `client.py:369–376`:
 *
 *  - `subjectId`/`id`, `title`/`name`, `subjectType`/`stype`,
 *    `releaseDate`/`year`, `imdbRatingValue`/`rating`, `seNum`/`season`
 *    (`search.py:38–46`, `search.py:59–74`);
 *  - the poster from **`cover.url`** (`playlist.py:47`) — `cover` is an
 *    object, never a URL;
 *  - `description`/`intro` for the synopsis, `genre`/`genres` for the
 *    genres, and the duration in **seconds**, with the minutes derived by
 *    integer division (`search.py:66–68`).
 *
 * **The fallbacks are truthiness fall-throughs**, the way the reference's
 * `or` chains are: a missing, null, empty or zero value falls through to
 * the next candidate instead of being used as a value. The shared
 * [isFalsyJsonValue] helper carries that rule — it is the same helper the
 * resource rules use — so the two cannot disagree about what "falsy" means.
 * The **duration** is the one exception: a zero-second duration is a
 * measurement, not a missing value (§ [longOrNull]).
 *
 * **Nothing is invented.** `director`, `stars`, `audios` and `prints` are
 * not typed — the reference never parses them — and they stay reachable
 * verbatim through [SubjectDetails.raw]. A numeric field that is absent or
 * invalid stays **null**; it is never turned into a meaningful zero.
 *
 * **The numeric conversions are strict, by the plan's own integral rule**
 * (§5.2): a value is integral iff it is a **JSON integer** or a string of
 * decimal digits — "a JSON float is not a JSON integer", so `1080.0` is
 * not integral. A fractional value in an integer field is rejected rather
 * than truncated, an out-of-range value is rejected rather than wrapped,
 * and a non-finite rating is rejected — a rejected value is null, never a
 * manufactured zero.
 *
 * **The rule is stated on the RUNTIME TYPE, because that is what the wire
 * leaves behind.** Android's platform `JSONTokener` parses every
 * decimal-form token as a **`Double`**, so the source text of `2.0` and of
 * `2.0000000000000001` is gone before the body reaches this parser. A
 * `Double` therefore cannot be proven to be an integer, so it is rejected.
 * The JVM test parser keeps the same tokens as `BigDecimal`s, and those are
 * rejected too — **the two parsers agree**, and the rule never claims an
 * exactness the wire never carried.
 *
 * The one exception to the truthiness rule is the DURATION: it is a
 * measurement, not a presence flag, so a zero-second duration is a value
 * and not a missing one.
 */
internal object SubjectParser {

    /**
     * A string of decimal digits — §5.2's integral rule for a string
     * value.
     *
     * The plan's wording for the RESOLUTION field allows an optional
     * leading `-`; these subject fields have no meaningful negative value
     * (a subject type is 1 or 2, a season count is not negative, a
     * duration is not negative), so the grammar is the digits alone.
     * Leading zeros are digits and are accepted — "007" is the integer 7.
     */
    private val DIGITS_ONLY = Regex("""[0-9]+""")

    /**
     * One subject, projected.
     *
     * The projection is **shared**: the discovery feed parses its subjects
     * through this operation too (§10.1), so a feed subject and a search
     * result cannot drift apart.
     */
    fun parseSummary(subject: JSONObject): SubjectSummary {
        val id = text(subject.opt("subjectId")) ?: text(subject.opt("id")) ?: ""
        return SubjectSummary(
            subjectId = id,
            title = text(subject.opt("title")) ?: text(subject.opt("name")),
            posterUrl = posterUrlOf(subject),
            subjectType = intOrNull(subject.opt("subjectType"))
                ?: intOrNull(subject.opt("stype"))
                ?: 1,
            year = yearOf(subject),
            rating = doubleOrNull(subject.opt("imdbRatingValue"))
                ?: doubleOrNull(subject.opt("rating")),
            seriesSeasonCount = intOrNull(subject.opt("seNum"))
                ?: intOrNull(subject.opt("season")),
            // The whole subject, so every field the API sent survives.
            raw = subject
        )
    }

    /**
     * The subjects of a search response.
     *
     * The reference's precedence (`client.py:369–376`): the **first**
     * results object's `subjects` array, and only when that is not usable
     * the top-level `list`. The two collections are **never concatenated** —
     * the reference returns one or the other.
     *
     * A response carrying neither shape yields an **empty list**, not an
     * error.
     */
    fun parseSearchResults(body: JSONObject): List<SubjectSummary> {
        val results = body.optJSONArray("results")
        if (results != null && results.length() > 0) {
            val subjects = results.optJSONObject(0)?.optJSONArray("subjects")
            if (subjects != null) return summariesOf(subjects)
        }
        val list = body.optJSONArray("list")
        if (list != null) return summariesOf(list)
        return emptyList()
    }

    /**
     * One subject's details.
     *
     * The details endpoint answers with an envelope carrying a `subject`
     * object, or with the subject object itself (`search.py:59`). The
     * nested object is used when it is present and valid; otherwise the body
     * itself is parsed as the subject.
     */
    fun parseDetails(body: JSONObject): SubjectDetails {
        val subject = body.optJSONObject("subject") ?: body
        val duration = longOrNull(subject.opt("duration"))
        return SubjectDetails(
            subjectId = text(subject.opt("subjectId")) ?: text(subject.opt("id")) ?: "",
            title = text(subject.opt("title")) ?: text(subject.opt("name")),
            posterUrl = posterUrlOf(subject),
            year = yearOf(subject),
            rating = doubleOrNull(subject.opt("imdbRatingValue"))
                ?: doubleOrNull(subject.opt("rating")),
            synopsis = text(subject.opt("description")) ?: text(subject.opt("intro")),
            durationSeconds = duration,
            durationMinutes = minutesOf(duration),
            genres = genresOf(subject),
            subjectType = intOrNull(subject.opt("subjectType"))
                ?: intOrNull(subject.opt("stype"))
                ?: 1,
            raw = subject
        )
    }

    /** The subjects of one collection. A non-object entry is skipped. */
    private fun summariesOf(subjects: JSONArray): List<SubjectSummary> {
        val out = mutableListOf<SubjectSummary>()
        for (i in 0 until subjects.length()) {
            val subject = subjects.optJSONObject(i) ?: continue
            out += parseSummary(subject)
        }
        return out
    }

    /**
     * The poster URL — `cover.url`, then the flat `poster`/`posterUrl`.
     *
     * `cover` is an **object** (`playlist.py:47`), never a URL: a `cover`
     * that is not an object contributes nothing, and the flat fallbacks are
     * tried instead.
     */
    private fun posterUrlOf(subject: JSONObject): String? =
        text(subject.optJSONObject("cover")?.opt("url"))
            ?: text(subject.opt("poster"))
            ?: text(subject.opt("posterUrl"))

    /**
     * The year — the first four characters of `releaseDate`, else `year`
     * (`search.py:41`: `str(s.get("releaseDate") or s.get("year") or "")[:4]`).
     *
     * A value that is not a four-digit year is **not** a year: the next
     * candidate is tried, and a subject with no usable year keeps null.
     */
    private fun yearOf(subject: JSONObject): Int? {
        val release = subject.opt("releaseDate")
        if (!isFalsyJsonValue(release)) {
            val parsed = release?.toString()?.take(4)?.toIntOrNull()
            if (parsed != null) return parsed
        }
        val alt = subject.opt("year")
        if (!isFalsyJsonValue(alt)) {
            val parsed = alt?.toString()?.take(4)?.toIntOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    /**
     * The genres — `genre`, then `genres`; a JSON array or a scalar.
     *
     * The reference's `or` chain (`search.py:68`) is a Python-truthiness
     * fall-through, and Python treats an **empty list** as falsy — so an
     * empty `genre` array falls through to `genres`. [isFalsyJsonValue] is
     * deliberately scalar-only, so that one case is decided here.
     *
     * Only the shapes the model can hold are accepted: an array and a
     * scalar. An **object** is not a genre collection, so an object-valued
     * `genre` does not shadow a usable `genres` array — the fallback chain
     * continues.
     */
    private fun genresOf(subject: JSONObject): List<String> {
        val value = firstUsableGenre(subject) ?: return emptyList()
        return when (value) {
            is JSONArray -> {
                val array = value
                (0 until array.length()).mapNotNull { genreName(array.opt(it)) }
            }
            is String -> listOf(value)
            is Number -> listOf(value.toString())
            is Boolean -> listOf(value.toString())
            else -> emptyList()
        }
    }

    /**
     * The first of `genre`/`genres` that carries a value the genre model
     * can hold.
     *
     * A value is usable when it is a **non-empty array** or a **scalar**.
     * An object is not usable — the chain continues to the next key, so an
     * object-valued `genre` cannot shadow a valid `genres` array. An empty
     * array is not usable either, and falls through exactly as it did
     * before.
     */
    private fun firstUsableGenre(subject: JSONObject): Any? {
        for (name in listOf("genre", "genres")) {
            val value = subject.opt(name)
            if (isFalsyJsonValue(value)) continue
            if (value is JSONArray) {
                if (value.length() == 0) continue
                return value
            }
            if (value is JSONObject) continue     // an object is not a genre collection
            return value                          // a scalar
        }
        return null
    }

    /**
     * One genre name, or null when the entry is not one.
     *
     * A scalar becomes its text; a **nested object or array is not a genre
     * name** and is dropped rather than stringified into a JSON blob.
     */
    private fun genreName(value: Any?): String? {
        if (isFalsyJsonValue(value)) return null
        return when (value) {
            null -> null
            is String -> value
            is Number -> value.toString()
            is Boolean -> value.toString()
            else -> null
        }
    }

    /**
     * A usable string value, or null.
     *
     * A missing, null, empty or otherwise falsy value yields null, so the
     * caller falls through to the next candidate. A number is rendered as
     * text.
     */
    private fun text(value: Any?): String? {
        if (isFalsyJsonValue(value)) return null
        return when (value) {
            null -> null
            is String -> value
            else -> value.toString()
        }
    }

    /**
     * The duration in minutes, or null.
     *
     * The minutes are derived from the ACCEPTED seconds value — integer
     * division by 60, so 7200 seconds is 120 minutes and 0 seconds is 0
     * minutes.
     *
     * The conversion into the model's `Int` is range-checked: a duration
     * whose minutes do not fit is **null**, never a wrapped number.
     */
    private fun minutesOf(durationSeconds: Long?): Int? {
        if (durationSeconds == null) return null
        val minutes = durationSeconds.div(60)
        if (minutes < Int.MIN_VALUE.toLong() || minutes > Int.MAX_VALUE.toLong()) return null
        return minutes.toInt()
    }

    /**
     * An integer value, or null.
     *
     * **Only an integer-form number is accepted.** The plan's own integral
     * rule (§5.2) is textual: a value is integral iff it is a **JSON
     * integer**, or a string of decimal digits — "`1080.0` → ✗ (a JSON
     * float is not a JSON integer)". `ResolutionValue.integral` (§5.2) is
     * that rule's one implementation, and it accepts `Int`, `Long` and
     * `BigInteger` and rejects every decimal-form number. The same rule
     * applies to the subject's integer fields.
     *
     * **Why the runtime type and not the value.** Android's platform
     * `JSONTokener` parses every decimal-form token as a **`Double`**
     * (`JSONObject.stringToValue`), so `2.0` and `2.0000000000000001` both
     * arrive as the `Double` `2.0` — the source text is already gone by the
     * time the body reaches this parser. A `Double` cannot be proven to be
     * an integer, and accepting one would claim an exactness the wire never
     * carried. The JVM test parser keeps the same tokens as `BigDecimal`s;
     * those are rejected as well, so **the two parsers agree**.
     *
     * The truthiness fall-through is kept: the reference's chains are Python
     * `or` chains (`search.py:40`: `s.get("subjectType") or s.get("stype")
     * or 1`), and Python treats a zero as absent — so a zero `subjectType`
     * falls through to `stype` and then to the documented default of 1.
     *
     * **A string value must be a non-empty run of decimal digits**
     * (§5.2's integral rule). A sign, surrounding whitespace, a decimal
     * point or any other character makes it not integral: `"+2"`, `"-2"`,
     * `" 2 "`, `"2 "` and `"2.5"` are all rejected. Leading zeros are
     * digits and are accepted — `"007"` is the integer 7 — and a digit
     * string too long for the field's range is rejected rather than
     * wrapped.
     *
     * **A negative value is rejected**, whatever its numeric type: a
     * subject type is 1 or 2 and a season count is not negative, so a
     * negative number is a value the field cannot hold. Zero is not
     * negative and stays valid.
     */
    private fun intOrNull(value: Any?): Int? {
        if (isFalsyJsonValue(value)) return null
        return when (value) {
            is Int -> value.takeIf { it >= 0 }
            is Long -> value.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
            is BigInteger -> value.takeIf { it.signum() >= 0 && it.bitLength() <= 31 }?.toInt()
            is String -> value.takeIf { DIGITS_ONLY.matches(it) }?.toIntOrNull()
            else -> null
        }
    }

    /**
     * A duration in seconds, or null.
     *
     * **Zero is a legitimate duration.** The generic truthiness helper
     * would reject `0` and `"0"`, but a duration is a MEASUREMENT, not a
     * presence flag: a zero-second duration is a value, not a missing
     * one. Only an absent, null or malformed duration is rejected.
     *
     * The number must be **integer-form**, for the same reason as in
     * [intOrNull]: Android hands every decimal-form token over as a
     * `Double`, and a `Double` cannot be proven to be a whole number of
     * seconds.
     *
     * **A string value must be a non-empty run of decimal digits**, exactly
     * as in [intOrNull]: `"+2"`, `"-2"`, `" 2 "`, `"2 "` and `"7200.0"` are
     * rejected, while `"0"` and `"007"` are accepted.
     *
     * **A negative value is rejected**, whatever its numeric type: a
     * duration is not negative. Zero is not negative and stays valid — it
     * is a measurement, not a missing one.
     */
    private fun longOrNull(value: Any?): Long? {
        if (value == null || value === JSONObject.NULL) return null
        return when (value) {
            is Int -> value.takeIf { it >= 0 }?.toLong()
            is Long -> value.takeIf { it >= 0 }
            is BigInteger -> value.takeIf { it.signum() >= 0 && it.bitLength() <= 63 }?.toLong()
            is String -> value.takeIf { DIGITS_ONLY.matches(it) }?.toLongOrNull()
            else -> null
        }
    }

    /**
     * A floating-point value, or null.
     *
     * A **non-finite** value — NaN, an infinity — is rejected: it is not a
     * rating, and letting it through would put a NaN into the UI. A number
     * too large to be a finite `Double` is rejected for the same reason.
     *
     * The rating's declared type IS a `Double`, so a decimal-form token is
     * accepted here: Android supplies a `Double` and the JVM test parser
     * supplies a `BigDecimal`, and both round to the same `Double`.
     *
     * The truthiness fall-through is kept, for the same reason as in
     * [intOrNull]: the reference's `or` chain treats a zero rating as
     * absent (`search.py:65`).
     */
    private fun doubleOrNull(value: Any?): Double? {
        if (isFalsyJsonValue(value)) return null
        return when (value) {
            is Number -> value.toDouble().takeIf { it.isFinite() }
            is String -> value.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
            else -> null
        }
    }
}
