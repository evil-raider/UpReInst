package ru.evilraider.upreinst.data

object PresetSeedData {

    fun createInitialRecords(): List<AppRecord> {
        val now = System.currentTimeMillis()
        return listOf(
            // --- GitHub Apps & Xposed ---
            AppRecord(
                id = "seed:keymapper",
                displayName = "KeyMapper",
                packageOrModuleId = "io.github.sds100.keymapper",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/keymapperorg/KeyMapper",
                assetRegex = "foss\\.apk$",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:installerx",
                displayName = "InstallerX Revived",
                packageOrModuleId = "com.rosan.installer.x.revived",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/wxxsfxyzm/InstallerX-Revived",
                assetRegex = "online.*\\.apk$",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:nekobox",
                displayName = "NekoBox",
                packageOrModuleId = "moe.nb4a",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/MatsuriDayo/NekoBoxForAndroid",
                updatePolicy = UpdatePolicy.AUTO,
                note = "Подбор APK автоматически по ABI (arm64-v8a)",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:nostoragerestrict",
                displayName = "NoStorageRestrict",
                packageOrModuleId = "com.github.dan.NoStorageRestrict",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/Xposed-Modules-Repo/com.github.dan.nostoragerestrict",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:hma",
                displayName = "Hide My Applist",
                packageOrModuleId = "com.tsng.hidemyapplist",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/Dr-TSNG/Hide-My-Applist",
                assetRegex = "release\\.apk$",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:corepatch",
                displayName = "CorePatch",
                packageOrModuleId = "org.lsposed.corepatch",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/LSPosed/CorePatch",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),

            // --- KernelSU / Magisk Modules ---
            AppRecord(
                id = "seed:vector_lsposed",
                displayName = "Vector (LSPosed)",
                packageOrModuleId = "zygisk_vector",
                entryType = EntryType.KERNELSU_MODULE,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/JingMatrix/LSPosed",
                assetRegex = "Release\\.zip$",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:yabp",
                displayName = "YetAnotherBootloopProtector",
                packageOrModuleId = "YetAnotherBootloopProtector",
                entryType = EntryType.KERNELSU_MODULE,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/Magisk-Modules-Alt-Repo/YetAnotherBootloopProtector",
                assetRegex = "\\.zip$",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:zygisknext",
                displayName = "ZygiskNext",
                packageOrModuleId = "zygisksu",
                entryType = EntryType.KERNELSU_MODULE,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/Dr-TSNG/ZygiskNext",
                assetRegex = "release\\.zip$",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),

            // --- 4PDA Mods ---
            AppRecord(
                id = "seed:opera_mod",
                displayName = "Opera",
                packageOrModuleId = "com.opera.browser",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "",
                assetRegex = "котфуций",
                updatePolicy = UpdatePolicy.AUTO,
                note = "Мод котфуций; укажи ссылку на тему 4PDA",
                needsManualReview = true,
                manualReason = "Укажи ссылку на тему 4PDA",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:touchpal_mod",
                displayName = "TouchPal",
                packageOrModuleId = "com.cootek.smartinputv5",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=256287&st=23760#entry139436147",
                assetRegex = "Touchpal_Android15_mod",
                updatePolicy = UpdatePolicy.MANUAL,
                note = "Touchpal_Android15_mod_15",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:screen_master",
                displayName = "Screen Master",
                packageOrModuleId = "pro.capture.screenshot",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=877452",
                updatePolicy = UpdatePolicy.MANUAL,
                addedAtEpochMs = now
            ),

            // --- Telegram Mods ---
            AppRecord(
                id = "seed:ozon_mod",
                displayName = "Ozon",
                packageOrModuleId = "ru.ozon.app.android",
                entryType = EntryType.APP,
                sourceType = SourceType.TELEGRAM,
                sourceUrl = "https://t.me/BlackViperMod",
                updatePolicy = UpdatePolicy.MANUAL,
                note = "BlackViperMod",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:tasker_mod",
                displayName = "Tasker",
                packageOrModuleId = "net.dinglisch.android.taskerm",
                entryType = EntryType.APP,
                sourceType = SourceType.TELEGRAM,
                sourceUrl = "https://t.me/youarefinished_mods",
                updatePolicy = UpdatePolicy.MANUAL,
                note = "youarefinished_mods (канал стал приватным)",
                addedAtEpochMs = now
            ),

            // --- Personal LLM Apps (EntryType.APP + isLlmFork = true status flag) ---
            AppRecord(
                id = "seed:nothingtweaks",
                displayName = "NothingTweaks",
                packageOrModuleId = "com.souleven.nothingos",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/evil-raider/NothingTweaks",
                isLlmFork = true,
                forkRepo = "evil-raider/NothingTweaks",
                upstreamRepo = "RevealedSoulEven/NothingTweaks",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:fossify_gallery",
                displayName = "Gallery",
                packageOrModuleId = "org.fossify.gallery",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/evil-raider/Gallery",
                isLlmFork = true,
                forkRepo = "evil-raider/Gallery",
                upstreamRepo = "FossifyOrg/Gallery",
                updatePolicy = UpdatePolicy.AUTO,
                note = "Личная правка: заполнение экрана + поворот по датчику",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:fenrir",
                displayName = "Fenrir for VK",
                packageOrModuleId = "dev.ragnarok.fenrir",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/evil-raider/Fenrir-for-VK",
                isLlmFork = true,
                forkRepo = "evil-raider/Fenrir-for-VK",
                upstreamRepo = "umerov1999/Fenrir-for-VK",
                updatePolicy = UpdatePolicy.AUTO,
                note = "Сквозной плейлист онлайн+офлайн",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:iconify",
                displayName = "Iconify",
                packageOrModuleId = "com.drdisagree.iconify.foss",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/evil-raider/Iconify",
                isLlmFork = true,
                forkRepo = "evil-raider/Iconify",
                upstreamRepo = "Mahmud0808/Iconify",
                assetRegex = "foss",
                updatePolicy = UpdatePolicy.AUTO,
                note = "foss — без гугл-либы для обоев с глубиной, standard — полная",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:solid_picker",
                displayName = "Solid Picker Xposed",
                packageOrModuleId = "dev.solidpicker.xposed",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/evil-raider/solid-picker-xposed",
                isLlmFork = true,
                forkRepo = "evil-raider/solid-picker-xposed",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:lawndesk",
                displayName = "Lawndesk",
                packageOrModuleId = "net.ohrz.lawndesk",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/evil-raider/Lawndesk",
                isLlmFork = true,
                forkRepo = "evil-raider/Lawndesk",
                upstreamRepo = "j67678/Lawndesk",
                updatePolicy = UpdatePolicy.MANUAL,
                note = "Лаунчер; иконки и настройки бэкапятся в ZIP через root",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:ticktick_mod",
                displayName = "TickTick",
                packageOrModuleId = "com.ticktick.task",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                isLlmFork = true,
                updatePolicy = UpdatePolicy.MANUAL,
                note = "LLM (личная правка smali, не форк)",
                addedAtEpochMs = now
            ),

            // --- Store / 4PDA Mods ---
            AppRecord(
                id = "seed:mirpay",
                displayName = "MirPay",
                packageOrModuleId = "ru.nspk.mirpay",
                entryType = EntryType.APP,
                sourceType = SourceType.RUSTORE,
                sourceUrl = "https://www.rustore.ru/catalog/app/ru.nspk.mirpay",
                updatePolicy = UpdatePolicy.MANUAL,
                note = "1.63 не работала из-за рута; 1.61.1.350 ок; 1.65 пашет",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:avito",
                displayName = "Авито",
                packageOrModuleId = "com.avito.android",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=314451",
                backupSourceType = SourceType.TELEGRAM,
                backupSourceUrl = "https://t.me/BlackViperMod",
                assetRegex = "black\\s*viper",
                assetRegex2 = "pabushabi",
                preferredModder = "Black Viper",
                updatePolicy = UpdatePolicy.AUTO,
                note = "Мод 4PDA (Black Viper / pabushabi; резерв: BlackViperMod)",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:digiclock",
                displayName = "Виджет DIGI Clock Plus",
                packageOrModuleId = "sk.michalec.DigiClockWidgetPro",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=385786",
                assetRegex = "nurik",
                preferredModder = "NURIK",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:cpuz",
                displayName = "CPU-Z",
                packageOrModuleId = "com.cpuid.cpu_z",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=472281",
                assetRegex = "cpu[-_\\s+]*z.*balatan|balatan.*cpu[-_\\s+]*z",
                assetRegex2 = "cpu[-_\\s+]*z",
                assetRegex3 = "",
                preferredModder = "Balatan",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:mxplayer",
                displayName = "MX Player",
                packageOrModuleId = "com.mxtech.videoplayer.ad",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=253883",
                assetRegex = "youarefinished",
                assetRegex2 = "balatan",
                assetRegex3 = "pro|mod|patched",
                preferredModder = "youarefinished",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:filterbox",
                displayName = "FilterBox",
                packageOrModuleId = "com.catchingnow.np",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=996327",
                assetRegex = "pro|premium|mod|modded|rus",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:pingtools",
                displayName = "PingTools Pro",
                packageOrModuleId = "ua.com.streamsoft.pingtoolspro",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=398433",
                assetRegex = "_mod\\.apk|Mod\\.apk|Paid\\s*Mod|Чистый\\s*мод|Lite\\s*Mod",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:usbcamera",
                displayName = "USB Camera Pro",
                packageOrModuleId = "com.shenyaocn.android.usbcamerapro",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=948561",
                assetRegex = "USB[_\\s+]+Camera[_\\s+]+Pro",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:wps",
                displayName = "WPS Office",
                packageOrModuleId = "cn.wps.moffice_eng",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=275306",
                assetRegex = "balatan",
                assetRegex2 = "youarefinished",
                assetRegex3 = "premium|pro|mod",
                preferredModder = "Balatan",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:wifianalyzer",
                displayName = "WiFi Analyzer",
                packageOrModuleId = "abdelrahman.wifianalyzerpro",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=1062310",
                assetRegex = "\\bpro\\b|paid|premium|unlocked|модификац",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "app:ru.dublgis.dgismobile",
                displayName = "2ГИС",
                packageOrModuleId = "ru.dublgis.dgismobile",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=12004",
                assetRegex = "runner24|runner",
                assetRegex2 = "Мод5",
                preferredModder = "runner24",
                updatePolicy = UpdatePolicy.AUTO,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:pikabu",
                displayName = "Пикабу",
                packageOrModuleId = "ru.pikabu.android",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                updatePolicy = UpdatePolicy.MANUAL,
                note = "Мод 4PDA — укажи тему",
                addedAtEpochMs = now
            )
        )
    }

    /** Curated rules applied automatically during v1.0.13 migration (and exported in rule packs). */
    fun curatedRulesV1013(): List<ParserRule> = listOf(
        ParserRule(
            targetRecordId = "app:ru.dublgis.dgismobile",
            packageOrModuleId = "ru.dublgis.dgismobile",
            displayName = "2ГИС",
            sourceType = SourceType.FOUR_PDA,
            entryType = EntryType.APP,
            updatePolicy = UpdatePolicy.AUTO,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=12004",
            assetRegex = "runner24|runner",
            assetRegex2 = "Мод5",
            preferModder = "runner24",
            spoilerHint = "Дополнительно",
            scanLastPages = 10,
            requireModKeywords = false,
            charset = "windows-1251",
            enabled = true
        ),
        ParserRule(
            targetRecordId = "seed:avito",
            packageOrModuleId = "com.avito.android",
            displayName = "Авито",
            sourceType = SourceType.FOUR_PDA,
            entryType = EntryType.APP,
            updatePolicy = UpdatePolicy.AUTO,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=314451",
            backupSourceUrl = "https://t.me/BlackViperMod",
            assetRegex = "black\\s*viper",
            assetRegex2 = "pabushabi",
            preferModder = "Black Viper",
            spoilerHint = "Модификации",
            scanLastPages = 7,
            requireModKeywords = true,
            charset = "windows-1251",
            enabled = true
        ),
        ParserRule(
            targetRecordId = "seed:usbcamera",
            packageOrModuleId = "com.shenyaocn.android.usbcamerapro",
            displayName = "USB Camera Pro",
            sourceType = SourceType.FOUR_PDA,
            entryType = EntryType.APP,
            updatePolicy = UpdatePolicy.AUTO,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=948561",
            assetRegex = "USB[_\\s+]+Camera[_\\s+]+Pro",
            preferModder = "",
            spoilerHint = "Модификации",
            scanLastPages = 7,
            requireModKeywords = true,
            charset = "windows-1251",
            enabled = true
        ),
        ParserRule(
            targetRecordId = "app:ua.com.streamsoft.pingtoolspro",
            packageOrModuleId = "ua.com.streamsoft.pingtoolspro",
            displayName = "PingTools Pro",
            sourceType = SourceType.FOUR_PDA,
            entryType = EntryType.APP,
            updatePolicy = UpdatePolicy.AUTO,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=398433",
            assetRegex = "_mod\\.apk|Mod\\.apk|Paid\\s*Mod|Чистый\\s*мод|Lite\\s*Mod",
            preferModder = "",
            spoilerHint = "Модификации",
            scanLastPages = 7,
            requireModKeywords = true,
            charset = "windows-1251",
            enabled = true
        ),
        ParserRule(
            targetRecordId = "app:sk.michalec.DigiClockWidgetPro",
            packageOrModuleId = "sk.michalec.DigiClockWidgetPro",
            displayName = "Виджет DIGI Clock Plus",
            sourceType = SourceType.FOUR_PDA,
            entryType = EntryType.APP,
            updatePolicy = UpdatePolicy.AUTO,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=385786",
            assetRegex = "nurik",
            preferModder = "NURIK",
            spoilerHint = "Модификации",
            scanLastPages = 7,
            requireModKeywords = true,
            charset = "windows-1251",
            enabled = true
        ),
        ParserRule(
            targetRecordId = "seed:filterbox",
            packageOrModuleId = "com.catchingnow.np",
            displayName = "FilterBox",
            sourceType = SourceType.FOUR_PDA,
            entryType = EntryType.APP,
            updatePolicy = UpdatePolicy.AUTO,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=996327",
            assetRegex = "pro|premium|mod|modded|rus",
            preferModder = "",
            spoilerHint = "Модификации",
            scanLastPages = 7,
            requireModKeywords = true,
            charset = "windows-1251",
            enabled = true
        ),
        ParserRule(
            targetRecordId = "app:abdelrahman.wifianalyzerpro",
            packageOrModuleId = "abdelrahman.wifianalyzerpro",
            displayName = "WiFi Analyzer",
            sourceType = SourceType.FOUR_PDA,
            entryType = EntryType.APP,
            updatePolicy = UpdatePolicy.AUTO,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=1062310",
            assetRegex = "\\bpro\\b|paid|premium|unlocked|модификац",
            preferModder = "",
            spoilerHint = "Модификации",
            scanLastPages = 7,
            requireModKeywords = true,
            charset = "windows-1251",
            enabled = true
        ),
        ParserRule(
            targetRecordId = "seed:cpuz",
            packageOrModuleId = "com.cpuid.cpu_z",
            displayName = "CPU-Z",
            sourceType = SourceType.FOUR_PDA,
            entryType = EntryType.APP,
            updatePolicy = UpdatePolicy.AUTO,
            sourceUrl = "https://4pda.to/forum/index.php?showtopic=472281",
            assetRegex = "cpu[-_\\s+]*z.*balatan|balatan.*cpu[-_\\s+]*z",
            assetRegex2 = "cpu[-_\\s+]*z",
            preferModder = "Balatan",
            spoilerHint = "Модификации",
            scanLastPages = 7,
            requireModKeywords = true,
            charset = "windows-1251",
            enabled = true
        ),
        ParserRule(
            targetRecordId = "mod:nicm_netlink_vowifi_fix",
            packageOrModuleId = "nicm_netlink_vowifi_fix",
            displayName = "Qualcomm NICM Netlink VoWiFi Fix",
            sourceType = SourceType.GITHUB,
            entryType = EntryType.KERNELSU_MODULE,
            updatePolicy = UpdatePolicy.AUTO,
            sourceUrl = "https://github.com/evil-raider/AdGuardSplitProxy/tree/main/nicm-vowifi-ksu-module",
            enabled = true,
            note = "Fixes Qualcomm libnicm_netlink.so messageQuery() missing NLM_F_MULTI recvfrom loop (VoWiFi + VPN ip rules fix for Nothing A059)"
        ),
        ParserRule(
            targetRecordId = "mod:mihomo_proxy",
            packageOrModuleId = "mihomo_proxy",
            displayName = "Mihomo Local Proxy (AdGuard Split)",
            sourceType = SourceType.GITHUB,
            entryType = EntryType.KERNELSU_MODULE,
            updatePolicy = UpdatePolicy.AUTO,
            sourceUrl = "https://github.com/evil-raider/AdGuardSplitProxy/tree/main/ksu-module",
            enabled = true,
            note = "Root Mihomo proxy daemon on 127.0.0.1:7891 (Wi-Fi) & 7892 (Mobile) + Zashboard WebUI (no iptables/TUN)"
        )
    )

    /** Exact package corrections from earlier v1.0.0 seed guesses. */
    val LEGACY_SEED_PACKAGE_FIXES = mapOf(
        "seed:nothingtweaks" to "com.souleven.nothingos",
        "seed:solid_picker" to "dev.solidpicker.xposed",
        "seed:corepatch" to "org.lsposed.corepatch",
        "seed:nostoragerestrict" to "com.github.dan.NoStorageRestrict",
        "seed:vector_lsposed" to "zygisk_vector"
    )

    /** Seed IDs migrated from store/unknown to 4PDA mods in v1.0.5. */
    val FOUR_PDA_MOD_SEED_IDS = setOf(
        "seed:ticktick_mod",
        "seed:avito",
        "seed:digiclock",
        "seed:cpuz",
        "seed:mxplayer",
        "seed:filterbox",
        "seed:pingtools",
        "seed:usbcamera",
        "seed:wps",
        "seed:wifianalyzer"
    )

    /** Old NOTE entries to remove during DB migration. */
    val REMOVED_NOTE_IDS = setOf("seed:stores_check", "seed:ksu_modules_repo", "seed:spare")
}
