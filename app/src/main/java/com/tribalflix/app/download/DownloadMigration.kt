package com.tribalflix.app.download

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The explicit migration from database version 1 to version 2.
 *
 * Version 1 keyed downloads by `subjectId` alone and had no season, episode
 * or file-name columns. Every episode of a series and every resolution of the
 * same title therefore shared one row, and the file name could not tell them
 * apart either.
 *
 * Version 2 keys by the full download identity. The primary key changed, and
 * SQLite cannot change a primary key in place, so the table is rebuilt: the
 * new table is created, every legacy row is copied into it with its values
 * transformed, the old table is dropped and the new one is renamed into place.
 *
 * What the migration guarantees:
 *  - every legacy row is preserved — nothing is deleted or skipped;
 *  - no file on disk is read, renamed or deleted — the migration touches the
 *    database only;
 *  - legacy rows keep their historical file name, so the files that already
 *    exist stay reachable;
 *  - legacy rows are attributed to season 0 / episode 0, because the old
 *    schema recorded no episode and the old file name carried none either.
 */
object DownloadMigration {

    /**
     * The version 2 table definition.
     *
     * Kept as a named constant so the schema test can assert it against the
     * entity's declared columns.
     */
    const val CREATE_DOWNLOADS_V2 = """
        CREATE TABLE IF NOT EXISTS `downloads_new` (
            `downloadId` TEXT NOT NULL,
            `subjectId` TEXT NOT NULL,
            `season` INTEGER NOT NULL,
            `episode` INTEGER NOT NULL,
            `resolution` TEXT NOT NULL,
            `title` TEXT,
            `url` TEXT NOT NULL,
            `fileName` TEXT NOT NULL,
            `partFileName` TEXT NOT NULL,
            `legacyPartFileName` TEXT,
            `userAgent` TEXT,
            `referer` TEXT,
            `cookie` TEXT,
            `etag` TEXT,
            `lastModified` TEXT,
            `totalBytes` INTEGER NOT NULL,
            `downloadedBytes` INTEGER NOT NULL,
            `status` TEXT NOT NULL,
            `errorMessage` TEXT,
            `updatedAt` INTEGER NOT NULL,
            `jobToken` TEXT,
            PRIMARY KEY(`downloadId`)
        )
    """

    /**
     * The copy statement.
     *
     * Not private: the schema test reads it to check that the number of
     * placeholders matches the number of columns, which is the kind of
     * mistake that only shows up as a runtime bind-count error.
     */
    internal const val INSERT_DOWNLOADS_V2 = """
        INSERT INTO `downloads_new` (
            `downloadId`, `subjectId`, `season`, `episode`, `resolution`, `title`,
            `url`, `fileName`, `partFileName`, `legacyPartFileName`, `userAgent`,
            `referer`, `cookie`, `etag`, `lastModified`, `totalBytes`,
            `downloadedBytes`, `status`, `errorMessage`, `updatedAt`, `jobToken`
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
    """

    /** The reason recorded on a migrated, incomplete download. */
    const val MIGRATED_INCOMPLETE_REASON =
        "interrupted (migrated); needs a fresh source"

    /**
     * The migration itself.
     *
     * Room runs this inside a transaction, so a failure leaves the old table
     * untouched.
     */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(CREATE_DOWNLOADS_V2)

            db.query(
                "SELECT `subjectId`, `title`, `url`, `resolution`, `totalBytes`, " +
                    "`downloadedBytes`, `status`, `updatedAt` FROM `downloads`"
            ).use { cursor ->
                val subjectIdIndex = cursor.getColumnIndexOrThrow("subjectId")
                val titleIndex = cursor.getColumnIndexOrThrow("title")
                val urlIndex = cursor.getColumnIndexOrThrow("url")
                val resolutionIndex = cursor.getColumnIndexOrThrow("resolution")
                val totalBytesIndex = cursor.getColumnIndexOrThrow("totalBytes")
                val downloadedBytesIndex = cursor.getColumnIndexOrThrow("downloadedBytes")
                val statusIndex = cursor.getColumnIndexOrThrow("status")
                val updatedAtIndex = cursor.getColumnIndexOrThrow("updatedAt")

                while (cursor.moveToNext()) {
                    val legacy = LegacyDownloadRow(
                        subjectId = cursor.getString(subjectIdIndex),
                        title = if (cursor.isNull(titleIndex)) null else cursor.getString(titleIndex),
                        url = cursor.getString(urlIndex),
                        resolution = if (cursor.isNull(resolutionIndex)) {
                            null
                        } else {
                            cursor.getString(resolutionIndex)
                        },
                        totalBytes = cursor.getLong(totalBytesIndex),
                        downloadedBytes = cursor.getLong(downloadedBytesIndex),
                        status = cursor.getString(statusIndex),
                        updatedAt = cursor.getLong(updatedAtIndex)
                    )
                    val migrated = mapLegacyRow(legacy)
                    db.execSQL(
                        INSERT_DOWNLOADS_V2,
                        arrayOf<Any?>(
                            migrated.downloadId,
                            migrated.subjectId,
                            migrated.season,
                            migrated.episode,
                            migrated.resolution,
                            migrated.title,
                            migrated.url,
                            migrated.fileName,
                            migrated.partFileName,
                            migrated.legacyPartFileName,
                            migrated.userAgent,
                            migrated.referer,
                            migrated.cookie,
                            migrated.etag,
                            migrated.lastModified,
                            migrated.totalBytes,
                            migrated.downloadedBytes,
                            migrated.status,
                            migrated.errorMessage,
                            migrated.updatedAt,
                            migrated.jobToken
                        )
                    )
                }
            }

            db.execSQL("DROP TABLE `downloads`")
            db.execSQL("ALTER TABLE `downloads_new` RENAME TO `downloads`")
        }
    }

    /** A row of the version 1 table. */
    data class LegacyDownloadRow(
        val subjectId: String,
        val title: String?,
        val url: String,
        val resolution: String?,
        val totalBytes: Long,
        val downloadedBytes: Long,
        val status: String,
        val updatedAt: Long
    )

    /**
     * Maps one version 1 row onto its version 2 equivalent.
     *
     * Pure, so it can be unit-tested without a database.
     */
    fun mapLegacyRow(legacy: LegacyDownloadRow): DownloadEntity {
        val resolution = normalizeResolution(legacy.resolution)
        val identity = DownloadIdentity.of(
            subjectId = legacy.subjectId,
            season = 0,
            episode = 0,
            resolution = resolution
        )

        // The historical file name, byte-for-byte. The file on disk is not
        // renamed, so this must keep pointing at it.
        val fileName = DownloadFileNaming.legacyFileNameFor(legacy.title, legacy.resolution)

        val completed = legacy.status == DownloadStatus.COMPLETED

        return DownloadEntity(
            downloadId = identity.key,
            subjectId = identity.subjectId,
            season = 0,
            episode = 0,
            resolution = resolution,
            title = legacy.title,
            url = legacy.url,
            fileName = fileName,
            // An incomplete legacy download gets a replacement part path that
            // does not exist yet, so the new transfer starts from zero. The
            // historical partial keeps its own path and is preserved until
            // the replacement is verified.
            partFileName = if (completed) {
                DownloadFileNaming.partFileNameFor(fileName)
            } else {
                DownloadFileNaming.replacementPartFileNameFor(fileName)
            },
            legacyPartFileName = if (completed) {
                null
            } else {
                DownloadFileNaming.partFileNameFor(fileName)
            },
            // The original User-Agent was never stored and the MovieBox
            // device profile is randomly generated per client instance, so it
            // cannot be reconstructed. It stays unknown, which is what makes
            // an incomplete legacy row require a freshly resolved source.
            userAgent = null,
            referer = null,
            cookie = null,
            // The version 1 schema stored no validator, so none is known.
            etag = null,
            lastModified = null,
            totalBytes = legacy.totalBytes,
            downloadedBytes = legacy.downloadedBytes,
            status = mapLegacyStatus(legacy.status),
            errorMessage = if (completed) null else MIGRATED_INCOMPLETE_REASON,
            updatedAt = legacy.updatedAt,
            jobToken = null
        )
    }

    /**
     * The version 1 status vocabulary mapped onto the version 2 one.
     *
     * "in_progress" meant "a transfer was running when the app was killed",
     * which is exactly the state a migrated row is in: interrupted. It becomes
     * "paused" so it is resumable rather than looking active.
     */
    fun mapLegacyStatus(status: String): String = when (status) {
        DownloadStatus.COMPLETED -> DownloadStatus.COMPLETED
        DownloadStatus.FAILED -> DownloadStatus.FAILED
        else -> DownloadStatus.PAUSED
    }

    /**
     * The legacy resolution column was nullable. A missing resolution becomes
     * "unknown", which is the same fallback the old file naming used.
     */
    private fun normalizeResolution(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return "unknown"
        // A legacy value that does not match the accepted shape must not
        // throw and abort the whole migration. The old primary key was the
        // subject id, so at most one row exists per subject and the
        // substituted value cannot collide with another row.
        return if (Regex("^[A-Za-z0-9]{1,8}p?$").matches(trimmed)) trimmed else "unknown"
    }
}
