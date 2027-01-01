package ru.evilraider.upreinst.ui

import android.app.Dialog
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.EntryType
import ru.evilraider.upreinst.data.InstallState
import ru.evilraider.upreinst.data.SourceType
import ru.evilraider.upreinst.data.UpdatePolicy
import ru.evilraider.upreinst.databinding.SheetEditRecordBinding
import ru.evilraider.upreinst.net.SourceClients
import ru.evilraider.upreinst.net.UpdateEngine
import ru.evilraider.upreinst.util.LinkLauncher
import ru.evilraider.upreinst.util.OperationOutcome
import ru.evilraider.upreinst.util.OperationStatusManager
import java.util.UUID

class RecordEditorSheet : BottomSheetDialogFragment() {

    private var _binding: SheetEditRecordBinding? = null
    private val b get() = _binding!!

    private var existing: AppRecord? = null
    private var initialSnapshot: FormSnapshot? = null
    private var allowCloseWithoutPrompt = false
    private var promptShowing = false

    private data class FormSnapshot(
        val name: String,
        val pkg: String,
        val entryTypeIdx: Int,
        val sourceTypeIdx: Int,
        val policyIdx: Int,
        val isLlm: Boolean,
        val sourceUrl: String,
        val backupUrl: String,
        val upstreamRepo: String,
        val regex1: String,
        val regex2: String,
        val regex3: String,
        val note: String
    )

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState) as BottomSheetDialog
        isCancelable = false
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            dialog.findViewById<View>(com.google.android.material.R.id.touch_outside)
                ?.setOnClickListener { attemptClose() }
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (sheet != null) {
                val behavior = BottomSheetBehavior.from(sheet)
                behavior.isHideable = true
                behavior.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
                    override fun onStateChanged(bottomSheet: View, newState: Int) {
                        if (_binding == null || !isAdded) return
                        if (newState == BottomSheetBehavior.STATE_HIDDEN && !allowCloseWithoutPrompt) {
                            behavior.state = BottomSheetBehavior.STATE_EXPANDED
                            attemptClose()
                        }
                    }

                    override fun onSlide(bottomSheet: View, slideOffset: Float) {}
                })
            }
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                attemptClose()
                true
            } else {
                false
            }
        }
        return dialog
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = SheetEditRecordBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val app = requireActivity().application as UpReInstApp
        val id = arguments?.getString(ARG_RECORD_ID)
        existing = id?.let { app.db.getById(it) }
        val rec = existing

        val entryTypes = EntryType.entries
        val sourceTypes = SourceType.entries
        val policies = UpdatePolicy.entries

        b.spinnerEntryType.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item, entryTypes.map { it.label }
        )
        b.spinnerSourceType.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item, sourceTypes.map { it.label }
        )
        b.spinnerPolicy.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item, policies.map { it.label }
        )

        b.btnProbePlay.setOnClickListener { probeStore(isPlay = true, sourceTypes = sourceTypes, policies = policies) }
        b.btnProbeRuStore.setOnClickListener { probeStore(isPlay = false, sourceTypes = sourceTypes, policies = policies) }

        if (rec != null) {
            // App title button launches the installed app (source link is in column 2 of the main list)
            b.btnSheetTitleOpen.text = rec.displayName
            b.btnSheetTitleOpen.setOnClickListener {
                LinkLauncher.openInstalledApp(requireContext(), rec.packageOrModuleId, rec.entryType)
                    .onFailure { toast(it.message ?: "Не удалось запустить приложение") }
            }
            b.sheetPackageReadonly.visibility = View.VISIBLE
            b.sheetPackageReadonly.text = rec.packageOrModuleId.ifBlank { "Без packageName" }
            b.layoutNewPackage.visibility = View.GONE

            val statusLines = buildList {
                add(rec.installState.label)
                if (rec.installedVersion.isNotBlank()) add("Уст.: ${rec.installedVersion}")
                if (rec.latestVersion.isNotBlank()) add("Посл.: ${rec.latestVersion}")
                if (rec.latestUpstreamVersion.isNotBlank()) add("Апстрим: ${rec.latestUpstreamVersion}")
                if (rec.isLlm) add("LLM (${rec.llmDaysSinceUpdate()}д без обновл.)")
                if (rec.isPlayAutoUpdateOff) add("Автообн. в GPlay: выкл.")
                if (rec.isExcluded) add("Исключено")
                if (rec.customRule?.enabled == true) add("Правило: вкл.")
                if (rec.manualReason.isNotBlank()) add("Причина: ${rec.manualReason}")
                if (rec.lastError.isNotBlank()) add("Ошибка: ${rec.lastError}")
                if (rec.deferredUntilManualCycle) add("Отложено до след. ревизии")
            }
            b.sheetStatus.text = statusLines.joinToString(" • ")

            b.spinnerEntryType.setSelection(entryTypes.indexOf(rec.entryType).coerceAtLeast(0))
            b.spinnerSourceType.setSelection(sourceTypes.indexOf(rec.sourceType).coerceAtLeast(0))
            b.spinnerPolicy.setSelection(policies.indexOf(rec.updatePolicy).coerceAtLeast(0))
            b.checkIsLlm.isChecked = rec.isLlm
            b.editSourceUrl.setText(rec.sourceUrl)
            b.editBackupUrl.setText(rec.backupSourceUrl)
            b.editUpstreamRepo.setText(rec.upstreamRepo)
            b.editAssetRegex.setText(rec.assetRegex)
            b.editAssetRegex2.setText(rec.assetRegex2)
            b.editAssetRegex3.setText(rec.assetRegex3)
            b.editNote.setText(rec.note)

            if (rec.upstreamRepo.isNotBlank()) {
                b.btnSheetUpstream.visibility = View.VISIBLE
                b.btnSheetUpstream.setOnClickListener {
                    val url = rec.upstreamCompareUrl()
                    if (url.isNotBlank()) LinkLauncher.openUrl(requireContext(), url)
                }
            }
            b.btnSheetCapture.setOnClickListener {
                val formRec = buildRecordFromForm(rec.id)
                existing = formRec
                initialSnapshot = captureFormSnapshot()
                val url = formRec.effectiveOpenUrl().ifBlank { "https://4pda.to/forum/" }
                app.appScope.launch { app.db.upsert(formRec) }
                startActivity(SourceCaptureActivity.createIntent(requireContext(), formRec.id, url))
            }
            b.btnSheetDefer.text = if (rec.deferredUntilManualCycle) "Вернуть в очередь" else "Отложить проверку"
            if (UpdateEngine.canRunFullCycleReason(rec) != null) {
                b.btnSheetRunCycle.alpha = 0.45f
            }
            b.btnSheetRunCycle.setOnClickListener {
                val updatedInput = buildRecordFromForm(rec.id)
                val blockReason = UpdateEngine.canRunFullCycleReason(updatedInput)
                if (blockReason != null) {
                    toast(blockReason)
                    return@setOnClickListener
                }
                existing = updatedInput
                initialSnapshot = captureFormSnapshot()
                val btnSnap = ButtonProgressHelper.start(b.btnSheetRunCycle, "Выполнение…")
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { app.db.upsert(updatedInput) }
                    val outcome = try {
                        OperationStatusManager.runOperation(
                            context = app,
                            opKey = "sheet:${updatedInput.id}",
                            startHeadline = "Проверка и установка: ${updatedInput.displayName}…",
                            notifTitle = updatedInput.displayName,
                            showNotification = true,
                            acquireWakeLock = true
                        ) { reporter ->
                            val result = withContext(Dispatchers.IO) {
                                UpdateEngine(app, app.db, app.settings).runFullCycleForRecord(updatedInput) { step ->
                                    reporter.update(step, logLine = step)
                                }
                            }
                            if (isAdded && _binding != null) {
                                existing = result.record
                                if (result.installed) {
                                    allowCloseWithoutPrompt = true
                                    dismissAllowingStateLoss()
                                } else if (result.fourPdaCandidates.isNotEmpty()) {
                                    FourPdaCandidatePicker.show(
                                        requireContext(),
                                        viewLifecycleOwner.lifecycleScope,
                                        app,
                                        result.record,
                                        result.fourPdaCandidates
                                    ) {
                                        if (isAdded) {
                                            allowCloseWithoutPrompt = true
                                            dismissAllowingStateLoss()
                                        }
                                    }
                                } else if (result.success) {
                                    allowCloseWithoutPrompt = true
                                    dismissAllowingStateLoss()
                                }
                            }
                            OperationOutcome(
                                headline = "${updatedInput.displayName}: ${result.message}",
                                hasError = !result.success && !result.installed
                            )
                        }
                    } finally {
                        if (_binding != null && isAdded) {
                            ButtonProgressHelper.stop(b.btnSheetRunCycle, btnSnap)
                        }
                    }
                    if (_binding != null && isAdded && outcome.hasError) {
                        b.sheetLiveStatus.visibility = View.VISIBLE
                        b.sheetLiveStatus.text = outcome.headline
                    }
                }
            }
            b.btnSheetDefer.setOnClickListener {
                val latest = existing ?: rec
                val newDefer = !latest.deferredUntilManualCycle
                app.appScope.launch {
                    app.db.upsert(
                        latest.copy(
                            deferredUntilManualCycle = newDefer,
                            deferredAtEpochMs = if (newDefer) System.currentTimeMillis() else 0L
                        )
                    )
                }
                toast(if (newDefer) "Отложено до следующей ручной ревизии" else "Возвращено в ручную очередь")
                allowCloseWithoutPrompt = true
                dismissAllowingStateLoss()
            }
            b.btnSheetDelete.setOnClickListener {
                app.appScope.launch { app.db.delete(rec.id) }
                toast("Запись удалена из базы")
                allowCloseWithoutPrompt = true
                dismissAllowingStateLoss()
            }
        } else {
            b.btnSheetTitleOpen.text = "Новая запись"
            b.sheetPackageReadonly.visibility = View.GONE
            b.layoutNewPackage.visibility = View.VISIBLE
            b.sheetStatus.text = "Укажи имя, пакет и источник"
            b.btnSheetRunCycle.visibility = View.GONE
            b.btnSheetCapture.visibility = View.GONE
            b.btnSheetDefer.visibility = View.GONE
            b.btnSheetDelete.visibility = View.GONE
            b.spinnerSourceType.setSelection(sourceTypes.indexOf(SourceType.FOUR_PDA))
            b.spinnerPolicy.setSelection(policies.indexOf(UpdatePolicy.AUTO).coerceAtLeast(0))
        }

        b.btnSheetSave.setOnClickListener { saveAndClose() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                OperationStatusManager.state.collect { state ->
                    if (_binding == null) return@collect
                    if (state.isRunning && (state.opKey.startsWith("sheet:") || state.opKey.startsWith("4pda:"))) {
                        b.sheetLiveStatus.visibility = View.VISIBLE
                        b.sheetLiveStatus.text = state.headline
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        initialSnapshot?.let { s ->
            outState.putStringArrayList(
                KEY_INITIAL_SNAPSHOT,
                arrayListOf(
                    s.name, s.pkg, s.entryTypeIdx.toString(), s.sourceTypeIdx.toString(),
                    s.policyIdx.toString(), s.isLlm.toString(), s.sourceUrl, s.backupUrl,
                    s.upstreamRepo, s.regex1, s.regex2, s.regex3, s.note
                )
            )
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        val restored = savedInstanceState?.getStringArrayList(KEY_INITIAL_SNAPSHOT)
        initialSnapshot = if (restored != null && restored.size == 13) {
            FormSnapshot(
                name = restored[0],
                pkg = restored[1],
                entryTypeIdx = restored[2].toIntOrNull() ?: 0,
                sourceTypeIdx = restored[3].toIntOrNull() ?: 0,
                policyIdx = restored[4].toIntOrNull() ?: 0,
                isLlm = restored[5].toBoolean(),
                sourceUrl = restored[6],
                backupUrl = restored[7],
                upstreamRepo = restored[8],
                regex1 = restored[9],
                regex2 = restored[10],
                regex3 = restored[11],
                note = restored[12]
            )
        } else {
            captureFormSnapshot()
        }
    }

    private fun probeStore(
        isPlay: Boolean,
        sourceTypes: List<SourceType>,
        policies: List<UpdatePolicy>
    ) {
        val pkg = existing?.packageOrModuleId?.trim().orEmpty()
            .ifBlank { b.editPackage.text?.toString()?.trim().orEmpty() }
        if (pkg.isBlank()) {
            toast("Укажи packageName для поиска в магазине")
            return
        }
        val targetBtn = if (isPlay) b.btnProbePlay else b.btnProbeRuStore
        val btnSnap = ButtonProgressHelper.start(targetBtn, "Поиск…")
        toast(if (isPlay) "Ищу $pkg в Google Play…" else "Ищу $pkg в RuStore…")

        viewLifecycleOwner.lifecycleScope.launch {
            if (isPlay) {
                val res = withContext(Dispatchers.IO) { SourceClients.probeGooglePlay(pkg) }
                if (!isAdded || _binding == null) return@launch
                ButtonProgressHelper.stop(targetBtn, btnSnap)
                res.onSuccess { info ->
                    val playUrl = "https://play.google.com/store/apps/details?id=$pkg"
                    val msg = buildString {
                        appendLine("Найдено в Google Play:")
                        appendLine(info.title)
                        appendLine("Пакет: $pkg")
                        if (info.updatedLabel.isNotBlank()) appendLine("Обновлено: ${info.updatedLabel}")
                        appendLine()
                        append("Привязать к Google Play (режим «Авто — сам магазин»)?")
                    }
                    AlertDialog.Builder(requireContext())
                        .setTitle("Google Play")
                        .setMessage(msg)
                        .setPositiveButton("Привязать") { _, _ ->
                            if (!isAdded || _binding == null) return@setPositiveButton
                            b.spinnerSourceType.setSelection(sourceTypes.indexOf(SourceType.GOOGLE_PLAY).coerceAtLeast(0))
                            b.spinnerPolicy.setSelection(policies.indexOf(UpdatePolicy.STORE_AUTO).coerceAtLeast(0))
                            b.editSourceUrl.setText(playUrl)
                            val title = existing?.displayName ?: info.title
                            b.btnSheetTitleOpen.text = title
                            if (existing == null && b.editName.text.isNullOrBlank()) {
                                b.editName.setText(info.title)
                            }
                            toast("Привязано к Google Play — нажми «Сохранить»")
                        }
                        .setNegativeButton("Отмена", null)
                        .show()
                }.onFailure { err ->
                    toast("Не найдено в Google Play: ${err.message}")
                }
            } else {
                val res = withContext(Dispatchers.IO) { SourceClients.fetchRuStoreInfo(pkg) }
                if (!isAdded || _binding == null) return@launch
                ButtonProgressHelper.stop(targetBtn, btnSnap)
                res.onSuccess { info ->
                    val rsUrl = "https://www.rustore.ru/catalog/app/$pkg"
                    val dateStr = if (info.updatedAtEpochMs > 0L) {
                        java.time.Instant.ofEpochMilli(info.updatedAtEpochMs).toString().take(10)
                    } else ""
                    val msg = buildString {
                        appendLine("Найдено в RuStore:")
                        if (info.appName.isNotBlank()) appendLine(info.appName)
                        appendLine("Пакет: $pkg")
                        appendLine("Версия: ${info.versionName}")
                        if (dateStr.isNotBlank()) appendLine("Обновлено: $dateStr")
                        appendLine()
                        append("Привязать к RuStore? Выбери режим обновления:")
                    }
                    AlertDialog.Builder(requireContext())
                        .setTitle("RuStore")
                        .setMessage(msg)
                        .setPositiveButton("Авто (Root)") { _, _ ->
                            if (!isAdded || _binding == null) return@setPositiveButton
                            b.spinnerSourceType.setSelection(sourceTypes.indexOf(SourceType.RUSTORE).coerceAtLeast(0))
                            b.spinnerPolicy.setSelection(policies.indexOf(UpdatePolicy.AUTO).coerceAtLeast(0))
                            b.editSourceUrl.setText(rsUrl)
                            val title = info.appName.ifBlank { pkg }
                            b.btnSheetTitleOpen.text = existing?.displayName ?: title
                            if (existing == null && b.editName.text.isNullOrBlank()) {
                                b.editName.setText(title)
                            }
                            toast("Привязано к RuStore (Root) — нажми «Сохранить»")
                        }
                        .setNeutralButton("Авто (магазин)") { _, _ ->
                            if (!isAdded || _binding == null) return@setNeutralButton
                            b.spinnerSourceType.setSelection(sourceTypes.indexOf(SourceType.RUSTORE).coerceAtLeast(0))
                            b.spinnerPolicy.setSelection(policies.indexOf(UpdatePolicy.STORE_AUTO).coerceAtLeast(0))
                            b.editSourceUrl.setText(rsUrl)
                            val title = info.appName.ifBlank { pkg }
                            b.btnSheetTitleOpen.text = existing?.displayName ?: title
                            if (existing == null && b.editName.text.isNullOrBlank()) {
                                b.editName.setText(title)
                            }
                            toast("Привязано к RuStore (сам магазин) — нажми «Сохранить»")
                        }
                        .setNegativeButton("Отмена", null)
                        .show()
                }.onFailure { err ->
                    toast("Не найдено в RuStore: ${err.message}")
                }
            }
        }
    }

    private fun captureFormSnapshot(): FormSnapshot = FormSnapshot(
        name = b.editName.text?.toString()?.trim().orEmpty(),
        pkg = b.editPackage.text?.toString()?.trim().orEmpty(),
        entryTypeIdx = b.spinnerEntryType.selectedItemPosition,
        sourceTypeIdx = b.spinnerSourceType.selectedItemPosition,
        policyIdx = b.spinnerPolicy.selectedItemPosition,
        isLlm = b.checkIsLlm.isChecked,
        sourceUrl = b.editSourceUrl.text?.toString()?.trim().orEmpty(),
        backupUrl = b.editBackupUrl.text?.toString()?.trim().orEmpty(),
        upstreamRepo = b.editUpstreamRepo.text?.toString()?.trim().orEmpty(),
        regex1 = b.editAssetRegex.text?.toString()?.trim().orEmpty(),
        regex2 = b.editAssetRegex2.text?.toString()?.trim().orEmpty(),
        regex3 = b.editAssetRegex3.text?.toString()?.trim().orEmpty(),
        note = b.editNote.text?.toString()?.trim().orEmpty()
    )

    private fun hasUnsavedChanges(): Boolean =
        _binding != null && initialSnapshot != null && captureFormSnapshot() != initialSnapshot

    private fun attemptClose() {
        if (_binding == null || allowCloseWithoutPrompt || !hasUnsavedChanges()) {
            allowCloseWithoutPrompt = true
            dismissAllowingStateLoss()
            return
        }
        if (promptShowing || !isAdded) return
        promptShowing = true
        AlertDialog.Builder(requireContext())
            .setTitle("Не сохранено")
            .setMessage("Сохранить изменения перед закрытием?")
            .setPositiveButton("Сохранить") { _, _ ->
                promptShowing = false
                if (_binding != null && isAdded) saveAndClose()
            }
            .setNegativeButton("Не сохранять") { _, _ ->
                promptShowing = false
                allowCloseWithoutPrompt = true
                dismissAllowingStateLoss()
            }
            .setNeutralButton("Отмена") { _, _ -> promptShowing = false }
            .setOnCancelListener { promptShowing = false }
            .show()
    }

    private fun saveAndClose() {
        val app = requireContext().applicationContext as UpReInstApp
        val isNew = existing == null
        val savedId = existing?.id ?: "custom:${UUID.randomUUID().toString().take(8)}"
        val record = buildRecordFromForm(savedId)
        if (record.displayName.isBlank()) {
            toast("Укажи название")
            return
        }
        if (isNew && record.packageOrModuleId.isNotBlank()) {
            val dup = app.db.recordsFlow.value.firstOrNull {
                it.packageOrModuleId.equals(record.packageOrModuleId, ignoreCase = true)
            }
            if (dup != null) {
                toast("Пакет ${record.packageOrModuleId} уже есть (${dup.displayName})")
                return
            }
        }
        app.appScope.launch { app.db.upsert(record) }
        initialSnapshot = captureFormSnapshot()
        allowCloseWithoutPrompt = true
        val openUrl = record.effectiveOpenUrl()
        val shouldOfferCapture = isNew && openUrl.startsWith("http", ignoreCase = true) &&
            record.sourceType != SourceType.GOOGLE_PLAY
        if (shouldOfferCapture) {
            val ctx = requireContext()
            dismissAllowingStateLoss()
            ctx.startActivity(SourceCaptureActivity.createIntent(ctx, record.id, openUrl))
        } else {
            toast("Сохранено")
            dismissAllowingStateLoss()
        }
    }

    private fun buildRecordFromForm(id: String): AppRecord {
        val base = existing
        val entryType = EntryType.entries.getOrElse(b.spinnerEntryType.selectedItemPosition) { EntryType.APP }
        val sourceType = SourceType.entries.getOrElse(b.spinnerSourceType.selectedItemPosition) { SourceType.UNKNOWN }
        val policy = UpdatePolicy.entries.getOrElse(b.spinnerPolicy.selectedItemPosition) { UpdatePolicy.AUTO }
        val rawSrcUrl = b.editSourceUrl.text?.toString()?.trim().orEmpty()
        val backupUrl = b.editBackupUrl.text?.toString()?.trim().orEmpty()
        val upRepo = b.editUpstreamRepo.text?.toString()?.trim().orEmpty()
        val forkRepo = if (sourceType == SourceType.GITHUB) {
            SourceClients.extractGitHubOwnerRepo(rawSrcUrl).orEmpty()
        } else ""
        val pkgId = base?.packageOrModuleId ?: b.editPackage.text?.toString()?.trim().orEmpty()
        val resolvedName = base?.displayName?.ifBlank { pkgId }
            ?: b.editName.text?.toString()?.trim().orEmpty()
        val isLlm = b.checkIsLlm.isChecked || upRepo.isNotBlank()
        val sourceChanged = base != null && base.sourceType != sourceType
        val isOldStoreUrl = rawSrcUrl.contains("rustore.ru/catalog/app/", ignoreCase = true) ||
            rawSrcUrl.contains("play.google.com/store/apps/", ignoreCase = true)
        val cleanedSrcUrl = if (sourceChanged &&
            sourceType != SourceType.RUSTORE &&
            sourceType != SourceType.GOOGLE_PLAY &&
            isOldStoreUrl
        ) "" else rawSrcUrl
        val urlChanged = base != null && base.sourceUrl.trim() != cleanedSrcUrl
        val resetStale = sourceChanged || urlChanged
        val isExcluded = policy == UpdatePolicy.EXCLUDED
        val upstreamCleared = upRepo.isBlank()

        return (base ?: AppRecord(id = id, displayName = "")).copy(
            id = id,
            displayName = resolvedName,
            packageOrModuleId = pkgId,
            entryType = entryType,
            sourceType = sourceType,
            sourceUrl = cleanedSrcUrl,
            backupSourceUrl = backupUrl,
            isLlmFork = isLlm,
            forkRepo = forkRepo,
            upstreamRepo = upRepo,
            assetRegex = b.editAssetRegex.text?.toString()?.trim().orEmpty(),
            assetRegex2 = b.editAssetRegex2.text?.toString()?.trim().orEmpty(),
            assetRegex3 = b.editAssetRegex3.text?.toString()?.trim().orEmpty(),
            updatePolicy = policy,
            note = b.editNote.text?.toString()?.trim().orEmpty(),
            installState = base?.installState ?: InstallState.UNKNOWN,
            // Reset stale cached source info when user changes sourceType or sourceUrl
            latestVersion = if (resetStale) "" else base?.latestVersion.orEmpty(),
            latestAssetUrl = if (resetStale) "" else base?.latestAssetUrl.orEmpty(),
            latestPostUrl = if (resetStale) "" else base?.latestPostUrl.orEmpty(),
            lastHeadSignature = if (resetStale) "" else base?.lastHeadSignature.orEmpty(),
            customRule = if (resetStale) null else base?.customRule,
            latestUpstreamVersion = if (upstreamCleared) "" else base?.latestUpstreamVersion.orEmpty(),
            upstreamUpdateAvailable = if (upstreamCleared) false else (base?.upstreamUpdateAvailable ?: false),
            hasAutoUpdateReady = if (resetStale || isExcluded) false else (base?.hasAutoUpdateReady ?: false),
            lastError = if (resetStale || isExcluded) "" else base?.lastError.orEmpty(),
            needsManualReview = if (resetStale || isExcluded) false else (base?.needsManualReview ?: false),
            manualReason = if (resetStale || isExcluded) "" else base?.manualReason.orEmpty(),
            playAutoUpdateDisabled = if (sourceType == SourceType.GOOGLE_PLAY) {
                base?.playAutoUpdateDisabled ?: false
            } else false
        )
    }

    private fun toast(msg: String) {
        val isErr = msg.startsWith("Ошибка", ignoreCase = true) || msg.startsWith("Не ", ignoreCase = true)
        if (_binding != null && isAdded) {
            b.sheetLiveStatus.visibility = View.VISIBLE
            b.sheetLiveStatus.text = msg
        }
        OperationStatusManager.postInfo(msg, isError = isErr)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_RECORD_ID = "record_id"
        private const val KEY_INITIAL_SNAPSHOT = "initial_snapshot"

        fun newInstance(recordId: String?): RecordEditorSheet = RecordEditorSheet().apply {
            arguments = Bundle().apply {
                if (recordId != null) putString(ARG_RECORD_ID, recordId)
            }
        }
    }
}
