package io.github.niu0506.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import androidx.core.graphics.scale
import androidx.core.net.toUri
import io.github.niu0506.player.mediaKey
import java.util.Collections
import java.util.concurrent.Executors

/**
 * 视频行缩略图：只读、异步、采样、内存 LruCache，失败记入负缓存避免滚动风暴。
 * 使用应用已有的媒体读取权限，不新增任何权限。
 */
internal object MediaThumbnails {
    private const val MAX_CACHE_BYTES = 12 * 1024 * 1024
    private const val MAX_EDGE_PX = 512
    private const val DEFAULT_WIDTH_PX = 160
    private const val DEFAULT_HEIGHT_PX = 110

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val failed: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** 正在解码的 key → 等待结果的回调；同一 key 只解码一次，快速滚动不再重复请求。 */
    private val inFlight = HashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val inFlightLock = Any()

    private val executor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 同步取缓存命中；未命中返回 null。 */
    fun cached(key: String): Bitmap? = cache.get(key)

    fun isFailed(key: String): Boolean = failed.contains(key)

    /**
     * 清空缓存与失败记录。
     * 失败记录原本永不失效：权限刚授予、文件修复或重扫之后，行会一直停在占位图上。
     */
    fun invalidate() {
        cache.evictAll()
        failed.clear()
    }

    /**
     * 异步加载缩略图。
     *
     * @param requestSize 目标像素尺寸：按 View 实际显示尺寸（dimen × density）请求，
     *                    写死 160×110 会在 3x 屏上被放大发虚。
     */
    fun load(
        context: Context,
        uriString: String,
        requestSize: Size? = null,
        onReady: (Bitmap?) -> Unit,
    ) {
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
        val size = requestSize ?: Size(DEFAULT_WIDTH_PX, DEFAULT_HEIGHT_PX)
        synchronized(inFlightLock) {
            val waiting = inFlight[key]
            if (waiting != null) {
                // 同一 key 已在解码：只挂回调，不再重复提交任务
                waiting.add(onReady)
                return
            }
            inFlight[key] = mutableListOf(onReady)
        }
        executor.execute {
            val bitmap = runCatching { decode(appContext, uriString.toUri(), size) }.getOrNull()
            if (bitmap != null) {
                cache.put(key, bitmap)
            } else {
                failed.add(key)
            }
            val callbacks = synchronized(inFlightLock) { inFlight.remove(key) } ?: return@execute
            mainHandler.post { callbacks.forEach { it(bitmap) } }
        }
    }

    private fun decode(context: Context, uri: Uri, size: Size): Bitmap? {
        var bitmap: Bitmap? = runCatching {
            context.contentResolver.loadThumbnail(uri, size, null)
        }.getOrNull()
        if (bitmap == null) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                // 一次性按目标尺寸取帧：先取整帧再缩放会多分配一份（1080p/4K 可达 8~33MB）
                bitmap = retriever.getScaledFrameAtTime(
                    -1L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    size.width.coerceAtLeast(1),
                    size.height.coerceAtLeast(1),
                ) ?: retriever.frameAtTime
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
