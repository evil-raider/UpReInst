package ru.evilraider.upreinst.util

/**
 * Compares heterogeneous Android/GitHub/4PDA version strings such as:
 * "v1.4.2", "7-0.7.0", "v8.138-6537c16", "1.61.1.350", "V3.8.3.r520.9605640-release", "26.09", "N-1.1".
 */
object VersionComparator {

    private val NUM_REGEX = Regex("\\d+")
    private val DOTTED_REGEX = Regex("""\d+(?:\.\d+)+""")
    private val LEAD_V_REGEX = Regex("""(?i)^v\.?\s*""")
    private val FLAVOR_WORDS_REGEX = Regex(
        """(?i)(?:^|[\s._\-])(?:release|debug|foss|standard|arm64-v8a|armeabi-v7a|x86_64|x86|online)(?=$|[\s._\-])"""
    )
    private val VERSION_IN_TEXT = Regex(
        """(?i)(?:^|[\s_\-/(\[]|v\.?)\s*(\d+(?:\.\d+){1,4})(?!\d|\.\d)"""
    )
    private val VERSION_UNDERSCORE_IN_TEXT = Regex(
        """(?:^|[\s_\-/(\[]|v\.?)(\d+(?:_\d+){2,4})(?!\d|_\d)"""
    )
    private val HASH_SUFFIX = Regex("""-[0-9a-f]{7,40}$""", RegexOption.IGNORE_CASE)
    private val PRERELEASE_REGEX = Regex("""(?i)(?:^|[._\-])(alpha|a|beta|b|rc|pre|mod|r)[\s._\-]?(\d+)?""")

    fun normalize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var s = raw.trim()
        s = s.replace(LEAD_V_REGEX, "")
        s = s.replace(FLAVOR_WORDS_REGEX, "")
        s = s.replace(HASH_SUFFIX, "")
        s = s.trim('-', '_', '.', ' ')
        return s
    }

    /**
     * Extracts numeric token segments representing the primary semantic version.
     * Handles Xposed-Modules-Repo tags like "7-0.7.0" (prefers dotted part "0.7.0").
     */
    fun extractVersionTokens(raw: String?): List<Long> {
        val cleaned = normalize(raw)
        if (cleaned.isBlank()) return emptyList()

        // Prefer a dotted segment if present (e.g., "7-0.7.0" -> "0.7.0", "V3.8.3.r520" -> "3.8.3")
        val dotted = DOTTED_REGEX.find(cleaned)?.value
        val candidate = dotted ?: cleaned
        return NUM_REGEX.findAll(candidate)
            .take(5)
            .mapNotNull { it.value.toLongOrNull() }
            .toList()
    }

    /**
     * Ranks prerelease/mod suffixes after the main dotted version:
     * alpha (1) < beta (2) < rc/pre (3) < stable/none (4) < mod/r (5)
     */
    private fun extractSuffixRank(raw: String?): Pair<Int, Int> {
        val cleaned = normalize(raw)
        val dottedMatch = DOTTED_REGEX.find(cleaned) ?: return 4 to 0
        val tail = cleaned.substring(dottedMatch.range.last + 1)
        if (tail.isBlank()) return 4 to 0
        val m = PRERELEASE_REGEX.find(tail) ?: return 4 to 0
        val kind = when (m.groupValues[1].lowercase()) {
            "alpha", "a" -> 1
            "beta", "b" -> 2
            "rc", "pre" -> 3
            "mod", "r" -> 5
            else -> 4
        }
        val num = m.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
        return kind to num
    }

    /**
     * Returns >0 if [candidate] is newer than [current], 0 if equal, <0 if older.
     */
    fun compare(candidate: String?, current: String?): Int {
        val cNorm = normalize(candidate)
        val curNorm = normalize(current)
        if (cNorm.isBlank() && curNorm.isBlank()) return 0
        if (cNorm.isBlank()) return -1
        if (curNorm.isBlank()) return 1
        if (cNorm.equals(curNorm, ignoreCase = true)) return 0

        val cTokens = extractVersionTokens(cNorm)
        val curTokens = extractVersionTokens(curNorm)
        if (cTokens.isNotEmpty() && curTokens.isNotEmpty()) {
            val maxLen = maxOf(cTokens.size, curTokens.size)
            for (i in 0 until maxLen) {
                val a = cTokens.getOrElse(i) { 0L }
                val b = curTokens.getOrElse(i) { 0L }
                if (a != b) return a.compareTo(b)
            }
            val (cKind, cNum) = extractSuffixRank(cNorm)
            val (curKind, curNum) = extractSuffixRank(curNorm)
            if (cKind != curKind) return cKind.compareTo(curKind)
            if (cNum != curNum) return cNum.compareTo(curNum)
            return 0
        }
        return cNorm.compareTo(curNorm, ignoreCase = true)
    }

    fun isNewer(candidate: String?, current: String?): Boolean = compare(candidate, current) > 0

    fun isSameVersion(a: String?, b: String?): Boolean {
        val aTok = extractVersionTokens(a)
        val bTok = extractVersionTokens(b)
        if (aTok.isEmpty() || bTok.isEmpty()) {
            return normalize(a).equals(normalize(b), ignoreCase = true)
        }
        val maxLen = maxOf(aTok.size, bTok.size)
        for (i in 0 until maxLen) {
            if (aTok.getOrElse(i) { 0L } != bTok.getOrElse(i) { 0L }) return false
        }
        return true
    }

    private val SIZE_OR_UNIT_AFTER_REGEX = Regex(
        """^\s*(?:мб|кб|гб|тб|байт|mb|kb|gb|tb|mib|kib|gib|%|px|dpi|sp|dp)(?![a-zA-Zа-яА-ЯёЁ0-9])""",
        RegexOption.IGNORE_CASE
    )

    fun extractFirstVersion(text: String?): String? {
        if (text.isNullOrBlank()) return null
        for (m in VERSION_IN_TEXT.findAll(text)) {
            val g = m.groups[1] ?: continue
            val tail = text.substring(g.range.last + 1)
            if (SIZE_OR_UNIT_AFTER_REGEX.containsMatchIn(tail)) continue
            return g.value
        }
        return VERSION_UNDERSCORE_IN_TEXT.find(text)?.groupValues?.getOrNull(1)?.replace('_', '.')
    }

    private fun parseIsoEpochMs(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        runCatching { java.time.Instant.parse(trimmed).toEpochMilli() }.getOrNull()?.let { return it }
        runCatching { java.time.ZonedDateTime.parse(trimmed).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
        return null
    }

    /**
     * Returns true when one version string is a single build integer (e.g. "v116", "120", "iconify_nothing_v72")
     * and the other is a multi-segment dotted semver (e.g. "3.4", "1.14.3").
     */
    fun hasSchemeMismatch(a: String?, b: String?): Boolean {
        val aNorm = normalize(a)
        val bNorm = normalize(b)
        if (aNorm.isBlank() || bNorm.isBlank()) return false
        val aHasDot = DOTTED_REGEX.containsMatchIn(aNorm)
        val bHasDot = DOTTED_REGEX.containsMatchIn(bNorm)
        val aTok = extractVersionTokens(aNorm)
        val bTok = extractVersionTokens(bNorm)
        return (aHasDot && aTok.size >= 2 && !bHasDot && bTok.size == 1) ||
            (bHasDot && bTok.size >= 2 && !aHasDot && aTok.size == 1)
    }

    /**
     * Compares a remote release/tag against an installed package version.
     * - If UpReInst already installed [installedReleaseTag] for the current APK (automatically
     *   cleared whenever the APK changes externally), compares against it so hardcoded manifest
     *   versionNames (e.g. Lawndesk "1.0" vs tag "v1.0.17") never re-install in a loop.
     * - When base versions match and the candidate only differs by a `-mod.N`/`-rN` tag suffix
     *   omitted from Android's `versionName` (e.g. "v2.11.7-mod.14" vs "2.11.7"), uses release
     *   timestamp vs `PackageInfo.lastUpdateTime` to avoid infinite re-install loops.
     * - When versioning schemes are incompatible (e.g. GitHub tag "v116" vs APK "3.4"),
     *   uses release publish timestamp vs `PackageInfo.lastUpdateTime` (or single integer vs versionCode).
     */
    fun isReleaseNewer(
        candidateVersion: String?,
        installedVersion: String?,
        releaseEpochMs: Long = 0L,
        installedUpdatedAtEpochMs: Long = 0L,
        installedVersionCode: Long = 0L,
        installedReleaseTag: String = ""
    ): Boolean {
        if (candidateVersion.isNullOrBlank()) return false
        if (installedReleaseTag.isNotBlank() && compare(candidateVersion, installedReleaseTag) <= 0) {
            return false
        }
        if (installedVersion.isNullOrBlank()) return true
        if (hasSchemeMismatch(candidateVersion, installedVersion)) {
            if (releaseEpochMs > 0L && installedUpdatedAtEpochMs > 0L) {
                return releaseEpochMs > installedUpdatedAtEpochMs + 60_000L
            }
            val candNorm = normalize(candidateVersion)
            val candTok = extractVersionTokens(candNorm)
            if (!DOTTED_REGEX.containsMatchIn(candNorm) && candTok.size == 1 && installedVersionCode > 0L) {
                return candTok.first() > installedVersionCode
            }
            return false
        }
        if (isSameVersion(candidateVersion, installedVersion)) {
            val (cKind, _) = extractSuffixRank(candidateVersion)
            val (iKind, iNum) = extractSuffixRank(installedVersion)
            if (cKind == 5 && iKind == 4 && iNum == 0 && releaseEpochMs > 0L && installedUpdatedAtEpochMs > 0L) {
                return releaseEpochMs > installedUpdatedAtEpochMs + 60_000L
            }
        }
        return isNewer(candidateVersion, installedVersion)
    }

    /**
     * Compares an upstream release against a fork release.
     * Falls back to ISO-8601 `published_at` timestamps when one side uses a single build integer
     * (e.g. `v116`, `120`, `iconify_nothing_v72`) and the other uses dotted semver (`v4.1`, `1.14.3`, `v8.0.0`).
     */
    fun isUpstreamNewer(
        upstreamTag: String?,
        forkTag: String?,
        upstreamPublishedAt: String = "",
        forkPublishedAt: String = ""
    ): Boolean {
        if (forkTag.isNullOrBlank()) return true
        if (upstreamTag.isNullOrBlank()) return false
        val upTok = extractVersionTokens(upstreamTag)
        val forkTok = extractVersionTokens(forkTag)
        val schemeMismatch = (upTok.size >= 2 && forkTok.size == 1) ||
            (forkTok.size >= 2 && upTok.size == 1)
        if (schemeMismatch && upstreamPublishedAt.isNotBlank() && forkPublishedAt.isNotBlank()) {
            val upMs = parseIsoEpochMs(upstreamPublishedAt)
            val forkMs = parseIsoEpochMs(forkPublishedAt)
            if (upMs != null && forkMs != null) {
                return upMs > forkMs
            }
            return upstreamPublishedAt > forkPublishedAt
        }
        return isNewer(upstreamTag, forkTag)
    }
}
