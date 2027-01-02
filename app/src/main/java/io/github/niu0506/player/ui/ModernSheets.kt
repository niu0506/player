package io.github.niu0506.player.ui

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.niu0506.player.MediaItemData
import io.github.niu0506.player.MediaKind
import io.github.niu0506.player.PlaybackMode
import io.github.niu0506.player.PlaybackProgressPolicy
import io.github.niu0506.player.R
import io.github.niu0506.player.ThemeController
import io.github.niu0506.player.formatTime

internal data class SheetOption(
    val title: String,
    val subtitle: String? = null,
    @param:DrawableRes val iconRes: Int? = null,
    val selected: Boolean = false,
    val destructive: Boolean = false,
    val onSelected: (() -> Unit)? = null,
)

/**
 * 统一底部抽屉的展示方式：允许延伸进刘海区、展开显示，并按需隐藏系统栏。
 * [softInputMode] 不为空时同时设置窗口输入法模式。
 */
internal fun BottomSheetDialog.showExpanded(immersive: Boolean, softInputMode: Int? = null) {
    window?.let { window ->
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        if (softInputMode != null) window.setSoftInputMode(softInputMode)
    }
    show()
    try {
        behavior.skipCollapsed = true
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
    } catch (_: Exception) {
        // 某些系统版本上 behavior 状态设置失败不影响展示。
    }
    if (immersive) {
        window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }
}

/** 墨光底部抽屉构建器：统一把手、圆角、标题、选项行、空态与全屏沉浸处理。 */
internal class SheetBuilder(private val activity: AppCompatActivity) {
    val dialog = BottomSheetDialog(activity, R.style.ThemeOverlay_Player_BottomSheet)
    val content = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        background = ShapeBackgrounds.bottomSheet(activity)
        setPadding(0, 0, 0, activity.dimenPx(R.dimen.space_24))
    }

    fun addHandle() {
        val handle = View(activity)
        handle.background = ShapeBackgrounds.sheetHandle(activity)
        val lp = LinearLayout.LayoutParams(
            activity.dimenPx(R.dimen.sheet_handle_width),
            activity.dimenPx(R.dimen.sheet_handle_height),
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = activity.dimenPx(R.dimen.sheet_handle_top_margin)
        }
        content.addView(handle, lp)
    }

    fun addTitle(title: String) {
        val titleView = TextView(activity).apply {
            text = title
            gravity = Gravity.CENTER
            setTextAppearance(R.style.TextAppearance_Player_Headline)
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            leftMargin = activity.dimenPx(R.dimen.space_20)
            rightMargin = activity.dimenPx(R.dimen.space_20)
            topMargin = activity.dimenPx(R.dimen.space_12)
        }
        content.addView(titleView, lp)
    }

    fun addEmptyState(message: String) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(
                activity.dimenPx(R.dimen.space_24),
                activity.dimenPx(R.dimen.space_16),
                activity.dimenPx(R.dimen.space_24),
                activity.dimenPx(R.dimen.space_24),
            )
        }
        val icon = ImageView(activity).apply {
            setImageResource(R.drawable.ic_empty_media)
            layoutParams = LinearLayout.LayoutParams(
                activity.dimenPx(R.dimen.empty_art_size),
                activity.dimenPx(R.dimen.empty_art_size),
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        box.addView(icon)
        val tv = TextView(activity).apply {
            text = message
            setTextAppearance(R.style.TextAppearance_Player_Body)
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(activity, R.color.text_tertiary))
        }
        box.addView(tv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = activity.dimenPx(R.dimen.space_12) })
        content.addView(box, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
    }

    fun addCustom(view: View) {
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        content.addView(view, lp)
    }

    /** 添加选项行；点击先收起抽屉，再执行回调（多选等需要自定义）。 */
    fun addOption(option: SheetOption, autoDismiss: Boolean = true) {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = activity.dimenPx(R.dimen.row_option_height)
            setPadding(
                activity.dimenPx(R.dimen.space_20),
                activity.dimenPx(R.dimen.space_8),
                activity.dimenPx(R.dimen.space_16),
                activity.dimenPx(R.dimen.space_8),
            )
            isClickable = true
            isFocusable = true
            background = if (option.selected) {
                ShapeBackgrounds.sheetOptionSelected(activity)
            } else {
                ShapeBackgrounds.sheetOptionRipple(activity)
            }
        }
        val contentColor = ContextCompat.getColor(
            activity,
            if (option.destructive) R.color.error else R.color.text_primary,
        )
        val secondaryColor = ContextCompat.getColor(
            activity,
            if (option.destructive) R.color.error else R.color.text_secondary,
        )
        if (option.iconRes != null) {
            val icon = ImageView(activity).apply {
                setImageResource(option.iconRes)
                imageTintList = ColorStateList.valueOf(secondaryColor)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val iconLp = LinearLayout.LayoutParams(
                activity.dimenPx(R.dimen.icon_lg),
                activity.dimenPx(R.dimen.icon_lg),
            ).apply { rightMargin = activity.dimenPx(R.dimen.space_12) }
            row.addView(icon, iconLp)
        }
        val textBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val title = TextView(activity).apply {
            text = option.title
            setTextAppearance(
                if (option.selected) R.style.TextAppearance_Player_BodyStrong
                else R.style.TextAppearance_Player_Body
            )
            setTextColor(contentColor)
        }
        textBox.addView(title)
        if (!option.subtitle.isNullOrBlank()) {
            val sub = TextView(activity).apply {
                text = option.subtitle
                setTextAppearance(R.style.TextAppearance_Player_Caption)
                setTextColor(secondaryColor)
            }
            textBox.addView(sub, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = activity.dimenPx(R.dimen.space_2) })
        }
        row.addView(textBox)
        if (option.selected) {
            val check = ImageView(activity).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.primary))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(check, LinearLayout.LayoutParams(
                activity.dimenPx(R.dimen.icon_md),
                activity.dimenPx(R.dimen.icon_md),
            ).apply { leftMargin = activity.dimenPx(R.dimen.space_8) })
        }
        row.setOnClickListener {
            if (autoDismiss) dismiss()
            option.onSelected?.invoke()
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            leftMargin = activity.dimenPx(R.dimen.space_8)
            rightMargin = activity.dimenPx(R.dimen.space_8)
            bottomMargin = activity.dimenPx(R.dimen.space_2)
            topMargin = activity.dimenPx(R.dimen.space_2)
        }
        content.addView(row, lp)
    }

    fun dismiss() {
        try {
            dialog.dismiss()
        } catch (_: Exception) {
            // 对话框已经关闭时忽略。
        }
    }

    fun show(immersive: Boolean = false): BottomSheetDialog {
        val scroll = ScrollView(activity).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            addView(content, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ))
        }
        // 抽屉是独立窗口，不走 Activity root 的 inset 消费：底部必须自己避让系统导航栏，
        // 否则最后一行（通常是「取消」）会被手势条或三键导航压住。
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            content.setPadding(0, 0, 0, activity.dimenPx(R.dimen.space_24) + navBottom)
            insets
        }
        dialog.setContentView(scroll)
        dialog.showExpanded(immersive)
        ViewCompat.requestApplyInsets(scroll)
        return dialog
    }
}

/** 播放模式单选抽屉：顺序 / 列表循环 / 单曲循环 / 随机，四者互斥。 */
internal fun AppCompatActivity.showPlaybackModeSheet(
    current: PlaybackMode,
    immersive: Boolean,
    onSelected: (PlaybackMode) -> Unit,
) {
    val builder = SheetBuilder(this)
    builder.addHandle()
    builder.addTitle(getString(R.string.playback_mode_sheet_title))
    val modes = listOf(
        PlaybackMode.ORDER to R.string.playback_mode_order_desc,
        PlaybackMode.REPEAT_ALL to R.string.playback_mode_repeat_all_desc,
        PlaybackMode.REPEAT_ONE to R.string.playback_mode_repeat_one_desc,
        PlaybackMode.SHUFFLE to R.string.playback_mode_shuffle_desc,
    )
    modes.forEach { [mode, descRes] ->
        builder.addOption(SheetOption(
            title = getString(playbackModeLabelRes(mode)),
            subtitle = getString(descRes),
            selected = mode == current,
            onSelected = { onSelected(mode) },
        ))
    }
    builder.show(immersive)
}

internal fun AppCompatActivity.showSingleChoiceSheet(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    immersive: Boolean,
    emptyHint: CharSequence? = null,
    onSelected: (Int) -> Unit,
) {
    val builder = SheetBuilder(this)
    builder.addHandle()
    builder.addTitle(title)
    if (options.isEmpty()) {
        if (!emptyHint.isNullOrBlank()) builder.addEmptyState(emptyHint.toString())
    } else {
        options.forEachIndexed { index, label ->
            builder.addOption(SheetOption(
                title = label,
                selected = index == selectedIndex,
                onSelected = { onSelected(index) },
            ))
        }
    }
    builder.show(immersive)
}

internal fun AppCompatActivity.showThemeSheet(
    current: ThemeController.Mode,
    immersive: Boolean,
    onSelected: (ThemeController.Mode) -> Unit,
) {
    val builder = SheetBuilder(this)
    builder.addHandle()
    builder.addTitle(getString(R.string.settings_theme_sheet_title))
    ThemeController.Mode.entries.forEach { mode ->
        builder.addOption(SheetOption(
            title = getString(mode.labelRes),
            selected = mode == current,
            onSelected = { onSelected(mode) },
        ))
    }
    builder.show(immersive)
}

internal fun AppCompatActivity.showItemActionsSheet(
    item: MediaItemData,
    kind: MediaKind,
    progressMs: Long,
    isMediaStore: Boolean,
    immersive: Boolean,
    onPlay: () -> Unit,
    onMultiSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    val builder = SheetBuilder(this)
    builder.addHandle()
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(
            this@showItemActionsSheet.dimenPx(R.dimen.space_20),
            this@showItemActionsSheet.dimenPx(R.dimen.space_12),
            this@showItemActionsSheet.dimenPx(R.dimen.space_20),
            this@showItemActionsSheet.dimenPx(R.dimen.space_8),
        )
    }
    val title = TextView(this).apply {
        text = item.name
        gravity = Gravity.CENTER
        setTextAppearance(R.style.TextAppearance_Player_Headline)
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    header.addView(title)
    val metaText = buildString {
        append(getString(if (kind == MediaKind.VIDEO) R.string.meta_video else R.string.meta_audio))
        if (item.duration > 0) append(" · ").append(formatTime(item.duration))
        if (!isMediaStore) append(" · ").append(getString(R.string.media_external_source))
    }
    val meta = TextView(this).apply {
        text = metaText
        gravity = Gravity.CENTER
        setTextAppearance(R.style.TextAppearance_Player_Caption)
        setPadding(0, this@showItemActionsSheet.dimenPx(R.dimen.space_4), 0, 0)
    }
    header.addView(meta)
    builder.addCustom(header)

    val canResume = progressMs > 0 && item.duration > 0 && !PlaybackProgressPolicy.isFinished(progressMs, item.duration)
    val playLabel = if (canResume) getString(R.string.item_continue_play, formatTime(progressMs)) else getString(R.string.item_play)
    builder.addOption(SheetOption(
        title = playLabel,
        iconRes = R.drawable.ic_play,
        onSelected = onPlay,
    ))
    builder.addOption(SheetOption(
        title = getString(R.string.item_multi_select),
        iconRes = R.drawable.ic_library,
        onSelected = onMultiSelect,
    ))
    builder.addOption(SheetOption(
        title = getString(if (isMediaStore) R.string.item_delete_file else R.string.item_remove_external),
        iconRes = R.drawable.ic_trash,
        destructive = true,
        onSelected = onDelete,
    ))
    builder.addOption(SheetOption(
        title = getString(R.string.cancel),
        onSelected = null,
    ))
    builder.show(immersive)
}

/**
 * 把对话框的标题与正文居中：与提示胶囊、抽屉标题保持一致的居中风格。
 * 必须在 [AlertDialog.show] 之后调用（视图在 show 时才 inflate）。
 */
internal fun AlertDialog.centerPromptText() {
    findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.gravity = Gravity.CENTER
    findViewById<TextView>(android.R.id.message)?.gravity = Gravity.CENTER
}

internal fun AppCompatActivity.showConfirmDialog(
    title: CharSequence,
    message: CharSequence,
    positive: CharSequence,
    negative: CharSequence = getString(R.string.cancel),
    destructive: Boolean = false,
    onConfirm: (() -> Unit)? = null,
): AlertDialog {
    val dialog = MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_Player_Dialog)
        .setTitle(title)
        .setMessage(message)
        .setPositiveButton(positive) { _, _ -> onConfirm?.invoke() }
        .setNegativeButton(negative, null)
        .create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(
            ContextCompat.getColor(this, if (destructive) R.color.error else R.color.primary)
        )
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(
            ContextCompat.getColor(this, R.color.text_secondary)
        )
    }
    dialog.show()
    dialog.centerPromptText()
    return dialog
}
