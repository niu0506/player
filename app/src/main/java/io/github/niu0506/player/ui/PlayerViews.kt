package io.github.niu0506.player.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.withStyledAttributes
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import io.github.niu0506.player.MediaItemData
import io.github.niu0506.player.R
import io.github.niu0506.player.databinding.ItemQueueBinding
import io.github.niu0506.player.formatTime
import io.github.niu0506.player.mediaKey
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * 应用内的两个轻量自定义 View，以及视频行缩略图缓存 MediaThumbnails。
 * ============================================================
 * 两个 View 彼此独立、每个只有 60–80 行，共用同一套构造签名与资源读取方式，
 * 因此归到一个文件里，避免两个「导入区 + 类注释」占据过半篇幅。
 *
 * 布局中的全限定名不受文件名影响：
 *   io.github.niu0506.player.ui.common.AudioSigilView
 *   io.github.niu0506.player.ui.common.RatioFrameLayout
 *
 * 更重的 PrecisionSeekBar（触摸/绘制/无障碍三段逻辑）仍单独成文。
 */

/**
 * 音频声纹图形：由文件名 / URI 确定性生成 9 根竖条，保持静态、不伪造实时频谱。
 */
class AudioSigilView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.playback)
    }
    private val rect = RectF()
    private var heights: FloatArray = DEFAULT_PROFILE.copyOf()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setSeed(seed: String) {
        var h = seed.hashCode()
        if (h == 0) h = 0x5f3759df
        val result = FloatArray(BAR_COUNT)
        for (i in 0 until BAR_COUNT) {
            // 简单整数混合，保证同一文件名每次得到同一组高度；中心偏高，形成声纹轮廓。
            h = h * 31 + i * 17
            val v = ((h ushr 8) and 0xFF) / 255f
            val centerBias = 1f - abs(i - (BAR_COUNT - 1) / 2f) / BAR_COUNT * 0.9f
            result[i] = (0.24f + 0.72f * v * centerBias).coerceIn(0.22f, 0.98f)
        }
        heights = result
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val availW = width - paddingLeft - paddingRight
        val availH = height - paddingTop - paddingBottom
        if (availW <= 0 || availH <= 0) return
        val barCount = heights.size
        val gap = 6f * density
        val barWidth = ((availW - gap * (barCount - 1)) / barCount).coerceAtMost(8f * density).coerceAtLeast(2f * density)
        val totalWidth = barWidth * barCount + gap * (barCount - 1)
        var x = paddingLeft + (availW - totalWidth) / 2f
        val centerY = paddingTop + availH / 2f
        for (fraction in heights) {
            val barH = (availH * fraction).coerceAtLeast(barWidth)
            rect.set(x, centerY - barH / 2f, x + barWidth, centerY + barH / 2f)
            val r = barWidth / 2f
            canvas.drawRoundRect(rect, r, r, paint)
            x += barWidth + gap
        }
    }

    private companion object {
        const val BAR_COUNT = 9
        val DEFAULT_PROFILE = floatArrayOf(0.34f, 0.58f, 0.82f, 0.46f, 0.96f, 0.72f, 0.40f, 0.88f, 0.36f)
    }
}

/**
 * 按固定宽高比测量自身高度的容器。
 *
 * 为什么需要它：
 * 原播放页视频舞台写死 `201dp` 高、宽度却是「屏宽 − 32dp」。在 1080×2400 的机器上
 * 实际是 379.4 × 201.1dp ≈ 1.89:1，而视频是 16:9（1.78:1），`resize_mode="fit"`
 * 就会在舞台内留下左右黑边；换到平板或横屏时比例偏差更明显。
 *
 * 用 `app:aspectRatio` 声明比例后，高度始终由宽度推出，任何屏宽下都与视频比例一致。
 *
 * 注意：本 View 只负责测量。真实画面由 PlayerSurfaceController 把同一个 PlayerView
 * 变形到这个槽位的矩形上，所以槽位尺寸变了，动画终点会自动跟着变。
 */
class RatioFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    /** 宽高比 = width / height。16:9 传 16f / 9f。<= 0 表示不约束。 */
    var aspectRatio: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    init {
        attrs?.let {
            context.withStyledAttributes(it, R.styleable.RatioFrameLayout) {
                aspectRatio = getFloat(R.styleable.RatioFrameLayout_aspectRatio, 0f)
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (aspectRatio <= 0f) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        if (widthMode == MeasureSpec.UNSPECIFIED || width <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val height = (width / aspectRatio).toInt().coerceAtLeast(1)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }
}

/**
 * 视频行缩略图：只读、异步、采样、内存 LruCache，失败记入负缓存避免滚动风暴。
 * 使用应用已有的媒体读取权限，不新增任何权限。
 */
internal object MediaThumbnails {
    private const val MAX_CACHE_BYTES = 12 * 1024 * 1024
    private const val MAX_EDGE_PX = 256

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val failed: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val executor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 同步取缓存命中；未命中返回 null。 */
    fun cached(key: String): Bitmap? = cache.get(key)

    fun isFailed(key: String): Boolean = failed.contains(key)

    fun load(context: Context, uriString: String, onReady: (Bitmap?) -> Unit) {
        val key = mediaKey(uriString).value
        cache.get(key)?.let {
            onReady(it)
            return
        }
        if (failed.contains(key)) {
            onReady(null)
            return
        }
        val appContext = context.applicationContext
        executor.execute {
            val bitmap = runCatching { decode(appContext, uriString.toUri()) }.getOrNull()
            if (bitmap != null) {
                cache.put(key, bitmap)
                mainHandler.post { onReady(bitmap) }
            } else {
                failed.add(key)
                mainHandler.post { onReady(null) }
            }
        }
    }

    @SuppressLint("NewApi", "ObsoleteSdkInt")
    private fun decode(context: Context, uri: Uri): Bitmap? {
        var bitmap: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                context.contentResolver.loadThumbnail(uri, Size(160, 110), null)
            }.getOrNull()
        } else {
            null
        }
        if (bitmap == null) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                bitmap = retriever.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                    // 释放失败不影响缩略图结果。
                }
            }
        }
        val source = bitmap ?: return null
        val maxEdge = maxOf(source.width, source.height)
        if (maxEdge <= MAX_EDGE_PX) return source
        val scale = MAX_EDGE_PX.toFloat() / maxEdge
        val scaled = source.scale(
            (source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1),
        )
        if (scaled !== source) source.recycle()
        return scaled
    }
}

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
            itemAnimator = null
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(0, dpPx(2f), 0, dpPx(8f))
        }
        val maxListHeight = (resources.displayMetrics.heightPixels * 0.72f).roundToInt()
        val rowHeight = resources.getDimensionPixelSize(R.dimen.row_queue_height)
        val desiredHeight = (items.size * rowHeight + dpPx(12f)).coerceAtMost(maxListHeight)
        root.addView(recycler, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, desiredHeight))
    }

    dialog.setContentView(root)
    dialog.showExpanded(immersive, WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
    return dialog
}

private class QueueAdapter(
    private val items: List<MediaItemData>,
    currentUri: String?,
    private val onPlayItem: (MediaItemData) -> Unit,
) : RecyclerView.Adapter<QueueAdapter.VH>() {

    private val currentKey = currentUri?.let { mediaKey(it).value }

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
