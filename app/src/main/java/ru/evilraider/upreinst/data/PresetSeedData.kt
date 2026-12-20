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
                packageOrModuleId = "com.github.dan.nostoragerestrict",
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
                packageOrModuleId = "com.coderstory.toolkit",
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
                packageOrModuleId = "zygisk_lsposed",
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
            AppRecord(
                id = "seed:ksu_modules_repo",
                displayName = "KernelSU Modules (каталог)",
                packageOrModuleId = "modules.kernelsu.org",
                entryType = EntryType.NOTE,
                sourceType = SourceType.KERNELSU_REPO,
                sourceUrl = "https://modules.kernelsu.org",
                updatePolicy = UpdatePolicy.MANUAL,
                note = "Каталог дополнительных модулей KernelSU",
                addedAtEpochMs = now
            ),

            // --- 4PDA Mods ---
            AppRecord(
                id = "seed:opera_mod",
                displayName = "Opera (мод котфуций)",
                packageOrModuleId = "com.opera.browser",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "",
                fourPdaKeyword = "котфуций",
                updatePolicy = UpdatePolicy.AUTO,
                note = "Укажи ссылку на тему Opera на 4PDA; сверять версию мода с официальной",
                needsManualReview = true,
                manualReason = "Укажи ссылку на тему 4PDA",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:touchpal_mod",
                displayName = "TouchPal Android 15 mod",
                packageOrModuleId = "com.cootek.smartinputv5",
                entryType = EntryType.APP,
                sourceType = SourceType.FOUR_PDA,
                sourceUrl = "https://4pda.to/forum/index.php?showtopic=256287&st=23760#entry139436147",
                fourPdaKeyword = "Touchpal_Android15_mod",
                updatePolicy = UpdatePolicy.MANUAL,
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
                displayName = "Ozon (BlackViperMod)",
                packageOrModuleId = "ru.ozon.app.android",
                entryType = EntryType.APP,
                sourceType = SourceType.TELEGRAM,
                sourceUrl = "https://t.me/BlackViperMod",
                updatePolicy = UpdatePolicy.MANUAL,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:tasker_mod",
                displayName = "Tasker (mods)",
                packageOrModuleId = "net.dinglisch.android.taskerm",
                entryType = EntryType.APP,
                sourceType = SourceType.TELEGRAM,
                sourceUrl = "https://t.me/youarefinished_mods",
                updatePolicy = UpdatePolicy.MANUAL,
                addedAtEpochMs = now
            ),

            // --- Personal LLM Forks (with verified GitHub upstream repos) ---
            AppRecord(
                id = "seed:nothingtweaks",
                displayName = "NothingTweaks (LLM)",
                packageOrModuleId = "com.rse.nothingtweaks",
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
                displayName = "Gallery (LLM)",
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
                displayName = "Fenrir for VK (LLM)",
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
                displayName = "Iconify (LLM)",
                packageOrModuleId = "com.drdisagree.iconify",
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
                displayName = "Solid Picker Xposed (LLM)",
                packageOrModuleId = "ru.evilraider.solidpicker",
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
                displayName = "Lawndesk (LLM)",
                packageOrModuleId = "net.ohrz.lawndesk",
                entryType = EntryType.APP,
                sourceType = SourceType.GITHUB,
                sourceUrl = "https://github.com/evil-raider/Lawndesk",
                isLlmFork = true,
                forkRepo = "evil-raider/Lawndesk",
                upstreamRepo = "j67678/Lawndesk",
                updatePolicy = UpdatePolicy.MANUAL,
                note = "Лаунчер; иконки и настройки бэкапятся в общий ZIP через root",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:ticktick_mod",
                displayName = "TickTick (LLM, smali)",
                packageOrModuleId = "com.ticktick.task",
                entryType = EntryType.APP,
                sourceType = SourceType.CUSTOM_URL,
                isLlmFork = true,
                updatePolicy = UpdatePolicy.MANUAL,
                note = "Личная правка smali",
                addedAtEpochMs = now
            ),

            // --- Store / Manual Check Notes ---
            AppRecord(
                id = "seed:mirpay",
                displayName = "MirPay",
                packageOrModuleId = "ru.nspk.mirpay",
                entryType = EntryType.APP,
                sourceType = SourceType.RUSTORE,
                sourceUrl = "https://www.rustore.ru/catalog/app/ru.nspk.mirpay",
                updatePolicy = UpdatePolicy.MANUAL,
                note = "1.63 не работала из-за рута; 1.61.1.350 ок; 1.65 пашет — обновлять осторожно",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:stores_check",
                displayName = "Проверить RuStore + Google Play",
                packageOrModuleId = "stores.manual.check",
                entryType = EntryType.NOTE,
                sourceType = SourceType.GOOGLE_PLAY,
                sourceUrl = "https://play.google.com/store/apps",
                backupSourceType = SourceType.RUSTORE,
                backupSourceUrl = "https://www.rustore.ru/catalog",
                updatePolicy = UpdatePolicy.MANUAL,
                note = "Проверить, всё ли обновилось автоматически",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:avito",
                displayName = "Авито",
                packageOrModuleId = "com.avito.android",
                entryType = EntryType.APP,
                sourceType = SourceType.RUSTORE,
                sourceUrl = "https://www.rustore.ru/catalog/app/com.avito.android",
                updatePolicy = UpdatePolicy.MANUAL,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:digiclock",
                displayName = "Digi Clock Widget",
                packageOrModuleId = "sk.michalec.SimpleDigiClockWidget",
                entryType = EntryType.APP,
                sourceType = SourceType.GOOGLE_PLAY,
                updatePolicy = UpdatePolicy.MANUAL,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:cpuz",
                displayName = "CPU-Z",
                packageOrModuleId = "com.cpuid.cpu_z",
                entryType = EntryType.APP,
                sourceType = SourceType.GOOGLE_PLAY,
                updatePolicy = UpdatePolicy.MANUAL,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:mxplayer",
                displayName = "MX Player",
                packageOrModuleId = "com.mxtech.videoplayer.ad",
                entryType = EntryType.APP,
                sourceType = SourceType.UNKNOWN,
                updatePolicy = UpdatePolicy.MANUAL,
                note = "Проверить источник (магазин или мод)",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:filterbox",
                displayName = "FilterBox",
                packageOrModuleId = "com.catchingnow.np",
                entryType = EntryType.APP,
                sourceType = SourceType.GOOGLE_PLAY,
                updatePolicy = UpdatePolicy.MANUAL,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:pingtools",
                displayName = "PingTools",
                packageOrModuleId = "ua.com.streamsoft.pingtools",
                entryType = EntryType.APP,
                sourceType = SourceType.GOOGLE_PLAY,
                updatePolicy = UpdatePolicy.MANUAL,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:usbcamera",
                displayName = "USB Camera Pro",
                packageOrModuleId = "com.shenyaocn.android.usbcamerapro",
                entryType = EntryType.APP,
                sourceType = SourceType.UNKNOWN,
                updatePolicy = UpdatePolicy.MANUAL,
                note = "Указать источник (4PDA / магазин)",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:wps",
                displayName = "WPS Office",
                packageOrModuleId = "cn.wps.moffice_eng",
                entryType = EntryType.APP,
                sourceType = SourceType.UNKNOWN,
                updatePolicy = UpdatePolicy.MANUAL,
                note = "Указать источник (4PDA / магазин)",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:wifianalyzer",
                displayName = "WiFi Analyzer",
                packageOrModuleId = "com.vrem.wifianalyzer",
                entryType = EntryType.APP,
                sourceType = SourceType.UNKNOWN,
                updatePolicy = UpdatePolicy.MANUAL,
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:pikabu",
                displayName = "Пикабу",
                packageOrModuleId = "ru.pikabu.android",
                entryType = EntryType.APP,
                sourceType = SourceType.UNKNOWN,
                updatePolicy = UpdatePolicy.MANUAL,
                note = "Проверить, обновился ли сам / источник",
                addedAtEpochMs = now
            ),
            AppRecord(
                id = "seed:spare",
                displayName = "<Запасной пункт>",
                packageOrModuleId = "spare.placeholder",
                entryType = EntryType.NOTE,
                sourceType = SourceType.CUSTOM_URL,
                updatePolicy = UpdatePolicy.FREEZE,
                note = "Запасной слот под будущий софт",
                addedAtEpochMs = now
            )
        )
    }
}
