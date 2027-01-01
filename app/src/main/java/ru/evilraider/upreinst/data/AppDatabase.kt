package ru.evilraider.upreinst.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class AppDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val _recordsFlow = MutableStateFlow<List<AppRecord>>(emptyList())
    val recordsFlow: StateFlow<List<AppRecord>> = _recordsFlow.asStateFlow()

    private val _queueFlow = MutableStateFlow(QueueState())
    val queueFlow: StateFlow<QueueState> = _queueFlow.asStateFlow()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE records (
                id TEXT PRIMARY KEY,
                payload TEXT NOT NULL,
                pkg TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_records_pkg ON records(pkg)")
        db.execSQL(
            """
            CREATE TABLE kv_state (
                k TEXT PRIMARY KEY,
                v TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Schema uses JSON payload documents so future fields are backward-compatible.
    }

    @Volatile
    private var attachedSettings: SettingsStore? = null

    private var warmedUp: Boolean = false

    fun attachSettings(settings: SettingsStore) {
        attachedSettings = settings
    }

    private fun ensureWarmedUpLocked() {
        if (warmedUp) return
        val settings = attachedSettings ?: return
        warmedUp = true
        if (!settings.seedInitialized && getAllRecordsInternal().isEmpty()) {
            upsertAllInternal(PresetSeedData.createInitialRecords())
            settings.seedInitialized = true
        }
        runMigrations()
    }

    @Synchronized
    fun warmUp(settings: SettingsStore) {
        attachedSettings = settings
        ensureWarmedUpLocked()
        reloadFlows()
    }

    private fun upsertAllInternal(records: List<AppRecord>) {
        if (records.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (record in records) {
                val cv = ContentValues().apply {
                    put("id", record.id)
                    put("payload", record.toJson().toString())
                    put("pkg", record.packageOrModuleId)
                }
                db.insertWithOnConflict("records", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun runMigrations() {
        val migV105Done = getKvString("mig_v105_4pda_mods") == "1"
        val migV1012Done = getKvString("mig_v1012_gp_and_seeds") == "1"
        val migV1013Done = getKvString("mig_v1013_rules_and_fixes") == "1"
        val migV1025Done = getKvString("mig_v1025_cleanups") == "1"
        val migV1026Done = getKvString("mig_v1026_fixes") == "1"
        val current = getAllRecordsInternal()
        val byPkgLower = current.filter { it.packageOrModuleId.isNotBlank() }
            .associateBy { it.packageOrModuleId.lowercase() }
        var changed = false
        val toDelete = mutableListOf<String>()
        val toUpsert = LinkedHashMap<String, AppRecord>()

        val ghostToRealPkg = mapOf(
            "sk.michalec.simpledigiclockwidget" to "sk.michalec.DigiClockWidgetPro",
            "ua.com.streamsoft.pingtools" to "ua.com.streamsoft.pingtoolspro",
            "com.vrem.wifianalyzer" to "abdelrahman.wifianalyzerpro"
        )

        for (rec in current) {
            if (rec.id in PresetSeedData.REMOVED_NOTE_IDS) {
                toDelete.add(rec.id)
                changed = true
                continue
            }
            var updated = toUpsert[rec.id] ?: rec
            val fixedPkg = PresetSeedData.LEGACY_SEED_PACKAGE_FIXES[rec.id]
            if (fixedPkg != null && updated.packageOrModuleId != fixedPkg) {
                updated = updated.copy(packageOrModuleId = fixedPkg)
            }
            val cleanedName = updated.displayName
                .replace(Regex("""\s*\(LLM(?:,\s*smali)?\)""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s*\(мод\s+котфуций\)""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s*\(BlackViperMod\)""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s*\(mods\)""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s+Android\s+15\s+mod$""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (cleanedName.isNotBlank() && cleanedName != updated.displayName) {
                updated = updated.copy(displayName = cleanedName)
            }
            if (updated.upstreamRepo.isNotBlank() && !updated.isLlmFork) {
                updated = updated.copy(isLlmFork = true)
            }
            // Clear false-positive Android 14+ ART baseline.prof dexopt warning stored as lastError
            if (updated.lastError.contains("Completed with warning", ignoreCase = true)) {
                updated = updated.copy(lastError = "")
            }
            // Clear stale signature-mismatch deferrals on personal LLM builds
            if (updated.isLlm && (updated.pendingAltModDetectedAtMs > 0L || updated.manualReason.startsWith("Другой мододел"))) {
                updated = updated.copy(
                    pendingAltModVersion = "",
                    pendingAltModUrl = "",
                    pendingAltModAuthor = "",
                    pendingAltModDetectedAtMs = 0L,
                    needsManualReview = if (updated.manualReason.startsWith("Другой мододел")) false else updated.needsManualReview,
                    manualReason = if (updated.manualReason.startsWith("Другой мододел")) "" else updated.manualReason
                )
            }
            // One-time v1.0.5 migration: mark user's known 4PDA mods as FOUR_PDA (not RuStore/Play/UNKNOWN)
            if (!migV105Done && rec.id in PresetSeedData.FOUR_PDA_MOD_SEED_IDS) {
                val hasStoreUrl = updated.sourceUrl.contains("rustore.ru", ignoreCase = true) ||
                    updated.sourceUrl.contains("play.google.com", ignoreCase = true)
                val shouldSwitch = updated.sourceType == SourceType.RUSTORE ||
                    updated.sourceType == SourceType.GOOGLE_PLAY ||
                    updated.sourceType == SourceType.UNKNOWN ||
                    updated.sourceType == SourceType.CUSTOM_URL
                if (shouldSwitch) {
                    updated = updated.copy(
                        sourceType = SourceType.FOUR_PDA,
                        sourceUrl = if (hasStoreUrl) "" else updated.sourceUrl,
                        latestVersion = if (hasStoreUrl || updated.sourceType == SourceType.RUSTORE) "" else updated.latestVersion,
                        manualReason = if (updated.manualReason.startsWith("RuStore:", ignoreCase = true)) "" else updated.manualReason,
                        hasAutoUpdateReady = false
                    )
                }
            }
            // One-time v1.0.12 migration:
            // 1) Set Google Play apps to STORE_AUTO (unless auto-update is explicitly disabled in Play DB)
            // 2) Clear bogus 4PDA SVG logo version "12.5227"
            // 3) Fill verified upstream for Iconify fork
            // 4) Remove unused free-version seed ghosts when the real Pro package is already installed
            if (!migV1012Done) {
                if (updated.sourceType == SourceType.GOOGLE_PLAY &&
                    updated.updatePolicy == UpdatePolicy.MANUAL &&
                    !updated.playAutoUpdateDisabled
                ) {
                    updated = updated.copy(
                        updatePolicy = UpdatePolicy.STORE_AUTO,
                        needsManualReview = if (updated.lastError.isBlank() && !updated.upstreamUpdateAvailable) false else updated.needsManualReview,
                        manualReason = if (updated.lastError.isBlank() && !updated.upstreamUpdateAvailable) "" else updated.manualReason
                    )
                }
                if (updated.latestVersion == "12.5227" || updated.manualReason.contains("12.5227")) {
                    updated = updated.copy(
                        latestVersion = if (updated.latestVersion == "12.5227") "" else updated.latestVersion,
                        needsManualReview = if (updated.manualReason.contains("12.5227")) false else updated.needsManualReview,
                        manualReason = if (updated.manualReason.contains("12.5227")) "" else updated.manualReason
                    )
                }
                if (updated.sourceUrl.contains("evil-raider/Iconify", ignoreCase = true) && updated.upstreamRepo.isBlank()) {
                    updated = updated.copy(upstreamRepo = "Mahmud0808/Iconify", isLlmFork = true)
                }
                val realPkg = ghostToRealPkg[updated.packageOrModuleId.lowercase()]
                if (realPkg != null && updated.installState != InstallState.INSTALLED && updated.id.startsWith("seed:")) {
                    val realRecBase = byPkgLower[realPkg.lowercase()]
                    val realRec = realRecBase?.let { toUpsert[it.id] ?: it }
                    if (realRec != null && realRec.installState == InstallState.INSTALLED) {
                        // Preserve any user-entered 4PDA topic link/regex onto the real Pro record before removing ghost
                        if (realRec.sourceUrl.isBlank() && updated.sourceUrl.isNotBlank()) {
                            val mergedReal = realRec.copy(
                                sourceType = if (realRec.sourceType == SourceType.UNKNOWN) updated.sourceType else realRec.sourceType,
                                sourceUrl = updated.sourceUrl,
                                assetRegex = realRec.assetRegex.ifBlank { updated.assetRegex },
                                needsManualReview = false,
                                manualReason = ""
                            )
                            toUpsert[mergedReal.id] = mergedReal
                            changed = true
                        }
                        toDelete.add(updated.id)
                        changed = true
                        continue
                    }
                }
            }
            // If we fixed a seeded package ID, drop any duplicate auto-added `app:<pkg>` ghost row
            if (fixedPkg != null) {
                val dupId = "app:$fixedPkg"
                if (current.any { it.id == dupId } && rec.id != dupId) {
                    toDelete.add(dupId)
                    changed = true
                }
                val dupModId = "mod:$fixedPkg"
                if (current.any { it.id == dupModId } && rec.id != dupModId) {
                    toDelete.add(dupModId)
                    changed = true
                }
            }
            if (updated != rec) {
                toUpsert[updated.id] = updated
                changed = true
            }
        }

        if (!migV1013Done) {
            val working = current.filterNot { it.id in toDelete }.map { toUpsert[it.id] ?: it }
            for (rule in PresetSeedData.curatedRulesV1013()) {
                val match = working.firstOrNull { r ->
                    rule.targetRecordId.isNotBlank() && r.id == rule.targetRecordId
                } ?: working.firstOrNull { r ->
                    rule.packageOrModuleId.isNotBlank() &&
                        r.packageOrModuleId.equals(rule.packageOrModuleId, ignoreCase = true)
                } ?: continue
                val keepPolicy = if (match.updatePolicy == UpdatePolicy.EXCLUDED || match.updatePolicy == UpdatePolicy.FREEZE) {
                    match.updatePolicy
                } else {
                    rule.updatePolicy ?: match.updatePolicy
                }
                val syncedRule = rule.copy(targetRecordId = match.id, updatePolicy = keepPolicy)
                val clearLatest = match.sourceType != (rule.sourceType ?: match.sourceType) ||
                    ru.evilraider.upreinst.net.FourPdaParser.isPlaceholderVersion(match.latestVersion) ||
                    match.lastError.contains("Скачан другой пакет")
                val patched = match.copy(
                    sourceType = rule.sourceType ?: match.sourceType,
                    entryType = rule.entryType ?: match.entryType,
                    updatePolicy = keepPolicy,
                    sourceUrl = rule.sourceUrl.ifBlank { match.sourceUrl },
                    backupSourceUrl = rule.backupSourceUrl.ifBlank { match.backupSourceUrl },
                    assetRegex = rule.assetRegex,
                    assetRegex2 = rule.assetRegex2,
                    assetRegex3 = rule.assetRegex3,
                    preferredModder = rule.preferModder,
                    note = match.note.ifBlank { rule.note },
                    customRule = syncedRule,
                    latestVersion = if (clearLatest) "" else match.latestVersion,
                    latestAssetUrl = if (clearLatest) "" else match.latestAssetUrl,
                    hasAutoUpdateReady = if (clearLatest) false else match.hasAutoUpdateReady,
                    pendingAltModVersion = "",
                    pendingAltModUrl = "",
                    pendingAltModAuthor = "",
                    pendingAltModDetectedAtMs = 0L,
                    lastError = "",
                    needsManualReview = false,
                    manualReason = ""
                )
                if (patched != match) {
                    toUpsert[patched.id] = patched
                    changed = true
                }
            }
        }

        if (!migV1025Done) {
            val working = current.filterNot { it.id in toDelete }.map { toUpsert[it.id] ?: it }
            for (rec in working) {
                var patched = rec
                if (patched.packageOrModuleId.equals("ru.vk.store", ignoreCase = true) && patched.latestVersion == "8.0") {
                    patched = patched.copy(latestVersion = "", needsManualReview = false, manualReason = "")
                }
                if (patched.packageOrModuleId.equals("com.cpuid.cpu_z", ignoreCase = true)) {
                    val badErr = patched.lastError.contains("xsoftstudio.cpu.identifier.pro", ignoreCase = true)
                    patched = patched.copy(
                        assetRegex = "cpu[-_\\s+]*z.*balatan|balatan.*cpu[-_\\s+]*z",
                        assetRegex2 = "cpu[-_\\s+]*z",
                        assetRegex3 = "",
                        preferredModder = "Balatan",
                        latestAssetUrl = if (badErr) "" else patched.latestAssetUrl,
                        latestVersion = if (badErr) "" else patched.latestVersion,
                        hasAutoUpdateReady = if (badErr) false else patched.hasAutoUpdateReady,
                        lastError = if (badErr) "" else patched.lastError,
                        customRule = patched.customRule?.copy(
                            assetRegex = "cpu[-_\\s+]*z.*balatan|balatan.*cpu[-_\\s+]*z",
                            assetRegex2 = "cpu[-_\\s+]*z",
                            assetRegex3 = "",
                            preferModder = "Balatan"
                        )
                    )
                }
                if (patched.packageOrModuleId.equals("com.rifsxd.ksunext", ignoreCase = true) &&
                    patched.latestAssetUrl.contains("spoof", ignoreCase = true)
                ) {
                    patched = patched.copy(
                        latestAssetUrl = "",
                        lastError = "",
                        hasAutoUpdateReady = false
                    )
                }
                if (ru.evilraider.upreinst.net.SourceClients.extractGitHubTreeRef(patched.sourceUrl) != null) {
                    val cleanedRule = patched.customRule?.copy(
                        sourceType = SourceType.GITHUB,
                        versionRegex = "",
                        downloadUrlRegex = "",
                        postUrlRegex = ""
                    )
                    patched = patched.copy(
                        sourceType = SourceType.GITHUB,
                        customRule = cleanedRule
                    )
                }
                if (patched != rec) {
                    toUpsert[patched.id] = patched
                    changed = true
                }
            }
        }

        if (!migV1026Done) {
            val working = current.filterNot { it.id in toDelete }.map { toUpsert[it.id] ?: it }
            for (rec in working) {
                var patched = rec
                if (patched.packageOrModuleId.equals("ru.vk.store", ignoreCase = true)) {
                    patched = patched.copy(
                        customRule = null,
                        latestVersion = if (patched.latestVersion == "8.0") "" else patched.latestVersion,
                        latestAssetUrl = if (patched.latestVersion == "8.0") "" else patched.latestAssetUrl,
                        needsManualReview = false,
                        manualReason = "",
                        lastError = ""
                    )
                }
                if (patched.packageOrModuleId.equals("ru.dublgis.dgismobile", ignoreCase = true) &&
                    patched.latestVersion == "170.31"
                ) {
                    patched = patched.copy(
                        latestVersion = "",
                        latestAssetUrl = "",
                        hasAutoUpdateReady = false,
                        needsManualReview = false,
                        manualReason = ""
                    )
                }
                if (patched.lastError.contains("HTTP 429", ignoreCase = true)) {
                    patched = patched.copy(lastError = "")
                }
                if (patched != rec) {
                    toUpsert[patched.id] = patched
                    changed = true
                }
            }
        }

        if (changed) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                for (id in toDelete.distinct()) {
                    db.delete("records", "id = ?", arrayOf(id))
                }
                for (r in toUpsert.values) {
                    val cv = ContentValues().apply {
                        put("id", r.id)
                        put("payload", r.toJson().toString())
                        put("pkg", r.packageOrModuleId)
                    }
                    db.insertWithOnConflict("records", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        if (!migV105Done) {
            putKvString("mig_v105_4pda_mods", "1")
        }
        if (!migV1012Done) {
            putKvString("mig_v1012_gp_and_seeds", "1")
        }
        if (!migV1013Done) {
            putKvString("mig_v1013_rules_and_fixes", "1")
        }
        if (!migV1025Done) {
            putKvString("mig_v1025_cleanups", "1")
        }
        if (!migV1026Done) {
            putKvString("mig_v1026_fixes", "1")
        }
    }

    private fun getKvString(key: String): String? {
        readableDatabase.rawQuery("SELECT v FROM kv_state WHERE k = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return null
    }

    private fun putKvString(key: String, value: String) {
        val cv = ContentValues().apply {
            put("k", key)
            put("v", value)
        }
        writableDatabase.insertWithOnConflict("kv_state", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private var cachedRecords: LinkedHashMap<String, AppRecord>? = null

    private fun refreshCacheFromDb(): List<AppRecord> {
        val list = getAllRecordsInternal()
        val map = LinkedHashMap<String, AppRecord>(list.size)
        for (rec in list) map[rec.id] = rec
        cachedRecords = map
        return list
    }

    private fun publishCachedRecords() {
        val sorted = cachedRecords?.values?.sortedBy { it.displayName.lowercase() } ?: refreshCacheFromDb()
        _recordsFlow.value = sorted
    }

    @Synchronized
    fun reloadFlows() {
        ensureWarmedUpLocked()
        _recordsFlow.value = refreshCacheFromDb()
        _queueFlow.value = getQueueStateInternal()
    }

    @Synchronized
    fun getAllRecords(): List<AppRecord> {
        ensureWarmedUpLocked()
        return cachedRecords?.values?.sortedBy { it.displayName.lowercase() } ?: refreshCacheFromDb()
    }

    private fun getAllRecordsInternal(): List<AppRecord> {
        val list = mutableListOf<AppRecord>()
        readableDatabase.rawQuery("SELECT id, payload FROM records", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                runCatching {
                    AppRecord.fromJson(JSONObject(c.getString(1)))
                }.onSuccess { list.add(it) }
                    .onFailure {
                        ru.evilraider.upreinst.util.AppLog.warn("DB", "Skipped corrupt record row '$id': ${it.message}")
                    }
            }
        }
        return list.sortedBy { it.displayName.lowercase() }
    }

    @Synchronized
    fun getById(id: String): AppRecord? {
        ensureWarmedUpLocked()
        cachedRecords?.get(id)?.let { return it }
        readableDatabase.rawQuery("SELECT payload FROM records WHERE id = ?", arrayOf(id)).use { c ->
            if (c.moveToFirst()) {
                return runCatching { AppRecord.fromJson(JSONObject(c.getString(0))) }
                    .onFailure {
                        ru.evilraider.upreinst.util.AppLog.warn("DB", "Corrupt record '$id': ${it.message}")
                    }.getOrNull()
            }
        }
        return null
    }

    @Synchronized
    fun getByPackageOrModuleId(pkg: String, entryType: EntryType? = null): AppRecord? {
        if (pkg.isBlank()) return null
        ensureWarmedUpLocked()
        cachedRecords?.values?.let { values ->
            values.firstOrNull {
                it.packageOrModuleId == pkg && (entryType == null || it.entryType == entryType)
            }?.let { return it }
            values.firstOrNull {
                it.packageOrModuleId.equals(pkg, ignoreCase = true) && (entryType == null || it.entryType == entryType)
            }?.let { return it }
            return null
        }
        // Fallback direct SQLite lookup if cache not populated yet
        readableDatabase.rawQuery("SELECT payload FROM records WHERE pkg = ?", arrayOf(pkg)).use { c ->
            while (c.moveToNext()) {
                val rec = runCatching { AppRecord.fromJson(JSONObject(c.getString(0))) }.getOrNull() ?: continue
                if (entryType == null || rec.entryType == entryType) return rec
            }
        }
        readableDatabase.rawQuery("SELECT payload FROM records WHERE LOWER(pkg) = LOWER(?)", arrayOf(pkg)).use { c ->
            while (c.moveToNext()) {
                val rec = runCatching { AppRecord.fromJson(JSONObject(c.getString(0))) }.getOrNull() ?: continue
                if (entryType == null || rec.entryType == entryType) return rec
            }
        }
        return null
    }

    @Synchronized
    fun upsert(record: AppRecord) {
        ensureWarmedUpLocked()
        val cv = ContentValues().apply {
            put("id", record.id)
            put("payload", record.toJson().toString())
            put("pkg", record.packageOrModuleId)
        }
        writableDatabase.insertWithOnConflict("records", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        val cache = cachedRecords ?: LinkedHashMap<String, AppRecord>().also { map ->
            getAllRecordsInternal().forEach { map[it.id] = it }
            cachedRecords = map
        }
        cache[record.id] = record
        publishCachedRecords()
    }

    @Synchronized
    fun upsertAll(records: List<AppRecord>) {
        if (records.isEmpty()) return
        ensureWarmedUpLocked()
        upsertAllInternal(records)
        val cache = cachedRecords ?: LinkedHashMap<String, AppRecord>().also { map ->
            getAllRecordsInternal().forEach { map[it.id] = it }
            cachedRecords = map
        }
        for (rec in records) cache[rec.id] = rec
        publishCachedRecords()
    }

    @Synchronized
    fun delete(id: String) {
        ensureWarmedUpLocked()
        writableDatabase.delete("records", "id = ?", arrayOf(id))
        cachedRecords?.remove(id)
        publishCachedRecords()
    }

    @Synchronized
    fun deleteAll(ids: Collection<String>) {
        if (ids.isEmpty()) return
        ensureWarmedUpLocked()
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (id in ids) {
                db.delete("records", "id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        cachedRecords?.let { cache ->
            for (id in ids) cache.remove(id)
        }
        publishCachedRecords()
    }

    @Synchronized
    fun replaceAllRecords(records: List<AppRecord>) {
        // Restoring a backup provides an authoritative snapshot: skip seed/migrations afterward
        warmedUp = true
        attachedSettings?.seedInitialized = true
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("records", null, null)
            for (record in records) {
                val cv = ContentValues().apply {
                    put("id", record.id)
                    put("payload", record.toJson().toString())
                    put("pkg", record.packageOrModuleId)
                }
                db.insertWithOnConflict("records", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        val map = LinkedHashMap<String, AppRecord>(records.size)
        for (rec in records) map[rec.id] = rec
        cachedRecords = map
        publishCachedRecords()
    }

    @Synchronized
    fun saveQueueState(state: QueueState) {
        val cv = ContentValues().apply {
            put("k", KEY_QUEUE_STATE)
            put("v", state.toJson().toString())
        }
        writableDatabase.insertWithOnConflict("kv_state", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        _queueFlow.value = state
    }

    @Synchronized
    fun getQueueState(): QueueState = getQueueStateInternal()

    private fun getQueueStateInternal(): QueueState {
        readableDatabase.rawQuery(
            "SELECT v FROM kv_state WHERE k = ?",
            arrayOf(KEY_QUEUE_STATE)
        ).use { c ->
            if (c.moveToFirst()) {
                return runCatching {
                    QueueState.fromJson(JSONObject(c.getString(0)))
                }.getOrDefault(QueueState())
            }
        }
        return QueueState()
    }

    fun exportRecordsJson(): JSONArray {
        val arr = JSONArray()
        for (record in getAllRecords()) {
            arr.put(record.toJson())
        }
        return arr
    }

    fun importRecordsJson(arr: JSONArray): Int {
        val parsed = mutableListOf<AppRecord>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rec = runCatching { AppRecord.fromJson(obj) }.getOrNull() ?: continue
            if (rec.id.isNotBlank()) parsed.add(rec)
        }
        if (parsed.isNotEmpty()) {
            replaceAllRecords(parsed)
        }
        return parsed.size
    }

    companion object {
        private const val DB_NAME = "upreinst.db"
        private const val DB_VERSION = 1
        private const val KEY_QUEUE_STATE = "queue_state"
    }
}
