package com.tribalflix.app.api.model

import org.json.JSONObject

/**
 * The season and episode models.
 *
 * **Stage 3.** Plain data classes with no behaviour. The field names are
 * the wire names (`se`, `maxEp`, `episodeNumbers`, `resolutions`), and the
 * values are computed by `SeasonParser` from the rules of §5.2 and §8.4.1.
 */

/**
 * One entry of a season's `resolutions[]`.
 *
 * The wire form is an OBJECT with a `resolution` field, not a string —
 * `f"{r.get('resolution')}p" for r in se.get("resolutions", [])`
 * (search.py:96, stream.py:244). The model keeps the object form; the
 * "1080p" label is a derived convenience, never the wire form.
 *
 * The VALUE TYPE of `r["resolution"]` is NOT verified. The reference never
 * coerces it — it interpolates whatever arrived — which is consistent with
 * either a JSON number or a JSON string.
 *
 * **The wire value is kept as `Any?`, not as a `String`.** The label rule
 * (§7.5.2 step 8) distinguishes an INTEGER wire value from a STRING one:
 * the integer 1080 is displayed "1080p" and the string "1080" is displayed
 * "1080". A `String` field cannot express that difference, so the model
 * keeps the parsed value verbatim and derives everything from it.
 *
 * The reference's own `int(str(resolution).replace("p",""))` coercion
 * (`client.py:564`) applies to the **caller-supplied quality** — the
 * `--quality` argument the PoC's own scripts pass in — and **not** to a
 * value the API sent. The app has no such caller argument (its override
 * takes an `Int`, §7.3.2), so the app's parser rule for a **wire** value
 * is digits-only, and "1080p" is displayed but never queried.
 *
 * **The model holds the values; the parser computes them.** `label` and
 * `resolution` are plain fields, filled by `SeasonParser` from
 * `ResolutionValue` (§5.2) — so the model stays a data class and the
 * **rules** live in one place, in the parsing layer (§4.1).
 */
data class SeasonResolution(
    /**
     * The wire value verbatim — the API may send an integer or a string.
     *
     * **It may hold `JSONObject.NULL`.** The value is kept exactly as it
     * arrived, and an explicit JSON `null` arrives as the org.json
     * sentinel — which is **not** a Kotlin `null`. A consumer that tests
     * `value == null` would be misled; `ResolutionValue.isFalsy` is the
     * correct way to ask whether the wire value was falsy, and the
     * **label** and the **integral** value are already the fallback-resolved
     * ones.
     */
    val value: Any?,
    /**
     * The display label — the reference's exact rule
     * (`client.py:616`), computed by `ResolutionValue.label(...)` when the
     * parser builds this object (§5.2).
     */
    val label: String,
    /**
     * The integral resolution, when the effective value is one — computed
     * by `ResolutionValue.integral(...)`, which applies the fallback rule
     * and then the digits-only parser rule (§5.2).
     */
    val resolution: Int?,
    val raw: JSONObject? = null
) {
    /**
     * True when this entry can drive a resolution-specific query.
     * `&resolution=N` needs a positive integer.
     */
    val isQueryable: Boolean get() = resolution != null && resolution > 0
}

/**
 * The `episodeNumbers` field of a season, with its **PRESENCE** preserved.
 *
 * A bare `List<Int>` cannot distinguish an **absent** field, an explicit
 * **JSON null**, an explicit **empty array** and a **wrong-typed** value —
 * and the validation contract (§8.4.1) treats those four differently: an
 * absent field may fall back to `maxEp`, while a null, an empty array and
 * a wrong type are all **invalid metadata** that aborts the target
 * resolution. The distinction therefore has to survive parsing.
 *
 * The reference does **not** make this distinction — `search.py:94–95`
 * reads `se.get("episodeNumbers", [])` and `se.get("maxEp", len(eps))`,
 * so an absent field and an explicit empty array are identical to it, and
 * `download.py:471` / `playlist.py:96` read `s_info.get("maxEp", 1)`,
 * which silently invents a one-episode season. The app is **stricter on
 * purpose**, and the divergence is stated in §8.4.1.
 */
sealed interface EpisodeNumbersField {
    /** The key is **absent** from the season object. */
    object Absent : EpisodeNumbersField

    /** The key is **present** and its value is JSON `null`. */
    object Null : EpisodeNumbersField

    /**
     * The key is **present** but its value is not a valid episode list —
     * not an array at all, or an array containing a **malformed entry**.
     * [type] names the JSON type of the offending value.
     *
     * A malformed entry invalidates the **whole** list: silently dropping
     * it would edit a list the plan calls authoritative and could authorise
     * an episode the API never declared (§8.4.1).
     */
    data class Invalid(val type: String) : EpisodeNumbersField

    /** The key is **present** and its value is an array — possibly empty. */
    data class Listed(val values: List<Int>) : EpisodeNumbersField
}

/** One season of a series. */
data class SeasonSummary(
    val season: Int,                          // se
    /**
     * `maxEp` — a **positive integer** when the wire value is one, and
     * `null` when the field is absent, JSON null, non-numeric, zero or
     * negative. `null` means **no declared range fallback**.
     */
    val maxEpisode: Int?,
    /**
     * `episodeNumbers` — the presence and the contents, kept apart
     * ([EpisodeNumbersField]). Use [episodeList] for the values.
     */
    val episodeNumbers: EpisodeNumbersField,
    val resolutions: List<SeasonResolution>,  // resolutions[] — objects
    val raw: JSONObject? = null
) {
    /**
     * The episode numbers, when the field was an array — and an **empty
     * list** in every other case. **An empty list does NOT mean "the field
     * was absent"**: consult [episodeNumbers] for that.
     */
    val episodeList: List<Int>
        get() = (episodeNumbers as? EpisodeNumbersField.Listed)?.values ?: emptyList()

    /** Derived label form, e.g. "1080p". Never used for a request. */
    val resolutionLabels: List<String> get() = resolutions.map { it.label }

    /** The integral, **positive** resolutions, in descending order — the query candidates. */
    val queryableResolutions: List<Int>
        get() = resolutions.filter { it.isQueryable }.mapNotNull { it.resolution }.distinct().sortedDescending()
}

/** One episode of a season. */
data class EpisodeSummary(val season: Int, val episode: Int)

/**
 * The outcome of checking a target against a season structure (§8.4.2).
 *
 * Only the states the **parser** can decide are here: a validated target
 * (state 1) and a rejected one (states 3 and 4 — the metadata either
 * proves the target impossible or is unusable). **State 2 — accepted by
 * fallback because the season-info request failed — belongs to the
 * resolver**, which is the only layer that knows whether the structure
 * could be retrieved at all.
 */
sealed interface TargetValidation {
    /**
     * State 1 — the target was checked against a successfully retrieved
     * season structure and satisfies it.
     */
    data class Valid(val season: Int, val episode: Int) : TargetValidation

    /**
     * States 3 and 4 — the target is rejected. [reason] says which: the
     * metadata proves it invalid (state 3) or the metadata is unusable
     * (state 4).
     */
    data class Rejected(val reason: String) : TargetValidation
}
