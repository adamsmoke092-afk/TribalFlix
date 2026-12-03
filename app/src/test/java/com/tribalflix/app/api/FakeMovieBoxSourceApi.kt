package com.tribalflix.app.api

import com.tribalflix.app.api.model.CaptionTrack
import org.json.JSONObject

/**
 * A recording stand-in for the transport.
 *
 * **Stage 1.** It implements [MovieBoxSourceApi], so the resolver can be
 * driven without a socket, a server or an injected HTTP client — and every
 * request it makes becomes **observable**: the method, its arguments, the
 * order, and the count.
 *
 * It counts **logical API operations**, which is what the budget in §7.3.1
 * counts. Host failover, visitor login and token refresh are transport-level
 * and invisible here — exactly as they are to the real client.
 *
 * A failure is **recorded before it is thrown**, so an operation that was
 * attempted and failed is still counted.
 */
class FakeMovieBoxSourceApi(
    override val userAgent: String = "fake-user-agent"
) : MovieBoxSourceApi {

    /** One recorded call. */
    data class Call(val method: String, val args: List<Any?>)

    private val _calls = mutableListOf<Call>()
    private val _counts = mutableMapOf<String, Int>()
    private val _failures = mutableMapOf<String, Exception>()

    /** Every call, in the order the resolver made it. */
    val calls: List<Call> get() = _calls.toList()

    /** The method names, in order — the operation order the resolver produced. */
    val callOrder: List<String> get() = _calls.map { it.method }

    /** The canned bodies. */
    var detailsResponse: JSONObject = JSONObject()
    var seasonInfoResponse: JSONObject = JSONObject()
    var playInfoResponse: JSONObject = JSONObject()
    var resourcesResponse: JSONObject = JSONObject()
    var recoveryResponse: JSONObject = JSONObject()
    var captionsResponse: List<CaptionTrack> = emptyList()

    /** How many times [method] was called. */
    fun countOf(method: String): Int = _counts[method] ?: 0

    /** Every call to [method], with its arguments. */
    fun callsTo(method: String): List<Call> = _calls.filter { it.method == method }

    /** Makes [method] throw [error] on every call. */
    fun failWith(method: String, error: Exception) {
        _failures[method] = error
    }

    /** Clears the recording, the counts and the failures. */
    fun reset() {
        _calls.clear()
        _counts.clear()
        _failures.clear()
    }

    private fun record(method: String, vararg args: Any?) {
        _calls += Call(method, args.toList())
        _counts[method] = (_counts[method] ?: 0) + 1
        _failures[method]?.let { throw it }
    }

    override suspend fun ensureSession(): String {
        record("ensureSession")
        return "fake-token"
    }

    override suspend fun getDetails(subjectId: String): JSONObject {
        record("getDetails", subjectId)
        return detailsResponse
    }

    override suspend fun getSeasonInfo(subjectId: String): JSONObject {
        record("getSeasonInfo", subjectId)
        return seasonInfoResponse
    }

    override suspend fun getPlayInfo(subjectId: String, season: Int, episode: Int): JSONObject {
        record("getPlayInfo", subjectId, season, episode)
        return playInfoResponse
    }

    override suspend fun getResources(
        subjectId: String,
        season: Int,
        episode: Int,
        page: Int,
        perPage: Int,
        resolution: Int?
    ): JSONObject {
        record("getResources", subjectId, season, episode, page, perPage, resolution)
        return resourcesResponse
    }

    override suspend fun recoverResourcePosition(
        subjectId: String,
        resourceId: String,
        failedUrl: String
    ): JSONObject {
        record("recoverResourcePosition", subjectId, resourceId, failedUrl)
        return recoveryResponse
    }

    override suspend fun getExtCaptions(subjectId: String, resourceId: String): List<CaptionTrack> {
        record("getExtCaptions", subjectId, resourceId)
        return captionsResponse
    }
}
