package com.tribalflix.app.api

import com.tribalflix.app.JsonFixture
import com.tribalflix.app.api.model.EpisodeNumbersField
import com.tribalflix.app.player.InvalidSeasonTargetException
import com.tribalflix.app.player.MovieBoxResolver
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The season structure the series cases use: one season, a declared
 * episode list, and the resolution ladder.
 */
private const val DEFAULT_SEASON =
    """{"se":1,"maxEp":12,"episodeNumbers":[1,2,3],"resolutions":[{"resolution":1080},{"resolution":720}]}"""

/**
 * The resolver's season and episode integration — **Stage 6**.
 *
 * Every case drives the resolver through the recording
 * [FakeMovieBoxSourceApi], so the requests it makes are observable: the
 * method, its arguments, the order and the count. No network, no live API,
 * no credentials.
 *
 * The cases map onto §14 Stage 6:
 *
 *  - the season-info request moved out of the transport and into the
 *    resolver — once for a series, never for a movie (§4.2);
 *  - the parsed structure is carried on `ResolvedMovie.seasons` (§8.4.1);
 *  - a requested target is validated against the structure, and an
 *    impossible one is rejected (§8.4.2, states 3 and 4);
 *  - a season-info **failure** is recorded and is **not fatal** (§11.1).
 *
 * The parser's own contract — the absent/null/empty/malformed
 * `episodeNumbers` distinctions — is asserted by `SeasonParserTest`; the
 * cases here prove the resolver **honours** it.
 */
class MovieBoxResolverTest {

    private val fake = FakeMovieBoxSourceApi()

    private fun structure(seasonsJson: String): JSONObject =
        JSONObject("""{"seasons":[$seasonsJson]}""")

    /** A series — the details say `subjectType` 2. */
    private fun seriesResolver(seasonsJson: String = DEFAULT_SEASON): MovieBoxResolver {
        fake.reset()
        fake.detailsResponse = JsonFixture.obj("subject_get_series.json")
        fake.seasonInfoResponse = structure(seasonsJson)
        fake.playInfoResponse = JSONObject()
        fake.resourcesResponse = JsonFixture.obj("resource_season_filtered.json")
        fake.recoveryResponse = JSONObject()
        fake.captionsResponse = emptyList()
        return MovieBoxResolver(fake)
    }

    /** A movie — the details say `subjectType` 1. */
    private fun movieResolver(): MovieBoxResolver {
        fake.reset()
        fake.detailsResponse = JsonFixture.obj("subject_get_movie.json")
        fake.seasonInfoResponse = structure(DEFAULT_SEASON)
        fake.playInfoResponse = JSONObject()
        fake.resourcesResponse = JsonFixture.obj("resource_general.json")
        fake.recoveryResponse = JSONObject()
        fake.captionsResponse = emptyList()
        return MovieBoxResolver(fake)
    }

    // ---- the season-info request ownership --------------------------------

    @Test
    fun `a series requests the season information exactly once`() = runBlocking {
        seriesResolver().resolveEpisode("sub-series-1", 1, 1)

        assertEquals(1, fake.countOf("getSeasonInfo"))
        assertEquals("sub-series-1", fake.callsTo("getSeasonInfo").single().args[0])
    }

    @Test
    fun `a movie never requests the season information`() = runBlocking {
        movieResolver().resolveMovie("sub-1")

        assertEquals(0, fake.countOf("getSeasonInfo"))
        assertEquals(1, fake.countOf("getDetails"))
    }

    @Test
    fun `the season information is requested after the details`() = runBlocking {
        seriesResolver().resolveEpisode("sub-series-1", 1, 1)

        val order = fake.callOrder
        // The subject type comes from the details, so the season-info
        // request cannot come before them.
        assertTrue(
            "the details must be fetched before the season information",
            order.indexOf("getDetails") < order.indexOf("getSeasonInfo")
        )
        assertEquals("getSeasonInfo", order.last())
    }

    @Test
    fun `a movie carries no seasons and no errors`() = runBlocking {
        val movie = movieResolver().resolveMovie("sub-1")

        assertTrue(movie.seasons.isEmpty())
        assertTrue(movie.errors.isEmpty)
    }

    // ---- the parsed structure ----------------------------------------------

    @Test
    fun `the parsed season structure is carried on the resolved movie`() = runBlocking {
        val movie = seriesResolver().resolveEpisode("sub-series-1", 1, 2)

        assertEquals(1, movie.seasons.size)
        val season = movie.seasons.single()
        assertEquals(1, season.season)
        assertEquals(12, season.maxEpisode)
        assertEquals(EpisodeNumbersField.Listed(listOf(1, 2, 3)), season.episodeNumbers)
        assertEquals(listOf(1, 2, 3), season.episodeList)
        assertEquals(listOf("1080p", "720p"), season.resolutionLabels)
        assertEquals(listOf(1080, 720), season.queryableResolutions)
        // The raw season object survives whole.
        assertNotNull(season.raw)
        assertEquals(1, season.raw!!.optInt("se"))
    }

    // ---- the target validation ---------------------------------------------

    @Test
    fun `a valid season and episode are accepted`() = runBlocking {
        val movie = seriesResolver().resolveEpisode("sub-series-1", 1, 2)

        assertEquals(1, movie.season)
        assertEquals(2, movie.episode)
        // A validated target records nothing.
        assertNull(movie.errors.seasons)
        assertTrue(movie.errors.isEmpty)
    }

    @Test
    fun `an unknown season is rejected`() {
        val failure = assertThrows(InvalidSeasonTargetException::class.java) {
            runBlocking { seriesResolver().resolveEpisode("sub-series-1", 9, 1) }
        }

        assertTrue(failure.rejection.reason.contains("season 9 does not exist"))
        assertTrue(failure.rejection.reason.contains("Valid seasons: 1"))
    }

    @Test
    fun `an episode outside the declared list is rejected`() {
        val failure = assertThrows(InvalidSeasonTargetException::class.java) {
            runBlocking { seriesResolver().resolveEpisode("sub-series-1", 1, 7) }
        }

        assertTrue(failure.rejection.reason.contains("episode 7 is not in season 1"))
    }

    @Test
    fun `an absent episode list with a usable maxEp accepts a target in range`() = runBlocking {
        val seasons = """{"se":1,"maxEp":5,"resolutions":[{"resolution":1080}]}"""
        val movie = seriesResolver(seasons).resolveEpisode("sub-series-1", 1, 4)

        assertEquals(1, movie.season)
        assertEquals(4, movie.episode)
        assertNull(movie.errors.seasons)
    }

    @Test
    fun `an absent episode list with no usable maxEp rejects the target`() {
        val seasons = """{"se":1,"resolutions":[{"resolution":1080}]}"""
        val failure = assertThrows(InvalidSeasonTargetException::class.java) {
            runBlocking { seriesResolver(seasons).resolveEpisode("sub-series-1", 1, 1) }
        }

        assertTrue(failure.rejection.reason.contains("neither episodeNumbers nor a positive maxEp"))
    }

    @Test
    fun `a null episode list rejects the target`() {
        val seasons = """{"se":1,"maxEp":5,"episodeNumbers":null,"resolutions":[{"resolution":1080}]}"""
        val failure = assertThrows(InvalidSeasonTargetException::class.java) {
            runBlocking { seriesResolver(seasons).resolveEpisode("sub-series-1", 1, 1) }
        }

        assertTrue(failure.rejection.reason.contains("episodeNumbers as null"))
    }

    @Test
    fun `an empty episode list rejects the target`() {
        val seasons = """{"se":1,"maxEp":5,"episodeNumbers":[],"resolutions":[{"resolution":1080}]}"""
        val failure = assertThrows(InvalidSeasonTargetException::class.java) {
            runBlocking { seriesResolver(seasons).resolveEpisode("sub-series-1", 1, 1) }
        }

        assertTrue(failure.rejection.reason.contains("empty episodeNumbers list"))
    }

    @Test
    fun `a malformed episode list rejects the target`() {
        val seasons = """{"se":1,"maxEp":5,"episodeNumbers":[1,"x"],"resolutions":[{"resolution":1080}]}"""
        val failure = assertThrows(InvalidSeasonTargetException::class.java) {
            runBlocking { seriesResolver(seasons).resolveEpisode("sub-series-1", 1, 1) }
        }

        // A malformed ENTRY invalidates the whole list — the list is
        // either wholly readable or invalid (§8.4.1).
        assertTrue(failure.rejection.reason.contains("invalid metadata"))
    }

    @Test
    fun `an unspecified target is not validated`() = runBlocking {
        // 0/0 is "no season and no episode requested" — the series default
        // that resolves it is Stage 7's, so this stage neither applies it
        // nor rejects the target as impossible.
        val movie = seriesResolver().resolveMovie("sub-series-1")

        assertEquals(0, movie.season)
        assertEquals(0, movie.episode)
        // The structure is still fetched and carried.
        assertEquals(1, movie.seasons.size)
        assertNull(movie.errors.seasons)
    }

    // ---- the season-info failure -------------------------------------------

    @Test
    fun `a season-info failure is recorded and is not fatal`() = runBlocking {
        val resolver = seriesResolver()
        // The fake records the failure and throws it — and `reset()`
        // clears the failure map, so it is armed AFTER the fixture is set.
        fake.failWith("getSeasonInfo", RuntimeException("boom"))

        val movie = resolver.resolveEpisode("sub-series-1", 1, 1)

        // The failure is recorded — the result is labelled unvalidated
        // against the season structure (§8.4.2 state 2, §11.1).
        assertNotNull(movie.errors.seasons)
        assertTrue(movie.errors.seasons!!.contains("season-info request failed"))
        // The message names the failure class and the exception TYPE, never
        // the exception's own text (§11.3.1: no raw exception in an error
        // field — the sanitiser arrives with Stage 8).
        assertFalse(movie.errors.seasons!!.contains("boom"))
        // No structure, and the target is used WITHOUT structural
        // validation.
        assertTrue(movie.seasons.isEmpty())
        // §11.1: the failure is NOT fatal — the direct sources still
        // resolve.
        assertEquals(1, movie.directSources.size)
        assertEquals(1, fake.countOf("getSeasonInfo"))
    }

    @Test
    fun `a season-info failure still applies the basic input checks`() {
        val resolver = seriesResolver()
        fake.failWith("getSeasonInfo", RuntimeException("boom"))

        val failure = assertThrows(InvalidSeasonTargetException::class.java) {
            runBlocking { resolver.resolveEpisode("sub-series-1", -1, 1) }
        }

        assertTrue(failure.rejection.reason.contains("season -1 is not a valid season number"))
    }

    @Test
    fun `a failed request accepts a target that a structure would have rejected`() = runBlocking {
        val resolver = seriesResolver()
        fake.failWith("getSeasonInfo", RuntimeException("boom"))

        // Episode 7 is NOT in the declared list [1,2,3] — with the structure
        // retrieved, this exact target is rejected. With the request FAILED
        // there is no structure to validate against, so the target is
        // accepted by fallback (§8.4.2 state 2) and the result says it is
        // unvalidated. The two outcomes are what the distinction buys.
        val movie = resolver.resolveEpisode("sub-series-1", 1, 7)

        assertNotNull(movie.errors.seasons)
        assertTrue(movie.errors.seasons!!.contains("season-info request failed"))
        assertTrue(movie.seasons.isEmpty())
        assertEquals(1, movie.season)
        assertEquals(7, movie.episode)
    }

    @Test
    fun `a malformed structure is not recorded as a network failure`() = runBlocking {
        // The request SUCCEEDED and the metadata is unusable — state 4, and
        // **never** a network failure. So `errors.seasons` stays empty. An
        // unspecified target is used here so the resolution completes and
        // the error classification is observable; the explicit-target
        // rejection of the same metadata is asserted separately.
        val seasons = """{"se":1,"maxEp":5,"episodeNumbers":null,"resolutions":[{"resolution":1080}]}"""
        val movie = seriesResolver(seasons).resolveMovie("sub-series-1")

        assertNull(movie.errors.seasons)
        assertTrue(movie.errors.isEmpty)
        // The structure is carried, with its unusable metadata intact.
        assertEquals(1, movie.seasons.size)
        assertEquals(EpisodeNumbersField.Null, movie.seasons.single().episodeNumbers)
    }

    // ---- the untouched behaviour -------------------------------------------

    @Test
    fun `a play-info failure still leaves the direct sources`() = runBlocking {
        val resolver = seriesResolver()
        fake.failWith("getPlayInfo", RuntimeException("boom"))

        val movie = resolver.resolveEpisode("sub-series-1", 1, 1)

        // The source failures are still swallowed, exactly as before Stage 6
        // — the exception boundaries are Stage 7's work.
        assertEquals(1, movie.directSources.size)
        assertNull(movie.errors.playInfo)
        // And the season step still ran.
        assertEquals(1, fake.countOf("getSeasonInfo"))
    }

    @Test
    fun `the details still reach the resolved movie`() = runBlocking {
        val movie = seriesResolver().resolveEpisode("sub-series-1", 1, 1)

        assertEquals("Baseline Series", movie.title)
        assertNotNull(movie.details)
        assertEquals("sub-series-1", movie.details!!.subjectId)
        assertEquals(2, movie.details!!.subjectType)
    }
}
