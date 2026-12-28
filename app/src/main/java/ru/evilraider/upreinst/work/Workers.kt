package ru.evilraider.upreinst.work

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.backup.BackupManager
import ru.evilraider.upreinst.backup.GoogleDriveClient
import ru.evilraider.upreinst.data.SettingsStore
import ru.evilraider.upreinst.net.UpdateEngine
import ru.evilraider.upreinst.util.AppLog
import ru.evilraider.upreinst.util.Notifier
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

sealed class RetryDecision {
    data class WaitInGrace(val delayMs: Long, val graceStartedAtMs: Long) : RetryDecision()
    data class DeferDay(val nextDeferCount: Int, val delayMs: Long) : RetryDecision()
    data class GiveUp(val deferLimit: Int) : RetryDecision()
}

class AutoUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as UpReInstApp
        if (!app.settings.autoUpdateEnabled) return@withContext Result.success()

        WorkScheduler.runWithScheduleConditions(
            app = app,
            taskKey = WorkScheduler.TASK_AUTO_UPDATE,
            taskTitle = "Автообновление",
            retryWorkName = WorkScheduler.WORK_AUTO_UPDATE_RETRY,
            requireCharging = app.settings.autoUpdateChargingOnly,
            requireNetwork = true,
            requireUnmetered = app.settings.wifiOnlyAutoUpdate,
            offsetMinutes = WorkScheduler.STAGGER_AUTO_MINUTES,
            retryWorkerClass = AutoUpdateWorker::class.java
        ) {
            val result = UpdateEngine(app, app.db, app.settings).runAutoUpdateCycle()
            // Zero-noise rule: notify ONLY if auto-update broke!
            if (result.failed.isNotEmpty()) {
                Notifier.notifyAutoUpdateFailures(app, result.failed)
            }
            Result.success()
        }
    }
}

class ManualReviewWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as UpReInstApp
        if (!app.settings.manualReviewNotifyEnabled) return@withContext Result.success()

        WorkScheduler.runWithScheduleConditions(
            app = app,
            taskKey = WorkScheduler.TASK_MANUAL_REVIEW,
            taskTitle = "Ручная ревизия",
            retryWorkName = WorkScheduler.WORK_MANUAL_REVIEW_RETRY,
            requireCharging = app.settings.autoUpdateChargingOnly,
            requireNetwork = true,
            requireUnmetered = false,
            offsetMinutes = WorkScheduler.STAGGER_MANUAL_MINUTES,
            retryWorkerClass = ManualReviewWorker::class.java
        ) {
            val items = UpdateEngine(app, app.db, app.settings).runManualReviewCycle()
            // Zero-noise rule: notify ONLY if manual items exist!
            if (items.isNotEmpty()) {
                val preview = items.map { rec ->
                    val reason = rec.manualReason.ifBlank { rec.lastError }.ifBlank { rec.sourceType.label }
                    "${rec.displayName} — $reason"
                }
                Notifier.notifyManualReview(app, items.size, preview)
            }
            Result.success()
        }
    }
}

class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as UpReInstApp
        if (!app.settings.autoBackupEnabled) return@withContext Result.success()

        val driveConnected = app.settings.isDriveConnected()
        WorkScheduler.runWithScheduleConditions(
            app = app,
            taskKey = WorkScheduler.TASK_BACKUP,
            taskTitle = "Автобэкап",
            retryWorkName = WorkScheduler.WORK_BACKUP_RETRY,
            requireCharging = app.settings.autoUpdateChargingOnly,
            requireNetwork = driveConnected,
            requireUnmetered = false,
            offsetMinutes = WorkScheduler.STAGGER_BACKUP_MINUTES,
            retryWorkerClass = BackupWorker::class.java
        ) {
            UpdateEngine.withCycleLock {
                val bm = BackupManager(app, app.db, app.settings)
                // On retry, only re-attempt Drive upload of the latest local ZIP instead of creating duplicate local backups
                if (runAttemptCount > 0) {
                    val latest = bm.listLocalBackups().firstOrNull()
                    if (latest != null && app.settings.isDriveConnected()) {
                        val up = GoogleDriveClient(app, app.settings)
                            .uploadBackupAndRotate(latest, app.settings.backupKeepCount)
                        return@withCycleLock if (up.isSuccess || runAttemptCount >= 2) Result.success() else Result.retry()
                    }
                    return@withCycleLock Result.success()
                }
                val res = bm.createBackup(uploadToDrive = true)
                val driveFailed = app.settings.isDriveConnected() && res.getOrNull()?.driveError != null
                if (res.isSuccess && !driveFailed) {
                    Result.success()
                } else if (runAttemptCount < 2) {
                    Result.retry()
                } else {
                    Result.failure()
                }
            }
        }
    }
}

object WorkScheduler {

    const val WORK_AUTO_UPDATE = "upreinst_auto_update"
    const val WORK_MANUAL_REVIEW = "upreinst_manual_review"
    const val WORK_BACKUP = "upreinst_backup"

    const val WORK_AUTO_UPDATE_RETRY = "upreinst_auto_update_retry"
    const val WORK_MANUAL_REVIEW_RETRY = "upreinst_manual_review_retry"
    const val WORK_BACKUP_RETRY = "upreinst_backup_retry"

    const val TASK_AUTO_UPDATE = "auto_update"
    const val TASK_MANUAL_REVIEW = "manual_review"
    const val TASK_BACKUP = "backup"

    const val GRACE_WINDOW_MS = 15L * 60_000L
    const val GRACE_CHECK_INTERVAL_MS = 5L * 60_000L
    const val DEFER_INTERVAL_MS = 24L * 60L * 60_000L
    const val MAX_DAILY_DEFERS = 3

    internal const val STAGGER_AUTO_MINUTES = 0
    internal const val STAGGER_MANUAL_MINUTES = 1
    internal const val STAGGER_BACKUP_MINUTES = 2

    /**
     * Pure calculation of the initial delay until the next occurrence of [dayOfWeek] (0 = any day,
     * 1..7 = Monday..Sunday) at [startHour]:[startMinute] plus optional [offsetMinutes] stagger.
     */
    fun computeInitialDelayMs(
        nowMs: Long,
        dayOfWeek: Int,
        startHour: Int,
        startMinute: Int,
        offsetMinutes: Int = 0,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long {
        val now = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val hour = startHour.coerceIn(0, 23)
        val minute = startMinute.coerceIn(0, 59)
        val dow = dayOfWeek.coerceIn(0, 7)

        var candidate: ZonedDateTime = now
            .withHour(hour)
            .withMinute(minute)
            .withSecond(0)
            .withNano(0)

        if (dow in 1..7) {
            val targetDow = DayOfWeek.of(dow)
            val daysAhead = (targetDow.value - candidate.dayOfWeek.value + 7) % 7
            candidate = candidate.plusDays(daysAhead.toLong())
            if (!candidate.isAfter(now)) {
                candidate = candidate.plusWeeks(1)
            }
        } else {
            if (!candidate.isAfter(now)) {
                candidate = candidate.plusDays(1)
            }
        }

        candidate = candidate.plusMinutes(offsetMinutes.toLong())
        return Duration.between(now, candidate).toMillis().coerceAtLeast(1_000L)
    }

    /**
     * Pure retry policy for unmet runtime conditions (charging / network / Wi-Fi):
     * 1) Wait within a 15-minute grace window (re-checking every 5 minutes via OneTimeWorkRequest).
     * 2) After 15 minutes still unmet, defer by 24 hours up to 3 times in a row.
     * 3) After the 3rd daily defer also fails, give up until the next periodic cycle and notify.
     */
    fun evaluateRetryDecision(
        nowMs: Long,
        graceStartedAtMs: Long,
        deferCount: Int,
        graceWindowMs: Long = GRACE_WINDOW_MS,
        checkIntervalMs: Long = GRACE_CHECK_INTERVAL_MS,
        deferIntervalMs: Long = DEFER_INTERVAL_MS,
        maxDefers: Int = MAX_DAILY_DEFERS,
        startHour: Int = 3,
        startMinute: Int = 0,
        offsetMinutes: Int = 0,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): RetryDecision {
        val effectiveStart = if (graceStartedAtMs > 0L) graceStartedAtMs else nowMs
        val elapsed = (nowMs - effectiveStart).coerceAtLeast(0L)
        if (elapsed < graceWindowMs) {
            val remaining = graceWindowMs - elapsed
            val delayMs = minOf(checkIntervalMs, remaining).coerceAtLeast(60_000L)
            return RetryDecision.WaitInGrace(delayMs = delayMs, graceStartedAtMs = effectiveStart)
        }
        return if (deferCount < maxDefers) {
            val nextDayDelay = if (elapsed < deferIntervalMs - 60L * 60_000L) {
                deferIntervalMs - elapsed
            } else {
                computeInitialDelayMs(
                    nowMs = nowMs,
                    dayOfWeek = 0,
                    startHour = startHour,
                    startMinute = startMinute,
                    offsetMinutes = offsetMinutes,
                    zoneId = zoneId
                )
            }
            RetryDecision.DeferDay(nextDeferCount = deferCount + 1, delayMs = nextDayDelay)
        } else {
            RetryDecision.GiveUp(deferLimit = maxDefers)
        }
    }

    fun isCharging(context: Context): Boolean {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return false
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        return status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged != 0
    }

    fun isNetworkConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun isUnmeteredNetwork(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun checkMissingConditions(
        context: Context,
        requireCharging: Boolean,
        requireNetwork: Boolean,
        requireUnmetered: Boolean
    ): List<String> {
        val missing = mutableListOf<String>()
        if (requireCharging && !isCharging(context)) {
            missing.add("нет зарядки")
        }
        if (requireUnmetered) {
            if (!isUnmeteredNetwork(context)) {
                missing.add(if (isNetworkConnected(context)) "нет Wi-Fi" else "нет сети/Wi-Fi")
            }
        } else if (requireNetwork && !isNetworkConnected(context)) {
            missing.add("нет сети")
        }
        return missing
    }

    suspend fun runWithScheduleConditions(
        app: UpReInstApp,
        taskKey: String,
        taskTitle: String,
        retryWorkName: String,
        requireCharging: Boolean,
        requireNetwork: Boolean,
        requireUnmetered: Boolean,
        offsetMinutes: Int = 0,
        retryWorkerClass: Class<out ListenableWorker>,
        action: suspend () -> ListenableWorker.Result
    ): ListenableWorker.Result {
        val missing = checkMissingConditions(app, requireCharging, requireNetwork, requireUnmetered)
        if (missing.isEmpty()) {
            app.settings.clearRetryState(taskKey)
            WorkManager.getInstance(app).cancelUniqueWork(retryWorkName)
            return action()
        }

        val now = System.currentTimeMillis()
        val reason = missing.joinToString(", ")
        val decision = evaluateRetryDecision(
            nowMs = now,
            graceStartedAtMs = app.settings.getGraceStartedAtMs(taskKey),
            deferCount = app.settings.getDeferCount(taskKey),
            startHour = app.settings.autoUpdateStartHour,
            startMinute = app.settings.autoUpdateStartMinute,
            offsetMinutes = offsetMinutes
        )
        val wm = WorkManager.getInstance(app)
        when (decision) {
            is RetryDecision.WaitInGrace -> {
                app.settings.setGraceStartedAtMs(taskKey, decision.graceStartedAtMs)
                val req = androidx.work.OneTimeWorkRequest.Builder(retryWorkerClass)
                    .setInitialDelay(decision.delayMs, TimeUnit.MILLISECONDS)
                    .build()
                wm.enqueueUniqueWork(retryWorkName, ExistingWorkPolicy.REPLACE, req)
                val mins = (decision.delayMs / 60_000L).coerceAtLeast(1L)
                AppLog.log("Schedule", "$taskTitle: условия не выполнены ($reason), повтор через $mins мин")
            }
            is RetryDecision.DeferDay -> {
                app.settings.setGraceStartedAtMs(taskKey, 0L)
                app.settings.setDeferCount(taskKey, decision.nextDeferCount)
                val req = androidx.work.OneTimeWorkRequest.Builder(retryWorkerClass)
                    .setInitialDelay(decision.delayMs, TimeUnit.MILLISECONDS)
                    .build()
                wm.enqueueUniqueWork(retryWorkName, ExistingWorkPolicy.REPLACE, req)
                val hours = decision.delayMs / 3_600_000L
                val mins = (decision.delayMs % 3_600_000L) / 60_000L
                AppLog.warn(
                    "Schedule",
                    "$taskTitle: условия не выполнены ($reason) спустя 15 мин, отложено на ${hours}ч ${mins}м (попытка ${decision.nextDeferCount}/$MAX_DAILY_DEFERS)"
                )
            }
            is RetryDecision.GiveUp -> {
                app.settings.clearRetryState(taskKey)
                wm.cancelUniqueWork(retryWorkName)
                AppLog.warn(
                    "Schedule",
                    "$taskTitle: пропущено после ${decision.deferLimit} суточных переносов ($reason)"
                )
                Notifier.notifyScheduleSkipped(app, taskKey, taskTitle, reason, decision.deferLimit)
            }
        }
        return ListenableWorker.Result.success()
    }

    /**
     * Schedules background periodic tasks using pure WorkManager WITHOUT blocking constraints,
     * so jobs wake up at the scheduled time and enforce charging/network conditions via the
     * 15-minute grace window + 3x24h defer policy instead of firing later when the user wakes up.
     * Signatures are tracked independently per task so e.g. connecting Drive only resets BackupWorker.
     */
    fun scheduleAll(context: Context, settings: SettingsStore, forceReschedule: Boolean = false) {
        val wm = WorkManager.getInstance(context)
        val nowMs = System.currentTimeMillis()
        var anyChanged = false

        // 1. AutoUpdate
        val autoSig = settings.autoUpdateScheduleSignature()
        val autoChanged = forceReschedule || autoSig != settings.getTaskScheduleSignature(TASK_AUTO_UPDATE)
        if (autoChanged) {
            anyChanged = true
            wm.cancelUniqueWork(WORK_AUTO_UPDATE_RETRY)
            settings.clearRetryState(TASK_AUTO_UPDATE)
            settings.setTaskScheduleSignature(TASK_AUTO_UPDATE, autoSig)
        }
        if (settings.autoUpdateEnabled) {
            val intervalDays = settings.autoUpdateIntervalWeeks.toLong() * 7L
            val initialDelay = computeInitialDelayMs(
                nowMs = nowMs,
                dayOfWeek = settings.autoUpdateDayOfWeek,
                startHour = settings.autoUpdateStartHour,
                startMinute = settings.autoUpdateStartMinute,
                offsetMinutes = STAGGER_AUTO_MINUTES
            )
            val req = PeriodicWorkRequestBuilder<AutoUpdateWorker>(intervalDays, TimeUnit.DAYS)
                .setInitialDelay(initialDelay, TimeUnit.MILLISECONDS)
                .build()
            val policy = if (autoChanged) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP
            wm.enqueueUniquePeriodicWork(WORK_AUTO_UPDATE, policy, req)
        } else {
            wm.cancelUniqueWork(WORK_AUTO_UPDATE)
            wm.cancelUniqueWork(WORK_AUTO_UPDATE_RETRY)
            settings.clearRetryState(TASK_AUTO_UPDATE)
        }

        // 2. ManualReview
        val manualSig = settings.manualReviewScheduleSignature()
        val manualChanged = forceReschedule || manualSig != settings.getTaskScheduleSignature(TASK_MANUAL_REVIEW)
        if (manualChanged) {
            anyChanged = true
            wm.cancelUniqueWork(WORK_MANUAL_REVIEW_RETRY)
            settings.clearRetryState(TASK_MANUAL_REVIEW)
            settings.setTaskScheduleSignature(TASK_MANUAL_REVIEW, manualSig)
        }
        if (settings.manualReviewNotifyEnabled) {
            val intervalDays = settings.manualReviewIntervalWeeks.toLong() * 7L
            val initialDelay = computeInitialDelayMs(
                nowMs = nowMs,
                dayOfWeek = settings.autoUpdateDayOfWeek,
                startHour = settings.autoUpdateStartHour,
                startMinute = settings.autoUpdateStartMinute,
                offsetMinutes = STAGGER_MANUAL_MINUTES
            )
            val req = PeriodicWorkRequestBuilder<ManualReviewWorker>(intervalDays, TimeUnit.DAYS)
                .setInitialDelay(initialDelay, TimeUnit.MILLISECONDS)
                .build()
            val policy = if (manualChanged) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP
            wm.enqueueUniquePeriodicWork(WORK_MANUAL_REVIEW, policy, req)
        } else {
            wm.cancelUniqueWork(WORK_MANUAL_REVIEW)
            wm.cancelUniqueWork(WORK_MANUAL_REVIEW_RETRY)
            settings.clearRetryState(TASK_MANUAL_REVIEW)
        }

        // 3. Backup
        val backupSig = settings.backupScheduleSignature()
        val backupChanged = forceReschedule || backupSig != settings.getTaskScheduleSignature(TASK_BACKUP)
        if (backupChanged) {
            anyChanged = true
            wm.cancelUniqueWork(WORK_BACKUP_RETRY)
            settings.clearRetryState(TASK_BACKUP)
            settings.setTaskScheduleSignature(TASK_BACKUP, backupSig)
        }
        if (settings.autoBackupEnabled) {
            val intervalDays = settings.backupIntervalWeeks.toLong() * 7L
            val initialDelay = computeInitialDelayMs(
                nowMs = nowMs,
                dayOfWeek = settings.autoUpdateDayOfWeek,
                startHour = settings.autoUpdateStartHour,
                startMinute = settings.autoUpdateStartMinute,
                offsetMinutes = STAGGER_BACKUP_MINUTES
            )
            val req = PeriodicWorkRequestBuilder<BackupWorker>(intervalDays, TimeUnit.DAYS)
                .setInitialDelay(initialDelay, TimeUnit.MILLISECONDS)
                .build()
            val policy = if (backupChanged) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP
            wm.enqueueUniquePeriodicWork(WORK_BACKUP, policy, req)
        } else {
            wm.cancelUniqueWork(WORK_BACKUP)
            wm.cancelUniqueWork(WORK_BACKUP_RETRY)
            settings.clearRetryState(TASK_BACKUP)
        }

        if (anyChanged) {
            AppLog.log(
                "Schedule",
                "Updated: auto=${if (settings.autoUpdateEnabled) "${settings.autoUpdateIntervalWeeks}w" else "off"}, " +
                    "manual=${if (settings.manualReviewNotifyEnabled) "${settings.manualReviewIntervalWeeks}w" else "off"}, " +
                    "backup=${if (settings.autoBackupEnabled) "${settings.backupIntervalWeeks}w" else "off"}, " +
                    "dow=${settings.autoUpdateDayOfWeek}, " +
                    "time=${"%02d:%02d".format(settings.autoUpdateStartHour, settings.autoUpdateStartMinute)}, " +
                    "wifi=${settings.wifiOnlyAutoUpdate}, charging=${settings.autoUpdateChargingOnly}"
            )
        }
    }

    fun dayOfWeekLabel(dow: Int): String = when (dow) {
        1 -> "Пн"
        2 -> "Вт"
        3 -> "Ср"
        4 -> "Чт"
        5 -> "Пт"
        6 -> "Сб"
        7 -> "Вс"
        else -> "Любой день"
    }
}
