package ru.evilraider.upreinst.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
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
    private var rootOk: Boolean? = null
    private val chipIds = HashMap<ListFilter, Int>()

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

        adapter = AppsAdapter(
            pm = requireContext().packageManager,
            onRowClick = { rec ->
                RecordEditorSheet.newInstance(rec.id).show(parentFragmentManager, "edit")
            },
            onActionClick = { rec -> handleQuickAction(app, rec) }
        )
        b.appsRecycler.layoutManager = LinearLayoutManager(requireContext())
        b.appsRecycler.adapter = adapter

        // Build filter chips dynamically
        for (filter in ListFilter.entries) {
            val chip = Chip(requireContext()).apply {
                id = View.generateViewId()
                text = filter.label
                isCheckable = true
                isChecked = filter == ListFilter.ALL
                textSize = 11.5f
                chipMinHeight = resources.displayMetrics.density * 28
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

        // Tappable top status pills
        b.pillRoot.setOnClickListener { checkRootAsync() }
        b.pillUpdates.setOnClickListener { selectFilter(ListFilter.UPDATES) }
        b.pillManual.setOnClickListener { selectFilter(ListFilter.MANUAL) }
        b.pillNotInstalled.setOnClickListener { selectFilter(ListFilter.NOT_INSTALLED) }
        b.pillBackup.setOnClickListener {
            (activity as? MainActivity)?.openSettingsTab()
        }

        b.btnQueueToggle.setOnClickListener {
            val q = app.db.getQueueState()
            if (q.paused) app.queueManager.resumeQueue() else app.queueManager.pauseQueue()
        }
        b.btnQueueStop.setOnClickListener {
            app.queueManager.stopQueue()
        }

        b.swipeRefresh.setOnRefreshListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val summary = withContext(Dispatchers.IO) {
                    val sync = DeviceSyncManager(app, app.db).syncAll()
                    UpdateEngine(app, app.db, app.settings).checkAll()
                    sync
                }
                checkRootAsync()
                b.swipeRefresh.isRefreshing = false
                toast("+${summary.addedApps} / обн. ${summary.updatedApps} / модулей ${summary.syncedModules}")
            }
        }

        // Observe DB & queue state reactively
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

        // Initial background device sync + root check once on startup
        checkRootAsync()
        if (app.db.recordsFlow.value.none { it.installState == InstallState.INSTALLED }) {
            viewLifecycleOwner.lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    DeviceSyncManager(app, app.db).syncAll()
                }
            }
        }
    }

    fun selectFilter(filter: ListFilter) {
        currentFilter = filter
        val id = chipIds[filter] ?: return
        if (_binding != null) {
            b.filterChipGroup.check(id)
        }
    }

    private fun handleQuickAction(app: UpReInstApp, rec: AppRecord) {
        when {
            rec.hasAutoUpdateReady -> {
                viewLifecycleOwner.lifecycleScope.launch {
                    toast("Root-установка: ${rec.displayName}…")
                    val res = withContext(Dispatchers.IO) {
                        UpdateEngine(app, app.db, app.settings).installRecordViaRoot(rec)
                    }
                    res.onSuccess { toast("Установлено: ${it.displayName}") }
                        .onFailure { toast("Ошибка: ${it.message}") }
                }
            }
            rec.upstreamUpdateAvailable && rec.upstreamCompareUrl().isNotBlank() -> {
                LinkLauncher.openUrl(requireContext(), rec.upstreamCompareUrl())
                    .onFailure { toast("Ошибка: ${it.message}") }
            }
            rec.sourceType == SourceType.UNKNOWN || rec.installState == InstallState.NOT_INSTALLED -> {
                RecordEditorSheet.newInstance(rec.id).show(parentFragmentManager, "edit")
            }
            else -> {
                LinkLauncher.openRecord(requireContext(), rec)
                    .onFailure {
                        RecordEditorSheet.newInstance(rec.id).show(parentFragmentManager, "edit")
                    }
            }
        }
    }

    private fun checkRootAsync() {
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { RootShell.isRootAvailable() }
            rootOk = ok
            if (_binding != null) {
                val ctx = requireContext()
                b.pillRoot.text = if (ok) "Root OK" else "Root НЕТ"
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
        val updCount = records.count { it.hasAutoUpdateReady }
        val manualCount = records.count { it.shouldAppearInManualQueue() }
        val missingCount = records.count { it.installState == InstallState.NOT_INSTALLED }

        b.pillUpdates.text = "Обн: $updCount"
        b.pillUpdates.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(ctx, if (updCount > 0) R.color.status_update_bg else R.color.pill_neutral_bg)
        )
        b.pillUpdates.setTextColor(
            ContextCompat.getColor(ctx, if (updCount > 0) R.color.status_update_text else R.color.pill_neutral_text)
        )

        b.pillManual.text = "Руч: $manualCount"
        b.pillManual.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(ctx, if (manualCount > 0) R.color.status_warn_bg else R.color.pill_neutral_bg)
        )
        b.pillManual.setTextColor(
            ContextCompat.getColor(ctx, if (manualCount > 0) R.color.status_warn_text else R.color.pill_neutral_text)
        )

        b.pillNotInstalled.text = "Нет: $missingCount"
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
        val curName = q.currentItemId?.let { app.db.getById(it)?.displayName }.orEmpty()
        b.queueBannerText.text = if (q.paused) {
            "Пауза $idx/$total: $curName"
        } else {
            "Конвейер $idx/$total: $curName"
        }
        b.btnQueueToggle.text = if (q.paused) "Продолжить" else "Пауза"
    }

    private fun renderList(records: List<AppRecord>) {
        val q = searchQuery.lowercase()
        val filtered = records.filter { rec ->
            val matchFilter = when (currentFilter) {
                ListFilter.ALL -> true
                ListFilter.MANUAL -> rec.shouldAppearInManualQueue()
                ListFilter.UPDATES -> rec.hasAutoUpdateReady
                ListFilter.NOT_INSTALLED -> rec.installState == InstallState.NOT_INSTALLED
                ListFilter.GOOGLE_PLAY -> rec.sourceType == SourceType.GOOGLE_PLAY
                ListFilter.RUSTORE -> rec.sourceType == SourceType.RUSTORE
                ListFilter.GITHUB -> rec.sourceType == SourceType.GITHUB
                ListFilter.FOUR_PDA -> rec.sourceType == SourceType.FOUR_PDA
                ListFilter.TELEGRAM -> rec.sourceType == SourceType.TELEGRAM
                ListFilter.KERNELSU -> rec.entryType == EntryType.KERNELSU_MODULE ||
                    rec.sourceType == SourceType.KERNELSU_REPO
                ListFilter.FORKS -> rec.isLlmFork || rec.upstreamRepo.isNotBlank()
            }
            if (!matchFilter) return@filter false
            if (q.isBlank()) return@filter true
            rec.displayName.lowercase().contains(q) ||
                rec.packageOrModuleId.lowercase().contains(q) ||
                rec.note.lowercase().contains(q)
        }
        // Sort actionable items to top
        val sorted = filtered.sortedWith(
            compareByDescending<AppRecord> { it.lastError.isNotBlank() }
                .thenByDescending { it.hasAutoUpdateReady }
                .thenByDescending { it.upstreamUpdateAvailable }
                .thenByDescending { it.installState == InstallState.NOT_INSTALLED }
                .thenByDescending { it.shouldAppearInManualQueue() }
                .thenBy { it.displayName.lowercase() }
        )
        adapter.submitList(sorted)
        b.countLabel.text = "Показано: ${sorted.size} из ${records.size} • потяни вниз для синхронизации и проверки"
    }

    private fun toast(msg: String) {
        if (isAdded) Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
