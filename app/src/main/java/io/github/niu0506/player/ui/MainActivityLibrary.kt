@file:Suppress("TooManyFunctions")
package io.github.niu0506.player.ui

import android.content.Context
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import io.github.niu0506.player.MediaFilter
import io.github.niu0506.player.R
import io.github.niu0506.player.isMediaStoreMediaUri
import io.github.niu0506.player.mediaKey
import io.github.niu0506.player.mediaKindOf
import kotlinx.coroutines.launch

// 媒体库：筛选、搜索、多选与条目操作（MainActivity 的扩展，共享成员见 MainActivity.kt）。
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
        renderLibraryState()
    }
}

internal fun MainActivity.setFilter(filter: MediaFilter) {
    if (libraryFilter == filter) return
    libraryFilter = filter
    renderLibraryState()
    binding.libraryPage.recyclerPlaylist.scrollToPosition(0)
}

// ==================== 搜索 ====================

@OptIn(UnstableApi::class)
internal fun MainActivity.openSearch() {
    if (searchActive) return
    if (selectionMode) exitSelection()
    mainHandler.removeCallbacks(searchDebounceRunnable)
    viewModel.updateState { it.copy(searchActive = true, searchQuery = "") }
    val page = binding.libraryPage
    page.btnSearchClear.visibility = View.GONE
    page.searchInput.setText("")
    renderLibraryState()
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
    mainHandler.removeCallbacks(searchDebounceRunnable)
    viewModel.updateState { it.copy(searchActive = false, searchQuery = "") }
    hideKeyboard()
    val page = binding.libraryPage
    page.searchInput.setText("")
    page.searchInput.clearFocus()
    page.btnSearchClear.visibility = View.GONE
    renderLibraryState()
    playbackUi.alignSurfaceForNowPlaying(animated = false)
}

internal fun MainActivity.onSearchQueryChanged(text: String) {
    val page = binding.libraryPage
    page.btnSearchClear.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
    // 输入防抖：逐键全量过滤 + DiffUtil 会在主线程反复跑，连续输入时改为停顿 200ms 后一次
    mainHandler.removeCallbacks(searchDebounceRunnable)
    if (text.isEmpty()) {
        // 清空立即生效，不等防抖
        applySearchQuery("")
        return
    }
    mainHandler.postDelayed(searchDebounceRunnable, SEARCH_DEBOUNCE_MS)
}

internal fun MainActivity.applySearchQuery(text: String) {
    viewModel.updateState { it.copy(searchQuery = text) }
    renderLibraryState()
}

/** 搜索输入防抖时长：停顿后按输入框当前内容刷新一次。 */
private const val SEARCH_DEBOUNCE_MS = 200L

internal fun MainActivity.hideKeyboard() {
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(binding.libraryPage.searchInput.windowToken, 0)
}

// ==================== 多选与批量删除 ====================

@OptIn(UnstableApi::class)
internal fun MainActivity.enterSelection(uri: String? = null) {
    if (currentTab != AppTab.MEDIA) return
    if (searchActive) closeSearch()
    val key = uri?.let { mediaKey(it).value }
    viewModel.updateState { state ->
        val keys = if (key != null) state.selectedKeys + key else state.selectedKeys
        state.copy(selectionMode = true, selectedKeys = keys)
    }
    if (uri == null && selectedKeys.isEmpty()) {
        // 空选择只可能来自异常状态，直接退出避免死界面
        exitSelection()
        return
    }
    renderLibraryState()
    if (surfaceController.mode == PlayerSurfaceController.SurfaceMode.MINI) surfaceController.hideSurface()
    binding.libraryPage.recyclerPlaylist.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
}

internal fun MainActivity.exitSelection() {
    if (!selectionMode && selectedKeys.isEmpty()) return
    viewModel.updateState { it.copy(selectionMode = false, selectedKeys = emptySet()) }
    renderLibraryState()
    playbackUi.alignSurfaceForNowPlaying(animated = false)
}

internal fun MainActivity.toggleSelected(uri: String) {
    if (!selectionMode) return
    val key = mediaKey(uri).value
    val next = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    if (next.isEmpty()) {
        exitSelection()
    } else {
        viewModel.updateState { it.copy(selectedKeys = next) }
        renderLibraryState()
    }
}

internal fun MainActivity.toggleSelectAll() {
    if (!selectionMode) return
    val visible = adapter.allVisibleKeys()
    if (visible.isEmpty()) return
    val next = if (selectedKeys.containsAll(visible)) emptySet() else visible
    if (next.isEmpty()) {
        exitSelection()
    } else {
        viewModel.updateState { it.copy(selectedKeys = next) }
        renderLibraryState()
    }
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

/** 按当前状态同步搜索头、多选栏与列表头的可见性。 */
internal fun MainActivity.applySelectionVisibility() {
    if (!isBindingReady) return
    val page = binding.libraryPage
    val selecting = selectionMode && !searchActive
    page.libHeader.visibility = if (!searchActive && !selecting) View.VISIBLE else View.GONE
    page.searchHeader.visibility = if (searchActive) View.VISIBLE else View.GONE
    page.selectionTopBar.visibility = if (selecting) View.VISIBLE else View.GONE
    binding.contextBar.root.visibility = if (selecting) View.VISIBLE else View.GONE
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

// 底部导航的主要页面。
internal enum class AppTab { MEDIA, PLAY, SETTINGS }
