package io.github.niu0506.player.ui

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import io.github.niu0506.player.MediaFilter

/** 把 ViewModel 的唯一界面状态渲染到列表、多选栏与外壳；写路径只需修改状态。 */
@OptIn(UnstableApi::class)
@Suppress("CyclomaticComplexMethod", "ComplexCondition")
internal class LibraryUiRenderer(private val activity: MainActivity) {
    private var renderedState: LibraryUiState? = null

    fun render() {
        if (!activity.isAdapterReady || !activity.isBindingReady) return
        val state = activity.libraryState
        val prev = renderedState
        renderedState = state
        val listChanged = prev == null ||
            prev.playlist != state.playlist ||
            prev.libraryFilter != state.libraryFilter ||
            prev.searchQuery != state.searchQuery ||
            prev.searchActive != state.searchActive
        if (listChanged) {
            activity.adapter.filter = if (state.searchActive) MediaFilter.ALL else state.libraryFilter
            activity.adapter.query = if (state.searchActive) state.searchQuery else ""
            activity.adapter.searchMode = state.searchActive
            activity.adapter.submitList(state.playlist.toList())
            activity.syncPlaybackUi()
            if (activity.isSurfaceReady && !activity.surfaceController.isImmersive &&
                !activity.surfaceController.animationRunning()
            ) {
                activity.playbackUi.alignSurfaceForNowPlaying(animated = false)
            }
        }
        if (prev == null || prev.selectionMode != state.selectionMode ||
            prev.selectedKeys != state.selectedKeys || prev.searchActive != state.searchActive
        ) {
            activity.applySelectionVisibility()
            activity.updateSelectionUi()
        }
        if (prev == null || prev.currentTab != state.currentTab ||
            prev.searchActive != state.searchActive || prev.selectionMode != state.selectionMode
        ) {
            activity.applyAppChrome()
        }
        if (prev == null || listChanged || prev.scanInProgress != state.scanInProgress) {
            activity.refreshLibraryChrome()
        }
    }
}
