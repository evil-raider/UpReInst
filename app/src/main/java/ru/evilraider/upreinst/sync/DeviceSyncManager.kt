package ru.evilraider.upreinst.sync

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import ru.evilraider.upreinst.data.AppDatabase
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.EntryType
import ru.evilraider.upreinst.data.InstallState
import ru.evilraider.upreinst.data.SourceType
import ru.evilraider.upreinst.data.UpdatePolicy
import ru.evilraider.upreinst.root.RootShell
import ru.evilraider.upreinst.util.ApkInspector
import ru.evilraider.upreinst.util.AppLog

data class SyncSummary(
    val addedApps: Int,
    val updatedApps: Int,
    val markedNotInstalled: Int,
    val syncedModules: Int,
    val rootError: String? = null
)

class DeviceSyncManager(
    private val context: Context,
    private val db: AppDatabase
) {

    fun syncAll(): SyncSummary {
        val pm = context.packageManager
        val allRecords = db.getAllRecords()
        val existingByPkg = allRecords
            .filter { it.packageOrModuleId.isNotBlank() && it.entryType != EntryType.KERNELSU_MODULE }
            .associateBy { it.packageOrModuleId }
            .toMutableMap()
        val existingByPkgLower = allRecords
            .filter { it.packageOrModuleId.isNotBlank() && it.entryType != EntryType.KERNELSU_MODULE }
            .associateBy { it.packageOrModuleId.lowercase() }
            .toMutableMap()
        val installedApps = getInstalledUserApps(pm)
        val installedPkgSetLower = installedApps.map { it.packageName.lowercase() }.toSet()
        val unmatchedSeedsByName = allRecords
            .filter {
                it.id.startsWith("seed:") &&
                    it.entryType != EntryType.KERNELSU_MODULE &&
                    it.packageOrModuleId.lowercase() !in installedPkgSetLower
            }
            .associateBy { it.displayName.lowercase().replace(LABEL_CLEAN_REGEX, "") }
            .toMutableMap()
        val existingByMod = allRecords
            .filter { it.packageOrModuleId.isNotBlank() && it.entryType == EntryType.KERNELSU_MODULE }
            .associateBy { it.packageOrModuleId }
            .toMutableMap()

        val playAutoUpdateOffMap = RootShell.readGooglePlayAutoUpdateDisabled(context.cacheDir)
            .onFailure { AppLog.log("GPlay", "auto-update probe skipped: ${it.message}") }
            .getOrDefault(emptyMap())
        val seenAppPkgs = mutableSetOf<String>()
        val idsToDelete = mutableListOf<String>()
        var added = 0
        var updated = 0
        var notInstalled = 0
        var syncedModules = 0
        val toUpsert = LinkedHashMap<String, AppRecord>()

        for (pkgInfo in installedApps) {
            val pkg = pkgInfo.packageName
            if (pkg == context.packageName) continue
            seenAppPkgs.add(pkg)
            val label = pkgInfo.applicationInfo?.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
            val labelKey = label.lowercase().replace(LABEL_CLEAN_REGEX, "")
            val verName = pkgInfo.versionName.orEmpty()
            val verCode = getVersionCode(pkgInfo)
            val pkgLastUpdateMs = pkgInfo.lastUpdateTime
            val detectedSource = detectInstallerSource(pm, pkg)
            val playAutoOff = playAutoUpdateOffMap[pkg]
            val directMatch = existingByPkg[pkg] ?: existingByPkgLower[pkg.lowercase()]
            val seedMatch = if (directMatch == null && labelKey.length >= 4) {
                unmatchedSeedsByName[labelKey]?.takeIf { it.packageOrModuleId !in seenAppPkgs }
            } else null
            val existing = directMatch ?: seedMatch
            val needCert = existing == null ||
                existing.installedCertSha256.isBlank() ||
                existing.installedVersionCode != verCode ||
                existing.installedUpdatedAtEpochMs != pkgLastUpdateMs
            val certSha = if (needCert) ApkInspector.getInstalledCertSha256(pm, pkg) else existing!!.installedCertSha256
            if (seedMatch != null) {
                // Rebind seeded record to the real installed package and remove any duplicate auto-added ghost
                unmatchedSeedsByName.values.remove(seedMatch)
                existingByPkg.remove(seedMatch.packageOrModuleId)
                existingByPkgLower.remove(seedMatch.packageOrModuleId.lowercase())
                existingByPkg[pkg] = seedMatch
                existingByPkgLower[pkg.lowercase()] = seedMatch
                val dupId = "app:$pkg"
                if (dupId != seedMatch.id && allRecords.any { it.id == dupId }) {
                    idsToDelete.add(dupId)
                }
            }

            if (existing != null) {
                val upgradedSource = if (existing.sourceType == SourceType.UNKNOWN &&
                    detectedSource != SourceType.UNKNOWN
                ) detectedSource else existing.sourceType
                val upgradedUrl = if (existing.sourceUrl.isBlank() &&
                    (upgradedSource == SourceType.GOOGLE_PLAY || upgradedSource == SourceType.RUSTORE)
                ) {
                    buildStoreUrl(upgradedSource, pkg)
                } else existing.sourceUrl
                val resolvedUnknown = existing.sourceType == SourceType.UNKNOWN &&
                    upgradedSource != SourceType.UNKNOWN
                val nextPlayAutoOff = if (upgradedSource == SourceType.GOOGLE_PLAY && playAutoOff != null) {
                    playAutoOff
                } else if (upgradedSource != SourceType.GOOGLE_PLAY) {
                    false
                } else {
                    existing.playAutoUpdateDisabled
                }
                val nextPolicy = if (resolvedUnknown &&
                    upgradedSource == SourceType.GOOGLE_PLAY &&
                    existing.updatePolicy == UpdatePolicy.MANUAL &&
                    nextPlayAutoOff == false
                ) {
                    UpdatePolicy.STORE_AUTO
                } else {
                    existing.updatePolicy
                }
                val changed = existing.packageOrModuleId != pkg ||
                    existing.installedVersion != verName ||
                    existing.installedVersionCode != verCode ||
                    existing.installedUpdatedAtEpochMs != pkgLastUpdateMs ||
                    existing.installState != InstallState.INSTALLED ||
                    existing.sourceType != upgradedSource ||
                    existing.sourceUrl != upgradedUrl ||
                    existing.updatePolicy != nextPolicy ||
                    existing.playAutoUpdateDisabled != nextPlayAutoOff ||
                    (certSha.isNotBlank() && existing.installedCertSha256 != certSha)

                if (changed) {
                    val pkgBinaryChanged = existing.installedVersionCode != verCode ||
                        existing.installedUpdatedAtEpochMs != pkgLastUpdateMs
                    val nextReleaseTag = if (pkgBinaryChanged) "" else existing.installedReleaseTag
                    val caughtUp = existing.latestVersion.isNotBlank() &&
                        !ru.evilraider.upreinst.util.VersionComparator.isReleaseNewer(
                            candidateVersion = existing.latestVersion,
                            installedVersion = verName,
                            releaseEpochMs = existing.lastReleaseEpochMs,
                            installedUpdatedAtEpochMs = pkgLastUpdateMs,
                            installedVersionCode = verCode,
                            installedReleaseTag = nextReleaseTag
                        )
                    val clearManual = existing.isExcluded || resolvedUnknown ||
                        (caughtUp && !existing.upstreamUpdateAvailable && !nextPlayAutoOff && existing.lastError.isBlank())
                    val rec = existing.copy(
                        packageOrModuleId = pkg,
                        displayName = existing.displayName.ifBlank { label },
                        installedVersion = verName,
                        installedVersionCode = verCode,
                        installedUpdatedAtEpochMs = pkgLastUpdateMs,
                        installedReleaseTag = nextReleaseTag,
                        installedCertSha256 = certSha.ifBlank { existing.installedCertSha256 },
                        installState = InstallState.INSTALLED,
                        sourceType = upgradedSource,
                        sourceUrl = upgradedUrl,
                        updatePolicy = nextPolicy,
                        playAutoUpdateDisabled = nextPlayAutoOff,
                        hasAutoUpdateReady = if (existing.latestVersion.isNotBlank() && !caughtUp) {
                            existing.hasAutoUpdateReady
                        } else false,
                        needsManualReview = if (clearManual) false else existing.needsManualReview,
                        manualReason = if (clearManual || existing.manualReason == "Не установлено") "" else existing.manualReason,
                        lastUpdatedAtEpochMs = System.currentTimeMillis()
                    )
                    toUpsert[rec.id] = rec
                    updated++
                }
            } else {
                // Default unknown-installer apps to 4PDA mod per user workflow; default update policy is AUTO
                val finalSource = if (detectedSource == SourceType.UNKNOWN) SourceType.FOUR_PDA else detectedSource
                val url = buildStoreUrl(finalSource, pkg)
                val isModDefault = finalSource == SourceType.FOUR_PDA
                val initialPolicy = when {
                    finalSource == SourceType.GOOGLE_PLAY && playAutoOff != true -> UpdatePolicy.STORE_AUTO
                    else -> UpdatePolicy.AUTO
                }
                val newRec = AppRecord(
                    id = "app:$pkg",
                    displayName = label,
                    packageOrModuleId = pkg,
                    entryType = EntryType.APP,
                    sourceType = finalSource,
                    sourceUrl = url,
                    updatePolicy = initialPolicy,
                    installedVersion = verName,
                    installedVersionCode = verCode,
                    installedUpdatedAtEpochMs = pkgLastUpdateMs,
                    installedCertSha256 = certSha,
                    installState = InstallState.INSTALLED,
                    playAutoUpdateDisabled = finalSource == SourceType.GOOGLE_PLAY && (playAutoOff == true),
                    needsManualReview = isModDefault,
                    manualReason = if (isModDefault) "Мод (4PDA) — укажи тему" else "",
                    addedAtEpochMs = System.currentTimeMillis(),
                    lastUpdatedAtEpochMs = System.currentTimeMillis()
                )
                toUpsert[newRec.id] = newRec
                added++
            }
        }

        // Also check seeded APP records that might be system/updated-system apps
        for ((pkg, existing) in existingByPkg) {
            if (pkg in seenAppPkgs) continue
            val info = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()
            if (info != null) {
                val verName = info.versionName.orEmpty()
                val verCode = getVersionCode(info)
                val pkgLastUpdateMs = info.lastUpdateTime
                val pkgBinaryChanged = existing.installedVersionCode != verCode ||
                    existing.installedUpdatedAtEpochMs != pkgLastUpdateMs
                val certSha = if (existing.installedCertSha256.isBlank() || pkgBinaryChanged) {
                    ApkInspector.getInstalledCertSha256(pm, pkg)
                } else existing.installedCertSha256
                if (existing.installState != InstallState.INSTALLED ||
                    existing.installedVersion != verName ||
                    pkgBinaryChanged ||
                    (certSha.isNotBlank() && existing.installedCertSha256 != certSha)
                ) {
                    val nextReleaseTag = if (pkgBinaryChanged) "" else existing.installedReleaseTag
                    val caughtUp = existing.latestVersion.isNotBlank() &&
                        !ru.evilraider.upreinst.util.VersionComparator.isReleaseNewer(
                            candidateVersion = existing.latestVersion,
                            installedVersion = verName,
                            releaseEpochMs = existing.lastReleaseEpochMs,
                            installedUpdatedAtEpochMs = pkgLastUpdateMs,
                            installedVersionCode = verCode,
                            installedReleaseTag = nextReleaseTag
                        )
                    val rec = existing.copy(
                        installedVersion = verName,
                        installedVersionCode = verCode,
                        installedUpdatedAtEpochMs = pkgLastUpdateMs,
                        installedReleaseTag = nextReleaseTag,
                        installedCertSha256 = certSha.ifBlank { existing.installedCertSha256 },
                        installState = InstallState.INSTALLED,
                        hasAutoUpdateReady = if (existing.latestVersion.isNotBlank() && !caughtUp) {
                            existing.hasAutoUpdateReady
                        } else false,
                        manualReason = if (existing.manualReason == "Не установлено") "" else existing.manualReason
                    )
                    toUpsert[rec.id] = rec
                    updated++
                }
            } else if (existing.installState != InstallState.NOT_INSTALLED) {
                val rec = existing.copy(
                    installState = InstallState.NOT_INSTALLED,
                    needsManualReview = if (existing.isExcluded) false else true,
                    manualReason = if (existing.isExcluded) "" else "Не установлено",
                    hasAutoUpdateReady = false
                )
                toUpsert[rec.id] = rec
                if (!existing.isExcluded) notInstalled++
            }
        }

        // KernelSU Modules (Root-only)
        var rootError: String? = null
        val modRes = RootShell.listKernelSuModules()
        if (modRes.isSuccess) {
            val modules = modRes.getOrThrow()
            val seenModIds = mutableSetOf<String>()
            for (mod in modules) {
                seenModIds.add(mod.id)
                syncedModules++
                val existing = existingByMod[mod.id]
                    ?: existingByMod.values.firstOrNull {
                        it.packageOrModuleId.equals(mod.id, ignoreCase = true) ||
                            (mod.name.isNotBlank() && it.displayName.equals(mod.name, ignoreCase = true))
                    }
                if (existing != null) {
                    seenModIds.add(existing.packageOrModuleId)
                    val modChanged = existing.packageOrModuleId != mod.id ||
                        existing.installedVersion != mod.version ||
                        existing.installedVersionCode != mod.versionCode ||
                        existing.installState != InstallState.INSTALLED ||
                        existing.manualReason == "Не установлено"
                    if (modChanged) {
                        val rec = existing.copy(
                            packageOrModuleId = mod.id,
                            installedVersion = mod.version,
                            installedVersionCode = mod.versionCode,
                            installState = InstallState.INSTALLED,
                            manualReason = if (existing.manualReason == "Не установлено") "" else existing.manualReason
                        )
                        toUpsert[rec.id] = rec
                        updated++
                    }
                } else {
                    val rec = AppRecord(
                        id = "mod:${mod.id}",
                        displayName = mod.name,
                        packageOrModuleId = mod.id,
                        entryType = EntryType.KERNELSU_MODULE,
                        sourceType = SourceType.UNKNOWN,
                        updatePolicy = UpdatePolicy.AUTO,
                        note = mod.description,
                        installedVersion = mod.version,
                        installedVersionCode = mod.versionCode,
                        installState = InstallState.INSTALLED,
                        needsManualReview = true,
                        manualReason = "Неизвестный источник модуля — укажи ссылку"
                    )
                    toUpsert[rec.id] = rec
                    added++
                }
            }
            for ((modId, existing) in existingByMod) {
                if (modId !in seenModIds && existing.installState != InstallState.NOT_INSTALLED) {
                    val rec = existing.copy(
                        installState = InstallState.NOT_INSTALLED,
                        needsManualReview = !existing.isExcluded,
                        manualReason = if (existing.isExcluded) "" else "Не установлено",
                        hasAutoUpdateReady = false
                    )
                    toUpsert[rec.id] = rec
                    if (!existing.isExcluded) notInstalled++
                }
            }
        } else {
            rootError = modRes.exceptionOrNull()?.message
        }

        if (toUpsert.isNotEmpty()) {
            db.upsertAll(toUpsert.values.toList())
        }
        if (idsToDelete.isNotEmpty()) {
            db.deleteAll(idsToDelete.distinct())
        }

        AppLog.log(
            "Sync",
            "added=$added updated=$updated notInstalled=$notInstalled modules=$syncedModules" +
                (rootError?.let { " rootErr=$it" } ?: "")
        )
        return SyncSummary(added, updated, notInstalled, syncedModules, rootError)
    }

    fun handleSinglePackageAdded(pkg: String) {
        if (pkg == context.packageName) return
        val pm = context.packageManager
        val info = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull() ?: return
        val label = info.applicationInfo?.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
        val verName = info.versionName.orEmpty()
        val verCode = getVersionCode(info)
        val lastUpdateMs = info.lastUpdateTime
        val certSha = ApkInspector.getInstalledCertSha256(pm, pkg)
        val detected = detectInstallerSource(pm, pkg)
        val existing = db.getByPackageOrModuleId(pkg, EntryType.APP)

        if (existing != null) {
            val newSource = if (existing.sourceType == SourceType.UNKNOWN && detected != SourceType.UNKNOWN) {
                detected
            } else existing.sourceType
            val newUrl = if (existing.sourceUrl.isBlank() && newSource != SourceType.UNKNOWN) {
                buildStoreUrl(newSource, pkg)
            } else existing.sourceUrl
            val resolved = existing.sourceType == SourceType.UNKNOWN && newSource != SourceType.UNKNOWN
            val pkgBinaryChanged = existing.installedVersionCode != verCode ||
                existing.installedUpdatedAtEpochMs != lastUpdateMs
            // Keep installedReleaseTag if UpReInst just installed it (< 20s ago); clear if updated externally
            val recentlyInstalledByUs = (System.currentTimeMillis() - existing.lastUpdatedAtEpochMs) in 0L..20_000L
            val nextReleaseTag = if (pkgBinaryChanged && !recentlyInstalledByUs) "" else existing.installedReleaseTag
            val caughtUp = existing.latestVersion.isNotBlank() &&
                !ru.evilraider.upreinst.util.VersionComparator.isReleaseNewer(
                    candidateVersion = existing.latestVersion,
                    installedVersion = verName,
                    releaseEpochMs = existing.lastReleaseEpochMs,
                    installedUpdatedAtEpochMs = lastUpdateMs,
                    installedVersionCode = verCode,
                    installedReleaseTag = nextReleaseTag
                )
            val clearManual = resolved || (caughtUp && !existing.upstreamUpdateAvailable && !existing.isPlayAutoUpdateOff && existing.lastError.isBlank())
            db.upsert(
                existing.copy(
                    installedVersion = verName,
                    installedVersionCode = verCode,
                    installedUpdatedAtEpochMs = lastUpdateMs,
                    installedReleaseTag = nextReleaseTag,
                    installedCertSha256 = certSha.ifBlank { existing.installedCertSha256 },
                    installState = InstallState.INSTALLED,
                    sourceType = newSource,
                    sourceUrl = newUrl,
                    hasAutoUpdateReady = false,
                    needsManualReview = if (clearManual) false else existing.needsManualReview,
                    manualReason = if (clearManual || existing.manualReason == "Не установлено") "" else existing.manualReason,
                    lastUpdatedAtEpochMs = System.currentTimeMillis()
                )
            )
            AppLog.log("PkgEvent", "Updated $pkg -> $verName ($newSource)")
        } else {
            // Default unknown-installer apps to 4PDA mod per user workflow; default update policy is AUTO
            val finalSource = if (detected == SourceType.UNKNOWN) SourceType.FOUR_PDA else detected
            val isModDefault = finalSource == SourceType.FOUR_PDA
            val initialPolicy = if (finalSource == SourceType.GOOGLE_PLAY) UpdatePolicy.STORE_AUTO else UpdatePolicy.AUTO
            db.upsert(
                AppRecord(
                    id = "app:$pkg",
                    displayName = label,
                    packageOrModuleId = pkg,
                    entryType = EntryType.APP,
                    sourceType = finalSource,
                    sourceUrl = buildStoreUrl(finalSource, pkg),
                    updatePolicy = initialPolicy,
                    installedVersion = verName,
                    installedVersionCode = verCode,
                    installedUpdatedAtEpochMs = lastUpdateMs,
                    installedCertSha256 = certSha,
                    installState = InstallState.INSTALLED,
                    needsManualReview = isModDefault,
                    manualReason = if (isModDefault) "Мод (4PDA) — укажи тему" else "",
                    addedAtEpochMs = System.currentTimeMillis(),
                    lastUpdatedAtEpochMs = System.currentTimeMillis()
                )
            )
            AppLog.log("PkgEvent", "Auto-added $pkg ($finalSource)")
        }
    }

    fun handleSinglePackageRemoved(pkg: String) {
        val existing = db.getByPackageOrModuleId(pkg, EntryType.APP) ?: return
        db.upsert(
            existing.copy(
                installState = InstallState.NOT_INSTALLED,
                needsManualReview = if (existing.isExcluded) false else true,
                manualReason = if (existing.isExcluded) "" else "Не установлено",
                hasAutoUpdateReady = false
            )
        )
        AppLog.log("PkgEvent", "Marked NOT_INSTALLED: $pkg")
    }

    fun refreshSingleRecord(record: AppRecord): AppRecord {
        val targetId = record.packageOrModuleId.trim()
        if (targetId.isBlank()) return record

        val updated = if (record.entryType == EntryType.KERNELSU_MODULE) {
            val modRes = RootShell.listKernelSuModules()
            if (modRes.isSuccess) {
                val mod = modRes.getOrThrow().firstOrNull { it.id.equals(targetId, ignoreCase = true) }
                if (mod != null) {
                    record.copy(
                        displayName = record.displayName.ifBlank { mod.name.ifBlank { mod.id } },
                        installedVersion = mod.version,
                        installedVersionCode = mod.versionCode,
                        installState = InstallState.INSTALLED,
                        manualReason = if (record.manualReason == "Не установлено") "" else record.manualReason
                    )
                } else {
                    record.copy(
                        installState = InstallState.NOT_INSTALLED,
                        hasAutoUpdateReady = false,
                        needsManualReview = !record.isExcluded,
                        manualReason = if (record.isExcluded) "" else "Не установлено"
                    )
                }
            } else {
                record
            }
        } else {
            val pm = context.packageManager
            val info = runCatching { pm.getPackageInfo(targetId, 0) }.getOrNull()
            if (info != null) {
                val label = info.applicationInfo?.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { targetId }
                val verName = info.versionName.orEmpty()
                val verCode = getVersionCode(info)
                val lastUpdateMs = info.lastUpdateTime
                val certSha = ApkInspector.getInstalledCertSha256(pm, targetId)
                val detected = detectInstallerSource(pm, targetId)
                val upgradedSource = if (record.sourceType == SourceType.UNKNOWN &&
                    detected != SourceType.UNKNOWN
                ) detected else record.sourceType
                val upgradedUrl = if (record.sourceUrl.isBlank() &&
                    (upgradedSource == SourceType.GOOGLE_PLAY || upgradedSource == SourceType.RUSTORE)
                ) {
                    buildStoreUrl(upgradedSource, targetId)
                } else record.sourceUrl
                val nextPlayAutoOff = if (upgradedSource == SourceType.GOOGLE_PLAY) {
                    RootShell.readGooglePlayAutoUpdateDisabled(context.cacheDir).getOrNull()?.get(targetId)
                        ?: record.playAutoUpdateDisabled
                } else {
                    false
                }
                record.copy(
                    displayName = record.displayName.ifBlank { label },
                    installedVersion = verName,
                    installedVersionCode = verCode,
                    installedUpdatedAtEpochMs = lastUpdateMs,
                    installedCertSha256 = certSha.ifBlank { record.installedCertSha256 },
                    installState = InstallState.INSTALLED,
                    sourceType = upgradedSource,
                    sourceUrl = upgradedUrl,
                    playAutoUpdateDisabled = nextPlayAutoOff,
                    manualReason = if (record.manualReason == "Не установлено") "" else record.manualReason
                )
            } else {
                record.copy(
                    installState = InstallState.NOT_INSTALLED,
                    hasAutoUpdateReady = false,
                    needsManualReview = !record.isExcluded,
                    manualReason = if (record.isExcluded) "" else "Не установлено"
                )
            }
        }

        if (updated != record) {
            db.upsert(updated)
        }
        return updated
    }

    private fun getInstalledUserApps(pm: PackageManager): List<PackageInfo> {
        val all = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }
        return all.filter { pi ->
            val ai = pi.applicationInfo ?: return@filter false
            val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isUpdatedSystem = (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            !isSystem || isUpdatedSystem
        }
    }

    fun detectInstallerSource(pm: PackageManager, pkg: String): SourceType {
        val installer = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(pkg).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(pkg)
            }
        }.getOrNull().orEmpty()
        return when (installer) {
            "com.android.vending" -> SourceType.GOOGLE_PLAY
            "ru.vk.store" -> SourceType.RUSTORE
            else -> SourceType.UNKNOWN
        }
    }

    private fun buildStoreUrl(source: SourceType, pkg: String): String = when (source) {
        SourceType.GOOGLE_PLAY -> "https://play.google.com/store/apps/details?id=$pkg"
        SourceType.RUSTORE -> "https://www.rustore.ru/catalog/app/$pkg"
        else -> ""
    }

    private fun getVersionCode(pi: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode
        else @Suppress("DEPRECATION") pi.versionCode.toLong()

    companion object {
        private val LABEL_CLEAN_REGEX = Regex("[^a-zа-яё0-9]+")
    }
}
