package com.tvbrowser.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.SeekBar
import com.tvbrowser.R
import com.tvbrowser.databinding.ViewFullscreenPlayerOsdBinding
import java.util.Locale

/**
 * Native Android TV fullscreen video OSD overlay with D-pad focusable controls,
 * seek bar, playback speed toggle, and 4-second auto-hide.
 */
class FullscreenPlayerOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    interface Listener {
        fun onPlayPause()
        fun onSeekBy(deltaSeconds: Int)
        fun onSeekTo(positionSeconds: Double)
        fun onCycleSpeed()
        fun onToggleDecoderMode() {}
        fun onExitFullscreen()
    }

    private val binding: ViewFullscreenPlayerOsdBinding =
        ViewFullscreenPlayerOsdBinding.inflate(LayoutInflater.from(context), this, true)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var autoHideEnabled: Boolean = true
    private var durationSeconds: Double = 0.0
    private var isScrubbing: Boolean = false
    private var lastPaused: Boolean? = null

    private val autoHideRunnable = Runnable {
        if (autoHideEnabled && isOsdVisible()) {
            hide()
        }
    }

    var listener: Listener? = null

    private val focusButtons: List<View> by lazy {
        listOf(
            binding.btnRewind30,
            binding.btnRewind10,
            binding.btnPlayPause,
            binding.btnForward10,
            binding.btnForward30,
            binding.btnSpeed,
            binding.btnDecoderMode,
            binding.btnExitFullscreen
        )
    }

    init {
        visibility = View.GONE
        setupControls()
    }

    private fun setupControls() {
        val focusHighlightListener = OnFocusChangeListener { view, hasFocus ->
            if (hasFocus) {
                resetAutoHideTimer()
                view.animate().scaleX(1.06f).scaleY(1.06f).setDuration(100).start()
            } else {
                view.animate().scaleX(1.0f).scaleY(1.0f).setDuration(100).start()
            }
        }

        focusButtons.forEach { it.onFocusChangeListener = focusHighlightListener }

        binding.btnRewind30.setOnClickListener {
            resetAutoHideTimer()
            listener?.onSeekBy(-30)
        }
        binding.btnRewind10.setOnClickListener {
            resetAutoHideTimer()
            listener?.onSeekBy(-10)
        }
        binding.btnPlayPause.setOnClickListener {
            resetAutoHideTimer()
            listener?.onPlayPause()
        }
        binding.btnForward10.setOnClickListener {
            resetAutoHideTimer()
            listener?.onSeekBy(10)
        }
        binding.btnForward30.setOnClickListener {
            resetAutoHideTimer()
            listener?.onSeekBy(30)
        }
        binding.btnSpeed.setOnClickListener {
            resetAutoHideTimer()
            listener?.onCycleSpeed()
        }
        binding.btnDecoderMode.setOnClickListener {
            resetAutoHideTimer()
            listener?.onToggleDecoderMode()
        }
        binding.btnExitFullscreen.setOnClickListener {
            cancelAutoHideTimer()
            listener?.onExitFullscreen()
        }

        binding.seekBar.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                resetAutoHideTimer()
            }
        }

        binding.seekBar.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        resetAutoHideTimer()
                        listener?.onSeekBy(-10)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        resetAutoHideTimer()
                        listener?.onSeekBy(10)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        resetAutoHideTimer()
                        listener?.onPlayPause()
                        true
                    }
                    else -> false
                }
            } else {
                false
            }
        }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && durationSeconds > 0.0) {
                    val targetSec = (progress.toDouble() / SEEKBAR_MAX) * durationSeconds
                    binding.tvTimeDisplay.text =
                        "${formatTime(targetSec)} / ${formatTime(durationSeconds)}"
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isScrubbing = true
                resetAutoHideTimer()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isScrubbing = false
                resetAutoHideTimer()
                if (seekBar != null && durationSeconds > 0.0) {
                    val targetSec = (seekBar.progress.toDouble() / SEEKBAR_MAX) * durationSeconds
                    listener?.onSeekTo(targetSec)
                }
            }
        })
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isOsdVisible()) {
            resetAutoHideTimer()
        }
        return super.dispatchKeyEvent(event)
    }

    fun setTitle(title: String?) {
        binding.tvVideoTitle.text = title?.takeIf { it.isNotBlank() } ?: "Fullscreen Video"
    }

    fun setDecoderMode(isSoftware: Boolean) {
        binding.btnDecoderMode.text = if (isSoftware) "軟解" else "硬解"
    }

    fun setDecoderToggleVisible(visible: Boolean) {
        binding.btnDecoderMode.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun show(requestFocus: Boolean = true, autoHide: Boolean = true) {
        autoHideEnabled = autoHide
        if (visibility != View.VISIBLE) {
            animate().cancel()
            alpha = 0f
            visibility = View.VISIBLE
            animate()
                .alpha(1f)
                .setDuration(ANIM_DURATION_MS)
                .start()
        }

        if (requestFocus) {
            post { binding.btnPlayPause.requestFocus() }
        }
        resetAutoHideTimer()
    }

    fun hide() {
        cancelAutoHideTimer()
        if (visibility != View.VISIBLE) return

        animate().cancel()
        animate()
            .alpha(0f)
            .setDuration(ANIM_DURATION_MS)
            .withEndAction {
                if (hasFocus()) {
                    (parent as? View)?.requestFocus()
                }
                visibility = View.GONE
                alpha = 1f
            }
            .start()
    }

    fun isOsdVisible(): Boolean = visibility == View.VISIBLE

    fun updateState(
        currentTimeSec: Double,
        durationSec: Double,
        bufferedSec: Double,
        paused: Boolean,
        playbackRate: Double
    ) {
        val safeCurrent = sanitizeSeconds(currentTimeSec)
        val safeDuration = sanitizeSeconds(durationSec)
        val safeBuffered = sanitizeSeconds(bufferedSec)
        durationSeconds = safeDuration

        if (lastPaused != paused) {
            lastPaused = paused
            binding.tvStatusBadge.text = if (paused) "Paused" else "Playing"
            binding.btnPlayPause.text = if (paused) "Play" else "Pause"
            binding.btnPlayPause.setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (paused) R.drawable.ic_play else R.drawable.ic_pause,
                0,
                0,
                0
            )
        }

        val safeRate = if (playbackRate.isFinite() && playbackRate > 0.0) playbackRate else 1.0
        binding.btnSpeed.text = formatPlaybackRate(safeRate)

        if (!isScrubbing) {
            binding.tvTimeDisplay.text = "${formatTime(safeCurrent)} / ${formatTime(safeDuration)}"
            if (safeDuration > 0.0) {
                val progress = ((safeCurrent / safeDuration) * SEEKBAR_MAX)
                    .toInt()
                    .coerceIn(0, SEEKBAR_MAX)
                val secondary = ((safeBuffered / safeDuration) * SEEKBAR_MAX)
                    .toInt()
                    .coerceIn(0, SEEKBAR_MAX)
                binding.seekBar.progress = progress
                binding.seekBar.secondaryProgress = secondary
            } else {
                binding.seekBar.progress = 0
                binding.seekBar.secondaryProgress = 0
            }
        }
    }

    private fun resetAutoHideTimer() {
        cancelAutoHideTimer()
        if (autoHideEnabled && isOsdVisible()) {
            mainHandler.postDelayed(autoHideRunnable, AUTO_HIDE_DELAY_MS)
        }
    }

    private fun cancelAutoHideTimer() {
        mainHandler.removeCallbacks(autoHideRunnable)
    }

    override fun onDetachedFromWindow() {
        cancelAutoHideTimer()
        animate().cancel()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val AUTO_HIDE_DELAY_MS = 4000L
        private const val ANIM_DURATION_MS = 180L
        private const val SEEKBAR_MAX = 1000

        fun formatTime(seconds: Double): String {
            val totalSec = sanitizeSeconds(seconds).toLong()
            val hours = totalSec / 3600L
            val minutes = (totalSec % 3600L) / 60L
            val secs = totalSec % 60L
            return if (hours > 0L) {
                String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, secs)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, secs)
            }
        }

        private fun sanitizeSeconds(seconds: Double): Double {
            return if (seconds.isFinite() && seconds > 0.0) seconds else 0.0
        }

        private fun formatPlaybackRate(rate: Double): String {
            val formatted = if ((rate * 100).toInt() % 10 == 0) {
                String.format(Locale.US, "%.1fx", rate)
            } else {
                String.format(Locale.US, "%.2fx", rate)
            }
            return formatted
        }
    }
}
