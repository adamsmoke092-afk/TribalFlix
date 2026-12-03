package com.tribalflix.app.api.model

/**
 * The source models, moved out of the transport file.
 *
 * **Stage 1.** Moved verbatim — no field is added, renamed or removed. The
 * fields the later stages add (`seriesSeasonCount`, `subtitleTracks`,
 * `errors`, `seasons`) arrive with the stage that introduces them, so this
 * move changes no consumer's behaviour.
 */

/** One search result, as the existing UI reads it. */
data class SearchSubject(
    val subjectId: String,
    val title: String?,
    val poster: String?,
    val subjectType: Int = 1,
    val year: Int? = null,
    val rating: Double? = null,
    val synopsis: String? = null
)

/** One playable stream — an adaptive manifest or a direct MP4. */
data class PlayableSource(
    val id: String,
    val format: String,
    val codec: String?,
    val resolutions: List<String>,
    val url: String,
    val cookie: String?,
    val referer: String,
    val userAgent: String,
    val resourceId: String? = null,
    val sizeBytes: Long? = null,
    val subtitleUrl: String? = null,
    /**
     * Season this stream belongs to, 0 for a movie.
     *
     * Carried on the source so a download can identify itself without
     * consulting the screen that happened to be open. The resource list
     * reports the season and episode of every entry, and that per-entry
     * value — not the season/episode the caller asked for — is what the
     * file actually is.
     */
    val season: Int = 0,
    /** Episode this stream belongs to, 0 for a movie. */
    val episode: Int = 0
)

/** The aggregate the resolver returns: what can be played for one subject. */
data class ResolvedSources(
    val subjectId: String,
    val season: Int,
    val episode: Int,
    val dashStreams: List<PlayableSource> = emptyList(),
    val directStreams: List<PlayableSource> = emptyList(),
    val subtitles: List<CaptionTrack> = emptyList()
)
