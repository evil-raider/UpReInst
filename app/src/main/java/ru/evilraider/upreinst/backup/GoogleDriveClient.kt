package ru.evilraider.upreinst.backup

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import ru.evilraider.upreinst.data.SettingsStore
import ru.evilraider.upreinst.util.AppLog
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class DriveBackupFile(
    val id: String,
    val name: String,
    val createdTime: String,
    val sizeBytes: Long
)

/**
 * Pure REST Google Drive API v3 client using Google Identity Services AuthorizationClient
 * for native Android OAuth (bound to package name + signing SHA-1 in Google Cloud Console).
 */
class GoogleDriveClient(
    context: Context,
    private val settings: SettingsStore
) {
    private val appContext = context.applicationContext

    fun completeAuthorization(accessToken: String): Result<String> = runCatching {
        require(accessToken.isNotBlank()) { "Пустой токен доступа Google" }
        synchronized(tokenLock) {
            cachedAccessToken = accessToken
            cachedTokenExpiresAtMs = System.currentTimeMillis() + TOKEN_CACHE_MS
            settings.driveConnected = true
        }
        // Fetch account email best-effort
        runCatching {
            val email = fetchUserEmail()
            if (email.isNotBlank()) settings.driveConnectedEmail = email
        }
        AppLog.log("Drive", "AuthorizationClient connected: ${settings.driveConnectedEmail}")
        settings.driveConnectedEmail
    }

    fun disconnect() {
        val email = settings.driveConnectedEmail
        val prevToken = synchronized(tokenLock) {
            cachedAccessToken.also {
                cachedAccessToken = ""
                cachedTokenExpiresAtMs = 0L
            }
        }
        val authClient = runCatching { Identity.getAuthorizationClient(appContext) }.getOrNull()
        if (authClient != null) {
            if (prevToken.isNotBlank()) {
                runCatching {
                    Tasks.await(
                        authClient.clearToken(ClearTokenRequest.builder().setToken(prevToken).build()),
                        10,
                        TimeUnit.SECONDS
                    )
                }
            }
            if (email.isNotBlank()) {
                runCatching {
                    Tasks.await(
                        authClient.revokeAccess(
                            RevokeAccessRequest.builder()
                                .setAccount(Account(email, "com.google"))
                                .setScopes(listOf(Scope(SCOPE)))
                                .build()
                        ),
                        10,
                        TimeUnit.SECONDS
                    )
                }
            }
        }
        settings.clearDriveAuth()
        AppLog.log("Drive", "Disconnected")
    }

    private fun ensureAccessToken(forceRefresh: Boolean = false): Result<String> = synchronized(tokenLock) {
        runCatching {
            require(settings.isDriveConnected()) { "Google Диск не подключён" }
            if (!forceRefresh &&
                cachedAccessToken.isNotBlank() &&
                System.currentTimeMillis() < cachedTokenExpiresAtMs
            ) {
                return@runCatching cachedAccessToken
            }
            val authClient = Identity.getAuthorizationClient(appContext)
            if (forceRefresh && cachedAccessToken.isNotBlank()) {
                runCatching {
                    Tasks.await(
                        authClient.clearToken(ClearTokenRequest.builder().setToken(cachedAccessToken).build()),
                        10,
                        TimeUnit.SECONDS
                    )
                }
                cachedAccessToken = ""
                cachedTokenExpiresAtMs = 0L
            }
            val result = Tasks.await(
                authClient.authorize(buildAuthorizationRequest(settings.driveConnectedEmail.ifBlank { null })),
                20,
                TimeUnit.SECONDS
            )
            if (result.hasResolution()) {
                throw IllegalStateException("Требуется повторно подключить Google Диск в настройках")
            }
            val token = result.accessToken.orEmpty()
            if (token.isBlank()) {
                throw IllegalStateException("Google Play Services не вернул токен доступа")
            }
            cachedAccessToken = token
            cachedTokenExpiresAtMs = System.currentTimeMillis() + TOKEN_CACHE_MS
            token
        }
    }

    private fun <T> executeAuthed(
        buildRequest: (token: String) -> Request,
        handleResponse: (okhttp3.Response) -> T
    ): T {
        var token = ensureAccessToken(forceRefresh = false).getOrThrow()
        var req = buildRequest(token)
        val first = ru.evilraider.upreinst.net.SourceClients.executeWithRouting(req.url.toString(), forCheck = false) { client, _ ->
            client.newCall(req).execute().use { resp ->
                if (resp.code == 401) null else handleResponse(resp)
            }
        }
        if (first != null) return first
        token = ensureAccessToken(forceRefresh = true).getOrThrow()
        req = buildRequest(token)
        return ru.evilraider.upreinst.net.SourceClients.executeWithRouting(req.url.toString(), forCheck = false) { client, _ ->
            client.newCall(req).execute().use { resp -> handleResponse(resp) }
        }
    }

    private fun fetchUserEmail(): String {
        return executeAuthed(
            buildRequest = { token ->
                Request.Builder()
                    .url("https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)")
                    .header("Authorization", "Bearer $token")
                    .build()
            },
            handleResponse = { resp ->
                if (!resp.isSuccessful) return@executeAuthed ""
                JSONObject(resp.body?.string().orEmpty())
                    .optJSONObject("user")
                    ?.optString("emailAddress")
                    .orEmpty()
            }
        )
    }

    private fun ensureBackupFolder(ignoreCache: Boolean = false): String {
        val cached = settings.driveFolderId.trim()
        if (!ignoreCache && cached.isNotBlank() && FOLDER_ID_REGEX.matches(cached)) return cached
        if (cached.isNotBlank() && !FOLDER_ID_REGEX.matches(cached)) {
            settings.driveFolderId = ""
        }

        val q = URLEncoder.encode(
            "name = '$FOLDER_NAME' and mimeType = 'application/vnd.google-apps.folder' and trashed = false",
            "UTF-8"
        )
        val foundId = executeAuthed(
            buildRequest = { token ->
                Request.Builder()
                    .url("https://www.googleapis.com/drive/v3/files?q=$q&fields=files(id,name)")
                    .header("Authorization", "Bearer $token")
                    .build()
            },
            handleResponse = { resp ->
                if (!resp.isSuccessful) return@executeAuthed ""
                val files = JSONObject(resp.body?.string().orEmpty()).optJSONArray("files")
                if (files != null && files.length() > 0) files.getJSONObject(0).getString("id") else ""
            }
        )
        if (foundId.isNotBlank()) {
            settings.driveFolderId = foundId
            return foundId
        }

        val meta = JSONObject().apply {
            put("name", FOLDER_NAME)
            put("mimeType", "application/vnd.google-apps.folder")
        }
        return executeAuthed(
            buildRequest = { token ->
                Request.Builder()
                    .url("https://www.googleapis.com/drive/v3/files")
                    .header("Authorization", "Bearer $token")
                    .post(meta.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            },
            handleResponse = { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IllegalStateException("Ошибка создания папки Drive: HTTP ${resp.code}")
                val id = JSONObject(bodyStr).getString("id")
                settings.driveFolderId = id
                id
            }
        )
    }

    fun uploadBackupAndRotate(zipFile: File, keepCount: Int): Result<String> =
        uploadFileAndRotate(
            file = zipFile,
            mimeType = "application/zip",
            rotationPrefix = PREFIX_BACKUP,
            keepCount = keepCount,
            updateBackupTimestamp = true
        )

    fun uploadFileAndRotate(
        file: File,
        mimeType: String,
        rotationPrefix: String,
        keepCount: Int,
        updateBackupTimestamp: Boolean = false
    ): Result<String> = runCatching {
        var folderId = ensureBackupFolder()
        var uploadedId = ""
        var retried = false
        while (true) {
            val pair = executeAuthed(
                buildRequest = { token ->
                    val meta = JSONObject().apply {
                        put("name", file.name)
                        put("parents", org.json.JSONArray().put(folderId))
                    }
                    val multipart = MultipartBody.Builder()
                        .setType("multipart/related".toMediaType())
                        .addPart(meta.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .addPart(file.asRequestBody(mimeType.toMediaType()))
                        .build()
                    Request.Builder()
                        .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name")
                        .header("Authorization", "Bearer $token")
                        .post(multipart)
                        .build()
                },
                handleResponse = { resp -> resp.code to resp.body?.string().orEmpty() }
            )
            if (pair.first in 200..299) {
                uploadedId = JSONObject(pair.second).getString("id")
                break
            } else if (pair.first == 404 && !retried) {
                retried = true
                settings.driveFolderId = ""
                folderId = ensureBackupFolder(ignoreCache = true)
            } else {
                throw IllegalStateException("Ошибка загрузки на Drive: HTTP ${pair.first}")
            }
        }

        // Rotate only files sharing the same artifact prefix so rules/logs/samples never evict backups
        val existing = listFilesByPrefix(rotationPrefix).getOrDefault(emptyList())
        if (keepCount > 0 && existing.size > keepCount) {
            existing.drop(keepCount).forEach { old ->
                deleteFile(old.id)
            }
        }
        if (updateBackupTimestamp) {
            settings.lastDriveBackupEpochMs = System.currentTimeMillis()
        }
        AppLog.log("Drive", "Uploaded ${file.name} (id=$uploadedId, prefix=$rotationPrefix, kept=$keepCount)")
        uploadedId
    }

    fun listBackups(): Result<List<DriveBackupFile>> = listFilesByPrefix(PREFIX_BACKUP)

    fun listRulesFiles(): Result<List<DriveBackupFile>> = listFilesByPrefix(PREFIX_RULES)

    fun listFilesByPrefix(prefix: String): Result<List<DriveBackupFile>> =
        listAllFolderFiles().map { files -> filterByPrefix(files, prefix) }

    private fun listAllFolderFiles(): Result<List<DriveBackupFile>> = runCatching {
        var folderId = ensureBackupFolder()
        var retried = false
        while (true) {
            val q = URLEncoder.encode("'$folderId' in parents and trashed = false", "UTF-8")
            val collected = mutableListOf<DriveBackupFile>()
            var pageToken = ""
            var pages = 0
            var folderMissing = false
            while (pages < 5) {
                pages++
                val tokenParam = if (pageToken.isNotBlank()) {
                    "&pageToken=${URLEncoder.encode(pageToken, "UTF-8")}"
                } else ""
                val pair = executeAuthed(
                    buildRequest = { token ->
                        Request.Builder()
                            .url("https://www.googleapis.com/drive/v3/files?q=$q&pageSize=100&orderBy=createdTime%20desc&fields=nextPageToken,files(id,name,createdTime,size)$tokenParam")
                            .header("Authorization", "Bearer $token")
                            .build()
                    },
                    handleResponse = { resp -> resp.code to resp.body?.string().orEmpty() }
                )
                if (pair.first == 404 && !retried && pages == 1) {
                    retried = true
                    settings.driveFolderId = ""
                    folderId = ensureBackupFolder(ignoreCache = true)
                    folderMissing = true
                    break
                }
                if (pair.first !in 200..299) {
                    throw IllegalStateException("Drive list error HTTP ${pair.first}")
                }
                val rootObj = JSONObject(pair.second)
                val arr = rootObj.optJSONArray("files")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        collected.add(
                            DriveBackupFile(
                                id = o.getString("id"),
                                name = o.optString("name"),
                                createdTime = o.optString("createdTime"),
                                sizeBytes = o.optString("size").toLongOrNull() ?: 0L
                            )
                        )
                    }
                }
                pageToken = rootObj.optString("nextPageToken").trim()
                if (pageToken.isBlank()) break
            }
            if (folderMissing) continue
            return@runCatching collected
        }
        @Suppress("UNREACHABLE_CODE")
        emptyList()
    }

    fun downloadBackup(fileId: String, dest: File): Result<File> = downloadFile(fileId, dest)

    fun downloadFile(fileId: String, dest: File): Result<File> = runCatching {
        require(FOLDER_ID_REGEX.matches(fileId)) { "Некорректный ID файла Drive" }
        try {
            executeAuthed(
                buildRequest = { token ->
                    Request.Builder()
                        .url("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
                        .header("Authorization", "Bearer $token")
                        .build()
                },
                handleResponse = { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("Drive download error HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("Пустой ответ Drive")
                    dest.parentFile?.mkdirs()
                    dest.outputStream().use { out -> body.byteStream().copyTo(out) }
                }
            )
        } catch (e: Throwable) {
            runCatching { dest.delete() }
            throw e
        }
        dest
    }

    private fun deleteFile(fileId: String) {
        if (!FOLDER_ID_REGEX.matches(fileId)) return
        runCatching {
            executeAuthed(
                buildRequest = { token ->
                    Request.Builder()
                        .url("https://www.googleapis.com/drive/v3/files/$fileId")
                        .header("Authorization", "Bearer $token")
                        .delete()
                        .build()
                },
                handleResponse = { resp ->
                    if (!resp.isSuccessful) {
                        AppLog.warn("Drive", "Delete $fileId failed: HTTP ${resp.code}")
                    }
                }
            )
        }.onFailure {
            AppLog.warn("Drive", "Delete $fileId failed: ${it.message}")
        }
    }

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val FOLDER_NAME = "UpReInst_Backups"
        const val PREFIX_BACKUP = "upreinst_"
        const val PREFIX_RULES = "UpReInst_rules_"
        const val PREFIX_LOGS = "UpReInst_logs_"
        const val PREFIX_SAMPLE = "UpReInst_sample_"
        private const val TOKEN_CACHE_MS = 45L * 60L * 1000L
        private val FOLDER_ID_REGEX = Regex("[A-Za-z0-9_\\-]+")
        private val tokenLock = Any()

        @Volatile
        private var cachedAccessToken: String = ""

        @Volatile
        private var cachedTokenExpiresAtMs: Long = 0L

        internal fun filterByPrefix(files: List<DriveBackupFile>, prefix: String): List<DriveBackupFile> =
            if (prefix.isBlank()) files else files.filter { it.name.startsWith(prefix) }

        fun buildAuthorizationRequest(accountEmail: String? = null): AuthorizationRequest {
            val builder = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(SCOPE)))
            if (!accountEmail.isNullOrBlank()) {
                builder.setAccount(Account(accountEmail, "com.google"))
            }
            return builder.build()
        }
    }
}
