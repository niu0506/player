package io.github.niu0506.player.ui

import android.app.Activity
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import io.github.niu0506.player.MediaItemData
import io.github.niu0506.player.MediaKind
import io.github.niu0506.player.formatTime
import io.github.niu0506.player.mediaKindOf

/**
 * 进度预览卡控制器：拖动进度条时在轨道上方浮出缩略图 + 目标时间。
 *
 * 预览卡是页面根 FrameLayout 里的悬浮子 View，坐标按进度条在 root 中的位置与
 * 进度比例实时换算，并夹在左右边距内；它不参与滚动布局，也不会被父容器裁剪。
 */
internal class SeekPreviewController(
    private val activity: Activity,
    private val root: View,
    private val overlay: View,
    private val thumb: ImageView,
    private val time: TextView,
    private val seekBar: PrecisionSeekBar,
) {
    /** 刷新预览内容并显示；目标时间或时长无效时隐藏。 */
    fun show(targetMs: Long, durationMs: Long, item: MediaItemData?) {
        if (durationMs <= 0L) {
            hide()
            return
        }
        val fraction = (targetMs.toFloat() / durationMs).coerceIn(0f, 1f)
        time.text = formatTime(targetMs)
        bindThumb(item)
        overlay.isVisible = true
        overlay.post { positionOverlay(fraction) }
    }

    fun hide() {
        overlay.isVisible = false
    }

    /** 视频显示当前项缩略图；音频或无图时只保留时间胶囊。 */
    private fun bindThumb(item: MediaItemData?) {
        val videoItem = item?.takeIf { mediaKindOf(it) == MediaKind.VIDEO }
        if (videoItem == null) {
            thumb.isVisible = false
            thumb.setImageDrawable(null)
            thumb.tag = null
            return
        }
        thumb.isVisible = true
        val uri = videoItem.uri.toString()
        thumb.tag = uri
        MediaThumbnails.load(activity, uri) { bitmap ->
            if (bitmap != null && thumb.tag == uri && overlay.isVisible) {
                thumb.setImageBitmap(bitmap)
            }
        }
    }

    private fun positionOverlay(fraction: Float) {
        if (!overlay.isVisible) return
        val width = overlay.width
        val height = overlay.height
        if (width <= 0 || height <= 0) return
        val seekLoc = IntArray(2)
        val rootLoc = IntArray(2)
        seekBar.getLocationInWindow(seekLoc)
        root.getLocationInWindow(rootLoc)
        val margin = activity.dpPx(8f)
        val centerX = (seekLoc[0] - rootLoc[0]) + seekBar.fractionToX(fraction)
        val maxX = (root.width - width - margin).coerceAtLeast(margin)
        overlay.x = (centerX - width / 2f).coerceIn(margin.toFloat(), maxX.toFloat())
        overlay.y = (seekLoc[1] - rootLoc[1] - height - activity.dpPx(4f)).toFloat().coerceAtLeast(margin.toFloat())
    }
}
