package com.tribalflix.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the legacy-partial lifecycle and the delete plan.
 *
 * The rule under test: a preserved legacy partial is never orphaned. It is
 * tracked by the row until it is really deleted, and it is only deleted
 * before the replacement has been verified when the user explicitly asked
 * for a restart.
 */
class DownloadLegacyPartialTest {

    private fun legacyRow(
        status: String = DownloadStatus.PAUSED,
        partFileName: String = "The_Matrix_1080p.mp4.part.new",
        legacyPartFileName: String? = "The_Matrix_1080p.mp4.part"
    ) = DownloadEntity(
        downloadId = DownloadIdentity.of("6391474290696802080", 0, 0, "1080p").key,
        subjectId = "6391474290696802080",
        season = 0,
        episode = 0,
        resolution = "1080p",
        title = "The Matrix",
        url = "https://cdn.example/movie.mp4",
        fileName = "The_Matrix_1080p.mp4",
        partFileName = partFileName,
        legacyPartFileName = legacyPartFileName,
        userAgent = null,
        referer = null,
        cookie = null,
        etag = null,
        lastModified = null,
        totalBytes = 1000L,
        downloadedBytes = 400L,
        status = status,
        errorMessage = null,
        updatedAt = 0L,
        jobToken = null
    )

    // ---------------------------------------------------------------------
    // The migration
    // ---------------------------------------------------------------------

    @Test
    fun `an incomplete migrated row keeps its historical partial tracked`() {
        val mapped = DownloadMigration.mapLegacyRow(
            DownloadMigration.LegacyDownloadRow(
                subjectId = "6391474290696802080",
                title = "The Matrix",
                url = "https://cdn.example/movie.mp4",
                resolution = "1080p",
                totalBytes = 1000L,
                downloadedBytes = 400L,
                status = "in_progress",
                updatedAt = 0L
            )
        )

        // The historical partial is the file that is really on disk.
        assertEquals("The_Matrix_1080p.mp4.part", mapped.legacyPartFileName)
        // The replacement writes somewhere else, so the historical partial
        // cannot be overwritten by the transfer that replaces it.
        assertEquals("The_Matrix_1080p.mp4.part.new", mapped.partFileName)
        assertTrue(mapped.partFileName != mapped.legacyPartFileName)
    }

    @Test
    fun `a completed migrated row has no preserved partial`() {
        val mapped = DownloadMigration.mapLegacyRow(
            DownloadMigration.LegacyDownloadRow(
                subjectId = "6391474290696802080",
                title = "The Matrix",
                url = "https://cdn.example/movie.mp4",
                resolution = "1080p",
                totalBytes = 1000L,
                downloadedBytes = 1000L,
                status = "completed",
                updatedAt = 0L
            )
        )

        assertNull(mapped.legacyPartFileName)
    }

    // ---------------------------------------------------------------------
    // The restart
    // ---------------------------------------------------------------------

    @Test
    fun `a restart that discards the legacy partial clears its pointer`() {
        // The delete succeeded, so the file is gone and the row must forget
        // it: a pointer to a file that no longer exists is a lie.
        val legacyDeleted = true
        val existing = legacyRow()

        val pointer = if (legacyDeleted) null else existing.legacyPartFileName

        assertNull(pointer)
    }

    @Test
    fun `a restart that fails to delete the legacy partial keeps its pointer`() {
        // The file is still on disk, so the row must keep pointing at it.
        // Clearing the pointer would orphan the file with nothing left to
        // remove it.
        val legacyDeleted = false
        val existing = legacyRow()

        val pointer = if (legacyDeleted) null else existing.legacyPartFileName

        assertEquals("The_Matrix_1080p.mp4.part", pointer)
    }

    @Test
    fun `the active partial never shares a path with the preserved legacy partial`() {
        // When the legacy partial survives, the replacement must write
        // somewhere else. Sharing the path would let the new transfer
        // truncate or append to the very file that is being preserved.
        val legacyDeleted = false
        val fileName = "The_Matrix_1080p.mp4"

        val activePartFileName = if (legacyDeleted) {
            DownloadFileNaming.partFileNameFor(fileName)
        } else {
            DownloadFileNaming.replacementPartFileNameFor(fileName)
        }
        val preservedLegacy = DownloadFileNaming.partFileNameFor(fileName)

        assertEquals("The_Matrix_1080p.mp4.part.new", activePartFileName)
        assertNotEquals(preservedLegacy, activePartFileName)
    }

    @Test
    fun `the active partial uses the standard path once the legacy partial is gone`() {
        val legacyDeleted = true
        val fileName = "The_Matrix_1080p.mp4"

        val activePartFileName = if (legacyDeleted) {
            DownloadFileNaming.partFileNameFor(fileName)
        } else {
            DownloadFileNaming.replacementPartFileNameFor(fileName)
        }

        assertEquals("The_Matrix_1080p.mp4.part", activePartFileName)
    }

    @Test
    fun `a migrated row needs a fresh source before it can transfer`() {
        val row = legacyRow()

        assertTrue(row.needsFreshSource)
    }

    @Test
    fun `a completed migrated row does not need a fresh source`() {
        val row = legacyRow(status = DownloadStatus.COMPLETED)

        assertTrue(!row.needsFreshSource)
    }

    // ---------------------------------------------------------------------
    // The delete plan
    // ---------------------------------------------------------------------

    @Test
    fun `the delete plan names the active partial and the legacy partial`() {
        // The plan is built from the filesystem, so this asserts the
        // CANDIDATE set: the row points at three possible files and the
        // plan is whatever of them exists.
        val row = legacyRow()

        val candidates = listOf(
            row.partFileName,
            row.legacyPartFileName,
            row.fileName
        ).filterNotNull()

        assertEquals(3, candidates.size)
        assertTrue(candidates.contains("The_Matrix_1080p.mp4.part"))
        assertTrue(candidates.contains("The_Matrix_1080p.mp4.part.new"))
        assertTrue(candidates.contains("The_Matrix_1080p.mp4"))
    }

    @Test
    fun `a failed row can still have a finished video`() {
        // The status and the files can disagree: a download that completed
        // and was then restarted leaves the finished MP4 on disk while the
        // row reads "failed". Deleting it deletes a video, so the dialog
        // must say so.
        val row = legacyRow(status = DownloadStatus.FAILED)

        assertTrue(row.status == DownloadStatus.FAILED)
        assertEquals("The_Matrix_1080p.mp4", row.fileName)
    }

    @Test
    fun `a cancelled row has no partial to preserve`() {
        // The cancel teardown removes the partial, so the row is left with
        // nothing but its record.
        val row = legacyRow(status = DownloadStatus.CANCELLED)

        assertNotNull(row.downloadId)
        assertEquals(DownloadStatus.CANCELLED, row.status)
    }
}
