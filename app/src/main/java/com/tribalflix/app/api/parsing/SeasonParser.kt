package com.tribalflix.app.api.parsing

import com.tribalflix.app.api.model.EpisodeNumbersField
import com.tribalflix.app.api.model.SeasonResolution
import com.tribalflix.app.api.model.SeasonSummary
import com.tribalflix.app.api.model.TargetValidation
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

/**
 * The season structure — the `seasons[]` of the season-info body — and the
 * validation of a requested target against it.
 *
 * **Stage 3.** Pure: a parsed body in, typed values out. No I/O, no
 * decisions about requests (§4.1).
 *
 * The shape is the reference's (`search.py:91–98`): `seasons` is a list of
 * season objects, each with `se`, `maxEp`, `episodeNumbers` and
 * `resolutions`. The reference also tolerates `seasons` arriving as an
 * **object** with a `seasons` key inside it (`search.py:91–93`), and so
 * does this parser.
 */

/** The season structure of one subject. */
internal fun parseSeasons(body: JSONObject): List<SeasonSummary> {
    var list = body.optJSONArray("seasons")
    if (list == null) {
        val wrapper = body.optJSONObject("seasons")
        list = wrapper?.optJSONArray("seasons")
    }
    if (list == null) return emptyList()

    val out = mutableListOf<SeasonSummary>()
    for (i in 0 until list.length()) {
        val season = list.optJSONObject(i) ?: continue
        val number = season.opt("se")
        // A season number must be an actual JSON NUMBER whose value is
        // whole. A fraction and a numeric string are both rejected — a
        // season is never truncated into a plausible number, and one that
        // cannot be read is skipped rather than guessed at.
        val seasonNumber = wholeNumberOrNull(number) ?: continue
        out += SeasonSummary(
            season = seasonNumber,
            maxEpisode = positiveInt(season.opt("maxEp")),
            episodeNumbers = parseEpisodeNumbers(season),
            resolutions = parseResolutions(season.optJSONArray("resolutions")),
            raw = season
        )
    }
    return out
}

/**
 * The `episodeNumbers` field, with its PRESENCE preserved (§8.4.1).
 *
 *  - **absent** → [EpisodeNumbersField.Absent] — the `maxEp` fallback may
 *    apply;
 *  - **JSON null** → [EpisodeNumbersField.Null] — invalid metadata, and
 *    **not** the same as absent;
 *  - **present but not an array** → [EpisodeNumbersField.Invalid];
 *  - **an array** → [EpisodeNumbersField.Listed] — possibly EMPTY, which
 *    declares a zero-episode season.
 *
 * **A malformed ENTRY invalidates the whole list.** `[1, "x", 3]` and
 * `[1, 2.7]` are [EpisodeNumbersField.Invalid], not a shortened list:
 * silently dropping the bad entry would edit a list the plan calls
 * authoritative (§8.4.1) and — worse — could **authorise** an episode the
 * API never declared. The list is either wholly readable or invalid.
 */
internal fun parseEpisodeNumbers(season: JSONObject): EpisodeNumbersField {
    if (!season.has("episodeNumbers")) return EpisodeNumbersField.Absent
    val value = season.opt("episodeNumbers")
    if (value === JSONObject.NULL || value == null) return EpisodeNumbersField.Null
    val array = value as? JSONArray ?: return EpisodeNumbersField.Invalid(typeName(value))
    val values = mutableListOf<Int>()
    for (i in 0 until array.length()) {
        val item = array.opt(i)
        val number = wholeNumberOrNull(item)
            ?: return EpisodeNumbersField.Invalid(typeName(item))
        values += number
    }
    return EpisodeNumbersField.Listed(values)
}

/** The season's `resolutions[]` — objects with a `resolution` field. */
internal fun parseResolutions(array: JSONArray?): List<SeasonResolution> {
    if (array == null) return emptyList()
    val out = mutableListOf<SeasonResolution>()
    for (i in 0 until array.length()) {
        val r = array.optJSONObject(i) ?: continue
        out += parseSeasonResolution(r)
    }
    return out
}

/**
 * One `resolutions[]` entry — the reference's exact three rules (§5.2).
 *
 * The model holds the values; the parser computes them, so the rules live
 * in one place.
 */
internal fun parseSeasonResolution(r: JSONObject): SeasonResolution {
    val raw = r.opt("resolution")
    val effective = ResolutionValue.effective(raw)   // rule 1 — the fallback
    return SeasonResolution(
        value = raw,                                  // the wire value, verbatim
        label = ResolutionValue.label(effective),     // rule 2 — the display label
        resolution = ResolutionValue.integral(effective),  // rule 3 — the parser rule
        raw = r
    )
}

/**
 * Validate a requested target against the season structure (§8.4.1,
 * §8.4.2).
 *
 * The six states of §12.3's capture contract, expressed as the two the
 * parser can decide:
 *
 *  - **Valid** — the target was checked against a successfully retrieved
 *    structure and satisfies it (state 1);
 *  - **Rejected** — the metadata proves the target impossible (state 3) or
 *    is unusable (state 4).
 *
 * **State 2 — accepted by fallback because the season-info request failed
 * — is not here**: only the resolver knows whether the structure could be
 * retrieved at all.
 *
 * `episode == 0` is the "no episode requested" signal, never a literal
 * request; the default is chosen **from the metadata** and then validated
 * by the same rule as an explicit episode.
 *
 * **Duplicate season numbers.** The plan is silent about a structure that
 * declares the same `se` twice. The existing behaviour is preserved: the
 * **first** matching season wins and the later duplicate is ignored. No new
 * duplicate-handling policy is invented here — the limitation is recorded
 * instead, and the structure remains raw in `SeasonSummary.raw` for
 * inspection.
 */
internal fun validateTarget(
    seasons: List<SeasonSummary>,
    season: Int,
    episode: Int
): TargetValidation {
    if (seasons.isEmpty()) {
        return TargetValidation.Rejected("no season structure is available")
    }
    val target = seasons.firstOrNull { it.season == season }
        ?: return TargetValidation.Rejected(
            "season $season does not exist. Valid seasons: " +
                seasons.map { it.season }.sorted().joinToString(", ")
        )

    val declared = target.episodeNumbers
    val maxEpisode = target.maxEpisode

    // --- state 4: the episode metadata itself is unusable ------------------
    when (declared) {
        is EpisodeNumbersField.Null -> return TargetValidation.Rejected(
            "season $season declares episodeNumbers as null — invalid metadata"
        )
        is EpisodeNumbersField.Invalid -> return TargetValidation.Rejected(
            "season $season declares episodeNumbers with a non-array value — invalid metadata"
        )
        is EpisodeNumbersField.Listed -> if (declared.values.isEmpty()) {
            return TargetValidation.Rejected(
                "season $season declares an empty episodeNumbers list — the season has no episodes"
            )
        }
        is EpisodeNumbersField.Absent -> if (maxEpisode == null) {
            return TargetValidation.Rejected(
                "season $season declares neither episodeNumbers nor a positive maxEp — " +
                    "no episode can be validated"
            )
        }
    }

    // --- state 6: a default episode chosen FROM the metadata ---------------
    var chosen = episode
    if (chosen == 0) {
        chosen = when (declared) {
            is EpisodeNumbersField.Listed -> declared.values.first()
            else -> 1                       // the absent field falls back to 1..maxEp
        }
    }

    // --- state 4: the episode number itself is invalid ---------------------
    if (chosen < 1) {
        return TargetValidation.Rejected(
            "episode $chosen is not a positive episode number for season $season"
        )
    }

    // --- state 3: the metadata proves the episode impossible ---------------
    when (declared) {
        is EpisodeNumbersField.Listed -> if (chosen !in declared.values) {
            return TargetValidation.Rejected(
                "episode $chosen is not in season $season. Valid episodes: " +
                    declared.values.joinToString(", ")
            )
        }
        else -> {
            val limit = maxEpisode ?: return TargetValidation.Rejected(
                "season $season declares no usable episode range"
            )
            if (chosen > limit) {
                return TargetValidation.Rejected(
                    "episode $chosen exceeds season $season maxEp ($limit). " +
                        "Valid range: 1..$limit"
                )
            }
        }
    }

    return TargetValidation.Valid(season, chosen)
}

/**
 * A JSON value as a whole number within the `Int` range, or null.
 *
 * **One rule for every integer the season structure carries** — `maxEp`,
 * `se` and each `episodeNumbers` entry:
 *
 *  - only an actual JSON **number** is accepted. A numeric STRING is
 *    rejected: these fields are numbers in the API's contract, and `"10"`
 *    is a different value. (§8.4.1 — a string `maxEp` is "non-numeric", so
 *    no declared range exists; §13.2.1 case 35 says so outright.)
 *  - a floating-point number is accepted **only when its value is whole**
 *    (10.0 → 10). A fraction (10.7) is rejected — never truncated.
 *  - a value outside the `Int` range is rejected — never wrapped. The
 *    `toInt()` of 4294967297 is 1, which would fabricate a one-episode
 *    season out of a large number.
 *  - booleans, null, strings and containers are rejected.
 *
 * **This is deliberately NOT the resolution rule.** `ResolutionValue.integral`
 * in `ResourceParser.kt` is different on purpose: §5.2 makes a digits-only
 * string ("1080") an integral *resolution*, because the API sends the
 * resolution as a string. The season metadata's numbers are numbers.
 */
internal fun wholeNumberOrNull(value: Any?): Int? {
    if (value === JSONObject.NULL || value == null) return null
    val asLong: Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        is BigInteger -> if (value.bitLength() <= 63) value.toLong() else null
        is BigDecimal -> try {
            // Exact: a BigDecimal carries a fractional part only when it has
            // one, and toBigIntegerExact() says so rather than truncating.
            value.toBigIntegerExact().let { if (it.bitLength() <= 63) it.toLong() else null }
        } catch (e: ArithmeticException) {
            null
        }
        is Double -> if (value.isFinite() && value % 1.0 == 0.0) value.toLong() else null
        is Float -> if (value.isFinite() && value % 1.0f == 0.0f) value.toLong() else null
        else -> null
    }
    return asLong?.takeIf { it in INT_MIN..INT_MAX }?.toInt()
}

private const val INT_MIN = -2147483648L
private const val INT_MAX = 2147483647L

/**
 * A **positive** whole number, or null.
 *
 * `maxEp` is only usable as a fallback when it is a positive integer: a
 * missing field, JSON null, a **string**, a **fraction**, a boolean, zero
 * and a negative value all mean "no declared range" (§5.2, §8.4.1).
 */
private fun positiveInt(value: Any?): Int? =
    wholeNumberOrNull(value)?.takeIf { it > 0 }

/** The JSON type's name, for the "invalid metadata" message. */
private fun typeName(value: Any?): String = when (value) {
    null -> "null"
    is JSONObject -> "object"
    is JSONArray -> "array"
    is String -> "string"
    is Boolean -> "boolean"
    is Number -> "number"
    else -> "unknown"
}
