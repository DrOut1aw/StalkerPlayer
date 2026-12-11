package com.example.stalkerplayer

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChannelsActivity : AppCompatActivity() {

    companion object {
        private const val CAT_ALL = "__ALL__"
        private const val CAT_FAV = "__FAV__"
        private const val CAT_RECENT = "__RECENT__"
        private const val CAT_ADDED = "__ADDED__"
    }

    private data class CatEntry(
        val id: String,
        val title: String,
        val count: Int
    )

    private lateinit var client: IptvClient
    private lateinit var prefs: UserPrefsStore

    private lateinit var sidebarPanel: LinearLayout
    private lateinit var sidebarDivider: View
    private lateinit var btnToggleCats: TextView
    private lateinit var tvCategoryHeader: TextView
    private lateinit var tvExpirySide: TextView
    private lateinit var etCatSearch: EditText
    private lateinit var etSearch: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var tvEmpty: TextView
    private lateinit var rvCategories: RecyclerView
    private lateinit var rvChannels: RecyclerView

    private lateinit var tabLive: TextView
    private lateinit var tabVod: TextView
    private lateinit var tabSeries: TextView

    private var activeType: ContentType = ContentType.LIVE
    private var selectedCatId: String = CAT_ALL
    private var selectedCatTitle: String = "الكل"

    private var allItems = listOf<Channel>()
    private var genres = listOf<Genre>()
    private var allCats = mutableListOf<CatEntry>()
    private var shownCats = mutableListOf<CatEntry>()
    private var shownItems = mutableListOf<Channel>()
    private var favKeys: Set<String> = emptySet()
    private var loadJob: Job? = null

    private lateinit var catAdapter: CategoryAdapter
    private lateinit var gridAdapter: GridAdapter
    private lateinit var gridLayoutManager: GridLayoutManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = Session.client ?: run {
            finish()
            return
        }
        client = c
        prefs = UserPrefsStore(this)
        setContentView(R.layout.activity_channels)

        sidebarPanel = findViewById(R.id.sidebarPanel)
        sidebarDivider = findViewById(R.id.sidebarDivider)
        btnToggleCats = findViewById(R.id.btnToggleCats)
        tvCategoryHeader = findViewById(R.id.tvCategoryHeader)
        tvExpirySide = findViewById(R.id.tvExpirySide)
        etCatSearch = findViewById(R.id.etCatSearch)
        etSearch = findViewById(R.id.etSearch)
        progressBar = findViewById(R.id.progressBar)
        tvEmpty = findViewById(R.id.tvEmpty)
        rvCategories = findViewById(R.id.rvCategories)
        rvChannels = findViewById(R.id.rvChannels)

        tabLive = findViewById(R.id.tabLive)
        tabVod = findViewById(R.id.tabVod)
        tabSeries = findViewById(R.id.tabSeries)

        findViewById<TextView>(R.id.tvServerTitle).text = Session.serverName.ifEmpty { "MaherTV" }
        tvExpirySide.text = "الانتهاء: ${Session.expiry}"

        findViewById<View>(R.id.btnBackHome).setOnClickListener {
            if (!isWideScreen() && sidebarPanel.visibility == View.VISIBLE) {
                sidebarPanel.visibility = View.GONE
            } else {
                finish()
            }
        }

        btnToggleCats.setOnClickListener {
            sidebarPanel.visibility =
                if (sidebarPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        findViewById<View>(R.id.btnToggleSearch).setOnClickListener {
            if (etSearch.visibility == View.VISIBLE) {
                etSearch.setText("")
                etSearch.visibility = View.GONE
            } else {
                etSearch.visibility = View.VISIBLE
                etSearch.requestFocus()
            }
        }

        findViewById<View>(R.id.btnRefresh).setOnClickListener {
            loadSection(activeType, forceRefresh = true)
        }

        tabLive.setOnClickListener { selectSection(ContentType.LIVE) }
        tabVod.setOnClickListener { selectSection(ContentType.VOD) }
        tabSeries.setOnClickListener { selectSection(ContentType.SERIES) }

        catAdapter = CategoryAdapter(
            items = shownCats,
            isSelected = { it.id == selectedCatId },
            onSelect = { cat ->
                selectedCatId = cat.id
                selectedCatTitle = cat.title
                tvCategoryHeader.text = cat.title
                catAdapter.notifyDataSetChanged()
                applyItemFilter()
                if (!isWideScreen()) {
                    sidebarPanel.visibility = View.GONE
                }
            }
        )
        rvCategories.layoutManager = LinearLayoutManager(this)
        rvCategories.adapter = catAdapter

        gridLayoutManager = GridLayoutManager(this, computeSpanCount())
        gridAdapter = GridAdapter(
            items = shownItems,
            isFav = { ch -> favKeys.contains(favKeyOf(ch)) },
            onClick = { pos -> onItemClicked(pos) },
            onToggleFav = { ch ->
                val added = prefs.toggleFavorite(Session.serverKey, ch)
                favKeys = prefs.favoriteIds(Session.serverKey)
                Toast.makeText(
                    this,
                    if (added) "أُضيفت للمفضلة ★" else "أُزيلت من المفضلة",
                    Toast.LENGTH_SHORT
                ).show()
                rebuildCategories()
                applyItemFilter()
            },
            onEpg = { ch -> showEpgDialog(ch) }
        )
        rvChannels.layoutManager = gridLayoutManager
        rvChannels.adapter = gridAdapter

        etCatSearch.doAfterTextChanged { applyCategoryFilter() }
        etSearch.doAfterTextChanged { applyItemFilter() }

        applyResponsiveLayout()
        selectSection(ContentType.LIVE)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveLayout()
    }

    override fun onResume() {
        super.onResume()
        favKeys = prefs.favoriteIds(Session.serverKey)
        if (allItems.isNotEmpty() || selectedCatId == CAT_FAV || selectedCatId == CAT_RECENT) {
            rebuildCategories()
            applyItemFilter()
        }
    }

    private fun isWideScreen(): Boolean {
        val cfg = resources.configuration
        return cfg.orientation == Configuration.ORIENTATION_LANDSCAPE || cfg.screenWidthDp >= 600
    }

    private fun computeSpanCount(): Int {
        val wide = isWideScreen()
        return when (activeType) {
            ContentType.LIVE -> if (wide) 4 else 2
            ContentType.VOD, ContentType.SERIES -> if (wide) 5 else 3
        }
    }

    private fun applyResponsiveLayout() {
        val wide = isWideScreen()
        val lp = sidebarPanel.layoutParams
        val density = resources.displayMetrics.density
        if (wide) {
            lp.width = (255 * density).toInt()
            sidebarPanel.layoutParams = lp
            sidebarPanel.visibility = View.VISIBLE
            sidebarDivider.visibility = View.VISIBLE
            btnToggleCats.visibility = View.GONE
        } else {
            lp.width = (240 * density).toInt()
            sidebarPanel.layoutParams = lp
            sidebarPanel.visibility = View.GONE
            sidebarDivider.visibility = View.GONE
            btnToggleCats.visibility = View.VISIBLE
        }
        gridLayoutManager.spanCount = computeSpanCount()
    }

    private fun favKeyOf(ch: Channel): String = "${ch.type.name}:${ch.id}:${ch.name}"

    private fun selectSection(type: ContentType) {
        activeType = type
        selectedCatId = CAT_ALL
        selectedCatTitle = "الكل"
        tvCategoryHeader.text = "الكل"
        etCatSearch.setText("")
        etSearch.setText("")
        updateSectionTabs()
        gridLayoutManager.spanCount = computeSpanCount()
        loadSection(type, forceRefresh = false)
    }

    private fun updateSectionTabs() {
        val tabs = listOf(
            tabLive to ContentType.LIVE,
            tabVod to ContentType.VOD,
            tabSeries to ContentType.SERIES
        )
        for ((tv, t) in tabs) {
            val selected = t == activeType
            tv.setBackgroundResource(if (selected) R.drawable.bg_tab_selected else R.drawable.bg_tab_normal)
            tv.setTextColor(if (selected) Color.WHITE else Color.parseColor("#CBD5E1"))
        }
    }

    private fun loadSection(type: ContentType, forceRefresh: Boolean) {
        loadJob?.cancel()
        favKeys = prefs.favoriteIds(Session.serverKey)

        val cachedG = Session.cachedGenres[type]
        val cachedI = Session.cachedItems[type]
        if (!forceRefresh && cachedG != null && cachedI != null) {
            progressBar.visibility = View.GONE
            genres = cachedG
            allItems = cachedI
            rebuildCategories()
            applyItemFilter()
            return
        }

        progressBar.visibility = View.VISIBLE
        tvEmpty.visibility = View.GONE
        tvCategoryHeader.text = "جارٍ التحميل..."
        shownItems.clear()
        gridAdapter.notifyDataSetChanged()

        loadJob = lifecycleScope.launch {
            try {
                val data = withContext(Dispatchers.IO) {
                    Pair(client.genres(type), client.items(type))
                }
                Session.cachedGenres[type] = data.first
                Session.cachedItems[type] = data.second
                genres = data.first
                allItems = data.second
                tvCategoryHeader.text = selectedCatTitle
                rebuildCategories()
                applyItemFilter()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tvCategoryHeader.text = selectedCatTitle
                tvEmpty.text = "خطأ في التحميل: ${e.message}"
                tvEmpty.visibility = View.VISIBLE
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun sectionFavorites(): List<Channel> {
        val favs = prefs.favorites(Session.serverKey)
        return if (activeType == ContentType.SERIES) {
            favs.filter { it.type == ContentType.SERIES }
        } else {
            favs.filter { it.type == activeType }
        }
    }

    private fun sectionRecents(): List<Channel> {
        val recs = prefs.recents(Session.serverKey)
        return when (activeType) {
            ContentType.LIVE -> recs.filter { it.type == ContentType.LIVE }
            ContentType.VOD -> recs.filter { it.type == ContentType.VOD }
            ContentType.SERIES -> recs.filter { it.type == ContentType.VOD || it.type == ContentType.SERIES }
        }
    }

    private fun recentlyAddedItems(): List<Channel> {
        if (allItems.isEmpty()) return emptyList()
        val hasTimestamps = allItems.any { it.addedAt > 0L }
        return if (hasTimestamps) {
            allItems.sortedByDescending { it.addedAt }.take(30)
        } else {
            allItems.takeLast(30).reversed()
        }
    }

    private fun rebuildCategories() {
        val countsByGenre = HashMap<String, Int>()
        for (item in allItems) {
            countsByGenre[item.genreId] = (countsByGenre[item.genreId] ?: 0) + 1
        }

        val favCount = sectionFavorites().size
        val recCount = sectionRecents().size
        val addedCount = minOf(30, allItems.size)

        allCats.clear()
        allCats.add(CatEntry(CAT_ALL, "الكل", allItems.size))
        allCats.add(CatEntry(CAT_FAV, "المفضلة", favCount))
        allCats.add(CatEntry(CAT_RECENT, "آخر ما تم مشاهدته", recCount))
        allCats.add(CatEntry(CAT_ADDED, "أضيف مؤخراً", addedCount))

        for (g in genres) {
            val c = countsByGenre[g.id] ?: 0
            allCats.add(CatEntry(g.id, g.title, c))
        }
        applyCategoryFilter()
    }

    private fun applyCategoryFilter() {
        val q = etCatSearch.text.toString().trim()
        shownCats.clear()
        for (cat in allCats) {
            if (q.isEmpty() || cat.title.contains(q, ignoreCase = true)) {
                shownCats.add(cat)
            }
        }
        catAdapter.notifyDataSetChanged()
    }

    private fun applyItemFilter() {
        val source: List<Channel> = when (selectedCatId) {
            CAT_ALL -> allItems
            CAT_FAV -> sectionFavorites()
            CAT_RECENT -> sectionRecents()
            CAT_ADDED -> recentlyAddedItems()
            else -> allItems.filter { it.genreId == selectedCatId }
        }

        val q = etSearch.text.toString().trim()
        shownItems.clear()
        if (q.isEmpty()) {
            shownItems.addAll(source)
        } else {
            for (item in source) {
                if (item.name.contains(q, ignoreCase = true)) {
                    shownItems.add(item)
                }
            }
        }
        gridAdapter.notifyDataSetChanged()

        if (shownItems.isEmpty() && progressBar.visibility != View.VISIBLE) {
            tvEmpty.text = when (selectedCatId) {
                CAT_FAV -> "لا توجد عناصر في المفضلة بعد — اضغط ☆ على أي عنصر"
                CAT_RECENT -> "لا توجد عناصر مشاهدة حديثاً"
                else -> "لا توجد عناصر متاحة هنا"
            }
            tvEmpty.visibility = View.VISIBLE
        } else {
            tvEmpty.visibility = View.GONE
        }
    }

    private fun onItemClicked(pos: Int) {
        if (pos !in shownItems.indices) return
        val ch = shownItems[pos]
        if (ch.type == ContentType.SERIES) {
            openSeriesDialog(ch)
            return
        }
        prefs.addRecent(Session.serverKey, ch)
        Session.playlist = shownItems.toList()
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
                                type = ContentType.VOD,
                                rating = series.rating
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
                    val idx = shownItems.indexOf(ch)
                    if (idx >= 0) onItemClicked(idx) else launchPlayer(ch)
                }
                .setNegativeButton("إغلاق", null)
                .show()
        }
    }

    private class CategoryAdapter(
        private val items: List<CatEntry>,
        private val isSelected: (CatEntry) -> Boolean,
        private val onSelect: (CatEntry) -> Unit
    ) : RecyclerView.Adapter<CategoryAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val name: TextView = v.findViewById(R.id.tvCatName)
            val count: TextView = v.findViewById(R.id.tvCatCount)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_category, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            val cat = items[pos]
            val selected = isSelected(cat)
            h.name.text = cat.title
            h.count.text = cat.count.toString()
            h.itemView.setBackgroundResource(
                if (selected) R.drawable.bg_cat_selected else R.drawable.bg_cat_normal
            )
            h.name.setTextColor(if (selected) Color.WHITE else Color.parseColor("#E2E8F0"))
            h.count.setTextColor(if (selected) Color.WHITE else Color.parseColor("#94A3B8"))
            h.itemView.setOnClickListener { onSelect(cat) }
        }

        override fun getItemCount(): Int = items.size
    }

    private class GridAdapter(
        private val items: List<Channel>,
        private val isFav: (Channel) -> Boolean,
        private val onClick: (Int) -> Unit,
        private val onToggleFav: (Channel) -> Unit,
        private val onEpg: (Channel) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        companion object {
            private const val TYPE_LIVE = 0
            private const val TYPE_POSTER = 1
        }

        class PosterVH(v: View) : RecyclerView.ViewHolder(v) {
            val poster: ImageView = v.findViewById(R.id.ivPoster)
            val title: TextView = v.findViewById(R.id.tvPosterTitle)
            val rating: TextView = v.findViewById(R.id.tvRating)
            val fav: TextView = v.findViewById(R.id.btnPosterFav)
        }

        class LiveVH(v: View) : RecyclerView.ViewHolder(v) {
            val logo: ImageView = v.findViewById(R.id.ivLiveLogo)
            val name: TextView = v.findViewById(R.id.tvLiveName)
            val epg: TextView = v.findViewById(R.id.btnLiveEpg)
            val fav: TextView = v.findViewById(R.id.btnLiveFav)
        }

        override fun getItemViewType(position: Int): Int {
            return if (items[position].type == ContentType.LIVE) TYPE_LIVE else TYPE_POSTER
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_LIVE) {
                LiveVH(inflater.inflate(R.layout.item_live_card, parent, false))
            } else {
                PosterVH(inflater.inflate(R.layout.item_poster_card, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, pos: Int) {
            val ch = items[pos]
            val fav = isFav(ch)
            if (holder is LiveVH) {
                holder.name.text = ch.name
                if (ch.logo.isNotEmpty()) {
                    holder.logo.load(ch.logo) {
                        crossfade(true)
                        placeholder(R.drawable.ic_channel_placeholder)
                        error(R.drawable.ic_channel_placeholder)
                    }
                } else {
                    holder.logo.setImageResource(R.drawable.ic_channel_placeholder)
                }
                holder.fav.text = if (fav) "★" else "☆"
                holder.fav.setTextColor(Color.parseColor(if (fav) "#FBBF24" else "#CBD5E1"))
                holder.fav.setOnClickListener { onToggleFav(ch) }
                holder.epg.setOnClickListener { onEpg(ch) }
                holder.itemView.setOnClickListener { onClick(pos) }
            } else if (holder is PosterVH) {
                holder.title.text = ch.name
                if (ch.logo.isNotEmpty()) {
                    holder.poster.load(ch.logo) {
                        crossfade(true)
                        placeholder(R.drawable.ic_channel_placeholder)
                        error(R.drawable.ic_channel_placeholder)
                    }
                } else {
                    holder.poster.setImageResource(R.drawable.ic_channel_placeholder)
                }
                if (ch.rating.isNotEmpty()) {
                    holder.rating.text = ch.rating
                    holder.rating.visibility = View.VISIBLE
                } else {
                    holder.rating.visibility = View.GONE
                }
                holder.fav.text = if (fav) "★" else "☆"
                holder.fav.setTextColor(Color.parseColor(if (fav) "#FBBF24" else "#CBD5E1"))
                holder.fav.setOnClickListener { onToggleFav(ch) }
                holder.itemView.setOnClickListener { onClick(pos) }
            }
        }

        override fun getItemCount(): Int = items.size
    }
}
