package com.tribalflix.app.api

import org.json.JSONObject

/**
 * The discovery endpoint's seam.
 *
 * **Stage 2.** It exists because the method exists: the interface and the
 * endpoint arrive together, so no stage ever requires a method that only a
 * later stage introduces.
 *
 * **The ownership model, in one sentence:** `MovieBoxClient` implements
 * `MovieBoxDiscoveryApi`; `MovieBoxRepository` consumes it and owns the
 * parsing and the mapping. The repository does **not** implement this
 * interface, and the client does **not** interpret the feed — it retrieves
 * the body and hands it over raw.
 */
interface MovieBoxDiscoveryApi {

    /**
     * The discovery feed for one tab — the raw response body.
     *
     * The tab ids are 1 (home), 2 (movies), 5 (TV), 7 (shorts) and 8
     * (anime). The interpretation of the body — the sections, the banners,
     * the shelves — belongs to the parsing layer, not to here.
     */
    suspend fun getTabFeed(
        tabId: Int = 1,
        page: Int = 1
    ): JSONObject
}
