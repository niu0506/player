package io.github.niu0506.player.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import io.github.niu0506.player.MediaItemData
import io.github.niu0506.player.R
import io.github.niu0506.player.formatTime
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
    private var downY = 0f
    private var fineAnchorX = 0f
    private var fineAnchorTarget = 0L

    /** 退出细调后改用相对映射：以重锚点为基准 1:1 跟随，避免切回绝对映射时目标突跳。 */
    private var relativeMode = false
    private var relativeAnchorX = 0f
    private var relativeAnchorTarget = 0L

    /** 松手后的期望位置：播放器位置追上它（或超时）之前继续显示，避免滑块回弹。 */
    private var pendingTargetMs: Long? = null
    private var pendingDeadlineMs = 0L

    private var lastTickSecond = Long.MIN_VALUE

    private val density = resources.displayMetrics.density
    private val trackHeight = 4f * density
    private val trackHeightDragging = 6f * density
    private val horizontalInset = 8f * density
    private val fineZonePx = 48f * density
    private val thumbRadius = 7f * density

    /** 是否使用播放页深色媒体 chrome 配色（轨道 / 进度 / 滑块）。 */
    private var mediaPalette = false
    private var colorOutline = 0
    private var colorOutlineStrong = 0
    private var colorPlayback = 0
    private var colorThumbRing = 0
    private var colorThumbCore = 0

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        resolveColors()
    }

    /** 播放页 / 全屏控制栏使用深色媒体 chrome 配色；默认跟随主题色板。 */
    fun setMediaPalette(enabled: Boolean) {
        if (mediaPalette == enabled) return
        mediaPalette = enabled
        resolveColors()
        invalidate()
    }

    private fun resolveColors() {
        if (mediaPalette) {
            colorOutline = ContextCompat.getColor(context, R.color.media_track)
            colorOutlineStrong = ContextCompat.getColor(context, R.color.media_track_buffered)
            colorPlayback = ContextCompat.getColor(context, R.color.media_playback)
            colorThumbRing = ContextCompat.getColor(context, R.color.media_thumb_ring)
            colorThumbCore = Color.WHITE
        } else {
            colorOutline = ContextCompat.getColor(context, R.color.outline)
            colorOutlineStrong = ContextCompat.getColor(context, R.color.outline_strong)
            colorPlayback = ContextCompat.getColor(context, R.color.playback)
            colorThumbRing = ContextCompat.getColor(context, R.color.bg)
            colorThumbCore = ContextCompat.getColor(context, R.color.primary)
        }
    }

    /** 播放器回报状态时调用；用户拖动期间不会覆盖目标时间。 */
    fun setPlaybackState(position: Long, duration: Long, buffered: Long = 0L) {
        val safeDuration = duration.coerceAtLeast(0L)
        val safePosition = if (safeDuration > 0) position.coerceIn(0L, safeDuration) else position.coerceAtLeast(0L)
        val durationChanged = safeDuration != durationMs
        val changed = durationChanged || (!dragging && safePosition != positionMs) ||
            buffered != bufferedMs
        durationMs = safeDuration
        bufferedMs = buffered.coerceIn(0L, safeDuration)
        if (!dragging) {
            positionMs = safePosition
            val pending = pendingTargetMs
            if (pending == null || durationChanged) {
                // 无期望位置，或换条目导致时长变化：直接跟随播放器
                pendingTargetMs = null
                targetMs = safePosition
            } else {
                val settled = abs(safePosition - pending) <= PENDING_TOLERANCE_MS ||
                    SystemClock.uptimeMillis() >= pendingDeadlineMs
                if (settled) {
                    pendingTargetMs = null
                    targetMs = safePosition
                } else {
                    // 播放器还没追上松手时的目标：继续显示期望位置，避免先跳回旧位置再跳到目标
                    targetMs = pending
                }
            }
        }
        if (changed) invalidate()
    }

    /** 当前应当显示的位置：拖动中为拖动目标，松手后为尚未被播放器追上的期望位置。 */
    val displayPositionMs: Long
        get() = if (dragging) targetMs else (pendingTargetMs ?: positionMs)

    val isDragging: Boolean
        get() = dragging

    private fun trackLeft(): Float = paddingLeft + horizontalInset

    private fun trackRight(): Float = width - paddingRight - horizontalInset

    private fun trackWidth(): Float = (trackRight() - trackLeft()).coerceAtLeast(1f)

    /** 进度比例对应的轨道内 x 坐标（相对本 View 左缘），供进度预览卡对齐滑块使用。 */
    fun fractionToX(fraction: Float): Float =
        trackLeft() + trackWidth() * fraction.coerceIn(0f, 1f)

    private fun timeForX(x: Float): Long {
        if (durationMs <= 0L) return 0L
        val fraction = ((x - trackLeft()) / trackWidth()).coerceIn(0f, 1f)
        return (durationMs * fraction).toLong().coerceIn(0L, durationMs)
    }

    private fun updateScrubTarget(target: Long, fine: Boolean) {
        val clamped = target.coerceIn(0L, durationMs.coerceAtLeast(0L))
        if (fine && durationMs > 0L) {
            val sec = clamped / 1000
            if (lastTickSecond != Long.MIN_VALUE && sec != lastTickSecond) {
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
        val displayPosition = displayPositionMs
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
            paint.color = colorThumbRing
            canvas.drawCircle(thumbX, centerY, outerRadius, paint)
            paint.color = colorThumbCore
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
                relativeMode = false
                downY = event.y
                lastTickSecond = Long.MIN_VALUE
                pendingTargetMs = null
                targetMs = timeForX(event.x)
                isPressed = true
                onScrubStateChanged?.invoke(true)
                onScrubChanged?.invoke(targetMs)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                handleDragMove(event)
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!dragging) return super.onTouchEvent(event)
                // 目标位置始终由 MOVE 维护（含细调与重锚后的相对映射），松手直接采用
                val finalTarget = targetMs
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

    /** 拖动中：维护细调状态与目标时间（细调 1/4 灵敏度、退出细调后重锚成相对映射）。 */
    private fun handleDragMove(event: MotionEvent) {
        val wantFine = abs(event.y - downY) > fineZonePx
        if (wantFine && !fineMode) {
            fineMode = true
            fineAnchorX = event.x
            fineAnchorTarget = targetMs
            lastTickSecond = targetMs / 1000
        } else if (!wantFine && fineMode) {
            fineMode = false
            // 退出细调：以当前目标为基准重锚成相对映射，
            // 直接切回绝对映射会让目标时间瞬间跳到手指 x 对应的位置，细调成果被吞掉
            relativeMode = true
            relativeAnchorX = event.x
            relativeAnchorTarget = targetMs
        }
        if (durationMs <= 0L) return
        when {
            fineMode -> {
                val delta = ((event.x - fineAnchorX) / trackWidth()) * durationMs / FINE_SENSITIVITY
                updateScrubTarget(fineAnchorTarget + delta.toLong(), fine = true)
            }
            relativeMode -> {
                val delta = ((event.x - relativeAnchorX) / trackWidth()) * durationMs
                updateScrubTarget(relativeAnchorTarget + delta.toLong(), fine = false)
            }
            else -> updateScrubTarget(timeForX(event.x), fine = false)
        }
    }

    private fun finishDrag(cancelled: Boolean) {
        dragging = false
        fineMode = false
        relativeMode = false
        isPressed = false
        lastTickSecond = Long.MIN_VALUE
        if (cancelled) {
            pendingTargetMs = null
            targetMs = positionMs
            onScrubChanged?.invoke(positionMs)
        } else {
            // 松手后保留目标位置，直到播放器回报的位置追上它（或超时），
            // 否则滑块会先跳回拖动前的位置，等播放器生效后再跳一次
            pendingTargetMs = targetMs
            pendingDeadlineMs = SystemClock.uptimeMillis() + PENDING_TIMEOUT_MS
        }
        onScrubStateChanged?.invoke(false)
        invalidate()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.stateDescription = context.getString(
            R.string.a11y_progress_state,
            formatTime(positionMs),
            formatTime(durationMs),
        )
        if (durationMs > 0L) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    R.id.a11y_seek_fwd_10,
                    context.getString(R.string.a11y_seek_forward_10),
                )
            )
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    R.id.a11y_seek_back_10,
                    context.getString(R.string.a11y_seek_backward_10),
                )
            )
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    R.id.a11y_seek_fwd_60,
                    context.getString(R.string.a11y_seek_forward_60),
                )
            )
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    R.id.a11y_seek_back_60,
                    context.getString(R.string.a11y_seek_backward_60),
                )
            )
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

        /** 播放器位置与期望位置相差在此以内即视为已追上。 */
        const val PENDING_TOLERANCE_MS = 500L

        /** 期望位置最长保留时间：播放器迟迟不回报时不再僵持。 */
        const val PENDING_TIMEOUT_MS = 800L
    }
}

// 媒体库条目左滑删除：只负责手势判定与删除背景绘制，实际删除交给宿主。

/** 媒体库条目左滑删除回调：只做手势判定与删除背景绘制，实际删除交给宿主。 */
internal class SwipeDeleteCallback(
    private val context: Context,
    private val recycler: RecyclerView,
    private val canSwipe: () -> Boolean,
    private val mediaAt: (Int) -> MediaItemData?,
    private val onRowReset: (Int) -> Unit,
    private val onDeleteRequested: (String) -> Unit,
) : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
    private companion object {
        const val SWIPE_DELETE_DELAY_MS = 220L
        const val DELETE_REVEAL_WIDTH_DP = 96f
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.error_container)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.on_error_container)
        // 用 applyDimension 换算 sp→px：Android 14 起 scaledDensity 不再可靠地反映应用字号
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 14f, context.resources.displayMetrics,
        )
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val deleteLabel = context.getString(R.string.delete)

    override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
        if (viewHolder !is LibraryAdapter.MediaVH) return 0
        if (!canSwipe()) return 0
        return makeMovementFlags(0, ItemTouchHelper.LEFT)
    }

    override fun isItemViewSwipeEnabled(): Boolean = canSwipe()

    override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder) = false

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
        val pos = viewHolder.bindingAdapterPosition
        if (pos == RecyclerView.NO_POSITION) return
        val item = mediaAt(pos) ?: return
        val uri = item.uri.toString()
        // 先让 ItemTouchHelper 完成滑出结算并把行复位，再弹确认；否则条目会停在滑出位置。
        recycler.post { onRowReset(pos) }
        recycler.postDelayed({ onDeleteRequested(uri) }, SWIPE_DELETE_DELAY_MS)
    }

    override fun onChildDraw(
        c: Canvas,
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        dX: Float,
        dY: Float,
        actionState: Int,
        isCurrentlyActive: Boolean,
    ) {
        val itemView = viewHolder.itemView
        // 仅手指仍按住时绘制滑动背景与位移；松手后由确认对话框接管，行立即复位。
        val visualDx = if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && !isCurrentlyActive) 0f else dX
        if (visualDx < 0f) {
            val progress = (abs(visualDx) / context.dpPx(DELETE_REVEAL_WIDTH_DP)).coerceIn(0f, 1f)
            val rect = RectF(
                itemView.left.toFloat() + context.dpPx(8f),
                itemView.top.toFloat() + context.dpPx(2f),
                itemView.right.toFloat() - context.dpPx(8f),
                itemView.bottom.toFloat() - context.dpPx(2f),
            )
            val radius = context.dpPx(16f).toFloat()
            bgPaint.alpha = (255 * progress).toInt().coerceIn(0, 255)
            c.drawRoundRect(rect, radius, radius, bgPaint)
            if (progress > 0.25f) {
                val alpha = ((progress - 0.25f) / 0.75f).coerceIn(0f, 1f)
                val iconSize = context.dpPx(22f)
                val iconRight = itemView.right - context.dpPx(66f)
                val iconTop = itemView.top + (itemView.height - iconSize) / 2
                val icon = ContextCompat.getDrawable(context, R.drawable.ic_trash)?.mutate()
                if (icon != null) {
                    icon.setTint(textPaint.color)
                    icon.alpha = (255 * alpha).toInt()
                    icon.setBounds(iconRight - iconSize, iconTop, iconRight, iconTop + iconSize)
                    icon.draw(c)
                }
                textPaint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
                val fm = textPaint.fontMetrics
                val baseline = itemView.top + itemView.height / 2f - (fm.ascent + fm.descent) / 2f
                c.drawText(deleteLabel, (iconRight + context.dpPx(8f)).toFloat(), baseline, textPaint)
                textPaint.alpha = 255
            }
            bgPaint.alpha = 255
        }
        super.onChildDraw(c, recyclerView, viewHolder, visualDx, dY, actionState, isCurrentlyActive)
    }
}
