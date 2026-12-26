package io.github.niu0506.player.ui.nowplaying

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.format.DateFormat
import android.util.Rational
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.ui.AspectRatioFrameLayout
import io.github.niu0506.player.R
import io.github.niu0506.player.databinding.ActivityMainBinding
import io.github.niu0506.player.domain.shouldPauseOnStopped
import io.github.niu0506.player.ui.common.hasPlayableVideo
import io.github.niu0506.player.ui.common.pipAspectRatio
import io.github.niu0506.player.ui.common.snack
import java.util.Date
import kotlin.math.roundToInt

/**
 * 单一播放画面宿主控制器。
 *
 * PlayerView 只在根布局中实例化一次；迷你瓦片、播放页舞台、全屏与 PiP 过渡只改变
 * MaterialCardView 的位置/尺寸/圆角与缩放模式，不把 TextureView 在容器之间来回挂载，
 * 因而解码与 SurfaceTexture 不重建。竖屏播放页的播放控件由页面直接绑定 MediaController，
 * 全屏 chrome 由本控制器负责显隐、自动收起与信息刷新。
 */
@UnstableApi
class PlayerSurfaceController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val controllerProvider: () -> MediaController?,
    private val onImmersiveChanged: () -> Unit,
) {
    enum class SurfaceMode { HIDDEN, MINI, EXPANDED, FULLSCREEN }

    var mode: SurfaceMode = SurfaceMode.HIDDEN
        private set
    var isFullscreen: Boolean = false
        private set
    var isInPipMode: Boolean = false
        private set
    private var pipPreparing = false
    /** 系统已退出 PiP、但 Activity 可能随即进入 STOPPED（关闭小窗）时，用于补一次暂停。 */
    private var pipExitPendingPause = false
    /**
     * PiP 结束后回调：宿主按当前页面告知恢复目标形态，避免退出小窗后
     * 固定走 EXPANDED 把视频卡留在从未布局的播放页舞台上。
     */
    var restoreAfterPip: (() -> Unit)? = null

    val isImmersive: Boolean
        get() = isFullscreen || isInPipMode || pipPreparing

    private val density = activity.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var animator: ValueAnimator? = null
    private var targetRequestId = 0
    private var chromeVisible = false
    private var scrubbing = false
    private var infoTickerRunning = false
    private var applyingFullscreen = false

    private val expandInterpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    private val collapseInterpolator = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)

    private val autoHideRunnable = Runnable {
        if (isFullscreen && !isInPipMode && !pipPreparing && !scrubbing) setChromeVisible(false)
    }

    private val infoTick = object : Runnable {
        override fun run() {
            refreshInfoBarContent()
            if (isFullscreen && chromeVisible && !isInPipMode) {
                handler.postDelayed(this, INFO_TICK_MS)
            } else {
                infoTickerRunning = false
            }
        }
    }

    /**
     * 根布局尺寸变化（全屏横竖屏切换、分屏/折叠屏）时重新对齐当前形态。
     *
     * 进入全屏会请求横屏；旋转完成前 `fullRect()` 仍是旧方向尺寸，若此时启动的变形
     * 动画以旧矩形为目标，且 `onConfigurationChanged` 因动画进行中被跳过，画面卡会
     * 停在旧方向的巨大矩形里，播放器 FIT 画面因此被裁掉大半。这里以根布局实际尺寸
     * 为准重算，旋转一落定就纠正。
     */
    private val rootLayoutListener = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return@OnLayoutChangeListener
        if (width == oldRight - oldLeft && height == oldBottom - oldTop) return@OnLayoutChangeListener
        binding.root.post {
            if (isImmersive) {
                applyImmersiveBounds()
            } else if (mode != SurfaceMode.HIDDEN) {
                alignToCurrentSurface()
            }
        }
    }

    init {
        // PlayerView 的 exo_shutter 在未起播/暂停首帧前覆盖 TextureView，默认浅色；
        // 统一设为媒体黑，避免迷你视频瓦片在浅色主题下出现白块。
        val mediaBlack = androidx.core.content.ContextCompat.getColor(activity, R.color.media_black)
        binding.playerCard.setCardBackgroundColor(mediaBlack)
        binding.playerView.setBackgroundColor(mediaBlack)
        binding.playerView.setShutterBackgroundColor(mediaBlack)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val apply = !isImmersive
            view.setPadding(
                if (apply) bars.left else 0,
                if (apply) bars.top else 0,
                if (apply) bars.right else 0,
                if (apply) bars.bottom else 0,
            )
            insets
        }
        binding.root.addOnLayoutChangeListener(rootLayoutListener)
    }

    private fun dp(value: Float): Int = (value * density).roundToInt()

    fun animationRunning(): Boolean = animator?.isRunning == true

    /**
     * 自愈：极少数快速切换时，卡片可见但尚未完成一次有效测量（宽高为 0）。
     * 若当前不在过渡中且外部非沉浸，下一帧重新对齐当前形态，避免出现空白视频瓦片。
     */
    fun ensureValidBounds() {
        if (isImmersive || animationRunning() || mode == SurfaceMode.HIDDEN) return
        val lp = binding.playerCard.layoutParams as FrameLayout.LayoutParams
        if (binding.playerCard.isVisible &&
            (binding.playerCard.width <= 0 || binding.playerCard.height <= 0 || lp.width <= 0 || lp.height <= 0)
        ) {
            binding.root.post { if (!isImmersive && mode != SurfaceMode.HIDDEN) alignToCurrentSurface() }
        }
    }

    fun release() {
        binding.root.removeOnLayoutChangeListener(rootLayoutListener)
        handler.removeCallbacksAndMessages(null)
        cancelAnimator()
        infoTickerRunning = false
    }

    private fun requestContentInsets() {
        ViewCompat.requestApplyInsets(binding.root)
    }

    // ---------- 根坐标与动画 ----------

    private fun rectOfSlot(slot: View): Rect {
        val loc = IntArray(2)
        val rootLoc = IntArray(2)
        slot.getLocationInWindow(loc)
        binding.root.getLocationInWindow(rootLoc)
        val x = loc[0] - (rootLoc[0] + binding.root.paddingLeft)
        val y = loc[1] - (rootLoc[1] + binding.root.paddingTop)
        return Rect(x, y, x + slot.width, y + slot.height)
    }

    private fun miniRect(): Rect {
        val slot = binding.miniPlayer.miniTileSlot
        val rect = rectOfSlot(slot)
        if (slot.width <= 0 || slot.height <= 0) {
            return Rect(rect.left, rect.top, rect.left + dp(64f), rect.top + dp(40f))
        }
        return rect
    }

    private fun stageRect(): Rect {
        val slot = binding.nowPlayingPage.npVideoStageSlot
        val rect = rectOfSlot(slot)
        if (slot.width <= 0 || slot.height <= 0) {
            val margin = dp(16f)
            val width = (binding.root.width - binding.root.paddingLeft - binding.root.paddingRight - margin * 2).coerceAtLeast(1)
            val height = (width * 9f / 16f).roundToInt()
            return Rect(margin, rect.top, margin + width, rect.top + height)
        }
        return rect
    }

    private fun fullRect(): Rect = Rect(0, 0, binding.root.width.coerceAtLeast(1), binding.root.height.coerceAtLeast(1))

    private fun cancelAnimator() {
        animator?.removeAllUpdateListeners()
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
    }

    private fun applyCardRect(rect: Rect, radius: Float) {
        val lp = binding.playerCard.layoutParams as FrameLayout.LayoutParams
        lp.gravity = Gravity.TOP or Gravity.START
        lp.width = rect.width().coerceAtLeast(1)
        lp.height = rect.height().coerceAtLeast(1)
        lp.leftMargin = rect.left
        lp.topMargin = rect.top
        lp.rightMargin = 0
        lp.bottomMargin = 0
        binding.playerCard.layoutParams = lp
        binding.playerCard.radius = radius
        binding.playerCard.translationX = 0f
        binding.playerCard.translationY = 0f
        binding.playerCard.scaleX = 1f
        binding.playerCard.scaleY = 1f
    }

    private fun currentRect(): Rect {
        val lp = binding.playerCard.layoutParams as FrameLayout.LayoutParams
        val w = lp.width.coerceAtLeast(1)
        val h = lp.height.coerceAtLeast(1)
        return Rect(lp.leftMargin, lp.topMargin, lp.leftMargin + w, lp.topMargin + h)
    }

    private fun animateCardTo(
        target: Rect,
        endRadiusPx: Float,
        durationMs: Long,
        expanding: Boolean,
        resizeMode: Int,
        onEnd: (() -> Unit)? = null,
    ) {
        cancelAnimator()
        binding.playerView.setResizeMode(resizeMode)
        binding.playerCard.visibility = View.VISIBLE
        if (durationMs <= 0L || binding.playerCard.width <= 0) {
            applyCardRect(target, endRadiusPx)
            onEnd?.invoke()
            return
        }
        val start = currentRect()
        val startRadius = binding.playerCard.radius
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = if (expanding) expandInterpolator else collapseInterpolator
            addUpdateListener { valueAnimator ->
                val f = valueAnimator.animatedValue as Float
                // 逐帧在起止矩形之间插值，得到当前帧的位置与圆角
                val l = interpolateInt(start.left, target.left, f)
                val t = interpolateInt(start.top, target.top, f)
                val r = interpolateInt(start.right, target.right, f)
                val b = interpolateInt(start.bottom, target.bottom, f)
                applyCardRect(Rect(l, t, r, b), interpolateFloat(startRadius, endRadiusPx, f))
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) animator = null
                    if (!cancelled) {
                        applyCardRect(target, endRadiusPx)
                        onEnd?.invoke()
                    }
                }
            })
        }
        animator = anim
        anim.start()
    }

    /** 线性插值（整数）：以 [fraction] 在 [from] 与 [to] 之间取值。 */
    private fun interpolateInt(from: Int, to: Int, fraction: Float): Int =
        (from + (to - from) * fraction).roundToInt()

    /** 线性插值（浮点）：用于圆角半径过渡。 */
    private fun interpolateFloat(from: Float, to: Float, fraction: Float): Float =
        from + (to - from) * fraction

    // ---------- 普通形态 ----------

    fun hideSurface() {
        targetRequestId++
        cancelAnimator()
        mode = SurfaceMode.HIDDEN
        binding.playerCard.visibility = View.GONE
        setChromeVisible(false)
    }

    /** 折叠为迷你瓦片；从展开/全屏返回时播放 280ms 收起动画。 */
    fun collapseToMini(animated: Boolean = true) {
        targetRequestId++
        val request = targetRequestId
        val fromExpanded = mode == SurfaceMode.EXPANDED
        mode = SurfaceMode.MINI
        setChromeVisible(false)
        binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
        binding.miniPlayer.miniTileSlot.doOnLayout {
            if (request != targetRequestId || mode != SurfaceMode.MINI || isImmersive) return@doOnLayout
            val target = miniRect()
            val duration = if (animated && fromExpanded) 280L else 0L
            binding.playerCard.visibility = View.VISIBLE
            animateCardTo(
                target = target,
                endRadiusPx = 10f * density,
                durationMs = duration,
                expanding = false,
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT,
            )
        }
    }

    /** 从迷你栏/导航展开到播放页舞台；320ms 连续变形。 */
    fun expandToStage(animated: Boolean = true) {
        targetRequestId++
        val request = targetRequestId
        val hadCard = binding.playerCard.isVisible
        mode = SurfaceMode.EXPANDED
        setChromeVisible(false)
        binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
        binding.nowPlayingPage.npVideoStageSlot.doOnLayout {
            if (request != targetRequestId || mode != SurfaceMode.EXPANDED || isImmersive) return@doOnLayout
            val target = stageRect()
            val duration = if (animated && hadCard) 320L else 0L
            animateCardTo(
                target = target,
                endRadiusPx = 20f * density,
                durationMs = duration,
                expanding = true,
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT,
            )
        }
    }

    /** 已处于播放页时（如切换条目/旋转后）把卡片对齐舞台，不播放长动画。 */
    fun alignToCurrentSurface() {
        val request = ++targetRequestId
        if (isImmersive) {
            applyImmersiveBounds()
            return
        }
        when (mode) {
            SurfaceMode.HIDDEN -> Unit
            SurfaceMode.MINI -> binding.miniPlayer.root.doOnLayout { slot ->
                if (request != targetRequestId || mode != SurfaceMode.MINI || isImmersive) return@doOnLayout
                binding.playerCard.visibility = View.VISIBLE
                cancelAnimator()
                binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
                applyCardRect(miniRect(), 10f * density)
                slot.requestLayout()
            }
            SurfaceMode.EXPANDED -> binding.nowPlayingPage.npVideoStageSlot.doOnLayout { slot ->
                if (request != targetRequestId || mode != SurfaceMode.EXPANDED || isImmersive) return@doOnLayout
                binding.playerCard.visibility = View.VISIBLE
                cancelAnimator()
                binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
                applyCardRect(stageRect(), 20f * density)
                slot.requestLayout()
            }
            SurfaceMode.FULLSCREEN -> applyImmersiveBounds()
        }
    }

    // ---------- 全屏 / PiP ----------

    private fun applyImmersiveBounds() {
        cancelAnimator()
        binding.playerCard.visibility = View.VISIBLE
        if (isInPipMode || pipPreparing) {
            binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
            applyCardRect(fullRect(), 0f)
        } else {
            binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
            applyCardRect(fullRect(), 0f)
        }
    }

    fun setFullscreen(enabled: Boolean) {
        if (applyingFullscreen) return
        applyingFullscreen = true
        try {
            isFullscreen = enabled
            val request = ++targetRequestId
            if (enabled) {
                mode = SurfaceMode.FULLSCREEN
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                hideSystemBars()
            } else {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                showSystemBars()
                mode = SurfaceMode.EXPANDED
            }
            requestContentInsets()
            onImmersiveChanged()
            binding.root.post {
                if (request != targetRequestId) return@post
                if (enabled && isFullscreen) {
                    binding.playerCard.visibility = View.VISIBLE
                    chromeVisible = true
                    setChromeVisible(true)
                    animateCardTo(fullRect(), 0f, 220L, true, AspectRatioFrameLayout.RESIZE_MODE_FIT)
                    // 自动收起不再依赖变形动画的 onEnd：配置变化等路径会取消该动画。
                    scheduleAutoHide()
                } else if (!isFullscreen && !isInPipMode && !pipPreparing) {
                    setChromeVisible(false)
                    binding.nowPlayingPage.npVideoStageSlot.doOnLayout { slot ->
                        if (request != targetRequestId || isFullscreen || isImmersive) return@doOnLayout
                        binding.playerCard.visibility = View.VISIBLE
                        binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
                        animateCardTo(stageRect(), 20f * density, 200L, false, AspectRatioFrameLayout.RESIZE_MODE_FIT)
                        slot.requestLayout()
                    }
                }
            }
        } finally {
            applyingFullscreen = false
        }
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(activity.window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun showSystemBars() {
        WindowInsetsControllerCompat(activity.window, binding.root)
            .show(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
    }

    fun enterPipWhenPlayingVideo(): Boolean {
        val ctrl = controllerProvider() ?: return false
        return ctrl.isPlaying && ctrl.hasPlayableVideo() && enterPipMode(showError = false)
    }

    fun enterPipMode(showError: Boolean = true): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            if (showError) activity.snack(R.string.toast_pip_unsupported)
            return false
        }
        val ctrl = controllerProvider()
        if (ctrl == null || !ctrl.hasPlayableVideo()) return false
        val wasFullscreen = isFullscreen
        if (wasFullscreen) setFullscreen(false)
        pipPreparing = true
        cancelAnimator()
        requestContentInsets()
        setChromeVisible(false)
        applyImmersiveBounds()
        onImmersiveChanged()
        try {
            val ratio = pipAspectRatio(ctrl.videoSize)
            if (activity.enterPictureInPictureMode(buildPipParams(ratio, autoEnter = false))) return true
        } catch (_: Exception) {
        }
        pipPreparing = false
        if (wasFullscreen) {
            setFullscreen(true)
        } else {
            mode = SurfaceMode.EXPANDED
            requestContentInsets()
            onImmersiveChanged()
            binding.root.post { alignToCurrentSurface() }
        }
        if (showError) activity.snack(R.string.toast_pip_failed)
        return false
    }

    fun onPipModeChanged(inPip: Boolean) {
        val wasInPip = isInPipMode
        isInPipMode = inPip
        if (inPip) {
            pipExitPendingPause = false
            pipPreparing = false
            mode = SurfaceMode.FULLSCREEN
            setChromeVisible(false)
            applyImmersiveBounds()
            onImmersiveChanged()
        } else {
            pipPreparing = false
            if (wasInPip) pipExitPendingPause = true
            if (!isFullscreen) {
                showSystemBars()
                // 恢复目标形态由宿主按当前页面决定（restoreAfterPip），
                // 不能固定 EXPANDED：播放页可能从未布局，卡片会停在 PiP 全屏矩形上。
            }
            requestContentInsets()
            onImmersiveChanged()
            if (wasInPip) {
                binding.root.post {
                    if (isInPipMode) return@post
                    if (!isFullscreen) restoreAfterPip?.invoke() ?: collapseToMini(animated = false)
                }
            }
        }
    }

    fun refreshPipParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val ctrl = controllerProvider()
        val autoEnter = ctrl?.isPlaying == true && ctrl.hasPlayableVideo()
        try {
            activity.setPictureInPictureParams(
                buildPipParams(pipAspectRatio(ctrl?.videoSize), autoEnter = autoEnter)
            )
        } catch (_: Exception) {
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildPipParams(ratio: Rational, autoEnter: Boolean): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder().setAspectRatio(ratio)
        sourceRectHint()?.let { builder.setSourceRectHint(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setSeamlessResizeEnabled(true)
            builder.setAutoEnterEnabled(autoEnter)
        }
        return builder.build()
    }

    private fun sourceRectHint(): Rect? {
        val card = binding.playerCard
        if (card.visibility != View.VISIBLE || card.width <= 0 || card.height <= 0) return null
        val location = IntArray(2)
        card.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + card.width, location[1] + card.height)
    }

    fun onStarted() {
        // Activity 可能在小窗仍存在时经历 stop/start（例如锁屏），以系统状态为准恢复。
        isInPipMode = activity.isInPictureInPictureMode
        if (!isInPipMode) {
            pipPreparing = false
            pipExitPendingPause = false
        }
        if (isFullscreen && !isInPipMode) hideSystemBars()
        if (isFullscreen && !isInPipMode) {
            chromeVisible = true
            setChromeVisible(true)
        }
        refreshInfoBarContent()
        requestContentInsets()
        binding.root.post { alignToCurrentSurface() }
    }

    /** 回到前台：如果只是从小窗展开，不应把退出小窗当作关闭小窗来处理。 */
    fun onResumed() {
        pipExitPendingPause = false
    }

    fun onStopped() {
        handler.removeCallbacks(autoHideRunnable)
        val interactive = activity.getSystemService(PowerManager::class.java)?.isInteractive ?: true
        if (shouldPauseOnStopped(pipExitPendingPause, isInPipMode, interactive)) {
            controllerProvider()?.pause()
            isInPipMode = false
            pipPreparing = false
            pipExitPendingPause = false
            mode = SurfaceMode.EXPANDED
            requestContentInsets()
            onImmersiveChanged()
            binding.root.post { alignToCurrentSurface() }
        }
        setChromeVisible(false)
    }

    fun onConfigurationChanged() {
        binding.root.post {
            if (isImmersive) applyImmersiveBounds() else alignToCurrentSurface()
        }
    }

    // ---------- 全屏 chrome ----------

    fun setScrubbing(active: Boolean) {
        scrubbing = active
        if (active) {
            handler.removeCallbacks(autoHideRunnable)
            if (isFullscreen && chromeVisible) refreshInfoBarContent()
        } else if (isFullscreen && chromeVisible) {
            scheduleAutoHide()
        }
    }

    fun showChrome() {
        if (!isFullscreen || isInPipMode || pipPreparing) return
        setChromeVisible(true)
        scheduleAutoHide()
    }

    fun toggleChrome() {
        if (!isFullscreen || isInPipMode || pipPreparing) return
        if (chromeVisible) setChromeVisible(false) else showChrome()
    }

    private fun setChromeVisible(visible: Boolean) {
        val show = visible && isFullscreen && !isInPipMode && !pipPreparing
        chromeVisible = show
        val visibility = if (show) View.VISIBLE else View.GONE
        binding.playerChrome.fsTopBar.visibility = visibility
        binding.playerChrome.fsBottomPanel.visibility = visibility
        handler.removeCallbacks(autoHideRunnable)
        if (show) {
            refreshInfoBarContent()
            if (!infoTickerRunning) {
                infoTickerRunning = true
                handler.postDelayed(infoTick, INFO_TICK_MS)
            }
        } else if (infoTickerRunning) {
            infoTickerRunning = false
            handler.removeCallbacks(infoTick)
        }
    }

    /** 播放状态/缓冲变化时调用：暂停时保留 chrome，播放中重新排自动收起。 */
    fun onPlaybackStateChanged() {
        val ctrl = controllerProvider()
        val buffering = ctrl?.playbackState == androidx.media3.common.Player.STATE_BUFFERING
        binding.playerChrome.fsBuffering.visibility = if (buffering && isFullscreen) View.VISIBLE else View.GONE
        if (!isFullscreen || isInPipMode) return
        if (ctrl?.isPlaying == true) {
            scheduleAutoHide()
        } else {
            // 暂停：取消自动收起，并保持 chrome 当前显隐状态。
            // 手势/耳机暂停时若它已收起就保持收起（单击仍可呼出），
            // 用 chrome 按钮暂停时它本来可见，不做额外弹回。
            handler.removeCallbacks(autoHideRunnable)
        }
    }

    private fun scheduleAutoHide() {
        handler.removeCallbacks(autoHideRunnable)
        if (!isFullscreen || !chromeVisible || scrubbing) return
        val ctrl = controllerProvider()
        if (ctrl?.isPlaying == true) {
            handler.postDelayed(autoHideRunnable, AUTO_HIDE_MS)
        }
    }

    fun refreshInfoBarContent() {
        if (!isFullscreen || isInPipMode) return
        val ctrl = controllerProvider()
        val title = ctrl?.currentMediaItem?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() }
            ?: activity.getString(R.string.now_title_default)
        binding.playerChrome.fsTitle.text = title
        binding.playerChrome.fsClock.text = DateFormat.getTimeFormat(activity).format(Date())
        val percent = batteryPercent()
        binding.playerChrome.fsBattery.text = if (percent != null) {
            activity.getString(R.string.fullscreen_battery_percent, percent)
        } else {
            ""
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun batteryPercent(): Int? {
        val intent = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        return level * 100 / scale
    }

    private companion object {
        const val INFO_TICK_MS = 30_000L
        const val AUTO_HIDE_MS = 3_000L
    }
}
