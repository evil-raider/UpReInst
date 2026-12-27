package ru.evilraider.upreinst

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ru.evilraider.upreinst.data.AppDatabase
import ru.evilraider.upreinst.data.SettingsStore
import ru.evilraider.upreinst.queue.QueueManager
import ru.evilraider.upreinst.util.AppLog
import ru.evilraider.upreinst.util.Notifier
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

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        AppLog.init(this, settings.detailedLoggingEnabled)
        ru.evilraider.upreinst.net.SourceClients.proxySettingsProvider = { settings }
        db = AppDatabase(this).also { it.attachSettings(settings) }
        queueManager = QueueManager(this, db)
        Notifier.createChannels(this)
        registerPackageReceiver()
        WorkScheduler.scheduleAll(this, settings)
        appScope.launch {
            db.warmUp(settings)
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
}
