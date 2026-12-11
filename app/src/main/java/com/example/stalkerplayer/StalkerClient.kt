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

enum class ContentType { LIVE, VOD, SERIES }

data class Genre(val id: String, val title: String)

data class Channel(
    val id: String,
    val name: String,
    val cmd: String,
    val genreId: String,
    val logo: String = "",
    val type: ContentType = ContentType.LIVE,
    val rating: String = "",
    val addedAt: Long = 0L
)

data class Episode(
    val id: String,
    val title: String,
    val season: Int,
    val episodeNum: Int,
    val cmd: String,
    val logo: String = ""
)

data class EpgInfo(
    val nowTitle: String = "",
    val nextTitle: String = ""
) {
    fun summary(): String {
        val parts = ArrayList<String>()
        if (nowTitle.isNotEmpty()) parts.add("الآن: $nowTitle")
        if (nextTitle.isNotEmpty()) parts.add("التالي: $nextTitle")
        return parts.joinToString("  •  ")
    }
}

/** واجهة موحدة لعميل IPTV (تدعم Stalker و Xtream Codes) */
interface IptvClient {
    val primaryUserAgent: String
    val fallbackUserAgent: String
    fun connect()
    fun expiry(): String
    fun genres(type: ContentType = ContentType.LIVE): List<Genre>
    fun items(type: ContentType = ContentType.LIVE): List<Channel>
    fun episodes(series: Channel): List<Episode>
    fun epg(channelId: String): EpgInfo
    fun resolve(
        cmd: String,
        channelId: String = "",
        type: ContentType = ContentType.LIVE,
        forceRefresh: Boolean = false
    ): String
    fun directUrlIfAvailable(cmd: String): String = ""
    fun streamHeaders(usePrimaryHeaders: Boolean = true): Map<String, String>
}

/** الجلسة الحالية المشتركة بين الشاشات */
object Session {
    var client: IptvClient? = null
    var serverKey: String = ""
    var expiry: String = ""
    var serverName: String = ""
    val cachedGenres = HashMap<ContentType, List<Genre>>()
    val cachedItems = HashMap<ContentType, List<Channel>>()
    var playlist: List<Channel> = emptyList()
    var playlistIndex: Int = -1

    fun resetCache() {
        cachedGenres.clear()
        cachedItems.clear()
        playlist = emptyList()
        playlistIndex = -1
    }
}

internal fun str(o: JSONObject, key: String): String =
    if (o.isNull(key)) "" else o.optString(key, "").trim()

/**
 * عميل بروتوكول Stalker / Ministra (محاكاة جهاز MAG).
 * يدعم القنوات المباشرة، الأفلام (VOD)، المسلسلات، ودليل البرامج (EPG).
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

    private fun resolveLogoUrl(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        if (s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)) {
            return s
        }
        return if (s.startsWith("/")) "$origin$s" else "$origin$basePath/$s"
    }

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

    override fun genres(type: ContentType): List<Genre> {
        val query = when (type) {
            ContentType.LIVE -> "type=itv&action=get_genres"
            ContentType.VOD -> "type=vod&action=get_categories"
            ContentType.SERIES -> "type=series&action=get_categories"
        }
        val arr = runCatching { api(query).optJSONArray("js") }.getOrNull() ?: return emptyList()
        val out = ArrayList<Genre>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = str(o, "id")
            if (id.isEmpty() || id == "*") continue
            out.add(Genre(id, str(o, "title")))
        }
        return out
    }

    private fun toChannels(arr: JSONArray?, type: ContentType): List<Channel> {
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
            val genre = str(o, "tv_genre_id").ifEmpty { str(o, "category_id") }
            val logo = resolveLogoUrl(
                str(o, "logo").ifEmpty { str(o, "screenshot_uri") }
            )
            val rating = str(o, "rating_imdb").ifEmpty { str(o, "rating_kinopoisk") }
                .takeIf { it != "0" && it != "0.0" && it != "N/A" } ?: ""
            val addedRaw = str(o, "added")
            val addedAt = addedRaw.toLongOrNull() ?: 0L
            out.add(Channel(id, str(o, "name"), cmd, genre, logo, type, rating, addedAt))
        }
        return out
    }

    override fun items(type: ContentType): List<Channel> {
        if (type == ContentType.LIVE) {
            val js = runCatching { api("type=itv&action=get_all_channels").opt("js") }.getOrNull()
            val arr = when (js) {
                is JSONArray -> js
                is JSONObject -> js.optJSONArray("data")
                else -> null
            }
            val direct = toChannels(arr, ContentType.LIVE)
            if (direct.isNotEmpty()) return direct

            val all = ArrayList<Channel>()
            var page = 1
            while (page <= 300) {
                val js2 = api(
                    "type=itv&action=get_ordered_list&genre=*&force_ch_link_check=&fav=0" +
                        "&sortby=number&hd=0&p=$page"
                ).optJSONObject("js") ?: break
                val chunk = toChannels(js2.optJSONArray("data"), ContentType.LIVE)
                if (chunk.isEmpty()) break
                all.addAll(chunk)
                val total = js2.optInt("total_items", 0)
                if (total in 1..all.size) break
                page++
            }
            return all
        }

        // الأفلام والمسلسلات (نجلب حتى 15 صفحة لتحميل سريع دون تعليق)
        val stalkerType = if (type == ContentType.VOD) "vod" else "series"
        val all = ArrayList<Channel>()
        var page = 1
        while (page <= 15) {
            val js = runCatching {
                api(
                    "type=$stalkerType&action=get_ordered_list&category=*&sortby=added&p=$page"
                ).optJSONObject("js")
            }.getOrNull() ?: break
            val chunk = toChannels(js.optJSONArray("data"), type)
            if (chunk.isEmpty()) break
            all.addAll(chunk)
            val total = js.optInt("total_items", 0)
            if (total in 1..all.size) break
            page++
        }
        return all
    }

    override fun episodes(series: Channel): List<Episode> {
        val out = ArrayList<Episode>()
        val seasonsJs = runCatching {
            api("type=series&action=get_ordered_list&movie_id=${URLEncoder.encode(series.id, "UTF-8")}&p=1")
                .optJSONObject("js")
        }.getOrNull() ?: return out

        val seasons = seasonsJs.optJSONArray("data") ?: return out
        for (i in 0 until seasons.length()) {
            val sObj = seasons.optJSONObject(i) ?: continue
            val seasonCmd = str(sObj, "cmd").ifEmpty { series.cmd }
            val seasonId = str(sObj, "id")
            val seasonNum = sObj.optInt("season_number", i + 1)
            val seriesArr = sObj.optJSONArray("series")
            if (seriesArr != null && seriesArr.length() > 0) {
                for (j in 0 until seriesArr.length()) {
                    val epNum = seriesArr.optInt(j, j + 1)
                    out.add(
                        Episode(
                            id = "${seasonId}_$epNum",
                            title = "موسم $seasonNum - حلقة $epNum",
                            season = seasonNum,
                            episodeNum = epNum,
                            cmd = "$seasonCmd|SERIES_EP=$epNum",
                            logo = series.logo
                        )
                    )
                }
            } else {
                // بعض البورتالات ترجع الحلقات مباشرة تحت الموسم
                val epJs = runCatching {
                    api(
                        "type=series&action=get_ordered_list&movie_id=${URLEncoder.encode(series.id, "UTF-8")}" +
                            "&season_id=${URLEncoder.encode(seasonId, "UTF-8")}&p=1"
                    ).optJSONObject("js")
                }.getOrNull()
                val eps = epJs?.optJSONArray("data")
                if (eps != null) {
                    for (j in 0 until eps.length()) {
                        val eObj = eps.optJSONObject(j) ?: continue
                        val epCmd = str(eObj, "cmd")
                        val epName = str(eObj, "name").ifEmpty { "موسم $seasonNum - حلقة ${j + 1}" }
                        if (epCmd.isNotEmpty()) {
                            out.add(
                                Episode(
                                    id = str(eObj, "id"),
                                    title = epName,
                                    season = seasonNum,
                                    episodeNum = j + 1,
                                    cmd = epCmd,
                                    logo = series.logo
                                )
                            )
                        }
                    }
                }
            }
        }
        return out
    }

    override fun epg(channelId: String): EpgInfo {
        if (channelId.isEmpty()) return EpgInfo()
        val arr = runCatching {
            api("type=itv&action=get_short_epg&ch_id=${URLEncoder.encode(channelId, "UTF-8")}&size=2")
                .optJSONArray("js")
        }.getOrNull() ?: return EpgInfo()
        val now = if (arr.length() > 0) str(arr.optJSONObject(0) ?: JSONObject(), "name") else ""
        val next = if (arr.length() > 1) str(arr.optJSONObject(1) ?: JSONObject(), "name") else ""
        return EpgInfo(now, next)
    }

    override fun directUrlIfAvailable(cmd: String): String {
        val raw = cmd.substringBefore("|SERIES_EP=")
        val direct = clean(raw)
        return if (isPlayableUrl(direct) && !hasEmptyStreamParam(direct)) {
            normalizeUrl(direct)
        } else {
            ""
        }
    }

    override fun resolve(
        cmd: String,
        channelId: String,
        type: ContentType,
        forceRefresh: Boolean
    ): String {
        if (forceRefresh) {
            runCatching { connect() }
        }

        val epSplit = cmd.split("|SERIES_EP=")
        val actualCmd = epSplit[0]
        val seriesEp = epSplit.getOrNull(1) ?: ""
        val reqType = when {
            seriesEp.isNotEmpty() -> "vod"
            type == ContentType.VOD -> "vod"
            type == ContentType.SERIES -> "vod"
            else -> "itv"
        }

        val streamId = extractStreamId(actualCmd, channelId)
        val firstTry = resolveViaCreateLink(actualCmd, streamId, reqType, seriesEp)
        if (firstTry.isNotEmpty()) return normalizeUrl(firstTry)

        if (!forceRefresh) {
            runCatching { connect() }
            val secondTry = resolveViaCreateLink(actualCmd, streamId, reqType, seriesEp)
            if (secondTry.isNotEmpty()) return normalizeUrl(secondTry)
        }

        val direct = directUrlIfAvailable(actualCmd)
        if (direct.isNotEmpty()) return direct

        throw IOException("السيرفر لم يُرجع رابط بث صالح")
    }

    private fun resolveViaCreateLink(
        cmd: String,
        streamId: String,
        reqType: String,
        seriesEp: String
    ): String {
        var partialUrl = ""

        val rawFirst = callCreateLink(cmd, reqType, seriesEp)
        if (isPlayableUrl(rawFirst)) {
            if (!hasEmptyStreamParam(rawFirst)) return rawFirst
            partialUrl = rawFirst
        }

        if (reqType == "itv" && streamId.isNotEmpty()) {
            val altCmds = listOf(
                "ffrt http://localhost/ch/$streamId",
                "ffmpeg http://localhost/ch/$streamId",
                "http://localhost/ch/$streamId",
                "ffrt http://localhost/ch/${streamId}_",
                "ffrt http://localhost/live.php?stream=$streamId",
                streamId
            ).distinct().filter { it != cmd }

            for (alt in altCmds) {
                val r = callCreateLink(alt, reqType, seriesEp)
                if (isPlayableUrl(r)) {
                    if (!hasEmptyStreamParam(r)) return r
                    if (partialUrl.isEmpty()) partialUrl = r
                }
            }

            if (partialUrl.isNotEmpty()) {
                return fillEmptyStreamParam(partialUrl, streamId)
            }
        } else if (reqType == "vod" && streamId.isNotEmpty()) {
            val alt = callCreateLink("/media/file_$streamId.mpg", "vod", seriesEp)
            if (isPlayableUrl(alt)) return alt
        }

        return ""
    }

    private fun callCreateLink(cmd: String, reqType: String, seriesEp: String): String {
        if (cmd.isBlank()) return ""
        val encodedCmd = URLEncoder.encode(cmd, "UTF-8").replace("+", "%20")
        val queries = listOf(
            "type=$reqType&action=create_link&cmd=$encodedCmd&series=$seriesEp&forced_storage=undefined&disable_ad=0&download=0",
            "type=$reqType&action=create_link&cmd=$encodedCmd&series=$seriesEp&forced_storage=0&disable_ad=0&download=0"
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

    private fun normalizeUrl(u: String): String = u.trim().replace(" ", "%20")
}
