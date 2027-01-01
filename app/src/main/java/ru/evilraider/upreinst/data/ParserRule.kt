package ru.evilraider.upreinst.data

import org.json.JSONArray
import org.json.JSONObject
import ru.evilraider.upreinst.util.VersionComparator
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Declarative per-app parsing rule that can be created externally from a captured HTML snapshot
 * archive and imported back into UpReInst as a `.json` or `.zip` file without rebuilding the app.
 */
data class ParserRule(
    val schemaVersion: Int = SCHEMA_VERSION,
    val targetRecordId: String = "",
    val packageOrModuleId: String = "",
    val displayName: String = "",
    val sourceType: SourceType? = null,
    val entryType: EntryType? = null,
    val updatePolicy: UpdatePolicy? = null,
    val sourceUrl: String = "",
    val checkUrl: String = "",
    val backupSourceUrl: String = "",
    val upstreamRepo: String = "",
    val assetRegex: String = "",
    val assetRegex2: String = "",
    val assetRegex3: String = "",
    val scopeKeyword: String = "",
    val scopeBeforeChars: Int = 600,
    val scopeAfterChars: Int = 4000,
    val versionRegex: String = "",
    val downloadUrlRegex: String = "",
    val postUrlRegex: String = "",
    val charset: String = "",
    val enabled: Boolean = true,
    val note: String = "",
    val scanLastPages: Int = 7,
    val preferModder: String = "",
    val spoilerHint: String = "",
    val requireModKeywords: Boolean = false
) {
    fun orderedSearchPatterns(): List<String> =
        listOf(scopeKeyword, assetRegex, assetRegex2, assetRegex3)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

    /**
     * True only when explicit HTML regex selectors or scope keyword override the built-in
     * smart 4PDA multi-page parser. Pure 4PDA config rules (scanLastPages / preferModder /
     * spoilerHint / assetRegex) stay routed through the smart 4PDA parser.
     */
    fun hasHtmlSelectors(): Boolean =
        versionRegex.isNotBlank() ||
            downloadUrlRegex.isNotBlank() ||
            postUrlRegex.isNotBlank() ||
            scopeKeyword.isNotBlank()

    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("targetRecordId", targetRecordId)
        put("packageOrModuleId", packageOrModuleId)
        put("displayName", displayName)
        if (sourceType != null) put("sourceType", sourceType.name)
        if (entryType != null) put("entryType", entryType.name)
        if (updatePolicy != null) put("updatePolicy", updatePolicy.name)
        put("sourceUrl", sourceUrl)
        if (checkUrl.isNotBlank()) put("checkUrl", checkUrl)
        put("backupSourceUrl", backupSourceUrl)
        put("upstreamRepo", upstreamRepo)
        put("assetRegex", assetRegex)
        put("assetRegex2", assetRegex2)
        put("assetRegex3", assetRegex3)
        put("scopeKeyword", scopeKeyword)
        put("scopeBeforeChars", scopeBeforeChars)
        put("scopeAfterChars", scopeAfterChars)
        put("versionRegex", versionRegex)
        put("downloadUrlRegex", downloadUrlRegex)
        put("postUrlRegex", postUrlRegex)
        put("charset", charset)
        put("enabled", enabled)
        put("note", note)
        put("scanLastPages", scanLastPages.coerceIn(1, 10))
        put("preferModder", preferModder)
        put("spoilerHint", spoilerHint)
        put("requireModKeywords", requireModKeywords)
    }

    companion object {
        const val SCHEMA_VERSION = 2

        fun fromJson(obj: JSONObject): ParserRule {
            val rawSource = obj.optString("sourceType").trim()
            val rawEntry = obj.optString("entryType").trim()
            val rawPolicy = obj.optString("updatePolicy").trim()
            val merged = listOf(
                obj.optString("assetRegex"),
                obj.optString("assetRegex2"),
                obj.optString("assetRegex3"),
                obj.optString("fourPdaKeyword"),
                obj.optString("fallbackKeyword2"),
                obj.optString("fallbackKeyword3")
            ).map { it.trim() }.filter { it.isNotBlank() }.distinct()
            return ParserRule(
                schemaVersion = obj.optInt("schemaVersion", SCHEMA_VERSION),
                targetRecordId = obj.optString("targetRecordId").trim(),
                packageOrModuleId = obj.optString("packageOrModuleId").trim(),
                displayName = obj.optString("displayName").trim(),
                sourceType = rawSource.takeIf { it.isNotBlank() }?.let { SourceType.fromName(it) },
                entryType = rawEntry.takeIf { it.isNotBlank() }?.let { EntryType.fromName(it) },
                updatePolicy = rawPolicy.takeIf { it.isNotBlank() }?.let { UpdatePolicy.fromName(it) },
                sourceUrl = obj.optString("sourceUrl").trim(),
                checkUrl = obj.optString("checkUrl").trim(),
                backupSourceUrl = obj.optString("backupSourceUrl").trim(),
                upstreamRepo = obj.optString("upstreamRepo").trim(),
                assetRegex = merged.getOrElse(0) { "" },
                assetRegex2 = merged.getOrElse(1) { "" },
                assetRegex3 = merged.getOrElse(2) { "" },
                scopeKeyword = obj.optString("scopeKeyword").trim(),
                scopeBeforeChars = obj.optInt("scopeBeforeChars", 600).coerceIn(0, 50_000),
                scopeAfterChars = obj.optInt("scopeAfterChars", 4000).coerceIn(100, 200_000),
                versionRegex = obj.optString("versionRegex").trim(),
                downloadUrlRegex = obj.optString("downloadUrlRegex").trim(),
                postUrlRegex = obj.optString("postUrlRegex").trim(),
                charset = obj.optString("charset").trim(),
                enabled = obj.optBoolean("enabled", true),
                note = obj.optString("note").trim(),
                scanLastPages = obj.optInt("scanLastPages", 7).coerceIn(1, 10),
                preferModder = obj.optString("preferModder").trim(),
                spoilerHint = obj.optString("spoilerHint").trim(),
                requireModKeywords = obj.optBoolean("requireModKeywords", false)
            )
        }
    }
}

data class RuleParseResult(
    val version: String?,
    val downloadUrl: String?,
    val postUrl: String?,
    val error: String? = null
)

data class RuleImportSummary(
    val updatedCount: Int,
    val createdCount: Int,
    val skippedCount: Int,
    val affectedNames: List<String>
)

object RuleEngine {

    private val HREF_REGEX = Regex("""href\s*=\s*["']([^"'<>#]+)["']""", RegexOption.IGNORE_CASE)
    private val FOUR_PDA_DL_REGEX = Regex(
        """((?:https?:)?//4pda\.to/forum/dl/post/\d+/[^"'\s<>?#]+\.(?:apk|zip))(?=["'\s<>?#]|$)""",
        RegexOption.IGNORE_CASE
    )
    private val GITHUB_REPO_REGEX = Regex(
        """https?://github\.com/[A-Za-z0-9_.\-]+/[A-Za-z0-9_.\-]+(?:/releases[^\s"'<>]*)?""",
        RegexOption.IGNORE_CASE
    )
    private val TG_LINK_REGEX = Regex("""https?://t\.me/[A-Za-z0-9_+]+(?:/\d+)?""", RegexOption.IGNORE_CASE)

    /** Matches [pattern] as case-insensitive Regex, falling back to literal substring search. */
    fun findPatternIndex(text: String, pattern: String): Int {
        if (pattern.isBlank()) return -1
        val rxHit = runCatching {
            Regex(pattern, RegexOption.IGNORE_CASE).find(text)?.range?.first
        }.getOrNull()
        if (rxHit != null && rxHit >= 0) return rxHit
        return text.indexOf(pattern, ignoreCase = true)
    }

    /** Matches [pattern] against a short string (e.g. filename) as Regex, falling back to literal contains. */
    fun matchesPattern(text: String, pattern: String): Boolean {
        if (pattern.isBlank()) return false
        val rx = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()
        if (rx != null && rx.containsMatchIn(text)) return true
        return text.contains(pattern, ignoreCase = true)
    }

    fun applyHtmlRule(html: String, baseUrl: String, rule: ParserRule): RuleParseResult {
        if (html.isBlank()) return RuleParseResult(null, null, null, "Пустой HTML")

        val patterns = rule.orderedSearchPatterns()
        if (patterns.isEmpty()) {
            val full = html.take(200_000)
            return applyInWindow(full, full, baseUrl, rule)
        }

        var lastNoMatchErr: String? = null
        for (pattern in patterns) {
            val idx = findPatternIndex(html, pattern)
            if (idx < 0) {
                lastNoMatchErr = "Ключ «$pattern» не найден"
                continue
            }
            val start = (idx - rule.scopeBeforeChars).coerceAtLeast(0)
            val end = (idx + rule.scopeAfterChars).coerceAtMost(html.length)
            val afterScope = html.substring(idx, end)
            val fullScope = html.substring(start, end)
            val attempt = applyInWindow(afterScope, fullScope, baseUrl, rule)
            if (attempt.error != null) return attempt
            if (attempt.version != null || attempt.downloadUrl != null || attempt.postUrl != null) {
                return attempt
            }
            lastNoMatchErr = "По ключу «$pattern» совпадений нет"
        }
        return RuleParseResult(
            null, null, null,
            if (patterns.size > 1) "Не найдено по: ${patterns.joinToString(" / ")}" else lastNoMatchErr
        )
    }

    private val GITHUB_BLOB_BIN_REGEX = Regex(
        """^(https?://github\.com/[^/]+/[^/]+)/blob/(.+\.(?:apk|zip))(?:\?.*)?$""",
        RegexOption.IGNORE_CASE
    )

    private fun applyInWindow(
        afterScope: String,
        fullScope: String,
        baseUrl: String,
        rule: ParserRule
    ): RuleParseResult {
        val version = if (rule.versionRegex.isNotBlank()) {
            val rx = runCatching { Regex(rule.versionRegex, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)) }
                .getOrElse { return RuleParseResult(null, null, null, "Некорректный versionRegex: ${it.message}") }
            val matches = extractAllMatches(rx, afterScope).ifEmpty { extractAllMatches(rx, fullScope) }
            pickNewestVersion(matches)?.trim()
        } else null

        val dlUrl = if (rule.downloadUrlRegex.isNotBlank()) {
            val rx = runCatching { Regex(rule.downloadUrlRegex, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)) }
                .getOrElse { return RuleParseResult(null, null, null, "Некорректный downloadUrlRegex: ${it.message}") }
            val allDl = extractAllMatches(rx, afterScope).ifEmpty { extractAllMatches(rx, fullScope) }
            val chosen = if (!version.isNullOrBlank()) {
                allDl.firstOrNull { it.contains(version, ignoreCase = true) } ?: allDl.firstOrNull()
            } else {
                allDl.firstOrNull()
            }
            chosen?.let { normalizeUrl(it, baseUrl) }
        } else null

        val postUrl = if (rule.postUrlRegex.isNotBlank()) {
            val rx = runCatching { Regex(rule.postUrlRegex, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)) }
                .getOrElse { return RuleParseResult(null, null, null, "Некорректный postUrlRegex: ${it.message}") }
            (extractFirstMatch(rx, afterScope) ?: extractFirstMatch(rx, fullScope))
                ?.let { normalizeUrl(it, baseUrl) }
        } else null

        val finalVersion = version ?: if (rule.versionRegex.isBlank()) {
            val plain = afterScope.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ")
            VersionComparator.extractFirstVersion(dlUrl?.substringAfterLast("/") ?: plain)
                ?: VersionComparator.extractFirstVersion(plain)
        } else null

        return RuleParseResult(version = finalVersion, downloadUrl = dlUrl, postUrl = postUrl)
    }

    fun extractSampleCandidates(html: String, baseUrl: String): JSONObject {
        val attachments = linkedSetOf<String>()
        val fourPdaDls = linkedSetOf<String>()
        val githubLinks = linkedSetOf<String>()
        val telegramLinks = linkedSetOf<String>()

        for (m in FOUR_PDA_DL_REGEX.findAll(html)) {
            if (fourPdaDls.size >= 40) break
            fourPdaDls.add(normalizeUrl(m.groupValues[1], baseUrl))
        }
        for (m in HREF_REGEX.findAll(html)) {
            val raw = m.groupValues[1].trim()
            if (raw.endsWith(".apk", ignoreCase = true) ||
                raw.endsWith(".zip", ignoreCase = true) ||
                raw.contains("/releases/download/", ignoreCase = true)
            ) {
                if (attachments.size < 40) attachments.add(normalizeUrl(raw, baseUrl))
            }
        }
        for (m in GITHUB_REPO_REGEX.findAll(html)) {
            if (githubLinks.size >= 25) break
            githubLinks.add(m.value)
        }
        for (m in TG_LINK_REGEX.findAll(html)) {
            if (telegramLinks.size >= 25) break
            telegramLinks.add(m.value)
        }

        return JSONObject().apply {
            put("fourPdaDownloads", JSONArray(fourPdaDls.toList()))
            put("directFiles", JSONArray(attachments.toList()))
            put("githubLinks", JSONArray(githubLinks.toList()))
            put("telegramLinks", JSONArray(telegramLinks.toList()))
        }
    }

    private fun extractFirstMatch(regex: Regex, input: String): String? {
        val m = regex.find(input) ?: return null
        return if (m.groupValues.size > 1 && m.groupValues[1].isNotBlank()) {
            m.groupValues[1]
        } else {
            m.value
        }
    }

    private fun extractAllMatches(regex: Regex, input: String): List<String> =
        regex.findAll(input).map { m ->
            if (m.groupValues.size > 1 && m.groupValues[1].isNotBlank()) m.groupValues[1] else m.value
        }.filter { it.isNotBlank() }.distinct().toList()

    private fun pickNewestVersion(versions: List<String>): String? {
        if (versions.isEmpty()) return null
        var best = versions.first()
        for (v in versions.drop(1)) {
            if (VersionComparator.compare(v, best) > 0) best = v
        }
        return best
    }

    internal fun normalizeUrl(raw: String, baseUrl: String): String {
        val decoded = raw.trim().replace("&amp;", "&")
        val resolved = when {
            decoded.startsWith("http://", ignoreCase = true) ||
                decoded.startsWith("https://", ignoreCase = true) -> decoded
            decoded.startsWith("//") -> "https:$decoded"
            else -> runCatching {
                if (baseUrl.isNotBlank()) URI(baseUrl).resolve(decoded).toString() else decoded
            }.getOrDefault(decoded)
        }
        val ghBlob = GITHUB_BLOB_BIN_REGEX.matchEntire(resolved)
        return if (ghBlob != null) {
            "${ghBlob.groupValues[1]}/raw/${ghBlob.groupValues[2]}"
        } else {
            resolved
        }
    }
}

object RulePackManager {

    const val MAX_RULE_IMPORT_BYTES = 10 * 1024 * 1024
    private val IGNORED_ZIP_JSON = setOf("metadata.json", "candidates.json", "rule_template.json")

    fun exportSampleArchive(
        record: AppRecord,
        capturedUrl: String,
        pageTitle: String,
        html: String,
        outZip: File
    ): File {
        outZip.parentFile?.mkdirs()
        val metadata = JSONObject().apply {
            put("schemaVersion", ParserRule.SCHEMA_VERSION)
            put("capturedAt", Instant.now().toString())
            put("capturedUrl", capturedUrl)
            put("pageTitle", pageTitle)
            put("htmlBytes", html.toByteArray(Charsets.UTF_8).size)
            put("record", record.toJson())
        }
        val candidates = RuleEngine.extractSampleCandidates(html, capturedUrl)
        val template = ParserRule(
            targetRecordId = record.id,
            packageOrModuleId = record.packageOrModuleId,
            displayName = record.displayName,
            sourceType = record.sourceType,
            entryType = record.entryType,
            updatePolicy = record.updatePolicy,
            sourceUrl = capturedUrl.ifBlank { record.sourceUrl },
            backupSourceUrl = record.backupSourceUrl,
            upstreamRepo = record.upstreamRepo,
            assetRegex = record.assetRegex,
            assetRegex2 = record.assetRegex2,
            assetRegex3 = record.assetRegex3,
            scopeKeyword = "",
            charset = if (capturedUrl.contains("4pda.to", ignoreCase = true)) "windows-1251" else "utf-8",
            enabled = true,
            note = record.note
        ).toJson()

        ZipOutputStream(outZip.outputStream().buffered()).use { zos ->
            writeZipEntry(zos, "metadata.json", metadata.toString(2))
            writeZipEntry(zos, "candidates.json", candidates.toString(2))
            writeZipEntry(zos, "rule_template.json", template.toString(2))
            writeZipEntry(zos, "page.html", html)
        }
        return outZip
    }

    fun syncRuleWithRecord(rec: AppRecord): ParserRule? {
        val rule = rec.customRule ?: return null
        return rule.copy(
            targetRecordId = rec.id,
            packageOrModuleId = rec.packageOrModuleId.ifBlank { rule.packageOrModuleId },
            displayName = rec.displayName.ifBlank { rule.displayName },
            sourceType = rec.sourceType.takeIf { it != SourceType.UNKNOWN } ?: rule.sourceType,
            entryType = rec.entryType,
            updatePolicy = rec.updatePolicy,
            sourceUrl = rec.sourceUrl.ifBlank { rule.sourceUrl },
            backupSourceUrl = rec.backupSourceUrl.ifBlank { rule.backupSourceUrl },
            upstreamRepo = rec.upstreamRepo.ifBlank { rule.upstreamRepo },
            assetRegex = rec.assetRegex,
            assetRegex2 = rec.assetRegex2,
            assetRegex3 = rec.assetRegex3,
            preferModder = rec.preferredModder.ifBlank { rule.preferModder },
            note = rec.note.ifBlank { rule.note }
        )
    }

    fun exportRulesJson(records: List<AppRecord>): String {
        val rules = records.mapNotNull { rec ->
            syncRuleWithRecord(rec)?.toJson()
        }
        return JSONObject().apply {
            put("schemaVersion", ParserRule.SCHEMA_VERSION)
            put("exportedAt", Instant.now().toString())
            put("rules", JSONArray(rules))
        }.toString(2)
    }

    fun parseRulePackBytes(bytes: ByteArray, fileName: String = ""): Result<List<ParserRule>> = runCatching {
        if (bytes.size > MAX_RULE_IMPORT_BYTES) {
            throw IllegalStateException("Файл слишком большой (лимит ${MAX_RULE_IMPORT_BYTES / (1024 * 1024)} МБ)")
        }
        val isZip = fileName.endsWith(".zip", ignoreCase = true) ||
            (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())
        if (isZip) {
            val rules = mutableListOf<ParserRule>()
            var totalUnpacked = 0L
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                val buf = ByteArray(8192)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val entryName = entry.name
                    val baseName = entryName.substringAfterLast('/').lowercase()
                    val isMacJunk = entryName.startsWith("__MACOSX/", ignoreCase = true) || baseName.startsWith("._")
                    if (!entry.isDirectory && !isMacJunk && baseName.endsWith(".json") && baseName !in IGNORED_ZIP_JSON) {
                        val baos = java.io.ByteArrayOutputStream()
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            totalUnpacked += n
                            if (totalUnpacked > MAX_RULE_IMPORT_BYTES) {
                                throw IllegalStateException("Распакованный ZIP превышает лимит ${MAX_RULE_IMPORT_BYTES / (1024 * 1024)} МБ")
                            }
                            baos.write(buf, 0, n)
                        }
                        val content = baos.toByteArray().toString(Charsets.UTF_8)
                        rules.addAll(parseRulesJson(content))
                    }
                    zis.closeEntry()
                }
            }
            if (rules.isEmpty()) {
                throw IllegalStateException("В ZIP не найдены файлы правил (rule.json / rules.json)")
            }
            rules
        } else {
            val text = bytes.toString(Charsets.UTF_8)
            val parsed = parseRulesJson(text)
            if (parsed.isEmpty()) throw IllegalStateException("Файл не содержит правил")
            parsed
        }
    }

    fun parseRulesJson(jsonText: String): List<ParserRule> {
        val trimmed = jsonText.trim()
        if (trimmed.isBlank()) return emptyList()
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            return (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { ParserRule.fromJson(it) }
            }
        }
        val obj = JSONObject(trimmed)
        val arr = obj.optJSONArray("rules")
        if (arr != null) {
            return (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { ParserRule.fromJson(it) }
            }
        }
        return listOf(ParserRule.fromJson(obj))
    }

    fun importRulesIntoDb(rules: List<ParserRule>, db: AppDatabase): RuleImportSummary {
        val current = db.getAllRecords().toMutableList()
        val toUpsert = LinkedHashMap<String, AppRecord>()
        var updated = 0
        var created = 0
        var skipped = 0
        val names = mutableListOf<String>()

        for (rule in rules) {
            val match = current.firstOrNull { rec ->
                rule.targetRecordId.isNotBlank() && rec.id == rule.targetRecordId
            } ?: current.firstOrNull { rec ->
                rule.packageOrModuleId.isNotBlank() &&
                    rec.packageOrModuleId.equals(rule.packageOrModuleId, ignoreCase = true)
            } ?: current.firstOrNull { rec ->
                rule.sourceUrl.isNotBlank() &&
                    rec.sourceUrl.equals(rule.sourceUrl, ignoreCase = true)
            }

            if (match != null) {
                val nextSourceType = rule.sourceType ?: match.sourceType
                val nextSourceUrl = rule.sourceUrl.ifBlank { match.sourceUrl }
                val sourceChanged = nextSourceType != match.sourceType ||
                    nextSourceUrl.trim() != match.sourceUrl.trim()
                val nextForkRepo = if (sourceChanged) {
                    if (nextSourceType == SourceType.GITHUB) {
                        ru.evilraider.upreinst.net.SourceClients.extractGitHubOwnerRepo(nextSourceUrl).orEmpty()
                    } else ""
                } else {
                    match.forkRepo
                }
                val replacePatterns = rule.hasHtmlSelectors() ||
                    rule.assetRegex.isNotBlank() ||
                    rule.sourceType != null
                val replaceModder = rule.sourceType != null || rule.preferModder.isNotBlank()
                val clearCachedLatest = sourceChanged ||
                    ru.evilraider.upreinst.net.FourPdaParser.isPlaceholderVersion(match.latestVersion)
                val merged = match.copy(
                    displayName = rule.displayName.ifBlank { match.displayName },
                    packageOrModuleId = rule.packageOrModuleId.ifBlank { match.packageOrModuleId },
                    sourceType = nextSourceType,
                    entryType = rule.entryType ?: match.entryType,
                    updatePolicy = rule.updatePolicy ?: match.updatePolicy,
                    sourceUrl = nextSourceUrl,
                    backupSourceUrl = rule.backupSourceUrl.ifBlank { match.backupSourceUrl },
                    forkRepo = nextForkRepo,
                    upstreamRepo = rule.upstreamRepo.ifBlank { match.upstreamRepo },
                    assetRegex = if (replacePatterns) rule.assetRegex else match.assetRegex,
                    assetRegex2 = if (replacePatterns) rule.assetRegex2 else match.assetRegex2,
                    assetRegex3 = if (replacePatterns) rule.assetRegex3 else match.assetRegex3,
                    preferredModder = if (replaceModder) rule.preferModder else match.preferredModder,
                    note = rule.note.ifBlank { match.note },
                    customRule = rule,
                    latestVersion = if (clearCachedLatest) "" else match.latestVersion,
                    latestAssetUrl = if (clearCachedLatest) "" else match.latestAssetUrl,
                    latestPostUrl = if (clearCachedLatest) "" else match.latestPostUrl,
                    lastHeadSignature = if (clearCachedLatest) "" else match.lastHeadSignature,
                    hasAutoUpdateReady = if (clearCachedLatest) false else match.hasAutoUpdateReady,
                    pendingAltModVersion = "",
                    pendingAltModUrl = "",
                    pendingAltModAuthor = "",
                    pendingAltModDetectedAtMs = 0L,
                    lastError = "",
                    needsManualReview = false,
                    manualReason = ""
                )
                toUpsert[merged.id] = merged
                val idx = current.indexOfFirst { it.id == match.id }
                if (idx >= 0) current[idx] = merged
                updated++
                names.add(merged.displayName)
            } else if (rule.displayName.isNotBlank() || rule.packageOrModuleId.isNotBlank() || rule.sourceUrl.isNotBlank()) {
                val baseId = rule.targetRecordId.ifBlank {
                    val slug = (rule.packageOrModuleId.ifBlank { rule.displayName })
                        .lowercase()
                        .replace(Regex("[^a-z0-9]+"), "_")
                        .trim('_')
                        .take(32)
                        .ifBlank { java.util.UUID.randomUUID().toString().take(8) }
                    "rule:$slug"
                }
                var newId = baseId
                var suffix = 2
                while (current.any { it.id == newId }) {
                    newId = "${baseId}_${suffix++}"
                }
                val createdRec = AppRecord(
                    id = newId,
                    displayName = rule.displayName.ifBlank { rule.packageOrModuleId.ifBlank { "Rule App" } },
                    packageOrModuleId = rule.packageOrModuleId,
                    entryType = rule.entryType ?: EntryType.APP,
                    sourceType = rule.sourceType ?: SourceType.UNKNOWN,
                    sourceUrl = rule.sourceUrl,
                    backupSourceUrl = rule.backupSourceUrl,
                    upstreamRepo = rule.upstreamRepo,
                    assetRegex = rule.assetRegex,
                    assetRegex2 = rule.assetRegex2,
                    assetRegex3 = rule.assetRegex3,
                    preferredModder = rule.preferModder,
                    updatePolicy = rule.updatePolicy ?: UpdatePolicy.AUTO,
                    note = rule.note,
                    customRule = rule
                )
                toUpsert[createdRec.id] = createdRec
                current.add(createdRec)
                created++
                names.add(createdRec.displayName)
            } else {
                skipped++
            }
        }

        if (toUpsert.isNotEmpty()) db.upsertAll(toUpsert.values.toList())
        return RuleImportSummary(updated, created, skipped, names)
    }

    private fun writeZipEntry(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }
}
