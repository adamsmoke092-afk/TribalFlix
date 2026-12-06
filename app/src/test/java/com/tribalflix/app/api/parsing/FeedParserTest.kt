package com.tribalflix.app.api.parsing

import com.tribalflix.app.JsonFixture
import com.tribalflix.app.api.model.FeedSection.BannerSection
import com.tribalflix.app.api.model.FeedSection.RankingSection
import com.tribalflix.app.api.model.FeedSection.ShelfSection
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The discovery-feed parser, over the committed synthetic fixtures.
 *
 * **Stage 4.** No network, no live API, no credentials — every case reads
 * a fixture from the test classpath and asserts the resulting model
 * **values**, never merely that parsing did not throw.
 */
class FeedParserTest {

    private fun parse(name: String, tabId: Int, page: Int = 1) =
        FeedParser.parse(JsonFixture.obj(name), tabId, page)

    private fun home() = parse("tab_home.json", tabId = 1)

    // ---- 1, 2, 3 — banners -------------------------------------------------

    @Test
    fun `banner sections are recognised`() {
        val banners = home().sections.filterIsInstance<BannerSection>()
        assertEquals(1, banners.size)
    }

    @Test
    fun `a banner is emitted only when the subject has a subjectId`() {
        val banners = home().sections.filterIsInstance<BannerSection>().single()

        // The second banner subject in the fixture has no subjectId — the
        // reference's exact rule (discover.py:118) — so it is not emitted.
        assertEquals(1, banners.banners.size)
        assertEquals("syn-home-1", banners.banners.single().subjectId)
    }

    @Test
    fun `a banner subject keeps its fields and its raw JSON`() {
        val banner = home().sections.filterIsInstance<BannerSection>().single().banners.single()

        assertEquals("syn-home-1", banner.subjectId)
        assertEquals("Home Banner One", banner.title)
        assertEquals("https://cdn.example.com/poster/home-1.jpg", banner.posterUrl)
        assertEquals(2024, banner.year)
        assertEquals(8.4, banner.rating!!, 0.0001)
        assertEquals(1, banner.subjectType)

        // The raw subject survives whole — including the nested object the
        // model does not name.
        val raw = banner.raw
        assertNotNull(raw)
        assertEquals("Example Studio", raw!!.optJSONObject("studio")?.optString("name"))
    }

    @Test
    fun `a banner is not eligible when its subject id is falsy`() {
        val body = JSONObject(
            """
            {
              "items": [
                {
                  "type": "BANNER",
                  "banner": {
                    "banners": [
                      { "subject": { "subjectId": null, "title": "Null Id" } },
                      { "subject": { "subjectId": false, "title": "False Id" } },
                      { "subject": { "subjectId": 0, "title": "Zero Id" } },
                      { "subject": { "subjectId": "", "title": "Empty Id" } },
                      { "subject": { "id": "syn-only-an-id", "title": "Id Only" } },
                      { "subject": { "subjectId": "syn-eligible", "title": "Eligible" } }
                    ]
                  }
                }
              ]
            }
            """.trimIndent()
        )

        val banners = FeedParser.parse(body, tabId = 1, page = 1)
            .sections.filterIsInstance<BannerSection>()

        // The reference's rule is a TRUTHY "subjectId" (discover.py:118), so
        // a null, a false, a zero and an empty string are all ineligible —
        // and the generic "id" fallback never makes a banner eligible.
        assertEquals(1, banners.size)
        assertEquals("syn-eligible", banners.single().banners.single().subjectId)
    }

    // ---- 4, 5, 6 — rankings -------------------------------------------------

    @Test
    fun `ranking sections are recognised`() {
        val rankings = home().sections.filterIsInstance<RankingSection>()
        assertEquals(2, rankings.size)
    }

    @Test
    fun `a ranking section uses the API title and falls back to Top`() {
        val rankings = home().sections.filterIsInstance<RankingSection>()

        assertEquals("Home Top 10", rankings[0].title)
        // The second ranking tab in the fixture has no title.
        assertEquals("Top", rankings[1].title)
    }

    @Test
    fun `ranking ranks are derived by enumeration`() {
        val rankings = home().sections.filterIsInstance<RankingSection>()
        val entries = rankings[0].rankings

        assertEquals(2, entries.size)
        assertEquals(listOf(1, 2), entries.map { it.rank })
        assertEquals("syn-home-2", entries[0].subject.subjectId)
        assertEquals("syn-home-4", rankings[1].rankings.single().subject.subjectId)

        // The TV fixture's ranking has three subjects — the ranks keep
        // counting up, because they come from the position and not from the
        // API.
        val tv = parse("tab_tv.json", tabId = 5).sections.filterIsInstance<RankingSection>()
        assertEquals(3, tv[0].rankings.size)
        assertEquals(listOf(1, 2, 3), tv[0].rankings.map { it.rank })
        assertEquals("syn-tv-1", tv[0].rankings[0].subject.subjectId)
    }

    // ---- 7, 8 — shelves ----------------------------------------------------

    @Test
    fun `shelf sections are recognised`() {
        val shelves = home().sections.filterIsInstance<ShelfSection>()
        assertEquals(1, shelves.size)
        assertEquals(2, shelves.single().subjects.size)
    }

    @Test
    fun `a shelf title uses the item title and falls back to its type`() {
        val movies = parse("tab_movies.json", tabId = 2).sections.filterIsInstance<ShelfSection>()

        assertEquals(2, movies.size)
        assertEquals("Movies Shelf", movies[0].title)
        // The second shelf has no title of its own — the item's `type` is
        // the fallback (discover.py:138).
        assertEquals("SUBJECTS_MOVIE", movies[1].title)
    }

    // ---- 9, 10 — ids, titles and nested data -------------------------------

    @Test
    fun `subject ids and API titles survive parsing`() {
        val ranking = home().sections.filterIsInstance<RankingSection>().first()

        // The first ranked subject has `name` instead of `title` — the
        // wide fallback — and `id`-style fields for the rest.
        assertEquals("syn-home-2", ranking.rankings[0].subject.subjectId)
        assertEquals("Named Only Subject", ranking.rankings[0].subject.title)
        assertEquals(2019, ranking.rankings[0].subject.year)
        assertEquals(7.2, ranking.rankings[0].subject.rating!!, 0.0001)
        assertEquals(1, ranking.rankings[0].subject.subjectType)
        assertEquals(3, ranking.rankings[0].subject.seriesSeasonCount)
    }

    @Test
    fun `nested subject data survives parsing`() {
        val shelf = parse("tab_tv.json", tabId = 5).sections.filterIsInstance<ShelfSection>().single()
        val subject = shelf.subjects.first()

        assertNotNull(subject.raw)
        // The raw object is the API's own subject, untouched.
        assertEquals("syn-tv-5", subject.raw!!.optString("subjectId"))
        assertEquals("TV Series One", subject.raw!!.optString("title"))
    }

    // ---- 11 — unknown section types ----------------------------------------

    @Test
    fun `an unknown section type is ignored`() {
        val feed = parse("tab_unknown_type.json", tabId = 1)

        // The unknown section carries a subjects array, but an unknown type
        // is ignored rather than turned into a shelf (§10.1).
        assertEquals(1, feed.sections.size)
        val shelf = feed.sections.single() as ShelfSection
        assertEquals("Known Shelf Beside An Unknown Section", shelf.title)
        assertEquals("syn-unknown-2", shelf.subjects.single().subjectId)
    }

    // ---- 12 — empty and missing collections -------------------------------

    @Test
    fun `empty and missing section collections produce no section`() {
        val body = JSONObject(
            """
            {
              "items": [
                { "type": "BANNER", "banner": { "banners": [] } },
                { "type": "BANNER" },
                { "type": "RANKING_LIST_MULTI_TAB", "rankingListData": { "items": [] } },
                { "type": "RANKING_LIST_MULTI_TAB", "rankingListData": { "items": [ { "title": "Empty" } ] } },
                { "type": "SUBJECTS_MOVIE", "title": "Empty Shelf", "subjects": [] },
                { "type": "SUBJECTS_MOVIE", "title": "No Subjects Key" }
              ]
            }
            """.trimIndent()
        )

        val feed = FeedParser.parse(body, tabId = 1, page = 1)

        assertEquals(0, feed.sections.size)
    }

    @Test
    fun `a body with no items yields an empty feed`() {
        val feed = FeedParser.parse(JSONObject("""{}"""), tabId = 2, page = 3)

        assertEquals(2, feed.tabId)
        assertEquals(3, feed.page)
        assertTrue(feed.sections.isEmpty())
    }

    // ---- 13 — the three section types coexist ------------------------------

    @Test
    fun `the three supported section types coexist in one feed`() {
        val feed = home()

        assertTrue(feed.sections.any { it is BannerSection })
        assertTrue(feed.sections.any { it is RankingSection })
        assertTrue(feed.sections.any { it is ShelfSection })
    }

    // ---- 14 — every tab fixture is exercised ------------------------------

    @Test
    fun `the five tab fixtures are all parsed`() {
        val home = parse("tab_home.json", tabId = 1)
        val movies = parse("tab_movies.json", tabId = 2)
        val tv = parse("tab_tv.json", tabId = 5)
        val shorts = parse("tab_shorts.json", tabId = 7)
        val anime = parse("tab_anime.json", tabId = 8)

        assertEquals(1, home.tabId)
        assertEquals(2, movies.tabId)
        assertEquals(5, tv.tabId)
        assertEquals(7, shorts.tabId)
        assertEquals(8, anime.tabId)

        assertEquals(4, home.sections.size)
        assertEquals(3, movies.sections.size)
        assertEquals(3, tv.sections.size)
        assertEquals(2, shorts.sections.size)
        assertEquals(2, anime.sections.size)

        assertTrue(shorts.sections.all { it is ShelfSection })
        assertTrue(anime.sections.any { it is BannerSection })
    }
}
