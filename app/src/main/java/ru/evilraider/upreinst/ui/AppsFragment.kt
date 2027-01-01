package ru.evilraider.upreinst.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.evilraider.upreinst.R
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.EntryType
import ru.evilraider.upreinst.data.InstallState
import ru.evilraider.upreinst.data.ListFilter
import ru.evilraider.upreinst.data.QueueState
import ru.evilraider.upreinst.data.SourceType
import ru.evilraider.upreinst.data.UpdatePolicy
import ru.evilraider.upreinst.databinding.FragmentAppsBinding
import ru.evilraider.upreinst.net.UpdateEngine
import ru.evilraider.upreinst.root.RootShell
import ru.evilraider.upreinst.sync.DeviceSyncManager
import ru.evilraider.upreinst.util.LinkLauncher
import java.util.concurrent.TimeUnit

class AppsFragment : Fragment() {

    private var _binding: FragmentAppsBinding? = null
    private val b get() = _binding!!

    private lateinit var adapter: AppsAdapter
    private var currentFilter = ListFilter.ALL
    private var searchQuery = ""
    private val chipIds = HashMap<ListFilter, Int>()
    private val inFlightQuickRunIds = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAppsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val app = requireActivity().application as UpReInstApp
        val d = resources.displayMetrics.density

        adapter = AppsAdapter(
            pm = requireContext().packageManager,
            llmStaleDaysProvider = { rec -> app.settings.effectiveLlmStaleDays(rec) },
            onRowClick = { rec ->
                RecordEditorSheet.newInstance(rec.id).show(parentFragmentManager, "edit")
            },
            onStatusClick = { rec -> handleStatusClick(app, rec) },
            onOpenClick = { rec -> handleOpenClick(rec) },
            onModeLongClick = { rec -> handleModeLongClick(app, rec) },
            onQuickRunClick = { rec -> handleQuickRunClick(app, rec) }
        )
        b.appsRecycler.layoutManager = LinearLayoutManager(requireContext())
        b.appsRecycler.adapter = adapter

        // Build compact square-ish (4dp/~10px) filter chips with muted status-matched selection color
        val stateChecked = intArrayOf(android.R.attr.state_checked)
        val stateNormal = intArrayOf(-android.R.attr.state_checked)
        for (filter in ListFilter.entries) {
            val (checkedBg, checkedText) = chipColorsFor(filter)
            val chip = Chip(requireContext()).apply {
                id = View.generateViewId()
                text = filter.label
                isCheckable = true
                isCheckedIconVisible = false
                isChecked = filter == currentFilter
                textSize = 11f
                chipCornerRadius = 4f * d
                chipMinHeight = 27f * d
                setEnsureMinTouchTargetSize(false)
                chipStartPadding = 7f * d
                chipEndPadding = 7f * d
                textStartPadding = 2f * d
                textEndPadding = 2f * d
                chipBackgroundColor = ColorStateList(
                    arrayOf(stateChecked, stateNormal),
                    intArrayOf(checkedBg, 0x00000000)
                )
                setTextColor(
                    ColorStateList(
                        arrayOf(stateChecked, stateNormal),
                        intArrayOf(checkedText, ContextCompat.getColor(context, R.color.pill_neutral_text))
                    )
                )
                chipStrokeWidth = 1f * d
                chipStrokeColor = ColorStateList(
                    arrayOf(stateChecked, stateNormal),
                    intArrayOf(checkedText and 0x55FFFFFF, 0x33888888)
                )
            }
            chipIds[filter] = chip.id
            b.filterChipGroup.addView(chip)
        }

        b.filterChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            currentFilter = chipIds.entries.firstOrNull { it.value == checkedId }?.key ?: ListFilter.ALL
            renderList(app.db.recordsFlow.value)
        }

        b.searchEdit.addTextChangedListener { editable ->
            searchQuery = editable?.toString()?.trim().orEmpty()
            renderList(app.db.recordsFlow.value)
        }

        // Tappable top status pills mapped cleanly to filters
        b.pillRoot.setOnClickListener { checkRootAsync() }
        b.pillErrors.setOnClickListener { selectFilter(ListFilter.ERROR) }
        b.pillAuto.setOnClickListener { selectFilter(ListFilter.AUTO) }
        b.pillManual.setOnClickListener { selectFilter(ListFilter.MANUAL) }
        b.pillNotInstalled.setOnClickListener { selectFilter(ListFilter.NOT_INSTALLED) }
        b.pillBackup.setOnClickListener {
            (activity as? MainActivity)?.openSettingsTab()
        }

        b.btnQueueToggle.setOnClickListener {
            val q = app.db.queueFlow.value
            app.appScope.launch {
                if (q.paused) app.queueManager.resumeQueue() else app.queueManager.pauseQueue()
            }
        }
        b.btnQueueStop.setOnClickListener {
            app.appScope.launch { app.queueManager.stopQueue() }
        }

        b.swipeRefresh.setOnRefreshListener {
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val outcome = ru.evilraider.upreinst.util.OperationStatusManager.runOperation(
                        context = app,
                        opKey = "apps_refresh",
                        startHeadline = "Синхронизация и проверка версий…",
                        notifTitle = "UpReInst: проверка обновлений",
                        showNotification = true,
                        acquireWakeLock = false
                    ) { reporter ->
                        val sync = withContext(Dispatchers.IO) {
                            DeviceSyncManager(app, app.db).syncAll()
                        }
                        reporter.log("Синхр.: +${sync.addedApps}, обн. ${sync.updatedApps}, KSU ${sync.syncedModules}")
                        val all = withContext(Dispatchers.IO) {
                            UpdateEngine(app, app.db, app.settings).checkAll { done, total ->
                                reporter.update("Проверка версий: $done / $total…", done, total)
                            }
                        }
                        val active = all.filterNot { it.isExcluded }
                        val ready = active.count { it.hasAutoUpdateReady }
                        val manual = active.count { it.shouldAppearInManualQueue() && it.lastError.isBlank() }
                        val errs = active.count { it.lastError.isNotBlank() }
                        ru.evilraider.upreinst.util.OperationStatusManager.lastAutoRefreshAtMs = System.currentTimeMillis()
                        ru.evilraider.upreinst.util.OperationOutcome(
                            headline = "Проверено: ${all.size} • Обнова: $ready • Проверь: $manual • Сбоев: $errs",
                            hasError = errs > 0
                        )
                    }
                    checkRootAsync()
                    if (outcome.hasError) {
                        ru.evilraider.upreinst.util.OperationStatusManager.postInfo(outcome.headline, isError = true)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    toast("Ошибка обновления: ${e.message}", isError = true)
                } finally {
                    if (_binding != null) {
                        b.swipeRefresh.isRefreshing = false
                        renderList(app.db.recordsFlow.value)
                    }
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    app.db.recordsFlow.collect { records ->
                        updateStatusStrip(app, records)
                        renderList(records)
                    }
                }
                launch {
                    app.db.queueFlow.collect { queue ->
                        renderQueueBanner(app, queue)
                    }
                }
            }
        }

        checkRootAsync()
        if (app.db.recordsFlow.value.none { it.installState == InstallState.INSTALLED }) {
            viewLifecycleOwner.lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { DeviceSyncManager(app, app.db).syncAll() }
                }
            }
        }
    }

    private fun chipColorsFor(filter: ListFilter): Pair<Int, Int> {
        val ctx = requireContext()
        return when (filter) {
            ListFilter.ERROR, ListFilter.NOT_INSTALLED ->
                ContextCompat.getColor(ctx, R.color.status_err_bg) to
                    ContextCompat.getColor(ctx, R.color.status_err_text)
            ListFilter.AUTO ->
                ContextCompat.getColor(ctx, R.color.status_update_bg) to
                    ContextCompat.getColor(ctx, R.color.status_update_text)
            ListFilter.MANUAL, ListFilter.UNKNOWN ->
                ContextCompat.getColor(ctx, R.color.status_warn_bg) to
                    ContextCompat.getColor(ctx, R.color.status_warn_text)
            ListFilter.LLM ->
                0x220D9488 to 0xFF0F766E.toInt()
            ListFilter.KERNELSU ->
                0x227C3AED to 0xFF6D28D9.toInt()
            ListFilter.EXCLUDED ->
                ContextCompat.getColor(ctx, R.color.pill_neutral_bg) to
                    ContextCompat.getColor(ctx, R.color.pill_neutral_text)
            else ->
                ContextCompat.getColor(ctx, R.color.status_ok_bg) to
                    ContextCompat.getColor(ctx, R.color.status_ok_text)
        }
    }

    fun selectFilter(filter: ListFilter) {
        currentFilter = filter
        val id = chipIds[filter] ?: return
        if (_binding != null) {
            b.filterChipGroup.check(id)
        }
    }

    /** Column 1 (Status): shows full untruncated selectable details dialog with quick jump to card. */
    private fun handleStatusClick(app: UpReInstApp, rec: AppRecord) {
        val nowMs = System.currentTimeMillis()
        val staleDays = app.settings.effectiveLlmStaleDays(rec)
        val details = rec.statusDetailsText(nowMs, staleDays)
        val builder = AlertDialog.Builder(requireContext())
            .setTitle(rec.displayName)
            .setMessage(details)
            .setPositiveButton("Карточка") { _, _ ->
                if (isAdded) RecordEditorSheet.newInstance(rec.id).show(parentFragmentManager, "edit")
            }
            .setNegativeButton("Закрыть", null)
        if (rec.sourceType == SourceType.FOUR_PDA && rec.effectiveOpenUrl().isNotBlank()) {
            builder.setNeutralButton("Кандидаты 4PDA") { _, _ ->
                if (_binding == null || !isAdded) return@setNeutralButton
                viewLifecycleOwner.lifecycleScope.launch {
                    val cached = ru.evilraider.upreinst.net.SourceClients.cachedFourPdaCandidates[rec.id]
                    val candsRes = if (cached != null && (cached.first.isNotEmpty() || cached.second.isNotEmpty())) {
                        Result.success(cached.first + cached.second)
                    } else {
                        toast("Ищу кандидатов на 4PDA…")
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val r = ru.evilraider.upreinst.net.SourceClients.checkFourPda(
                                    rec, app.settings.fourPdaCookie, preferredAbi = app.settings.preferredAbi
                                )
                                r.headerCandidates + r.recentCandidates
                            }
                        }
                    }
                    if (!isAdded || _binding == null) return@launch
                    candsRes.onSuccess { cands ->
                        FourPdaCandidatePicker.show(requireContext(), viewLifecycleOwner.lifecycleScope, app, rec, cands)
                    }.onFailure { err ->
                        toast("Ошибка поиска на 4PDA: ${err.message}")
                    }
                }
            }
        }
        val dialog = builder.show()
        dialog.findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
    }

    /** Column 2 (Реж/Ист): opens upstream releases on fork update, otherwise the app's source link. */
    private fun handleOpenClick(rec: AppRecord) {
        if (rec.upstreamUpdateAvailable && rec.upstreamCompareUrl().isNotBlank()) {
            LinkLauncher.openUrl(requireContext(), rec.upstreamCompareUrl())
                .onFailure { toast("Ошибка: ${it.message}") }
            return
        }
        LinkLauncher.openRecord(requireContext(), rec)
            .onFailure {
                toast("Нет ссылки — открой карточку")
                RecordEditorSheet.newInstance(rec.id).show(parentFragmentManager, "edit")
            }
    }

    /** Column 2 (long press): toggles Auto <-> Manual update policy directly from the list. */
    private fun handleModeLongClick(app: UpReInstApp, rec: AppRecord) {
        val nextPolicy = if (rec.sourceType == SourceType.GOOGLE_PLAY) {
            if (rec.updatePolicy == UpdatePolicy.STORE_AUTO) UpdatePolicy.MANUAL else UpdatePolicy.STORE_AUTO
        } else {
            if (rec.updatePolicy == UpdatePolicy.AUTO) UpdatePolicy.MANUAL else UpdatePolicy.AUTO
        }
        val canPromoteAuto = nextPolicy == UpdatePolicy.AUTO &&
            rec.supportsRootAutoInstall() &&
            rec.latestAssetUrl.isNotBlank() &&
            rec.latestVersion.isNotBlank() &&
            (rec.installState != InstallState.INSTALLED ||
                rec.installedVersion.isBlank() ||
                ru.evilraider.upreinst.util.VersionComparator.isNewer(rec.latestVersion, rec.installedVersion))
        val clearManualHint = nextPolicy == UpdatePolicy.AUTO &&
            rec.manualReason.contains("ручной режим", ignoreCase = true)
        val updated = rec.copy(
            updatePolicy = nextPolicy,
            hasAutoUpdateReady = when (nextPolicy) {
                UpdatePolicy.MANUAL -> false
                UpdatePolicy.AUTO -> rec.hasAutoUpdateReady || canPromoteAuto
                else -> false
            },
            needsManualReview = if (clearManualHint) false else rec.needsManualReview,
            manualReason = if (clearManualHint) "" else rec.manualReason
        )
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) { app.db.upsert(updated) }
            if (isAdded) {
                toast("${rec.displayName}: ${updated.modeShortLabel()} (${nextPolicy.label})")
            }
        }
    }

    /** Column 3 (↓ / ↻): runs full cycle (sync + check + download + Root install) or explains why it cannot run. */
    private fun handleQuickRunClick(app: UpReInstApp, rec: AppRecord) {
        val blockReason = UpdateEngine.canRunFullCycleReason(rec)
        if (blockReason != null) {
            toast(blockReason)
            return
        }
        if (!inFlightQuickRunIds.add(rec.id)) {
            toast("${rec.displayName}: уже выполняется…")
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                ru.evilraider.upreinst.util.OperationStatusManager.runOperation(
                    context = app,
                    opKey = "quick:${rec.id}",
                    startHeadline = "Проверка и установка: ${rec.displayName}…",
                    notifTitle = rec.displayName,
                    showNotification = true,
                    acquireWakeLock = true
                ) { reporter ->
                    val result = withContext(Dispatchers.IO) {
                        UpdateEngine(app, app.db, app.settings).runFullCycleForRecord(rec) { step ->
                            reporter.update(step, logLine = step)
                        }
                    }
                    if (isAdded && _binding != null && !result.installed && result.fourPdaCandidates.isNotEmpty()) {
                        FourPdaCandidatePicker.show(
                            requireContext(),
                            viewLifecycleOwner.lifecycleScope,
                            app,
                            result.record,
                            result.fourPdaCandidates
                        )
                    }
                    ru.evilraider.upreinst.util.OperationOutcome(
                        headline = "${rec.displayName}: ${result.message}",
                        hasError = !result.success && !result.installed
                    )
                }
            } finally {
                inFlightQuickRunIds.remove(rec.id)
            }
        }
    }

    private fun checkRootAsync() {
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { RootShell.isRootAvailable() }
            if (_binding != null && isAdded) {
                val ctx = requireContext()
                b.pillRoot.text = "Root"
                b.pillRoot.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, if (ok) R.color.status_ok_bg else R.color.status_err_bg)
                )
                b.pillRoot.setTextColor(
                    ContextCompat.getColor(ctx, if (ok) R.color.status_ok_text else R.color.status_err_text)
                )
            }
        }
    }

    private fun updateStatusStrip(app: UpReInstApp, records: List<AppRecord>) {
        val ctx = requireContext()
        val active = records.filterNot { it.isExcluded || it.updatePolicy == UpdatePolicy.FREEZE }
        val errCount = active.count { it.lastError.isNotBlank() }
        val autoCount = active.count { it.hasAutoUpdateReady }
        val manualCount = active.count { it.shouldAppearInManualQueue() }
        val missingCount = active.count { it.installState == InstallState.NOT_INSTALLED }

        b.pillErrors.text = "Сбой: $errCount"
        b.pillErrors.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(ctx, if (errCount > 0) R.color.status_err_bg else R.color.pill_neutral_bg)
        )
        b.pillErrors.setTextColor(
            ContextCompat.getColor(ctx, if (errCount > 0) R.color.status_err_text else R.color.pill_neutral_text)
        )

        b.pillAuto.text = "Обн.: $autoCount"
        b.pillAuto.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(ctx, if (autoCount > 0) R.color.status_update_bg else R.color.pill_neutral_bg)
        )
        b.pillAuto.setTextColor(
            ContextCompat.getColor(ctx, if (autoCount > 0) R.color.status_update_text else R.color.pill_neutral_text)
        )

        b.pillManual.text = "Пров.: $manualCount"
        b.pillManual.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(ctx, if (manualCount > 0) R.color.status_warn_bg else R.color.pill_neutral_bg)
        )
        b.pillManual.setTextColor(
            ContextCompat.getColor(ctx, if (manualCount > 0) R.color.status_warn_text else R.color.pill_neutral_text)
        )

        b.pillNotInstalled.text = "Удал.: $missingCount"
        b.pillNotInstalled.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(ctx, if (missingCount > 0) R.color.status_err_bg else R.color.pill_neutral_bg)
        )
        b.pillNotInstalled.setTextColor(
            ContextCompat.getColor(ctx, if (missingCount > 0) R.color.status_err_text else R.color.pill_neutral_text)
        )

        val lastBk = app.settings.lastBackupEpochMs
        b.pillBackup.text = if (lastBk > 0L) {
            val days = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis() - lastBk)
            "Бэкап: ${days}д"
        } else {
            "Бэкап: —"
        }
    }

    private fun renderQueueBanner(app: UpReInstApp, q: QueueState) {
        if (!q.active) {
            b.queueBanner.visibility = View.GONE
            return
        }
        b.queueBanner.visibility = View.VISIBLE
        val idx = (q.currentIndex + 1).coerceAtMost(q.itemIds.size)
        val total = q.itemIds.size
        val curName = q.currentItemId?.let { id ->
            app.db.recordsFlow.value.firstOrNull { it.id == id }?.displayName
        }.orEmpty()
        b.queueBannerText.text = if (q.paused) {
            "Пауза $idx/$total: $curName"
        } else {
            "Конвейер $idx/$total: $curName"
        }
        b.btnQueueToggle.text = if (q.paused) "Продолжить" else "Пауза"
    }

    private fun renderList(records: List<AppRecord>) {
        val app = activity?.application as? UpReInstApp
        val nowMs = System.currentTimeMillis()
        val q = searchQuery.lowercase()
        val excludedTotal = records.count { it.isExcluded }
        val activeTotal = records.size - excludedTotal

        val filtered = records.filter { rec ->
            val notFrozenOrExcluded = !rec.isExcluded && rec.updatePolicy != UpdatePolicy.FREEZE
            val matchFilter = when (currentFilter) {
                ListFilter.EXCLUDED -> rec.isExcluded
                ListFilter.ALL -> !rec.isExcluded || q.isNotBlank()
                ListFilter.ERROR -> notFrozenOrExcluded && rec.lastError.isNotBlank()
                ListFilter.LLM -> !rec.isExcluded && rec.isLlm
                ListFilter.NOT_INSTALLED -> notFrozenOrExcluded && rec.installState == InstallState.NOT_INSTALLED
                ListFilter.UNKNOWN -> !rec.isExcluded && rec.hasMissingSourceConfig()
                ListFilter.MANUAL -> notFrozenOrExcluded && rec.shouldAppearInManualQueue()
                ListFilter.AUTO -> notFrozenOrExcluded && rec.hasAutoUpdateReady
                ListFilter.GITHUB -> !rec.isExcluded && !rec.isLlm && rec.sourceType == SourceType.GITHUB
                ListFilter.FOUR_PDA -> !rec.isExcluded && rec.sourceType == SourceType.FOUR_PDA
                ListFilter.TELEGRAM -> !rec.isExcluded && rec.sourceType == SourceType.TELEGRAM
                ListFilter.KERNELSU -> !rec.isExcluded && (rec.entryType == EntryType.KERNELSU_MODULE ||
                    rec.sourceType == SourceType.KERNELSU_REPO)
                ListFilter.GOOGLE_PLAY -> !rec.isExcluded && rec.sourceType == SourceType.GOOGLE_PLAY
                ListFilter.RUSTORE -> !rec.isExcluded && rec.sourceType == SourceType.RUSTORE
            }
            if (!matchFilter) return@filter false
            if (q.isBlank()) return@filter true
            rec.displayName.lowercase().contains(q) ||
                rec.packageOrModuleId.lowercase().contains(q) ||
                rec.note.lowercase().contains(q) ||
                rec.lastError.lowercase().contains(q)
        }
        // Sort strictly by EntryStatus.rank (Errors -> LLM stale -> ? -> Not installed -> LLM update -> Auto -> Manual -> GP! -> OK -> Store -> Excluded)
        val sorted = filtered.sortedWith(
            compareBy<AppRecord> {
                val staleDays = app?.settings?.effectiveLlmStaleDays(it) ?: 0
                it.importanceRank(nowMs, staleDays)
            }.thenBy { it.displayName.lowercase() }
        )
        adapter.submitList(sorted)
        val exclHint = if (excludedTotal > 0) " (искл.: $excludedTotal)" else ""
        b.countLabel.text = "Показано: ${sorted.size} из $activeTotal$exclHint • потяни вниз для проверки"
    }

    private fun toast(msg: String, isError: Boolean = false) {
        ru.evilraider.upreinst.util.OperationStatusManager.postInfo(
            msg,
            isError = isError || msg.startsWith("Ошибка", ignoreCase = true)
        )
    }

    override fun onDestroyView() {
        _binding?.appsRecycler?.adapter = null
        _binding = null
        super.onDestroyView()
    }
}
