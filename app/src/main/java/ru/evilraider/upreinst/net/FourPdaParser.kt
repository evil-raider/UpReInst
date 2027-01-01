package ru.evilraider.upreinst.net

import ru.evilraider.upreinst.data.RuleEngine
import ru.evilraider.upreinst.util.VersionComparator
import java.net.URLDecoder

enum class CandidateOrigin(val label: String) {
    HEADER_MOD("Шапка/Моды"),
    HEADER_OTHER("Шапка"),
    HEADER_ARCHIVE("Шапка/Архив"),
    RECENT_POST("Пост")
}

data class FourPdaCandidate(
    val origin: CandidateOrigin,
    val version: String,
    val title: String,
    val author: String,
    val date: String,
    val postId: Long,
    val postUrl: String,
    val downloadUrl: String,
    val score: Int,
    val matchedPattern: Boolean
)

/**
 * Pure JVM-testable parser and universal mod scorer for 4PDA topic pages (`showtopic=`).
 * - Strips `<head>`, `<script>`, `<style>`, `<svg>`, `<noscript>` and comments before parsing.
 * - Isolates the pinned header post and classifies spoilers (`Модификации` vs `Прошлые версии`).
 * - Strips nested `<div class="post-block quote">` blocks in posts so old quoted mods are ignored.
 * - Enforces closing URL boundary on `/dl/post/` links so `.apktool.jpg` never matches `.apk`.
 * - Ranks candidates using explicit patterns, preferred modder, trusted modder list, ABI,
 *   SDK compatibility (`maxAPI`), mod/pro keywords, prerelease penalties, and version freshness.
 */
object FourPdaParser {

    val TRUSTED_MODDERS = listOf(
        "balatan", "kirlif", "derrin", "mixroot", "blackviper", "black viper", "котфуций", "kotf",
        "vadj", "youarefinished", "alex.strannik", "litemod", "tryroom", "stanner",
        "rbmods", "dva", "zmod", "furrex", "srajawwal09", "dmitrysanich", "wstxda",
        "ajeethk", "shawon2901", "lunadev", "niks255", "trumods", "wstproject",
        "nurik", "number one", "applicazionicr", "runner24", "cmaptoc", "pabushabi"
    )

    private val NON_CONTENT_REGEX = Regex(
        """<(?:head|script|style|svg|noscript)\b[^>]*>[\s\S]*?</(?:head|script|style|svg|noscript)>|<!--[\s\S]*?-->""",
        RegexOption.IGNORE_CASE
    )
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val WS_REGEX = Regex("""\s+""")
    private val TOPIC_ID_SHOWTOPIC = Regex("""showtopic=(\d+)""", RegexOption.IGNORE_CASE)
    private val TOPIC_ID_LOFI = Regex("""lofiversion/index\.php\?t(\d+)""", RegexOption.IGNORE_CASE)
    private val PAGES_COUNT_REGEX = Regex("""(\d+)\s+страниц""", RegexOption.IGNORE_CASE)
    private val ST_PARAM_REGEX = Regex("""[?&;]st=(\d+)""", RegexOption.IGNORE_CASE)
    private val POST_SPLIT_REGEX = Regex("""(?=<div[^>]*\bdata-post=["']\d+["'])""", RegexOption.IGNORE_CASE)
    private val DATA_POST_REGEX = Regex("""data-post=["'](\d+)["']""", RegexOption.IGNORE_CASE)
    private val POST_BODY_START = Regex("""<div[^>]*class=["'][^"']*\bpost_body\b[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val POST_DATE_REGEX = Regex("""class=["']post_date["'][^>]*>([\s\S]*?)(?:<a|\||</span>)""", RegexOption.IGNORE_CASE)
    private val POST_NICK_REGEX = Regex("""class=["']post_nick["'][^>]*>[\s\S]*?title=["']Вставить ник["'][^>]*>([^<]+)</a>""", RegexOption.IGNORE_CASE)
    private val SPOILER_TITLE_REGEX = Regex("""<div[^>]*class=["']block-title["'][^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
    private val FINDPOST_LINK_REGEX = Regex(
        """<a[^>]+href=["']([^"']*(?:view=findpost&(?:amp;)?p=|act=findpost&(?:amp;)?pid=)(\d+)[^"']*)["'][^>]*>([\s\S]*?)</a>""",
        RegexOption.IGNORE_CASE
    )
    val DL_URL_REGEX = Regex(
        """((?:https?:)?//4pda\.to/forum/dl/post/\d+/[^"'\s<>?#]+\.(?:apk|zip))(?=["'\s<>?#]|$)""",
        RegexOption.IGNORE_CASE
    )
    private val DL_ANCHOR_REGEX = Regex(
        """<a\b[^>]*href=["'](?:https?:)?//4pda\.to/forum/dl/post/\d+/[^"']+["'][^>]*>[\s\S]*?</a>""",
        RegexOption.IGNORE_CASE
    )
    private val PLACEHOLDER_VER_REGEX = Regex("""^9{3,}(?:\.\d+)+$""")
    private val MOD_BY_REGEX = Regex("""(?:mod(?:ded)?\s+by|мод\s+от)\s+([A-Za-zА-Яа-яЁё0-9_.\-]{2,28})""", RegexOption.IGNORE_CASE)
    private val PAREN_AUTHOR_REGEX = Regex("""\(([^()<>]{2,36})\)\s*$""")
    private val MOD_SPOILER_REGEX = Regex("""модификац|моды|(?<![а-яё])мод(?![а-яё])|сборк|\bmods?\b|patched|\bpro\b|premium""", RegexOption.IGNORE_CASE)
    private val ARCHIVE_SPOILER_REGEX = Regex("""прошл|архив|стар|до\s+\d+""", RegexOption.IGNORE_CASE)
    private val MOD_KEYWORDS_REGEX = Regex(
        """(?i)(?:\bmod(?:ded|s)?\b|модификац|(?<![а-яё])мод(?![а-яё])|\bpro\b|\bpaid\b|\bpremium\b|\bunlocked\b|\bplus\b|\bfull\b|\bpatched\b|\badfree\b|no\s*ads|без\s+рекламы|\brepack\b)"""
    )
    private val BETA_ALPHA_DEBUG_REGEX = Regex("""(?i)(?:\bbeta\b|\balpha\b|\bdebug\b|\bnightly\b|_beta|-beta|\bunsigned\b)""")
    private val CLONE_REGEX = Regex("""(?i)(?:\bclon(?:e)?\b|[-_.]clon(?:e)?\b|(?<![а-яё])клон(?![а-яё]))""")
    private val MAX_API_REGEX = Regex("""(?i)max\s*api\s*(\d{2})""")
    private val ARM64_REGEX = Regex("""(?i)(arm64[-_]?v8a|arm64|arm[-_]?v8a?|aarch64|v8a|\barm8\b)""")
    private val ARM32_REGEX = Regex("""(?i)(armeabi[-_]?v7a|armeabi|arm[-_]?v7a?|v7a|arm32|\barm7a?\b)""")
    private val X86_64_REGEX = Regex("""(?i)(x86[-_]?64|amd64|(?<![a-z0-9])x64(?![a-z0-9]))""")
    private val X86_32_REGEX = Regex("""(?i)(x86(?![-_]?64)|i[36]86)""")
    private val UNIVERSAL_REGEX = Regex("""(?i)(universal|noarch|fat|all[-_.]?abi|multi|nodpi)""")
    private val QUOTE_OPEN_REGEX = Regex("""<div[^>]*class=["'][^"']*\bpost-block\s+quote\b[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val DIV_TOKEN_REGEX = Regex("""<div\b|</div\s*>""", RegexOption.IGNORE_CASE)

    fun extractTopicId(url: String): String? {
        TOPIC_ID_SHOWTOPIC.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        TOPIC_ID_LOFI.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }

    fun normalizeTopicUrl(url: String): String {
        val tid = extractTopicId(url) ?: return url.trim()
        return "https://4pda.to/forum/index.php?showtopic=$tid"
    }

    fun buildTopicPageUrl(topicId: String, page1Based: Int): String {
        val st = ((page1Based - 1).coerceAtLeast(0)) * 20
        return if (st == 0) {
            "https://4pda.to/forum/index.php?showtopic=$topicId"
        } else {
            "https://4pda.to/forum/index.php?showtopic=$topicId&st=$st"
        }
    }

    fun extractTotalPages(html: String): Int {
        PAGES_COUNT_REGEX.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            if (it >= 1) return it
        }
        val maxSt = ST_PARAM_REGEX.findAll(html)
            .mapNotNull { it.groupValues.getOrNull(1)?.toIntOrNull() }
            .maxOrNull()
        if (maxSt != null && maxSt >= 0) return (maxSt / 20) + 1
        return 1
    }

    fun stripNonContent(html: String): String = html.replace(NON_CONTENT_REGEX, " ")

    /**
     * Removes `<div class="post-block quote">...</div>` blocks using balanced div depth
     * counting so nested quotes are stripped cleanly without truncating the rest of the post.
     */
    fun stripQuotes(postHtml: String): String {
        var result = postHtml
        var guard = 0
        while (guard++ < 30) {
            val openMatch = QUOTE_OPEN_REGEX.find(result) ?: break
            val start = openMatch.range.first
            var depth = 1
            var pos = openMatch.range.last + 1
            var closeEnd = -1
            while (depth > 0) {
                val tok = DIV_TOKEN_REGEX.find(result, pos) ?: break
                if (tok.value.startsWith("</")) {
                    depth--
                    if (depth == 0) {
                        closeEnd = tok.range.last + 1
                        break
                    }
                } else {
                    depth++
                }
                pos = tok.range.last + 1
            }
            result = if (closeEnd > start) {
                result.substring(0, start) + " " + result.substring(closeEnd)
            } else {
                result.substring(0, start) + " " + result.substring(openMatch.range.last + 1)
            }
        }
        return result
    }

    fun parseHeaderCandidates(
        topicHtml: String,
        topicId: String,
        patterns: List<String> = emptyList(),
        preferredAbi: String = "auto",
        preferredModder: String = "",
        installedVersion: String = "",
        spoilerHint: String = "",
        requireModKeywords: Boolean = false,
        deviceSdk: Int = 34,
        expectedPackage: String = ""
    ): List<FourPdaCandidate> {
        val clean = stripNonContent(topicHtml)
        val firstPostBody = extractFirstPostBody(clean)
        if (firstPostBody.isBlank()) return emptyList()

        val sections = splitBySpoilers(firstPostBody, spoilerHint)
        val candidates = mutableListOf<FourPdaCandidate>()

        for ((origin, title, body) in sections) {
            // 1) findpost links (common inside header «Модификации» and «Прошлые версии»)
            for (m in FINDPOST_LINK_REGEX.findAll(body)) {
                val pid = m.groupValues[2].toLongOrNull() ?: continue
                val linkText = toPlainText(m.groupValues[3])
                if (linkText.isBlank()) continue
                // Skip obvious non-download UI links
                if (linkText.length < 3 || linkText.equals("тут", true) && m.range.first < 40) continue
                val beforeStart = (m.range.first - 220).coerceAtLeast(0)
                val lineBefore = body.substring(beforeStart, m.range.first)
                    .substringAfterLast("<br>")
                    .substringAfterLast("<br/>")
                    .substringAfterLast("<br />")
                    .substringAfterLast("</div>")
                val ctxPlain = toPlainText("$lineBefore $linkText")
                val version = extractNonPlaceholderVersion(toPlainText(lineBefore))
                    ?: extractNonPlaceholderVersion(linkText)
                    ?: ""
                val author = extractAuthor(ctxPlain, linkText)
                val postUrl = if (topicId.isNotBlank()) {
                    "https://4pda.to/forum/index.php?showtopic=$topicId&view=findpost&p=$pid"
                } else {
                    normalizeUrl(m.groupValues[1])
                }
                val (score, matched) = scoreCandidate(
                    text = "$title $ctxPlain",
                    fileName = "",
                    author = author,
                    origin = origin,
                    version = version,
                    patterns = patterns,
                    preferredAbi = preferredAbi,
                    preferredModder = preferredModder,
                    installedVersion = installedVersion,
                    requireModKeywords = requireModKeywords,
                    deviceSdk = deviceSdk,
                    expectedPackage = expectedPackage
                )
                candidates.add(
                    FourPdaCandidate(
                        origin = origin,
                        version = version,
                        title = linkText.take(100),
                        author = author,
                        date = "",
                        postId = pid,
                        postUrl = postUrl,
                        downloadUrl = "",
                        score = score,
                        matchedPattern = matched
                    )
                )
            }

            // 2) Direct /dl/post/<id>/<file>.(apk|zip) attachments in header
            for (m in DL_URL_REGEX.findAll(body)) {
                val dlUrl = normalizeUrl(m.groupValues[1])
                val fileName = decodeFileName(dlUrl.substringAfterLast('/'))
                val beforeStart = (m.range.first - 200).coerceAtLeast(0)
                val ctxPlain = toPlainText(body.substring(beforeStart, (m.range.last + 120).coerceAtMost(body.length)))
                val version = extractNonPlaceholderVersion(fileName)
                    ?: extractNonPlaceholderVersion(ctxPlain)
                    ?: ""
                val author = extractAuthor(ctxPlain, fileName)
                val (score, matched) = scoreCandidate(
                    text = "$title $ctxPlain",
                    fileName = fileName,
                    author = author,
                    origin = origin,
                    version = version,
                    patterns = patterns,
                    preferredAbi = preferredAbi,
                    preferredModder = preferredModder,
                    installedVersion = installedVersion,
                    requireModKeywords = requireModKeywords,
                    deviceSdk = deviceSdk,
                    expectedPackage = expectedPackage
                )
                candidates.add(
                    FourPdaCandidate(
                        origin = origin,
                        version = version,
                        title = fileName.take(100),
                        author = author,
                        date = "",
                        postId = 0L,
                        postUrl = if (topicId.isNotBlank()) "https://4pda.to/forum/index.php?showtopic=$topicId" else "",
                        downloadUrl = dlUrl,
                        score = score,
                        matchedPattern = matched
                    )
                )
            }
        }

        return dedupCandidates(candidates)
    }

    fun extractHeaderPostId(topicHtml: String): Long {
        val clean = stripNonContent(topicHtml)
        val first = clean.split(POST_SPLIT_REGEX).drop(1).firstOrNull() ?: return 0L
        return DATA_POST_REGEX.find(first)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
    }

    fun parsePagePostsCandidates(
        pageHtml: String,
        topicId: String,
        patterns: List<String> = emptyList(),
        preferredAbi: String = "auto",
        preferredModder: String = "",
        installedVersion: String = "",
        requireModKeywords: Boolean = false,
        deviceSdk: Int = 34,
        expectedPackage: String = "",
        headerPostId: Long = 0L
    ): List<FourPdaCandidate> {
        val clean = stripNonContent(pageHtml)
        val chunks = clean.split(POST_SPLIT_REGEX).drop(1)
        if (chunks.isEmpty()) return emptyList()

        // Skip first chunk only when it is the pinned header post (matches headerPostId, or fallback when headerPostId unknown and >= 2 chunks)
        val firstPid = DATA_POST_REGEX.find(chunks.first())?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        val dropFirst = chunks.size >= 2 && (headerPostId == 0L || firstPid == headerPostId)
        val postChunks = if (dropFirst) chunks.drop(1) else chunks
        val candidates = mutableListOf<FourPdaCandidate>()

        // Reverse order: newest posts first
        for (chunk in postChunks.asReversed()) {
            val postId = DATA_POST_REGEX.find(chunk)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: continue
            val author = POST_NICK_REGEX.find(chunk)?.groupValues?.getOrNull(1)?.let { toPlainText(it) }.orEmpty()
            val date = POST_DATE_REGEX.find(chunk)?.groupValues?.getOrNull(1)?.let { toPlainText(it) }.orEmpty()
            val bodyStart = POST_BODY_START.find(chunk)
            val rawBody = if (bodyStart != null) chunk.substring(bodyStart.range.last + 1) else chunk
            val noQuoteBody = stripQuotes(rawBody)
            val dlMatches = DL_URL_REGEX.findAll(noQuoteBody).toList()
            if (dlMatches.isEmpty()) continue

            val plainBody = toPlainText(noQuoteBody)
            // In multi-attachment posts (e.g. 3 different apps in 1 post), strip `/dl/post/` anchors
            // from shared post context so one attachment's filename does not match sibling attachments.
            val sharedContext = if (dlMatches.size > 1) {
                toPlainText(noQuoteBody.replace(DL_ANCHOR_REGEX, " "))
            } else {
                plainBody
            }
            val postUrl = if (topicId.isNotBlank()) {
                "https://4pda.to/forum/index.php?showtopic=$topicId&view=findpost&p=$postId"
            } else ""

            for (m in dlMatches) {
                val dlUrl = normalizeUrl(m.groupValues[1])
                val fileName = decodeFileName(dlUrl.substringAfterLast('/'))
                val version = extractNonPlaceholderVersion(fileName)
                    ?: extractNonPlaceholderVersion(sharedContext)
                    ?: ""
                val resolvedAuthor = author.ifBlank { extractAuthor(sharedContext, fileName) }
                val (score, matched) = scoreCandidate(
                    text = sharedContext,
                    fileName = fileName,
                    author = resolvedAuthor,
                    origin = CandidateOrigin.RECENT_POST,
                    version = version,
                    patterns = patterns,
                    preferredAbi = preferredAbi,
                    preferredModder = preferredModder,
                    installedVersion = installedVersion,
                    requireModKeywords = requireModKeywords,
                    deviceSdk = deviceSdk,
                    expectedPackage = expectedPackage
                )
                candidates.add(
                    FourPdaCandidate(
                        origin = CandidateOrigin.RECENT_POST,
                        version = version,
                        title = fileName.ifBlank { sharedContext.take(80) }.take(100),
                        author = resolvedAuthor,
                        date = date,
                        postId = postId,
                        postUrl = postUrl,
                        downloadUrl = dlUrl,
                        score = score,
                        matchedPattern = matched
                    )
                )
            }
        }
        return dedupCandidates(candidates)
    }

    /**
     * Resolves the best `.apk`/`.zip` download link inside a specific `findpost` page HTML.
     */
    fun extractBestAttachmentFromPostHtml(
        html: String,
        targetPostId: Long,
        patterns: List<String> = emptyList(),
        preferredAbi: String = "auto",
        deviceSdk: Int = 34,
        expectedPackage: String = ""
    ): Pair<String?, String?> {
        val clean = stripNonContent(html)
        val scoped = if (targetPostId > 0L) {
            val chunks = clean.split(POST_SPLIT_REGEX).drop(1)
            val hit = chunks.firstOrNull {
                DATA_POST_REGEX.find(it)?.groupValues?.getOrNull(1)?.toLongOrNull() == targetPostId
            }
            if (hit != null) {
                val bodyStart = POST_BODY_START.find(hit)
                val raw = if (bodyStart != null) hit.substring(bodyStart.range.last + 1) else hit
                stripQuotes(raw)
            } else {
                stripQuotes(clean)
            }
        } else {
            stripQuotes(clean)
        }

        val dlList = DL_URL_REGEX.findAll(scoped)
            .map { normalizeUrl(it.groupValues[1]) }
            .distinct()
            .toList()
        if (dlList.isEmpty()) return null to null

        val fallbackBodyVer = extractNonPlaceholderVersion(toPlainText(scoped.replace(DL_ANCHOR_REGEX, " ")))
        val scored = dlList.map { url ->
            val fname = decodeFileName(url.substringAfterLast('/'))
            val ver = extractNonPlaceholderVersion(fname) ?: fallbackBodyVer.orEmpty()
            val (sc, _) = scoreCandidate(
                text = fname,
                fileName = fname,
                author = "",
                origin = CandidateOrigin.RECENT_POST,
                version = ver,
                patterns = patterns,
                preferredAbi = preferredAbi,
                preferredModder = "",
                installedVersion = "",
                requireModKeywords = false,
                deviceSdk = deviceSdk,
                expectedPackage = expectedPackage
            )
            // Slightly prefer .apk over .zip when tied
            val apkTie = if (fname.endsWith(".apk", ignoreCase = true)) 2 else 0
            Triple(url, ver.ifBlank { null }, sc + apkTie)
        }
        val best = scored.maxByOrNull { it.third } ?: return null to null
        return best.second to best.first
    }

    fun extractPostAuthor(html: String, targetPostId: Long): String {
        if (targetPostId <= 0L) return ""
        val clean = stripNonContent(html)
        val hit = clean.split(POST_SPLIT_REGEX).drop(1).firstOrNull {
            DATA_POST_REGEX.find(it)?.groupValues?.getOrNull(1)?.toLongOrNull() == targetPostId
        } ?: return ""
        return POST_NICK_REGEX.find(hit)?.groupValues?.getOrNull(1)?.let { toPlainText(it) }.orEmpty()
    }

    internal fun isPlaceholderVersion(ver: String?): Boolean =
        !ver.isNullOrBlank() && PLACEHOLDER_VER_REGEX.matches(ver.trim())

    internal fun extractNonPlaceholderVersion(text: String?): String? {
        if (text.isNullOrBlank()) return null
        var remaining: String = text
        repeat(4) {
            val v = VersionComparator.extractFirstVersion(remaining) ?: return null
            if (!isPlaceholderVersion(v)) return v
            val idx = remaining.indexOf(v)
            if (idx < 0) return null
            remaining = remaining.substring(idx + v.length)
        }
        return null
    }

    private val FILE_PACKAGE_IN_BRACKETS_REGEX = Regex(
        """[\(\[]([a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*){2,})[\)\]]"""
    )

    fun scoreCandidate(
        text: String,
        fileName: String,
        author: String,
        origin: CandidateOrigin,
        version: String,
        patterns: List<String>,
        preferredAbi: String,
        preferredModder: String,
        installedVersion: String,
        requireModKeywords: Boolean,
        deviceSdk: Int = 34,
        expectedPackage: String = ""
    ): Pair<Int, Boolean> {
        var score = 0
        val haystack = "$text $fileName $author"
        val lower = haystack.lowercase()

        // 0) Reject attachments whose filename explicitly declares a different Android packageName
        var foreignPackage = false
        if (expectedPackage.isNotBlank() && fileName.isNotBlank()) {
            val declaredPkgs = FILE_PACKAGE_IN_BRACKETS_REGEX.findAll(fileName).map { it.groupValues[1] }.toList()
            if (declaredPkgs.any { !it.equals(expectedPackage, ignoreCase = true) }) {
                foreignPackage = true
                score -= 500
            }
        }

        // 1) Origin weight
        score += when (origin) {
            CandidateOrigin.HEADER_MOD -> 50
            CandidateOrigin.RECENT_POST -> 35
            CandidateOrigin.HEADER_OTHER -> 10
            CandidateOrigin.HEADER_ARCHIVE -> -25
        }

        // 2) Explicit user patterns (priority 1 -> 2 -> 3)
        val activePatterns = patterns.filter { it.isNotBlank() }
        var matchedPattern = !foreignPackage && activePatterns.isEmpty()
        if (activePatterns.isNotEmpty()) {
            val weights = listOf(120, 95, 75)
            for ((idx, pat) in activePatterns.withIndex()) {
                if (RuleEngine.matchesPattern(haystack, pat)) {
                    score += weights.getOrElse(idx) { 60 }
                    if (!foreignPackage) matchedPattern = true
                    break
                }
            }
            if (!matchedPattern) score -= 80
        }

        // 3) Preferred modder bonus
        if (preferredModder.isNotBlank() && haystack.contains(preferredModder, ignoreCase = true)) {
            score += 90
            if (author.equals(preferredModder, ignoreCase = true)) score += 20
        }

        // 4) Mod / Pro keywords
        val hasModKw = MOD_KEYWORDS_REGEX.containsMatchIn(haystack)
        if (hasModKw) {
            score += 25
        } else if (requireModKeywords) {
            score -= 60
        }

        // 5) Known trusted modder bonus
        if (TRUSTED_MODDERS.any { lower.contains(it) }) {
            score += 20
        }

        // 6) ABI / SDK compatibility
        val effectiveAbi = if (preferredAbi.equals("auto", true) || preferredAbi.isBlank()) {
            runCatching { android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty() }
                .getOrDefault("arm64-v8a")
                .ifBlank { "arm64-v8a" }
        } else {
            preferredAbi
        }.lowercase()
        val wantArm64 = effectiveAbi in setOf("arm64-v8a", "arm64", "armv8", "aarch64")
        val wantArm32 = effectiveAbi in setOf("armeabi-v7a", "armeabi", "arm32", "armv7")
        val wantX64 = effectiveAbi in setOf("x86_64", "x64", "amd64")
        val wantX86 = effectiveAbi == "x86"

        val hasFileAbi = fileName.isNotBlank() && (
            ARM64_REGEX.containsMatchIn(fileName) ||
                ARM32_REGEX.containsMatchIn(fileName) ||
                X86_64_REGEX.containsMatchIn(fileName) ||
                X86_32_REGEX.containsMatchIn(fileName) ||
                UNIVERSAL_REGEX.containsMatchIn(fileName)
            )
        val abiTarget = if (hasFileAbi) fileName else "$fileName $text"
        val maxApiTarget = if (fileName.isNotBlank() && MAX_API_REGEX.containsMatchIn(fileName)) {
            fileName
        } else if (fileName.isBlank()) {
            text
        } else {
            ""
        }

        val hasArm64 = ARM64_REGEX.containsMatchIn(abiTarget)
        val hasArm32 = ARM32_REGEX.containsMatchIn(abiTarget)
        val hasX64 = X86_64_REGEX.containsMatchIn(abiTarget)
        val hasX86 = X86_32_REGEX.containsMatchIn(abiTarget)
        val hasUniversal = UNIVERSAL_REGEX.containsMatchIn(abiTarget)
        val hasAnyAbi = hasArm64 || hasArm32 || hasX64 || hasX86

        when {
            wantArm64 && hasArm64 -> score += 25
            wantArm32 && hasArm32 -> score += 25
            wantX64 && hasX64 -> score += 25
            wantX86 && hasX86 -> score += 25
            hasUniversal -> score += 15
            hasAnyAbi && ((wantArm64 && !hasArm64) || (wantArm32 && !hasArm32) || (wantX64 && !hasX64) || (wantX86 && !hasX86)) ->
                score -= 100
        }

        if (maxApiTarget.isNotBlank()) {
            MAX_API_REGEX.find(maxApiTarget)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { maxApi ->
                if (maxApi < deviceSdk) score -= 100
            }
        }

        // 7) Beta/alpha/debug and clone penalty unless requested
        val wantsBeta = activePatterns.any { BETA_ALPHA_DEBUG_REGEX.containsMatchIn(it) } ||
            BETA_ALPHA_DEBUG_REGEX.containsMatchIn(installedVersion)
        if (!wantsBeta && BETA_ALPHA_DEBUG_REGEX.containsMatchIn("$fileName $text".take(120))) {
            score -= 40
        }
        val wantsClone = activePatterns.any { CLONE_REGEX.containsMatchIn(it) } ||
            CLONE_REGEX.containsMatchIn(installedVersion)
        if (!wantsClone && CLONE_REGEX.containsMatchIn("$fileName $text".take(160))) {
            score -= 90
        }

        // 8) Version freshness vs installedVersion (strong penalty on older versions so archived
        // entries of a primary modder never crowd out newer updates from a secondary modder)
        if (version.isNotBlank() && installedVersion.isNotBlank()) {
            val cmp = VersionComparator.compare(version, installedVersion)
            score += when {
                cmp > 0 -> 120
                cmp == 0 -> 0
                else -> -200
            }
        } else if (version.isNotBlank()) {
            score += 10
        }

        return score to matchedPattern
    }

    /** Strictly transitive descending comparator (best candidate first). */
    val candidateDescComparator: Comparator<FourPdaCandidate> = Comparator { a, b ->
        val sc = b.score.compareTo(a.score)
        if (sc != 0) return@Comparator sc
        val aHasVer = a.version.isNotBlank()
        val bHasVer = b.version.isNotBlank()
        if (aHasVer != bHasVer) return@Comparator bHasVer.compareTo(aHasVer)
        if (aHasVer && bHasVer) {
            val vc = VersionComparator.compare(b.version, a.version)
            if (vc != 0) return@Comparator vc
        }
        b.postId.compareTo(a.postId)
    }

    fun selectTopCandidates(
        headerAll: List<FourPdaCandidate>,
        recentAll: List<FourPdaCandidate>,
        maxHeader: Int = 5,
        maxRecent: Int = 5
    ): Pair<List<FourPdaCandidate>, List<FourPdaCandidate>> {
        return headerAll.sortedWith(candidateDescComparator).take(maxHeader) to
            recentAll.sortedWith(candidateDescComparator).take(maxRecent)
    }

    private fun dedupCandidates(list: List<FourPdaCandidate>): List<FourPdaCandidate> {
        val map = LinkedHashMap<String, FourPdaCandidate>()
        for (c in list) {
            val key = if (c.downloadUrl.isNotBlank()) "dl:${c.downloadUrl}" else "pid:${c.postId}"
            val prev = map[key]
            if (prev == null || c.score > prev.score) {
                map[key] = c
            }
        }
        return map.values.toList()
    }

    private fun extractFirstPostBody(cleanHtml: String): String {
        val chunks = cleanHtml.split(POST_SPLIT_REGEX).drop(1)
        val first = chunks.firstOrNull() ?: return cleanHtml.take(200_000)
        val start = POST_BODY_START.find(first)
        return if (start != null) first.substring(start.range.last + 1) else first
    }

    private fun splitBySpoilers(headerBody: String, spoilerHint: String): List<Triple<CandidateOrigin, String, String>> {
        val matches = SPOILER_TITLE_REGEX.findAll(headerBody).toList()
        if (matches.isEmpty()) {
            return listOf(Triple(CandidateOrigin.HEADER_OTHER, "Шапка", headerBody))
        }
        val sections = mutableListOf<Triple<CandidateOrigin, String, String>>()
        val top = headerBody.substring(0, matches.first().range.first)
        if (top.isNotBlank()) {
            sections.add(Triple(CandidateOrigin.HEADER_OTHER, "Шапка", top))
        }
        for (i in matches.indices) {
            val m = matches[i]
            val title = toPlainText(m.groupValues[1])
            val start = m.range.last + 1
            val end = if (i + 1 < matches.size) matches[i + 1].range.first else headerBody.length
            val body = headerBody.substring(start, end)
            val origin = when {
                spoilerHint.isNotBlank() && RuleEngine.matchesPattern(title, spoilerHint) -> CandidateOrigin.HEADER_MOD
                MOD_SPOILER_REGEX.containsMatchIn(title) -> CandidateOrigin.HEADER_MOD
                ARCHIVE_SPOILER_REGEX.containsMatchIn(title) -> CandidateOrigin.HEADER_ARCHIVE
                else -> CandidateOrigin.HEADER_OTHER
            }
            sections.add(Triple(origin, title, body))
        }
        return sections
    }

    private val NON_AUTHOR_LABELS = setOf(
        "ml", "gp", "nodpi", "pro", "mod", "paid", "plus", "full", "rus", "ru", "en", "en,ru", "en-ru", "wearos"
    )

    internal fun extractAuthor(context: String, title: String): String {
        MOD_BY_REGEX.find(context)?.groupValues?.getOrNull(1)?.trim()?.let { if (it.length >= 2) return it }
        PAREN_AUTHOR_REGEX.find(title.trim())?.groupValues?.getOrNull(1)?.trim()?.let { candidate ->
            val cleaned = candidate
                .replace(Regex("""[^\p{L}\p{N}_.\s',\-]"""), "")
                .replace(WS_REGEX, " ")
                .trim()
            if (cleaned.length >= 2 &&
                cleaned.lowercase() !in NON_AUTHOR_LABELS &&
                !cleaned.startsWith("Android", true) &&
                !cleaned.startsWith("arm", true) &&
                !cleaned.startsWith("build", true) &&
                !cleaned.all { it.isDigit() || it == '.' || it == '+' || it == '-' || it == ' ' || it == 'b' }
            ) {
                return cleaned
            }
        }
        val lower = context.lowercase()
        return TRUSTED_MODDERS.firstOrNull { lower.contains(it) }.orEmpty()
    }

    private fun normalizeUrl(raw: String): String {
        val decoded = raw.trim().replace("&amp;", "&")
        return when {
            decoded.startsWith("http://", true) || decoded.startsWith("https://", true) -> decoded
            decoded.startsWith("//") -> "https:$decoded"
            decoded.startsWith("/") -> "https://4pda.to$decoded"
            else -> decoded
        }
    }

    internal fun decodeFileName(raw: String): String {
        if (!raw.contains('%')) return raw
        val safePlus = raw.replace("+", "%2B")
        val sb = StringBuilder(safePlus.length)
        val byteBuf = java.io.ByteArrayOutputStream()

        fun flushBytes() {
            if (byteBuf.size() == 0) return
            val bytes = byteBuf.toByteArray()
            byteBuf.reset()
            val utf8 = runCatching {
                val dec = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            }.getOrNull()
            if (utf8 != null) {
                sb.append(utf8)
            } else {
                sb.append(runCatching { String(bytes, java.nio.charset.Charset.forName("windows-1251")) }.getOrDefault(""))
            }
        }

        var i = 0
        while (i < safePlus.length) {
            if (safePlus[i] == '%' && i + 2 < safePlus.length) {
                val hex = safePlus.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    byteBuf.write(hex)
                    i += 3
                    continue
                }
            }
            flushBytes()
            sb.append(safePlus[i])
            i++
        }
        flushBytes()
        return sb.toString()
    }

    private val NUMERIC_ENTITY_REGEX = Regex("""&#(\d+);|&#x([0-9a-fA-F]+);""")
    private val BR_TAG_REGEX = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)

    private fun toPlainText(raw: String): String =
        raw.replace(BR_TAG_REGEX, " ")
            .replace(HTML_TAG_REGEX, " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(NUMERIC_ENTITY_REGEX) { m ->
                val cp = m.groupValues[1].toIntOrNull()
                    ?: m.groupValues[2].toIntOrNull(16)
                    ?: return@replace m.value
                runCatching { String(Character.toChars(cp)) }.getOrDefault(m.value)
            }
            .replace(WS_REGEX, " ")
            .trim()
}
