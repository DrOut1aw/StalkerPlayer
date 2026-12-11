package com.example.stalkerplayer

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var store: ServerStore
    private lateinit var nameEt: EditText
    private lateinit var urlEt: EditText
    private lateinit var macEt: EditText
    private lateinit var connectBtn: Button
    private lateinit var status: TextView
    private lateinit var list: ListView
    private var servers = mutableListOf<Server>()
    private var connectJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ServerStore(this)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        nameEt = EditText(this).apply { hint = "اسم السيرفر (اختياري)" }
        urlEt = EditText(this).apply {
            hint = "رابط البورتال  http://host:8080/c/"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        macEt = EditText(this).apply {
            hint = "عنوان MAC  00:1A:79:XX:XX:XX"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        connectBtn = Button(this).apply {
            text = "اتصال وحفظ"
            setOnClickListener {
                connect(nameEt.text.toString(), urlEt.text.toString(), macEt.text.toString())
            }
        }
        status = TextView(this).apply { setPadding(0, pad / 2, 0, pad / 2) }
        list = ListView(this)

        root.addView(nameEt)
        root.addView(urlEt)
        root.addView(macEt)
        root.addView(connectBtn)
        root.addView(status)
        root.addView(
            TextView(this).apply { text = "السيرفرات المحفوظة (اضغط مطولاً للحذف):" }
        )
        root.addView(
            list,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        setContentView(root)

        list.setOnItemClickListener { _, _, pos, _ ->
            val s = servers[pos]
            nameEt.setText(s.name)
            urlEt.setText(s.url)
            macEt.setText(s.mac)
            connect(s.name, s.url, s.mac)
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            AlertDialog.Builder(this)
                .setMessage("حذف هذا السيرفر؟")
                .setPositiveButton("حذف") { _, _ ->
                    store.remove(servers[pos])
                    refresh()
                }
                .setNegativeButton("إلغاء", null)
                .show()
            true
        }
        refresh()
    }

    private fun refresh() {
        servers = store.all()
        list.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            servers.map { "${it.name}\n${it.url}\n${it.mac}" }
        )
    }

    private fun connect(name: String, url: String, mac: String) {
        val m = mac.trim().replace("-", ":").uppercase(Locale.ROOT)
        if (url.isBlank() || !Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$").matches(m)) {
            status.text = "تأكد من الرابط ومن صيغة MAC الصحيحة (مثال: 00:1A:79:XX:XX:XX)"
            return
        }
        connectJob?.cancel()
        connectBtn.isEnabled = false
        status.text = "جارٍ الاتصال..."
        connectJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val c = StalkerClient(url, m)
                    c.connect()
                    Pair(c, c.expiry())
                }
                val n = name.ifBlank { url.trim() }
                store.save(Server(n, url.trim(), m))
                refresh()
                Session.resetCache()
                Session.client = result.first
                Session.expiry = result.second
                Session.serverName = n
                status.text = "تم الاتصال — تاريخ الانتهاء: ${result.second}"
                startActivity(Intent(this@MainActivity, ChannelsActivity::class.java))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = "خطأ: ${e.message}"
            } finally {
                connectBtn.isEnabled = true
            }
        }
    }
}
