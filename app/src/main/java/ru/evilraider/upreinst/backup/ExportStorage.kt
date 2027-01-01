package ru.evilraider.upreinst.backup

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import ru.evilraider.upreinst.util.AppLog
import java.io.File

/**
 * Manages app-private local export folders (`backups/`, `rules/`, `logs_export/`, `snapshots/`)
 * with count rotation and mirrors local exports to public `Downloads/UpReInst/` so the user
 * can access them directly when Google Drive is not configured.
 */
object ExportStorage {

    private const val PUBLIC_SUBDIR = "UpReInst"

    fun baseDir(context: Context): File =
        context.getExternalFilesDir(null) ?: context.filesDir

    fun backupsDir(context: Context): File = File(baseDir(context), "backups").apply { mkdirs() }
    fun rulesDir(context: Context): File = File(baseDir(context), "rules").apply { mkdirs() }
    fun logsExportDir(context: Context): File = File(baseDir(context), "logs_export").apply { mkdirs() }
    fun snapshotsDir(context: Context): File = File(baseDir(context), "snapshots").apply { mkdirs() }

    fun listLocalRulesFiles(context: Context): List<File> =
        rulesDir(context)
            .listFiles { f -> f.isFile && (f.name.endsWith(".json", true) || f.name.endsWith(".zip", true)) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    fun rotateDir(dir: File, keepCount: Int) {
        if (keepCount <= 0) return
        val files = dir.listFiles { f -> f.isFile && !f.name.startsWith(".") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        files.drop(keepCount).forEach { runCatching { it.delete() } }
    }

    /**
     * Copies [source] into public `Downloads/UpReInst/<source.name>` without requiring storage permission
     * on Android 10+ (uses MediaStore.Downloads). Returns a user-readable location hint.
     */
    fun mirrorToPublicDownloads(context: Context, source: File, mimeType: String): String {
        if (!source.exists()) return source.name
        val saved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, source.name)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$PUBLIC_SUBDIR")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("MediaStore.insert вернул null")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        source.inputStream().use { input -> input.copyTo(out) }
                    } ?: throw IllegalStateException("Не удалось открыть поток Downloads")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (e: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
                "Downloads/$PUBLIC_SUBDIR/${source.name}"
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), PUBLIC_SUBDIR)
                dir.mkdirs()
                val dst = File(dir, source.name)
                source.copyTo(dst, overwrite = true)
                "Downloads/$PUBLIC_SUBDIR/${source.name}"
            }
        }.onFailure { err ->
            AppLog.warn("Export", "mirrorToPublicDownloads failed for ${source.name}: ${err.message}")
        }.getOrNull()
        return saved ?: source.absolutePath
    }
}
