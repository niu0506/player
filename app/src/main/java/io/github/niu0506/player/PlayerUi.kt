/** 界面组件：提示胶囊、手势控制器与通用播放 UI 计算。 */
package io.github.niu0506.player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Rational
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.ui.PlayerView
import kotlin.math.abs
import kotlin.math.max
import androidx.core.content.edit

/** 提示语义：决定图标与强调色。 */
internal enum class HintKind { INFO, SUCCESS, ERROR }

/** 由 MainActivity 按当前导航/迷你栏/多选栏状态写入的额外底部避让高度。 */
internal object HintMetrics {
    @JvmField
    var extraBottomPx: Int = 0
}

/** 可主动关闭的提示句柄（删除撤销需要在窗口结束时落定）。 */
internal class HintHandle {
    internal var dismisser: (() -> Unit)? = null

    fun dismiss() {
        dismisser?.invoke()
    }
}

private class HintRequest(
    val message: CharSequence,
    val long: Boolean,
    val kind: HintKind,
    val actionLabel: CharSequence?,
    val onAction: (() -> Unit)?,
    val onDismissed: (() -> Unit)?,
    val persistent: Boolean = false,
)

/**
 * 提示宿主挂在 Activity 的装饰视图上，随视图树一起回收。
 *
 * 原先用 `WeakHashMap<Activity, HintHost>` 存放：宿主是 value 却强引用作为 key 的
 * Activity，条目永远不会被回收，那张弱表提供不了任何兜底。改成由视图树持有，
 * 不再需要静态表维护生命周期。
 */
private val HINT_HOST_TAG = R.id.tag_hint_host

private fun Activity.attachedHintHost(): HintHost {
    val decor = window?.decorView
    val existing = decor?.getTag(HINT_HOST_TAG) as? HintHost
    if (existing != null) return existing
    val host = HintHost(this)
    decor?.setTag(HINT_HOST_TAG, host)
    return host
}

/** 界面销毁时停掉待执行回调与残留视图；宿主本身随视图树回收。 */
internal fun Activity.clearHintHost() {
    val decor = window?.decorView ?: return
    val host = decor.getTag(HINT_HOST_TAG) as? HintHost ?: return
    decor.setTag(HINT_HOST_TAG, null)
    host.release()
}

/** 统一的短提示入口：底部深色胶囊，串行排队、重复文案去重。 */
internal fun Activity.snack(@StringRes resId: Int, vararg args: Any?) {
    snackMessage(getString(resId, *args))
}

internal fun Activity.snackError(@StringRes resId: Int, vararg args: Any?) {
    snackMessage(getString(resId, *args), kind = HintKind.ERROR)
}

internal fun Activity.snackErrorLong(@StringRes resId: Int, vararg args: Any?) {
    snackMessage(getString(resId, *args), long = true, kind = HintKind.ERROR)
}

internal fun Activity.snackSuccess(@StringRes resId: Int, vararg args: Any?) {
    snackMessage(getString(resId, *args), kind = HintKind.SUCCESS)
}

/** 已拼好的文案直接提示；界面已销毁时静默忽略。 */
internal fun Activity.snackMessage(
    message: CharSequence,
    long: Boolean = false,
    kind: HintKind = HintKind.INFO,
) {
    showHint(message, long = long, kind = kind)
}

/**
 * 显示一条底部胶囊提示。
 *
 * @param actionLabel 可操作文案（如「撤销」）
 * @param onDismissed 提示关闭后回调；用于撤销窗口结束后的清理
 */
internal fun Activity.showHint(
    message: CharSequence,
    long: Boolean = false,
    kind: HintKind = HintKind.INFO,
    actionLabel: CharSequence? = null,
    onAction: (() -> Unit)? = null,
    onDismissed: (() -> Unit)? = null,
    persistent: Boolean = false,
): HintHandle? {
    val host = attachedHintHost()
    val request = HintRequest(message, long, kind, actionLabel, onAction, onDismissed, persistent)
    val handle = HintHandle()
    handle.dismisser = { host.dismiss(request) }
    return host.enqueue(request, handle)
}

private class HintHost(private val activity: Activity) {
    private companion object {
        const val DEDUPE_MS = 1_200L
        const val SHORT_MS = 2_000L
        const val LONG_MS = 3_500L
        const val ACTION_MS = 6_000L
        const val ANIM_IN_MS = 180L
        const val ANIM_OUT_MS = 150L
    }

    private val content: ViewGroup? = activity.findViewById(android.R.id.content)
    private val handler = Handler(Looper.getMainLooper())
    private val queue = java.util.ArrayDeque<HintRequest>()
    private var current: HintRequest? = null
    private var currentView: View? = null

    /** 上一条正在淡出：此时不再立刻显示下一条，避免两个胶囊重叠。 */
    private var animatingOut = false
    private var lastMessage: CharSequence? = null
    private var lastShownAt = 0L

    private val hideRunnable = Runnable { finishCurrent() }

    fun enqueue(request: HintRequest, handle: HintHandle): HintHandle? {
        if (activity.isFinishing || activity.isDestroyed) {
            request.onDismissed?.invoke()
            return null
        }
        if (activity.isInPictureInPictureMode) {
            // 小窗下胶囊会被窗口裁剪，退回系统 Toast
            Toast.makeText(
                activity, request.message,
                if (request.long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
            ).show()
            request.onDismissed?.invoke()
            return null
        }
        // 只对纯提示去重；带操作或关闭回调的提示必须逐条执行
        val dedupe = !request.persistent && request.actionLabel == null && request.onDismissed == null
        if (dedupe) {
            val now = SystemClock.uptimeMillis()
            val sameShowing = current?.message == request.message
            val sameQueued = queue.any { it.message == request.message }
            if (sameShowing || sameQueued ||
                (request.message == lastMessage && now - lastShownAt < DEDUPE_MS)
            ) {
                return null
            }
        }
        queue.addLast(request)
        if (current == null && !animatingOut) showNext()
        return handle
    }

    fun dismiss(request: HintRequest) {
        if (current !== request) {
            // 还在排队就被撤销：同样要执行关闭回调，避免撤销窗口悬空
            if (queue.remove(request)) request.onDismissed?.invoke()
            return
        }
        handler.removeCallbacks(hideRunnable)
        finishCurrent()
    }

    private fun showNext() {
        if (current != null || animatingOut) return
        val request = queue.pollFirst() ?: return
        val root = content
        if (root == null) {
            request.onDismissed?.invoke()
            showNext()
            return
        }
        val view = LayoutInflater.from(activity).inflate(R.layout.view_hint_pill, root, false)
        val text = view.findViewById<TextView>(R.id.tv_hint_text)
        val icon = view.findViewById<ImageView>(R.id.iv_hint_icon)
        val action = view.findViewById<TextView>(R.id.tv_hint_action)
        val isError = request.kind == HintKind.ERROR
        val tint = activity.getColor(
            when (request.kind) {
                HintKind.ERROR -> R.color.error
                HintKind.SUCCESS -> R.color.playback
                HintKind.INFO -> R.color.primary
            }
        )
        view.setBackgroundResource(if (isError) R.drawable.bg_hint_error else R.drawable.bg_hint_pill)
        text.setTextColor(activity.getColor(if (isError) R.color.on_error_container else R.color.text_primary))
        action.setTextColor(activity.getColor(if (isError) R.color.on_error_container else R.color.primary))
        text.text = request.message
        icon.setImageResource(
            when (request.kind) {
                HintKind.ERROR -> R.drawable.ic_hint_error
                HintKind.SUCCESS -> R.drawable.ic_check
                HintKind.INFO -> R.drawable.ic_hint_info
            }
        )
        icon.setColorFilter(tint)
        request.actionLabel?.let { label ->
            action.visibility = View.VISIBLE
            action.text = label
            action.setOnClickListener {
                request.onAction?.invoke()
                dismiss(request)
            }
        }
        view.setOnClickListener { dismiss(request) }

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            marginStart = dp(24)
            marginEnd = dp(24)
            bottomMargin = bottomInset() + dp(16) + HintMetrics.extraBottomPx
        }
        root.addView(view, lp)
        view.alpha = 0f
        view.translationY = dp(12).toFloat()
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(ANIM_IN_MS)
            .start()

        current = request
        currentView = view
        lastMessage = request.message
        lastShownAt = SystemClock.uptimeMillis()
        val duration = when {
            request.actionLabel != null -> ACTION_MS
            request.long -> LONG_MS
            else -> SHORT_MS
        }
        if (!request.persistent) handler.postDelayed(hideRunnable, duration)
    }

    private fun finishCurrent() {
        val request = current ?: return
        val view = currentView
        handler.removeCallbacks(hideRunnable)
        current = null
        currentView = null
        animatingOut = true
        if (view == null) {
            animatingOut = false
            request.onDismissed?.invoke()
            showNext()
            return
        }
        view.animate()
            .alpha(0f)
            .translationY(dp(8).toFloat())
            .setDuration(ANIM_OUT_MS)
            .withEndAction {
                (view.parent as? ViewGroup)?.removeView(view)
                animatingOut = false
                request.onDismissed?.invoke()
                showNext()
            }
            .start()
    }

    /** Activity 销毁时清空待执行回调与残留视图，不再触发关闭回调。 */
    fun release() {
        handler.removeCallbacksAndMessages(null)
        queue.clear()
        val view = currentView
        if (view != null) {
            (view.parent as? ViewGroup)?.removeView(view)
        }
        current = null
        currentView = null
        animatingOut = false
    }

    private fun bottomInset(): Int {
        val root = content ?: return 0
        val insets = ViewCompat.getRootWindowInsets(root) ?: return 0
        return insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
    }

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}

internal fun VideoSize?.hasVideo(): Boolean =
    this != null && width > 0 && height > 0

internal fun MediaController?.isPlayingVideo(): Boolean =
    this?.isPlaying == true && videoSize.hasVideo()

/** 系统 PiP 只接受 [1/2.39, 2.39] 的宽高比，超出时 setAspectRatio 会抛异常。 */
internal const val PIP_MIN_ASPECT_RATIO = 1.0 / 2.39
internal const val PIP_MAX_ASPECT_RATIO = 2.39

/** 视频尺寸未知（首帧未解码）或比例畸形时回退 16:9，超界时夹逼到系统允许区间。 */
internal fun pipAspectRatio(videoSize: VideoSize?): Rational {
    val width = videoSize?.width ?: 0
    val height = videoSize?.height ?: 0
    if (width <= 0 || height <= 0) return Rational(16, 9)
    val ratio = width.toDouble() / height
    return when {
        ratio > PIP_MAX_ASPECT_RATIO -> Rational(239, 100)
        ratio < PIP_MIN_ASPECT_RATIO -> Rational(100, 239)
        else -> Rational(width, height)
    }
}

/**
 * 是否已具备可播放的视频轨：视频尺寸要等首帧解码后才上报，轨道信息更早可用。
 * 纯音频与编码不受支持的文件不算在内。
 */
internal fun MediaController?.hasPlayableVideo(): Boolean {
    if (this == null) return false
    if (videoSize.hasVideo()) return true
    return currentTracks.groups.any { group ->
        group.type == C.TRACK_TYPE_VIDEO && group.isSupported
    }
}

/** 系统亮度（0..255）转 0..1；未知时回退 0.5。 */
internal fun systemBrightnessToFraction(raw: Int?): Float =
    raw?.coerceIn(0, 255)?.div(255f) ?: 0.5f

/** 亮度可调下限：再低就接近全黑，用户找不回画面。 */
internal const val MIN_SCREEN_BRIGHTNESS = 0.02f

/** 横向拖动每像素对应的毫秒：整屏滑动约等于 1.2 倍时长，且有下限避免长视频过于灵敏。 */
internal fun seekMsPerPx(durationMs: Long, widthPx: Int): Float =
    max(300f, durationMs.toFloat() / widthPx.coerceAtLeast(1) * 1.2f)

/** 横向拖动 [deltaPx]（右为正）后的目标位置。 */
internal fun seekTargetMs(
    startMs: Long,
    deltaPx: Float,
    durationMs: Long,
    widthPx: Int,
): Long = (startMs + deltaPx * seekMsPerPx(durationMs, widthPx))
    .toLong()
    .coerceIn(0L, durationMs)

/** 竖向拖动 [deltaPx]（上为正）后的亮度，落在可调范围内。 */
internal fun brightnessTarget(start: Float, deltaPx: Float, heightPx: Int): Float =
    (start + deltaPx / heightPx.coerceAtLeast(1)).coerceIn(MIN_SCREEN_BRIGHTNESS, 1f)

/** 竖向拖动 [deltaPx]（上为正）后的音量档位。 */
internal fun volumeTarget(
    start: Int,
    deltaPx: Float,
    heightPx: Int,
    maxVolume: Int,
): Int {
    if (maxVolume <= 0) return 0
    val delta = (deltaPx / heightPx.coerceAtLeast(1) * maxVolume).toInt()
    return (start + delta).coerceIn(0, maxVolume)
}

/** 音量档位换算成百分比，用于浮层文案。 */
internal fun volumePercent(volume: Int, maxVolume: Int): Int =
    if (maxVolume > 0) volume * 100 / maxVolume else 0

/** 顶边保护带的兜底高度：全屏隐藏系统栏后 inset 可能报 0，必须有固定的 dp 兜底。 */
internal const val TOP_EDGE_PROTECT_DP = 32f

/**
 * 顶边保护带高度（像素）：系统手势区、状态栏与固定兜底三者取最大值。
 * 全屏隐藏系统栏后 [WindowInsetsCompat.getInsets] 可能返回 0，所以不能只靠 inset。
 */
internal fun topEdgeBandPx(fallbackPx: Int, gestureInsetPx: Int, statusInsetPx: Int): Int =
    maxOf(fallbackPx, gestureInsetPx, statusInsetPx)

/**
 * 播放器手势：单击显隐控制栏；双击左/中/右区域快退/播放暂停/快进；
 * 横滑快进快退；左半屏调亮度、右半屏调音量。
 * 顶边保护带内起手的手势整轮不响应，留给系统下拉菜单（见 [setup]）。
 */
@OptIn(UnstableApi::class)
class GestureController(
    private val activity: Activity,
    private val playerView: PlayerView,
    private val overlay: TextView,
    private val controllerProvider: () -> MediaController?,
    /** 仅在展开播放页 / 全屏时响应手势；迷你瓦片上的点击只用于展开。 */
    private val gesturesActive: () -> Boolean = { true },
    /** 自定义单击处理：全屏切换 chrome、迷你展开等。为 null 时沿用旧控制器显隐逻辑。 */
    private val onSingleTap: (() -> Unit)? = null,
) {
    private companion object {
        const val BRIGHTNESS_PREFS = "gesture_settings"
        const val KEY_BRIGHTNESS = "manual_brightness"
        const val OVERLAY_HIDE_DELAY_MS = 800L

        /** 判定手势方向所需的最小累计位移，避免抖动与对角滑动在第一帧就被定型。 */
        const val SWIPE_DIRECTION_SLOP_DP = 12f
    }

    /** 本轮手势类型；IGNORED 表示忽略本轮。 */
    private enum class Gesture { NONE, SEEK, BRIGHTNESS, VOLUME, IGNORED }

    private val handler = Handler(Looper.getMainLooper())

    private val brightnessPrefs by lazy {
        activity.getSharedPreferences(BRIGHTNESS_PREFS, Context.MODE_PRIVATE)
    }
    private var hideScheduled = false
    private val hideOverlayRunnable = Runnable {
        hideScheduled = false
        overlay.visibility = View.GONE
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
    private val audioManager by lazy {
        activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    @SuppressLint("ClickableViewAccessibility")
    fun setup() {
        // 存在手动亮度值即表示手动模式；恢复“跟随系统”时会删除该键。
        if (brightnessPrefs.contains(KEY_BRIGHTNESS)) {
            applyBrightness(brightnessPrefs.getFloat(KEY_BRIGHTNESS, 0.5f), persist = false)
        }
        val detector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {

            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (onSingleTap != null) {
                    onSingleTap.invoke()
                } else if (playerView.isControllerFullyVisible) {
                    playerView.hideController()
                } else {
                    playerView.showController()
                }
                return true
            }

            // 双击：左 1/3 快退 15s / 中间 1/3 播放暂停 / 右 1/3 快进 15s
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!gesturesActive()) return false
                val ctrl = controllerProvider() ?: return true
                val third = playerView.width / 3f
                when {
                    e.x < third -> {
                        if (ctrl.isCommandAvailable(Player.COMMAND_SEEK_BACK)) {
                            ctrl.seekBack()
                            showGestureOverlay(activity.getString(R.string.gesture_seek_back))
                        }
                    }
                    e.x > third * 2 -> {
                        if (ctrl.isCommandAvailable(Player.COMMAND_SEEK_FORWARD)) {
                            ctrl.seekForward()
                            showGestureOverlay(activity.getString(R.string.gesture_seek_forward))
                        }
                    }
                    else -> {
                        if (ctrl.playWhenReady) {
                            ctrl.pause()
                            showGestureOverlay(activity.getString(R.string.gesture_paused))
                        } else {
                            ctrl.play()
                            showGestureOverlay(activity.getString(R.string.gesture_playing))
                        }
                    }
                }
                return true
            }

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
                        return true
                    }
                    if (playerView.isControllerFullyVisible) {
                        playerView.hideController()
                    }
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
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = event.getPointerId(0)
                    downX = event.x
                    seekDeltaPx = 0f
                    swipeDeltaPx = 0f
                    // 顶边起手的是系统下拉菜单手势：系统栏隐藏后 App 仍会先收到前半段事件，
                    // 不排除就会在拉菜单的同时把亮度 / 音量改掉。本轮整轮不响应，交给系统。
                    gestureMode = if (event.rawY <= resolveTopEdgeBandPx()) {
                        Gesture.IGNORED
                    } else {
                        Gesture.NONE
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    // 第二根手指落下：指间距无法与单指位移区分，本轮作废，
                    // 否则亮度/音量会跟着指间距跳变
                    gestureMode = Gesture.IGNORED
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val lifted = event.getPointerId(event.actionIndex)
                    if (lifted == activePointerId) {
                        // 跟踪的那根抬起，手势到此为止（seek 与亮度持久化在此提交）
                        endGesture()
                    } else {
                        // 抬起的是别的手指：剩下的不是被跟踪的指针，本轮作废
                        gestureMode = Gesture.IGNORED
                    }
                }
                MotionEvent.ACTION_UP -> endGesture()
                MotionEvent.ACTION_CANCEL -> cancelGesture()
            }
            true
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
        overlay.visibility = View.GONE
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
        if (persist) brightnessPrefs.edit {
            putFloat(KEY_BRIGHTNESS, lp.screenBrightness)
        }
    }

    fun resetBrightnessToSystem() {
        val lp = activity.window.attributes
        lp.screenBrightness = -1f
        activity.window.attributes = lp
        brightnessPrefs.edit {
            remove(KEY_BRIGHTNESS)
        }
    }

    private fun showGestureOverlay(text: String) {
        handler.removeCallbacks(hideOverlayRunnable)
        overlay.text = text
        overlay.visibility = View.VISIBLE
        hideScheduled = true
        handler.postDelayed(hideOverlayRunnable, OVERLAY_HIDE_DELAY_MS)
    }
}
