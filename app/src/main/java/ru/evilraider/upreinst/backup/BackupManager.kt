package ru.evilraider.upreinst.backup

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import ru.evilraider.upreinst.data.AppDatabase
import ru.evilraider.upreinst.data.SettingsStore
import ru.evilraider.upreinst.root.RootShell
import ru.evilraider.upreinst.util.AppLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class BackupResult(
    val localZip: File,
    val includesLawndesk: Boolean,
    val lawndeskError: String? = null,
    val driveUploaded: Boolean = false,
    val driveError: String? = null
)

class BackupManager(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsStore
) {

    private val tsFormat = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)

    val backupDir: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "backups").apply { mkdirs() }

    fun listLocalBackups(): List<File> =
        backupDir.listFiles { f -> f.isFile && f.name.endsWith(".zip", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    fun createBackup(uploadToDrive: Boolean = true): Result<BackupResult> = runCatching {
        val stamp = tsFormat.format(Date())
        val zipFile = File(backupDir, "upreinst_$stamp.zip")
        val tmpZip = File(backupDir, ".upreinst_$stamp.zip.tmp")
        val tmpLauncherTar = File(context.cacheDir, "lawndesk_$stamp.tar.gz")
        var includesLawndesk = false
        var lawndeskError: String? = null

        try {
            if (settings.backupIncludeLawndesk) {
                val lRes = RootShell.backupLauncherData(settings.launcherPackage, tmpLauncherTar)
                if (lRes.isSuccess && tmpLauncherTar.exists()) {
                    includesLawndesk = true
                } else {
                    lawndeskError = lRes.exceptionOrNull()?.message
                    AppLog.log("Backup", "Lawndesk skipped: $lawndeskError")
                }
            }

            val manifest = JSONObject().apply {
                put("app", "UpReInst")
                put("schemaVersion", 1)
                put("createdAtEpochMs", System.currentTimeMillis())
                put("launcherPackage", settings.launcherPackage)
                put("includesLawndesk", includesLawndesk)
            }

            ZipOutputStream(tmpZip.outputStream().buffered()).use { zos ->
                putTextEntry(zos, "manifest.json", manifest.toString(2))
                putTextEntry(zos, "records.json", db.exportRecordsJson().toString(2))
                putTextEntry(zos, "settings.json", settings.exportToJson().toString(2))
                if (includesLawndesk) {
                    zos.putNextEntry(ZipEntry("lawndesk.tar.gz"))
                    tmpLauncherTar.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            if (!tmpZip.renameTo(zipFile)) {
                tmpZip.copyTo(zipFile, overwrite = true)
                tmpZip.delete()
            }
        } catch (e: Throwable) {
            runCatching { tmpZip.delete() }
            throw e
        } finally {
            runCatching { tmpLauncherTar.delete() }
        }

        // Rotate local backups to keep newest N (default 12)
        val keep = settings.backupKeepCount
        listLocalBackups().drop(keep).forEach { old ->
            runCatching { old.delete() }
        }
        settings.lastBackupEpochMs = System.currentTimeMillis()
        AppLog.log("Backup", "Local ZIP created: ${zipFile.name} (${zipFile.length() / 1024} KB), lawndesk=$includesLawndesk")

        var driveOk = false
        var driveErr: String? = null
        if (uploadToDrive && settings.isDriveConnected()) {
            val dRes = GoogleDriveClient(context, settings).uploadBackupAndRotate(zipFile, keep)
            if (dRes.isSuccess) {
                driveOk = true
            } else {
                driveErr = dRes.exceptionOrNull()?.message
                AppLog.log("Backup", "Drive upload failed: $driveErr")
            }
        }

        BackupResult(
            localZip = zipFile,
            includesLawndesk = includesLawndesk,
            lawndeskError = lawndeskError,
            driveUploaded = driveOk,
            driveError = driveErr
        )
    }

    fun restoreFromZip(zipFile: File, restoreLawndesk: Boolean): Result<String> = runCatching {
        require(zipFile.exists()) { "Файл бэкапа не найден" }
        var restoredRecords = 0
        var lawndeskStatus = "не восстанавливался"

        ZipFile(zipFile).use { zf ->
            val recordsEntry = zf.getEntry("records.json")
                ?: throw IllegalStateException("В архиве отсутствует records.json")
            val recordsText = zf.getInputStream(recordsEntry).bufferedReader().use { it.readText() }
            val arr = JSONArray(recordsText)
            restoredRecords = db.importRecordsJson(arr)

            zf.getEntry("settings.json")?.let { se ->
                val settingsText = zf.getInputStream(se).bufferedReader().use { it.readText() }
                settings.importFromJson(JSONObject(settingsText))
                AppLog.detailedEnabled = settings.detailedLoggingEnabled
                ru.evilraider.upreinst.work.WorkScheduler.scheduleAll(context, settings, forceReschedule = true)
            }

            if (restoreLawndesk) {
                val lEntry = zf.getEntry("lawndesk.tar.gz")
                if (lEntry != null) {
                    val tmpTar = File(context.cacheDir, "restore_lawndesk_${System.currentTimeMillis()}.tar.gz")
                    try {
                        zf.getInputStream(lEntry).use { input ->
                            tmpTar.outputStream().use { out -> input.copyTo(out) }
                        }
                        val res = RootShell.restoreLauncherData(settings.launcherPackage, tmpTar)
                        lawndeskStatus = if (res.isSuccess) {
                            "восстановлен (${settings.launcherPackage})"
                        } else {
                            "ошибка: ${res.exceptionOrNull()?.message}"
                        }
                    } finally {
                        runCatching { tmpTar.delete() }
                    }
                } else {
                    lawndeskStatus = "в архиве нет данных лаунчера"
                }
            }
        }

        val summary = "Восстановлено записей: $restoredRecords • Лаунчер: $lawndeskStatus"
        AppLog.log("Backup", summary)
        summary
    }

    private fun putTextEntry(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }
}
