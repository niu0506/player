// 应用级依赖容器：组合仓库与跨 Activity 生命周期的协调器。
package io.github.niu0506.player

import android.content.Context
import io.github.niu0506.player.data.PlayerRepository
import io.github.niu0506.player.playback.LibraryResetCoordinator
import io.github.niu0506.player.playback.PlaybackCoordinator

internal class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val playerRepository = PlayerRepository(appContext)

    val playbackCoordinator = PlaybackCoordinator(
        deleteProgress = { uris ->
            playerRepository.applyProgressUpdates(emptyMap(), uris)
        }
    )

    val libraryResetCoordinator by lazy {
        LibraryResetCoordinator(playbackCoordinator, playerRepository)
    }

    val libraryScanCoordinator by lazy {
        LibraryScanCoordinator(appContext, playbackCoordinator, playerRepository)
    }
}
