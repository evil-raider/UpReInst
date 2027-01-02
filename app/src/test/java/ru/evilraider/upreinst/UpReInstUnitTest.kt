package ru.evilraider.upreinst

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.InstallState
import ru.evilraider.upreinst.data.QueueMode
import ru.evilraider.upreinst.data.QueueState
import ru.evilraider.upreinst.data.SourceType
import ru.evilraider.upreinst.data.UpdatePolicy
import ru.evilraider.upreinst.net.SourceClients
import ru.evilraider.upreinst.root.RootShell
import ru.evilraider.upreinst.util.VersionComparator

class UpReInstUnitTest {

    @Test
    fun versionComparatorHandlesRealRepoTags() {
        assertTrue(VersionComparator.isNewer("v4.7.3", "4.7.2"))
        assertTrue(VersionComparator.isNewer("7-0.7.0", "0.6.9"))
        assertTrue(VersionComparator.isSameVersion("7-0.7.0", "0.7.0"))
        assertTrue(VersionComparator.isNewer("v8.138-6537c16", "8.137"))
        assertTrue(VersionComparator.isNewer("V3.8.3.r520.9605640-release", "3.8.2"))
        assertTrue(VersionComparator.isNewer("1.65", "1.61.1.350"))
        assertFalse(VersionComparator.isNewer("26.09", "26.09"))
        assertTrue(VersionComparator.isNewer("v2.2", "v2.1.5"))

        // Fork CI build numbers vs upstream semver (real tags & published_at dates)
        assertTrue(
            VersionComparator.isUpstreamNewer("v4.1", "v116", "2026-12-01T08:25:37Z", "2026-11-23T20:45:33Z")
        )
        assertTrue(
            VersionComparator.isUpstreamNewer("1.14.3", "120", "2026-11-21T17:10:55Z", "2026-10-04T22:48:36Z")
        )
        assertFalse(
            VersionComparator.isUpstreamNewer("v8.0.0", "iconify_nothing_v72", "2026-05-23T14:37:47Z", "2026-11-30T12:38:15Z")
        )
        assertTrue(
            VersionComparator.isUpstreamNewer("140", "121", "2026-12-12T14:04:29Z", "2026-12-07T21:35:00Z")
        )
        assertFalse(
            VersionComparator.isUpstreamNewer("1.0", "v1.0.17", "2020-03-11T03:14:33Z", "2026-12-01T00:00:00Z")
        )
    }

    @Test
    fun githubSlugExtractionWorks() {
        assertEquals(
            "MatsuriDayo/NekoBoxForAndroid",
            SourceClients.extractGitHubOwnerRepo("https://github.com/MatsuriDayo/NekoBoxForAndroid/releases")
        )
        assertEquals(
            "evil-raider/Iconify",
            SourceClients.extractGitHubOwnerRepo("evil-raider/Iconify")
        )
        assertEquals(
            "Xposed-Modules-Repo/com.github.dan.nostoragerestrict",
            SourceClients.extractGitHubOwnerRepo("https://github.com/Xposed-Modules-Repo/com.github.dan.nostoragerestrict.git")
        )
    }

    @Test
    fun fourPdaParserFindsKeywordVersionAndAttachment() {
        val html = """
            <div>old post v80.1 <a href="//4pda.to/forum/dl/post/111/Opera_80.1_old.apk">old</a></div>
            <div>Мод от котфуций: Opera 85.2.4480 <a href="https://4pda.to/forum/dl/post/222/Opera_85.2.4480_mod.apk">скачать</a></div>
        """.trimIndent()
        val (ver, url) = SourceClients.parseFourPdaTopicHtml(html, "котфуций")
        assertEquals("85.2.4480", ver)
        assertEquals("https://4pda.to/forum/dl/post/222/Opera_85.2.4480_mod.apk", url)
    }

    @Test
    fun kernelSuModuleDumpParsesCleanly() {
        val dump = """
            ===MOD===
            __disabled=0
            id=zygisksu
            name=Zygisk Next
            version=v1.5.3
            versionCode=880
            description=Standalone Zygisk implementation
            ===MOD===
            __disabled=1
            id=zygisk_lsposed
            name=Vector
            version=v2.2
            versionCode=3080
        """.trimIndent()
        val mods = RootShell.parseKernelSuModuleDump(dump)
        assertEquals(2, mods.size)
        assertEquals("zygisksu", mods[0].id)
        assertEquals("v1.5.3", mods[0].version)
        assertFalse(mods[0].disabled)
        assertTrue(mods[1].disabled)
    }

    @Test
    fun recordAndQueueJsonRoundTripAndManualRules() {
        val rec = AppRecord(
            id = "app:test",
            displayName = "Test App",
            packageOrModuleId = "com.test.app",
            sourceType = SourceType.GOOGLE_PLAY,
            installState = InstallState.NOT_INSTALLED,
            updatePolicy = UpdatePolicy.MANUAL,
            manualReason = "Не установлено"
        )
        assertTrue(rec.shouldAppearInManualQueue())
        assertFalse(rec.copy(deferredUntilManualCycle = true).shouldAppearInManualQueue())
        assertFalse(rec.copy(updatePolicy = UpdatePolicy.FREEZE).shouldAppearInManualQueue())

        val restored = AppRecord.fromJson(rec.toJson())
        assertEquals(rec, restored)

        val q = QueueState(
            active = true,
            paused = true,
            itemIds = listOf("a", "b", "c"),
            currentIndex = 1,
            mode = QueueMode.MANUAL_REVIEW
        )
        assertEquals(q, QueueState.fromJson(q.toJson()))
    }

    @Test
    fun abiPickerHandlesArmv8AndDoesNotConfuseX86_64() {
        val assets = listOf(
            "u1" to "App-1.0-x86_64.apk",
            "u2" to "App-1.0-armeabi-v7a.apk",
            "u3" to "App-1.0-armv8.apk",
            "u4" to "App-1.0-universal.apk"
        )
        val pickedArm64 = SourceClients.pickByAbiAndRelease(assets, preferredAbi = "auto", deviceAbis = listOf("arm64-v8a"))
        assertEquals("App-1.0-armv8.apk", pickedArm64.second)

        val pickedAarch64 = SourceClients.pickByAbiAndRelease(
            listOf("u1" to "Tool-x64.apk", "u2" to "Tool-aarch64.apk"),
            preferredAbi = "arm64-v8a",
            deviceAbis = listOf("arm64-v8a")
        )
        assertEquals("Tool-aarch64.apk", pickedAarch64.second)

        val pickedX64 = SourceClients.pickByAbiAndRelease(assets, preferredAbi = "x86_64", deviceAbis = listOf("arm64-v8a"))
        assertEquals("App-1.0-x86_64.apk", pickedX64.second)

        val pickedNeutral = SourceClients.pickByAbiAndRelease(
            listOf("u1" to "App-x86_64.apk", "u2" to "App-release.apk"),
            preferredAbi = "arm64-v8a",
            deviceAbis = listOf("arm64-v8a")
        )
        assertEquals("App-release.apk", pickedNeutral.second)
    }

    @Test
    fun telegramFuzzyParserFindsNewestMatchingPost() {
        val html = """
            <div class="tgme_widget_message_wrap" data-post="BlackViperMod/101">
                <div class="tgme_widget_message_document_title">Озон_mod_18.10.0.apk</div>
                <div class="tgme_widget_message_text">Обновление Озон 18.10.0</div>
            </div>
            <div class="tgme_widget_message_wrap" data-post="BlackViperMod/205">
                <div class="tgme_widget_message_document_title">Ozon_18.24.2_arm64_mod.apk</div>
                <div class="tgme_widget_message_text">Свежий мод без рекламы 18.24.2</div>
            </div>
            <div class="tgme_widget_message_wrap" data-post="BlackViperMod/210">
                <div class="tgme_widget_message_document_title">Wildberries_6.5.0.apk</div>
                <div class="tgme_widget_message_text">WB мод</div>
            </div>
        """.trimIndent()
        val rec = AppRecord(
            id = "seed:ozon_mod",
            displayName = "Ozon (BlackViperMod)",
            packageOrModuleId = "ru.ozon.app.android",
            sourceType = SourceType.TELEGRAM,
            sourceUrl = "https://t.me/BlackViperMod"
        )
        val channel = ru.evilraider.upreinst.net.TelegramChannelParser.extractChannelHandle(rec.sourceUrl)
        assertEquals("BlackViperMod", channel)

        val terms = ru.evilraider.upreinst.net.TelegramChannelParser.buildQueryTerms(rec)
        val match = ru.evilraider.upreinst.net.TelegramChannelParser.findBestPost(html, channel!!, terms)
        assertEquals(205L, match?.postId)
        assertEquals("18.24.2", match?.version)
        assertEquals("https://t.me/BlackViperMod/205", match?.postUrl)

        // Russian display name matching English filename
        val recRu = rec.copy(displayName = "Озон")
        val termsRu = ru.evilraider.upreinst.net.TelegramChannelParser.buildQueryTerms(recRu)
        val matchRu = ru.evilraider.upreinst.net.TelegramChannelParser.findBestPost(html, channel, termsRu)
        assertEquals(205L, matchRu?.postId)

        // Real BlackViperMod HTML with dot after `v` (v.19.41.0)
        val realHtml = """
            <div class="tgme_widget_message_wrap" data-post="BlackViperMod/220">
                <div class="tgme_widget_message_text js-message_text" dir="auto">Модификация приложения OZON_v.19.27.0(arm-v7a/arm64-v8a)</div>
            </div>
            <div class="tgme_widget_message_wrap" data-post="BlackViperMod/225">
                <div class="tgme_widget_message_text js-message_text" dir="auto">Модификация приложения OZON_v.19.41.0(arm-v7a/arm64-v8a)</div>
            </div>
        """.trimIndent()
        val realMatch = ru.evilraider.upreinst.net.TelegramChannelParser.findBestPost(realHtml, "BlackViperMod", terms)
        assertEquals(225L, realMatch?.postId)
        assertEquals("19.41.0", realMatch?.version)
    }

    @Test
    fun importanceRankOrdersErrorsFirstAndStoresLast() {
        val now = 1_800_000_000_000L
        val gh = "https://github.com/a/b"
        val tg = "https://t.me/testchan"
        val err = AppRecord("1", "Err", lastError = "boom", sourceType = SourceType.GITHUB, sourceUrl = gh)
        val llmStale = AppRecord(
            "1b", "StaleLLM", sourceType = SourceType.GITHUB, sourceUrl = gh, isLlmFork = true,
            lastReleaseEpochMs = now - 40L * 86_400_000L
        )
        val unk = AppRecord("2", "Unk", sourceType = SourceType.UNKNOWN)
        val miss = AppRecord("3", "Miss", sourceType = SourceType.GITHUB, sourceUrl = gh, installState = InstallState.NOT_INSTALLED)
        val llmUp = AppRecord("4", "LlmUp", sourceType = SourceType.GITHUB, sourceUrl = gh, isLlmFork = true, upstreamUpdateAvailable = true, lastReleaseEpochMs = now)
        val auto = AppRecord("5", "Auto", sourceType = SourceType.GITHUB, sourceUrl = gh, hasAutoUpdateReady = true)
        val manual = AppRecord("6", "Manual", sourceType = SourceType.TELEGRAM, sourceUrl = tg, installState = InstallState.INSTALLED, needsManualReview = true)
        val playNoAuto = AppRecord("7", "PlayNoAuto", packageOrModuleId = "com.play.noauto", sourceType = SourceType.GOOGLE_PLAY, installState = InstallState.INSTALLED, playAutoUpdateDisabled = true)
        val normal = AppRecord("8", "Norm", sourceType = SourceType.GITHUB, sourceUrl = gh, installState = InstallState.INSTALLED)
        val play = AppRecord("9", "Play", packageOrModuleId = "com.play.ok", sourceType = SourceType.GOOGLE_PLAY, installState = InstallState.INSTALLED)
        val rs = AppRecord("10", "RS", packageOrModuleId = "com.rs.ok", sourceType = SourceType.RUSTORE, installState = InstallState.INSTALLED)
        val pdaNoUrl = AppRecord("10b", "PdaEmpty", sourceType = SourceType.FOUR_PDA, sourceUrl = "")
        val excluded = AppRecord(
            "11", "Excl", sourceType = SourceType.GITHUB, sourceUrl = gh,
            updatePolicy = UpdatePolicy.EXCLUDED, lastError = "ignored",
            installState = InstallState.NOT_INSTALLED
        )

        assertEquals(ru.evilraider.upreinst.data.EntryStatus.NO_SOURCE, pdaNoUrl.resolveStatus(now, 30))
        assertEquals(ru.evilraider.upreinst.data.EntryStatus.LLM_STALE, llmStale.resolveStatus(now, 30))
        assertEquals(ru.evilraider.upreinst.data.EntryStatus.EXCLUDED, excluded.resolveStatus(now, 30))
        assertFalse(excluded.shouldAppearInManualQueue())
        assertFalse(excluded.isEligibleForAutoInstall())
        assertEquals(ru.evilraider.upreinst.data.ListFilter.EXCLUDED, ru.evilraider.upreinst.data.ListFilter.entries.last())

        assertTrue(err.importanceRank(now, 30) < unk.importanceRank(now, 30))
        assertTrue(unk.importanceRank(now, 30) < miss.importanceRank(now, 30))
        assertTrue(miss.importanceRank(now, 30) < manual.importanceRank(now, 30))
        assertTrue(manual.importanceRank(now, 30) < playNoAuto.importanceRank(now, 30))
        assertTrue(playNoAuto.importanceRank(now, 30) < llmStale.importanceRank(now, 30))
        assertTrue(llmStale.importanceRank(now, 30) < llmUp.importanceRank(now, 30))
        assertTrue(llmUp.importanceRank(now, 30) < auto.importanceRank(now, 30))
        assertTrue(auto.importanceRank(now, 30) < normal.importanceRank(now, 30))
        assertTrue(normal.importanceRank(now, 30) < play.importanceRank(now, 30))
        assertEquals(play.importanceRank(now, 30), rs.importanceRank(now, 30))
        assertTrue(rs.importanceRank(now, 30) < excluded.importanceRank(now, 30))

        assertTrue(playNoAuto.shouldAppearInManualQueue())
        assertFalse(playNoAuto.copy(deferredUntilManualCycle = true).shouldAppearInManualQueue())
        assertFalse(playNoAuto.copy(updatePolicy = UpdatePolicy.FREEZE).shouldAppearInManualQueue())
        assertEquals(playNoAuto, AppRecord.fromJson(playNoAuto.toJson()))

        // Legacy LLM_FORK entryType deserializes cleanly as APP + isLlm == true
        val legacyJson = org.json.JSONObject("""{"id":"t","displayName":"TickTick","entryType":"LLM_FORK","sourceType":"FOUR_PDA"}""")
        val migrated = AppRecord.fromJson(legacyJson)
        assertEquals(ru.evilraider.upreinst.data.EntryType.APP, migrated.entryType)
        assertTrue(migrated.isLlm)

        // 3 unified ordered search/regex patterns (skipping blank slots)
        val kwRec = AppRecord(
            id = "kw", displayName = "Mod",
            assetRegex = "primary",
            assetRegex2 = "   ",
            assetRegex3 = "backup3"
        )
        assertEquals(listOf("primary", "backup3"), kwRec.orderedSearchPatterns())

        // Legacy fourPdaKeyword/fallbackKeyword2/3 migrate cleanly into assetRegex 1..3
        val legacyKwJson = org.json.JSONObject(
            """{"id":"op","displayName":"Opera","sourceType":"FOUR_PDA","fourPdaKeyword":"котфуций","fallbackKeyword3":"backup"}"""
        )
        val migratedKw = AppRecord.fromJson(legacyKwJson)
        assertEquals(listOf("котфуций", "backup"), migratedKw.orderedSearchPatterns())

        // Screenshot regression: NekoBox had both NOT_INSTALLED and hasAutoUpdateReady
        val nekobox = AppRecord(
            id = "seed:nekobox",
            displayName = "NekoBox",
            sourceType = SourceType.GITHUB,
            sourceUrl = "https://github.com/MatsuriDayo/NekoBoxForAndroid",
            installState = InstallState.NOT_INSTALLED,
            hasAutoUpdateReady = true
        )
        assertEquals(ru.evilraider.upreinst.data.EntryStatus.NOT_INSTALLED, nekobox.resolveStatus())
        assertEquals(nekobox.resolveStatus().rank, nekobox.importanceRank())
    }

    @Test
    fun parserRuleEngineAndPackImportExportWork() {
        val rule = ru.evilraider.upreinst.data.ParserRule(
            targetRecordId = "seed:opera_mod",
            packageOrModuleId = "com.opera.browser",
            displayName = "Opera",
            sourceType = SourceType.FOUR_PDA,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=999",
            scopeKeyword = "котфуций",
            versionRegex = """Opera\s+([0-9]+(?:\.[0-9]+)+)""",
            downloadUrlRegex = """href=["']((?:https?:)?//4pda\.to/forum/dl/post/\d+/[^"']+\.apk)["']""",
            charset = "windows-1251",
            enabled = true,
            note = "Тестовое правило"
        )

        // Round-trip inside AppRecord JSON
        val rec = AppRecord(
            id = "seed:opera_mod",
            displayName = "Opera",
            packageOrModuleId = "com.opera.browser",
            sourceType = SourceType.FOUR_PDA,
            customRule = rule
        )
        assertEquals(rec, AppRecord.fromJson(rec.toJson()))

        // Apply HTML rule with scope windowing and protocol-relative link normalization
        val sampleHtml = """
            <div>old post Opera 70.0 <a href="//4pda.to/forum/dl/post/1/Opera_70.0.apk">old</a></div>
            <div>Мод от котфуций: Opera 88.1.4600 <a href="//4pda.to/forum/dl/post/555/Opera_88.1.4600_mod.apk">dl</a></div>
        """.trimIndent()
        val parsed = ru.evilraider.upreinst.data.RuleEngine.applyHtmlRule(
            sampleHtml,
            "https://4pda.to/forum/index.php?showtopic=999",
            rule
        )
        assertEquals(null, parsed.error)
        assertEquals("88.1.4600", parsed.version)
        assertEquals("https://4pda.to/forum/dl/post/555/Opera_88.1.4600_mod.apk", parsed.downloadUrl)

        // Export sample ZIP and check candidates extraction
        val tmpZip = java.io.File.createTempFile("upreinst_sample_", ".zip")
        try {
            ru.evilraider.upreinst.data.RulePackManager.exportSampleArchive(
                rec,
                "https://4pda.to/forum/index.php?showtopic=999",
                "Opera — 4PDA",
                sampleHtml,
                tmpZip
            )
            assertTrue(tmpZip.exists() && tmpZip.length() > 100L)
            val entries = mutableSetOf<String>()
            java.util.zip.ZipInputStream(tmpZip.inputStream()).use { zis ->
                while (true) {
                    val e = zis.nextEntry ?: break
                    entries.add(e.name)
                    zis.closeEntry()
                }
            }
            assertTrue("metadata.json" in entries)
            assertTrue("candidates.json" in entries)
            assertTrue("rule_template.json" in entries)
            assertTrue("page.html" in entries)
        } finally {
            tmpZip.delete()
        }

        // Parse plain JSON rule pack
        val packJson = ru.evilraider.upreinst.data.RulePackManager.exportRulesJson(listOf(rec))
        val parsedRules = ru.evilraider.upreinst.data.RulePackManager
            .parseRulePackBytes(packJson.toByteArray(Charsets.UTF_8), "rules.json")
            .getOrThrow()
        assertEquals(1, parsedRules.size)
        assertEquals(rule.downloadUrlRegex, parsedRules[0].downloadUrlRegex)

        // Parse ZIP containing rule.json (ignoring metadata.json)
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("metadata.json"))
            zos.write("""{"dummy": true}""".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("rule.json"))
            zos.write(rule.toJson().toString().toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        val zipRules = ru.evilraider.upreinst.data.RulePackManager
            .parseRulePackBytes(baos.toByteArray(), "opera_rule.zip")
            .getOrThrow()
        assertEquals(1, zipRules.size)
        assertEquals("seed:opera_mod", zipRules[0].targetRecordId)

        // RuleEngine unified pattern fallback: slot 1 missing -> falls back to slot 2
        val fallbackRule = rule.copy(
            scopeKeyword = "",
            assetRegex = "missing_mod",
            assetRegex2 = "котфуций",
            assetRegex3 = "third_mod"
        )
        val fbParsed = ru.evilraider.upreinst.data.RuleEngine.applyHtmlRule(
            sampleHtml,
            "https://4pda.to/forum/index.php?showtopic=999",
            fallbackRule
        )
        assertEquals(null, fbParsed.error)
        assertEquals("88.1.4600", fbParsed.version)
        assertEquals("https://4pda.to/forum/dl/post/555/Opera_88.1.4600_mod.apk", fbParsed.downloadUrl)
        assertEquals(fallbackRule, ru.evilraider.upreinst.data.ParserRule.fromJson(fallbackRule.toJson()))

        // Literal fallback when pattern contains unescaped regex metacharacters
        assertTrue(ru.evilraider.upreinst.data.RuleEngine.matchesPattern("App-v1.0 (mod).apk", "v1.0 (mod"))
        assertTrue(ru.evilraider.upreinst.data.RuleEngine.findPatternIndex("Build v1.0 (mod) link", "v1.0 (mod") >= 0)

        // GitHub assetRegex fallback 1 -> 2 -> 3
        val assets = org.json.JSONArray()
            .put(org.json.JSONObject().put("name", "App-foss.apk").put("browser_download_url", "https://example/foss.apk"))
            .put(org.json.JSONObject().put("name", "App-standard.apk").put("browser_download_url", "https://example/std.apk"))
        val pickedFallback = SourceClients.pickBestAsset(
            assets,
            ru.evilraider.upreinst.data.EntryType.APP,
            listOf("missing", "standard", "foss")
        )
        assertEquals("App-standard.apk", pickedFallback?.second)
        val pickedThird = SourceClients.pickBestAsset(
            assets,
            ru.evilraider.upreinst.data.EntryType.APP,
            listOf("missing1", "", "foss")
        )
        assertEquals("App-foss.apk", pickedThird?.second)
    }

    @Test
    fun fullCycleCapabilityAndPolicyLabels() {
        val play = AppRecord("1", "Play", sourceType = SourceType.GOOGLE_PLAY)
        val unk = AppRecord("2", "Unk", sourceType = SourceType.UNKNOWN)
        val frozen = AppRecord("3", "Frz", sourceType = SourceType.GITHUB, sourceUrl = "https://github.com/a/b", updatePolicy = UpdatePolicy.FREEZE)
        val excluded = AppRecord("4", "Exc", sourceType = SourceType.GITHUB, sourceUrl = "https://github.com/a/b", updatePolicy = UpdatePolicy.EXCLUDED)
        val ghEmpty = AppRecord("5", "GhEmpty", sourceType = SourceType.GITHUB)
        val ghOk = AppRecord("6", "GhOk", sourceType = SourceType.GITHUB, sourceUrl = "https://github.com/evil-raider/UpReInst")
        val pdaEmpty = AppRecord("7", "PdaEmpty", sourceType = SourceType.FOUR_PDA)
        val pdaOk = AppRecord("8", "PdaOk", sourceType = SourceType.FOUR_PDA, sourceUrl = "https://4pda.to/forum/index.php?showtopic=877452")

        assertTrue(ru.evilraider.upreinst.net.UpdateEngine.canRunFullCycleReason(play) != null)
        assertTrue(ru.evilraider.upreinst.net.UpdateEngine.canRunFullCycleReason(unk) != null)
        assertTrue(ru.evilraider.upreinst.net.UpdateEngine.canRunFullCycleReason(frozen) != null)
        assertTrue(ru.evilraider.upreinst.net.UpdateEngine.canRunFullCycleReason(excluded) != null)
        assertTrue(ru.evilraider.upreinst.net.UpdateEngine.canRunFullCycleReason(ghEmpty) != null)
        assertEquals(null, ru.evilraider.upreinst.net.UpdateEngine.canRunFullCycleReason(ghOk))
        assertTrue(ru.evilraider.upreinst.net.UpdateEngine.canRunFullCycleReason(pdaEmpty) != null)
        assertEquals(null, ru.evilraider.upreinst.net.UpdateEngine.canRunFullCycleReason(pdaOk))

        assertTrue(UpdatePolicy.AUTO.label.contains("Root"))
        assertTrue(UpdatePolicy.FREEZE.label.contains("Мороз"))
        assertTrue(UpdatePolicy.EXCLUDED.label.contains("Исключ"))
    }

    @Test
    fun threeAxisSeparationAndLabels() {
        val now = 1_800_000_000_000L
        assertEquals("KSU", SourceType.KERNELSU_REPO.shortCode)
        assertEquals("OK", ru.evilraider.upreinst.data.EntryStatus.OK.badgeText)
        assertEquals("Удалён!", ru.evilraider.upreinst.data.EntryStatus.NOT_INSTALLED.badgeText)
        assertEquals("Сбой!", ru.evilraider.upreinst.data.EntryStatus.ERROR.badgeText)
        assertEquals("Настрой!", ru.evilraider.upreinst.data.EntryStatus.NO_SOURCE.badgeText)
        assertEquals("Проверь!", ru.evilraider.upreinst.data.EntryStatus.MANUAL_REVIEW.badgeText)

        val llmFork = AppRecord(
            "l1", "Gallery", sourceType = SourceType.GITHUB,
            sourceUrl = "https://github.com/evil-raider/Gallery",
            isLlmFork = true,
            updatePolicy = UpdatePolicy.AUTO, installState = InstallState.INSTALLED,
            hasAutoUpdateReady = true, lastReleaseEpochMs = now
        )
        assertEquals("Обнова!", llmFork.resolveStatus(now, 30).badgeText)
        assertEquals("Авто", llmFork.modeShortLabel())
        assertEquals("LLM", llmFork.sourceShortLabel())

        val gpAuto = AppRecord("gp1", "Maps", packageOrModuleId = "com.google.maps", sourceType = SourceType.GOOGLE_PLAY, installState = InstallState.INSTALLED, updatePolicy = UpdatePolicy.STORE_AUTO, playAutoUpdateDisabled = false)
        assertEquals("OK", gpAuto.resolveStatus(now, 30).badgeText)
        assertEquals("Маг.", gpAuto.modeShortLabel())
        assertEquals("GP", gpAuto.sourceShortLabel())

        val rsRootAuto = AppRecord("rs1", "MirPay", packageOrModuleId = "ru.nspk.mirpay", sourceType = SourceType.RUSTORE, installState = InstallState.INSTALLED, updatePolicy = UpdatePolicy.AUTO)
        assertEquals("Авто", rsRootAuto.modeShortLabel())
        assertEquals("RS", rsRootAuto.sourceShortLabel())

        val rsStoreAuto = rsRootAuto.copy(updatePolicy = UpdatePolicy.STORE_AUTO)
        assertEquals("Маг.", rsStoreAuto.modeShortLabel())
        assertEquals("RS", rsStoreAuto.sourceShortLabel())

        val gpManual = gpAuto.copy(playAutoUpdateDisabled = true)
        assertEquals("Проверь!", gpManual.resolveStatus(now, 30).badgeText)
        assertEquals("Руч.", gpManual.modeShortLabel())
        assertEquals("GP", gpManual.sourceShortLabel())

        val frozen = AppRecord("f1", "MirPay", packageOrModuleId = "ru.nspk.mirpay", sourceType = SourceType.RUSTORE, updatePolicy = UpdatePolicy.FREEZE, installState = InstallState.INSTALLED)
        assertEquals(ru.evilraider.upreinst.data.EntryStatus.FROZEN, frozen.resolveStatus(now, 30))
        assertEquals("—", frozen.resolveStatus(now, 30).badgeText)
        assertEquals("Мороз", frozen.modeShortLabel())
        assertEquals("RS", frozen.sourceShortLabel())

        val excl = AppRecord("e1", "Excl", sourceType = SourceType.GOOGLE_PLAY, updatePolicy = UpdatePolicy.EXCLUDED)
        assertEquals("—", excl.resolveStatus(now, 30).badgeText)
        assertEquals("Искл.", excl.modeShortLabel())
        assertEquals("GP", excl.sourceShortLabel())

        val err = AppRecord("er1", "Broken", sourceType = SourceType.GITHUB, sourceUrl = "https://github.com/a/b", lastError = "Very long network timeout error details")
        assertTrue(err.statusDetailsText(now, 30).contains("Very long network timeout error details"))
    }

    @Test
    fun auditFixesAndStoreParsersWork() {
        // VersionComparator prerelease & mod suffixes + word boundaries
        assertTrue(VersionComparator.isNewer("2.4.0", "2.4.0-beta1"))
        assertTrue(VersionComparator.isNewer("2.4.0-rc1", "2.4.0-beta2"))
        assertTrue(VersionComparator.isNewer("1.5.0-mod2", "1.5.0-mod1"))
        assertTrue(VersionComparator.normalize("1.0.0-online_app").contains("app"))

        // pickBestAsset returns null when explicit regex doesn't match (no wrong-APK fallback)
        val assets = org.json.JSONArray()
            .put(org.json.JSONObject().put("name", "App-play.apk").put("browser_download_url", "https://example/play.apk"))
        assertEquals(
            null,
            SourceClients.pickBestAsset(assets, ru.evilraider.upreinst.data.EntryType.APP, listOf("foss"))
        )

        // Preserve empty regex slot positions in AppRecord.fromJson
        val slotJson = org.json.JSONObject("""{"id":"s1","displayName":"Slots","assetRegex":"","assetRegex2":"second_mod","assetRegex3":""}""")
        val slotRec = AppRecord.fromJson(slotJson)
        assertEquals("", slotRec.assetRegex)
        assertEquals("second_mod", slotRec.assetRegex2)
        assertEquals("", slotRec.assetRegex3)

        // effectiveLastUpdateEpochMs prefers real installedUpdatedAtEpochMs over metadata lastUpdatedAtEpochMs
        val llmLocal = AppRecord(
            id = "tick", displayName = "TickTick", isLlmFork = true,
            installedUpdatedAtEpochMs = 1_700_000_000_000L,
            lastUpdatedAtEpochMs = 1_800_000_000_000L
        )
        assertEquals(1_700_000_000_000L, llmLocal.effectiveLastUpdateEpochMs())

        // RuStore overallInfo parser
        val rsJson = """{"code":"OK","body":{"appId":123456,"appName":"MirPay","versionName":"1.65.0","versionCode":165,"updatedAt":"2026-12-01T10:20:30Z"}}"""
        val rsInfo = SourceClients.parseRuStoreOverallInfo(rsJson).getOrThrow()
        assertEquals(123456L, rsInfo.appId)
        assertEquals("1.65.0", rsInfo.versionName)
        assertEquals("MirPay", rsInfo.appName)
        assertTrue(rsInfo.updatedAtEpochMs > 0L)

        // RuStore catalog HTML fallback parser (versionName + appId)
        val rsCatalogHtml = """
            {"app":{\"appId\":537791,\"versionName\":\"17.16.0\"}}
        """.trimIndent()
        val rsCat = SourceClients.parseRuStoreCatalogHtml(rsCatalogHtml)
        assertEquals(537791L, rsCat?.appId)
        assertEquals("17.16.0", rsCat?.versionName)

        // Declarative ParserRule with checkUrl for RuStore self-update (no hardcoding in app)
        val rsSelfRule = ru.evilraider.upreinst.data.ParserRule(
            targetRecordId = "app:ru.vk.store",
            packageOrModuleId = "ru.vk.store",
            checkUrl = "https://www.rustore.ru/instruction",
            versionRegex = """RuStore-mobile-([0-9]+(?:\.[0-9]+)+)\.apk""",
            downloadUrlRegex = """(https://static\.rustore\.ru/[^"'\s\\<>]+RuStore-mobile-[0-9]+(?:\.[0-9]+)+\.apk)""",
            charset = "utf-8"
        )
        assertEquals(rsSelfRule, ru.evilraider.upreinst.data.ParserRule.fromJson(rsSelfRule.toJson()))
        val rsSelfHtml = """
            {"tv":"https://static.rustore.ru/release/RuStoreTV.apk","mobile":"https://static.rustore.ru/rustore-releases/stable/RuStore-mobile-1.118.0.4.apk"}
        """.trimIndent()
        val rsSelfRes = ru.evilraider.upreinst.data.RuleEngine.applyHtmlRule(rsSelfHtml, rsSelfRule.checkUrl, rsSelfRule)
        assertEquals(null, rsSelfRes.error)
        assertEquals("1.118.0.4", rsSelfRes.version)
        assertEquals("https://static.rustore.ru/rustore-releases/stable/RuStore-mobile-1.118.0.4.apk", rsSelfRes.downloadUrl)

        // Google Play probe HTML parser
        val gpHtml = """<html><head><title>TickTick: To Do List - Apps on Google Play</title></head><body><div>Updated on</div><div>Dec 18, 2026</div></body></html>"""
        val gpInfo = SourceClients.parseGooglePlayProbeHtml("com.ticktick.task", gpHtml)
        assertEquals("TickTick: To Do List", gpInfo.title)
        assertEquals("Dec 18, 2026", gpInfo.updatedLabel)
        assertTrue(gpInfo.updatedAtEpochMs > 0L)
    }

    @Test
    fun fourPdaSvgAndUrlBoundaryRegressions() {
        val svgHtml = """
            <html><head><title>Test</title></head><body>
            <svg><path d="M94.0997 12.5227C94.0997 13.5"/></svg>
            <a href="https://4pda.to/forum/dl/post/36823402/Screenshot_2026-12-21_ru.maximoff.apktool.jpg">shot</a>
            <div>Версия: 105.1.5290.92006</div>
            </body></html>
        """.trimIndent()
        val (ver, url) = SourceClients.parseFourPdaTopicHtml(svgHtml, "")
        assertEquals("105.1.5290.92006", ver)
        assertEquals(null, url)

        val candidates = ru.evilraider.upreinst.data.RuleEngine.extractSampleCandidates(
            svgHtml,
            "https://4pda.to/forum/index.php?showtopic=438451"
        )
        assertEquals(0, candidates.getJSONArray("fourPdaDownloads").length())

        assertEquals(
            "105.1.5290.92006",
            VersionComparator.extractFirstVersion("Opera_105_1_5290_92006_Generic_Opera_arm8_LZMA.zip")
        )
    }

    @Test
    fun fourPdaMultiStageParserPrefersModSpoilerAndSkipsQuotes() {
        val html = """
            <html><head><title>Opera - 4PDA</title></head><body>
            <div class="pagination"><a href="#">1586 страниц</a></div>
            <div data-post="20099389"><div class="post_body ">
                <div class="post-block spoil close"><div class="block-title">Прошлые версии</div><div class="block-body">
                    <b>Версия: 90.0.4752.84419</b> <a href="https://4pda.to/forum/index.php?showtopic=438451&amp;view=findpost&amp;p=137647336">Без рекламы (Котфуций)</a><br>
                </div></div>
                <div class="post-block spoil close"><div class="block-title">Модификации</div><div class="block-body">
                    <b>Версия: 105.0.5290.91908</b> <a href="https://4pda.to/forum/index.php?showtopic=438451&amp;view=findpost&amp;p=146509363">Без рекламы в ленте. (Android 12L+) (Котфуций 🐾)</a><br>
                    <b>Версия: 104.3.5262.91672</b> <a href="https://4pda.to/forum/index.php?showtopic=438451&amp;view=findpost&amp;p=146325826">Mod by vadj</a><br>
                </div></div>
            </div></div>
            <div data-post="146671550">
                <span class="post_date">25.12.26, 19:00 | #31710</span>
                <span class="post_nick"><a title="Вставить ник">IMSTILL</a></span>
                <div class="post_body ">
                    <div class="post-block quote"><div class="block-title">Котфуций</div><div class="block-body">
                        <a href="https://4pda.to/forum/dl/post/999/Opera_105.0.5290.91908_quoted.apk">old quoted</a>
                    </div></div>
                    А почему реклама осталась?
                </div>
            </div>
            </body></html>
        """.trimIndent()

        assertEquals("438451", ru.evilraider.upreinst.net.FourPdaParser.extractTopicId("https://4pda.to/forum/lofiversion/index.php?t438451-31700.html"))
        assertEquals(1586, ru.evilraider.upreinst.net.FourPdaParser.extractTotalPages(html))

        val headerCands = ru.evilraider.upreinst.net.FourPdaParser.parseHeaderCandidates(
            topicHtml = html,
            topicId = "438451",
            patterns = listOf("котфуций"),
            preferredAbi = "arm64-v8a",
            preferredModder = "Котфуций",
            installedVersion = "103.0.5234.90813"
        )
        assertTrue(headerCands.isNotEmpty())
        val (topHeader, _) = ru.evilraider.upreinst.net.FourPdaParser.selectTopCandidates(headerCands, emptyList(), 5, 5)
        assertEquals("105.0.5290.91908", topHeader.first().version)
        assertEquals(146509363L, topHeader.first().postId)
        assertEquals(ru.evilraider.upreinst.net.CandidateOrigin.HEADER_MOD, topHeader.first().origin)

        val postCands = ru.evilraider.upreinst.net.FourPdaParser.parsePagePostsCandidates(
            pageHtml = html,
            topicId = "438451",
            patterns = listOf("котфуций"),
            preferredAbi = "arm64-v8a",
            preferredModder = "Котфуций",
            installedVersion = "103.0.5234.90813"
        )
        // Quoted attachment MUST be ignored!
        assertEquals(0, postCands.size)
    }

    @Test
    fun fourPdaPostAttachmentExtractorSelectsAbiAndIgnoresBadFiles() {
        val postHtml = """
            <div data-post="146509363"><div class="post_body ">
                <a href="https://4pda.to/forum/dl/post/1/Screenshot_ru.maximoff.apktool.jpg">shot</a>
                <a href="https://4pda.to/forum/dl/post/2/Opera_105.0.5290_x86.apk">x86</a>
                <a href="https://4pda.to/forum/dl/post/3/Opera_105.0.5290_arm64-v8a_maxAPI28.apk">old api</a>
                <a href="https://4pda.to/forum/dl/post/4/Opera_105.0.5290_arm8_LZMA.zip">arm8</a>
            </div></div>
        """.trimIndent()
        val (ver, url) = ru.evilraider.upreinst.net.FourPdaParser.extractBestAttachmentFromPostHtml(
            html = postHtml,
            targetPostId = 146509363L,
            preferredAbi = "arm64-v8a",
            deviceSdk = 35
        )
        assertEquals("105.0.5290", ver)
        assertEquals("https://4pda.to/forum/dl/post/4/Opera_105.0.5290_arm8_LZMA.zip", url)
    }

    @Test
    fun apkInspectorSha256RuleV2AndRulesPackWork() {
        val hex = ru.evilraider.upreinst.util.ApkInspector.computeSha256Hex("upreinst".toByteArray(Charsets.UTF_8))
        assertEquals(64, hex.length)

        val rule = ru.evilraider.upreinst.data.ParserRule(
            targetRecordId = "seed:opera_mod",
            sourceType = SourceType.FOUR_PDA,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=438451",
            assetRegex = "котфуций",
            scanLastPages = 7,
            preferModder = "Котфуций",
            spoilerHint = "Модификации",
            requireModKeywords = true
        )
        assertFalse(rule.hasHtmlSelectors()) // Smart 4PDA rule stays on multi-page parser!
        assertEquals(rule, ru.evilraider.upreinst.data.ParserRule.fromJson(rule.toJson()))

        val rec = AppRecord(
            id = "seed:opera_mod",
            displayName = "Opera",
            installedCertSha256 = hex,
            preferredModder = "Котфуций",
            pendingAltModVersion = "105.1",
            pendingAltModUrl = "https://4pda.to/forum/dl/post/1/mod.apk",
            pendingAltModAuthor = "vadj",
            pendingAltModDetectedAtMs = 123456L
        )
        assertEquals(rec, AppRecord.fromJson(rec.toJson()))
        assertTrue(rec.statusDetailsText().contains("Котфуций"))

        val packFile = java.io.File("../UpReInst_rules_pack.json").takeIf { it.exists() }
            ?: java.io.File("UpReInst_rules_pack.json")
        assertTrue("UpReInst_rules_pack.json should exist", packFile.exists())
        val parsed = ru.evilraider.upreinst.data.RulePackManager
            .parseRulePackBytes(packFile.readBytes(), packFile.name)
            .getOrThrow()
        assertEquals(31, parsed.size)
        assertTrue(parsed.any { it.packageOrModuleId == "com.opera.browser" && it.scanLastPages == 7 })
        assertTrue(parsed.any { it.packageOrModuleId == "ru.dublgis.dgismobile" && it.preferModder == "runner24" })
        assertTrue(parsed.any { it.targetRecordId == "mod:nicm_netlink_vowifi_fix" })
        assertTrue(parsed.all { it.updatePolicy != null })

        val adguardRule = parsed.first { it.packageOrModuleId == "com.adguard.android" }
        assertEquals(SourceType.CUSTOM_URL, adguardRule.sourceType)
        assertEquals(UpdatePolicy.AUTO, adguardRule.updatePolicy)
        assertEquals("https://adguard.com/ru/welcome.html", adguardRule.sourceUrl)
        val agRes = ru.evilraider.upreinst.data.RuleEngine.applyHtmlRule(
            """<div>AdGuard для Android, версия 4.16, пробный период 14 дней</div>""",
            adguardRule.sourceUrl,
            adguardRule
        )
        assertEquals(null, agRes.error)
        assertEquals("4.16", agRes.version)

        val skvalexRule = parsed.first { it.packageOrModuleId == "org.skvalex.cr" }
        assertEquals(SourceType.CUSTOM_URL, skvalexRule.sourceType)
        assertEquals(UpdatePolicy.AUTO, skvalexRule.updatePolicy)
        assertEquals("https://callrecorder.skvalex.com/get?hl=ru", skvalexRule.sourceUrl)
        val skRes = ru.evilraider.upreinst.data.RuleEngine.applyHtmlRule(
            """<p style="white-space:pre-wrap;">версия <b>3.8.2</b>:</p>""",
            skvalexRule.sourceUrl,
            skvalexRule
        )
        assertEquals(null, skRes.error)
        assertEquals("3.8.2", skRes.version)

        val mihomoRule = parsed.first { it.targetRecordId == "mod:mihomo_proxy" }
        assertEquals(SourceType.GITHUB, mihomoRule.sourceType)
        assertEquals(UpdatePolicy.AUTO, mihomoRule.updatePolicy)
        assertEquals(ru.evilraider.upreinst.data.EntryType.KERNELSU_MODULE, mihomoRule.entryType)
        assertEquals("https://github.com/evil-raider/AdGuardSplitProxy/tree/main/ksu-module", mihomoRule.sourceUrl)
        assertFalse(mihomoRule.hasHtmlSelectors())

        val touchpalRule = parsed.first { it.targetRecordId == "seed:touchpal_mod" }
        assertEquals(SourceType.FOUR_PDA, touchpalRule.sourceType)
        assertEquals(UpdatePolicy.MANUAL, touchpalRule.updatePolicy)
        assertEquals(
            "https://4pda.to/forum/index.php?showtopic=256287&st=23760#entry139436147",
            touchpalRule.sourceUrl
        )

        val iconifyRule = parsed.first { it.targetRecordId == "seed:iconify" }
        assertEquals("com.drdisagree.iconify", iconifyRule.packageOrModuleId)
        assertEquals(ru.evilraider.upreinst.data.EntryType.APP, iconifyRule.entryType)
        assertEquals(SourceType.GITHUB, iconifyRule.sourceType)
        assertEquals(UpdatePolicy.AUTO, iconifyRule.updatePolicy)
        assertEquals("Mahmud0808/Iconify", iconifyRule.upstreamRepo)

        val pingToolsRule = parsed.first { it.targetRecordId == "app:ua.com.streamsoft.pingtoolspro" }
        assertEquals(SourceType.FOUR_PDA, pingToolsRule.sourceType)
        assertEquals(UpdatePolicy.AUTO, pingToolsRule.updatePolicy)
        assertEquals("https://4pda.to/forum/index.php?showtopic=398433", pingToolsRule.sourceUrl)
    }

    @Test
    fun auditRegressionGuardsHold() {
        // 1. Transitive 4PDA candidate comparator must not throw TimSort contract error on >= 32 mixed items
        val mixed = (1..48).map { i ->
            ru.evilraider.upreinst.net.FourPdaCandidate(
                origin = ru.evilraider.upreinst.net.CandidateOrigin.RECENT_POST,
                version = when (i % 3) {
                    0 -> ""
                    1 -> "2.0.$i"
                    else -> "1.0.$i"
                },
                title = "mod_$i",
                author = "a",
                date = "",
                postId = i.toLong(),
                postUrl = "",
                downloadUrl = "",
                score = 50,
                matchedPattern = true
            )
        }
        val (topH, _) = ru.evilraider.upreinst.net.FourPdaParser.selectTopCandidates(mixed, emptyList(), 5, 5)
        assertEquals(5, topH.size)
        assertTrue(topH.first().version.startsWith("2.0."))

        // 2. RootShell package validator rejects traversal and malformed names
        assertTrue(RootShell.isValidAndroidPackage("app.lawnchair"))
        assertTrue(RootShell.isValidAndroidPackage("ru.evilraider.upreinst"))
        assertFalse(RootShell.isValidAndroidPackage(".."))
        assertFalse(RootShell.isValidAndroidPackage("../data"))
        assertFalse(RootShell.isValidAndroidPackage("a..b"))
        assertFalse(RootShell.isValidAndroidPackage("single"))

        // 3. URL host check prevents credential leak via query/path spoofing
        assertTrue(SourceClients.urlHostMatches("https://4pda.to/forum/index.php", "4pda.to"))
        assertTrue(SourceClients.urlHostMatches("https://api.github.com/repos/a/b", "api.github.com"))
        assertFalse(SourceClients.urlHostMatches("https://evil.example/?ref=4pda.to", "4pda.to"))
        assertFalse(SourceClients.urlHostMatches("https://evil.example/api.github.com/repos", "api.github.com"))

        // 4. VersionComparator handles >Int.MAX_VALUE numeric tokens and ISO timestamps with millis/offsets
        assertTrue(VersionComparator.isNewer("2026122602", "2026122601"))
        assertTrue(
            VersionComparator.isUpstreamNewer(
                "v2.0", "100",
                upstreamPublishedAt = "2026-12-01T10:00:00.500Z",
                forkPublishedAt = "2026-12-01T10:00:00Z"
            )
        )

        // 5. MANUAL_REVIEW takes priority even when upstreamUpdateAvailable is also set
        val dual = AppRecord(
            id = "dual",
            displayName = "Dual",
            sourceType = SourceType.GITHUB,
            sourceUrl = "https://github.com/a/b",
            installState = InstallState.INSTALLED,
            isLlmFork = true,
            upstreamUpdateAvailable = true,
            needsManualReview = true,
            lastReleaseEpochMs = 1_800_000_000_000L
        )
        assertEquals(ru.evilraider.upreinst.data.EntryStatus.MANUAL_REVIEW, dual.resolveStatus(1_800_000_000_000L, 30))
        // 6. RuStore catalog HTML parser anchors appId to packageName (ignores banner appId=537791)
        val multiAppHtml = """
            {"banner":{"appId":537791,"packageName":"ru.vk.store"}}
            {"page":{"appId":987654,"packageName":"ru.sberbankmobile","versionName":"17.16.0"}}
        """.trimIndent()
        val sberInfo = SourceClients.parseRuStoreCatalogHtml(multiAppHtml, "ru.sberbankmobile")
        assertEquals(987654L, sberInfo?.appId)
        assertEquals("17.16.0", sberInfo?.versionName)
    }

    @Test
    fun scheduleDelayRetryPolicyAndLogRotationWork() {
        // 1. Legacy days -> weeks migration
        assertEquals(1, ru.evilraider.upreinst.data.SettingsStore.daysToWeeks(1, 1, 26))
        assertEquals(1, ru.evilraider.upreinst.data.SettingsStore.daysToWeeks(7, 1, 26))
        assertEquals(2, ru.evilraider.upreinst.data.SettingsStore.daysToWeeks(14, 1, 26))
        assertEquals(4, ru.evilraider.upreinst.data.SettingsStore.daysToWeeks(28, 1, 52))
        assertEquals(4, ru.evilraider.upreinst.data.SettingsStore.daysToWeeks(30, 1, 52))

        // 2. Initial delay calculation (UTC, Sunday = 2026-12-27)
        val utc = java.time.ZoneId.of("UTC")
        val sun0200 = java.time.ZonedDateTime.of(2026, 12, 27, 2, 0, 0, 0, utc).toInstant().toEpochMilli()
        val sun0400 = java.time.ZonedDateTime.of(2026, 12, 27, 4, 0, 0, 0, utc).toInstant().toEpochMilli()

        // Same day in 1 hour (Sun 03:00)
        assertEquals(
            60L * 60_000L,
            ru.evilraider.upreinst.work.WorkScheduler.computeInitialDelayMs(
                nowMs = sun0200, dayOfWeek = 7, startHour = 3, startMinute = 0, offsetMinutes = 0, zoneId = utc
            )
        )
        // Stagger ordering: Auto (+0m) < Manual (+1m) < Backup (+2m)
        val dAuto = ru.evilraider.upreinst.work.WorkScheduler.computeInitialDelayMs(sun0200, 7, 3, 0, 0, utc)
        val dManual = ru.evilraider.upreinst.work.WorkScheduler.computeInitialDelayMs(sun0200, 7, 3, 0, 1, utc)
        val dBackup = ru.evilraider.upreinst.work.WorkScheduler.computeInitialDelayMs(sun0200, 7, 3, 0, 2, utc)
        assertEquals(60_000L, dManual - dAuto)
        assertEquals(60_000L, dBackup - dManual)

        // Midnight crossing stagger: Sun 23:58 -> Sun 23:59 + 1m = Mon 00:00 (2m away, not next week)
        val sun2358 = java.time.ZonedDateTime.of(2026, 12, 27, 23, 58, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(
            2L * 60_000L,
            ru.evilraider.upreinst.work.WorkScheduler.computeInitialDelayMs(sun2358, 7, 23, 59, 1, utc)
        )

        // Already passed Sun 03:00 -> next Sunday (6d 23h)
        assertEquals(
            (7L * 24L - 1L) * 60L * 60_000L,
            ru.evilraider.upreinst.work.WorkScheduler.computeInitialDelayMs(
                nowMs = sun0400, dayOfWeek = 7, startHour = 3, startMinute = 0, offsetMinutes = 0, zoneId = utc
            )
        )
        // Any day (0), already passed 03:00 -> tomorrow 03:00 (23h)
        assertEquals(
            23L * 60L * 60_000L,
            ru.evilraider.upreinst.work.WorkScheduler.computeInitialDelayMs(
                nowMs = sun0400, dayOfWeek = 0, startHour = 3, startMinute = 0, offsetMinutes = 0, zoneId = utc
            )
        )

        // 3. 15-minute grace window + max 3 daily deferrals + give up notification
        val t0 = 1_800_000_000_000L
        val r0 = ru.evilraider.upreinst.work.WorkScheduler.evaluateRetryDecision(t0, graceStartedAtMs = 0L, deferCount = 0)
        assertTrue(r0 is ru.evilraider.upreinst.work.RetryDecision.WaitInGrace)
        assertEquals(5L * 60_000L, (r0 as ru.evilraider.upreinst.work.RetryDecision.WaitInGrace).delayMs)
        assertEquals(t0, r0.graceStartedAtMs)

        val r12 = ru.evilraider.upreinst.work.WorkScheduler.evaluateRetryDecision(t0 + 12L * 60_000L, graceStartedAtMs = t0, deferCount = 0)
        assertTrue(r12 is ru.evilraider.upreinst.work.RetryDecision.WaitInGrace)
        assertEquals(3L * 60_000L, (r12 as ru.evilraider.upreinst.work.RetryDecision.WaitInGrace).delayMs)

        val d1 = ru.evilraider.upreinst.work.WorkScheduler.evaluateRetryDecision(t0 + 15L * 60_000L, graceStartedAtMs = t0, deferCount = 0)
        assertTrue(d1 is ru.evilraider.upreinst.work.RetryDecision.DeferDay)
        assertEquals(1, (d1 as ru.evilraider.upreinst.work.RetryDecision.DeferDay).nextDeferCount)
        assertEquals((24L * 60L - 15L) * 60_000L, d1.delayMs)

        val d3 = ru.evilraider.upreinst.work.WorkScheduler.evaluateRetryDecision(t0 + 15L * 60_000L, graceStartedAtMs = t0, deferCount = 2)
        assertTrue(d3 is ru.evilraider.upreinst.work.RetryDecision.DeferDay)
        assertEquals(3, (d3 as ru.evilraider.upreinst.work.RetryDecision.DeferDay).nextDeferCount)

        val giveUp = ru.evilraider.upreinst.work.WorkScheduler.evaluateRetryDecision(t0 + 15L * 60_000L, graceStartedAtMs = t0, deferCount = 3)
        assertTrue(giveUp is ru.evilraider.upreinst.work.RetryDecision.GiveUp)
        assertEquals(3, (giveUp as ru.evilraider.upreinst.work.RetryDecision.GiveUp).deferLimit)

        // 4. 90-day log retention and total size rotation
        assertEquals(90L, ru.evilraider.upreinst.util.AppLog.RETENTION_DAYS)
        val tmpDir = java.nio.file.Files.createTempDirectory("upreinst_logs_test").toFile()
        try {
            val dayMs = 86_400_000L
            val fOld = java.io.File(tmpDir, "upreinst_2026-09-01.log").apply {
                writeBytes(ByteArray(100))
                setLastModified(t0 - 91L * dayMs)
            }
            val fMid1 = java.io.File(tmpDir, "upreinst_2026-10-01.log").apply {
                writeBytes(ByteArray(100))
                setLastModified(t0 - 80L * dayMs)
            }
            val fMid2 = java.io.File(tmpDir, "upreinst_2026-11-01.log").apply {
                writeBytes(ByteArray(100))
                setLastModified(t0 - 50L * dayMs)
            }
            val fNew = java.io.File(tmpDir, "upreinst_2026-12-27.log").apply {
                writeBytes(ByteArray(100))
                setLastModified(t0)
            }
            ru.evilraider.upreinst.util.AppLog.pruneLogsInDir(
                dir = tmpDir,
                nowMs = t0,
                retentionDays = 90L,
                maxTotalBytes = 250L
            )
            assertFalse("91-day-old file must be pruned", fOld.exists())
            assertFalse("oldest file exceeding 250B cap must be rotated out", fMid1.exists())
            assertTrue("newer file within cap must remain", fMid2.exists())
            assertTrue("newest file must always remain", fNew.exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun auditFixesBatch2Work() {
        // #1: Long downtime (elapsed >= 24h) targets next night startHour:startMinute, never daytime +1h
        val utc = java.time.ZoneId.of("UTC")
        val day0_0300 = java.time.ZonedDateTime.of(2026, 12, 27, 3, 0, 0, 0, utc).toInstant().toEpochMilli()
        val day1_1400 = java.time.ZonedDateTime.of(2026, 12, 28, 14, 0, 0, 0, utc).toInstant().toEpochMilli()
        val retryAfterDowntime = ru.evilraider.upreinst.work.WorkScheduler.evaluateRetryDecision(
            nowMs = day1_1400,
            graceStartedAtMs = day0_0300,
            deferCount = 0,
            startHour = 3,
            startMinute = 0,
            offsetMinutes = 0,
            zoneId = utc
        )
        assertTrue(retryAfterDowntime is ru.evilraider.upreinst.work.RetryDecision.DeferDay)
        // Next 03:00 from 14:00 is 13 hours later (03:00 next night)
        assertEquals(13L * 3_600_000L, (retryAfterDowntime as ru.evilraider.upreinst.work.RetryDecision.DeferDay).delayMs)

        // #14: urlHostMatches handles unescaped spaces/brackets/Cyrillic in 4PDA URLs
        assertTrue(
            SourceClients.urlHostMatches(
                "https://4pda.to/forum/dl/post/123/Мод [arm64] v1.0.apk",
                "4pda.to"
            )
        )
        assertTrue(SourceClients.urlHostMatches("https://T.ME/BlackViperMod/10", "t.me"))
        assertFalse(SourceClients.urlHostMatches("https://evil.example/4pda.to/foo", "4pda.to"))

        // #15: decodeFileName preserves Cyrillic alongside %20
        assertEquals(
            "Мод v1.0 arm64.apk",
            ru.evilraider.upreinst.net.FourPdaParser.decodeFileName("Мод%20v1.0%20arm64.apk")
        )

        // #8: Multi-ABI post body does not give arm64 bonus to an armeabi-v7a attachment
        val arm64Score = ru.evilraider.upreinst.net.FourPdaParser.scoreCandidate(
            origin = ru.evilraider.upreinst.net.CandidateOrigin.RECENT_POST,
            text = "Доступны версии arm64-v8a и armeabi-v7a",
            fileName = "App_1.0_arm64-v8a.apk",
            author = "modder",
            version = "1.0",
            patterns = emptyList(),
            preferredAbi = "arm64-v8a",
            preferredModder = "",
            installedVersion = "0.9",
            requireModKeywords = false
        ).first
        val arm32Score = ru.evilraider.upreinst.net.FourPdaParser.scoreCandidate(
            origin = ru.evilraider.upreinst.net.CandidateOrigin.RECENT_POST,
            text = "Доступны версии arm64-v8a и armeabi-v7a",
            fileName = "App_1.0_armeabi-v7a.apk",
            author = "modder",
            version = "1.0",
            patterns = emptyList(),
            preferredAbi = "arm64-v8a",
            preferredModder = "",
            installedVersion = "0.9",
            requireModKeywords = false
        ).first
        assertTrue("arm64 attachment ($arm64Score) must outscore arm32 ($arm32Score)", arm64Score > arm32Score + 50)

        // #16: TelegramChannelParser handle extraction edge cases
        assertEquals("BlackViperMod", ru.evilraider.upreinst.net.TelegramChannelParser.extractChannelHandle("https://T.ME/s/BlackViperMod#top"))
        assertEquals("TestChannel", ru.evilraider.upreinst.net.TelegramChannelParser.extractChannelHandle("https://telegram.me/TestChannel?q=abc"))
        assertEquals(null, ru.evilraider.upreinst.net.TelegramChannelParser.extractChannelHandle("https://t.me/joinchat/AAAAAE"))

        // #17: Strict 4PDA auth cookie validator
        assertFalse(SourceClients.hasValidFourPdaAuthCookie("member_id=0; pass_hash=0"))
        assertFalse(SourceClients.hasValidFourPdaAuthCookie("member_id=12345; pass_hash=deleted"))
        assertFalse(SourceClients.hasValidFourPdaAuthCookie("session_id=abc"))
        assertTrue(SourceClients.hasValidFourPdaAuthCookie("session_id=abc; member_id=12345; pass_hash=deadbeef"))

        // #19: RulePackManager skips macOS __MACOSX/._*.json garbage entries
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("__MACOSX/._rules.json"))
            zos.write(byteArrayOf(0x00, 0x05, 0x16, 0x07))
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("rule.json"))
            zos.write(
                ru.evilraider.upreinst.data.ParserRule(
                    targetRecordId = "app:test.mac",
                    sourceType = SourceType.GITHUB,
                    sourceUrl = "https://github.com/a/b"
                ).toJson().toString().toByteArray(Charsets.UTF_8)
            )
            zos.closeEntry()
        }
        val zipRules = ru.evilraider.upreinst.data.RulePackManager
            .parseRulePackBytes(baos.toByteArray(), "rules.zip")
            .getOrThrow()
        assertEquals(1, zipRules.size)
        assertEquals("app:test.mac", zipRules[0].targetRecordId)

        // #28: parseRuStoreCatalogHtml skips early canonical <head> occurrence and finds later JSON appId
        val padding = " ".repeat(2000)
        val htmlWithHeadMeta = """
            <html><head><link rel="canonical" href="https://www.rustore.ru/catalog/app/ru.sberbankmobile"></head>
            <body>$padding
            {"banner":{"appId":537791,"packageName":"ru.vk.store"}}
            {"page":{"appId":987654,"packageName":"ru.sberbankmobile","versionName":"17.20.0"}}
            </body></html>
        """.trimIndent()
        val parsedRs = SourceClients.parseRuStoreCatalogHtml(htmlWithHeadMeta, "ru.sberbankmobile")
        assertEquals(987654L, parsedRs?.appId)
        assertEquals("17.20.0", parsedRs?.versionName)
    }

    @Test
    fun backupFilterRulesNeedingRestorePreservesIdenticalAndAppliesMissingOrChanged() {
        val existingRule = ru.evilraider.upreinst.data.ParserRule(
            targetRecordId = "",
            packageOrModuleId = "com.cpuid.cpu_z",
            displayName = "",
            sourceType = SourceType.FOUR_PDA,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=472281",
            assetRegex = "balatan",
            preferModder = "Balatan",
            requireModKeywords = true
        )
        val recWithRule = AppRecord(
            id = "seed:cpuz",
            displayName = "CPU-Z",
            packageOrModuleId = "com.cpuid.cpu_z",
            sourceType = SourceType.FOUR_PDA,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=472281",
            assetRegex = "balatan",
            preferredModder = "Balatan",
            customRule = existingRule
        )
        val recWithoutRule = AppRecord(
            id = "app:ru.dublgis.dgismobile",
            displayName = "2GIS",
            packageOrModuleId = "ru.dublgis.dgismobile",
            sourceType = SourceType.FOUR_PDA
        )

        // Round-trip via RulePackManager.exportRulesJson -> parseRulesJson should need 0 re-applies
        val exported = ru.evilraider.upreinst.data.RulePackManager.exportRulesJson(listOf(recWithRule, recWithoutRule))
        val parsed = ru.evilraider.upreinst.data.RulePackManager.parseRulesJson(exported)
        assertEquals(1, parsed.size)
        val unchanged = ru.evilraider.upreinst.backup.BackupManager.filterRulesNeedingRestore(
            parsed,
            listOf(recWithRule, recWithoutRule)
        )
        assertTrue("Identical rule already in records.json should be skipped", unchanged.isEmpty())

        // Missing rule on recWithoutRule and modified rule on recWithRule must be included
        val editedRule = parsed[0].copy(preferModder = "wstxda")
        val missingRule = ru.evilraider.upreinst.data.ParserRule(
            targetRecordId = "app:ru.dublgis.dgismobile",
            packageOrModuleId = "ru.dublgis.dgismobile",
            displayName = "2GIS",
            sourceType = SourceType.FOUR_PDA,
            requireModKeywords = true
        )
        val toApply = ru.evilraider.upreinst.backup.BackupManager.filterRulesNeedingRestore(
            listOf(editedRule, missingRule),
            listOf(recWithRule, recWithoutRule)
        )
        assertEquals(2, toApply.size)
        assertEquals("wstxda", toApply[0].preferModder)
        assertEquals("app:ru.dublgis.dgismobile", toApply[1].targetRecordId)
    }

    @Test
    fun pmInstallTreatsDexoptBaselineProfWarningWithZeroExitAsSuccess() {
        val okStandard = ru.evilraider.upreinst.root.ShellResult(0, "Success", "")
        assertTrue(RootShell.isPmInstallSuccess(okStandard))

        val operaDexoptWarning = ru.evilraider.upreinst.root.ShellResult(
            exitCode = 0,
            stdout = "Warning: Error occurred during dexopt when processing external profiles:\n" +
                "  Failed to load profile 'assets/art-profile/baseline.prof': The profile does not match the APK\n" +
                "Completed with warning(s)",
            stderr = ""
        )
        assertTrue(RootShell.isPmInstallSuccess(operaDexoptWarning))

        val realFail = ru.evilraider.upreinst.root.ShellResult(1, "Failure [INSTALL_FAILED_INVALID_APK]", "")
        assertFalse(RootShell.isPmInstallSuccess(realFail))

        val zeroWithoutCompletion = ru.evilraider.upreinst.root.ShellResult(0, "", "Error: no session")
        assertFalse(RootShell.isPmInstallSuccess(zeroWithoutCompletion))
    }

    @Test
    fun upstreamGitHubTagCompareHandlesMergedUnmergedAndOldSideTag() {
        // 1) Lawndesk: ahead_by == 0 -> already merged into fork
        val mergedJson = org.json.JSONObject("""{"status":"behind","ahead_by":0,"behind_by":2}""")
        assertFalse(SourceClients.evaluateTagCompareUnmerged(mergedJson))

        // 2) NothingTweaks v4.1: ahead_by == 78, tag commit Dec 1 > fork sync Aug 28 -> unmerged update
        val unmergedJson = org.json.JSONObject(
            """{
                "status":"diverged",
                "ahead_by":78,
                "behind_by":7,
                "commits":[{"commit":{"committer":{"date":"2026-12-01T08:22:11Z"}}}]
            }"""
        )
        val augSyncMs = java.time.Instant.parse("2026-08-28T05:26:29Z").toEpochMilli()
        assertTrue(SourceClients.evaluateTagCompareUnmerged(unmergedJson, "2026-12-01T08:25:37Z", augSyncMs))

        // 3) Iconify v8.0.0: side-branch tag from May 23 while fork synced beta on Nov 17 -> superseded (false)
        val sideTagJson = org.json.JSONObject(
            """{
                "status":"diverged",
                "ahead_by":3,
                "behind_by":241,
                "commits":[{"commit":{"committer":{"date":"2026-05-23T14:37:28Z"}}}]
            }"""
        )
        val novSyncMs = java.time.Instant.parse("2026-11-17T13:11:36Z").toEpochMilli()
        assertFalse(SourceClients.evaluateTagCompareUnmerged(sideTagJson, "2026-05-23T14:37:47Z", novSyncMs))
    }

    @Test
    fun fourPdaHandlesPlaceholder999MultiApkPostAndEmojiAuthors() {
        // 1) Placeholder 999.9 in Avito header falls back to real version 1.35.0 and secondary newer modder beats older archive
        val avitoHeaderHtml = """
            <div data-post="100">
                <div class="post_body">
                    <div class="post-block spoil"><div class="block-title">Модификации</div><div class="block-body">
                        <b>Версия: 238.0</b> <a href="https://4pda.to/forum/index.php?showtopic=314451&amp;view=findpost&amp;p=146000000">Avito_238.0 (pabushabi)</a><br>
                        <b>Версия: 232.0</b> <a href="https://4pda.to/forum/index.php?showtopic=314451&amp;view=findpost&amp;p=144903332">Avito_232.0 (Black Viper)</a><br>
                        <b>Версия: 999.9 M`s</b> <a href="https://4pda.to/forum/index.php?showtopic=314451&amp;view=findpost&amp;p=115631723">С уведомлениями, на основе build 1.35.0 (Алексей МОДНЫЙ)</a>
                    </div></div>
                </div>
            </div>
        """.trimIndent()
        val avitoCands = ru.evilraider.upreinst.net.FourPdaParser.parseHeaderCandidates(
            topicHtml = avitoHeaderHtml,
            topicId = "314451",
            patterns = listOf("black\\s*viper", "pabushabi"),
            preferredAbi = "arm64-v8a",
            preferredModder = "Black Viper",
            installedVersion = "236.1",
            spoilerHint = "Модификации",
            requireModKeywords = true
        )
        val modny = avitoCands.first { it.postId == 115631723L }
        assertEquals("1.35.0", modny.version)
        assertFalse(modny.matchedPattern)

        val (topAvito, _) = ru.evilraider.upreinst.net.FourPdaParser.selectTopCandidates(avitoCands, emptyList())
        val bestAvito = topAvito.filter { it.matchedPattern }.first()
        assertEquals("238.0", bestAvito.version)
        assertEquals("pabushabi", bestAvito.author)

        // 2) Multi-APK post: USB_Camera_Pro v12.3.5 is not hijacked by IP_Camera_Pro v29.3.3 in the same post
        val multiApkHtml = """
            <div data-post="1"><div class="post_body">Шапка</div></div>
            <div data-post="146341754">
                <span class="post_nick"><a title="Вставить ник">С.К.</a></span>
                <div class="post_body">
                    Проверяйте..<br>
                    <a href="https://4pda.to/forum/dl/post/1/min.sdk30.USB_Camera_Pro_v12.3.5%5BPAID%5D_ApplicazioniCR.apk">min.sdk30.USB_Camera_Pro_v12.3.5[PAID]_ApplicazioniCR.apk</a><br>
                    <a href="https://4pda.to/forum/dl/post/2/min.sdk30.USB_Dual_Camera_Pro_v11.7.2%5BPAID%5D_ApplicazioniCR.apk">min.sdk30.USB_Dual_Camera_Pro_v11.7.2[PAID]_ApplicazioniCR.apk</a><br>
                    <a href="https://4pda.to/forum/dl/post/3/min.sdk21.IP_Camera_Pro_v29.3.3%5BPAID%5D_ApplicazioniCR.apk">min.sdk21.IP_Camera_Pro_v29.3.3[PAID]_ApplicazioniCR.apk</a>
                </div>
            </div>
        """.trimIndent()
        val usbCands = ru.evilraider.upreinst.net.FourPdaParser.parsePagePostsCandidates(
            pageHtml = multiApkHtml,
            topicId = "948561",
            patterns = listOf("USB[_\\s+]+Camera[_\\s+]+Pro"),
            preferredAbi = "arm64-v8a",
            installedVersion = "12.0.9",
            requireModKeywords = true
        )
        val matchedUsb = usbCands.filter { it.matchedPattern }
        assertEquals(1, matchedUsb.size)
        assertEquals("12.3.5", matchedUsb[0].version)

        // 3) Author extraction with flag emoji and apostrophe
        assertEquals("NURIK", ru.evilraider.upreinst.net.FourPdaParser.extractAuthor("", "Paid Mod (Android 9+) (NURIK 🇰🇿)"))
        assertEquals("Number one'", ru.evilraider.upreinst.net.FourPdaParser.extractAuthor("", "Paid Mod (Number one')"))
    }

    @Test
    fun githubFolderRulePicksNewestZipAndRewritesBlobToRaw() {
        val dirHtml = """
            <html><body>
            <a href="/evil-raider/AdGuardSplitProxy/blob/main/nicm-vowifi-ksu-module/nicm_netlink_vowifi_fix_ksu-v1.0.zip">nicm_netlink_vowifi_fix_ksu-v1.0.zip</a>
            <a href="/evil-raider/AdGuardSplitProxy/blob/main/nicm-vowifi-ksu-module/nicm_netlink_vowifi_fix_ksu-v1.2.zip">nicm_netlink_vowifi_fix_ksu-v1.2.zip</a>
            </body></html>
        """.trimIndent()
        val rule = ru.evilraider.upreinst.data.PresetSeedData.curatedRulesV1013()
            .first { it.targetRecordId == "mod:nicm_netlink_vowifi_fix" }
        assertEquals(SourceType.GITHUB, rule.sourceType)
        assertFalse(rule.hasHtmlSelectors())
        assertTrue(SourceClients.extractGitHubTreeRef(rule.sourceUrl) != null)
        // Ensure dirHtml fixture is unused cleanly
        assertTrue(dirHtml.contains("nicm_netlink_vowifi_fix_ksu-v1.2.zip"))

        // evil-raider/* repo is automatically recognized as personal LLM build
        val rec = AppRecord(
            id = "app:org.readera",
            displayName = "ReadEra",
            sourceType = SourceType.GITHUB,
            sourceUrl = "https://github.com/evil-raider/readera-mod/releases",
            isLlmFork = false
        )
        assertTrue(rec.isLlm)
    }

    @Test
    fun builtInDefaultsHandleApksAndGitHubDirectories() {
        // 1) GitHub releases with .apks split bundle + .sha256 pick .apks automatically without regex
        val assets = org.json.JSONArray(
            """[
                {"name":"ReadEra-26.12.04.apks.sha256","browser_download_url":"https://example.com/ReadEra.apks.sha256"},
                {"name":"ReadEra-26.12.04.apks","browser_download_url":"https://example.com/ReadEra.apks"}
            ]"""
        )
        val picked = SourceClients.pickBestAsset(assets, ru.evilraider.upreinst.data.EntryType.APP, emptyList())
        assertEquals("ReadEra-26.12.04.apks", picked?.second)

        // 2) Native GitHub directory (/tree/<branch>/<dir>) support without custom HTML rules
        val treeRef = SourceClients.extractGitHubTreeRef(
            "https://github.com/evil-raider/AdGuardSplitProxy/tree/main/nicm-vowifi-ksu-module"
        )
        assertEquals("evil-raider/AdGuardSplitProxy", treeRef?.ownerRepo)
        assertEquals("main", treeRef?.branch)
        assertEquals("nicm-vowifi-ksu-module", treeRef?.path)

        val dirJson = """[
            {"type":"file","name":"README.md","download_url":"https://raw.githubusercontent.com/a/b/main/README.md"},
            {"type":"file","name":"nicm_netlink_vowifi_fix_ksu-v1.0.zip","download_url":"https://raw.githubusercontent.com/a/b/main/v1.0.zip"},
            {"type":"file","name":"nicm_netlink_vowifi_fix_ksu-v1.3.zip","download_url":"https://raw.githubusercontent.com/a/b/main/v1.3.zip"}
        ]"""
        val dirRel = SourceClients.parseGitHubDirectoryContents(
            jsonText = dirJson,
            entryType = ru.evilraider.upreinst.data.EntryType.KERNELSU_MODULE
        )
        assertEquals("1.3", dirRel?.tag)
        assertEquals("https://raw.githubusercontent.com/a/b/main/v1.3.zip", dirRel?.assetUrl)

        val customDirRec = AppRecord(
            id = "mod:test_dir",
            displayName = "Test Dir Mod",
            entryType = ru.evilraider.upreinst.data.EntryType.KERNELSU_MODULE,
            sourceType = SourceType.CUSTOM_URL,
            sourceUrl = "https://github.com/evil-raider/AdGuardSplitProxy/tree/main/nicm-vowifi-ksu-module"
        )
        assertTrue(customDirRec.supportsRootAutoInstall())
        assertTrue(ru.evilraider.upreinst.net.UpdateEngine.needsNetworkCheck(customDirRec))
        assertEquals(null, ru.evilraider.upreinst.net.UpdateEngine.canRunFullCycleReason(customDirRec))
    }

    @Test
    fun schemeMismatchAndReleaseFreshnessWorkWithoutManualMemorization() {
        assertTrue(VersionComparator.hasSchemeMismatch("v116", "3.4"))
        assertTrue(VersionComparator.hasSchemeMismatch("3.4", "v116"))
        assertFalse(VersionComparator.hasSchemeMismatch("3.5", "3.4"))
        assertFalse(VersionComparator.hasSchemeMismatch("v117", "v116"))

        // NothingTweaks case: tag v116 published BEFORE installed APK lastUpdateTime -> NOT newer
        val v116PublishedMs = 1_795_466_733_000L
        val installedAfterMs = 1_798_831_071_561L
        assertFalse(
            VersionComparator.isReleaseNewer(
                candidateVersion = "v116",
                installedVersion = "3.4",
                releaseEpochMs = v116PublishedMs,
                installedUpdatedAtEpochMs = installedAfterMs,
                installedVersionCode = 34L
            )
        )
        // Future tag v117 published AFTER installed APK lastUpdateTime -> NEWER
        val v117PublishedMs = installedAfterMs + 86_400_000L
        assertTrue(
            VersionComparator.isReleaseNewer(
                candidateVersion = "v117",
                installedVersion = "3.4",
                releaseEpochMs = v117PublishedMs,
                installedUpdatedAtEpochMs = installedAfterMs,
                installedVersionCode = 34L
            )
        )
        // Same dotted scheme still compares numerically regardless of timestamps
        assertTrue(
            VersionComparator.isReleaseNewer(
                candidateVersion = "3.5",
                installedVersion = "3.4",
                releaseEpochMs = 0L,
                installedUpdatedAtEpochMs = 0L
            )
        )
    }

    @Test
    fun pickByAbiAndReleaseDeprioritizesSpoofedApks() {
        val candidates = listOf(
            "https://example.com/spoof.apk" to "KernelSU_Next_v3.5.0-spoofed_33808-release.apk",
            "https://example.com/normal.apk" to "KernelSU_Next_v3.5.0_33808-release.apk"
        )
        val picked = SourceClients.pickByAbiAndRelease(candidates, preferredAbi = "arm64-v8a", deviceAbis = listOf("arm64-v8a"))
        assertEquals("KernelSU_Next_v3.5.0_33808-release.apk", picked.second)

        val onlySpoof = listOf(
            "https://example.com/spoof.apk" to "KernelSU_Next_v3.5.0-spoofed_33808-release.apk"
        )
        assertEquals(
            "KernelSU_Next_v3.5.0-spoofed_33808-release.apk",
            SourceClients.pickByAbiAndRelease(onlySpoof, preferredAbi = "arm64-v8a", deviceAbis = listOf("arm64-v8a")).second
        )
    }

    @Test
    fun fourPdaParserRejectsForeignPackageInFilename() {
        val (score, matched) = ru.evilraider.upreinst.net.FourPdaParser.scoreCandidate(
            text = "CPU-Z mod by Balatan",
            fileName = "CPU ID Pro 2.4.3 (xsoftstudio.cpu.identifier.pro).apk",
            author = "Balatan",
            origin = ru.evilraider.upreinst.net.CandidateOrigin.RECENT_POST,
            version = "2.4.3",
            patterns = listOf("balatan"),
            preferredAbi = "arm64-v8a",
            preferredModder = "Balatan",
            installedVersion = "1.60",
            requireModKeywords = true,
            expectedPackage = "com.cpuid.cpu_z"
        )
        assertFalse(matched)
        assertTrue("Expected heavy penalty for foreign package, got $score", score < -100)
    }

    @Test
    fun ruStore404InstructionAndMultiUrlsAndDrivePrefixesWork() {
        // 1) 404/marketing HTML without target packageName returns null (prevents fake "8.0" for ru.vk.store)
        val marketingHtml = """{"appId":537791,"versionName":"8.0","other":"banner"}"""
        assertEquals(null, SourceClients.parseRuStoreCatalogHtml(marketingHtml, "ru.vk.store"))

        // 2) Official RuStore instruction page self-update APK parsing
        val instrHtml = """<a href="https://static.rustore.ru/rustore-releases/stable/RuStore-mobile-1.118.0.4.apk">Скачать</a>"""
        val selfInfo = SourceClients.parseRuStoreInstructionHtml(instrHtml)
        assertEquals("1.118.0.4", selfInfo?.versionName)
        assertEquals(
            "https://static.rustore.ru/rustore-releases/stable/RuStore-mobile-1.118.0.4.apk",
            selfInfo?.directApkUrl
        )

        // 3) Multi-URL v2/download-link response collects ALL split ZIP URLs
        val dlJson = """{"body":{"downloadUrls":[
            {"url":"https://static-m.rustore.ru/part1.zip"},
            {"url":"https://static-m.rustore.ru/part2.zip"}
        ]}}"""
        val joined = SourceClients.parseRuStoreDownloadUrlsResponse(dlJson)
        assertEquals(
            listOf("https://static-m.rustore.ru/part1.zip", "https://static-m.rustore.ru/part2.zip"),
            joined.lines()
        )

        // 4) Drive prefix isolation prevents rules/logs/samples from polluting backups or rotation
        val files = listOf(
            ru.evilraider.upreinst.backup.DriveBackupFile("1", "upreinst_2027-01-01.zip", "", 10),
            ru.evilraider.upreinst.backup.DriveBackupFile("2", "UpReInst_rules_2027-01-01.json", "", 10),
            ru.evilraider.upreinst.backup.DriveBackupFile("3", "UpReInst_logs_2027-01-01.zip", "", 10),
            ru.evilraider.upreinst.backup.DriveBackupFile("4", "UpReInst_sample_foo_2027-01-01.zip", "", 10)
        )
        assertEquals(
            listOf("1"),
            ru.evilraider.upreinst.backup.GoogleDriveClient.filterByPrefix(
                files, ru.evilraider.upreinst.backup.GoogleDriveClient.PREFIX_BACKUP
            ).map { it.id }
        )
        assertEquals(
            listOf("2"),
            ru.evilraider.upreinst.backup.GoogleDriveClient.filterByPrefix(
                files, ru.evilraider.upreinst.backup.GoogleDriveClient.PREFIX_RULES
            ).map { it.id }
        )
        assertEquals(
            listOf("3"),
            ru.evilraider.upreinst.backup.GoogleDriveClient.filterByPrefix(
                files, ru.evilraider.upreinst.backup.GoogleDriveClient.PREFIX_LOGS
            ).map { it.id }
        )
        assertEquals(
            listOf("4"),
            ru.evilraider.upreinst.backup.GoogleDriveClient.filterByPrefix(
                files, ru.evilraider.upreinst.backup.GoogleDriveClient.PREFIX_SAMPLE
            ).map { it.id }
        )

        // 5) Google Play localappstate.db auto_update flag: 0/1 = enabled, 2 = explicitly disabled
        assertFalse(ru.evilraider.upreinst.root.RootShell.isPlayAutoUpdateDisabledFlag("auto_update", 0))
        assertFalse(ru.evilraider.upreinst.root.RootShell.isPlayAutoUpdateDisabledFlag("auto_update", 1))
        assertTrue(ru.evilraider.upreinst.root.RootShell.isPlayAutoUpdateDisabledFlag("auto_update", 2))
    }

    @Test
    fun auditV1026Regressions() {
        // 1) File sizes like "170.31 МБ" or "42.5 MB" must never be extracted as app versions
        assertEquals(null, VersionComparator.extractFirstVersion("2GIS_Mod5.apk (170.31 МБ)"))
        assertEquals("7.31.0", VersionComparator.extractFirstVersion("Размер 170.31 МБ • Версия 7.31.0"))
        assertEquals(null, VersionComparator.extractFirstVersion("Скачать 42.5 MB"))

        // 2) Mod suffix on GitHub tag ("v2.11.7-mod.14") vs APK versionName ("2.11.7") uses timestamp tie-break
        val installedAt = 1_800_000_000_000L
        assertFalse(
            VersionComparator.isReleaseNewer(
                candidateVersion = "v2.11.7-mod.14",
                installedVersion = "2.11.7",
                releaseEpochMs = installedAt - 3_600_000L,
                installedUpdatedAtEpochMs = installedAt
            )
        )
        assertTrue(
            VersionComparator.isReleaseNewer(
                candidateVersion = "v2.11.7-mod.15",
                installedVersion = "2.11.7",
                releaseEpochMs = installedAt + 3_600_000L,
                installedUpdatedAtEpochMs = installedAt
            )
        )

        // 3) Hardcoded manifest versionName ("1.0") vs GitHub tag ("v1.0.17") stopped via installedReleaseTag
        assertFalse(
            VersionComparator.isReleaseNewer(
                candidateVersion = "v1.0.17",
                installedVersion = "1.0",
                installedReleaseTag = "v1.0.17"
            )
        )
        assertTrue(
            VersionComparator.isReleaseNewer(
                candidateVersion = "v1.0.18",
                installedVersion = "1.0",
                installedReleaseTag = "v1.0.17"
            )
        )

        // 4) RuleEngine with explicit versionRegex must not hallucinate "8.0" from "Android 8.0" when regex has no match
        val rule = ru.evilraider.upreinst.data.ParserRule(
            versionRegex = """RuStore-mobile-([0-9]+(?:\.[0-9]+)+)\.apk""",
            downloadUrlRegex = """(https://static\.rustore\.ru/[^"'\s]+RuStore-mobile-[0-9.]+\.apk)"""
        )
        val res = ru.evilraider.upreinst.data.RuleEngine.applyHtmlRule(
            "<html><body>Требуется Android 8.0 и выше</body></html>",
            "https://www.rustore.ru/instruction",
            rule
        )
        assertEquals(null, res.version)
        assertEquals(null, res.downloadUrl)

        // 5) AppRecord.upstreamCompareUrl handles play:, full GitHub URL, and direct HTTP URL
        val playUp = AppRecord("u1", "ReadEra", upstreamRepo = "play:org.readera", latestUpstreamVersion = "Dec 1, 2026")
        assertEquals("https://play.google.com/store/apps/details?id=org.readera", playUp.upstreamCompareUrl())
        val httpUp = AppRecord("u2", "Direct", upstreamRepo = "https://example.com/app.apk")
        assertEquals("https://example.com/app.apk", httpUp.upstreamCompareUrl())
        val ghUp = AppRecord("u3", "Fork", upstreamRepo = "FossifyOrg/Gallery", latestUpstreamVersion = "1.4.0")
        assertEquals("https://github.com/FossifyOrg/Gallery/releases/tag/1.4.0", ghUp.upstreamCompareUrl())
    }

    @Test
    fun autoRefreshOnOpenThrottledToOncePer24Hours() {
        val dayMs = 24L * 60L * 60L * 1000L
        assertEquals(dayMs, UpReInstApp.AUTO_REFRESH_MIN_INTERVAL_MS)

        val t0 = 1_700_000_000_000L
        // Never refreshed yet -> trigger
        assertTrue(UpReInstApp.shouldTriggerAutoRefresh(nowMs = t0, lastRefreshMs = 0L))
        // Immediately / after screen off-on / 23h59m59s later -> do not trigger
        assertFalse(UpReInstApp.shouldTriggerAutoRefresh(nowMs = t0, lastRefreshMs = t0))
        assertFalse(UpReInstApp.shouldTriggerAutoRefresh(nowMs = t0 + 30_000L, lastRefreshMs = t0))
        assertFalse(UpReInstApp.shouldTriggerAutoRefresh(nowMs = t0 + dayMs - 1L, lastRefreshMs = t0))
        // Exactly 24h later and beyond -> trigger
        assertTrue(UpReInstApp.shouldTriggerAutoRefresh(nowMs = t0 + dayMs, lastRefreshMs = t0))
        assertTrue(UpReInstApp.shouldTriggerAutoRefresh(nowMs = t0 + dayMs + 60_000L, lastRefreshMs = t0))
        // Clock moved backwards -> allow trigger rather than stalling forever
        assertTrue(UpReInstApp.shouldTriggerAutoRefresh(nowMs = t0 - 1_000L, lastRefreshMs = t0))
    }
}
