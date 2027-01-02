package io.github.niu0506.player.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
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
    /** 玻璃顶部渐变高光叠白比例：只在 fill 上提亮，不改变透明度。 */
    private const val GLASS_TOP_SHEEN = 0.10f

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

    private fun insetBox(content: Drawable, leftPx: Int, topPx: Int, rightPx: Int, bottomPx: Int): InsetDrawable =
        InsetDrawable(content, leftPx, topPx, rightPx, bottomPx)

    /** 按 [GLASS_TOP_SHEEN] 向白色提亮，保留原 alpha，用于生成玻璃顶部高光渐变。 */
    private fun topSheen(fill: Int): Int {
        fun mix(channel: Int): Int =
            (channel + (255 - channel) * GLASS_TOP_SHEEN).roundToInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(fill), mix(Color.red(fill)), mix(Color.green(fill)), mix(Color.blue(fill)))
    }

    /** 玻璃底：顶部略亮的渐变 + 1dp 高光描边，圆角走 [radius]。 */
    private fun glass(context: Context, fill: Int, border: Int, radius: Float): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(topSheen(fill), fill),
        ).apply {
            cornerRadius = radius
            setStroke(strokeWidth(context).toInt().coerceAtLeast(1), border)
        }

    private fun layerWithTopLine(context: Context, line: Int, fill: Int, topRadius: Float): Drawable {
        val background = if (topRadius > 0f) topRounded(fill, topRadius) else shape(fill, 0f)
        return LayerDrawable(arrayOf(shape(line, 0f), background)).apply {
            setLayerInset(1, 0, context.dpFloat(1f).toInt(), 0, 0)
        }
    }

    // ---------- 普通形状 ----------

    fun audioSigil(context: Context): Drawable =
        shape(color(context, R.color.playback_container), context.dimenFloat(R.dimen.radius_md))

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

    fun queueCurrent(context: Context): Drawable =
        shape(color(context, R.color.playback_container), context.dimenFloat(R.dimen.radius_sm))

    fun rowSelected(context: Context): Drawable = shape(color(context, R.color.primary_container), 0f)

    fun searchInput(context: Context): Drawable = glass(
        context,
        color(context, R.color.glass_surface),
        color(context, R.color.glass_border),
        context.dimenFloat(R.dimen.radius_full),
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

    fun tonalPill(context: Context): Drawable = ripple(
        context,
        inset(
            shape(color(context, R.color.primary_container), context.dimenFloat(R.dimen.radius_full)),
            context.dpFloat(8f), context.dpFloat(8f),
        ),
    )

    fun mediaPlayButton(context: Context): Drawable =
        ripple(context, shape(color(context, R.color.media_accent), context.dimenFloat(R.dimen.radius_full), oval = true))

    // ---------- 液态玻璃（只用于浮在内容之上的 chrome） ----------

    /** 悬浮迷你播放栏：22dp 圆角玻璃胶囊。 */
    fun glassMiniBar(context: Context): Drawable = glass(
        context,
        color(context, R.color.glass_surface),
        color(context, R.color.glass_border),
        context.dimenFloat(R.dimen.glass_radius_mini),
    )

    /** 悬浮底部导航：28dp 圆角玻璃胶囊。 */
    fun glassNav(context: Context): Drawable = glass(
        context,
        color(context, R.color.glass_surface),
        color(context, R.color.glass_border),
        context.dimenFloat(R.dimen.glass_radius_nav),
    )

    /** 悬浮底栏选中项指示器（含透明态涟漪）。 */
    fun glassNavItem(context: Context, active: Boolean): Drawable = ripple(
        context,
        shape(
            if (active) color(context, R.color.glass_nav_pill) else Color.TRANSPARENT,
            context.dimenFloat(R.dimen.radius_full),
        ),
    )

    /** 媒体库筛选胶囊：未选中玻璃、选中主色 tint 玻璃；视觉 32dp 内缩在 48dp 触控区内。 */
    fun glassChip(context: Context, selected: Boolean): Drawable = ripple(
        context,
        inset(
            glass(
                context,
                color(context, if (selected) R.color.glass_chip_selected else R.color.glass_surface),
                color(context, if (selected) R.color.glass_chip_selected_border else R.color.glass_border),
                context.dimenFloat(R.dimen.radius_full),
            ),
            context.dpFloat(8f),
            context.dpFloat(8f),
        ),
    )

    /** 玻璃胶囊按钮（扫描 / 空态行动）：视觉 36dp 内缩在 48dp 触控区内。 */
    fun glassPillButton(context: Context): Drawable = ripple(
        context,
        inset(
            glass(
                context,
                color(context, R.color.glass_surface),
                color(context, R.color.glass_border),
                context.dimenFloat(R.dimen.radius_full),
            ),
            context.dpFloat(6f),
            context.dpFloat(6f),
        ),
    )

    /** 搜索圆钮：视觉 36dp 内缩在 48dp 触控区内，与扫描胶囊的视觉高度一致。 */
    fun glassRoundButton(context: Context): Drawable = ripple(
        context,
        inset(
            glass(
                context,
                color(context, R.color.glass_surface),
                color(context, R.color.glass_border),
                context.dimenFloat(R.dimen.radius_full),
            ),
            context.dpFloat(6f),
            context.dpFloat(6f),
        ),
    )

    /** 当前播放行：圆角玻璃卡片，左右内缩 8dp、上下 2dp，嵌在列表行内。 */
    fun glassPlayingRow(context: Context): Drawable = insetBox(
        glass(
            context,
            color(context, R.color.glass_playing_row),
            color(context, R.color.glass_playing_border),
            context.dimenFloat(R.dimen.glass_radius_row),
        ),
        context.dimenPx(R.dimen.playing_row_inset_h),
        context.dimenPx(R.dimen.playing_row_inset_v),
        context.dimenPx(R.dimen.playing_row_inset_h),
        context.dimenPx(R.dimen.playing_row_inset_v),
    )

    /** 播放页顶部玻璃条（深色媒体 chrome）。 */
    fun glassTopBar(context: Context): Drawable = glass(
        context,
        color(context, R.color.media_glass),
        color(context, R.color.media_glass_border),
        context.dimenFloat(R.dimen.glass_radius_topbar),
    )

    /** 播放页控制 Dock（深色媒体 chrome，28dp 圆角）。 */
    fun glassDock(context: Context): Drawable = glass(
        context,
        color(context, R.color.media_glass),
        color(context, R.color.media_glass_border),
        context.dimenFloat(R.dimen.glass_radius_dock),
    )

    /** Dock 内部行（「接下来」/ 音频内嵌卡）：只做轻 tint，不再叠加模糊。 */
    fun glassInnerRow(context: Context): Drawable = shape(
        color(context, R.color.media_inner),
        context.dimenFloat(R.dimen.glass_radius_inner),
        color(context, R.color.media_inner_border),
        strokeWidth(context),
    )

    /** 播放页进度预览卡。 */
    fun glassPreview(context: Context): Drawable = glass(
        context,
        color(context, R.color.media_glass),
        color(context, R.color.media_glass_border),
        context.dimenFloat(R.dimen.glass_radius_preview),
    )

    /** 播放页工具 Chip：深色玻璃上的轻 tint；视觉 30dp 内缩在 44dp 触控区内。 */
    fun glassToolChip(context: Context, selected: Boolean): Drawable {
        val insetPx = context.dimenPx(R.dimen.tool_visual_inset)
        return ripple(
            context,
            insetBox(
                shape(
                    color(context, if (selected) R.color.media_tool_on_bg else R.color.media_tool),
                    context.dimenFloat(R.dimen.glass_radius_tool),
                    color(context, if (selected) R.color.media_tool_on_border else R.color.media_tool_border),
                    strokeWidth(context),
                ),
                0,
                insetPx,
                0,
                insetPx,
            ),
        )
    }

    /** 播放页 scrim：顶部轻压暗 → 中段保持 → 底部重压暗，保证标题与 Dock 可读。 */
    fun playerScrim(context: Context): Drawable = VerticalGradientDrawable(
        colors = intArrayOf(
            color(context, R.color.media_scrim_t1),
            color(context, R.color.media_scrim_t2),
            color(context, R.color.media_scrim_t3),
            color(context, R.color.media_scrim_t4),
        ),
        positions = floatArrayOf(0f, 0.22f, 0.5f, 1f),
    )

    /** 播放页无视频帧时的深色环境光底图。 */
    fun playerAmbientFallback(context: Context): Drawable = AmbientBackdropDrawable(
        baseColor = color(context, R.color.media_black),
        spots = listOf(
            AmbientBackdropDrawable.AmbientSpot(withAlpha(color(context, R.color.media_playback), 0x33), 0.12f, 0.10f, 0.72f),
            AmbientBackdropDrawable.AmbientSpot(withAlpha(color(context, R.color.media_accent), 0x26), 0.92f, 0.28f, 0.62f),
            AmbientBackdropDrawable.AmbientSpot(withAlpha(color(context, R.color.media_playback), 0x1A), 0.50f, 0.70f, 0.70f),
        ),
    )

    /** 媒体库环境光底图：页面底色 + 3 处低透明度径向光斑。 */
    fun libraryAmbient(context: Context): Drawable = AmbientBackdropDrawable(
        baseColor = color(context, R.color.bg),
        spots = listOf(
            AmbientBackdropDrawable.AmbientSpot(color(context, R.color.glass_ambient_primary), 0.10f, -0.02f, 0.55f),
            AmbientBackdropDrawable.AmbientSpot(color(context, R.color.glass_ambient_playback), 1.00f, 0.06f, 0.50f),
            AmbientBackdropDrawable.AmbientSpot(color(context, R.color.glass_ambient_warm), 0.50f, 0.40f, 0.48f),
        ),
    )

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    // ---------- 渐变 ----------

    /**
     * 全屏顶部 scrim：标题垂直居中在约 32dp 处（顶栏 64dp 的一半），
     * 该处必须仍有约 60% 黑，否则纯白画面上标题对比度不足 3:1。
     */
    fun mediaScrimTop(context: Context): Drawable {
        val strong = color(context, R.color.media_scrim_top)
        return VerticalGradientDrawable(
            colors = intArrayOf(strong, withAlpha(strong, 0x99), Color.TRANSPARENT),
            positions = floatArrayOf(0f, 0.55f, 1f),
        )
    }

    /**
     * 全屏底部 scrim：进度/时间行位于面板顶部约 24dp（面板高约 138dp 的 0.15~0.35 区间），
     * 该区间必须落在 70% 黑以上，否则时间文字几乎直接压在原始画面上。
     */
    fun mediaScrimBottom(context: Context): Drawable {
        val strong = color(context, R.color.media_scrim_bottom)
        return VerticalGradientDrawable(
            colors = intArrayOf(Color.TRANSPARENT, withAlpha(strong, 0xB3), strong),
            positions = floatArrayOf(0f, 0.15f, 1f),
        )
    }
}

/**
 * 竖向线性渐变：支持显式 positions。
 * `GradientDrawable` 只暴露两色端点，文字所在的中间位置无法控制压暗程度。
 */
private class VerticalGradientDrawable(
    private val colors: IntArray,
    private val positions: FloatArray?,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        paint.shader = LinearGradient(
            b.left.toFloat(),
            b.top.toFloat(),
            b.left.toFloat(),
            b.bottom.toFloat(),
            colors,
            positions,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(b, paint)
        paint.shader = null
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT", "android.graphics.PixelFormat"))
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 环境光底图：纯色底 + 若干径向渐变光斑。
 * 只画一次静态背景，不参与滚动重绘；列表项自身没有背景，透出这层底色。
 */
private class AmbientBackdropDrawable(
    private val baseColor: Int,
    private val spots: List<AmbientSpot>,
) : Drawable() {
    data class AmbientSpot(val color: Int, val centerX: Float, val centerY: Float, val radiusFraction: Float)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        canvas.drawColor(baseColor)
        val maxRadius = maxOf(b.width(), b.height()).toFloat()
        for ((color, centerX, centerY, radiusFraction) in spots) {
            val cx = b.left + b.width() * centerX
            val cy = b.top + b.height() * centerY
            paint.shader = RadialGradient(
                cx,
                cy,
                maxRadius * radiusFraction,
                color,
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(b, paint)
        }
        paint.shader = null
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT", "android.graphics.PixelFormat"))
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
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

    /** 底部导航高度（不含系统导航栏 inset，inset 由 root padding 消费）。 */
    val navHeight: Int = context.dimenPx(R.dimen.chrome_nav_height)

    /** 悬浮导航距 root 底部（系统导航栏 inset 之上）的间隙。 */
    val navBottomGap: Int = context.dimenPx(R.dimen.chrome_nav_bottom_gap)

    /** 底部导航整体占位 = 悬浮间隙 + 胶囊高度。 */
    val navStack: Int get() = navHeight + navBottomGap

    /** 迷你播放栏高度。 */
    val miniHeight: Int = context.dimenPx(R.dimen.chrome_mini_height)

    /** 迷你栏与导航之间的间隙。 */
    val miniGap: Int = context.dimenPx(R.dimen.chrome_mini_gap)

    /** 多选上下文栏高度。 */
    val contextBarHeight: Int = context.dimenPx(R.dimen.chrome_context_height)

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
        else -> navStack + if (miniVisible) miniHeightOr(measuredMiniHeight) + miniGap else 0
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
        immersive -> context.dimenPx(R.dimen.space_8)
        searchActive -> context.dimenPx(R.dimen.space_8) + navStack
        selectionMode -> contextBarHeight
        else -> navStack + if (miniVisible) miniHeightOr(measuredMiniHeight) + miniGap else 0
    }
}

/**
 * 导航项的选中/未选中配色。
 * 单独抽出来是为了让样式规则集中在一处，避免三处 `style()` 调用重复取色逻辑。
 */
internal object NavColors {
    fun wrapBackground(context: Context, active: Boolean): Drawable =
        ShapeBackgrounds.glassNavItem(context, active)

    fun contentColor(context: Context, active: Boolean): Int = ContextCompat.getColor(
        context,
        if (active) R.color.on_primary_container else R.color.text_secondary,
    )
}
