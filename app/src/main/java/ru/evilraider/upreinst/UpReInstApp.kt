package ru.evilraider.upreinst

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ru.evilraider.upreinst.data.AppDatabase
import ru.evilraider.upreinst.data.SettingsStore
import ru.evilraider.upreinst.net.UpdateEngine
import ru.evilraider.upreinst.queue.QueueManager
import ru.evilraider.upreinst.root.RootShell
import ru.evilraider.upreinst.sync.DeviceSyncManager
import ru.evilraider.upreinst.util.AppLog
import ru.evilraider.upreinst.util.Notifier
import ru.evilraider.upreinst.util.OperationOutcome
import ru.evilraider.upreinst.util.OperationStatusManager
import ru.evilraider.upreinst.work.WorkScheduler

class UpReInstApp : Application() {

    internal val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var settings: SettingsStore
        private set

    lateinit var db: AppDatabase
        private set

    lateinit var queueManager: QueueManager
        private set

    private val packageReceiver = ru.evilraider.upreinst.receiver.PackageEventReceiver()
    private var startedActivityCount = 0
    private var isChangingConfigurations = false
    private var warmUpJob: kotlinx.coroutines.Job? = null

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        OperationStatusManager.lastAutoRefreshAtMs = settings.lastAutoRefreshEpochMs
        AppLog.init(this, settings.detailedLoggingEnabled)
        ru.evilraider.upreinst.net.SourceClients.proxySettingsProvider = { settings }
        db = AppDatabase(this).also { it.attachSettings(settings) }
        queueManager = QueueManager(this, db)
        Notifier.createChannels(this)
        registerPackageReceiver()
        registerForegroundTracker()
        WorkScheduler.scheduleAll(this, settings)
        warmUpJob = appScope.launch {
            db.warmUp(settings)
        }
    }

    private fun registerForegroundTracker() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {
                val wasBackground = startedActivityCount == 0 && !isChangingConfigurations
                startedActivityCount++
                isChangingConfigurations = false
                if (wasBackground) {
                    triggerAutoRefreshOnOpenIfNeeded()
                }
            }
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {
                isChangingConfigurations = activity.isChangingConfigurations
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    fun recordAutoRefreshTimestamp(epochMs: Long = System.currentTimeMillis()) {
        settings.lastAutoRefreshEpochMs = epochMs
        OperationStatusManager.lastAutoRefreshAtMs = epochMs
    }

    fun triggerAutoRefreshOnOpenIfNeeded(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val lastRefreshMs = maxOf(settings.lastAutoRefreshEpochMs, OperationStatusManager.lastAutoRefreshAtMs)
        if (!force && !shouldTriggerAutoRefresh(now, lastRefreshMs)) return
        if (OperationStatusManager.state.value.isRunning) return
        val q = db.queueFlow.value
        if (q.active && !q.paused && q.awaitingReturn) return

        recordAutoRefreshTimestamp(now)
        appScope.launch {
            warmUpJob?.join()
            OperationStatusManager.runOperation(
                context = this@UpReInstApp,
                opKey = "auto_open_refresh",
                startHeadline = "Обновление данных…",
                notifTitle = "UpReInst: проверка обновлений",
                showNotification = true,
                acquireWakeLock = false
            ) { reporter ->
                UpdateEngine.withCycleLock {
                    reporter.update("Проверка Root и синхронизация…")
                    RootShell.isRootAvailable(useCache = false)
                    val sync = DeviceSyncManager(this@UpReInstApp, db).syncAll()
                    reporter.log("Синхронизация: +${sync.addedApps} новых, ${sync.updatedApps} обн., KSU ${sync.syncedModules}")
                    val all = UpdateEngine(this@UpReInstApp, db, settings).checkAll { done, total ->
                        reporter.update("Проверка версий: $done / $total…", done, total)
                    }
                    val active = all.filterNot { it.isExcluded }
                    val ready = active.count { it.hasAutoUpdateReady }
                    val manual = active.count { it.shouldAppearInManualQueue() && it.lastError.isBlank() }
                    val errs = active.count { it.lastError.isNotBlank() }
                    recordAutoRefreshTimestamp()
                    OperationOutcome(
                        headline = "Проверено: ${all.size} • Обнова: $ready • Проверь: $manual • Сбоев: $errs",
                        hasError = errs > 0
                    )
                }
            }
        }
    }

    private fun registerPackageReceiver() {
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_PACKAGE_ADDED)
            addAction(android.content.Intent.ACTION_PACKAGE_REPLACED)
            addAction(android.content.Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                packageReceiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED
            )
        }
    }

    companion object {
        const val AUTO_REFRESH_MIN_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L

        internal fun shouldTriggerAutoRefresh(
            nowMs: Long,
            lastRefreshMs: Long,
            minIntervalMs: Long = AUTO_REFRESH_MIN_INTERVAL_MS
        ): Boolean {
            if (lastRefreshMs <= 0L) return true
            val elapsed = nowMs - lastRefreshMs
            if (elapsed < 0L) return true
            return elapsed >= minIntervalMs
        }
    }
}
