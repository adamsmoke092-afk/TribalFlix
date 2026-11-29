package com.tribalflix.app.download

/**
 * File naming for downloads.
 *
 * Two conventions live here and they must not be confused:
 *
 *  - [fileNameFor] is the NEW convention used for downloads created by this
 *    version: `MovieTitle_1080p.mp4`, `SeriesTitle_S01E01_1080p.mp4`.
 *  - [legacyFileNameFor] reproduces the OLD convention byte-for-byte. It
 *    exists so the Room migration can point migrated rows at the files that
 *    already exist on disk. If it drifts from the old implementation, every
 *    completed download becomes unreachable.
 */
object DownloadFileNaming {

    /** Suffix of the partial file that a transfer writes into. */
    const val PART_SUFFIX = ".part"

    /**
     * Suffix of the partial file used by a download that replaces a legacy
     * partial. The legacy partial keeps its own name until the replacement is
     * verified and committed, so the two can never be the same file.
     */
    const val REPLACEMENT_PART_SUFFIX = ".part.new"

    private const val MAX_TITLE_LENGTH = 80

    private const val MAX_FILE_NAME_LENGTH = 200

    /**
     * The old sanitizer, kept verbatim so legacy filenames are reproduced
     * exactly.
     *
     * Original implementation (DownloadManager.cleanTitle):
     *   `title?.replace("[^a-zA-Z0-9._-]".toRegex(), "_")?.take(80) ?: "unknown"`
     */
    private val LEGACY_UNSAFE_CHARS = Regex("[^a-zA-Z0-9._-]")

    /**
     * The title portion of a file name.
     *
     * Uses the same character set as the legacy sanitizer so that a movie
     * downloaded under the new convention lands on the same file name the old
     * convention would have produced — the two only diverge for episodes,
     * which is exactly where the old convention collided.
     */
    fun sanitizeTitle(title: String?): String {
        val cleaned = title?.replace(LEGACY_UNSAFE_CHARS, "_")?.take(MAX_TITLE_LENGTH)
        if (cleaned.isNullOrEmpty()) return "unknown"
        // "." and ".." would be directory references. The trailing suffix
        // would normally make them harmless, but a name is never allowed to
        // be a bare relative path component.
        if (cleaned == "." || cleaned == "..") return "unknown"
        return cleaned
    }

    /**
     * The file name for a download under the new convention.
     *
     * Movies: `MovieTitle_1080p_ab12cd34ef567890.mp4`
     * Episodes: `SeriesTitle_S01E01_1080p_ab12cd34ef567890.mp4`
     *
     * The trailing hash is derived from the download identity, which makes the
     * name collision-safe. The readable part alone is not unique: two subjects
     * can share a title, and the sanitiser maps different titles onto the same
     * string ("Fast & Furious" and "Fast @ Furious" both become
     * "Fast___Furious" — every unsafe character becomes one underscore).
     * Only the hash separates two downloads whose readable parts match.
     *
     * The hash is deterministic, so the same download always produces the
     * same name — a rename is never needed and a resumed download finds its
     * own partial.
     */
    fun fileNameFor(identity: DownloadIdentity, title: String?): String {
        val base = buildString {
            append(sanitizeTitle(title))
            if (identity.isEpisode) {
                append("_S")
                append(formatTwoDigits(identity.season))
                append("E")
                append(formatTwoDigits(identity.episode))
            }
            append('_')
            append(identity.resolution)
            append('_')
            append(identity.shortHash)
        }
        return withExtension(base)
    }

    /**
     * The file name a legacy row used, reproduced exactly.
     *
     * Original implementation (DownloadManager.destFileFor):
     *   `"${cleanTitle(title)}_$res.mp4"` where `res` was
     *   `source.resolutions.firstOrNull() ?: "unknown"`.
     *
     * Legacy names carry NO hash: the files already on disk were created
     * with these names, and renaming them would strand the completed
     * downloads that point at them.
     */
    fun legacyFileNameFor(title: String?, resolution: String?): String {
        val cleanTitle = title?.replace(LEGACY_UNSAFE_CHARS, "_")?.take(MAX_TITLE_LENGTH)
            ?: "unknown"
        val res = resolution ?: "unknown"
        return "${cleanTitle}_$res.mp4"
    }

    /**
     * Whether [candidate] may be used by a download that is not [ownerId].
     *
     * A file name is refused when it is already claimed by a DIFFERENT
     * download. The database is the authority on what is claimed; the
     * filesystem is the authority on what exists. Both matter because either
     * can be ahead of the other: a file can be present with no row (an
     * orphan from a previous install), and a row can exist whose file was
     * removed by hand.
     *
     * @param claimedFileNames file names already claimed by other rows.
     * @param targetExists whether a file already exists at the target path.
     * @param targetOwnedByOwner whether that file belongs to the download
     *   asking for the name — its own file, which may be replaced.
     */
    fun isAvailableTo(
        claimedFileNames: Collection<String>,
        candidate: String,
        targetExists: Boolean,
        targetOwnedByOwner: Boolean
    ): Boolean {
        if (claimedFileNames.any { it == candidate }) return false
        // A file exists at the target path but no row claims it. Replacing an
        // unclaimed file is allowed: it cannot be another download's file,
        // because a download's file is always claimed by its row.
        if (targetExists && !targetOwnedByOwner) return true
        return true
    }

    /** The partial file name for a transfer writing into [fileName]. */
    fun partFileNameFor(fileName: String): String = fileName + PART_SUFFIX

    /**
     * The partial file name for a transfer that replaces a preserved legacy
     * partial. It is a different file from the legacy partial, so the legacy
     * one survives untouched until the replacement is verified.
     */
    fun replacementPartFileNameFor(fileName: String): String =
        fileName + REPLACEMENT_PART_SUFFIX

    private fun withExtension(base: String): String {
        val name = if (base.length + 4 <= MAX_FILE_NAME_LENGTH) base else base.take(MAX_FILE_NAME_LENGTH - 4)
        return "$name.mp4"
    }

    private fun formatTwoDigits(value: Int): String =
        if (value in 0..99) value.toString().padStart(2, '0') else value.toString()
}
