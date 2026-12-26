package io.github.niu0506.player.ui.common

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import io.github.niu0506.player.R
import io.github.niu0506.player.data.formatTime
import kotlin.math.abs

/**
 * 墨光精确进度条：整宽 48dp 触摸区、按下即吸附、松手才 seek 一次。
 * 手指纵向离开轨道超过精细区阈值后进入 1/4 灵敏度细调，回到轨道附近恢复 1:1。
 * 不使用系统 SeekBar，以便在拖动中只更新目标时间而不触发抖动式的连续 seek。
 */
class PrecisionSeekBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var onSeek: ((Long) -> Unit)? = null
    var onScrubStateChanged: ((Boolean) -> Unit)? = null
    var onScrubChanged: ((Long) -> Unit)? = null

    private var durationMs: Long = 0L
    private var positionMs: Long = 0L
    private var bufferedMs: Long = 0L
    private var targetMs: Long = 0L

    private var dragging = false
    private var fineMode = false
    private var downX = 0f
    private var downY = 0f
    private var fineAnchorX = 0f
    private var fineAnchorTarget = 0L
    private var lastTickSecond = Long.MIN_VALUE

    private val density = resources.displayMetrics.density
    private val trackHeight = 4f * density
    private val trackHeightDragging = 6f * density
    private val horizontalInset = 8f * density
    private val fineZonePx = 48f * density
    private val thumbRadius = 7f * density

    private val colorOutline = ContextCompat.getColor(context, R.color.outline)
    private val colorOutlineStrong = ContextCompat.getColor(context, R.color.outline_strong)
    private val colorPlayback = ContextCompat.getColor(context, R.color.playback)
    private val colorPrimary = ContextCompat.getColor(context, R.color.primary)
    private val colorSurface = ContextCompat.getColor(context, R.color.bg)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /** 播放器回报状态时调用；用户拖动期间不会覆盖目标时间。 */
    fun setPlaybackState(position: Long, duration: Long, buffered: Long = 0L) {
        val safeDuration = duration.coerceAtLeast(0L)
        val safePosition = if (safeDuration > 0) position.coerceIn(0L, safeDuration) else position.coerceAtLeast(0L)
        val changed = safeDuration != durationMs || (!dragging && safePosition != positionMs) ||
            buffered != bufferedMs
        durationMs = safeDuration
        bufferedMs = buffered.coerceIn(0L, safeDuration)
        if (!dragging) {
            positionMs = safePosition
            targetMs = safePosition
        }
        if (changed) invalidate()
    }

    val isDragging: Boolean
        get() = dragging

    private fun trackLeft(): Float = paddingLeft + horizontalInset

    private fun trackRight(): Float = width - paddingRight - horizontalInset

    private fun trackWidth(): Float = (trackRight() - trackLeft()).coerceAtLeast(1f)

    private fun timeForX(x: Float): Long {
        if (durationMs <= 0L) return 0L
        val fraction = ((x - trackLeft()) / trackWidth()).coerceIn(0f, 1f)
        return (durationMs * fraction).toLong().coerceIn(0L, durationMs)
    }

    private fun updateScrubTarget(target: Long, fine: Boolean) {
        val clamped = target.coerceIn(0L, durationMs.coerceAtLeast(0L))
        if (fine && durationMs > 0L) {
            val sec = clamped / 1000
            if (lastTickSecond != Long.MIN_VALUE && sec != lastTickSecond &&
                abs(sec - lastTickSecond) >= 1
            ) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            lastTickSecond = sec
        }
        if (clamped != targetMs) {
            targetMs = clamped
            onScrubChanged?.invoke(clamped)
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = (48f * density).toInt() + paddingTop + paddingBottom
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        val width = resolveSize(suggestedMinimumWidth.coerceAtLeast((48f * density).toInt()), widthMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = trackLeft()
        val right = trackRight()
        val centerY = height / 2f + (paddingTop - paddingBottom) / 2f
        val trackH = if (dragging) trackHeightDragging else trackHeight
        val top = centerY - trackH / 2f
        val bottom = centerY + trackH / 2f
        val radius = trackH / 2f
        val fraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val bufferedFraction = if (durationMs > 0L) (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val displayPosition = if (dragging) targetMs else positionMs
        val displayFraction = if (durationMs > 0L) (displayPosition.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

        // 轨道
        paint.color = colorOutline
        rect.set(left, top, right, bottom)
        canvas.drawRoundRect(rect, radius, radius, paint)

        // 缓冲段（本地文件通常等于已缓冲；有值时以略浅的中性色显示）
        if (bufferedFraction > fraction && durationMs > 0L) {
            paint.color = colorOutlineStrong
            val bx = left + (right - left) * bufferedFraction
            rect.set(left, top, bx, bottom)
            canvas.drawRoundRect(rect, radius, radius, paint)
        }

        // 已播段
        if (displayFraction > 0f) {
            paint.color = colorPlayback
            val px = left + (right - left) * displayFraction
            rect.set(left, top, px.coerceAtLeast(left + trackH), bottom)
            canvas.drawRoundRect(rect, radius, radius, paint)
        }

        // 滑块：仅在拖动或键盘/无障碍焦点时显示
        if (dragging || isFocused) {
            val thumbX = left + (right - left) * displayFraction
            val outerRadius = if (dragging) thumbRadius * 1.25f + 3f * density else thumbRadius + 2f * density
            paint.color = colorSurface
            canvas.drawCircle(thumbX, centerY, outerRadius, paint)
            paint.color = colorPrimary
            canvas.drawCircle(thumbX, centerY, if (dragging) thumbRadius * 1.25f else thumbRadius, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (durationMs <= 0L) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                fineMode = false
                downX = event.x
                downY = event.y
                lastTickSecond = Long.MIN_VALUE
                targetMs = timeForX(event.x)
                isPressed = true
                onScrubStateChanged?.invoke(true)
                onScrubChanged?.invoke(targetMs)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                val vertical = abs(event.y - downY)
                val wantFine = vertical > fineZonePx
                if (wantFine && !fineMode) {
                    fineMode = true
                    fineAnchorX = event.x
                    fineAnchorTarget = targetMs
                    lastTickSecond = targetMs / 1000
                } else if (!wantFine && fineMode) {
                    fineMode = false
                }
                if (durationMs > 0L) {
                    if (fineMode) {
                        val dx = event.x - fineAnchorX
                        val delta = (dx / trackWidth()) * durationMs / FINE_SENSITIVITY
                        updateScrubTarget(fineAnchorTarget + delta.toLong(), fine = true)
                    } else {
                        updateScrubTarget(timeForX(event.x), fine = false)
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!dragging) return super.onTouchEvent(event)
                val finalTarget = if (fineMode) targetMs else timeForX(event.x)
                finishDrag(cancelled = false)
                onSeek?.invoke(finalTarget.coerceIn(0L, durationMs.coerceAtLeast(0L)))
                performClick()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    finishDrag(cancelled = true)
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun finishDrag(cancelled: Boolean) {
        dragging = false
        fineMode = false
        isPressed = false
        lastTickSecond = Long.MIN_VALUE
        targetMs = positionMs
        onScrubStateChanged?.invoke(false)
        if (cancelled) onScrubChanged?.invoke(positionMs)
        invalidate()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            info.stateDescription = "已播放 ${formatTime(positionMs)}，共 ${formatTime(durationMs)}"
        }
        if (durationMs > 0L) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.a11y_seek_fwd_10, "快进 10 秒"))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.a11y_seek_back_10, "快退 10 秒"))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.a11y_seek_fwd_60, "快进 1 分钟"))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.a11y_seek_back_60, "快退 1 分钟"))
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (durationMs > 0L) {
            val delta = when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, R.id.a11y_seek_fwd_10 -> 10_000L
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, R.id.a11y_seek_back_10 -> -10_000L
                R.id.a11y_seek_fwd_60 -> 60_000L
                R.id.a11y_seek_back_60 -> -60_000L
                else -> 0L
            }
            if (delta != 0L) {
                val target = (positionMs + delta).coerceIn(0L, durationMs)
                onSeek?.invoke(target)
                return true
            }
        }
        return super.performAccessibilityAction(action, arguments)
    }

    private companion object {
        const val FINE_SENSITIVITY = 4f
    }
}
