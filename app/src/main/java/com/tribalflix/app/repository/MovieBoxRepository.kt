package com.tribalflix.app.repository

import com.tribalflix.app.api.MovieBoxClient
import com.tribalflix.app.api.model.SearchSubject
import com.tribalflix.app.api.model.SubjectSummary
import com.tribalflix.app.api.model.TabFeed
import com.tribalflix.app.api.parsing.FeedParser
import com.tribalflix.app.api.parsing.SubjectParser
import com.tribalflix.app.player.MovieBoxResolver
import com.tribalflix.app.player.ResolvedMovie
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Repository for MovieBox data operations.
 * Wraps MovieBoxClient + MovieBoxResolver and exposes suspending methods
 * for use by the ViewModel.
 */

class MovieBoxRepository(private val client: MovieBoxClient) {

    private val resolver = MovieBoxResolver(client)

    /**
     * The search endpoint.
     *
     * `subjectType` narrows the search to one kind of subject; the default
     * is `0` — every subject — which is what every existing caller gets.
     *
     * **Stage 5.** The client returns the raw body and the **parsing
     * happens here** — the transport retrieves, the parsing layer
     * interprets (§4.1). `SubjectParser` reads the envelope (the normal
     * `results[0].subjects`, the `list` fallback) and the repository maps
     * each parsed subject into the application-facing [SearchSubject]
     * (§5.6). The public signature is unchanged, so `MovieBoxViewModel`
     * compiles untouched.
     */
    suspend fun searchMovies(query: String, subjectType: Int = 0): List<SearchSubject> =
        withContext(Dispatchers.IO) {
            val body = client.search(query, subjectType = subjectType)
            SubjectParser.parseSearchResults(body).map { it.toSearchSubject() }
        }

    suspend fun resolveMovie(subjectId: String): ResolvedMovie =
        withContext(Dispatchers.IO) { resolver.resolveMovie(subjectId) }

    suspend fun resolveEpisode(subjectId: String, season: Int, episode: Int): ResolvedMovie =
        withContext(Dispatchers.IO) { resolver.resolveEpisode(subjectId, season, episode) }

    /**
     * The discovery feed for one tab.
     *
     * The client returns the raw body and the **parsing happens here** —
     * the transport retrieves, the parsing layer interprets (§4.1). The
     * method is currently **inert**: no screen consumes the feed, and the
     * browse screen is explicitly out of scope for Phase 2 (§10.1).
     */
    suspend fun getTabFeed(tabId: Int, page: Int): TabFeed =
        withContext(Dispatchers.IO) {
            FeedParser.parse(client.getTabFeed(tabId, page), tabId, page)
        }
}

/**
 * The `SubjectSummary → SearchSubject` mapping — the repository's job at
 * the boundary (§5.6).
 *
 * The application-facing model keeps its existing field names; only the
 * **values** become correct. `poster` now receives `cover.url`, and `year`
 * and `rating` come from `releaseDate` and `imdbRatingValue`.
 *
 * **No synopsis is invented.** [SubjectSummary] defines none, so the
 * field keeps its default (null) — the search result carries no
 * description.
 */
private fun SubjectSummary.toSearchSubject(): SearchSubject =
    SearchSubject(
        subjectId = subjectId,
        title = title,
        poster = posterUrl,
        subjectType = subjectType,
        year = year,
        rating = rating,
        synopsis = null,
        seriesSeasonCount = seriesSeasonCount
    )
