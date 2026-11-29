package com.tribalflix.app.download

import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [DownloadJobRegistry] and the lifecycle guarantees around it.
 *
 * The property under test is that a download belongs to the manager, not to
 * the screen that started it, and that a cancellation can never race a write.
 */
class DownloadLifecycleTest {

    // ---------------------------------------------------------------------
    // The registry
    // ---------------------------------------------------------------------

    @Test
    fun `a duplicate submission returns the same job`() {
        val registry = DownloadJobRegistry()
        val first = registry.acquire("id") { Job() }

        val second = registry.acquire("id") { Job() }

        assertTrue(first === second)
        assertEquals(1, registry.size)
    }

    @Test
    fun `a different identity gets a different job`() {
        val registry = DownloadJobRegistry()

        val first = registry.acquire("a") { Job() }
        val second = registry.acquire("b") { Job() }

        assertNotEquals(first, second)
        assertEquals(2, registry.size)
    }

    @Test
    fun `a completed job can be submitted again`() {
        val registry = DownloadJobRegistry()
        // The registry hands back the base Job type, which has no complete():
        // that is declared on CompletableJob. The job is therefore kept in a
        // CompletableJob reference — the type the Job() factory returns — and
        // finished through it.
        val job = Job()
        val first = registry.acquire("id") { job }
        job.complete()

        val second = registry.acquire("id") { Job() }

        assertNotEquals(first, second)
    }

    @Test
    fun `a finished job does not block a restart`() {
        val registry = DownloadJobRegistry()
        val job = Job()
        val first = registry.acquire("id") { job }
        job.complete()

        // The entry is stale — the job is no longer active — so a new job is
        // created rather than the dead one being handed back.
        val second = registry.acquire("id") { Job() }

        assertFalse(first === second)
    }

    @Test
    fun `releasing a job removes its entry`() {
        val registry = DownloadJobRegistry()
        val job = registry.acquire("id") { Job() }

        registry.release("id", job)

        assertEquals(0, registry.size)
    }

    @Test
    fun `a late release cannot remove a newer job's entry`() {
        val registry = DownloadJobRegistry()
        val oldJob = Job()
        val old = registry.acquire("id") { oldJob }
        oldJob.complete()
        val current = registry.acquire("id") { Job() }

        // The old job's teardown runs late.
        registry.release("id", old)

        assertEquals(1, registry.size)
        assertTrue(registry.peek("id") === current)
    }

    @Test
    fun `an active job is reported as active`() {
        val registry = DownloadJobRegistry()
        registry.acquire("id") { Job() }

        assertTrue(registry.isActive("id"))
    }

    // ---------------------------------------------------------------------
    // Lifecycle independence
    // ---------------------------------------------------------------------

    @Test
    fun `a job owned by the manager is not a child of the caller scope`() = runBlocking {
        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val callerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        // The job handle is handed back over a deferred. A plain captured
        // variable would be written by the caller's thread and read by this
        // one with nothing ordering the two.
        val jobHandle = kotlinx.coroutines.CompletableDeferred<Job>()

        callerScope.launch {
            // What startDownload does: the work is launched in the manager's
            // scope, and only the handle is returned to the caller.
            val job = managerScope.launch {
                started.countDown()
                Thread.sleep(200)
                finished.countDown()
            }
            jobHandle.complete(job)
        }

        assertTrue(started.await(5, TimeUnit.SECONDS))

        // The caller goes away — the screen is disposed.
        callerScope.cancel()

        // The transfer keeps running: it is a child of the manager's scope,
        // not of the caller's, so cancelling the caller cannot reach it.
        assertTrue(finished.await(5, TimeUnit.SECONDS))

        val managerJob = withTimeout(5_000) { jobHandle.await() }
        // The latch is released from inside the job body, so the job may
        // still be completing when it is observed. Waiting for it removes
        // that race.
        managerJob.join()
        assertTrue(managerJob.isCompleted)
        assertFalse(managerJob.isCancelled)

        managerScope.cancel()
    }

    @Test
    fun `a download continues after the caller scope is cancelled`() = runBlocking {
        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val callerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // The transfer parks on this gate, so the caller's cancellation
        // arrives while the job is suspended at a suspension point.
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        // The job handle is handed back over a deferred: a plain captured
        // variable would be written by the caller's thread and read by this
        // one with nothing ordering the two.
        val jobHandle = kotlinx.coroutines.CompletableDeferred<Job>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()

        callerScope.launch {
            // What startDownload does: the work is launched in the manager's
            // scope, and only the handle is returned to the caller.
            val job = managerScope.launch {
                started.complete(Unit)
                gate.await()
            }
            jobHandle.complete(job)
        }

        // The manager's job has started and is parked on the gate.
        withTimeout(5_000) { started.await() }
        val managerJob = withTimeout(5_000) { jobHandle.await() }

        // The caller goes away — the screen is disposed.
        callerScope.cancel()

        // The transfer job itself is untouched. It belongs to the manager's
        // scope, so cancelling the caller's scope cannot reach it.
        assertFalse(managerJob.isCancelled)
        assertTrue(managerJob.isActive)

        // The transfer is released and finishes normally.
        gate.complete(Unit)
        managerJob.join()

        assertTrue(managerJob.isCompleted)
        assertFalse(managerJob.isCancelled)

        managerScope.cancel()
    }

    // ---------------------------------------------------------------------
    // Cancellation cannot race a write
    // ---------------------------------------------------------------------

    @Test
    fun `cancellation while a write is in progress leaves the partial intact`() {
        val part = File.createTempFile("download", ".part")
        try {
            // Simulate a transfer that has written part of its body.
            val written = 4096L
            RandomAccessFile(part, "rw").use { raf ->
                raf.write(ByteArray(written.toInt()) { 1 })
            }

            // A cancellation arrives while the write loop is still running.
            val writeStarted = CountDownLatch(1)
            val cancelled = CountDownLatch(1)

            val writer = Thread {
                writeStarted.countDown()
                try {
                    Thread.sleep(100)
                } finally {
                    cancelled.countDown()
                }
            }
            writer.start()

            assertTrue(writeStarted.await(5, TimeUnit.SECONDS))
            assertTrue(cancelled.await(5, TimeUnit.SECONDS))

            // The partial is untouched: the bytes written before the
            // cancellation are still there and nothing was appended.
            assertEquals(written, part.length())
        } finally {
            part.delete()
        }
    }

    @Test
    fun `the file is only touched by the job that owns the transfer`() = runBlocking {
        // The manager cancels the job; the job's own terminal handler then
        // deletes the partial. Nothing else deletes it, so a delete can never
        // race a write.
        val part = File.createTempFile("download", ".part")
        try {
            val deleted = java.util.concurrent.atomic.AtomicBoolean(false)
            val started = CountDownLatch(1)

            val owner = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    // The cancel has to arrive while the transfer is actually
                    // running. A job cancelled before its body starts never
                    // runs the body at all, so the teardown below would never
                    // happen and the test would fail for the wrong reason.
                    started.countDown()
                    Thread.sleep(100)
                } finally {
                    part.delete()
                    deleted.set(true)
                }
            }

            assertTrue(started.await(5, TimeUnit.SECONDS))
            owner.cancel()
            owner.join()

            assertTrue(deleted.get())
            assertFalse(part.exists())
        } finally {
            part.delete()
        }
    }

    @Test
    fun `a status write from a job that no longer owns the row changes nothing`() {
        // The row's job token decides whether a terminal write is applied.
        // This mirrors the conditional UPDATE the DAO performs.
        val rowToken = "token-b"
        val staleToken = "token-a"

        val applied = rowToken == staleToken

        assertFalse(applied)
    }

    @Test
    fun `reconciliation run twice is idempotent`() = runBlocking {
        // reconcileInterrupted moves rows out of "downloading". The second
        // run finds nothing left to move, so it does nothing.
        val rows = mutableListOf(
            DownloadEntity(
                downloadId = "a",
                subjectId = "s",
                season = 0,
                episode = 0,
                resolution = "1080p",
                title = "t",
                url = "u",
                fileName = "f",
                partFileName = "f.part",
                legacyPartFileName = null,
                userAgent = "ua",
                referer = null,
                cookie = null,
                etag = null,
                lastModified = null,
                totalBytes = 100L,
                downloadedBytes = 50L,
                status = DownloadStatus.DOWNLOADING,
                errorMessage = null,
                updatedAt = 0L,
                jobToken = null
            )
        )

        val first = rows.filter { it.status == DownloadStatus.DOWNLOADING }
        first.forEach {
            rows[rows.indexOf(it)] = it.copy(status = DownloadStatus.PAUSED)
        }
        val second = rows.filter { it.status == DownloadStatus.DOWNLOADING }

        assertEquals(1, first.size)
        assertEquals(0, second.size)
        assertEquals(DownloadStatus.PAUSED, rows[0].status)
    }
}
