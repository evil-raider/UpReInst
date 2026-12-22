package ru.evilraider.upreinst.ui

import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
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
import ru.evilraider.upreinst.data.SourceType
import ru.evilraider.upreinst.data.UpdatePolicy
import ru.evilraider.upreinst.databinding.ItemAppRowBinding
import ru.evilraider.upreinst.net.UpdateEngine

class AppsAdapter(
    private val pm: PackageManager,
    private val llmStaleDaysProvider: (AppRecord) -> Int,
    private val onRowClick: (AppRecord) -> Unit,
    private val onStatusClick: (AppRecord) -> Unit,
    private val onOpenClick: (AppRecord) -> Unit,
    private val onQuickRunClick: (AppRecord) -> Unit
) : ListAdapter<AppRecord, AppsAdapter.VH>(DIFF) {

    private val iconCache = HashMap<String, Drawable?>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemAppRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(getItem(position))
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

            // Line 3: error (red), stale LLM (red), Play no-auto-update (amber), user note (muted), or manual reason (amber)
            when {
                rec.lastError.isNotBlank() && !rec.isExcluded -> {
                    b.appNote.visibility = View.VISIBLE
                    b.appNote.text = rec.lastError
                    b.appNote.setTextColor(ContextCompat.getColor(ctx, R.color.status_err_text))
                    b.appNote.alpha = 0.9f
                }
                status == EntryStatus.LLM_STALE -> {
                    b.appNote.visibility = View.VISIBLE
                    val days = rec.llmDaysSinceUpdate(nowMs)
                    b.appNote.text = if (rec.note.isNotBlank()) {
                        "LLM без обновл. ${days}д • ${rec.note}"
                    } else {
                        "LLM без обновл. ${days}д"
                    }
                    b.appNote.setTextColor(ContextCompat.getColor(ctx, R.color.status_err_text))
                    b.appNote.alpha = 0.95f
                }
                rec.isPlayAutoUpdateOff && !rec.isExcluded -> {
                    b.appNote.visibility = View.VISIBLE
                    b.appNote.text = if (rec.note.isNotBlank()) {
                        "Автообн. в Play выкл. • ${rec.note}"
                    } else {
                        "Автообн. в Play выкл."
                    }
                    b.appNote.setTextColor(ContextCompat.getColor(ctx, R.color.status_warn_text))
                    b.appNote.alpha = 0.95f
                }
                rec.note.isNotBlank() -> {
                    b.appNote.visibility = View.VISIBLE
                    b.appNote.text = rec.note
                    b.appNote.setTextColor(ContextCompat.getColor(ctx, R.color.pill_neutral_text))
                    b.appNote.alpha = 0.85f
                }
                rec.manualReason.isNotBlank() && !rec.deferredUntilManualCycle && !rec.isExcluded -> {
                    b.appNote.visibility = View.VISIBLE
                    b.appNote.text = rec.manualReason
                    b.appNote.setTextColor(ContextCompat.getColor(ctx, R.color.status_warn_text))
                    b.appNote.alpha = 0.9f
                }
                else -> {
                    b.appNote.visibility = View.GONE
                    b.appNote.text = ""
                }
            }

            // Icon loading with lightweight cache
            val iconKey = rec.packageOrModuleId
            val drawable = if (rec.entryType != EntryType.KERNELSU_MODULE && iconKey.isNotBlank()) {
                iconCache.getOrPut(iconKey) {
                    runCatching { pm.getApplicationIcon(iconKey) }.getOrNull()
                }
            } else null
            if (drawable != null) {
                b.appIcon.setImageDrawable(drawable)
                b.appIcon.imageTintList = null
            } else {
                b.appIcon.setImageResource(R.drawable.ic_module)
                val tint = when {
                    rec.entryType == EntryType.KERNELSU_MODULE -> 0xFF7C3AED.toInt()
                    rec.isLlm -> 0xFF0D9488.toInt()
                    else -> 0xFF1E8E63.toInt()
                }
                b.appIcon.imageTintList = ColorStateList.valueOf(tint)
            }
            b.appIcon.alpha = if (rec.isExcluded) 0.5f else 1f

            // Column 1: canonical Status badge (strictly matches sort order & line-1 prefix)
            val (btnText, bgColor, textColor) = when (status) {
                EntryStatus.ERROR -> Triple(
                    status.badgeText,
                    ContextCompat.getColor(ctx, R.color.status_err_bg),
                    ContextCompat.getColor(ctx, R.color.status_err_text)
                )
                EntryStatus.LLM_STALE -> Triple(
                    "LLM",
                    ContextCompat.getColor(ctx, R.color.status_err_bg),
                    ContextCompat.getColor(ctx, R.color.status_err_text)
                )
                EntryStatus.NO_SOURCE -> Triple(
                    status.badgeText,
                    ContextCompat.getColor(ctx, R.color.status_warn_bg),
                    ContextCompat.getColor(ctx, R.color.status_warn_text)
                )
                EntryStatus.NOT_INSTALLED -> Triple(
                    status.badgeText,
                    ContextCompat.getColor(ctx, R.color.status_err_bg),
                    ContextCompat.getColor(ctx, R.color.status_err_text)
                )
                EntryStatus.LLM_UPDATE -> Triple(
                    "LLM",
                    ContextCompat.getColor(ctx, R.color.status_warn_bg),
                    ContextCompat.getColor(ctx, R.color.status_warn_text)
                )
                EntryStatus.AUTO_READY -> Triple(
                    if (rec.isLlm) "LLM" else status.badgeText,
                    ContextCompat.getColor(ctx, R.color.status_update_bg),
                    ContextCompat.getColor(ctx, R.color.status_update_text)
                )
                EntryStatus.MANUAL_REVIEW, EntryStatus.PLAY_NO_AUTO -> Triple(
                    if (rec.isLlm) "LLM" else status.badgeText,
                    ContextCompat.getColor(ctx, R.color.status_warn_bg),
                    ContextCompat.getColor(ctx, R.color.status_warn_text)
                )
                EntryStatus.EXCLUDED -> Triple(
                    status.badgeText,
                    ContextCompat.getColor(ctx, R.color.pill_neutral_bg),
                    ContextCompat.getColor(ctx, R.color.pill_neutral_text)
                )
                EntryStatus.OK, EntryStatus.STORE -> if (rec.isLlm) {
                    Triple("LLM", 0x220D9488, 0xFF0F766E.toInt())
                } else {
                    Triple(
                        rec.sourceType.shortCode,
                        ContextCompat.getColor(ctx, R.color.pill_neutral_bg),
                        rec.sourceType.colorHex
                    )
                }
            }
            b.btnAction.text = btnText
            b.btnAction.backgroundTintList = ColorStateList.valueOf(bgColor)
            b.btnAction.setTextColor(textColor)

            // Column 2: Open link (source URL / store / TG post / upstream on fork update)
            val hasOpenUrl = rec.effectiveOpenUrl().isNotBlank() ||
                (rec.upstreamUpdateAvailable && rec.upstreamCompareUrl().isNotBlank())
            b.btnOpenLink.isEnabled = hasOpenUrl
            b.btnOpenLink.alpha = if (hasOpenUrl) 1f else 0.3f
            b.btnOpenLink.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(ctx, R.color.pill_neutral_bg)
            )
            b.btnOpenLink.setTextColor(
                if (rec.upstreamUpdateAvailable && rec.upstreamCompareUrl().isNotBlank()) {
                    ContextCompat.getColor(ctx, R.color.status_warn_text)
                } else {
                    ContextCompat.getColor(ctx, R.color.pill_neutral_text)
                }
            )

            // Column 3: Full cycle (check + download + Root install). Grayed & clickable with Toast if impossible.
            val blockReason = UpdateEngine.canRunFullCycleReason(rec)
            val canInstallViaRoot = rec.hasAutoUpdateReady ||
                (rec.latestAssetUrl.isNotBlank() && rec.sourceType.supportsAutoInstall)
            b.btnQuickRun.isEnabled = true
            when {
                blockReason != null -> {
                    b.btnQuickRun.text = "↻"
                    b.btnQuickRun.alpha = 0.35f
                    b.btnQuickRun.backgroundTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(ctx, R.color.pill_neutral_bg)
                    )
                    b.btnQuickRun.setTextColor(
                        ContextCompat.getColor(ctx, R.color.pill_neutral_text)
                    )
                }
                canInstallViaRoot -> {
                    b.btnQuickRun.text = "↓"
                    b.btnQuickRun.alpha = 1f
                    b.btnQuickRun.backgroundTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(ctx, R.color.status_update_bg)
                    )
                    b.btnQuickRun.setTextColor(
                        ContextCompat.getColor(ctx, R.color.status_update_text)
                    )
                }
                else -> {
                    b.btnQuickRun.text = "↻"
                    b.btnQuickRun.alpha = 1f
                    b.btnQuickRun.backgroundTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(ctx, R.color.pill_neutral_bg)
                    )
                    b.btnQuickRun.setTextColor(
                        ContextCompat.getColor(ctx, R.color.pill_neutral_text)
                    )
                }
            }

            b.root.setOnClickListener { onRowClick(rec) }
            b.btnAction.setOnClickListener { onStatusClick(rec) }
            b.btnOpenLink.setOnClickListener { onOpenClick(rec) }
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
