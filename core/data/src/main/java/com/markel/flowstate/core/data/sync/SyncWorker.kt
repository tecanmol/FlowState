package com.markel.flowstate.core.data.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit

/**
 * Periodic background sync (~15 min, the WorkManager minimum) plus the
 * scheduler used for the one-off "sync on app start" enqueue.
 *
 * The worker is a plain [CoroutineWorker] (not @HiltWorker) and pulls
 * [SyncRepository] out of the Hilt graph through an [EntryPoint], which
 * avoids the extra hilt-work / custom WorkerFactory wiring.
 */
class SyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SyncEntryPoint {
        fun syncRepository(): SyncRepository
    }

    override suspend fun doWork(): Result {
        val repository = EntryPointAccessors
            .fromApplication(applicationContext, SyncEntryPoint::class.java)
            .syncRepository()
        return when (repository.syncNow()) {
            is SyncResult.Success, SyncResult.NotConfigured -> Result.success()
            is SyncResult.Failure -> Result.retry()
        }
    }
}

/** Enqueues the periodic sync. Safe to call on every app start. */
object SyncScheduler {
    private const val PERIODIC_WORK_NAME = "flowstate_periodic_sync"
    private const val ON_START_WORK_NAME = "flowstate_on_start_sync"
    private const val IMMEDIATE_WORK_NAME = "flowstate_immediate_sync"

    /**
     * User-initiated sync (e.g. "Ask Muse" from a task): replaces any
     * pending immediate run so the latest state goes out now. Still
     * constrained to a connected network.
     */
    fun enqueueImmediate(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    /**
     * One-off sync for every app foreground, constrained to a connected
     * network. KEEP collapses rapid re-opens into the in-flight run; once
     * that run finishes, the next foreground enqueues a fresh one.
     */
    fun syncOnStart(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            ON_START_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun schedulePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }
}
