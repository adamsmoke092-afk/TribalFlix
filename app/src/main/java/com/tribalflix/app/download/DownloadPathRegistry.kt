package com.tribalflix.app.download

/**
 * Tracks which download owns which file path.
 *
 * The database check ("does another row claim this name?") and the
 * filesystem check ("does a file exist here?") are both read-then-act, so on
 * their own they leave a window in which two transfers can decide they own
 * the same path and then write to it at the same time.
 *
 * This registry closes that window. A path is claimed by exactly one owner
 * at a time, and the claim is taken and released atomically. An owner that
 * finds a path taken must not write to it.
 *
 * The owner is any object; a transfer uses its own [kotlinx.coroutines.Job],
 * which lets a blocked claimant wait for the previous owner to finish rather
 * than fail immediately.
 */
class DownloadPathRegistry {

    private val lock = Any()
    private val claims = HashMap<String, Any>()

    /**
     * Claims every path for [owner], or none of them.
     *
     * All-or-nothing matters: a transfer that owns the final file but not
     * the partial could finalise into a file another transfer is still
     * writing.
     *
     * @return true when the paths are now owned by [owner].
     */
    fun claim(paths: List<String>, owner: Any): Boolean = synchronized(lock) {
        for (path in paths) {
            val current = claims[path]
            if (current != null && current !== owner) return false
        }
        for (path in paths) {
            claims[path] = owner
        }
        true
    }

    /** Releases the paths held by [owner]. Other owners are left alone. */
    fun release(paths: List<String>, owner: Any) {
        synchronized(lock) {
            for (path in paths) {
                if (claims[path] === owner) {
                    claims.remove(path)
                }
            }
        }
    }

    /** True when [owner] holds every one of [paths]. */
    fun isOwnedBy(paths: List<String>, owner: Any): Boolean = synchronized(lock) {
        paths.all { claims[it] === owner }
    }

    /**
     * The paths in [paths] that are held by an owner OTHER than [owner].
     *
     * Used before deleting files: a path that another transfer is writing to
     * must not be removed, even when the row being deleted names it. Two
     * different downloads can point at the same path — a legacy row keeps its
     * historical name, and two subjects can share a title — so the row being
     * deleted does not by itself prove that it owns the file.
     */
    fun heldByOthers(paths: List<String>, owner: Any?): List<String> =
        synchronized(lock) {
            paths.filter { path ->
                val current = claims[path]
                current != null && current !== owner
            }
        }

    /** The current owner of [path], or null when it is unclaimed. */
    fun ownerOf(path: String): Any? = synchronized(lock) { claims[path] }

    /**
     * Runs [action] while holding the registry's lock.
     *
     * This is what makes a check-then-act sequence safe. The caller decides
     * what to do with the path while no other thread can claim or release it,
     * so a transfer cannot start writing to the path between the check and
     * the action.
     *
     * The action must not block: it runs inside the lock, and every other
     * registry operation waits for it.
     */
    fun <T> withLock(action: () -> T): T = synchronized(lock) { action() }

    /** How many paths are claimed. Used by the tests. */
    val size: Int
        get() = synchronized(lock) { claims.size }
}
