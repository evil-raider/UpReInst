package ru.evilraider.upreinst.data

import org.json.JSONArray
import org.json.JSONObject

enum class EntryType(val label: String) {
    APP("Приложение"),
    KERNELSU_MODULE("KernelSU-модуль"),
    LLM_FORK("Форк (LLM)");

    companion object {
        fun fromName(value: String?): EntryType = when {
            value.equals("KERNELSU_MODULE", ignoreCase = true) -> KERNELSU_MODULE
            value.equals("LLM_FORK", ignoreCase = true) -> LLM_FORK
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
    RUSTORE("RS", "RuStore", false, 0xFF0077FF.toInt()),
    GITHUB("GH", "GitHub", true, 0xFF334155.toInt()),
    FOUR_PDA("4P", "4PDA", true, 0xFF0067B8.toInt()),
    TELEGRAM("TG", "Telegram", false, 0xFF229ED9.toInt()),
    KERNELSU_REPO("KS", "KernelSU Repo", true, 0xFF7C3AED.toInt()),
    DIRECT_APK("DL", "Прямой APK", true, 0xFF0D9488.toInt()),
    CUSTOM_URL("WEB", "Сайт / ссылка", false, 0xFF64748B.toInt()),
    UNKNOWN("?", "Неизвестно", false, 0xFFD97706.toInt());

    companion object {
        fun fromName(value: String?): SourceType =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: UNKNOWN
    }
}

enum class UpdatePolicy(val label: String) {
    AUTO("Автообновление"),
    MANUAL("Только вручную"),
    FREEZE("Заморозить версию");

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
    ERROR(0, "⚠ ", "Сбой"),
    NO_SOURCE(1, "", "?"),
    NOT_INSTALLED(2, "× ", "Не уст."),
    FORK_UPDATE(3, "↻ ", "Форк"),
    AUTO_READY(4, "↑ ", "Авто"),
    MANUAL_REVIEW(5, "• ", "Руч."),
    PLAY_NO_AUTO(6, "", "GP!"),
    OK(7, "", ""),
    STORE(8, "", "")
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
    val fourPdaKeyword: String = "",
    val updatePolicy: UpdatePolicy = UpdatePolicy.AUTO,
    val note: String = "",
    val installedVersion: String = "",
    val installedVersionCode: Long = 0L,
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
    val addedAtEpochMs: Long = System.currentTimeMillis(),
    val needsManualReview: Boolean = false,
    val manualReason: String = "",
    val hasAutoUpdateReady: Boolean = false,
    val upstreamUpdateAvailable: Boolean = false,
    val lastHeadSignature: String = "",
    val playAutoUpdateDisabled: Boolean = false,
    val customRule: ParserRule? = null
) {
    val effectiveIsFork: Boolean
        get() = entryType == EntryType.LLM_FORK || isLlmFork || upstreamRepo.isNotBlank()

    val isPlayAutoUpdateOff: Boolean
        get() = sourceType == SourceType.GOOGLE_PLAY && playAutoUpdateDisabled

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
        if (upstreamRepo.isBlank()) return ""
        val upVer = latestUpstreamVersion
        return if (upVer.isNotBlank()) {
            "https://github.com/$upstreamRepo/releases/tag/$upVer"
        } else {
            "https://github.com/$upstreamRepo/releases"
        }
    }

    fun shouldAppearInManualQueue(): Boolean {
        if (deferredUntilManualCycle) return false
        if (updatePolicy == UpdatePolicy.FREEZE) return false
        return needsManualReview ||
            upstreamUpdateAvailable ||
            lastError.isNotBlank() ||
            sourceType == SourceType.UNKNOWN ||
            installState == InstallState.NOT_INSTALLED ||
            isPlayAutoUpdateOff
    }

    fun isEligibleForAutoInstall(): Boolean {
        if (updatePolicy != UpdatePolicy.AUTO) return false
        return sourceType.supportsAutoInstall && effectiveOpenUrl().isNotBlank()
    }

    fun resolveStatus(): EntryStatus = when {
        lastError.isNotBlank() -> EntryStatus.ERROR
        sourceType == SourceType.UNKNOWN -> EntryStatus.NO_SOURCE
        installState == InstallState.NOT_INSTALLED -> EntryStatus.NOT_INSTALLED
        upstreamUpdateAvailable -> EntryStatus.FORK_UPDATE
        hasAutoUpdateReady -> EntryStatus.AUTO_READY
        needsManualReview && shouldAppearInManualQueue() -> EntryStatus.MANUAL_REVIEW
        isPlayAutoUpdateOff && updatePolicy != UpdatePolicy.FREEZE -> EntryStatus.PLAY_NO_AUTO
        sourceType == SourceType.GOOGLE_PLAY || sourceType == SourceType.RUSTORE -> EntryStatus.STORE
        else -> EntryStatus.OK
    }

    fun importanceRank(): Int = resolveStatus().rank

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("displayName", displayName)
        put("packageOrModuleId", packageOrModuleId)
        put("entryType", entryType.name)
        put("sourceType", sourceType.name)
        put("sourceUrl", sourceUrl)
        put("backupSourceType", backupSourceType?.name ?: "")
        put("backupSourceUrl", backupSourceUrl)
        put("isLlmFork", effectiveIsFork)
        put("forkRepo", forkRepo)
        put("upstreamRepo", upstreamRepo)
        put("assetRegex", assetRegex)
        put("fourPdaKeyword", fourPdaKeyword)
        put("updatePolicy", updatePolicy.name)
        put("note", note)
        put("installedVersion", installedVersion)
        put("installedVersionCode", installedVersionCode)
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
        put("addedAtEpochMs", addedAtEpochMs)
        put("needsManualReview", needsManualReview)
        put("manualReason", manualReason)
        put("hasAutoUpdateReady", hasAutoUpdateReady)
        put("upstreamUpdateAvailable", upstreamUpdateAvailable)
        put("lastHeadSignature", lastHeadSignature)
        put("playAutoUpdateDisabled", playAutoUpdateDisabled)
        if (customRule != null) put("customRule", customRule.toJson())
    }

    companion object {
        fun fromJson(obj: JSONObject): AppRecord {
            val rawEntry = obj.optString("entryType")
            val isFork = obj.optBoolean("isLlmFork", false)
            val parsedEntry = when {
                rawEntry.equals("KERNELSU_MODULE", ignoreCase = true) -> EntryType.KERNELSU_MODULE
                rawEntry.equals("LLM_FORK", ignoreCase = true) || isFork -> EntryType.LLM_FORK
                else -> EntryType.APP
            }
            val parsedRule = obj.optJSONObject("customRule")?.let {
                runCatching { ParserRule.fromJson(it) }.getOrNull()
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
                isLlmFork = isFork || parsedEntry == EntryType.LLM_FORK,
                forkRepo = obj.optString("forkRepo"),
                upstreamRepo = obj.optString("upstreamRepo"),
                assetRegex = obj.optString("assetRegex"),
                fourPdaKeyword = obj.optString("fourPdaKeyword"),
                updatePolicy = UpdatePolicy.fromName(obj.optString("updatePolicy")),
                note = obj.optString("note"),
                installedVersion = obj.optString("installedVersion"),
                installedVersionCode = obj.optLong("installedVersionCode", 0L),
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
                addedAtEpochMs = obj.optLong("addedAtEpochMs", System.currentTimeMillis()),
                needsManualReview = obj.optBoolean("needsManualReview", false),
                manualReason = obj.optString("manualReason"),
                hasAutoUpdateReady = obj.optBoolean("hasAutoUpdateReady", false),
                upstreamUpdateAvailable = obj.optBoolean("upstreamUpdateAvailable", false),
                lastHeadSignature = obj.optString("lastHeadSignature"),
                playAutoUpdateDisabled = obj.optBoolean("playAutoUpdateDisabled", false),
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
 * Filter chips ordered by importance with Play & RuStore placed at the far right.
 */
enum class ListFilter(val label: String) {
    ALL("Все"),
    ERROR("Сбой"),
    NOT_INSTALLED("Не уст."),
    UNKNOWN("?"),
    MANUAL("Руч."),
    AUTO("Авто"),
    FORKS("Форки"),
    GITHUB("GitHub"),
    FOUR_PDA("4PDA"),
    TELEGRAM("TG"),
    KERNELSU("KernelSU"),
    GOOGLE_PLAY("Play"),
    RUSTORE("RuStore")
}
