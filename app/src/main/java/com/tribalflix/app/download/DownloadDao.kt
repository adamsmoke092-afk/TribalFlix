package com.tribalflix.app.download

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Every lookup is scoped by the download identity.
 *
 * There is no query that can reach another download's row: `subjectId` alone
 * is not a key, because every episode of a series and every resolution of the
 * same title share it.
 */
@Dao
interface DownloadDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(download: DownloadEntity)

    @Query("SELECT * FROM downloads WHERE downloadId = :downloadId")
    suspend fun getById(downloadId: String): DownloadEntity?

    /** Every download of one subject, whatever its season, episode or quality. */
    @Query("SELECT * FROM downloads WHERE subjectId = :subjectId ORDER BY season, episode, resolution")
    suspend fun getBySubjectId(subjectId: String): List<DownloadEntity>

    /**
     * The rows that claim [fileName], excluding [exceptDownloadId].
     *
     * Used to refuse a file name that another download already owns. The
     * exclusion is by identity, so a download re-using its OWN name is not
     * a conflict.
     */
    @Query(
        "SELECT * FROM downloads WHERE fileName = :fileName " +
            "AND downloadId != :exceptDownloadId"
    )
    suspend fun getByFileName(
        fileName: String,
        exceptDownloadId: String
    ): List<DownloadEntity>

    /**
     * The rows OTHER than [exceptDownloadId] that reference [fileName] in
     * ANY of their three file columns.
     *
     * Two different downloads can point at the same physical file: a legacy
     * row keeps its historical name (which carries no identity hash), and
     * two subjects can share a title. Deleting one of those rows must not
     * remove the file the other row still references.
     *
     * The three columns are checked because the same collision can happen on
     * the final file, on an active partial, or on a preserved legacy partial.
     */
    @Query(
        "SELECT * FROM downloads WHERE downloadId != :exceptDownloadId AND (" +
            "fileName = :fileName OR " +
            "partFileName = :fileName OR " +
            "legacyPartFileName = :fileName)"
    )
    suspend fun getRowsReferencing(
        fileName: String,
        exceptDownloadId: String
    ): List<DownloadEntity>

    @Query("SELECT * FROM downloads ORDER BY updatedAt DESC")
    fun getAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE status = :status")
    suspend fun getByStatus(status: String): List<DownloadEntity>

    /**
     * Writes progress for one download.
     *
     * The identity is part of the WHERE clause, so an update can never land
     * on a different download's row.
     */
    @Query(
        "UPDATE downloads SET downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, " +
            "status = :status, errorMessage = :errorMessage, updatedAt = :updatedAt " +
            "WHERE downloadId = :downloadId"
    )
    suspend fun updateProgress(
        downloadId: String,
        downloadedBytes: Long,
        totalBytes: Long,
        status: String,
        errorMessage: String?,
        updatedAt: Long
    ): Int

    /**
     * Writes the outcome of a transfer, but only while [jobToken] still owns
     * the row.
     *
     * The conditional update is what stops a job that finishes late from
     * overwriting the state of a newer job that has already taken over the
     * same download: by then the token no longer matches and zero rows are
     * affected.
     */
    @Query(
        "UPDATE downloads SET downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, " +
            "status = :status, errorMessage = :errorMessage, updatedAt = :updatedAt " +
            "WHERE downloadId = :downloadId AND jobToken = :jobToken"
    )
    suspend fun updateProgressIfOwner(
        downloadId: String,
        jobToken: String,
        downloadedBytes: Long,
        totalBytes: Long,
        status: String,
        errorMessage: String?,
        updatedAt: Long
    ): Int

    /** Stores the token of the job that has taken over this download. */
    @Query(
        "UPDATE downloads SET jobToken = :jobToken, updatedAt = :updatedAt " +
            "WHERE downloadId = :downloadId"
    )
    suspend fun claim(downloadId: String, jobToken: String, updatedAt: Long): Int

    /**
     * Re-points a download at a freshly resolved source and resets every
     * piece of state that belonged to the PREVIOUS transfer.
     *
     * The resets are explicit and happen here, in the same statement, so a
     * stale value can never be read afterwards:
     *  - `totalBytes` and `downloadedBytes` go to zero — the new transfer
     *    starts from byte zero and the old size belongs to a different
     *    resource;
     *  - the validators go to null — they described the old resource;
     *  - `status` and `errorMessage` describe the new attempt, not the old
     *    failure.
     *
     * Leaving `totalBytes` populated was a real defect: the stale size was
     * compared against the new response and could reject a perfectly good
     * download with "resource size changed during download".
     *
     * @param legacyPartFileName the preserved legacy partial, or null when
     *   it has really been deleted. It is only cleared when the file is
     *   gone, so a file that could not be deleted is never orphaned.
     */
    @Query(
        "UPDATE downloads SET url = :url, userAgent = :userAgent, referer = :referer, " +
            "cookie = :cookie, title = :title, fileName = :fileName, " +
            "partFileName = :partFileName, legacyPartFileName = :legacyPartFileName, " +
            "totalBytes = 0, downloadedBytes = 0, etag = NULL, lastModified = NULL, " +
            "status = :status, errorMessage = NULL, updatedAt = :updatedAt " +
            "WHERE downloadId = :downloadId"
    )
    suspend fun updateSource(
        downloadId: String,
        url: String,
        userAgent: String?,
        referer: String?,
        cookie: String?,
        title: String?,
        fileName: String,
        partFileName: String,
        legacyPartFileName: String?,
        status: String,
        updatedAt: Long
    ): Int

    /**
     * Clears the pointer to a preserved legacy partial.
     *
     * Called only once the file has really been deleted, so the row never
     * points at a file that is gone, and never stops pointing at a file
     * that is still there.
     */
    @Query(
        "UPDATE downloads SET legacyPartFileName = NULL, updatedAt = :updatedAt " +
            "WHERE downloadId = :downloadId AND legacyPartFileName = :legacyPartFileName"
    )
    suspend fun clearLegacyPartFileName(
        downloadId: String,
        legacyPartFileName: String,
        updatedAt: Long
    ): Int

    /**
     * Stores the validator observed on the initial response.
     *
     * Only the strong ETag is kept: a weak one (beginning with `W/`) cannot
     * be used as an `If-Range` validator and would be worse than useless.
     */
    @Query(
        "UPDATE downloads SET etag = :etag, lastModified = :lastModified, " +
            "updatedAt = :updatedAt WHERE downloadId = :downloadId"
    )
    suspend fun updateValidator(
        downloadId: String,
        etag: String?,
        lastModified: String?,
        updatedAt: Long
    ): Int

    @Query("DELETE FROM downloads WHERE downloadId = :downloadId")
    suspend fun deleteById(downloadId: String): Int
}
