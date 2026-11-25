package com.tvbrowser.player

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.tvbrowser.ui.FullscreenPlayerOverlayView
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Hardware SurfaceView + Media3 ExoPlayer fullscreen player for Android TV.
 * Bypasses WebView JS/hls.js demuxing and frame-by-frame compositor copies.
 */
@OptIn(UnstableApi::class)
class NativeVideoPlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val surfaceView = SurfaceView(context)
    private val bufferingIndicator = ProgressBar(context).apply {
        isIndeterminate = true
        visibility = View.GONE
    }
    private val osdOverlay = FullscreenPlayerOverlayView(context)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var currentTitle: String? = null
    private var videoWidth: Int = 0
    private var videoHeight: Int = 0
    private var onExitCallback: ((Double) -> Unit)? = null
    private var onErrorCallback: ((Throwable) -> Unit)? = null

    private val pollRunnable = object : Runnable {
        override fun run() {
            val activePlayer = player ?: return
            if (!osdOverlay.isOsdVisible()) return
            syncOsdState(activePlayer)
            mainHandler.postDelayed(this, OSD_POLL_INTERVAL_MS)
        }
    }

    private val showBufferingRunnable = Runnable {
        val activePlayer = player ?: return@Runnable
        if (activePlayer.playbackState == Player.STATE_BUFFERING && activePlayer.playWhenReady) {
            bufferingIndicator.visibility = View.VISIBLE
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true

        addView(
            surfaceView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
        )
        addView(
            bufferingIndicator,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )
        addView(
            osdOverlay,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                updateSurfaceAspectRatio()
            }
        }

        osdOverlay.listener = object : FullscreenPlayerOverlayView.Listener {
            override fun onPlayPause() {
                togglePlayPause()
            }

            override fun onSeekBy(deltaSeconds: Int) {
                seekBy(deltaSeconds)
            }

            override fun onSeekTo(positionSeconds: Double) {
                val activePlayer = player ?: return
                val targetMs = (positionSeconds * 1000.0).toLong().coerceAtLeast(0L)
                activePlayer.seekTo(targetMs)
                syncOsdState(activePlayer)
            }

            override fun onCycleSpeed() {
                val activePlayer = player ?: return
                val currentSpeed = activePlayer.playbackParameters.speed
                val nextIndex = (SPEED_OPTIONS.indexOfFirst { kotlin.math.abs(it - currentSpeed) < 0.05f } + 1) %
                    SPEED_OPTIONS.size
                activePlayer.setPlaybackSpeed(SPEED_OPTIONS[nextIndex])
                syncOsdState(activePlayer)
            }

            override fun onExitFullscreen() {
                requestExit()
            }
        }
    }

    fun play(
        url: String,
        headers: Map<String, String> = emptyMap(),
        title: String? = null,
        startPositionSec: Double = 0.0,
        onExit: (lastPositionSec: Double) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        releasePlayerInternal()
        currentTitle = title?.takeIf { it.isNotBlank() }
        osdOverlay.setTitle(currentTitle)
        onExitCallback = onExit
        onErrorCallback = onError
        videoWidth = 0
        videoHeight = 0
        bufferingIndicator.visibility = View.VISIBLE

        val filteredHeaders = LinkedHashMap<String, String>()
        var userAgent: String? = null
        headers.forEach { (key, value) ->
            if (value.isNotBlank()) {
                if (key.equals("User-Agent", ignoreCase = true)) {
                    userAgent = value
                } else {
                    filteredHeaders[key] = value
                }
            }
        }

        val httpFactory = OkHttpDataSource.Factory(streamHttpClient)
        if (!userAgent.isNullOrBlank()) {
            httpFactory.setUserAgent(userAgent)
        }
        if (filteredHeaders.isNotEmpty()) {
            httpFactory.setDefaultRequestProperties(filteredHeaders)
        }

        val trackSelector = DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setMaxVideoSize(MAX_VIDEO_WIDTH, MAX_VIDEO_HEIGHT)
            )
        }

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            )
            .setTargetBufferBytes(TARGET_BUFFER_BYTES)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val exoPlayerBuilder = ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setHandleAudioBecomingNoisy(true)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WAKE_LOCK) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            exoPlayerBuilder.setWakeMode(C.WAKE_MODE_NETWORK)
        }
        val exoPlayer = exoPlayerBuilder.build()

        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .setUsage(C.USAGE_MEDIA)
            .build()
        exoPlayer.setAudioAttributes(audioAttributes, true)
        exoPlayer.setVideoSurfaceView(surfaceView)

        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                mainHandler.removeCallbacks(showBufferingRunnable)
                if (playbackState == Player.STATE_BUFFERING && exoPlayer.playWhenReady) {
                    mainHandler.postDelayed(showBufferingRunnable, BUFFERING_INDICATOR_DELAY_MS)
                } else {
                    bufferingIndicator.visibility = View.GONE
                }
                if (osdOverlay.isOsdVisible()) {
                    syncOsdState(exoPlayer)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (osdOverlay.isOsdVisible()) {
                    syncOsdState(exoPlayer)
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = videoSize.width
                    videoHeight = videoSize.height
                    updateSurfaceAspectRatio()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "ExoPlayer error (${error.errorCodeName}): ${error.message}", error)
                bufferingIndicator.visibility = View.GONE
                val callback = onErrorCallback
                releasePlayerInternal()
                callback?.invoke(error)
            }
        })

        val isHls = url.contains(".m3u8", ignoreCase = true)
        val mediaItem = MediaItem.Builder().apply {
            setUri(url)
            if (isHls) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()

        val mediaSource = if (isHls) {
            HlsMediaSource.Factory(httpFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(httpFactory).createMediaSource(mediaItem)
        }

        val startMs = (startPositionSec * 1000.0).toLong().coerceAtLeast(0L)
        exoPlayer.setMediaSource(mediaSource, startMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        player = exoPlayer

        showOsd(requestFocus = false)
    }

    fun isPlayingActive(): Boolean = player != null

    fun releasePlayer(): Double {
        val lastPosSec = currentPositionSeconds()
        releasePlayerInternal()
        return lastPosSec
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (player == null) return false
        if (event.action != KeyEvent.ACTION_DOWN) return false

        val keyCode = event.keyCode
        if (osdOverlay.isOsdVisible()) {
            return when (keyCode) {
                KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_ESCAPE,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_INFO -> {
                    hideOsd()
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    togglePlayPause()
                    showOsd(requestFocus = false)
                    true
                }
                else -> false
            }
        }

        return when (keyCode) {
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_ESCAPE -> {
                requestExit()
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_INFO -> {
                showOsd(requestFocus = true)
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                seekBy(-10)
                showOsd(requestFocus = false)
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                seekBy(10)
                showOsd(requestFocus = false)
                true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                togglePlayPause()
                showOsd(requestFocus = false)
                true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                seekBy(30)
                showOsd(requestFocus = false)
                true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                seekBy(-30)
                showOsd(requestFocus = false)
                true
            }
            else -> false
        }
    }

    private fun togglePlayPause() {
        val activePlayer = player ?: return
        activePlayer.playWhenReady = !activePlayer.playWhenReady
        syncOsdState(activePlayer)
    }

    private fun seekBy(deltaSeconds: Int) {
        val activePlayer = player ?: return
        val durationMs = activePlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L }
        val rawTarget = (activePlayer.currentPosition + deltaSeconds * 1000L).coerceAtLeast(0L)
        val clamped = if (durationMs != null) rawTarget.coerceAtMost(durationMs) else rawTarget
        activePlayer.seekTo(clamped)
        syncOsdState(activePlayer)
    }

    private fun showOsd(requestFocus: Boolean) {
        player?.let(::syncOsdState)
        osdOverlay.show(requestFocus = requestFocus, autoHide = true)
        startOsdPolling()
    }

    private fun hideOsd() {
        stopOsdPolling()
        osdOverlay.hide()
        requestFocus()
    }

    private fun syncOsdState(activePlayer: ExoPlayer) {
        val currentSec = activePlayer.currentPosition.coerceAtLeast(0L) / 1000.0
        val durationSec = activePlayer.duration
            .takeIf { it != C.TIME_UNSET && it > 0L }
            ?.let { it / 1000.0 }
            ?: 0.0
        val bufferedSec = activePlayer.bufferedPosition.coerceAtLeast(0L) / 1000.0
        val paused = !activePlayer.playWhenReady
        val speed = activePlayer.playbackParameters.speed.toDouble()
        osdOverlay.updateState(currentSec, durationSec, bufferedSec, paused, speed)
    }

    private fun startOsdPolling() {
        stopOsdPolling()
        mainHandler.postDelayed(pollRunnable, OSD_POLL_INTERVAL_MS)
    }

    private fun stopOsdPolling() {
        mainHandler.removeCallbacks(pollRunnable)
    }

    private fun currentPositionSeconds(): Double {
        val activePlayer = player ?: return 0.0
        return activePlayer.currentPosition.coerceAtLeast(0L) / 1000.0
    }

    private fun requestExit() {
        val lastPos = currentPositionSeconds()
        val callback = onExitCallback
        releasePlayerInternal()
        callback?.invoke(lastPos)
    }

    private fun releasePlayerInternal() {
        stopOsdPolling()
        mainHandler.removeCallbacks(showBufferingRunnable)
        osdOverlay.hide()
        bufferingIndicator.visibility = View.GONE
        onExitCallback = null
        onErrorCallback = null
        player?.let { activePlayer ->
            activePlayer.clearVideoSurfaceView(surfaceView)
            activePlayer.release()
        }
        player = null
    }

    private fun updateSurfaceAspectRatio() {
        val containerW = width
        val containerH = height
        if (containerW <= 0 || containerH <= 0 || videoWidth <= 0 || videoHeight <= 0) {
            return
        }
        val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
        val containerAspect = containerW.toFloat() / containerH.toFloat()
        val (targetW, targetH) = if (videoAspect > containerAspect) {
            containerW to (containerW / videoAspect).toInt().coerceAtLeast(1)
        } else {
            (containerH * videoAspect).toInt().coerceAtLeast(1) to containerH
        }
        val params = surfaceView.layoutParams as? LayoutParams ?: LayoutParams(targetW, targetH, Gravity.CENTER)
        if (params.width != targetW || params.height != targetH) {
            params.width = targetW
            params.height = targetH
            params.gravity = Gravity.CENTER
            surfaceView.layoutParams = params
        }
    }

    override fun onDetachedFromWindow() {
        releasePlayerInternal()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val TAG = "NativeVideoPlayer"
        private const val OSD_POLL_INTERVAL_MS = 500L
        private const val BUFFERING_INDICATOR_DELAY_MS = 400L
        private const val MIN_BUFFER_MS = 10_000
        private const val MAX_BUFFER_MS = 20_000
        private const val BUFFER_FOR_PLAYBACK_MS = 2_500
        private const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 5_000
        private const val TARGET_BUFFER_BYTES = 12 * 1024 * 1024
        private const val MAX_VIDEO_WIDTH = 1920
        private const val MAX_VIDEO_HEIGHT = 1080
        private val SPEED_OPTIONS = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f)

        private val streamHttpClient: OkHttpClient by lazy { buildStreamHttpClient() }

        private fun buildStreamHttpClient(): OkHttpClient {
            val builder = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)

            // Scoped solely to media stream playback so older Android TVs (e.g. Android 11)
            // do not fail CertPathValidatorException on valid CDN root/intermediate CAs.
            runCatching {
                val trustAllManager = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
                val sslContext = SSLContext.getInstance("TLS")
                sslContext.init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
                builder.sslSocketFactory(sslContext.socketFactory, trustAllManager)
                builder.hostnameVerifier { _, _ -> true }
            }
            return builder.build()
        }
    }
}
