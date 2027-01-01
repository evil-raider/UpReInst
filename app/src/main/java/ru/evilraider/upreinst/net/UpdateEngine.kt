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
import ru.evilraider.upreinst.util.ApkInspector
import ru.evilraider.upreinst.util.AppLog
import ru.evilraider.upreinst.util.VersionComparator
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

class AltModDeferredException(message: String) : IllegalStateException(message)

data class AutoUpdateCycleResult(
    val checked: Int,
    val installed: Int,
    val failed: List<Pair<String, String>>
)

data class FullCycleResult(
    val record: AppRecord,
    val success: Boolean,
    val installed: Boolean,
    val message: String,
    val fourPdaCandidates: List<FourPdaCandidate> = emptyList()
)

class UpdateEngine(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsStore
) {

    private val downloadDir: File
        get() = File(context.cacheDir, "downloads").apply { mkdirs() }

    fun checkRecord(record: AppRecord, persist: Boolean = true): AppRecord {
        if (record.updatePolicy == UpdatePolicy.FREEZE || record.isExcluded) {
            return record.copy(lastCheckedAtEpochMs = System.currentTimeMillis())
        }
        val now = System.currentTimeMillis()
        var updated = record.copy(lastCheckedAtEpochMs = now)
        var forkPublishedAt = ""

        val isRuStoreSelf = record.sourceType == SourceType.RUSTORE &&
            record.packageOrModuleId.equals("ru.vk.store", ignoreCase = true)
        val treeRefGlobal = SourceClients.extractGitHubTreeRef(record.effectiveOpenUrl())
        val activeHtmlRule = if (treeRefGlobal == null && !isRuStoreSelf) {
            record.customRule?.takeIf {
                it.enabled && it.hasHtmlSelectors() && record.sourceType != SourceType.FOUR_PDA
            }
        } else null
        val activeRuleUrl = activeHtmlRule?.let {
            it.checkUrl.ifBlank { it.sourceUrl }.ifBlank { record.effectiveOpenUrl() }
        }.orEmpty()

        if (activeHtmlRule != null && activeRuleUrl.isNotBlank()) {
            SourceClients.checkHtmlWithCustomRule(activeRuleUrl, activeHtmlRule, settings.fourPdaCookie)
                .onSuccess { res ->
                    if (res.error != null) {
                        updated = updated.copy(lastError = "Правило: ${res.error}")
                    } else {
                        val ver = res.version.orEmpty()
                        val dl = res.downloadUrl.orEmpty()
                        val isNewer = ver.isNotBlank() && (
                            record.installState != InstallState.INSTALLED ||
                                record.installedVersion.isBlank() ||
                                VersionComparator.isReleaseNewer(
                                    candidateVersion = ver,
                                    installedVersion = record.installedVersion,
                                    releaseEpochMs = record.lastReleaseEpochMs,
                                    installedUpdatedAtEpochMs = record.installedUpdatedAtEpochMs,
                                    installedVersionCode = record.installedVersionCode,
                                    installedReleaseTag = record.installedReleaseTag
                                )
                            )
                        val autoReady = isNewer && dl.isNotBlank() && record.updatePolicy == UpdatePolicy.AUTO
                        updated = updated.copy(
                            latestVersion = ver.ifBlank { updated.latestVersion },
                            latestAssetUrl = dl.ifBlank { if (!isNewer) "" else updated.latestAssetUrl },
                            latestPostUrl = res.postUrl.orEmpty().ifBlank { updated.latestPostUrl },
                            hasAutoUpdateReady = autoReady,
                            needsManualReview = isNewer && !autoReady && record.updatePolicy != UpdatePolicy.STORE_AUTO,
                            manualReason = when {
                                !isNewer || autoReady || record.updatePolicy == UpdatePolicy.STORE_AUTO -> ""
                                dl.isBlank() -> "Найдена $ver (уст. ${record.installedVersion}), но нет прямой ссылки на APK — открой сайт и скачай вручную"
                                else -> "Доступна $ver (уст. ${record.installedVersion}, ручной режим) — нажми ↓ для установки"
                            },
                            lastError = ""
                        )
                    }
                }
                .onFailure { err ->
                    updated = updated.copy(lastError = "Правило: ${err.message}")
                }
        } else if (treeRefGlobal != null) {
            SourceClients.fetchGitHubDirectoryLatest(
                treeRef = treeRefGlobal,
                entryType = record.entryType,
                assetRegexes = record.orderedSearchPatterns(),
                githubToken = settings.githubToken,
                preferredAbi = settings.preferredAbi
            ).onSuccess { rel ->
                forkPublishedAt = rel.publishedAt
                val relEpoch = runCatching {
                    if (rel.publishedAt.isNotBlank()) java.time.Instant.parse(rel.publishedAt).toEpochMilli() else 0L
                }.getOrDefault(0L)
                val isNewer = record.installState != InstallState.INSTALLED ||
                    record.installedVersion.isBlank() ||
                    VersionComparator.isReleaseNewer(
                        candidateVersion = rel.tag,
                        installedVersion = record.installedVersion,
                        releaseEpochMs = relEpoch,
                        installedUpdatedAtEpochMs = record.installedUpdatedAtEpochMs,
                        installedVersionCode = record.installedVersionCode,
                        installedReleaseTag = record.installedReleaseTag
                    )
                val autoReady = isNewer && rel.assetUrl.isNotBlank() && record.updatePolicy == UpdatePolicy.AUTO
                updated = updated.copy(
                    latestVersion = rel.tag,
                    latestForkVersion = if (record.isLlm) rel.tag else updated.latestForkVersion,
                    lastReleaseEpochMs = if (relEpoch > 0L) relEpoch else updated.lastReleaseEpochMs,
                    latestAssetUrl = rel.assetUrl,
                    hasAutoUpdateReady = autoReady,
                    needsManualReview = isNewer && !autoReady && record.updatePolicy != UpdatePolicy.STORE_AUTO,
                    manualReason = if (isNewer && !autoReady && record.updatePolicy != UpdatePolicy.STORE_AUTO) {
                        "Доступна ${rel.tag} (уст. ${record.installedVersion}, ручной режим) — нажми ↓ для установки"
                    } else "",
                    lastError = ""
                )
            }.onFailure { err ->
                updated = updated.copy(lastError = "GitHub папка: ${err.message}")
            }
        } else when (record.sourceType) {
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
                        preferredAbi = settings.preferredAbi,
                        assetRegexes = record.orderedSearchPatterns()
                    )
                    if (relRes.isFailure && record.backupSourceUrl.isNotBlank()) {
                        val backupRepo = SourceClients.extractGitHubOwnerRepo(record.backupSourceUrl)
                        if (!backupRepo.isNullOrBlank() && backupRepo != repo) {
                            relRes = SourceClients.fetchGitHubLatestRelease(
                                ownerRepo = backupRepo,
                                entryType = record.entryType,
                                assetRegex = record.assetRegex,
                                githubToken = settings.githubToken,
                                preferredAbi = settings.preferredAbi,
                                assetRegexes = record.orderedSearchPatterns()
                            )
                        }
                    }
                    relRes.onSuccess { rel ->
                        forkPublishedAt = rel.publishedAt
                        val relEpoch = runCatching {
                            if (rel.publishedAt.isNotBlank()) java.time.Instant.parse(rel.publishedAt).toEpochMilli() else 0L
                        }.getOrDefault(0L)
                        val isNewer = record.installState != InstallState.INSTALLED ||
                            record.installedVersion.isBlank() ||
                            VersionComparator.isReleaseNewer(
                                candidateVersion = rel.tag,
                                installedVersion = record.installedVersion,
                                releaseEpochMs = relEpoch,
                                installedUpdatedAtEpochMs = record.installedUpdatedAtEpochMs,
                                installedVersionCode = record.installedVersionCode,
                                installedReleaseTag = record.installedReleaseTag
                            )
                        val filterMissing = isNewer && record.orderedSearchPatterns().isNotEmpty() && rel.assetUrl.isBlank()
                        val autoAssetMissing = isNewer && rel.assetUrl.isBlank() && record.updatePolicy == UpdatePolicy.AUTO
                        val autoReady = isNewer && rel.assetUrl.isNotBlank() && record.updatePolicy == UpdatePolicy.AUTO
                        updated = updated.copy(
                            latestVersion = rel.tag,
                            latestForkVersion = if (record.isLlm) rel.tag else updated.latestForkVersion,
                            lastReleaseEpochMs = if (relEpoch > 0L) relEpoch else updated.lastReleaseEpochMs,
                            latestAssetUrl = rel.assetUrl,
                            hasAutoUpdateReady = autoReady,
                            needsManualReview = when {
                                filterMissing -> true
                                autoAssetMissing -> true
                                isNewer && record.updatePolicy == UpdatePolicy.MANUAL -> true
                                else -> false
                            },
                            manualReason = when {
                                filterMissing -> "GitHub ${rel.tag}: нет файла под фильтр «${record.orderedSearchPatterns().joinToString(" / ")}» — проверь фильтр в карточке"
                                autoAssetMissing -> "GitHub ${rel.tag}: не найден APK/ZIP для твоей архитектуры — открой релиз вручную"
                                isNewer && record.updatePolicy == UpdatePolicy.MANUAL ->
                                    "Доступна ${rel.tag} (уст. ${record.installedVersion}, ручной режим) — нажми ↓ для установки"
                                else -> ""
                            },
                            lastError = ""
                        )
                    }.onFailure { err ->
                        updated = updated.copy(lastError = "GitHub: ${err.message}")
                    }
                }
            }

            SourceType.KERNELSU_REPO -> {
                val ghRes = SourceClients.resolveKernelSuRepoUrl(record.effectiveOpenUrl())
                val gh = ghRes.getOrNull()
                if (gh.isNullOrBlank()) {
                    val errMsg = ghRes.exceptionOrNull()?.message ?: "не найден GitHub-репозиторий для модуля"
                    updated = updated.copy(lastError = "KernelSU Repo: $errMsg")
                } else {
                    val relRes = SourceClients.fetchGitHubLatestRelease(
                        ownerRepo = gh,
                        entryType = EntryType.KERNELSU_MODULE,
                        assetRegex = record.assetRegex.ifBlank { "\\.zip$" },
                        githubToken = settings.githubToken,
                        preferredAbi = settings.preferredAbi,
                        assetRegexes = record.orderedSearchPatterns().ifEmpty { listOf("\\.zip$") }
                    )
                    relRes.onSuccess { rel ->
                        val relEpoch = runCatching {
                            if (rel.publishedAt.isNotBlank()) java.time.Instant.parse(rel.publishedAt).toEpochMilli() else 0L
                        }.getOrDefault(0L)
                        val isNewer = record.installState != InstallState.INSTALLED ||
                            record.installedVersion.isBlank() ||
                            VersionComparator.isReleaseNewer(
                                candidateVersion = rel.tag,
                                installedVersion = record.installedVersion,
                                releaseEpochMs = relEpoch,
                                installedUpdatedAtEpochMs = record.installedUpdatedAtEpochMs,
                                installedVersionCode = record.installedVersionCode,
                                installedReleaseTag = record.installedReleaseTag
                            )
                        val assetMissing = isNewer && rel.assetUrl.isBlank()
                        val autoReady = isNewer && rel.assetUrl.isNotBlank() &&
                            record.updatePolicy == UpdatePolicy.AUTO
                        updated = updated.copy(
                            latestVersion = rel.tag,
                            latestAssetUrl = rel.assetUrl,
                            lastReleaseEpochMs = if (relEpoch > 0L) relEpoch else updated.lastReleaseEpochMs,
                            hasAutoUpdateReady = autoReady,
                            needsManualReview = assetMissing || (isNewer && record.updatePolicy == UpdatePolicy.MANUAL),
                            manualReason = when {
                                assetMissing -> "KernelSU ${rel.tag}: не найден ZIP-архив модуля — открой релиз вручную"
                                isNewer && record.updatePolicy == UpdatePolicy.MANUAL ->
                                    "Доступна ${rel.tag} (уст. ${record.installedVersion}, ручной режим) — нажми ↓ для установки"
                                else -> ""
                            },
                            lastError = ""
                        )
                    }.onFailure { err ->
                        updated = updated.copy(lastError = "KernelSU Repo: ${err.message}")
                    }
                }
            }

            SourceType.RUSTORE -> {
                val pkg = record.packageOrModuleId.ifBlank {
                    record.effectiveOpenUrl().substringAfter("/app/", "").substringBefore("?").substringBefore("/")
                }
                if (pkg.isBlank()) {
                    updated = updated.copy(lastError = "RuStore: не указан packageName")
                } else {
                    SourceClients.fetchRuStoreInfo(pkg).onSuccess { info ->
                        val ver = info.versionName
                        val isNewer = record.installState != InstallState.INSTALLED ||
                            record.installedVersion.isBlank() ||
                            VersionComparator.isReleaseNewer(
                                candidateVersion = ver,
                                installedVersion = record.installedVersion,
                                releaseEpochMs = info.updatedAtEpochMs,
                                installedUpdatedAtEpochMs = record.installedUpdatedAtEpochMs,
                                installedVersionCode = record.installedVersionCode,
                                installedReleaseTag = record.installedReleaseTag
                            )
                        var dlUrl = info.directApkUrl
                        var dlTried = info.directApkUrl.isNotBlank()
                        if (isNewer && dlUrl.isBlank() && info.appId > 0L && record.updatePolicy == UpdatePolicy.AUTO) {
                            dlTried = true
                            SourceClients.fetchRuStoreDownloadUrl(info.appId)
                                .onSuccess { dlUrl = it }
                                .onFailure { AppLog.log("RuStore", "dl link $pkg: ${it.message}") }
                        }
                        val canAutoInstall = dlUrl.isNotBlank() || (!dlTried && info.appId > 0L)
                        updated = updated.copy(
                            latestVersion = ver,
                            latestAssetUrl = dlUrl.ifBlank { if (!isNewer) "" else updated.latestAssetUrl },
                            lastReleaseEpochMs = if (info.updatedAtEpochMs > 0L) info.updatedAtEpochMs else updated.lastReleaseEpochMs,
                            hasAutoUpdateReady = isNewer && record.updatePolicy == UpdatePolicy.AUTO && canAutoInstall,
                            needsManualReview = when {
                                !isNewer || record.updatePolicy == UpdatePolicy.STORE_AUTO -> false
                                record.updatePolicy == UpdatePolicy.MANUAL -> true
                                record.updatePolicy == UpdatePolicy.AUTO && !canAutoInstall -> true
                                else -> false
                            },
                            manualReason = when {
                                !isNewer || record.updatePolicy == UpdatePolicy.STORE_AUTO -> ""
                                record.updatePolicy == UpdatePolicy.MANUAL ->
                                    "Доступна $ver (уст. ${record.installedVersion}, ручной режим) — нажми ↓ или обнови в RuStore"
                                record.updatePolicy == UpdatePolicy.AUTO && !canAutoInstall ->
                                    "Найдена $ver (уст. ${record.installedVersion}), но RuStore не отдал прямую ссылку — обнови в RuStore"
                                else -> ""
                            },
                            lastError = ""
                        )
                    }.onFailure { err ->
                        AppLog.log("RuStore", "$pkg: ${err.message}")
                        updated = updated.copy(lastError = "RuStore: ${err.message}")
                    }
                }
            }

            SourceType.FOUR_PDA -> {
                val res = SourceClients.checkFourPda(
                    record = record,
                    cookie = settings.fourPdaCookie,
                    preferredAbi = settings.preferredAbi
                )
                if (res.isNetworkError) {
                    updated = updated.copy(lastError = res.message)
                } else {
                    val foundVer = res.foundVersion.orEmpty()
                    val isNewer = foundVer.isNotBlank() && (
                        record.installState != InstallState.INSTALLED ||
                            record.installedVersion.isBlank() ||
                            VersionComparator.isReleaseNewer(
                                candidateVersion = foundVer,
                                installedVersion = record.installedVersion,
                                installedUpdatedAtEpochMs = record.installedUpdatedAtEpochMs,
                                installedVersionCode = record.installedVersionCode,
                                installedReleaseTag = record.installedReleaseTag
                            )
                        )
                    val isAutoReady = !res.requiresManual && isNewer && !res.downloadUrl.isNullOrBlank() &&
                        record.updatePolicy == UpdatePolicy.AUTO
                    val needsManual = when {
                        isAutoReady -> false
                        foundVer.isBlank() -> res.requiresManual
                        !isNewer -> false
                        else -> res.requiresManual || record.updatePolicy == UpdatePolicy.MANUAL || res.downloadUrl.isNullOrBlank()
                    }
                    val clearReason = when {
                        !needsManual -> ""
                        foundVer.isBlank() -> res.message
                        res.downloadUrl.isNullOrBlank() ->
                            "Найдена $foundVer (уст. ${record.installedVersion}), но в посте 4PDA нет прямой ссылки на APK — открой пост и скачай вручную"
                        record.updatePolicy == UpdatePolicy.MANUAL ->
                            "Доступна $foundVer (уст. ${record.installedVersion}, ручной режим) — нажми ↓ для установки"
                        settings.fourPdaCookie.isBlank() ->
                            "Найдена $foundVer (уст. ${record.installedVersion}), но нет куки 4PDA — войди в Настройках"
                        else ->
                            "Найдена $foundVer (уст. ${record.installedVersion}), но кандидат ненадёжный — нажми «Проверь!» и выбери нужный"
                    }
                    updated = updated.copy(
                        latestVersion = foundVer.ifBlank { updated.latestVersion },
                        latestAssetUrl = res.downloadUrl.orEmpty(),
                        latestPostUrl = res.postUrl.orEmpty().ifBlank { updated.latestPostUrl },
                        hasAutoUpdateReady = isAutoReady,
                        needsManualReview = needsManual,
                        manualReason = clearReason,
                        lastError = ""
                    )
                }
            }

            SourceType.DIRECT_APK -> {
                val url = record.effectiveOpenUrl()
                if (url.isNotBlank()) {
                    SourceClients.fetchDirectHeadInfo(url).onSuccess { info ->
                        val changed = record.lastHeadSignature.isNotBlank() && record.lastHeadSignature != info.signature
                        val stillPending = changed ||
                            record.hasAutoUpdateReady ||
                            (record.needsManualReview && record.manualReason.startsWith("Файл на сервере"))
                        updated = updated.copy(
                            lastHeadSignature = info.signature,
                            lastReleaseEpochMs = if (info.lastModifiedEpochMs > 0L) info.lastModifiedEpochMs else updated.lastReleaseEpochMs,
                            latestAssetUrl = url,
                            hasAutoUpdateReady = stillPending && record.updatePolicy == UpdatePolicy.AUTO,
                            needsManualReview = stillPending && record.updatePolicy == UpdatePolicy.MANUAL,
                            manualReason = if (stillPending && record.updatePolicy == UpdatePolicy.MANUAL) {
                                "Файл на сервере обновился (ручной режим) — нажми ↓ для установки"
                            } else "",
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
                if (tgRes.isNetworkError) {
                    updated = updated.copy(lastError = tgRes.message)
                } else if (match != null) {
                    val isNewer = match.version.isBlank() ||
                        record.installedVersion.isBlank() ||
                        VersionComparator.isReleaseNewer(
                            candidateVersion = match.version,
                            installedVersion = record.installedVersion,
                            installedUpdatedAtEpochMs = record.installedUpdatedAtEpochMs,
                            installedVersionCode = record.installedVersionCode,
                            installedReleaseTag = record.installedReleaseTag
                        )
                    updated = updated.copy(
                        latestVersion = match.version.ifBlank { updated.latestVersion },
                        latestPostUrl = match.postUrl,
                        needsManualReview = isNewer,
                        manualReason = if (isNewer) {
                            val verLabel = match.version.ifBlank { "новая сборка" }
                            "В Telegram найдена $verLabel (уст. ${record.installedVersion}) — открой пост и скачай вручную"
                        } else "",
                        lastError = ""
                    )
                } else {
                    updated = updated.copy(
                        needsManualReview = true,
                        manualReason = tgRes.message,
                        lastError = ""
                    )
                }
            }

            SourceType.CUSTOM_URL -> {
                val openUrl = record.effectiveOpenUrl()
                if (openUrl.isNotBlank()) {
                    updated = updated.copy(
                        needsManualReview = false,
                        manualReason = "",
                        lastError = ""
                    )
                }
            }

            SourceType.GOOGLE_PLAY, SourceType.UNKNOWN -> {
                if (record.sourceType == SourceType.UNKNOWN) {
                    updated = updated.copy(
                        needsManualReview = true,
                        manualReason = "Неизвестный источник — укажи ссылку"
                    )
                } else {
                    updated = updated.copy(
                        needsManualReview = false,
                        manualReason = "",
                        lastError = ""
                    )
                }
            }
        }

        // Check LLM upstream independently (supports GitHub repo, Google Play URL/play:pkg, and Direct APK URL)
        val rawUpstream = record.upstreamRepo.trim()
        if (rawUpstream.isNotBlank()) {
            val baseEpoch = updated.effectiveLastUpdateEpochMs()
            val forkDateIso = forkPublishedAt.ifBlank {
                if (baseEpoch > 0L) java.time.Instant.ofEpochMilli(baseEpoch).toString() else ""
            }
            val upGhSlug = SourceClients.extractGitHubOwnerRepo(rawUpstream)
            when {
                rawUpstream.startsWith("play:", ignoreCase = true) ||
                    rawUpstream.contains("play.google.com/store/apps/", ignoreCase = true) -> {
                    val pkg = if (rawUpstream.startsWith("play:", ignoreCase = true)) {
                        rawUpstream.substringAfter(":").trim()
                    } else {
                        runCatching { android.net.Uri.parse(rawUpstream).getQueryParameter("id").orEmpty() }
                            .getOrDefault(record.packageOrModuleId)
                    }
                    if (pkg.isNotBlank()) {
                        SourceClients.probeGooglePlay(pkg).onSuccess { playInfo ->
                            val upNewer = playInfo.updatedAtEpochMs > 0L &&
                                baseEpoch > 0L &&
                                playInfo.updatedAtEpochMs > baseEpoch + 86_400_000L
                            val clearStale = !upNewer && updated.manualReason.startsWith("Апстрим")
                            updated = updated.copy(
                                latestUpstreamVersion = playInfo.updatedLabel.ifBlank { updated.latestUpstreamVersion },
                                upstreamUpdateAvailable = upNewer,
                                manualReason = when {
                                    upNewer && updated.manualReason.isBlank() -> "Апстрим Play обновлён: ${playInfo.updatedLabel}"
                                    clearStale -> ""
                                    else -> updated.manualReason
                                }
                            )
                        }.onFailure { AppLog.log("UpstreamPlay", "$pkg: ${it.message}") }
                    }
                }
                upGhSlug != null -> {
                    SourceClients.fetchGitHubLatestRelease(
                        ownerRepo = upGhSlug,
                        entryType = record.entryType,
                        assetRegex = "",
                        githubToken = settings.githubToken,
                        allowTagFallback = true
                    ).onSuccess { upRel ->
                        val baseline = updated.latestForkVersion
                            .ifBlank { updated.latestVersion }
                            .ifBlank { updated.installedVersion }
                        val forkSlug = if (updated.sourceType == SourceType.GITHUB) {
                            updated.forkRepo.ifBlank {
                                SourceClients.extractGitHubOwnerRepo(updated.sourceUrl).orEmpty()
                            }
                        } else ""
                        val compareRes = if (forkSlug.isNotBlank() && !forkSlug.equals(upGhSlug, ignoreCase = true)) {
                            SourceClients.isUpstreamTagUnmergedInFork(
                                forkOwnerRepo = forkSlug,
                                upstreamOwnerRepo = upGhSlug,
                                upstreamTag = upRel.tag,
                                upstreamPublishedAt = upRel.publishedAt,
                                githubToken = settings.githubToken
                            )
                        } else null
                        val upNewer = compareRes?.getOrNull() ?: VersionComparator.isUpstreamNewer(
                            upstreamTag = upRel.tag,
                            forkTag = baseline,
                            upstreamPublishedAt = upRel.publishedAt,
                            forkPublishedAt = forkDateIso
                        )
                        val clearStale = !upNewer && updated.manualReason.startsWith("Апстрим")
                        updated = updated.copy(
                            latestUpstreamVersion = upRel.tag,
                            upstreamUpdateAvailable = upNewer,
                            manualReason = when {
                                upNewer && updated.manualReason.isBlank() -> "Апстрим ${upRel.tag} > форк ${baseline.ifBlank { "?" }}"
                                clearStale -> ""
                                else -> updated.manualReason
                            }
                        )
                    }.onFailure {
                        AppLog.log("Upstream", "$upGhSlug: ${it.message}")
                    }
                }
                rawUpstream.startsWith("http://", ignoreCase = true) ||
                    rawUpstream.startsWith("https://", ignoreCase = true) -> {
                    SourceClients.fetchDirectHeadInfo(rawUpstream).onSuccess { head ->
                        val upNewer = head.lastModifiedEpochMs > 0L &&
                            baseEpoch > 0L &&
                            head.lastModifiedEpochMs > baseEpoch + 86_400_000L
                        val label = if (head.lastModifiedEpochMs > 0L) {
                            java.time.Instant.ofEpochMilli(head.lastModifiedEpochMs).toString().take(10)
                        } else ""
                        val clearStale = !upNewer && updated.manualReason.startsWith("Апстрим")
                        updated = updated.copy(
                            latestUpstreamVersion = label.ifBlank { updated.latestUpstreamVersion },
                            upstreamUpdateAvailable = upNewer,
                            manualReason = when {
                                upNewer && updated.manualReason.isBlank() -> "Апстрим файл обновлён: $label"
                                clearStale -> ""
                                else -> updated.manualReason
                            }
                        )
                    }.onFailure { AppLog.log("UpstreamUrl", "$rawUpstream: ${it.message}") }
                }
            }
        }

        val resolvedStatus = updated.resolveStatus(now, settings.effectiveLlmStaleDays(updated))
        AppLog.debug(
            "Check",
            "${updated.displayName} [${updated.sourceType.shortCode}/${updated.updatePolicy.name}]: " +
                "status=${resolvedStatus.name} inst='${updated.installedVersion}' latest='${updated.latestVersion}' " +
                "auto=${updated.hasAutoUpdateReady} manual=${updated.needsManualReview} " +
                "reason='${updated.manualReason}' err='${updated.lastError}'"
        )

        if (persist) db.upsert(updated)
        return updated
    }

    fun checkAll(onProgress: ((done: Int, total: Int) -> Unit)? = null): List<AppRecord> = withCycleLock {
        val all = db.getAllRecords()
        val checkable = all.filter { needsNetworkCheck(it) }
        val skipped = all.filterNot { needsNetworkCheck(it) }
        val updatedResults = checkBatch(checkable, onProgress)
        val readyList = updatedResults.filter { it.hasAutoUpdateReady }
        val manualCnt = updatedResults.count { it.needsManualReview && it.lastError.isBlank() }
        val errList = updatedResults.filter { it.lastError.isNotBlank() }
        AppLog.log(
            "CheckAll",
            "checked=${checkable.size} skipped=${skipped.size} auto=${readyList.size} manual=$manualCnt err=${errList.size}"
        )
        if (readyList.isNotEmpty()) {
            val preview = readyList.take(4).joinToString(", ") { "${it.displayName} ${it.latestVersion}".trim() }
            val more = if (readyList.size > 4) " и ещё ${readyList.size - 4}" else ""
            ru.evilraider.upreinst.util.OperationStatusManager.appendLine("↑ Доступны обновления: $preview$more")
        }
        if (errList.isNotEmpty()) {
            val preview = errList.take(3).joinToString(", ") { it.displayName }
            val more = if (errList.size > 3) " и ещё ${errList.size - 3}" else ""
            ru.evilraider.upreinst.util.OperationStatusManager.appendLine("✕ Ошибки проверки (${errList.size}): $preview$more")
        }
        updatedResults + skipped
    }

    private fun checkBatch(
        records: List<AppRecord>,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): List<AppRecord> {
        if (records.isEmpty()) {
            onProgress?.invoke(0, 0)
            return emptyList()
        }
        val total = records.size
        val done = AtomicInteger(0)
        onProgress?.invoke(0, total)

        val pool = Executors.newFixedThreadPool(CHECK_PARALLELISM)
        val updatedResults = try {
            val futures: List<Future<AppRecord>> = records.map { rec ->
                pool.submit<AppRecord> {
                    val res = runCatching { checkRecord(rec, persist = false) }
                        .getOrElse { err -> rec.copy(lastError = err.message ?: "Ошибка проверки") }
                    val curDone = done.incrementAndGet()
                    onProgress?.invoke(curDone, total)
                    res
                }
            }
            futures.mapIndexed { idx, f ->
                runCatching { f.get() }.getOrElse { err ->
                    records[idx].copy(lastError = err.message ?: "Ошибка проверки")
                }
            }
        } finally {
            pool.shutdownNow()
        }

        if (updatedResults.isNotEmpty()) {
            db.upsertAll(updatedResults)
        }
        return updatedResults
    }

    companion object {
        private const val CHECK_PARALLELISM = 6

        /**
         * Serializes heavy sync/check/install/backup cycles so concurrent WorkManager tasks
         * (e.g. AutoUpdateWorker and ManualReviewWorker due at the same time) never race on
         * Root calls, network APIs, or DB writes.
         */
        private val cycleLock = java.util.concurrent.locks.ReentrantLock()

        fun <T> withCycleLock(block: () -> T): T {
            cycleLock.lock()
            return try {
                block()
            } finally {
                cycleLock.unlock()
            }
        }

        fun needsNetworkCheck(record: AppRecord): Boolean {
            if (record.updatePolicy == UpdatePolicy.FREEZE || record.isExcluded) return false
            if (record.upstreamRepo.isNotBlank()) return true
            if (record.customRule?.enabled == true &&
                record.customRule.hasHtmlSelectors() &&
                (record.customRule.checkUrl.isNotBlank() || record.effectiveOpenUrl().isNotBlank())
            ) return true
            if (SourceClients.extractGitHubTreeRef(record.effectiveOpenUrl()) != null) return true
            return when (record.sourceType) {
                SourceType.GITHUB,
                SourceType.KERNELSU_REPO,
                SourceType.RUSTORE,
                SourceType.FOUR_PDA,
                SourceType.TELEGRAM,
                SourceType.DIRECT_APK -> true
                SourceType.GOOGLE_PLAY,
                SourceType.CUSTOM_URL,
                SourceType.UNKNOWN -> false
            }
        }

        fun canRunFullCycleReason(record: AppRecord): String? {
            if (record.isExcluded) return "Запись исключена из обновлений"
            if (record.updatePolicy == UpdatePolicy.FREEZE) return "Обновления заморожены (смени политику)"
            if (record.customRule?.enabled == true && record.customRule.hasHtmlSelectors()) {
                val ruleUrl = record.customRule.checkUrl
                    .ifBlank { record.customRule.sourceUrl }
                    .ifBlank { record.effectiveOpenUrl() }
                return if (ruleUrl.isBlank()) {
                    "Укажи ссылку источника для правила поиска"
                } else null
            }
            if (SourceClients.extractGitHubTreeRef(record.effectiveOpenUrl()) != null) return null
            return when (record.sourceType) {
                SourceType.GITHUB -> {
                    if (record.forkRepo.isBlank() &&
                        SourceClients.extractGitHubOwnerRepo(record.effectiveOpenUrl()) == null &&
                        record.upstreamRepo.isBlank()
                    ) "Укажи GitHub-репозиторий в ссылке" else null
                }
                SourceType.FOUR_PDA -> {
                    if (record.effectiveOpenUrl().isBlank()) "Укажи ссылку на тему 4PDA" else null
                }
                SourceType.TELEGRAM -> {
                    if (record.effectiveOpenUrl().isBlank()) "Укажи ссылку на Telegram-канал" else null
                }
                SourceType.KERNELSU_REPO -> {
                    if (record.effectiveOpenUrl().isBlank() && record.packageOrModuleId.isBlank()) {
                        "Укажи ID модуля или ссылку KernelSU"
                    } else null
                }
                SourceType.DIRECT_APK -> {
                    if (record.effectiveOpenUrl().isBlank()) "Укажи прямую ссылку на APK/ZIP" else null
                }
                SourceType.RUSTORE -> {
                    if (record.effectiveOpenUrl().isBlank() && record.packageOrModuleId.isBlank()) {
                        "Укажи пакет или ссылку RuStore"
                    } else null
                }
                SourceType.GOOGLE_PLAY -> "Google Play нельзя проверить и установить через Root — открой в Play Маркет"
                SourceType.CUSTOM_URL -> "Для произвольной ссылки нужно правило поиска HTML"
                SourceType.UNKNOWN -> "Источник не указан — выбери источник в карточке"
            }
        }
    }

    /**
     * Runs the most complete single-item cycle currently possible:
     * 1) Validates source/policy capability
     * 2) Refreshes local installed state/version from PackageManager / KernelSU
     * 3) Checks source & upstream versions online
     * 4) Downloads and installs via Root if auto-installable and newer/missing
     */
    fun runFullCycleForRecord(
        record: AppRecord,
        onProgress: ((step: String) -> Unit)? = null
    ): FullCycleResult = withCycleLock {
        val reason = canRunFullCycleReason(record)
        if (reason != null) {
            return@withCycleLock FullCycleResult(record, success = false, installed = false, message = reason)
        }
        onProgress?.invoke("Синхронизация: ${record.displayName}…")
        val synced = DeviceSyncManager(context, db).refreshSingleRecord(record)
        onProgress?.invoke("Проверка версии: ${record.displayName}…")
        val checked = checkRecord(synced, persist = true)
        if (checked.lastError.isNotBlank()) {
            return@withCycleLock FullCycleResult(checked, success = false, installed = false, message = checked.lastError)
        }

        val canAutoInstall = checked.supportsRootAutoInstall() && checked.updatePolicy != UpdatePolicy.STORE_AUTO
        val hasFile = checked.latestAssetUrl.isNotBlank() ||
            (checked.sourceType == SourceType.DIRECT_APK && checked.effectiveOpenUrl().isNotBlank()) ||
            (checked.sourceType == SourceType.RUSTORE && checked.packageOrModuleId.isNotBlank())
        val needsInstall = checked.hasAutoUpdateReady ||
            checked.installState != InstallState.INSTALLED ||
            checked.installedVersion.isBlank() ||
            (checked.latestVersion.isNotBlank() &&
                VersionComparator.isReleaseNewer(
                    candidateVersion = checked.latestVersion,
                    installedVersion = checked.installedVersion,
                    releaseEpochMs = checked.lastReleaseEpochMs,
                    installedUpdatedAtEpochMs = checked.installedUpdatedAtEpochMs,
                    installedVersionCode = checked.installedVersionCode,
                    installedReleaseTag = checked.installedReleaseTag
                ))

        val cachedCands = if (checked.sourceType == SourceType.FOUR_PDA) {
            SourceClients.cachedFourPdaCandidates[checked.id]?.let { it.first + it.second }.orEmpty()
        } else emptyList()

        if (canAutoInstall && hasFile && needsInstall) {
            onProgress?.invoke("Скачивание и установка: ${record.displayName}…")
            val res = installRecordViaRoot(checked)
            return@withCycleLock if (res.isSuccess) {
                val installedRec = DeviceSyncManager(context, db).refreshSingleRecord(res.getOrThrow())
                val ver = installedRec.installedVersion.ifBlank { installedRec.latestVersion }
                FullCycleResult(
                    record = installedRec,
                    success = true,
                    installed = true,
                    message = if (ver.isNotBlank()) "Установлено: $ver" else "Установлено через Root"
                )
            } else {
                val ex = res.exceptionOrNull()
                val err = ex?.message ?: "Ошибка установки через Root"
                val isDeferred = ex is AltModDeferredException
                FullCycleResult(
                    record = db.getById(checked.id) ?: checked,
                    success = isDeferred,
                    installed = false,
                    message = err,
                    fourPdaCandidates = cachedCands
                )
            }
        }

        if (needsInstall && !hasFile) {
            val msg = when {
                checked.upstreamUpdateAvailable && checked.latestUpstreamVersion.isNotBlank() ->
                    "Есть апстрим ${checked.latestUpstreamVersion}, файл не найден"
                checked.latestVersion.isNotBlank() ->
                    "Найдено ${checked.latestVersion}, но нет прямой ссылки на файл"
                else ->
                    "Обновления не найдены (источник требует ручной проверки)"
            }
            return@withCycleLock FullCycleResult(checked, success = true, installed = false, message = msg, fourPdaCandidates = cachedCands)
        }

        if (checked.upstreamUpdateAvailable && checked.latestUpstreamVersion.isNotBlank()) {
            return@withCycleLock FullCycleResult(
                checked,
                success = true,
                installed = false,
                message = "Апстрим ${checked.latestUpstreamVersion} новее (${checked.installedVersion.ifBlank { "?" }})"
            )
        }

        val ver = checked.installedVersion.ifBlank { checked.latestVersion }.ifBlank { "актуальная" }
        FullCycleResult(checked, success = true, installed = false, message = "Уже актуально ($ver)", fourPdaCandidates = cachedCands)
    }

    private fun downloadAndBundleArchive(
        urls: List<String>,
        destFile: File,
        isKsuMod: Boolean
    ): Result<File> = runCatching {
        if (urls.size == 1) {
            return SourceClients.downloadFile(
                url = urls.first(),
                dest = destFile,
                cookie = settings.fourPdaCookie,
                githubToken = settings.githubToken
            )
        }
        val stageDir = File(downloadDir, "bundle_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val apkParts = mutableListOf<File>()
            var partCounter = 0
            for ((idx, u) in urls.withIndex()) {
                val urlExt = if (u.substringBefore("?").endsWith(".zip", ignoreCase = true)) "zip" else "apk"
                val rawPart = File(stageDir, "dl_$idx.$urlExt")
                SourceClients.downloadFile(
                    url = u,
                    dest = rawPart,
                    cookie = settings.fourPdaCookie,
                    githubToken = settings.githubToken
                ).getOrThrow()
                val isSingleApk = runCatching {
                    java.util.zip.ZipFile(rawPart).use { zf -> zf.getEntry("AndroidManifest.xml") != null }
                }.getOrDefault(false)
                if (isSingleApk) {
                    val target = File(stageDir, if (idx == 0) "base.apk" else "part_${partCounter++}.apk")
                    if (!rawPart.renameTo(target)) {
                        rawPart.copyTo(target, overwrite = true)
                        rawPart.delete()
                    }
                    apkParts.add(target)
                } else if (!isKsuMod) {
                    java.util.zip.ZipFile(rawPart).use { zf ->
                        val entries = zf.entries()
                        while (entries.hasMoreElements()) {
                            val e = entries.nextElement()
                            if (e.isDirectory || !e.name.endsWith(".apk", ignoreCase = true)) continue
                            val baseHint = e.name.substringAfterLast('/').equals("base.apk", ignoreCase = true)
                            val targetName = if (baseHint && apkParts.none { it.name == "base.apk" }) {
                                "base.apk"
                            } else {
                                "part_${partCounter++}.apk"
                            }
                            val outApk = File(stageDir, targetName)
                            zf.getInputStream(e).use { input -> outApk.outputStream().use { input.copyTo(it) } }
                            if (outApk.length() > 0L) apkParts.add(outApk)
                        }
                    }
                    runCatching { rawPart.delete() }
                }
            }
            if (apkParts.isEmpty()) {
                throw IllegalStateException("В скачанных частях RuStore не найдено ни одного APK")
            }
            if (apkParts.size == 1) {
                apkParts.first().copyTo(destFile, overwrite = true)
                return@runCatching destFile
            }
            java.util.zip.ZipOutputStream(destFile.outputStream().buffered()).use { zos ->
                for (f in apkParts) {
                    zos.putNextEntry(java.util.zip.ZipEntry(f.name))
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            AppLog.log("Download", "Bundled ${apkParts.size} split APKs into ${destFile.name} (${destFile.length() / 1024} KB)")
            destFile
        } finally {
            runCatching { stageDir.deleteRecursively() }
        }
    }

    /**
     * Downloads and silently installs an APK, split-APK bundle, or KernelSU module via Root ONLY.
     * Verifies packageName and signing certificate SHA-256 on APKs: when a different modder's
     * signature is detected, defers installation for one cycle before allowing CorePatch replacement.
     */
    fun installRecordViaRoot(
        record: AppRecord,
        allowSignatureMismatch: Boolean = false,
        overrideDownloadUrl: String = "",
        overrideVersion: String = "",
        overrideAuthor: String = ""
    ): Result<AppRecord> {
        RootShell.requireRoot().getOrElse { err ->
            val failed = record.copy(lastError = err.message.orEmpty())
            db.upsert(failed)
            return Result.failure(err)
        }

        val hasHtmlRule = record.customRule?.enabled == true && record.customRule.hasHtmlSelectors()
        var current = if (overrideDownloadUrl.isBlank() && record.latestAssetUrl.isBlank() &&
            (record.sourceType != SourceType.RUSTORE || hasHtmlRule)
        ) {
            checkRecord(record)
        } else record

        var downloadUrl = overrideDownloadUrl
            .ifBlank { current.latestAssetUrl }
            .ifBlank { if (current.sourceType == SourceType.DIRECT_APK) current.effectiveOpenUrl() else "" }
        var ruStoreAppId = 0L

        // Resolve RuStore direct download link on demand (handles self-update, single APK, and multi-split ZIPs)
        if (downloadUrl.isBlank() && current.sourceType == SourceType.RUSTORE && !hasHtmlRule) {
            val pkg = current.packageOrModuleId.ifBlank {
                current.effectiveOpenUrl().substringAfter("/app/").substringBefore("?").substringBefore("/")
            }
            val rsRes = runCatching {
                val info = SourceClients.fetchRuStoreInfo(pkg).getOrThrow()
                ruStoreAppId = info.appId
                val dl = if (info.directApkUrl.isNotBlank()) {
                    info.directApkUrl
                } else {
                    SourceClients.fetchRuStoreDownloadUrl(info.appId).getOrThrow()
                }
                info to dl
            }
            if (rsRes.isFailure) {
                val err = rsRes.exceptionOrNull() ?: IllegalStateException("RuStore: не удалось получить ссылку")
                db.upsert(current.copy(lastError = err.message.orEmpty()))
                return Result.failure(err)
            }
            val (info, dl) = rsRes.getOrThrow()
            downloadUrl = dl
            current = current.copy(latestVersion = info.versionName.ifBlank { current.latestVersion }, latestAssetUrl = dl)
        }

        val urls = downloadUrl.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (urls.isEmpty()) {
            val err = IllegalStateException("Нет прямой ссылки на файл для скачивания")
            db.upsert(current.copy(lastError = err.message.orEmpty()))
            return Result.failure(err)
        }

        val targetVer = overrideVersion.ifBlank { current.latestVersion }
        val isKsuMod = current.entryType == EntryType.KERNELSU_MODULE
        val ext = when {
            isKsuMod -> "zip"
            urls.size > 1 -> "zip"
            urls.first().substringBefore("?").endsWith(".zip", ignoreCase = true) -> "zip"
            else -> "apk"
        }
        val destFile = File(downloadDir, "${current.id.replace(Regex("[^a-zA-Z0-9_]"), "_")}.$ext")
        val dlRes = downloadAndBundleArchive(urls, destFile, isKsuMod)
        if (dlRes.isFailure) {
            val err = dlRes.exceptionOrNull() ?: IllegalStateException("Ошибка скачивания")
            db.upsert(current.copy(lastError = err.message.orEmpty()))
            return Result.failure(err)
        }

        var inspectedCert = ""
        if (!isKsuMod) {
            val meta = ApkInspector.inspectApkOrArchive(context.packageManager, destFile)
            if (meta != null) {
                inspectedCert = meta.certSha256
                if (current.packageOrModuleId.isNotBlank() &&
                    meta.packageName.isNotBlank() &&
                    !meta.packageName.equals(current.packageOrModuleId, ignoreCase = true)
                ) {
                    runCatching { destFile.delete() }
                    val err = IllegalStateException("Скачан другой пакет: ${meta.packageName} (ожидался ${current.packageOrModuleId})")
                    db.upsert(current.copy(lastError = err.message.orEmpty()))
                    return Result.failure(err)
                }

                val installedCert = current.installedCertSha256.ifBlank {
                    ApkInspector.getInstalledCertSha256(context.packageManager, current.packageOrModuleId)
                }
                if (!allowSignatureMismatch &&
                    !current.isLlm &&
                    current.installState == InstallState.INSTALLED &&
                    installedCert.isNotBlank() &&
                    inspectedCert.isNotBlank() &&
                    !inspectedCert.equals(installedCert, ignoreCase = true)
                ) {
                    val alreadyDeferred = current.pendingAltModDetectedAtMs > 0L &&
                        ((targetVer.isNotBlank() && current.pendingAltModVersion == targetVer) ||
                            current.pendingAltModUrl == downloadUrl)
                    if (!alreadyDeferred) {
                        val authorLabel = overrideAuthor.ifBlank { "другой мододел" }
                        val reason = "Другой мододел ($authorLabel, ${targetVer.ifBlank { "?" }}) — подпись отличается, отложено до след. цикла"
                        AppLog.warn("SigCheck", "${current.displayName}: $reason")
                        ru.evilraider.upreinst.util.OperationStatusManager.appendLine("⚠ ${current.displayName}: другая подпись ($authorLabel), отложено")
                        db.upsert(
                            current.copy(
                                installedCertSha256 = installedCert,
                                pendingAltModVersion = targetVer,
                                pendingAltModUrl = downloadUrl,
                                pendingAltModAuthor = overrideAuthor,
                                pendingAltModDetectedAtMs = System.currentTimeMillis(),
                                hasAutoUpdateReady = false,
                                needsManualReview = true,
                                manualReason = reason,
                                lastError = ""
                            )
                        )
                        runCatching { destFile.delete() }
                        return Result.failure(AltModDeferredException(reason))
                    } else {
                        AppLog.warn("SigCheck", "${current.displayName}: alt-mod $targetVer already deferred — proceeding with CorePatch signature replacement")
                    }
                }
            }
        }

        var installRes: Result<Unit> = if (isKsuMod) {
            RootShell.installKernelSuModule(destFile).map { }
        } else {
            RootShell.installApkOrSplitArchive(destFile)
        }
        runCatching { destFile.delete() }

        // If a RuStore split download still reports MISSING_SPLIT, retry once with withoutSplits=true
        if (installRes.isFailure &&
            !isKsuMod &&
            current.sourceType == SourceType.RUSTORE &&
            installRes.exceptionOrNull()?.message.orEmpty().contains("INSTALL_FAILED_MISSING_SPLIT", ignoreCase = true)
        ) {
            val pkg = current.packageOrModuleId.ifBlank {
                current.effectiveOpenUrl().substringAfter("/app/").substringBefore("?").substringBefore("/")
            }
            val appId = ruStoreAppId.takeIf { it > 0L }
                ?: SourceClients.fetchRuStoreInfo(pkg).getOrNull()?.appId
                ?: 0L
            if (appId > 0L) {
                AppLog.warn("RuStore", "${current.displayName}: INSTALL_FAILED_MISSING_SPLIT -> retrying with withoutSplits=true")
                val fallbackUrls = SourceClients.fetchRuStoreSingleApkFallbackUrl(appId)
                    .getOrNull()?.lines()?.map { it.trim() }?.filter { it.isNotBlank() }.orEmpty()
                if (fallbackUrls.isNotEmpty()) {
                    val fbFile = File(downloadDir, "${current.id.replace(Regex("[^a-zA-Z0-9_]"), "_")}_nosplit.zip")
                    val fbDl = downloadAndBundleArchive(fallbackUrls, fbFile, isKsuMod = false)
                    if (fbDl.isSuccess) {
                        val fbMeta = ApkInspector.inspectApkOrArchive(context.packageManager, fbFile)
                        if (fbMeta != null &&
                            current.packageOrModuleId.isNotBlank() &&
                            fbMeta.packageName.isNotBlank() &&
                            !fbMeta.packageName.equals(current.packageOrModuleId, ignoreCase = true)
                        ) {
                            installRes = Result.failure(
                                IllegalStateException("Скачан другой пакет: ${fbMeta.packageName} (ожидался ${current.packageOrModuleId})")
                            )
                        } else {
                            if (fbMeta != null && fbMeta.certSha256.isNotBlank()) inspectedCert = fbMeta.certSha256
                            installRes = RootShell.installApkOrSplitArchive(fbFile)
                        }
                    }
                    runCatching { fbFile.delete() }
                }
            }
        }

        return installRes.map {
            val baseOk = current.copy(
                installedVersion = if (isKsuMod) targetVer.ifBlank { current.installedVersion } else current.installedVersion,
                installedReleaseTag = targetVer.ifBlank { current.installedReleaseTag },
                installedCertSha256 = inspectedCert.ifBlank { current.installedCertSha256 },
                preferredModder = overrideAuthor.ifBlank { current.preferredModder },
                pendingAltModVersion = "",
                pendingAltModUrl = "",
                pendingAltModAuthor = "",
                pendingAltModDetectedAtMs = 0L,
                installState = InstallState.INSTALLED,
                hasAutoUpdateReady = false,
                lastError = "",
                needsManualReview = false,
                manualReason = if (current.upstreamUpdateAvailable) current.manualReason else "",
                lastUpdatedAtEpochMs = System.currentTimeMillis()
            )
            db.upsert(baseOk)
            val refreshed = if (!isKsuMod && current.packageOrModuleId.isNotBlank()) {
                DeviceSyncManager(context, db).refreshSingleRecord(baseOk)
            } else baseOk
            val verLabel = targetVer.ifBlank { refreshed.installedVersion }
            ru.evilraider.upreinst.util.OperationStatusManager.appendLine(
                "✓ Установлено: ${current.displayName}" + if (verLabel.isNotBlank()) " $verLabel" else ""
            )
            refreshed
        }.onFailure { err ->
            db.upsert(current.copy(lastError = err.message.orEmpty()))
            ru.evilraider.upreinst.util.OperationStatusManager.appendLine(
                "✕ Ошибка установки ${current.displayName}: ${err.message.orEmpty().take(90)}"
            )
        }
    }

    fun runAutoUpdateCycle(
        onProgress: ((step: String, done: Int, total: Int) -> Unit)? = null
    ): AutoUpdateCycleResult = withCycleLock {
        onProgress?.invoke("Синхронизация установленного софта…", 0, 0)
        DeviceSyncManager(context, db).syncAll()
        val eligible = db.getAllRecords().filter { it.isEligibleForAutoInstall() }
        var installed = 0
        val failed = mutableListOf<Pair<String, String>>()

        val rootOk = RootShell.isRootAvailable(useCache = false)
        if (!rootOk && eligible.isNotEmpty()) {
            val msg = "Root-доступ отсутствует (фоллбэк отключён)"
            db.upsertAll(eligible.map { it.copy(lastError = msg) })
            eligible.forEach { failed.add(it.displayName to msg) }
            settings.lastAutoUpdateEpochMs = System.currentTimeMillis()
            return@withCycleLock AutoUpdateCycleResult(eligible.size, 0, failed)
        }

        // Parallel metadata check in one batch write, then sequential Root install
        val checkedList = checkBatch(eligible) { done, total ->
            onProgress?.invoke("Проверка версий: $done / $total…", done, total)
        }
        val toInstall = checkedList.filter { it.lastError.isBlank() && it.hasAutoUpdateReady }
        for (checked in checkedList) {
            if (checked.lastError.isNotBlank()) {
                failed.add(checked.displayName to checked.lastError)
            }
        }
        for ((idx, checked) in toInstall.withIndex()) {
            onProgress?.invoke("Установка ${idx + 1}/${toInstall.size}: ${checked.displayName}…", idx, toInstall.size)
            val res = installRecordViaRoot(checked)
            if (res.isSuccess) {
                installed++
            } else {
                val ex = res.exceptionOrNull()
                if (ex is AltModDeferredException) {
                    AppLog.log("AutoUpdate", "Deferred alt-mod for ${checked.displayName}: ${ex.message}")
                } else {
                    failed.add(checked.displayName to (ex?.message ?: "Ошибка установки"))
                }
            }
            onProgress?.invoke("Установка ${idx + 1}/${toInstall.size}: ${checked.displayName}", idx + 1, toInstall.size)
        }
        settings.lastAutoUpdateEpochMs = System.currentTimeMillis()
        AppLog.log("AutoUpdate", "checked=${eligible.size} installed=$installed failed=${failed.size}")
        AutoUpdateCycleResult(eligible.size, installed, failed)
    }

    fun runManualReviewCycle(): List<AppRecord> = withCycleLock {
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
        manualItems
    }
}
