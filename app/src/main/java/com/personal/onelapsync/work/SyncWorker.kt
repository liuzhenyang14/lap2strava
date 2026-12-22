package com.personal.onelapsync.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.personal.onelapsync.data.onelap.OnelapClient
import com.personal.onelapsync.data.store.SyncStore
import com.personal.onelapsync.data.strava.StravaClient
import java.util.concurrent.TimeUnit

class SyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = SyncStore(applicationContext)
        val settings = store.loadSettings()
        if (settings.onelapAccount.isBlank() || settings.onelapPassword.isBlank() || !settings.isStravaAuthorized) {
            return Result.success()
        }

        val onelap = OnelapClient()
        val strava = StravaClient(store)

        val loginRes = onelap.login(settings.onelapAccount, settings.onelapPassword)
        if (loginRes.isFailure) return Result.retry()

        val listRes = onelap.fetchRecentActivities(apiKey = settings.onelapApiKey, page = 1)
        val activities = listRes.getOrElse { return Result.retry() }

        val synced = store.getSyncedKeys()
        var hadTransientError = false

        for (activity in activities.filter { it.fileKey !in synced && it.id.isNotBlank() }) {
            val fitBytes = onelap.downloadFitFile(activity).getOrNull()
            if (fitBytes == null) {
                hadTransientError = true
                continue
            }
            val uploadRes = strava.uploadFit(
                fitBytes = fitBytes,
                fileName = "${activity.fileKey}.fit",
                activityName = activity.title
            )
            uploadRes.onSuccess { res ->
                val isDuplicate = res.error?.contains("duplicate", ignoreCase = true) == true
                if (res.activityId != null || isDuplicate) {
                    store.markSynced(activity.fileKey)
                }
            }.onFailure {
                hadTransientError = true
            }
        }

        return if (hadTransientError) Result.retry() else Result.success()
    }

    companion object {
        private const val WORK_NAME = "onelap_strava_periodic_sync"

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()

            wm.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}
