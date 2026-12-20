package ru.evilraider.upreinst.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import ru.evilraider.upreinst.R
import ru.evilraider.upreinst.ui.MainActivity

object Notifier {

    const val CH_AUTO_ERRORS = "auto_update_errors"
    const val CH_MANUAL_REVIEW = "manual_review"
    const val CH_QUEUE = "reinstall_queue"

    private const val ID_AUTO_ERR = 1001
    private const val ID_MANUAL = 1002
    const val ID_QUEUE_FG = 1003

    fun createChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CH_AUTO_ERRORS,
                "Сбои автообновления",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Только если сломалось то, что должно обновляться автоматически" }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CH_MANUAL_REVIEW,
                "Ручная ревизия софта",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Сводное уведомление о пунктах, требующих ручного внимания" }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CH_QUEUE,
                "Очередь переустановки",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Кнопка паузы конвейера переустановки" }
        )
    }

    fun notifyAutoUpdateFailures(context: Context, failures: List<Pair<String, String>>) {
        if (failures.isEmpty()) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_OPEN_FILTER, "MANUAL")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            context, 10, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = failures.take(4).joinToString("; ") { "${it.first}: ${it.second}" }
        val notif = NotificationCompat.Builder(context, CH_AUTO_ERRORS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Сбой автообновления (${failures.size})")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(failures.joinToString("\n") { "• ${it.first}: ${it.second}" }))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(ID_AUTO_ERR, notif)
    }

    fun notifyManualReview(context: Context, count: Int, preview: List<String>) {
        if (count <= 0) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_OPEN_FILTER, "MANUAL")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            context, 11, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val body = preview.take(6).joinToString("\n") { "• $it" } +
            if (count > 6) "\n…и ещё ${count - 6}" else ""
        val notif = NotificationCompat.Builder(context, CH_MANUAL_REVIEW)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Нужно внимание вручную: $count")
            .setContentText(preview.take(3).joinToString(", "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(ID_MANUAL, notif)
    }
}
