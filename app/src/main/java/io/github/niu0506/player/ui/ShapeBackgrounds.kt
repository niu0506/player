package io.github.niu0506.player.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import androidx.annotation.DimenRes
import androidx.core.content.ContextCompat
import io.github.niu0506.player.R
import kotlin.math.roundToInt

// 代码生成的背景（替代原 bg_*.xml 形状 / 涟漪 / 渐变资源），以及外壳 chrome 尺寸与导航配色计算。

/** 统一的 dp / dimen 换算入口：各 UI 文件共用，避免各自维护一套换算。 */
internal fun Context.dimenPx(@DimenRes id: Int): Int = resources.getDimensionPixelSize(id)

internal fun Context.dimenFloat(@DimenRes id: Int): Float = resources.getDimension(id)

internal fun Context.dpFloat(value: Float): Float = value * resources.displayMetrics.density

internal fun Context.dpPx(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()

/**
 * 背景工厂：每个函数对应原来的一个 `bg_*.xml`。
 *
 * 形状背景统一由 [GradientDrawable] 生成，颜色/圆角/描边仍读 `@color` 与 `@dimen`，
 * 主题切换后重新调用即可得到新主题下的颜色（与原 XML 资源同语义）。
 */
@Suppress("TooManyFunctions")
internal object ShapeBackgrounds {
    private fun color(context: Context, id: Int): Int = ContextCompat.getColor(context, id)

    private fun strokeWidth(context: Context): Float = context.dpFloat(1f)

    private fun rippleColor(context: Context): Int {
        val value = TypedValue()
        context.theme.resolveAttribute(android.R.attr.colorControlHighlight, value, true)
        return value.data
    }

    private fun shape(
        fill: Int,
        radius: Float,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthPx: Float = 0f,
        oval: Boolean = false,
    ): GradientDrawable = GradientDrawable().apply {
        shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = radius
        if (strokeColor != Color.TRANSPARENT && strokeWidthPx > 0f) {
            setStroke(strokeWidthPx.toInt().coerceAtLeast(1), strokeColor)
        }
    }

    private fun topRounded(fill: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }

    private fun ripple(context: Context, content: Drawable): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(rippleColor(context)), content, null)

    private fun inset(content: Drawable, topPx: Float, bottomPx: Float): InsetDrawable =
        InsetDrawable(content, 0, topPx.toInt(), 0, bottomPx.toInt())

    private fun layerWithTopLine(context: Context, line: Int, fill: Int, topRadius: Float): Drawable {
        val background = if (topRadius > 0f) topRounded(fill, topRadius) else shape(fill, 0f)
        return LayerDrawable(arrayOf(shape(line, 0f), background)).apply {
            setLayerInset(1, 0, context.dpFloat(1f).toInt(), 0, 0)
        }
    }

    // ---------- 普通形状 ----------

    fun audioSigil(context: Context): Drawable =
        shape(color(context, R.color.playback_container), context.dimenFloat(R.dimen.radius_md))

    fun audioStageOuter(context: Context): Drawable = shape(
        color(context, R.color.surface_raised), context.dimenFloat(R.dimen.radius_lg),
        color(context, R.color.line), strokeWidth(context),
    )

    fun audioTile(context: Context): Drawable = shape(
        color(context, R.color.surface_track), context.dimenFloat(R.dimen.radius_sm),
        color(context, R.color.line), strokeWidth(context),
    )

    fun audioTileActive(context: Context): Drawable =
        shape(color(context, R.color.playback_container), context.dimenFloat(R.dimen.radius_sm))

    fun banner(context: Context): Drawable = shape(
        color(context, R.color.surface_raised), context.dimenFloat(R.dimen.radius_lg),
        color(context, R.color.outline), strokeWidth(context),
    )

    fun bannerError(context: Context): Drawable = shape(
        color(context, R.color.error_container), context.dimenFloat(R.dimen.radius_lg),
        color(context, R.color.error), strokeWidth(context),
    )

    fun bottomSheet(context: Context): Drawable =
        topRounded(color(context, R.color.surface_raised), context.dimenFloat(R.dimen.radius_xl))

    fun bottomNav(context: Context): Drawable =
        layerWithTopLine(context, color(context, R.color.outline), color(context, R.color.surface), 0f)

    fun contextBar(context: Context): Drawable = layerWithTopLine(
        context,
        color(context, R.color.outline),
        color(context, R.color.surface_highest),
        context.dimenFloat(R.dimen.radius_xl),
    )

    fun eqBadge(context: Context): Drawable =
        shape(0xB305070B.toInt(), context.dimenFloat(R.dimen.radius_xxs))

    fun gestureOverlay(context: Context): Drawable =
        shape(color(context, R.color.gesture_overlay_bg), context.dimenFloat(R.dimen.radius_xl))

    fun hintError(context: Context): Drawable = shape(
        color(context, R.color.error_container), context.dimenFloat(R.dimen.radius_sm),
        color(context, R.color.error), strokeWidth(context),
    )

    fun hintPill(context: Context): Drawable = shape(
        color(context, R.color.surface_raised), context.dimenFloat(R.dimen.radius_sm),
        color(context, R.color.line), strokeWidth(context),
    )

    fun leadIcon(context: Context): Drawable =
        shape(color(context, R.color.surface_highest), context.dimenFloat(R.dimen.radius_sm))

    fun leadIconDanger(context: Context): Drawable =
        shape(color(context, R.color.error_container), context.dimenFloat(R.dimen.radius_sm))

    fun miniPlayer(context: Context): Drawable = shape(
        color(context, R.color.surface_raised), context.dimenFloat(R.dimen.radius_xl),
        color(context, R.color.outline), strokeWidth(context),
    )

    fun navIndicator(context: Context): Drawable =
        shape(color(context, R.color.primary_container), context.dimenFloat(R.dimen.radius_full))

    fun nextUp(context: Context): Drawable = shape(
        color(context, R.color.surface_raised), context.dimenFloat(R.dimen.radius_md),
        color(context, R.color.line), strokeWidth(context),
    )

    fun queueCurrent(context: Context): Drawable =
        shape(color(context, R.color.playback_container), context.dimenFloat(R.dimen.radius_sm))

    fun rowSelected(context: Context): Drawable = shape(color(context, R.color.primary_container), 0f)

    fun searchInput(context: Context): Drawable = shape(
        color(context, R.color.surface_track), context.dimenFloat(R.dimen.radius_full),
        color(context, R.color.line_control), strokeWidth(context),
    )

    fun settingsGroup(context: Context): Drawable = shape(
        color(context, R.color.surface_raised), context.dimenFloat(R.dimen.radius_md),
        color(context, R.color.line), strokeWidth(context),
    )

    fun sheetHandle(context: Context): Drawable =
        shape(color(context, R.color.line_control), context.dimenFloat(R.dimen.radius_full))

    fun sheetOptionSelected(context: Context): Drawable =
        shape(color(context, R.color.primary_container), context.dimenFloat(R.dimen.radius_sm))

    fun skeleton(context: Context): Drawable =
        shape(color(context, R.color.surface_track), context.dimenFloat(R.dimen.radius_tiny))

    fun videoPlaceholder(context: Context): Drawable =
        shape(color(context, R.color.surface_track), context.dimenFloat(R.dimen.radius_sm))

    fun videoStage(context: Context): Drawable =
        shape(color(context, R.color.media_black), context.dimenFloat(R.dimen.stage_radius))

    // ---------- 涟漪 ----------

    fun rowRipple(context: Context): Drawable = ripple(context, shape(Color.TRANSPARENT, 0f))

    fun sheetOptionRipple(context: Context): Drawable =
        ripple(context, shape(Color.TRANSPARENT, context.dimenFloat(R.dimen.radius_sm)))

    private fun chipSelected(context: Context): Drawable = ripple(
        context,
        inset(shape(color(context, R.color.primary), context.dimenFloat(R.dimen.radius_full)), context.dpFloat(8f), context.dpFloat(8f)),
    )

    private fun chipUnselected(context: Context): Drawable = ripple(
        context,
        inset(
            shape(Color.TRANSPARENT, context.dimenFloat(R.dimen.radius_full), color(context, R.color.line_control), strokeWidth(context)),
            context.dpFloat(8f), context.dpFloat(8f),
        ),
    )

    fun chip(context: Context, selected: Boolean): Drawable =
        if (selected) chipSelected(context) else chipUnselected(context)

    fun tonalPill(context: Context): Drawable = ripple(
        context,
        inset(
            shape(color(context, R.color.primary_container), context.dimenFloat(R.dimen.radius_full)),
            context.dpFloat(8f), context.dpFloat(8f),
        ),
    )

    fun toolChip(context: Context): Drawable = ripple(
        context,
        shape(Color.TRANSPARENT, context.dimenFloat(R.dimen.radius_md), color(context, R.color.line_control), strokeWidth(context)),
    )

    private fun toolChipSelected(context: Context): Drawable = ripple(
        context,
        shape(color(context, R.color.primary_container), context.dimenFloat(R.dimen.radius_md)),
    )

    fun toolChip(context: Context, selected: Boolean): Drawable =
        if (selected) toolChipSelected(context) else toolChip(context)

    fun playButton(context: Context): Drawable =
        ripple(context, shape(color(context, R.color.primary), context.dimenFloat(R.dimen.radius_full), oval = true))

    fun mediaPlayButton(context: Context): Drawable =
        ripple(context, shape(color(context, R.color.media_accent), context.dimenFloat(R.dimen.radius_full), oval = true))

    // ---------- 渐变 ----------

    fun mediaScrimTop(context: Context): Drawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(color(context, R.color.media_scrim_top), Color.TRANSPARENT),
    )

    fun mediaScrimBottom(context: Context): Drawable = GradientDrawable(
        GradientDrawable.Orientation.BOTTOM_TOP,
        intArrayOf(Color.TRANSPARENT, color(context, R.color.media_scrim_bottom)),
    )

    fun rowCurrent(context: Context): Drawable {
        val fill = color(context, R.color.playback_container)
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            override fun draw(canvas: Canvas) {
                paint.shader = LinearGradient(
                    0f, 0f, bounds.width().toFloat(), 0f,
                    intArrayOf(fill, fill, Color.TRANSPARENT),
                    floatArrayOf(0f, 0.42f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(bounds, paint)
            }

            override fun setAlpha(alpha: Int) {
                paint.alpha = alpha
            }

            override fun setColorFilter(colorFilter: ColorFilter?) {
                paint.colorFilter = colorFilter
            }

            @Deprecated("Deprecated in Java",
                ReplaceWith("PixelFormat.TRANSLUCENT", "android.graphics.PixelFormat")
            )
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }
}

/**
 * 外壳（底部导航 / 迷你播放栏 / 多选上下文栏）的尺寸与底部留白计算。
 *
 * 为什么要有这个类：
 * 这些高度原先在 `applyAppChrome()`、`updateHintMetrics()` 与 XML 里各写一遍，
 * 三处一旦不同步就会出现「提示条压住迷你栏」或「列表最后一行被导航遮住」。
 * 现在唯一事实来源是 `@dimen/chrome_*`，本类只做读取与组合计算。
 */
internal class ChromeMetrics(private val context: Context) {

    private fun dimenPx(id: Int): Int = context.resources.getDimensionPixelSize(id)

    /** 底部导航高度（不含系统导航栏 inset，inset 由 root padding 消费）。 */
    val navHeight: Int = dimenPx(R.dimen.chrome_nav_height)

    /** 迷你播放栏高度。 */
    val miniHeight: Int = dimenPx(R.dimen.chrome_mini_height)

    /** 迷你栏与导航之间的间隙。 */
    val miniGap: Int = dimenPx(R.dimen.space_8)

    /** 多选上下文栏高度。 */
    val contextBarHeight: Int = dimenPx(R.dimen.chrome_context_height)

    /**
     * 页面底部需要让出的高度。
     *
     * @param selectionMode 多选态（上下文栏替换导航）
     * @param searchActive  搜索态（导航与迷你栏都隐藏）
     * @param miniVisible   迷你栏是否可见
     * @param measuredMiniHeight 迷你栏实测量高；大字号下它会高于 token，未测量时传 0 回退
     */
    fun contentBottomInset(
        selectionMode: Boolean,
        searchActive: Boolean,
        miniVisible: Boolean,
        measuredMiniHeight: Int = 0,
    ): Int = when {
        searchActive -> 0
        selectionMode -> contextBarHeight
        else -> navHeight + if (miniVisible) miniHeightOr(measuredMiniHeight) + miniGap else 0
    }

    /** 迷你栏实测量高优先，未测量时回退到 token。 */
    fun miniHeightOr(measured: Int): Int = if (measured > 0) measured else miniHeight

    /**
     * 提示条（Snack bar）需要额外避让的高度。
     * 与 [contentBottomInset] 不同：提示条浮在 chrome 之上，所以总是叠加导航高度。
     */
    fun hintExtraBottom(
        immersive: Boolean,
        searchActive: Boolean,
        selectionMode: Boolean,
        miniVisible: Boolean,
        measuredMiniHeight: Int = 0,
    ): Int = when {
        immersive -> dimenPx(R.dimen.space_8)
        searchActive -> dimenPx(R.dimen.space_8) + navHeight
        selectionMode -> contextBarHeight
        else -> navHeight + if (miniVisible) miniHeightOr(measuredMiniHeight) + miniGap else 0
    }
}

/**
 * 导航项的选中/未选中配色。
 * 单独抽出来是为了让样式规则集中在一处，避免三处 `style()` 调用重复取色逻辑。
 */
internal object NavColors {
    fun wrapBackground(context: Context, active: Boolean): Drawable? =
        if (active) ShapeBackgrounds.navIndicator(context) else null

    fun contentColor(context: Context, active: Boolean): Int = ContextCompat.getColor(
        context,
        if (active) R.color.on_primary_container else R.color.text_tertiary,
    )
}
