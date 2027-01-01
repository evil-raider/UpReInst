package ru.evilraider.upreinst.util

import android.content.Context
import android.os.Build
import ru.evilraider.upreinst.BuildConfig
import ru.evilraider.upreinst.data.SettingsStore
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Persistent rotating logger with optional verbose (debug) mode, 90-day (3-month) retention,
 * and total size cap rotation.
 * Writes daily files to `filesDir/logs/upreinst_yyyy-MM-dd.log` and exports a ZIP bundle for sharing.
 */
object AppLog {
    private const val MAX_MEMORY_LINES = 1500
    internal const val RETENTION_DAYS = 90L
    private const val MAX_SINGLE_FILE_BYTES = 8L * 1024L * 1024L // 8 MB safety cap per day
    internal const val MAX_TOTAL_LOG_BYTES = 32L * 1024L * 1024L // 32 MB total rotation cap

    private val fileLineFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val memLineFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss")
    private val dayFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    private val lines = ArrayDeque<String>(MAX_MEMORY_LINES + 16)
    private val memLock = Any()
    private val fileLock = Any()
    private val ioExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "UpReInst-AppLog").apply { isDaemon = true }
    }

    @Volatile
    private var logDir: File? = null

    @Volatile
    var detailedEnabled: Boolean = true

    fun init(context: Context, detailed: Boolean) {
        detailedEnabled = detailed
        val dir = File(context.applicationContext.filesDir, "logs")
        logDir = dir
        ioExecutor.execute {
            runCatching { dir.mkdirs() }
            pruneOldLogs()
        }
        log("App", "Started UpReInst v${BuildConfig.VERSION_NAME} (detailedLog=$detailed, sdk=${Build.VERSION.SDK_INT})")
    }

    fun log(tag: String, message: String) {
        append(level = "I", tag = tag, message = message, forceFile = true)
    }

    fun debug(tag: String, message: String) {
        if (!detailedEnabled) return
        append(level = "D", tag = tag, message = message, forceFile = true)
    }

    fun warn(tag: String, message: String) {
        append(level = "W", tag = tag, message = message, forceFile = true)
    }

    fun error(tag: String, message: String, tr: Throwable? = null) {
        val full = if (tr != null) {
            "$message | ${tr.javaClass.simpleName}: ${tr.message}\n${tr.stackTraceToString().take(2000)}"
        } else {
            message
        }
        append(level = "E", tag = tag, message = full, forceFile = true)
    }

    private fun append(level: String, tag: String, message: String, forceFile: Boolean) {
        val now = LocalDateTime.now()
        val memLine = "${now.format(memLineFmt)} [$level/$tag] $message"
        synchronized(memLock) {
            lines.addLast(memLine)
            while (lines.size > MAX_MEMORY_LINES) {
                lines.removeFirst()
            }
        }
        when (level) {
            "E" -> android.util.Log.e("UpReInst/$tag", message)
            "W" -> android.util.Log.w("UpReInst/$tag", message)
            "D" -> android.util.Log.d("UpReInst/$tag", message)
            else -> android.util.Log.i("UpReInst/$tag", message)
        }
        OperationStatusManager.onAppLogEvent(level, tag, message)
        if (forceFile && logDir != null) {
            val fileLine = "${now.format(fileLineFmt)} [$level/$tag] $message\n"
            val date = now.toLocalDate()
            ioExecutor.execute { writeToFile(date, fileLine) }
        }
    }

    private fun writeToFile(date: LocalDate, line: String) {
        val dir = logDir ?: return
        synchronized(fileLock) {
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                val f = File(dir, "upreinst_${date.format(dayFmt)}.log")
                val isNewFile = !f.exists()
                if (f.exists() && f.length() > MAX_SINGLE_FILE_BYTES) return
                f.appendText(line, Charsets.UTF_8)
                if (isNewFile) {
                    pruneLogsInDir(dir, System.currentTimeMillis(), RETENTION_DAYS, MAX_TOTAL_LOG_BYTES)
                }
            }
        }
    }

    fun pruneOldLogs() {
        val dir = logDir ?: return
        synchronized(fileLock) {
            pruneLogsInDir(dir, System.currentTimeMillis(), RETENTION_DAYS, MAX_TOTAL_LOG_BYTES)
        }
    }

    /**
     * Deletes log files older than [retentionDays], then removes oldest files if total size
     * exceeds [maxTotalBytes] (always keeping the newest file).
     */
    internal fun pruneLogsInDir(
        dir: File,
        nowMs: Long,
        retentionDays: Long = RETENTION_DAYS,
        maxTotalBytes: Long = MAX_TOTAL_LOG_BYTES
    ) {
        val cutoff = nowMs - retentionDays * 86_400_000L
        val logFiles = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".log") }
            ?.sortedBy { it.name }
            .orEmpty()
        val remaining = mutableListOf<File>()
        for (f in logFiles) {
            if (f.lastModified() < cutoff) {
                runCatching { f.delete() }
            } else {
                remaining.add(f)
            }
        }
        if (maxTotalBytes > 0L) {
            var totalBytes = remaining.sumOf { it.length() }
            var idx = 0
            while (totalBytes > maxTotalBytes && idx < remaining.lastIndex) {
                val oldest = remaining[idx]
                val len = oldest.length()
                if (runCatching { oldest.delete() }.getOrDefault(false)) {
                    totalBytes -= len
                }
                idx++
            }
        }
    }

    fun listLogFiles(): List<File> {
        val dir = logDir ?: return emptyList()
        return synchronized(fileLock) {
            dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".log") }
                ?.sortedBy { it.name }
                .orEmpty()
        }
    }

    fun totalLogSizeBytes(): Long = listLogFiles().sumOf { it.length() }

    /** Returns the tail of recent log entries for quick in-app viewing. */
    fun dump(maxLines: Int = 250): String {
        val mem = synchronized(memLock) { lines.toList() }
        if (mem.size >= maxLines) return mem.takeLast(maxLines).joinToString("\n")
        val files = listLogFiles()
        if (files.isEmpty()) return mem.joinToString("\n")
        val tail = mutableListOf<String>()
        synchronized(fileLock) {
            for (f in files.asReversed()) {
                val fileLines = readTailLines(f, maxBytes = 256 * 1024)
                tail.addAll(0, fileLines)
                if (tail.size >= maxLines) break
            }
        }
        return if (tail.size >= mem.size) tail.takeLast(maxLines).joinToString("\n") else mem.joinToString("\n")
    }

    private fun readTailLines(file: File, maxBytes: Int): List<String> = runCatching {
        java.io.RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            val start = (len - maxBytes).coerceAtLeast(0L)
            raf.seek(start)
            val buf = ByteArray((len - start).toInt())
            raf.readFully(buf)
            val text = String(buf, Charsets.UTF_8)
            val split = text.lines()
            if (start > 0L && split.size > 1) split.drop(1) else split
        }
    }.getOrDefault(emptyList())

    fun clear() {
        synchronized(memLock) { lines.clear() }
        val dir = logDir ?: return
        synchronized(fileLock) {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".log")) runCatching { f.delete() }
            }
        }
    }

    fun exportLogsZip(context: Context, settings: SettingsStore, outZip: File): File {
        pruneOldLogs()
        outZip.parentFile?.mkdirs()
        val files = listLogFiles()
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val diag = buildString {
            appendLine("UpReInst Diagnostics")
            appendLine("Exported: $stamp")
            appendLine("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
            appendLine("Preferred ABI: ${settings.preferredAbi}")
            appendLine("Detailed logging: ${settings.detailedLoggingEnabled} (retention=${RETENTION_DAYS}d, cap=${MAX_TOTAL_LOG_BYTES / (1024 * 1024)}MB)")
            appendLine("SOCKS5 enabled: ${settings.socks5Enabled} (${settings.socks5Host}:${settings.socks5Port}, auth=${settings.socks5Username.isNotBlank()})")
            appendLine("4PDA cookie present: ${settings.fourPdaCookie.isNotBlank()}")
            appendLine("GitHub token present: ${settings.githubToken.isNotBlank()}")
            appendLine("Drive connected: ${settings.isDriveConnected()}")
            appendLine("Log files: ${files.size}, total bytes: ${files.sumOf { it.length() }}")
        }
        ZipOutputStream(outZip.outputStream().buffered()).use { zos ->
            zos.putNextEntry(ZipEntry("diagnostics.txt"))
            zos.write(diag.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            val memSnap = synchronized(memLock) { lines.toList() }
            if (files.isEmpty() && memSnap.isNotEmpty()) {
                zos.putNextEntry(ZipEntry("memory_log.txt"))
                zos.write(memSnap.joinToString("\n").toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            } else {
                synchronized(fileLock) {
                    for (f in files) {
                        if (!f.exists()) continue
                        zos.putNextEntry(ZipEntry(f.name))
                        f.inputStream().use { input -> input.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
        }
        return outZip
    }
}
