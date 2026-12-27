package ru.evilraider.upreinst.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.EntryType
import ru.evilraider.upreinst.data.SourceType

object LinkLauncher {

    fun openInstalledApp(
        context: Context,
        packageName: String,
        entryType: EntryType
    ): Result<Unit> = runCatching {
        if (entryType == EntryType.KERNELSU_MODULE) {
            throw IllegalStateException("Модуль KernelSU нельзя запустить как приложение")
        }
        val pkg = packageName.trim()
        if (pkg.isBlank()) {
            throw IllegalStateException("У записи нет packageName")
        }
        val pm = context.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(pkg)
        if (launchIntent == null) {
            val isInstalled = try {
                pm.getPackageInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
            val msg = if (isInstalled) {
                "У приложения нет экрана запуска"
            } else {
                "Приложение не установлено ($pkg)"
            }
            throw IllegalStateException(msg)
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
    }

    fun openRecord(context: Context, record: AppRecord): Result<Unit> = runCatching {
        val url = record.effectiveOpenUrl()
        if (url.isBlank()) {
            throw IllegalStateException("У записи нет ссылки")
        }

        // Try native deep links first for stores and Telegram
        val deepLink: String? = when (record.sourceType) {
            SourceType.GOOGLE_PLAY -> {
                val pkg = record.packageOrModuleId.ifBlank { extractQueryParam(url, "id") }
                if (pkg.isNotBlank()) "market://details?id=$pkg" else null
            }
            SourceType.RUSTORE -> {
                val pkg = record.packageOrModuleId.ifBlank {
                    url.substringAfterLast("/app/", "").substringBefore("?").substringBefore("/")
                }
                if (pkg.isNotBlank()) "rustore://apps.rustore.ru/app/$pkg" else null
            }
            SourceType.TELEGRAM -> {
                val tail = url.substringAfter("t.me/", "").trimStart('@').substringBefore("?")
                    .removePrefix("s/")
                val parts = tail.split('/').filter { it.isNotBlank() }
                val first = parts.firstOrNull().orEmpty()
                val isPrivate = first.startsWith("+") ||
                    first.equals("joinchat", ignoreCase = true) ||
                    first.equals("c", ignoreCase = true)
                when {
                    isPrivate || first.isBlank() -> null
                    parts.size >= 2 && parts[1].all { it.isDigit() } ->
                        "tg://resolve?domain=$first&post=${parts[1]}"
                    else -> "tg://resolve?domain=$first"
                }
            }
            else -> null
        }

        if (deepLink != null) {
            val nativeIntent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(nativeIntent)
                return@runCatching
            } catch (_: ActivityNotFoundException) {
                // Fall through to standard HTTP URL
            }
        }

        openUrl(context, url).getOrThrow()
    }

    fun openUrl(context: Context, url: String): Result<Unit> = runCatching {
        val trimmed = url.trim()
        require(trimmed.isNotBlank()) { "Пустая ссылка" }
        val normalized = if (trimmed.startsWith("http://") || trimmed.startsWith("https://") ||
            trimmed.startsWith("market://") || trimmed.startsWith("rustore://") || trimmed.startsWith("tg://")
        ) trimmed else "https://$trimmed"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun extractQueryParam(url: String, key: String): String {
        return runCatching { Uri.parse(url).getQueryParameter(key).orEmpty() }.getOrDefault("")
    }
}
