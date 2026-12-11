package com.example.stalkerplayer

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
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
    private lateinit var modeGroup: RadioGroup
    private lateinit var rbXtream: RadioButton
    private lateinit var rbStalker: RadioButton
    private lateinit var nameEt: EditText
    private lateinit var urlEt: EditText
    private lateinit var macEt: EditText
    private lateinit var userEt: EditText
    private lateinit var passEt: EditText
    private lateinit var connectBtn: Button
    private lateinit var status: TextView
    private lateinit var list: ListView
    private var servers = mutableListOf<Server>()
    private var connectJob: Job? = null
    private var currentType: String = Server.TYPE_XTREAM

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ServerStore(this)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        rbXtream = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Xtream (يوزر وباسورد)"
            isChecked = true
        }
        rbStalker = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Stalker (MAC)"
        }
        modeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(rbXtream)
            addView(rbStalker)
        }

        nameEt = EditText(this).apply { hint = "اسم السيرفر (اختياري)" }
        urlEt = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        macEt = EditText(this).apply {
            hint = "عنوان MAC  00:1A:79:XX:XX:XX"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        userEt = EditText(this).apply {
            hint = "اسم المستخدم (Username)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        passEt = EditText(this).apply {
            hint = "كلمة المرور (Password)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        connectBtn = Button(this).apply {
            text = "اتصال وحفظ"
            setOnClickListener {
                if (currentType == Server.TYPE_XTREAM) {
                    connectXtream(
                        nameEt.text.toString(),
                        urlEt.text.toString(),
                        userEt.text.toString(),
                        passEt.text.toString()
                    )
                } else {
                    connectStalker(
                        nameEt.text.toString(),
                        urlEt.text.toString(),
                        macEt.text.toString()
                    )
                }
            }
        }
        status = TextView(this).apply { setPadding(0, pad / 2, 0, pad / 2) }
        list = ListView(this)

        root.addView(modeGroup)
        root.addView(nameEt)
        root.addView(urlEt)
        root.addView(macEt)
        root.addView(userEt)
        root.addView(passEt)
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

        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            setMode(if (checkedId == rbXtream.id) Server.TYPE_XTREAM else Server.TYPE_STALKER)
        }
        setMode(Server.TYPE_XTREAM)

        list.setOnItemClickListener { _, _, pos, _ ->
            if (pos !in servers.indices) return@setOnItemClickListener
            val s = servers[pos]
            setMode(s.type)
            nameEt.setText(s.name)
            urlEt.setText(s.url)
            if (s.type == Server.TYPE_XTREAM) {
                userEt.setText(s.username)
                passEt.setText(s.password)
                connectXtream(s.name, s.url, s.username, s.password)
            } else {
                macEt.setText(s.mac)
                connectStalker(s.name, s.url, s.mac)
            }
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            if (pos !in servers.indices) return@setOnItemLongClickListener true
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

    private fun setMode(type: String) {
        currentType = type
        if (type == Server.TYPE_XTREAM) {
            if (!rbXtream.isChecked) rbXtream.isChecked = true
            urlEt.hint = "رابط السيرفر  http://host:8080"
            macEt.visibility = View.GONE
            userEt.visibility = View.VISIBLE
            passEt.visibility = View.VISIBLE
        } else {
            if (!rbStalker.isChecked) rbStalker.isChecked = true
            urlEt.hint = "رابط البورتال  http://host:8080/c/"
            macEt.visibility = View.VISIBLE
            userEt.visibility = View.GONE
            passEt.visibility = View.GONE
        }
    }

    private fun refresh() {
        servers = store.all()
        list.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            servers.map { s ->
                if (s.type == Server.TYPE_XTREAM) {
                    "[Xtream] ${s.name}\n${s.url}\nUser: ${s.username}"
                } else {
                    "[Stalker] ${s.name}\n${s.url}\n${s.mac}"
                }
            }
        )
    }

    private fun connectStalker(name: String, url: String, mac: String) {
        val m = mac.trim().replace("-", ":").uppercase(Locale.ROOT)
        if (url.isBlank() || !Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$").matches(m)) {
            status.text = "تأكد من الرابط ومن صيغة MAC الصحيحة (مثال: 00:1A:79:XX:XX:XX)"
            return
        }
        val cleanUrl = url.trim()
        val n = name.trim().ifBlank { cleanUrl }
        val server = Server(name = n, url = cleanUrl, type = Server.TYPE_STALKER, mac = m)
        startConnect(server) { StalkerClient(cleanUrl, m) }
    }

    private fun connectXtream(name: String, url: String, user: String, pass: String) {
        val cleanUrl = url.trim()
        val u = user.trim()
        val p = pass.trim()
        if (cleanUrl.isBlank() || u.isBlank() || p.isBlank()) {
            status.text = "أدخل رابط السيرفر واسم المستخدم وكلمة المرور"
            return
        }
        val n = name.trim().ifBlank { cleanUrl }
        val server = Server(
            name = n,
            url = cleanUrl,
            type = Server.TYPE_XTREAM,
            username = u,
            password = p
        )
        startConnect(server) { XtreamClient(cleanUrl, u, p) }
    }

    private fun startConnect(server: Server, factory: () -> IptvClient) {
        connectJob?.cancel()
        connectBtn.isEnabled = false
        status.text = "جارٍ الاتصال..."
        connectJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val c = factory()
                    c.connect()
                    Pair(c, c.expiry())
                }
                store.save(server)
                refresh()
                Session.resetCache()
                Session.client = result.first
                Session.expiry = result.second
                Session.serverName = server.name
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
