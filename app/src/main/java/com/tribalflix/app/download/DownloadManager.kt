package com.tribalflix.app.download

import android.content.Context
import android.os.Environment
import com.tribalflix.app.api.model.PlayableSource
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Runs and tracks downloads.
 *
 * The manager owns the download lifecycle. A download is submitted to the
 * manager's own scope — never to the scope of the screen that started it —
 * so leaving the screen cannot cancel a transfer that is in progress. The UI
 * observes the database instead, which means the state survives both the
 * screen and the process.
 *
 * Every transfer is identified by its full download identity (subject, season,
 * episode, resolution). Two episodes of the same series, or two resolutions
 * of the same title, are separate downloads with separate rows, separate
 * partial files and separate jobs.
 */
class DownloadManager private constructor(
    private val appContext: Context,
    private val httpClient: OkHttpClient,
    private val db: AppDatabase,
    private val scope: CoroutineScope
) {

    private val dao = db.downloadDao()
    private val registry = DownloadJobRegistry()

    /**
     * Which download owns which file path.
     *
     * The database and filesystem checks are read-then-act, so on their own
     * two transfers could both decide they own the same path. This registry
     * makes the claim atomic.
     */
    private val paths = DownloadPathRegistry()

    /**
     * The in-flight OkHttp call per download, so a pause or a cancel can
     * abort the socket read immediately instead of waiting for the response
     * to end on its own.
     */
    private val activeCalls = java.util.concurrent.ConcurrentHashMap<String, okhttp3.Call>()

    /** The user intent per download, consulted before a terminal status is written. */
    private val stopReasons = java.util.concurrent.ConcurrentHashMap<String, StopReason>()

    private enum class StopReason { PAUSE, CANCEL }

    /** The download directory: `<external files>/Download/TribalFlix`. */
    val downloadDir: File = File(
        appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir,
        "TribalFlix"
    )

    init {
        downloadDir.mkdirs()
    }

    /** Every download, newest first. */
    val downloads: Flow<List<DownloadEntity>> = dao.getAll()

    /**
     * Starts a download and returns immediately.
     *
     * The returned [Job] completes when the transfer finishes. It is NOT a
     * child of the caller's scope, so cancelling the caller's scope leaves
     * the transfer running.
     *
     * A second call for an identity that is already downloading returns the
     * existing job instead of starting a second one — two writers for one
     * partial file would corrupt it.
     */
    fun startDownload(
        source: PlayableSource,
        subjectId: String,
        title: String?,
        headers: Map<String, String>
    ): Job {
        val identity = identityFor(source, subjectId)
        // The job is created LAZY and started after it has been registered.
        // A job that started eagerly could run its teardown — which removes
        // it from the registry — before the registry had recorded it, and the
        // entry would then be left behind and block future restarts.
        val job = registry.acquire(identity.key) {
            scope.launch(start = CoroutineStart.LAZY) {
                runDownload(identity, source, title, headers)
            }
        }
        // Starting an already-running job is a no-op, so this is safe for
        // the duplicate case too.
        job.start()
        return job
    }

    /**
     * Pauses a download.
     *
     * The in-flight request is cancelled and the partial file is preserved,
     * so the download can be resumed later. The status write happens inside
     * the job that owns the transfer, after its write loop has stopped — the
     * UI never touches the file.
     */
    fun pause(downloadId: String) {
        // The reason is only recorded when there is a job to act on it. A
        // pause that arrives after the transfer has already finished would
        // otherwise leave a stale reason on the map, and a later job would
        // read it and be recorded as paused instead of failed.
        val job = registry.peek(downloadId) ?: return
        stopReasons[downloadId] = StopReason.PAUSE
        activeCalls[downloadId]?.cancel()
        job.cancel()
    }

    /**
     * Cancels a download.
     *
     * The in-flight request is cancelled and the partial file is deleted. The
     * deletion happens inside the job that owned the transfer, after its write
     * loop has stopped, so it cannot race a write.
     */
    fun cancel(downloadId: String) {
        val job = registry.peek(downloadId) ?: return
        stopReasons[downloadId] = StopReason.CANCEL
        activeCalls[downloadId]?.cancel()
        job.cancel()
    }

    /**
     * Discards the partial file of a download and starts it again from zero.
     *
     * This is the only path that removes a preserved legacy partial before
     * the replacement has been verified, and it happens because the user
     * asked for it.
     */
    suspend fun restart(
        source: PlayableSource,
        subjectId: String,
        title: String?,
        headers: Map<String, String>
    ): Job {
        val identity = identityFor(source, subjectId)
        withContext(NonCancellable) {
            // Any running transfer is stopped and WAITED FOR before the
            // partial file is touched. The job's own teardown does the file
            // work, so joining it guarantees nothing is writing to the file
            // when it is deleted.
            stopAndAwait(identity.key)

            val existing = dao.getById(identity.key)

            // The active partial is discarded — the restart starts from
            // zero. If the delete fails the file is still on disk, so the
            // transfer is refused rather than allowed to append to stale
            // bytes: the row would then point at a file whose contents do
            // not match its progress.
            //
            // The delete is also refused when ANOTHER transfer owns the
            // path, or when another row references it: two different
            // downloads can point at the same file, and removing it would
            // break the one that is running or the row that still names it.
            val activeDeleted = existing?.let { row ->
                deleteFileSafely(row.partFileName, identity.key)
            } ?: true
            if (!activeDeleted) {
                val ownedElsewhere = existing?.partFileName?.let { name ->
                    paths.heldByOthers(listOf(name), owner = null).isNotEmpty()
                } == true
                val sharedWithAnotherRow = existing?.partFileName?.let { name ->
                    DownloadFileGuard.referencingRows(
                        fileName = name,
                        rows = dao.getRowsReferencing(name, identity.key),
                        exceptDownloadId = identity.key
                    ).isNotEmpty()
                } == true
                dao.updateProgress(
                    downloadId = identity.key,
                    downloadedBytes = existing?.downloadedBytes ?: 0L,
                    totalBytes = existing?.totalBytes ?: 0L,
                    status = DownloadStatus.FAILED,
                    errorMessage = when {
                        ownedElsewhere ->
                            "another download is writing to the partial file, so " +
                                "the restart was refused"
                        sharedWithAnotherRow ->
                            "another download still refers to the partial file, so " +
                                "the restart was refused"
                        else ->
                            "could not remove the partial file, so the restart was refused"
                    },
                    updatedAt = System.currentTimeMillis()
                )
                return@withContext
            }

            // The preserved legacy partial is discarded only because the user
            // explicitly asked to restart. If the delete FAILS the file is
            // still on disk, so the pointer to it is KEPT: clearing it would
            // orphan the file with nothing left to delete it later.
            val legacyDeleted = existing?.legacyPartFileName?.let {
                deleteFileSafely(it, identity.key)
            } ?: true

            // The file name the restart writes to. A row that already exists
            // keeps the name it was created with, so a migrated row stays
            // pointed at the file that is already on disk.
            val fileName = existing?.fileName
                ?: DownloadFileNaming.fileNameFor(identity, title)

            // The active partial must not be the preserved legacy file. When
            // the legacy delete failed the legacy file is still there, so
            // the replacement keeps writing to the separate replacement
            // path; otherwise the standard path is free and is used.
            val activePartFileName = if (legacyDeleted) {
                DownloadFileNaming.partFileNameFor(fileName)
            } else {
                DownloadFileNaming.replacementPartFileNameFor(fileName)
            }

            // The row is re-pointed at the freshly resolved source. This is
            // what lifts the "needs a fresh source" state of a migrated row:
            // the original User-Agent was never stored, and the new one
            // belongs to the new URL.
            //
            // The update also resets every value that belonged to the
            // PREVIOUS transfer — the size, the progress, the validators
            // and the status — in one statement, so the new transfer cannot
            // read a stale value back. A stale total in particular could
            // reject a perfectly good download with "resource size changed".
            dao.updateSource(
                downloadId = identity.key,
                url = source.url,
                userAgent = headers["User-Agent"],
                referer = headers["Referer"],
                cookie = headers["Cookie"],
                title = title ?: existing?.title,
                fileName = fileName,
                partFileName = activePartFileName,
                // The legacy partial is only forgotten when it is really
                // gone. If the delete failed the pointer stays, so the file
                // remains tracked and is deleted with the download.
                legacyPartFileName = if (legacyDeleted) {
                    null
                } else {
                    existing?.legacyPartFileName
                },
                status = DownloadStatus.PENDING,
                updatedAt = System.currentTimeMillis()
            )
        }
        return startDownload(source, subjectId, title, headers)
    }

    /**
     * Cancels the job for [downloadId] and waits for it to finish.
     *
     * The wait is what makes a file operation safe: the job's teardown does
     * the file work, so the file is only touched by its owner, and the owner
     * is gone once the job has completed.
     */
    private suspend fun stopAndAwait(downloadId: String) {
        val job = registry.peek(downloadId) ?: return
        job.cancel()
        // The job completes after its teardown has finished.
        job.join()
    }

    /**
     * Moves downloads that were running when the process died into the
     * paused state.
     *
     * Idempotent: the second run finds no `downloading` rows left to move, so
     * it does nothing. Safe to call from anywhere.
     */
    suspend fun reconcileInterrupted() {
        val stale = dao.getByStatus(DownloadStatus.DOWNLOADING)
        if (stale.isEmpty()) return
        withContext(NonCancellable) {
            for (row in stale) {
                dao.updateProgress(
                    downloadId = row.downloadId,
                    downloadedBytes = row.downloadedBytes,
                    totalBytes = row.totalBytes,
                    status = DownloadStatus.PAUSED,
                    errorMessage = "interrupted: the app stopped while this was downloading",
                    updatedAt = System.currentTimeMillis()
                )
            }
        }
    }

    /** The row for a download, if it exists. */
    suspend fun getById(downloadId: String): DownloadEntity? = dao.getById(downloadId)

    /**
     * The files that [delete] would remove for [row].
     *
     * The list is derived from the FILESYSTEM, not from the status, because
     * the two can disagree:
     *  - a download that completed and was then restarted leaves the finished
     *    MP4 on disk while the row goes back to "downloading";
     *  - a transfer that failed after the rename left a complete file
     *    behind a failed row;
     *  - a cancelled download has no partial, because the teardown removed
     *    it.
     *
     * The confirmation dialog is built from this list, so it always names
     * exactly the files that will go.
     */
    fun filesToDelete(row: DownloadEntity): List<File> {
        val candidates = mutableListOf<File>()
        row.partFileName.takeIf { it.isNotBlank() }?.let {
            candidates += File(downloadDir, it)
        }
        row.legacyPartFileName?.takeIf { it.isNotBlank() }?.let {
            candidates += File(downloadDir, it)
        }
        candidates += File(downloadDir, row.fileName)
        return candidates.filter { it.exists() }
    }

    /**
     * Removes a download row and its files.
     *
     * The finished file is deleted too — the user asked for the download to
     * be removed. A running download is cancelled first so its job cannot
     * write the file back afterwards.
     */
    suspend fun delete(downloadId: String) {
        withContext(NonCancellable) {
            // The running transfer is stopped and waited for first, so it
            // cannot write the file back after it has been deleted. The stop
            // reason is CANCEL, so the job's teardown removes the partial
            // itself rather than preserving it for a resume that is no
            // longer wanted.
            //
            // Joining also releases this row's own path claim, so the
            // ownership check below sees only OTHER transfers' claims.
            val job = registry.peek(downloadId)
            if (job != null) {
                stopReasons[downloadId] = StopReason.CANCEL
                activeCalls[downloadId]?.cancel()
                job.cancel()
                job.join()
            }

            val row = dao.getById(downloadId)
            if (row != null) {
                // The same set the confirmation dialog named: the active
                // partial, the preserved legacy partial, and the finished
                // file if it is there.
                for (file in filesToDelete(row)) {
                    // The guarded removal: a file that another transfer is
                    // writing to, or that another row still references, is
                    // preserved. Only this row is deleted.
                    deleteFileSafely(file.name, downloadId)
                }
            }
            dao.deleteById(downloadId)
        }
    }

    /** Stops every running download. */
    fun shutdown() {
        registry.cancelAll()
    }

    // ---------------------------------------------------------------------
    // The transfer
    // ---------------------------------------------------------------------

    private suspend fun runDownload(
        identity: DownloadIdentity,
        source: PlayableSource,
        title: String?,
        headers: Map<String, String>
    ) {
        val jobToken = UUID.randomUUID().toString()
        val fileName = DownloadFileNaming.fileNameFor(identity, title)
        val partFileName = DownloadFileNaming.partFileNameFor(fileName)

        // The call this job owns, and the reason it was stopped, both
        // captured locally so the teardown removes exactly its own entries.
        var activeCall: okhttp3.Call? = null
        var stopReason: StopReason? = null

        // The file paths this job claims, released in the teardown.
        var claimedPaths: List<String> = emptyList()

        try {
            val existing = dao.getById(identity.key)

            // The job claims the row before anything else happens. Every
            // later write is conditional on this token still matching, so a
            // job that finishes late cannot overwrite a newer job's state —
            // and an early return below still records its outcome.
            dao.claim(identity.key, jobToken, System.currentTimeMillis())

            // A row migrated from the old schema has no User-Agent, and the
            // original one cannot be reconstructed. Continuing that transfer
            // with a different device identity would be exactly the silent
            // corruption this phase exists to prevent, so it is refused until
            // the title is resolved again.
            if (existing != null && existing.needsFreshSource) {
                writeStatus(
                    identity.key,
                    jobToken,
                    DownloadStatus.PAUSED,
                    "needs a fresh source: re-resolve the title, then restart",
                    existing.downloadedBytes,
                    existing.totalBytes
                )
                return
            }

            // A completed download is not transferred again.
            if (existing != null && existing.status == DownloadStatus.COMPLETED) {
                val finalFile = File(downloadDir, existing.fileName)
                if (finalFile.exists()) return
            }

            // The headers stored on the row are restored verbatim, so a
            // resumed download presents the same identity that fetched the
            // URL. The device profile is randomly generated per client
            // instance, so re-deriving them would change the User-Agent.
            //
            // A stored header wins; a header the row does not have falls
            // back to the one supplied by the caller. The fallback matters
            // for a row whose stored headers are incomplete — sending a
            // request with no User-Agent at all would be rejected by the
            // CDN.
            val storedHeaders = mergeHeaders(existing, headers)

            // The file name is stored on the row so it never drifts from what
            // is on disk, and a migrated row keeps its historical name.
            val effectiveFileName = existing?.fileName ?: fileName
            val effectivePartFileName = existing?.partFileName ?: partFileName

            // The file name must not already belong to a DIFFERENT download.
            // The database says what is claimed; the filesystem says what
            // exists. A name held by another row is refused outright.
            val conflicting = dao.getByFileName(effectiveFileName, identity.key)
            if (!DownloadFileNaming.isAvailableTo(
                    claimedFileNames = conflicting.map { it.fileName },
                    candidate = effectiveFileName,
                    targetExists = File(downloadDir, effectiveFileName).exists(),
                    targetOwnedByOwner = false
                )
            ) {
                writeStatus(
                    identity.key,
                    jobToken,
                    DownloadStatus.FAILED,
                    "the file name ${effectiveFileName} is already used by " +
                        "another download",
                    existing?.downloadedBytes ?: 0L,
                    existing?.totalBytes ?: 0L
                )
                return
            }

            // The path claim is atomic, so two transfers cannot both decide
            // they own these paths. The claim covers the PARTIAL file and
            // the FINAL file: the partial is what the transfer writes into,
            // and the final is what it renames the partial onto. A transfer
            // that cannot claim both does not write at all.
            val claimed = listOf(effectivePartFileName, effectiveFileName)
            if (!paths.claim(claimed, jobToken)) {
                writeStatus(
                    identity.key,
                    jobToken,
                    DownloadStatus.FAILED,
                    "another download is already writing to " +
                        "${effectiveFileName}",
                    existing?.downloadedBytes ?: 0L,
                    existing?.totalBytes ?: 0L
                )
                return
            }
            claimedPaths = claimed

            dao.insert(
                DownloadEntity(
                    downloadId = identity.key,
                    subjectId = identity.subjectId,
                    season = identity.season,
                    episode = identity.episode,
                    resolution = identity.resolution,
                    title = title ?: existing?.title,
                    url = source.url,
                    fileName = effectiveFileName,
                    partFileName = effectivePartFileName,
                    legacyPartFileName = existing?.legacyPartFileName,
                    userAgent = storedHeaders["User-Agent"],
                    referer = storedHeaders["Referer"],
                    cookie = storedHeaders["Cookie"],
                    etag = existing?.etag,
                    lastModified = existing?.lastModified,
                    totalBytes = existing?.totalBytes ?: 0L,
                    downloadedBytes = existing?.downloadedBytes ?: 0L,
                    status = DownloadStatus.DOWNLOADING,
                    errorMessage = null,
                    updatedAt = System.currentTimeMillis(),
                    jobToken = jobToken
                )
            )

            val partFile = File(downloadDir, effectivePartFileName)
            val partLength = if (partFile.exists()) partFile.length() else 0L
            val knownTotal = existing?.totalBytes?.takeIf { it > 0L }

            val reconciliation = DownloadReconciler.reconcile(
                partLength = partLength,
                recordedBytes = existing?.downloadedBytes ?: 0L,
                knownTotal = knownTotal
            )

            if (reconciliation.discardPartial) {
                // The partial is larger than the whole resource, so it
                // cannot be a prefix of it and must not be continued. If it
                // cannot be deleted, the transfer is refused: appending to it
                // would produce a file that is wrong in an unknown way.
                if (!deleteFileSafely(effectivePartFileName, identity.key, owner = jobToken)) {
                    writeStatus(
                        identity.key,
                        jobToken,
                        DownloadStatus.FAILED,
                        "the partial file could not be removed, so the " +
                            "download was refused",
                        reconciliation.recordedBytes,
                        knownTotal ?: 0L
                    )
                    return
                }
            }

            dao.updateProgress(
                downloadId = identity.key,
                downloadedBytes = reconciliation.recordedBytes,
                totalBytes = knownTotal ?: 0L,
                status = DownloadStatus.DOWNLOADING,
                errorMessage = reconciliation.reason,
                updatedAt = System.currentTimeMillis()
            )

            val offset = reconciliation.offset

            // The validator recorded for this download, from the initial
            // response. It is what lets the server refuse to serve a partial
            // of different bytes.
            val storedValidator = ResourceValidator(
                etag = existing?.etag,
                lastModified = existing?.lastModified
            )

            // A Range request is only SAFE when a validator authorises it.
            // Without one, the bytes on disk cannot be attributed to the
            // resource this URL now serves, so the transfer restarts from
            // byte zero instead of combining two possibly different files.
            //
            // This is the safe fallback, and it does not depend on the CDN
            // supporting ETag, Last-Modified or If-Range — which is not
            // established.
            val canResume = offset > 0L && storedValidator.isUsable
            val requestOffset = if (canResume) offset else 0L
            val noValidatorReason = if (offset > 0L && !canResume) {
                "no resource validator was available; restarted from zero rather " +
                    "than combine bytes from a possibly different resource"
            } else {
                null
            }

            // The request. A Range header is only sent when there are bytes
            // on disk to continue from AND a validator proves the resource is
            // unchanged — so the server, not this client, decides whether the
            // partial still matches.
            val requestBuilder = Request.Builder().url(source.url)
            headersToRequest(storedHeaders).forEach { (name, value) ->
                requestBuilder.header(name, value)
            }
            if (canResume) {
                requestBuilder.header("Range", "bytes=$requestOffset-")
                storedValidator.ifRangeValue?.let { requestBuilder.header("If-Range", it) }
            }
            requestBuilder.header("Accept", "*/*")
            requestBuilder.header("Connection", "keep-alive")

            val call = httpClient.newCall(requestBuilder.build())
            activeCall = call
            activeCalls[identity.key] = call

            val response: Response = call.execute()

            response.use {
                val head = ResponseHead(
                    status = it.code,
                    headers = it.headers.toMultimap()
                        .mapValues { entry -> entry.value.firstOrNull().orEmpty() }
                )

                val decision = ResumePolicy.decide(
                    requestedOffset = requestOffset,
                    head = head,
                    knownTotal = knownTotal,
                    storedValidator = storedValidator
                )

                if (decision is ResumeDecision.Reject) {
                    // Nothing is written. The partial file is untouched and
                    // the row records why. The validator is NOT persisted:
                    // a rejected response describes a resource that does not
                    // match, so storing it would corrupt the next check.
                    writeStatus(
                        identity.key,
                        jobToken,
                        DownloadStatus.FAILED,
                        decision.reason,
                        reconciliation.recordedBytes,
                        knownTotal ?: 0L
                    )
                    return
                }

                // The validator observed on this response. It is persisted so
                // a later resume can be checked against it.
                val responseValidator = ResourceValidator.from(head)
                if (responseValidator.isUsable) {
                    dao.updateValidator(
                        downloadId = identity.key,
                        etag = responseValidator.strongEtag,
                        lastModified = responseValidator.lastModified
                            ?: existing?.lastModified,
                        updatedAt = System.currentTimeMillis()
                    )
                }

                // An unknown total is resolved with a SEPARATE validation
                // request. That probe never touches the partial file — it
                // neither appends to it nor truncates it — so a failed probe
                // leaves the existing bytes exactly as they were.
                var expectedTotal = decision.expectedTotal
                if (expectedTotal == null) {
                    expectedTotal = probeTotal(source.url, storedHeaders)
                }

                val effectiveDecision = if (expectedTotal == null) {
                    decision
                } else {
                    decision.withTotal(expectedTotal)
                }

                val body = it.body
                if (body == null) {
                    writeStatus(
                        identity.key,
                        jobToken,
                        DownloadStatus.FAILED,
                        "the server returned an empty response body",
                        reconciliation.recordedBytes,
                        knownTotal ?: 0L
                    )
                    return
                }

                val preTransferLength = if (partFile.exists()) partFile.length() else 0L

                val result = DownloadTransfer.write(
                    partFile = partFile,
                    decision = effectiveDecision,
                    body = body.byteStream(),
                    preTransferLength = preTransferLength
                )

                // When the transfer restarted from zero because no validator
                // was available, the bytes that were discarded are reported.
                val failureReason = result.reason ?: noValidatorReason

                if (!result.complete) {
                    writeStatus(
                        identity.key,
                        jobToken,
                        DownloadStatus.FAILED,
                        failureReason,
                        result.bytesOnDisk,
                        expectedTotal ?: knownTotal ?: 0L
                    )
                    return
                }

                // The transfer is verified. Only now is the partial committed
                // to its final name.
                val finalFile = File(downloadDir, effectiveFileName)

                // The destination must not belong to a DIFFERENT download.
                // The row check already ran before the transfer; this is the
                // filesystem half of the same guard, and it also catches a
                // file that appeared while the transfer was running.
                val owners = dao.getByFileName(effectiveFileName, identity.key)
                if (!DownloadFileNaming.isAvailableTo(
                        claimedFileNames = owners.map { it.fileName },
                        candidate = effectiveFileName,
                        targetExists = finalFile.exists(),
                        targetOwnedByOwner = false
                    )
                ) {
                    writeStatus(
                        identity.key,
                        jobToken,
                        DownloadStatus.FAILED,
                        "the file name ${effectiveFileName} is already used by " +
                            "another download",
                        result.bytesOnDisk,
                        expectedTotal ?: 0L
                    )
                    return
                }

                if (finalFile.exists() && !finalFile.delete()) {
                    writeStatus(
                        identity.key,
                        jobToken,
                        DownloadStatus.FAILED,
                        "could not replace the existing file ${effectiveFileName}",
                        result.bytesOnDisk,
                        expectedTotal ?: 0L
                    )
                    return
                }
                if (!partFile.renameTo(finalFile)) {
                    // renameTo can fail across filesystems or on some
                    // storage providers. A copy is slower but still correct,
                    // and the partial is only removed once the copy has
                    // succeeded.
                    val copied = try {
                        // copyTo returns the destination file, not a success
                        // flag, so the success is recorded explicitly.
                        partFile.copyTo(finalFile, overwrite = true)
                        true
                    } catch (e: Exception) {
                        false
                    }
                    if (!copied || !finalFile.exists()) {
                        writeStatus(
                            identity.key,
                            jobToken,
                            DownloadStatus.FAILED,
                            "could not finalise ${effectiveFileName}",
                            result.bytesOnDisk,
                            expectedTotal ?: 0L
                        )
                        return
                    }
                    partFile.delete()
                }

                // The replacement is committed. Only now may a preserved
                // legacy partial be removed.
                //
                // The pointer is cleared only when the file is really gone.
                // If the delete failed the file is still on disk, so the
                // row keeps pointing at it and it is deleted with the
                // download rather than being orphaned.
                existing?.legacyPartFileName?.let { legacyPart ->
                    if (deleteFileSafely(legacyPart, identity.key, owner = jobToken)) {
                        dao.clearLegacyPartFileName(
                            downloadId = identity.key,
                            legacyPartFileName = legacyPart,
                            updatedAt = System.currentTimeMillis()
                        )
                    }
                }

                dao.updateProgressIfOwner(
                    downloadId = identity.key,
                    jobToken = jobToken,
                    downloadedBytes = result.bytesOnDisk,
                    totalBytes = expectedTotal ?: result.bytesOnDisk,
                    status = DownloadStatus.COMPLETED,
                    errorMessage = null,
                    updatedAt = System.currentTimeMillis()
                )
            }
        } catch (e: CancellationException) {
            // The user's intent is read here, at the moment the transfer was
            // stopped, so the teardown acts on the reason that applies to
            // THIS job.
            stopReason = stopReasons[identity.key]
            handleCancellation(identity.key, jobToken, stopReason)
            throw e
        } catch (e: Exception) {
            val row = withContext(NonCancellable) { dao.getById(identity.key) }
            writeStatus(
                identity.key,
                jobToken,
                DownloadStatus.FAILED,
                e.message ?: e.javaClass.simpleName,
                row?.downloadedBytes ?: 0L,
                row?.totalBytes ?: 0L
            )
        } finally {
            // The registry entry is released only after the file work and
            // the status write are done, so a submission that arrives while
            // this job is tearing down cannot start a second writer for the
            // same partial file.
            //
            // Only THIS job's entry is removed: a newer job that has already
            // taken over the identity keeps its own entry.
            activeCall?.let { activeCalls.remove(identity.key, it) }
            // Only clear the stop reason this job observed. A newer job for
            // the same identity may have set its own.
            stopReason?.let { stopReasons.remove(identity.key, it) }
            // The path claim is released only after the file work and the
            // status write are done, so a job that starts later cannot
            // begin writing to a path this one is still finalising.
            if (claimedPaths.isNotEmpty()) {
                paths.release(claimedPaths, jobToken)
            }
            coroutineContext[Job]?.let { registry.release(identity.key, it) }
        }
    }

    /**
     * The outcome of a cancelled transfer.
     *
     * The status depends on WHY the transfer was cancelled:
     *  - the user paused it: paused, and the partial is preserved;
     *  - the user cancelled it: cancelled, and the partial is deleted;
     *  - anything else (the process is going away): paused, because that is
     *    the resumable state.
     *
     * A cancellation is never recorded as a failure.
     */
    private suspend fun handleCancellation(
        downloadId: String,
        jobToken: String,
        reason: StopReason?
    ) {
        // The row is read INSIDE the NonCancellable block. A suspending DAO
        // call in a cancelled coroutine throws before it reaches the
        // database, which would leave the row stuck saying "downloading".
        withContext(NonCancellable) {
            val row = dao.getById(downloadId)
            when (reason) {
                StopReason.CANCEL -> {
                    // The partial is deleted here — inside the job that owned
                    // the write — so the deletion cannot race a write. The
                    // job's own token is passed so its own claim does not
                    // block it from cleaning up its own file.
                    row?.let {
                        deleteFileSafely(it.partFileName, downloadId, owner = jobToken)
                    }
                    // A preserved legacy partial is NOT deleted by a cancel:
                    // it is the only copy of the old transfer, and the
                    // cancel says nothing about wanting it gone. It stays
                    // tracked, and is deleted with the download.
                    dao.updateProgressIfOwner(
                        downloadId = downloadId,
                        jobToken = jobToken,
                        downloadedBytes = 0L,
                        totalBytes = row?.totalBytes ?: 0L,
                        status = DownloadStatus.CANCELLED,
                        errorMessage = "cancelled by user",
                        updatedAt = System.currentTimeMillis()
                    )
                }

                StopReason.PAUSE -> {
                    // The partial is preserved so the download can resume.
                    dao.updateProgressIfOwner(
                        downloadId = downloadId,
                        jobToken = jobToken,
                        downloadedBytes = row?.downloadedBytes ?: 0L,
                        totalBytes = row?.totalBytes ?: 0L,
                        status = DownloadStatus.PAUSED,
                        errorMessage = "paused by user",
                        updatedAt = System.currentTimeMillis()
                    )
                }

                null -> {
                    dao.updateProgressIfOwner(
                        downloadId = downloadId,
                        jobToken = jobToken,
                        downloadedBytes = row?.downloadedBytes ?: 0L,
                        totalBytes = row?.totalBytes ?: 0L,
                        status = DownloadStatus.PAUSED,
                        errorMessage = "interrupted",
                        updatedAt = System.currentTimeMillis()
                    )
                }
            }
        }
    }

    /**
     * Writes a terminal status.
     *
     * The write is conditional on the job token, so a job that finishes late
     * cannot overwrite the state of a newer job that has already taken over
     * the same download. It also runs in a NonCancellable context, because a
     * write from inside a cancelled coroutine would otherwise throw before
     * the row was updated.
     */
    private suspend fun writeStatus(
        downloadId: String,
        jobToken: String,
        status: String,
        message: String?,
        downloadedBytes: Long,
        totalBytes: Long
    ) {
        withContext(NonCancellable) {
            dao.updateProgressIfOwner(
                downloadId = downloadId,
                jobToken = jobToken,
                downloadedBytes = downloadedBytes,
                totalBytes = totalBytes,
                status = status,
                errorMessage = message,
                updatedAt = System.currentTimeMillis()
            )
        }
    }

    /**
     * Asks the server for the resource size with a separate request.
     *
     * The probe uses `Range: bytes=0-0` and reads the total out of the
     * Content-Range header. Its body is discarded and the partial file is
     * never opened, so the probe cannot append to it or truncate it.
     *
     * @return the total size, or null when the server did not declare one.
     */
    private suspend fun probeTotal(url: String, headers: Map<String, String>): Long? =
        withContext(Dispatchers.IO) {
            try {
                val builder = Request.Builder().url(url)
                headersToRequest(headers).forEach { (name, value) ->
                    builder.header(name, value)
                }
                builder.header("Range", "bytes=0-0")
                builder.header("Accept", "*/*")

                httpClient.newCall(builder.build()).execute().use { response ->
                    val head = ResponseHead(
                        status = response.code,
                        headers = response.headers.toMultimap()
                            .mapValues { entry -> entry.value.firstOrNull().orEmpty() }
                    )
                    DownloadTransfer.totalFromProbe(head)
                }
            } catch (e: Exception) {
                null
            }
        }

    /** The headers stored on a row, restored verbatim for a resume. */
    private fun headersFromRow(row: DownloadEntity): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        row.userAgent?.takeIf { it.isNotBlank() }?.let { headers["User-Agent"] = it }
        row.referer?.takeIf { it.isNotBlank() }?.let { headers["Referer"] = it }
        row.cookie?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it }
        return headers
    }

    /**
     * The headers to send: the stored ones where they exist, the caller's
     * where they do not.
     */
    private fun mergeHeaders(
        row: DownloadEntity?,
        supplied: Map<String, String>
    ): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        supplied.forEach { (name, value) ->
            if (value.isNotBlank()) merged[name] = value
        }
        row?.let { stored ->
            headersFromRow(stored).forEach { (name, value) -> merged[name] = value }
        }
        return merged
    }

    /** The headers actually sent to the CDN. */
    private fun headersToRequest(headers: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        headers["User-Agent"]?.takeIf { it.isNotBlank() }?.let { out["User-Agent"] = it }
        headers["Referer"]?.takeIf { it.isNotBlank() }?.let { out["Referer"] = it }
        headers["Cookie"]?.takeIf { it.isNotBlank() }?.let { out["Cookie"] = it }
        return out
    }

    /**
     * Deletes a file, unless another transfer is writing to it or another row
     * references it.
     *
     * Two different downloads can point at the same physical file: a legacy
     * row keeps its historical name (which carries no identity hash), and two
     * subjects can share a title. The row naming a file does not by itself
     * prove that it owns it, so both checks are applied.
     *
     * The active-owner check and the removal are made atomic with the path
     * registry: while the registry's lock is held, no transfer can claim the
     * path, so a live transfer cannot have its file removed underneath it.
     *
     * The database check is made BEFORE the lock, because a suspending query
     * must never run inside a monitor — the continuation could resume on
     * another thread, where leaving the monitor is illegal. The window it
     * leaves is closed in practice: a file name is fixed when its row is
     * created and is never changed afterwards, and a newly created name
     * carries the identity hash and so cannot collide.
     *
     * @param exceptDownloadId the row doing the deleting — it does not count
     *   as a reference to its own file.
     * @param owner the token of the transfer that owns the file, when the
     *   caller IS that transfer. Its own claim must not block it from
     *   cleaning up its own files.
     * @return true when the file is gone afterwards.
     */
    private suspend fun deleteFileSafely(
        fileName: String,
        exceptDownloadId: String,
        owner: Any? = null
    ): Boolean {
        val file = File(downloadDir, fileName)
        if (!file.exists()) return true

        // Another row naming the same file keeps it: the physical file
        // belongs to that download too.
        val referencingRows = DownloadFileGuard.referencingRows(
            fileName = fileName,
            rows = dao.getRowsReferencing(fileName, exceptDownloadId),
            exceptDownloadId = exceptDownloadId
        )

        // The active-owner check and the removal are atomic with the path
        // registry, so a transfer cannot begin writing to the file between
        // the check and the removal.
        return paths.withLock {
            val heldByAnotherTransfer = paths.heldByOthers(
                listOf(fileName),
                owner = owner
            ).isNotEmpty()
            val mayDelete = DownloadFileGuard.mayDelete(
                fileName = fileName,
                referencingRows = referencingRows,
                heldByAnotherTransfer = heldByAnotherTransfer
            )
            if (mayDelete) file.delete() else false
        }
    }

    /**
     * The identity of a download.
     *
     * The season and episode come from the SOURCE, not from the screen that
     * happened to be open: the resource list reports the season and episode
     * of every entry, and that per-entry value is what the file is.
     */
    private fun identityFor(source: PlayableSource, subjectId: String): DownloadIdentity {
        val resolution = source.resolutions.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
            ?: "unknown"
        // An invalid component must not throw out of a UI callback. The
        // subject id and resolution come from the API, but a download that
        // cannot be identified must fail loudly in the UI rather than crash
        // the app.
        return try {
            DownloadIdentity.of(
                subjectId = subjectId,
                season = source.season,
                episode = source.episode,
                resolution = resolution
            )
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException(
                "the download cannot be identified: subjectId='$subjectId' " +
                    "season=${source.season} episode=${source.episode} " +
                    "resolution='$resolution'",
                e
            )
        }
    }

    companion object {
        @Volatile
        private var instance: DownloadManager? = null

        /**
         * The process-wide download manager.
         *
         * A single instance owns the scope every download runs in, so a
         * download survives the screen that started it.
         */
        fun getInstance(context: Context): DownloadManager =
            instance ?: synchronized(this) {
                instance ?: DownloadManager(
                    appContext = context.applicationContext,
                    httpClient = OkHttpClient.Builder()
                        .connectTimeout(30, TimeUnit.SECONDS)
                        .readTimeout(60, TimeUnit.SECONDS)
                        .writeTimeout(60, TimeUnit.SECONDS)
                        .retryOnConnectionFailure(true)
                        .build(),
                    db = AppDatabase.getInstance(context.applicationContext),
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                ).also { instance = it }
            }
    }
}
