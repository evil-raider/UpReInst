package ru.evilraider.upreinst.backup

import android.net.Uri
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import ru.evilraider.upreinst.data.SettingsStore
import ru.evilraider.upreinst.util.AppLog
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

data class DriveBackupFile(
    val id: String,
    val name: String,
    val createdTime: String,
    val sizeBytes: Long
)

/**
 * Pure REST Google Drive API v3 client using OAuth 2.0 Authorization Code + PKCE.
 * Works on any Android device including custom ROMs / microG (no Play Services dependency).
 */
class GoogleDriveClient(private val settings: SettingsStore) {

    fun buildAuthUrl(): String {
        val clientId = settings.driveClientId
        require(clientId.isNotBlank()) { "Сначала укажи Google OAuth Client ID в настройках" }
        val verifierBytes = ByteArray(32)
        SecureRandom().nextBytes(verifierBytes)
        val verifier = Base64.encodeToString(verifierBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        settings.driveCodeVerifier = verifier

        val challengeBytes = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(challengeBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

        return Uri.parse("https://accounts.google.com/o/oauth2/v2/auth").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", SCOPE)
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
            .toString()
    }

    fun exchangeCodeForToken(authCode: String): Result<Unit> = runCatching {
        val verifier = settings.driveCodeVerifier
        require(settings.driveClientId.isNotBlank()) { "Client ID пуст" }
        require(verifier.isNotBlank()) { "PKCE verifier утерян — попробуй войти снова" }

        val form = okhttp3.FormBody.Builder()
            .add("client_id", settings.driveClientId)
            .add("code", authCode)
            .add("code_verifier", verifier)
            .add("grant_type", "authorization_code")
            .add("redirect_uri", REDIRECT_URI)
            .build()
        val tokenUrl = "https://oauth2.googleapis.com/token"
        val req = Request.Builder()
            .url(tokenUrl)
            .post(form)
            .build()
        ru.evilraider.upreinst.net.SourceClients.executeWithRouting(tokenUrl, forCheck = false) { client, _ ->
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("OAuth token error HTTP ${resp.code}: $bodyStr")
                }
                val obj = JSONObject(bodyStr)
                settings.driveAccessToken = obj.getString("access_token")
                val refresh = obj.optString("refresh_token")
                if (refresh.isNotBlank()) settings.driveRefreshToken = refresh
                val expiresIn = obj.optLong("expires_in", 3600L)
                settings.driveTokenExpiresAtMs = System.currentTimeMillis() + (expiresIn - 60) * 1000L
            }
        }
        // Fetch account email best-effort
        runCatching {
            val email = fetchUserEmail()
            if (email.isNotBlank()) settings.driveConnectedEmail = email
        }
        AppLog.log("Drive", "OAuth connected: ${settings.driveConnectedEmail}")
    }

    private fun ensureAccessToken(forceRefresh: Boolean = false): Result<String> = synchronized(tokenLock) {
        runCatching {
            if (!forceRefresh &&
                settings.driveAccessToken.isNotBlank() &&
                System.currentTimeMillis() < settings.driveTokenExpiresAtMs
            ) {
                return@runCatching settings.driveAccessToken
            }
            val refresh = settings.driveRefreshToken
            require(refresh.isNotBlank()) { "Google Диск не подключён" }
            val form = okhttp3.FormBody.Builder()
                .add("client_id", settings.driveClientId)
                .add("refresh_token", refresh)
                .add("grant_type", "refresh_token")
                .build()
            val tokenUrl = "https://oauth2.googleapis.com/token"
            val req = Request.Builder()
                .url(tokenUrl)
                .post(form)
                .build()
            ru.evilraider.upreinst.net.SourceClients.executeWithRouting(tokenUrl, forCheck = false) { client, _ ->
                client.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Не удалось обновить токен Drive (HTTP ${resp.code})")
                    }
                    val obj = JSONObject(bodyStr)
                    val newToken = obj.getString("access_token")
                    val rotatedRefresh = obj.optString("refresh_token")
                    if (rotatedRefresh.isNotBlank()) settings.driveRefreshToken = rotatedRefresh
                    val expiresIn = obj.optLong("expires_in", 3600L)
                    settings.driveAccessToken = newToken
                    settings.driveTokenExpiresAtMs = System.currentTimeMillis() + (expiresIn - 60) * 1000L
                    newToken
                }
            }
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

    fun uploadBackupAndRotate(zipFile: File, keepCount: Int): Result<String> = runCatching {
        var folderId = ensureBackupFolder()
        var uploadedId = ""
        var retried = false
        while (true) {
            val pair = executeAuthed(
                buildRequest = { token ->
                    val meta = JSONObject().apply {
                        put("name", zipFile.name)
                        put("parents", org.json.JSONArray().put(folderId))
                    }
                    val multipart = MultipartBody.Builder()
                        .setType("multipart/related".toMediaType())
                        .addPart(meta.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .addPart(zipFile.asRequestBody("application/zip".toMediaType()))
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

        // Rotate old backups beyond keepCount
        val existing = listBackups().getOrDefault(emptyList())
        if (existing.size > keepCount) {
            existing.drop(keepCount).forEach { old ->
                deleteFile(old.id)
            }
        }
        settings.lastDriveBackupEpochMs = System.currentTimeMillis()
        AppLog.log("Drive", "Uploaded ${zipFile.name} (id=$uploadedId), kept=$keepCount")
        uploadedId
    }

    fun listBackups(): Result<List<DriveBackupFile>> = runCatching {
        var folderId = ensureBackupFolder()
        var retried = false
        while (true) {
            val q = URLEncoder.encode("'$folderId' in parents and trashed = false", "UTF-8")
            val pair = executeAuthed(
                buildRequest = { token ->
                    Request.Builder()
                        .url("https://www.googleapis.com/drive/v3/files?q=$q&orderBy=createdTime%20desc&fields=files(id,name,createdTime,size)")
                        .header("Authorization", "Bearer $token")
                        .build()
                },
                handleResponse = { resp -> resp.code to resp.body?.string().orEmpty() }
            )
            if (pair.first == 404 && !retried) {
                retried = true
                settings.driveFolderId = ""
                folderId = ensureBackupFolder(ignoreCache = true)
                continue
            }
            if (pair.first !in 200..299) {
                throw IllegalStateException("Drive list error HTTP ${pair.first}")
            }
            val arr = JSONObject(pair.second).optJSONArray("files") ?: return@runCatching emptyList()
            return@runCatching buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        DriveBackupFile(
                            id = o.getString("id"),
                            name = o.optString("name"),
                            createdTime = o.optString("createdTime"),
                            sizeBytes = o.optString("size").toLongOrNull() ?: 0L
                        )
                    )
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        emptyList()
    }

    fun downloadBackup(fileId: String, dest: File): Result<File> = runCatching {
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
        const val REDIRECT_URI = "ru.evilraider.upreinst://oauth2redirect"
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val FOLDER_NAME = "UpReInst_Backups"
        private val FOLDER_ID_REGEX = Regex("[A-Za-z0-9_\\-]+")
        private val tokenLock = Any()
    }
}
