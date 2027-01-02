package io.github.niu0506.player.ui

import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Rational
import android.view.View
import android.widget.FrameLayout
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
import io.github.niu0506.player.shouldPauseOnStopped

/**
 * 单一播放画面宿主控制器。
 *
 * PlayerView 只在根布局中实例化一次；迷你瓦片、播放页舞台、全屏与 PiP 过渡只改变
 * MaterialCardView 的位置/尺寸/圆角与缩放模式，不把 TextureView 在容器之间来回挂载，
 * 因而解码与 SurfaceTexture 不重建。竖屏播放页的播放控件由页面直接绑定 MediaController，
 * 全屏 chrome 由本控制器负责显隐、自动收起与信息刷新。
 *
 * 几何计算与变形动画见 [PlayerSurfaceGeometry]，全屏控制栏见 [PlayerSurfaceChrome]
 * （两者定义在同一个 PlayerSurfaceGeometry.kt 文件中）。
 */
@UnstableApi
class PlayerSurfaceController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val controllerProvider: () -> MediaController?,
    private val onImmersiveChanged: () -> Unit,
    /** 根布局 inset 变化（键盘升降、系统栏显隐）时回调：外壳据此重算底部留白。 */
    private val onRootInsetsChanged: () -> Unit = {},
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
    private var targetRequestId = 0
    private var applyingFullscreen = false

    /** 进入全屏前的请求方向，退出全屏时原样写回。 */
    private var previousOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    /** 首帧迟迟不来时的兜底：不再让遮罩一直盖着画面。 */
    private val firstFrameFallback = Runnable { onFirstFrameRendered() }

    private val geometry = PlayerSurfaceGeometry(binding)
    private val chrome = PlayerSurfaceChrome(
        activity = activity,
        binding = binding,
        controllerProvider = controllerProvider,
        isFullscreen = { isFullscreen },
        isInPipMode = { isInPipMode },
        isPipBusy = { isInPipMode || pipPreparing },
        handler = handler,
    )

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
            onRootInsetsChanged()
            insets
        }
        binding.root.addOnLayoutChangeListener(rootLayoutListener)
    }

    fun animationRunning(): Boolean = geometry.animationRunning()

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
        geometry.cancel()
        chrome.cancelAutoHide()
    }

    private fun requestContentInsets() {
        ViewCompat.requestApplyInsets(binding.root)
    }

    // ---------- 普通形态 ----------

    fun hideSurface() {
        targetRequestId++
        geometry.cancel()
        mode = SurfaceMode.HIDDEN
        binding.playerCard.visibility = View.GONE
        chrome.setVisible(false)
    }

    /** 折叠为迷你瓦片；从展开/全屏返回时播放 280ms 收起动画。 */
    fun collapseToMini(animated: Boolean = true) {
        targetRequestId++
        val request = targetRequestId
        val fromExpanded = mode == SurfaceMode.EXPANDED
        mode = SurfaceMode.MINI
        chrome.setVisible(false)
        binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
        binding.miniPlayer.miniTileSlot.doOnLayout {
            if (request != targetRequestId || mode != SurfaceMode.MINI || isImmersive) return@doOnLayout
            val target = geometry.miniRect()
            val duration = if (animated && fromExpanded) 280L else 0L
            binding.playerCard.visibility = View.VISIBLE
            geometry.animateCardTo(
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
        chrome.setVisible(false)
        binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
        binding.nowPlayingPage.npVideoStageSlot.doOnLayout {
            if (request != targetRequestId || mode != SurfaceMode.EXPANDED || isImmersive) return@doOnLayout
            val target = geometry.stageRect()
            val duration = if (animated && hadCard) 320L else 0L
            geometry.animateCardTo(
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
                geometry.cancel()
                binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
                geometry.applyCardRect(geometry.miniRect(), 10f * density)
                slot.requestLayout()
            }
            SurfaceMode.EXPANDED -> binding.nowPlayingPage.npVideoStageSlot.doOnLayout { slot ->
                if (request != targetRequestId || mode != SurfaceMode.EXPANDED || isImmersive) return@doOnLayout
                binding.playerCard.visibility = View.VISIBLE
                geometry.cancel()
                binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
                geometry.applyCardRect(geometry.stageRect(), 20f * density)
                slot.requestLayout()
            }
            SurfaceMode.FULLSCREEN -> applyImmersiveBounds()
        }
    }

    // ---------- 全屏 / PiP ----------

    private fun applyImmersiveBounds() {
        geometry.cancel()
        binding.playerCard.visibility = View.VISIBLE
        if (isInPipMode || pipPreparing) {
            binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
            geometry.applyCardRect(geometry.fullRect(), 0f)
        } else {
            binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
            geometry.applyCardRect(geometry.fullRect(), 0f)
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
                // 方向按视频比例决定：竖屏视频保持竖置，否则 9:16 在横屏下只剩中间一条；
                // 退出时写回进入前的方向，而不是一律 UNSPECIFIED（自动旋转关闭时会立刻转回）。
                previousOrientation = activity.requestedOrientation
                val size = controllerProvider()?.videoSize
                activity.requestedOrientation = fullscreenOrientation(
                    width = size?.width ?: 0,
                    height = size?.height ?: 0,
                )
                hideSystemBars()
            } else {
                activity.requestedOrientation = previousOrientation
                showSystemBars()
                mode = SurfaceMode.EXPANDED
            }
            requestContentInsets()
            onImmersiveChanged()
            binding.root.post {
                if (request != targetRequestId) return@post
                if (enabled && isFullscreen) {
                    enterFullscreenChrome(request)
                } else if (!isFullscreen && !isInPipMode && !pipPreparing) {
                    exitFullscreenChrome(request)
                }
            }
        } finally {
            applyingFullscreen = false
        }
    }

    /** 进入全屏：卡片变形完成后控制栏才淡入，避免控制栏跟着 16:9 小卡片一起被拉伸。 */
    private fun enterFullscreenChrome(request: Int) {
        binding.playerCard.visibility = View.VISIBLE
        chrome.setVisible(false)
        geometry.animateCardTo(
            geometry.fullRect(), 0f, FULLSCREEN_MORPH_MS, true, AspectRatioFrameLayout.RESIZE_MODE_FIT
        )
        // 自动收起不再依赖变形动画结束回调：配置变化等路径会取消该动画。
        handler.postDelayed({
            if (request == targetRequestId && isFullscreen && !isInPipMode) chrome.show()
        }, FULLSCREEN_MORPH_MS)
    }

    /** 退出全屏：先让控制栏淡出，淡出结束后才开始收起变形。 */
    private fun exitFullscreenChrome(request: Int) {
        chrome.setVisible(false, animate = true)
        handler.postDelayed({
            if (request != targetRequestId || isFullscreen || isImmersive) return@postDelayed
            binding.nowPlayingPage.npVideoStageSlot.doOnLayout { slot ->
                if (request != targetRequestId || isFullscreen || isImmersive) return@doOnLayout
                binding.playerCard.visibility = View.VISIBLE
                binding.playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
                geometry.animateCardTo(
                    geometry.stageRect(), 20f * density, 200L, false, AspectRatioFrameLayout.RESIZE_MODE_FIT
                )
                slot.requestLayout()
            }
        }, CHROME_FADE_OUT_MS)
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
        val ctrl = controllerProvider()
        if (ctrl == null || !ctrl.hasPlayableVideo()) return false
        val wasFullscreen = isFullscreen
        if (wasFullscreen) setFullscreen(false)
        pipPreparing = true
        geometry.cancel()
        requestContentInsets()
        chrome.setVisible(false)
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
            chrome.setVisible(false)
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
        val ctrl = controllerProvider()
        val autoEnter = ctrl?.isPlaying == true && ctrl.hasPlayableVideo()
        try {
            activity.setPictureInPictureParams(
                buildPipParams(pipAspectRatio(ctrl?.videoSize), autoEnter = autoEnter)
            )
        } catch (_: Exception) {
        }
    }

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
            chrome.setVisible(true)
        }
        chrome.refreshInfoBarContent()
        requestContentInsets()
        binding.root.post { alignToCurrentSurface() }
    }

    /** 回到前台：如果只是从小窗展开，不应把退出小窗当作关闭小窗来处理。 */
    fun onResumed() {
        pipExitPendingPause = false
    }

    fun onStopped() {
        chrome.cancelAutoHide()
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
        chrome.setVisible(false)
    }

    fun onConfigurationChanged() {
        binding.root.post {
            if (isImmersive) applyImmersiveBounds() else alignToCurrentSurface()
        }
    }

    // ---------- 全屏 chrome（委托给 PlayerSurfaceChrome） ----------

    fun setScrubbing(active: Boolean) = chrome.setScrubbing(active)

    fun showChrome() = chrome.show()

    fun toggleChrome() = chrome.toggle()

    /** 播放状态/缓冲变化时调用：暂停时保留 chrome，播放中重新排自动收起。 */
    fun onPlaybackStateChanged() {
        val ctrl = controllerProvider()
        val buffering = ctrl?.playbackState == androidx.media3.common.Player.STATE_BUFFERING
        // 缓冲指示不只服务全屏：播放页舞台起播/卡顿时同样需要反馈；
        // 迷你瓦片太小用文字 + 进度线呼吸代替（见 PlaybackUiController.setMiniBuffering）。
        val showSpinner = buffering && !isInPipMode && !pipPreparing &&
            (mode == SurfaceMode.EXPANDED || mode == SurfaceMode.FULLSCREEN)
        binding.playerChrome.fsBuffering.visibility = if (showSpinner) View.VISIBLE else View.GONE
        if (!isFullscreen || isInPipMode) return
        if (ctrl?.isPlaying == true) {
            chrome.scheduleAutoHide()
        } else {
            // 暂停：取消自动收起，并保持 chrome 当前显隐状态。
            // 手势/耳机暂停时若它已收起就保持收起（单击仍可呼出），
            // 用 chrome 按钮暂停时它本来可见，不做额外弹回。
            chrome.cancelAutoHide()
        }
    }

    /** 换条目：先盖一层媒体黑，首帧渲染后淡入，避免首帧硬切。 */
    fun onMediaItemChanged() {
        val fade = binding.playerFirstFrameFade
        fade.animate().cancel()
        fade.alpha = 1f
        fade.visibility = View.VISIBLE
        handler.removeCallbacks(firstFrameFallback)
        handler.postDelayed(firstFrameFallback, FIRST_FRAME_FALLBACK_MS)
    }

    /** 首帧已渲染：200ms 淡出遮罩。 */
    fun onFirstFrameRendered() {
        val fade = binding.playerFirstFrameFade
        if (fade.visibility != View.VISIBLE) return
        handler.removeCallbacks(firstFrameFallback)
        fade.animate()
            .alpha(0f)
            .setDuration(FIRST_FRAME_FADE_MS)
            .withEndAction { if (fade.alpha <= 0f) fade.visibility = View.GONE }
            .start()
    }

    fun refreshInfoBarContent() = chrome.refreshInfoBarContent()

    private companion object {
        /** 首帧淡入时长。 */
        const val FIRST_FRAME_FADE_MS = 200L

        /** 首帧迟迟不来的兜底时间：到点后不再让遮罩盖着画面。 */
        const val FIRST_FRAME_FALLBACK_MS = 1_500L

        /** 进入全屏的卡片变形时长：控制栏在它结束后才淡入。 */
        const val FULLSCREEN_MORPH_MS = 220L

        /** 退出全屏时控制栏的淡出时长：淡出结束后才开始收起变形。 */
        const val CHROME_FADE_OUT_MS = 140L
    }
}
