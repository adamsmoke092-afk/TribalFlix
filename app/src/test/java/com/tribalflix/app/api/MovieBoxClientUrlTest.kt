package com.tribalflix.app.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The URL builders, asserted on the strings only — no sockets, no server, no
 * injected client (§13.4).
 *
 * **Stage 1.** The discovery tab URL is deliberately absent: the endpoint
 * arrives with Stage 2, and nothing may assert on a method that does not
 * exist yet.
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
}
