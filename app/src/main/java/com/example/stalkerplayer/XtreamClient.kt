package com.example.stalkerplayer

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * عميل بروتوكول Xtream Codes API (رابط السيرفر + اسم المستخدم + كلمة المرور).
 * serverUrl مثل: http://host:8080
 */
class XtreamClient(serverUrl: String, username: String, password: String) : IptvClient {

    override val primaryUserAgent: String = StalkerClient.VLC_UA
    override val fallbackUserAgent: String = StalkerClient.EXO_UA

    private val user: String = username.trim()
    private val pass: String = password.trim()
    private val baseUrl: String
    private var expDateStr: String = "غير متوفر"
    private var preferredExt: String = "m3u8"

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    init {
        var u = serverUrl.trim().replace(" ", "")
        if (!u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) {
            u = "http://$u"
        }
        val uri = try {
            URI(u)
        } catch (e: Exception) {
            throw IOException("صيغة رابط السيرفر غير صالحة")
        }
        val host = uri.host ?: throw IOException("لم يتم العثور على عنوان السيرفر في الرابط")
        val port = if (uri.port > 0) ":${uri.port}" else ""
        var p = (uri.path ?: "").trimEnd('/')
        for (suffix in listOf("/player_api.php", "/get.php", "/xmltv.php", "/c")) {
            if (p.endsWith(suffix, ignoreCase = true)) {
                p = p.dropLast(suffix.length)
            }
        }
        baseUrl = "${uri.scheme}://$host$port$p"
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun apiUrl(action: String? = null): String {
        val base = "$baseUrl/player_api.php?username=${enc(user)}&password=${enc(pass)}"
        return if (action.isNullOrEmpty()) base else "$base&action=$action"
    }

    private fun fetch(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", primaryUserAgent)
            .header("Accept", "*/*")
            .build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return r.body?.string() ?: ""
        }
    }

    override fun connect() {
        val text = fetch(apiUrl())
        val idx = text.indexOf('{')
        if (idx < 0) throw IOException("استجابة غير صالحة من السيرفر (تأكد من الرابط)")
        val obj = JSONObject(text.substring(idx))
        val userInfo = obj.optJSONObject("user_info")
            ?: throw IOException("بيانات الدخول غير صحيحة أو السيرفر لا يدعم Xtream API")

        val auth = userInfo.opt("auth")
        val isAuthed = when (auth) {
            is Int -> auth == 1
            is Boolean -> auth
            is String -> auth == "1" || auth.equals("true", ignoreCase = true)
            else -> false
        }
        if (!isAuthed) {
            val msg = str(userInfo, "message").ifEmpty { "اسم المستخدم أو كلمة المرور غير صحيحة" }
            throw IOException(msg)
        }

        val status = str(userInfo, "status")
        if (status.isNotEmpty() && !status.equals("Active", ignoreCase = true)) {
            throw IOException("حالة الاشتراك: $status")
        }

        val expRaw = str(userInfo, "exp_date")
        expDateStr = when {
            expRaw.isEmpty() || expRaw.equals("null", ignoreCase = true) -> "غير محدود"
            expRaw.matches(Regex("\\d{9,11}")) ->
                SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(expRaw.toLong() * 1000))
            else -> expRaw
        }

        val formats = userInfo.optJSONArray("allowed_output_formats")
        if (formats != null && formats.length() > 0) {
            val list = ArrayList<String>()
            for (i in 0 until formats.length()) {
                val f = formats.optString(i, "").lowercase(Locale.ROOT)
                if (f.isNotEmpty()) list.add(f)
            }
            preferredExt = when {
                list.contains("m3u8") -> "m3u8"
                list.contains("ts") -> "ts"
                else -> list.firstOrNull() ?: "ts"
            }
        }
    }

    override fun expiry(): String = expDateStr

    override fun genres(): List<Genre> {
        val text = runCatching { fetch(apiUrl("get_live_categories")) }.getOrDefault("")
        val idx = text.indexOf('[')
        if (idx < 0) return emptyList()
        val arr = JSONArray(text.substring(idx))
        val out = ArrayList<Genre>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = str(o, "category_id")
            val name = str(o, "category_name")
            if (id.isNotEmpty()) out.add(Genre(id, name))
        }
        return out
    }

    override fun channels(): List<Channel> {
        val text = fetch(apiUrl("get_live_streams"))
        val idx = text.indexOf('[')
        if (idx < 0) throw IOException("لم يتم العثور على قائمة قنوات")
        val arr = JSONArray(text.substring(idx))
        val out = ArrayList<Channel>(arr.length())
        val encUser = enc(user)
        val encPass = enc(pass)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = str(o, "stream_id")
            if (id.isEmpty()) continue
            val name = str(o, "name")
            val catId = str(o, "category_id")
            val direct = str(o, "direct_source")
            val url = if (direct.startsWith("http://", ignoreCase = true) ||
                direct.startsWith("https://", ignoreCase = true)
            ) {
                direct
            } else {
                "$baseUrl/live/$encUser/$encPass/$id.$preferredExt"
            }
            out.add(Channel(id, name, url, catId))
        }
        return out
    }

    override fun resolve(cmd: String, channelId: String, forceRefresh: Boolean): String {
        return cmd.trim().replace(" ", "%20")
    }

    override fun streamHeaders(usePrimaryHeaders: Boolean): Map<String, String> {
        return mapOf("Accept" to "*/*")
    }
}
