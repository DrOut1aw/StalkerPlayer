package com.example.stalkerplayer

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var store: ServerStore
    private lateinit var tabXtream: TextView
    private lateinit var tabStalker: TextView
    private lateinit var etName: EditText
    private lateinit var etUrl: EditText
    private lateinit var etMac: EditText
    private lateinit var etUser: EditText
    private lateinit var etPass: EditText
    private lateinit var btnConnect: Button
    private lateinit var btnCancelEdit: Button
    private lateinit var tvStatus: TextView
    private lateinit var rvServers: RecyclerView

    private var servers = mutableListOf<Server>()
    private lateinit var adapter: ServerAdapter
    private var connectJob: Job? = null
    private var currentType: String = Server.TYPE_XTREAM
    private var editingServer: Server? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = ServerStore(this)

        tabXtream = findViewById(R.id.tabXtream)
        tabStalker = findViewById(R.id.tabStalker)
        etName = findViewById(R.id.etName)
        etUrl = findViewById(R.id.etUrl)
        etMac = findViewById(R.id.etMac)
        etUser = findViewById(R.id.etUser)
        etPass = findViewById(R.id.etPass)
        btnConnect = findViewById(R.id.btnConnect)
        btnCancelEdit = findViewById(R.id.btnCancelEdit)
        tvStatus = findViewById(R.id.tvStatus)
        rvServers = findViewById(R.id.rvServers)

        tabXtream.setOnClickListener { setMode(Server.TYPE_XTREAM) }
        tabStalker.setOnClickListener { setMode(Server.TYPE_STALKER) }

        btnConnect.setOnClickListener {
            if (currentType == Server.TYPE_XTREAM) {
                connectXtream(
                    etName.text.toString(),
                    etUrl.text.toString(),
                    etUser.text.toString(),
                    etPass.text.toString()
                )
            } else {
                connectStalker(
                    etName.text.toString(),
                    etUrl.text.toString(),
                    etMac.text.toString()
                )
            }
        }

        btnCancelEdit.setOnClickListener { clearEditMode() }

        adapter = ServerAdapter(
            items = servers,
            onConnect = { s ->
                clearEditMode()
                fillForm(s)
                if (s.type == Server.TYPE_XTREAM) {
                    connectXtream(s.name, s.url, s.username, s.password)
                } else {
                    connectStalker(s.name, s.url, s.mac)
                }
            },
            onEdit = { s ->
                editingServer = s
                fillForm(s)
                btnConnect.text = "حفظ التعديل واتصال"
                btnCancelEdit.visibility = View.VISIBLE
                tvStatus.text = "وضع تعديل السيرفر: ${s.name}"
            },
            onDelete = { s ->
                AlertDialog.Builder(this)
                    .setTitle("حذف السيرفر")
                    .setMessage("هل تريد حذف \"${s.name}\"؟")
                    .setPositiveButton("حذف") { _, _ ->
                        store.remove(s)
                        if (editingServer == s) clearEditMode()
                        refresh()
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
        )
        rvServers.layoutManager = LinearLayoutManager(this)
        rvServers.adapter = adapter

        setMode(Server.TYPE_XTREAM)
        refresh()
    }

    private fun fillForm(s: Server) {
        setMode(s.type)
        etName.setText(s.name)
        etUrl.setText(s.url)
        if (s.type == Server.TYPE_XTREAM) {
            etUser.setText(s.username)
            etPass.setText(s.password)
        } else {
            etMac.setText(s.mac)
        }
    }

    private fun clearEditMode() {
        editingServer = null
        btnConnect.text = "اتصال وحفظ"
        btnCancelEdit.visibility = View.GONE
        tvStatus.text = ""
    }

    private fun setMode(type: String) {
        currentType = type
        if (type == Server.TYPE_XTREAM) {
            tabXtream.setBackgroundResource(R.drawable.bg_tab_selected)
            tabXtream.setTextColor(Color.WHITE)
            tabStalker.setBackgroundResource(R.drawable.bg_tab_normal)
            tabStalker.setTextColor(Color.parseColor("#D1D5DB"))
            etUrl.hint = "رابط السيرفر  http://host:8080"
            etMac.visibility = View.GONE
            etUser.visibility = View.VISIBLE
            etPass.visibility = View.VISIBLE
        } else {
            tabStalker.setBackgroundResource(R.drawable.bg_tab_selected)
            tabStalker.setTextColor(Color.WHITE)
            tabXtream.setBackgroundResource(R.drawable.bg_tab_normal)
            tabXtream.setTextColor(Color.parseColor("#D1D5DB"))
            etUrl.hint = "رابط البورتال  http://host:8080/c/"
            etMac.visibility = View.VISIBLE
            etUser.visibility = View.GONE
            etPass.visibility = View.GONE
        }
    }

    private fun refresh() {
        servers.clear()
        servers.addAll(store.all())
        adapter.notifyDataSetChanged()
    }

    private fun connectStalker(name: String, url: String, mac: String) {
        val m = mac.trim().replace("-", ":").uppercase(Locale.ROOT)
        if (url.isBlank() || !Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$").matches(m)) {
            tvStatus.text = "تأكد من الرابط ومن صيغة MAC الصحيحة (مثال: 00:1A:79:XX:XX:XX)"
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
            tvStatus.text = "أدخل رابط السيرفر واسم المستخدم وكلمة المرور"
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
        btnConnect.isEnabled = false
        tvStatus.text = "جارٍ الاتصال بالسيرفر..."
        val replaceTarget = editingServer
        connectJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val c = factory()
                    c.connect()
                    Pair(c, c.expiry())
                }
                store.save(server, replaceTarget)
                clearEditMode()
                refresh()
                Session.resetCache()
                Session.client = result.first
                Session.serverKey = server.key()
                Session.expiry = result.second
                Session.serverName = server.name
                tvStatus.text = "تم الاتصال — الانتهاء: ${result.second}"
                startActivity(Intent(this@MainActivity, ChannelsActivity::class.java))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tvStatus.text = "خطأ: ${e.message}"
            } finally {
                btnConnect.isEnabled = true
            }
        }
    }

    private class ServerAdapter(
        private val items: List<Server>,
        private val onConnect: (Server) -> Unit,
        private val onEdit: (Server) -> Unit,
        private val onDelete: (Server) -> Unit
    ) : RecyclerView.Adapter<ServerAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val badge: TextView = v.findViewById(R.id.tvBadge)
            val name: TextView = v.findViewById(R.id.tvServerName)
            val url: TextView = v.findViewById(R.id.tvServerUrl)
            val sub: TextView = v.findViewById(R.id.tvServerSub)
            val edit: TextView = v.findViewById(R.id.btnEditServer)
            val delete: TextView = v.findViewById(R.id.btnDeleteServer)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_server, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            val s = items[pos]
            val isXtream = s.type == Server.TYPE_XTREAM
            h.badge.text = if (isXtream) "XTREAM" else "STALKER"
            h.badge.setBackgroundColor(Color.parseColor(if (isXtream) "#2563EB" else "#7C3AED"))
            h.name.text = s.name
            h.url.text = s.url
            h.sub.text = if (isXtream) "User: ${s.username}" else "MAC: ${s.mac}"
            h.itemView.setOnClickListener { onConnect(s) }
            h.edit.setOnClickListener { onEdit(s) }
            h.delete.setOnClickListener { onDelete(s) }
        }

        override fun getItemCount(): Int = items.size
    }
}
