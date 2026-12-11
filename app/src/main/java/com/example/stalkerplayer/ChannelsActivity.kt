package com.example.stalkerplayer

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChannelsActivity : AppCompatActivity() {

    private enum class Tab { LIVE, VOD, SERIES, FAVORITES, RECENTS }

    private lateinit var client: IptvClient
    private lateinit var prefs: UserPrefsStore

    private lateinit var tvInfo: TextView
    private lateinit var spGenres: Spinner
    private lateinit var etSearch: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var tvEmpty: TextView
    private lateinit var rvChannels: RecyclerView

    private lateinit var tabLive: TextView
    private lateinit var tabVod: TextView
    private lateinit var tabSeries: TextView
    private lateinit var tabFavorites: TextView
    private lateinit var tabRecents: TextView

    private var activeTab: Tab = Tab.LIVE
    private var allItems = listOf<Channel>()
    private var genres = listOf<Genre>()
    private var shown = mutableListOf<Channel>()
    private var genreId: String? = null
    private var favKeys: Set<String> = emptySet()
    private var loadJob: Job? = null

    private lateinit var adapter: ChannelAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = Session.client ?: run {
            finish()
            return
        }
        client = c
        prefs = UserPrefsStore(this)
        setContentView(R.layout.activity_channels)

        findViewById<TextView>(R.id.tvServerTitle).text = Session.serverName
        tvInfo = findViewById(R.id.tvInfo)
        spGenres = findViewById(R.id.spGenres)
        etSearch = findViewById(R.id.etSearch)
        progressBar = findViewById(R.id.progressBar)
        tvEmpty = findViewById(R.id.tvEmpty)
        rvChannels = findViewById(R.id.rvChannels)

        tabLive = findViewById(R.id.tabLive)
        tabVod = findViewById(R.id.tabVod)
        tabSeries = findViewById(R.id.tabSeries)
        tabFavorites = findViewById(R.id.tabFavorites)
        tabRecents = findViewById(R.id.tabRecents)

        findViewById<View>(R.id.btnBackHome).setOnClickListener { finish() }
        findViewById<View>(R.id.btnRefresh).setOnClickListener { refreshActiveTab() }

        tabLive.setOnClickListener { selectTab(Tab.LIVE) }
        tabVod.setOnClickListener { selectTab(Tab.VOD) }
        tabSeries.setOnClickListener { selectTab(Tab.SERIES) }
        tabFavorites.setOnClickListener { selectTab(Tab.FAVORITES) }
        tabRecents.setOnClickListener { selectTab(Tab.RECENTS) }

        adapter = ChannelAdapter(
            items = shown,
            isFav = { ch -> favKeys.contains(favKeyOf(ch)) },
            showTypeBadge = { activeTab == Tab.FAVORITES || activeTab == Tab.RECENTS },
            onClick = { pos -> onItemClicked(pos) },
            onToggleFav = { ch ->
                val added = prefs.toggleFavorite(Session.serverKey, ch)
                favKeys = prefs.favoriteIds(Session.serverKey)
                Toast.makeText(
                    this,
                    if (added) "أُضيفت للمفضلة ★" else "أُزيلت من المفضلة",
                    Toast.LENGTH_SHORT
                ).show()
                if (activeTab == Tab.FAVORITES) {
                    loadLocalTab(Tab.FAVORITES)
                } else {
                    adapter.notifyDataSetChanged()
                }
            },
            onEpg = { ch -> showEpgDialog(ch) }
        )
        rvChannels.layoutManager = LinearLayoutManager(this)
        rvChannels.adapter = adapter

        etSearch.doAfterTextChanged { applyFilter() }

        selectTab(Tab.LIVE)
    }

    override fun onResume() {
        super.onResume()
        favKeys = prefs.favoriteIds(Session.serverKey)
        if (activeTab == Tab.FAVORITES || activeTab == Tab.RECENTS) {
            loadLocalTab(activeTab)
        } else {
            adapter.notifyDataSetChanged()
        }
    }

    private fun favKeyOf(ch: Channel): String = "${ch.type.name}:${ch.id}:${ch.name}"

    private fun selectTab(tab: Tab) {
        activeTab = tab
        updateTabStyles()
        genreId = null
        etSearch.setText("")

        when (tab) {
            Tab.LIVE -> loadRemoteTab(ContentType.LIVE, forceRefresh = false)
            Tab.VOD -> loadRemoteTab(ContentType.VOD, forceRefresh = false)
            Tab.SERIES -> loadRemoteTab(ContentType.SERIES, forceRefresh = false)
            Tab.FAVORITES -> loadLocalTab(Tab.FAVORITES)
            Tab.RECENTS -> loadLocalTab(Tab.RECENTS)
        }
    }

    private fun refreshActiveTab() {
        when (activeTab) {
            Tab.LIVE -> loadRemoteTab(ContentType.LIVE, forceRefresh = true)
            Tab.VOD -> loadRemoteTab(ContentType.VOD, forceRefresh = true)
            Tab.SERIES -> loadRemoteTab(ContentType.SERIES, forceRefresh = true)
            Tab.FAVORITES -> loadLocalTab(Tab.FAVORITES)
            Tab.RECENTS -> loadLocalTab(Tab.RECENTS)
        }
    }

    private fun updateTabStyles() {
        val pairs = listOf(
            tabLive to Tab.LIVE,
            tabVod to Tab.VOD,
            tabSeries to Tab.SERIES,
            tabFavorites to Tab.FAVORITES,
            tabRecents to Tab.RECENTS
        )
        for ((tv, t) in pairs) {
            val selected = t == activeTab
            tv.setBackgroundResource(if (selected) R.drawable.bg_tab_selected else R.drawable.bg_tab_normal)
            tv.setTextColor(
                when {
                    selected -> Color.WHITE
                    t == Tab.FAVORITES -> Color.parseColor("#FBBF24")
                    else -> Color.parseColor("#D1D5DB")
                }
            )
        }
    }

    private fun loadLocalTab(tab: Tab) {
        loadJob?.cancel()
        progressBar.visibility = View.GONE
        spGenres.visibility = View.GONE
        genres = emptyList()
        favKeys = prefs.favoriteIds(Session.serverKey)
        allItems = if (tab == Tab.FAVORITES) {
            prefs.favorites(Session.serverKey)
        } else {
            prefs.recents(Session.serverKey)
        }
        applyFilter()
    }

    private fun loadRemoteTab(type: ContentType, forceRefresh: Boolean) {
        loadJob?.cancel()
        spGenres.visibility = View.VISIBLE
        favKeys = prefs.favoriteIds(Session.serverKey)

        val cachedG = Session.cachedGenres[type]
        val cachedI = Session.cachedItems[type]
        if (!forceRefresh && cachedG != null && cachedI != null) {
            progressBar.visibility = View.GONE
            bindGenresAndItems(cachedG, cachedI)
            return
        }

        progressBar.visibility = View.VISIBLE
        tvEmpty.visibility = View.GONE
        tvInfo.text = "الانتهاء: ${Session.expiry} • جارٍ التحميل..."
        shown.clear()
        adapter.notifyDataSetChanged()

        loadJob = lifecycleScope.launch {
            try {
                val data = withContext(Dispatchers.IO) {
                    Pair(client.genres(type), client.items(type))
                }
                Session.cachedGenres[type] = data.first
                Session.cachedItems[type] = data.second
                bindGenresAndItems(data.first, data.second)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tvEmpty.text = "خطأ في التحميل: ${e.message}"
                tvEmpty.visibility = View.VISIBLE
                tvInfo.text = "الانتهاء: ${Session.expiry}"
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun bindGenresAndItems(g: List<Genre>, items: List<Channel>) {
        genres = g
        allItems = items
        val names = listOf("الكل (${items.size})") + genres.map { it.title }
        val spAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
        spAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spGenres.adapter = spAdapter
        spGenres.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                (v as? TextView)?.setTextColor(Color.WHITE)
                genreId = if (pos == 0) null else genres[pos - 1].id
                applyFilter()
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        applyFilter()
    }

    private fun applyFilter() {
        val q = etSearch.text.toString().trim()
        shown.clear()
        for (item in allItems) {
            val matchGenre = genreId == null || item.genreId == genreId
            val matchQuery = q.isEmpty() || item.name.contains(q, ignoreCase = true)
            if (matchGenre && matchQuery) shown.add(item)
        }
        adapter.notifyDataSetChanged()
        tvInfo.text = "الانتهاء: ${Session.expiry} • العدد: ${shown.size}"
        if (shown.isEmpty() && progressBar.visibility != View.VISIBLE) {
            tvEmpty.text = when (activeTab) {
                Tab.FAVORITES -> "لا توجد قنوات مفضلة بعد — اضغط ☆ بجانب أي قناة"
                Tab.RECENTS -> "لا توجد قنوات مشاهدة حديثاً"
                else -> "لا توجد عناصر متاحة في هذا القسم"
            }
            tvEmpty.visibility = View.VISIBLE
        } else {
            tvEmpty.visibility = View.GONE
        }
    }

    private fun onItemClicked(pos: Int) {
        if (pos !in shown.indices) return
        val ch = shown[pos]
        if (ch.type == ContentType.SERIES) {
            openSeriesDialog(ch)
            return
        }
        prefs.addRecent(Session.serverKey, ch)
        Session.playlist = shown.toList()
        Session.playlistIndex = pos
        launchPlayer(ch)
    }

    private fun launchPlayer(ch: Channel) {
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra("id", ch.id)
                .putExtra("name", ch.name)
                .putExtra("cmd", ch.cmd)
                .putExtra("logo", ch.logo)
                .putExtra("type", ch.type.name)
        )
    }

    private fun openSeriesDialog(series: Channel) {
        progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val eps = withContext(Dispatchers.IO) { client.episodes(series) }
                progressBar.visibility = View.GONE
                if (eps.isEmpty()) {
                    Toast.makeText(this@ChannelsActivity, "لم يتم العثور على حلقات لهذا المسلسل", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val titles = eps.map { it.title }.toTypedArray()
                AlertDialog.Builder(this@ChannelsActivity)
                    .setTitle(series.name)
                    .setItems(titles) { _, which ->
                        val epChannels = eps.map { ep ->
                            Channel(
                                id = ep.id,
                                name = "${series.name} • ${ep.title}",
                                cmd = ep.cmd,
                                genreId = series.genreId,
                                logo = ep.logo.ifEmpty { series.logo },
                                type = ContentType.VOD
                            )
                        }
                        val chosen = epChannels[which]
                        prefs.addRecent(Session.serverKey, chosen)
                        Session.playlist = epChannels
                        Session.playlistIndex = which
                        launchPlayer(chosen)
                    }
                    .setNegativeButton("إغلاق", null)
                    .show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                progressBar.visibility = View.GONE
                Toast.makeText(this@ChannelsActivity, "خطأ في تحميل الحلقات: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showEpgDialog(ch: Channel) {
        Toast.makeText(this, "جارٍ جلب دليل البرامج...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val epg = withContext(Dispatchers.IO) {
                runCatching { client.epg(ch.id) }.getOrDefault(EpgInfo())
            }
            val msg = buildString {
                if (epg.nowTitle.isNotEmpty()) append("البرنامج الحالي:\n${epg.nowTitle}\n\n")
                if (epg.nextTitle.isNotEmpty()) append("البرنامج القادم:\n${epg.nextTitle}")
            }.trim().ifEmpty { "دليل البرامج غير متوفر لهذه القناة حالياً." }
            AlertDialog.Builder(this@ChannelsActivity)
                .setTitle(ch.name)
                .setMessage(msg)
                .setPositiveButton("تشغيل") { _, _ ->
                    val idx = shown.indexOf(ch)
                    if (idx >= 0) onItemClicked(idx) else launchPlayer(ch)
                }
                .setNegativeButton("إغلاق", null)
                .show()
        }
    }

    private class ChannelAdapter(
        private val items: List<Channel>,
        private val isFav: (Channel) -> Boolean,
        private val showTypeBadge: () -> Boolean,
        private val onClick: (Int) -> Unit,
        private val onToggleFav: (Channel) -> Unit,
        private val onEpg: (Channel) -> Unit
    ) : RecyclerView.Adapter<ChannelAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val logo: ImageView = v.findViewById(R.id.ivLogo)
            val name: TextView = v.findViewById(R.id.tvChannelName)
            val meta: TextView = v.findViewById(R.id.tvChannelMeta)
            val epg: TextView = v.findViewById(R.id.btnEpg)
            val fav: TextView = v.findViewById(R.id.btnFav)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            val ch = items[pos]
            h.name.text = ch.name

            if (ch.logo.isNotEmpty()) {
                h.logo.load(ch.logo) {
                    crossfade(true)
                    placeholder(R.drawable.ic_channel_placeholder)
                    error(R.drawable.ic_channel_placeholder)
                }
            } else {
                h.logo.setImageResource(R.drawable.ic_channel_placeholder)
            }

            if (showTypeBadge()) {
                h.meta.visibility = View.VISIBLE
                h.meta.text = when (ch.type) {
                    ContentType.LIVE -> "بث مباشر"
                    ContentType.VOD -> "فيلم / حلقة"
                    ContentType.SERIES -> "مسلسل"
                }
            } else {
                h.meta.visibility = View.GONE
            }

            h.epg.visibility = if (ch.type == ContentType.LIVE) View.VISIBLE else View.GONE
            h.epg.setOnClickListener { onEpg(ch) }

            val fav = isFav(ch)
            h.fav.text = if (fav) "★" else "☆"
            h.fav.setTextColor(Color.parseColor(if (fav) "#FBBF24" else "#6B7280"))
            h.fav.setOnClickListener { onToggleFav(ch) }

            h.itemView.setOnClickListener { onClick(pos) }
        }

        override fun getItemCount(): Int = items.size
    }
}
