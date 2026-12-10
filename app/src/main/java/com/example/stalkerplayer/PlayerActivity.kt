package com.example.stalkerplayer

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var msg: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val client = Session.client ?: run {
            finish()
            return
        }
        val cmd = intent.getStringExtra("cmd") ?: run {
            finish()
            return
        }
        title = intent.getStringExtra("name") ?: ""

        playerView = PlayerView(this)
        msg = TextView(this).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            textSize = 16f
        }
        val frame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(
                playerView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                msg,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            )
        }
        setContentView(frame)

        msg.text = "جارٍ التحميل..."
        lifecycleScope.launch {
            try {
                val url = withContext(Dispatchers.IO) { client.resolve(cmd) }

                val dataSource = DefaultHttpDataSource.Factory()
                    .setUserAgent(StalkerClient.UA)
                    .setAllowCrossProtocolRedirects(true)
                    .setDefaultRequestProperties(
                        mapOf("Cookie" to "mac=${client.mac}; stb_lang=en; timezone=GMT")
                    )

                val p = ExoPlayer.Builder(this@PlayerActivity)
                    .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
                    .build()
                player = p
                playerView.player = p

                p.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_BUFFERING) {
                            msg.text = "تخزين مؤقت..."
                            msg.visibility = View.VISIBLE
                        } else {
                            msg.visibility = View.GONE
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        msg.text = "تعذر التشغيل: ${error.errorCodeName}"
                        msg.visibility = View.VISIBLE
                    }
                })

                p.setMediaItem(MediaItem.fromUri(url))
                p.prepare()
                p.playWhenReady = true
            } catch (e: Exception) {
                msg.text = "خطأ: ${e.message}"
            }
        }
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
