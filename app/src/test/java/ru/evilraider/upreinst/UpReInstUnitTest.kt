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
}
