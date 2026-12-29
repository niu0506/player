package io.github.niu0506.player

import android.Manifest
import android.content.Context
import android.os.Build
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.github.niu0506.player.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 冷启动冒烟：进入媒体库、切换页签、设置页展示版本号。
 *
 * 只依赖 manifest 组件与资源 id（不引用应用内部类）：由 `connectedDebugAndroidTest` 在
 * debug 变体上执行；staging 混淆包另由 CI 安装启动冒烟，确认 R8 混淆 / 资源压缩后仍能启动。
 *
 * 不用 Espresso 的 onView：骨架屏呼吸动画与 1 秒进度轮询会持续向主线程投递消息，
 * Espresso 的 idle 条件（DELAY_HAS_PAST）永远等不到，直接断言视图状态更稳定。
 */
@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {

    @get:Rule(order = 0)
    val notificationPermission: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            GrantPermissionRule.grant()
        }

    @Test
    fun coldStart_showsLibraryAndSwitchesTabs() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            val version = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrNull().orEmpty()

            scenario.onActivity { activity ->
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.library_page).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.bottom_navigation).visibility)

                activity.findViewById<View>(R.id.nav_settings).performClick()
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.settings_page).visibility)
                assertEquals(
                    context.getString(R.string.settings_version, version),
                    activity.findViewById<TextView>(R.id.tv_settings_version).text.toString(),
                )

                activity.findViewById<View>(R.id.nav_media).performClick()
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.library_page).visibility)
            }
        }
    }
}
