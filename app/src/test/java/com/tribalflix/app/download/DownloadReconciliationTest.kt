package com.tribalflix.app.download

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Tests for [DownloadReconciler].
 *
 * The rule under test is simple and absolute: the partial file's length IS
 * the resume offset. The database is a cache of progress, never the source of
 * truth.
 */
class DownloadReconciliationTest {

    @Test
    fun `an empty partial resumes from zero`() {
        val result = DownloadReconciler.reconcile(
            partLength = 0L,
            recordedBytes = 0L,
            knownTotal = 1000L
        )

        assertEquals(0L, result.offset)
        assertEquals(0L, result.recordedBytes)
        assertFalse(result.discardPartial)
    }

    @Test
    fun `a missing partial resets a stale database offset`() {
        // The row claims 500 bytes but there is no file. The stale value must
        // not be used as the offset.
        val result = DownloadReconciler.reconcile(
            partLength = 0L,
            recordedBytes = 500L,
            knownTotal = 1000L
        )

        assertEquals(0L, result.offset)
        assertEquals(0L, result.recordedBytes)
        assertTrue(result.reason != null)
    }

    @Test
    fun `the file length wins when the database lags behind`() {
        val result = DownloadReconciler.reconcile(
            partLength = 900L,
            recordedBytes = 500L,
            knownTotal = 1000L
        )

        assertEquals(900L, result.offset)
        assertEquals(900L, result.recordedBytes)
    }

    @Test
    fun `the file length wins when the database is ahead`() {
        // The row claims more bytes than exist. The file is the truth.
        val result = DownloadReconciler.reconcile(
            partLength = 500L,
            recordedBytes = 900L,
            knownTotal = 1000L
        )

        assertEquals(500L, result.offset)
        assertEquals(500L, result.recordedBytes)
    }

    @Test
    fun `a partial larger than the known total is discarded`() {
        val result = DownloadReconciler.reconcile(
            partLength = 1500L,
            recordedBytes = 1500L,
            knownTotal = 1000L
        )

        assertTrue(result.discardPartial)
        assertEquals(0L, result.offset)
        assertEquals(0L, result.recordedBytes)
    }

    @Test
    fun `a partial larger than an unknown total is kept`() {
        // With no total to compare against there is nothing that makes the
        // partial impossible.
        val result = DownloadReconciler.reconcile(
            partLength = 1500L,
            recordedBytes = 1500L,
            knownTotal = null
        )

        assertFalse(result.discardPartial)
        assertEquals(1500L, result.offset)
    }

    @Test
    fun `a matching file and database need no correction`() {
        val result = DownloadReconciler.reconcile(
            partLength = 500L,
            recordedBytes = 500L,
            knownTotal = 1000L
        )

        assertEquals(500L, result.offset)
        assertEquals(500L, result.recordedBytes)
        assertTrue(result.reason == null)
    }

    @Test
    fun `a correction is reported when the values disagree`() {
        val result = DownloadReconciler.reconcile(
            partLength = 900L,
            recordedBytes = 500L,
            knownTotal = 1000L
        )

        assertTrue(result.reason != null)
    }
}

/**
 * Tests for [DownloadTransfer] — the byte-writing rules.
 *
 * These write real files in a temporary folder, so they prove the partial
 * file is left in the state the rules promise.
 */
class DownloadTransferTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun fileWithBytes(name: String, bytes: ByteArray): File {
        val file = folder.newFile(name)
        RandomAccessFile(file, "rw").use { raf ->
            raf.write(bytes)
        }
        return file
    }

    private fun bytes(count: Int, value: Byte = 7): ByteArray = ByteArray(count) { value }

    @Test
    fun `a fresh write truncates the partial and writes the whole body`() {
        val part = fileWithBytes("movie.mp4.part", bytes(100))

        val result = DownloadTransfer.write(
            partFile = part,
            decision = ResumeDecision.FreshWrite(
                expectedBodyLength = 10L,
                expectedTotal = 10L
            ),
            body = bytes(10).inputStream(),
            preTransferLength = 100L
        )

        assertTrue(result.complete)
        assertEquals(10L, result.bytesOnDisk)
        assertEquals(10L, part.length())
    }

    @Test
    fun `an append continues from the offset`() {
        val part = fileWithBytes("movie.mp4.part", bytes(500))

        val result = DownloadTransfer.write(
            partFile = part,
            decision = ResumeDecision.AppendAt(
                writeOffset = 500L,
                expectedBodyLength = 500L,
                expectedTotal = 1000L
            ),
            body = bytes(500, value = 9).inputStream(),
            preTransferLength = 500L
        )

        assertTrue(result.complete)
        assertEquals(1000L, part.length())
    }

    @Test
    fun `an append onto a file of the wrong length is refused`() {
        val part = fileWithBytes("movie.mp4.part", bytes(300))

        val failed = runCatching {
            DownloadTransfer.write(
                partFile = part,
                decision = ResumeDecision.AppendAt(
                    writeOffset = 500L,
                    expectedBodyLength = 500L,
                    expectedTotal = 1000L
                ),
                body = bytes(500).inputStream(),
                preTransferLength = 300L
            )
        }.isFailure

        assertTrue(failed)
        // The file is untouched.
        assertEquals(300L, part.length())
    }

    @Test
    fun `a body shorter than the declared range is not complete`() {
        val part = folder.newFile("movie.mp4.part")

        val result = DownloadTransfer.write(
            partFile = part,
            decision = ResumeDecision.FreshWrite(
                expectedBodyLength = 100L,
                expectedTotal = 100L
            ),
            body = bytes(40).inputStream(),
            preTransferLength = 0L
        )

        assertFalse(result.complete)
        assertEquals(40L, result.bytesOnDisk)
        assertTrue(result.reason != null)
    }

    @Test
    fun `a short body keeps the bytes that did arrive`() {
        val part = folder.newFile("movie.mp4.part")

        DownloadTransfer.write(
            partFile = part,
            decision = ResumeDecision.FreshWrite(
                expectedBodyLength = 100L,
                expectedTotal = 100L
            ),
            body = bytes(40).inputStream(),
            preTransferLength = 0L
        )

        // The partial survives and holds a valid prefix, so the download can
        // be resumed later.
        assertTrue(part.exists())
        assertEquals(40L, part.length())
    }

    @Test
    fun `a body longer than the declared range is not complete`() {
        val part = folder.newFile("movie.mp4.part")

        val result = DownloadTransfer.write(
            partFile = part,
            decision = ResumeDecision.FreshWrite(
                expectedBodyLength = 10L,
                expectedTotal = 10L
            ),
            body = bytes(50).inputStream(),
            preTransferLength = 0L
        )

        assertFalse(result.complete)
        assertTrue(result.reason != null)
    }

    @Test
    fun `an oversized body is truncated back to the declared range`() {
        val part = folder.newFile("movie.mp4.part")

        DownloadTransfer.write(
            partFile = part,
            decision = ResumeDecision.FreshWrite(
                expectedBodyLength = 10L,
                expectedTotal = 10L
            ),
            body = bytes(50).inputStream(),
            preTransferLength = 0L
        )

        // Only the declared range is kept; the undeclared excess is dropped.
        assertEquals(10L, part.length())
    }

    @Test
    fun `an oversized body on an append keeps the earlier bytes`() {
        val part = fileWithBytes("movie.mp4.part", bytes(500))

        DownloadTransfer.write(
            partFile = part,
            decision = ResumeDecision.AppendAt(
                writeOffset = 500L,
                expectedBodyLength = 100L,
                expectedTotal = 600L
            ),
            body = bytes(300).inputStream(),
            preTransferLength = 500L
        )

        // 500 already on disk plus the 100 declared bytes; the 200 excess
        // bytes are discarded.
        assertEquals(600L, part.length())
    }

    @Test
    fun `a transfer is not complete when the total does not match the file`() {
        val part = folder.newFile("movie.mp4.part")

        val result = DownloadTransfer.write(
            partFile = part,
            decision = ResumeDecision.FreshWrite(
                expectedBodyLength = 100L,
                expectedTotal = 1000L
            ),
            body = bytes(100).inputStream(),
            preTransferLength = 0L
        )

        assertFalse(result.complete)
    }

    @Test
    fun `a transfer with an unknown total is not complete`() {
        val part = folder.newFile("movie.mp4.part")

        val result = DownloadTransfer.write(
            partFile = part,
            decision = ResumeDecision.FreshWrite(
                expectedBodyLength = 100L,
                expectedTotal = null
            ),
            body = bytes(100).inputStream(),
            preTransferLength = 0L
        )

        assertFalse(result.complete)
        assertTrue(result.reason != null)
    }

    @Test
    fun `a restart from zero truncates the partial first`() {
        val part = fileWithBytes("movie.mp4.part", bytes(500))

        val result = DownloadTransfer.write(
            partFile = part,
            decision = ResumeDecision.RestartFromZero(
                expectedBodyLength = 10L,
                expectedTotal = 10L,
                reason = "server ignored the Range request"
            ),
            body = bytes(10).inputStream(),
            preTransferLength = 500L
        )

        assertTrue(result.complete)
        assertEquals(10L, part.length())
    }

    @Test
    fun `the probe reads the total without touching any file`() {
        val head = ResponseHead(
            status = 206,
            headers = mapOf("Content-Range" to "bytes 0-0/4242")
        )

        assertEquals(4242L, DownloadTransfer.totalFromProbe(head))
    }

    @Test
    fun `the probe reports no total when the server declares none`() {
        val head = ResponseHead(
            status = 206,
            headers = mapOf("Content-Range" to "bytes 0-0/*")
        )

        assertEquals(null, DownloadTransfer.totalFromProbe(head))
    }
}
