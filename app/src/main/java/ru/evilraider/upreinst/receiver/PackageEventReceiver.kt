package ru.evilraider.upreinst.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.sync.DeviceSyncManager

class PackageEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pkg = intent.data?.schemeSpecificPart ?: return
        val app = context.applicationContext as? UpReInstApp ?: return
        val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
        if (intent.action == Intent.ACTION_PACKAGE_ADDED && replacing) return
        val pending = goAsync()
        app.appScope.launch {
            try {
                val sync = DeviceSyncManager(app, app.db)
                when (intent.action) {
                    Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED -> {
                        sync.handleSinglePackageAdded(pkg)
                    }
                    Intent.ACTION_PACKAGE_REMOVED -> {
                        if (!replacing) sync.handleSinglePackageRemoved(pkg)
                    }
                }
            } catch (e: Throwable) {
                ru.evilraider.upreinst.util.AppLog.error("PkgEvent", "Error handling ${intent.action} for $pkg", e)
            } finally {
                pending.finish()
            }
        }
    }
}
