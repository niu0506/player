package io.github.niu0506.player.ui.nowplaying

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DimenRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import io.github.niu0506.player.R
import io.github.niu0506.player.data.formatTime
import io.github.niu0506.player.databinding.ItemQueueBinding
import io.github.niu0506.player.domain.queueDragAnchorIndex
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.mediaKey
import io.github.niu0506.player.ui.common.ShapeBackgrounds
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 播放队列底部抽屉：完整权威顺序、当前项高亮、拖拽把手与无障碍上移/下移动作。
 * 拖拽过程中只改本地副本，松手时提交被移动条目的 URI key；随机播放开启时禁用拖拽。
 */
internal fun AppCompatActivity.showQueueSheet(
    items: List<MediaItemData>,
    currentUri: String?,
    shuffleEnabled: Boolean,
    immersive: Boolean,
    onPlayItem: (MediaItemData) -> Unit,
    onMoveCommitted: (fromKey: String, toKey: String) -> Unit,
    onGoLibrary: () -> Unit,
): BottomSheetDialog {
    val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_Player_BottomSheet)
    val density = resources.displayMetrics.density
    fun dp(v: Float): Int = (v * density).roundToInt()
    fun dimen(@DimenRes id: Int): Int = resources.getDimensionPixelSize(id)
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ShapeBackgrounds.bottomSheet(this@showQueueSheet)
        setPadding(0, 0, 0, dimen(R.dimen.space_20))
    }
    val handle = View(this).apply { background = ShapeBackgrounds.sheetHandle(this@showQueueSheet) }
    root.addView(handle, LinearLayout.LayoutParams(
        dimen(R.dimen.sheet_handle_width),
        dimen(R.dimen.sheet_handle_height),
    ).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        topMargin = dimen(R.dimen.sheet_handle_top_margin)
    })
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dimen(R.dimen.space_20), dimen(R.dimen.space_12), dimen(R.dimen.space_20), dimen(R.dimen.space_4))
    }
    val title = TextView(this).apply {
        text = getString(R.string.queue_title)
        setTextAppearance(R.style.TextAppearance_Player_Headline)
    }
    header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    val count = TextView(this).apply {
        text = getString(R.string.queue_count, items.size)
        setTextAppearance(R.style.TextAppearance_Player_MonoCaption)
        setTextColor(ContextCompat.getColor(this@showQueueSheet, R.color.text_secondary))
    }
    header.addView(count)
    root.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    val helper = TextView(this).apply {
        text = getString(if (shuffleEnabled) R.string.queue_shuffle_helper else R.string.queue_helper)
        setTextAppearance(R.style.TextAppearance_Player_Body)
        setTextColor(ContextCompat.getColor(this@showQueueSheet, R.color.text_tertiary))
        setPadding(dimen(R.dimen.space_20), 0, dimen(R.dimen.space_20), dimen(R.dimen.space_8))
    }
    root.addView(helper, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    fun configureWindow() {
        dialog.window?.let { window ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            }
        }
    }

    if (items.isEmpty()) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24f), dp(18f), dp(24f), dp(26f))
        }
        val icon = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_empty_media)
            layoutParams = LinearLayout.LayoutParams(dp(82f), dp(82f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        box.addView(icon)
        box.addView(TextView(this).apply {
            text = getString(R.string.queue_empty_title)
            textSize = 18f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(ContextCompat.getColor(this@showQueueSheet, R.color.text_primary))
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(16f) })
        box.addView(TextView(this).apply {
            text = getString(R.string.queue_empty_body)
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(this@showQueueSheet, R.color.text_secondary))
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8f) })
        val action = TextView(this).apply {
            text = getString(R.string.queue_empty_action)
            textSize = 14f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(ContextCompat.getColor(this@showQueueSheet, R.color.on_primary_container))
            background = ShapeBackgrounds.tonalPill(this@showQueueSheet)
            minHeight = dp(48f)
            minWidth = dp(48f)
            setPadding(dp(24f), dp(12f), dp(24f), dp(12f))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dialog.dismiss()
                onGoLibrary()
            }
        }
        box.addView(
            action,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(22f) },
        )
        root.addView(box)
    } else {
        val adapter = QueueAdapter(
            items = items.toMutableList(),
            currentUri = currentUri,
            shuffleEnabled = shuffleEnabled,
            onPlayItem = { item ->
                dialog.dismiss()
                onPlayItem(item)
            },
        )
        val recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@showQueueSheet)
            this.adapter = adapter
            itemAnimator = null
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(0, dp(2f), 0, dp(8f))
        }
        val maxListHeight = (resources.displayMetrics.heightPixels * 0.72f).roundToInt()
        val rowHeight = resources.getDimensionPixelSize(R.dimen.row_queue_height)
        val desiredHeight = (items.size * rowHeight + dp(12f)).coerceAtMost(maxListHeight)
        root.addView(recycler, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, desiredHeight))

        val touchCallback = object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            private var dragKey: String? = null
            private var dragFrom: Int = RecyclerView.NO_POSITION

            override fun isLongPressDragEnabled(): Boolean = false
            override fun isItemViewSwipeEnabled(): Boolean = false
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                if (shuffleEnabled) return false
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                adapter.moveLocal(from, to, refreshRange = false)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder is QueueAdapter.VH) {
                    val pos = viewHolder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        dragFrom = pos
                        dragKey = adapter.keyAt(pos)
                        viewHolder.itemView.elevation = dp(6f).toFloat()
                        viewHolder.itemView.scaleX = 1.02f
                        viewHolder.itemView.scaleY = 1.02f
                        viewHolder.itemView.background = ShapeBackgrounds.queueLifted(this@showQueueSheet)
                        viewHolder.binding.qDrag.imageTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(this@showQueueSheet, R.color.primary)
                        )
                        viewHolder.itemView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    }
                } else if (actionState == ItemTouchHelper.ACTION_STATE_IDLE) {
                    val key = dragKey
                    val from = dragFrom
                    dragKey = null
                    dragFrom = RecyclerView.NO_POSITION
                    if (key != null) {
                        val to = adapter.indexOfKey(key)
                        val anchor = queueDragAnchorIndex(from, to)
                        val anchorKey = anchor?.let(adapter::keyAt)
                        if (anchorKey != null) {
                            onMoveCommitted(key, anchorKey)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                recycler.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                            }
                        }
                        // 只刷新移动区间两端：全表 notifyItemRangeChanged 会重绑所有可见行
                        recycler.post {
                            val lo = minOf(from, to)
                            val hi = maxOf(from, to)
                            if (lo != RecyclerView.NO_POSITION && hi != RecyclerView.NO_POSITION) {
                                adapter.notifyItemRangeChanged(lo, hi - lo + 1)
                            }
                        }
                    }
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.elevation = 0f
                viewHolder.itemView.scaleX = 1f
                viewHolder.itemView.scaleY = 1f
                val pos = viewHolder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) adapter.notifyItemChanged(pos)
            }
        }
        val touchHelper = ItemTouchHelper(touchCallback)
        touchHelper.attachToRecyclerView(recycler)
        adapter.startDrag = { holder -> if (!shuffleEnabled) touchHelper.startDrag(holder) }
        adapter.onAccessibilityMove = { from, to ->
            if (!shuffleEnabled && to in items.indices) {
                val fromKey = adapter.keyAt(from)
                val toKey = adapter.keyAt(to)
                if (fromKey != null && toKey != null) {
                    adapter.moveLocal(from, to)
                    onMoveCommitted(fromKey, toKey)
                    // 用显式的通知事件而不是已弃用的 announceForAccessibility：
                    // 后者在部分 ROM 上会被静默忽略，显式事件能保证 TalkBack 播报。
                    val message = getString(R.string.queue_moved_announcement, to + 1, items.size)
                    // 通知事件：obtain(int) 在 API 33 起弃用、无参构造在 API 30 起可用，
                    // minSdk 24 必须分版本处理，否则老版本直接抛 NoSuchMethodError。
                    val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                    } else {
                        @Suppress("DEPRECATION")
                        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                    }
                    event.apply {
                        contentDescription = message
                        className = RecyclerView::class.java.name
                        packageName = recycler.context.packageName
                    }
                    recycler.sendAccessibilityEventUnchecked(event)
                }
            }
        }
    }

    dialog.setContentView(root)
    configureWindow()
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
    dialog.show()
    try {
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    } catch (_: Exception) {
        // 某些系统版本上 behavior 状态设置失败不影响展示。
    }
    if (immersive) {
        dialog.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }
    return dialog
}

private class QueueAdapter(
    private val items: MutableList<MediaItemData>,
    currentUri: String?,
    private val shuffleEnabled: Boolean,
    private val onPlayItem: (MediaItemData) -> Unit,
) : RecyclerView.Adapter<QueueAdapter.VH>() {

    var startDrag: ((RecyclerView.ViewHolder) -> Unit)? = null
    var onAccessibilityMove: ((from: Int, to: Int) -> Unit)? = null

    private val currentKey = currentUri?.let { mediaKey(it).value }

    fun keyAt(position: Int): String? = items.getOrNull(position)?.let { mediaKey(it.uri).value }

    fun indexOfKey(key: String): Int = items.indexOfFirst { mediaKey(it.uri).value == key }

    /** 仅移动本地副本并发出精确的 notifyItemMoved；提交由拖拽结束时统一完成。 */
    fun moveLocal(from: Int, to: Int, refreshRange: Boolean = true) {
        if (from !in items.indices || to !in items.indices) return
        val moved = items.removeAt(from)
        items.add(to, moved)
        notifyItemMoved(from, to)
        if (refreshRange) notifyItemRangeChanged(0, items.size)
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemQueueBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position], position)
    }

    inner class VH(val binding: ItemQueueBinding) : RecyclerView.ViewHolder(binding.root) {
        private fun currentPosition(): Int = bindingAdapterPosition
        private val a11yDelegate = object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                val pos = currentPosition()
                if (pos == RecyclerView.NO_POSITION) return
                info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                    R.id.a11y_queue_up, binding.root.context.getString(R.string.queue_move_up)
                ))
                info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                    R.id.a11y_queue_down, binding.root.context.getString(R.string.queue_move_down)
                ))
            }

            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                val pos = currentPosition()
                if (pos == RecyclerView.NO_POSITION) return super.performAccessibilityAction(host, action, args)
                return when (action) {
                    R.id.a11y_queue_up -> {
                        if (pos > 0) {
                            onAccessibilityMove?.invoke(pos, pos - 1)
                        }
                        true
                    }
                    R.id.a11y_queue_down -> {
                        if (pos < items.size - 1) {
                            onAccessibilityMove?.invoke(pos, pos + 1)
                        }
                        true
                    }
                    else -> super.performAccessibilityAction(host, action, args)
                }
            }
        }

        init {
            ViewCompat.setAccessibilityDelegate(binding.qRoot, a11yDelegate)
            binding.qRoot.setOnClickListener {
                val pos = currentPosition()
                val item = items.getOrNull(pos) ?: return@setOnClickListener
                onPlayItem(item)
            }
            // 拖拽由 QueueDragHandle 自身处理：它在抬起且位移小于阈值时回调 performClick，
            // 因此无需在外部挂 OnTouchListener，也不会触发 ClickableViewAccessibility 警告。
            binding.qDragTouch.onDragStart = { startDrag?.invoke(this) }
        }

        fun bind(item: MediaItemData, position: Int) {
            val context = binding.root.context
            val key = mediaKey(item.uri).value
            val isCurrent = key == currentKey
            binding.qRoot.background = if (isCurrent) {
                ShapeBackgrounds.queueCurrent(context)
            } else {
                ShapeBackgrounds.sheetOptionRipple(context)
            }
            // 当前项是 playback_container 面板，文字必须用 on_playback_container
            // （深 10.81:1 / 浅 9.05:1）。
            val contentColor = ContextCompat.getColor(
                context,
                if (isCurrent) R.color.on_playback_container else R.color.text_primary,
            )
            val secondaryColor = ContextCompat.getColor(
                context,
                if (isCurrent) R.color.on_playback_container else R.color.text_tertiary,
            )
            binding.qTitle.text = item.name
            binding.qTitle.setTextColor(contentColor)
            binding.qTitle.setTypeface(
                Typeface.create("sans-serif-medium", if (isCurrent) Typeface.BOLD else Typeface.NORMAL)
            )
            binding.qDuration.text = if (item.duration > 0) formatTime(item.duration) else ""
            binding.qDuration.setTextColor(secondaryColor)
            binding.qIndex.text = String.format(Locale.US, "%02d", position + 1)
            binding.qIndex.setTextColor(secondaryColor)
            binding.qIndex.visibility = if (isCurrent) View.GONE else View.VISIBLE
            binding.qBars.visibility = if (isCurrent) View.VISIBLE else View.GONE
            val handleColor = if (shuffleEnabled) R.color.text_disabled else R.color.outline_strong
            binding.qDrag.imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, if (isCurrent && !shuffleEnabled) R.color.on_playback_container else handleColor)
            )
            binding.qDragTouch.dragEnabled = !shuffleEnabled
            binding.qDragTouch.isEnabled = !shuffleEnabled
            binding.qDragTouch.alpha = if (shuffleEnabled) 0.35f else 1f
            binding.qDragTouch.contentDescription = context.getString(R.string.queue_drag_desc, item.name)
            // TalkBack 行级描述：曲名 + 时长 + 序号 + 当前播放态，
            // 不能只给曲名——覆盖子文本后序号/时长/当前态都不可见。
            binding.qRoot.contentDescription = buildString {
                append(item.name)
                if (item.duration > 0) {
                    append("，")
                    append(formatTime(item.duration))
                }
                append("，")
                append(context.getString(R.string.queue_item_position, position + 1))
                if (isCurrent) {
                    append("，")
                    append(context.getString(R.string.queue_item_current))
                }
            }
            binding.qRoot.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
    }
}
