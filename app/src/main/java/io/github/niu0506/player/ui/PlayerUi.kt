package io.github.niu0506.player.ui

import android.animation.ObjectAnimator
import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Rational
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.C
import androidx.media3.common.VideoSize
import androidx.media3.session.MediaController
import io.github.niu0506.player.PlaybackMode
import io.github.niu0506.player.R
import kotlin.math.max

// 界面组件：提示胶囊与通用播放 UI 计算；手势控制器见 GestureController.kt。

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
        view.background = if (isError) ShapeBackgrounds.hintError(activity) else ShapeBackgrounds.hintPill(activity)
        text.setTextColor(activity.getColor(if (isError) R.color.on_error_container else R.color.text_primary))
        action.setTextColor(activity.getColor(if (isError) R.color.on_error_container else R.color.primary))
        text.text = request.message
        // 宽度上限按屏宽动态取：写死 268dp 会在窄屏挤出「撤销」，也会在平板上窄得不成比例
        text.maxWidth = minOf(
            activity.resources.displayMetrics.widthPixels - activity.dpPx(48f),
            activity.dpPx(480f),
        ).coerceAtLeast(activity.dpPx(160f))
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
            marginStart = activity.dpPx(24f)
            marginEnd = activity.dpPx(24f)
            bottomMargin = bottomInset() + activity.dpPx(16f) + HintMetrics.extraBottomPx
        }
        root.addView(view, lp)
        view.alpha = 0f
        view.translationY = activity.dpPx(12f).toFloat()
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
            .translationY(activity.dpPx(8f).toFloat())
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
}

internal fun VideoSize?.hasVideo(): Boolean =
    this != null && width > 0 && height > 0

internal fun MediaController?.isPlayingVideo(): Boolean =
    this?.isPlaying == true && videoSize.hasVideo()

/** 系统 PiP 只接受 [1/2.39, 2.39] 的宽高比，超出时 setAspectRatio 会抛异常。 */
private const val PIP_MIN_ASPECT_RATIO = 1.0 / 2.39
private const val PIP_MAX_ASPECT_RATIO = 2.39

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
 * 全屏请求方向：横屏视频横置、竖屏视频竖置，方形或尺寸未知时保持不指定。
 * 一律请求横屏会让 9:16 竖屏视频在横屏下只剩中间一条。
 */
internal fun fullscreenOrientation(width: Int, height: Int): Int = when {
    width <= 0 || height <= 0 -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    width.toFloat() / height > LANDSCAPE_RATIO_THRESHOLD ->
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    width.toFloat() / height < PORTRAIT_RATIO_THRESHOLD ->
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
}

/** 宽高比大于该值视为横屏视频。 */
private const val LANDSCAPE_RATIO_THRESHOLD = 1.05f

/** 宽高比小于该值视为竖屏视频。 */
private const val PORTRAIT_RATIO_THRESHOLD = 0.95f

/**
 * 顶边保护带高度（像素）：系统手势区、状态栏与固定兜底三者取最大值。
 * 全屏隐藏系统栏后 [WindowInsetsCompat.getInsets] 可能返回 0，所以不能只靠 inset。
 */
internal fun topEdgeBandPx(fallbackPx: Int, gestureInsetPx: Int, statusInsetPx: Int): Int =
    maxOf(fallbackPx, gestureInsetPx, statusInsetPx)

/** 播放模式对应的文案资源（顺序 / 列表循环 / 单曲循环 / 随机）。 */
internal fun playbackModeLabelRes(mode: PlaybackMode): Int = when (mode) {
    PlaybackMode.ORDER -> R.string.repeat_order
    PlaybackMode.REPEAT_ALL -> R.string.repeat_all
    PlaybackMode.REPEAT_ONE -> R.string.repeat_one
    PlaybackMode.SHUFFLE -> R.string.playback_mode_shuffle
}

/** 播放模式对应的图标资源：随机用交叉箭头，其余用循环箭头。 */
internal fun playbackModeIconRes(mode: PlaybackMode): Int =
    if (mode == PlaybackMode.SHUFFLE) R.drawable.ic_shuffle else R.drawable.ic_repeat

/** 连续双击累加窗口：超过该间隔后重新从第 1 次开始计。 */
internal const val DOUBLE_TAP_ACCUMULATE_WINDOW_MS = 1_400L

/** 每次双击快进 / 快退的步长（秒）。 */
internal const val DOUBLE_TAP_STEP_SECONDS = 5

/** 连续双击累加的上限（秒）。 */
internal const val DOUBLE_TAP_MAX_SECONDS = 20

/**
 * 连续双击计数：距上一次双击在窗口内则累加 1，否则重新从 1 开始。
 * [lastMs] 为 [Long.MIN_VALUE] 表示此前没有双击。
 */
internal fun doubleTapConsecutiveCount(
    nowMs: Long,
    lastMs: Long,
    previous: Int,
    windowMs: Long = DOUBLE_TAP_ACCUMULATE_WINDOW_MS,
): Int {
    val withinWindow = lastMs != Long.MIN_VALUE && nowMs >= lastMs && nowMs - lastMs <= windowMs
    return if (withinWindow) previous.coerceAtLeast(1) + 1 else 1
}

/** 第 [count] 次连续双击的跳转秒数：每次 5 秒，上限 20 秒。 */
internal fun doubleTapSeekSeconds(count: Int): Int =
    (DOUBLE_TAP_STEP_SECONDS * count.coerceAtLeast(1)).coerceAtMost(DOUBLE_TAP_MAX_SECONDS)

/**
 * 行内均衡条动画：仅当前可见行运行一个轻量循环；暂停/回收立即取消。
 * 动画器由调用方持有，[start] 会先取消上一轮。
 */
internal class EqualizerAnimator {
    private val animators = ArrayList<ObjectAnimator>()

    fun start(bars: Array<View>, playing: Boolean) {
        cancel()
        if (!playing) return
        bars.forEachIndexed { index, bar ->
            val animator = ObjectAnimator.ofFloat(bar, View.SCALE_Y, 0.45f, 1f, 0.55f, 0.95f, 0.45f)
            animator.duration = 820L + index * 140L
            animator.startDelay = index * 90L
            animator.repeatCount = ObjectAnimator.INFINITE
            animator.start()
            animators.add(animator)
        }
    }

    fun cancel() {
        animators.forEach { it.cancel() }
        animators.clear()
    }
}
