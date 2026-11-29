package com.tribalflix.app.download

import kotlinx.coroutines.Job

/**
 * Tracks the running download jobs, one per download identity.
 *
 * Two properties matter:
 *
 *  - submission is atomic. The check for an existing job and the insertion of
 *    the new one happen inside one lock, so two concurrent submissions for
 *    the same identity cannot both create a job.
 *
 *  - a job removes itself only when it is fully finished. The removal
 *    happens after the job's file work and status write are complete, so a
 *    submission that arrives while the previous job is still tearing down
 *    cannot start a second writer for the same partial file.
 */
class DownloadJobRegistry {

    private val lock = Any()
    private val jobs = LinkedHashMap<String, Job>()

    /**
     * Returns the job already running for [downloadId], or registers and
     * returns [newJob].
     *
     * The caller must create [newJob] lazily — it is only used when no
     * active job exists.
     */
    fun acquire(downloadId: String, newJob: () -> Job): Job = synchronized(lock) {
        val existing = jobs[downloadId]
        if (existing != null && existing.isActive) {
            existing
        } else {
            // A stale entry — a job that has already finished but not yet been
            // removed — must not block a restart.
            val job = newJob()
            jobs[downloadId] = job
            job
        }
    }

    /**
     * Removes the job registered for [downloadId], but only when it is still
     * the same job. A late removal by an older job cannot delete the entry
     * of a newer one.
     */
    fun release(downloadId: String, job: Job) {
        synchronized(lock) {
            if (jobs[downloadId] === job) {
                jobs.remove(downloadId)
            }
        }
    }

    /** The job currently registered for [downloadId], if any. */
    fun peek(downloadId: String): Job? = synchronized(lock) { jobs[downloadId] }

    /** True when a job is registered and active for [downloadId]. */
    fun isActive(downloadId: String): Boolean =
        synchronized(lock) { jobs[downloadId]?.isActive == true }

    /** How many jobs are registered. */
    val size: Int
        get() = synchronized(lock) { jobs.size }

    /** Cancels every registered job. Used when the manager shuts down. */
    fun cancelAll() {
        val snapshot = synchronized(lock) {
            jobs.values.toList()
        }
        snapshot.forEach { it.cancel() }
    }
}
