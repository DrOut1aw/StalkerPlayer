package com.example.stalkerplayer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Server(val name: String, val url: String, val mac: String)

/** حفظ السيرفرات محلياً على الجهاز */
class ServerStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("servers", Context.MODE_PRIVATE)

    fun all(): MutableList<Server> {
        val out = mutableListOf<Server>()
        runCatching {
            val arr = JSONArray(sp.getString("list", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Server(o.getString("name"), o.getString("url"), o.getString("mac")))
            }
        }
        return out
    }

    fun save(s: Server) {
        val l = all().filterNot { it.url == s.url && it.mac == s.mac }.toMutableList()
        l.add(0, s)
        write(l)
    }

    fun remove(s: Server) {
        write(all().filterNot { it.url == s.url && it.mac == s.mac })
    }

    private fun write(l: List<Server>) {
        val a = JSONArray()
        l.forEach {
            a.put(JSONObject().put("name", it.name).put("url", it.url).put("mac", it.mac))
        }
        sp.edit().putString("list", a.toString()).apply()
    }
}
