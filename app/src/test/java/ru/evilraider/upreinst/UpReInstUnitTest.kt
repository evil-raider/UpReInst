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
        val err = AppRecord("1", "Err", lastError = "boom", sourceType = SourceType.GITHUB)
        val unk = AppRecord("2", "Unk", sourceType = SourceType.UNKNOWN)
        val miss = AppRecord("3", "Miss", sourceType = SourceType.GITHUB, installState = InstallState.NOT_INSTALLED)
        val fork = AppRecord("4", "Fork", sourceType = SourceType.GITHUB, upstreamUpdateAvailable = true)
        val auto = AppRecord("5", "Auto", sourceType = SourceType.GITHUB, hasAutoUpdateReady = true)
        val normal = AppRecord("6", "Norm", sourceType = SourceType.GITHUB, installState = InstallState.INSTALLED)
        val play = AppRecord("7", "Play", sourceType = SourceType.GOOGLE_PLAY, installState = InstallState.INSTALLED)
        val rs = AppRecord("8", "RS", sourceType = SourceType.RUSTORE, installState = InstallState.INSTALLED)

        assertTrue(err.importanceRank() < unk.importanceRank())
        assertTrue(unk.importanceRank() < miss.importanceRank())
        assertTrue(miss.importanceRank() < fork.importanceRank())
        assertTrue(fork.importanceRank() < auto.importanceRank())
        assertTrue(auto.importanceRank() < normal.importanceRank())
        assertTrue(normal.importanceRank() < play.importanceRank())
        assertEquals(play.importanceRank(), rs.importanceRank())
    }
}
