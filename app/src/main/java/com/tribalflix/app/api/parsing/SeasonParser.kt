package com.tribalflix.app.api.parsing

import com.tribalflix.app.api.model.EpisodeNumbersField
import com.tribalflix.app.api.model.SeasonResolution
import com.tribalflix.app.api.model.SeasonSummary
import com.tribalflix.app.api.model.TargetValidation
import org.json.JSONArray
import org.json.JSONObject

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
        val seasonNumber = when (number) {
            is Number -> number.toInt()
            is String -> number.toIntOrNull()
            else -> null
        } ?: continue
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
 */
internal fun parseEpisodeNumbers(season: JSONObject): EpisodeNumbersField {
    if (!season.has("episodeNumbers")) return EpisodeNumbersField.Absent
    val value = season.opt("episodeNumbers")
    if (value === JSONObject.NULL || value == null) return EpisodeNumbersField.Null
    val array = value as? JSONArray ?: return EpisodeNumbersField.Invalid(typeName(value))
    val values = mutableListOf<Int>()
    for (i in 0 until array.length()) {
        val item = array.opt(i)
        val number = when (item) {
            is Number -> item.toInt()
            is String -> item.toIntOrNull()
            else -> null
        } ?: continue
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
 * A **positive integer**, or null.
 *
 * `maxEp` is only usable as a fallback when it is a positive integer: a
 * missing field, JSON null, a non-numeric value, zero and a negative value
 * all mean "no declared range".
 */
private fun positiveInt(value: Any?): Int? {
    if (value === JSONObject.NULL || value == null) return null
    val number = when (value) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull()
        else -> null
    } ?: return null
    return number.takeIf { it > 0 }
}

/** The JSON type's name, for the "invalid metadata" message. */
private fun typeName(value: Any): String = when (value) {
    is JSONObject -> "object"
    is JSONArray -> "array"
    is String -> "string"
    is Boolean -> "boolean"
    is Number -> "number"
    else -> "unknown"
}
