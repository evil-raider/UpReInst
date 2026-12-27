package ru.evilraider.upreinst.queue

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.ContextCompat
import ru.evilraider.upreinst.data.AppDatabase
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.QueueMode
import ru.evilraider.upreinst.data.QueueState
import ru.evilraider.upreinst.util.AppLog
import ru.evilraider.upreinst.util.LinkLauncher

class QueueManager(
    private val context: Context,
    private val db: AppDatabase
) {

    fun startQueue(records: List<AppRecord>, mode: QueueMode): Boolean {
        val openable = records.filter { it.effectiveOpenUrl().isNotBlank() }
        if (openable.isEmpty()) return false
        val state = QueueState(
            active = true,
            paused = false,
            itemIds = openable.map { it.id },
            currentIndex = 0,
            awaitingReturn = false,
            startedAtEpochMs = System.currentTimeMillis(),
            mode = mode
        )
        db.saveQueueState(state)
        AppLog.log("Queue", "Started ${openable.size} items ($mode)")
        startOverlayService()
        openCurrentItem()
        return true
    }

    fun openCurrentItem(): Boolean {
        var state = db.getQueueState()
        while (state.active && !state.paused) {
            val id = state.currentItemId ?: run {
                stopQueue()
                return false
            }
            val rec = db.getById(id)
            if (rec != null) {
                db.saveQueueState(state.copy(awaitingReturn = true))
                val res = LinkLauncher.openRecord(context, rec)
                if (res.isSuccess) {
                    updateOverlayService()
                    return true
                }
                AppLog.log("Queue", "Failed to open ${rec.displayName}: ${res.exceptionOrNull()?.message}")
            }
            val nextIdx = state.currentIndex + 1
            if (nextIdx >= state.itemIds.size) {
                stopQueue()
                return false
            }
            state = state.copy(currentIndex = nextIdx, awaitingReturn = false)
            db.saveQueueState(state)
        }
        return false
    }

    fun advanceToNext(): Boolean {
        val state = db.getQueueState()
        if (!state.active) return false
        val nextIdx = state.currentIndex + 1
        if (nextIdx >= state.itemIds.size) {
            stopQueue()
            return false
        }
        val updated = state.copy(currentIndex = nextIdx, awaitingReturn = false)
        db.saveQueueState(updated)
        updateOverlayService()
        return if (!updated.paused) openCurrentItem() else true
    }

    fun pauseQueue() {
        val state = db.getQueueState()
        if (!state.active) return
        db.saveQueueState(state.copy(paused = true, awaitingReturn = false))
        AppLog.log("Queue", "Paused permanently at ${state.currentIndex + 1}/${state.itemIds.size}")
        updateOverlayService()
    }

    fun resumeQueue() {
        val state = db.getQueueState()
        if (!state.active) return
        db.saveQueueState(state.copy(paused = false, awaitingReturn = false))
        AppLog.log("Queue", "Resumed at ${state.currentIndex + 1}/${state.itemIds.size}")
        startOverlayService()
        openCurrentItem()
    }

    fun stopQueue() {
        db.saveQueueState(QueueState())
        AppLog.log("Queue", "Stopped")
        stopOverlayService()
    }

    fun ensureOverlaySynced() {
        val state = db.getQueueState()
        if (state.active) {
            startOverlayService()
        } else {
            stopOverlayService()
        }
    }

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    private fun startOverlayService() {
        val intent = Intent(context, FloatingPauseService::class.java).apply {
            action = FloatingPauseService.ACTION_SYNC
        }
        runCatching { ContextCompat.startForegroundService(context, intent) }
            .onFailure { AppLog.log("Queue", "Overlay start failed: ${it.message}") }
    }

    private fun updateOverlayService() {
        startOverlayService()
    }

    private fun stopOverlayService() {
        runCatching { context.stopService(Intent(context, FloatingPauseService::class.java)) }
    }
}
