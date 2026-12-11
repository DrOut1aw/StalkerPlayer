package com.example.stalkerplayer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Server(
    val name: String,
    val url: String,
    val type: String = TYPE_STALKER,
    val mac: String = "",
    val username: String = "",
    val password: String = ""
) {
    companion object {
        const val TYPE_STALKER = "stalker"
        const val TYPE_XTREAM = "xtream"
    }

    fun key(): String = "${type}_${url}_${if (type == TYPE_XTREAM) username else mac}".hashCode().toString()
}

/** حفظ السيرفرات محلياً على الجهاز (يدعم Stalker و Xtream مع التعديل والحذف) */
class ServerStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("servers", Context.MODE_PRIVATE)

    fun all(): MutableList<Server> {
        val out = mutableListOf<Server>()
        runCatching {
            val arr = JSONArray(sp.getString("list", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val type = o.optString("type", Server.TYPE_STALKER)
                out.add(
                    Server(
                        name = o.optString("name", ""),
                        url = o.optString("url", ""),
                        type = type,
                        mac = o.optString("mac", ""),
                        username = o.optString("username", ""),
                        password = o.optString("password", "")
                    )
                )
            }
        }
        return out
    }

    private fun same(a: Server, b: Server): Boolean =
        a.type == b.type && a.url == b.url && a.mac == b.mac && a.username == b.username

    fun save(s: Server, replaceTarget: Server? = null) {
        val l = all().filterNot {
            same(it, s) || (replaceTarget != null && same(it, replaceTarget))
        }.toMutableList()
        l.add(0, s)
        write(l)
    }

    fun remove(s: Server) {
        write(all().filterNot { same(it, s) })
    }

    private fun write(l: List<Server>) {
        val a = JSONArray()
        l.forEach {
            a.put(
                JSONObject()
                    .put("name", it.name)
                    .put("url", it.url)
                    .put("type", it.type)
                    .put("mac", it.mac)
                    .put("username", it.username)
                    .put("password", it.password)
            )
        }
        sp.edit().putString("list", a.toString()).apply()
    }
}
