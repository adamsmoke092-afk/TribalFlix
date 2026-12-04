package com.tribalflix.app.api

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The URL builders and the request shape, asserted on the strings only —
 * no sockets, no server, no injected client (§13.4).
 *
 * **Stage 1** extracted the path/query construction. **Stage 2** adds the
 * discovery tab endpoint, which arrives together with the method that uses
 * it, and the optional `subjectType` on search.
 */
class MovieBoxClientUrlTest {

    @Test
    fun `search carries no query`() {
        assertEquals("/wefeed-mobile-bff/subject-api/search/v2", searchPath())
    }

    @Test
    fun `details carries the subject id`() {
        assertEquals(
            "/wefeed-mobile-bff/subject-api/get?subjectId=sub-1",
            detailsPath("sub-1")
        )
    }

    @Test
    fun `season info carries the subject id`() {
        assertEquals(
            "/wefeed-mobile-bff/subject-api/season-info?subjectId=sub-1",
            seasonInfoPath("sub-1")
        )
    }

    @Test
    fun `play info omits se and ep for a movie`() {
        assertEquals(
            "/wefeed-mobile-bff/subject-api/play-info/v2?subjectId=sub-1",
            playInfoPath("sub-1", 0, 0)
        )
    }

    @Test
    fun `play info carries se and ep for an episode`() {
        assertEquals(
            "/wefeed-mobile-bff/subject-api/play-info/v2?subjectId=sub-1&se=4&ep=1",
            playInfoPath("sub-1", 4, 1)
        )
    }

    @Test
    fun `resources omit se and ep for a movie`() {
        assertEquals(
            "/wefeed-mobile-bff/subject-api/resource?subjectId=sub-1&page=1&perPage=20",
            resourcesPath("sub-1", 0, 0, 1, 20, null)
        )
    }

    @Test
    fun `resources carry se and ep for an episode`() {
        assertEquals(
            "/wefeed-mobile-bff/subject-api/resource?subjectId=sub-1&se=4&ep=1&page=1&perPage=20",
            resourcesPath("sub-1", 4, 1, 1, 20, null)
        )
    }

    @Test
    fun `resources carry the resolution when one is asked for`() {
        assertEquals(
            "/wefeed-mobile-bff/subject-api/resource?subjectId=sub-1&page=1&perPage=20&resolution=1080",
            resourcesPath("sub-1", 0, 0, 1, 20, 1080)
        )
    }

    @Test
    fun `the recovery path percent-encodes all three values`() {
        val path = recoveryPath("sub 1", "r/2", "https://cdn.example.com/a b.mp4?x=1")

        assertTrue(path.startsWith("/wefeed-mobile-bff/subject-api/resource-position/v2?"))
        assertTrue(path.contains("subjectId=sub+1"))
        assertTrue(path.contains("resourceId=r%2F2"))
        assertTrue(path.contains("failUrl=https%3A%2F%2Fcdn.example.com%2Fa+b.mp4%3Fx%3D1"))
        assertTrue(path.endsWith("&failCode=404&resourceNum=0&isVip=true"))
    }

    @Test
    fun `captions carry the subject and the resource`() {
        assertEquals(
            "/wefeed-mobile-bff/subject-api/get-ext-captions?subjectId=sub-1&resourceId=r-1",
            captionsPath("sub-1", "r-1")
        )
    }

    // ---- Stage 2: the discovery feed ------------------------------------

    @Test
    fun `the discovery feed URL matches the reference exactly`() {
        assertEquals(
            "/wefeed-mobile-bff/tab-operating?page=1&tabId=1&version=",
            tabFeedPath(tabId = 1, page = 1)
        )
    }

    @Test
    fun `the discovery feed keeps the trailing empty version parameter`() {
        val path = tabFeedPath(tabId = 5, page = 2)

        // "version=" is present with an EMPTY value: it is the last thing in
        // the query, and nothing follows it.
        assertTrue(path.endsWith("&version="))
        assertEquals(path.length, path.indexOf("version=") + "version=".length)
    }

    @Test
    fun `different tab ids produce the correct discovery URL`() {
        // The five tabs the reference exposes: 1 home, 2 movies, 5 TV,
        // 7 shorts, 8 anime.
        assertEquals(
            "/wefeed-mobile-bff/tab-operating?page=1&tabId=1&version=",
            tabFeedPath(tabId = 1, page = 1)
        )
        assertEquals(
            "/wefeed-mobile-bff/tab-operating?page=1&tabId=2&version=",
            tabFeedPath(tabId = 2, page = 1)
        )
        assertEquals(
            "/wefeed-mobile-bff/tab-operating?page=1&tabId=5&version=",
            tabFeedPath(tabId = 5, page = 1)
        )
        assertEquals(
            "/wefeed-mobile-bff/tab-operating?page=1&tabId=7&version=",
            tabFeedPath(tabId = 7, page = 1)
        )
        assertEquals(
            "/wefeed-mobile-bff/tab-operating?page=1&tabId=8&version=",
            tabFeedPath(tabId = 8, page = 1)
        )
    }

    @Test
    fun `different pages produce the correct discovery URL`() {
        assertEquals(
            "/wefeed-mobile-bff/tab-operating?page=1&tabId=1&version=",
            tabFeedPath(tabId = 1, page = 1)
        )
        assertEquals(
            "/wefeed-mobile-bff/tab-operating?page=2&tabId=1&version=",
            tabFeedPath(tabId = 1, page = 2)
        )
        assertEquals(
            "/wefeed-mobile-bff/tab-operating?page=7&tabId=3&version=",
            tabFeedPath(tabId = 3, page = 7)
        )
    }

    // ---- Stage 2: the search payload ------------------------------------

    @Test
    fun `the search payload carries the supplied subject type`() {
        val payload = searchPayload("dune", page = 1, perPage = 15, subjectType = 2)

        assertEquals(2, payload.optInt("subjectType"))
    }

    @Test
    fun `the search payload defaults to subject type 0`() {
        assertEquals(0, DEFAULT_SUBJECT_TYPE)

        val payload = searchPayload(
            "dune",
            page = 1,
            perPage = 15,
            subjectType = DEFAULT_SUBJECT_TYPE
        )
        assertEquals(0, payload.optInt("subjectType"))
    }

    @Test
    fun `the search payload keeps every existing field`() {
        val payload = searchPayload("dune", page = 3, perPage = 25, subjectType = 0)

        // The FIELD SET — the same four the reference sends
        // (`client.py`: keyword, page, perPage, subjectType).
        assertEquals(
            setOf("keyword", "page", "perPage", "subjectType"),
            payload.keys().asSequence().toSet()
        )
        assertEquals("dune", payload.optString("keyword"))
        assertEquals(3, payload.optInt("page"))
        assertEquals(25, payload.optInt("perPage"))
        assertEquals(0, payload.optInt("subjectType"))
    }

    @Test
    fun `the serialized search body carries every field in the compact form`() {
        val body = searchPayload("dune", page = 3, perPage = 25, subjectType = 0).toString()

        // The body is what is signed and sent, byte for byte, so assert on
        // the STRING — not only on the object.
        //
        // The KEY ORDER is deliberately NOT asserted. `org.json` documents
        // `JSONObject` as an UNORDERED collection, so an iteration-order
        // assertion would test an implementation detail rather than the
        // request — and the two runtimes this app uses differ: Android's
        // `JSONObject` keeps insertion order, while the JVM artifact used
        // by the unit tests makes no such promise. What the server sees,
        // and what the signature covers, is the field set, the values and
        // the compact form; those are what is asserted here.
        assertTrue(body.contains("\"keyword\":\"dune\""))
        assertTrue(body.contains("\"page\":3"))
        assertTrue(body.contains("\"perPage\":25"))
        assertTrue(body.contains("\"subjectType\":0"))

        // Compact form — the reference sends `separators=(",", ":")`.
        assertFalse(body.contains(", "))
        assertFalse(body.contains(": "))

        // And the body parses back to exactly those fields and values.
        val parsed = JSONObject(body)
        assertEquals(
            setOf("keyword", "page", "perPage", "subjectType"),
            parsed.keys().asSequence().toSet()
        )
        assertEquals("dune", parsed.optString("keyword"))
        assertEquals(3, parsed.optInt("page"))
        assertEquals(25, parsed.optInt("perPage"))
        assertEquals(0, parsed.optInt("subjectType"))
    }
}
