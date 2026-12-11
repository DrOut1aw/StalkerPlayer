package com.example.stalkerplayer

import android.util.Base64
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
 * يدعم القنوات المباشرة، الأفلام (VOD)، المسلسلات (Series)، ودليل البرامج (EPG).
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

    private fun apiUrl(action: String? = null, extra: String = ""): String {
        val base = "$baseUrl/player_api.php?username=${enc(user)}&password=${enc(pass)}"
        val withAction = if (action.isNullOrEmpty()) base else "$base&action=$action"
        return if (extra.isEmpty()) withAction else "$withAction&$extra"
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
            is Number -> auth.toInt() == 1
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

    override fun genres(type: ContentType): List<Genre> {
        val action = when (type) {
            ContentType.LIVE -> "get_live_categories"
            ContentType.VOD -> "get_vod_categories"
            ContentType.SERIES -> "get_series_categories"
        }
        val text = runCatching { fetch(apiUrl(action)) }.getOrDefault("")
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

    override fun items(type: ContentType): List<Channel> {
        val action = when (type) {
            ContentType.LIVE -> "get_live_streams"
            ContentType.VOD -> "get_vod_streams"
            ContentType.SERIES -> "get_series"
        }
        val text = fetch(apiUrl(action))
        val idx = text.indexOf('[')
        if (idx < 0) return emptyList()
        val arr = JSONArray(text.substring(idx))
        val out = ArrayList<Channel>(arr.length())
        val encUser = enc(user)
        val encPass = enc(pass)

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            when (type) {
                ContentType.LIVE -> {
                    val id = str(o, "stream_id")
                    if (id.isEmpty()) continue
                    val direct = str(o, "direct_source")
                    val url = if (direct.startsWith("http", ignoreCase = true)) {
                        direct
                    } else {
                        "$baseUrl/live/$encUser/$encPass/$id.$preferredExt"
                    }
                    out.add(
                        Channel(
                            id = id,
                            name = str(o, "name"),
                            cmd = url,
                            genreId = str(o, "category_id"),
                            logo = str(o, "stream_icon"),
                            type = ContentType.LIVE
                        )
                    )
                }
                ContentType.VOD -> {
                    val id = str(o, "stream_id")
                    if (id.isEmpty()) continue
                    val ext = str(o, "container_extension").ifEmpty { "mp4" }
                    val direct = str(o, "direct_source")
                    val url = if (direct.startsWith("http", ignoreCase = true)) {
                        direct
                    } else {
                        "$baseUrl/movie/$encUser/$encPass/$id.$ext"
                    }
                    val rating = formatRating(str(o, "rating"), str(o, "rating_5based"))
                    val addedAt = str(o, "added").toLongOrNull() ?: 0L
                    out.add(
                        Channel(
                            id = id,
                            name = str(o, "name"),
                            cmd = url,
                            genreId = str(o, "category_id"),
                            logo = str(o, "stream_icon"),
                            type = ContentType.VOD,
                            rating = rating,
                            addedAt = addedAt
                        )
                    )
                }
                ContentType.SERIES -> {
                    val id = str(o, "series_id")
                    if (id.isEmpty()) continue
                    val rating = formatRating(str(o, "rating"), str(o, "rating_5based"))
                    val addedAt = str(o, "last_modified").toLongOrNull() ?: 0L
                    out.add(
                        Channel(
                            id = id,
                            name = str(o, "name"),
                            cmd = id,
                            genreId = str(o, "category_id"),
                            logo = str(o, "cover"),
                            type = ContentType.SERIES,
                            rating = rating,
                            addedAt = addedAt
                        )
                    )
                }
            }
        }
        return out
    }

    private fun formatRating(r10: String, r5: String): String {
        val raw = r10.ifEmpty { r5 }.trim()
        val num = raw.toDoubleOrNull() ?: return ""
        if (num <= 0.0) return ""
        return if (num % 1.0 == 0.0) num.toInt().toString() else String.format(Locale.US, "%.1f", num)
    }

    override fun episodes(series: Channel): List<Episode> {
        val text = fetch(apiUrl("get_series_info", "series_id=${enc(series.id)}"))
        val idx = text.indexOf('{')
        if (idx < 0) return emptyList()
        val obj = JSONObject(text.substring(idx))
        val epsObj = obj.optJSONObject("episodes") ?: return emptyList()
        val out = ArrayList<Episode>()
        val encUser = enc(user)
        val encPass = enc(pass)

        val keys = ArrayList<String>()
        val it = epsObj.keys()
        while (it.hasNext()) keys.add(it.next())
        keys.sortBy { it.toIntOrNull() ?: 999 }

        for (seasonKey in keys) {
            val arr = epsObj.optJSONArray(seasonKey) ?: continue
            val sNum = seasonKey.toIntOrNull() ?: 1
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                val id = str(e, "id")
                if (id.isEmpty()) continue
                val epNum = e.optInt("episode_num", i + 1)
                val ext = str(e, "container_extension").ifEmpty { "mp4" }
                val rawTitle = str(e, "title")
                val title = if (rawTitle.isNotEmpty()) {
                    "S$sNum E$epNum - $rawTitle"
                } else {
                    "موسم $sNum - حلقة $epNum"
                }
                val url = "$baseUrl/series/$encUser/$encPass/$id.$ext"
                out.add(Episode(id, title, sNum, epNum, url, series.logo))
            }
        }
        return out
    }

    override fun epg(channelId: String): EpgInfo {
        if (channelId.isEmpty()) return EpgInfo()
        val text = runCatching {
            fetch(apiUrl("get_short_epg", "stream_id=${enc(channelId)}&limit=2"))
        }.getOrDefault("")
        val idx = text.indexOf('{')
        if (idx < 0) return EpgInfo()
        val arr = JSONObject(text.substring(idx)).optJSONArray("epg_listings") ?: return EpgInfo()
        val now = if (arr.length() > 0) decodeB64(str(arr.optJSONObject(0) ?: JSONObject(), "title")) else ""
        val next = if (arr.length() > 1) decodeB64(str(arr.optJSONObject(1) ?: JSONObject(), "title")) else ""
        return EpgInfo(now, next)
    }

    private fun decodeB64(s: String): String {
        if (s.isEmpty()) return ""
        return runCatching {
            String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8).trim()
        }.getOrDefault(s)
    }

    override fun resolve(
        cmd: String,
        channelId: String,
        type: ContentType,
        forceRefresh: Boolean
    ): String = cmd.trim().replace(" ", "%20")

    override fun streamHeaders(usePrimaryHeaders: Boolean): Map<String, String> =
        mapOf("Accept" to "*/*")
}
