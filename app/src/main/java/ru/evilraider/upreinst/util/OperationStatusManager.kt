package ru.evilraider.upreinst.util

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.format.DateTimeFormatter

data class OperationUiState(
    val isRunning: Boolean = false,
    val opKey: String = "",
    val headline: String = "Готово к работе",
    val done: Int = 0,
    val total: Int = 0,
    val hasError: Boolean = false,
    val lines: List<String> = emptyList()
)

data class OperationOutcome(
    val headline: String,
    val hasError: Boolean = false
)

class ProgressReporter(
    private val context: Context,
    private val opKey: String,
    private val showNotification: Boolean,
    private val notifTitle: String
) {
    fun update(headline: String, done: Int = 0, total: Int = 0, logLine: String? = null) {
        OperationStatusManager.updateProgress(opKey, headline, done, total, logLine)
        if (showNotification) {
            runCatching {
                Notifier.showOperationProgress(context, notifTitle, headline, done, total)
            }
        }
    }

    fun log(message: String) {
        OperationStatusManager.appendLine(message)
    }
}

/**
 * Centralized live operation state and 10-line rolling log buffer shared across MainActivity,
 * AppsFragment, SettingsFragment, RecordEditorSheet, and SourceCaptureActivity.
 */
object OperationStatusManager {

    const val MAX_LINES = 10
    private val timeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

    private val _state = MutableStateFlow(OperationUiState())
    val state: StateFlow<OperationUiState> = _state.asStateFlow()

    @Volatile
    var lastAutoRefreshAtMs: Long = 0L

    fun appendLine(rawMessage: String) {
        val clean = rawMessage.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
        if (clean.isBlank()) return
        val stamped = "${LocalTime.now().format(timeFmt)}  $clean"
        _state.update { cur ->
            val nextLines = (cur.lines + stamped).takeLast(MAX_LINES)
            cur.copy(lines = nextLines)
        }
    }

    fun onAppLogEvent(level: String, tag: String, message: String) {
        if (level == "D") return
        if (tag == "Net" && message.contains("Direct failed", ignoreCase = true)) return
        if (tag == "App") return
        val short = message.lineSequence().firstOrNull().orEmpty().trim().take(120)
        if (short.isBlank()) return
        val prefix = when {
            level == "E" -> "✕ "
            level == "W" -> "! "
            else -> ""
        }
        val label = when (tag) {
            "Root" -> "Root"
            "Download" -> "Загрузка"
            "Drive" -> "Диск"
            "Backup" -> "Бэкап"
            "Rules" -> "Правила"
            "Sync" -> "Синхр."
            "CheckAll" -> "Проверка"
            "AutoUpdate" -> "Автообн."
            "PkgEvent" -> "Пакет"
            "SigCheck" -> "Подпись"
            "RuStore" -> "RuStore"
            "GPlay" -> "GPlay"
            else -> tag
        }
        appendLine("$prefix[$label] $short")
    }

    fun postInfo(message: String, isError: Boolean = false) {
        val clean = message.replace('\n', ' ').trim()
        if (clean.isBlank()) return
        val stamped = "${LocalTime.now().format(timeFmt)}  $clean"
        _state.update { cur ->
            cur.copy(
                headline = clean,
                hasError = isError,
                lines = (cur.lines + stamped).takeLast(MAX_LINES)
            )
        }
    }

    internal fun updateProgress(opKey: String, headline: String, done: Int, total: Int, logLine: String?) {
        val cleanHeadline = headline.replace('\n', ' ').trim()
        _state.update { cur ->
            val nextLines = if (!logLine.isNullOrBlank()) {
                val stamped = "${LocalTime.now().format(timeFmt)}  ${logLine.replace('\n', ' ').trim()}"
                (cur.lines + stamped).takeLast(MAX_LINES)
            } else cur.lines
            cur.copy(
                isRunning = true,
                opKey = opKey,
                headline = cleanHeadline,
                done = done,
                total = total,
                hasError = false,
                lines = nextLines
            )
        }
    }

    suspend fun runOperation(
        context: Context,
        opKey: String,
        startHeadline: String,
        notifTitle: String = "UpReInst",
        showNotification: Boolean = true,
        acquireWakeLock: Boolean = true,
        block: suspend (ProgressReporter) -> OperationOutcome
    ): OperationOutcome {
        val appContext = context.applicationContext
        val wakeLock = if (acquireWakeLock) {
            runCatching {
                val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UpReInst:OpWakeLock").apply {
                    setReferenceCounted(false)
                    acquire(15L * 60L * 1000L)
                }
            }.getOrNull()
        } else null

        val reporter = ProgressReporter(appContext, opKey, showNotification, notifTitle)
        reporter.update(startHeadline, done = 0, total = 0, logLine = startHeadline)

        val outcome = try {
            block(reporter)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            OperationOutcome(
                headline = "Ошибка: ${t.message ?: t.javaClass.simpleName}",
                hasError = true
            )
        } finally {
            if (showNotification) {
                runCatching { Notifier.cancelOperationProgress(appContext) }
            }
            wakeLock?.let { wl ->
                runCatching { if (wl.isHeld) wl.release() }
            }
        }

        val cleanFinal = outcome.headline.replace('\n', ' ').trim()
        val stamped = "${LocalTime.now().format(timeFmt)}  $cleanFinal"
        _state.update { cur ->
            cur.copy(
                isRunning = false,
                opKey = "",
                headline = cleanFinal,
                done = 0,
                total = 0,
                hasError = outcome.hasError,
                lines = (cur.lines + stamped).takeLast(MAX_LINES)
            )
        }
        return outcome
    }
}
