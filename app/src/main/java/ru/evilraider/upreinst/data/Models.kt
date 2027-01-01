package ru.evilraider.upreinst.data

import org.json.JSONArray
import org.json.JSONObject

enum class EntryType(val label: String) {
    APP("Приложение"),
    KERNELSU_MODULE("KernelSU-модуль");

    companion object {
        fun fromName(value: String?): EntryType = when {
            value.equals("KERNELSU_MODULE", ignoreCase = true) -> KERNELSU_MODULE
            else -> APP
        }
    }
}

enum class SourceType(
    val shortCode: String,
    val label: String,
    val supportsAutoInstall: Boolean,
    val colorHex: Int
) {
    GOOGLE_PLAY("GP", "Google Play", false, 0xFF1A73E8.toInt()),
    RUSTORE("RS", "RuStore", true, 0xFF0077FF.toInt()),
    GITHUB("GH", "GitHub", true, 0xFF334155.toInt()),
    FOUR_PDA("4P", "4PDA", true, 0xFF0067B8.toInt()),
    TELEGRAM("TG", "Telegram", false, 0xFF229ED9.toInt()),
    KERNELSU_REPO("KSU", "KernelSU Repo", true, 0xFF7C3AED.toInt()),
    DIRECT_APK("DL", "Прямой APK", true, 0xFF0D9488.toInt()),
    CUSTOM_URL("WEB", "Сайт / ссылка", false, 0xFF64748B.toInt()),
    UNKNOWN("?", "Неизвестно", false, 0xFFD97706.toInt());

    companion object {
        fun fromName(value: String?): SourceType =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: UNKNOWN
    }
}

enum class UpdatePolicy(val label: String) {
    AUTO("Авто (Root / UpReInst)"),
    STORE_AUTO("Авто (сам магазин)"),
    MANUAL("Вручную (только проверять)"),
    FREEZE("Мороз (не обновлять)"),
    EXCLUDED("Исключено (скрыть отовсюду)");

    companion object {
        fun fromName(value: String?): UpdatePolicy =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: AUTO
    }
}

enum class InstallState(val label: String) {
    INSTALLED("Установлено"),
    NOT_INSTALLED("Не установлено"),
    UNKNOWN("Неизвестно");

    companion object {
        fun fromName(value: String?): InstallState =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: UNKNOWN
    }
}

enum class EntryStatus(
    val rank: Int,
    val prefix: String,
    val badgeText: String
) {
    ERROR(0, "⚠ ", "Сбой!"),
    NO_SOURCE(1, "", "Настрой!"),
    NOT_INSTALLED(2, "× ", "Удалён!"),
    MANUAL_REVIEW(3, "• ", "Проверь!"),
    PLAY_NO_AUTO(4, "", "Проверь!"),
    LLM_STALE(5, "⚠ ", "Устарел!"),
    LLM_UPDATE(6, "↻ ", "Апстрим!"),
    AUTO_READY(7, "↑ ", "Обнова!"),
    OK(8, "", "OK"),
    STORE(9, "", "OK"),
    FROZEN(10, "", "—"),
    EXCLUDED(11, "", "—")
}

data class AppRecord(
    val id: String,
    val displayName: String,
    val packageOrModuleId: String = "",
    val entryType: EntryType = EntryType.APP,
    val sourceType: SourceType = SourceType.UNKNOWN,
    val sourceUrl: String = "",
    val backupSourceType: SourceType? = null,
    val backupSourceUrl: String = "",
    val isLlmFork: Boolean = false,
    val forkRepo: String = "",
    val upstreamRepo: String = "",
    val assetRegex: String = "",
    val assetRegex2: String = "",
    val assetRegex3: String = "",
    val updatePolicy: UpdatePolicy = UpdatePolicy.AUTO,
    val note: String = "",
    val installedVersion: String = "",
    val installedVersionCode: Long = 0L,
    val installedUpdatedAtEpochMs: Long = 0L,
    val installedReleaseTag: String = "",
    val latestVersion: String = "",
    val latestAssetUrl: String = "",
    val latestPostUrl: String = "",
    val latestForkVersion: String = "",
    val latestUpstreamVersion: String = "",
    val installState: InstallState = InstallState.UNKNOWN,
    val lastError: String = "",
    val deferredUntilManualCycle: Boolean = false,
    val deferredAtEpochMs: Long = 0L,
    val lastCheckedAtEpochMs: Long = 0L,
    val lastUpdatedAtEpochMs: Long = 0L,
    val lastReleaseEpochMs: Long = 0L,
    val addedAtEpochMs: Long = System.currentTimeMillis(),
    val needsManualReview: Boolean = false,
    val manualReason: String = "",
    val hasAutoUpdateReady: Boolean = false,
    val upstreamUpdateAvailable: Boolean = false,
    val lastHeadSignature: String = "",
    val playAutoUpdateDisabled: Boolean = false,
    val installedCertSha256: String = "",
    val preferredModder: String = "",
    val pendingAltModVersion: String = "",
    val pendingAltModUrl: String = "",
    val pendingAltModAuthor: String = "",
    val pendingAltModDetectedAtMs: Long = 0L,
    val customRule: ParserRule? = null
) {
    /** True for any personal LLM app (fork or non-fork smali/custom edit). */
    val isLlm: Boolean
        get() = isLlmFork ||
            upstreamRepo.isNotBlank() ||
            forkRepo.startsWith("evil-raider/", ignoreCase = true) ||
            sourceUrl.contains("github.com/evil-raider/", ignoreCase = true)

    val effectiveIsFork: Boolean
        get() = isLlm

    val isExcluded: Boolean
        get() = updatePolicy == UpdatePolicy.EXCLUDED

    val isPlayAutoUpdateOff: Boolean
        get() = sourceType == SourceType.GOOGLE_PLAY && playAutoUpdateDisabled

    /**
     * Unified ordered search/filter patterns (priority 1 -> 2 -> 3).
     * Used as regex (with literal substring fallback) for GitHub/KSU assets,
     * 4PDA/HTML post lookup, and Telegram query terms.
     */
    fun orderedSearchPatterns(): List<String> =
        listOf(assetRegex, assetRegex2, assetRegex3)
            .map { it.trim() }
            .filter { it.isNotBlank() }

    /**
     * True last-update timestamp for LLM staleness & upstream date comparison.
     * Uses real GitHub release date or PackageInfo.lastUpdateTime (never reset by metadata sync).
     */
    fun effectiveLastUpdateEpochMs(): Long {
        val realMax = maxOf(lastReleaseEpochMs, installedUpdatedAtEpochMs)
        if (realMax > 0L) return realMax
        return lastUpdatedAtEpochMs.takeIf { it > 0L } ?: addedAtEpochMs
    }

    fun llmDaysSinceUpdate(nowMs: Long = System.currentTimeMillis()): Long {
        val last = effectiveLastUpdateEpochMs()
        if (last <= 0L || nowMs <= last) return 0L
        return (nowMs - last) / 86_400_000L
    }

    fun isLlmStale(nowMs: Long, staleThresholdDays: Int): Boolean {
        if (!isLlm || isExcluded || updatePolicy == UpdatePolicy.FREEZE || staleThresholdDays <= 0) {
            return false
        }
        val last = effectiveLastUpdateEpochMs()
        if (last <= 0L) return false
        return (nowMs - last) >= staleThresholdDays.toLong() * 86_400_000L
    }

    fun effectiveOpenUrl(): String {
        if (sourceType == SourceType.TELEGRAM && latestPostUrl.isNotBlank()) return latestPostUrl
        if (sourceUrl.isNotBlank()) return sourceUrl
        if (backupSourceUrl.isNotBlank()) return backupSourceUrl
        if (packageOrModuleId.isNotBlank()) {
            return when (sourceType) {
                SourceType.GOOGLE_PLAY -> "https://play.google.com/store/apps/details?id=$packageOrModuleId"
                SourceType.RUSTORE -> "https://www.rustore.ru/catalog/app/$packageOrModuleId"
                else -> ""
            }
        }
        return ""
    }

    fun upstreamCompareUrl(): String {
        val raw = upstreamRepo.trim()
        if (raw.isBlank()) return ""
        if (raw.startsWith("play:", ignoreCase = true)) {
            val pkg = raw.substringAfter(":").trim()
            return if (pkg.isNotBlank()) "https://play.google.com/store/apps/details?id=$pkg" else ""
        }
        if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            val ghSlug = ru.evilraider.upreinst.net.SourceClients.extractGitHubOwnerRepo(raw)
            if (ghSlug != null) {
                val upVer = latestUpstreamVersion
                return if (upVer.isNotBlank()) {
                    "https://github.com/$ghSlug/releases/tag/$upVer"
                } else {
                    "https://github.com/$ghSlug/releases"
                }
            }
            return raw
        }
        val upVer = latestUpstreamVersion
        return if (upVer.isNotBlank()) {
            "https://github.com/$raw/releases/tag/$upVer"
        } else {
            "https://github.com/$raw/releases"
        }
    }

    fun hasMissingSourceConfig(): Boolean = when (sourceType) {
        SourceType.UNKNOWN -> true
        SourceType.FOUR_PDA, SourceType.TELEGRAM, SourceType.DIRECT_APK -> effectiveOpenUrl().isBlank()
        SourceType.CUSTOM_URL -> effectiveOpenUrl().isBlank()
        SourceType.GITHUB -> forkRepo.isBlank() && effectiveOpenUrl().isBlank() && upstreamRepo.isBlank()
        SourceType.KERNELSU_REPO -> effectiveOpenUrl().isBlank() && packageOrModuleId.isBlank()
        SourceType.GOOGLE_PLAY, SourceType.RUSTORE -> effectiveOpenUrl().isBlank() && packageOrModuleId.isBlank()
    }

    fun supportsRootAutoInstall(): Boolean =
        sourceType.supportsAutoInstall ||
            (customRule?.enabled == true && customRule.hasHtmlSelectors()) ||
            ru.evilraider.upreinst.net.SourceClients.extractGitHubTreeRef(effectiveOpenUrl()) != null

    fun shouldAppearInManualQueue(): Boolean {
        if (isExcluded) return false
        if (deferredUntilManualCycle) return false
        if (updatePolicy == UpdatePolicy.FREEZE) return false
        return needsManualReview ||
            upstreamUpdateAvailable ||
            lastError.isNotBlank() ||
            hasMissingSourceConfig() ||
            installState == InstallState.NOT_INSTALLED ||
            isPlayAutoUpdateOff
    }

    fun isEligibleForAutoInstall(): Boolean {
        if (updatePolicy != UpdatePolicy.AUTO) return false
        return supportsRootAutoInstall() && effectiveOpenUrl().isNotBlank()
    }

    fun resolveStatus(
        nowMs: Long = System.currentTimeMillis(),
        llmStaleDays: Int = 0
    ): EntryStatus = when {
        isExcluded -> EntryStatus.EXCLUDED
        updatePolicy == UpdatePolicy.FREEZE -> EntryStatus.FROZEN
        lastError.isNotBlank() -> EntryStatus.ERROR
        hasMissingSourceConfig() -> EntryStatus.NO_SOURCE
        installState == InstallState.NOT_INSTALLED -> EntryStatus.NOT_INSTALLED
        needsManualReview && shouldAppearInManualQueue() -> EntryStatus.MANUAL_REVIEW
        isPlayAutoUpdateOff -> EntryStatus.PLAY_NO_AUTO
        isLlmStale(nowMs, llmStaleDays) -> EntryStatus.LLM_STALE
        upstreamUpdateAvailable -> EntryStatus.LLM_UPDATE
        hasAutoUpdateReady -> EntryStatus.AUTO_READY
        sourceType == SourceType.GOOGLE_PLAY || sourceType == SourceType.RUSTORE -> EntryStatus.STORE
        else -> EntryStatus.OK
    }

    /**
     * Axis 2 (Mode): how the app should be updated.
     * Distinguishes UpReInst Root auto (`Авто`) from store-managed auto (`Маг.`).
     */
    fun modeShortLabel(): String = when {
        isExcluded -> "Искл."
        updatePolicy == UpdatePolicy.FREEZE -> "Мороз"
        sourceType == SourceType.GOOGLE_PLAY -> when {
            playAutoUpdateDisabled -> "Руч."
            updatePolicy == UpdatePolicy.MANUAL -> "Руч."
            else -> "Маг."
        }
        sourceType == SourceType.RUSTORE -> when (updatePolicy) {
            UpdatePolicy.AUTO -> "Авто"
            UpdatePolicy.STORE_AUTO -> "Маг."
            else -> "Руч."
        }
        updatePolicy == UpdatePolicy.STORE_AUTO -> "Маг."
        updatePolicy == UpdatePolicy.AUTO && supportsRootAutoInstall() -> "Авто"
        else -> "Руч."
    }

    /** Axis 3 (Source): where the build originates. */
    fun sourceShortLabel(): String = if (isLlm) "LLM" else sourceType.shortCode

    /** Full untruncated status explanation for the details dialog. */
    fun statusDetailsText(
        nowMs: Long = System.currentTimeMillis(),
        llmStaleDays: Int = 0
    ): String = buildString {
        val st = resolveStatus(nowMs, llmStaleDays)
        appendLine("Статус: ${st.badgeText}")
        appendLine("Режим: ${modeShortLabel()} (${updatePolicy.label})")
        appendLine("Источник: ${sourceShortLabel()} (${sourceType.label})")
        appendLine("Состояние на устройстве: ${installState.label}")
        if (installedVersion.isNotBlank()) appendLine("Установлено: $installedVersion")
        if (latestVersion.isNotBlank()) appendLine("Последняя в источнике: $latestVersion")
        if (latestUpstreamVersion.isNotBlank()) appendLine("Апстрим: $latestUpstreamVersion")
        if (isLlm) {
            appendLine("LLM без обновлений: ${llmDaysSinceUpdate(nowMs)} дн.")
        }
        if (isPlayAutoUpdateOff) {
            appendLine("Google Play: автообновление выключено.")
        }
        if (preferredModder.isNotBlank()) {
            appendLine("Мододел: $preferredModder")
        }
        if (installedCertSha256.isNotBlank()) {
            appendLine("Подпись SHA-256: ${installedCertSha256.take(12)}…")
        }
        if (pendingAltModVersion.isNotBlank()) {
            val who = pendingAltModAuthor.ifBlank { "другой автор" }
            appendLine("Отложенный альтернативный мод: $pendingAltModVersion ($who)")
        }
        if (manualReason.isNotBlank()) {
            appendLine()
            appendLine("Причина / действие:")
            appendLine(manualReason)
        }
        if (lastError.isNotBlank()) {
            appendLine()
            appendLine("Ошибка:")
            appendLine(lastError)
        }
        if (note.isNotBlank()) {
            appendLine()
            appendLine("Заметка:")
            appendLine(note)
        }
    }.trim()

    fun importanceRank(
        nowMs: Long = System.currentTimeMillis(),
        llmStaleDays: Int = 0
    ): Int = resolveStatus(nowMs, llmStaleDays).rank

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("displayName", displayName)
        put("packageOrModuleId", packageOrModuleId)
        put("entryType", entryType.name)
        put("sourceType", sourceType.name)
        put("sourceUrl", sourceUrl)
        put("backupSourceType", backupSourceType?.name ?: "")
        put("backupSourceUrl", backupSourceUrl)
        put("isLlmFork", isLlm)
        put("forkRepo", forkRepo)
        put("upstreamRepo", upstreamRepo)
        put("assetRegex", assetRegex)
        put("assetRegex2", assetRegex2)
        put("assetRegex3", assetRegex3)
        put("updatePolicy", updatePolicy.name)
        put("note", note)
        put("installedVersion", installedVersion)
        put("installedVersionCode", installedVersionCode)
        put("installedUpdatedAtEpochMs", installedUpdatedAtEpochMs)
        if (installedReleaseTag.isNotBlank()) put("installedReleaseTag", installedReleaseTag)
        put("latestVersion", latestVersion)
        put("latestAssetUrl", latestAssetUrl)
        put("latestPostUrl", latestPostUrl)
        put("latestForkVersion", latestForkVersion)
        put("latestUpstreamVersion", latestUpstreamVersion)
        put("installState", installState.name)
        put("lastError", lastError)
        put("deferredUntilManualCycle", deferredUntilManualCycle)
        put("deferredAtEpochMs", deferredAtEpochMs)
        put("lastCheckedAtEpochMs", lastCheckedAtEpochMs)
        put("lastUpdatedAtEpochMs", lastUpdatedAtEpochMs)
        put("lastReleaseEpochMs", lastReleaseEpochMs)
        put("addedAtEpochMs", addedAtEpochMs)
        put("needsManualReview", needsManualReview)
        put("manualReason", manualReason)
        put("hasAutoUpdateReady", hasAutoUpdateReady)
        put("upstreamUpdateAvailable", upstreamUpdateAvailable)
        put("lastHeadSignature", lastHeadSignature)
        put("playAutoUpdateDisabled", playAutoUpdateDisabled)
        put("installedCertSha256", installedCertSha256)
        put("preferredModder", preferredModder)
        put("pendingAltModVersion", pendingAltModVersion)
        put("pendingAltModUrl", pendingAltModUrl)
        put("pendingAltModAuthor", pendingAltModAuthor)
        put("pendingAltModDetectedAtMs", pendingAltModDetectedAtMs)
        if (customRule != null) put("customRule", customRule.toJson())
    }

    companion object {
        fun fromJson(obj: JSONObject): AppRecord {
            val rawEntry = obj.optString("entryType")
            val isLegacyLlmEntry = rawEntry.equals("LLM_FORK", ignoreCase = true)
            val isLlm = obj.optBoolean("isLlmFork", false) ||
                obj.optBoolean("isLlm", false) ||
                isLegacyLlmEntry
            val parsedEntry = EntryType.fromName(rawEntry)
            val parsedRule = obj.optJSONObject("customRule")?.let {
                runCatching { ParserRule.fromJson(it) }.getOrNull()
            }
            val hasNewSlots = obj.has("assetRegex") || obj.has("assetRegex2") || obj.has("assetRegex3")
            val r1: String
            val r2: String
            val r3: String
            if (hasNewSlots && !obj.has("fourPdaKeyword") && !obj.has("fallbackKeyword2")) {
                r1 = obj.optString("assetRegex").trim()
                r2 = obj.optString("assetRegex2").trim()
                r3 = obj.optString("assetRegex3").trim()
            } else {
                val merged = listOf(
                    obj.optString("assetRegex"),
                    obj.optString("assetRegex2"),
                    obj.optString("assetRegex3"),
                    obj.optString("fourPdaKeyword"),
                    obj.optString("fallbackKeyword2"),
                    obj.optString("fallbackKeyword3")
                ).map { it.trim() }.filter { it.isNotBlank() }.distinct()
                r1 = merged.getOrElse(0) { "" }
                r2 = merged.getOrElse(1) { "" }
                r3 = merged.getOrElse(2) { "" }
            }
            return AppRecord(
                id = obj.optString("id"),
                displayName = obj.optString("displayName"),
                packageOrModuleId = obj.optString("packageOrModuleId"),
                entryType = parsedEntry,
                sourceType = SourceType.fromName(obj.optString("sourceType")),
                sourceUrl = obj.optString("sourceUrl"),
                backupSourceType = obj.optString("backupSourceType").takeIf { it.isNotBlank() }?.let {
                    SourceType.fromName(it)
                },
                backupSourceUrl = obj.optString("backupSourceUrl"),
                isLlmFork = isLlm,
                forkRepo = obj.optString("forkRepo"),
                upstreamRepo = obj.optString("upstreamRepo"),
                assetRegex = r1,
                assetRegex2 = r2,
                assetRegex3 = r3,
                updatePolicy = UpdatePolicy.fromName(obj.optString("updatePolicy")),
                note = obj.optString("note"),
                installedVersion = obj.optString("installedVersion"),
                installedVersionCode = obj.optLong("installedVersionCode", 0L),
                installedUpdatedAtEpochMs = obj.optLong("installedUpdatedAtEpochMs", 0L),
                installedReleaseTag = obj.optString("installedReleaseTag"),
                latestVersion = obj.optString("latestVersion"),
                latestAssetUrl = obj.optString("latestAssetUrl"),
                latestPostUrl = obj.optString("latestPostUrl"),
                latestForkVersion = obj.optString("latestForkVersion"),
                latestUpstreamVersion = obj.optString("latestUpstreamVersion"),
                installState = InstallState.fromName(obj.optString("installState")),
                lastError = obj.optString("lastError"),
                deferredUntilManualCycle = obj.optBoolean("deferredUntilManualCycle", false),
                deferredAtEpochMs = obj.optLong("deferredAtEpochMs", 0L),
                lastCheckedAtEpochMs = obj.optLong("lastCheckedAtEpochMs", 0L),
                lastUpdatedAtEpochMs = obj.optLong("lastUpdatedAtEpochMs", 0L),
                lastReleaseEpochMs = obj.optLong("lastReleaseEpochMs", 0L),
                addedAtEpochMs = obj.optLong("addedAtEpochMs", System.currentTimeMillis()),
                needsManualReview = obj.optBoolean("needsManualReview", false),
                manualReason = obj.optString("manualReason"),
                hasAutoUpdateReady = obj.optBoolean("hasAutoUpdateReady", false),
                upstreamUpdateAvailable = obj.optBoolean("upstreamUpdateAvailable", false),
                lastHeadSignature = obj.optString("lastHeadSignature"),
                playAutoUpdateDisabled = obj.optBoolean("playAutoUpdateDisabled", false),
                installedCertSha256 = obj.optString("installedCertSha256"),
                preferredModder = obj.optString("preferredModder"),
                pendingAltModVersion = obj.optString("pendingAltModVersion"),
                pendingAltModUrl = obj.optString("pendingAltModUrl"),
                pendingAltModAuthor = obj.optString("pendingAltModAuthor"),
                pendingAltModDetectedAtMs = obj.optLong("pendingAltModDetectedAtMs", 0L),
                customRule = parsedRule
            )
        }
    }
}

enum class QueueMode {
    REINSTALL,
    MANUAL_REVIEW
}

data class QueueState(
    val active: Boolean = false,
    val paused: Boolean = false,
    val itemIds: List<String> = emptyList(),
    val currentIndex: Int = 0,
    val awaitingReturn: Boolean = false,
    val startedAtEpochMs: Long = 0L,
    val mode: QueueMode = QueueMode.REINSTALL
) {
    val currentItemId: String?
        get() = itemIds.getOrNull(currentIndex)

    fun toJson(): JSONObject = JSONObject().apply {
        put("active", active)
        put("paused", paused)
        put("itemIds", JSONArray(itemIds))
        put("currentIndex", currentIndex)
        put("awaitingReturn", awaitingReturn)
        put("startedAtEpochMs", startedAtEpochMs)
        put("mode", mode.name)
    }

    companion object {
        fun fromJson(obj: JSONObject?): QueueState {
            if (obj == null) return QueueState()
            val arr = obj.optJSONArray("itemIds") ?: JSONArray()
            val ids = buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotBlank()) add(v)
                }
            }
            return QueueState(
                active = obj.optBoolean("active", false),
                paused = obj.optBoolean("paused", false),
                itemIds = ids,
                currentIndex = obj.optInt("currentIndex", 0),
                awaitingReturn = obj.optBoolean("awaitingReturn", false),
                startedAtEpochMs = obj.optLong("startedAtEpochMs", 0L),
                mode = QueueMode.entries.firstOrNull {
                    it.name == obj.optString("mode")
                } ?: QueueMode.REINSTALL
            )
        }
    }
}

/**
 * Filter chips ordered by importance with Play, RuStore, and Excluded placed at the far right.
 */
enum class ListFilter(val label: String) {
    ALL("Все"),
    ERROR("Сбой"),
    LLM("LLM"),
    NOT_INSTALLED("Удалён"),
    UNKNOWN("Настрой"),
    MANUAL("Проверь"),
    AUTO("Обнова"),
    GITHUB("GitHub"),
    FOUR_PDA("4PDA"),
    TELEGRAM("TG"),
    KERNELSU("KernelSU"),
    GOOGLE_PLAY("Play"),
    RUSTORE("RuStore"),
    EXCLUDED("Исключ.")
}
