package com.tribalflix.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests that two different downloads can never claim the same file.
 *
 * The readable part of a name (title, season, episode, resolution) is not
 * unique, so the name carries a hash of the download identity.
 */
class DownloadFileCollisionTest {

    // TEST: two different subject ids with the identical title.

    @Test
    fun `two subjects with the same title get different file names`() {
        val first = DownloadIdentity.of("6391474290696802080", 0, 0, "1080p")
        val second = DownloadIdentity.of("7757713577092271008", 0, 0, "1080p")

        val firstName = DownloadFileNaming.fileNameFor(first, "The Matrix")
        val secondName = DownloadFileNaming.fileNameFor(second, "The Matrix")

        assertNotEquals(firstName, secondName)
    }

    @Test
    fun `two subjects with the same title get different partial file names`() {
        val first = DownloadIdentity.of("6391474290696802080", 0, 0, "1080p")
        val second = DownloadIdentity.of("7757713577092271008", 0, 0, "1080p")

        assertNotEquals(
            DownloadFileNaming.partFileNameFor(
                DownloadFileNaming.fileNameFor(first, "The Matrix")
            ),
            DownloadFileNaming.partFileNameFor(
                DownloadFileNaming.fileNameFor(second, "The Matrix")
            )
        )
    }

    // TEST: sanitisation collisions — different titles, same sanitised name.

    @Test
    fun `titles that sanitise to the same string get different file names`() {
        val first = DownloadIdentity.of("subject-a", 0, 0, "1080p")
        val second = DownloadIdentity.of("subject-b", 0, 0, "1080p")

        // Both sanitise to "Fast___Furious": the space and the punctuation
        // each become one underscore.
        assertEquals(
            DownloadFileNaming.sanitizeTitle("Fast & Furious"),
            DownloadFileNaming.sanitizeTitle("Fast @ Furious")
        )

        assertNotEquals(
            DownloadFileNaming.fileNameFor(first, "Fast & Furious"),
            DownloadFileNaming.fileNameFor(second, "Fast @ Furious")
        )
    }

    @Test
    fun `titles that differ only in punctuation get different file names`() {
        val first = DownloadIdentity.of("subject-a", 0, 0, "1080p")
        val second = DownloadIdentity.of("subject-b", 0, 0, "1080p")

        assertNotEquals(
            DownloadFileNaming.fileNameFor(first, "Mission: Impossible"),
            DownloadFileNaming.fileNameFor(second, "Mission Impossible")
        )
    }

    // TEST: long titles that share a prefix.

    @Test
    fun `long titles sharing a prefix get different file names`() {
        val prefix = "A Very Long Movie Title That Goes On And On "
        val first = DownloadIdentity.of("subject-a", 0, 0, "1080p")
        val second = DownloadIdentity.of("subject-b", 0, 0, "1080p")

        val firstName = DownloadFileNaming.fileNameFor(first, prefix + "One")
        val secondName = DownloadFileNaming.fileNameFor(second, prefix + "Two")

        assertNotEquals(firstName, secondName)
    }

    @Test
    fun `a long title is still truncated to a usable file name`() {
        val identity = DownloadIdentity.of("subject", 0, 0, "1080p")

        val name = DownloadFileNaming.fileNameFor(identity, "x".repeat(500))

        assertTrue(name.length <= 200)
        assertTrue(name.endsWith(".mp4"))
    }

    // The hash itself.

    @Test
    fun `the identity hash is deterministic`() {
        val identity = DownloadIdentity.of("subject", 1, 2, "1080p")

        assertEquals(identity.shortHash, identity.shortHash)
    }

    @Test
    fun `the identity hash is at least sixty four bits`() {
        val identity = DownloadIdentity.of("subject", 0, 0, "1080p")

        assertEquals(16, identity.shortHash.length)
    }

    @Test
    fun `the identity hash is lowercase hexadecimal`() {
        val identity = DownloadIdentity.of("subject", 0, 0, "1080p")

        assertTrue(identity.shortHash.matches(Regex("^[0-9a-f]{16}$")))
    }

    @Test
    fun `different identities get different hashes`() {
        val a = DownloadIdentity.of("subject-a", 0, 0, "1080p")
        val b = DownloadIdentity.of("subject-b", 0, 0, "1080p")
        val c = DownloadIdentity.of("subject-a", 1, 1, "1080p")
        val d = DownloadIdentity.of("subject-a", 0, 0, "720p")

        val hashes = listOf(a, b, c, d).map { it.shortHash }

        assertEquals(hashes.size, hashes.toSet().size)
    }

    @Test
    fun `the hash is derived from the canonical key`() {
        val identity = DownloadIdentity.of("subject", 2, 5, "720p")

        assertEquals(
            DownloadIdentity.sha256Hex(identity.key).take(16),
            identity.shortHash
        )
    }

    // TEST: a legacy name and a new name for the same title must not clash.

    @Test
    fun `a legacy name and a new name for the same title differ`() {
        val identity = DownloadIdentity.of("6391474290696802080", 0, 0, "1080p")

        val legacy = DownloadFileNaming.legacyFileNameFor("The Matrix", "1080p")
        val fresh = DownloadFileNaming.fileNameFor(identity, "The Matrix")

        assertNotEquals(legacy, fresh)
    }

    @Test
    fun `a legacy name keeps no hash`() {
        val legacy = DownloadFileNaming.legacyFileNameFor("The Matrix", "1080p")

        assertEquals("The_Matrix_1080p.mp4", legacy)
        // The legacy name has no identity hash: the file on disk was created
        // before the hash existed.
        assertFalse(legacy.matches(Regex(".*_[0-9a-f]{16}\\.mp4$")))
    }

    // The guard that refuses a name another download already owns.

    @Test
    fun `a name claimed by another download is refused`() {
        val available = DownloadFileNaming.isAvailableTo(
            claimedFileNames = listOf("The_Matrix_1080p_0123456789abcdef.mp4"),
            candidate = "The_Matrix_1080p_0123456789abcdef.mp4",
            targetExists = true,
            targetOwnedByOwner = false
        )

        assertFalse(available)
    }

    @Test
    fun `a name no other download claims is available`() {
        val available = DownloadFileNaming.isAvailableTo(
            claimedFileNames = listOf("Something_Else_1080p_0123456789abcdef.mp4"),
            candidate = "The_Matrix_1080p_0123456789abcdef.mp4",
            targetExists = false,
            targetOwnedByOwner = false
        )

        assertTrue(available)
    }

    @Test
    fun `a download may reuse its own file name`() {
        val available = DownloadFileNaming.isAvailableTo(
            claimedFileNames = emptyList(),
            candidate = "The_Matrix_1080p_0123456789abcdef.mp4",
            targetExists = true,
            targetOwnedByOwner = true
        )

        assertTrue(available)
    }
}
