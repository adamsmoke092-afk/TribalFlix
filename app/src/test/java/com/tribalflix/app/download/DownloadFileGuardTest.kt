package com.tribalflix.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [DownloadFileGuard].
 *
 * The defect these guard against: two different download rows can name the
 * SAME physical file, and deleting one row removed the file the other row
 * still needed.
 */
class DownloadFileGuardTest {

    private val legacyName = "The_Matrix_1080p.mp4"
    private val legacyPart = "The_Matrix_1080p.mp4.part"
    private val legacyReplacementPart = "The_Matrix_1080p.mp4.part.new"

    private fun row(
        downloadId: String,
        subjectId: String,
        fileName: String,
        partFileName: String,
        legacyPartFileName: String? = null
    ) = DownloadEntity(
        downloadId = downloadId,
        subjectId = subjectId,
        season = 0,
        episode = 0,
        resolution = "1080p",
        title = "The Matrix",
        url = "https://cdn.example/movie.mp4",
        fileName = fileName,
        partFileName = partFileName,
        legacyPartFileName = legacyPartFileName,
        userAgent = "ua",
        referer = null,
        cookie = null,
        etag = null,
        lastModified = null,
        totalBytes = 1000L,
        downloadedBytes = 400L,
        status = DownloadStatus.COMPLETED,
        errorMessage = null,
        updatedAt = 0L,
        jobToken = null
    )

    // TEST: two legacy rows sharing a final filename.

    @Test
    fun `two legacy rows sharing a final filename keep the file`() {
        // Two different subjects with the same title. Both migrated rows keep
        // the historical name, which carries no identity hash.
        val rowA = row("id-a", "subject-a", legacyName, legacyReplacementPart, legacyPart)
        val rowB = row("id-b", "subject-b", legacyName, legacyReplacementPart, legacyPart)

        val referencing = DownloadFileGuard.referencingRows(
            fileName = legacyName,
            rows = listOf(rowA, rowB),
            exceptDownloadId = "id-a"
        )

        assertEquals(listOf(rowB), referencing)
        assertFalse(
            DownloadFileGuard.mayDelete(
                fileName = legacyName,
                referencingRows = referencing,
                heldByAnotherTransfer = false
            )
        )
    }

    @Test
    fun `a file no other row references may be deleted`() {
        val rowA = row("id-a", "subject-a", legacyName, legacyReplacementPart, legacyPart)
        val rowB = row(
            "id-b", "subject-b",
            "Other_Movie_1080p.mp4", "Other_Movie_1080p.mp4.part.new"
        )

        val referencing = DownloadFileGuard.referencingRows(
            fileName = legacyName,
            rows = listOf(rowA, rowB),
            exceptDownloadId = "id-a"
        )

        assertTrue(referencing.isEmpty())
        assertTrue(
            DownloadFileGuard.mayDelete(
                fileName = legacyName,
                referencingRows = referencing,
                heldByAnotherTransfer = false
            )
        )
    }

    // TEST: two rows sharing a partial filename.

    @Test
    fun `two rows sharing a partial filename keep the partial`() {
        val rowA = row("id-a", "subject-a", legacyName, legacyReplacementPart, legacyPart)
        val rowB = row("id-b", "subject-b", legacyName, legacyReplacementPart, legacyPart)

        val referencing = DownloadFileGuard.referencingRows(
            fileName = legacyPart,
            rows = listOf(rowA, rowB),
            exceptDownloadId = "id-a"
        )

        assertEquals(listOf(rowB), referencing)
        assertFalse(
            DownloadFileGuard.mayDelete(
                fileName = legacyPart,
                referencingRows = referencing,
                heldByAnotherTransfer = false
            )
        )
    }

    @Test
    fun `two rows sharing the replacement partial keep it`() {
        val rowA = row("id-a", "subject-a", legacyName, legacyReplacementPart, legacyPart)
        val rowB = row("id-b", "subject-b", legacyName, legacyReplacementPart, legacyPart)

        val referencing = DownloadFileGuard.referencingRows(
            fileName = legacyReplacementPart,
            rows = listOf(rowA, rowB),
            exceptDownloadId = "id-a"
        )

        assertEquals(listOf(rowB), referencing)
        assertFalse(
            DownloadFileGuard.mayDelete(
                fileName = legacyReplacementPart,
                referencingRows = referencing,
                heldByAnotherTransfer = false
            )
        )
    }

    // The row doing the deleting does not count as a reference to its own
    // file.

    @Test
    fun `the deleting row does not block its own file`() {
        val rowA = row("id-a", "subject-a", legacyName, legacyReplacementPart, legacyPart)

        val referencing = DownloadFileGuard.referencingRows(
            fileName = legacyName,
            rows = listOf(rowA),
            exceptDownloadId = "id-a"
        )

        assertTrue(referencing.isEmpty())
    }

    // A live transfer always wins.

    @Test
    fun `a file held by a live transfer is never deleted`() {
        val rowA = row("id-a", "subject-a", legacyName, legacyReplacementPart, legacyPart)

        assertFalse(
            DownloadFileGuard.mayDelete(
                fileName = legacyName,
                referencingRows = emptyList(),
                heldByAnotherTransfer = true
            )
        )
    }

    @Test
    fun `a file with no references and no live transfer may be deleted`() {
        assertTrue(
            DownloadFileGuard.mayDelete(
                fileName = legacyName,
                referencingRows = emptyList(),
                heldByAnotherTransfer = false
            )
        )
    }

    // The reference rule covers all three file columns.

    @Test
    fun `a row references a file through any of its three columns`() {
        val row = row("id-a", "subject-a", legacyName, legacyReplacementPart, legacyPart)

        assertTrue(row.references(legacyName))
        assertTrue(row.references(legacyReplacementPart))
        assertTrue(row.references(legacyPart))
        assertFalse(row.references("Something_Else.mp4"))
    }
}
