// 媒体库：筛选、搜索、多选与条目操作（MainActivity 的扩展，共享成员见 MainActivity.kt）。
@file:Suppress("TooManyFunctions")
package io.github.niu0506.player.ui

import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import io.github.niu0506.player.R
import io.github.niu0506.player.domain.MediaFilter
import io.github.niu0506.player.domain.PlaylistOrderMode
import io.github.niu0506.player.domain.isMediaStoreMediaUri
import io.github.niu0506.player.domain.mediaKindOf
import io.github.niu0506.player.model.mediaKey
import io.github.niu0506.player.ui.common.showItemActionsSheet
import io.github.niu0506.player.ui.nowplaying.PlayerSurfaceController
import kotlinx.coroutines.launch

internal fun MainActivity.refreshLibraryChrome() = libraryChrome.refreshChrome()

/** 本地数据加载失败后的手动重试；成功后恢复列表与播放队列展示。 */
internal fun MainActivity.retryLibraryLoad() {
    if (libraryChrome.isLoading) return
    libraryChrome.beginRetry()
    lifecycleScope.launch {
        val loaded = repository.awaitLoaded()
        if (isFinishing || isDestroyed) return@launch
        if (!loaded) {
            libraryChrome.onLoadResult(failed = true)
            refreshLibraryChrome()
            showBanner(
                text = getString(R.string.toast_repository_load_failed),
                kind = BannerKind.ERROR,
                durationMs = 8_000L,
            )
            return@launch
        }
        libraryChrome.onLoadResult(failed = false)
        if (!playlistLoaded) {
            loadPlaylist()
            playlistLoaded = true
        }
        renderPlaylist(repository.getPlaylist())
        controller?.let(::rebuildQueueAndClearPending)
    }
}

internal fun MainActivity.setFilter(filter: MediaFilter) {
    if (libraryFilter == filter) return
    libraryFilter = filter
    adapter.filter = if (searchActive) MediaFilter.ALL else filter
    adapter.submitList(playlist)
    binding.libraryPage.recyclerPlaylist.scrollToPosition(0)
    refreshLibraryChrome()
}

// ==================== 搜索 ====================

@OptIn(UnstableApi::class)
internal fun MainActivity.openSearch() {
    if (searchActive) return
    if (selectionMode) exitSelection()
    searchActive = true
    val page = binding.libraryPage
    page.libHeader.visibility = View.GONE
    page.selectionTopBar.visibility = View.GONE
    page.searchHeader.visibility = View.VISIBLE
    page.btnSearchClear.visibility = View.GONE
    page.searchInput.setText("")
    adapter.query = ""
    adapter.searchMode = true
    adapter.filter = MediaFilter.ALL
    adapter.grouped = false
    adapter.submitList(playlist)
    applyAppChrome()
    refreshLibraryChrome()
    if (surfaceController.mode == PlayerSurfaceController.SurfaceMode.MINI) surfaceController.hideSurface()
    page.searchInput.post {
        if (!searchActive) return@post
        page.searchInput.requestFocus()
        // 请求输入法：showSoftInput(…, SHOW_IMPLICIT) 已弃用，
        // 改用 WindowInsetsController 显式请求 IME，跨版本行为一致。
        WindowCompat.getInsetsController(window, page.searchInput)
            .show(WindowInsetsCompat.Type.ime())
    }
}

internal fun MainActivity.closeSearch() {
    if (!searchActive) return
    searchActive = false
    hideKeyboard()
    val page = binding.libraryPage
    page.searchInput.setText("")
    page.searchInput.clearFocus()
    page.searchHeader.visibility = View.GONE
    page.libHeader.visibility = View.VISIBLE
    page.btnSearchClear.visibility = View.GONE
    adapter.query = ""
    adapter.searchMode = false
    adapter.filter = libraryFilter
    adapter.grouped = repository.getPlaylistOrderMode() == PlaylistOrderMode.DEFAULT
    adapter.submitList(playlist)
    applyAppChrome()
    refreshLibraryChrome()
    playbackUi.alignSurfaceForNowPlaying(animated = false)
}

internal fun MainActivity.onSearchQueryChanged(text: String) {
    val page = binding.libraryPage
    page.btnSearchClear.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
    adapter.query = text
    adapter.searchMode = true
    adapter.filter = MediaFilter.ALL
    adapter.grouped = false
    adapter.submitList(playlist)
    libraryChrome.refreshState()
}

internal fun MainActivity.hideKeyboard() {
    val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(binding.libraryPage.searchInput.windowToken, 0)
}

// ==================== 多选与批量删除 ====================

@OptIn(UnstableApi::class)
internal fun MainActivity.enterSelection(uri: String? = null) {
    if (currentTab != AppTab.MEDIA) return
    if (searchActive) closeSearch()
    if (!selectionMode) {
        selectionMode = true
        selectedKeys.clear()
        binding.libraryPage.libHeader.visibility = View.GONE
        binding.libraryPage.searchHeader.visibility = View.GONE
        binding.libraryPage.selectionTopBar.visibility = View.VISIBLE
    }
    if (uri != null) selectedKeys.add(mediaKey(uri).value)
    if (uri == null && selectedKeys.isEmpty()) {
        // 空选择只可能来自异常状态，直接退出避免死界面
        exitSelection()
        return
    }
    updateSelectionUi()
    applyAppChrome()
    if (surfaceController.mode == PlayerSurfaceController.SurfaceMode.MINI) surfaceController.hideSurface()
    binding.libraryPage.recyclerPlaylist.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
}

internal fun MainActivity.exitSelection() {
    if (!selectionMode && selectedKeys.isEmpty()) return
    selectionMode = false
    selectedKeys.clear()
    if (isAdapterReady) adapter.updateSelection(false, emptySet())
    if (isBindingReady) {
        binding.libraryPage.selectionTopBar.visibility = View.GONE
        binding.contextBar.root.visibility = View.GONE
        if (!searchActive) binding.libraryPage.libHeader.visibility = View.VISIBLE
        applyAppChrome()
        refreshLibraryChrome()
        playbackUi.alignSurfaceForNowPlaying(animated = false)
    }
}

internal fun MainActivity.toggleSelected(uri: String) {
    if (!selectionMode) return
    val key = mediaKey(uri).value
    if (!selectedKeys.remove(key)) selectedKeys.add(key)
    if (selectedKeys.isEmpty()) {
        exitSelection()
    } else {
        updateSelectionUi()
    }
}

internal fun MainActivity.toggleSelectAll() {
    if (!selectionMode) return
    val visible = adapter.allVisibleKeys()
    if (visible.isEmpty()) return
    if (selectedKeys.containsAll(visible)) selectedKeys.clear() else selectedKeys.addAll(visible)
    if (selectedKeys.isEmpty()) exitSelection() else updateSelectionUi()
}

internal fun MainActivity.updateSelectionUi() {
    if (!isBindingReady || !isAdapterReady) return
    val page = binding.libraryPage
    val visible = adapter.allVisibleKeys()
    val allSelected = visible.isNotEmpty() && selectedKeys.containsAll(visible)
    page.tvSelectionCount.text = getString(R.string.selection_count, selectedKeys.size)
    page.btnSelectAll.text = getString(if (allSelected) R.string.selection_unselect_all else R.string.selection_all)
    val canDelete = selectedKeys.isNotEmpty()
    binding.contextBar.btnDeleteSelected.isEnabled = canDelete
    binding.contextBar.btnDeleteSelected.alpha = if (canDelete) 1f else 0.4f
    adapter.updateSelection(selectionMode, selectedKeys)
    updateHintMetrics()
}

internal fun MainActivity.pruneSelection() {
    if (selectedKeys.isEmpty()) return
    val valid = playlist.mapTo(HashSet()) { mediaKey(it.uri).value }
    selectedKeys.retainAll(valid)
    if (selectionMode && selectedKeys.isEmpty()) {
        selectionMode = false
        binding.libraryPage.selectionTopBar.visibility = View.GONE
        binding.contextBar.root.visibility = View.GONE
        if (!searchActive) binding.libraryPage.libHeader.visibility = View.VISIBLE
    }
    if (isAdapterReady) adapter.updateSelection(selectionMode, selectedKeys)
}

internal fun MainActivity.showItemActions(uri: String) {
    val index = indexOfUri(uri)
    val item = playlist.getOrNull(index) ?: return
    val kind = mediaKindOf(item)
    val progress = displayedProgress(uri)
    val isStore = isMediaStoreMediaUri(uri)
    showItemActionsSheet(
        item = item,
        kind = kind,
        progressMs = progress,
        isMediaStore = isStore,
        immersive = isImmersiveSelection,
        onPlay = { playSelectedMedia(uri) },
        onMultiSelect = { enterSelection(uri) },
        onDelete = { deletionCoordinator.requestDeleteItem(uri) },
    )
}
