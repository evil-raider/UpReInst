package ru.evilraider.upreinst.net

import android.os.Build
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.EntryType
import ru.evilraider.upreinst.data.ParserRule
import ru.evilraider.upreinst.data.RuleEngine
import ru.evilraider.upreinst.data.SettingsStore
import ru.evilraider.upreinst.util.AppLog
import ru.evilraider.upreinst.util.VersionComparator
import java.io.File
import java.io.IOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ReleaseInfo(
    val tag: String,
    val name: String,
    val assetUrl: String = "",
    val assetName: String = "",
    val htmlUrl: String = "",
    val publishedAt: String = ""
)

data class RuStoreAppInfo(
    val appId: Long,
    val versionName: String,
    val versionCode: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    val appName: String = "",
    val directApkUrl: String = ""
)

data class GooglePlayProbeInfo(
    val packageName: String,
    val title: String,
    val updatedAtEpochMs: Long = 0L,
    val updatedLabel: String = ""
)

data class DirectHeadInfo(
    val signature: String,
    val lastModifiedEpochMs: Long = 0L
)

data class FourPdaCheckResult(
    val foundVersion: String?,
    val downloadUrl: String?,
    val officialVersion: String?,
    val requiresManual: Boolean,
    val message: String,
    val matchedAuthor: String = "",
    val postUrl: String? = null,
    val headerCandidates: List<FourPdaCandidate> = emptyList(),
    val recentCandidates: List<FourPdaCandidate> = emptyList(),
    val isNetworkError: Boolean = false
)

object SourceClients {

    private const val MAX_HTML_BYTES = 8 * 1024 * 1024
    private const val MAX_CACHED_4PDA_ENTRIES = 60
    private const val FOUR_PDA_MIN_INTERVAL_MS = 1_100L
    private const val FOUR_PDA_CIRCUIT_BREAKER_MS = 120_000L
    private const val UPSTREAM_COMPARE_CACHE_MS = 30L * 60L * 1000L

    val cachedFourPdaCandidates = java.util.concurrent.ConcurrentHashMap<String, Pair<List<FourPdaCandidate>, List<FourPdaCandidate>>>()

    private val fourPdaThrottleLock = Any()
    @Volatile
    private var lastFourPdaRequestAtMs: Long = 0L
    @Volatile
    private var fourPdaCooldownUntilMs: Long = 0L
    @Volatile
    private var fourPdaConsecutive429: Int = 0

    private val upstreamCompareCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()

    @Volatile
    var proxySettingsProvider: (() -> SettingsStore?)? = null

    private data class Socks5Config(
        val host: String,
        val port: Int,
        val username: String,
        val password: String
    )

    @Volatile
    private var cachedProxyKey: Socks5Config? = null

    @Volatile
    private var cachedProxyHttp: OkHttpClient? = null

    @Volatile
    private var cachedProxyCheckHttp: OkHttpClient? = null

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.MINUTES)
            .followRedirects(true)
            .build()
    }

    /** Shorter timeouts for metadata checks so pull-to-refresh stays responsive. */
    val checkHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(18, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private fun currentSocks5Config(): Socks5Config? {
        val s = proxySettingsProvider?.invoke() ?: return null
        if (!s.isSocks5Active()) return null
        val port = s.socks5Port
        if (port !in 1..65535) return null
        return Socks5Config(s.socks5Host.trim(), port, s.socks5Username, s.socks5Password)
    }

    internal fun urlHostMatches(url: String, domain: String): Boolean {
        val trimmed = url.trim()
        val host = trimmed.toHttpUrlOrNull()?.host?.lowercase()
            ?: runCatching { java.net.URI(trimmed).host }.getOrNull()?.lowercase()
            ?: return false
        val target = domain.lowercase()
        return host == target || host.endsWith(".$target")
    }

    internal fun hasValidFourPdaAuthCookie(cookie: String): Boolean {
        if (cookie.isBlank()) return false
        var memberId = 0L
        var passHash = ""
        for (part in cookie.split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val k = part.substring(0, eq).trim().lowercase()
            val v = part.substring(eq + 1).trim()
            when (k) {
                "member_id" -> memberId = v.toLongOrNull() ?: 0L
                "pass_hash" -> passHash = v
            }
        }
        return memberId > 0L &&
            passHash.isNotBlank() &&
            passHash != "0" &&
            !passHash.equals("deleted", ignoreCase = true)
    }

    private fun isTelegramUrl(url: String): Boolean =
        urlHostMatches(url, "t.me") ||
            urlHostMatches(url, "telegram.me") ||
            urlHostMatches(url, "telegram.org")

    private fun isRetryableNetworkError(err: Throwable?): Boolean {
        if (err == null) return false
        return err is SocketTimeoutException ||
            err is UnknownHostException ||
            err is SocketException ||
            err is javax.net.ssl.SSLException ||
            (err is IOException && run {
                val m = err.message.orEmpty().lowercase()
                m.contains("timeout") || m.contains("timed out") ||
                    m.contains("refused") || m.contains("reset") ||
                    m.contains("failed to connect") || m.contains("unreachable") ||
                    m.contains("broken pipe")
            })
    }

    @Synchronized
    private fun proxyClient(cfg: Socks5Config, forCheck: Boolean): OkHttpClient {
        if (cachedProxyKey != cfg) {
            val oldHttp = cachedProxyHttp
            val oldCheck = cachedProxyCheckHttp
            cachedProxyKey = cfg
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(cfg.host, cfg.port))
            if (cfg.username.isNotBlank()) {
                Authenticator.setDefault(object : Authenticator() {
                    override fun getPasswordAuthentication(): PasswordAuthentication? {
                        if (requestorType == RequestorType.PROXY &&
                            requestingHost.equals(cfg.host, ignoreCase = true) &&
                            requestingPort == cfg.port
                        ) {
                            return PasswordAuthentication(cfg.username, cfg.password.toCharArray())
                        }
                        return null
                    }
                })
            } else {
                Authenticator.setDefault(null)
            }
            cachedProxyHttp = OkHttpClient.Builder()
                .proxy(proxy)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.MINUTES)
                .followRedirects(true)
                .build()
            cachedProxyCheckHttp = OkHttpClient.Builder()
                .proxy(proxy)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .callTimeout(22, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
            runCatching { oldHttp?.connectionPool?.evictAll() }
            runCatching { oldCheck?.connectionPool?.evictAll() }
            AppLog.debug("Proxy", "Configured SOCKS5 ${cfg.host}:${cfg.port} (auth=${cfg.username.isNotBlank()})")
        }
        return if (forCheck) cachedProxyCheckHttp!! else cachedProxyHttp!!
    }

    internal fun <T> executeWithRouting(
        url: String,
        forCheck: Boolean,
        block: (OkHttpClient, Boolean) -> T
    ): T {
        val cfg = currentSocks5Config()
        if (cfg != null && isTelegramUrl(url)) {
            AppLog.debug("Net", "SOCKS5 forced for TG: $url")
            return block(proxyClient(cfg, forCheck), true)
        }
        val directClient = if (forCheck) checkHttp else http
        return try {
            block(directClient, false)
        } catch (e: Exception) {
            if (cfg != null && isRetryableNetworkError(e)) {
                AppLog.warn("Net", "Direct failed (${e.javaClass.simpleName}: ${e.message}) -> retrying via SOCKS5: $url")
                block(proxyClient(cfg, forCheck), true)
            } else {
                throw e
            }
        }
    }

    private const val UA = "UpReInst/1.0 (Android)"
    private val WINDOWS_1251: Charset = runCatching { Charset.forName("windows-1251") }.getOrDefault(Charsets.UTF_8)

    private val GH_SLUG_REGEX = Regex("""^([A-Za-z0-9_.\-]+)/([A-Za-z0-9_.\-]+)$""")
    private val GH_URL_REGEX = Regex("""github\.com/([A-Za-z0-9_.\-]+)/([A-Za-z0-9_.\-]+)""")
    private val RUSTORE_VER_REGEX = Regex("""\\?"versionName\\?"\s*:\s*\\?"([0-9][0-9A-Za-z.\-_]*)""")
    private val FOUR_PDA_DL_REGEX = Regex(
        """((?:https?:)?//4pda\.to/forum/dl/post/\d+/[^"'\s<>?#]+\.(?:apk|zip))(?=["'\s<>?#]|$)""",
        RegexOption.IGNORE_CASE
    )
    private val NON_CONTENT_REGEX = Regex(
        """<(?:head|script|style|svg|noscript)\b[^>]*>[\s\S]*?</(?:head|script|style|svg|noscript)>|<!--[\s\S]*?-->""",
        RegexOption.IGNORE_CASE
    )
    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val WS_REGEX = Regex("\\s+")
    private val PLAY_UPDATED_REGEX = Regex(
        """Updated on(?:<[^>]+>|\s)*([A-Z][a-z]{2,8}\s+\d{1,2},\s+\d{4})""",
        RegexOption.IGNORE_CASE
    )
    private val PLAY_TITLE_REGEX = Regex("""<title[^>]*>(.*?)(?:\s*-\s*Apps on Google Play)?</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val PLAY_DATE_FMTS = listOf(
        DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US),
        DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US)
    )

    fun extractGitHubOwnerRepo(urlOrSlug: String): String? {
        val trimmed = urlOrSlug.trim().removeSuffix("/")
        if (trimmed.isBlank()) return null
        val slugMatch = GH_SLUG_REGEX.find(trimmed)
        if (slugMatch != null) return "${slugMatch.groupValues[1]}/${slugMatch.groupValues[2]}"
        val urlMatch = GH_URL_REGEX.find(trimmed)
        return urlMatch?.let {
            val repo = it.groupValues[2].removeSuffix(".git")
            "${it.groupValues[1]}/$repo"
        }
    }

    private val cachedDefaultBranches = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun fetchGitHubLatestRelease(
        ownerRepo: String,
        entryType: EntryType,
        assetRegex: String,
        githubToken: String = "",
        preferredAbi: String = "auto",
        assetRegexes: List<String> = emptyList(),
        allowTagFallback: Boolean = false
    ): Result<ReleaseInfo> = runCatching {
        val latestUrl = "https://api.github.com/repos/$ownerRepo/releases/latest"
        val jsonText = executeGet(latestUrl, githubToken = githubToken).getOrElse {
            // Fallback to /releases in case repo only has prereleases
            executeGet("https://api.github.com/repos/$ownerRepo/releases?per_page=5", githubToken = githubToken)
                .getOrElse { relErr ->
                    if (!allowTagFallback) throw relErr
                    "[]"
                }
        }

        if (jsonText.trimStart().startsWith("[")) {
            val arr = JSONArray(jsonText)
            if (arr.length() == 0) {
                if (allowTagFallback) {
                    val tagsJson = executeGet(
                        "https://api.github.com/repos/$ownerRepo/tags?per_page=1",
                        githubToken = githubToken
                    ).getOrThrow()
                    val tagsArr = JSONArray(tagsJson)
                    if (tagsArr.length() == 0) throw IllegalStateException("У $ownerRepo нет релизов и тегов")
                    val tagObj = tagsArr.getJSONObject(0)
                    val tagName = tagObj.optString("name").trim()
                    if (tagName.isBlank()) throw IllegalStateException("У $ownerRepo пустой тег")
                    return@runCatching ReleaseInfo(
                        tag = tagName,
                        name = tagName,
                        htmlUrl = "https://github.com/$ownerRepo/releases/tag/$tagName"
                    )
                }
                throw IllegalStateException("У $ownerRepo нет релизов")
            }
        }

        val releaseObj = if (jsonText.trimStart().startsWith("[")) {
            JSONArray(jsonText).getJSONObject(0)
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

    private fun fetchRepoDefaultBranch(ownerRepo: String, githubToken: String): String {
        cachedDefaultBranches[ownerRepo]?.let { return it }
        val json = executeGet("https://api.github.com/repos/$ownerRepo", githubToken = githubToken).getOrThrow()
        val branch = JSONObject(json).optString("default_branch").trim().ifBlank { "main" }
        cachedDefaultBranches[ownerRepo] = branch
        return branch
    }

    /**
     * Checks via GitHub Compare API whether [upstreamTag] is not yet merged into [forkOwnerRepo]'s
     * default branch. Ignores unreleased upstream commits (strictly compares against [upstreamTag])
     * and suppresses old side-branch tags that predate the fork's latest upstream sync point.
     */
    fun isUpstreamTagUnmergedInFork(
        forkOwnerRepo: String,
        upstreamOwnerRepo: String,
        upstreamTag: String,
        upstreamPublishedAt: String = "",
        githubToken: String = ""
    ): Result<Boolean> = runCatching {
        require(forkOwnerRepo.contains("/") && upstreamOwnerRepo.contains("/")) { "Invalid repo slug" }
        require(upstreamTag.isNotBlank()) { "Empty upstreamTag" }
        val cacheKey = "${forkOwnerRepo.lowercase()}|${upstreamOwnerRepo.lowercase()}|${upstreamTag.trim()}"
        val now = System.currentTimeMillis()
        upstreamCompareCache[cacheKey]?.let { (ts, cachedResult) ->
            if ((now - ts) < UPSTREAM_COMPARE_CACHE_MS) {
                return@runCatching cachedResult
            }
        }
        val forkOwner = forkOwnerRepo.substringBefore('/').trim()
        val forkBranch = fetchRepoDefaultBranch(forkOwnerRepo, githubToken)
        val encodedTag = java.net.URLEncoder.encode(upstreamTag.trim(), "UTF-8").replace("+", "%20")
        val tagCompareUrl = "https://api.github.com/repos/$upstreamOwnerRepo/compare/$forkOwner:$forkBranch...$encodedTag"
        val tagCompareJson = executeGet(tagCompareUrl, githubToken = githubToken).getOrThrow()

        val tagObj = JSONObject(tagCompareJson)
        val aheadBy = tagObj.optInt("ahead_by", 0)
        val unmerged = if (aheadBy <= 0) {
            false
        } else {
            // Verify the tag does not predate the fork's latest upstream sync commit (e.g. side-branch release tags)
            val syncDateMs = runCatching {
                val upBranch = fetchRepoDefaultBranch(upstreamOwnerRepo, githubToken)
                val branchCompareUrl = "https://api.github.com/repos/$upstreamOwnerRepo/compare/$forkOwner:$forkBranch...$upBranch"
                val branchCompareJson = executeGet(branchCompareUrl, githubToken = githubToken).getOrThrow()
                extractMergeBaseEpochMs(JSONObject(branchCompareJson))
            }.getOrDefault(0L)
            evaluateTagCompareUnmerged(tagObj, upstreamPublishedAt, syncDateMs)
        }
        upstreamCompareCache[cacheKey] = now to unmerged
        unmerged
    }

    internal fun extractMergeBaseEpochMs(compareObj: JSONObject): Long {
        val dateStr = compareObj.optJSONObject("merge_base_commit")
            ?.optJSONObject("commit")
            ?.let { c ->
                c.optJSONObject("committer")?.optString("date").orEmpty()
                    .ifBlank { c.optJSONObject("author")?.optString("date").orEmpty() }
            }.orEmpty()
        return parseFlexibleIsoDateMs(dateStr)
    }

    internal fun evaluateTagCompareUnmerged(
        tagCompareObj: JSONObject,
        upstreamPublishedAt: String = "",
        forkUpstreamSyncEpochMs: Long = 0L
    ): Boolean {
        val aheadBy = tagCompareObj.optInt("ahead_by", 0)
        if (aheadBy <= 0) return false
        if (forkUpstreamSyncEpochMs <= 0L) return true

        val commitsArr = tagCompareObj.optJSONArray("commits")
        val lastCommitDateStr = if (commitsArr != null && commitsArr.length() > 0) {
            commitsArr.optJSONObject(commitsArr.length() - 1)
                ?.optJSONObject("commit")
                ?.let { c ->
                    c.optJSONObject("committer")?.optString("date").orEmpty()
                        .ifBlank { c.optJSONObject("author")?.optString("date").orEmpty() }
                }.orEmpty()
        } else ""
        val tagEpochMs = parseFlexibleIsoDateMs(lastCommitDateStr)
            .takeIf { it > 0L }
            ?: parseFlexibleIsoDateMs(upstreamPublishedAt)
        // If we know both the fork's upstream sync date and the tag date, require tag > sync date
        return if (tagEpochMs > 0L) tagEpochMs > forkUpstreamSyncEpochMs else true
    }

    data class GitHubTreeRef(
        val ownerRepo: String,
        val branch: String,
        val path: String
    )

    private val GH_TREE_URL_REGEX = Regex(
        """https?://github\.com/([A-Za-z0-9_.\-]+/[A-Za-z0-9_.\-]+)/tree/([^/?#]+)/([^?#]+)""",
        RegexOption.IGNORE_CASE
    )

    fun extractGitHubTreeRef(url: String): GitHubTreeRef? {
        val m = GH_TREE_URL_REGEX.find(url.trim()) ?: return null
        val ownerRepo = m.groupValues[1]
        val branch = m.groupValues[2].trim('/')
        val path = m.groupValues[3].trim('/')
        if (ownerRepo.isBlank() || branch.isBlank() || path.isBlank()) return null
        return GitHubTreeRef(ownerRepo, branch, path)
    }

    fun fetchGitHubDirectoryLatest(
        treeRef: GitHubTreeRef,
        entryType: EntryType,
        assetRegexes: List<String> = emptyList(),
        githubToken: String = "",
        preferredAbi: String = "auto"
    ): Result<ReleaseInfo> = runCatching {
        val encodedPath = treeRef.path.split('/').joinToString("/") {
            java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }
        val encodedBranch = java.net.URLEncoder.encode(treeRef.branch, "UTF-8").replace("+", "%20")
        val apiUrl = "https://api.github.com/repos/${treeRef.ownerRepo}/contents/$encodedPath?ref=$encodedBranch"
        val jsonText = executeGet(apiUrl, githubToken = githubToken).getOrThrow()
        parseGitHubDirectoryContents(jsonText, entryType, assetRegexes, preferredAbi)
            ?: throw IllegalStateException("В папке ${treeRef.path} не найдено подходящих файлов")
    }

    fun parseGitHubDirectoryContents(
        jsonText: String,
        entryType: EntryType,
        assetRegexes: List<String> = emptyList(),
        preferredAbi: String = "auto"
    ): ReleaseInfo? {
        val arr = JSONArray(jsonText.trim())
        val items = mutableListOf<Triple<String, String, String>>() // downloadUrl, name, htmlUrl
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (!obj.optString("type").equals("file", ignoreCase = true)) continue
            val name = obj.optString("name").trim()
            val dlUrl = obj.optString("download_url").trim()
            val htmlUrl = obj.optString("html_url").trim()
            if (name.isNotBlank() && dlUrl.isNotBlank()) {
                items.add(Triple(dlUrl, name, htmlUrl))
            }
        }
        if (items.isEmpty()) return null

        val extFiltered = if (entryType == EntryType.KERNELSU_MODULE) {
            items.filter { it.second.endsWith(".zip", ignoreCase = true) }
        } else {
            items.filter {
                it.second.endsWith(".apk", ignoreCase = true) ||
                    it.second.endsWith(".apks", ignoreCase = true)
            }
        }
        if (extFiltered.isEmpty()) return null

        val activePatterns = assetRegexes.filter { it.isNotBlank() }
        val filtered = if (activePatterns.isNotEmpty()) {
            var matched: List<Triple<String, String, String>> = emptyList()
            for (pat in activePatterns) {
                val hits = extFiltered.filter { RuleEngine.matchesPattern(it.second, pat) }
                if (hits.isNotEmpty()) {
                    matched = hits
                    break
                }
            }
            if (matched.isEmpty()) return null
            matched
        } else {
            extFiltered
        }

        val withVer = filtered.map { item ->
            item to VersionComparator.extractFirstVersion(item.second).orEmpty()
        }
        val bestVer = withVer.map { it.second }.filter { it.isNotBlank() }
            .maxWithOrNull { a, b -> VersionComparator.compare(a, b) }
            .orEmpty()
        val bestGroup = if (bestVer.isNotBlank()) {
            withVer.filter { VersionComparator.isSameVersion(it.second, bestVer) }.map { it.first }
        } else {
            filtered
        }
        val pickedPair = pickByAbiAndRelease(bestGroup.map { it.first to it.second }, preferredAbi)
        val pickedTriple = bestGroup.first { it.first == pickedPair.first && it.second == pickedPair.second }
        return ReleaseInfo(
            tag = bestVer.ifBlank { pickedTriple.second },
            name = pickedTriple.second,
            assetUrl = pickedTriple.first,
            assetName = pickedTriple.second,
            htmlUrl = pickedTriple.third
        )
    }

    private val ARM64_REGEX = Regex("""(?i)(arm64[-_]?v8a|arm64|arm[-_]?v8a?|aarch64|v8a)""")
    private val ARM32_REGEX = Regex("""(?i)(armeabi[-_]?v7a|armeabi|arm[-_]?v7a?|v7a|arm32)""")
    private val X86_64_REGEX = Regex("""(?i)(x86[-_]?64|amd64|(?<![a-z0-9])x64(?![a-z0-9]))""")
    private val X86_32_REGEX = Regex("""(?i)(x86(?![-_]?64)|i[36]86)""")
    private val UNIVERSAL_REGEX = Regex("""(?i)(universal|noarch|fat|all[-_.]?abi|multi)""")
    private val SPOOF_REGEX = Regex("""(?i)(?:^|[-_.\s])spoof(?:ed)?(?:$|[-_.\s])""")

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

        val extFiltered = if (entryType == EntryType.KERNELSU_MODULE) {
            items.filter { it.second.endsWith(".zip", ignoreCase = true) }
        } else {
            items.filter {
                it.second.endsWith(".apk", ignoreCase = true) ||
                    it.second.endsWith(".apks", ignoreCase = true)
            }
        }.ifEmpty { items }

        // 1. Ordered user search/regex filters (priority 1 -> 2 -> 3), regex with literal fallback
        val activePatterns = assetRegexes.filter { it.isNotBlank() }
        if (activePatterns.isNotEmpty()) {
            for (pattern in activePatterns) {
                val regexMatched = extFiltered.filter { RuleEngine.matchesPattern(it.second, pattern) }
                if (regexMatched.isNotEmpty()) {
                    return pickByAbiAndRelease(regexMatched, preferredAbi)
                }
            }
            // User explicitly restricted assets via regex/keyword — do not silently download a wrong variant.
            return null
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
        val nonSpoofed = nonUnsigned.filterNot { SPOOF_REGEX.containsMatchIn(it.second) }
            .ifEmpty { nonUnsigned }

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
            val hit = nonSpoofed.firstOrNull { matchesAbi(it.second, abi) }
            if (hit != null) return hit
        }

        // 2. Architecture-neutral file (no foreign ABI tag in name)
        val neutral = nonSpoofed.firstOrNull { !hasAnyKnownAbi(it.second) }
        if (neutral != null) return neutral

        // 3. Last resort: prefer release-tagged or first non-debug
        return nonSpoofed.firstOrNull { it.second.contains("release", ignoreCase = true) }
            ?: nonSpoofed.first()
    }

    private const val RUSTORE_VER_CODE = "1118004"

    private fun isRetryableRuStoreError(err: Throwable?): Boolean {
        if (err == null) return false
        if (isRetryableNetworkError(err)) return true
        val msg = err.message.orEmpty()
        return msg.contains("HTTP 429") ||
            msg.contains("HTTP 500") ||
            msg.contains("HTTP 502") ||
            msg.contains("HTTP 503") ||
            msg.contains("HTTP 504")
    }

    private fun <T> withTransientRetries(
        tag: String,
        maxAttempts: Int = 3,
        delaysMs: LongArray = longArrayOf(800L, 2000L),
        block: () -> T
    ): T {
        var lastErr: Exception? = null
        for (attempt in 1..maxAttempts) {
            try {
                return block()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            } catch (e: Exception) {
                lastErr = e
                if (attempt < maxAttempts && isRetryableRuStoreError(e)) {
                    val waitMs = delaysMs.getOrElse(attempt - 1) { delaysMs.last() }
                    AppLog.debug(tag, "Attempt $attempt/$maxAttempts failed (${e.message}), retrying in ${waitMs}ms")
                    try {
                        Thread.sleep(waitMs)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw ie
                    }
                } else {
                    throw e
                }
            }
        }
        throw (lastErr ?: IllegalStateException("Неизвестная ошибка"))
    }

    private val RUSTORE_SELF_APK_REGEX = Regex(
        """https://static\.rustore\.ru/rustore-releases/stable/RuStore-mobile-([0-9][0-9A-Za-z.\-_]*)\.apk""",
        RegexOption.IGNORE_CASE
    )

    fun parseRuStoreInstructionHtml(html: String): RuStoreAppInfo? {
        val m = RUSTORE_SELF_APK_REGEX.find(html) ?: return null
        return RuStoreAppInfo(
            appId = -1L,
            versionName = m.groupValues[1],
            appName = "RuStore",
            directApkUrl = m.value
        )
    }

    fun fetchRuStoreInfo(packageName: String): Result<RuStoreAppInfo> = runCatching {
        require(packageName.isNotBlank()) { "Пустой packageName" }
        if (packageName.equals("ru.vk.store", ignoreCase = true)) {
            val html = withTransientRetries("RuStore") {
                executeGet("https://www.rustore.ru/instruction").getOrThrow()
            }
            return@runCatching parseRuStoreInstructionHtml(html)
                ?: throw IllegalStateException("RuStore: не найден официальный APK на странице instruction")
        }
        val apiRes = runCatching {
            withTransientRetries("RuStore") {
                val apiUrl = "https://backapi.rustore.ru/applicationData/overallInfo/$packageName"
                val jsonText = executeGet(apiUrl).getOrThrow()
                parseRuStoreOverallInfo(jsonText).getOrThrow()
            }
        }
        if (apiRes.isSuccess) return@runCatching apiRes.getOrThrow()
        val apiErr = apiRes.exceptionOrNull()
        if (apiErr?.message.orEmpty().contains("HTTP 404")) {
            throw apiErr!!
        }

        // Fallback to public HTML page version + appId scrape when backapi is unavailable
        val webUrl = "https://www.rustore.ru/catalog/app/$packageName"
        val html = withTransientRetries("RuStore") { executeGet(webUrl).getOrThrow() }
        parseRuStoreCatalogHtml(html, packageName)
            ?: throw (apiErr ?: IllegalStateException("RuStore не вернул versionName"))
    }

    fun parseRuStoreCatalogHtml(html: String, packageName: String = ""): RuStoreAppInfo? {
        if (packageName.isNotBlank() && !html.contains(packageName, ignoreCase = true)) {
            return null
        }
        val ver = RUSTORE_VER_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (ver.isBlank()) return null
        val appIdRegex = Regex("""\\?"appId\\?"\s*:\s*(\d+)""")
        val appId = if (packageName.isNotBlank()) {
            var bestId = 0L
            var bestDist = Int.MAX_VALUE
            var searchFrom = 0
            while (searchFrom < html.length) {
                val pkgIdx = html.indexOf(packageName, searchFrom, ignoreCase = true)
                if (pkgIdx < 0) break
                val start = (pkgIdx - 600).coerceAtLeast(0)
                val end = (pkgIdx + 600).coerceAtMost(html.length)
                val localPkgIdx = pkgIdx - start
                val candidate = appIdRegex.findAll(html.substring(start, end))
                    .minByOrNull { kotlin.math.abs(it.range.first - localPkgIdx) }
                if (candidate != null) {
                    val idVal = candidate.groupValues[1].toLongOrNull() ?: 0L
                    val dist = kotlin.math.abs(candidate.range.first - localPkgIdx)
                    if (idVal > 0L && dist < bestDist) {
                        bestDist = dist
                        bestId = idVal
                    }
                }
                searchFrom = pkgIdx + packageName.length
            }
            if (bestId > 0L) {
                bestId
            } else {
                // Fallback skipping known RuStore banner appId (537791) unless querying RuStore itself
                appIdRegex.findAll(html)
                    .mapNotNull { it.groupValues[1].toLongOrNull() }
                    .firstOrNull { it > 0L && (packageName.equals("ru.vk.store", true) || it != 537791L) }
                    ?: 0L
            }
        } else {
            appIdRegex.find(html)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        }
        return RuStoreAppInfo(appId = appId, versionName = ver)
    }

    fun parseRuStoreOverallInfo(jsonText: String): Result<RuStoreAppInfo> = runCatching {
        val root = JSONObject(jsonText)
        val body = root.optJSONObject("body")
            ?: throw IllegalStateException("RuStore: пустой ответ body")
        val appId = body.optLong("appId", 0L)
        val verName = body.optString("versionName").trim()
        val verCode = body.optLong("versionCode", 0L)
        val appName = body.optString("appName").trim()
        val rawUpdated = body.optString("updatedAt").ifBlank { body.optString("appVerUpdatedAt") }
        val updatedMs = parseFlexibleIsoDateMs(rawUpdated)
        if (verName.isBlank()) throw IllegalStateException("RuStore: нет versionName")
        RuStoreAppInfo(
            appId = appId,
            versionName = verName,
            versionCode = verCode,
            updatedAtEpochMs = updatedMs,
            appName = appName
        )
    }

    fun fetchRuStoreDownloadUrl(appId: Long, withoutSplits: Boolean = false): Result<String> = runCatching {
        require(appId > 0L) { "RuStore: не найден appId" }
        val sdkInt = runCatching { Build.VERSION.SDK_INT }.getOrDefault(34)
        val abis = runCatching { Build.SUPPORTED_ABIS.toList() }
            .getOrDefault(listOf("arm64-v8a", "armeabi-v7a"))
            .ifEmpty { listOf("arm64-v8a") }
        val v2Payload = JSONObject().apply {
            put("appId", appId)
            put("firstInstall", true)
            put("sdkVersion", sdkInt)
            put("screenDensity", 480)
            put("withoutSplits", withoutSplits)
            put("supportedAbis", JSONArray(abis))
        }.toString()
        val v2Res = runCatching {
            withTransientRetries("RuStore") {
                requestRuStoreDownloadLink(
                    url = "https://backapi.rustore.ru/applicationData/v2/download-link",
                    payload = v2Payload,
                    appId = appId
                )
            }
        }
        if (v2Res.isSuccess) return@runCatching v2Res.getOrThrow()

        // Fallback to v1 download-link (returns single plain APK without splits)
        val v1Payload = JSONObject().apply {
            put("appId", appId)
            put("firstInstall", true)
        }.toString()
        withTransientRetries("RuStore") {
            requestRuStoreDownloadLink(
                url = "https://backapi.rustore.ru/applicationData/download-link",
                payload = v1Payload,
                appId = appId
            )
        }
    }

    fun fetchRuStoreSingleApkFallbackUrl(appId: Long): Result<String> =
        fetchRuStoreDownloadUrl(appId, withoutSplits = true)

    internal fun parseRuStoreDownloadUrlsResponse(bodyStr: String): String {
        val body = JSONObject(bodyStr).optJSONObject("body")
            ?: throw IllegalStateException("RuStore download-link: пустой body")
        val urls = body.optJSONArray("downloadUrls")
        val allUrls = mutableListOf<String>()
        if (urls != null) {
            for (i in 0 until urls.length()) {
                val u = urls.optJSONObject(i)?.optString("url").orEmpty().trim()
                if (u.isNotBlank()) allUrls.add(u)
            }
        }
        if (allUrls.isNotEmpty()) return allUrls.distinct().joinToString("\n")
        val direct = body.optString("apkUrl").trim()
        if (direct.isBlank()) throw IllegalStateException("RuStore не вернул ссылку (возможно, платное приложение)")
        return direct
    }

    private fun requestRuStoreDownloadLink(url: String, payload: String, appId: Long): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("ruStoreVerCode", RUSTORE_VER_CODE)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return executeWithRouting(url, forCheck = true) { client, viaProxy ->
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val snippet = bodyStr.replace(WS_REGEX, " ").take(160)
                    AppLog.debug("RuStore", "download-link appId=$appId HTTP ${resp.code} proxy=$viaProxy body=$snippet")
                    throw IllegalStateException("RuStore download-link HTTP ${resp.code}")
                }
                val result = parseRuStoreDownloadUrlsResponse(bodyStr)
                val partCount = result.lines().count { it.isNotBlank() }
                AppLog.debug("RuStore", "download-link OK appId=$appId parts=$partCount proxy=$viaProxy")
                result
            }
        }
    }

    fun fetchRuStoreVersion(packageName: String): Result<String> =
        fetchRuStoreInfo(packageName).map { it.versionName }

    fun probeGooglePlay(packageName: String): Result<GooglePlayProbeInfo> = runCatching {
        val pkg = packageName.trim()
        require(pkg.isNotBlank()) { "Пустой packageName" }
        val url = "https://play.google.com/store/apps/details?id=$pkg&hl=en"
        val html = executeGet(url).getOrThrow()
        parseGooglePlayProbeHtml(pkg, html)
    }

    fun parseGooglePlayProbeHtml(packageName: String, html: String): GooglePlayProbeInfo {
        val rawTitle = PLAY_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1).orEmpty()
        val cleanTitle = rawTitle.replace(HTML_TAG_REGEX, "")
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace(WS_REGEX, " ")
            .trim()
            .ifBlank { packageName }
        val dateLabel = PLAY_UPDATED_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val updatedMs = parsePlayDateMs(dateLabel)
        return GooglePlayProbeInfo(
            packageName = packageName,
            title = cleanTitle,
            updatedAtEpochMs = updatedMs,
            updatedLabel = dateLabel
        )
    }

    fun fetchDirectHeadInfo(url: String): Result<DirectHeadInfo> = runCatching {
        val req = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", UA)
            .build()
        executeWithRouting(url, forCheck = true) { client, _ ->
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val etag = resp.header("ETag").orEmpty()
                val mod = resp.header("Last-Modified").orEmpty()
                val len = resp.header("Content-Length").orEmpty()
                val modMs = if (mod.isNotBlank()) {
                    runCatching { ZonedDateTime.parse(mod, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
                        .getOrDefault(0L)
                } else 0L
                DirectHeadInfo(
                    signature = listOf(etag, mod, len).joinToString("|"),
                    lastModifiedEpochMs = modMs
                )
            }
        }
    }

    fun fetchDirectHeadSignature(url: String): Result<String> =
        fetchDirectHeadInfo(url).map { it.signature }

    private fun parsePlayDateMs(label: String): Long {
        if (label.isBlank()) return 0L
        val normalized = label.replace(WS_REGEX, " ").trim()
        for (fmt in PLAY_DATE_FMTS) {
            val ms = runCatching {
                LocalDate.parse(normalized, fmt).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
            }.getOrNull()
            if (ms != null) return ms
        }
        return 0L
    }

    private fun parseFlexibleIsoDateMs(raw: String): Long {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return 0L
        runCatching { Instant.parse(trimmed).toEpochMilli() }.getOrNull()?.let { return it }
        runCatching { ZonedDateTime.parse(trimmed).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
        return 0L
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
        val ghMatch = GH_URL_REGEX.find(html)
        ghMatch?.let { "${it.groupValues[1]}/${it.groupValues[2].removeSuffix(".git")}" }
    }

    fun resolveFourPdaCandidateDownload(
        candidate: FourPdaCandidate,
        cookie: String,
        preferredAbi: String = "auto",
        patterns: List<String> = emptyList(),
        expectedPackage: String = ""
    ): Result<String> = runCatching {
        if (candidate.downloadUrl.isNotBlank()) return@runCatching candidate.downloadUrl
        val url = candidate.postUrl.trim()
        require(url.isNotBlank()) { "У кандидата нет ссылки на пост" }
        val html = executeGet(url, cookie = cookie).getOrThrow()
        val (_, dl) = FourPdaParser.extractBestAttachmentFromPostHtml(
            html = html,
            targetPostId = candidate.postId,
            patterns = patterns,
            preferredAbi = preferredAbi,
            deviceSdk = runCatching { Build.VERSION.SDK_INT }.getOrDefault(34),
            expectedPackage = expectedPackage
        )
        dl ?: throw IllegalStateException("В посте нет прямой ссылки на APK/ZIP")
    }

    fun checkFourPda(
        record: AppRecord,
        cookie: String,
        officialVersionHint: String? = null,
        preferredAbi: String = "auto"
    ): FourPdaCheckResult {
        val rawUrl = record.effectiveOpenUrl()
        if (rawUrl.isBlank()) {
            return FourPdaCheckResult(null, null, officialVersionHint, true, "Укажи ссылку на тему 4PDA")
        }
        val topicId = FourPdaParser.extractTopicId(rawUrl).orEmpty()
        val topicUrl = if (topicId.isNotBlank()) FourPdaParser.normalizeTopicUrl(rawUrl) else rawUrl
        val htmlRes = executeGet(topicUrl, cookie = cookie)
        val html = htmlRes.getOrElse {
            return FourPdaCheckResult(null, null, officialVersionHint, true, "4PDA недоступен: ${it.message}", isNetworkError = true)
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

        val rule = record.customRule?.takeIf { it.enabled }
        val customHtmlRule = rule?.takeIf { it.hasHtmlSelectors() }
        if (customHtmlRule != null) {
            val customParsed = RuleEngine.applyHtmlRule(html, topicUrl, customHtmlRule)
            if (customParsed.error == null && (customParsed.version != null || customParsed.downloadUrl != null)) {
                val foundVer = customParsed.version
                val dlUrl = customParsed.downloadUrl
                val isAutoReady = foundVer != null &&
                    dlUrl != null &&
                    cookie.isNotBlank() &&
                    (officialVersionHint == null || VersionComparator.isSameVersion(foundVer, officialVersionHint))
                val msg = when {
                    foundVer != null && record.installedVersion.isNotBlank() &&
                        VersionComparator.isNewer(foundVer, record.installedVersion) ->
                        "4PDA [правило]: найдена $foundVer (уст. ${record.installedVersion})"
                    foundVer != null -> "4PDA [правило]: найдена $foundVer"
                    else -> "4PDA [правило]: есть ссылка, версия не распознана"
                }
                return FourPdaCheckResult(
                    foundVersion = foundVer,
                    downloadUrl = dlUrl,
                    officialVersion = officialVersionHint,
                    requiresManual = !isAutoReady,
                    message = msg,
                    postUrl = customParsed.postUrl
                )
            }
        }

        val deviceSdk = runCatching { Build.VERSION.SDK_INT }.getOrDefault(34)
        val keywords = record.orderedSearchPatterns()
        val preferredModder = record.preferredModder.ifBlank { rule?.preferModder.orEmpty() }
        val spoilerHint = rule?.spoilerHint.orEmpty()
        val requireModKw = rule?.requireModKeywords ?: true
        val maxTailPages = (rule?.scanLastPages ?: 7).coerceIn(1, 10)

        // Stage 1: Parse header (prioritizing «Модификации» spoiler over «Прошлые версии»)
        val headerAll = FourPdaParser.parseHeaderCandidates(
            topicHtml = html,
            topicId = topicId,
            patterns = keywords,
            preferredAbi = preferredAbi,
            preferredModder = preferredModder,
            installedVersion = record.installedVersion,
            spoilerHint = spoilerHint,
            requireModKeywords = requireModKw,
            deviceSdk = deviceSdk,
            expectedPackage = record.packageOrModuleId
        )
        val (topHeaderPreview, _) = FourPdaParser.selectTopCandidates(headerAll, emptyList(), maxHeader = 5, maxRecent = 0)
        val headerBest = topHeaderPreview.firstOrNull()
        val headerHasStrongNewer = headerBest != null &&
            headerBest.score >= 50 &&
            headerBest.matchedPattern &&
            headerBest.version.isNotBlank() &&
            (record.installedVersion.isBlank() || VersionComparator.isNewer(headerBest.version, record.installedVersion))

        // Stage 2: Scan tail pages backwards (up to 7 pages by default, or 1 page if header already has a fresh match)
        val totalPages = FourPdaParser.extractTotalPages(html)
        val headerPostId = FourPdaParser.extractHeaderPostId(html)
        val recentAll = mutableListOf<FourPdaCandidate>()
        if (topicId.isNotBlank()) {
            val pagesToScan = if (headerHasStrongNewer) 1 else maxTailPages.coerceAtMost(totalPages)
            val lowestPage = (totalPages - pagesToScan + 1).coerceAtLeast(1)
            AppLog.debug("4PDA", "${record.displayName}: tid=$topicId totalPages=$totalPages scanning=$totalPages..$lowestPage (headerStrong=$headerHasStrongNewer)")
            for (pageNum in totalPages downTo lowestPage) {
                if (isFourPdaCircuitBroken()) {
                    AppLog.debug("4PDA", "${record.displayName}: stopping tail scan due to 4PDA 429 cooldown")
                    break
                }
                val pageHtml = if (pageNum == 1) {
                    html
                } else {
                    val pUrl = FourPdaParser.buildTopicPageUrl(topicId, pageNum)
                    val pageRes = executeGet(pUrl, cookie = cookie)
                    pageRes.onFailure { err ->
                        AppLog.debug("4PDA", "Page $pageNum fetch failed: ${err.message}")
                    }
                    pageRes.getOrNull() ?: continue
                }
                val pageCands = FourPdaParser.parsePagePostsCandidates(
                    pageHtml = pageHtml,
                    topicId = topicId,
                    patterns = keywords,
                    preferredAbi = preferredAbi,
                    preferredModder = preferredModder,
                    installedVersion = record.installedVersion,
                    requireModKeywords = requireModKw,
                    deviceSdk = deviceSdk,
                    expectedPackage = record.packageOrModuleId,
                    headerPostId = headerPostId
                )
                AppLog.debug("4PDA", "${record.displayName}: page $pageNum -> ${pageCands.size} attachment candidates")
                recentAll.addAll(pageCands)
                val foundFreshStrong = pageCands.any { c ->
                    c.score >= 50 && c.matchedPattern && c.version.isNotBlank() &&
                        (record.installedVersion.isBlank() || VersionComparator.isNewer(c.version, record.installedVersion))
                }
                if (foundFreshStrong) {
                    AppLog.debug("4PDA", "${record.displayName}: stopping tail scan early at page $pageNum (found strong newer)")
                    break
                }
            }
        } else {
            recentAll.addAll(
                FourPdaParser.parsePagePostsCandidates(
                    pageHtml = html,
                    topicId = "",
                    patterns = keywords,
                    preferredAbi = preferredAbi,
                    preferredModder = preferredModder,
                    installedVersion = record.installedVersion,
                    requireModKeywords = requireModKw,
                    deviceSdk = deviceSdk,
                    expectedPackage = record.packageOrModuleId,
                    headerPostId = headerPostId
                )
            )
        }

        val (rawTopHeader, topRecent) = FourPdaParser.selectTopCandidates(headerAll, recentAll, maxHeader = 5, maxRecent = 5)
        // Pre-resolve up to 2 matched versionless header `findpost` links (updatable mod posts like 2GIS «Мод5»)
        // so their real version, attachment filename, and author compete fairly against tail-page posts.
        var preResolvedCount = 0
        val topHeader = if (cookie.isNotBlank() && keywords.isNotEmpty()) {
            rawTopHeader.map { c ->
                if (preResolvedCount < 2 &&
                    !isFourPdaCircuitBroken() &&
                    c.matchedPattern &&
                    c.version.isBlank() &&
                    c.downloadUrl.isBlank() &&
                    c.postUrl.isNotBlank()
                ) {
                    preResolvedCount++
                    val postHtml = executeGet(c.postUrl, cookie = cookie).getOrNull()
                    if (postHtml != null) {
                        val (pVer, pDl) = FourPdaParser.extractBestAttachmentFromPostHtml(
                            html = postHtml,
                            targetPostId = c.postId,
                            patterns = keywords,
                            preferredAbi = preferredAbi,
                            deviceSdk = deviceSdk,
                            expectedPackage = record.packageOrModuleId
                        )
                        val pAuthor = c.author.ifBlank { FourPdaParser.extractPostAuthor(postHtml, c.postId) }
                        val pFile = pDl?.let { FourPdaParser.decodeFileName(it.substringAfterLast('/')) }.orEmpty()
                        val (newScore, newMatched) = FourPdaParser.scoreCandidate(
                            text = c.title,
                            fileName = pFile,
                            author = pAuthor,
                            origin = c.origin,
                            version = pVer.orEmpty(),
                            patterns = keywords,
                            preferredAbi = preferredAbi,
                            preferredModder = preferredModder,
                            installedVersion = record.installedVersion,
                            requireModKeywords = requireModKw,
                            deviceSdk = deviceSdk,
                            expectedPackage = record.packageOrModuleId
                        )
                        c.copy(
                            version = pVer.orEmpty(),
                            downloadUrl = pDl.orEmpty(),
                            author = pAuthor,
                            score = maxOf(c.score, newScore),
                            matchedPattern = c.matchedPattern || newMatched
                        )
                    } else c
                } else c
            }
        } else rawTopHeader

        if (cachedFourPdaCandidates.size >= MAX_CACHED_4PDA_ENTRIES) {
            cachedFourPdaCandidates.keys.firstOrNull()?.let { cachedFourPdaCandidates.remove(it) }
        }
        cachedFourPdaCandidates[record.id] = topHeader to topRecent

        val eligible = (topHeader + topRecent)
            .filter { (keywords.isEmpty() || it.matchedPattern) && it.score >= -100 }
        val newerEligible = if (record.installedVersion.isNotBlank()) {
            eligible.filter {
                it.version.isNotBlank() &&
                    !FourPdaParser.isPlaceholderVersion(it.version) &&
                    VersionComparator.isNewer(it.version, record.installedVersion)
            }
        } else emptyList()
        val best = (newerEligible.ifEmpty { eligible.filter { it.score >= 0 } })
            .minWithOrNull(FourPdaParser.candidateDescComparator)

        if (best == null) {
            val hint = when {
                cookie.isBlank() -> "Нет куки 4PDA (войди в Настройках)"
                keywords.isNotEmpty() -> "Не найдено по: ${keywords.joinToString(" / ")} (выбери кандидата)"
                topHeader.isNotEmpty() || topRecent.isNotEmpty() -> "Найдено ${topHeader.size + topRecent.size} кандидатов — выбери вручную"
                else -> "Моды не найдены (проверено до $maxTailPages стр.)"
            }
            return FourPdaCheckResult(
                foundVersion = null,
                downloadUrl = null,
                officialVersion = officialVersionHint,
                requiresManual = true,
                message = "4PDA: $hint",
                headerCandidates = topHeader,
                recentCandidates = topRecent
            )
        }

        // Stage 3: If best candidate came from header `findpost`, resolve the real .apk/.zip link from that post
        var foundVer = best.version.takeIf { it.isNotBlank() && !FourPdaParser.isPlaceholderVersion(it) }
        var dlUrl = best.downloadUrl.ifBlank { null }
        if (dlUrl == null && best.postUrl.isNotBlank() && cookie.isNotBlank()) {
            AppLog.debug("4PDA", "${record.displayName}: resolving findpost ${best.postUrl}")
            executeGet(best.postUrl, cookie = cookie).onSuccess { postHtml ->
                val (pVer, pDl) = FourPdaParser.extractBestAttachmentFromPostHtml(
                    html = postHtml,
                    targetPostId = best.postId,
                    patterns = keywords,
                    preferredAbi = preferredAbi,
                    deviceSdk = deviceSdk,
                    expectedPackage = record.packageOrModuleId
                )
                if (pDl != null) dlUrl = pDl
                if (foundVer == null && pVer != null) foundVer = pVer
                AppLog.debug(
                    "4PDA",
                    "${record.displayName}: findpost p=${best.postId} -> dlFound=${pDl != null} ver=${pVer ?: "-"}"
                )
            }.onFailure { err ->
                AppLog.debug("4PDA", "${record.displayName}: findpost resolve failed: ${err.message}")
            }
        }

        val isAutoReady = foundVer != null &&
            dlUrl != null &&
            cookie.isNotBlank() &&
            best.score >= 45 &&
            (officialVersionHint == null || VersionComparator.isSameVersion(foundVer, officialVersionHint))
        val authorTag = if (best.author.isNotBlank()) " [${best.author}]" else ""
        val originTag = when (best.origin) {
            CandidateOrigin.HEADER_MOD -> "шапка/моды"
            CandidateOrigin.RECENT_POST -> "пост"
            else -> "шапка"
        }
        val msg = when {
            foundVer != null && record.installedVersion.isNotBlank() &&
                VersionComparator.isNewer(foundVer, record.installedVersion) ->
                "4PDA ($originTag$authorTag): $foundVer (уст. ${record.installedVersion})"
            foundVer != null -> "4PDA ($originTag$authorTag): $foundVer"
            dlUrl != null -> "4PDA ($originTag$authorTag): есть файл"
            else -> "4PDA ($originTag$authorTag): пост найден, выбери/открой вручную"
        }
        return FourPdaCheckResult(
            foundVersion = foundVer,
            downloadUrl = dlUrl,
            officialVersion = officialVersionHint,
            requiresManual = !isAutoReady,
            message = msg,
            matchedAuthor = best.author,
            postUrl = best.postUrl.ifBlank { null },
            headerCandidates = topHeader,
            recentCandidates = topRecent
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
     * Searches around [keyword] (regex with literal fallback) for a version string and attachment URL.
     */
    fun parseFourPdaTopicHtml(html: String, keyword: String): Pair<String?, String?> {
        val cleanHtml = html.replace(NON_CONTENT_REGEX, " ")
        val afterRegion: String
        val aroundRegion: String
        if (keyword.isNotBlank()) {
            val idx = RuleEngine.findPatternIndex(cleanHtml, keyword)
            if (idx >= 0) {
                val end = (idx + 3500).coerceAtMost(cleanHtml.length)
                val start = (idx - 600).coerceAtLeast(0)
                afterRegion = cleanHtml.substring(idx, end)
                aroundRegion = cleanHtml.substring(start, end)
            } else {
                afterRegion = ""
                aroundRegion = ""
            }
        } else {
            afterRegion = cleanHtml.take(40000)
            aroundRegion = afterRegion
        }
        if (aroundRegion.isBlank()) return null to null

        val rawDl = FOUR_PDA_DL_REGEX.find(afterRegion)?.groupValues?.getOrNull(1)
            ?: FOUR_PDA_DL_REGEX.find(aroundRegion)?.groupValues?.getOrNull(1)
        val normalizedDl = rawDl?.let { if (it.startsWith("//")) "https:$it" else it }
        val plain = afterRegion.ifBlank { aroundRegion }
            .replace(HTML_TAG_REGEX, " ")
            .replace(WS_REGEX, " ")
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
                val cur = bestOverall
                val shouldReplace = if (cur == null) {
                    true
                } else {
                    val matchStrong = match.score >= 0.85
                    val curStrong = cur.score >= 0.85
                    val matchHasVer = match.version.isNotBlank()
                    val curHasVer = cur.version.isNotBlank()
                    when {
                        matchStrong != curStrong -> matchStrong
                        matchHasVer != curHasVer -> matchHasVer
                        matchHasVer && curHasVer -> {
                            val vc = VersionComparator.compare(match.version, cur.version)
                            vc > 0 || (vc == 0 && (match.score > cur.score || (match.score == cur.score && match.postId > cur.postId)))
                        }
                        else -> match.score > cur.score || (match.score == cur.score && match.postId > cur.postId)
                    }
                }
                if (shouldReplace) bestOverall = match
            }
        }

        if (bestOverall == null) {
            val isNetErr = !looksPrivate && lastError != null
            val hint = when {
                looksPrivate -> "TG: канал переехал в приват — открой вручную"
                lastError != null -> "TG недоступен: $lastError"
                else -> "TG: пост по «${terms.first()}» не найден"
            }
            return TelegramCheckResult(null, hint, isNetworkError = isNetErr)
        }
        val verText = bestOverall.version.ifBlank { "без версии" }
        val msg = "TG: найдено $verText (пост #${bestOverall.postId})"
        return TelegramCheckResult(bestOverall, msg)
    }

    internal fun isFourPdaCircuitBroken(nowMs: Long = System.currentTimeMillis()): Boolean =
        fourPdaConsecutive429 >= 2 && nowMs < fourPdaCooldownUntilMs

    internal fun resetFourPdaThrottleForTest() {
        synchronized(fourPdaThrottleLock) {
            lastFourPdaRequestAtMs = 0L
            fourPdaCooldownUntilMs = 0L
            fourPdaConsecutive429 = 0
        }
    }

    private fun waitFourPdaSlotOrFail() {
        var sleepMs: Long
        synchronized(fourPdaThrottleLock) {
            val now = System.currentTimeMillis()
            if (fourPdaConsecutive429 >= 2 && now < fourPdaCooldownUntilMs) {
                val remSec = ((fourPdaCooldownUntilMs - now + 999L) / 1000L).coerceAtLeast(1L)
                throw IllegalStateException("HTTP 429 (пауза ${remSec}с — лимит запросов)")
            }
            val targetMs = maxOf(lastFourPdaRequestAtMs + FOUR_PDA_MIN_INTERVAL_MS, fourPdaCooldownUntilMs)
            sleepMs = (targetMs - now).coerceAtLeast(0L)
            // Reserve the next slot immediately so concurrent threads queue politely instead of bursting
            lastFourPdaRequestAtMs = now + sleepMs
        }
        if (sleepMs > 0L) {
            try {
                Thread.sleep(sleepMs)
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                throw ie
            }
        }
    }

    private fun recordFourPda429(retryAfterHeader: String?): Long {
        val headerSec = retryAfterHeader?.trim()?.toLongOrNull()
        val waitMs: Long
        val hits: Int
        synchronized(fourPdaThrottleLock) {
            fourPdaConsecutive429++
            hits = fourPdaConsecutive429
            val computedSec = when {
                headerSec != null && headerSec > 0L -> headerSec.coerceIn(5L, 120L)
                hits == 1 -> 15L
                else -> FOUR_PDA_CIRCUIT_BREAKER_MS / 1000L
            }
            waitMs = computedSec * 1000L
            val until = System.currentTimeMillis() + waitMs
            if (until > fourPdaCooldownUntilMs) {
                fourPdaCooldownUntilMs = until
            }
        }
        val sec = waitMs / 1000L
        AppLog.warn("4PDA", "HTTP 429 rate-limit hit #$hits -> pausing ${sec}s")
        ru.evilraider.upreinst.util.OperationStatusManager.appendLine(
            if (hits == 1) "⚠ 4PDA: лимит запросов (429), пауза ${sec}с…"
            else "⚠ 4PDA: повторный лимит (429), откладываем запросы на ${sec}с"
        )
        return waitMs
    }

    private fun recordFourPdaSuccess() {
        synchronized(fourPdaThrottleLock) {
            fourPdaConsecutive429 = 0
            fourPdaCooldownUntilMs = 0L
        }
    }

    fun downloadFile(
        url: String,
        dest: File,
        cookie: String = "",
        githubToken: String = ""
    ): Result<File> = runCatching {
        val isFourPda = urlHostMatches(url, "4pda.to")
        if (isFourPda) waitFourPdaSlotOrFail()
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
        if (cookie.isNotBlank() && isFourPda) {
            reqBuilder.header("Cookie", cookie)
        }
        // Only send GitHub bearer token to api.github.com (never to CDN redirect targets like objects.githubusercontent.com)
        if (githubToken.isNotBlank() && urlHostMatches(url, "api.github.com")) {
            reqBuilder.header("Authorization", "Bearer $githubToken")
        }
        executeWithRouting(url, forCheck = false) { client, viaProxy ->
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code == 429 && isFourPda) {
                    recordFourPda429(resp.header("Retry-After"))
                }
                if (!resp.isSuccessful) {
                    AppLog.warn("Download", "HTTP ${resp.code} proxy=$viaProxy url=$url")
                    throw IllegalStateException("Ошибка скачивания HTTP ${resp.code}")
                }
                if (isFourPda) recordFourPdaSuccess()
                val body = resp.body ?: throw IllegalStateException("Пустое тело ответа")
                dest.parentFile?.mkdirs()
                dest.outputStream().use { out ->
                    body.byteStream().copyTo(out)
                }
            }
        }
        if (dest.length() < 1024L) {
            val sz = dest.length()
            runCatching { dest.delete() }
            throw IllegalStateException("Скачанный файл слишком мал ($sz байт) — возможно, нужна авторизация")
        }
        AppLog.log("Download", "OK ${dest.name} (${dest.length() / 1024} KB)")
        dest
    }.onFailure {
        AppLog.error("Download", "FAIL url=$url", it)
        runCatching { dest.delete() }
    }

    private fun executeGet(
        url: String,
        cookie: String = "",
        githubToken: String = "",
        charsetOverride: String = ""
    ): Result<String> = runCatching {
        val isFourPda = urlHostMatches(url, "4pda.to")
        val maxAttempts = if (isFourPda) 2 else 1
        var attempt = 0
        while (true) {
            attempt++
            if (isFourPda) waitFourPdaSlotOrFail()
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
            if (githubToken.isNotBlank() && urlHostMatches(url, "api.github.com")) {
                reqBuilder.header("Authorization", "Bearer $githubToken")
            }
            if (cookie.isNotBlank() && isFourPda) {
                reqBuilder.header("Cookie", cookie)
            }
            if (urlHostMatches(url, "backapi.rustore.ru")) {
                reqBuilder.header("ruStoreVerCode", RUSTORE_VER_CODE)
            }
            var retryAfter429 = false
            val bodyText = executeWithRouting(url, forCheck = true) { client, viaProxy ->
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code == 429 && isFourPda) {
                        AppLog.debug("HTTP", "GET 429 proxy=$viaProxy url=$url")
                        val waitMs = recordFourPda429(resp.header("Retry-After"))
                        if (attempt < maxAttempts && !isFourPdaCircuitBroken() && waitMs <= 30_000L) {
                            retryAfter429 = true
                            return@use ""
                        }
                        throw IllegalStateException("HTTP 429 (лимит запросов — пауза)")
                    }
                    if (!resp.isSuccessful) {
                        AppLog.debug("HTTP", "GET ${resp.code} proxy=$viaProxy url=$url")
                        throw IllegalStateException("HTTP ${resp.code}")
                    }
                    if (isFourPda) recordFourPdaSuccess()
                    val body = resp.body ?: return@use ""
                    val contentLen = body.contentLength()
                    if (contentLen > MAX_HTML_BYTES) {
                        throw IllegalStateException("Ответ слишком большой (${contentLen / (1024 * 1024)} МБ)")
                    }
                    val baos = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    body.byteStream().use { ins ->
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > MAX_HTML_BYTES) {
                                throw IllegalStateException("Ответ превышает лимит ${MAX_HTML_BYTES / (1024 * 1024)} МБ")
                            }
                            baos.write(buf, 0, n)
                        }
                    }
                    val bytes = baos.toByteArray()
                    val contentType = resp.header("Content-Type").orEmpty()
                    val charset = when {
                        charsetOverride.isNotBlank() ->
                            runCatching { Charset.forName(charsetOverride) }.getOrDefault(Charsets.UTF_8)
                        isFourPda || contentType.contains("1251", ignoreCase = true) -> WINDOWS_1251
                        else -> Charsets.UTF_8
                    }
                    AppLog.debug("HTTP", "GET ${resp.code} ${bytes.size}B proxy=$viaProxy url=$url")
                    String(bytes, charset)
                }
            }
            if (!retryAfter429) return@runCatching bodyText
        }
        @Suppress("UNREACHABLE_CODE")
        ""
    }.onFailure { err ->
        if (err !is IllegalStateException || !err.message.orEmpty().startsWith("HTTP ")) {
            AppLog.warn("HTTP", "GET FAIL ${err.javaClass.simpleName}: ${err.message} url=$url")
        }
    }
}
