package io.github.niu0506.player.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.core.content.withStyledAttributes
import io.github.niu0506.player.R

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
