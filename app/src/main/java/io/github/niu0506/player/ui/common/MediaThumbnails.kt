package io.github.niu0506.player.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import androidx.core.graphics.scale
import androidx.core.net.toUri
import io.github.niu0506.player.model.mediaKey
import java.util.Collections
import java.util.concurrent.Executors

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
