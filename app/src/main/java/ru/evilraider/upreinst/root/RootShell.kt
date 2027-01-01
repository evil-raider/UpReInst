package ru.evilraider.upreinst.root

import ru.evilraider.upreinst.util.AppLog
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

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
    private const val ROOT_CACHE_MS = 30_000L

    @Volatile
    var lastRootCheckOk: Boolean = false
        private set

    @Volatile
    private var lastRootCheckAtMs: Long = 0L

    private const val MAX_EXEC_OUTPUT_CHARS = 2 * 1024 * 1024

    @Volatile
    private var mountMasterSupported: Boolean? = null

    @Volatile
    private var mountMasterLastFailMs: Long = 0L

    private fun supportsMountMaster(): Boolean {
        if (mountMasterSupported == true) return true
        val now = System.currentTimeMillis()
        if (mountMasterSupported == false && (now - mountMasterLastFailMs) < 10_000L) {
            return false
        }
        val ok = runCatching {
            val p = ProcessBuilder("su", "-mm", "-c", "id")
                .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
                .redirectErrorStream(true)
                .start()
            runCatching { p.outputStream.close() }
            val outBuf = StringBuffer()
            val readerThread = Thread {
                runCatching {
                    p.inputStream.bufferedReader().use { outBuf.append(it.readText()) }
                }
            }.apply { isDaemon = true; start() }
            val finished = p.waitFor(5, TimeUnit.SECONDS)
            if (!finished) {
                p.destroyForcibly()
                readerThread.join(300)
                false
            } else {
                readerThread.join(500)
                outBuf.toString().contains("uid=0") && p.exitValue() == 0
            }
        }.getOrDefault(false)
        mountMasterSupported = ok
        if (!ok) mountMasterLastFailMs = now
        return ok
    }

    fun exec(command: String, timeoutSec: Long = 120, globalMountNamespace: Boolean = false): ShellResult {
        var process: Process? = null
        return try {
            val useMm = globalMountNamespace && supportsMountMaster()
            val pb = if (useMm) {
                ProcessBuilder("su", "-mm", "-c", command)
            } else {
                ProcessBuilder("su", "-c", command)
            }
            val devNull = File("/dev/null")
            if (devNull.exists()) {
                pb.redirectInput(ProcessBuilder.Redirect.from(devNull))
            }
            process = pb.start()
            runCatching { process.outputStream.close() }
            val outBuf = StringBuffer()
            val errBuf = StringBuffer()
            val p = process
            fun drainBounded(stream: java.io.InputStream, buf: StringBuffer): Thread =
                Thread {
                    runCatching {
                        stream.bufferedReader().use { reader ->
                            val chunk = CharArray(4096)
                            var truncated = false
                            while (true) {
                                val n = reader.read(chunk)
                                if (n <= 0) break
                                val remaining = MAX_EXEC_OUTPUT_CHARS - buf.length
                                if (remaining > 0) {
                                    buf.append(chunk, 0, minOf(n, remaining))
                                } else if (!truncated) {
                                    buf.append("\n…[truncated]")
                                    truncated = true
                                }
                            }
                        }
                    }
                }.apply { isDaemon = true }
            val tOut = drainBounded(p.inputStream, outBuf)
            val tErr = drainBounded(p.errorStream, errBuf)
            tOut.start()
            tErr.start()
            val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                p.destroyForcibly()
                tOut.join(500)
                tErr.join(500)
                return ShellResult(-1, outBuf.toString().trim(), "Таймаут выполнения su (${timeoutSec}s)")
            }
            tOut.join(2000)
            tErr.join(2000)
            ShellResult(p.exitValue(), outBuf.toString().trim(), errBuf.toString().trim())
        } catch (e: Exception) {
            AppLog.log(TAG, "su error: ${e.message}")
            ShellResult(-1, "", e.message ?: "Ошибка запуска su")
        } finally {
            process?.let { p ->
                runCatching { if (p.isAlive) p.destroyForcibly() }
                runCatching { p.inputStream.close() }
                runCatching { p.errorStream.close() }
                runCatching { p.outputStream.close() }
            }
        }
    }

    fun isValidAndroidPackage(pkg: String): Boolean =
        pkg.matches(Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$"))

    fun isRootAvailable(useCache: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (useCache && lastRootCheckOk && (now - lastRootCheckAtMs) < ROOT_CACHE_MS) {
            return true
        }
        val res = exec("id", timeoutSec = 10)
        val ok = res.isSuccess && res.stdout.contains("uid=0")
        lastRootCheckOk = ok
        lastRootCheckAtMs = now
        return ok
    }

    fun requireRoot(): Result<Unit> =
        if (isRootAvailable(useCache = true)) Result.success(Unit)
        else Result.failure(IllegalStateException("Root-доступ отсутствует (фоллбэк отключён)"))

    internal fun isPmInstallSuccess(res: ShellResult): Boolean {
        if (!res.isSuccess) return false
        val out = res.combined
        return out.contains("Success", ignoreCase = true) ||
            out.contains("Completed with warning", ignoreCase = true)
    }

    private fun extractArchiveAbis(file: File?): List<String> {
        if (file == null || !file.exists()) return emptyList()
        val abis = linkedSetOf<String>()
        val libRegex = Regex("^lib/([^/]+)/[^/]+\\.so$", RegexOption.IGNORE_CASE)
        runCatching {
            ZipFile(file).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (e.isDirectory) continue
                    libRegex.find(e.name)?.groupValues?.getOrNull(1)?.let { abis.add(it) }
                    if (e.name.endsWith(".apk", ignoreCase = true)) {
                        runCatching {
                            java.util.zip.ZipInputStream(zf.getInputStream(e)).use { sub ->
                                while (true) {
                                    val se = sub.nextEntry ?: break
                                    if (!se.isDirectory) {
                                        libRegex.find(se.name)?.groupValues?.getOrNull(1)?.let { abis.add(it) }
                                    }
                                    sub.closeEntry()
                                }
                            }
                        }
                    }
                }
            }
        }
        return abis.toList().sorted()
    }

    internal fun formatInstallFailure(rawOutput: String, file: File?): String {
        if (rawOutput.contains("INSTALL_FAILED_NO_MATCHING_ABIS", ignoreCase = true)) {
            val foundAbis = extractArchiveAbis(file).joinToString(", ").ifBlank { "не определены" }
            val deviceAbis = runCatching { android.os.Build.SUPPORTED_ABIS.joinToString(", ") }
                .getOrDefault("arm64-v8a")
            return "Несовместимая архитектура APK: в файле только [$foundAbis], а устройство поддерживает [$deviceAbis]"
        }
        val cleaned = rawOutput.lineSequence()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                    !line.startsWith("Success: streamed ", ignoreCase = true) &&
                    !line.all { it == '*' || it == '=' || it == '-' }
            }
            .joinToString("\n")
        return cleaned.ifBlank { rawOutput.trim() }
    }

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
        if (res.exitCode == -1) {
            exec("rm -f $dst", timeoutSec = 10)
        }
        return if (isPmInstallSuccess(res)) {
            if (res.combined.contains("Warning", ignoreCase = true)) {
                AppLog.warn(TAG, "APK installed with pm warning (${apkFile.name}): ${res.combined.take(300)}")
            } else {
                AppLog.log(TAG, "APK installed OK: ${apkFile.name}")
            }
            Result.success(Unit)
        } else {
            val raw = res.combined.ifBlank { "pm install вернул код ${res.exitCode}" }
            val msg = formatInstallFailure(raw, apkFile)
            AppLog.log(TAG, "APK install failed: $msg")
            Result.failure(IllegalStateException(msg))
        }
    }

    /**
     * Installs either a single APK file or a split-APK ZIP/APKS bundle (e.g. from RuStore v2/download-link).
     * Distinguishes single APK vs split bundle by checking for AndroidManifest.xml at the archive root.
     */
    fun installApkOrSplitArchive(file: File): Result<Unit> {
        requireRoot().getOrElse { return Result.failure(it) }
        if (!file.exists() || file.length() == 0L) {
            return Result.failure(IllegalStateException("Файл APK/архива не найден или пуст"))
        }

        val isSingleApk = runCatching {
            ZipFile(file).use { zf -> zf.getEntry("AndroidManifest.xml") != null }
        }.getOrElse { err ->
            return Result.failure(IllegalStateException("Повреждённый APK/ZIP архив: ${err.message}"))
        }
        if (isSingleApk) {
            return installApk(file)
        }

        val tmpLocalDir = File(file.parentFile ?: File("/data/local/tmp"), "split_${System.currentTimeMillis()}").apply {
            mkdirs()
        }
        val remoteDir = "/data/local/tmp/upreinst_split_${System.currentTimeMillis()}"
        try {
            val extractedApks = mutableListOf<File>()
            ZipFile(file).use { zf ->
                val entries = zf.entries()
                var idx = 0
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !entry.name.endsWith(".apk", ignoreCase = true)) continue
                    val out = File(tmpLocalDir, "part_${idx++}.apk")
                    zf.getInputStream(entry).use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (out.length() > 0L) extractedApks.add(out)
                }
            }
            if (extractedApks.isEmpty()) {
                return Result.failure(IllegalStateException("В архиве не найдено ни одного .apk"))
            }
            if (extractedApks.size == 1) {
                return installApk(extractedApks.first())
            }

            val totalSize = extractedApks.sumOf { it.length() }
            val copyLines = extractedApks.mapIndexed { i, f ->
                "cp ${quote(f.absolutePath)} ${quote("$remoteDir/part_$i.apk")} && chmod 644 ${quote("$remoteDir/part_$i.apk")}"
            }.joinToString(" && ")
            val writeLines = extractedApks.mapIndexed { i, f ->
                "pm install-write -S ${f.length()} \"${'$'}SID\" part_$i ${quote("$remoteDir/part_$i.apk")} || { pm install-abandon \"${'$'}SID\" >/dev/null 2>&1; rm -rf ${quote(remoteDir)}; exit 3; }"
            }.joinToString("\n")
            val cmd = """
                mkdir -p ${quote(remoteDir)} && chmod 755 ${quote(remoteDir)} || exit 1
                $copyLines || { rm -rf ${quote(remoteDir)}; exit 2; }
                CREATE_OUT=$(pm install-create -r -d -S $totalSize 2>&1)
                CREATE_RC=$?
                SID=$(echo "${'$'}CREATE_OUT" | sed -n 's/.*\[\([0-9][0-9]*\)\].*/\1/p' | head -n 1)
                if [ "${'$'}CREATE_RC" -ne 0 ] || [ -z "${'$'}SID" ]; then
                  echo "pm install-create failed: ${'$'}CREATE_OUT" >&2
                  rm -rf ${quote(remoteDir)}
                  exit 2
                fi
                $writeLines
                pm install-commit "${'$'}SID"
                RC=$?
                if [ "${'$'}RC" -ne 0 ]; then
                  pm install-abandon "${'$'}SID" >/dev/null 2>&1 || true
                fi
                rm -rf ${quote(remoteDir)}
                exit ${'$'}RC
            """.trimIndent()
            AppLog.log(TAG, "Installing split-APK bundle (${extractedApks.size} parts, ${totalSize / 1024} KB)")
            val res = exec(cmd, timeoutSec = 240)
            if (res.exitCode == -1) {
                exec("rm -rf ${quote(remoteDir)}", timeoutSec = 10)
            }
            return if (isPmInstallSuccess(res)) {
                if (res.combined.contains("Warning", ignoreCase = true)) {
                    AppLog.warn(TAG, "Split-APK installed with pm warning (${file.name}): ${res.combined.take(300)}")
                } else {
                    AppLog.log(TAG, "Split-APK installed OK: ${file.name}")
                }
                Result.success(Unit)
            } else {
                val raw = res.combined.ifBlank { "pm install-commit вернул код ${res.exitCode}" }
                val msg = formatInstallFailure(raw, file)
                AppLog.log(TAG, "Split-APK install failed: $msg")
                Result.failure(IllegalStateException(msg))
            }
        } finally {
            runCatching { tmpLocalDir.deleteRecursively() }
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
            export ASH_STANDALONE=1 KSU=true INTERACTIVE=false
            if [ -x /data/adb/ksud ]; then
              /data/adb/ksud module install $dst </dev/null
            elif [ -x /data/adb/ksu/bin/ksud ]; then
              /data/adb/ksu/bin/ksud module install $dst </dev/null
            elif command -v ksud >/dev/null 2>&1; then
              ksud module install $dst </dev/null
            elif [ -x /data/adb/apd ]; then
              /data/adb/apd module install $dst </dev/null
            elif command -v magisk >/dev/null 2>&1; then
              magisk --install-module $dst </dev/null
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
        if (res.exitCode == -1) {
            exec("rm -f $dst", timeoutSec = 10)
        }
        return if (res.isSuccess) {
            AppLog.log(TAG, "Module installed OK: ${zipFile.name}")
            Result.success(res.combined.ifBlank { "Модуль установлен (требуется перезагрузка)" })
        } else {
            val raw = res.combined.ifBlank { "Ошибка установки модуля (код ${res.exitCode})" }
            val msg = formatInstallFailure(raw, zipFile)
            AppLog.log(TAG, "Module install failed: $msg")
            Result.failure(IllegalStateException(msg))
        }
    }

    fun listKernelSuModules(): Result<List<KernelSuModuleInfo>> {
        requireRoot().getOrElse { return Result.failure(it) }
        val script = """
            if [ ! -d /data/adb/modules ]; then exit 0; fi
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
            return Result.failure(IllegalStateException(res.combined.ifBlank { "Ошибка чтения модулей KernelSU (код ${res.exitCode})" }))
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
        if (!isValidAndroidPackage(pkg)) {
            return Result.failure(IllegalArgumentException("Некорректный пакет лаунчера: $pkg"))
        }
        val outPath = quote(outputTarGz.absolutePath)
        val ts = System.currentTimeMillis()
        val tmpTar = "/data/local/tmp/upreinst_launcher_$ts.tar.gz"
        val tmpTarQ = quote(tmpTar)
        val stageDir = "/data/local/tmp/upreinst_lstage_$ts"
        val stageDirQ = quote(stageDir)
        val cmd = """
            DATA_DIR=""
            for p in "/data_mirror/data_ce/null/0/$pkg" "/data/user/0/$pkg" "/data/data/$pkg"; do
              if [ -d "${'$'}p" ]; then DATA_DIR="${'$'}p"; break; fi
            done
            if [ -z "${'$'}DATA_DIR" ]; then
              echo "Каталог данных $pkg не найден" >&2
              exit 2
            fi
            mkdir -p "$stageDir" || exit 4
            ITEMS=""
            if [ -d "${'$'}DATA_DIR/databases" ]; then
              mkdir -p "$stageDir/databases"
              for f in "${'$'}DATA_DIR/databases/"*; do
                [ -f "${'$'}f" ] || continue
                bn=$(basename "${'$'}f")
                case "${'$'}bn" in
                  reflection.events*|app_icons.db*|widgetpreviews.db*|*-journal|*-wal|*-shm) continue ;;
                esac
                cp "${'$'}f" "$stageDir/databases/${'$'}bn" || true
                [ -f "${'$'}DATA_DIR/databases/${'$'}bn-wal" ] && cp "${'$'}DATA_DIR/databases/${'$'}bn-wal" "$stageDir/databases/" || true
                [ -f "${'$'}DATA_DIR/databases/${'$'}bn-shm" ] && cp "${'$'}DATA_DIR/databases/${'$'}bn-shm" "$stageDir/databases/" || true
              done
              if [ -n "$(ls -A "$stageDir/databases" 2>/dev/null)" ]; then
                ITEMS="${'$'}ITEMS databases"
              else
                rmdir "$stageDir/databases" 2>/dev/null || true
              fi
            fi
            if [ -d "${'$'}DATA_DIR/shared_prefs" ]; then
              cp -r "${'$'}DATA_DIR/shared_prefs" "$stageDir/shared_prefs" && ITEMS="${'$'}ITEMS shared_prefs"
            fi
            if [ -z "${'$'}ITEMS" ]; then
              rm -rf "$stageDir"
              echo "Нет databases/shared_prefs в ${'$'}DATA_DIR" >&2
              exit 3
            fi
            tar -czf $tmpTarQ -C "$stageDir" ${'$'}ITEMS || { rm -rf "$stageDir" $tmpTarQ; exit 4; }
            cp $tmpTarQ $outPath && chmod 644 $outPath
            RC=$?
            rm -rf "$stageDir" $tmpTarQ
            exit ${'$'}RC
        """.trimIndent()
        AppLog.log(TAG, "Backing up launcher data for $pkg")
        val res = exec(cmd, timeoutSec = 60, globalMountNamespace = true)
        if (res.exitCode == -1) {
            exec("rm -rf $stageDirQ $tmpTarQ", timeoutSec = 10, globalMountNamespace = true)
        }
        return if (res.isSuccess && outputTarGz.exists() && outputTarGz.length() > 0L) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(res.combined.ifBlank { "Ошибка бэкапа лаунчера" }))
        }
    }

    fun restoreLauncherData(launcherPackage: String, archiveTarGz: File): Result<Unit> {
        requireRoot().getOrElse { return Result.failure(it) }
        val pkg = launcherPackage.trim()
        if (!isValidAndroidPackage(pkg)) {
            return Result.failure(IllegalArgumentException("Некорректный пакет лаунчера: $pkg"))
        }
        if (!archiveTarGz.exists() || archiveTarGz.length() == 0L) {
            return Result.failure(IllegalStateException("Архив лаунчера пуст или не найден"))
        }
        val src = quote(archiveTarGz.absolutePath)
        val ts = System.currentTimeMillis()
        val tmpTar = "/data/local/tmp/upreinst_restore_$ts.tar.gz"
        val tmpTarQ = quote(tmpTar)
        val stageDir = "/data/local/tmp/upreinst_stage_$ts"
        val stageDirQ = quote(stageDir)
        val cmd = """
            DATA_DIR=""
            for p in "/data_mirror/data_ce/null/0/$pkg" "/data/user/0/$pkg" "/data/data/$pkg"; do
              if [ -d "${'$'}p" ]; then DATA_DIR="${'$'}p"; break; fi
            done
            if [ -z "${'$'}DATA_DIR" ]; then
              echo "Лаунчер $pkg не установлен (каталог данных не найден)" >&2
              exit 2
            fi
            OWNER=$(stat -c '%u:%g' "${'$'}DATA_DIR")
            cp $src $tmpTarQ && chmod 644 $tmpTarQ || exit 3
            # Validate archive entries against Tar Slip:
            # 1) Reject absolute paths and any '..' path segment
            BAD_TRAV=$(tar -tzf $tmpTarQ 2>/dev/null | grep -E '(^/|(^|/)\.\.(/|$))' | head -n 1)
            if [ -n "${'$'}BAD_TRAV" ]; then
              echo "Небезопасный путь в архиве лаунчера: ${'$'}BAD_TRAV" >&2
              rm -f $tmpTarQ
              exit 5
            fi
            # 2) Reject any entry outside databases/ or shared_prefs/
            BAD_ROOT=$(tar -tzf $tmpTarQ 2>/dev/null | grep -vE '^(\./)?(databases|shared_prefs)(/|$)' | head -n 1)
            if [ -n "${'$'}BAD_ROOT" ]; then
              echo "Недопустимый каталог в архиве лаунчера: ${'$'}BAD_ROOT" >&2
              rm -f $tmpTarQ
              exit 5
            fi
            # Stage-extract first before deleting live launcher data
            mkdir -p $stageDirQ || { rm -f $tmpTarQ; exit 4; }
            if ! tar -xzf $tmpTarQ -C $stageDirQ; then
              echo "Ошибка распаковки архива лаунчера" >&2
              rm -rf $stageDirQ $tmpTarQ
              exit 4
            fi
            # Reject symlinks inside extracted directories
            if [ -n "$(find $stageDirQ -type l 2>/dev/null | head -n 1)" ]; then
              echo "Архив лаунчера содержит симлинки" >&2
              rm -rf $stageDirQ $tmpTarQ
              exit 5
            fi
            am force-stop $pkg
            swap_dir() {
              SUB="${'$'}1"
              if [ ! -d $stageDirQ/"${'$'}SUB" ]; then return 0; fi
              BAK="${'$'}DATA_DIR/${'$'}SUB.upreinst_bak"
              rm -rf "${'$'}BAK"
              if [ -d "${'$'}DATA_DIR/${'$'}SUB" ]; then
                mv "${'$'}DATA_DIR/${'$'}SUB" "${'$'}BAK" || return 1
              fi
              if cp -a $stageDirQ/"${'$'}SUB" "${'$'}DATA_DIR/${'$'}SUB"; then
                rm -rf "${'$'}BAK"
                return 0
              else
                rm -rf "${'$'}DATA_DIR/${'$'}SUB"
                [ -d "${'$'}BAK" ] && mv "${'$'}BAK" "${'$'}DATA_DIR/${'$'}SUB"
                return 1
              fi
            }
            if ! swap_dir databases || ! swap_dir shared_prefs; then
              echo "Ошибка копирования данных лаунчера (выполнен откат)" >&2
              rm -rf $stageDirQ $tmpTarQ
              exit 6
            fi
            rm -rf $stageDirQ $tmpTarQ
            chown -R "${'$'}OWNER" "${'$'}DATA_DIR/databases" "${'$'}DATA_DIR/shared_prefs" 2>/dev/null || true
            restorecon -R "${'$'}DATA_DIR/databases" "${'$'}DATA_DIR/shared_prefs" 2>/dev/null || true
            monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || true
            exit 0
        """.trimIndent()
        AppLog.log(TAG, "Restoring launcher data for $pkg")
        val res = exec(cmd, timeoutSec = 90, globalMountNamespace = true)
        if (res.exitCode == -1) {
            exec("rm -rf $stageDirQ $tmpTarQ", timeoutSec = 10, globalMountNamespace = true)
        }
        return if (res.isSuccess) {
            AppLog.log(TAG, "Launcher restored OK: $pkg")
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(res.combined.ifBlank { "Ошибка восстановления лаунчера" }))
        }
    }

    /**
     * Evaluates Google Play's `appstate` auto-update flag.
     * In Play Store `localappstate.db`:
     *  - `auto_update`: 0 = default/unspecified (enabled), 1 = enabled, 2 = explicitly disabled per-app.
     *  - `auto_update_flags`: bit 0 set indicates per-app opt-out.
     */
    internal fun isPlayAutoUpdateDisabledFlag(columnName: String, flag: Int): Boolean {
        if (flag < 0) return false
        return when (columnName) {
            "auto_update" -> flag == 2
            else -> (flag and 1) != 0
        }
    }

    /**
     * Reads per-app auto-update status from Google Play's localappstate.db via Root.
     * Returns map of packageName -> true when auto-update is explicitly disabled in Play Store.
     * Uses Android's built-in SQLiteDatabase (no external `sqlite3` CLI required).
     */
    fun readGooglePlayAutoUpdateDisabled(cacheDir: File): Result<Map<String, Boolean>> = runCatching {
        requireRoot().getOrThrow()
        val tmpDir = File(cacheDir, "gplay_probe_${System.nanoTime()}_${Thread.currentThread().id}").apply { mkdirs() }
        val dstDb = File(tmpDir, "localappstate.db")
        val dstWal = File(tmpDir, "localappstate.db-wal")
        val dstShm = File(tmpDir, "localappstate.db-shm")
        val uid = android.os.Process.myUid()
        try {
            val copyCmd = """
                SRC=""
                for p in \
                  "/data_mirror/data_ce/null/0/com.android.vending/databases/localappstate.db" \
                  "/data/user/0/com.android.vending/databases/localappstate.db" \
                  "/data/data/com.android.vending/databases/localappstate.db"; do
                  if [ -f "${'$'}p" ]; then SRC="${'$'}p"; break; fi
                done
                if [ -z "${'$'}SRC" ]; then
                  echo "missing localappstate.db (mirror=$(ls /data_mirror/data_ce/null/0/com.android.vending/databases 2>&1 | tr '\n' ' '))" >&2
                  exit 2
                fi
                cp "${'$'}SRC" ${quote(dstDb.absolutePath)} && chown $uid:$uid ${quote(dstDb.absolutePath)} && chmod 600 ${quote(dstDb.absolutePath)} || exit 3
                [ -f "${'$'}SRC-wal" ] && cp "${'$'}SRC-wal" ${quote(dstWal.absolutePath)} && chown $uid:$uid ${quote(dstWal.absolutePath)} && chmod 600 ${quote(dstWal.absolutePath)} || true
                [ -f "${'$'}SRC-shm" ] && cp "${'$'}SRC-shm" ${quote(dstShm.absolutePath)} && chown $uid:$uid ${quote(dstShm.absolutePath)} && chmod 600 ${quote(dstShm.absolutePath)} || true
                exit 0
            """.trimIndent()
            val res = exec(copyCmd, timeoutSec = 20, globalMountNamespace = true)
            if (!res.isSuccess || !dstDb.exists()) {
                throw IllegalStateException(res.combined.ifBlank { "Не удалось прочитать БД Google Play" })
            }

            val result = mutableMapOf<String, Boolean>()
            val flagCounts = mutableMapOf<Int, Int>()
            android.database.sqlite.SQLiteDatabase.openDatabase(
                dstDb.absolutePath,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY
            ).use { db ->
                val cols = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(appstate)", null).use { c ->
                    while (c.moveToNext()) {
                        cols.add(c.getString(1).lowercase())
                    }
                }
                AppLog.log(TAG, "GPlay appstate cols: ${cols.sorted().joinToString(",")}")
                val autoCol = when {
                    "auto_update" in cols -> "auto_update"
                    "auto_update_flags" in cols -> "auto_update_flags"
                    else -> throw IllegalStateException("В БД Play нет колонки auto_update")
                }
                db.rawQuery("SELECT package_name, $autoCol FROM appstate", null).use { c ->
                    while (c.moveToNext()) {
                        val pkg = c.getString(0).orEmpty()
                        if (pkg.isBlank()) continue
                        val flag = if (c.isNull(1)) -1 else c.getInt(1)
                        if (flag >= 0) {
                            flagCounts[flag] = (flagCounts[flag] ?: 0) + 1
                            result[pkg] = isPlayAutoUpdateDisabledFlag(autoCol, flag)
                        }
                    }
                }
            }
            AppLog.log(TAG, "GPlay auto-update read OK: ${result.size} pkgs, disabled=${result.values.count { it }}, dist=$flagCounts")
            result
        } finally {
            runCatching { tmpDir.deleteRecursively() }
        }
    }

    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
