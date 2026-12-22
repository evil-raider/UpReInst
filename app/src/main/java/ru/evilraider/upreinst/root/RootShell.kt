package ru.evilraider.upreinst.root

import ru.evilraider.upreinst.util.AppLog
import java.io.File
import java.util.concurrent.TimeUnit

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val isSuccess: Boolean get() = exitCode == 0
    val combined: String get() = buildString {
        if (stdout.isNotBlank()) append(stdout.trim())
        if (stderr.isNotBlank()) {
            if (isNotEmpty()) append('\n')
            append(stderr.trim())
        }
    }
}

data class KernelSuModuleInfo(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Long,
    val description: String,
    val disabled: Boolean
)

/**
 * Strict Root-only shell helper. Zero fallback to standard Android package installer intents.
 */
object RootShell {

    private const val TAG = "Root"

    @Volatile
    var lastRootCheckOk: Boolean = false
        private set

    fun exec(command: String, timeoutSec: Long = 120): ShellResult {
        return try {
            val process = ProcessBuilder("su", "-c", command).start()
            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            val tOut = Thread {
                runCatching { process.inputStream.bufferedReader().forEachLine { outBuf.appendLine(it) } }
            }
            val tErr = Thread {
                runCatching { process.errorStream.bufferedReader().forEachLine { errBuf.appendLine(it) } }
            }
            tOut.start()
            tErr.start()
            val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return ShellResult(-1, outBuf.toString(), "Таймаут выполнения su (${timeoutSec}s)")
            }
            tOut.join(2000)
            tErr.join(2000)
            ShellResult(process.exitValue(), outBuf.toString().trim(), errBuf.toString().trim())
        } catch (e: Exception) {
            AppLog.log(TAG, "su error: ${e.message}")
            ShellResult(-1, "", e.message ?: "Ошибка запуска su")
        }
    }

    fun isRootAvailable(): Boolean {
        val res = exec("id", timeoutSec = 10)
        val ok = res.isSuccess && res.stdout.contains("uid=0")
        lastRootCheckOk = ok
        return ok
    }

    fun requireRoot(): Result<Unit> =
        if (isRootAvailable()) Result.success(Unit)
        else Result.failure(IllegalStateException("Root-доступ отсутствует (фоллбэк отключён)"))

    fun installApk(apkFile: File): Result<Unit> {
        requireRoot().getOrElse { return Result.failure(it) }
        if (!apkFile.exists() || apkFile.length() == 0L) {
            return Result.failure(IllegalStateException("Файл APK не найден или пуст"))
        }
        val tmpPath = "/data/local/tmp/upreinst_${System.currentTimeMillis()}.apk"
        val src = quote(apkFile.absolutePath)
        val dst = quote(tmpPath)
        val cmd = """
            cp $src $dst && chmod 644 $dst && pm install -r -d $dst;
            RC=$?;
            rm -f $dst;
            exit ${'$'}RC
        """.trimIndent()
        AppLog.log(TAG, "Installing APK via root: ${apkFile.name}")
        val res = exec(cmd, timeoutSec = 180)
        return if (res.isSuccess && res.stdout.contains("Success", ignoreCase = true)) {
            AppLog.log(TAG, "APK installed OK: ${apkFile.name}")
            Result.success(Unit)
        } else {
            val msg = res.combined.ifBlank { "pm install вернул код ${res.exitCode}" }
            AppLog.log(TAG, "APK install failed: $msg")
            Result.failure(IllegalStateException(msg))
        }
    }

    fun installKernelSuModule(zipFile: File): Result<String> {
        requireRoot().getOrElse { return Result.failure(it) }
        if (!zipFile.exists() || zipFile.length() == 0L) {
            return Result.failure(IllegalStateException("ZIP-архив модуля не найден или пуст"))
        }
        val tmpPath = "/data/local/tmp/upreinst_mod_${System.currentTimeMillis()}.zip"
        val src = quote(zipFile.absolutePath)
        val dst = quote(tmpPath)
        val cmd = """
            cp $src $dst && chmod 644 $dst || exit 1
            if [ -x /data/adb/ksud ]; then
              /data/adb/ksud module install $dst
            elif [ -x /data/adb/ksu/bin/ksud ]; then
              /data/adb/ksu/bin/ksud module install $dst
            elif command -v ksud >/dev/null 2>&1; then
              ksud module install $dst
            elif [ -x /data/adb/apd ]; then
              /data/adb/apd module install $dst
            elif command -v magisk >/dev/null 2>&1; then
              magisk --install-module $dst
            else
              echo "Не найден ksud, apd или magisk" >&2
              rm -f $dst
              exit 127
            fi
            RC=$?
            rm -f $dst
            exit ${'$'}RC
        """.trimIndent()
        AppLog.log(TAG, "Installing module ZIP via root: ${zipFile.name}")
        val res = exec(cmd, timeoutSec = 240)
        return if (res.isSuccess) {
            AppLog.log(TAG, "Module installed OK: ${zipFile.name}")
            Result.success(res.combined.ifBlank { "Модуль установлен (требуется перезагрузка)" })
        } else {
            val msg = res.combined.ifBlank { "Ошибка установки модуля (код ${res.exitCode})" }
            AppLog.log(TAG, "Module install failed: $msg")
            Result.failure(IllegalStateException(msg))
        }
    }

    fun listKernelSuModules(): Result<List<KernelSuModuleInfo>> {
        requireRoot().getOrElse { return Result.failure(it) }
        val script = """
            for d in /data/adb/modules/*; do
              [ -d "${'$'}d" ] || continue
              prop="${'$'}d/module.prop"
              [ -f "${'$'}prop" ] || continue
              echo "===MOD==="
              if [ -f "${'$'}d/disable" ]; then echo "__disabled=1"; else echo "__disabled=0"; fi
              cat "${'$'}prop"
              echo ""
            done
        """.trimIndent()
        val res = exec(script, timeoutSec = 20)
        if (!res.isSuccess && res.stdout.isBlank()) {
            return Result.success(emptyList())
        }
        return Result.success(parseKernelSuModuleDump(res.stdout))
    }

    fun parseKernelSuModuleDump(dump: String): List<KernelSuModuleInfo> {
        val result = mutableListOf<KernelSuModuleInfo>()
        val blocks = dump.split("===MOD===").map { it.trim() }.filter { it.isNotBlank() }
        for (block in blocks) {
            val map = mutableMapOf<String, String>()
            block.lineSequence().forEach { line ->
                val idx = line.indexOf('=')
                if (idx > 0) {
                    val key = line.substring(0, idx).trim()
                    val value = line.substring(idx + 1).trim()
                    map[key] = value
                }
            }
            val id = map["id"].orEmpty()
            if (id.isBlank()) continue
            result.add(
                KernelSuModuleInfo(
                    id = id,
                    name = map["name"].orEmpty().ifBlank { id },
                    version = map["version"].orEmpty(),
                    versionCode = map["versionCode"]?.toLongOrNull() ?: 0L,
                    description = map["description"].orEmpty(),
                    disabled = map["__disabled"] == "1"
                )
            )
        }
        return result
    }

    fun backupLauncherData(launcherPackage: String, outputTarGz: File): Result<Unit> {
        requireRoot().getOrElse { return Result.failure(it) }
        val pkg = launcherPackage.trim()
        if (!pkg.matches(Regex("[a-zA-Z0-9_.]+"))) {
            return Result.failure(IllegalArgumentException("Некорректный пакет лаунчера: $pkg"))
        }
        val dataDir = "/data/data/$pkg"
        val outPath = quote(outputTarGz.absolutePath)
        val tmpTar = "/data/local/tmp/upreinst_launcher_${System.currentTimeMillis()}.tar.gz"
        val tmpTarQ = quote(tmpTar)
        val cmd = """
            if [ ! -d $dataDir ]; then
              echo "Каталог $dataDir не найден" >&2
              exit 2
            fi
            ITEMS=""
            [ -d $dataDir/databases ] && ITEMS="${'$'}ITEMS databases"
            [ -d $dataDir/shared_prefs ] && ITEMS="${'$'}ITEMS shared_prefs"
            if [ -z "${'$'}ITEMS" ]; then
              echo "Нет databases/shared_prefs в $dataDir" >&2
              exit 3
            fi
            tar -czf $tmpTarQ -C $dataDir ${'$'}ITEMS || exit 4
            cp $tmpTarQ $outPath && chmod 644 $outPath
            RC=$?
            rm -f $tmpTarQ
            exit ${'$'}RC
        """.trimIndent()
        AppLog.log(TAG, "Backing up launcher data for $pkg")
        val res = exec(cmd, timeoutSec = 60)
        return if (res.isSuccess && outputTarGz.exists() && outputTarGz.length() > 0L) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(res.combined.ifBlank { "Ошибка бэкапа лаунчера" }))
        }
    }

    fun restoreLauncherData(launcherPackage: String, archiveTarGz: File): Result<Unit> {
        requireRoot().getOrElse { return Result.failure(it) }
        val pkg = launcherPackage.trim()
        if (!pkg.matches(Regex("[a-zA-Z0-9_.]+"))) {
            return Result.failure(IllegalArgumentException("Некорректный пакет лаунчера: $pkg"))
        }
        if (!archiveTarGz.exists() || archiveTarGz.length() == 0L) {
            return Result.failure(IllegalStateException("Архив лаунчера пуст или не найден"))
        }
        val dataDir = "/data/data/$pkg"
        val src = quote(archiveTarGz.absolutePath)
        val tmpTar = "/data/local/tmp/upreinst_restore_${System.currentTimeMillis()}.tar.gz"
        val tmpTarQ = quote(tmpTar)
        val cmd = """
            if [ ! -d $dataDir ]; then
              echo "Лаунчер $pkg не установлен (нет $dataDir)" >&2
              exit 2
            fi
            OWNER=$(stat -c '%u:%g' $dataDir)
            cp $src $tmpTarQ && chmod 644 $tmpTarQ || exit 3
            am force-stop $pkg
            rm -rf $dataDir/databases $dataDir/shared_prefs
            tar -xzf $tmpTarQ -C $dataDir || { rm -f $tmpTarQ; exit 4; }
            rm -f $tmpTarQ
            chown -R "${'$'}OWNER" $dataDir/databases $dataDir/shared_prefs 2>/dev/null || true
            restorecon -R $dataDir/databases $dataDir/shared_prefs 2>/dev/null || true
            monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || true
            exit 0
        """.trimIndent()
        AppLog.log(TAG, "Restoring launcher data for $pkg")
        val res = exec(cmd, timeoutSec = 90)
        return if (res.isSuccess) {
            AppLog.log(TAG, "Launcher restored OK: $pkg")
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(res.combined.ifBlank { "Ошибка восстановления лаунчера" }))
        }
    }

    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
