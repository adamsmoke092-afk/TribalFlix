package com.tribalflix.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tribalflix.app.download.DownloadEntity
import com.tribalflix.app.download.DownloadManager
import com.tribalflix.app.download.DownloadStatus
import java.io.File
import kotlinx.coroutines.launch

/**
 * Every download, with its progress and the actions that apply to it.
 *
 * The screen observes the database, so it shows the true state of every
 * download whether it was started here, on the details screen, or before the
 * app was last closed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    manager: DownloadManager,
    onBack: () -> Unit
) {
    val downloads by manager.downloads.collectAsState(emptyList())
    val scope = rememberCoroutineScope()

    // The download awaiting confirmation. Nothing is deleted until the user
    // confirms.
    var pendingDelete by remember { mutableStateOf<DownloadEntity?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(text = "Downloads") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            )
        )

        if (downloads.isEmpty()) {
            Text(
                text = "Nothing downloaded yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp)
            )
            return@Column
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(16.dp)
        ) {
            items(downloads, key = { it.downloadId }) { download ->
                DownloadRow(
                    download = download,
                    // The labels follow the FILES, not the status: a row
                    // that reads "downloading" can still have a finished
                    // MP4 on disk, and deleting that is deleting a video.
                    hasFinishedVideo = manager.filesToDelete(download)
                        .any { it.name.endsWith(".mp4") },
                    onPause = { manager.pause(download.downloadId) },
                    onCancel = { manager.cancel(download.downloadId) },
                    onDelete = { pendingDelete = download }
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    pendingDelete?.let { download ->
        DeleteConfirmationDialog(
            download = download,
            files = manager.filesToDelete(download),
            onConfirm = {
                pendingDelete = null
                scope.launch { manager.delete(download.downloadId) }
            },
            onDismiss = { pendingDelete = null }
        )
    }
}

/**
 * Asks before anything is deleted.
 *
 * The dialog names EVERY file that will be removed, taken from the
 * filesystem rather than from the row's status. The two can disagree — a
 * download that completed and was then restarted leaves the finished MP4 on
 * disk while the row reads "downloading" — so a dialog driven by the status
 * would understate what is about to be deleted.
 *
 * It also says that a file shared with another download is kept: two rows can
 * name the same physical file, and that file belongs to the other download
 * too.
 */
@Composable
private fun DeleteConfirmationDialog(
    download: DownloadEntity,
    files: List<File>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    // A finished video is one of the files. Its presence, not the row's
    // status, decides whether this is a video deletion.
    val deletesFinishedVideo = files.any { it.name.endsWith(".mp4") }
    val deletesPartial = files.any { it.name.endsWith(".part") || it.name.endsWith(".part.new") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = when {
                    deletesFinishedVideo && deletesPartial ->
                        "Delete download and partial files?"

                    deletesFinishedVideo ->
                        "Delete downloaded video?"

                    else ->
                        "Delete partial download?"
                }
            )
        },
        text = {
            Column {
                if (files.isEmpty()) {
                    Text(
                        text = "No files are left on disk for this download. " +
                            "Only the record will be removed.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    Text(
                        text = "These files will be deleted:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    files.forEach { file ->
                        Text(
                            text = "• ${file.name}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (deletesFinishedVideo) {
                            "The downloaded video will be deleted from this device. " +
                                "This cannot be undone."
                        } else {
                            "The partial download will be deleted. " +
                                "The video itself has not been saved yet."
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "A file that another download also refers to is " +
                            "kept, because it belongs to that download too.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = if (deletesFinishedVideo) "Delete file" else "Delete partial")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(text = "Keep") }
        }
    )
}

@Composable
private fun DownloadRow(
    download: DownloadEntity,
    hasFinishedVideo: Boolean,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = download.title ?: download.subjectId,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            val episodeLabel = if (download.season > 0 || download.episode > 0) {
                "S%02dE%02d".format(download.season, download.episode)
            } else {
                null
            }
            val meta = listOfNotNull(episodeLabel, download.resolution).joinToString(" • ")
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = statusText(download),
                style = MaterialTheme.typography.bodySmall,
                color = statusColor(download)
            )

            if (download.status == DownloadStatus.DOWNLOADING) {
                Spacer(modifier = Modifier.height(6.dp))
                val progress = if (download.totalBytes > 0L) {
                    (download.downloadedBytes.toFloat() / download.totalBytes.toFloat())
                        .coerceIn(0f, 1f)
                } else {
                    0f
                }
                LinearProgressIndicator(
                    progress = progress,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (download.status) {
                    DownloadStatus.DOWNLOADING -> {
                        TextButton(onClick = onPause) { Text(text = "Pause") }
                        TextButton(onClick = onCancel) { Text(text = "Cancel") }
                    }

                    DownloadStatus.COMPLETED -> {
                        // The file is deleted, so the action says so.
                        TextButton(onClick = onDelete) { Text(text = "Delete file") }
                    }

                    DownloadStatus.PAUSED, DownloadStatus.FAILED, DownloadStatus.CANCELLED -> {
                        // Nothing is running, so there is nothing to cancel.
                        // The action removes the record and its files.
                        // Resuming a download needs a fresh source, which the
                        // details screen provides.
                        TextButton(onClick = onDelete) {
                            Text(text = if (hasFinishedVideo) "Delete file" else "Delete partial")
                        }
                    }

                    else -> {
                        TextButton(onClick = onDelete) {
                            Text(text = if (hasFinishedVideo) "Delete file" else "Delete partial")
                        }
                    }
                }
            }
        }
    }
}

/** One line describing the state of a download. */
fun statusText(download: DownloadEntity): String {
    val progress = if (download.totalBytes > 0L) {
        "${download.downloadedBytes} / ${download.totalBytes} bytes"
    } else if (download.downloadedBytes > 0L) {
        "${download.downloadedBytes} bytes"
    } else {
        null
    }

    return when (download.status) {
        DownloadStatus.DOWNLOADING ->
            "Downloading" + (progress?.let { " • $it" } ?: "")

        DownloadStatus.PAUSED ->
            "Paused" + (progress?.let { " • $it" } ?: "") +
                (download.errorMessage?.let { " • $it" } ?: "")

        DownloadStatus.COMPLETED ->
            "Completed • ${download.fileName}"

        DownloadStatus.FAILED ->
            "Failed" + (download.errorMessage?.let { ": $it" } ?: "")

        DownloadStatus.CANCELLED ->
            "Cancelled"

        DownloadStatus.PENDING ->
            "Waiting to start"

        else ->
            download.status
    }
}

@Composable
private fun statusColor(download: DownloadEntity) = when (download.status) {
    DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
    DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
