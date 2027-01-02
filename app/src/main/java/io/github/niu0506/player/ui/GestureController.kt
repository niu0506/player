package io.github.niu0506.player.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.ui.PlayerView
import io.github.niu0506.player.R
import io.github.niu0506.player.SettingsStore
import io.github.niu0506.player.formatTime
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

/**
 * 播放器手势：单击显隐控制栏；双击左/中/右区域快退/播放暂停/快进；
 * 横滑快进快退；左半屏调亮度、右半屏调音量。
 * 顶边保护带内起手的手势整轮不响应，留给系统下拉菜单（见 [setup]）。
 */
@OptIn(UnstableApi::class)
@Suppress("TooManyFunctions")
class GestureController(
    private val activity: Activity,
    private val playerView: PlayerView,
    private val overlay: TextView,
    private val controllerProvider: () -> MediaController?,
    /** 仅在展开播放页 / 全屏时响应手势；迷你瓦片上的点击只用于展开。 */
    private val gesturesActive: () -> Boolean = { true },
    /** 自定义单击处理：全屏切换 chrome、迷你展开等。为 null 时沿用旧控制器显隐逻辑。 */
    private val onSingleTap: (() -> Boolean)? = null,
    /** 撤销刚刚立即执行的单击（仅当它返回 true 表示产生了可撤销的显隐切换）。 */
    private val onSingleTapUndo: (() -> Unit)? = null,
    /** 双击快进 / 快退的方向波纹视图（位于 player_chrome 根 FrameLayout 内）。 */
    private val rippleView: View? = null,
) {
    private companion object {
        const val OVERLAY_HIDE_DELAY_MS = 800L

        /** 浮层入场动画时长：只在首次出现时播放，拖动中只更新文案。 */
        const val OVERLAY_IN_MS = 140L

        /** 浮层淡出时长。 */
        const val OVERLAY_OUT_MS = 220L

        /** 第二次按下的判定窗口：窗口内视为双击，并撤销已经立即执行的单击。 */
        const val DOUBLE_TAP_WINDOW_MS = 220L

        /** 判定手势方向所需的最小累计位移，避免抖动与对角滑动在第一帧就被定型。 */
        const val SWIPE_DIRECTION_SLOP_DP = 12f
    }

    /** 本轮手势类型；IGNORED 表示忽略本轮。 */
    private enum class Gesture { NONE, SEEK, BRIGHTNESS, VOLUME, IGNORED }

    private val handler = Handler(Looper.getMainLooper())

    private val settings by lazy { SettingsStore(activity) }
    private var hideScheduled = false
    private var overlayShown = false
    private val hideOverlayRunnable = Runnable {
        hideScheduled = false
        hideGestureOverlay()
    }

    private var gestureMode = Gesture.NONE

    /** 本轮手势跟踪的指针；多指介入时用来判断该收尾还是该作废。 */
    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    /** 按下点的横坐标，用于判定左半屏调亮度 / 右半屏调音量。 */
    private var downX = 0f

    /** 累计横向位移（右为正）。用增量累加而不是每次减按下点：指针切换时不会跳变。 */
    private var seekDeltaPx = 0f

    /** 累计竖向位移（上为正）。 */
    private var swipeDeltaPx = 0f

    private var seekStartPosition = 0L
    private var seekTargetPosition = 0L
    private var brightnessStart = 0f
    private var volumeStart = 0

    /** 连续双击计数与上一次双击的时间戳；超过窗口自动从 1 重计。 */
    private var doubleTapCount = 0
    private var doubleTapLastAt = Long.MIN_VALUE

    /**
     * 连续双击的基准位置：首次双击时记下，之后的累加都以它为准。
     * seek 尚未生效时 `currentPosition` 仍是旧值，直接读它会让第二次双击的增量被覆盖。
     */
    private var doubleTapBaseMs = 0L

    /** 上一次单击抬起的时间与坐标，用于 220ms 双击窗口判定。 */
    private var lastTapUpAt = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    /** 本轮按下是否仍可能是一次单击（一旦判定为滑动 / 多指 / 顶边保护带就作废）。 */
    private var tapCandidate = false

    /** 本轮按下已被判定为双击，不再触发单击。 */
    private var doubleTapConsumed = false

    /** 刚刚立即执行的单击是否产生了可撤销的显隐切换。 */
    private var singleTapReversible = false

    /**
     * 双击连击有效期：窗口内的单击不再触发控制栏显隐，
     * 否则连点快进时控制栏会跟着每次单击反复闪动。
     */
    private var burstActiveUntil = 0L

    private val doubleTapSlopPx: Float =
        android.view.ViewConfiguration.get(activity).scaledDoubleTapSlop.toFloat()

    private val audioManager by lazy {
        activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    @SuppressLint("ClickableViewAccessibility")
    fun setup() {
        // 存在手动亮度值即表示手动模式；恢复“跟随系统”时会删除该键。
        (activity as? LifecycleOwner)?.lifecycleScope?.launch {
            settings.manualBrightness()?.let { applyBrightness(it, persist = false) }
        }
        val detector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {

            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent, dX: Float, dY: Float
            ): Boolean {
                if (!gesturesActive()) return false
                val ctrl = controllerProvider() ?: return false
                if (gestureMode == Gesture.IGNORED) return true

                // 累计每帧增量，而不是每次都减最初的按下点：多指介入或跟踪指针切换时，
                // 从原点重算会把指间距当成位移，亮度/音量/进度会瞬间跳一大截。
                seekDeltaPx -= dX
                swipeDeltaPx += dY

                // 位移足够大之前不判定方向，避免抖动和对角滑动被第一帧定型
                if (gestureMode == Gesture.NONE) {
                    val slop = SWIPE_DIRECTION_SLOP_DP *
                        playerView.resources.displayMetrics.density
                    if (max(abs(seekDeltaPx), abs(swipeDeltaPx)) < slop) return true
                    val width = playerView.width
                    val height = playerView.height
                    if (width <= 0 || height <= 0) {
                        // 尚未布局：没有可用的换算基准，本轮作废
                        gestureMode = Gesture.IGNORED
                        tapCandidate = false
                        return true
                    }
                    if (playerView.isControllerFullyVisible) {
                        playerView.hideController()
                    }
                    doubleTapCount = 0
                    doubleTapLastAt = Long.MIN_VALUE
                    burstActiveUntil = 0L
                    tapCandidate = false
                    gestureMode = if (abs(seekDeltaPx) > abs(swipeDeltaPx)) {
                        seekStartPosition = ctrl.currentPosition
                        seekTargetPosition = seekStartPosition
                        Gesture.SEEK
                    } else if (downX < width / 2f) {
                        brightnessStart = currentBrightness()
                        Gesture.BRIGHTNESS
                    } else {
                        volumeStart = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                        Gesture.VOLUME
                    }
                }
                when (gestureMode) {
                    Gesture.SEEK -> {
                        val duration = ctrl.duration
                        if (duration == C.TIME_UNSET || duration <= 0) {
                            gestureMode = Gesture.IGNORED
                            return true
                        }
                        val target = seekTargetMs(
                            startMs = seekStartPosition,
                            deltaPx = seekDeltaPx,
                            durationMs = duration,
                            widthPx = playerView.width,
                        )
                        seekTargetPosition = target
                        val deltaSec = (target - seekStartPosition) / 1000
                        val actionRes = if (deltaSec >= 0) R.string.gesture_seek_forward_action
                        else R.string.gesture_seek_back_action
                        showGestureOverlay(
                            activity.getString(
                                R.string.gesture_seek_text,
                                activity.getString(actionRes),
                                abs(deltaSec),
                                formatTime(target),
                                formatTime(duration)
                            )
                        )
                    }
                    Gesture.BRIGHTNESS -> {
                        applyBrightness(
                            brightnessTarget(brightnessStart, swipeDeltaPx, playerView.height),
                            persist = false,
                        )
                        showGestureOverlay(
                            activity.getString(
                                R.string.gesture_brightness, (currentBrightness() * 100).toInt()
                            )
                        )
                    }
                    Gesture.VOLUME -> {
                        val maxVolume =
                            audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        val target = volumeTarget(
                            start = volumeStart,
                            deltaPx = swipeDeltaPx,
                            heightPx = playerView.height,
                            maxVolume = maxVolume,
                        )
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                        showGestureOverlay(
                            activity.getString(
                                R.string.gesture_volume, volumePercent(target, maxVolume)
                            )
                        )
                    }
                    Gesture.NONE, Gesture.IGNORED -> Unit
                }
                return true
            }
        })

        playerView.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> beginGesture(event)
                MotionEvent.ACTION_POINTER_DOWN -> {
                    // 第二根手指落下：指间距无法与单指位移区分，本轮作废，
                    // 否则亮度/音量会跟着指间距跳变
                    gestureMode = Gesture.IGNORED
                    tapCandidate = false
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val lifted = event.getPointerId(event.actionIndex)
                    if (lifted == activePointerId) {
                        // 跟踪的那根抬起，手势到此为止（seek 与亮度持久化在此提交）
                        endGesture()
                    } else {
                        // 抬起的是别的手指：剩下的不是被跟踪的指针，本轮作废
                        gestureMode = Gesture.IGNORED
                        tapCandidate = false
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handleTapUp(event)
                    endGesture()
                }
                MotionEvent.ACTION_CANCEL -> {
                    tapCandidate = false
                    cancelGesture()
                }
            }
            true
        }
    }

    /** 本轮按下：初始化手势状态，并在 220ms 窗口内识别第二次按下（双击）。 */
    private fun beginGesture(event: MotionEvent) {
        activePointerId = event.getPointerId(0)
        downX = event.x
        seekDeltaPx = 0f
        swipeDeltaPx = 0f
        // 顶边起手的是系统下拉菜单手势：系统栏隐藏后 App 仍会先收到前半段事件，
        // 不排除就会在拉菜单的同时把亮度 / 音量改掉。本轮整轮不响应，交给系统。
        gestureMode = if (event.rawY <= resolveTopEdgeBandPx()) Gesture.IGNORED else Gesture.NONE
        tapCandidate = gestureMode == Gesture.NONE
        doubleTapConsumed = false
        if (isSecondTap(event)) {
            doubleTapConsumed = true
            tapCandidate = false
            lastTapUpAt = 0L
            handleDoubleTap(event.x)
        }
    }

    /** 第二次按下是否落在双击窗口内且与上一次单击位置足够接近。 */
    private fun isSecondTap(event: MotionEvent): Boolean {
        if (!tapCandidate) return false
        val withinWindow = SystemClock.uptimeMillis() - lastTapUpAt <= DOUBLE_TAP_WINDOW_MS
        val nearLast = abs(event.x - lastTapX) <= doubleTapSlopPx &&
            abs(event.y - lastTapY) <= doubleTapSlopPx
        return withinWindow && nearLast
    }

    /** 抬起：单击立即生效（不等双击判定），双击窗口内再次按下时再撤销。 */
    private fun handleTapUp(event: MotionEvent) {
        val now = SystemClock.uptimeMillis()
        if (tapCandidate && !doubleTapConsumed && gestureMode == Gesture.NONE) {
            // 连击期间把这一下当作下一轮双击的第一下：不触发单击，只为下一次按下武装窗口
            if (now >= burstActiveUntil) performSingleTap()
            lastTapUpAt = now
            lastTapX = event.x
            lastTapY = event.y
        }
        tapCandidate = false
    }

    /** 立即执行单击：自定义回调优先，否则沿用 PlayerView 控制栏显隐。 */
    private fun performSingleTap() {
        doubleTapCount = 0
        doubleTapLastAt = Long.MIN_VALUE
        singleTapReversible = onSingleTap?.invoke()
            ?: if (playerView.isControllerFullyVisible) {
                playerView.hideController()
                true
            } else {
                playerView.showController()
                true
            }
    }

    /** 双击判定命中：撤销上一轮立即执行的单击，回到双击前的显隐状态。 */
    private fun undoSingleTap() {
        if (!singleTapReversible) return
        singleTapReversible = false
        if (onSingleTap != null) {
            onSingleTapUndo?.invoke()
        } else if (playerView.isControllerFullyVisible) {
            playerView.hideController()
        } else {
            playerView.showController()
        }
    }

    /**
     * 双击：左 1/3 快退 / 中间 1/3 播放暂停 / 右 1/3 快进。
     * 1.4 秒内连续双击累加：每次 5 秒，最高 20 秒；带方向波纹与胶囊提示。
     * 累加以首次双击时记下的基准位置为准，避免 seek 未生效时后续增量被覆盖。
     */
    private fun handleDoubleTap(x: Float) {
        undoSingleTap()
        if (!gesturesActive()) return
        val ctrl = controllerProvider() ?: return
        val now = SystemClock.uptimeMillis()
        doubleTapCount = doubleTapConsecutiveCount(now, doubleTapLastAt, doubleTapCount)
        doubleTapLastAt = now
        burstActiveUntil = now + DOUBLE_TAP_ACCUMULATE_WINDOW_MS
        if (doubleTapCount <= 1) doubleTapBaseMs = ctrl.currentPosition
        val third = playerView.width / 3f
        when {
            x < third -> {
                if (ctrl.isCommandAvailable(Player.COMMAND_SEEK_BACK)) {
                    val seconds = doubleTapSeekSeconds(doubleTapCount)
                    seekByDoubleTap(ctrl, forward = false, seconds = seconds)
                    showGestureOverlay(activity.getString(R.string.gesture_seek_back_n, seconds))
                    playSeekRipple(forward = false)
                }
            }
            x > third * 2 -> {
                if (ctrl.isCommandAvailable(Player.COMMAND_SEEK_FORWARD)) {
                    val seconds = doubleTapSeekSeconds(doubleTapCount)
                    seekByDoubleTap(ctrl, forward = true, seconds = seconds)
                    showGestureOverlay(activity.getString(R.string.gesture_seek_forward_n, seconds))
                    playSeekRipple(forward = true)
                }
            }
            else -> {
                doubleTapCount = 0
                doubleTapLastAt = Long.MIN_VALUE
                if (ctrl.playWhenReady) {
                    ctrl.pause()
                    showGestureOverlay(activity.getString(R.string.gesture_paused))
                } else {
                    ctrl.play()
                    showGestureOverlay(activity.getString(R.string.gesture_playing))
                }
            }
        }
    }

    /**
     * 顶边保护带高度（像素）：系统手势区 / 状态栏 / 固定 dp 兜底取最大值。
     * 每次按下时现算，旋转或进出全屏后不会用到过期的值。
     */
    private fun resolveTopEdgeBandPx(): Int {
        val fallback = (TOP_EDGE_PROTECT_DP * playerView.resources.displayMetrics.density).toInt()
        val insets = ViewCompat.getRootWindowInsets(playerView) ?: return fallback
        return topEdgeBandPx(
            fallbackPx = fallback,
            gestureInsetPx = insets
                .getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemGestures()).top,
            statusInsetPx = insets
                .getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()).top,
        )
    }

    /**
     * 退后台时取消待执行的隐藏回调。浮层此刻可能正处于「即将隐藏」状态，
     * 若不处理，回到前台后隐藏回调已不存在，浮层会一直停留。
     * 控制栏仍可见时补排一次隐藏，已隐藏时立即收起。
     */
    fun cancelPendingHide() {
        handler.removeCallbacks(hideOverlayRunnable)
        if (!hideScheduled) return
        if (playerView.isControllerFullyVisible) {
            handler.postDelayed(hideOverlayRunnable, OVERLAY_HIDE_DELAY_MS)
        } else {
            hideOverlayRunnable.run()
        }
    }

    private fun endGesture() {
        when (gestureMode) {
            Gesture.SEEK -> controllerProvider()?.seekTo(seekTargetPosition)
            Gesture.BRIGHTNESS -> applyBrightness(currentBrightness(), persist = true)
            Gesture.NONE, Gesture.VOLUME, Gesture.IGNORED -> Unit
        }
        gestureMode = Gesture.NONE
        activePointerId = MotionEvent.INVALID_POINTER_ID
        seekDeltaPx = 0f
        swipeDeltaPx = 0f
    }

    /** 系统取消本轮手势：丢弃 seek，并撤回已经临时应用的亮度/音量。 */
    private fun cancelGesture() {
        when (gestureMode) {
            Gesture.BRIGHTNESS -> applyBrightness(brightnessStart, persist = false)
            Gesture.VOLUME -> {
                val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                audioManager.setStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    volumeStart.coerceIn(0, maxVolume),
                    0,
                )
            }
            Gesture.SEEK, Gesture.NONE, Gesture.IGNORED -> Unit
        }
        gestureMode = Gesture.NONE
        activePointerId = MotionEvent.INVALID_POINTER_ID
        seekDeltaPx = 0f
        swipeDeltaPx = 0f
        handler.removeCallbacks(hideOverlayRunnable)
        hideScheduled = false
        hideGestureOverlay(immediate = true)
    }

    private fun currentBrightness(): Float {
        val b = activity.window.attributes.screenBrightness
        if (b >= 0f) return b
        val systemValue = runCatching {
            Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrNull()
        return systemBrightnessToFraction(systemValue)
    }

    private fun applyBrightness(value: Float, persist: Boolean) {
        val lp = activity.window.attributes
        lp.screenBrightness = value.coerceIn(MIN_SCREEN_BRIGHTNESS, 1f)
        activity.window.attributes = lp
        if (persist) {
            val saved = lp.screenBrightness
            (activity as? LifecycleOwner)?.lifecycleScope?.launch {
                settings.setManualBrightness(saved)
            }
        }
    }

    fun resetBrightnessToSystem() {
        val lp = activity.window.attributes
        lp.screenBrightness = -1f
        activity.window.attributes = lp
        (activity as? LifecycleOwner)?.lifecycleScope?.launch {
            settings.setManualBrightness(null)
        }
    }

    /**
     * 显示手势浮层：入场动画只在首次出现时播放一次，拖动过程中只更新文案，
     * 否则每个 MOVE 都会把 alpha 归零重播，文字持续闪烁、读数看不清。
     */
    private fun showGestureOverlay(text: String) {
        handler.removeCallbacks(hideOverlayRunnable)
        overlay.text = text
        if (!overlayShown) {
            overlayShown = true
            overlay.animate().cancel()
            overlay.visibility = View.VISIBLE
            overlay.alpha = 0f
            overlay.scaleX = 0.94f
            overlay.scaleY = 0.94f
            overlay.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(OVERLAY_IN_MS)
                .start()
        }
        hideScheduled = true
        handler.postDelayed(hideOverlayRunnable, OVERLAY_HIDE_DELAY_MS)
    }

    /** 隐藏手势浮层：默认 220ms 淡出；手势被系统取消时立即收起。 */
    private fun hideGestureOverlay(immediate: Boolean = false) {
        if (!overlayShown) {
            overlay.visibility = View.GONE
            return
        }
        overlayShown = false
        overlay.animate().cancel()
        if (immediate) {
            overlay.visibility = View.GONE
            return
        }
        overlay.animate()
            .alpha(0f)
            .setDuration(OVERLAY_OUT_MS)
            .withEndAction { if (!overlayShown) overlay.visibility = View.GONE }
            .start()
    }

    /**
     * 按固定秒数快进 / 快退：自己夹紧到 [0, duration]，不依赖播放器默认跳转步长。
     * 目标以连续双击的基准位置 [doubleTapBaseMs] 计算，而不是实时 `currentPosition`：
     * seek 尚未生效时实时位置还是旧值，第二次双击的增量会被覆盖掉。
     */
    private fun seekByDoubleTap(ctrl: MediaController, forward: Boolean, seconds: Int) {
        val deltaMs = seconds * 1000L
        val raw = if (forward) doubleTapBaseMs + deltaMs else doubleTapBaseMs - deltaMs
        val duration = ctrl.duration
        val target = if (duration != C.TIME_UNSET && duration > 0L) {
            raw.coerceIn(0L, duration)
        } else {
            raw.coerceAtLeast(0L)
        }
        ctrl.seekTo(target)
    }

    /** 双击方向波纹：出现在快进 / 快退对应的半屏位置，放大并淡出一次。 */
    private fun playSeekRipple(forward: Boolean) {
        val ripple = rippleView ?: return
        val width = playerView.width
        val height = playerView.height
        if (width <= 0 || height <= 0) return
        val params = ripple.layoutParams
        val size = if (ripple.width > 0) ripple.width else params?.width ?: return
        if (size <= 0) return
        ripple.animate().cancel()
        ripple.visibility = View.VISIBLE
        ripple.x = width * (if (forward) 0.8f else 0.2f) - size / 2f
        ripple.y = height / 2f - size / 2f
        ripple.scaleX = 0.5f
        ripple.scaleY = 0.5f
        ripple.alpha = 0.9f
        ripple.animate()
            .scaleX(1.3f)
            .scaleY(1.3f)
            .alpha(0f)
            .setDuration(520L)
            .withEndAction { ripple.visibility = View.GONE }
            .start()
    }
}
