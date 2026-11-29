package com.tribalflix.app.download

/**
 * Decides whether a physical file may be removed when one download row is
 * deleted.
 *
 * Two different download rows can name the SAME physical file:
 *  - a legacy row keeps its historical name, and that name carries no
 *    identity hash;
 *  - two subjects can share a title.
 *
 * Removing the file in that case would destroy the other download's data, so
 * the file is preserved and only the selected row is deleted.
 *
 * This is a pure function so the rule can be tested without a database.
 */
object DownloadFileGuard {

    /**
     * Whether [fileName] may be deleted while a row is being removed.
     *
     * @param fileName the file the deleting row names.
     * @param referencingRows the OTHER rows that name the same file.
     * @param heldByAnotherTransfer true when a running transfer has claimed
     *   the path and is writing to it.
     * @return true when the file may be removed.
     */
    fun mayDelete(
        fileName: String,
        referencingRows: List<DownloadEntity>,
        heldByAnotherTransfer: Boolean
    ): Boolean {
        // A live transfer owns the file right now.
        if (heldByAnotherTransfer) return false

        // Another row names the same file, so the file belongs to it too.
        if (referencingRows.any { it.references(fileName) }) return false

        return true
    }

    /**
     * The rows, other than [exceptDownloadId], that name [fileName].
     *
     * The three file columns are all checked because the same collision can
     * happen on the final file, on an active partial, or on a preserved
     * legacy partial.
     */
    fun referencingRows(
        fileName: String,
        rows: List<DownloadEntity>,
        exceptDownloadId: String
    ): List<DownloadEntity> =
        rows.filter { it.downloadId != exceptDownloadId && it.references(fileName) }
}

/**
 * Whether this row names [fileName] in any of its three file columns.
 */
fun DownloadEntity.references(fileName: String): Boolean =
    fileName == this.fileName ||
        fileName == this.partFileName ||
        fileName == this.legacyPartFileName
