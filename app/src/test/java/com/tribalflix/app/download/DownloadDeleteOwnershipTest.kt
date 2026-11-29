package com.tribalflix.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for deletion versus path ownership.
 *
 * The defect these guard against: two different download identities can point
 * at the SAME file path. A legacy row keeps its historical name (which has
 * no identity hash), and two subjects can share a title. Deleting one row
 * must not remove a file that another row's ACTIVE transfer is writing to.
 */
class DownloadDeleteOwnershipTest {

    private val part = "The_Matrix_1080p.mp4.part"
    private val final = "The_Matrix_1080p.mp4"

    @Test
    fun `a path held by another owner is reported as held`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part, final), "owner-b")

        val held = registry.heldByOthers(listOf(part, final), owner = null)

        assertEquals(2, held.size)
        assertTrue(held.contains(part))
        assertTrue(held.contains(final))
    }

    @Test
    fun `a path held by no one is not reported as held`() {
        val registry = DownloadPathRegistry()

        val held = registry.heldByOthers(listOf(part, final), owner = null)

        assertTrue(held.isEmpty())
    }

    @Test
    fun `an owner does not see its own claim as held by another`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part, final), "owner-a")

        // The owner may clean up its own files.
        val held = registry.heldByOthers(listOf(part, final), owner = "owner-a")

        assertTrue(held.isEmpty())
    }

    @Test
    fun `deleting one row does not remove another row's claimed files`() {
        val registry = DownloadPathRegistry()
        // Row B is actively downloading into these paths.
        registry.claim(listOf(part, final), "owner-b")

        // Row A names the same paths but owns nothing.
        val filesToDelete = listOf(part, final)
        val protected = registry.heldByOthers(filesToDelete, owner = null).toSet()

        // Every file row A names is protected, so none is deleted.
        assertEquals(2, protected.size)
        assertTrue(filesToDelete.all { it in protected })
    }

    @Test
    fun `a row may delete its own files once its own transfer has stopped`() {
        val registry = DownloadPathRegistry()
        // The transfer claimed the paths, then stopped and released them.
        registry.claim(listOf(part, final), "owner-a")
        registry.release(listOf(part, final), "owner-a")

        // Nothing holds them now, so the delete proceeds.
        val protected = registry.heldByOthers(listOf(part, final), owner = null)

        assertTrue(protected.isEmpty())
    }

    @Test
    fun `a third row's claim blocks the delete of a shared path`() {
        val registry = DownloadPathRegistry()
        // Row A holds the paths.
        registry.claim(listOf(part, final), "owner-a")
        // Row B is deleted. It names the same paths.
        val protectedByB = registry.heldByOthers(listOf(part, final), owner = "owner-b")

        assertEquals(2, protectedByB.size)
    }

    @Test
    fun `an unclaimed path shared by two rows can be deleted`() {
        val registry = DownloadPathRegistry()
        // Neither row is transferring; the path is simply unclaimed.
        val protected = registry.heldByOthers(listOf(part), owner = "owner-b")

        assertTrue(protected.isEmpty())
    }

    @Test
    fun `two identities can be given the same path only by a legacy name`() {
        // A legacy row keeps the historical name, which carries no identity
        // hash — so two subjects with the same title point at one file. This
        // is exactly why deletion must consult the ownership registry rather
        // than trusting the row that names the file.
        val legacyName = DownloadFileNaming.legacyFileNameFor("The Matrix", "1080p")

        assertEquals("The_Matrix_1080p.mp4", legacyName)
        assertTrue(legacyName == final)
    }

    @Test
    fun `a new name carries the identity hash and so cannot collide`() {
        val first = DownloadIdentity.of("subject-a", 0, 0, "1080p")
        val second = DownloadIdentity.of("subject-b", 0, 0, "1080p")

        assertNotEquals(
            DownloadFileNaming.fileNameFor(first, "The Matrix"),
            DownloadFileNaming.fileNameFor(second, "The Matrix")
        )
    }

    @Test
    fun `the ownership check does not weaken the claim check`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part), "owner-a")

        // A second owner still cannot claim the path.
        assertFalse(registry.claim(listOf(part), "owner-b"))
    }
}
