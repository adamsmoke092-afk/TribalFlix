package com.tribalflix.app.api

import com.tribalflix.app.api.model.CaptionTrack
import org.json.JSONObject

/**
 * The seam the resolver depends on.
 *
 * **Stage 1.** `MovieBoxClient` implements it with the methods it already
 * has — no signature changes, no premature work. The resolver takes this
 * interface instead of the concrete client, so a recording fake can stand in
 * for the transport and make every request count and order observable
 * (§4.4.3).
 *
 * **What belongs here:** the endpoint calls the resolver makes. **What does
 * not:** orchestration, parsing, filtering, merging — the resolver's job
 * (§4.1).
 *
 * Two members are not among the six endpoint calls, and both are here for a
 * concrete reason rather than for convenience:
 *
 *  - [userAgent] — the moved aggregation stamps it on every source it
 *    builds, so the resolver needs the value. It is a property, not an
 *    operation: the transport owns the device profile.
 *  - [ensureSession] — the moved aggregation calls it *before* the
 *    swallow-everything blocks, so a login failure propagates instead of
 *    being swallowed into an empty source list. Dropping that call would
 *    change the failure path, and Stage 1 changes no behaviour.
 */
interface MovieBoxSourceApi {

    /** The User-Agent every signed request and every produced source carries. */
    val userAgent: String

    /**
     * Ensures a session token exists and returns it.
     *
     * Already present on the client with this exact signature — the
     * interface adds no new contract.
     */
    suspend fun ensureSession(): String

    /** The subject details. Raw body — the client parses nothing. */
    suspend fun getDetails(subjectId: String): JSONObject

    /** The season structure for a series. Raw body. */
    suspend fun getSeasonInfo(subjectId: String): JSONObject

    /** The adaptive-playback manifest list. Raw body. */
    suspend fun getPlayInfo(subjectId: String, season: Int = 0, episode: Int = 0): JSONObject

    /** The direct-resource list, optionally narrowed to one resolution. Raw body. */
    suspend fun getResources(
        subjectId: String,
        season: Int = 0,
        episode: Int = 0,
        page: Int = 1,
        perPage: Int = 20,
        resolution: Int? = null
    ): JSONObject

    /** The recovery list for a placeholder link. Raw body. */
    suspend fun recoverResourcePosition(
        subjectId: String,
        resourceId: String,
        failedUrl: String
    ): JSONObject

    /**
     * The caption tracks of one resource.
     *
     * Still typed at Stage 1: the raw-body change is Stage 8's, and it moves
     * with the caption parser that stage introduces.
     */
    suspend fun getExtCaptions(subjectId: String, resourceId: String): List<CaptionTrack>
}
