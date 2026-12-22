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
import ru.evilraider.upreinst.data.EntryType
import ru.evilraider.upreinst.data.InstallState
import ru.evilraider.upreinst.data.SourceType
import ru.evilraider.upreinst.data.UpdatePolicy
import ru.evilraider.upreinst.databinding.ItemAppRowBinding

class AppsAdapter(
    private val pm: PackageManager,
    private val onRowClick: (AppRecord) -> Unit,
    private val onActionClick: (AppRecord) -> Unit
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

            // Line 1: subtle status marker + clean original name (no "(LLM)")
            val prefix = when {
                rec.lastError.isNotBlank() -> "⚠ "
                rec.upstreamUpdateAvailable -> "↻ "
                rec.hasAutoUpdateReady -> "↑ "
                rec.installState == InstallState.NOT_INSTALLED -> "× "
                rec.updatePolicy == UpdatePolicy.FREEZE -> "❄ "
                rec.deferredUntilManualCycle -> "… "
                else -> ""
            }
            b.appName.text = prefix + rec.displayName

            // Line 2: package name or KernelSU module ID
            b.appPackage.text = rec.packageOrModuleId.ifBlank { rec.sourceType.label }

            // Line 3: error (red), user note (muted), or manual reason (amber) — hidden if empty
            when {
                rec.lastError.isNotBlank() -> {
                    b.appNote.visibility = View.VISIBLE
                    b.appNote.text = rec.lastError
                    b.appNote.setTextColor(ContextCompat.getColor(ctx, R.color.status_err_text))
                    b.appNote.alpha = 0.9f
                }
                rec.note.isNotBlank() -> {
                    b.appNote.visibility = View.VISIBLE
                    b.appNote.text = rec.note
                    b.appNote.setTextColor(ContextCompat.getColor(ctx, R.color.pill_neutral_text))
                    b.appNote.alpha = 0.85f
                }
                rec.manualReason.isNotBlank() && !rec.deferredUntilManualCycle -> {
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
                val tint = when (rec.entryType) {
                    EntryType.KERNELSU_MODULE -> 0xFF7C3AED.toInt()
                    EntryType.LLM_FORK -> 0xFF0D9488.toInt()
                    EntryType.APP -> 0xFF1E8E63.toInt()
                }
                b.appIcon.imageTintList = ColorStateList.valueOf(tint)
            }

            // One consistent label = one consistent action
            val (btnText, bgColor, textColor) = when {
                rec.lastError.isNotBlank() -> Triple(
                    "Сбой",
                    ContextCompat.getColor(ctx, R.color.status_err_bg),
                    ContextCompat.getColor(ctx, R.color.status_err_text)
                )
                rec.hasAutoUpdateReady -> Triple(
                    "Авто",
                    ContextCompat.getColor(ctx, R.color.status_update_bg),
                    ContextCompat.getColor(ctx, R.color.status_update_text)
                )
                rec.upstreamUpdateAvailable -> Triple(
                    "Форк",
                    ContextCompat.getColor(ctx, R.color.status_warn_bg),
                    ContextCompat.getColor(ctx, R.color.status_warn_text)
                )
                rec.installState == InstallState.NOT_INSTALLED -> Triple(
                    "Не уст.",
                    ContextCompat.getColor(ctx, R.color.status_err_bg),
                    ContextCompat.getColor(ctx, R.color.status_err_text)
                )
                rec.sourceType == SourceType.UNKNOWN -> Triple(
                    "?",
                    ContextCompat.getColor(ctx, R.color.status_warn_bg),
                    ContextCompat.getColor(ctx, R.color.status_warn_text)
                )
                else -> Triple(
                    rec.sourceType.shortCode,
                    ContextCompat.getColor(ctx, R.color.pill_neutral_bg),
                    rec.sourceType.colorHex
                )
            }

            b.btnAction.text = btnText
            b.btnAction.backgroundTintList = ColorStateList.valueOf(bgColor)
            b.btnAction.setTextColor(textColor)

            b.root.setOnClickListener { onRowClick(rec) }
            b.btnAction.setOnClickListener { onActionClick(rec) }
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
