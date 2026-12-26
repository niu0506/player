package io.github.niu0506.player.ui.common

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DimenRes
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.niu0506.player.R
import io.github.niu0506.player.data.formatTime
import io.github.niu0506.player.domain.MediaKind
import io.github.niu0506.player.domain.PlaybackMode
import io.github.niu0506.player.domain.PlaybackProgressPolicy
import io.github.niu0506.player.domain.PlaylistOrderMode
import io.github.niu0506.player.domain.formatSpeedLabel
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.ui.settings.ThemeController

internal data class SheetOption(
    val title: String,
    val subtitle: String? = null,
    @param:DrawableRes val iconRes: Int? = null,
    val selected: Boolean = false,
    val destructive: Boolean = false,
    val onSelected: (() -> Unit)? = null,
)

/** 从 dimens.xml 读取像素值；抽屉所有尺寸都走这里，禁止再写字面量。 */
private fun dimen(context: android.content.Context, @DimenRes id: Int): Int =
    context.resources.getDimensionPixelSize(id)

/** 墨光底部抽屉构建器：统一把手、圆角、标题、选项行、空态与全屏沉浸处理。 */
internal class SheetBuilder(private val activity: AppCompatActivity) {
    val dialog = BottomSheetDialog(activity, R.style.ThemeOverlay_Player_BottomSheet)
    val content = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setBackgroundResource(R.drawable.bg_bottom_sheet)
        setPadding(0, 0, 0, dimen(activity, R.dimen.space_24))
    }

    fun addHandle() {
        val handle = View(activity)
        handle.setBackgroundResource(R.drawable.bg_sheet_handle)
        val lp = LinearLayout.LayoutParams(
            dimen(activity, R.dimen.sheet_handle_width),
            dimen(activity, R.dimen.sheet_handle_height),
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dimen(activity, R.dimen.sheet_handle_top_margin)
        }
        content.addView(handle, lp)
    }

    fun addTitle(title: String, helper: CharSequence? = null) {
        val titleView = TextView(activity).apply {
            text = title
            setTextAppearance(R.style.TextAppearance_Player_Headline)
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            leftMargin = dimen(activity, R.dimen.space_20)
            rightMargin = dimen(activity, R.dimen.space_20)
            topMargin = dimen(activity, R.dimen.space_12)
        }
        content.addView(titleView, lp)
        if (!helper.isNullOrBlank()) {
            val helperView = TextView(activity).apply {
                text = helper
                setTextAppearance(R.style.TextAppearance_Player_Body)
                setTextColor(ContextCompat.getColor(activity, R.color.text_tertiary))
            }
            val hlp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dimen(activity, R.dimen.space_20)
                rightMargin = dimen(activity, R.dimen.space_20)
                topMargin = dimen(activity, R.dimen.space_6)
                bottomMargin = dimen(activity, R.dimen.space_8)
            }
            content.addView(helperView, hlp)
        }
    }

    fun addNote(text: CharSequence) {
        val view = TextView(activity).apply {
            this.text = text
            setTextAppearance(R.style.TextAppearance_Player_Body)
            setPadding(
                dimen(activity, R.dimen.space_20),
                dimen(activity, R.dimen.space_4),
                dimen(activity, R.dimen.space_20),
                dimen(activity, R.dimen.space_8),
            )
        }
        content.addView(view, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
    }

    fun addEmptyState(message: String) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(
                dimen(activity, R.dimen.space_24),
                dimen(activity, R.dimen.space_16),
                dimen(activity, R.dimen.space_24),
                dimen(activity, R.dimen.space_24),
            )
        }
        val icon = ImageView(activity).apply {
            setImageResource(R.drawable.ic_empty_media)
            layoutParams = LinearLayout.LayoutParams(
                dimen(activity, R.dimen.empty_art_size),
                dimen(activity, R.dimen.empty_art_size),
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
        ).apply { topMargin = dimen(activity, R.dimen.space_12) })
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
            minimumHeight = dimen(activity, R.dimen.row_option_height)
            setPadding(
                dimen(activity, R.dimen.space_20),
                dimen(activity, R.dimen.space_8),
                dimen(activity, R.dimen.space_16),
                dimen(activity, R.dimen.space_8),
            )
            isClickable = true
            isFocusable = true
            setBackgroundResource(
                if (option.selected) R.drawable.bg_sheet_option_selected else R.drawable.bg_sheet_option_ripple
            )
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
                dimen(activity, R.dimen.icon_lg),
                dimen(activity, R.dimen.icon_lg),
            ).apply { rightMargin = dimen(activity, R.dimen.space_12) }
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
            ).apply { topMargin = dimen(activity, R.dimen.space_2) })
        }
        row.addView(textBox)
        if (option.selected) {
            val check = ImageView(activity).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.primary))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(check, LinearLayout.LayoutParams(
                dimen(activity, R.dimen.icon_md),
                dimen(activity, R.dimen.icon_md),
            ).apply { leftMargin = dimen(activity, R.dimen.space_8) })
        }
        row.setOnClickListener {
            if (autoDismiss) dismiss()
            option.onSelected?.invoke()
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            leftMargin = dimen(activity, R.dimen.space_8)
            rightMargin = dimen(activity, R.dimen.space_8)
            bottomMargin = dimen(activity, R.dimen.space_2)
            topMargin = dimen(activity, R.dimen.space_2)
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
            addView(content, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ))
        }
        dialog.setContentView(scroll)
        try {
            dialog.behavior.skipCollapsed = true
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        } catch (_: Exception) {
            // 对话框尚未显示时 behavior 可能不可用。
        }
        dialog.window?.let { window ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            }
        }
        dialog.show()
        try {
            dialog.behavior.skipCollapsed = true
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        } catch (_: Exception) {
            // 某些系统版本上 behavior 状态设置失败不影响展示。
        }
        if (immersive) {
            dialog.window?.let { window ->
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    hide(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        }
        return dialog
    }
}

internal fun AppCompatActivity.showSpeedSheet(
    levels: FloatArray,
    selectedSpeed: Float,
    immersive: Boolean,
    onSelected: (Float) -> Unit,
) {
    val builder = SheetBuilder(this)
    builder.addHandle()
    builder.addTitle(getString(R.string.speed_dialog_title))
    val grid = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val pad = dimen(this@showSpeedSheet, R.dimen.space_12)
        setPadding(pad, pad, pad, 0)
    }
    val chunks = levels.toList().chunked(4)
    chunks.forEach { rowItems ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        rowItems.forEach { speed ->
            val label = formatSpeedLabel(speed)
            val selected = kotlin.math.abs(speed - selectedSpeed) < 0.001f
            val chip = TextView(this).apply {
                text = label
                setTextAppearance(R.style.TextAppearance_Player_BodyStrong)
                gravity = Gravity.CENTER
                setTextColor(
                    ContextCompat.getColor(
                        this@showSpeedSheet,
                        if (selected) R.color.on_primary_container else R.color.text_secondary,
                    )
                )
                setBackgroundResource(
                    if (selected) R.drawable.bg_tool_chip_selected else R.drawable.bg_tool_chip
                )
                isClickable = true
                isFocusable = true
                contentDescription = getString(R.string.speed_dialog_title) + " " + label
                setOnClickListener {
                    builder.dismiss()
                    onSelected(speed)
                }
            }
            val gap = dimen(this@showSpeedSheet, R.dimen.space_4)
            val lp = LinearLayout.LayoutParams(
                0,
                dimen(this@showSpeedSheet, R.dimen.touch_comfortable),
                1f,
            ).apply {
                leftMargin = gap
                rightMargin = gap
                topMargin = gap
                bottomMargin = gap
            }
            row.addView(chip, lp)
        }
        repeat(4 - rowItems.size) {
            val gap = dimen(this@showSpeedSheet, R.dimen.space_4)
            row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply {
                leftMargin = gap
                rightMargin = gap
            })
        }
        grid.addView(row)
    }
    builder.addCustom(grid)
    builder.addNote(getString(R.string.speed_sheet_note))
    builder.show(immersive)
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
        PlaybackMode.ORDER to (R.string.repeat_order to R.string.playback_mode_order_desc),
        PlaybackMode.REPEAT_ALL to (R.string.repeat_all to R.string.playback_mode_repeat_all_desc),
        PlaybackMode.REPEAT_ONE to (R.string.repeat_one to R.string.playback_mode_repeat_one_desc),
        PlaybackMode.SHUFFLE to (R.string.playback_mode_shuffle to R.string.playback_mode_shuffle_desc),
    )
    modes.forEach { entry ->
        val mode = entry.first
        val labels = entry.second
        builder.addOption(SheetOption(
            title = getString(labels.first),
            subtitle = getString(labels.second),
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

internal fun AppCompatActivity.showSortSheet(
    current: PlaylistOrderMode,
    immersive: Boolean,
    onSelected: (PlaylistOrderMode) -> Unit,
) {
    val builder = SheetBuilder(this)
    builder.addHandle()
    builder.addTitle(getString(R.string.sort_sheet_title))
    val modes = if (current == PlaylistOrderMode.MANUAL) {
        listOf(PlaylistOrderMode.DEFAULT, PlaylistOrderMode.NAME, PlaylistOrderMode.DURATION, PlaylistOrderMode.MANUAL)
    } else {
        listOf(PlaylistOrderMode.DEFAULT, PlaylistOrderMode.NAME, PlaylistOrderMode.DURATION)
    }
    modes.forEach { mode ->
        val titleRes = when (mode) {
            PlaylistOrderMode.DEFAULT -> R.string.sort_default
            PlaylistOrderMode.NAME -> R.string.sort_name
            PlaylistOrderMode.DURATION -> R.string.sort_duration
            PlaylistOrderMode.MANUAL -> R.string.sort_manual
        }
        val descRes = when (mode) {
            PlaylistOrderMode.DEFAULT -> R.string.sort_default_desc
            PlaylistOrderMode.NAME -> R.string.sort_name_desc
            PlaylistOrderMode.DURATION -> R.string.sort_duration_desc
            PlaylistOrderMode.MANUAL -> R.string.sort_manual_desc
        }
        builder.addOption(SheetOption(
            title = getString(titleRes),
            subtitle = getString(descRes),
            selected = mode == current,
            onSelected = { onSelected(mode) },
        ))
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
        setPadding(
            dimen(this@showItemActionsSheet, R.dimen.space_20),
            dimen(this@showItemActionsSheet, R.dimen.space_12),
            dimen(this@showItemActionsSheet, R.dimen.space_20),
            dimen(this@showItemActionsSheet, R.dimen.space_8),
        )
    }
    val title = TextView(this).apply {
        text = item.name
        textSize = 18f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(ContextCompat.getColor(this@showItemActionsSheet, R.color.text_primary))
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        setLineSpacing(0f, 1.12f)
    }
    header.addView(title)
    val metaText = buildString {
        append(getString(if (kind == MediaKind.VIDEO) R.string.meta_video else R.string.meta_audio))
        if (item.duration > 0) append(" · ").append(formatTime(item.duration))
        if (!isMediaStore) append(" · ").append(getString(R.string.media_external_source))
    }
    val meta = TextView(this).apply {
        text = metaText
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(ContextCompat.getColor(this@showItemActionsSheet, R.color.text_secondary))
        setPadding(0, dimen(this@showItemActionsSheet, R.dimen.space_4), 0, 0)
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
    return dialog
}
