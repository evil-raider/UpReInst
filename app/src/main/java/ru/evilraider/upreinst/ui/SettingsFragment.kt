package ru.evilraider.upreinst.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.EditText
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.evilraider.upreinst.BuildConfig
import ru.evilraider.upreinst.R
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.backup.BackupManager
import ru.evilraider.upreinst.backup.ExportStorage
import ru.evilraider.upreinst.backup.GoogleDriveClient
import ru.evilraider.upreinst.data.QueueMode
import ru.evilraider.upreinst.data.RulePackManager
import ru.evilraider.upreinst.data.UpdatePolicy
import ru.evilraider.upreinst.databinding.FragmentSettingsBinding
import ru.evilraider.upreinst.net.UpdateEngine
import ru.evilraider.upreinst.root.RootShell
import ru.evilraider.upreinst.sync.DeviceSyncManager
import ru.evilraider.upreinst.util.AppLog
import ru.evilraider.upreinst.util.LinkLauncher
import ru.evilraider.upreinst.util.OperationOutcome
import ru.evilraider.upreinst.util.OperationStatusManager
import ru.evilraider.upreinst.work.WorkScheduler
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val b get() = _binding!!

    private val dateFmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
    private val fileStampFmt = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)
    private var selectedStartHour: Int = 3
    private var selectedStartMinute: Int = 0
    private var isBindingUi = false
    private var unsavedPromptShowing = false

    private val abiKeys = listOf("auto", "arm64-v8a", "armeabi-v7a", "x86_64", "x86", "universal")

    private lateinit var backPressedCallback: OnBackPressedCallback

    private val importRulesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importRulesFromUri(uri)
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importBackupFromUri(uri)
    }

    private val driveAuthLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            OperationStatusManager.postInfo("Авторизация Google Диска отменена")
            return@registerForActivityResult
        }
        val app = requireActivity().application as UpReInstApp
        runCatching {
            Identity.getAuthorizationClient(requireContext())
                .getAuthorizationResultFromIntent(result.data)
        }.onSuccess { authResult ->
            val token = authResult.accessToken.orEmpty()
            if (token.isBlank()) {
                OperationStatusManager.postInfo("Не получен токен доступа Google", isError = true)
            } else {
                completeDriveConnect(app, token)
            }
        }.onFailure { e ->
            AppLog.warn("Drive", "getAuthorizationResultFromIntent failed: ${e.message}")
            if (e is ApiException && e.statusCode == CommonStatusCodes.DEVELOPER_ERROR) {
                OperationStatusManager.postInfo(
                    "Ошибка Android-клиента (код 10): проверь пакет и SHA-1 в Google Cloud",
                    isError = true
                )
            } else {
                OperationStatusManager.postInfo("Ошибка Google Диска: ${e.message}", isError = true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backPressedCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                confirmUnsavedSettingsIfNeeded {
                    isEnabled = false
                    requireActivity().onBackPressedDispatcher.onBackPressed()
                }
            }
        }
        requireActivity().onBackPressedDispatcher.addCallback(this, backPressedCallback)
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
        bindAutoSaveListeners(app)

        // Group 1: Обновление и синхронизация
        b.btnSync.setOnClickListener {
            runBusyOp(
                button = b.btnSync,
                activeLabel = "Синхронизация…",
                opKey = "sync_all",
                startHeadline = "Синхронизация списка…",
                notifTitle = "UpReInst: синхронизация",
                acquireWakeLock = false
            ) { reporter ->
                RootShell.isRootAvailable(useCache = false)
                val res = DeviceSyncManager(app, app.db).syncAll()
                val msg = "Синхр.: новых ${res.addedApps} • обн. ${res.updatedApps} • нет ${res.markedNotInstalled} • KSU ${res.syncedModules}" +
                    (res.rootError?.let { " • Root: $it" } ?: "")
                reporter.log(msg)
                OperationOutcome(msg, hasError = res.rootError != null)
            }
        }
        b.btnCheckAll.setOnClickListener {
            saveSettingsSilent(app)
            runBusyOp(
                button = b.btnCheckAll,
                activeLabel = "Проверка…",
                opKey = "check_all",
                startHeadline = "Проверка обновлений…",
                notifTitle = "UpReInst: проверка обновлений",
                acquireWakeLock = false
            ) { reporter ->
                val all = UpdateEngine(app, app.db, app.settings).checkAll { done, total ->
                    reporter.update("Проверка версий: $done / $total…", done, total)
                }
                val active = all.filterNot { it.isExcluded }
                val ready = active.count { it.hasAutoUpdateReady }
                val up = active.count { it.upstreamUpdateAvailable }
                val errs = active.count { it.lastError.isNotBlank() }
                OperationStatusManager.lastAutoRefreshAtMs = System.currentTimeMillis()
                OperationOutcome(
                    "Проверено: ${all.size} • Обнова: $ready • Форки: $up • Сбоев: $errs",
                    hasError = errs > 0
                )
            }
        }
        b.btnAutoUpdateNow.setOnClickListener {
            saveSettingsSilent(app)
            runBusyOp(
                button = b.btnAutoUpdateNow,
                activeLabel = "Установка автообновлений…",
                opKey = "auto_update_now",
                startHeadline = "Запуск автообновления (Root)…",
                notifTitle = "UpReInst: автообновление",
                acquireWakeLock = true
            ) { reporter ->
                val r = UpdateEngine(app, app.db, app.settings).runAutoUpdateCycle { step, done, total ->
                    reporter.update(step, done, total, logLine = if (step.startsWith("Установка")) step else null)
                }
                OperationOutcome(
                    "Автообновление: проверено ${r.checked} • уст. ${r.installed} • сбоев ${r.failed.size}",
                    hasError = r.failed.isNotEmpty()
                )
            }
        }

        // Group 2: Ручной разбор и записи
        b.btnStartManualQueue.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val items = withContext(Dispatchers.IO) {
                    app.db.getAllRecords().filter {
                        it.shouldAppearInManualQueue() && it.effectiveOpenUrl().isNotBlank()
                    }
                }
                if (items.isEmpty()) {
                    OperationStatusManager.postInfo("Очередь проблем пуста (нет записей со ссылками)")
                } else {
                    withContext(Dispatchers.IO) { app.queueManager.startQueue(items, QueueMode.MANUAL_REVIEW) }
                    OperationStatusManager.postInfo("Запущена очередь проблем (${items.size})")
                }
            }
        }
        b.btnStartFullQueue.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val items = withContext(Dispatchers.IO) {
                    app.db.getAllRecords().filter {
                        !it.isExcluded &&
                            it.updatePolicy != UpdatePolicy.FREEZE &&
                            !it.isEligibleForAutoInstall() &&
                            it.effectiveOpenUrl().isNotBlank()
                    }
                }
                if (items.isEmpty()) {
                    OperationStatusManager.postInfo("Нет ручных записей со ссылками для очереди")
                } else {
                    withContext(Dispatchers.IO) { app.queueManager.startQueue(items, QueueMode.REINSTALL) }
                    OperationStatusManager.postInfo("Запущена очередь ручных (${items.size})")
                }
            }
        }
        b.btnAddManual.setOnClickListener {
            RecordEditorSheet.newInstance(null).show(parentFragmentManager, "add")
        }

        // Group 3: Бэкапы, правила и логи (Blue Tonal, Drive-first with local fallback, no Share sheet)
        b.btnBackupNow.setOnClickListener {
            saveSettingsSilent(app)
            runBusyOp(
                button = b.btnBackupNow,
                activeLabel = "Выгрузка…",
                opKey = "backup_now",
                startHeadline = "Создание бэкапа ZIP…",
                notifTitle = "UpReInst: бэкап",
                acquireWakeLock = true
            ) {
                val res = BackupManager(app, app.db, app.settings).createBackup(uploadToDrive = true)
                res.fold(
                    onSuccess = {
                        val dest = when {
                            app.settings.isDriveConnected() && it.driveUploaded -> "Google Диск"
                            app.settings.isDriveConnected() && !it.driveUploaded -> "локально (сбой Диска: ${it.driveError})"
                            else -> "Downloads/UpReInst"
                        }
                        val ln = if (it.includesLawndesk) "лаунчер OK" else "без лаунчера"
                        OperationOutcome(
                            "Бэкап: $dest • правил ${it.rulesCount} • $ln",
                            hasError = app.settings.isDriveConnected() && !it.driveUploaded
                        )
                    },
                    onFailure = {
                        OperationOutcome("Ошибка бэкапа: ${it.message}", hasError = true)
                    }
                )
            }
        }
        b.btnRestoreBackup.setOnClickListener { showRestoreBackupDialog(app) }
        b.btnExportRules.setOnClickListener { exportRulesToDriveOrLocal(app) }
        b.btnImportRules.setOnClickListener { showImportRulesDialog(app) }
        b.btnShowLog.setOnClickListener { exportLogsToDriveOrLocal(app) }

        // Group 4: Доступы и авторизация
        b.btnDriveConnect.setOnClickListener {
            saveSettingsSilent(app)
            if (app.settings.isDriveConnected()) {
                val snap = ButtonProgressHelper.start(b.btnDriveConnect, "Отключение…")
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        GoogleDriveClient(app, app.settings).disconnect()
                    }
                    if (!isAdded || _binding == null) return@launch
                    ButtonProgressHelper.stop(b.btnDriveConnect, snap)
                    WorkScheduler.scheduleAll(app, app.settings)
                    refreshSummary(app)
                    OperationStatusManager.postInfo("Google Диск отключён")
                }
            } else {
                val availability = GoogleApiAvailability.getInstance()
                    .isGooglePlayServicesAvailable(requireContext())
                if (availability != ConnectionResult.SUCCESS) {
                    OperationStatusManager.postInfo("Google Play Services недоступны", isError = true)
                    return@setOnClickListener
                }
                Identity.getAuthorizationClient(requireActivity())
                    .authorize(GoogleDriveClient.buildAuthorizationRequest(accountEmail = null))
                    .addOnSuccessListener { authResult ->
                        if (!isAdded) return@addOnSuccessListener
                        if (authResult.hasResolution()) {
                            val pi = authResult.pendingIntent
                            if (pi == null) {
                                OperationStatusManager.postInfo(
                                    "Google Play Services не вернул окно авторизации",
                                    isError = true
                                )
                                return@addOnSuccessListener
                            }
                            runCatching {
                                driveAuthLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                            }.onFailure { e ->
                                AppLog.warn("Drive", "launch resolution failed: ${e.message}")
                                OperationStatusManager.postInfo("Ошибка авторизации: ${e.message}", isError = true)
                            }
                        } else {
                            completeDriveConnect(app, authResult.accessToken.orEmpty())
                        }
                    }
                    .addOnFailureListener { e ->
                        AppLog.warn("Drive", "authorize failed: ${e.message}")
                        if (e is ApiException && e.statusCode == CommonStatusCodes.DEVELOPER_ERROR) {
                            OperationStatusManager.postInfo(
                                "Ошибка Android-клиента (код 10): проверь пакет и SHA-1 в Google Cloud",
                                isError = true
                            )
                        } else {
                            OperationStatusManager.postInfo("Ошибка Google Диска: ${e.message}", isError = true)
                        }
                    }
            }
        }
        b.btnDriveGuide.setOnClickListener { showDriveGuideDialog() }
        b.btnFourPdaLogin.setOnClickListener {
            startActivity(Intent(requireContext(), FourPdaLoginActivity::class.java))
        }
        b.btnOverlayPerm.setOnClickListener {
            runCatching {
                val uri = Uri.parse("package:${requireContext().packageName}")
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
            }.onFailure {
                OperationStatusManager.postInfo("Не удалось открыть настройки наложения: ${it.message}", isError = true)
            }
        }

        // Group 5: Время запуска
        b.btnScheduleTime.setOnClickListener {
            android.app.TimePickerDialog(
                requireContext(),
                { _, hour, minute ->
                    selectedStartHour = hour
                    selectedStartMinute = minute
                    b.btnScheduleTime.text = "%02d:%02d".format(hour, minute)
                    if (!isBindingUi) {
                        app.settings.autoUpdateStartHour = hour.coerceIn(0, 23)
                        app.settings.autoUpdateStartMinute = minute.coerceIn(0, 59)
                        WorkScheduler.scheduleAll(app, app.settings, forceReschedule = true)
                        refreshSummary(app)
                        OperationStatusManager.postInfo("Время запуска сохранено: %02d:%02d".format(hour, minute))
                    }
                },
                selectedStartHour,
                selectedStartMinute,
                true
            ).show()
        }

        b.btnGithubTokenGuide.setOnClickListener { showGithubTokenGuideDialog() }
    }

    private fun textFields(): List<EditText> = listOf(
        b.editAutoWeeks,
        b.editManualWeeks,
        b.editBackupWeeks,
        b.editKeepCount,
        b.editLlmStaleDays,
        b.editLauncherPkg,
        b.editReturnDelay,
        b.editGithubToken,
        b.editSocks5Host,
        b.editSocks5Port,
        b.editSocks5User,
        b.editSocks5Pass
    )

    private fun bindAutoSaveListeners(app: UpReInstApp) {
        val s = app.settings
        fun onSwitch(action: () -> Unit) {
            if (isBindingUi) return
            action()
            WorkScheduler.scheduleAll(app, s, forceReschedule = true)
            refreshSummary(app)
        }
        b.switchAutoUpdate.setOnCheckedChangeListener { _, checked -> onSwitch { s.autoUpdateEnabled = checked } }
        b.switchWifiOnly.setOnCheckedChangeListener { _, checked -> onSwitch { s.wifiOnlyAutoUpdate = checked } }
        b.switchChargingOnly.setOnCheckedChangeListener { _, checked -> onSwitch { s.autoUpdateChargingOnly = checked } }
        b.switchManualNotify.setOnCheckedChangeListener { _, checked -> onSwitch { s.manualReviewNotifyEnabled = checked } }
        b.switchAutoBackup.setOnCheckedChangeListener { _, checked -> onSwitch { s.autoBackupEnabled = checked } }
        b.switchIncludeLawndesk.setOnCheckedChangeListener { _, checked -> onSwitch { s.backupIncludeLawndesk = checked } }
        b.switchDetailedLogging.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            s.detailedLoggingEnabled = checked
            AppLog.detailedEnabled = checked
            refreshSummary(app)
        }
        b.switchSocks5Enabled.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            s.socks5Enabled = checked
            refreshSummary(app)
        }

        b.spinnerScheduleDay.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isBindingUi) return
                val clamped = position.coerceIn(0, 7)
                if (s.autoUpdateDayOfWeek != clamped) {
                    s.autoUpdateDayOfWeek = clamped
                    WorkScheduler.scheduleAll(app, s, forceReschedule = true)
                    refreshSummary(app)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        b.spinnerAbi.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isBindingUi) return
                val key = abiKeys.getOrElse(position) { "auto" }
                if (s.preferredAbi != key) {
                    s.preferredAbi = key
                    refreshSummary(app)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!isBindingUi) updateBackCallbackState()
            }
        }
        for (et in textFields()) {
            et.addTextChangedListener(watcher)
            et.setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    commitTextSettings(app, silent = false)
                    v.clearFocus()
                    val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.hideSoftInputFromWindow(v.windowToken, 0)
                    true
                } else false
            }
        }
    }

    private fun updateBackCallbackState() {
        backPressedCallback.isEnabled = isAdded && !isHidden && _binding != null && hasUnsavedTextSettings()
    }

    fun onTabShown() {
        val app = activity?.application as? UpReInstApp ?: return
        if (_binding != null) {
            refreshSummary(app)
            updateBackCallbackState()
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            backPressedCallback.isEnabled = false
        } else {
            onTabShown()
        }
    }

    fun hasUnsavedTextSettings(): Boolean {
        val app = activity?.application as? UpReInstApp ?: return false
        if (_binding == null) return false
        val s = app.settings
        val autoW = (b.editAutoWeeks.text?.toString()?.trim()?.toIntOrNull() ?: 2).coerceIn(1, 26)
        val manW = (b.editManualWeeks.text?.toString()?.trim()?.toIntOrNull() ?: 4).coerceIn(1, 52)
        val bkW = (b.editBackupWeeks.text?.toString()?.trim()?.toIntOrNull() ?: 2).coerceIn(1, 26)
        val keep = (b.editKeepCount.text?.toString()?.trim()?.toIntOrNull() ?: 12).coerceIn(1, 100)
        val llm = (b.editLlmStaleDays.text?.toString()?.trim()?.toIntOrNull() ?: 0).coerceIn(0, 365)
        val retMs = (b.editReturnDelay.text?.toString()?.trim()?.toLongOrNull() ?: 1500L).coerceIn(300L, 15000L)
        val rawPort = b.editSocks5Port.text?.toString()?.trim()?.toIntOrNull()
        val port = if (rawPort != null && rawPort in 1..65535) rawPort else 1080
        val pkg = b.editLauncherPkg.text?.toString()?.trim().orEmpty().ifBlank { "net.ohrz.lawndesk" }
        val host = b.editSocks5Host.text?.toString()?.trim().orEmpty().ifBlank { "127.0.0.1" }
        val user = b.editSocks5User.text?.toString()?.trim().orEmpty()
        val pass = b.editSocks5Pass.text?.toString().orEmpty()
        val token = b.editGithubToken.text?.toString()?.trim().orEmpty()

        return (autoW != s.autoUpdateIntervalWeeks) ||
            (manW != s.manualReviewIntervalWeeks) ||
            (bkW != s.backupIntervalWeeks) ||
            (keep != s.backupKeepCount) ||
            (llm != s.llmStaleDays) ||
            (pkg != s.launcherPackage) ||
            (retMs != s.autoReturnDelayMs) ||
            (token != s.githubToken) ||
            (host != s.socks5Host) ||
            (port != s.socks5Port) ||
            (user != s.socks5Username) ||
            (pass != s.socks5Password)
    }

    fun confirmUnsavedSettingsIfNeeded(onProceed: () -> Unit) {
        val app = activity?.application as? UpReInstApp
        if (app == null || _binding == null || !hasUnsavedTextSettings()) {
            onProceed()
            return
        }
        if (unsavedPromptShowing || !isAdded) return
        unsavedPromptShowing = true
        AlertDialog.Builder(requireContext())
            .setTitle("Несохранённые настройки")
            .setMessage("В полях ввода есть несохранённые изменения. Хотите сохранить настройки?")
            .setPositiveButton("Сохранить") { _, _ ->
                unsavedPromptShowing = false
                if (_binding != null) commitTextSettings(app, silent = false)
                onProceed()
            }
            .setNegativeButton("Не сохранять") { _, _ ->
                unsavedPromptShowing = false
                if (_binding != null) loadFromSettings(app)
                onProceed()
            }
            .setNeutralButton("Отмена") { _, _ ->
                unsavedPromptShowing = false
                updateBackCallbackState()
            }
            .setOnCancelListener {
                unsavedPromptShowing = false
                updateBackCallbackState()
            }
            .show()
    }

    private fun saveSettingsSilent(app: UpReInstApp) {
        if (_binding == null || !hasUnsavedTextSettings()) return
        commitTextSettings(app, silent = true)
    }

    private fun commitTextSettings(app: UpReInstApp, silent: Boolean) {
        val s = app.settings
        s.autoUpdateIntervalWeeks = b.editAutoWeeks.text?.toString()?.trim()?.toIntOrNull() ?: 2
        s.manualReviewIntervalWeeks = b.editManualWeeks.text?.toString()?.trim()?.toIntOrNull() ?: 4
        s.llmStaleDays = b.editLlmStaleDays.text?.toString()?.trim()?.toIntOrNull() ?: 0
        s.backupIntervalWeeks = b.editBackupWeeks.text?.toString()?.trim()?.toIntOrNull() ?: 2
        s.backupKeepCount = b.editKeepCount.text?.toString()?.trim()?.toIntOrNull() ?: 12
        s.launcherPackage = b.editLauncherPkg.text?.toString().orEmpty()
        s.autoReturnDelayMs = b.editReturnDelay.text?.toString()?.trim()?.toLongOrNull() ?: 1500L
        s.githubToken = b.editGithubToken.text?.toString().orEmpty()
        s.socks5Host = b.editSocks5Host.text?.toString().orEmpty()
        val parsedPort = b.editSocks5Port.text?.toString()?.trim()?.toIntOrNull()
        s.socks5Port = if (parsedPort != null && parsedPort in 1..65535) parsedPort else 1080
        s.socks5Username = b.editSocks5User.text?.toString().orEmpty()
        s.socks5Password = b.editSocks5Pass.text?.toString().orEmpty()

        isBindingUi = true
        try {
            b.editAutoWeeks.setText(s.autoUpdateIntervalWeeks.toString())
            b.editManualWeeks.setText(s.manualReviewIntervalWeeks.toString())
            b.editLlmStaleDays.setText(s.llmStaleDays.toString())
            b.editBackupWeeks.setText(s.backupIntervalWeeks.toString())
            b.editKeepCount.setText(s.backupKeepCount.toString())
            b.editLauncherPkg.setText(s.launcherPackage)
            b.editReturnDelay.setText(s.autoReturnDelayMs.toString())
            b.editSocks5Host.setText(s.socks5Host)
            b.editSocks5Port.setText(s.socks5Port.toString())
        } finally {
            isBindingUi = false
        }
        updateBackCallbackState()
        WorkScheduler.scheduleAll(app, s, forceReschedule = !silent)
        refreshSummary(app)
        if (!silent) OperationStatusManager.postInfo("Настройки сохранены, расписание обновлено")
    }

    private fun showRestoreBackupDialog(app: UpReInstApp) {
        val snap = ButtonProgressHelper.start(b.btnRestoreBackup, "Поиск…")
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
            ButtonProgressHelper.stop(b.btnRestoreBackup, snap)

            val labels = mutableListOf<String>()
            val actions = mutableListOf<() -> Unit>()

            for (df in driveFiles) {
                labels.add("[Диск] ${df.name} (${df.sizeBytes / 1024} КБ)")
                actions.add { confirmRestore(app, null, isDriveId = df.id) }
            }
            for (f in localFiles) {
                labels.add("[Локально] ${f.name} (${f.length() / 1024} КБ)")
                actions.add { confirmRestore(app, f, isDriveId = null) }
            }
            labels.add("Выбрать ZIP из памяти телефона…")
            actions.add {
                runCatching {
                    importBackupLauncher.launch(arrayOf("application/zip", "*/*"))
                }.onFailure {
                    OperationStatusManager.postInfo("Нет файлового менеджера: ${it.message}", isError = true)
                }
            }

            AlertDialog.Builder(requireContext())
                .setTitle("Восстановить бэкап")
                .setItems(labels.toTypedArray()) { _, idx -> actions[idx].invoke() }
                .setNegativeButton("Отмена", null)
                .show()
        }
    }

    private fun importBackupFromUri(uri: Uri) {
        val app = requireActivity().application as UpReInstApp
        viewLifecycleOwner.lifecycleScope.launch {
            val tmpFile = withContext(Dispatchers.IO) {
                runCatching {
                    val out = File(app.cacheDir, "picked_backup_${System.currentTimeMillis()}.zip")
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    } ?: throw IllegalStateException("Не удалось прочитать файл")
                    out
                }
            }
            if (!isAdded || _binding == null) return@launch
            tmpFile.onSuccess { f ->
                confirmRestore(app, f, isDriveId = null, deleteAfter = true)
            }.onFailure { err ->
                OperationStatusManager.postInfo("Ошибка чтения бэкапа: ${err.message}", isError = true)
            }
        }
    }

    private fun confirmRestore(
        app: UpReInstApp,
        localFile: File?,
        isDriveId: String?,
        deleteAfter: Boolean = false
    ) {
        val options = arrayOf("База + настройки + правила", "База + настройки + правила + лаунчер (Root)")
        AlertDialog.Builder(requireContext())
            .setTitle("Что восстановить?")
            .setItems(options) { _, which ->
                val withLauncher = which == 1
                runBusyOp(
                    button = b.btnRestoreBackup,
                    activeLabel = "Восстановление…",
                    opKey = "restore_backup",
                    startHeadline = "Восстановление бэкапа…",
                    notifTitle = "UpReInst: восстановление",
                    acquireWakeLock = true,
                    reloadSettingsAfter = true
                ) {
                    val bm = BackupManager(app, app.db, app.settings)
                    val tmpDriveFile = if (localFile == null) {
                        File(app.cacheDir, "drive_restore_${System.currentTimeMillis()}.zip")
                    } else null
                    try {
                        val target = localFile ?: run {
                            GoogleDriveClient(app, app.settings).downloadFile(isDriveId!!, tmpDriveFile!!).getOrThrow()
                        }
                        bm.restoreFromZip(target, restoreLawndesk = withLauncher).fold(
                            onSuccess = { OperationOutcome(it, hasError = false) },
                            onFailure = { OperationOutcome("Ошибка восстановления: ${it.message}", hasError = true) }
                        )
                    } finally {
                        tmpDriveFile?.let { runCatching { it.delete() } }
                        if (deleteAfter) localFile?.let { runCatching { it.delete() } }
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun exportRulesToDriveOrLocal(app: UpReInstApp) {
        val withRules = app.db.recordsFlow.value.filter { it.customRule != null }
        if (withRules.isEmpty()) {
            OperationStatusManager.postInfo("Нет правил для выгрузки")
            return
        }
        runBusyOp(
            button = b.btnExportRules,
            activeLabel = "Выгрузка…",
            opKey = "export_rules",
            startHeadline = "Выгрузка правил (${withRules.size} шт.)…",
            notifTitle = "UpReInst: правила",
            acquireWakeLock = false
        ) {
            val json = RulePackManager.exportRulesJson(withRules)
            val stamp = fileStampFmt.format(Date())
            val dir = ExportStorage.rulesDir(app)
            val outFile = File(dir, "${GoogleDriveClient.PREFIX_RULES}$stamp.json")
            outFile.writeText(json, Charsets.UTF_8)
            ExportStorage.rotateDir(dir, app.settings.backupKeepCount)

            if (app.settings.isDriveConnected()) {
                val up = GoogleDriveClient(app, app.settings).uploadFileAndRotate(
                    file = outFile,
                    mimeType = "application/json",
                    rotationPrefix = GoogleDriveClient.PREFIX_RULES,
                    keepCount = app.settings.backupKeepCount
                )
                if (up.isSuccess) {
                    OperationOutcome("Правила выгружены на Google Диск: ${outFile.name}")
                } else {
                    val loc = ExportStorage.mirrorToPublicDownloads(app, outFile, "application/json")
                    OperationOutcome("Сбой Диска (${up.exceptionOrNull()?.message}), сохранено в $loc", hasError = true)
                }
            } else {
                val loc = ExportStorage.mirrorToPublicDownloads(app, outFile, "application/json")
                OperationOutcome("Правила сохранены локально: $loc")
            }
        }
    }

    private fun showImportRulesDialog(app: UpReInstApp) {
        val snap = ButtonProgressHelper.start(b.btnImportRules, "Поиск…")
        viewLifecycleOwner.lifecycleScope.launch {
            val (localFiles, driveFiles) = withContext(Dispatchers.IO) {
                val local = ExportStorage.listLocalRulesFiles(app)
                val drive = if (app.settings.isDriveConnected()) {
                    GoogleDriveClient(app, app.settings).listRulesFiles().getOrDefault(emptyList())
                } else emptyList()
                local to drive
            }
            if (!isAdded || _binding == null) return@launch
            ButtonProgressHelper.stop(b.btnImportRules, snap)

            val labels = mutableListOf<String>()
            val actions = mutableListOf<() -> Unit>()

            for (df in driveFiles) {
                labels.add("[Диск] ${df.name} (${df.sizeBytes / 1024} КБ)")
                actions.add { importRulesFromDrive(app, df.id, df.name) }
            }
            for (f in localFiles) {
                labels.add("[Локально] ${f.name} (${f.length() / 1024} КБ)")
                actions.add { importRulesFromLocalFile(app, f) }
            }
            labels.add("Выбрать .json / .zip из памяти телефона…")
            actions.add {
                runCatching {
                    importRulesLauncher.launch(arrayOf("application/json", "application/zip", "text/plain", "*/*"))
                }.onFailure {
                    OperationStatusManager.postInfo("Нет файлового менеджера: ${it.message}", isError = true)
                }
            }

            AlertDialog.Builder(requireContext())
                .setTitle("Импортировать правила")
                .setItems(labels.toTypedArray()) { _, idx -> actions[idx].invoke() }
                .setNegativeButton("Отмена", null)
                .show()
        }
    }

    private fun importRulesFromDrive(app: UpReInstApp, fileId: String, fileName: String) {
        runBusyOp(
            button = b.btnImportRules,
            activeLabel = "Импорт…",
            opKey = "import_rules",
            startHeadline = "Загрузка правил с Диска…",
            notifTitle = "UpReInst: импорт правил",
            acquireWakeLock = false
        ) {
            val tmp = File(app.cacheDir, "drive_rules_${System.currentTimeMillis()}.json")
            try {
                GoogleDriveClient(app, app.settings).downloadFile(fileId, tmp).getOrThrow()
                val bytes = tmp.readBytes()
                applyImportedRulesBytes(app, bytes, fileName)
            } finally {
                runCatching { tmp.delete() }
            }
        }
    }

    private fun importRulesFromLocalFile(app: UpReInstApp, file: File) {
        runBusyOp(
            button = b.btnImportRules,
            activeLabel = "Импорт…",
            opKey = "import_rules",
            startHeadline = "Импорт правил из файла…",
            notifTitle = "UpReInst: импорт правил",
            acquireWakeLock = false
        ) {
            val bytes = file.readBytes()
            applyImportedRulesBytes(app, bytes, file.name)
        }
    }

    private fun importRulesFromUri(uri: Uri) {
        val app = requireActivity().application as UpReInstApp
        runBusyOp(
            button = b.btnImportRules,
            activeLabel = "Импорт…",
            opKey = "import_rules",
            startHeadline = "Импорт правил…",
            notifTitle = "UpReInst: импорт правил",
            acquireWakeLock = false
        ) {
            val bytes = app.contentResolver.openInputStream(uri)?.use { input ->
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
            applyImportedRulesBytes(app, bytes, uri.lastPathSegment.orEmpty())
        }
    }

    private fun applyImportedRulesBytes(app: UpReInstApp, bytes: ByteArray, fileName: String): OperationOutcome {
        val rules = RulePackManager.parseRulePackBytes(bytes, fileName).getOrThrow()
        val summary = RulePackManager.importRulesIntoDb(rules, app.db)
        AppLog.log("Rules", "import updated=${summary.updatedCount} created=${summary.createdCount} skipped=${summary.skippedCount}")
        val msg = buildString {
            append("Правила: обн. ${summary.updatedCount}, нов. ${summary.createdCount}")
            if (summary.skippedCount > 0) append(", проп. ${summary.skippedCount}")
        }
        return OperationOutcome(msg, hasError = false)
    }

    private fun exportLogsToDriveOrLocal(app: UpReInstApp) {
        runBusyOp(
            button = b.btnShowLog,
            activeLabel = "Выгрузка…",
            opKey = "export_logs",
            startHeadline = "Формирование архива логов…",
            notifTitle = "UpReInst: логи",
            acquireWakeLock = false
        ) {
            val stamp = fileStampFmt.format(Date())
            val dir = ExportStorage.logsExportDir(app)
            val outZip = File(dir, "${GoogleDriveClient.PREFIX_LOGS}$stamp.zip")
            AppLog.exportLogsZip(app, app.settings, outZip)
            ExportStorage.rotateDir(dir, app.settings.backupKeepCount)

            if (app.settings.isDriveConnected()) {
                val up = GoogleDriveClient(app, app.settings).uploadFileAndRotate(
                    file = outZip,
                    mimeType = "application/zip",
                    rotationPrefix = GoogleDriveClient.PREFIX_LOGS,
                    keepCount = app.settings.backupKeepCount
                )
                if (up.isSuccess) {
                    OperationOutcome("Логи выгружены на Google Диск: ${outZip.name} (${outZip.length() / 1024} КБ)")
                } else {
                    val loc = ExportStorage.mirrorToPublicDownloads(app, outZip, "application/zip")
                    OperationOutcome("Сбой Диска (${up.exceptionOrNull()?.message}), сохранено в $loc", hasError = true)
                }
            } else {
                val loc = ExportStorage.mirrorToPublicDownloads(app, outZip, "application/zip")
                OperationOutcome("Логи сохранены локально: $loc (${outZip.length() / 1024} КБ)")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val app = requireActivity().application as UpReInstApp
        if (_binding != null) {
            refreshSummary(app)
            updateBackCallbackState()
        }
    }

    private fun loadFromSettings(app: UpReInstApp) {
        val s = app.settings
        isBindingUi = true
        try {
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
                "Авто (по процессору телефона)",
                "arm64-v8a / ARMv8 (64-bit)",
                "armeabi-v7a / ARMv7 (32-bit)",
                "x86_64 / x64",
                "x86 (32-bit)",
                "Universal (универсальный)"
            )
            b.spinnerAbi.adapter = android.widget.ArrayAdapter(
                requireContext(),
                android.R.layout.simple_spinner_dropdown_item,
                abiOptions
            )
            val curAbiIdx = abiKeys.indexOf(s.preferredAbi).coerceAtLeast(0)
            b.spinnerAbi.setSelection(curAbiIdx)

            b.editGithubToken.setText(s.githubToken)
            b.switchDetailedLogging.isChecked = s.detailedLoggingEnabled
            b.switchSocks5Enabled.isChecked = s.socks5Enabled
            b.editSocks5Host.setText(s.socks5Host)
            b.editSocks5Port.setText(s.socks5Port.toString())
            b.editSocks5User.setText(s.socks5Username)
            b.editSocks5Pass.setText(s.socks5Password)
            b.versionFooter.text = "UpReInst v${BuildConfig.VERSION_NAME} (Root-only)"
        } finally {
            isBindingUi = false
        }
        updateBackCallbackState()
        refreshSummary(app)
    }

    private fun refreshSummary(app: UpReInstApp) {
        val s = app.settings
        fun fmt(ts: Long) = if (ts > 0L) dateFmt.format(Date(ts)) else "—"
        val all = app.db.recordsFlow.value
        val ruleCount = all.count { it.customRule?.enabled == true }
        val excludedCount = all.count { it.isExcluded }
        val llmInfo = if (s.llmStaleDays > 0) "${s.llmStaleDays} дн." else "по режиму"
        val dayText = WorkScheduler.dayOfWeekLabel(s.autoUpdateDayOfWeek)
        val timeText = "%02d:%02d".format(s.autoUpdateStartHour, s.autoUpdateStartMinute)
        val flags = buildList {
            if (s.wifiOnlyAutoUpdate) add("Wi-Fi")
            if (s.autoUpdateChargingOnly) add("зарядка")
        }.joinToString(" + ").ifBlank { "без ограничений" }
        val deferredInfo = buildList {
            val ad = s.getDeferCount(WorkScheduler.TASK_AUTO_UPDATE)
            val md = s.getDeferCount(WorkScheduler.TASK_MANUAL_REVIEW)
            val bd = s.getDeferCount(WorkScheduler.TASK_BACKUP)
            if (ad > 0) add("авто $ad/3")
            if (md > 0) add("ревизия $md/3")
            if (bd > 0) add("бэкап $bd/3")
        }.joinToString(", ")
        val proxyInfo = if (s.isSocks5Active()) "${s.socks5Host}:${s.socks5Port}" else "выкл."
        val logInfo = if (s.detailedLoggingEnabled) "подробный" else "обычный"

        val connected = s.isDriveConnected()
        b.driveStatusText.text = if (connected) {
            "Google Диск: подключён (${s.driveConnectedEmail.ifBlank { "аккаунт Google" }})"
        } else {
            "Google Диск: не подключён (выгрузки идут в Downloads/UpReInst)"
        }
        b.btnDriveConnect.text = if (connected) "Отключить Google Диск" else "Подключить Google Диск"
        val driveColor = ContextCompat.getColor(
            requireContext(),
            if (connected) R.color.status_err_text else R.color.pill_neutral_text
        )
        b.btnDriveConnect.setTextColor(driveColor)
        b.btnDriveConnect.strokeColor = ColorStateList.valueOf(driveColor)

        viewLifecycleOwner.lifecycleScope.launch {
            val (localCount, logDays) = withContext(Dispatchers.IO) {
                BackupManager(app, app.db, s).listLocalBackups().size to AppLog.listLogFiles().size
            }
            if (_binding == null || !isAdded) return@launch
            val rootText = if (RootShell.lastRootCheckOk) "OK" else "не подтверждён"
            val driveText = if (connected) "подключён (${fmt(s.lastDriveBackupEpochMs)})" else "не подключён"
            val cookieText = if (s.fourPdaCookie.isNotBlank()) "вход выполнен" else "нет входа"
            val ghText = if (s.githubToken.isNotBlank()) "токен задан" else "без токена"
            val overlayText = if (app.queueManager.canDrawOverlays()) "разрешён" else "нет права"
            b.statusSummary.text = buildString {
                appendLine("Система: Root $rootText • Архитектура ${s.preferredAbi}")
                appendLine("База: записей ${all.size} • правил $ruleCount • исключено $excludedCount")
                appendLine("График: $dayText, $timeText ($flags)")
                if (deferredInfo.isNotBlank()) appendLine("Отложено: $deferredInfo")
                appendLine("Интервалы: авто ${s.autoUpdateIntervalWeeks} нед. • ревизия ${s.manualReviewIntervalWeeks} нед. • бэкап ${s.backupIntervalWeeks} нед. • LLM $llmInfo")
                appendLine("Запуски: автообновление ${fmt(s.lastAutoUpdateEpochMs)} • ревизия ${fmt(s.lastManualNotifyEpochMs)}")
                appendLine("Бэкапы: локально $localCount/${s.backupKeepCount} (${fmt(s.lastBackupEpochMs)}) • Диск $driveText")
                appendLine("Доступы: 4PDA $cookieText • GitHub $ghText • оверлей $overlayText")
                append("Сеть и лог: SOCKS5 $proxyInfo • журнал $logInfo ($logDays/90 дн.)")
            }
        }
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
                OperationStatusManager.postInfo("Google Диск подключён$suffix")
            }.onFailure { e ->
                OperationStatusManager.postInfo("Ошибка подключения Диска: ${e.message}", isError = true)
            }
        }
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
            5. Копировать Client ID в приложение НЕ нужно — просто нажми «Подключить Google Диск» и выбери аккаунт.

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
            5. Нажми «Generate token», скопируй строку вида ghp_... (или github_pat_... для Fine-grained), вставь в поле и нажми «Готово» на клавиатуре.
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

    private fun runBusyOp(
        button: MaterialButton,
        activeLabel: String,
        opKey: String,
        startHeadline: String,
        notifTitle: String,
        acquireWakeLock: Boolean,
        reloadSettingsAfter: Boolean = false,
        block: suspend (ru.evilraider.upreinst.util.ProgressReporter) -> OperationOutcome
    ) {
        val app = requireActivity().application as UpReInstApp
        val btnSnap = ButtonProgressHelper.start(button, activeLabel)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                OperationStatusManager.runOperation(
                    context = app,
                    opKey = opKey,
                    startHeadline = startHeadline,
                    notifTitle = notifTitle,
                    showNotification = true,
                    acquireWakeLock = acquireWakeLock
                ) { reporter ->
                    withContext(Dispatchers.IO) {
                        block(reporter)
                    }
                }
            } finally {
                if (_binding != null && isAdded) {
                    ButtonProgressHelper.stop(button, btnSnap)
                    if (reloadSettingsAfter) loadFromSettings(app) else refreshSummary(app)
                }
            }
        }
    }

    override fun onDestroyView() {
        backPressedCallback.isEnabled = false
        _binding = null
        super.onDestroyView()
    }
}
