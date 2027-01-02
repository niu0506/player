package io.github.niu0506.player.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import io.github.niu0506.player.R
import kotlin.math.abs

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

    /** 播放页深色 chrome 下改用媒体强调色重绘声纹条；默认跟随主题 playback。 */
    fun setBarColor(@ColorInt color: Int) {
        paint.color = color
        invalidate()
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
