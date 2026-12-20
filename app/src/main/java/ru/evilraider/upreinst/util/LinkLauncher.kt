package ru.evilraider.upreinst.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.SourceType

object LinkLauncher {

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
                val pkg = record.packageOrModuleId.ifBlank { url.substringAfterLast("/app/").substringBefore("?") }
                if (pkg.isNotBlank()) "rustore://apps.rustore.ru/app/$pkg" else null
            }
            SourceType.TELEGRAM -> {
                val tail = url.substringAfter("t.me/", "").trimStart('@').substringBefore("?")
                    .removePrefix("s/")
                val parts = tail.split('/').filter { it.isNotBlank() }
                when {
                    parts.size >= 2 && parts[1].all { it.isDigit() } ->
                        "tg://resolve?domain=${parts[0]}&post=${parts[1]}"
                    parts.isNotEmpty() -> "tg://resolve?domain=${parts[0]}"
                    else -> null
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
