package com.tribalflix.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [DownloadFileNaming].
 *
 * The legacy-name tests matter most: the migration points migrated rows at
 * files that already exist on disk, so a drifting legacy name would make
 * every completed download unreachable.
 */
class DownloadFileNamingTest {

    @Test
    fun `a movie is named title quality and identity hash`() {
        val identity = DownloadIdentity.of("subject", 0, 0, "1080p")

        val name = DownloadFileNaming.fileNameFor(identity, "MovieTitle")

        assertEquals("MovieTitle_1080p_${identity.shortHash}.mp4", name)
    }

    @Test
    fun `an episode is named title season episode quality and identity hash`() {
        val identity = DownloadIdentity.of("subject", 1, 2, "1080p")

        assertEquals(
            "SeriesTitle_S01E02_1080p_${identity.shortHash}.mp4",
            DownloadFileNaming.fileNameFor(identity, "SeriesTitle")
        )
    }

    @Test
    fun `episode numbers are zero padded to two digits`() {
        val identity = DownloadIdentity.of("subject", 3, 7, "720p")

        assertEquals(
            "SeriesTitle_S03E07_720p_${identity.shortHash}.mp4",
            DownloadFileNaming.fileNameFor(identity, "SeriesTitle")
        )
    }

    @Test
    fun `two episodes of one series get different file names`() {
        val first = DownloadIdentity.of("subject", 1, 1, "1080p")
        val second = DownloadIdentity.of("subject", 1, 2, "1080p")

        assertNotEquals(
            DownloadFileNaming.fileNameFor(first, "SeriesTitle"),
            DownloadFileNaming.fileNameFor(second, "SeriesTitle")
        )
    }

    @Test
    fun `two qualities of one episode get different file names`() {
        val full = DownloadIdentity.of("subject", 1, 1, "1080p")
        val half = DownloadIdentity.of("subject", 1, 1, "720p")

        assertNotEquals(
            DownloadFileNaming.fileNameFor(full, "SeriesTitle"),
            DownloadFileNaming.fileNameFor(half, "SeriesTitle")
        )
    }

    @Test
    fun `the part file name is the file name with a part suffix`() {
        assertEquals(
            "MovieTitle_1080p.mp4.part",
            DownloadFileNaming.partFileNameFor("MovieTitle_1080p.mp4")
        )
    }

    @Test
    fun `the replacement part file name is a different file from the legacy one`() {
        val legacy = DownloadFileNaming.partFileNameFor("MovieTitle_1080p.mp4")
        val replacement = DownloadFileNaming.replacementPartFileNameFor("MovieTitle_1080p.mp4")

        assertNotEquals(legacy, replacement)
        assertTrue(replacement.endsWith(".part.new"))
    }

    // The legacy convention, reproduced exactly.

    @Test
    fun `the legacy name matches the original implementation`() {
        // Original: title.replace("[^a-zA-Z0-9._-]", "_").take(80) + "_" + res + ".mp4"
        assertEquals(
            "The_Matrix_1080p.mp4",
            DownloadFileNaming.legacyFileNameFor("The Matrix", "1080p")
        )
    }

    @Test
    fun `the legacy name replaces unsafe characters with underscores`() {
        assertEquals(
            "A_B_C_720p.mp4",
            DownloadFileNaming.legacyFileNameFor("A/B:C", "720p")
        )
    }

    @Test
    fun `the legacy name truncates the title to eighty characters`() {
        val longTitle = "x".repeat(200)

        val name = DownloadFileNaming.legacyFileNameFor(longTitle, "1080p")

        assertTrue(name.startsWith("x".repeat(80)))
        assertEquals("x".repeat(80) + "_1080p.mp4", name)
    }

    @Test
    fun `the legacy name falls back to unknown for a missing resolution`() {
        assertEquals(
            "MovieTitle_unknown.mp4",
            DownloadFileNaming.legacyFileNameFor("MovieTitle", null)
        )
    }

    @Test
    fun `the legacy name falls back to unknown for a missing title`() {
        assertEquals(
            "unknown_1080p.mp4",
            DownloadFileNaming.legacyFileNameFor(null, "1080p")
        )
    }

    @Test
    fun `the new name differs from the legacy name for a movie`() {
        val identity = DownloadIdentity.of("subject", 0, 0, "1080p")

        // The new name carries the identity hash; the legacy name does not.
        // That difference is what stops a new download from overwriting a
        // legacy file that belongs to a different subject with the same
        // title.
        assertNotEquals(
            DownloadFileNaming.legacyFileNameFor("The Matrix", "1080p"),
            DownloadFileNaming.fileNameFor(identity, "The Matrix")
        )
    }

    @Test
    fun `the legacy name is still produced exactly for a migrated row`() {
        // The migration relies on this: the file already on disk has this
        // name and must stay reachable.
        assertEquals(
            "The_Matrix_1080p.mp4",
            DownloadFileNaming.legacyFileNameFor("The Matrix", "1080p")
        )
    }

    @Test
    fun `the new name differs from the legacy name for an episode`() {
        val identity = DownloadIdentity.of("subject", 1, 2, "1080p")

        assertNotEquals(
            DownloadFileNaming.legacyFileNameFor("SeriesTitle", "1080p"),
            DownloadFileNaming.fileNameFor(identity, "SeriesTitle")
        )
    }

    // The sanitiser must never produce a path traversal.

    @Test
    fun `path separators cannot survive sanitising`() {
        val name = DownloadFileNaming.sanitizeTitle("../../etc/passwd")

        assertTrue(!name.contains("/"))
        assertTrue(!name.contains("\\"))
    }

    @Test
    fun `a dot-only title is replaced`() {
        assertEquals("unknown", DownloadFileNaming.sanitizeTitle(".."))
        assertEquals("unknown", DownloadFileNaming.sanitizeTitle("."))
    }

    @Test
    fun `a blank title is replaced`() {
        assertEquals("unknown", DownloadFileNaming.sanitizeTitle(""))
        assertEquals("unknown", DownloadFileNaming.sanitizeTitle(null))
    }

    @Test
    fun `the file name stays within the filesystem limit`() {
        val identity = DownloadIdentity.of("subject", 1, 2, "1080p")

        val name = DownloadFileNaming.fileNameFor(identity, "x".repeat(200))

        assertTrue(name.length <= 200)
        assertTrue(name.endsWith(".mp4"))
    }
}
