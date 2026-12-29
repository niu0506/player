package io.github.niu0506.player.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.LruCache
import android.util.Size
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.content.withStyledAttributes
import androidx.core.graphics.scale
import androidx.core.net.toUri
import io.github.niu0506.player.R
import io.github.niu0506.player.model.mediaKey
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.math.abs

/*
 * 应用内的三个轻量自定义 View，以及视频行缩略图缓存 MediaThumbnails。
 * ============================================================
 * 三个 View 彼此独立、每个只有 60–80 行，共用同一套构造签名与资源读取方式，
 * 因此归到一个文件里，避免三个「导入区 + 类注释」占据过半篇幅。
 *
 * 布局中的全限定名不受文件名影响：
 *   io.github.niu0506.player.ui.common.AudioSigilView
 *   io.github.niu0506.player.ui.common.RatioFrameLayout
 *   io.github.niu0506.player.ui.common.QueueDragHandle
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
 * 播放队列的拖拽把手。
 *
 * 为什么需要单独一个 View：
 * lint 的 `ClickableViewAccessibility` 要求「使用 OnTouchListener 的控件必须同时
 * 实现 performClick，并在检测到点击时调用它」，否则 TalkBack 无法识别该控件可操作。
 * 在布局里对普通 FrameLayout 挂 OnTouchListener 无法满足这一点（除非全局 suppress），
 * 因此把触摸逻辑收进控件自身，由它负责区分拖拽与点击。
 *
 * 行为契约：
 *  - 按下只记录位置；位移越过触摸阈值后才请求开始拖拽（通过 [onDragStart]），
 *    轻点把手不会触发 ItemTouchHelper 的拖起/触觉；
 *  - 抬起且位移小于阈值 → 视为点击，调用 [performClick]；
 *  - 位移超出阈值 → 视为拖拽，不触发点击；
 *  - [dragEnabled] 为 false（随机播放时）直接放行事件，不做任何处理。
 */
class QueueDragHandle @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    /** 请求开始拖拽（通常接到 ItemTouchHelper.startDrag）。 */
    var onDragStart: (() -> Unit)? = null

    /** 是否允许拖拽。随机播放开启时为 false。 */
    var dragEnabled: Boolean = true

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var pressed = false

    /** 本轮手势是否已进入拖拽；避免 slop 边界上重复回调 onDragStart。 */
    private var dragging = false

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!dragEnabled) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                pressed = true
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressed && !dragging &&
                    (abs(event.rawX - downX) > touchSlop || abs(event.rawY - downY) > touchSlop)
                ) {
                    dragging = true
                    onDragStart?.invoke()
                }
                // 拖动过程中保持捕获，避免父容器拦截
                return pressed
            }
            MotionEvent.ACTION_UP -> {
                val wasClick = pressed && !dragging
                pressed = false
                dragging = false
                if (wasClick) performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = false
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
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
