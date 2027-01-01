package ru.evilraider.upreinst.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.evilraider.upreinst.BuildConfig
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.backup.BackupManager
import ru.evilraider.upreinst.backup.GoogleDriveClient
import ru.evilraider.upreinst.data.QueueMode
import ru.evilraider.upreinst.data.RulePackManager
import ru.evilraider.upreinst.databinding.FragmentSettingsBinding
import ru.evilraider.upreinst.net.UpdateEngine
import ru.evilraider.upreinst.sync.DeviceSyncManager
import ru.evilraider.upreinst.util.AppLog
import ru.evilraider.upreinst.util.LinkLauncher
import ru.evilraider.upreinst.work.WorkScheduler
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val b get() = _binding!!

    private val dateFmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
    private var selectedStartHour: Int = 3
    private var selectedStartMinute: Int = 0

    private val importRulesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importRulesFromUri(uri)
    }

    private val driveAuthLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            toast("Авторизация Google Диска отменена")
            return@registerForActivityResult
        }
        val app = requireActivity().application as UpReInstApp
        runCatching {
            Identity.getAuthorizationClient(requireContext())
                .getAuthorizationResultFromIntent(result.data)
        }.onSuccess { authResult ->
            val token = authResult.accessToken.orEmpty()
            if (token.isBlank()) {
                toast("Не получен токен доступа Google")
            } else {
                completeDriveConnect(app, token)
            }
        }.onFailure { e ->
            AppLog.warn("Drive", "getAuthorizationResultFromIntent failed: ${e.message}")
            if (e is ApiException && e.statusCode == CommonStatusCodes.DEVELOPER_ERROR) {
                toast("Ошибка настройки Android-клиента (код 10): проверь пакет и SHA-1 в Google Cloud")
            } else {
                toast("Ошибка Google Диска: ${e.message}")
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val app = requireActivity().application as UpReInstApp
        loadFromSettings(app)

        b.btnSync.setOnClickListener {
            runBusy("Синхронизация софта…") {
                val res = DeviceSyncManager(app, app.db).syncAll()
                "Новых: ${res.addedApps} • Обн.: ${res.updatedApps} • Нет: ${res.markedNotInstalled} • KSU: ${res.syncedModules}" +
                    (res.rootError?.let { "\nRoot: $it" } ?: "")
            }
        }
        b.btnCheckAll.setOnClickListener {
            runBusy("Проверка обновлений…") {
                val all = UpdateEngine(app, app.db, app.settings).checkAll()
                val ready = all.count { it.hasAutoUpdateReady }
                val up = all.count { it.upstreamUpdateAvailable }
                val errs = all.count { it.lastError.isNotBlank() }
                "Проверено: ${all.size} • Автообн.: $ready • Форки: $up • Ошибок: $errs"
            }
        }
        b.btnAutoUpdateNow.setOnClickListener {
            runBusy("Запуск автообновления (Root)…") {
                val r = UpdateEngine(app, app.db, app.settings).runAutoUpdateCycle()
                "Проверено: ${r.checked} • Установлено: ${r.installed} • Сбоев: ${r.failed.size}"
            }
        }
        b.btnAddManual.setOnClickListener {
            RecordEditorSheet.newInstance(null).show(parentFragmentManager, "add")
        }
        b.btnStartManualQueue.setOnClickListener {
            val items = app.db.getAllRecords().filter { it.shouldAppearInManualQueue() && it.effectiveOpenUrl().isNotBlank() }
            if (items.isEmpty()) {
                toast("Ручная очередь пуста (нет записей со ссылками)")
            } else {
                app.queueManager.startQueue(items, QueueMode.MANUAL_REVIEW)
            }
        }
        b.btnStartFullQueue.setOnClickListener {
            val items = app.db.getAllRecords().filter {
                !it.isExcluded &&
                    it.updatePolicy != ru.evilraider.upreinst.data.UpdatePolicy.FREEZE &&
                    !it.isEligibleForAutoInstall() &&
                    it.effectiveOpenUrl().isNotBlank()
            }
            if (items.isEmpty()) {
                toast("Нет ручных записей со ссылками для конвейера")
            } else {
                app.queueManager.startQueue(items, QueueMode.REINSTALL)
            }
        }
        b.btnBackupNow.setOnClickListener {
            saveSettings(app, silent = true)
            runBusy("Создание бэкапа ZIP…") {
                val res = BackupManager(app, app.db, app.settings).createBackup(uploadToDrive = true)
                res.fold(
                    onSuccess = {
                        buildString {
                            append("Локально: ${it.localZip.name} • Правил: ${it.rulesCount}")
                            append(if (it.includesLawndesk) " • Lawndesk OK" else " • без Lawndesk (${it.lawndeskError ?: "выкл"})")
                            if (app.settings.isDriveConnected()) {
                                append(if (it.driveUploaded) " • Drive OK" else " • Drive сбой: ${it.driveError}")
                            }
                        }
                    },
                    onFailure = { "Ошибка бэкапа: ${it.message}" }
                )
            }
        }
        b.btnRestoreBackup.setOnClickListener { showRestoreDialog(app) }
        b.btnFourPdaLogin.setOnClickListener {
            startActivity(Intent(requireContext(), FourPdaLoginActivity::class.java))
        }
        b.btnImportRules.setOnClickListener {
            runCatching {
                importRulesLauncher.launch(arrayOf("application/json", "application/zip", "text/plain", "*/*"))
            }.onFailure { toast("Нет файлового менеджера: ${it.message}") }
        }
        b.btnExportRules.setOnClickListener {
            exportRulesToShare(app)
        }
        b.btnShowLog.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val (title, dump) = withContext(Dispatchers.IO) {
                    val filesCount = AppLog.listLogFiles().size
                    val sizeKb = AppLog.totalLogSizeBytes() / 1024L
                    "Лог UpReInst ($filesCount дн., $sizeKb КБ)" to AppLog.dump(maxLines = 250).ifBlank { "Лог пока пуст" }
                }
                if (!isAdded || _binding == null) return@launch
                val dlg = AlertDialog.Builder(requireContext())
                    .setTitle(title)
                    .setMessage(dump)
                    .setPositiveButton("Поделиться ZIP") { _, _ -> shareLogsZip(app) }
                    .setNeutralButton("Очистить") { _, _ ->
                        viewLifecycleOwner.lifecycleScope.launch {
                            withContext(Dispatchers.IO) { AppLog.clear() }
                            if (isAdded && _binding != null) {
                                refreshSummary(app)
                                toast("Логи очищены")
                            }
                        }
                    }
                    .setNegativeButton("Закрыть", null)
                    .show()
                dlg.findViewById<android.widget.TextView>(android.R.id.message)?.apply {
                    setTextIsSelectable(true)
                    textSize = 11f
                }
            }
        }
        b.btnOverlayPerm.setOnClickListener {
            runCatching {
                val uri = Uri.parse("package:${requireContext().packageName}")
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
            }.onFailure { toast("Не удалось открыть настройки наложения: ${it.message}") }
        }
        b.btnDriveConnect.setOnClickListener {
            saveSettings(app, silent = true)
            if (app.settings.isDriveConnected()) {
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        GoogleDriveClient(app, app.settings).disconnect()
                    }
                    if (!isAdded || _binding == null) return@launch
                    WorkScheduler.scheduleAll(app, app.settings)
                    refreshSummary(app)
                    toast("Google Диск отключён")
                }
            } else {
                val availability = GoogleApiAvailability.getInstance()
                    .isGooglePlayServicesAvailable(requireContext())
                if (availability != ConnectionResult.SUCCESS) {
                    toast("Google Play Services недоступны на устройстве")
                    return@setOnClickListener
                }
                Identity.getAuthorizationClient(requireActivity())
                    .authorize(GoogleDriveClient.buildAuthorizationRequest(accountEmail = null))
                    .addOnSuccessListener { authResult ->
                        if (!isAdded) return@addOnSuccessListener
                        if (authResult.hasResolution()) {
                            val pi = authResult.pendingIntent
                            if (pi == null) {
                                toast("Google Play Services не вернул окно авторизации")
                                return@addOnSuccessListener
                            }
                            runCatching {
                                driveAuthLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                            }.onFailure { e ->
                                AppLog.warn("Drive", "launch resolution failed: ${e.message}")
                                toast("Не удалось открыть окно авторизации: ${e.message}")
                            }
                        } else {
                            completeDriveConnect(app, authResult.accessToken.orEmpty())
                        }
                    }
                    .addOnFailureListener { e ->
                        AppLog.warn("Drive", "authorize failed: ${e.message}")
                        if (e is ApiException && e.statusCode == CommonStatusCodes.DEVELOPER_ERROR) {
                            toast("Ошибка настройки Android-клиента (код 10): проверь пакет и SHA-1 в Google Cloud")
                        } else {
                            toast("Ошибка Google Диска: ${e.message}")
                        }
                    }
            }
        }
        b.btnDriveGuide.setOnClickListener { showDriveGuideDialog() }
        b.btnGithubTokenGuide.setOnClickListener { showGithubTokenGuideDialog() }
        b.btnScheduleTime.setOnClickListener {
            android.app.TimePickerDialog(
                requireContext(),
                { _, hour, minute ->
                    selectedStartHour = hour
                    selectedStartMinute = minute
                    b.btnScheduleTime.text = "%02d:%02d".format(hour, minute)
                },
                selectedStartHour,
                selectedStartMinute,
                true
            ).show()
        }
        b.btnSaveSettings.setOnClickListener { saveSettings(app, silent = false) }
    }

    private fun importRulesFromUri(uri: Uri) {
        val app = requireActivity().application as UpReInstApp
        runBusy("Импорт правил…") {
            val cr = app.contentResolver
            val bytes = cr.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > RulePackManager.MAX_RULE_IMPORT_BYTES) {
                        throw IllegalStateException("Файл слишком большой (>10 МБ)")
                    }
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            } ?: throw IllegalStateException("Не удалось прочитать файл")
            val name = uri.lastPathSegment.orEmpty()
            val rules = RulePackManager.parseRulePackBytes(bytes, name).getOrThrow()
            val summary = RulePackManager.importRulesIntoDb(rules, app.db)
            AppLog.log("Rules", "import updated=${summary.updatedCount} created=${summary.createdCount} skipped=${summary.skippedCount}")
            buildString {
                append("Правила: обн. ${summary.updatedCount}, нов. ${summary.createdCount}")
                if (summary.skippedCount > 0) append(", проп. ${summary.skippedCount}")
                if (summary.affectedNames.isNotEmpty()) {
                    append("\n")
                    append(summary.affectedNames.take(5).joinToString(", "))
                }
            }
        }
    }

    private fun exportRulesToShare(app: UpReInstApp) {
        val withRules = app.db.recordsFlow.value.filter { it.customRule != null }
        if (withRules.isEmpty()) {
            toast("Пока нет импортированных правил для экспорта")
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val json = RulePackManager.exportRulesJson(withRules)
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                    val exportsDir = File(app.cacheDir, "exports").apply { mkdirs() }
                    val cutoff = System.currentTimeMillis() - 86_400_000L
                    exportsDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { runCatching { it.delete() } }
                    val outFile = File(exportsDir, "UpReInst_rules_$stamp.json")
                    outFile.writeText(json, Charsets.UTF_8)
                    outFile
                }
            }
            if (!isAdded || _binding == null) return@launch
            res.onSuccess { outFile ->
                runCatching {
                    val uri = FileProvider.getUriForFile(requireContext(), "${requireContext().packageName}.fileprovider", outFile)
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, outFile.name)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Экспорт правил (${withRules.size} шт.)"))
                }.onFailure { err ->
                    toast("Не удалось поделиться: ${err.message}")
                }
            }.onFailure { err ->
                toast("Ошибка экспорта: ${err.message}")
            }
        }
    }

    private fun shareLogsZip(app: UpReInstApp) {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                    val exportsDir = File(app.cacheDir, "exports").apply { mkdirs() }
                    val cutoff = System.currentTimeMillis() - 86_400_000L
                    exportsDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { runCatching { it.delete() } }
                    val outZip = File(exportsDir, "UpReInst_logs_$stamp.zip")
                    AppLog.exportLogsZip(app, app.settings, outZip)
                }
            }
            if (!isAdded || _binding == null) return@launch
            res.onSuccess { file ->
                runCatching {
                    val uri = FileProvider.getUriForFile(
                        requireContext(),
                        "${requireContext().packageName}.fileprovider",
                        file
                    )
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, file.name)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Логи UpReInst (${file.length() / 1024} КБ)"))
                }.onFailure { err ->
                    toast("Не удалось поделиться: ${err.message}")
                }
            }.onFailure { err ->
                toast("Ошибка экспорта логов: ${err.message}")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val app = requireActivity().application as UpReInstApp
        if (_binding != null) refreshSummary(app)
    }

    private fun loadFromSettings(app: UpReInstApp) {
        val s = app.settings
        b.switchAutoUpdate.isChecked = s.autoUpdateEnabled
        b.switchWifiOnly.isChecked = s.wifiOnlyAutoUpdate
        b.switchChargingOnly.isChecked = s.autoUpdateChargingOnly
        b.switchManualNotify.isChecked = s.manualReviewNotifyEnabled
        b.switchAutoBackup.isChecked = s.autoBackupEnabled

        val dayOptions = listOf(
            "Любой день", "Понедельник", "Вторник", "Среда", "Четверг", "Пятница", "Суббота", "Воскресенье"
        )
        b.spinnerScheduleDay.adapter = android.widget.ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            dayOptions
        )
        b.spinnerScheduleDay.setSelection(s.autoUpdateDayOfWeek.coerceIn(0, 7))
        selectedStartHour = s.autoUpdateStartHour
        selectedStartMinute = s.autoUpdateStartMinute
        b.btnScheduleTime.text = "%02d:%02d".format(selectedStartHour, selectedStartMinute)

        b.editAutoWeeks.setText(s.autoUpdateIntervalWeeks.toString())
        b.editManualWeeks.setText(s.manualReviewIntervalWeeks.toString())
        b.editLlmStaleDays.setText(s.llmStaleDays.toString())
        b.editBackupWeeks.setText(s.backupIntervalWeeks.toString())
        b.editKeepCount.setText(s.backupKeepCount.toString())
        b.switchIncludeLawndesk.isChecked = s.backupIncludeLawndesk
        b.editLauncherPkg.setText(s.launcherPackage)
        b.editReturnDelay.setText(s.autoReturnDelayMs.toString())
        val abiOptions = listOf(
            "auto" to "Авто (по процессору телефона)",
            "arm64-v8a" to "arm64-v8a / ARMv8 (64-bit)",
            "armeabi-v7a" to "armeabi-v7a / ARMv7 (32-bit)",
            "x86_64" to "x86_64 / x64",
            "x86" to "x86 (32-bit)",
            "universal" to "Universal (универсальный)"
        )
        b.spinnerAbi.adapter = android.widget.ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            abiOptions.map { it.second }
        )
        val curAbiIdx = abiOptions.indexOfFirst { it.first == s.preferredAbi }.coerceAtLeast(0)
        b.spinnerAbi.setSelection(curAbiIdx)
        b.editGithubToken.setText(s.githubToken)
        b.switchDetailedLogging.isChecked = s.detailedLoggingEnabled
        b.switchSocks5Enabled.isChecked = s.socks5Enabled
        b.editSocks5Host.setText(s.socks5Host)
        b.editSocks5Port.setText(s.socks5Port.toString())
        b.editSocks5User.setText(s.socks5Username)
        b.editSocks5Pass.setText(s.socks5Password)
        b.versionFooter.text = "UpReInst v${BuildConfig.VERSION_NAME} (Root-only)"
        refreshSummary(app)
    }

    private fun refreshSummary(app: UpReInstApp) {
        val s = app.settings
        fun fmt(ts: Long) = if (ts > 0L) dateFmt.format(Date(ts)) else "—"
        val all = app.db.recordsFlow.value
        val ruleCount = all.count { it.customRule?.enabled == true }
        val excludedCount = all.count { it.isExcluded }
        val llmInfo = if (s.llmStaleDays > 0) {
            "${s.llmStaleDays}д"
        } else {
            "авто ${s.autoUpdateIntervalWeeks} нед. / руч. ${s.manualReviewIntervalWeeks} нед."
        }
        val dayText = WorkScheduler.dayOfWeekLabel(s.autoUpdateDayOfWeek)
        val timeText = "%02d:%02d".format(s.autoUpdateStartHour, s.autoUpdateStartMinute)
        val flags = buildList {
            if (s.wifiOnlyAutoUpdate) add("Wi-Fi")
            if (s.autoUpdateChargingOnly) add("зарядка")
        }.joinToString("+").ifBlank { "без огр." }
        val deferredInfo = buildList {
            val ad = s.getDeferCount(WorkScheduler.TASK_AUTO_UPDATE)
            val md = s.getDeferCount(WorkScheduler.TASK_MANUAL_REVIEW)
            val bd = s.getDeferCount(WorkScheduler.TASK_BACKUP)
            if (ad > 0) add("авто $ad/3")
            if (md > 0) add("ручн. $md/3")
            if (bd > 0) add("бэкап $bd/3")
        }.joinToString(", ")
        val proxyInfo = if (s.isSocks5Active()) "${s.socks5Host}:${s.socks5Port}" else "выкл."
        val logInfo = if (s.detailedLoggingEnabled) "подробный" else "обычный"
        b.driveStatusText.text = if (s.isDriveConnected()) {
            "Подключён: ${s.driveConnectedEmail.ifBlank { "Google Play Services OK" }}"
        } else {
            "Не подключён (через аккаунт Google на устройстве)"
        }
        b.btnDriveConnect.text = if (s.isDriveConnected()) "Отключить Диск" else "Подключить Диск"

        viewLifecycleOwner.lifecycleScope.launch {
            val (localCount, logDays) = withContext(Dispatchers.IO) {
                BackupManager(app, app.db, s).listLocalBackups().size to AppLog.listLogFiles().size
            }
            if (_binding == null || !isAdded) return@launch
            b.statusSummary.text =
                "График: $dayText $timeText ($flags) • Авто ${s.autoUpdateIntervalWeeks}н / Ручн. ${s.manualReviewIntervalWeeks}н / Бэкап ${s.backupIntervalWeeks}н\n" +
                (if (deferredInfo.isNotBlank()) "Отложено: $deferredInfo\n" else "") +
                "Автообн.: ${fmt(s.lastAutoUpdateEpochMs)} • Ручн.: ${fmt(s.lastManualNotifyEpochMs)}\n" +
                "Бэкап: ${fmt(s.lastBackupEpochMs)} (лок. $localCount/${s.backupKeepCount}) • Drive: ${fmt(s.lastDriveBackupEpochMs)}\n" +
                "4PDA куки: ${if (s.fourPdaCookie.isNotBlank()) "сохранены" else "нет"} • Правила: $ruleCount • Исключ.: $excludedCount\n" +
                "Порог LLM: $llmInfo • ABI: ${s.preferredAbi} • Overlay: ${if (app.queueManager.canDrawOverlays()) "OK" else "нет права"}\n" +
                "SOCKS5: $proxyInfo • Лог: $logInfo ($logDays дн. / 90)"
        }
    }

    private fun saveSettings(app: UpReInstApp, silent: Boolean) {
        val s = app.settings
        val abiKeys = listOf("auto", "arm64-v8a", "armeabi-v7a", "x86_64", "x86", "universal")
        s.autoUpdateEnabled = b.switchAutoUpdate.isChecked
        s.wifiOnlyAutoUpdate = b.switchWifiOnly.isChecked
        s.autoUpdateChargingOnly = b.switchChargingOnly.isChecked
        s.manualReviewNotifyEnabled = b.switchManualNotify.isChecked
        s.autoBackupEnabled = b.switchAutoBackup.isChecked
        s.autoUpdateDayOfWeek = b.spinnerScheduleDay.selectedItemPosition.coerceIn(0, 7)
        s.autoUpdateStartHour = selectedStartHour.coerceIn(0, 23)
        s.autoUpdateStartMinute = selectedStartMinute.coerceIn(0, 59)
        s.autoUpdateIntervalWeeks = b.editAutoWeeks.text?.toString()?.toIntOrNull() ?: 2
        s.manualReviewIntervalWeeks = b.editManualWeeks.text?.toString()?.toIntOrNull() ?: 4
        s.llmStaleDays = b.editLlmStaleDays.text?.toString()?.toIntOrNull() ?: 0
        s.backupIntervalWeeks = b.editBackupWeeks.text?.toString()?.toIntOrNull() ?: 2
        s.backupKeepCount = b.editKeepCount.text?.toString()?.toIntOrNull() ?: 12
        s.backupIncludeLawndesk = b.switchIncludeLawndesk.isChecked
        s.launcherPackage = b.editLauncherPkg.text?.toString().orEmpty()
        s.autoReturnDelayMs = b.editReturnDelay.text?.toString()?.toLongOrNull() ?: 1500L
        s.preferredAbi = abiKeys.getOrElse(b.spinnerAbi.selectedItemPosition) { "auto" }
        s.githubToken = b.editGithubToken.text?.toString().orEmpty()
        s.detailedLoggingEnabled = b.switchDetailedLogging.isChecked
        AppLog.detailedEnabled = s.detailedLoggingEnabled
        s.socks5Enabled = b.switchSocks5Enabled.isChecked
        s.socks5Host = b.editSocks5Host.text?.toString().orEmpty()
        val parsedPort = b.editSocks5Port.text?.toString()?.toIntOrNull()
        s.socks5Port = if (parsedPort != null && parsedPort in 1..65535) parsedPort else 1080
        s.socks5Username = b.editSocks5User.text?.toString().orEmpty()
        s.socks5Password = b.editSocks5Pass.text?.toString().orEmpty()
        // Sync clamped numeric fields back into UI
        b.editAutoWeeks.setText(s.autoUpdateIntervalWeeks.toString())
        b.editManualWeeks.setText(s.manualReviewIntervalWeeks.toString())
        b.editLlmStaleDays.setText(s.llmStaleDays.toString())
        b.editBackupWeeks.setText(s.backupIntervalWeeks.toString())
        b.editKeepCount.setText(s.backupKeepCount.toString())
        b.editReturnDelay.setText(s.autoReturnDelayMs.toString())
        b.editSocks5Port.setText(s.socks5Port.toString())
        WorkScheduler.scheduleAll(app, s, forceReschedule = !silent)
        refreshSummary(app)
        if (!silent) toast("Настройки сохранены, расписание обновлено")
    }

    private fun completeDriveConnect(app: UpReInstApp, accessToken: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                GoogleDriveClient(app, app.settings).completeAuthorization(accessToken)
            }
            if (!isAdded || _binding == null) return@launch
            res.onSuccess { email ->
                WorkScheduler.scheduleAll(app, app.settings)
                refreshSummary(app)
                val suffix = if (email.isNotBlank()) ": $email" else ""
                toast("Google Диск подключён$suffix")
            }.onFailure { e ->
                toast("Ошибка подключения Диска: ${e.message}")
            }
        }
    }

    private fun showRestoreDialog(app: UpReInstApp) {
        viewLifecycleOwner.lifecycleScope.launch {
            val (localFiles, driveFiles) = withContext(Dispatchers.IO) {
                val bm = BackupManager(app, app.db, app.settings)
                val local = bm.listLocalBackups()
                val drive = if (app.settings.isDriveConnected()) {
                    GoogleDriveClient(app, app.settings).listBackups().getOrDefault(emptyList())
                } else emptyList()
                local to drive
            }
            if (!isAdded || _binding == null) return@launch

            val labels = mutableListOf<String>()
            val actions = mutableListOf<() -> Unit>()

            for (f in localFiles) {
                labels.add("[Лок.] ${f.name} (${f.length() / 1024} KB)")
                actions.add { confirmRestore(app, f, isDriveId = null) }
            }
            for (df in driveFiles) {
                labels.add("[Drive] ${df.name} (${df.sizeBytes / 1024} KB)")
                actions.add { confirmRestore(app, null, isDriveId = df.id) }
            }

            if (labels.isEmpty()) {
                toast("Бэкапов пока нет")
                return@launch
            }
            AlertDialog.Builder(requireContext())
                .setTitle("Выбери копию для восстановления")
                .setItems(labels.toTypedArray()) { _, idx -> actions[idx].invoke() }
                .setNegativeButton("Отмена", null)
                .show()
        }
    }

    private fun confirmRestore(app: UpReInstApp, localFile: File?, isDriveId: String?) {
        val options = arrayOf("База + настройки + правила", "База + настройки + правила + Lawndesk (root)")
        AlertDialog.Builder(requireContext())
            .setTitle("Что восстановить?")
            .setItems(options) { _, which ->
                val withLauncher = which == 1
                runBusy("Восстановление…", reloadSettingsAfter = true) {
                    val bm = BackupManager(app, app.db, app.settings)
                    val tmpDriveFile = if (localFile == null) {
                        File(app.cacheDir, "drive_restore_${System.currentTimeMillis()}.zip")
                    } else null
                    try {
                        val target = localFile ?: run {
                            GoogleDriveClient(app, app.settings).downloadBackup(isDriveId!!, tmpDriveFile!!).getOrThrow()
                        }
                        bm.restoreFromZip(target, restoreLawndesk = withLauncher)
                            .getOrElse { "Ошибка: ${it.message}" }
                    } finally {
                        tmpDriveFile?.let { runCatching { it.delete() } }
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showDriveGuideDialog() {
        val guide = """
            Авторизация работает напрямую через Google Play Services (без браузера, без redirect URI и без ввода ключей в приложение).

            Настройка в Google Cloud Console (один раз):
            1. Открой console.cloud.google.com → создай или выбери проект.
            2. APIs & Services → Library → найди и включи «Google Drive API».
            3. В меню слева: Google Auth Platform → Branding / Audience:
               • для Google Workspace выбери Audience = Internal (токены не протухают, тест-юзеры не нужны);
               • для обычного @gmail.com выбери External и добавь свой email в Test users.
            4. Google Auth Platform → Clients → Create client → тип «Android»:
               • Package name: ru.evilraider.upreinst
               • SHA-1: 1F:82:5C:54:26:8B:C4:C9:61:B4:A1:2F:DE:0E:74:8F:D0:22:4D:0C
               • Нажми Create (изменения применяются 5–15 минут).
            5. Копировать Client ID в приложение НЕ нужно — просто нажми «Подключить Диск» и выбери аккаунт.

            Доступ запрашивается только к папке UpReInst_Backups (scope: drive.file).
        """.trimIndent()
        val dlg = AlertDialog.Builder(requireContext())
            .setTitle("Настройка Google Диска")
            .setMessage(guide)
            .setPositiveButton("Понятно", null)
            .show()
        dlg.findViewById<android.widget.TextView>(android.R.id.message)?.setTextIsSelectable(true)
    }

    private fun showGithubTokenGuideDialog() {
        val guide = """
            Токен нужен только чтобы повысить лимит запросов к GitHub API с 60 до 5000 в час (без токена при частых проверках появляется ошибка HTTP 403).

            Как получить (30 секунд):
            1. Нажми «Открыть GitHub» ниже и войди в свой аккаунт GitHub.
            2. Откроется создание Classic Token (или в GitHub: Settings → Developer settings → Personal access tokens → Tokens (classic) → Generate new token (classic)).
            3. В Note укажи «UpReInst», срок действия — «No expiration» (или любой удобный).
            4. Галочки в разделе Select scopes НЕ СТАВЬ — для чтения публичных релизов права не нужны!
            5. Нажми «Generate token», скопируй строку вида ghp_... (или github_pat_... для Fine-grained), вставь в поле и нажми «Сохранить».
        """.trimIndent()
        AlertDialog.Builder(requireContext())
            .setTitle("Как получить токен GitHub")
            .setMessage(guide)
            .setPositiveButton("Открыть GitHub") { _, _ ->
                LinkLauncher.openUrl(
                    requireContext(),
                    "https://github.com/settings/tokens/new?description=UpReInst"
                )
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun runBusy(startMsg: String, reloadSettingsAfter: Boolean = false, block: suspend () -> String) {
        toast(startMsg)
        val app = requireActivity().application as UpReInstApp
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { block() }.getOrElse { "Ошибка: ${it.message}" }
            }
            if (_binding != null && isAdded) {
                if (reloadSettingsAfter) loadFromSettings(app) else refreshSummary(app)
            }
            toast(result)
        }
    }

    private fun toast(msg: String) {
        if (isAdded) Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
