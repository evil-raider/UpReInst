package ru.evilraider.upreinst.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.launch
import ru.evilraider.upreinst.UpReInstApp

class QueueActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? UpReInstApp ?: return
        val action = intent.action ?: return
        val pending = goAsync()
        app.appScope.launch {
            try {
                when (action) {
                    ACTION_PAUSE -> app.queueManager.pauseQueue()
                    ACTION_RESUME -> app.queueManager.resumeQueue()
                    ACTION_NEXT -> app.queueManager.advanceToNext()
                    ACTION_STOP -> app.queueManager.stopQueue()
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_PAUSE = "ru.evilraider.upreinst.ACTION_QUEUE_PAUSE"
        const val ACTION_RESUME = "ru.evilraider.upreinst.ACTION_QUEUE_RESUME"
        const val ACTION_NEXT = "ru.evilraider.upreinst.ACTION_QUEUE_NEXT"
        const val ACTION_STOP = "ru.evilraider.upreinst.ACTION_QUEUE_STOP"
    }
}
