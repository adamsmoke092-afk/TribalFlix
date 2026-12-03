package com.tribalflix.app.api.parsing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

/**
 * The manifest-URL extraction, which moved out of the transport file in
 * Stage 1.
 *
 * The payloads are built in code rather than stored as fixtures, so the
 * base64 is exact and the test has no hand-written constant to get wrong.
 */
class ManifestParserTest {

    private fun b64(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray())

    @Test
    fun `it decodes an edge-cache urlprefix cookie`() {
        val cookie = "urlprefix=${b64("https://cdn.example.com/dash/manifest.mpd*/")}; other=1"

        assertEquals(
            "https://cdn.example.com/dash/manifest.mpd/index.mpd",
            extractEdgeCacheManifest(cookie)
        )
    }

    @Test
    fun `it returns null for an edge-cache cookie that is not a dash url`() {
        val cookie = "urlprefix=${b64("https://cdn.example.com/hls/playlist.m3u8*/")}; other=1"

        assertNull(extractEdgeCacheManifest(cookie))
    }

    @Test
    fun `it returns null for a cookie with no urlprefix`() {
        assertNull(extractEdgeCacheManifest("other=1"))
        assertNull(extractEdgeCacheManifest(""))
    }

    @Test
    fun `it decodes a cloudfront policy cookie`() {
        val policy = """{"Statement":[{"Resource":"https://cdn.example.com/dash/manifest.mpd*/"}]}"""
        val cookie = "CloudFront-Policy=${b64(policy)}; other=1"

        assertEquals(
            "https://cdn.example.com/dash/manifest.mpd/index.mpd",
            extractCloudFrontManifest(cookie)
        )
    }

    @Test
    fun `it returns null for a cloudfront policy that is not a dash url`() {
        val policy = """{"Statement":[{"Resource":"https://cdn.example.com/hls/playlist.m3u8*/"}]}"""
        val cookie = "CloudFront-Policy=${b64(policy)}; other=1"

        assertNull(extractCloudFrontManifest(cookie))
    }

    @Test
    fun `it returns null for a malformed cloudfront cookie`() {
        assertNull(extractCloudFrontManifest("CloudFront-Policy=not-base64!!; other=1"))
        assertNull(extractCloudFrontManifest("other=1"))
    }
}
