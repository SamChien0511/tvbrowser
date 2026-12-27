package com.tvbrowser.player

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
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
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import com.tvbrowser.ui.FullscreenPlayerOverlayView
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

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
    private val bufferingIndicator = TextView(context).apply {
        val density = resources.displayMetrics.density
        text = "緩衝載入中..."
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setPadding((20 * density).toInt(), (10 * density).toInt(), (20 * density).toInt(), (10 * density).toInt())
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#CC0F172A"))
            cornerRadius = 12f * density
        }
        visibility = View.GONE
    }
    private val osdOverlay = FullscreenPlayerOverlayView(context)

    enum class DecoderMode {
        HARDWARE,
        SOFTWARE
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var decoderFallbackDialog: AlertDialog? = null
    private var currentTitle: String? = null
    private var currentUrl: String? = null
    private var currentHeaders: Map<String, String> = emptyMap()
    private var decoderMode: DecoderMode = DecoderMode.HARDWARE
    private var hasRetriedSoftwareFallback: Boolean = false
    private var videoWidth: Int = 0
    private var videoHeight: Int = 0
    private var onExitCallback: ((Double) -> Unit)? = null
    private var onErrorCallback: ((Throwable) -> Unit)? = null
    private var onDecoderModeChangedCallback: ((Boolean) -> Unit)? = null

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

            override fun onToggleDecoderMode() {
                toggleDecoderMode()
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
        useSoftwareDecoder: Boolean = false,
        onDecoderModeChanged: ((isSoftware: Boolean) -> Unit)? = null,
        onExit: (lastPositionSec: Double) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        currentUrl = url
        currentHeaders = headers
        currentTitle = title?.takeIf { it.isNotBlank() }
        decoderMode = if (useSoftwareDecoder) DecoderMode.SOFTWARE else DecoderMode.HARDWARE
        onDecoderModeChangedCallback = onDecoderModeChanged
        onExitCallback = onExit
        onErrorCallback = onError
        hasRetriedSoftwareFallback = false
        startPlaybackInternal(
            url = url,
            headers = headers,
            title = currentTitle,
            startPositionSec = startPositionSec
        )
    }

    private fun startPlaybackInternal(
        url: String,
        headers: Map<String, String>,
        title: String?,
        startPositionSec: Double
    ) {
        releasePlayerInternal(clearCallbacks = false)
        osdOverlay.setTitle(title)
        osdOverlay.setDecoderMode(decoderMode == DecoderMode.SOFTWARE)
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

        val trackSelector = DefaultTrackSelector(context)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            )
            .setBackBuffer(BACK_BUFFER_MS, false)
            .setTargetBufferBytes(TARGET_BUFFER_BYTES)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(buildMediaCodecSelector(decoderMode))

        val exoPlayerBuilder = ExoPlayer.Builder(context, renderersFactory)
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
                Log.e(TAG, "ExoPlayer error (${error.errorCode}/${error.errorCodeName}) mode=$decoderMode: ${error.message}", error)
                if (!hasRetriedSoftwareFallback &&
                    decoderMode == DecoderMode.HARDWARE &&
                    DecoderPreferenceHelper.shouldFallbackToSoftware(error.errorCode) &&
                    !currentUrl.isNullOrBlank()
                ) {
                    hasRetriedSoftwareFallback = true
                    val resumePos = currentPositionSeconds()
                    val urlToRetry = currentUrl!!
                    val headersToRetry = currentHeaders
                    val titleToRetry = currentTitle
                    releasePlayerInternal(clearCallbacks = false)
                    promptSwitchToSoftwareDecoder(
                        error = error,
                        url = urlToRetry,
                        headers = headersToRetry,
                        title = titleToRetry,
                        resumePosSec = resumePos
                    )
                    return
                }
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

        val loadErrorPolicy = DefaultLoadErrorHandlingPolicy(MAX_LOAD_RETRY_COUNT)
        val mediaSource = if (isHls) {
            HlsMediaSource.Factory(httpFactory)
                .setAllowChunklessPreparation(false)
                .setLoadErrorHandlingPolicy(loadErrorPolicy)
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(httpFactory)
                .setLoadErrorHandlingPolicy(loadErrorPolicy)
                .createMediaSource(mediaItem)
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

    private fun toggleDecoderMode() {
        val urlToReload = currentUrl ?: return
        val resumePos = currentPositionSeconds()
        decoderMode = if (decoderMode == DecoderMode.HARDWARE) {
            DecoderMode.SOFTWARE
        } else {
            DecoderMode.HARDWARE
        }
        hasRetriedSoftwareFallback = (decoderMode == DecoderMode.SOFTWARE)
        onDecoderModeChangedCallback?.invoke(decoderMode == DecoderMode.SOFTWARE)
        val label = if (decoderMode == DecoderMode.SOFTWARE) "已切換為軟解模式" else "已切換為硬解模式"
        Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
        startPlaybackInternal(
            url = urlToReload,
            headers = currentHeaders,
            title = currentTitle,
            startPositionSec = resumePos
        )
    }

    private fun buildMediaCodecSelector(mode: DecoderMode): MediaCodecSelector {
        if (mode == DecoderMode.HARDWARE) {
            return MediaCodecSelector.DEFAULT
        }
        return MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val all = MediaCodecUtil.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder
            )
            if (!MimeTypes.isVideo(mimeType)) {
                all
            } else {
                val (software, other) = all.partition { isSoftwareCodecInfo(it) }
                software + other
            }
        }
    }

    private fun isSoftwareCodecInfo(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.softwareOnly) {
            return true
        }
        return DecoderPreferenceHelper.isSoftwareCodecName(info.name)
    }

    private fun promptSwitchToSoftwareDecoder(
        error: PlaybackException,
        url: String,
        headers: Map<String, String>,
        title: String?,
        resumePosSec: Double
    ) {
        decoderFallbackDialog?.dismiss()
        val dialog = AlertDialog.Builder(context)
            .setTitle("硬體解碼失敗 (${error.errorCode})")
            .setMessage("目前裝置的硬體解碼器無法播放此串流，是否切換為「軟解模式」重試？\n（切換後會記住此設定，之後也可從工具列改回硬解）")
            .setPositiveButton("切換軟解重試") { _, _ ->
                decoderFallbackDialog = null
                decoderMode = DecoderMode.SOFTWARE
                onDecoderModeChangedCallback?.invoke(true)
                currentUrl = url
                currentHeaders = headers
                currentTitle = title
                startPlaybackInternal(
                    url = url,
                    headers = headers,
                    title = title,
                    startPositionSec = resumePosSec
                )
            }
            .setNegativeButton("取消返回") { _, _ ->
                decoderFallbackDialog = null
                val callback = onErrorCallback
                releasePlayerInternal()
                callback?.invoke(error)
            }
            .setOnCancelListener {
                decoderFallbackDialog = null
                val callback = onErrorCallback
                releasePlayerInternal()
                callback?.invoke(error)
            }
            .create()
        decoderFallbackDialog = dialog
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun releasePlayerInternal(clearCallbacks: Boolean = true) {
        stopOsdPolling()
        mainHandler.removeCallbacks(showBufferingRunnable)
        decoderFallbackDialog?.dismiss()
        decoderFallbackDialog = null
        osdOverlay.hide()
        bufferingIndicator.visibility = View.GONE
        if (clearCallbacks) {
            onExitCallback = null
            onErrorCallback = null
            onDecoderModeChangedCallback = null
            currentUrl = null
            currentHeaders = emptyMap()
        }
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
        private const val BUFFERING_INDICATOR_DELAY_MS = 800L
        private const val MIN_BUFFER_MS = 8_000
        private const val MAX_BUFFER_MS = 20_000
        private const val BUFFER_FOR_PLAYBACK_MS = 1_500
        private const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 3_500
        private const val BACK_BUFFER_MS = 5_000
        private const val TARGET_BUFFER_BYTES = 16 * 1024 * 1024
        private const val MAX_LOAD_RETRY_COUNT = 5
        private val SPEED_OPTIONS = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f)

        private val streamHttpClient: OkHttpClient by lazy { buildStreamHttpClient() }

        private fun buildStreamHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .connectionPool(ConnectionPool(5, 30, TimeUnit.SECONDS))
                .retryOnConnectionFailure(true)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }
    }
}

object DecoderPreferenceHelper {
    fun isSoftwareCodecName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val lower = name.lowercase()
        return lower.startsWith("omx.google.") ||
            lower.startsWith("c2.android.") ||
            lower.contains(".sw.") ||
            lower.contains("ffmpeg")
    }

    fun shouldFallbackToSoftware(errorCode: Int): Boolean {
        return errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED
    }
}
