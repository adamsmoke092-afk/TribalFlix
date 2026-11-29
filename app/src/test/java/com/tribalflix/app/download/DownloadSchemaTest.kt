package com.tribalflix.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [DownloadMigration].
 *
 * The migration rebuilds the table, so the SQL it runs must produce exactly
 * the schema the entity declares. These tests compare the two, and check the
 * value mapping for a legacy row.
 */
class DownloadSchemaTest {

    /**
     * The columns the version 2 table must have, with the SQL type and
     * nullability the entity declares.
     */
    private val expectedColumns = listOf(
        "downloadId" to (true to "TEXT"),
        "subjectId" to (true to "TEXT"),
        "season" to (true to "INTEGER"),
        "episode" to (true to "INTEGER"),
        "resolution" to (true to "TEXT"),
        "title" to (false to "TEXT"),
        "url" to (true to "TEXT"),
        "fileName" to (true to "TEXT"),
        "partFileName" to (true to "TEXT"),
        "legacyPartFileName" to (false to "TEXT"),
        "userAgent" to (false to "TEXT"),
        "referer" to (false to "TEXT"),
        "cookie" to (false to "TEXT"),
        "etag" to (false to "TEXT"),
        "lastModified" to (false to "TEXT"),
        "totalBytes" to (true to "INTEGER"),
        "downloadedBytes" to (true to "INTEGER"),
        "status" to (true to "TEXT"),
        "errorMessage" to (false to "TEXT"),
        "updatedAt" to (true to "INTEGER"),
        "jobToken" to (false to "TEXT")
    )

    /** Parses `name` + NOT NULL + type out of one column definition. */
    private fun parseColumn(definition: String): Triple<String, Boolean, String>? {
        val trimmed = definition.trim().trimEnd(',')
        if (trimmed.isEmpty()) return null
        val notNull = trimmed.contains("NOT NULL", ignoreCase = true)
        val withoutNotNull = trimmed.replace("NOT NULL", "", ignoreCase = true).trim()
        val type = withoutNotNull.substringAfterLast(' ').trim().uppercase()
        val name = withoutNotNull.substringBeforeLast(' ').trim().trim('`', ' ')
        return Triple(name, notNull, type)
    }

    @Test
    fun `the migration table declares every column the entity declares`() {
        val body = DownloadMigration.CREATE_DOWNLOADS_V2
            .substringAfter("(", missingDelimiterValue = "")
            .substringBeforeLast(")")

        val declared = body.split("\n")
            .mapNotNull { line ->
                val cleaned = line.trim().removeSuffix(",")
                if (cleaned.isEmpty() || cleaned.startsWith("PRIMARY KEY")) null
                else parseColumn(cleaned)
            }
            .associate { it.first to it }

        val expected = expectedColumns.toMap()

        assertEquals(
            "the migration table and the entity disagree about the columns",
            expected.keys,
            declared.keys
        )
    }

    @Test
    fun `the migration table declares the right types and nullability`() {
        val body = DownloadMigration.CREATE_DOWNLOADS_V2
            .substringAfter("(", missingDelimiterValue = "")
            .substringBeforeLast(")")

        val declared = body.split("\n")
            .mapNotNull { line ->
                val cleaned = line.trim().removeSuffix(",")
                if (cleaned.isEmpty() || cleaned.startsWith("PRIMARY KEY")) null
                else parseColumn(cleaned)
            }
            .associate { it.first to (it.second to it.third) }

        for ((name, expected) in expectedColumns) {
            assertEquals("column $name", expected, declared[name])
        }
    }

    @Test
    fun `the migration table uses the download id as its primary key`() {
        assertTrue(
            DownloadMigration.CREATE_DOWNLOADS_V2.contains("PRIMARY KEY(`downloadId`)")
        )
    }

    @Test
    fun `the migration is declared for version one to version two`() {
        assertEquals(1, DownloadMigration.MIGRATION_1_2.startVersion)
        assertEquals(2, DownloadMigration.MIGRATION_1_2.endVersion)
    }

    // ---------------------------------------------------------------------
    // The value mapping
    // ---------------------------------------------------------------------

    private fun legacy(
        subjectId: String = "6391474290696802080",
        title: String? = "The Matrix",
        resolution: String? = "1080p",
        status: String = "in_progress"
    ) = DownloadMigration.LegacyDownloadRow(
        subjectId = subjectId,
        title = title,
        url = "https://cdn.example/movie.mp4",
        resolution = resolution,
        totalBytes = 1000L,
        downloadedBytes = 400L,
        status = status,
        updatedAt = 12345L
    )

    @Test
    fun `a legacy row keeps its historical file name`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy())

        assertEquals("The_Matrix_1080p.mp4", mapped.fileName)
    }

    @Test
    fun `a legacy row with no resolution keeps the unknown fallback name`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy(resolution = null))

        assertEquals("The_Matrix_unknown.mp4", mapped.fileName)
        assertEquals("unknown", mapped.resolution)
    }

    @Test
    fun `a legacy row becomes season zero episode zero`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy())

        assertEquals(0, mapped.season)
        assertEquals(0, mapped.episode)
    }

    @Test
    fun `a legacy row gets the identity of its subject and resolution`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy())
        val expected = DownloadIdentity.of("6391474290696802080", 0, 0, "1080p")

        assertEquals(expected.key, mapped.downloadId)
    }

    @Test
    fun `a completed legacy row keeps the completed status`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy(status = "completed"))

        assertEquals(DownloadStatus.COMPLETED, mapped.status)
        assertNull(mapped.errorMessage)
        assertNull(mapped.legacyPartFileName)
    }

    @Test
    fun `an incomplete legacy row migrates to paused`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy(status = "in_progress"))

        assertEquals(DownloadStatus.PAUSED, mapped.status)
        assertNotNull(mapped.errorMessage)
    }

    @Test
    fun `an incomplete legacy row preserves its historical partial`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy(status = "in_progress"))

        // The legacy partial keeps its own path, and the replacement writes
        // to a different one, so the old bytes survive until the replacement
        // is verified.
        assertEquals("The_Matrix_1080p.mp4.part", mapped.legacyPartFileName)
        assertNotEquals(mapped.legacyPartFileName, mapped.partFileName)
    }

    @Test
    fun `a migrated row has no user agent so it needs a fresh source`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy(status = "in_progress"))

        assertNull(mapped.userAgent)
        assertTrue(mapped.needsFreshSource)
    }

    @Test
    fun `a migrated completed row does not need a fresh source`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy(status = "completed"))

        assertFalse(mapped.needsFreshSource)
    }

    @Test
    fun `a migrated row keeps its url and progress`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy())

        assertEquals("https://cdn.example/movie.mp4", mapped.url)
        assertEquals(1000L, mapped.totalBytes)
        assertEquals(400L, mapped.downloadedBytes)
        assertEquals(12345L, mapped.updatedAt)
    }

    @Test
    fun `a legacy status that is not recognised becomes paused`() {
        assertEquals(DownloadStatus.PAUSED, DownloadMigration.mapLegacyStatus("pending"))
        assertEquals(DownloadStatus.PAUSED, DownloadMigration.mapLegacyStatus("paused"))
        assertEquals(DownloadStatus.FAILED, DownloadMigration.mapLegacyStatus("failed"))
        assertEquals(DownloadStatus.COMPLETED, DownloadMigration.mapLegacyStatus("completed"))
    }

    @Test
    fun `a legacy resolution that is not a plain label does not abort the migration`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy(resolution = "1080p/2"))

        // The substitution keeps the row valid and unique: the old primary
        // key was the subject id, so at most one row exists per subject.
        assertEquals("unknown", mapped.resolution)
        assertNotNull(mapped.downloadId)
    }

    @Test
    fun `a migrated row has no validator because the old schema stored none`() {
        val mapped = DownloadMigration.mapLegacyRow(legacy())

        assertNull(mapped.etag)
        assertNull(mapped.lastModified)
    }

    @Test
    fun `the insert statement covers every column of the new table`() {
        // The number of placeholders must match the number of columns, or
        // the migration fails at runtime with a bind-count error.
        val columnCount = DownloadMigration.CREATE_DOWNLOADS_V2
            .substringAfter("(", missingDelimiterValue = "")
            .substringBeforeLast(")")
            .split("\n")
            .count { line ->
                val cleaned = line.trim().removeSuffix(",")
                cleaned.isNotEmpty() && !cleaned.startsWith("PRIMARY KEY")
            }

        val placeholders = DownloadMigration.INSERT_DOWNLOADS_V2
            .substringAfter("VALUES (", missingDelimiterValue = "")
            .substringBeforeLast(")")
            .split(",")
            .count { it.isNotBlank() }

        assertEquals(columnCount, placeholders)
    }
}
