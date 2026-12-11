package com.example.stalkerplayer

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChannelsActivity : AppCompatActivity() {

    private var all = listOf<Channel>()
    private var genres = listOf<Genre>()
    private var shown = listOf<Channel>()
    private var genreId: String? = null

    private lateinit var info: TextView
    private lateinit var spinner: Spinner
    private lateinit var search: EditText
    private lateinit var listView: ListView
    private val shownNames = ArrayList<String>()
    private lateinit var listAdapter: ArrayAdapter<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val client = Session.client ?: run {
            finish()
            return
        }
        title = Session.serverName

        val pad = (12 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        info = TextView(this).apply {
            textSize = 16f
            text = "تاريخ الانتهاء: ${Session.expiry}"
        }
        spinner = Spinner(this)
        search = EditText(this).apply { hint = "بحث عن قناة" }
        listView = ListView(this)
        listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, shownNames)
        listView.adapter = listAdapter

        root.addView(info)
        root.addView(spinner)
        root.addView(search)
        root.addView(
            listView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        setContentView(root)

        search.doAfterTextChanged { applyFilter() }
        listView.setOnItemClickListener { _, _, pos, _ ->
            if (pos !in shown.indices) return@setOnItemClickListener
            val ch = shown[pos]
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .putExtra("id", ch.id)
                    .putExtra("name", ch.name)
                    .putExtra("cmd", ch.cmd)
            )
        }

        val cachedG = Session.cachedGenres
        val cachedC = Session.cachedChannels
        if (cachedG != null && cachedC != null) {
            bindData(cachedG, cachedC)
            return
        }

        info.text = "تاريخ الانتهاء: ${Session.expiry}\nجارٍ تحميل القنوات..."
        lifecycleScope.launch {
            try {
                val data = withContext(Dispatchers.IO) { Pair(client.genres(), client.channels()) }
                Session.cachedGenres = data.first
                Session.cachedChannels = data.second
                bindData(data.first, data.second)
            } catch (e: Exception) {
                info.text = "تاريخ الانتهاء: ${Session.expiry}\nخطأ: ${e.message}"
            }
        }
    }

    private fun bindData(g: List<Genre>, c: List<Channel>) {
        genres = g
        all = c
        val names = listOf("الكل") + genres.map { it.title }
        spinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            names
        )
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                genreId = if (pos == 0) null else genres[pos - 1].id
                applyFilter()
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        applyFilter()
    }

    private fun applyFilter() {
        val q = search.text.toString().trim()
        shown = all.filter {
            (genreId == null || it.genreId == genreId) &&
                (q.isEmpty() || it.name.contains(q, ignoreCase = true))
        }
        shownNames.clear()
        for (ch in shown) {
            shownNames.add(ch.name)
        }
        listAdapter.notifyDataSetChanged()
        info.text = "تاريخ الانتهاء: ${Session.expiry}\nعدد القنوات: ${shown.size}"
    }
}
