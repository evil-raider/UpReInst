package ru.evilraider.upreinst.ui

import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.net.FourPdaCandidate
import ru.evilraider.upreinst.net.SourceClients
import ru.evilraider.upreinst.net.UpdateEngine
import ru.evilraider.upreinst.util.LinkLauncher

/**
 * Displays up to 5 header candidates + 5 recent-post candidates from a 4PDA topic
 * so the user can pick a mod to install via Root, optionally remember the modder, or open the post.
 */
object FourPdaCandidatePicker {

    fun show(
        context: Context,
        scope: CoroutineScope,
        app: UpReInstApp,
        record: AppRecord,
        candidates: List<FourPdaCandidate>,
        onDone: (() -> Unit)? = null
    ) {
        if (candidates.isEmpty()) {
            Toast.makeText(context, "Кандидаты на 4PDA не найдены", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = candidates.map { c ->
            val ver = if (c.version.isNotBlank()) "v${c.version} " else ""
            val auth = if (c.author.isNotBlank()) " • ${c.author}" else ""
            val date = if (c.date.isNotBlank()) " • ${c.date}" else ""
            val mark = if (c.downloadUrl.isNotBlank()) "⬇ " else "↗ "
            "$mark[${c.origin.label}] $ver— ${c.title}$auth$date"
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle("4PDA: кандидаты (${record.displayName})")
            .setItems(labels) { _, idx ->
                showCandidateActions(context, scope, app, record, candidates[idx], onDone)
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun showCandidateActions(
        context: Context,
        scope: CoroutineScope,
        app: UpReInstApp,
        record: AppRecord,
        candidate: FourPdaCandidate,
        onDone: (() -> Unit)?
    ) {
        val actions = arrayOf(
            "Установить (Root)",
            "Установить + запомнить мододела",
            "Открыть пост в браузере"
        )
        val subtitle = buildString {
            append("[${candidate.origin.label}] ")
            if (candidate.version.isNotBlank()) append("v${candidate.version} ")
            if (candidate.author.isNotBlank()) append("(${candidate.author})")
        }.trim()

        AlertDialog.Builder(context)
            .setTitle(subtitle.ifBlank { candidate.title })
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> installCandidate(context, scope, app, record, candidate, rememberModder = false, onDone)
                    1 -> installCandidate(context, scope, app, record, candidate, rememberModder = true, onDone)
                    2 -> {
                        val url = candidate.postUrl.ifBlank { candidate.downloadUrl }
                        if (url.isNotBlank()) {
                            LinkLauncher.openUrl(context, url)
                                .onFailure { Toast.makeText(context, "Ошибка: ${it.message}", Toast.LENGTH_SHORT).show() }
                        } else {
                            Toast.makeText(context, "Нет ссылки на пост", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            .setNegativeButton("Назад", null)
            .show()
    }

    private fun installCandidate(
        context: Context,
        @Suppress("UNUSED_PARAMETER") scope: CoroutineScope,
        app: UpReInstApp,
        record: AppRecord,
        candidate: FourPdaCandidate,
        rememberModder: Boolean,
        onDone: (() -> Unit)?
    ) {
        Toast.makeText(context, "Загружаю кандидата ${candidate.version.ifBlank { candidate.title }}…", Toast.LENGTH_SHORT).show()
        app.appScope.launch {
            val resultMsg = runCatching {
                val dlUrl = if (candidate.downloadUrl.isNotBlank()) {
                    candidate.downloadUrl
                } else {
                    val res = SourceClients.resolveFourPdaCandidateDownload(
                        candidate = candidate,
                        cookie = app.settings.fourPdaCookie,
                        preferredAbi = app.settings.preferredAbi,
                        patterns = record.orderedSearchPatterns()
                    )
                    res.getOrElse { return@runCatching "Не удалось получить файл: ${it.message}" }
                }

                val targetRec = if (rememberModder && candidate.author.isNotBlank()) {
                    val escapedAuthor = Regex.escape(candidate.author.trim())
                    val updated = record.copy(
                        preferredModder = candidate.author,
                        assetRegex = record.assetRegex.ifBlank { escapedAuthor }
                    )
                    app.db.upsert(updated)
                    updated
                } else record

                val installRes = UpdateEngine(app, app.db, app.settings).installRecordViaRoot(
                    record = targetRec,
                    allowSignatureMismatch = true,
                    overrideDownloadUrl = dlUrl,
                    overrideVersion = candidate.version,
                    overrideAuthor = candidate.author
                )
                installRes.fold(
                    onSuccess = { installed ->
                        val ver = installed.installedVersion.ifBlank { candidate.version }
                        val savedNote = if (rememberModder && candidate.author.isNotBlank()) " (запомнен ${candidate.author})" else ""
                        "Установлено: $ver$savedNote"
                    },
                    onFailure = { "Ошибка установки: ${it.message}" }
                )
            }.getOrElse { "Ошибка: ${it.message}" }

            withContext(Dispatchers.Main) {
                Toast.makeText(app, resultMsg, Toast.LENGTH_LONG).show()
                onDone?.invoke()
            }
        }
    }
}
