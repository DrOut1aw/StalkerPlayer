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

data class Genre(val id: String, val title: String)
data class Channel(val id: String, val name: String, val cmd: String, val genreId: String)

/** الجلسة الحالية المشتركة بين الشاشات */
object Session {
    var client: StalkerClient? = null
    var expiry: String = ""
    var serverName: String = ""
}

private fun str(o: JSONObject, key: String): String =
    if (o.isNull(key)) "" else o.optString(key, "").trim()

/**
 * عميل بروتوكول Stalker / Ministra (محاكاة جهاز MAG).
 * portalUrl مثل: http://host:8080/c/   و  mac مثل: 00:1A:79:XX:XX:XX
 */
class StalkerClient(portalUrl: String, mac: String) {

    companion object {
        const val UA = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 " +
            "(KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"
    }

    val mac: String = mac.trim().uppercase(Locale.ROOT)
    private val origin: String
    private val basePath: String
    private var apiUrl = ""
    private var token = ""

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    init {
        var u = portalUrl.trim()
        if (!u.startsWith("http", ignoreCase = true)) u = "http://$u"
        val uri = URI(u)
        val port = if (uri.port > 0) ":${uri.port}" else ""
        origin = "${uri.scheme}://${uri.host}$port"
        var p = (uri.path ?: "").trimEnd('/')
        if (p.endsWith("/c")) p = p.removeSuffix("/c")
        basePath = p
    }

    private fun build(url: String, auth: Boolean): Request {
        val b = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("X-User-Agent", "Model: MAG250; Link: WiFi")
            .header("Referer", "$origin$basePath/c/")
            .header("Cookie", "mac=$mac; stb_lang=en; timezone=GMT")
            .header("Accept", "*/*")
        if (auth && token.isNotEmpty()) b.header("Authorization", "Bearer $token")
        return b.build()
    }

    private fun fetch(url: String, auth: Boolean = true): String {
        http.newCall(build(url, auth)).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return r.body?.string() ?: ""
        }
    }

    private fun parse(text: String): JSONObject {
        val i = text.indexOf('{')
        if (i < 0) throw IOException("استجابة غير صالحة من السيرفر")
        return JSONObject(text.substring(i))
    }

    private fun api(query: String): JSONObject =
        parse(fetch("$apiUrl?$query&JsHttpRequest=1-xml"))

    /** يجرّب مسارات البورتال الشائعة ثم يعمل handshake */
    fun connect() {
        val candidates = listOf(
            "$origin$basePath/portal.php",
            "$origin$basePath/server/load.php",
            "$origin$basePath/stalker_portal/server/load.php"
        ).distinct()

        var last: Exception? = null
        for (c in candidates) {
            try {
                val js = parse(
                    fetch("$c?type=stb&action=handshake&token=&JsHttpRequest=1-xml", false)
                ).optJSONObject("js")
                val t = if (js != null) str(js, "token") else ""
                if (t.isNotEmpty()) {
                    apiUrl = c
                    token = t
                    break
                }
            } catch (e: Exception) {
                last = e
            }
        }
        if (apiUrl.isEmpty()) {
            throw IOException("فشل الاتصال بالسيرفر: ${last?.message ?: "لم يتم العثور على البورتال"}")
        }
        // تفعيل الجلسة (قد يفشل في بعض البورتالات دون تأثير)
        runCatching {
            api(
                "type=stb&action=get_profile&hd=1&auth_second_step=1&num_banks=2" +
                    "&stb_type=MAG250&client_type=STB&image_version=218&video_out=hdmi" +
                    "&hw_version=1.7-BD-00&api_signature=262"
            )
        }
    }

    /** تاريخ انتهاء الاشتراك */
    fun expiry(): String {
        val js = runCatching {
            api("type=account_info&action=get_main_info").optJSONObject("js")
        }.getOrNull()
        var v = ""
        if (js != null) {
            for (k in listOf("end_date", "expire_billing_date", "phone")) {
                v = str(js, k)
                if (v.isNotEmpty()) break
            }
        }
        if (v.matches(Regex("\\d{9,11}"))) {
            v = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(v.toLong() * 1000))
        }
        return v.ifEmpty { "غير متوفر" }
    }

    fun genres(): List<Genre> {
        val arr = api("type=itv&action=get_genres").optJSONArray("js") ?: return emptyList()
        val out = ArrayList<Genre>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = str(o, "id")
            if (id.isEmpty() || id == "*") continue
            out.add(Genre(id, str(o, "title")))
        }
        return out
    }

    private fun toChannels(arr: JSONArray?): List<Channel> {
        if (arr == null) return emptyList()
        val out = ArrayList<Channel>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val cmd = str(o, "cmd")
            if (cmd.isEmpty()) continue
            out.add(Channel(str(o, "id"), str(o, "name"), cmd, str(o, "tv_genre_id")))
        }
        return out
    }

    fun channels(): List<Channel> {
        val js = runCatching { api("type=itv&action=get_all_channels").opt("js") }.getOrNull()
        val arr = when (js) {
            is JSONArray -> js
            is JSONObject -> js.optJSONArray("data")
            else -> null
        }
        val direct = toChannels(arr)
        if (direct.isNotEmpty()) return direct

        // خطة بديلة: جلب القنوات صفحة صفحة
        val all = ArrayList<Channel>()
        var page = 1
        while (page <= 300) {
            val js2 = api(
                "type=itv&action=get_ordered_list&genre=*&force_ch_link_check=&fav=0" +
                    "&sortby=number&hd=0&p=$page"
            ).optJSONObject("js") ?: break
            val chunk = toChannels(js2.optJSONArray("data"))
            if (chunk.isEmpty()) break
            all.addAll(chunk)
            val total = js2.optInt("total_items", 0)
            if (total in 1..all.size) break
            page++
        }
        return all
    }

    /** يحوّل cmd الخاص بالقناة إلى رابط بث فعلي */
    fun resolve(cmd: String): String {
        val js = api(
            "type=itv&action=create_link&cmd=${URLEncoder.encode(cmd, "UTF-8")}" +
                "&series=&forced_storage=undefined&disable_ad=0&download=0"
        ).optJSONObject("js")
        val r = if (js != null) str(js, "cmd") else ""
        return clean(r.ifEmpty { cmd })
    }

    // يحذف بادئة مثل "ffmpeg " أو "auto "
    private fun clean(c: String): String {
        val s = c.trim()
        val i = s.lastIndexOf(' ')
        return if (i >= 0) s.substring(i + 1) else s
    }
}
