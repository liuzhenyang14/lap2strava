package com.personal.onelapsync.data.onelap

import android.util.Base64
import com.personal.onelapsync.data.model.OnelapActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.TimeUnit

data class OnelapSession(
    val uid: String,
    val token: String,
    val rawSummary: String
)

class OnelapClient {
    private val cookies = mutableListOf<Cookie>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                cookies.forEach { newCookie ->
                    this@OnelapClient.cookies.removeAll {
                        it.name == newCookie.name && it.domain == newCookie.domain && it.path == newCookie.path
                    }
                    this@OnelapClient.cookies.add(newCookie)
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                val now = System.currentTimeMillis()
                cookies.removeAll { it.expiresAt < now }
                return cookies.filter { it.matches(url) }
            }
        })
        .build()

    private var currentSession: OnelapSession? = null

    suspend fun login(account: String, password: String): Result<OnelapSession> =
        withContext(Dispatchers.IO) {
            runCatching {
                cookies.clear()
                val pwMd5 = md5Hex(password)
                val bodyJson = JSONObject()
                    .put("account", account.trim())
                    .put("password", pwMd5)
                    .toString()

                // Try u.onelap.cn login endpoints first (same origin as /api/otm/*),
                // then fall back to www.onelap.cn/api/login.
                val loginUrls = listOf(
                    "$APP_BASE_URL/api/login",
                    "$APP_BASE_URL/api/otm/login",
                    "$BASE_URL/api/login"
                )

                var lastError = ""
                for (loginUrl in loginUrls) {
                    val request = Request.Builder()
                        .url(loginUrl)
                        .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                        .header("Accept", "application/json, text/plain, */*")
                        .header("Origin", if (loginUrl.startsWith(APP_BASE_URL)) APP_BASE_URL else BASE_URL)
                        .header("Referer", if (loginUrl.startsWith(APP_BASE_URL)) "$APP_BASE_URL/login" else "$BASE_URL/")
                        .header("User-Agent", USER_AGENT)
                        .build()

                    client.newCall(request).execute().use { response ->
                        val text = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            lastError = "$loginUrl -> HTTP ${response.code}"
                            return@use
                        }
                        val json = runCatching { JSONObject(text) }.getOrNull()
                        if (json == null) {
                            lastError = "$loginUrl -> 非 JSON 响应"
                            return@use
                        }
                        val code = json.optInt("code", -1)
                        if (code != 0 && code != 200) {
                            val msg = json.optString("error")
                                .ifBlank { json.optString("msg") }
                                .ifBlank { json.optString("message") }
                                .ifBlank { text.take(200) }
                            lastError = "$loginUrl -> code=$code: $msg"
                            return@use
                        }

                        val data = when (val raw = json.opt("data")) {
                            is JSONObject -> raw
                            is JSONArray -> raw.optJSONObject(0) ?: json
                            else -> json
                        }
                        val userInfo = data.optJSONObject("userinfo") ?: data
                        val token = data.optString("token")
                            .ifBlank { data.optString("access_token") }
                            .ifBlank { userInfo.optString("token") }
                            .ifBlank { json.optString("token") }
                        val uid = userInfo.optString("uid")
                            .ifBlank { data.optString("uid") }
                            .ifBlank { data.optString("user_id") }
                            .ifBlank { data.optString("id") }

                        val session = OnelapSession(
                            uid = uid,
                            token = token,
                            rawSummary = "uid=${uid.ifBlank { "n/a" }}, cookies=${cookies.size}, hasToken=${token.isNotBlank()}"
                        )
                        currentSession = session
                        return@runCatching session
                    }
                }
                error("顽鹿登录失败: $lastError")
            }
        }

    /**
     * Triggers OTM cloud sync just like u.onelap.cn/recordPage does on load:
     *   1) GET /api/otm/ride_record/sync_state -> checks data.need_sync
     *   2) If need_sync is true, calls /api/otm/ride_record/capability_list
     *      (GET, falling back to signed POST if 405), which triggers OTM backfill
     *      from Onelap cloud into the OTM ride_record table.
     *   3) Briefly polls sync_state until need_sync becomes false (or max ~2s).
     */
    private suspend fun triggerOtmSyncIfNeeded(session: OnelapSession, apiKey: String) {
        val state1 = fetchSyncState(session)
        val needSync = state1?.optBoolean("need_sync", true) ?: true
        if (!needSync) return

        // Call capability_list (GET first; fallback to signed POST if 405)
        callCapabilityList(session, apiKey)

        // Wait briefly if OTM reports pending / still needing sync
        repeat(3) {
            delay(500)
            val state = fetchSyncState(session) ?: return
            val stillNeeded = state.optBoolean("need_sync", false)
            val pending = state.optInt("pending", 0)
            val reason = state.optCleanString("reason")
            if ((!stillNeeded && pending <= 0) || reason == "throttle") {
                return
            }
        }
    }

    private fun fetchSyncState(session: OnelapSession): JSONObject? {
        val url = "$APP_BASE_URL/api/otm/ride_record/sync_state"
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "application/json, text/plain, */*")
                .header("Origin", APP_BASE_URL)
                .header("Referer", "$APP_BASE_URL/recordPage")
                .header("Authorization", session.token)
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                JSONObject(body).optJSONObject("data")
            }
        }.getOrNull()
    }

    private fun callCapabilityList(session: OnelapSession, apiKey: String) {
        val url = "$APP_BASE_URL/api/otm/ride_record/capability_list"
        runCatching {
            val getReq = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "application/json, text/plain, */*")
                .header("Origin", APP_BASE_URL)
                .header("Referer", "$APP_BASE_URL/recordPage")
                .header("Authorization", session.token)
                .header("User-Agent", USER_AGENT)
                .build()
            val status = client.newCall(getReq).execute().use { resp ->
                resp.body?.close()
                resp.code
            }
            if (status == 405) {
                val (nonce, timestamp, sign) = computeSignature(emptyMap(), apiKey.trim())
                val postReq = Request.Builder()
                    .url(url)
                    .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Origin", APP_BASE_URL)
                    .header("Referer", "$APP_BASE_URL/recordPage")
                    .header("Authorization", session.token)
                    .header("nonce", nonce)
                    .header("timestamp", timestamp)
                    .header("sign", sign)
                    .header("User-Agent", USER_AGENT)
                    .build()
                client.newCall(postReq).execute().use { it.body?.close() }
            }
        }
    }

    /**
     * Fetches ride records from domestic Onelap signed OTM API:
     *   POST https://u.onelap.cn/api/otm/ride_record/list
     *   payload = {"page": page, "limit": 50}
     */
    suspend fun fetchRecentActivities(apiKey: String, page: Int = 1): Result<List<OnelapActivity>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val session = currentSession ?: error("尚未登录顽鹿账号")
                val trimmedKey = apiKey.trim()
                if (trimmedKey.isBlank()) {
                    error("请先在「设置」中填入顽鹿 API Key（用于接口签名）")
                }
                if (page == 1) {
                    triggerOtmSyncIfNeeded(session, trimmedKey)
                }

                val limit = 50
                val signParams = linkedMapOf(
                    "page" to page.toString(),
                    "limit" to limit.toString()
                )
                val (nonce, timestamp, sign) = computeSignature(signParams, trimmedKey)

                val url = (APP_BASE_URL + LIST_PATH).toHttpUrl()
                val bodyJson = JSONObject()
                    .put("page", page)
                    .put("limit", limit)
                    .toString()

                val reqBuilder = Request.Builder()
                    .url(url)
                    .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Origin", APP_BASE_URL)
                    .header("Referer", "$APP_BASE_URL/recordPage")
                    .header("nonce", nonce)
                    .header("timestamp", timestamp)
                    .header("sign", sign)
                    .header("User-Agent", USER_AGENT)

                if (session.token.isNotBlank()) {
                    reqBuilder.header("Authorization", session.token)
                }
                if (session.uid.isNotBlank()) {
                    reqBuilder.header("userid", session.uid)
                }

                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("获取活动列表 HTTP ${resp.code}: ${text.take(200)}")
                    }
                    val root = JSONObject(text)
                    val code = root.optInt("code", -1)
                    if (code != 0 && code != 200) {
                        val msg = root.optCleanString("error")
                            .ifBlank { root.optCleanString("msg") }
                            .ifBlank { root.optCleanString("message") }
                            .ifBlank { text.take(200) }
                        error("获取活动列表失败 (code=$code): $msg")
                    }
                    parseActivities(text) ?: error("响应结构未识别: ${text.take(250)}")
                }
            }
        }

    /**
     * Exact match to Python generate_onelap_sign_headers(params):
     *   nonce = 16-char random string
     *   timestamp = unix epoch seconds
     *   string_to_sign = '&'.join(f'{k}={v}' for k in sorted(all_params)) + f'&key={apiKey}'
     *   sign = md5(string_to_sign).hexdigest()
     */
    private fun computeSignature(
        params: Map<String, String>,
        apiKey: String
    ): Triple<String, String, String> {
        val nonce = randomNonce(16)
        val timestamp = (System.currentTimeMillis() / 1000L).toString()

        val allParams = TreeMap<String, String>()
        params.forEach { (k, v) -> if (v.isNotEmpty()) allParams[k] = v }
        allParams["nonce"] = nonce
        allParams["timestamp"] = timestamp

        val stringToSign = allParams.entries.joinToString("&") { "${it.key}=${it.value}" } + "&key=$apiKey"
        val sign = md5Hex(stringToSign)
        return Triple(nonce, timestamp, sign)
    }

    private fun randomNonce(length: Int): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val rng = SecureRandom()
        return buildString(length) {
            repeat(length) {
                append(chars[rng.nextInt(chars.length)])
            }
        }
    }

    suspend fun downloadFitFile(activity: OnelapActivity): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            runCatching {
                val session = currentSession ?: error("尚未登录顽鹿账号")

                // 1) If we already have a direct http(s) presigned URL, try it directly first.
                if (activity.fileUrl.startsWith("http://") || activity.fileUrl.startsWith("https://")) {
                    val directReq = Request.Builder()
                        .url(activity.fileUrl)
                        .get()
                        .header("User-Agent", USER_AGENT)
                        .build()
                    client.newCall(directReq).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val bytes = resp.body?.bytes()
                            if (bytes != null && bytes.size >= 14) {
                                return@runCatching bytes
                            }
                        }
                    }
                }

                // 2) Domestic OTM flow from SyncOnelapToXoss.py:
                //    GET /api/otm/ride_record/analysis/{record_id} -> extract fitUrl
                //    fit_key = base64(fitUrl)
                //    GET /api/otm/ride_record/analysis/fit_content/{fit_key}
                val detailReq = Request.Builder()
                    .url("$APP_BASE_URL$DETAIL_PATH_PREFIX${activity.id}")
                    .get()
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Origin", APP_BASE_URL)
                    .header("Referer", "$APP_BASE_URL/recordPage")
                    .header("Authorization", session.token)
                    .header("User-Agent", USER_AGENT)
                    .build()

                val fitSource = client.newCall(detailReq).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("获取活动详情失败 HTTP ${resp.code}")
                    }
                    extractFitCandidate(text)
                        .ifBlank { activity.fileUrl }
                        .ifBlank { activity.fileKey }
                }

                val candidates = buildFitDownloadCandidates(fitSource, activity.fileKey)

                var lastErr = ""
                for (src in candidates) {
                    val fitKey = Base64.encodeToString(src.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                    val dlUrl = "$APP_BASE_URL$DOWNLOAD_PATH_PREFIX$fitKey"
                    val dlReq = Request.Builder()
                        .url(dlUrl)
                        .get()
                        .header("Origin", APP_BASE_URL)
                        .header("Referer", "$APP_BASE_URL/recordPage")
                        .header("Authorization", session.token)
                        .header("User-Agent", USER_AGENT)
                        .build()

                    client.newCall(dlReq).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val bytes = resp.body?.bytes()
                            if (bytes != null && isValidFit(bytes)) {
                                return@runCatching bytes
                            }
                            lastErr = "返回内容不是有效 FIT (${bytes?.size ?: 0} B)"
                        } else {
                            lastErr = "HTTP ${resp.code}"
                        }
                    }
                }
                error("下载 FIT 失败: $lastErr")
            }
        }

    private fun buildFitDownloadCandidates(fitUrl: String, fallbackKey: String): List<String> {
        val out = linkedSetOf<String>()
        fun addIfNotBlank(v: String?) {
            val s = v?.trim().orEmpty()
            if (s.isNotBlank()) out.add(s)
        }
        addIfNotBlank(fitUrl)
        if (fitUrl.isNotBlank()) {
            runCatching { URLDecoder.decode(fitUrl, "UTF-8") }.getOrNull()?.let(::addIfNotBlank)
            if (fitUrl.startsWith("http://") || fitUrl.startsWith("https://")) {
                val path = runCatching { URI(fitUrl).path }.getOrNull().orEmpty()
                addIfNotBlank(path)
                if (path.contains("/")) addIfNotBlank(path.substringAfterLast("/"))
            } else if (fitUrl.contains("/")) {
                addIfNotBlank(fitUrl.substringAfterLast("/"))
            }
        }
        addIfNotBlank(fallbackKey)
        return out.toList()
    }

    private fun isValidFit(bytes: ByteArray): Boolean {
        if (bytes.size < 14) return false
        return bytes[8] == '.'.code.toByte() &&
            bytes[9] == 'F'.code.toByte() &&
            bytes[10] == 'I'.code.toByte() &&
            bytes[11] == 'T'.code.toByte()
    }

    private fun extractFitCandidate(jsonText: String): String {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return ""
        val queue = ArrayDeque<Any>()
        queue.add(root)
        var best = ""
        var bestPriority = Int.MAX_VALUE
        while (queue.isNotEmpty()) {
            when (val cur = queue.removeFirst()) {
                is JSONObject -> {
                    val keys = cur.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = cur.opt(k)
                        val kl = k.lowercase()
                        if (v is String && v.isNotBlank()) {
                            val prio = when (kl) {
                                "fiturl", "fit_url" -> 0
                                "fit", "fitkey", "filekey", "file_key" -> 1
                                "url", "path" -> 2
                                else -> Int.MAX_VALUE
                            }
                            if (prio < bestPriority) {
                                bestPriority = prio
                                best = v.trim()
                            }
                        } else if (v is JSONObject || v is JSONArray) {
                            queue.add(v)
                        }
                    }
                }
                is JSONArray -> {
                    for (i in 0 until cur.length()) {
                        val item = cur.opt(i)
                        if (item is JSONObject || item is JSONArray) {
                            queue.add(item)
                        }
                    }
                }
            }
        }
        return best
    }

    private fun parseActivities(jsonText: String): List<OnelapActivity>? {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val data = root.optJSONObject("data") ?: root

        val items = mutableListOf<JSONObject>()

        // Layout 1: data.days.{ts}.info = [...]
        val days = data.optJSONObject("days")
        if (days != null) {
            val keys = days.keys()
            while (keys.hasNext()) {
                val dayObj = days.optJSONObject(keys.next()) ?: continue
                val infoArr = dayObj.optJSONArray("info") ?: continue
                collectObjects(infoArr, items)
            }
        }

        // Layout 2: data.list / data.items / data.records / root.data array
        if (items.isEmpty()) {
            val arr = data.optJSONArray("list")
                ?: data.optJSONArray("items")
                ?: data.optJSONArray("records")
                ?: root.optJSONArray("data")
            if (arr != null) {
                collectObjects(arr, items)
            } else {
                return null
            }
        }

        return items.mapNotNull { obj ->
            val fileKey = obj.optCleanString("fileKey")
                .ifBlank { obj.optCleanString("file_key") }
                .ifBlank { obj.optCleanString("fitKey") }
            val fileUrl = obj.optCleanString("fileAddr")
                .ifBlank { obj.optCleanString("file_addr") }
                .ifBlank { obj.optCleanString("fitUrl") }
                .ifBlank { obj.optCleanString("fit_url") }
                .ifBlank { obj.optCleanString("download_url") }
                .ifBlank {
                    val durl = obj.optCleanString("durl")
                    if (durl.startsWith("http")) durl else ""
                }
            val id = obj.optCleanString("id")
                .ifBlank { obj.optCleanString("_id") }
                .ifBlank { obj.optCleanString("record_id") }
                .ifBlank { fileKey }
            if (id.isBlank()) return@mapNotNull null

            val startTime = parseActivityTimeSec(obj)

            val rawTitle = obj.optCleanString("title")
                .ifBlank { obj.optCleanString("name") }
            val title = rawTitle.ifBlank {
                if (startTime > 0L) {
                    val dateLabel = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
                        .format(java.util.Date(startTime * 1000L))
                    "顽鹿骑行 $dateLabel"
                } else {
                    "顽鹿骑行"
                }
            }

            val distanceKm = obj.optDouble("distance_km", Double.NaN)
            val distance = when {
                !distanceKm.isNaN() && distanceKm >= 0.0 -> distanceKm * 1000.0
                !obj.optDouble("totalDistance", Double.NaN).isNaN() -> obj.optDouble("totalDistance", 0.0)
                else -> obj.optDouble("distance", 0.0)
            }

            val duration = obj.optLong("time_seconds", 0L)
                .takeIf { it > 0L }
                ?: obj.optLong("totalTime", 0L).takeIf { it > 0L }
                ?: obj.optLong("duration", 0L)

            val avgSpeed = obj.optDouble("avg_speed_kmh", 0.0).takeIf { !it.isNaN() } ?: 0.0
            val avgHr = obj.optInt("avg_heart_bpm", 0)
            val avgPower = obj.optInt("avg_power_w", 0)

            OnelapActivity(
                id = id,
                title = title,
                startTimeEpochSec = startTime,
                distanceMeters = distance,
                durationSec = duration,
                fileKey = fileKey.ifBlank { id },
                fileUrl = fileUrl,
                avgSpeedKmh = avgSpeed,
                avgHeartBpm = avgHr,
                avgPowerW = avgPower
            )
        }.sortedByDescending { it.startTimeEpochSec }
    }

    private fun JSONObject.optCleanString(key: String): String {
        if (isNull(key)) return ""
        val v = optString(key, "").trim()
        return if (v.equals("null", ignoreCase = true)) "" else v
    }

    private fun parseActivityTimeSec(obj: JSONObject): Long {
        val keys = listOf("start_riding_time", "activity_time", "startTime", "start_time", "created_at", "date")
        for (key in keys) {
            if (obj.isNull(key)) continue
            val raw = obj.opt(key) ?: continue
            val epoch = when (raw) {
                is Number -> {
                    val v = raw.toLong()
                    val sec = if (v > 100_000_000_000L) v / 1000L else v
                    if (sec >= MIN_VALID_EPOCH_SEC) sec else 0L
                }
                is String -> parseDateStringToEpochSec(raw.trim())
                else -> 0L
            }
            if (epoch >= MIN_VALID_EPOCH_SEC) return epoch
        }
        return 0L
    }

    private fun parseDateStringToEpochSec(text: String): Long {
        if (text.isBlank() || text.equals("null", ignoreCase = true)) return 0L
        text.toLongOrNull()?.let { n ->
            val sec = if (n > 100_000_000_000L) n / 1000L else n
            if (sec >= MIN_VALID_EPOCH_SEC) return sec
        }
        val patterns = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd")
        for (p in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(p, Locale.US).parse(text)?.time?.div(1000L)
            }.getOrNull()
            if (parsed != null && parsed >= MIN_VALID_EPOCH_SEC) return parsed
        }
        return 0L
    }

    private fun collectObjects(array: JSONArray, out: MutableList<JSONObject>) {
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let(out::add)
        }
    }

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MIN_VALID_EPOCH_SEC = 946_684_800L // 2000-01-01
        private const val BASE_URL = "https://www.onelap.cn"
        private const val APP_BASE_URL = "https://u.onelap.cn"
        private const val LIST_PATH = "/api/otm/ride_record/list"
        private const val DETAIL_PATH_PREFIX = "/api/otm/ride_record/analysis/"
        private const val DOWNLOAD_PATH_PREFIX = "/api/otm/ride_record/analysis/fit_content/"
        private const val LOGIN_URL = "$BASE_URL/api/login"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
