package io.github.niu0506.player.ui

import android.graphics.Typeface
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import io.github.niu0506.player.MediaItemData
import io.github.niu0506.player.R
import io.github.niu0506.player.databinding.ItemQueueBinding
import io.github.niu0506.player.formatTime
import io.github.niu0506.player.mediaKey
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 播放队列底部抽屉：展示完整权威顺序与当前项高亮，点击条目切换播放。
 */
internal fun AppCompatActivity.showQueueSheet(
    items: List<MediaItemData>,
    currentUri: String?,
    immersive: Boolean,
    onPlayItem: (MediaItemData) -> Unit,
    onGoLibrary: () -> Unit,
): BottomSheetDialog {
    val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_Player_BottomSheet)
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ShapeBackgrounds.bottomSheet(this@showQueueSheet)
        setPadding(0, 0, 0, dimenPx(R.dimen.space_20))
    }
    val handle = View(this).apply { background = ShapeBackgrounds.sheetHandle(this@showQueueSheet) }
    root.addView(handle, LinearLayout.LayoutParams(
        dimenPx(R.dimen.sheet_handle_width),
        dimenPx(R.dimen.sheet_handle_height),
    ).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        topMargin = this@showQueueSheet.dimenPx(R.dimen.sheet_handle_top_margin)
    })
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dimenPx(R.dimen.space_20), dimenPx(R.dimen.space_12), dimenPx(R.dimen.space_20), dimenPx(R.dimen.space_4))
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

    if (items.isEmpty()) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dpPx(24f), dpPx(18f), dpPx(24f), dpPx(26f))
        }
        val icon = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_empty_media)
            layoutParams = LinearLayout.LayoutParams(dpPx(82f), dpPx(82f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        box.addView(icon)
        box.addView(TextView(this).apply {
            text = getString(R.string.queue_empty_title)
            gravity = Gravity.CENTER
            setTextAppearance(R.style.TextAppearance_Player_Headline)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = this@showQueueSheet.dpPx(16f) })
        box.addView(TextView(this).apply {
            text = getString(R.string.queue_empty_body)
            gravity = Gravity.CENTER
            setTextAppearance(R.style.TextAppearance_Player_Body)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = this@showQueueSheet.dpPx(8f) })
        val action = TextView(this).apply {
            text = getString(R.string.queue_empty_action)
            gravity = Gravity.CENTER
            setTextAppearance(R.style.TextAppearance_Player_BodyStrong)
            setTextColor(ContextCompat.getColor(this@showQueueSheet, R.color.on_primary_container))
            background = ShapeBackgrounds.tonalPill(this@showQueueSheet)
            minHeight = dpPx(48f)
            minWidth = dpPx(48f)
            setPadding(dpPx(24f), dpPx(12f), dpPx(24f), dpPx(12f))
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
            ).apply { topMargin = this@showQueueSheet.dpPx(22f) },
        )
        root.addView(box)
    } else {
        val adapter = QueueAdapter(
            items = items,
            currentUri = currentUri,
            onPlayItem = { item ->
                dialog.dismiss()
                onPlayItem(item)
            },
        )
        val recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@showQueueSheet)
            this.adapter = adapter
            // 点击切换后给出移动反馈；关闭内容动画，避免整行重绘闪烁
            itemAnimator = DefaultItemAnimator().apply {
                supportsChangeAnimations = false
                moveDuration = 180L
            }
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(0, dpPx(2f), 0, dpPx(8f))
        }
        val maxListHeight = (resources.displayMetrics.heightPixels * 0.72f).roundToInt()
        val rowHeight = resources.getDimensionPixelSize(R.dimen.row_queue_height)
        val desiredHeight = (items.size * rowHeight + dpPx(12f)).coerceAtMost(maxListHeight)
        root.addView(recycler, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, desiredHeight))
        // 打开时把当前播放项滚到视区三分之一处：长队列里它可能完全在可视区外
        recycler.post {
            val index = adapter.currentIndex()
            if (index >= 0) {
                (recycler.layoutManager as? LinearLayoutManager)
                    ?.scrollToPositionWithOffset(index, recycler.height / 3)
            }
        }
    }

    // 抽屉是独立窗口：底部自己避让系统导航栏，否则最后一行会被手势条 / 三键导航压住
    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
        val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        root.setPadding(0, 0, 0, dimenPx(R.dimen.space_20) + navBottom)
        insets
    }

    dialog.setContentView(root)
    dialog.showExpanded(immersive, WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
    ViewCompat.requestApplyInsets(root)
    return dialog
}

private class QueueAdapter(
    private val items: List<MediaItemData>,
    currentUri: String?,
    private val onPlayItem: (MediaItemData) -> Unit,
) : RecyclerView.Adapter<QueueAdapter.VH>() {

    private val currentKey = currentUri?.let { mediaKey(it).value }

    /** 当前播放项在队列中的位置；没有当前项时返回 -1。 */
    fun currentIndex(): Int =
        if (currentKey == null) -1 else items.indexOfFirst { mediaKey(it.uri).value == currentKey }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemQueueBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position], position)
    }

    inner class VH(val binding: ItemQueueBinding) : RecyclerView.ViewHolder(binding.root) {
        init {
            binding.qRoot.setOnClickListener {
                val pos = bindingAdapterPosition
                val item = items.getOrNull(pos) ?: return@setOnClickListener
                onPlayItem(item)
            }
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
            binding.qTitle.setTextAppearance(R.style.TextAppearance_Player_BodyStrong)
            binding.qTitle.setTextColor(contentColor)
            if (isCurrent) binding.qTitle.setTypeface(binding.qTitle.typeface, Typeface.BOLD)
            binding.qDuration.text = if (item.duration > 0) formatTime(item.duration) else ""
            binding.qDuration.setTextColor(secondaryColor)
            binding.qIndex.text = String.format(Locale.US, "%02d", position + 1)
            binding.qIndex.setTextColor(secondaryColor)
            binding.qIndex.visibility = if (isCurrent) View.GONE else View.VISIBLE
            binding.qBars.visibility = if (isCurrent) View.VISIBLE else View.GONE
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
