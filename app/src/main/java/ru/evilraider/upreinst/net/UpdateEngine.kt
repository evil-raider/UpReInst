package ru.evilraider.upreinst.net

import android.content.Context
import ru.evilraider.upreinst.data.AppDatabase
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.EntryType
import ru.evilraider.upreinst.data.InstallState
import ru.evilraider.upreinst.data.SettingsStore
import ru.evilraider.upreinst.data.SourceType
import ru.evilraider.upreinst.data.UpdatePolicy
import ru.evilraider.upreinst.root.RootShell
import ru.evilraider.upreinst.sync.DeviceSyncManager
import ru.evilraider.upreinst.util.AppLog
import ru.evilraider.upreinst.util.VersionComparator
import java.io.File

data class AutoUpdateCycleResult(
    val checked: Int,
    val installed: Int,
    val failed: List<Pair<String, String>>
)

class UpdateEngine(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsStore
) {

    private val downloadDir: File
        get() = File(context.cacheDir, "downloads").apply { mkdirs() }

    fun checkRecord(record: AppRecord): AppRecord {
        if (record.updatePolicy == UpdatePolicy.FREEZE) {
            return record.copy(lastCheckedAtEpochMs = System.currentTimeMillis())
        }
        val now = System.currentTimeMillis()
        var updated = record.copy(lastCheckedAtEpochMs = now)

        when (record.sourceType) {
            SourceType.GITHUB -> {
                val repo = record.forkRepo.ifBlank {
                    SourceClients.extractGitHubOwnerRepo(record.sourceUrl).orEmpty()
                }.ifBlank {
                    SourceClients.extractGitHubOwnerRepo(record.backupSourceUrl).orEmpty()
                }
                if (repo.isNotBlank()) {
                    var relRes = SourceClients.fetchGitHubLatestRelease(
                        ownerRepo = repo,
                        entryType = record.entryType,
                        assetRegex = record.assetRegex,
                        githubToken = settings.githubToken,
                        preferredAbi = settings.preferredAbi
                    )
                    if (relRes.isFailure && record.backupSourceUrl.isNotBlank()) {
                        val backupRepo = SourceClients.extractGitHubOwnerRepo(record.backupSourceUrl)
                        if (!backupRepo.isNullOrBlank() && backupRepo != repo) {
                            relRes = SourceClients.fetchGitHubLatestRelease(
                                ownerRepo = backupRepo,
                                entryType = record.entryType,
                                assetRegex = record.assetRegex,
                                githubToken = settings.githubToken,
                                preferredAbi = settings.preferredAbi
                            )
                        }
                    }
                    relRes.onSuccess { rel ->
                        val isNewer = record.installState != InstallState.INSTALLED ||
                            record.installedVersion.isBlank() ||
                            VersionComparator.isNewer(rel.tag, record.installedVersion)
                        updated = updated.copy(
                            latestVersion = rel.tag,
                            latestForkVersion = if (record.isLlmFork) rel.tag else updated.latestForkVersion,
                            latestAssetUrl = rel.assetUrl,
                            hasAutoUpdateReady = isNewer && rel.assetUrl.isNotBlank() &&
                                record.updatePolicy == UpdatePolicy.AUTO,
                            needsManualReview = if (isNewer && record.updatePolicy == UpdatePolicy.MANUAL) {
                                true
                            } else if (!isNewer && record.lastError.isBlank() && !record.upstreamUpdateAvailable) {
                                false
                            } else updated.needsManualReview,
                            manualReason = when {
                                isNewer && record.updatePolicy == UpdatePolicy.MANUAL -> "GitHub: ${rel.tag}"
                                !isNewer -> ""
                                else -> updated.manualReason
                            },
                            lastError = ""
                        )
                    }.onFailure { err ->
                        updated = updated.copy(lastError = "GitHub: ${err.message}")
                    }
                }
            }

            SourceType.KERNELSU_REPO -> {
                val gh = SourceClients.resolveKernelSuRepoUrl(record.effectiveOpenUrl()).getOrNull()
                if (!gh.isNullOrBlank()) {
                    val relRes = SourceClients.fetchGitHubLatestRelease(
                        ownerRepo = gh,
                        entryType = EntryType.KERNELSU_MODULE,
                        assetRegex = record.assetRegex.ifBlank { "\\.zip$" },
                        githubToken = settings.githubToken,
                        preferredAbi = settings.preferredAbi
                    )
                    relRes.onSuccess { rel ->
                        val isNewer = record.installedVersion.isBlank() ||
                            VersionComparator.isNewer(rel.tag, record.installedVersion)
                        updated = updated.copy(
                            latestVersion = rel.tag,
                            latestAssetUrl = rel.assetUrl,
                            hasAutoUpdateReady = isNewer && rel.assetUrl.isNotBlank(),
                            lastError = ""
                        )
                    }.onFailure { err ->
                        updated = updated.copy(lastError = "KernelSU Repo: ${err.message}")
                    }
                }
            }

            SourceType.RUSTORE -> {
                if (record.packageOrModuleId.isNotBlank()) {
                    SourceClients.fetchRuStoreVersion(record.packageOrModuleId).onSuccess { ver ->
                        val isNewer = record.installedVersion.isBlank() ||
                            VersionComparator.isNewer(ver, record.installedVersion)
                        updated = updated.copy(
                            latestVersion = ver,
                            needsManualReview = isNewer || updated.needsManualReview,
                            manualReason = if (isNewer) "RuStore: $ver (уст. ${record.installedVersion})" else updated.manualReason,
                            lastError = ""
                        )
                    }.onFailure {
                        AppLog.log("RuStore", "${record.packageOrModuleId}: ${it.message}")
                    }
                }
            }

            SourceType.FOUR_PDA -> {
                val officialHint = if (record.packageOrModuleId.isNotBlank()) {
                    SourceClients.fetchRuStoreVersion(record.packageOrModuleId).getOrNull()
                        ?: record.installedVersion.takeIf { it.isNotBlank() }
                } else record.installedVersion.takeIf { it.isNotBlank() }
                val res = SourceClients.checkFourPda(record, settings.fourPdaCookie, officialHint)
                updated = updated.copy(
                    latestVersion = res.foundVersion.orEmpty().ifBlank { updated.latestVersion },
                    latestAssetUrl = res.downloadUrl.orEmpty(),
                    hasAutoUpdateReady = !res.requiresManual && !res.downloadUrl.isNullOrBlank() &&
                        record.updatePolicy == UpdatePolicy.AUTO,
                    needsManualReview = res.requiresManual,
                    manualReason = res.message
                )
            }

            SourceType.DIRECT_APK -> {
                val url = record.effectiveOpenUrl()
                if (url.isNotBlank()) {
                    SourceClients.fetchDirectHeadSignature(url).onSuccess { sig ->
                        val changed = record.lastHeadSignature.isNotBlank() && record.lastHeadSignature != sig
                        updated = updated.copy(
                            lastHeadSignature = sig,
                            latestAssetUrl = url,
                            hasAutoUpdateReady = changed && record.updatePolicy == UpdatePolicy.AUTO,
                            lastError = ""
                        )
                    }.onFailure { err ->
                        updated = updated.copy(lastError = "Direct APK: ${err.message}")
                    }
                }
            }

            SourceType.TELEGRAM -> {
                val tgRes = SourceClients.checkTelegramChannel(record)
                val match = tgRes.bestMatch
                if (match != null) {
                    val isNewer = match.version.isBlank() ||
                        record.installedVersion.isBlank() ||
                        VersionComparator.isNewer(match.version, record.installedVersion)
                    updated = updated.copy(
                        latestVersion = match.version.ifBlank { updated.latestVersion },
                        latestPostUrl = match.postUrl,
                        needsManualReview = isNewer,
                        manualReason = if (isNewer) tgRes.message else ""
                    )
                } else {
                    updated = updated.copy(
                        needsManualReview = true,
                        manualReason = tgRes.message
                    )
                }
            }

            SourceType.CUSTOM_URL, SourceType.GOOGLE_PLAY, SourceType.UNKNOWN -> {
                if (record.sourceType == SourceType.UNKNOWN) {
                    updated = updated.copy(
                        needsManualReview = true,
                        manualReason = "Неизвестный источник — укажи ссылку"
                    )
                }
            }
        }

        // Check LLM fork upstream repo independently!
        if (record.upstreamRepo.isNotBlank()) {
            val upSlug = SourceClients.extractGitHubOwnerRepo(record.upstreamRepo)
            if (upSlug != null) {
                SourceClients.fetchGitHubLatestRelease(
                    ownerRepo = upSlug,
                    entryType = record.entryType,
                    assetRegex = "",
                    githubToken = settings.githubToken
                ).onSuccess { upRel ->
                    val baseline = updated.latestForkVersion
                        .ifBlank { updated.latestVersion }
                        .ifBlank { updated.installedVersion }
                    val upNewer = baseline.isBlank() || VersionComparator.isNewer(upRel.tag, baseline)
                    updated = updated.copy(
                        latestUpstreamVersion = upRel.tag,
                        upstreamUpdateAvailable = upNewer,
                        needsManualReview = if (upNewer) true else updated.needsManualReview,
                        manualReason = if (upNewer) {
                            "Апстрим ${upRel.tag} > форк ${baseline.ifBlank { "?" }}"
                        } else updated.manualReason
                    )
                }.onFailure {
                    AppLog.log("Upstream", "$upSlug: ${it.message}")
                }
            }
        }

        db.upsert(updated)
        return updated
    }

    fun checkAll(): List<AppRecord> {
        val all = db.getAllRecords()
        return all.map { checkRecord(it) }
    }

    /**
     * Downloads and silently installs an APK or KernelSU module via Root ONLY.
     * No fallback to standard installer intents!
     */
    fun installRecordViaRoot(record: AppRecord): Result<AppRecord> {
        RootShell.requireRoot().getOrElse { err ->
            val failed = record.copy(lastError = err.message.orEmpty())
            db.upsert(failed)
            return Result.failure(err)
        }

        val current = if (record.latestAssetUrl.isBlank()) checkRecord(record) else record
        val downloadUrl = current.latestAssetUrl
            .ifBlank { if (current.sourceType == SourceType.DIRECT_APK) current.effectiveOpenUrl() else "" }

        if (downloadUrl.isBlank()) {
            val err = IllegalStateException("Нет прямой ссылки на файл для скачивания")
            db.upsert(current.copy(lastError = err.message.orEmpty()))
            return Result.failure(err)
        }

        val ext = if (current.entryType == EntryType.KERNELSU_MODULE ||
            downloadUrl.endsWith(".zip", ignoreCase = true)
        ) "zip" else "apk"
        val destFile = File(downloadDir, "${current.id.replace(Regex("[^a-zA-Z0-9_]"), "_")}.$ext")
        val dlRes = SourceClients.downloadFile(
            url = downloadUrl,
            dest = destFile,
            cookie = settings.fourPdaCookie,
            githubToken = settings.githubToken
        )
        if (dlRes.isFailure) {
            val err = dlRes.exceptionOrNull() ?: IllegalStateException("Ошибка скачивания")
            db.upsert(current.copy(lastError = err.message.orEmpty()))
            return Result.failure(err)
        }

        val installRes: Result<Unit> = if (ext == "zip") {
            RootShell.installKernelSuModule(destFile).map { }
        } else {
            RootShell.installApk(destFile)
        }
        destFile.delete()

        return installRes.map {
            val ok = current.copy(
                installedVersion = current.latestVersion.ifBlank { current.installedVersion },
                installState = InstallState.INSTALLED,
                hasAutoUpdateReady = false,
                lastError = "",
                needsManualReview = if (current.upstreamUpdateAvailable) true else false,
                manualReason = if (current.upstreamUpdateAvailable) current.manualReason else "",
                lastUpdatedAtEpochMs = System.currentTimeMillis()
            )
            db.upsert(ok)
            ok
        }.onFailure { err ->
            db.upsert(current.copy(lastError = err.message.orEmpty()))
        }
    }

    fun runAutoUpdateCycle(): AutoUpdateCycleResult {
        DeviceSyncManager(context, db).syncAll()
        val eligible = db.getAllRecords().filter { it.isEligibleForAutoInstall() }
        var installed = 0
        val failed = mutableListOf<Pair<String, String>>()

        val rootOk = RootShell.isRootAvailable()
        if (!rootOk && eligible.isNotEmpty()) {
            val msg = "Root-доступ отсутствует (фоллбэк отключён)"
            eligible.forEach { rec ->
                db.upsert(rec.copy(lastError = msg))
                failed.add(rec.displayName to msg)
            }
            settings.lastAutoUpdateEpochMs = System.currentTimeMillis()
            return AutoUpdateCycleResult(eligible.size, 0, failed)
        }

        for (rec in eligible) {
            val checked = checkRecord(rec)
            if (checked.lastError.isNotBlank()) {
                failed.add(checked.displayName to checked.lastError)
                continue
            }
            if (checked.hasAutoUpdateReady) {
                val res = installRecordViaRoot(checked)
                if (res.isSuccess) {
                    installed++
                } else {
                    failed.add(checked.displayName to (res.exceptionOrNull()?.message ?: "Ошибка установки"))
                }
            }
        }
        settings.lastAutoUpdateEpochMs = System.currentTimeMillis()
        AppLog.log("AutoUpdate", "checked=${eligible.size} installed=$installed failed=${failed.size}")
        return AutoUpdateCycleResult(eligible.size, installed, failed)
    }

    fun runManualReviewCycle(): List<AppRecord> {
        // Clear deferred flags for the new manual review cycle
        val deferredCleared = db.getAllRecords().filter { it.deferredUntilManualCycle }.map {
            it.copy(deferredUntilManualCycle = false, deferredAtEpochMs = 0L)
        }
        if (deferredCleared.isNotEmpty()) db.upsertAll(deferredCleared)

        DeviceSyncManager(context, db).syncAll()
        checkAll()

        val manualItems = db.getAllRecords().filter { it.shouldAppearInManualQueue() }
        settings.lastManualNotifyEpochMs = System.currentTimeMillis()
        AppLog.log("ManualCycle", "items=${manualItems.size}")
        return manualItems
    }
}
