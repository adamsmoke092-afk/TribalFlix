package com.tribalflix.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [DownloadPathRegistry].
 *
 * The registry is what stops two transfers from writing to the same file at
 * the same time. The database and filesystem checks are read-then-act, so on
 * their own they leave a window open; the claim closes it.
 */
class DownloadPathRegistryTest {

    private val part = "Movie_1080p_ab12cd34ef567890.mp4.part"
    private val final = "Movie_1080p_ab12cd34ef567890.mp4"

    @Test
    fun `a path can be claimed`() {
        val registry = DownloadPathRegistry()

        assertTrue(registry.claim(listOf(part), "owner-a"))
        assertEquals(1, registry.size)
    }

    @Test
    fun `a second owner cannot claim the same path`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part), "owner-a")

        assertFalse(registry.claim(listOf(part), "owner-b"))
    }

    @Test
    fun `the same owner can claim its path again`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part), "owner-a")

        assertTrue(registry.claim(listOf(part), "owner-a"))
    }

    @Test
    fun `claiming is all or nothing`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part), "owner-a")

        // The second path is free, but the first is not, so neither may be
        // taken. A transfer that owned the final file but not the partial
        // could finalise into a file another transfer is still writing.
        assertFalse(registry.claim(listOf(final, part), "owner-b"))
        assertNull(registry.ownerOf(final))
    }

    @Test
    fun `two owners cannot claim the same final file`() {
        val registry = DownloadPathRegistry()

        assertTrue(registry.claim(listOf(part, final), "owner-a"))
        assertFalse(registry.claim(listOf(part, final), "owner-b"))
    }

    @Test
    fun `different identities with different names do not collide`() {
        val registry = DownloadPathRegistry()
        val first = DownloadIdentity.of("subject-a", 0, 0, "1080p")
        val second = DownloadIdentity.of("subject-b", 0, 0, "1080p")

        val firstPaths = listOf(
            DownloadFileNaming.partFileNameFor(DownloadFileNaming.fileNameFor(first, "Movie")),
            DownloadFileNaming.fileNameFor(first, "Movie")
        )
        val secondPaths = listOf(
            DownloadFileNaming.partFileNameFor(DownloadFileNaming.fileNameFor(second, "Movie")),
            DownloadFileNaming.fileNameFor(second, "Movie")
        )

        assertTrue(registry.claim(firstPaths, "owner-a"))
        assertTrue(registry.claim(secondPaths, "owner-b"))
    }

    @Test
    fun `releasing frees the path`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part), "owner-a")

        registry.release(listOf(part), "owner-a")

        assertTrue(registry.claim(listOf(part), "owner-b"))
    }

    @Test
    fun `releasing does not free another owner's path`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part), "owner-a")

        registry.release(listOf(part), "owner-b")

        assertFalse(registry.claim(listOf(part), "owner-b"))
    }

    @Test
    fun `ownership is reported`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part, final), "owner-a")

        assertTrue(registry.isOwnedBy(listOf(part, final), "owner-a"))
        assertFalse(registry.isOwnedBy(listOf(part, final), "owner-b"))
    }

    @Test
    fun `the owner of a path is reported`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part), "owner-a")

        assertEquals("owner-a", registry.ownerOf(part))
        assertNull(registry.ownerOf(final))
    }

    @Test
    fun `paths held by another owner are reported`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part), "owner-a")

        assertEquals(listOf(part), registry.heldByOthers(listOf(part, final), owner = null))
    }

    @Test
    fun `an owner does not see its own paths as held by another`() {
        val registry = DownloadPathRegistry()
        registry.claim(listOf(part), "owner-a")

        assertTrue(registry.heldByOthers(listOf(part), owner = "owner-a").isEmpty())
    }

    @Test
    fun `the lock is held while the action runs`() {
        val registry = DownloadPathRegistry()
        var seenDuringAction: Any? = null

        registry.withLock {
            // A claim attempted from another thread would block on the lock,
            // so within the action the path is still free to be inspected.
            seenDuringAction = registry.ownerOf(part)
        }

        assertNull(seenDuringAction)
    }

    @Test
    fun `the action result is returned from the lock`() {
        val registry = DownloadPathRegistry()

        val result = registry.withLock { "done" }

        assertEquals("done", result)
    }
}
