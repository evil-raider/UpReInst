package ru.evilraider.upreinst.util

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

data class ApkFileMeta(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val certSha256: String
)

/**
 * Inspects installed packages and downloaded APK / split-APK archives for package identity
 * and signing certificate SHA-256 so UpReInst can distinguish the user's current modder from
 * an alternative modder (whose signature differs).
 */
object ApkInspector {

    fun getInstalledCertSha256(pm: PackageManager, packageName: String): String {
        val pkg = packageName.trim()
        if (pkg.isBlank()) return ""
        return runCatching {
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    pkg,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            }
            extractCertSha256(pi)
        }.getOrDefault("")
    }

    fun inspectApkOrArchive(pm: PackageManager, file: File): ApkFileMeta? {
        if (!file.exists() || file.length() == 0L) return null
        val isSingleApk = runCatching {
            ZipFile(file).use { zf -> zf.getEntry("AndroidManifest.xml") != null }
        }.getOrDefault(true)
        if (isSingleApk) {
            return inspectSingleApk(pm, file)
        }
        // Split-APK ZIP/APKS bundle: try base.apk first, then largest entries until PackageManager parses one
        val tmpDir = File(file.parentFile ?: File("/tmp"), "inspect_${System.currentTimeMillis()}").apply { mkdirs() }
        return try {
            ZipFile(file).use { zf ->
                val entries = zf.entries().toList().filter { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) }
                val ordered = entries.sortedWith(
                    compareByDescending<java.util.zip.ZipEntry> {
                        it.name.substringAfterLast('/').equals("base.apk", ignoreCase = true)
                    }.thenByDescending {
                        it.name.contains("base", ignoreCase = true)
                    }.thenByDescending { it.size }
                )
                for (chosen in ordered) {
                    val out = File(tmpDir, "candidate.apk")
                    zf.getInputStream(chosen).use { input -> out.outputStream().use { input.copyTo(it) } }
                    val meta = inspectSingleApk(pm, out)
                    if (meta != null) return meta
                }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { tmpDir.deleteRecursively() }
        }
    }

    private fun inspectSingleApk(pm: PackageManager, apkFile: File): ApkFileMeta? = runCatching {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(flags.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } ?: return@runCatching null
        val verCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode
        else @Suppress("DEPRECATION") pi.versionCode.toLong()
        ApkFileMeta(
            packageName = pi.packageName.orEmpty(),
            versionName = pi.versionName.orEmpty(),
            versionCode = verCode,
            certSha256 = extractCertSha256(pi)
        )
    }.getOrNull()

    private fun extractCertSha256(pi: PackageInfo): String {
        val signingInfo = pi.signingInfo ?: return ""
        val signers = if (signingInfo.hasMultipleSigners()) {
            signingInfo.apkContentsSigners
        } else {
            signingInfo.signingCertificateHistory
        }
        val firstBytes = signers?.firstOrNull()?.toByteArray() ?: return ""
        return computeSha256Hex(firstBytes)
    }

    fun computeSha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }
}
