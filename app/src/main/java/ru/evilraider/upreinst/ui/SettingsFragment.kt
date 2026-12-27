package ru.evilraider.upreinst.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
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

    private val importRulesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importRulesFromUri(uri)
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
                            append("Локально: ${it.localZip.name}")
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
            importRulesLauncher.launch(arrayOf("application/json", "application/zip", "text/plain", "*/*"))
        }
        b.btnExportRules.setOnClickListener {
            exportRulesToShare(app)
        }
        b.btnShowLog.setOnClickListener {
            val filesCount = AppLog.listLogFiles().size
            val sizeKb = AppLog.totalLogSizeBytes() / 1024L
            val title = "Лог UpReInst ($filesCount дн., $sizeKb КБ)"
            val dlg = AlertDialog.Builder(requireContext())
                .setTitle(title)
                .setMessage(AppLog.dump(maxLines = 250).ifBlank { "Лог пока пуст" })
                .setPositiveButton("Поделиться ZIP") { _, _ -> shareLogsZip(app) }
                .setNeutralButton("Очистить") { _, _ ->
                    AppLog.clear()
                    toast("Логи очищены")
                }
                .setNegativeButton("Закрыть", null)
                .show()
            dlg.findViewById<android.widget.TextView>(android.R.id.message)?.apply {
                setTextIsSelectable(true)
                textSize = 11f
            }
        }
        b.btnOverlayPerm.setOnClickListener {
            val uri = Uri.parse("package:${requireContext().packageName}")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
        }
        b.btnDriveConnect.setOnClickListener {
            saveSettings(app, silent = true)
            if (app.settings.isDriveConnected()) {
                app.settings.clearDriveAuth()
                loadFromSettings(app)
                toast("Google Диск отключён")
            } else {
                runCatching {
                    val authUrl = GoogleDriveClient(app.settings).buildAuthUrl()
                    LinkLauncher.openUrl(requireContext(), authUrl).getOrThrow()
                }.onFailure {
                    toast("Ошибка: ${it.message}")
                }
            }
        }
        b.btnDriveGuide.setOnClickListener { showDriveGuideDialog() }
        b.btnGithubTokenGuide.setOnClickListener { showGithubTokenGuideDialog() }
        b.btnSaveSettings.setOnClickListener { saveSettings(app, silent = false) }
    }

    private fun importRulesFromUri(uri: Uri) {
        val app = requireActivity().application as UpReInstApp
        runBusy("Импорт правил…") {
            val cr = requireContext().contentResolver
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
        val json = RulePackManager.exportRulesJson(withRules)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val exportsDir = File(requireContext().cacheDir, "exports").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - 86_400_000L
        exportsDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { runCatching { it.delete() } }
        val outFile = File(exportsDir, "UpReInst_rules_$stamp.json")
        outFile.writeText(json, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(requireContext(), "${requireContext().packageName}.fileprovider", outFile)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, outFile.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "Экспорт правил (${withRules.size} шт.)"))
    }

    private fun shareLogsZip(app: UpReInstApp) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val exportsDir = File(requireContext().cacheDir, "exports").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - 86_400_000L
        exportsDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { runCatching { it.delete() } }
        val outZip = File(exportsDir, "UpReInst_logs_$stamp.zip")
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { AppLog.exportLogsZip(app, app.settings, outZip) }
            }
            if (!isAdded) return@launch
            res.onSuccess { file ->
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
        b.switchManualNotify.isChecked = s.manualReviewNotifyEnabled
        b.switchAutoBackup.isChecked = s.autoBackupEnabled
        b.editAutoDays.setText(s.autoUpdateIntervalDays.toString())
        b.editManualDays.setText(s.manualReviewIntervalDays.toString())
        b.editLlmStaleDays.setText(s.llmStaleDays.toString())
        b.editBackupDays.setText(s.backupIntervalDays.toString())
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
        b.editDriveClientId.setText(s.driveClientId)
        b.editGithubToken.setText(s.githubToken)
        b.switchDetailedLogging.isChecked = s.detailedLoggingEnabled
        b.switchSocks5Enabled.isChecked = s.socks5Enabled
        b.editSocks5Host.setText(s.socks5Host)
        b.editSocks5Port.setText(if (s.socks5Port > 0) s.socks5Port.toString() else "1080")
        b.editSocks5User.setText(s.socks5Username)
        b.editSocks5Pass.setText(s.socks5Password)
        b.versionFooter.text = "UpReInst v${BuildConfig.VERSION_NAME} (Root-only)"
        refreshSummary(app)
    }

    private fun refreshSummary(app: UpReInstApp) {
        val s = app.settings
        fun fmt(ts: Long) = if (ts > 0L) dateFmt.format(Date(ts)) else "—"
        val all = app.db.recordsFlow.value
        val localCount = BackupManager(app, app.db, s).listLocalBackups().size
        val ruleCount = all.count { it.customRule?.enabled == true }
        val excludedCount = all.count { it.isExcluded }
        val llmInfo = if (s.llmStaleDays > 0) "${s.llmStaleDays}д" else "авто ${s.autoUpdateIntervalDays}д / руч. ${s.manualReviewIntervalDays}д"
        val proxyInfo = if (s.isSocks5Active()) "${s.socks5Host}:${s.socks5Port}" else "выкл."
        val logInfo = if (s.detailedLoggingEnabled) "подробный" else "обычный"
        b.statusSummary.text =
            "Автообн.: ${fmt(s.lastAutoUpdateEpochMs)} • Ручн.: ${fmt(s.lastManualNotifyEpochMs)}\n" +
            "Бэкап: ${fmt(s.lastBackupEpochMs)} (лок. $localCount/${s.backupKeepCount}) • Drive: ${fmt(s.lastDriveBackupEpochMs)}\n" +
            "4PDA куки: ${if (s.fourPdaCookie.isNotBlank()) "сохранены" else "нет"} • Правила: $ruleCount • Исключ.: $excludedCount\n" +
            "Порог LLM: $llmInfo • ABI: ${s.preferredAbi} • Overlay: ${if (app.queueManager.canDrawOverlays()) "OK" else "нет права"}\n" +
            "SOCKS5: $proxyInfo • Лог: $logInfo (${AppLog.listLogFiles().size} дн.)"
        b.driveStatusText.text = if (s.isDriveConnected()) {
            "Подключён: ${s.driveConnectedEmail.ifBlank { "OAuth OK" }}"
        } else {
            "Не подключён (требуется Client ID из Google Cloud)"
        }
        b.btnDriveConnect.text = if (s.isDriveConnected()) "Отключить Диск" else "Подключить Диск"
    }

    private fun saveSettings(app: UpReInstApp, silent: Boolean) {
        val s = app.settings
        val abiKeys = listOf("auto", "arm64-v8a", "armeabi-v7a", "x86_64", "x86", "universal")
        s.autoUpdateEnabled = b.switchAutoUpdate.isChecked
        s.wifiOnlyAutoUpdate = b.switchWifiOnly.isChecked
        s.manualReviewNotifyEnabled = b.switchManualNotify.isChecked
        s.autoBackupEnabled = b.switchAutoBackup.isChecked
        s.autoUpdateIntervalDays = b.editAutoDays.text?.toString()?.toIntOrNull() ?: 14
        s.manualReviewIntervalDays = b.editManualDays.text?.toString()?.toIntOrNull() ?: 30
        s.llmStaleDays = b.editLlmStaleDays.text?.toString()?.toIntOrNull() ?: 0
        s.backupIntervalDays = b.editBackupDays.text?.toString()?.toIntOrNull() ?: 14
        s.backupKeepCount = b.editKeepCount.text?.toString()?.toIntOrNull() ?: 12
        s.backupIncludeLawndesk = b.switchIncludeLawndesk.isChecked
        s.launcherPackage = b.editLauncherPkg.text?.toString().orEmpty()
        s.autoReturnDelayMs = b.editReturnDelay.text?.toString()?.toLongOrNull() ?: 1500L
        s.preferredAbi = abiKeys.getOrElse(b.spinnerAbi.selectedItemPosition) { "auto" }
        s.driveClientId = b.editDriveClientId.text?.toString().orEmpty()
        s.githubToken = b.editGithubToken.text?.toString().orEmpty()
        s.detailedLoggingEnabled = b.switchDetailedLogging.isChecked
        AppLog.detailedEnabled = s.detailedLoggingEnabled
        s.socks5Enabled = b.switchSocks5Enabled.isChecked
        s.socks5Host = b.editSocks5Host.text?.toString().orEmpty()
        s.socks5Port = b.editSocks5Port.text?.toString()?.toIntOrNull() ?: 1080
        s.socks5Username = b.editSocks5User.text?.toString().orEmpty()
        s.socks5Password = b.editSocks5Pass.text?.toString().orEmpty()
        WorkScheduler.scheduleAll(app, s)
        refreshSummary(app)
        if (!silent) toast("Настройки сохранены, расписание обновлено")
    }

    private fun showRestoreDialog(app: UpReInstApp) {
        viewLifecycleOwner.lifecycleScope.launch {
            val bm = BackupManager(app, app.db, app.settings)
            val localFiles = bm.listLocalBackups()
            val driveFiles = if (app.settings.isDriveConnected()) {
                withContext(Dispatchers.IO) {
                    GoogleDriveClient(app.settings).listBackups().getOrDefault(emptyList())
                }
            } else emptyList()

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
        val options = arrayOf("Только база + настройки", "База + настройки + Lawndesk (root)")
        AlertDialog.Builder(requireContext())
            .setTitle("Что восстановить?")
            .setItems(options) { _, which ->
                val withLauncher = which == 1
                runBusy("Восстановление…") {
                    val bm = BackupManager(app, app.db, app.settings)
                    val tmpDriveFile = if (localFile == null) {
                        File(requireContext().cacheDir, "drive_restore.zip")
                    } else null
                    try {
                        val target = localFile ?: run {
                            GoogleDriveClient(app.settings).downloadBackup(isDriveId!!, tmpDriveFile!!).getOrThrow()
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
            1. Открой console.cloud.google.com → создай бесплатный проект.
            2. Включи API: Google Drive API.
            3. OAuth consent screen → External → добавь свой Gmail в Test users.
            4. Credentials → Create Credentials → OAuth Client ID → тип «Desktop app» (или Android с пакетом ru.evilraider.upreinst и SHA-1 ключа).
            5. Скопируй Client ID сюда и нажми «Подключить Диск».
            
            Хранится только доступ к созданной папке UpReInst_Backups (scope: drive.file).
        """.trimIndent()
        AlertDialog.Builder(requireContext())
            .setTitle("Настройка Google Диска")
            .setMessage(guide)
            .setPositiveButton("Понятно", null)
            .show()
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

    private fun runBusy(startMsg: String, block: suspend () -> String) {
        toast(startMsg)
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { block() }.getOrElse { "Ошибка: ${it.message}" }
            }
            if (_binding != null) refreshSummary(requireActivity().application as UpReInstApp)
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
