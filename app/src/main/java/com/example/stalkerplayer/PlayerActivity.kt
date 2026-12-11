package com.example.stalkerplayer

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private data class Attempt(
        val mimeType: String?,
        val usePrimaryHeaders: Boolean,
        val refreshLink: Boolean,
        val swapExtension: Boolean,
        val useDirectCmd: Boolean = false
    )

    private var player: ExoPlayer? = null
    private var loadJob: Job? = null
    private var attemptJob: Job? = null
    private var epgJob: Job? = null
    private var endedRetries: Int = 0

    private lateinit var playerView: PlayerView
    private lateinit var topBar: LinearLayout
    private lateinit var loadingBox: LinearLayout
    private lateinit var tvLoading: TextView
    private lateinit var errorBox: LinearLayout
    private lateinit var tvError: TextView
    private lateinit var tvTitle: TextView
    private lateinit var tvEpg: TextView
    private lateinit var tvGestureHud: TextView
    private lateinit var btnResize: TextView
    private lateinit var btnFavPlayer: TextView
    private lateinit var btnUnlock: TextView
    private lateinit var btnPip: TextView
    private lateinit var drawerPanel: LinearLayout
    private lateinit var etDrawerSearch: EditText
    private lateinit var rvDrawer: RecyclerView

    private lateinit var client: IptvClient
    private lateinit var prefs: UserPrefsStore
    private lateinit var audioManager: AudioManager
    private val uiHandler = Handler(Looper.getMainLooper())

    private var currentChannel: Channel = Channel("", "", "", "")
    private var lastResolvedUrl: String = ""
    private var hasError: Boolean = false
    private var isLocked: Boolean = false
    private var inPip: Boolean = false
    private var attemptIndex: Int = 0
    private var attempts: List<Attempt> = emptyList()

    private val drawerFiltered = mutableListOf<Pair<Int, Channel>>()
    private lateinit var drawerAdapter: DrawerAdapter

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val resizeModes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT to "احتواء",
        AspectRatioFrameLayout.RESIZE_MODE_FILL to "ملء",
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "تكبير"
    )
    private var resizeIdx = 0

    private val hideHudRunnable = Runnable { tvGestureHud.visibility = View.GONE }
    private val hideUnlockRunnable = Runnable { btnUnlock.visibility = View.GONE }

    private val streamHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        val c = Session.client ?: run {
            finish()
            return
        }
        val cmd = intent.getStringExtra("cmd") ?: run {
            finish()
            return
        }
        client = c
        prefs = UserPrefsStore(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        val cType = runCatching {
            ContentType.valueOf(intent.getStringExtra("type") ?: "LIVE")
        }.getOrDefault(ContentType.LIVE)

        currentChannel = Channel(
            id = intent.getStringExtra("id") ?: "",
            name = intent.getStringExtra("name") ?: "",
            cmd = cmd,
            genreId = "",
            logo = intent.getStringExtra("logo") ?: "",
            type = cType
        )

        setContentView(R.layout.activity_player)

        playerView = findViewById(R.id.playerView)
        topBar = findViewById(R.id.topBar)
        loadingBox = findViewById(R.id.loadingBox)
        tvLoading = findViewById(R.id.tvLoading)
        errorBox = findViewById(R.id.errorBox)
        tvError = findViewById(R.id.tvError)
        tvTitle = findViewById(R.id.tvTitle)
        tvEpg = findViewById(R.id.tvEpg)
        tvGestureHud = findViewById(R.id.tvGestureHud)
        btnResize = findViewById(R.id.btnResize)
        btnFavPlayer = findViewById(R.id.btnFavPlayer)
        btnUnlock = findViewById(R.id.btnUnlock)
        btnPip = findViewById(R.id.btnPip)
        drawerPanel = findViewById(R.id.drawerPanel)
        etDrawerSearch = findViewById(R.id.etDrawerSearch)
        rvDrawer = findViewById(R.id.rvDrawer)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnExternalTop).setOnClickListener { openExternalPlayer() }
        findViewById<Button>(R.id.btnExternalError).setOnClickListener { openExternalPlayer() }
        findViewById<Button>(R.id.btnRetry).setOnClickListener { startPlaybackFlow(forceRefresh = true) }

        // زرار تحديث البث المباشر (لإزالة أي تأخير عن البث الحي)
        findViewById<View>(R.id.btnLiveRefresh).setOnClickListener {
            Toast.makeText(this, "جارٍ تحديث البث المباشر...", Toast.LENGTH_SHORT).show()
            startPlaybackFlow(forceRefresh = true)
        }

        // المفضلة من داخل المشغل
        btnFavPlayer.setOnClickListener {
            val added = prefs.toggleFavorite(Session.serverKey, currentChannel)
            updateFavIcon()
            Toast.makeText(
                this,
                if (added) "أُضيفت للمفضلة ★" else "أُزيلت من المفضلة",
                Toast.LENGTH_SHORT
            ).show()
        }

        // القناة السابقة والتالية
        findViewById<View>(R.id.btnPrevChannel).setOnClickListener { switchChannel(-1) }
        findViewById<View>(R.id.btnNextChannel).setOnClickListener { switchChannel(+1) }

        // القائمة الجانبية للقنوات
        findViewById<View>(R.id.btnDrawer).setOnClickListener { toggleDrawer(true) }
        findViewById<View>(R.id.btnCloseDrawer).setOnClickListener { toggleDrawer(false) }

        // اختيار الجودة والصوت والترجمة
        findViewById<View>(R.id.btnTracks).setOnClickListener { showTrackSelectionMenu() }

        // مقاس الشاشة
        btnResize.setOnClickListener {
            resizeIdx = (resizeIdx + 1) % resizeModes.size
            val (mode, label) = resizeModes[resizeIdx]
            playerView.resizeMode = mode
            btnResize.text = label
            showHud("المقاس: $label")
        }

        // تدوير الشاشة
        findViewById<View>(R.id.btnRotate).setOnClickListener {
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }

        // وضع صورة داخل صورة (PiP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            btnPip.setOnClickListener { enterPipMode() }
        } else {
            btnPip.visibility = View.GONE
        }

        // قفل وفك قفل الشاشة
        findViewById<View>(R.id.btnLock).setOnClickListener { setScreenLocked(true) }
        btnUnlock.setOnClickListener { setScreenLocked(false) }

        setupDrawer()
        setupTouchGestures()
        registerNetworkMonitor()

        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                if (!hasError && !isLocked && !inPip && drawerPanel.visibility != View.VISIBLE) {
                    topBar.visibility = visibility
                }
            }
        )

        bindChannelHeader()
        startPlaybackFlow(forceRefresh = false)
    }

    private fun setupDrawer() {
        drawerAdapter = DrawerAdapter(drawerFiltered) { realIdx, ch ->
            toggleDrawer(false)
            Session.playlistIndex = realIdx
            playChannel(ch)
        }
        rvDrawer.layoutManager = LinearLayoutManager(this)
        rvDrawer.adapter = drawerAdapter
        etDrawerSearch.doAfterTextChanged { filterDrawer() }
        filterDrawer()
    }

    private fun filterDrawer() {
        val q = etDrawerSearch.text.toString().trim()
        drawerFiltered.clear()
        val list = Session.playlist
        for (i in list.indices) {
            val ch = list[i]
            if (q.isEmpty() || ch.name.contains(q, ignoreCase = true)) {
                drawerFiltered.add(i to ch)
            }
        }
        drawerAdapter.notifyDataSetChanged()
    }

    private fun toggleDrawer(show: Boolean) {
        if (show) {
            if (Session.playlist.isEmpty()) {
                Toast.makeText(this, "لا توجد قائمة قنوات متاحة", Toast.LENGTH_SHORT).show()
                return
            }
            filterDrawer()
            playerView.hideController()
            topBar.visibility = View.GONE
            drawerPanel.visibility = View.VISIBLE
            val curIdx = Session.playlistIndex
            if (curIdx in Session.playlist.indices) {
                val pos = drawerFiltered.indexOfFirst { it.first == curIdx }
                if (pos >= 0) rvDrawer.scrollToPosition(pos)
            }
        } else {
            drawerPanel.visibility = View.GONE
        }
    }

    private fun switchChannel(delta: Int) {
        val list = Session.playlist
        if (list.isEmpty()) {
            Toast.makeText(this, "لا توجد قنوات أخرى في القائمة", Toast.LENGTH_SHORT).show()
            return
        }
        val cur = if (Session.playlistIndex in list.indices) Session.playlistIndex else 0
        val next = (cur + delta + list.size) % list.size
        Session.playlistIndex = next
        playChannel(list[next])
    }

    private fun playChannel(ch: Channel) {
        currentChannel = ch
        prefs.addRecent(Session.serverKey, ch)
        bindChannelHeader()
        startPlaybackFlow(forceRefresh = false)
    }

    private fun bindChannelHeader() {
        tvTitle.text = currentChannel.name
        tvEpg.visibility = View.GONE
        tvEpg.text = ""
        updateFavIcon()
        loadEpgAsync()
    }

    private fun updateFavIcon() {
        val isFav = prefs.isFavorite(Session.serverKey, currentChannel)
        btnFavPlayer.text = if (isFav) "★" else "☆"
    }

    private fun loadEpgAsync() {
        epgJob?.cancel()
        if (currentChannel.type != ContentType.LIVE || currentChannel.id.isEmpty()) return
        epgJob = lifecycleScope.launch {
            val summary = withContext(Dispatchers.IO) {
                runCatching { client.epg(currentChannel.id).summary() }.getOrDefault("")
            }
            if (summary.isNotEmpty()) {
                tvEpg.text = summary
                tvEpg.visibility = View.VISIBLE
            }
        }
    }

    private fun setScreenLocked(locked: Boolean) {
        isLocked = locked
        if (locked) {
            toggleDrawer(false)
            playerView.hideController()
            playerView.useController = false
            topBar.visibility = View.GONE
            showUnlockTemporarily()
            showHud("تم قفل الشاشة")
        } else {
            uiHandler.removeCallbacks(hideUnlockRunnable)
            btnUnlock.visibility = View.GONE
            playerView.useController = true
            topBar.visibility = View.VISIBLE
            playerView.showController()
            showHud("تم فك القفل")
        }
    }

    private fun showUnlockTemporarily() {
        btnUnlock.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideUnlockRunnable)
        uiHandler.postDelayed(hideUnlockRunnable, 3000)
    }

    private fun showHud(text: String) {
        tvGestureHud.text = text
        tvGestureHud.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideHudRunnable)
        uiHandler.postDelayed(hideHudRunnable, 1100)
    }

    private fun setupTouchGestures() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0f
        var startY = 0f
        var dragging = false
        var adjustVolume = false
        var startVolume = 0
        var maxVolume = 1
        var startBrightness = 0.5f

        val detector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (isLocked || hasError || drawerPanel.visibility == View.VISIBLE) return false
                    val p = player ?: return false
                    if (p.isPlaying) {
                        p.pause()
                        showHud("إيقاف مؤقت")
                    } else {
                        p.play()
                        showHud("تشغيل")
                    }
                    return true
                }
            }
        )

        playerView.setOnTouchListener { v, ev ->
            if (inPip) return@setOnTouchListener false
            if (drawerPanel.visibility == View.VISIBLE) {
                if (ev.action == MotionEvent.ACTION_UP) toggleDrawer(false)
                return@setOnTouchListener true
            }
            if (isLocked) {
                if (ev.action == MotionEvent.ACTION_UP) showUnlockTemporarily()
                return@setOnTouchListener true
            }

            if (detector.onTouchEvent(ev)) {
                return@setOnTouchListener true
            }

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = ev.x
                    startY = ev.y
                    dragging = false
                    adjustVolume = ev.x > v.width / 2f
                    maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val curB = window.attributes.screenBrightness
                    startBrightness = if (curB < 0f) 0.5f else curB
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = startY - ev.y
                    val dx = ev.x - startX
                    if (!dragging && abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.3f) {
                        dragging = true
                    }
                    if (dragging && v.height > 0) {
                        val deltaRatio = dy / (v.height * 0.65f)
                        if (adjustVolume) {
                            val newVol = (startVolume + deltaRatio * maxVolume)
                                .toInt()
                                .coerceIn(0, maxVolume)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0)
                            val pct = (newVol * 100) / maxVolume
                            showHud("الصوت: $pct%")
                        } else {
                            val newB = (startBrightness + deltaRatio).coerceIn(0.05f, 1.0f)
                            val lp = window.attributes
                            lp.screenBrightness = newB
                            window.attributes = lp
                            val pct = (newB * 100).toInt()
                            showHud("السطوع: $pct%")
                        }
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                toggleDrawer(false)
                playerView.hideController()
                topBar.visibility = View.GONE
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            } catch (_: Exception) {
                Toast.makeText(this, "وضع الصورة المصغرة غير مدعوم على هذا الجهاز", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (inPip) {
            toggleDrawer(false)
            playerView.hideController()
            playerView.useController = false
            topBar.visibility = View.GONE
            btnUnlock.visibility = View.GONE
        } else {
            playerView.useController = !isLocked && !hasError
            if (!isLocked && !hasError) topBar.visibility = View.VISIBLE
        }
    }

    private fun showTrackSelectionMenu() {
        val p = player
        if (p == null) {
            Toast.makeText(this, "المشغل غير جاهز بعد", Toast.LENGTH_SHORT).show()
            return
        }
        val options = arrayOf("جودة الفيديو", "لغة / مسار الصوت", "الترجمة (Subtitles)")
        AlertDialog.Builder(this)
            .setTitle("إعدادات البث")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showTracksForType(p, C.TRACK_TYPE_VIDEO, "جودة الفيديو")
                    1 -> showTracksForType(p, C.TRACK_TYPE_AUDIO, "مسار الصوت")
                    2 -> showTracksForType(p, C.TRACK_TYPE_TEXT, "الترجمة")
                }
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showTracksForType(p: ExoPlayer, trackType: Int, title: String) {
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        labels.add("تلقائي (Auto)")
        actions.add {
            p.trackSelectionParameters = p.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(trackType, false)
                .clearOverridesOfType(trackType)
                .build()
            showHud("$title: تلقائي")
        }

        if (trackType == C.TRACK_TYPE_TEXT) {
            labels.add("إيقاف الترجمة (Off)")
            actions.add {
                p.trackSelectionParameters = p.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
                showHud("تم إيقاف الترجمة")
            }
        }

        val groups = p.currentTracks.groups
        for (g in groups) {
            if (g.type != trackType) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val fmt = g.getTrackFormat(i)
                val selectedMark = if (g.isTrackSelected(i)) " ✓" else ""
                val label = when (trackType) {
                    C.TRACK_TYPE_VIDEO -> {
                        val res = if (fmt.height > 0) "${fmt.height}p" else "فيديو ${i + 1}"
                        val br = if (fmt.bitrate > 0) " (${fmt.bitrate / 1000} kbps)" else ""
                        "$res$br$selectedMark"
                    }
                    C.TRACK_TYPE_AUDIO -> {
                        val lang = fmt.language ?: fmt.label ?: "مسار ${i + 1}"
                        val ch = if (fmt.channelCount > 0) " (${fmt.channelCount}ch)" else ""
                        "$lang$ch$selectedMark"
                    }
                    else -> {
                        val lang = fmt.label ?: fmt.language ?: "ترجمة ${i + 1}"
                        "$lang$selectedMark"
                    }
                }
                labels.add(label)
                actions.add {
                    p.trackSelectionParameters = p.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(trackType, false)
                        .clearOverridesOfType(trackType)
                        .addOverride(TrackSelectionOverride(g.mediaTrackGroup, i))
                        .build()
                    showHud("$title: ${label.replace(" ✓", "")}")
                }
            }
        }

        if (labels.size <= 1) {
            Toast.makeText(this, "لا توجد خيارات إضافية متاحة حالياً في هذا البث", Toast.LENGTH_SHORT).show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun registerNetworkMonitor() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            connectivityManager = cm
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    uiHandler.post {
                        if (hasError && !isFinishing) {
                            Toast.makeText(this@PlayerActivity, "عاد الاتصال — جارٍ إعادة تشغيل القناة...", Toast.LENGTH_SHORT).show()
                            startPlaybackFlow(forceRefresh = true)
                        }
                    }
                }
            }
            networkCallback = cb
            cm.registerDefaultNetworkCallback(cb)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (drawerPanel.visibility == View.VISIBLE) {
                    toggleDrawer(false)
                    return true
                }
                if (isLocked) {
                    showUnlockTemporarily()
                    return true
                }
            }
            KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (!isLocked) {
                    switchChannel(+1)
                    return true
                }
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (!isLocked) {
                    switchChannel(-1)
                    return true
                }
            }
            KeyEvent.KEYCODE_MENU -> {
                if (!isLocked) {
                    toggleDrawer(drawerPanel.visibility != View.VISIBLE)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !inPip) hideSystemBars()
    }

    private fun startPlaybackFlow(forceRefresh: Boolean) {
        loadJob?.cancel()
        attemptJob?.cancel()
        releasePlayer()
        hasError = false
        endedRetries = 0
        playerView.useController = !isLocked && !inPip
        errorBox.visibility = View.GONE
        loadingBox.visibility = View.VISIBLE
        if (!isLocked && !inPip && drawerPanel.visibility != View.VISIBLE) {
            topBar.visibility = View.VISIBLE
        }
        tvLoading.text = "جارٍ تجهيز رابط القناة..."

        loadJob = lifecycleScope.launch {
            try {
                val resolved = withContext(Dispatchers.IO) {
                    client.resolve(
                        currentChannel.cmd,
                        currentChannel.id,
                        currentChannel.type,
                        forceRefresh = forceRefresh
                    )
                }
                lastResolvedUrl = resolved
                attempts = buildAttempts(resolved)
                attemptIndex = 0
                runCurrentAttempt(resolved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showFatalError("فشل تجهيز رابط القناة:\n${e.message ?: "خطأ غير معروف"}")
            }
        }
    }

    private fun detectMimeType(url: String): String? {
        val lower = url.lowercase(Locale.ROOT)
        return when {
            lower.contains(".m3u8") ||
                lower.contains("extension=m3u8") ||
                lower.contains("output=m3u8") ||
                lower.contains("type=m3u8") -> MimeTypes.APPLICATION_M3U8
            lower.contains(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    private fun buildAttempts(url: String): List<Attempt> {
        val primaryMime = detectMimeType(url)
        val flippedMime = if (primaryMime == MimeTypes.APPLICATION_M3U8) null else MimeTypes.APPLICATION_M3U8
        if (client is XtreamClient) {
            return listOf(
                Attempt(mimeType = primaryMime, usePrimaryHeaders = true, refreshLink = false, swapExtension = false),
                Attempt(mimeType = flippedMime, usePrimaryHeaders = true, refreshLink = false, swapExtension = true),
                Attempt(mimeType = primaryMime, usePrimaryHeaders = false, refreshLink = false, swapExtension = false),
                Attempt(mimeType = flippedMime, usePrimaryHeaders = false, refreshLink = false, swapExtension = true)
            )
        }
        val list = mutableListOf(
            Attempt(mimeType = primaryMime, usePrimaryHeaders = true, refreshLink = false, swapExtension = false),
            Attempt(mimeType = flippedMime, usePrimaryHeaders = true, refreshLink = false, swapExtension = false),
            Attempt(mimeType = primaryMime, usePrimaryHeaders = false, refreshLink = true, swapExtension = false),
            Attempt(mimeType = MimeTypes.APPLICATION_M3U8, usePrimaryHeaders = false, refreshLink = false, swapExtension = true)
        )
        val direct = client.directUrlIfAvailable(currentChannel.cmd)
        if (direct.isNotEmpty() && direct != url) {
            list.add(
                Attempt(
                    mimeType = detectMimeType(direct),
                    usePrimaryHeaders = true,
                    refreshLink = false,
                    swapExtension = false,
                    useDirectCmd = true
                )
            )
        }
        return list
    }

    private fun swapStreamExtension(url: String): Pair<String, String?> {
        return when {
            url.contains("extension=ts", ignoreCase = true) ->
                Pair(url.replace(Regex("extension=ts", RegexOption.IGNORE_CASE), "extension=m3u8"), MimeTypes.APPLICATION_M3U8)
            url.contains("extension=m3u8", ignoreCase = true) ->
                Pair(url.replace(Regex("extension=m3u8", RegexOption.IGNORE_CASE), "extension=ts"), null)
            url.endsWith(".ts", ignoreCase = true) ->
                Pair(url.dropLast(3) + ".m3u8", MimeTypes.APPLICATION_M3U8)
            url.endsWith(".m3u8", ignoreCase = true) ->
                Pair(url.dropLast(5) + ".ts", null)
            else -> Pair(url, MimeTypes.APPLICATION_M3U8)
        }
    }

    private fun runCurrentAttempt(baseUrl: String) {
        if (attemptIndex >= attempts.size) {
            showFatalError("تعذر تشغيل القناة بعد عدة محاولات.\nجرّب فتحها في مشغل خارجي (مثل VLC أو MX Player).")
            return
        }

        val attempt = attempts[attemptIndex]
        hasError = false
        errorBox.visibility = View.GONE
        loadingBox.visibility = View.VISIBLE
        tvLoading.text = if (attemptIndex == 0) {
            "جارٍ تشغيل القناة..."
        } else {
            "جارٍ المحاولة (${attemptIndex + 1}/${attempts.size})..."
        }

        attemptJob?.cancel()
        attemptJob = lifecycleScope.launch {
            val activeUrl = try {
                when {
                    attempt.useDirectCmd ->
                        client.directUrlIfAvailable(currentChannel.cmd).ifEmpty { baseUrl }
                    attempt.refreshLink ->
                        withContext(Dispatchers.IO) {
                            client.resolve(
                                currentChannel.cmd,
                                currentChannel.id,
                                currentChannel.type,
                                forceRefresh = true
                            )
                        }.also { lastResolvedUrl = it }
                    else -> baseUrl
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                baseUrl
            }

            val (finalUrl, finalMime) = if (attempt.swapExtension) {
                swapStreamExtension(activeUrl)
            } else {
                Pair(activeUrl, attempt.mimeType)
            }
            lastResolvedUrl = finalUrl

            playUrl(finalUrl, finalMime, attempt.usePrimaryHeaders)
        }
    }

    private fun playUrl(url: String, mimeType: String?, usePrimaryHeaders: Boolean) {
        releasePlayer()

        val ua = if (usePrimaryHeaders) client.primaryUserAgent else client.fallbackUserAgent
        val dataSourceFactory = OkHttpDataSource.Factory(streamHttpClient)
            .setUserAgent(ua)
            .setDefaultRequestProperties(client.streamHeaders(usePrimaryHeaders))

        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
            .setTsExtractorTimestampSearchBytes(TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES * 4)

        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 30_000, 1_500, 3_000)
            .build()

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val p = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        player = p
        playerView.player = p

        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (player !== p || hasError) return
                when (state) {
                    Player.STATE_BUFFERING -> {
                        tvLoading.text = "تخزين مؤقت..."
                        loadingBox.visibility = View.VISIBLE
                    }
                    Player.STATE_READY -> {
                        endedRetries = 0
                        loadingBox.visibility = View.GONE
                        errorBox.visibility = View.GONE
                    }
                    Player.STATE_ENDED -> {
                        if (currentChannel.type == ContentType.LIVE) {
                            if (endedRetries < 2) {
                                endedRetries++
                                p.seekToDefaultPosition()
                                p.prepare()
                                p.playWhenReady = true
                            } else {
                                val next = attemptIndex + 1
                                if (next < attempts.size) {
                                    attemptIndex = next
                                    runCurrentAttempt(lastResolvedUrl)
                                } else {
                                    showFatalError("انتهى البث أو القناة غير متوفرة حالياً على السيرفر.")
                                }
                            }
                        } else {
                            // فيلم أو حلقة انتهت: يمكن الانتقال للحلقة التالية تلقائياً لو موجودة
                            loadingBox.visibility = View.GONE
                        }
                    }
                    Player.STATE_IDLE -> {
                        // لا نخفي رسالة الخطأ عند IDLE
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (player !== p) return
                val next = attemptIndex + 1
                if (next < attempts.size) {
                    attemptIndex = next
                    runCurrentAttempt(lastResolvedUrl)
                } else {
                    showFatalError(formatError(error))
                }
            }
        })

        val mediaItemBuilder = MediaItem.Builder().setUri(url)
        if (mimeType != null) {
            mediaItemBuilder.setMimeType(mimeType)
        }
        p.setMediaItem(mediaItemBuilder.build())
        p.prepare()
        p.playWhenReady = true
    }

    private fun formatError(error: PlaybackException): String {
        val cause = error.cause
        val extra = when (cause) {
            is HttpDataSource.InvalidResponseCodeException ->
                "السيرفر رفض الاتصال (HTTP ${cause.responseCode})"
            else -> cause?.localizedMessage ?: error.errorCodeName
        }
        return "تعذر تشغيل القناة\n(${error.errorCodeName})\n$extra\n\nجرّب إعادة المحاولة أو الفتح في مشغل خارجي مثل VLC."
    }

    private fun showFatalError(message: String) {
        hasError = true
        loadingBox.visibility = View.GONE
        playerView.hideController()
        playerView.useController = false
        errorBox.visibility = View.VISIBLE
        if (!inPip) topBar.visibility = View.VISIBLE
        tvError.text = message
    }

    private fun openExternalPlayer() {
        val url = lastResolvedUrl
        if (url.isEmpty()) {
            Toast.makeText(this, "لم يتم تجهيز رابط القناة بعد", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(url), "video/*")
                putExtra("title", currentChannel.name)
            }
            startActivity(Intent.createChooser(intent, "فتح القناة في مشغل خارجي"))
        } catch (_: Exception) {
            Toast.makeText(this, "لا يوجد مشغل فيديو خارجي مثبّت (مثل VLC أو MX Player)", Toast.LENGTH_LONG).show()
        }
    }

    private fun releasePlayer() {
        playerView.player = null
        player?.release()
        player = null
    }

    override fun onStart() {
        super.onStart()
        val p = player
        if (p != null && !hasError) {
            if (p.playbackState == Player.STATE_IDLE) {
                p.prepare()
            }
            p.playWhenReady = true
        }
    }

    override fun onStop() {
        super.onStop()
        // لا نوقف الصوت/الفيديو لو المستخدم فعّل وضع صورة داخل صورة (PiP)
        if (!inPip) {
            player?.pause()
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        runCatching {
            networkCallback?.let { connectivityManager?.unregisterNetworkCallback(it) }
        }
        loadJob?.cancel()
        attemptJob?.cancel()
        epgJob?.cancel()
        releasePlayer()
        super.onDestroy()
    }

    private class DrawerAdapter(
        private val items: List<Pair<Int, Channel>>,
        private val onPick: (Int, Channel) -> Unit
    ) : RecyclerView.Adapter<DrawerAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val idx: TextView = v.findViewById(R.id.tvDrawerIndex)
            val name: TextView = v.findViewById(R.id.tvDrawerName)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_drawer_channel, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            val (realIdx, ch) = items[pos]
            h.idx.text = "${realIdx + 1}"
            h.name.text = ch.name
            h.itemView.setOnClickListener { onPick(realIdx, ch) }
        }

        override fun getItemCount(): Int = items.size
    }
}
