package com.tribalflix.app.repository

import com.tribalflix.app.api.MovieBoxClient
import com.tribalflix.app.api.model.SearchSubject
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
     * The parsing and the mapping are unchanged: the raw-body migration is
     * Stage 5's, and it moves with the parser call (§4.4.3).
     */
    suspend fun searchMovies(query: String, subjectType: Int = 0): List<SearchSubject> =
        withContext(Dispatchers.IO) { client.search(query, subjectType = subjectType) }

    suspend fun resolveMovie(subjectId: String): ResolvedMovie =
        withContext(Dispatchers.IO) { resolver.resolveMovie(subjectId) }

    suspend fun resolveEpisode(subjectId: String, season: Int, episode: Int): ResolvedMovie =
        withContext(Dispatchers.IO) { resolver.resolveEpisode(subjectId, season, episode) }
}
