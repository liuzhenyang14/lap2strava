package com.personal.onelapsync.data.strava

import android.net.Uri
import com.personal.onelapsync.data.model.OnelapActivity
import com.personal.onelapsync.data.model.StravaActivitySummary
import com.personal.onelapsync.data.model.StravaUploadResult
import com.personal.onelapsync.data.store.SyncStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class StravaClient(private val store: SyncStore) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    fun buildAuthorizeUrl(clientId: String): Uri {
        return Uri.Builder()
            .scheme("https")
            .authority("www.strava.com")
            .path("/oauth/authorize")
            .appendQueryParameter("client_id", clientId.trim())
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("approval_prompt", "auto")
            .appendQueryParameter("scope", "read,activity:read_all,activity:write")
            .build()
    }

    suspend fun exchangeCode(code: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val s = store.loadSettings()
            require(s.stravaClientId.isNotBlank() && s.stravaClientSecret.isNotBlank()) {
                "请先在设置中填写 Strava Client ID 和 Client Secret"
            }

            val body = FormBody.Builder()
                .add("client_id", s.stravaClientId)
                .add("client_secret", s.stravaClientSecret)
                .add("code", code)
                .add("grant_type", "authorization_code")
                .build()

            requestAndSaveToken(body)
            Unit
        }
    }

    private suspend fun ensureValidAccessToken(): String = withContext(Dispatchers.IO) {
        val s = store.loadSettings()
        require(s.stravaRefreshToken.isNotBlank()) { "尚未授权 Strava 账号" }

        val nowSec = System.currentTimeMillis() / 1000L
        if (s.stravaAccessToken.isNotBlank() && s.stravaExpiresAt > nowSec + 120) {
            return@withContext s.stravaAccessToken
        }

        val body = FormBody.Builder()
            .add("client_id", s.stravaClientId)
            .add("client_secret", s.stravaClientSecret)
            .add("grant_type", "refresh_token")
            .add("refresh_token", s.stravaRefreshToken)
            .build()

        requestAndSaveToken(body)
    }

    private fun requestAndSaveToken(formBody: FormBody): String {
        val request = Request.Builder()
            .url(TOKEN_URL)
            .post(formBody)
            .build()

        client.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Strava Token 请求失败 HTTP ${resp.code}: ${text.take(200)}")
            }
            val json = JSONObject(text)
            val accessToken = json.getString("access_token")
            val refreshToken = json.getString("refresh_token")
            val expiresAt = json.getLong("expires_at")
            store.saveStravaTokens(accessToken, refreshToken, expiresAt)
            return accessToken
        }
    }

    suspend fun fetchRecentActivities(
        perPage: Int = 100,
        maxPages: Int = 2
    ): Result<List<StravaActivitySummary>> = withContext(Dispatchers.IO) {
        runCatching {
            val token = ensureValidAccessToken()
            val all = mutableListOf<StravaActivitySummary>()
            for (page in 1..maxPages) {
                val url = "$ACTIVITIES_URL?per_page=$perPage&page=$page"
                val req = Request.Builder()
                    .url(url)
                    .get()
                    .header("Authorization", "Bearer $token")
                    .build()

                val pageItems = client.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("拉取 Strava 活动失败 HTTP ${resp.code}: ${text.take(200)}")
                    }
                    parseActivityArray(JSONArray(text))
                }
                all.addAll(pageItems)
                if (pageItems.size < perPage) break
            }
            all
        }
    }

    fun matchesAnyStravaActivity(
        onelap: OnelapActivity,
        stravaList: List<StravaActivitySummary>
    ): StravaActivitySummary? {
        if (onelap.startTimeEpochSec <= 0L) return null
        return stravaList.firstOrNull { s ->
            val timeDiff = abs(s.startLocalEpochSec - onelap.startTimeEpochSec)
            if (timeDiff <= 900L) {
                true
            } else if (timeDiff <= 43_200L && onelap.distanceMeters > 0.0 && s.distanceMeters > 0.0) {
                val distDiff = abs(s.distanceMeters - onelap.distanceMeters)
                distDiff <= maxOf(500.0, onelap.distanceMeters * 0.03)
            } else {
                false
            }
        }
    }

    private fun parseActivityArray(arr: JSONArray): List<StravaActivitySummary> {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        val out = mutableListOf<StravaActivitySummary>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val localStr = obj.optString("start_date_local", "")
                .removeSuffix("Z")
                .take(19)
            val epochSec = runCatching { fmt.parse(localStr)?.time?.div(1000L) }.getOrNull() ?: 0L
            out.add(
                StravaActivitySummary(
                    id = obj.optLong("id", 0L),
                    name = obj.optString("name", ""),
                    startLocalEpochSec = epochSec,
                    distanceMeters = obj.optDouble("distance", 0.0)
                )
            )
        }
        return out
    }

    suspend fun uploadFit(
        fitBytes: ByteArray,
        fileName: String,
        activityName: String,
        description: String = "Synced from Onelap"
    ): Result<StravaUploadResult> = withContext(Dispatchers.IO) {
        runCatching {
            val token = ensureValidAccessToken()

            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("data_type", "fit")
                .addFormDataPart("name", activityName)
                .addFormDataPart("description", description)
                .addFormDataPart(
                    "file",
                    if (fileName.endsWith(".fit", ignoreCase = true)) fileName else "$fileName.fit",
                    fitBytes.toRequestBody(FIT_MEDIA_TYPE)
                )
                .build()

            val request = Request.Builder()
                .url(UPLOADS_URL)
                .post(multipart)
                .header("Authorization", "Bearer $token")
                .build()

            val initial = client.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("Strava 上传失败 HTTP ${resp.code}: ${text.take(250)}")
                }
                parseUploadResult(JSONObject(text))
            }

            pollUploadStatus(initial.uploadId, token)
        }
    }

    private suspend fun pollUploadStatus(uploadId: Long, token: String): StravaUploadResult {
        var latest = StravaUploadResult(uploadId, "processing", null, null)
        repeat(10) {
            delay(1500)
            val req = Request.Builder()
                .url("$UPLOADS_URL/$uploadId")
                .get()
                .header("Authorization", "Bearer $token")
                .build()

            latest = client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@use StravaUploadResult(uploadId, "http_${resp.code}", null, text.take(200))
                }
                parseUploadResult(JSONObject(text))
            }

            if (latest.activityId != null || !latest.error.isNullOrBlank()) {
                return latest
            }
        }
        return latest
    }

    private fun parseUploadResult(json: JSONObject): StravaUploadResult {
        val activityId = if (json.isNull("activity_id")) null else json.optLong("activity_id")
        val error = if (json.isNull("error")) null else json.optString("error").ifBlank { null }
        return StravaUploadResult(
            uploadId = json.optLong("id"),
            status = json.optString("status"),
            activityId = activityId,
            error = error
        )
    }

    companion object {
        const val REDIRECT_URI = "onelapsync://oauth/callback"
        private const val TOKEN_URL = "https://www.strava.com/oauth/token"
        private const val ACTIVITIES_URL = "https://www.strava.com/api/v3/athlete/activities"
        private const val UPLOADS_URL = "https://www.strava.com/api/v3/uploads"
        private val FIT_MEDIA_TYPE = "application/octet-stream".toMediaType()
    }
}
