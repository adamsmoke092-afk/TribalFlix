package com.tribalflix.app.player

import com.tribalflix.app.api.MovieBoxSourceApi
import com.tribalflix.app.api.model.PlayableSource
import com.tribalflix.app.api.model.ResolutionErrors
import com.tribalflix.app.api.model.ResolvedSources
import com.tribalflix.app.api.model.SeasonSummary
import com.tribalflix.app.api.model.SubjectDetails
import com.tribalflix.app.api.model.TargetValidation
import com.tribalflix.app.api.parsing.SubjectParser
import com.tribalflix.app.api.parsing.extractCloudFrontManifest
import com.tribalflix.app.api.parsing.extractEdgeCacheManifest
import com.tribalflix.app.api.parsing.parseSeasons
import com.tribalflix.app.api.parsing.validateTarget
import com.tribalflix.app.crypto.STREAM_REFERER
import com.tribalflix.app.crypto.isPlaceholderUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Higher-level stream resolution with quality selection and source prioritization.
 *
 * **Stage 1.** It depends on [MovieBoxSourceApi] — the seam — instead of the
 * concrete transport, and it owns the aggregation that used to live in the
 * client (§4.1: the transport retrieves, the resolver orchestrates).
 *
 * The aggregation itself was moved **verbatim**: the same order, the same
 * logic, the same behaviour. Nothing here decides a new policy.
 *
 * **Stage 5.** The resolver no longer reads the details body field by
 * field: `SubjectParser.parseDetails` owns that, and the flat fields take
 * their values from the typed model (§4.1 — the resolver never extracts a
 * field itself). The typed model is also carried on `ResolvedMovie.details`.
 *
 * **Stage 6.** The resolver now owns the season-info request: the
 * transport no longer attaches it to `getDetails()` (§4.2 — attaching
 * conditionally is orchestration, and it belongs one layer up). The request
 * is made **once per series resolution** and **never for a movie**, because
 * the subject type comes from the details — so the season-info request
 * necessarily follows the details call. The parsed structure is carried on
 * `ResolvedMovie.seasons`, the failure classes on `ResolvedMovie.errors`,
 * and a requested target is validated against the structure (§8.4).
 *
 * **The request order is unchanged.** The sources are still aggregated
 * **before** the details are fetched; moving the details call ahead of the
 * aggregation is **Stage 7's** deliberate change (§4.2, §14 Stage 7), and
 * it is the change that retires `ResolverBaselineGoldenTest` — which pins
 * the present order and is not touched here.
 */

/**
 * The subject type that means "a series" — the one the API sends
 * (`subjectType` 2).
 *
 * It is what decides whether the season-info request is made at all: a
 * movie has no season structure, so it never asks for one (§4.2).
 */
private const val SERIES_SUBJECT_TYPE = 2

data class ResolvedMovie(
    val subjectId: String,
    val title: String?,
    val poster: String?,
    val year: Int?,
    val rating: Double?,
    val synopsis: String?,
    val dashSources: List<PlayableSource>,
    val directSources: List<PlayableSource>,
    val subtitles: List<com.tribalflix.app.api.model.CaptionTrack>,
    /** Season this resolution covers, 0 for a movie. */
    val season: Int = 0,
    /** Episode this resolution covers, 0 for a movie. */
    val episode: Int = 0,
    /**
     * The typed subject details — duration, genres and the raw subject.
     *
     * **Added, defaulted** (§4.3): the flat fields above keep their names
     * and now take their values from this model, but the details themselves
     * were being thrown away. The member is defaulted and declared last,
     * so every existing constructor call stays source-compatible.
     */
    val details: SubjectDetails? = null,
    /**
     * The typed season structure of a series (§4.3, §8.4).
     *
     * **Added, defaulted** (§4.3): a movie has no seasons, so the default
     * is an empty list — and an existing caller that never reads it is
     * unaffected.
     */
    val seasons: List<SeasonSummary> = emptyList(),
    /**
     * The failure classes of this resolution (§4.3, §11.1).
     *
     * **Added, defaulted** (§4.3): the default is the empty error set, so
     * every existing construction stays source-compatible.
     */
    val errors: ResolutionErrors = ResolutionErrors()
)

/**
 * A requested season/episode target the season structure rejects
 * (§8.4.2, states 3 and 4).
 *
 * **The resolution FAILS for that target.** The reason names the season and
 * the valid choices, so the user is told what to pick instead of seeing an
 * empty source list (§8.4.3: "An invalid combination produces a clear
 * error rather than a silent empty result").
 *
 * The typed [TargetValidation.Rejected] is carried, so the caller can tell
 * a rejected target from any other failure without reading the message.
 */
class InvalidSeasonTargetException(val rejection: TargetValidation.Rejected) :
    Exception(rejection.reason)

/** What the season step produced — the structure and the recorded error. */
private data class SeasonOutcome(
    val seasons: List<SeasonSummary>,
    val errors: ResolutionErrors
)

/**
 * The basic input checks that still apply when the season structure could
 * **not** be retrieved (§8.4.2, state 2).
 *
 * Without a structure there is nothing to validate the target against, but
 * the season and the episode must still be usable numbers: a negative one
 * is rejected here, exactly as the structure's own check would reject it.
 */
private fun requireBasicTarget(season: Int, episode: Int) {
    if (season < 0) {
        throw InvalidSeasonTargetException(
            TargetValidation.Rejected("season $season is not a valid season number")
        )
    }
    if (episode < 0) {
        throw InvalidSeasonTargetException(
            TargetValidation.Rejected("episode $episode is not a valid episode number")
        )
    }
}

/** Preferred resolution order for direct MP4 selection. */
val RESOLUTION_PRIORITY = listOf("1080p", "720p", "480p", "360p")

class MovieBoxResolver(private val api: MovieBoxSourceApi) {

    /** Resolves all playable sources for a movie/subject. */
    suspend fun resolveMovie(subjectId: String): ResolvedMovie =
        withContext(Dispatchers.IO) {
            val sources = getAllPlayableSources(subjectId)
            val detailsBody = api.getDetails(subjectId)
            val details = SubjectParser.parseDetails(detailsBody)
            val seasonOutcome = loadSeasonStructure(
                subjectId = subjectId,
                isSeries = details.subjectType == SERIES_SUBJECT_TYPE,
                season = 0,
                episode = 0
            )

            ResolvedMovie(
                subjectId = subjectId,
                title = details.title,
                poster = details.posterUrl,
                year = details.year,
                rating = details.rating,
                synopsis = details.synopsis,
                dashSources = sources.dashStreams,
                directSources = sources.directStreams,
                subtitles = sources.subtitles,
                // A movie has no season or episode. The season and episode of
                // a stream live on its own PlayableSource, which is what the
                // download identity is built from.
                season = 0,
                episode = 0,
                details = details,
                seasons = seasonOutcome.seasons,
                errors = seasonOutcome.errors
            )
        }

    /** Resolves all playable sources for a TV episode. */
    suspend fun resolveEpisode(subjectId: String, season: Int, episode: Int): ResolvedMovie =
        withContext(Dispatchers.IO) {
            val sources = getAllPlayableSources(subjectId, season, episode)
            val detailsBody = api.getDetails(subjectId)
            val details = SubjectParser.parseDetails(detailsBody)
            val seasonOutcome = loadSeasonStructure(
                subjectId = subjectId,
                isSeries = details.subjectType == SERIES_SUBJECT_TYPE,
                season = season,
                episode = episode
            )

            ResolvedMovie(
                subjectId = subjectId,
                title = details.title,
                poster = details.posterUrl,
                year = details.year,
                rating = details.rating,
                synopsis = details.synopsis,
                dashSources = sources.dashStreams,
                directSources = sources.directStreams,
                subtitles = sources.subtitles,
                season = season,
                episode = episode,
                details = details,
                seasons = seasonOutcome.seasons,
                errors = seasonOutcome.errors
            )
        }

    /**
     * The season structure, and the state of the requested target
     * (§4.2, §8.4.2, §11.1).
     *
     * **ONE season-info request per series resolution**, and none at all for
     * a movie. The request lives here — in the resolver — because deciding
     * WHETHER to make it needs the subject type, and only the details carry
     * that (§4.2). The transport used to make the same call from inside
     * `getDetails()`, where the failure was swallowed and the value was
     * discarded.
     *
     * The outcomes are the four states of §8.4.2:
     *
     *  - **state 1 — validated**: the structure was retrieved and the target
     *    satisfies it (§8.4.1). Nothing is recorded.
     *  - **state 2 — accepted by fallback**: the season-info request
     *    **failed**. The failure is recorded in `errors.seasons`, the target
     *    is used WITHOUT structural validation, and the basic input checks
     *    still apply. The failure is **not fatal** (§11.1: a series still
     *    plays and still offers direct sources).
     *  - **states 3 and 4 — rejected**: the metadata proves the target
     *    impossible, or is unusable. The resolution fails for that target.
     *
     * **An unspecified target is not validated in this stage.** A target of
     * 0/0 is the "no season and no episode requested" signal, and the
     * series default that resolves it is **Stage 7's** (§8.4.3, §14 Stage
     * 7). Validating 0/0 here would reject it and collapse the difference
     * between an unspecified target and an explicitly invalid one.
     */
    private suspend fun loadSeasonStructure(
        subjectId: String,
        isSeries: Boolean,
        season: Int,
        episode: Int
    ): SeasonOutcome {
        // A movie has no season structure, so it never asks for one.
        if (!isSeries) return SeasonOutcome(emptyList(), ResolutionErrors())

        // ---- 1. The REQUEST ------------------------------------------------
        // A failure HERE is **state 2** (§8.4.2): non-fatal, the target is
        // accepted without structural validation, and the populated error is
        // what labels the result unvalidated (§11.1).
        //
        // **No validation happens on this path** — there is no structure to
        // validate against, and `validateTarget()` must not be called with
        // an empty list (it would reject every target, including a valid
        // one). The path returns before the validation below.
        val body = try {
            api.getSeasonInfo(subjectId)
        } catch (e: Exception) {
            // §11.1: the failure is NOT fatal — a series still plays and
            // still offers direct sources.
            //
            // The message names the failure class and the exception TYPE,
            // not the exception's own text: §11.3.1's contract is that
            // every error field is filled through `safeErrorMessage(e)` and
            // **never** with a raw exception — and that sanitiser arrives
            // with **Stage 8**. Until it exists, a type-only message is the
            // safe form; Stage 8 replaces this line with
            // `safeErrorMessage(e)`.
            //
            // State 2: the basic input checks still apply.
            requireBasicTarget(season, episode)
            return SeasonOutcome(
                seasons = emptyList(),
                errors = ResolutionErrors(
                    seasons = "season-info request failed: ${e.javaClass.simpleName}"
                )
            )
        }

        // ---- 2. The PARSE ---------------------------------------------------
        // A failure HERE is **state 4** — malformed metadata — and is
        // **never** a network failure: the request succeeded, the body did
        // not. It is reported as a rejection of the target, and
        // `errors.seasons` stays empty.
        //
        // The parser is total today, so this branch is a guard rather than
        // a path — but the guard is what keeps the two failure classes
        // apart.
        val seasons: List<SeasonSummary> = try {
            parseSeasons(body)
        } catch (e: Exception) {
            throw InvalidSeasonTargetException(
                TargetValidation.Rejected(
                    "season structure could not be parsed: ${e.javaClass.simpleName}"
                )
            )
        }

        // ---- 3. The TARGET --------------------------------------------------
        // The structure was retrieved, so the target is validated against it
        // (§8.4.1). An unspecified target is not validated in this stage —
        // the series default that resolves it is Stage 7's.
        if (season == 0 && episode == 0) {
            // An unspecified target — Stage 7's default, not this stage's.
            return SeasonOutcome(seasons, ResolutionErrors())
        }
        return when (val validation = validateTarget(seasons, season, episode)) {
            is TargetValidation.Valid -> SeasonOutcome(seasons, ResolutionErrors())
            is TargetValidation.Rejected -> throw InvalidSeasonTargetException(validation)
        }
    }

    /**
     * The aggregation — moved verbatim from `MovieBoxClient`.
     *
     * The order is the pre-move order and must stay that way until Stage 7
     * deliberately changes it:
     *
     *  1. ensure the session — **outside** the swallow-everything blocks, so a
     *     login failure propagates instead of becoming an empty source list;
     *  2. the DASH manifests from play-info/v2;
     *  3. the direct MP4 resources, with the per-resource recovery and the
     *     per-resource caption lookup.
     *
     * Every failure below is swallowed on purpose: the pre-move code swallowed
     * them too, and Stage 1 changes no behaviour.
     */
    suspend fun getAllPlayableSources(
        subjectId: String,
        season: Int = 0,
        episode: Int = 0
    ): ResolvedSources =
        withContext(Dispatchers.IO) {
            api.ensureSession()
            val dashStreams = mutableListOf<PlayableSource>()

            // 1. DASH manifests from play-info/v2
            try {
                val playInfo = api.getPlayInfo(subjectId, season, episode)
                val streams = playInfo.optJSONArray("streams")
                if (streams != null) {
                    for (i in 0 until streams.length()) {
                        val s = streams.getJSONObject(i)
                        val rawUrl = s.optString("url", "")
                        val signCookie = s.optString("signCookie", "")
                        val resStr = s.optString("resolutions", "1080,720,480")

                        var manifestUrl: String? = null

                        if (signCookie.contains("urlprefix=")) {
                            manifestUrl = extractEdgeCacheManifest(signCookie)
                        }
                        if (manifestUrl == null && signCookie.contains("CloudFront-Policy=")) {
                            manifestUrl = extractCloudFrontManifest(signCookie)
                        }
                        if (manifestUrl == null && rawUrl.isNotBlank() && !isPlaceholderUrl(rawUrl)) {
                            manifestUrl = rawUrl
                        }

                        manifestUrl?.let { url ->
                            val resList = resStr.split(",").map { it.trim() }.filter { it.isNotBlank() }
                            dashStreams.add(PlayableSource(
                                id = s.optString("id", ""),
                                format = s.optString("format", "DASH"),
                                codec = s.optString("codecName", s.optString("codec", null)),
                                resolutions = resList,
                                url = url,
                                cookie = signCookie.takeIf { it.isNotBlank() },
                                referer = STREAM_REFERER,
                                userAgent = api.userAgent,
                                // The DASH manifest is requested for a specific
                                // season/episode, so it carries those.
                                season = season,
                                episode = episode
                            ))
                        }
                    }
                }
            } catch (e: Exception) {
                // swallow; direct streams may still work
            }

            // 2. Direct MP4 resources
            val directStreams = mutableListOf<PlayableSource>()
            // Caption cache keyed by resourceId — captions are per-resource,
            // so fetch once and reuse for every stream sharing that id.
            val captionCache = mutableMapOf<String, List<com.tribalflix.app.api.model.CaptionTrack>>()

            try {
                val resData = api.getResources(subjectId, season, episode, page = 1, perPage = 20)
                val items = resData.optJSONArray("list")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val item = items.getJSONObject(i)
                        val link = item.optString("resourceLink", item.optString("url", ""))
                        val resId = item.optString("resourceId", item.optString("id", ""))
                        val resNum = item.optInt("resolution", 1080)
                        val se = item.optInt("se", 0)
                        val ep = item.optInt("ep", 0)

                        if ((season != 0 || episode != 0) && (se != season || ep != episode)) continue

                        var resolvedLink = link
                        if (isPlaceholderUrl(link) && resId.isNotBlank()) {
                            try {
                                val recovered = api.recoverResourcePosition(subjectId, resId, link)
                                val rList = recovered.optJSONArray("list")
                                if (rList != null) {
                                    for (j in 0 until rList.length()) {
                                        val cand = rList.getJSONObject(j)
                                        val candId = cand.optString("resourceId", cand.optString("id", ""))
                                        val candLink = cand.optString("resourceLink", cand.optString("url", ""))
                                        if (candId == resId && candLink.isNotBlank() && !isPlaceholderUrl(candLink)) {
                                            resolvedLink = candLink
                                            break
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                // ignore
                            }
                        }

                        if (resolvedLink.isNotBlank() && !isPlaceholderUrl(resolvedLink)) {
                            // Pick the best caption track for this resource:
                            // English preferred, else the first available.
                            val captionUrl = captionCache.getOrPut(resId) {
                                if (resId.isBlank()) emptyList() else api.getExtCaptions(subjectId, resId)
                            }
                            val subtitleUrl = captionUrl
                                .firstOrNull { it.language.lowercase().contains("en") }
                                ?.url
                                ?: captionUrl.firstOrNull()?.url

                            directStreams.add(PlayableSource(
                                id = resId,
                                format = "direct",
                                codec = item.optString("codecName", item.optString("codec", "h264")),
                                resolutions = listOf("${resNum}p"),
                                url = resolvedLink,
                                cookie = null,
                                // Direct MP4 rejects the DASH Referer with HTTP 429
                                // (FINDINGS.md §5.2) — only the User-Agent is allowed.
                                referer = "",
                                userAgent = api.userAgent,
                                resourceId = resId.takeIf { it.isNotBlank() },
                                sizeBytes = item.optLong("size"),
                                subtitleUrl = subtitleUrl,
                                // The season/episode THIS resource entry
                                // declares. For a series resolved as a whole
                                // the entries span every episode, and this is
                                // the value that says which episode the file
                                // actually is.
                                season = se,
                                episode = ep
                            ))
                        }
                    }
                }
            } catch (e: Exception) {
                // swallow
            }

            ResolvedSources(
                subjectId = subjectId,
                season = season,
                episode = episode,
                dashStreams = dashStreams,
                directStreams = directStreams,
                subtitles = emptyList() // subtitles are now per-source via subtitleUrl
            )
        }

    /** Selects the best DASH source (first available, typically highest quality). */
    fun selectBestDash(sources: List<PlayableSource>): PlayableSource? =
        sources.firstOrNull()

    /** Selects the best direct MP4 source by resolution priority. */
    fun selectBestDirect(sources: List<PlayableSource>): PlayableSource? {
        for (res in RESOLUTION_PRIORITY) {
            val match = sources.firstOrNull { it.resolutions.any { it.equals(res, ignoreCase = true) } }
            if (match != null) return match
        }
        return sources.firstOrNull()
    }

    /** Builds the HTTP headers needed to play a given source (DASH or direct). */
    fun headersFor(source: PlayableSource): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = source.userAgent
        // DASH needs the anti-hotlinking referer; direct MP4 must NOT send it
        // (returns HTTP 429) — see FINDINGS.md §5.2.
        if (source.referer.isNotBlank()) headers["Referer"] = source.referer
        source.cookie?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it }
        return headers
    }

    /**
     * Playable options for the quality picker, best first:
     * "Auto" (DASH adaptive) when available, then each direct MP4 by
     * resolution descending. Duplicate resolution labels are de-duped so the
     * picker shows one entry per quality.
     */
    fun qualityOptions(movie: ResolvedMovie): List<QualityOption> {
        val options = mutableListOf<QualityOption>()
        movie.dashSources.firstOrNull()?.let { options.add(QualityOption("Auto", it)) }

        val seen = mutableSetOf<String>()
        movie.directSources
            .sortedByDescending { resolutionRank(it) }
            .forEach { src ->
                val label = src.resolutions.firstOrNull() ?: "?"
                if (seen.add(label)) options.add(QualityOption(label, src))
            }
        return options
    }

    private fun resolutionRank(src: PlayableSource): Int =
        src.resolutions.firstOrNull()?.removeSuffix("p")?.toIntOrNull() ?: 0
}

/** One entry in the quality picker: a label ("Auto", "1080p", …) + its source. */
data class QualityOption(val label: String, val source: PlayableSource)
