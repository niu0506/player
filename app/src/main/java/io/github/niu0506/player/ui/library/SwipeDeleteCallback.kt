// 媒体库条目左滑删除：只负责手势判定与删除背景绘制，实际删除交给宿主。
package io.github.niu0506.player.ui.library

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import io.github.niu0506.player.R
import io.github.niu0506.player.model.MediaItemData
import kotlin.math.abs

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

    private val density = context.resources.displayMetrics.density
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

    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()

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
            val progress = (abs(visualDx) / dp(DELETE_REVEAL_WIDTH_DP)).coerceIn(0f, 1f)
            val rect = RectF(
                itemView.left.toFloat() + dp(8f),
                itemView.top.toFloat() + dp(2f),
                itemView.right.toFloat() - dp(8f),
                itemView.bottom.toFloat() - dp(2f),
            )
            val radius = dp(16f).toFloat()
            bgPaint.alpha = (255 * progress).toInt().coerceIn(0, 255)
            c.drawRoundRect(rect, radius, radius, bgPaint)
            if (progress > 0.25f) {
                val alpha = ((progress - 0.25f) / 0.75f).coerceIn(0f, 1f)
                val iconSize = dp(22f)
                val iconRight = itemView.right - dp(66f)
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
                c.drawText(deleteLabel, (iconRight + dp(8f)).toFloat(), baseline, textPaint)
                textPaint.alpha = 255
                bgPaint.alpha = 255
            }
            bgPaint.alpha = 255
        }
        super.onChildDraw(c, recyclerView, viewHolder, visualDx, dY, actionState, isCurrentlyActive)
    }
}
