package com.example.stalkerplayer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** تخزين المفضلة وآخر القنوات المشاهدة لكل سيرفر بشكل مستقل */
class UserPrefsStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("user_prefs_v2", Context.MODE_PRIVATE)

    private fun favKey(serverKey: String) = "fav_$serverKey"
    private fun recKey(serverKey: String) = "rec_$serverKey"

    private fun toJson(ch: Channel): JSONObject = JSONObject()
        .put("id", ch.id)
        .put("name", ch.name)
        .put("cmd", ch.cmd)
        .put("genreId", ch.genreId)
        .put("logo", ch.logo)
        .put("type", ch.type.name)
        .put("rating", ch.rating)
        .put("addedAt", ch.addedAt)

    private fun fromJson(o: JSONObject): Channel {
        val type = runCatching { ContentType.valueOf(o.optString("type", "LIVE")) }
            .getOrDefault(ContentType.LIVE)
        return Channel(
            id = o.optString("id", ""),
            name = o.optString("name", ""),
            cmd = o.optString("cmd", ""),
            genreId = o.optString("genreId", ""),
            logo = o.optString("logo", ""),
            type = type,
            rating = o.optString("rating", ""),
            addedAt = o.optLong("addedAt", 0L)
        )
    }

    private fun readList(prefKey: String): MutableList<Channel> {
        val out = mutableListOf<Channel>()
        runCatching {
            val arr = JSONArray(sp.getString(prefKey, "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(fromJson(o))
            }
        }
        return out
    }

    private fun writeList(prefKey: String, list: List<Channel>) {
        val arr = JSONArray()
        for (ch in list) arr.put(toJson(ch))
        sp.edit().putString(prefKey, arr.toString()).apply()
    }

    private fun same(a: Channel, b: Channel): Boolean =
        a.type == b.type && a.id == b.id && a.name == b.name

    fun favorites(serverKey: String): List<Channel> = readList(favKey(serverKey))

    fun favoriteIds(serverKey: String): Set<String> =
        favorites(serverKey).map { "${it.type.name}:${it.id}:${it.name}" }.toSet()

    fun isFavorite(serverKey: String, ch: Channel): Boolean =
        favorites(serverKey).any { same(it, ch) }

    fun toggleFavorite(serverKey: String, ch: Channel): Boolean {
        val list = readList(favKey(serverKey))
        val exists = list.any { same(it, ch) }
        if (exists) {
            writeList(favKey(serverKey), list.filterNot { same(it, ch) })
            return false
        } else {
            list.add(0, ch)
            writeList(favKey(serverKey), list)
            return true
        }
    }

    fun recents(serverKey: String): List<Channel> = readList(recKey(serverKey))

    fun addRecent(serverKey: String, ch: Channel) {
        if (serverKey.isEmpty()) return
        val list = readList(recKey(serverKey)).filterNot { same(it, ch) }.toMutableList()
        list.add(0, ch)
        writeList(recKey(serverKey), list.take(30))
    }
}
