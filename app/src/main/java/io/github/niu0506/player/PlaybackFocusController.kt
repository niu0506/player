package io.github.niu0506.player

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.media3.common.Player

// 自管音频焦点：失焦后保留播放意图，等其他 App 的声音结束后自动续播。

/**
 * 接管音频焦点，保证失焦后无论对方申请的是哪种 focusGain 都能自动续播。
 *
 * - 关闭 ExoPlayer 内置焦点管理后，由本类统一申请/释放焦点；
 * - 失焦时记录中断状态并暂停，用户“想播放”的意图保留在 [interrupted] 里；
 * - 瞬时失焦等系统补发 [AudioManager.AUDIOFOCUS_GAIN]；永久失焦后系统不会再给 GAIN，
 *   交给 watchdog 在对方声音结束后主动拿回；
 * - watchdog 用 [AudioManager.isMusicActive] 判断其他 App 的声音是否已结束，不依赖焦点回调。
 */
@Suppress("TooManyFunctions")
internal class PlaybackFocusController(
    context: Context,
    private val player: Player,
) {
    private companion object {
        const val WATCHDOG_INTERVAL_MS = 500L

        // 观察到过对方在放音乐，音乐停掉后等这么久再拿回焦点（避开短暂缓冲间隙）
        const val FORCE_AFTER_AUDIO_STOPS_MS = 1_500L

        // 永久失焦但一直没观察到音乐输出（例如通话类/静音占用焦点），等这么久兜底拿回
        const val FORCE_AFTER_NO_AUDIO_MS = 8_000L
    }

    private val audioManager =
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val handler = Handler(Looper.getMainLooper())

    private val focusAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private var focusRequest: AudioFocusRequest? = null

    private var legacyFocus = false

    private var focusHeld = false

    /** 因失焦暂停、等待恢复；true 表示用户仍希望播放。 */
    private var interrupted = false

    /** 本次中断是否为永久失焦（系统不会再补发 GAIN）。 */
    private var permanentLoss = false

    /** 为压制输出而主动暂停时置 true，避免把这次暂停当成用户暂停。 */
    private var suppressing = false

    private var sawOtherAudio = false

    private var silentSince = 0L

    private var watchdogScheduled = false

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> onFocusGained()
            AudioManager.AUDIOFOCUS_LOSS -> onFocusLost(permanent = true)
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> onFocusLost(permanent = false)
        }
    }

    private val watchdog = object : Runnable {
        override fun run() {
            watchdogScheduled = false
            if (!interrupted) {
                stopWatchdog()
                return
            }
            val state = player.playbackState
            if (state == Player.STATE_IDLE || state == Player.STATE_ENDED) {
                stopAutoResume()
                abandonFocusEntry()
                return
            }
            val now = SystemClock.elapsedRealtime()
            if (audioManager.mode == AudioManager.MODE_NORMAL) {
                if (audioManager.isMusicActive) {
                    sawOtherAudio = true
                    silentSince = 0L
                } else {
                    if (silentSince == 0L) silentSince = now
                    val silentFor = now - silentSince
                    val limit = when {
                        sawOtherAudio -> FORCE_AFTER_AUDIO_STOPS_MS
                        permanentLoss -> FORCE_AFTER_NO_AUDIO_MS
                        else -> Long.MAX_VALUE
                    }
                    if (silentFor >= limit) {
                        if (forceFocusBack()) return
                        silentSince = now
                    }
                }
            } else {
                silentSince = 0L
            }
            watchdogScheduled = true
            handler.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    // ---------- 对服务暴露 ----------

    fun onPlayWhenReadyChanged(playWhenReady: Boolean) {
        if (playWhenReady) {
            // 被中断期间用户又点了播放：按用户意图立刻重新申请焦点
            if (interrupted) stopAutoResume()
            ensureFocus()
        } else if (suppressing) {
            // 我们自己为了压制输出而暂停，保留中断状态等恢复
            suppressing = false
        } else {
            // 用户主动暂停 / 播放结束：放弃焦点，取消自动续播
            stopAutoResume()
            focusHeld = false
            abandonFocusEntry()
        }
    }

    fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_BUFFERING, Player.STATE_READY -> ensureFocus()
            Player.STATE_IDLE, Player.STATE_ENDED -> {
                stopAutoResume()
                focusHeld = false
                abandonFocusEntry()
            }
        }
    }

    fun release() {
        stopAutoResume()
        focusHeld = false
        suppressing = false
        abandonFocusEntry()
    }

    // ---------- 内部状态机 ----------

    private fun ensureFocus() {
        if (!player.playWhenReady) return
        val state = player.playbackState
        if (state != Player.STATE_BUFFERING && state != Player.STATE_READY) return
        if (focusHeld) return

        val result = requestFocus(acceptDelayed = true)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            onFocusGained()
        } else {
            // FAILED 说明请求没进队列，需要 watchdog 兜底重试；DELAYED 会等系统补发 GAIN
            beginInterruption(permanent = result == AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        }
    }

    private fun onFocusLost(permanent: Boolean) {
        focusHeld = false
        if (interrupted) {
            // 中断期间再次失焦：升级为永久失焦即可，不要丢掉等待恢复的状态
            permanentLoss = permanentLoss || permanent
            return
        }
        if (!player.playWhenReady) {
            abandonFocusEntry()
            return
        }
        beginInterruption(permanent)
        // 永久失焦时不要立刻重新申请，否则会与对方来回抢焦点；
        // 等 watchdog 确认对方声音结束（或兜底超时）后再拿回来。
    }

    private fun beginInterruption(permanent: Boolean) {
        if (interrupted) {
            permanentLoss = permanentLoss || permanent
            return
        }
        interrupted = true
        permanentLoss = permanent
        sawOtherAudio = false
        silentSince = 0L
        suppressing = true
        player.playWhenReady = false
        startWatchdog()
    }

    private fun onFocusGained() {
        focusHeld = true
        if (!interrupted) return
        stopAutoResume()
        val state = player.playbackState
        if (state == Player.STATE_READY || state == Player.STATE_BUFFERING) {
            player.play()
        } else {
            abandonFocusEntry()
        }
    }

    private fun forceFocusBack(): Boolean {
        val result = requestFocus(acceptDelayed = false)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            onFocusGained()
            return true
        }
        return false
    }

    private fun stopAutoResume() {
        interrupted = false
        permanentLoss = false
        sawOtherAudio = false
        silentSince = 0L
        suppressing = false
        stopWatchdog()
    }

    // ---------- 焦点申请 ----------

    @SuppressLint("NewApi", "ObsoleteSdkInt")
    private fun requestFocus(acceptDelayed: Boolean): Int {
        abandonFocusEntry()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return requestFocusO(acceptDelayed)
        }
        legacyFocus = true
        @Suppress("DEPRECATION")
        return audioManager.requestAudioFocus(
            focusChangeListener,
            AudioManager.STREAM_MUSIC,
            AudioManager.AUDIOFOCUS_GAIN
        )
    }

    @SuppressLint("NewApi", "ObsoleteSdkInt")
    @RequiresApi(Build.VERSION_CODES.O)
    private fun requestFocusO(acceptDelayed: Boolean): Int {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(focusAttributes)
            .setAcceptsDelayedFocusGain(acceptDelayed)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusChangeListener, handler)
            .build()
        focusRequest = request
        return audioManager.requestAudioFocus(request)
    }

    @SuppressLint("NewApi", "ObsoleteSdkInt")
    private fun abandonFocusEntry() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            abandonFocusO()
        } else if (legacyFocus) {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(focusChangeListener)
            legacyFocus = false
        }
    }

    @SuppressLint("NewApi", "ObsoleteSdkInt")
    @RequiresApi(Build.VERSION_CODES.O)
    private fun abandonFocusO() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private fun startWatchdog() {
        if (watchdogScheduled) return
        watchdogScheduled = true
        handler.postDelayed(watchdog, WATCHDOG_INTERVAL_MS)
    }

    private fun stopWatchdog() {
        if (!watchdogScheduled) return
        watchdogScheduled = false
        handler.removeCallbacks(watchdog)
    }
}
