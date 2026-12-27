package ru.evilraider.upreinst.queue

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.launch
import ru.evilraider.upreinst.R
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.receiver.QueueActionReceiver
import ru.evilraider.upreinst.ui.MainActivity
import ru.evilraider.upreinst.util.Notifier

/**
 * Foreground service displaying a compact draggable floating "Пауза / Далее / Стоп" pill over all apps
 * while an interactive reinstall queue is active.
 */
class FloatingPauseService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var statusText: TextView? = null
    private var pauseBtn: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as UpReInstApp
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0
        val state = app.db.queueFlow.value
        if (!state.active) {
            val placeholder = NotificationCompat.Builder(this, Notifier.CH_QUEUE)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Конвейер завершён")
                .build()
            runCatching { ServiceCompat.startForeground(this, Notifier.ID_QUEUE_FG, placeholder, fgsType) }
            removeOverlay()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val idx = (state.currentIndex + 1).coerceAtMost(state.itemIds.size)
        val total = state.itemIds.size
        val title = if (state.paused) "Конвейер на паузе ($idx/$total)" else "Конвейер: $idx/$total"
        val currentName = state.currentItemId?.let { id ->
            app.db.recordsFlow.value.firstOrNull { it.id == id }?.displayName
        }.orEmpty()

        val openPi = PendingIntent.getActivity(
            this, 20,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val toggleAction = if (state.paused) QueueActionReceiver.ACTION_RESUME else QueueActionReceiver.ACTION_PAUSE
        val togglePi = PendingIntent.getBroadcast(
            this, 21,
            Intent(this, QueueActionReceiver::class.java).apply { action = toggleAction },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getBroadcast(
            this, 22,
            Intent(this, QueueActionReceiver::class.java).apply { action = QueueActionReceiver.ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, Notifier.CH_QUEUE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(currentName.ifBlank { "Нажми, чтобы открыть UpReInst" })
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(0, if (state.paused) "Продолжить" else "Пауза", togglePi)
            .addAction(0, "Стоп", stopPi)
            .build()
        ServiceCompat.startForeground(this, Notifier.ID_QUEUE_FG, notif, fgsType)

        if (Settings.canDrawOverlays(this)) {
            showOrUpdateOverlay(idx, total, state.paused)
        } else {
            removeOverlay()
        }
        return START_STICKY
    }

    private fun showOrUpdateOverlay(idx: Int, total: Int, paused: Boolean) {
        if (overlayView == null) {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            val density = resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()

            val container = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply {
                    setColor(0xE6132A23.toInt())
                    cornerRadius = dp(20).toFloat()
                    setStroke(dp(1), 0xFF1E8E63.toInt())
                }
                elevation = dp(6).toFloat()
            }

            val counter = TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 11.5f
                setPadding(0, 0, dp(8), 0)
            }
            val btnPause = TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 12f
                setPadding(dp(9), dp(4), dp(9), dp(4))
                background = GradientDrawable().apply {
                    setColor(0xFF1E8E63.toInt())
                    cornerRadius = dp(12).toFloat()
                }
                setOnClickListener {
                    val app = application as UpReInstApp
                    val st = app.db.queueFlow.value
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        if (st.paused) app.queueManager.resumeQueue() else app.queueManager.pauseQueue()
                    }
                }
            }
            val btnStop = TextView(this).apply {
                text = "✕"
                setTextColor(0xFFFCA5A5.toInt())
                textSize = 13f
                setPadding(dp(9), dp(2), dp(4), dp(2))
                setOnClickListener {
                    val app = application as UpReInstApp
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        app.queueManager.stopQueue()
                    }
                }
            }

            container.addView(counter)
            container.addView(btnPause)
            container.addView(btnStop)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = dp(12)
                y = dp(120)
            }

            // Allow dragging the floating pause pill anywhere
            var startX = 0
            var startY = 0
            var touchX = 0f
            var touchY = 0f
            container.setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x
                        startY = params.y
                        touchX = ev.rawX
                        touchY = ev.rawY
                        false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (touchX - ev.rawX).toInt()
                        val dy = (ev.rawY - touchY).toInt()
                        params.x = startX + dx
                        params.y = startY + dy
                        runCatching { windowManager?.updateViewLayout(container, params) }
                        true
                    }
                    else -> false
                }
            }

            runCatching {
                windowManager?.addView(container, params)
                overlayView = container
                statusText = counter
                pauseBtn = btnPause
            }
        }

        statusText?.text = "$idx/$total"
        pauseBtn?.text = if (paused) "▶" else "⏸ Пауза"
        (pauseBtn?.background as? GradientDrawable)?.setColor(
            if (paused) 0xFFD97706.toInt() else 0xFF1E8E63.toInt()
        )
    }

    private fun removeOverlay() {
        overlayView?.let { v ->
            runCatching { windowManager?.removeView(v) }
        }
        overlayView = null
        statusText = null
        pauseBtn = null
    }

    override fun onDestroy() {
        removeOverlay()
        super.onDestroy()
    }

    companion object {
        const val ACTION_SYNC = "ru.evilraider.upreinst.OVERLAY_SYNC"
    }
}
