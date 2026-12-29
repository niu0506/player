package io.github.niu0506.player

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.github.niu0506.player.ui.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 冷启动冒烟：进入媒体库、切换页签、设置页展示版本号。
 *
 * 只依赖 manifest 组件与资源 id（不引用应用内部类）：由 `connectedDebugAndroidTest` 在
 * debug 变体上执行；staging 混淆包另由 CI 安装启动冒烟，确认 R8 混淆 / 资源压缩后仍能启动。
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

    @get:Rule(order = 1)
    val activityRule = ActivityScenarioRule(MainActivity::class.java)

    @Test
    fun coldStart_showsLibraryAndSwitchesTabs() {
        onView(withId(R.id.library_page)).check(matches(isDisplayed()))
        onView(withId(R.id.bottom_navigation)).check(matches(isDisplayed()))

        onView(withId(R.id.nav_settings)).perform(click())
        onView(withId(R.id.settings_page)).check(matches(isDisplayed()))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
        onView(withId(R.id.tv_settings_version))
            .check(matches(withText(context.getString(R.string.settings_version, version))))

        onView(withId(R.id.nav_media)).perform(click())
        onView(withId(R.id.library_page)).check(matches(isDisplayed()))
    }
}
