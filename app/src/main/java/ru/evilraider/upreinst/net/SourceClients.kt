package ru.evilraider.upreinst.net

import android.os.Build
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.EntryType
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
    val htmlUrl: String = ""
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
        githubToken: String = ""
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
        val assets = releaseObj.optJSONArray("assets") ?: JSONArray()
        val picked = pickBestAsset(assets, entryType, assetRegex)
        ReleaseInfo(
            tag = tag,
            name = name,
            assetUrl = picked?.first.orEmpty(),
            assetName = picked?.second.orEmpty(),
            htmlUrl = htmlUrl
        )
    }

    fun pickBestAsset(
        assets: JSONArray,
        entryType: EntryType,
        assetRegex: String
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

        // 1. User regex filter
        if (assetRegex.isNotBlank()) {
            val regex = runCatching { Regex(assetRegex, RegexOption.IGNORE_CASE) }.getOrNull()
            if (regex != null) {
                val regexMatched = extFiltered.filter { regex.containsMatchIn(it.second) }
                if (regexMatched.isNotEmpty()) {
                    return pickByAbiAndRelease(regexMatched)
                }
            }
        }

        return pickByAbiAndRelease(extFiltered)
    }

    private fun pickByAbiAndRelease(candidates: List<Pair<String, String>>): Pair<String, String> {
        if (candidates.size == 1) return candidates.first()
        val nonDebug = candidates.filterNot { it.second.contains("debug", ignoreCase = true) }
            .ifEmpty { candidates }
        val nonUnsigned = nonDebug.filterNot { it.second.contains("unsigned", ignoreCase = true) }
            .ifEmpty { nonDebug }

        val abis = runCatching { Build.SUPPORTED_ABIS.toList() }.getOrDefault(listOf("arm64-v8a"))
        for (abi in abis) {
            val abiHit = nonUnsigned.firstOrNull { it.second.contains(abi, ignoreCase = true) }
            if (abiHit != null) return abiHit
        }
        val universal = nonUnsigned.firstOrNull {
            it.second.contains("universal", ignoreCase = true) ||
                it.second.contains("release", ignoreCase = true)
        }
        return universal ?: nonUnsigned.first()
    }

    fun fetchRuStoreVersion(packageName: String): Result<String> = runCatching {
        require(packageName.isNotBlank()) { "Пустой packageName" }
        val url = "https://backapi.rustore.ru/applicationData/overallInfo/$packageName"
        val text = executeGet(url).getOrThrow()
        val body = JSONObject(text).optJSONObject("body")
            ?: throw IllegalStateException("Пустой ответ RuStore API")
        val ver = body.optString("versionName").trim()
        if (ver.isBlank()) throw IllegalStateException("RuStore не вернул versionName")
        ver
    }

    fun fetchDirectHeadSignature(url: String): Result<String> = runCatching {
        val req = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", UA)
            .build()
        http.newCall(req).execute().use { resp ->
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

        val parsed = parseFourPdaTopicHtml(html, record.fourPdaKeyword)
        if (parsed.first == null && parsed.second == null) {
            val hint = if (cookie.isBlank()) "Нет куки 4PDA (войди в Настройках)" else "По ключу не найдено"
            return FourPdaCheckResult(null, null, officialVersionHint, true, "4PDA: $hint")
        }

        val foundVer = parsed.first
        val dlUrl = parsed.second
        val isAutoMatch = foundVer != null &&
            dlUrl != null &&
            officialVersionHint != null &&
            VersionComparator.isSameVersion(foundVer, officialVersionHint) &&
            cookie.isNotBlank()

        val msg = when {
            isAutoMatch -> "4PDA: мод $foundVer совпадает с офиц. $officialVersionHint"
            foundVer != null && officialVersionHint != null ->
                "4PDA: мод $foundVer ≠ офиц. $officialVersionHint — проверь вручную"
            foundVer != null && record.installedVersion.isNotBlank() &&
                VersionComparator.isNewer(foundVer, record.installedVersion) ->
                "4PDA: найдена $foundVer (уст. ${record.installedVersion})"
            foundVer != null -> "4PDA: найдена $foundVer"
            else -> "4PDA: есть ссылка, но версия не распознана"
        }
        return FourPdaCheckResult(
            foundVersion = foundVer,
            downloadUrl = dlUrl,
            officialVersion = officialVersionHint,
            requiresManual = !isAutoMatch,
            message = msg
        )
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
        githubToken: String = ""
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
        http.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val bytes = resp.body?.bytes() ?: return@use ""
            val isFourPda = url.contains("4pda.to", ignoreCase = true)
            val contentType = resp.header("Content-Type").orEmpty()
            val charset = if (isFourPda || contentType.contains("1251", ignoreCase = true)) {
                WINDOWS_1251
            } else {
                Charsets.UTF_8
            }
            String(bytes, charset)
        }
    }
}
