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

/** واجهة موحدة لعميل IPTV (تدعم Stalker و Xtream Codes) */
interface IptvClient {
    val primaryUserAgent: String
    val fallbackUserAgent: String
    fun connect()
    fun expiry(): String
    fun genres(): List<Genre>
    fun channels(): List<Channel>
    fun resolve(cmd: String, channelId: String = "", forceRefresh: Boolean = false): String
    fun directUrlIfAvailable(cmd: String): String = ""
    fun streamHeaders(usePrimaryHeaders: Boolean = true): Map<String, String>
}

/** الجلسة الحالية المشتركة بين الشاشات */
object Session {
    var client: IptvClient? = null
    var expiry: String = ""
    var serverName: String = ""
    var cachedGenres: List<Genre>? = null
    var cachedChannels: List<Channel>? = null

    fun resetCache() {
        cachedGenres = null
        cachedChannels = null
    }
}

internal fun str(o: JSONObject, key: String): String =
    if (o.isNull(key)) "" else o.optString(key, "").trim()

/**
 * عميل بروتوكول Stalker / Ministra (محاكاة جهاز MAG).
 * portalUrl مثل: http://host:8080/c/   و  mac مثل: 00:1A:79:XX:XX:XX
 */
class StalkerClient(portalUrl: String, mac: String) : IptvClient {

    companion object {
        const val UA = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 " +
            "(KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"
        const val VLC_UA = "VLC/3.0.20 LibVLC/3.0.20"
        const val EXO_UA = "IPTVSmartersPlayer"

        private val EMPTY_STREAM_REGEX = Regex("([?&])stream=(&|$)", RegexOption.IGNORE_CASE)
        private val STREAM_PARAM_REGEX = Regex("[?&]stream=(\\d+)", RegexOption.IGNORE_CASE)
        private val CH_PATH_REGEX = Regex("/ch/(\\d+)", RegexOption.IGNORE_CASE)
        private val DIGITS_REGEX = Regex("\\d{2,}")
    }

    override val primaryUserAgent: String = UA
    override val fallbackUserAgent: String = VLC_UA

    val mac: String = mac.trim().uppercase(Locale.ROOT)
    private val origin: String
    private val basePath: String
    private var apiUrl = ""
    private var token = ""

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    init {
        var u = portalUrl.trim().replace(" ", "")
        if (!u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) {
            u = "http://$u"
        }
        val uri = try {
            URI(u)
        } catch (e: Exception) {
            throw IOException("صيغة رابط البورتال غير صالحة")
        }
        val host = uri.host ?: throw IOException("لم يتم العثور على عنوان السيرفر في الرابط")
        val port = if (uri.port > 0) ":${uri.port}" else ""
        origin = "${uri.scheme}://$host$port"
        var p = (uri.path ?: "").trimEnd('/')
        if (p.endsWith("/c")) p = p.removeSuffix("/c")
        basePath = p
    }

    val refererUrl: String
        get() = "$origin$basePath/c/"

    val cookieHeader: String
        get() = "mac=$mac; stb_lang=en; timezone=GMT"

    override fun streamHeaders(usePrimaryHeaders: Boolean): Map<String, String> {
        if (!usePrimaryHeaders) {
            return mapOf("Accept" to "*/*")
        }
        val map = LinkedHashMap<String, String>()
        map["X-User-Agent"] = "Model: MAG250; Link: WiFi"
        map["Referer"] = refererUrl
        map["Cookie"] = cookieHeader
        map["Accept"] = "*/*"
        if (token.isNotEmpty()) {
            map["Authorization"] = "Bearer $token"
        }
        return map
    }

    private fun build(url: String, auth: Boolean): Request {
        val b = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("X-User-Agent", "Model: MAG250; Link: WiFi")
            .header("Referer", refererUrl)
            .header("Cookie", cookieHeader)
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
    override fun connect() {
        val candidates = listOf(
            "$origin$basePath/portal.php",
            "$origin$basePath/server/load.php",
            "$origin$basePath/stalker_portal/server/load.php"
        ).distinct()

        var last: Exception? = null
        apiUrl = ""
        token = ""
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
        runCatching {
            api(
                "type=stb&action=get_profile&hd=1&auth_second_step=1&num_banks=2" +
                    "&stb_type=MAG250&client_type=STB&image_version=218&video_out=hdmi" +
                    "&hw_version=1.7-BD-00&api_signature=262"
            )
        }
    }

    /** تاريخ انتهاء الاشتراك */
    override fun expiry(): String {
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

    override fun genres(): List<Genre> {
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
            var cmd = str(o, "cmd")
            if (cmd.isEmpty()) {
                val cmds = o.optJSONArray("cmds")
                if (cmds != null && cmds.length() > 0) {
                    val first = cmds.optJSONObject(0)
                    if (first != null) cmd = str(first, "url")
                }
            }
            val id = str(o, "id").ifEmpty { str(o, "ch_id") }
            if (cmd.isEmpty() && id.isEmpty()) continue
            out.add(Channel(id, str(o, "name"), cmd, str(o, "tv_genre_id")))
        }
        return out
    }

    override fun channels(): List<Channel> {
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

    override fun directUrlIfAvailable(cmd: String): String {
        val direct = clean(cmd)
        return if (isPlayableUrl(direct) && !hasEmptyStreamParam(direct)) {
            normalizeUrl(direct)
        } else {
            ""
        }
    }

    /** يحوّل cmd الخاص بالقناة إلى رابط بث فعلي مع معالجة مشكلة stream= الفارغة وتجديد الجلسة */
    override fun resolve(cmd: String, channelId: String, forceRefresh: Boolean): String {
        if (forceRefresh) {
            runCatching { connect() }
        }

        val streamId = extractStreamId(cmd, channelId)
        val firstTry = resolveViaCreateLink(cmd, streamId)
        if (firstTry.isNotEmpty()) return normalizeUrl(firstTry)

        // إعادة محاولة بعد تجديد التوكن (بعض السيرفرات تنهي الجلسة بسرعة)
        if (!forceRefresh) {
            runCatching { connect() }
            val secondTry = resolveViaCreateLink(cmd, streamId)
            if (secondTry.isNotEmpty()) return normalizeUrl(secondTry)
        }

        // خطة بديلة: لو cmd نفسه يحتوي رابط مباشر حقيقي كامل
        val direct = directUrlIfAvailable(cmd)
        if (direct.isNotEmpty()) return direct

        throw IOException("السيرفر لم يُرجع رابط بث صالح لهذه القناة")
    }

    private fun resolveViaCreateLink(cmd: String, streamId: String): String {
        var partialUrl = ""

        // 1) المحاولة بالـ cmd الأصلي أولاً
        val rawFirst = callCreateLink(cmd)
        if (isPlayableUrl(rawFirst)) {
            if (!hasEmptyStreamParam(rawFirst)) return rawFirst
            partialUrl = rawFirst
        }

        // 2) لو السيرفر رجّع stream= فاضية (شائع في سيرفرات XUI/Trex) نجرب صيغ /ch/<id> القياسية
        if (streamId.isNotEmpty()) {
            val altCmds = listOf(
                "ffrt http://localhost/ch/$streamId",
                "ffmpeg http://localhost/ch/$streamId",
                "http://localhost/ch/$streamId",
                "ffrt http://localhost/ch/${streamId}_",
                "ffrt http://localhost/live.php?stream=$streamId",
                streamId
            ).distinct().filter { it != cmd }

            for (alt in altCmds) {
                val r = callCreateLink(alt)
                if (isPlayableUrl(r)) {
                    if (!hasEmptyStreamParam(r)) return r
                    if (partialUrl.isEmpty()) partialUrl = r
                }
            }

            // 3) لو السيرفر ما زال يرجع stream= فاضية ومعاها play_token، نعوّض رقم القناة مباشرة في الرابط
            if (partialUrl.isNotEmpty()) {
                return fillEmptyStreamParam(partialUrl, streamId)
            }
        }

        return ""
    }

    private fun callCreateLink(cmd: String): String {
        if (cmd.isBlank()) return ""
        val encodedCmd = URLEncoder.encode(cmd, "UTF-8").replace("+", "%20")
        val queries = listOf(
            "type=itv&action=create_link&cmd=$encodedCmd&series=&forced_storage=undefined&disable_ad=0&download=0",
            "type=itv&action=create_link&cmd=$encodedCmd&series=&forced_storage=0&disable_ad=0&download=0"
        )
        for (q in queries) {
            val raw = runCatching {
                val js = api(q).optJSONObject("js")
                if (js != null) str(js, "cmd") else ""
            }.getOrDefault("")
            val cleaned = clean(raw)
            if (isPlayableUrl(cleaned)) return cleaned
        }
        return ""
    }

    private fun extractStreamId(cmd: String, channelId: String): String {
        STREAM_PARAM_REGEX.find(cmd)?.groupValues?.getOrNull(1)?.let { if (it.isNotEmpty()) return it }
        CH_PATH_REGEX.find(cmd)?.groupValues?.getOrNull(1)?.let { if (it.isNotEmpty()) return it }
        val cleanChId = channelId.trim()
        if (cleanChId.isNotEmpty()) return cleanChId
        return DIGITS_REGEX.find(cmd)?.value ?: ""
    }

    private fun hasEmptyStreamParam(u: String): Boolean =
        EMPTY_STREAM_REGEX.containsMatchIn(u)

    private fun fillEmptyStreamParam(u: String, streamId: String): String =
        EMPTY_STREAM_REGEX.replace(u) { m ->
            "${m.groupValues[1]}stream=$streamId${m.groupValues[2]}"
        }

    /** يستخرج الرابط الفعلي من نص cmd (مثل "ffmpeg http://..." أو "ffrt http://... -re") */
    private fun clean(c: String): String {
        val s = c.trim()
        if (s.isEmpty()) return ""
        val parts = s.split(Regex("\\s+"))
        val found = parts.firstOrNull { p ->
            p.startsWith("http://", ignoreCase = true) ||
                p.startsWith("https://", ignoreCase = true) ||
                p.startsWith("rtsp://", ignoreCase = true) ||
                p.startsWith("rtmp://", ignoreCase = true)
        }
        if (found != null) return found
        if (s.startsWith("/")) return "$origin$s"
        val i = s.lastIndexOf(' ')
        return if (i >= 0) s.substring(i + 1) else s
    }

    private fun isPlayableUrl(u: String): Boolean {
        if (u.isEmpty()) return false
        val lower = u.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://") &&
            !lower.startsWith("rtsp://") && !lower.startsWith("rtmp://")
        ) {
            return false
        }
        if (lower.startsWith("http://localhost") || lower.startsWith("https://localhost") ||
            lower.startsWith("http://127.0.0.1") || lower.startsWith("https://127.0.0.1")
        ) {
            return false
        }
        return true
    }

    private fun normalizeUrl(u: String): String {
        return u.trim().replace(" ", "%20")
    }
}
