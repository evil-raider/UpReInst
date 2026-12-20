package ru.evilraider.upreinst

import android.app.Application
import ru.evilraider.upreinst.data.AppDatabase
import ru.evilraider.upreinst.data.SettingsStore
import ru.evilraider.upreinst.queue.QueueManager
import ru.evilraider.upreinst.util.Notifier
import ru.evilraider.upreinst.work.WorkScheduler

class UpReInstApp : Application() {

    lateinit var settings: SettingsStore
        private set

    lateinit var db: AppDatabase
        private set

    lateinit var queueManager: QueueManager
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        db = AppDatabase(this)
        db.warmUp(settings)
        queueManager = QueueManager(this, db)
        Notifier.createChannels(this)
        WorkScheduler.scheduleAll(this, settings)
    }
}
