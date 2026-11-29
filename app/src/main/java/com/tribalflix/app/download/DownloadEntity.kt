package com.tribalflix.app.download

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One row per download.
 *
 * The primary key is [downloadId], the collision-safe encoding of the four
 * identity components (see [DownloadIdentity]). The components themselves are
 * stored as separate columns so the row stays queryable and the title is
 * never load-bearing for identity.
 *
 * `subjectId` alone is NOT a valid key: every episode of a series shares it,
 * and so does every resolution of the same title.
 */
@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey
    @ColumnInfo(name = "downloadId")
    val downloadId: String,

    /** The MovieBox subject id — the title this download belongs to. */
    @ColumnInfo(name = "subjectId")
    val subjectId: String,

    /** Season number, 0 for a movie. */
    @ColumnInfo(name = "season")
    val season: Int,

    /** Episode number, 0 for a movie. */
    @ColumnInfo(name = "episode")
    val episode: Int,

    /** Resolution label, e.g. "1080p". */
    @ColumnInfo(name = "resolution")
    val resolution: String,

    /** Display title. Never used to identify the download. */
    @ColumnInfo(name = "title")
    val title: String?,

    /** The CDN URL the bytes come from. Signed and expiring. */
    @ColumnInfo(name = "url")
    val url: String,

    /** Final file name, relative to the download directory. */
    @ColumnInfo(name = "fileName")
    val fileName: String,

    /**
     * The partial file this download writes into, relative to the download
     * directory.
     */
    @ColumnInfo(name = "partFileName")
    val partFileName: String,

    /**
     * A legacy partial file that is being preserved.
     *
     * Set only when a legacy download is being replaced: the old partial must
     * survive until the replacement is verified and committed, so it is kept
     * at its own path and deleted only once the new transfer has succeeded.
     */
    @ColumnInfo(name = "legacyPartFileName")
    val legacyPartFileName: String?,

    /**
     * The `User-Agent` used for the download, restored verbatim on resume.
     *
     * Null means "not captured". For rows migrated from the old schema that
     * is permanent — the original device profile was never stored and the
     * MovieBox device profile is randomly generated per client instance, so
     * it cannot be reconstructed. Such a row needs a freshly resolved source
     * before it can transfer.
     */
    @ColumnInfo(name = "userAgent")
    val userAgent: String?,

    /** The `Referer` header, restored verbatim on resume. Null when unused. */
    @ColumnInfo(name = "referer")
    val referer: String?,

    /** The `Cookie` header, restored verbatim on resume. Null when unused. */
    @ColumnInfo(name = "cookie")
    val cookie: String?,

    /**
     * The `ETag` of the resource, as returned by the server.
     *
     * Null when the server did not send one, or sent a weak one (a value
     * beginning with `W/`), which cannot be used as a validator.
     */
    @ColumnInfo(name = "etag")
    val etag: String?,

    /**
     * The `Last-Modified` value of the resource.
     *
     * Used as the validator when there is no strong ETag.
     */
    @ColumnInfo(name = "lastModified")
    val lastModified: String?,

    /** Total size of the resource in bytes, 0 when unknown. */
    @ColumnInfo(name = "totalBytes")
    val totalBytes: Long,

    /** Bytes downloaded so far. Always reconciled against the file's length. */
    @ColumnInfo(name = "downloadedBytes")
    val downloadedBytes: Long,

    /** One of the DownloadStatus constants. */
    @ColumnInfo(name = "status")
    val status: String,

    /** Human-readable explanation of the current state or the last failure. */
    @ColumnInfo(name = "errorMessage")
    val errorMessage: String?,

    /** Epoch millis of the last update. */
    @ColumnInfo(name = "updatedAt")
    val updatedAt: Long,

    /**
     * Token identifying the job that currently owns this row.
     *
     * A terminal status write is conditional on this token still matching, so
     * a job that finishes late cannot overwrite the state of a newer job that
     * has already taken over the same download.
     */
    @ColumnInfo(name = "jobToken")
    val jobToken: String?
) {
    /** True when this download cannot transfer until it is re-resolved. */
    val needsFreshSource: Boolean
        get() = userAgent == null && status != DownloadStatus.COMPLETED
}

/** The states a download can be in. */
object DownloadStatus {
    const val PENDING = "pending"
    const val DOWNLOADING = "downloading"
    const val PAUSED = "paused"
    const val COMPLETED = "completed"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
}
