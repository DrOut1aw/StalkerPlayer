package com.example.stalkerplayer

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.Locale
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private data class Attempt(
        val mimeType: String?,
        val useMagHeaders: Boolean,
        val refreshLink: Boolean,
        val swapExtension: Boolean,
        val useDirectCmd: Boolean = false
    )

    private var player: ExoPlayer? = null
    private var loadJob: Job? = null
    private var attemptJob: Job? = null
    private var endedRetries: Int = 0
    private lateinit var playerView: PlayerView
    private lateinit var topBar: LinearLayout
    private lateinit var loadingBox: LinearLayout
    private lateinit var tvLoading: TextView
    private lateinit var errorBox: LinearLayout
    private lateinit var tvError: TextView
    private lateinit var btnResize: TextView

    private lateinit var client: IptvClient
    private lateinit var channelCmd: String
    private var channelId: String = ""
    private var channelName: String = ""
    private var lastResolvedUrl: String = ""
    private var hasError: Boolean = false
    private var attemptIndex: Int = 0
    private var attempts: List<Attempt> = emptyList()

    private val resizeModes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT to "احتواء",
        AspectRatioFrameLayout.RESIZE_MODE_FILL to "ملء",
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "تكبير"
    )
    private var resizeIdx = 0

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
        channelCmd = cmd
        channelId = intent.getStringExtra("id") ?: ""
        channelName = intent.getStringExtra("name") ?: ""

        setContentView(R.layout.activity_player)

        playerView = findViewById(R.id.playerView)
        topBar = findViewById(R.id.topBar)
        loadingBox = findViewById(R.id.loadingBox)
        tvLoading = findViewById(R.id.tvLoading)
        errorBox = findViewById(R.id.errorBox)
        tvError = findViewById(R.id.tvError)
        btnResize = findViewById(R.id.btnResize)

        findViewById<TextView>(R.id.tvTitle).text = channelName
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnExternalTop).setOnClickListener { openExternalPlayer() }
        findViewById<Button>(R.id.btnExternalError).setOnClickListener { openExternalPlayer() }
        findViewById<Button>(R.id.btnRetry).setOnClickListener { startPlaybackFlow(forceRefresh = true) }

        btnResize.setOnClickListener {
            resizeIdx = (resizeIdx + 1) % resizeModes.size
            val (mode, label) = resizeModes[resizeIdx]
            playerView.resizeMode = mode
            btnResize.text = label
            Toast.makeText(this, "المقاس: $label", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnRotate).setOnClickListener {
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }

        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                if (!hasError) {
                    topBar.visibility = visibility
                }
            }
        )

        startPlaybackFlow(forceRefresh = false)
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
        if (hasFocus) hideSystemBars()
    }

    private fun startPlaybackFlow(forceRefresh: Boolean) {
        loadJob?.cancel()
        attemptJob?.cancel()
        releasePlayer()
        hasError = false
        endedRetries = 0
        playerView.useController = true
        errorBox.visibility = View.GONE
        loadingBox.visibility = View.VISIBLE
        topBar.visibility = View.VISIBLE
        tvLoading.text = "جارٍ تجهيز رابط القناة..."

        loadJob = lifecycleScope.launch {
            try {
                val resolved = withContext(Dispatchers.IO) {
                    client.resolve(channelCmd, channelId, forceRefresh = forceRefresh)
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
                // 1. المحاولة الأساسية (m3u8 أو ts حسب السيرفر)
                Attempt(mimeType = primaryMime, useMagHeaders = true, refreshLink = false, swapExtension = false),
                // 2. تبديل الامتداد (.m3u8 <-> .ts)
                Attempt(mimeType = flippedMime, useMagHeaders = true, refreshLink = false, swapExtension = true),
                // 3. تجربة User-Agent بديل على الرابط الأساسي
                Attempt(mimeType = primaryMime, useMagHeaders = false, refreshLink = false, swapExtension = false),
                // 4. تجربة User-Agent بديل مع تبديل الامتداد
                Attempt(mimeType = flippedMime, useMagHeaders = false, refreshLink = false, swapExtension = true)
            )
        }
        val list = mutableListOf(
            // 1. المحاولة الأساسية ببيانات MAG وبالتعرف التلقائي
            Attempt(mimeType = primaryMime, useMagHeaders = true, refreshLink = false, swapExtension = false),
            // 2. تبديل نوع البث (HLS <-> TS) لعلاج الروابط التي تعيد التوجيه أو بدون امتداد
            Attempt(mimeType = flippedMime, useMagHeaders = true, refreshLink = false, swapExtension = false),
            // 3. تجديد رابط البث واستخدام User-Agent الخاص بـ VLC
            Attempt(mimeType = primaryMime, useMagHeaders = false, refreshLink = true, swapExtension = false),
            // 4. تبديل extension=ts <-> extension=m3u8 مع VLC User-Agent
            Attempt(mimeType = MimeTypes.APPLICATION_M3U8, useMagHeaders = false, refreshLink = false, swapExtension = true)
        )
        val direct = client.directUrlIfAvailable(channelCmd)
        if (direct.isNotEmpty() && direct != url) {
            list.add(
                Attempt(
                    mimeType = detectMimeType(direct),
                    useMagHeaders = true,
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
                    attempt.useDirectCmd -> {
                        client.directUrlIfAvailable(channelCmd).ifEmpty { baseUrl }
                    }
                    attempt.refreshLink -> {
                        withContext(Dispatchers.IO) {
                            client.resolve(channelCmd, channelId, forceRefresh = true)
                        }.also { lastResolvedUrl = it }
                    }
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

            playUrl(finalUrl, finalMime, attempt.useMagHeaders)
        }
    }

    private fun playUrl(url: String, mimeType: String?, useMagHeaders: Boolean) {
        releasePlayer()

        val ua = if (useMagHeaders) client.primaryUserAgent else client.fallbackUserAgent
        val dataSourceFactory = OkHttpDataSource.Factory(streamHttpClient)
            .setUserAgent(ua)
            .setDefaultRequestProperties(client.streamHeaders(useMagHeaders))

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
                    }
                    Player.STATE_IDLE -> {
                        // لا نخفي رسالة الخطأ أبداً عند IDLE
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
        topBar.visibility = View.VISIBLE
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
                putExtra("title", channelName)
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
        player?.pause()
    }

    override fun onDestroy() {
        loadJob?.cancel()
        attemptJob?.cancel()
        releasePlayer()
        super.onDestroy()
    }
}
