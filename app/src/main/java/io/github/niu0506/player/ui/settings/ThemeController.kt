package io.github.niu0506.player.ui.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import io.github.niu0506.player.R

/** 外观主题偏好：默认跟随系统，可在设置中强制浅色或深色。 */
internal object ThemeController {
    private const val PREFS = "appearance"
    private const val KEY_THEME_MODE = "theme_mode"

    enum class Mode(
        val stored: String,
        @param:StringRes val labelRes: Int,
        val nightMode: Int,
    ) {
        SYSTEM("system", R.string.settings_theme_follow, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM),
        LIGHT("light", R.string.settings_theme_light, AppCompatDelegate.MODE_NIGHT_NO),
        DARK("dark", R.string.settings_theme_dark, AppCompatDelegate.MODE_NIGHT_YES),
    }

    fun read(context: Context): Mode {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_THEME_MODE, Mode.SYSTEM.stored)
        return Mode.entries.firstOrNull { it.stored == raw } ?: Mode.SYSTEM
    }

    /** 在 Activity 创建前应用持久化的主题（Application.onCreate 调用一次）。 */
    fun applySaved(context: Context) {
        AppCompatDelegate.setDefaultNightMode(read(context).nightMode)
    }

    fun set(context: Context, mode: Mode) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit { putString(KEY_THEME_MODE, mode.stored) }
        AppCompatDelegate.setDefaultNightMode(mode.nightMode)
    }
}
