package com.tribalflix.app.api

import com.tribalflix.app.JsonFixture
import com.tribalflix.app.api.model.CaptionTrack
import com.tribalflix.app.player.MovieBoxResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The pre-Phase-2 baseline.
 *
 * **Stage 1 only — deleted in Stage 7**, which deliberately changes the
 * aggregation this pins.
 *
 * The expectations below were written by hand from the **pre-move** code
 * (`MovieBoxClient.getAllPlayableSources`, 271–415), not from the output of
 * the moved code. If the move changed anything — the request order, the
 * filter, the recovery substitution, the caption preference, the labels, the
 * season/episode carried on a source — this test fails.
 *
 * **Stage 5 changed only the metadata expectations.** The poster, the year
 * and the rating now come from the typed details model, so those three
 * expectations changed value, and the typed details gained their own
 * assertions. The source aggregation, the request order and every other
 * expectation are untouched — and that is the point of this test.
 */
class ResolverBaselineGoldenTest {

    private val fake = FakeMovieBoxSourceApi()

    private fun resolver(): MovieBoxResolver {
        fake.reset()
        fake.detailsResponse = JsonFixture.obj("subject_get_movie.json")
        fake.playInfoResponse = JsonFixture.obj("play_info_raw_url.json")
        fake.resourcesResponse = JsonFixture.obj("resource_general.json")
        fake.recoveryResponse = JsonFixture.obj("resource_position_recovery.json")
        fake.captionsResponse = listOf(
            CaptionTrack("English", "https://cdn.example.com/subs/en.vtt", 1200),
            CaptionTrack("Afrikaans", "https://cdn.example.com/subs/af.vtt", 1300)
        )
        return MovieBoxResolver(fake)
    }

    @Test
    fun `a movie resolves to the pre-move source list`() = runBlocking {
        val movie = resolver().resolveMovie("sub-1")

        assertEquals("sub-1", movie.subjectId)
        assertEquals("Baseline Movie", movie.title)
        assertEquals("A synthetic subject used by the Stage 1 baseline test.", movie.synopsis)
        // Stage 5: the poster, the year and the rating come from the TYPED
        // details model — "cover.url", "releaseDate" and "imdbRatingValue".
        // The pre-move resolver read "poster"/"posterUrl" and read no year
        // or rating at all, so these three expectations changed; the source
        // aggregation below did not.
        assertEquals("https://cdn.example.com/poster.jpg", movie.poster)
        assertEquals(2020, movie.year)
        assertEquals(7.5, movie.rating!!, 0.0001)
        assertEquals(0, movie.season)
        assertEquals(0, movie.episode)
        // Subtitles are per source, not a flat list.
        assertEquals(0, movie.subtitles.size)

        assertEquals(1, movie.dashSources.size)
        val dash = movie.dashSources.single()
        assertEquals("s-dash-1", dash.id)
        assertEquals("DASH", dash.format)
        assertEquals("h264", dash.codec)
        assertEquals(listOf("1080", "720"), dash.resolutions)
        assertEquals("https://cdn.example.com/dash/manifest.mpd", dash.url)
        assertNull(dash.cookie)
        assertEquals("https://sportslive.wine", dash.referer)
        assertEquals("fake-user-agent", dash.userAgent)
        assertEquals(0, dash.season)
        assertEquals(0, dash.episode)

        assertEquals(3, movie.directSources.size)

        val first = movie.directSources[0]
        assertEquals("r-1", first.id)
        assertEquals("direct", first.format)
        assertEquals("h264", first.codec)
        assertEquals(listOf("1080p"), first.resolutions)
        assertEquals("https://cdn.example.com/mp4/a.mp4", first.url)
        assertNull(first.cookie)
        assertEquals("", first.referer)
        assertEquals("fake-user-agent", first.userAgent)
        assertEquals("r-1", first.resourceId)
        assertEquals(1234L, first.sizeBytes!!)
        assertEquals("https://cdn.example.com/subs/en.vtt", first.subtitleUrl)
        assertEquals(0, first.season)
        assertEquals(0, first.episode)

        val second = movie.directSources[1]
        assertEquals("r-2", second.id)
        assertEquals(listOf("720p"), second.resolutions)
        assertEquals("https://cdn.example.com/mp4/b.mp4", second.url)
        assertEquals("r-2", second.resourceId)
        assertEquals(5678L, second.sizeBytes!!)
        // "h264" came from "codec", not "codecName" — the pre-move fallback chain.
        assertEquals("h264", second.codec)

        // The placeholder link was replaced by the recovery body's link.
        // NOTE the names: `ResolvedMovie` exposes `directSources`; the
        // `ResolvedSources` the aggregation returns calls the same list
        // `directStreams` — the resolver maps one to the other.
        val third = movie.directSources[2]
        assertEquals("r-3", third.id)
        assertEquals(listOf("480p"), third.resolutions)
        assertEquals("https://cdn.example.com/mp4/c.mp4", third.url)
        assertEquals("r-3", third.resourceId)
        assertEquals(99L, third.sizeBytes!!)
        // No codec on the entry at all — the pre-move default.
        assertEquals("h264", third.codec)
    }

    @Test
    fun `the resolved movie carries the typed details`() = runBlocking {
        val movie = resolver().resolveMovie("sub-1")

        val details = movie.details
        assertNotNull(details)
        assertEquals("sub-1", details!!.subjectId)
        assertEquals("Baseline Movie", details.title)
        assertEquals("https://cdn.example.com/poster.jpg", details.posterUrl)
        assertEquals(2020, details.year)
        assertEquals(7.5, details.rating!!, 0.0001)
        assertEquals("A synthetic subject used by the Stage 1 baseline test.", details.synopsis)
        assertEquals(7200L, details.durationSeconds!!)
        assertEquals(120, details.durationMinutes!!)
        assertEquals(listOf("Drama", "Thriller"), details.genres)
        assertEquals(1, details.subjectType)
        // The raw subject is the API's own object, not the envelope.
        assertEquals("sub-1", details.raw.optString("subjectId"))

        // The flat fields ARE the typed model's values — the resolver does
        // not read the body a second time.
        assertEquals(details.title, movie.title)
        assertEquals(details.posterUrl, movie.poster)
        assertEquals(details.year, movie.year)
        assertEquals(details.rating, movie.rating)
        assertEquals(details.synopsis, movie.synopsis)
    }

    @Test
    fun `the operation order is the pre-move order`() = runBlocking {
        resolver().resolveMovie("sub-1")

        // ensure the session first, then play-info, then the resources, then
        // the per-resource caption lookups with the recovery in between, then
        // the details — exactly as the client did it.
        assertEquals(
            listOf(
                "ensureSession",
                "getPlayInfo",
                "getResources",
                "getExtCaptions",
                "getExtCaptions",
                "recoverResourcePosition",
                "getExtCaptions",
                "getDetails"
            ),
            fake.callOrder
        )
        assertEquals(1, fake.countOf("ensureSession"))
        assertEquals(1, fake.countOf("getPlayInfo"))
        assertEquals(1, fake.countOf("getResources"))
        assertEquals(1, fake.countOf("recoverResourcePosition"))
        assertEquals(3, fake.countOf("getExtCaptions"))
        assertEquals(1, fake.countOf("getDetails"))
    }

    @Test
    fun `the recovery is asked for the placeholder with its resource id`() = runBlocking {
        resolver().resolveMovie("sub-1")

        val recovery = fake.callsTo("recoverResourcePosition").single()
        assertEquals("sub-1", recovery.args[0])
        assertEquals("r-3", recovery.args[1])
        assertEquals("https://cdn.example.com/notice.mp4", recovery.args[2])
    }

    @Test
    fun `captions are fetched once per distinct resource`() = runBlocking {
        resolver().resolveMovie("sub-1")

        assertEquals(
            listOf("r-1", "r-2", "r-3"),
            fake.callsTo("getExtCaptions").map { it.args[1] }
        )
    }

    @Test
    fun `a series episode keeps only the entries that match the target`() = runBlocking {
        fake.reset()
        fake.detailsResponse = JsonFixture.obj("subject_get_movie.json")
        fake.playInfoResponse = org.json.JSONObject()
        fake.resourcesResponse = JsonFixture.obj("resource_season_filtered.json")
        fake.recoveryResponse = org.json.JSONObject()
        fake.captionsResponse = emptyList()

        val episode = MovieBoxResolver(fake).resolveEpisode("sub-2", 1, 1)

        assertEquals(1, episode.directSources.size)
        val source = episode.directSources.single()
        assertEquals("e-1", source.id)
        assertEquals("https://cdn.example.com/mp4/s1e1.mp4", source.url)
        // The season/episode the ENTRY declares — not the ones requested.
        assertEquals(1, source.season)
        assertEquals(1, source.episode)
        assertEquals(1, episode.season)
        assertEquals(1, episode.episode)
    }
}
