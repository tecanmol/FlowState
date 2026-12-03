package com.markel.flowstate

import android.app.Application
import com.markel.flowstate.core.data.sync.SyncRepository
import com.markel.flowstate.core.data.sync.SyncScheduler
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Custom Application class.
 * It starts only once when the app launches.
 * We will use it to initialize and maintain
 * the unique instance of our Database and Repository.
 */
@HiltAndroidApp
class FlowStateApp : Application() {
    // Hilt generates the necessary code in the background.
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // ── Live sync (v22 fork) ──────────────────────────────────────────
    @Inject
    lateinit var syncRepository: SyncRepository

    override fun onCreate() {
        super.onCreate()
        // Sync on app start (no-op until a server URL + token are set in
        // Settings) and keep the ~15 min periodic WorkManager sync alive.
        applicationScope.launch {
            runCatching { syncRepository.syncNow() }
        }
        SyncScheduler.schedulePeriodic(this)
    }
}
