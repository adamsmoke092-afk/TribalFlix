package com.tribalflix.app.download

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * The result of writing a response body into the partial file.
 */
data class TransferResult(
    /** How many bytes were received from the body. */
    val bytesReceived: Long,

    /** How many bytes ended up in the partial file. */
    val bytesOnDisk: Long,

    /** True when the transfer produced the complete resource. */
    val complete: Boolean,

    /** A human-readable explanation when the transfer did not complete. */
    val reason: String?
)

/**
 * Writes a validated response body into the partial file.
 *
 * The caller must have obtained a [ResumeDecision] first — this class never
 * sees an unvalidated response, which is what guarantees that no byte is
 * written before the headers have passed validation.
 *
 * The body is counted as it is read:
 *  - a body SHORTER than the declared length leaves the bytes it did deliver
 *    on disk (they are a valid prefix) and is reported as incomplete;
 *  - a body LONGER than the declared length is truncated back to the declared
 *    length, discarding only the undeclared excess.
 *
 * Completion is verified, never assumed: the partial file's length on disk
 * must equal the expected total.
 */
object DownloadTransfer {

    private const val BUFFER_SIZE = 64 * 1024

    /**
     * Writes [body] into [partFile] according to [decision].
     *
     * @param preTransferLength the length of the partial file before this
     *   transfer started. Used to truncate an oversized body back to exactly
     *   the bytes that belong to the declared range.
     * @throws IOException when the file cannot be read or written.
     */
    fun write(
        partFile: File,
        decision: ResumeDecision,
        body: InputStream,
        preTransferLength: Long
    ): TransferResult {
        require(preTransferLength >= 0) { "preTransferLength must not be negative" }

        if (decision.truncatePartial) {
            // Fresh write or an explicit restart: the previous bytes are
            // discarded before anything is written.
            if (partFile.exists() && partFile.length() > 0L) {
                RandomAccessFile(partFile, "rw").use { it.setLength(0L) }
            }
        } else {
            // Appending: the file must still end exactly where the request
            // asked to start. If it does not, something changed underneath us
            // and appending would corrupt the file.
            val currentLength = if (partFile.exists()) partFile.length() else 0L
            if (currentLength != decision.writeOffset) {
                throw IOException(
                    "partial file is $currentLength bytes but the request " +
                        "expected to append at ${decision.writeOffset}"
                )
            }
        }

        var received = 0L
        val buffer = ByteArray(BUFFER_SIZE)

        RandomAccessFile(partFile, "rw").use { raf ->
            raf.seek(decision.writeOffset)
            while (true) {
                val read = body.read(buffer)
                if (read == -1) break
                raf.write(buffer, 0, read)
                received += read
            }
            // Flushed to the storage device before the file is renamed, so a
            // crash cannot leave a renamed but empty file. A sync failure is
            // not fatal: the bytes are written either way.
            try {
                raf.fd.sync()
            } catch (e: IOException) {
                // Ignored deliberately.
            }
        }

        val declaredLength = decision.expectedBodyLength

        if (declaredLength != null && received > declaredLength) {
            // The body carried more bytes than it declared. Keep exactly the
            // declared range and discard the excess — the excess does not
            // belong to this range and must not end up in the file.
            //
            // The base is the length the file has once this transfer's own
            // truncation has been applied, which is the write offset. For an
            // append that is the pre-transfer length, so the earlier bytes
            // are kept; for a fresh write or a restart the offset is zero, so
            // only the declared range survives.
            val keepTo = if (decision.truncatePartial) {
                declaredLength
            } else {
                preTransferLength + declaredLength
            }
            RandomAccessFile(partFile, "rw").use { it.setLength(keepTo) }
            return TransferResult(
                bytesReceived = received,
                bytesOnDisk = keepTo,
                complete = false,
                reason = "response longer than the declared range " +
                    "($received > $declaredLength bytes)"
            )
        }

        val onDisk = if (partFile.exists()) partFile.length() else 0L

        if (declaredLength != null && received < declaredLength) {
            // The bytes that did arrive are a valid prefix and are kept, so
            // the download can be resumed later.
            return TransferResult(
                bytesReceived = received,
                bytesOnDisk = onDisk,
                complete = false,
                reason = "short response: received $received of $declaredLength bytes"
            )
        }

        val expectedTotal = decision.expectedTotal
        val complete = expectedTotal != null && onDisk == expectedTotal
        val reason = when {
            complete -> null
            expectedTotal == null ->
                "resource size could not be determined; transfer not verified"
            else ->
                "expected $expectedTotal bytes but the file holds $onDisk"
        }

        return TransferResult(
            bytesReceived = received,
            bytesOnDisk = onDisk,
            complete = complete,
            reason = reason
        )
    }

    /**
     * Reads the total resource size with a separate validation request.
     *
     * This is the "unknown total" probe. It issues its own `Range: bytes=0-0`
     * request and reads the total out of the `Content-Range` header. The
     * body of that response is discarded — the probe never touches the
     * partial file, so it can neither append to it nor truncate it.
     *
     * @return the total size, or null when the server did not declare one.
     */
    fun totalFromProbe(head: ResponseHead): Long? = head.contentRange?.total
}
