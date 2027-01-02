package io.github.niu0506.player.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.BatteryManager
import android.os.Handler
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import io.github.niu0506.player.R
import io.github.niu0506.player.databinding.ActivityMainBinding
import java.util.Date
import kotlin.math.roundToInt

// 播放画面卡的几何计算与变形动画，以及全屏控制栏的显隐、信息栏与电量刷新。

/** 画面卡在根布局坐标系中的矩形计算与过渡动画。 */
@UnstableApi
@Suppress("TooManyFunctions")
internal class PlayerSurfaceGeometry(
    private val binding: ActivityMainBinding,
) {
    private var animator: ValueAnimator? = null

    private val expandInterpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    private val collapseInterpolator = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)

    fun animationRunning(): Boolean = animator?.isRunning == true

    fun rectOfSlot(slot: View): Rect {
        val loc = IntArray(2)
        val rootLoc = IntArray(2)
        slot.getLocationInWindow(loc)
        binding.root.getLocationInWindow(rootLoc)
        val x = loc[0] - (rootLoc[0] + binding.root.paddingLeft)
        val y = loc[1] - (rootLoc[1] + binding.root.paddingTop)
        return Rect(x, y, x + slot.width, y + slot.height)
    }

    fun miniRect(): Rect {
        val slot = binding.miniPlayer.miniTileSlot
        val rect = rectOfSlot(slot)
        if (slot.width <= 0 || slot.height <= 0) {
            val context = binding.root.context
            return Rect(rect.left, rect.top, rect.left + context.dpPx(64f), rect.top + context.dpPx(40f))
        }
        return rect
    }

    fun stageRect(): Rect {
        val slot = binding.nowPlayingPage.npVideoStageSlot
        val rect = rectOfSlot(slot)
        if (slot.width <= 0 || slot.height <= 0) {
            val margin = binding.root.context.dpPx(16f)
            val width = (binding.root.width - binding.root.paddingLeft - binding.root.paddingRight - margin * 2).coerceAtLeast(1)
            val height = (width * 9f / 16f).roundToInt()
            return Rect(margin, rect.top, margin + width, rect.top + height)
        }
        return rect
    }

    fun fullRect(): Rect = Rect(0, 0, binding.root.width.coerceAtLeast(1), binding.root.height.coerceAtLeast(1))

    fun cancel() {
        animator?.removeAllUpdateListeners()
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
    }

    fun applyCardRect(rect: Rect, radius: Float) {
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

    fun animateCardTo(
        target: Rect,
        endRadiusPx: Float,
        durationMs: Long,
        expanding: Boolean,
        resizeMode: Int,
    ) {
        cancel()
        binding.playerView.setResizeMode(resizeMode)
        binding.playerCard.visibility = View.VISIBLE
        if (durationMs <= 0L || binding.playerCard.width <= 0) {
            applyCardRect(target, endRadiusPx)
            return
        }
        val start = currentRect()
        val startRadius = binding.playerCard.radius
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = if (expanding) expandInterpolator else collapseInterpolator
            addUpdateListener { valueAnimator ->
                val f = valueAnimator.animatedValue as Float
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
                    }
                }
            })
        }
        animator = anim
        anim.start()
    }

    private fun interpolateInt(from: Int, to: Int, fraction: Float): Int =
        (from + (to - from) * fraction).roundToInt()

    private fun interpolateFloat(from: Float, to: Float, fraction: Float): Float =
        from + (to - from) * fraction
}

// 全屏播放 chrome：显隐、自动收起、信息栏与电量刷新。

/** 全屏控制栏的显隐状态与自动收起计时。 */
@UnstableApi
internal class PlayerSurfaceChrome(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val controllerProvider: () -> MediaController?,
    private val isFullscreen: () -> Boolean,
    private val isInPipMode: () -> Boolean,
    private val isPipBusy: () -> Boolean,
    private val handler: Handler,
) {
    private var chromeVisible = false
    private var scrubbing = false
    private var infoTickerRunning = false

    private val autoHideRunnable = Runnable {
        if (isFullscreen() && !isPipBusy() && !scrubbing) setVisible(false)
    }

    private val infoTick = object : Runnable {
        override fun run() {
            refreshInfoBarContent()
            if (isFullscreen() && chromeVisible && !isInPipMode()) {
                handler.postDelayed(this, INFO_TICK_MS)
            } else {
                infoTickerRunning = false
            }
        }
    }

    fun setScrubbing(active: Boolean) {
        scrubbing = active
        if (active) {
            handler.removeCallbacks(autoHideRunnable)
            if (isFullscreen() && chromeVisible) refreshInfoBarContent()
        } else if (isFullscreen() && chromeVisible) {
            scheduleAutoHide()
        }
    }

    fun show() {
        if (!isFullscreen() || isPipBusy()) return
        setVisible(true, animate = true)
        scheduleAutoHide()
    }

    fun toggle() {
        if (!isFullscreen() || isPipBusy()) return
        if (chromeVisible) setVisible(false, animate = true) else show()
    }

    /**
     * 控制栏显隐。
     *
     * [animate] 为 true 时走 180ms 淡入（顶栏 -8dp / 底栏 +8dp 位移）与 140ms 淡出，
     * 淡出结束后才真正 GONE；形态切换（收起 / 展开 / 小窗）仍走瞬时路径。
     */
    fun setVisible(visible: Boolean, animate: Boolean = false) {
        val show = visible && isFullscreen() && !isPipBusy()
        chromeVisible = show
        handler.removeCallbacks(autoHideRunnable)
        applyChromeVisibility(show, animate)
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

    private fun applyChromeVisibility(show: Boolean, animate: Boolean) {
        val top = binding.playerChrome.fsTopBar
        val bottom = binding.playerChrome.fsBottomPanel
        val offset = activity.dpPx(8f).toFloat()
        listOf(top to -offset, bottom to offset).forEach { [view, dy] ->
            view.animate().cancel()
            if (show) {
                view.visibility = View.VISIBLE
                if (animate) {
                    view.alpha = 0f
                    view.translationY = dy
                    view.animate().alpha(1f).translationY(0f).setDuration(CHROME_IN_MS).start()
                } else {
                    view.alpha = 1f
                    view.translationY = 0f
                }
            } else if (view.isVisible) {
                if (animate) {
                    view.animate().alpha(0f).translationY(dy)
                        .setDuration(CHROME_OUT_MS)
                        .withEndAction {
                            if (!chromeVisible) {
                                view.visibility = View.GONE
                                view.alpha = 1f
                                view.translationY = 0f
                            }
                        }
                        .start()
                } else {
                    view.visibility = View.GONE
                    view.alpha = 1f
                    view.translationY = 0f
                }
            }
        }
    }

    fun cancelAutoHide() {
        handler.removeCallbacks(autoHideRunnable)
    }

    fun scheduleAutoHide() {
        handler.removeCallbacks(autoHideRunnable)
        if (!isFullscreen() || !chromeVisible || scrubbing) return
        val ctrl = controllerProvider()
        if (ctrl?.isPlaying == true) {
            handler.postDelayed(autoHideRunnable, AUTO_HIDE_MS)
        }
    }

    fun refreshInfoBarContent() {
        if (!isFullscreen() || isInPipMode()) return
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
        const val CHROME_IN_MS = 180L
        const val CHROME_OUT_MS = 140L
    }
}

// 轨道选择面板：把 Media3 轨道状态映射为可选列表并回写覆盖参数。

/** 轨道选择面板控制器：把 Media3 轨道状态映射为单选列表并回写覆盖参数。 */
@UnstableApi
internal class TrackSelectionController(
    private val activity: AppCompatActivity,
    private val controllerProvider: () -> MediaController?,
    private val immersive: () -> Boolean,
    private val onTrackChanged: () -> Unit,
) {
    private data class TrackOption(
        val label: String,
        val override: TrackSelectionOverride? = null,
        val disabled: Boolean = false,
    )

    private data class OptionsResult(
        val options: List<TrackOption>,
        val selectedIndex: Int,
        val concreteCount: Int,
    )

    fun show(trackType: Int, @StringRes titleRes: Int) {
        val ctrl = controllerProvider() ?: return
        val params = ctrl.trackSelectionParameters
        val result = buildOptions(ctrl, params, trackType)
        if (result.concreteCount == 0) {
            showEmpty(titleRes)
            return
        }
        activity.showSingleChoiceSheet(
            title = activity.getString(titleRes),
            options = result.options.map { it.label },
            selectedIndex = result.selectedIndex,
            immersive = immersive(),
        ) { index -> applyOption(ctrl, params, trackType, result.options[index]) }
    }

    private fun showEmpty(titleRes: Int) {
        // 没有可选轨道：在面板内显示空态，不用底部提示打断
        activity.showSingleChoiceSheet(
            title = activity.getString(titleRes),
            options = emptyList(),
            selectedIndex = 0,
            immersive = immersive(),
            emptyHint = activity.getString(R.string.track_empty_hint),
            onSelected = {},
        )
    }

    private fun buildOptions(
        ctrl: MediaController,
        params: TrackSelectionParameters,
        trackType: Int,
    ): OptionsResult {
        val disabled = params.disabledTrackTypes.contains(trackType)
        val override = params.overrides.values.firstOrNull { it.type == trackType }
        val options = mutableListOf<TrackOption>()
        // 字幕可关闭；音轨不提供关闭，避免静音后难恢复
        if (trackType == C.TRACK_TYPE_TEXT) {
            options += TrackOption(activity.getString(R.string.track_off), disabled = true)
        }
        options += TrackOption(activity.getString(R.string.track_auto))
        val autoIndex = options.lastIndex
        var selectedIndex = if (disabled) 0 else autoIndex
        var concreteCount = 0
        for (group in ctrl.currentTracks.groups) {
            if (group.type != trackType || !group.isSupported) continue
            for (trackIndex in 0 until group.length) {
                if (!group.isTrackSupported(trackIndex)) continue
                concreteCount++
                val optionIndex = options.size
                options += TrackOption(
                    label = formatTrackLabel(
                        group.getTrackFormat(trackIndex),
                        activity.getString(R.string.track_fallback, concreteCount),
                    ),
                    override = TrackSelectionOverride(group.mediaTrackGroup, trackIndex),
                )
                if (isTrackSelected(group, trackIndex, override)) selectedIndex = optionIndex
            }
        }
        return OptionsResult(options, selectedIndex, concreteCount)
    }

    private fun isTrackSelected(
        group: Tracks.Group,
        trackIndex: Int,
        override: TrackSelectionOverride?,
    ): Boolean = if (override != null) {
        override.mediaTrackGroup == group.mediaTrackGroup &&
            override.trackIndices.firstOrNull() == trackIndex
    } else {
        group.isTrackSelected(trackIndex)
    }

    private fun applyOption(
        ctrl: MediaController,
        params: TrackSelectionParameters,
        trackType: Int,
        option: TrackOption,
    ) {
        val newParams = params.buildUpon().apply {
            when {
                option.disabled -> {
                    clearOverridesOfType(trackType)
                    setTrackTypeDisabled(trackType, true)
                }
                option.override != null -> {
                    setTrackTypeDisabled(trackType, false)
                    setOverrideForType(option.override)
                }
                else -> {
                    clearOverridesOfType(trackType)
                    setTrackTypeDisabled(trackType, false)
                }
            }
        }.build()
        ctrl.trackSelectionParameters = newParams
        onTrackChanged()
    }
}

/** 轨道名称：优先用媒体自带的标签 / 语言，其次编码与 MIME，最后回退到序号文案。 */
internal fun formatTrackLabel(format: Format, fallback: String): String {
    val named = listOfNotNull(
        format.label?.takeIf { it.isNotBlank() },
        format.language?.takeIf { it.isNotBlank() && it != "und" },
    ).distinct()
    if (named.isNotEmpty()) return named.joinToString(" · ")
    return format.codecs?.substringBefore('.')?.takeIf { it.isNotBlank() }
        ?: format.sampleMimeType?.takeIf { it.isNotBlank() }
        ?: fallback
}
