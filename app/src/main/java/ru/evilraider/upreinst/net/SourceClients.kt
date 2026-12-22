package ru.evilraider.upreinst.net

import android.os.Build
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.EntryType
import ru.evilraider.upreinst.data.ParserRule
import ru.evilraider.upreinst.data.RuleEngine
import ru.evilraider.upreinst.data.SourceType
import ru.evilraider.upreinst.util.AppLog
import ru.evilraider.upreinst.util.VersionComparator
import java.io.File
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

data class ReleaseInfo(
    val tag: String,
    val name: String,
    val assetUrl: String = "",
    val assetName: String = "",
    val htmlUrl: String = "",
    val publishedAt: String = ""
)

data class FourPdaCheckResult(
    val foundVersion: String?,
    val downloadUrl: String?,
    val officialVersion: String?,
    val requiresManual: Boolean,
    val message: String
)

object SourceClients {

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /** Shorter timeouts for metadata checks so pull-to-refresh stays responsive. */
    val checkHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(18, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private const val UA = "UpReInst/1.0 (Android)"
    private val WINDOWS_1251: Charset = runCatching { Charset.forName("windows-1251") }.getOrDefault(Charsets.UTF_8)

    fun extractGitHubOwnerRepo(urlOrSlug: String): String? {
        val trimmed = urlOrSlug.trim().removeSuffix("/")
        if (trimmed.isBlank()) return null
        val slugMatch = Regex("""^([A-Za-z0-9_.\-]+)/([A-Za-z0-9_.\-]+)$""").find(trimmed)
        if (slugMatch != null) return "${slugMatch.groupValues[1]}/${slugMatch.groupValues[2]}"
        val urlMatch = Regex("""github\.com/([A-Za-z0-9_.\-]+)/([A-Za-z0-9_.\-]+)""").find(trimmed)
        return urlMatch?.let {
            val repo = it.groupValues[2].removeSuffix(".git")
            "${it.groupValues[1]}/$repo"
        }
    }

    fun fetchGitHubLatestRelease(
        ownerRepo: String,
        entryType: EntryType,
        assetRegex: String,
        githubToken: String = "",
        preferredAbi: String = "auto",
        assetRegexes: List<String> = emptyList()
    ): Result<ReleaseInfo> = runCatching {
        val latestUrl = "https://api.github.com/repos/$ownerRepo/releases/latest"
        val jsonText = executeGet(latestUrl, githubToken = githubToken).getOrElse {
            // Fallback to /releases in case repo only has prereleases
            executeGet("https://api.github.com/repos/$ownerRepo/releases?per_page=5", githubToken = githubToken)
                .getOrThrow()
        }

        val releaseObj = if (jsonText.trimStart().startsWith("[")) {
            val arr = JSONArray(jsonText)
            if (arr.length() == 0) throw IllegalStateException("У $ownerRepo нет релизов")
            arr.getJSONObject(0)
        } else {
            JSONObject(jsonText)
        }

        val tag = releaseObj.optString("tag_name")
        val name = releaseObj.optString("name").ifBlank { tag }
        val htmlUrl = releaseObj.optString("html_url")
        val publishedAt = releaseObj.optString("published_at")
        val assets = releaseObj.optJSONArray("assets") ?: JSONArray()
        val orderedRegexes = assetRegexes.ifEmpty {
            listOf(assetRegex).filter { it.isNotBlank() }
        }
        val picked = pickBestAsset(assets, entryType, orderedRegexes, preferredAbi)
        ReleaseInfo(
            tag = tag,
            name = name,
            assetUrl = picked?.first.orEmpty(),
            assetName = picked?.second.orEmpty(),
            htmlUrl = htmlUrl,
            publishedAt = publishedAt
        )
    }

    private val ARM64_REGEX = Regex("""(?i)(arm64[-_]?v8a|arm64|arm[-_]?v8a?|aarch64|v8a)""")
    private val ARM32_REGEX = Regex("""(?i)(armeabi[-_]?v7a|armeabi|arm[-_]?v7a?|v7a|arm32)""")
    private val X86_64_REGEX = Regex("""(?i)(x86[-_]?64|amd64|(?<![a-z0-9])x64(?![a-z0-9]))""")
    private val X86_32_REGEX = Regex("""(?i)(x86(?![-_]?64)|i[36]86)""")
    private val UNIVERSAL_REGEX = Regex("""(?i)(universal|noarch|fat|all[-_.]?abi|multi)""")

    fun pickBestAsset(
        assets: JSONArray,
        entryType: EntryType,
        assetRegex: String,
        preferredAbi: String = "auto"
    ): Pair<String, String>? = pickBestAsset(
        assets = assets,
        entryType = entryType,
        assetRegexes = listOf(assetRegex).filter { it.isNotBlank() },
        preferredAbi = preferredAbi
    )

    fun pickBestAsset(
        assets: JSONArray,
        entryType: EntryType,
        assetRegexes: List<String>,
        preferredAbi: String = "auto"
    ): Pair<String, String>? {
        val items = mutableListOf<Pair<String, String>>()
        for (i in 0 until assets.length()) {
            val obj = assets.optJSONObject(i) ?: continue
            val name = obj.optString("name")
            val url = obj.optString("browser_download_url")
            if (name.isNotBlank() && url.isNotBlank()) items.add(url to name)
        }
        if (items.isEmpty()) return null

        val wantExt = if (entryType == EntryType.KERNELSU_MODULE) ".zip" else ".apk"
        val extFiltered = items.filter { it.second.endsWith(wantExt, ignoreCase = true) }
            .ifEmpty { items }

        // 1. Ordered user regex filters (priority 1 -> 2 -> 3)
        for (pattern in assetRegexes) {
            if (pattern.isBlank()) continue
            val regex = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull() ?: continue
            val regexMatched = extFiltered.filter { regex.containsMatchIn(it.second) }
            if (regexMatched.isNotEmpty()) {
                return pickByAbiAndRelease(regexMatched, preferredAbi)
            }
        }

        return pickByAbiAndRelease(extFiltered, preferredAbi)
    }

    fun pickByAbiAndRelease(
        candidates: List<Pair<String, String>>,
        preferredAbi: String = "auto",
        deviceAbis: List<String> = runCatching { Build.SUPPORTED_ABIS.toList() }.getOrDefault(listOf("arm64-v8a"))
    ): Pair<String, String> {
        if (candidates.size == 1) return candidates.first()
        val nonDebug = candidates.filterNot { it.second.contains("debug", ignoreCase = true) }
            .ifEmpty { candidates }
        val nonUnsigned = nonDebug.filterNot { it.second.contains("unsigned", ignoreCase = true) }
            .ifEmpty { nonDebug }

        val targetOrder: List<String> = when (preferredAbi.lowercase()) {
            "arm64-v8a", "arm64", "armv8" -> listOf("arm64-v8a", "universal")
            "armeabi-v7a", "armeabi", "armv7" -> listOf("armeabi-v7a", "universal")
            "x86_64", "x64", "amd64" -> listOf("x86_64", "universal")
            "x86" -> listOf("x86", "universal")
            "universal" -> listOf("universal") + deviceAbis
            else -> deviceAbis + listOf("universal")
        }

        fun matchesAbi(name: String, abi: String): Boolean = when (abi.lowercase()) {
            "arm64-v8a", "arm64", "armv8" ->
                ARM64_REGEX.containsMatchIn(name) && !X86_64_REGEX.containsMatchIn(name)
            "armeabi-v7a", "armeabi", "armv7" -> ARM32_REGEX.containsMatchIn(name)
            "x86_64", "x64", "amd64" -> X86_64_REGEX.containsMatchIn(name)
            "x86" -> X86_32_REGEX.containsMatchIn(name)
            "universal" -> UNIVERSAL_REGEX.containsMatchIn(name)
            else -> name.contains(abi, ignoreCase = true)
        }

        fun hasAnyKnownAbi(name: String): Boolean =
            ARM64_REGEX.containsMatchIn(name) ||
                ARM32_REGEX.containsMatchIn(name) ||
                X86_64_REGEX.containsMatchIn(name) ||
                X86_32_REGEX.containsMatchIn(name)

        // 1. Exact/alias match following priority order (e.g., arm64-v8a / armv8 / aarch64)
        for (abi in targetOrder) {
            val hit = nonUnsigned.firstOrNull { matchesAbi(it.second, abi) }
            if (hit != null) return hit
        }

        // 2. Architecture-neutral file (no foreign ABI tag in name)
        val neutral = nonUnsigned.firstOrNull { !hasAnyKnownAbi(it.second) }
        if (neutral != null) return neutral

        // 3. Last resort: prefer release-tagged or first non-debug
        return nonUnsigned.firstOrNull { it.second.contains("release", ignoreCase = true) }
            ?: nonUnsigned.first()
    }

    fun fetchRuStoreVersion(packageName: String): Result<String> = runCatching {
        require(packageName.isNotBlank()) { "Пустой packageName" }
        val webUrl = "https://www.rustore.ru/catalog/app/$packageName"
        val html = executeGet(webUrl).getOrThrow()
        val verMatch = Regex("""\\?"versionName\\?"\s*:\s*\\?"([0-9][0-9A-Za-z.\-_]*)""").find(html)
        val ver = verMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (ver.isBlank()) throw IllegalStateException("RuStore не вернул versionName")
        ver
    }

    fun fetchDirectHeadSignature(url: String): Result<String> = runCatching {
        val req = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", UA)
            .build()
        checkHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val etag = resp.header("ETag").orEmpty()
            val mod = resp.header("Last-Modified").orEmpty()
            val len = resp.header("Content-Length").orEmpty()
            listOf(etag, mod, len).joinToString("|")
        }
    }

    fun resolveKernelSuRepoUrl(url: String): Result<String?> = runCatching {
        val directGh = extractGitHubOwnerRepo(url)
        if (directGh != null) return@runCatching directGh
        if (url.contains("modules.kernelsu.org", ignoreCase = true) &&
            !url.contains("/modules/", ignoreCase = true)
        ) {
            return@runCatching null
        }
        val html = executeGet(url).getOrThrow()
        val ghMatch = Regex("""https?://github\.com/([A-Za-z0-9_.\-]+)/([A-Za-z0-9_.\-]+)""").find(html)
        ghMatch?.let { "${it.groupValues[1]}/${it.groupValues[2].removeSuffix(".git")}" }
    }

    fun checkFourPda(
        record: AppRecord,
        cookie: String,
        officialVersionHint: String?
    ): FourPdaCheckResult {
        val topicUrl = record.effectiveOpenUrl()
        if (topicUrl.isBlank()) {
            return FourPdaCheckResult(null, null, officialVersionHint, true, "Укажи ссылку на тему 4PDA")
        }
        val htmlRes = executeGet(topicUrl, cookie = cookie)
        val html = htmlRes.getOrElse {
            return FourPdaCheckResult(null, null, officialVersionHint, true, "4PDA недоступен: ${it.message}")
        }
        // Check for auth/bot gate
        if (html.contains("recaptcha", ignoreCase = true) ||
            html.contains("cf-challenge", ignoreCase = true) ||
            html.contains("checkcaptcha", ignoreCase = true)
        ) {
            return FourPdaCheckResult(
                null,
                null,
                officialVersionHint,
                true,
                "4PDA требует проверку/вход — открой вручную"
            )
        }

        val rule = record.customRule?.takeIf { it.enabled && it.hasHtmlSelectors() }
        val customParsed = rule?.let { RuleEngine.applyHtmlRule(html, topicUrl, it) }
        if (customParsed?.error != null) {
            return FourPdaCheckResult(null, null, officialVersionHint, true, "Правило: ${customParsed.error}")
        }
        val keywords = record.orderedSearchKeywords()
        var matchedKeyword = ""
        val parsed = if (customParsed != null && (customParsed.version != null || customParsed.downloadUrl != null)) {
            customParsed.version to customParsed.downloadUrl
        } else if (keywords.isNotEmpty()) {
            var hit: Pair<String?, String?> = null to null
            for (kw in keywords) {
                val attempt = parseFourPdaTopicHtml(html, kw)
                if (attempt.first != null || attempt.second != null) {
                    hit = attempt
                    matchedKeyword = kw
                    break
                }
            }
            hit
        } else {
            parseFourPdaTopicHtml(html, "")
        }
        if (parsed.first == null && parsed.second == null) {
            val hint = when {
                cookie.isBlank() -> "Нет куки 4PDA (войди в Настройках)"
                keywords.isNotEmpty() -> "Не найдено по: ${keywords.joinToString(" / ")}"
                else -> "По ключу не найдено"
            }
            return FourPdaCheckResult(null, null, officialVersionHint, true, "4PDA: $hint")
        }

        val foundVer = parsed.first
        val dlUrl = parsed.second
        val isAutoMatch = foundVer != null &&
            dlUrl != null &&
            officialVersionHint != null &&
            VersionComparator.isSameVersion(foundVer, officialVersionHint) &&
            cookie.isNotBlank()
        val kwTag = if (matchedKeyword.isNotBlank() && keywords.size > 1 && matchedKeyword != keywords.first()) {
            " [$matchedKeyword]"
        } else ""

        val msg = when {
            isAutoMatch -> "4PDA$kwTag: мод $foundVer совпадает с офиц. $officialVersionHint"
            foundVer != null && officialVersionHint != null ->
                "4PDA$kwTag: мод $foundVer ≠ офиц. $officialVersionHint — проверь вручную"
            foundVer != null && record.installedVersion.isNotBlank() &&
                VersionComparator.isNewer(foundVer, record.installedVersion) ->
                "4PDA$kwTag: найдена $foundVer (уст. ${record.installedVersion})"
            foundVer != null -> "4PDA$kwTag: найдена $foundVer"
            else -> "4PDA$kwTag: есть ссылка, но версия не распознана"
        }
        return FourPdaCheckResult(
            foundVersion = foundVer,
            downloadUrl = dlUrl,
            officialVersion = officialVersionHint,
            requiresManual = !isAutoMatch,
            message = msg
        )
    }

    fun checkHtmlWithCustomRule(
        url: String,
        rule: ParserRule,
        cookie: String = ""
    ): Result<ru.evilraider.upreinst.data.RuleParseResult> = runCatching {
        val html = executeGet(url, cookie = cookie, charsetOverride = rule.charset).getOrThrow()
        RuleEngine.applyHtmlRule(html, url, rule)
    }

    /**
     * Pure parser function (JVM-testable) for 4PDA topic HTML.
     * Searches around [keyword] for a version string and attachment URL.
     */
    fun parseFourPdaTopicHtml(html: String, keyword: String): Pair<String?, String?> {
        val dlRegex = Regex(
            """((?:https?:)?//4pda\.to/forum/dl/post/\d+/[^"'\s<>]+\.(?:apk|zip))""",
            RegexOption.IGNORE_CASE
        )
        val afterRegion: String
        val aroundRegion: String
        if (keyword.isNotBlank()) {
            val idx = html.indexOf(keyword, ignoreCase = true)
            if (idx >= 0) {
                val end = (idx + 3500).coerceAtMost(html.length)
                val start = (idx - 600).coerceAtLeast(0)
                afterRegion = html.substring(idx, end)
                aroundRegion = html.substring(start, end)
            } else {
                afterRegion = ""
                aroundRegion = ""
            }
        } else {
            afterRegion = html.take(40000)
            aroundRegion = afterRegion
        }
        if (aroundRegion.isBlank()) return null to null

        val rawDl = dlRegex.find(afterRegion)?.groupValues?.getOrNull(1)
            ?: dlRegex.find(aroundRegion)?.groupValues?.getOrNull(1)
        val normalizedDl = rawDl?.let { if (it.startsWith("//")) "https:$it" else it }
        val plain = afterRegion.ifBlank { aroundRegion }
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
        val ver = VersionComparator.extractFirstVersion(
            normalizedDl?.substringAfterLast("/") ?: plain
        ) ?: VersionComparator.extractFirstVersion(plain)
        return ver to normalizedDl
    }

    fun checkTelegramChannel(record: AppRecord): TelegramCheckResult {
        val channel = TelegramChannelParser.extractChannelHandle(record.sourceUrl)
            ?: return TelegramCheckResult(null, "Укажи ссылку на канал t.me/<channel>")
        val terms = TelegramChannelParser.buildQueryTerms(record)
        if (terms.isEmpty()) {
            return TelegramCheckResult(null, "Укажи название или ключевое слово для поиска в TG")
        }

        // First try Telegram's server-side search (?q=...) using top 2 terms, then fall back to recent feed
        val candidateUrls = buildList {
            terms.take(2).forEach { term ->
                add(TelegramChannelParser.buildChannelSearchUrl(channel, term))
            }
            add(TelegramChannelParser.buildChannelSearchUrl(channel, null))
        }.distinct()

        var bestOverall: TelegramPostMatch? = null
        var lastError: String? = null
        var looksPrivate = false
        for (url in candidateUrls) {
            val htmlRes = executeGet(url)
            if (htmlRes.isFailure) {
                lastError = htmlRes.exceptionOrNull()?.message
                continue
            }
            val html = htmlRes.getOrThrow()
            if (html.contains("made our main channel private", ignoreCase = true) ||
                html.contains("channel is private", ignoreCase = true) ||
                html.contains("join the main channel", ignoreCase = true)
            ) {
                looksPrivate = true
            }
            val match = TelegramChannelParser.findBestPost(html, channel, terms)
            if (match != null) {
                if (bestOverall == null) {
                    bestOverall = match
                } else if (match.version.isNotBlank() && bestOverall.version.isNotBlank()) {
                    val vc = VersionComparator.compare(match.version, bestOverall.version)
                    if (vc > 0 || (vc == 0 && match.postId > bestOverall.postId)) bestOverall = match
                } else if (match.postId > bestOverall.postId) {
                    bestOverall = match
                }
            }
        }

        if (bestOverall == null) {
            val hint = when {
                looksPrivate -> "TG: канал переехал в приват — открой вручную"
                lastError != null -> "TG недоступен: $lastError"
                else -> "TG: пост по «${terms.first()}» не найден"
            }
            return TelegramCheckResult(null, hint)
        }
        val verText = bestOverall.version.ifBlank { "без версии" }
        val msg = "TG: найдено $verText (пост #${bestOverall.postId})"
        return TelegramCheckResult(bestOverall, msg)
    }

    fun downloadFile(
        url: String,
        dest: File,
        cookie: String = "",
        githubToken: String = ""
    ): Result<File> = runCatching {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
        if (cookie.isNotBlank() && url.contains("4pda.to", ignoreCase = true)) {
            reqBuilder.header("Cookie", cookie)
        }
        if (githubToken.isNotBlank() && url.contains("github", ignoreCase = true)) {
            reqBuilder.header("Authorization", "Bearer $githubToken")
        }
        http.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Ошибка скачивания HTTP ${resp.code}")
            }
            val body = resp.body ?: throw IllegalStateException("Пустое тело ответа")
            dest.parentFile?.mkdirs()
            dest.outputStream().use { out ->
                body.byteStream().copyTo(out)
            }
        }
        if (dest.length() < 1024L) {
            throw IllegalStateException("Скачанный файл слишком мал (${dest.length()} байт) — возможно, нужна авторизация")
        }
        AppLog.log("Download", "OK ${dest.name} (${dest.length() / 1024} KB)")
        dest
    }

    private fun executeGet(
        url: String,
        cookie: String = "",
        githubToken: String = "",
        charsetOverride: String = ""
    ): Result<String> = runCatching {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
        if (githubToken.isNotBlank() && url.contains("api.github.com", ignoreCase = true)) {
            reqBuilder.header("Authorization", "Bearer $githubToken")
        }
        if (cookie.isNotBlank() && url.contains("4pda.to", ignoreCase = true)) {
            reqBuilder.header("Cookie", cookie)
        }
        checkHttp.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val bytes = resp.body?.bytes() ?: return@use ""
            val isFourPda = url.contains("4pda.to", ignoreCase = true)
            val contentType = resp.header("Content-Type").orEmpty()
            val charset = when {
                charsetOverride.isNotBlank() ->
                    runCatching { Charset.forName(charsetOverride) }.getOrDefault(Charsets.UTF_8)
                isFourPda || contentType.contains("1251", ignoreCase = true) -> WINDOWS_1251
                else -> Charsets.UTF_8
            }
            String(bytes, charset)
        }
    }
}
