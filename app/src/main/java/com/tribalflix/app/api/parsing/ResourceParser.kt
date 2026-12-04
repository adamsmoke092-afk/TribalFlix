package com.tribalflix.app.api.parsing

import com.tribalflix.app.crypto.isPlaceholderUrl
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

/**
 * The per-entry rules of a direct-resource list: the identifier rule, the
 * link rule, the resolution label and the codec chain.
 *
 * **Stage 3.** Every function here is pure — it reads a parsed body and
 * returns a value. Nothing here performs I/O and nothing here decides a
 * request; the resolver does that (§4.1).
 *
 * The rules are the reference's, copied exactly, except where the plan
 * states a divergence (§7.4.1, §5.2).
 */

// ---- THE IDENTIFIER RULE (§7.4.1) ----------------------------------------

/**
 * Python truthiness for a JSON scalar — the semantics the reference's `or`
 * relies on (`client.py:589–590`: `str(it.get("resourceId") or it.get("id"))`).
 *
 * Falsy: a missing value, a Kotlin `null`, the **JSON null sentinel**, the
 * empty string, the boolean `false`, and the number zero in **any**
 * representation — `0`, `0L`, `0.0`, `0.0f`, `-0.0`, `BigDecimal("0")`.
 *
 * **The sentinel is checked by IDENTITY (`===`), before anything else.**
 * `JSONObject.NULL` is not a Kotlin `null`, and its `toString()` is the
 * literal string `"null"` — converting it before the check would manufacture
 * a value out of a null. A `when` branch would use `equals`, and org.json
 * defines `NULL.equals(null)` as true, so it would also swallow a Kotlin
 * `null`.
 *
 * The numeric test is one comparison, so every numeric width is covered:
 * `(-0.0).toDouble() != 0.0` is **false**, because IEEE 754 says
 * `-0.0 == 0.0`. A `BigDecimal` is compared exactly, so a value too small
 * to survive a `Double` round-trip is still judged on its own terms.
 *
 * **Scalars only.** A container is not falsy here — Python's truthiness
 * for a container depends on whether it is empty, which is not a rule an
 * identifier can use. Containers are rejected by
 * [isUsableIdentifierValue] instead.
 */
internal fun isFalsyJsonValue(value: Any?): Boolean {
    if (value === JSONObject.NULL) return true      // identity — the JSON null sentinel
    return when (value) {
        null -> true
        is Boolean -> !value
        is String -> value.isEmpty()
        is BigDecimal -> value.compareTo(BigDecimal.ZERO) == 0
        is Number -> value.toDouble() == 0.0
        else -> false
    }
}

/**
 * Whether a raw JSON identifier value may be used as an identifier.
 *
 * The rule reproduces Python's truthiness — the semantics the reference's
 * `or` relies on (`client.py:589–590`) — for the SCALAR identifier values
 * the schema allows, plus one application schema restriction:
 *
 *  - a MISSING key and a Kotlin `null`            → unusable
 *  - `JSONObject.NULL` (an explicit JSON `null`)   → unusable
 *  - the empty string `""`                         → unusable
 *  - the boolean `false`                           → unusable
 *  - the boolean `true`                            → unusable (a boolean is
 *                                                    not a resource id)
 *  - the number zero in ANY representation — `0`,
 *    `0L`, `0.0`, `0.0f`, `-0.0`, `BigDecimal("0")` → unusable
 *  - any OTHER number                              → usable
 *  - any non-empty string (whitespace included)    → usable
 *  - a JSON object or a JSON array                 → unusable (the
 *                                                    application schema
 *                                                    restriction, §7.4.1.1)
 *
 * **The boolean case is a stated divergence.** The reference would key a
 * `true` as the literal `"True"` (Python's `str(True)`), and Kotlin's
 * spelling is `"true"`, so accepting one would create a key the two
 * implementations spell differently. An entry whose identifier is a
 * boolean is **dropped** rather than mis-keyed.
 *
 * **The container case is a stated divergence too.** Python's truthiness
 * makes a non-empty dict or list truthy, and the reference would
 * stringify it (`str({"a": 1})` → `"{'a': 1}"`) and use that as the key.
 * A container is not a valid resource identifier, so the app rejects every
 * container — empty or not.
 */
internal fun isUsableIdentifierValue(value: Any?): Boolean {
    if (value === JSONObject.NULL) return false    // identity — the JSON null sentinel
    return when (value) {
        null -> false
        is Boolean -> false
        is String -> value.isNotEmpty()
        is BigDecimal -> value.compareTo(BigDecimal.ZERO) != 0
        is Number -> value.toDouble() != 0.0
        else -> false
    }
}

/**
 * The canonical key TEXT for an accepted identifier value.
 *
 *  - a **string**  → the string verbatim (no trimming, no case folding);
 *  - a **number**  → its PLAIN decimal text: an integral value loses its
 *    decimal point ("1080.0" → "1080"), a non-integral value keeps its
 *    shortest round-trip digits ("1080.5" → "1080.5"), and an exponent is
 *    never used ("1.0E20" → "100000000000000000000").
 *
 * The same rule is implemented by the capture's `resource_key()`, so the
 * two implementations produce **identical keys for the same wire value**.
 */
internal fun identifierKeyText(value: Any): String = when (value) {
    is String -> value
    is BigDecimal -> value.stripTrailingZeros().toPlainString()
    is Double -> BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
    is Float -> BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
    else -> value.toString()          // Int, Long, BigInteger
}

/**
 * The usable identifier of a resource entry, or null when it has none.
 *
 * `resourceId` when usable, otherwise `id` when usable, otherwise **no
 * usable identifier**. ONE helper, so the coverage rule, the
 * recovery-eligibility rule, the deduplication rule, the survivor rule and
 * the caption rule cannot disagree with each other.
 */
internal fun usableResourceKey(entry: JSONObject): String? {
    val resourceId = entry.opt("resourceId")
    if (isUsableIdentifierValue(resourceId)) {
        return identifierKeyText(resourceId!!)
    }
    val id = entry.opt("id")
    if (isUsableIdentifierValue(id)) {
        return identifierKeyText(id!!)
    }
    return null
}

// ---- THE RESOLUTION-VALUE RULES (§5.2) -----------------------------------

/**
 * The three resolution-value rules, in ONE place (§5.2, §7.5.2 step 8).
 *
 *  1. EFFECTIVE — the reference's fallback: `raw if raw else 1080`
 *     (`client.py:591`).
 *  2. LABEL — the reference's exact rule:
 *     `f"{res_num}p" if isinstance(res_num, int) else str(res_num)`
 *     (`client.py:616`). An INTEGER effective value gets the "p"; every
 *     other value is shown verbatim.
 *  3. INTEGRAL — the parser rule: a JSON integer, or a string of decimal
 *     digits (an optional leading "-"), and the result must fit in a
 *     32-bit signed integer. "1080p", "HD", "1080.0" and "1080.5" are NOT
 *     integral.
 *
 * DISPLAY and QUERYABILITY are separate concepts: the label never decides
 * whether a value can drive a request. A value is queryable when it is
 * integral AND its integral value is positive.
 */
internal object ResolutionValue {
    private val DIGITS_ONLY = Regex("""-?[0-9]+""")
    private const val INT_MIN = -2147483648L
    private const val INT_MAX = 2147483647L

    /** Rule 1 — the fallback. A falsy wire value becomes 1080. */
    fun effective(raw: Any?): Any = if (isFalsyJsonValue(raw)) 1080 else raw!!

    /**
     * Rule 2 — the display label. An INTEGER effective value gets the "p";
     * every other value is shown verbatim.
     *
     * A boolean is deliberately NOT treated as an integer here, even though
     * Python's `isinstance(True, int)` is true — the reference would print
     * "Truep", and Kotlin has no such spelling. The app shows the JSON
     * spelling ("true"/"false"), which is also what the capture's Python
     * prints, so the two implementations agree.
     */
    fun label(effective: Any): String = when (effective) {
        is Int -> "${effective}p"
        is Long -> "${effective}p"
        is BigInteger -> "${effective}p"
        is String -> effective
        is Boolean -> if (effective) "true" else "false"
        else -> effective.toString()
    }

    /** Rule 3 — the integral value, or null. */
    fun integral(effective: Any): Int? {
        val asLong: Long? = when (effective) {
            is Int -> effective.toLong()
            is Long -> effective
            is BigInteger -> if (effective.bitLength() <= 63) effective.toLong() else null
            is String -> if (DIGITS_ONLY.matches(effective)) effective.toLongOrNull() else null
            else -> null
        }
        return asLong?.takeIf { it in INT_MIN..INT_MAX }?.toInt()
    }

    /**
     * Whether a wire resolution value is FALSY — and therefore replaced by
     * the fallback 1080.
     *
     * The falsy set is: a MISSING value, a Kotlin `null`, the **JSON null
     * sentinel**, the empty string, the boolean `false`, and the number zero
     * in any representation (`0`, `0L`, `0.0`, `0.0f`, `-0.0`,
     * `BigDecimal("0")`).
     *
     * **The sentinel is checked by IDENTITY (`===`), before anything else.**
     * An explicit `"resolution": null` arrives from `JSONObject.opt(...)` as
     * `JSONObject.NULL`, which is **not** a Kotlin `null` — and whose
     * `toString()` is the literal string "null". Converting it before the
     * check would manufacture a value out of a null, and a `when` branch
     * would use `equals`, which org.json defines as true for `null` as
     * well. The identity test is the only unambiguous one, and it is the
     * same test the identifier helper uses (§7.4.1).
     */
    fun isFalsy(raw: Any?): Boolean = isFalsyJsonValue(raw)
}

// ---- THE ENTRY RULES (§8.3) ----------------------------------------------

/**
 * The entry's link: the **primary** `resourceLink`, falling back to `url`.
 *
 * The primary is used when it is a non-blank STRING; the fallback is used
 * when the primary is **absent**, JSON null, an empty string or
 * whitespace-only. A **placeholder** primary is kept as-is — it is the
 * resource's own link, and the recovery flow needs it as `failUrl`.
 *
 * The reference (`client.py:589`) uses `item.get("resourceLink") or
 * item.get("url") or ""` — Python's falsy fall-through. The app differs in
 * exactly ONE case: a whitespace-only primary is BLANK for the app (so the
 * fallback is used) but TRUTHY for Python, which would emit a
 * whitespace-only URL. A stricter validation, not a parity claim.
 */
internal fun linkOf(entry: JSONObject): String {
    val primary = entry.opt("resourceLink")
    if (primary is String && primary.isNotBlank()) return primary
    val fallback = entry.opt("url")
    if (fallback is String && fallback.isNotBlank()) return fallback
    return ""
}

/** Whether a link is a placeholder — one of the known hashes, or the `/other/` form. */
internal fun isPlaceholderLink(link: String): Boolean = isPlaceholderUrl(link)

/**
 * The entry's resolution LABEL — the reference's exact rule
 * (`client.py:616`): an **integer** effective value gets the "p", every
 * other value is shown verbatim.
 */
internal fun resolutionLabel(entry: JSONObject): String =
    ResolutionValue.label(ResolutionValue.effective(entry.opt("resolution")))

/**
 * The entry's INTEGRAL resolution, or null — the digits-only parser rule
 * (§5.2). "1080" is integral; "1080p", "HD" and 1080.0 are not.
 */
internal fun resolutionIntegral(entry: JSONObject): Int? =
    ResolutionValue.integral(ResolutionValue.effective(entry.opt("resolution")))

/**
 * The entry's codec — `item.get("codecName") or item.get("codec") or
 * "h264"` (`client.py:617`).
 *
 * The reference's `or` is a FALSY fall-through: a missing, null, empty or
 * zero `codecName` falls through to `codec`, and a falsy `codec` falls
 * through to "h264".
 *
 * A **container** value is neither a string nor a number, and the model
 * types the codec as a string — so a container is **not** silently
 * stringified: it yields `null`, which is distinguishable from the "h264"
 * default. A number is rendered in its canonical text.
 */
internal fun codecOf(entry: JSONObject): String? {
    val raw = firstUsable(entry, "codecName", "codec") ?: return "h264"
    return when (raw) {
        is String -> raw
        is Number -> identifierKeyText(raw)
        else -> null          // a container or a boolean — not a codec
    }
}

/**
 * The first of [names] whose value is **usable** — present, and not
 * falsy. This is the reference's `or` chain, read one key at a time.
 */
private fun firstUsable(entry: JSONObject, vararg names: String): Any? {
    for (name in names) {
        val value = entry.opt(name)
        if (!isFalsyJsonValue(value)) return value
    }
    return null
}
