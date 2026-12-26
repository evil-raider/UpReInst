package ru.evilraider.upreinst.data

import android.content.Context
import org.json.JSONObject

class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var autoUpdateEnabled: Boolean
        get() = prefs.getBoolean(K_AUTO_UPDATE_ENABLED, true)
        set(value) = prefs.edit().putBoolean(K_AUTO_UPDATE_ENABLED, value).apply()

    var manualReviewNotifyEnabled: Boolean
        get() = prefs.getBoolean(K_MANUAL_NOTIFY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(K_MANUAL_NOTIFY_ENABLED, value).apply()

    var autoBackupEnabled: Boolean
        get() = prefs.getBoolean(K_AUTO_BACKUP_ENABLED, true)
        set(value) = prefs.edit().putBoolean(K_AUTO_BACKUP_ENABLED, value).apply()

    var wifiOnlyAutoUpdate: Boolean
        get() = prefs.getBoolean(K_WIFI_ONLY, true)
        set(value) = prefs.edit().putBoolean(K_WIFI_ONLY, value).apply()

    var autoUpdateIntervalDays: Int
        get() = prefs.getInt(K_AUTO_UPDATE_DAYS, 14).coerceIn(1, 180)
        set(value) = prefs.edit().putInt(K_AUTO_UPDATE_DAYS, value.coerceIn(1, 180)).apply()

    var manualReviewIntervalDays: Int
        get() = prefs.getInt(K_MANUAL_REVIEW_DAYS, 30).coerceIn(1, 365)
        set(value) = prefs.edit().putInt(K_MANUAL_REVIEW_DAYS, value.coerceIn(1, 365)).apply()

    /** 0 = use autoUpdateIntervalDays (for AUTO) or manualReviewIntervalDays (for MANUAL). */
    var llmStaleDays: Int
        get() = prefs.getInt(K_LLM_STALE_DAYS, 0).coerceIn(0, 365)
        set(value) = prefs.edit().putInt(K_LLM_STALE_DAYS, value.coerceIn(0, 365)).apply()

    fun effectiveLlmStaleDays(record: AppRecord): Int =
        if (llmStaleDays > 0) llmStaleDays
        else if (record.updatePolicy == UpdatePolicy.AUTO) autoUpdateIntervalDays
        else manualReviewIntervalDays

    var backupIntervalDays: Int
        get() = prefs.getInt(K_BACKUP_DAYS, 14).coerceIn(1, 180)
        set(value) = prefs.edit().putInt(K_BACKUP_DAYS, value.coerceIn(1, 180)).apply()

    var backupKeepCount: Int
        get() = prefs.getInt(K_BACKUP_KEEP_COUNT, 12).coerceIn(1, 100)
        set(value) = prefs.edit().putInt(K_BACKUP_KEEP_COUNT, value.coerceIn(1, 100)).apply()

    var backupIncludeLawndesk: Boolean
        get() = prefs.getBoolean(K_BACKUP_LAWNDESK, true)
        set(value) = prefs.edit().putBoolean(K_BACKUP_LAWNDESK, value).apply()

    var launcherPackage: String
        get() = prefs.getString(K_LAUNCHER_PKG, "net.ohrz.lawndesk").orEmpty().ifBlank { "net.ohrz.lawndesk" }
        set(value) = prefs.edit().putString(K_LAUNCHER_PKG, value.trim().ifBlank { "net.ohrz.lawndesk" }).apply()

    var autoReturnDelayMs: Long
        get() = prefs.getLong(K_AUTO_RETURN_DELAY_MS, 1500L).coerceIn(300L, 15000L)
        set(value) = prefs.edit().putLong(K_AUTO_RETURN_DELAY_MS, value.coerceIn(300L, 15000L)).apply()

    var fourPdaCookie: String
        get() = prefs.getString(K_FOUR_PDA_COOKIE, "").orEmpty()
        set(value) = prefs.edit().putString(K_FOUR_PDA_COOKIE, value).apply()

    var githubToken: String
        get() = prefs.getString(K_GITHUB_TOKEN, "").orEmpty()
        set(value) = prefs.edit().putString(K_GITHUB_TOKEN, value.trim()).apply()

    /** "auto", "arm64-v8a", "armeabi-v7a", "x86_64", "x86", "universal" */
    var preferredAbi: String
        get() = prefs.getString(K_PREFERRED_ABI, "auto").orEmpty().ifBlank { "auto" }
        set(value) = prefs.edit().putString(K_PREFERRED_ABI, value.trim().ifBlank { "auto" }).apply()

    var detailedLoggingEnabled: Boolean
        get() = prefs.getBoolean(K_DETAILED_LOGGING, true)
        set(value) = prefs.edit().putBoolean(K_DETAILED_LOGGING, value).apply()

    var socks5Enabled: Boolean
        get() = prefs.getBoolean(K_SOCKS5_ENABLED, false)
        set(value) = prefs.edit().putBoolean(K_SOCKS5_ENABLED, value).apply()

    var socks5Host: String
        get() = prefs.getString(K_SOCKS5_HOST, "127.0.0.1").orEmpty().ifBlank { "127.0.0.1" }
        set(value) = prefs.edit().putString(K_SOCKS5_HOST, value.trim().ifBlank { "127.0.0.1" }).apply()

    var socks5Port: Int
        get() = prefs.getInt(K_SOCKS5_PORT, 1080).coerceIn(0, 65535)
        set(value) = prefs.edit().putInt(K_SOCKS5_PORT, value.coerceIn(0, 65535)).apply()

    var socks5Username: String
        get() = prefs.getString(K_SOCKS5_USER, "").orEmpty()
        set(value) = prefs.edit().putString(K_SOCKS5_USER, value.trim()).apply()

    var socks5Password: String
        get() = prefs.getString(K_SOCKS5_PASS, "").orEmpty()
        set(value) = prefs.edit().putString(K_SOCKS5_PASS, value).apply()

    fun isSocks5Active(): Boolean = socks5Enabled && socks5Host.isNotBlank() && socks5Port in 1..65535

    // Timestamps
    var lastAutoUpdateEpochMs: Long
        get() = prefs.getLong(K_LAST_AUTO_UPDATE, 0L)
        set(value) = prefs.edit().putLong(K_LAST_AUTO_UPDATE, value).apply()

    var lastManualNotifyEpochMs: Long
        get() = prefs.getLong(K_LAST_MANUAL_NOTIFY, 0L)
        set(value) = prefs.edit().putLong(K_LAST_MANUAL_NOTIFY, value).apply()

    var lastBackupEpochMs: Long
        get() = prefs.getLong(K_LAST_BACKUP, 0L)
        set(value) = prefs.edit().putLong(K_LAST_BACKUP, value).apply()

    var lastDriveBackupEpochMs: Long
        get() = prefs.getLong(K_LAST_DRIVE_BACKUP, 0L)
        set(value) = prefs.edit().putLong(K_LAST_DRIVE_BACKUP, value).apply()

    // Google Drive OAuth 2.0 (PKCE)
    var driveClientId: String
        get() = prefs.getString(K_DRIVE_CLIENT_ID, "").orEmpty()
        set(value) = prefs.edit().putString(K_DRIVE_CLIENT_ID, value.trim()).apply()

    var driveAccessToken: String
        get() = prefs.getString(K_DRIVE_ACCESS_TOKEN, "").orEmpty()
        set(value) = prefs.edit().putString(K_DRIVE_ACCESS_TOKEN, value).apply()

    var driveRefreshToken: String
        get() = prefs.getString(K_DRIVE_REFRESH_TOKEN, "").orEmpty()
        set(value) = prefs.edit().putString(K_DRIVE_REFRESH_TOKEN, value).apply()

    var driveTokenExpiresAtMs: Long
        get() = prefs.getLong(K_DRIVE_TOKEN_EXPIRES, 0L)
        set(value) = prefs.edit().putLong(K_DRIVE_TOKEN_EXPIRES, value).apply()

    var driveCodeVerifier: String
        get() = prefs.getString(K_DRIVE_CODE_VERIFIER, "").orEmpty()
        set(value) = prefs.edit().putString(K_DRIVE_CODE_VERIFIER, value).apply()

    var driveFolderId: String
        get() = prefs.getString(K_DRIVE_FOLDER_ID, "").orEmpty()
        set(value) = prefs.edit().putString(K_DRIVE_FOLDER_ID, value).apply()

    var driveConnectedEmail: String
        get() = prefs.getString(K_DRIVE_EMAIL, "").orEmpty()
        set(value) = prefs.edit().putString(K_DRIVE_EMAIL, value).apply()

    var seedInitialized: Boolean
        get() = prefs.getBoolean(K_SEED_INIT, false)
        set(value) = prefs.edit().putBoolean(K_SEED_INIT, value).apply()

    fun isDriveConnected(): Boolean =
        driveClientId.isNotBlank() && (driveRefreshToken.isNotBlank() || driveAccessToken.isNotBlank())

    fun clearDriveAuth() {
        prefs.edit()
            .remove(K_DRIVE_ACCESS_TOKEN)
            .remove(K_DRIVE_REFRESH_TOKEN)
            .remove(K_DRIVE_TOKEN_EXPIRES)
            .remove(K_DRIVE_CODE_VERIFIER)
            .remove(K_DRIVE_FOLDER_ID)
            .remove(K_DRIVE_EMAIL)
            .apply()
    }

    /** Export non-secret configuration for ZIP backups. */
    fun exportToJson(): JSONObject = JSONObject().apply {
        put("autoUpdateEnabled", autoUpdateEnabled)
        put("manualReviewNotifyEnabled", manualReviewNotifyEnabled)
        put("autoBackupEnabled", autoBackupEnabled)
        put("wifiOnlyAutoUpdate", wifiOnlyAutoUpdate)
        put("autoUpdateIntervalDays", autoUpdateIntervalDays)
        put("manualReviewIntervalDays", manualReviewIntervalDays)
        put("llmStaleDays", llmStaleDays)
        put("backupIntervalDays", backupIntervalDays)
        put("backupKeepCount", backupKeepCount)
        put("backupIncludeLawndesk", backupIncludeLawndesk)
        put("launcherPackage", launcherPackage)
        put("autoReturnDelayMs", autoReturnDelayMs)
        put("preferredAbi", preferredAbi)
        put("detailedLoggingEnabled", detailedLoggingEnabled)
        put("socks5Enabled", socks5Enabled)
        put("socks5Host", socks5Host)
        put("socks5Port", socks5Port)
        put("socks5Username", socks5Username)
        put("driveClientId", driveClientId)
        put("driveFolderId", driveFolderId)
    }

    fun importFromJson(obj: JSONObject) {
        if (obj.has("autoUpdateEnabled")) autoUpdateEnabled = obj.optBoolean("autoUpdateEnabled", true)
        if (obj.has("manualReviewNotifyEnabled")) manualReviewNotifyEnabled = obj.optBoolean("manualReviewNotifyEnabled", true)
        if (obj.has("autoBackupEnabled")) autoBackupEnabled = obj.optBoolean("autoBackupEnabled", true)
        if (obj.has("wifiOnlyAutoUpdate")) wifiOnlyAutoUpdate = obj.optBoolean("wifiOnlyAutoUpdate", true)
        if (obj.has("autoUpdateIntervalDays")) autoUpdateIntervalDays = obj.optInt("autoUpdateIntervalDays", 14)
        if (obj.has("manualReviewIntervalDays")) manualReviewIntervalDays = obj.optInt("manualReviewIntervalDays", 30)
        if (obj.has("llmStaleDays")) llmStaleDays = obj.optInt("llmStaleDays", 0)
        if (obj.has("backupIntervalDays")) backupIntervalDays = obj.optInt("backupIntervalDays", 14)
        if (obj.has("backupKeepCount")) backupKeepCount = obj.optInt("backupKeepCount", 12)
        if (obj.has("backupIncludeLawndesk")) backupIncludeLawndesk = obj.optBoolean("backupIncludeLawndesk", true)
        if (obj.has("launcherPackage")) launcherPackage = obj.optString("launcherPackage", "net.ohrz.lawndesk")
        if (obj.has("autoReturnDelayMs")) autoReturnDelayMs = obj.optLong("autoReturnDelayMs", 1500L)
        if (obj.has("preferredAbi")) preferredAbi = obj.optString("preferredAbi", "auto")
        if (obj.has("detailedLoggingEnabled")) detailedLoggingEnabled = obj.optBoolean("detailedLoggingEnabled", true)
        if (obj.has("socks5Enabled")) socks5Enabled = obj.optBoolean("socks5Enabled", false)
        if (obj.has("socks5Host")) socks5Host = obj.optString("socks5Host", "127.0.0.1")
        if (obj.has("socks5Port")) socks5Port = obj.optInt("socks5Port", 1080)
        if (obj.has("socks5Username") && socks5Username.isBlank()) {
            socks5Username = obj.optString("socks5Username")
        }
        if (obj.has("driveClientId") && driveClientId.isBlank()) {
            driveClientId = obj.optString("driveClientId")
        }
        if (obj.has("driveFolderId") && driveFolderId.isBlank()) {
            driveFolderId = obj.optString("driveFolderId")
        }
    }

    companion object {
        private const val PREFS_NAME = "upreinst_prefs"
        private const val K_AUTO_UPDATE_ENABLED = "auto_update_enabled"
        private const val K_MANUAL_NOTIFY_ENABLED = "manual_notify_enabled"
        private const val K_AUTO_BACKUP_ENABLED = "auto_backup_enabled"
        private const val K_WIFI_ONLY = "wifi_only"
        private const val K_AUTO_UPDATE_DAYS = "auto_update_days"
        private const val K_MANUAL_REVIEW_DAYS = "manual_review_days"
        private const val K_LLM_STALE_DAYS = "llm_stale_days"
        private const val K_BACKUP_DAYS = "backup_days"
        private const val K_BACKUP_KEEP_COUNT = "backup_keep_count"
        private const val K_BACKUP_LAWNDESK = "backup_lawndesk"
        private const val K_LAUNCHER_PKG = "launcher_pkg"
        private const val K_AUTO_RETURN_DELAY_MS = "auto_return_delay_ms"
        private const val K_FOUR_PDA_COOKIE = "four_pda_cookie"
        private const val K_GITHUB_TOKEN = "github_token"
        private const val K_PREFERRED_ABI = "preferred_abi"
        private const val K_DETAILED_LOGGING = "detailed_logging_enabled"
        private const val K_SOCKS5_ENABLED = "socks5_enabled"
        private const val K_SOCKS5_HOST = "socks5_host"
        private const val K_SOCKS5_PORT = "socks5_port"
        private const val K_SOCKS5_USER = "socks5_user"
        private const val K_SOCKS5_PASS = "socks5_pass"
        private const val K_LAST_AUTO_UPDATE = "last_auto_update"
        private const val K_LAST_MANUAL_NOTIFY = "last_manual_notify"
        private const val K_LAST_BACKUP = "last_backup"
        private const val K_LAST_DRIVE_BACKUP = "last_drive_backup"
        private const val K_DRIVE_CLIENT_ID = "drive_client_id"
        private const val K_DRIVE_ACCESS_TOKEN = "drive_access_token"
        private const val K_DRIVE_REFRESH_TOKEN = "drive_refresh_token"
        private const val K_DRIVE_TOKEN_EXPIRES = "drive_token_expires"
        private const val K_DRIVE_CODE_VERIFIER = "drive_code_verifier"
        private const val K_DRIVE_FOLDER_ID = "drive_folder_id"
        private const val K_DRIVE_EMAIL = "drive_email"
        private const val K_SEED_INIT = "seed_initialized"
    }
}
