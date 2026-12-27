package ru.evilraider.upreinst.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.launch
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.work.WorkScheduler

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            val app = context.applicationContext as? UpReInstApp ?: return
            val pending = goAsync()
            app.appScope.launch {
                try {
                    WorkScheduler.scheduleAll(app, app.settings)
                    // Keep paused or active reinstall queue alive across device reboots without crashing on Android 15 FGS limits
                    runCatching { app.queueManager.ensureOverlaySynced() }
                } finally {
                    pending.finish()
                }
            }
        }
    }
}
