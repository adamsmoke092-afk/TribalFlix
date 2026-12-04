package com.tribalflix.app.api

import java.net.URLEncoder

/**
 * Every endpoint path and query this app builds, in one place.
 *
 * Pure functions — no network, no state, no decisions (§4.1: the transport
 * owns the request; a URL is a value, not a policy). Each builder returns
 * exactly the string the endpoint method produced before the extraction, so
 * the wire form is unchanged.
 *
 * Stage 1 extracts the construction that already exists. **Stage 2** adds the
 * discovery tab endpoint, which arrives together with the method that uses
 * it — no builder here may reference a method that does not exist yet.
 */

/** The visitor-login path — also the recursion guard in `request()`. */
internal const val PATH_VISITOR_LOGIN = "/wefeed-mobile-bff/user-api/visitor-login"
internal const val PATH_SEARCH_V2 = "/wefeed-mobile-bff/subject-api/search/v2"
internal const val PATH_SUBJECT_GET = "/wefeed-mobile-bff/subject-api/get"
internal const val PATH_SEASON_INFO = "/wefeed-mobile-bff/subject-api/season-info"
internal const val PATH_PLAY_INFO_V2 = "/wefeed-mobile-bff/subject-api/play-info/v2"
internal const val PATH_RESOURCE = "/wefeed-mobile-bff/subject-api/resource"
internal const val PATH_RESOURCE_POSITION_V2 = "/wefeed-mobile-bff/subject-api/resource-position/v2"
internal const val PATH_EXT_CAPTIONS = "/wefeed-mobile-bff/subject-api/get-ext-captions"
internal const val PATH_TAB_OPERATING = "/wefeed-mobile-bff/tab-operating"

internal fun searchPath(): String = PATH_SEARCH_V2

internal fun detailsPath(subjectId: String): String = "$PATH_SUBJECT_GET?subjectId=$subjectId"

internal fun seasonInfoPath(subjectId: String): String = "$PATH_SEASON_INFO?subjectId=$subjectId"

/**
 * `se`/`ep` are present only when the target is not a movie (0/0) — the
 * reference's rule, and the one the gateway expects.
 */
internal fun playInfoPath(subjectId: String, season: Int, episode: Int): String =
    if (season == 0 && episode == 0) {
        "$PATH_PLAY_INFO_V2?subjectId=$subjectId"
    } else {
        "$PATH_PLAY_INFO_V2?subjectId=$subjectId&se=$season&ep=$episode"
    }

internal fun resourcesPath(
    subjectId: String,
    season: Int,
    episode: Int,
    page: Int,
    perPage: Int,
    resolution: Int?
): String {
    val resStr = if (resolution != null) "&resolution=$resolution" else ""
    return if (season == 0 && episode == 0) {
        "$PATH_RESOURCE?subjectId=$subjectId&page=$page&perPage=$perPage$resStr"
    } else {
        "$PATH_RESOURCE?subjectId=$subjectId&se=$season&ep=$episode&page=$page&perPage=$perPage$resStr"
    }
}

/** The recovery path keeps the reference's percent-encoding of all three values. */
internal fun recoveryPath(subjectId: String, resourceId: String, failedUrl: String): String {
    val q = "subjectId=${URLEncoder.encode(subjectId, "UTF-8")}&" +
        "resourceId=${URLEncoder.encode(resourceId, "UTF-8")}&" +
        "failUrl=${URLEncoder.encode(failedUrl, "UTF-8")}&" +
        "failCode=404&resourceNum=0&isVip=true"
    return "$PATH_RESOURCE_POSITION_V2?$q"
}

internal fun captionsPath(subjectId: String, resourceId: String): String =
    "$PATH_EXT_CAPTIONS?subjectId=$subjectId&resourceId=$resourceId"

/**
 * The discovery-feed URL — the reference's exact form.
 *
 * `client.py` builds
 * `/wefeed-mobile-bff/tab-operating?page={page}&tabId={tabId}&version=`.
 *
 * Two details are part of the request and must not drift:
 *
 *  - the **trailing empty `version=`** — the parameter is present with an
 *    empty value. It is not a value to be filled in and not a parameter to
 *    be dropped;
 *  - the **parameter order** — `page`, then `tabId`, then `version`.
 *
 * Pure: a string, no network, no state, no authentication.
 */
internal fun tabFeedPath(tabId: Int, page: Int): String =
    "$PATH_TAB_OPERATING?page=$page&tabId=$tabId&version="
