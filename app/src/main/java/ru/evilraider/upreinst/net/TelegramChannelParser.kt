package ru.evilraider.upreinst.net

import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.util.VersionComparator
import java.net.URLEncoder

data class TelegramPostMatch(
    val channel: String,
    val postId: Long,
    val version: String,
    val matchedTitle: String,
    val score: Double
) {
    val postUrl: String get() = "https://t.me/$channel/$postId"
}

data class TelegramCheckResult(
    val bestMatch: TelegramPostMatch?,
    val message: String,
    val isNetworkError: Boolean = false
)

/**
 * Parses public Telegram channel web previews (`https://t.me/s/<channel>` and `?q=<query>`)
 * using fuzzy name matching (spaces/underscores/dots, RU⇄EN translit, aliases, bigram similarity)
 * to locate the newest release post for an app inside a multi-app mod channel.
 */
object TelegramChannelParser {

    private val NOISE_WORDS = setOf(
        "mod", "mods", "мод", "моды", "beta", "alpha", "nightly", "pro", "premium", "plus",
        "apk", "apks", "xapk", "full", "patched", "unlocked", "cracked", "fix", "fixed",
        "android", "lite", "arm64", "v8a", "v7a", "universal", "release", "final", "build",
        "for", "the", "llm", "smali", "clone"
    )

    private val RU_TO_EN = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e",
        'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m",
        'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
        'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "sch",
        'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya"
    )

    private val KNOWN_ALIASES = mapOf(
        "озон" to listOf("ozon"),
        "авито" to listOf("avito"),
        "опера" to listOf("opera"),
        "пикабу" to listOf("pikabu"),
        "таскер" to listOf("tasker"),
        "тиктик" to listOf("ticktick"),
        "тикток" to listOf("tiktok"),
        "вк" to listOf("vk", "vkontakte"),
        "яндекс" to listOf("yandex"),
        "кинопоиск" to listOf("kinopoisk"),
        "сбер" to listOf("sber", "sberbank"),
        "мирпэй" to listOf("mirpay"),
        "mirpay" to listOf("mir pay", "мир пэй", "мирпэй")
    )

    private val POST_SPLIT = Regex("""(?=<div class="tgme_widget_message_wrap)""")
    private val DATA_POST = Regex("""data-post="([A-Za-z0-9_]+)/(\d+)"""")
    private val DOC_TITLE = Regex("""class="tgme_widget_message_document_title"[^>]*>([\s\S]*?)</div>""")
    private val MSG_TEXT = Regex("""class="tgme_widget_message_text[^"]*"[^>]*>([\s\S]*?)</div>""")
    private val TAGS = Regex("""<[^>]+>""")
    private val NON_ALNUM = Regex("""[^a-zа-яё0-9]+""")

    private val BR_TAG_REGEX = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val MULTI_WS_REGEX = Regex("\\s+")
    private val HANDLE_REGEX = Regex("[A-Za-z0-9_]{3,}")
    private val RESERVED_HANDLES = setOf(
        "joinchat", "addstickers", "addtheme", "share", "proxy", "socks", "iv", "c", "login", "boost", "s"
    )

    fun extractChannelHandle(url: String): String? {
        val raw = url.trim()
        val lower = raw.lowercase()
        val markerIdx = when {
            lower.contains("t.me/") -> lower.indexOf("t.me/") + 5
            lower.contains("telegram.me/") -> lower.indexOf("telegram.me/") + 12
            else -> return null
        }
        val tail = raw.substring(markerIdx)
            .substringBefore("?")
            .substringBefore("#")
            .trimStart('@')
            .let { if (it.startsWith("s/", ignoreCase = true)) it.substring(2) else it }
        val handle = tail.substringBefore("/").trim()
        if (handle.isBlank() || handle.lowercase() in RESERVED_HANDLES) return null
        return handle.takeIf { HANDLE_REGEX.matches(it) }
    }

    fun buildQueryTerms(record: AppRecord): List<String> {
        val rawCandidates = mutableListOf<String>()
        rawCandidates.addAll(record.orderedSearchPatterns())
        // Strip parenthetical channel/modder tags like "Ozon (BlackViperMod)" -> "Ozon"
        val cleanName = record.displayName.replace(Regex("""\([^)]*\)"""), " ").trim()
        if (cleanName.isNotBlank()) rawCandidates.add(cleanName)
        if (record.packageOrModuleId.isNotBlank()) {
            val pkgTail = record.packageOrModuleId.substringAfterLast(".")
                .takeIf { it.length >= 4 && it != "android" && it != "app" }
            if (pkgTail != null) rawCandidates.add(pkgTail)
        }

        val terms = linkedSetOf<String>()
        for (raw in rawCandidates) {
            val normalized = normalizeText(raw)
            val tokens = normalized.split(' ').filter { it.length >= 2 && it !in NOISE_WORDS }
            if (tokens.isNotEmpty()) {
                val joined = tokens.joinToString(" ")
                terms.add(joined)
                val translit = transliterateRuToEn(joined)
                if (translit != joined) terms.add(translit)
                KNOWN_ALIASES[joined]?.forEach { terms.add(it) }
                KNOWN_ALIASES[translit]?.forEach { terms.add(it) }
                for (tok in tokens) {
                    if (tok.length >= 3) {
                        terms.add(tok)
                        val tRu = transliterateRuToEn(tok)
                        if (tRu != tok) terms.add(tRu)
                        KNOWN_ALIASES[tok]?.forEach { terms.add(it) }
                    }
                }
            }
        }
        return terms.toList()
    }

    fun buildChannelSearchUrl(channel: String, query: String?): String {
        return if (!query.isNullOrBlank()) {
            val encoded = URLEncoder.encode(query, "UTF-8")
            "https://t.me/s/$channel?q=$encoded"
        } else {
            "https://t.me/s/$channel"
        }
    }

    /**
     * Parses HTML from `https://t.me/s/<channel>` and returns the newest/highest-version post
     * fuzzily matching [queryTerms].
     */
    fun findBestPost(html: String, channel: String, queryTerms: List<String>): TelegramPostMatch? {
        if (html.isBlank() || queryTerms.isEmpty()) return null
        val blocks = html.split(POST_SPLIT)
        val matches = mutableListOf<TelegramPostMatch>()

        for (block in blocks) {
            val postMeta = DATA_POST.find(block) ?: continue
            val foundChannel = postMeta.groupValues[1]
            val postId = postMeta.groupValues[2].toLongOrNull() ?: continue
            val docTitle = DOC_TITLE.find(block)?.groupValues?.getOrNull(1)
                ?.let { stripHtml(it) }.orEmpty()
            val bodyText = MSG_TEXT.find(block)?.groupValues?.getOrNull(1)
                ?.let { stripHtml(it) }.orEmpty()
            val combined = "$docTitle $bodyText".trim()
            if (combined.isBlank()) continue

            val score = computeFuzzyScore(combined, docTitle, queryTerms)
            if (score < 0.62) continue

            val version = VersionComparator.extractFirstVersion(docTitle)
                ?: VersionComparator.extractFirstVersion(bodyText)
                ?: ""
            matches.add(
                TelegramPostMatch(
                    channel = foundChannel.ifBlank { channel },
                    postId = postId,
                    version = version,
                    matchedTitle = docTitle.ifBlank { bodyText.take(60) },
                    score = score
                )
            )
        }

        if (matches.isEmpty()) return null
        // Prefer strong matches, then highest semantic version, then newest post ID
        return matches.maxWithOrNull { a, b ->
            val aStrong = a.score >= 0.85
            val bStrong = b.score >= 0.85
            if (aStrong != bStrong) return@maxWithOrNull aStrong.compareTo(bStrong)
            if (a.version.isNotBlank() && b.version.isNotBlank()) {
                val vc = VersionComparator.compare(a.version, b.version)
                if (vc != 0) return@maxWithOrNull vc
            } else if (a.version.isNotBlank() != b.version.isNotBlank()) {
                return@maxWithOrNull a.version.isNotBlank().compareTo(b.version.isNotBlank())
            }
            a.postId.compareTo(b.postId)
        }
    }

    internal fun computeFuzzyScore(fullText: String, docTitle: String, queryTerms: List<String>): Double {
        val normText = normalizeText(fullText)
        val normTranslit = transliterateRuToEn(normText)
        val compactText = normText.replace(" ", "")
        val compactTranslit = normTranslit.replace(" ", "")
        val normDoc = normalizeText(docTitle)
        val textTokens = (normText.split(' ') + normTranslit.split(' '))
            .filter { it.length >= 2 }
            .toSet()

        var best = 0.0
        for (rawTerm in queryTerms) {
            val term = normalizeText(rawTerm)
            val termT = transliterateRuToEn(term)
            val compactTerm = termT.replace(" ", "")
            if (compactTerm.length < 3) continue

            // 1. Exact phrase match in document title or text
            if (normDoc.contains(term) || (normDoc.isNotBlank() && transliterateRuToEn(normDoc).contains(termT))) {
                best = maxOf(best, 1.0)
                continue
            }
            if (normText.contains(term) || normTranslit.contains(termT)) {
                best = maxOf(best, 0.94)
                continue
            }
            // 2. Punctuation/space-insensitive match (e.g. "TouchPal" vs "Touch_Pal" / "Touch Pal")
            if (compactText.contains(compactTerm) || compactTranslit.contains(compactTerm)) {
                best = maxOf(best, 0.90)
                continue
            }
            // 3. Token overlap for multi-word queries
            val qTokens = termT.split(' ').filter { it.length >= 2 }
            if (qTokens.size >= 2) {
                val matched = qTokens.count { qt -> textTokens.any { it.contains(qt) || qt.contains(it) } }
                val ratio = matched.toDouble() / qTokens.size
                if (ratio >= 0.5) {
                    best = maxOf(best, 0.65 + ratio * 0.25)
                }
            }
            // 4. Dice bigram similarity against individual tokens (handles typos like "ozon"/"oz0n", "tascer"/"tasker")
            for (tok in textTokens) {
                if (kotlin.math.abs(tok.length - compactTerm.length) <= 3) {
                    val sim = diceSimilarity(tok, compactTerm)
                    if (sim >= 0.62) {
                        best = maxOf(best, sim * 0.88)
                    }
                }
            }
        }
        return best
    }

    internal fun normalizeText(input: String): String =
        input.lowercase()
            .replace(NON_ALNUM, " ")
            .trim()
            .replace(MULTI_WS_REGEX, " ")

    internal fun transliterateRuToEn(input: String): String = buildString(input.length) {
        for (ch in input) {
            append(RU_TO_EN[ch] ?: ch)
        }
    }

    internal fun diceSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.length < 2 || b.length < 2) return 0.0
        val aBigrams = (0 until a.length - 1).map { a.substring(it, it + 2) }.toMutableList()
        val bBigrams = (0 until b.length - 1).map { b.substring(it, it + 2) }
        var intersection = 0
        for (bg in bBigrams) {
            val idx = aBigrams.indexOf(bg)
            if (idx >= 0) {
                intersection++
                aBigrams.removeAt(idx)
            }
        }
        return (2.0 * intersection) / ((a.length - 1) + (b.length - 1))
    }

    private fun stripHtml(raw: String): String =
        raw.replace(BR_TAG_REGEX, " ")
            .replace(TAGS, " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(MULTI_WS_REGEX, " ")
            .trim()
}
