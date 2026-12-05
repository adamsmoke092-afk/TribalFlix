package com.tribalflix.app.api.parsing

import com.tribalflix.app.api.model.FeedSection
import com.tribalflix.app.api.model.FeedSection.BannerSection
import com.tribalflix.app.api.model.FeedSection.RankingSection
import com.tribalflix.app.api.model.FeedSection.ShelfSection
import com.tribalflix.app.api.model.RankingEntry
import com.tribalflix.app.api.model.SubjectSummary
import com.tribalflix.app.api.model.TabFeed
import org.json.JSONObject

/**
 * The discovery feed — the raw body of `tab-operating` into the typed
 * model (§5.4).
 *
 * **Stage 4.** Pure: a parsed body in, a typed model out. No I/O, no
 * network, no shared mutable state, and nothing is truncated (§4.1: the
 * transport retrieves, the parsing layer interprets).
 *
 * The three shapes are the reference's (`discover.py:106–138`):
 *
 *  - **BANNER** — `banner.banners[].subject`. A banner is emitted **only**
 *    when the subject has a `subjectId` — that rule is copied exactly
 *    (`discover.py:118`). A banner section has **no title**: the reference
 *    prints a constant script heading there, which is not API data.
 *  - **RANKING_LIST_MULTI_TAB** — `rankingListData.items[]`, each with its
 *    own `title` (defaulting to "Top") and its own `subjects[]`. One
 *    [RankingSection] per ranking tab.
 *  - **SUBJECTS_MOVIE** — `subjects[]` with the shelf's own `title`, which
 *    falls back to the section's `type`.
 *
 * **Three stated divergences from the reference** (§5.4.2):
 *
 *  1. The subjects are projected with the **wide** fallbacks
 *     (`subjectId`/`id`, `title`/`name`, `releaseDate`/`year`,
 *     `imdbRatingValue`/`rating`) and typed values, not the reference's
 *     narrow five-field display projection.
 *  2. The lists are **not truncated** — the reference truncates to 8 (ranking)
 *     and 10 (shelf) for display; that is a screen's concern, not the
 *     model's.
 *  3. An **unknown section type is ignored**, not treated as a shelf. The
 *     reference's third branch has no type test at all, so it would pick up
 *     any item carrying a `subjects` array; §10.1 says an unknown type is
 *     ignored, and that is what this does.
 *
 * **The subject projection below is PRIVATE to this file and is temporary.**
 * §10.1 says feed subjects are parsed through `SubjectParser`, but §14
 * assigns `SubjectParser` to **Stage 5**, and it does not exist yet. Rather
 * than implement a fifth stage's parser early, the feed carries its own
 * projection with the same wide fallbacks `SubjectParser` will use; when
 * Stage 5 lands, the two are reconciled and this helper goes away.
 */
internal object FeedParser {

    /**
     * Parse a feed body into the typed model.
     *
     * The body is what `MovieBoxClient.getTabFeed` returns — the `data`
     * value of the API response, which is the same thing the reference's
     * `get_tab_feed` returns (`client.py`), so the section list sits
     * directly on it (`discover.py:92`: `feed.get("items", [])`).
     */
    fun parse(body: JSONObject, tabId: Int, page: Int): TabFeed {
        val sections = mutableListOf<FeedSection>()
        val items = body.optJSONArray("items")
        if (items != null) {
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val type = item.optString("type", "")
                when {
                    type.contains("BANNER", ignoreCase = true) ->
                        bannerSection(item)?.let { sections += it }

                    type.contains("RANKING", ignoreCase = true) ->
                        sections += rankingSections(item)

                    type.contains("SUBJECTS", ignoreCase = true) ->
                        shelfSection(item)?.let { sections += it }

                    else -> Unit   // an unknown section type is ignored, not an error
                }
            }
        }
        return TabFeed(tabId = tabId, page = page, sections = sections)
    }

    /**
     * A banner section, or null when the item carries no usable banner.
     *
     * A banner needs its subject's `subjectId` — the reference's exact rule
     * (`discover.py:118`: `if sub and sub.get("subjectId")`). The reference
     * reads `subjectId` only here (no `id` fallback); that **eligibility**
     * rule is copied exactly, while the projection itself uses the wide
     * fallbacks (§5.4.2).
     */
    private fun bannerSection(item: JSONObject): BannerSection? {
        val banners = item.optJSONObject("banner")?.optJSONArray("banners")
        if (banners == null) return null
        val subjects = mutableListOf<SubjectSummary>()
        for (i in 0 until banners.length()) {
            val holder = banners.optJSONObject(i) ?: continue
            val subject = holder.optJSONObject("subject") ?: continue
            if (!hasSubjectId(subject)) continue
            subjects += toSummary(subject)
        }
        if (subjects.isEmpty()) return null
        return BannerSection(subjects)
    }

    /**
     * Whether the subject carries a usable `subjectId`.
     *
     * The reference's rule is `if sub and sub.get("subjectId")`
     * (`discover.py:118`) — a **truthy** `subjectId`, not merely a present
     * one. A null or empty id is therefore not eligible.
     */
    private fun hasSubjectId(subject: JSONObject): Boolean {
        val value = subject.opt("subjectId")
        return value != null && value !== JSONObject.NULL && value.toString().isNotBlank()
    }

    /**
     * The ranking sections of one item — one per ranking tab.
     *
     * The reference emits a ranking tab only when it has subjects
     * (`discover.py:131`: `if subjects:`), and its title is
     * `rtab.get("title", "Top")` (`discover.py:129`).
     */
    private fun rankingSections(item: JSONObject): List<FeedSection> {
        val out = mutableListOf<FeedSection>()
        val tabs = item.optJSONObject("rankingListData")?.optJSONArray("items")
        if (tabs == null) return out
        for (i in 0 until tabs.length()) {
            val tab = tabs.optJSONObject(i) ?: continue
            val subjects = tab.optJSONArray("subjects") ?: continue
            val entries = mutableListOf<RankingEntry>()
            for (j in 0 until subjects.length()) {
                val subject = subjects.optJSONObject(j) ?: continue
                // The rank is DERIVED by enumeration — the API does not send
                // one (§5.4).
                entries += RankingEntry(rank = entries.size + 1, subject = toSummary(subject))
            }
            if (entries.isEmpty()) continue
            out += RankingSection(title = tab.optString("title", "Top"), rankings = entries)
        }
        return out
    }

    /**
     * A shelf section, or null when the item carries no subjects.
     *
     * The title is the item's own `title`, falling back to its `type`
     * (`discover.py:138`: `title or itype`).
     */
    private fun shelfSection(item: JSONObject): ShelfSection? {
        val subjects = item.optJSONArray("subjects") ?: return null
        val items = mutableListOf<SubjectSummary>()
        for (i in 0 until subjects.length()) {
            val subject = subjects.optJSONObject(i) ?: continue
            items += toSummary(subject)
        }
        if (items.isEmpty()) return null
        val type = item.optString("type", "")
        val title = item.optString("title", "").ifEmpty { type }
        return ShelfSection(title = title, subjects = items)
    }

    /**
     * The feed's own subject projection — **temporary** until Stage 5
     * introduces `SubjectParser` (see the file's KDoc).
     *
     * The wide fallbacks are the reference's search fallbacks
     * (`search.py:37–46`), which §5.4.2 prescribes for the feed as well:
     * `subjectId`/`id`, `title`/`name`, `releaseDate`/`year`,
     * `imdbRatingValue`/`rating`, `subjectType`/`stype`, `seNum`/`season`,
     * and the poster from `cover.url` (`playlist.py:47`).
     */
    private fun toSummary(subject: JSONObject): SubjectSummary {
        val id = text(subject.opt("subjectId"))
            ?: text(subject.opt("id"))
            ?: ""
        return SubjectSummary(
            subjectId = id,
            title = text(subject.opt("title")) ?: text(subject.opt("name")),
            posterUrl = text(subject.optJSONObject("cover")?.opt("url")),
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
     * `year` — the first four characters of `releaseDate`, else `year`
     * (`search.py:41`: `str(s.get("releaseDate") or s.get("year") or "")[:4]`).
     */
    private fun yearOf(subject: JSONObject): Int? {
        val release = subject.opt("releaseDate")
        if (release != null && release !== JSONObject.NULL) {
            val parsed = release.toString().take(4).toIntOrNull()
            if (parsed != null) return parsed
        }
        val alt = subject.opt("year")
        if (alt != null && alt !== JSONObject.NULL) {
            val parsed = alt.toString().take(4).toIntOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    /**
     * A string value, or null. Numbers are rendered as text.
     *
     * The JSON null sentinel is rejected **by identity** before anything
     * else: it is not a Kotlin `null`, and its `toString()` is the literal
     * string `"null"` — converting it first would manufacture a value out
     * of a null.
     *
     * The type test is `is String -> value` in a **subject-based** `when`,
     * which is what makes the branch's `value` a `String`. A
     * condition-based `when` does not smart-cast, so `value is String ->
     * value` there would leave the branch typed `Any?` and the function
     * would not compile.
     */
    private fun text(value: Any?): String? {
        if (value === JSONObject.NULL) return null
        return when (value) {
            null -> null
            is String -> value
            else -> value.toString()
        }
    }

    /** An integer value, or null. A string is not coerced. */
    private fun intOrNull(value: Any?): Int? = when (value) {
        null -> null
        is Number -> value.toInt()
        else -> null
    }

    /** A floating-point value, or null. A string is not coerced. */
    private fun doubleOrNull(value: Any?): Double? = when (value) {
        null -> null
        is Number -> value.toDouble()
        else -> null
    }
}
