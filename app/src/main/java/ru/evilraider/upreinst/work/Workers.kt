package ru.evilraider.upreinst.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.backup.BackupManager
import ru.evilraider.upreinst.data.SettingsStore
import ru.evilraider.upreinst.net.UpdateEngine
import ru.evilraider.upreinst.util.Notifier
import java.util.concurrent.TimeUnit

class AutoUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as UpReInstApp
        if (!app.settings.autoUpdateEnabled) return Result.success()
        val result = UpdateEngine(app, app.db, app.settings).runAutoUpdateCycle()
        // Zero-noise rule: notify ONLY if auto-update broke!
        if (result.failed.isNotEmpty()) {
            Notifier.notifyAutoUpdateFailures(app, result.failed)
        }
        return Result.success()
    }
}

class ManualReviewWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as UpReInstApp
        if (!app.settings.manualReviewNotifyEnabled) return Result.success()
        val items = UpdateEngine(app, app.db, app.settings).runManualReviewCycle()
        // Zero-noise rule: notify ONLY if manual items exist!
        if (items.isNotEmpty()) {
            val preview = items.map { rec ->
                val reason = rec.manualReason.ifBlank { rec.lastError }.ifBlank { rec.sourceType.label }
                "${rec.displayName} — $reason"
            }
            Notifier.notifyManualReview(app, items.size, preview)
        }
        return Result.success()
    }
}

class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as UpReInstApp
        if (!app.settings.autoBackupEnabled) return Result.success()
        val res = BackupManager(app, app.db, app.settings).createBackup(uploadToDrive = true)
        val driveFailed = app.settings.isDriveConnected() && res.getOrNull()?.driveError != null
        return if (res.isSuccess && !driveFailed) Result.success() else Result.retry()
    }
}

object WorkScheduler {

    private const val WORK_AUTO_UPDATE = "upreinst_auto_update"
    private const val WORK_MANUAL_REVIEW = "upreinst_manual_review"
    private const val WORK_BACKUP = "upreinst_backup"

    fun scheduleAll(context: Context, settings: SettingsStore) {
        val wm = WorkManager.getInstance(context)

        if (settings.autoUpdateEnabled) {
            val netType = if (settings.wifiOnlyAutoUpdate) NetworkType.UNMETERED else NetworkType.CONNECTED
            val req = PeriodicWorkRequestBuilder<AutoUpdateWorker>(
                settings.autoUpdateIntervalDays.toLong(), TimeUnit.DAYS
            )
                .setConstraints(Constraints.Builder().setRequiredNetworkType(netType).build())
                .build()
            wm.enqueueUniquePeriodicWork(WORK_AUTO_UPDATE, ExistingPeriodicWorkPolicy.UPDATE, req)
        } else {
            wm.cancelUniqueWork(WORK_AUTO_UPDATE)
        }

        if (settings.manualReviewNotifyEnabled) {
            val req = PeriodicWorkRequestBuilder<ManualReviewWorker>(
                settings.manualReviewIntervalDays.toLong(), TimeUnit.DAYS
            )
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork(WORK_MANUAL_REVIEW, ExistingPeriodicWorkPolicy.UPDATE, req)
        } else {
            wm.cancelUniqueWork(WORK_MANUAL_REVIEW)
        }

        if (settings.autoBackupEnabled) {
            val req = PeriodicWorkRequestBuilder<BackupWorker>(
                settings.backupIntervalDays.toLong(), TimeUnit.DAYS
            )
                .build()
            wm.enqueueUniquePeriodicWork(WORK_BACKUP, ExistingPeriodicWorkPolicy.UPDATE, req)
        } else {
            wm.cancelUniqueWork(WORK_BACKUP)
        }
    }
}
