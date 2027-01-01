package ru.evilraider.upreinst.ui

import android.content.Context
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
import ru.evilraider.upreinst.util.OperationOutcome
import ru.evilraider.upreinst.util.OperationStatusManager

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
            OperationStatusManager.postInfo("Кандидаты на 4PDA не найдены")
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
                                .onFailure { OperationStatusManager.postInfo("Ошибка: ${it.message}", isError = true) }
                        } else {
                            OperationStatusManager.postInfo("Нет ссылки на пост", isError = true)
                        }
                    }
                }
            }
            .setNegativeButton("Назад", null)
            .show()
    }

    private fun installCandidate(
        @Suppress("UNUSED_PARAMETER") context: Context,
        @Suppress("UNUSED_PARAMETER") scope: CoroutineScope,
        app: UpReInstApp,
        record: AppRecord,
        candidate: FourPdaCandidate,
        rememberModder: Boolean,
        onDone: (() -> Unit)?
    ) {
        val label = candidate.version.ifBlank { candidate.title }
        app.appScope.launch {
            OperationStatusManager.runOperation(
                context = app,
                opKey = "4pda:${record.id}",
                startHeadline = "Установка ${record.displayName} ($label)…",
                notifTitle = record.displayName,
                showNotification = true,
                acquireWakeLock = true
            ) { reporter ->
                val dlUrl = if (candidate.downloadUrl.isNotBlank()) {
                    candidate.downloadUrl
                } else {
                    reporter.update("Получение ссылки из поста 4PDA…")
                    val res = SourceClients.resolveFourPdaCandidateDownload(
                        candidate = candidate,
                        cookie = app.settings.fourPdaCookie,
                        preferredAbi = app.settings.preferredAbi,
                        patterns = record.orderedSearchPatterns(),
                        expectedPackage = record.packageOrModuleId
                    )
                    res.getOrElse {
                        return@runOperation OperationOutcome("Не удалось получить файл: ${it.message}", hasError = true)
                    }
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

                reporter.update("Скачивание и установка: ${record.displayName}…")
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
                        OperationOutcome("${record.displayName}: установлено $ver$savedNote", hasError = false)
                    },
                    onFailure = {
                        OperationOutcome("${record.displayName}: ошибка установки: ${it.message}", hasError = true)
                    }
                )
            }
            withContext(Dispatchers.Main) {
                onDone?.invoke()
            }
        }
    }
}
