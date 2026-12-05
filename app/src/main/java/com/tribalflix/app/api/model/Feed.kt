package com.tribalflix.app.api.model

/**
 * The discovery-feed models — one tab's feed, its sections and their
 * subjects.
 *
 * **Stage 4.** Plain data classes with no behaviour. The field names and
 * the semantics are the reference's, copied exactly from `discover.py:106–138`
 * with the three stated divergences of §5.4.2 (wide subject fallbacks,
 * typed values, and no truncation).
 *
 * A **banner section carries no title**: the reference prints a constant
 * script heading there — *"FEATURED BANNERS & SPOTLIGHT"* — which is a
 * display string, not API data, so the model must not invent one.
 */
data class TabFeed(val tabId: Int, val page: Int, val sections: List<FeedSection>)

/** One section of a feed. */
sealed class FeedSection {
    /** Banners. There is NO API title for a banner section — see above. */
    data class BannerSection(val banners: List<SubjectSummary>) : FeedSection()

    /** `title` is `rankingListData.items[].title`, defaulting to "Top". */
    data class RankingSection(val title: String, val rankings: List<RankingEntry>) : FeedSection()

    /** `title` is the item's own `title`, falling back to its `type`. */
    data class ShelfSection(val title: String, val subjects: List<SubjectSummary>) : FeedSection()
}

/** `rank` is DERIVED by enumeration, not read from the API. */
data class RankingEntry(val rank: Int, val subject: SubjectSummary)
