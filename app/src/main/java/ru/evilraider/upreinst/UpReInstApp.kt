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

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var settings: SettingsStore
        private set

    lateinit var db: AppDatabase
        private set

    lateinit var queueManager: QueueManager
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        AppLog.init(this, settings.detailedLoggingEnabled)
        ru.evilraider.upreinst.net.SourceClients.proxySettingsProvider = { settings }
        db = AppDatabase(this)
        queueManager = QueueManager(this, db)
        Notifier.createChannels(this)
        WorkScheduler.scheduleAll(this, settings)
        appScope.launch {
            db.warmUp(settings)
        }
    }
}
