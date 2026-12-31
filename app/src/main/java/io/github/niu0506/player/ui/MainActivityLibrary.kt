@file:Suppress("TooManyFunctions")
package io.github.niu0506.player.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import io.github.niu0506.player.MediaFilter
import io.github.niu0506.player.QueueState
import io.github.niu0506.player.R
import io.github.niu0506.player.isMediaStoreMediaUri
import io.github.niu0506.player.mediaKey
import io.github.niu0506.player.mediaKindOf
import kotlinx.coroutines.launch
import java.io.File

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
    adapter.submitList(playlist)
    libraryChrome.refreshState()
}

internal fun MainActivity.hideKeyboard() {
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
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

// 界面级保留状态：跨配置重建存活，并把待处理的外部播放请求写入 SavedStateHandle。

/** 界面级保留状态：跨配置重建存活，并承载删除/外部打开/队列的跨重建状态。 */
internal class MainViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application), DeletePendingState, ExternalOpenState, QueueState {

    /** 列表是否已完成首次装载；配置重建复用，进程重建后重新从仓库装载。 */
    var playlistLoaded: Boolean = false

    override var pendingOpenUri: Uri?
        get() = savedStateHandle.get<String>(KEY_PENDING_OPEN_URI)?.toUri()
        set(value) {
            if (value == null) savedStateHandle.remove<String>(KEY_PENDING_OPEN_URI)
            else savedStateHandle[KEY_PENDING_OPEN_URI] = value.toString()
        }

    override var pendingOpenName: String?
        get() = savedStateHandle.get<String>(KEY_PENDING_OPEN_NAME)
        set(value) {
            if (value == null) savedStateHandle.remove<String>(KEY_PENDING_OPEN_NAME)
            else savedStateHandle[KEY_PENDING_OPEN_NAME] = value
        }

    override var pendingPlayUri: String?
        get() = savedStateHandle.get<String>(KEY_PENDING_PLAY_URI)
        set(value) {
            if (value == null) savedStateHandle.remove<String>(KEY_PENDING_PLAY_URI)
            else savedStateHandle[KEY_PENDING_PLAY_URI] = value
        }

    /** 系统删除确认期间需要跨 Activity 重建保留的当前操作。只保存当前批次，避免 Bundle 膨胀。 */
    override var pendingFileDeleteUri: Uri?
        get() = savedStateHandle.get<String>(KEY_PENDING_DELETE_URI)?.toUri()
        set(value) {
            if (value == null) savedStateHandle.remove<String>(KEY_PENDING_DELETE_URI)
            else savedStateHandle[KEY_PENDING_DELETE_URI] = value.toString()
        }

    override var pendingBatchDeleteUris: List<Uri>?
        get() = savedStateHandle.get<ArrayList<String>>(KEY_PENDING_DELETE_URIS)
            ?.map { it.toUri() }
        set(value) {
            if (value == null) {
                savedStateHandle.remove<ArrayList<String>>(KEY_PENDING_DELETE_URIS)
            } else {
                savedStateHandle[KEY_PENDING_DELETE_URIS] = ArrayList(value.map(Uri::toString))
            }
        }

    /**
     * 后续系统删除批次落到应用私有文件，SavedStateHandle 只保存是否存在的标记。
     * 这样 Activity 重建/进程重启都不会把数千 URI 塞进 Binder Bundle。
     */
    override var pendingBatchDeleteRemainderUris: List<Uri>?
        get() {
            if (savedStateHandle.get<Boolean>(KEY_PENDING_DELETE_HAS_REMAINDER) != true) return null
            val file = pendingDeleteFile()
            return runCatching {
                file.readLines(Charsets.UTF_8)
                    .filter { it.isNotBlank() }
                    .map { it.toUri() }
            }.getOrNull()
        }
        set(value) {
            val file = pendingDeleteFile()
            if (value == null) {
                file.delete()
                savedStateHandle.remove<Boolean>(KEY_PENDING_DELETE_HAS_REMAINDER)
                return
            }
            val dir = file.parentFile
            if (dir != null && !dir.exists() && !dir.mkdirs()) return
            val temp = File(file.path + ".tmp")
            runCatching {
                temp.writeText(value.joinToString(separator = "\n", postfix = "\n") { it.toString() })
                check(temp.renameTo(file)) { "无法保存待删除队列" }
                savedStateHandle[KEY_PENDING_DELETE_HAS_REMAINDER] = true
            }.onFailure {
                temp.delete()
            }
        }

    private fun pendingDeleteFile(): File =
        File(getApplication<Application>().filesDir, "pending_deletes/pending.queue")

    private companion object {
        const val KEY_PENDING_OPEN_URI = "pending_open_uri"
        const val KEY_PENDING_OPEN_NAME = "pending_open_name"
        const val KEY_PENDING_PLAY_URI = "pending_play_uri"
        const val KEY_PENDING_DELETE_URI = "pending_delete_uri"
        const val KEY_PENDING_DELETE_URIS = "pending_delete_uris"
        const val KEY_PENDING_DELETE_HAS_REMAINDER = "pending_delete_has_remainder"
    }
}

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

// 底部导航的主要页面。
internal enum class AppTab { MEDIA, PLAY, SETTINGS }
