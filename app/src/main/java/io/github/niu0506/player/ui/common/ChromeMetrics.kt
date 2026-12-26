package io.github.niu0506.player.ui.common

import android.content.Context
import androidx.core.content.ContextCompat
import io.github.niu0506.player.R

/**
 * 外壳（底部导航 / 迷你播放栏 / 多选上下文栏）的尺寸与底部留白计算。
 *
 * 为什么要有这个类：
 * 原实现把 `64f / 72f / 68f` 在 `applyAppChrome()` 与 `updateHintMetrics()` 里各写一遍，
 * 而 XML 里还另写了一次，三处一旦不同步就会出现「提示条压住迷你栏」或「列表最后一行被导航遮住」。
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
    fun wrapBackground(active: Boolean): Int =
        if (active) R.drawable.bg_nav_indicator else android.R.color.transparent

    fun contentColor(context: Context, active: Boolean): Int = ContextCompat.getColor(
        context,
        if (active) R.color.on_primary_container else R.color.text_tertiary,
    )
}
