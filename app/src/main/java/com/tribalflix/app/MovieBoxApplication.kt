package com.tribalflix.app

import android.app.Application
import com.tribalflix.app.api.SessionCache
import com.tribalflix.app.download.DownloadManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MovieBoxApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        // Restores the cached visitor JWT, matching client.py's session file so
        // the app does not re-run visitor-login on every launch.
        SessionCache.init(this)

        // The one startup point for download reconciliation. A download that
        // was running when the process died is still marked "downloading" in
        // the database; it is moved to "paused" so it is resumable rather
        // than looking active. The reconciliation is idempotent, so running
        // it again finds nothing left to move.
        val manager = DownloadManager.getInstance(this)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            manager.reconcileInterrupted()
        }
    }
}
