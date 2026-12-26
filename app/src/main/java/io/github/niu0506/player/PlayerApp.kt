// 应用入口：创建依赖容器并做启动初始化。
package io.github.niu0506.player

import android.app.Application
import io.github.niu0506.player.ui.settings.ThemeController

class PlayerApp : Application() {
    internal lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ThemeController.applySaved(this)
        container.playerRepository.ensureLoaded()
    }
}
