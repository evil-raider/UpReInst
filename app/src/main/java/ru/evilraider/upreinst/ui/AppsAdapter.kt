package ru.evilraider.upreinst.ui

import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import ru.evilraider.upreinst.R
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.EntryStatus
import ru.evilraider.upreinst.data.EntryType
import ru.evilraider.upreinst.data.UpdatePolicy
import ru.evilraider.upreinst.databinding.ItemAppRowBinding
import ru.evilraider.upreinst.net.UpdateEngine
import java.util.concurrent.Executors

class AppsAdapter(
    private val pm: PackageManager,
    private val llmStaleDaysProvider: (AppRecord) -> Int,
    private val onRowClick: (AppRecord) -> Unit,
    private val onStatusClick: (AppRecord) -> Unit,
    private val onOpenClick: (AppRecord) -> Unit,
    private val onModeLongClick: (AppRecord) -> Unit,
    private val onQuickRunClick: (AppRecord) -> Unit
) : ListAdapter<AppRecord, AppsAdapter.VH>(DIFF) {

    private val iconCache = LruCache<String, Drawable>(160)
    private val missingIcons = java.util.concurrent.ConcurrentHashMap<String, Pair<ru.evilraider.upreinst.data.InstallState, Long>>()
    private val iconExecutor = Executors.newFixedThreadPool(2)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemAppRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        iconExecutor.shutdownNow()
    }

    inner class VH(private val b: ItemAppRowBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(rec: AppRecord) {
            val ctx = b.root.context
            val nowMs = System.currentTimeMillis()
            val status = rec.resolveStatus(nowMs, llmStaleDaysProvider(rec))

            // Line 1: canonical status prefix (matches sort group) + clean original name
            val prefix = when {
                status.prefix.isNotEmpty() -> status.prefix
                rec.updatePolicy == UpdatePolicy.FREEZE -> "❄ "
                rec.deferredUntilManualCycle -> "… "
                else -> ""
            }
            b.appName.text = prefix + rec.displayName
            b.appName.alpha = if (rec.isExcluded) 0.55f else 1f

            // Line 2: package name or KernelSU module ID
            b.appPackage.text = rec.packageOrModuleId.ifBlank { rec.sourceType.label }

            // Line 3: important status / problem info only (full width, multi-line; hidden when OK)
            when {
                rec.lastError.isNotBlank() && !rec.isExcluded -> {
                    b.appStatusInfo.visibility = View.VISIBLE
                    b.appStatusInfo.text = rec.lastError
                    b.appStatusInfo.setTextColor(ContextCompat.getColor(ctx, R.color.status_err_text))
                    b.appStatusInfo.alpha = 0.92f
                }
                status == EntryStatus.LLM_STALE -> {
                    b.appStatusInfo.visibility = View.VISIBLE
                    val days = rec.llmDaysSinceUpdate(nowMs)
                    b.appStatusInfo.text = "LLM без обновл. ${days}д"
                    b.appStatusInfo.setTextColor(ContextCompat.getColor(ctx, R.color.status_err_text))
                    b.appStatusInfo.alpha = 0.95f
                }
                rec.isPlayAutoUpdateOff && !rec.isExcluded -> {
                    b.appStatusInfo.visibility = View.VISIBLE
                    b.appStatusInfo.text = "Автообн. в Play выкл."
                    b.appStatusInfo.setTextColor(ContextCompat.getColor(ctx, R.color.status_warn_text))
                    b.appStatusInfo.alpha = 0.95f
                }
                rec.manualReason.isNotBlank() && !rec.deferredUntilManualCycle && !rec.isExcluded -> {
                    b.appStatusInfo.visibility = View.VISIBLE
                    b.appStatusInfo.text = rec.manualReason
                    b.appStatusInfo.setTextColor(ContextCompat.getColor(ctx, R.color.status_warn_text))
                    b.appStatusInfo.alpha = 0.92f
                }
                else -> {
                    b.appStatusInfo.visibility = View.GONE
                    b.appStatusInfo.text = ""
                }
            }

            // Line 4: user's own note from the note field (full width, multi-line; hidden if empty)
            if (rec.note.isNotBlank()) {
                b.appNote.visibility = View.VISIBLE
                b.appNote.text = rec.note
                b.appNote.setTextColor(ContextCompat.getColor(ctx, R.color.pill_neutral_text))
                b.appNote.alpha = 0.85f
            } else {
                b.appNote.visibility = View.GONE
                b.appNote.text = ""
            }

            // Async icon loading with bounded LruCache to prevent scroll jank
            val iconKey = rec.packageOrModuleId
            b.appIcon.tag = iconKey
            val defaultTint = when {
                rec.entryType == EntryType.KERNELSU_MODULE -> 0xFF7C3AED.toInt()
                rec.isLlm -> 0xFF0D9488.toInt()
                else -> 0xFF1E8E63.toInt()
            }
            val cached = if (rec.entryType != EntryType.KERNELSU_MODULE && iconKey.isNotBlank()) {
                iconCache.get(iconKey)
            } else null
            if (cached != null) {
                b.appIcon.setImageDrawable(cached)
                b.appIcon.imageTintList = null
            } else {
                b.appIcon.setImageResource(R.drawable.ic_module)
                b.appIcon.imageTintList = ColorStateList.valueOf(defaultTint)
                val iconState = rec.installState to rec.installedUpdatedAtEpochMs
                if (rec.entryType != EntryType.KERNELSU_MODULE && iconKey.isNotBlank() && missingIcons[iconKey] != iconState) {
                    runCatching {
                        iconExecutor.execute {
                            val loaded = runCatching { pm.getApplicationIcon(iconKey) }.getOrNull()
                            if (loaded != null) {
                                missingIcons.remove(iconKey)
                                iconCache.put(iconKey, loaded)
                                b.appIcon.post {
                                    if (b.appIcon.tag == iconKey) {
                                        b.appIcon.setImageDrawable(loaded)
                                        b.appIcon.imageTintList = null
                                    }
                                }
                            } else {
                                missingIcons[iconKey] = iconState
                            }
                        }
                    }
                }
            }
            b.appIcon.alpha = if (rec.isExcluded) 0.5f else 1f

            // Column 1: pure Status (no source/policy mixed in) — strictly matches sort order
            val (btnText, bgColor, textColor) = when (status) {
                EntryStatus.ERROR, EntryStatus.LLM_STALE, EntryStatus.NOT_INSTALLED -> Triple(
                    status.badgeText,
                    ContextCompat.getColor(ctx, R.color.status_err_bg),
                    ContextCompat.getColor(ctx, R.color.status_err_text)
                )
                EntryStatus.NO_SOURCE, EntryStatus.LLM_UPDATE, EntryStatus.MANUAL_REVIEW, EntryStatus.PLAY_NO_AUTO -> Triple(
                    status.badgeText,
                    ContextCompat.getColor(ctx, R.color.status_warn_bg),
                    ContextCompat.getColor(ctx, R.color.status_warn_text)
                )
                EntryStatus.AUTO_READY -> Triple(
                    status.badgeText,
                    ContextCompat.getColor(ctx, R.color.status_update_bg),
                    ContextCompat.getColor(ctx, R.color.status_update_text)
                )
                EntryStatus.OK, EntryStatus.STORE -> Triple(
                    status.badgeText,
                    ContextCompat.getColor(ctx, R.color.status_ok_bg),
                    ContextCompat.getColor(ctx, R.color.status_ok_text)
                )
                EntryStatus.FROZEN, EntryStatus.EXCLUDED -> Triple(
                    status.badgeText,
                    ContextCompat.getColor(ctx, R.color.pill_neutral_bg),
                    ContextCompat.getColor(ctx, R.color.pill_neutral_text)
                )
            }
            b.btnAction.text = btnText
            b.btnAction.backgroundTintList = ColorStateList.valueOf(bgColor)
            b.btnAction.setTextColor(textColor)

            // Column 2: 2-line Mode / Source button (tap opens source / upstream link)
            // Mode `Авто` (UpReInst Root) is blue; `Маг.` (store self-auto), `Руч.`, `Мороз`, `Искл.` are neutral.
            val modeText = rec.modeShortLabel()
            val modeColor = if (modeText == "Авто") {
                ContextCompat.getColor(ctx, R.color.status_update_text)
            } else {
                ContextCompat.getColor(ctx, R.color.pill_neutral_text)
            }
            val srcText = rec.sourceShortLabel()
            val srcColor = if (rec.isLlm) 0xFF0F766E.toInt() else rec.sourceType.colorHex
            val combined = "$modeText\n$srcText"
            val spannable = SpannableString(combined).apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, modeText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(
                    ForegroundColorSpan(modeColor),
                    0, modeText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                setSpan(
                    ForegroundColorSpan(srcColor),
                    modeText.length + 1, combined.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                setSpan(
                    StyleSpan(Typeface.BOLD),
                    modeText.length + 1, combined.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            val hasOpenUrl = rec.effectiveOpenUrl().isNotBlank() ||
                (rec.upstreamUpdateAvailable && rec.upstreamCompareUrl().isNotBlank())
            b.btnModeSource.text = spannable
            b.btnModeSource.isEnabled = true
            b.btnModeSource.alpha = if (hasOpenUrl) 1f else 0.6f
            b.btnModeSource.backgroundTintList = ColorStateList.valueOf(
                if (rec.upstreamUpdateAvailable && rec.upstreamCompareUrl().isNotBlank()) {
                    ContextCompat.getColor(ctx, R.color.status_warn_bg)
                } else {
                    ContextCompat.getColor(ctx, R.color.pill_neutral_bg)
                }
            )

            // Column 3: Full-cycle arrow (↓) — bright blue if runnable, gray (clickable with Toast) if blocked
            val blockReason = UpdateEngine.canRunFullCycleReason(rec)
            b.btnQuickRun.text = "↓"
            b.btnQuickRun.isEnabled = true
            if (blockReason != null) {
                b.btnQuickRun.alpha = 0.45f
                b.btnQuickRun.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, R.color.pill_neutral_bg)
                )
                b.btnQuickRun.setTextColor(
                    ContextCompat.getColor(ctx, R.color.pill_neutral_text)
                )
            } else {
                b.btnQuickRun.alpha = 1f
                b.btnQuickRun.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, R.color.status_update_bg)
                )
                b.btnQuickRun.setTextColor(
                    ContextCompat.getColor(ctx, R.color.status_update_text)
                )
            }

            b.root.setOnClickListener { onRowClick(rec) }
            b.btnAction.setOnClickListener { onStatusClick(rec) }
            b.btnModeSource.setOnClickListener { onOpenClick(rec) }
            b.btnModeSource.setOnLongClickListener { v ->
                v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                onModeLongClick(rec)
                true
            }
            b.btnQuickRun.setOnClickListener { onQuickRunClick(rec) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<AppRecord>() {
            override fun areItemsTheSame(oldItem: AppRecord, newItem: AppRecord): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: AppRecord, newItem: AppRecord): Boolean =
                oldItem == newItem
        }
    }
}
