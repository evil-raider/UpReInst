package ru.evilraider.upreinst.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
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
import java.util.UUID

class RecordEditorSheet : BottomSheetDialogFragment() {

    private var _binding: SheetEditRecordBinding? = null
    private val b get() = _binding!!

    private var existing: AppRecord? = null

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

        if (rec != null) {
            // App title itself is a compact bordered button that opens the record's link
            b.btnSheetTitleOpen.text = rec.displayName + if (rec.effectiveOpenUrl().isNotBlank()) "  ↗" else ""
            b.btnSheetTitleOpen.setOnClickListener {
                LinkLauncher.openRecord(requireContext(), buildRecordFromForm(rec.id))
                    .onFailure { toast("Не удалось открыть: ${it.message}") }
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

            b.editName.setText(rec.displayName)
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
            b.editFourPdaKeyword.setText(rec.fourPdaKeyword)
            b.editFallbackKeyword2.setText(rec.fallbackKeyword2)
            b.editFallbackKeyword3.setText(rec.fallbackKeyword3)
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
                app.db.upsert(formRec)
                val url = formRec.effectiveOpenUrl().ifBlank { "https://4pda.to/forum/" }
                startActivity(SourceCaptureActivity.createIntent(requireContext(), formRec.id, url))
            }
            b.btnSheetDefer.text = if (rec.deferredUntilManualCycle) "Вернуть" else "Отложить"
            b.btnSheetCheck.setOnClickListener {
                val updatedInput = buildRecordFromForm(rec.id)
                app.db.upsert(updatedInput)
                viewLifecycleOwner.lifecycleScope.launch {
                    toast("Проверяю источник…")
                    val checked = withContext(Dispatchers.IO) {
                        UpdateEngine(app, app.db, app.settings).checkRecord(updatedInput)
                    }
                    val msg = checked.lastError.ifBlank {
                        checked.manualReason.ifBlank {
                            if (checked.hasAutoUpdateReady) "Готово к автообновлению: ${checked.latestVersion}"
                            else "Актуально: ${checked.latestVersion.ifBlank { "ок" }}"
                        }
                    }
                    toast(msg)
                    dismissAllowingStateLoss()
                }
            }
            b.btnSheetInstall.setOnClickListener {
                val updatedInput = buildRecordFromForm(rec.id)
                app.db.upsert(updatedInput)
                viewLifecycleOwner.lifecycleScope.launch {
                    toast("Скачиваю и ставлю через Root…")
                    val res = withContext(Dispatchers.IO) {
                        UpdateEngine(app, app.db, app.settings).installRecordViaRoot(updatedInput)
                    }
                    res.onSuccess {
                        toast("Установлено: ${it.displayName}")
                        dismissAllowingStateLoss()
                    }.onFailure {
                        toast("Ошибка Root-установки: ${it.message}")
                    }
                }
            }
            b.btnSheetDefer.setOnClickListener {
                val newDefer = !rec.deferredUntilManualCycle
                app.db.upsert(
                    rec.copy(
                        deferredUntilManualCycle = newDefer,
                        deferredAtEpochMs = if (newDefer) System.currentTimeMillis() else 0L
                    )
                )
                toast(if (newDefer) "Отложено до следующей ручной ревизии" else "Возвращено в ручную очередь")
                dismissAllowingStateLoss()
            }
            b.btnSheetDelete.setOnClickListener {
                app.db.delete(rec.id)
                toast("Запись удалена из базы")
                dismissAllowingStateLoss()
            }
        } else {
            b.btnSheetTitleOpen.text = "Новая запись"
            b.sheetPackageReadonly.visibility = View.GONE
            b.layoutNewPackage.visibility = View.VISIBLE
            b.sheetStatus.text = "Укажи имя, пакет и источник"
            b.btnSheetCheck.visibility = View.GONE
            b.btnSheetInstall.visibility = View.GONE
            b.btnSheetCapture.visibility = View.GONE
            b.btnSheetDefer.visibility = View.GONE
            b.btnSheetDelete.visibility = View.GONE
            b.spinnerSourceType.setSelection(sourceTypes.indexOf(SourceType.FOUR_PDA))
        }

        b.btnSheetSave.setOnClickListener {
            val isNew = existing == null
            val savedId = existing?.id ?: "custom:${UUID.randomUUID().toString().take(8)}"
            val record = buildRecordFromForm(savedId)
            if (record.displayName.isBlank()) {
                toast("Укажи название")
                return@setOnClickListener
            }
            app.db.upsert(record)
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
        val isLlm = b.checkIsLlm.isChecked || upRepo.isNotBlank()
        val sourceChanged = base != null && base.sourceType != sourceType
        val isOldStoreUrl = rawSrcUrl.contains("rustore.ru/catalog/app/", ignoreCase = true) ||
            rawSrcUrl.contains("play.google.com/store/apps/", ignoreCase = true)
        val cleanedSrcUrl = if (sourceChanged &&
            sourceType != SourceType.RUSTORE &&
            sourceType != SourceType.GOOGLE_PLAY &&
            isOldStoreUrl
        ) "" else rawSrcUrl
        val isExcluded = policy == UpdatePolicy.EXCLUDED

        return (base ?: AppRecord(id = id, displayName = "")).copy(
            id = id,
            displayName = b.editName.text?.toString()?.trim().orEmpty(),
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
            fourPdaKeyword = b.editFourPdaKeyword.text?.toString()?.trim().orEmpty(),
            fallbackKeyword2 = b.editFallbackKeyword2.text?.toString()?.trim().orEmpty(),
            fallbackKeyword3 = b.editFallbackKeyword3.text?.toString()?.trim().orEmpty(),
            updatePolicy = policy,
            note = b.editNote.text?.toString()?.trim().orEmpty(),
            installState = base?.installState ?: InstallState.UNKNOWN,
            // Reset stale cached source info when user changes sourceType (e.g. RuStore -> 4PDA)
            latestVersion = if (sourceChanged) "" else base?.latestVersion.orEmpty(),
            latestAssetUrl = if (sourceChanged) "" else base?.latestAssetUrl.orEmpty(),
            latestPostUrl = if (sourceChanged) "" else base?.latestPostUrl.orEmpty(),
            lastHeadSignature = if (sourceChanged) "" else base?.lastHeadSignature.orEmpty(),
            hasAutoUpdateReady = if (sourceChanged || isExcluded) false else (base?.hasAutoUpdateReady ?: false),
            lastError = if (sourceChanged || isExcluded) "" else base?.lastError.orEmpty(),
            needsManualReview = if (sourceChanged || isExcluded) false else (base?.needsManualReview ?: false),
            manualReason = if (sourceChanged || isExcluded) "" else base?.manualReason.orEmpty(),
            playAutoUpdateDisabled = if (sourceType == SourceType.GOOGLE_PLAY) {
                base?.playAutoUpdateDisabled ?: false
            } else false
        )
    }

    private fun toast(msg: String) {
        if (isAdded) Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_RECORD_ID = "record_id"

        fun newInstance(recordId: String?): RecordEditorSheet = RecordEditorSheet().apply {
            arguments = Bundle().apply {
                if (recordId != null) putString(ARG_RECORD_ID, recordId)
            }
        }
    }
}
