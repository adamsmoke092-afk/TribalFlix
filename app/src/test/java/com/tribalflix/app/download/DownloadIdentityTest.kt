package com.tribalflix.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [DownloadIdentity].
 *
 * Pure JVM — no Android dependencies.
 */
class DownloadIdentityTest {

    private val movie = DownloadIdentity.of("6391474290696802080", 0, 0, "1080p")

    // TEST A: two episodes of one series are different downloads.

    @Test
    fun `two episodes of one series have different identities`() {
        val s01e01 = DownloadIdentity.of("6391474290696802080", 1, 1, "1080p")
        val s01e02 = DownloadIdentity.of("6391474290696802080", 1, 2, "1080p")

        assertNotEquals(s01e01.key, s01e02.key)
        assertNotEquals(s01e01, s01e02)
    }

    // TEST B: two resolutions of one movie are different downloads.

    @Test
    fun `two resolutions of one movie have different identities`() {
        val full = DownloadIdentity.of("6391474290696802080", 0, 0, "1080p")
        val half = DownloadIdentity.of("6391474290696802080", 0, 0, "720p")

        assertNotEquals(full.key, half.key)
    }

    // TEST C: two resolutions of one episode are different downloads.

    @Test
    fun `two resolutions of one episode have different identities`() {
        val full = DownloadIdentity.of("6391474290696802080", 2, 5, "1080p")
        val half = DownloadIdentity.of("6391474290696802080", 2, 5, "720p")

        assertNotEquals(full.key, half.key)
    }

    // TEST D: the same movie at the same quality is the same download.

    @Test
    fun `the same movie and quality produce the same identity`() {
        val first = DownloadIdentity.of("6391474290696802080", 0, 0, "1080p")
        val second = DownloadIdentity.of("6391474290696802080", 0, 0, "1080p")

        assertEquals(first.key, second.key)
        assertEquals(first, second)
    }

    // TEST E: seasons and episodes never collide.

    @Test
    fun `different seasons and episodes never collide`() {
        val keys = listOf(
            DownloadIdentity.of("s", 1, 1, "1080p"),
            DownloadIdentity.of("s", 1, 2, "1080p"),
            DownloadIdentity.of("s", 2, 1, "1080p"),
            DownloadIdentity.of("s", 2, 2, "1080p"),
            DownloadIdentity.of("s", 1, 10, "1080p"),
            DownloadIdentity.of("s", 10, 1, "1080p")
        ).map { it.key }

        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `a movie and an episode of the same subject never collide`() {
        val asMovie = DownloadIdentity.of("s", 0, 0, "1080p")
        val asEpisode = DownloadIdentity.of("s", 1, 1, "1080p")

        assertNotEquals(asMovie.key, asEpisode.key)
    }

    // The encoding must not be ambiguous when a component contains the
    // separator a naive join would use.

    @Test
    fun `components containing a colon cannot collide`() {
        val a = DownloadIdentity("a:1", 2, 3, "4")
        val b = DownloadIdentity("a", 1, 2, "3:4")

        assertNotEquals(a.key, b.key)
    }

    @Test
    fun `components containing a pipe cannot collide`() {
        val a = DownloadIdentity("a|1", 2, 3, "4")
        val b = DownloadIdentity("a", 1, 2, "3|4")

        assertNotEquals(a.key, b.key)
    }

    @Test
    fun `the key round trips back to its components`() {
        val original = DownloadIdentity.of("6391474290696802080", 3, 7, "720p")
        val parsed = DownloadIdentity.parse(original.key)

        assertEquals(original, parsed)
    }

    @Test
    fun `a key with a colon in the subject id round trips`() {
        val original = DownloadIdentity("a:1", 2, 3, "4")
        val parsed = DownloadIdentity.parse(original.key)

        assertEquals(original, parsed)
    }

    @Test
    fun `a key with a colon in the resolution round trips`() {
        val original = DownloadIdentity("a", 1, 2, "3:4")
        val parsed = DownloadIdentity.parse(original.key)

        assertEquals(original, parsed)
    }

    @Test
    fun `a subject id with a non ascii character round trips`() {
        val original = DownloadIdentity("café", 0, 0, "1080p")
        val parsed = DownloadIdentity.parse(original.key)

        assertEquals(original, parsed)
    }

    @Test
    fun `the key is deterministic`() {
        val first = DownloadIdentity.of("subject", 1, 2, "1080p").key
        val second = DownloadIdentity.of("subject", 1, 2, "1080p").key

        assertEquals(first, second)
    }

    @Test
    fun `the key carries a version prefix`() {
        assertTrue(movie.key.startsWith(DownloadIdentity.KEY_PREFIX))
    }

    // Validation: a bad component must fail loudly rather than silently merge
    // two downloads.

    @Test(expected = IllegalArgumentException::class)
    fun `a blank subject id is rejected`() {
        DownloadIdentity.of("   ", 0, 0, "1080p")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a negative season is rejected`() {
        DownloadIdentity.of("subject", -1, 0, "1080p")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a negative episode is rejected`() {
        DownloadIdentity.of("subject", 0, -1, "1080p")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a blank resolution is rejected`() {
        DownloadIdentity.of("subject", 0, 0, "")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a resolution with a separator is rejected`() {
        DownloadIdentity.of("subject", 0, 0, "1080p:1")
    }

    @Test
    fun `a malformed key does not parse`() {
        assertNull(DownloadIdentity.parse("not-a-key"))
        assertNull(DownloadIdentity.parse(DownloadIdentity.KEY_PREFIX + "99:short"))
    }

    @Test
    fun `an episode is distinguishable from a movie`() {
        assertTrue(!movie.isEpisode)
        assertTrue(DownloadIdentity.of("s", 1, 1, "1080p").isEpisode)
    }
}
