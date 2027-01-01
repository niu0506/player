package io.github.niu0506.player.ui

import android.app.Application
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import io.github.niu0506.player.MediaFilter
import io.github.niu0506.player.MediaItemData
import io.github.niu0506.player.PlayerApp
import io.github.niu0506.player.QueueState
import io.github.niu0506.player.mediaKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** 媒体库界面状态：播放列表副本由仓库流驱动，其余为纯界面状态。 */
internal data class LibraryUiState(
    val playlist: List<MediaItemData> = emptyList(),
    val currentTab: AppTab = AppTab.MEDIA,
    val lastContentTab: AppTab = AppTab.MEDIA,
    val selectionMode: Boolean = false,
    val selectedKeys: Set<String> = emptySet(),
    val searchActive: Boolean = false,
    val searchQuery: String = "",
    val libraryFilter: MediaFilter = MediaFilter.ALL,
    val scanInProgress: Boolean = false,
)

// 界面级保留状态：跨配置重建存活，并把待处理的外部播放请求写入 SavedStateHandle。

/** 界面级保留状态：跨配置重建存活，并承载删除/外部打开/队列的跨重建状态。 */
internal class MainViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application), DeletePendingState, ExternalOpenState, QueueState {
    private val repository = (application as PlayerApp).container.playerRepository

    private val _uiState = MutableStateFlow(LibraryUiState(playlist = repository.getPlaylist()))
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    /** 列表是否已完成首次装载；配置重建复用，进程重建后重新从仓库装载。 */
    var playlistLoaded: Boolean = false

    init {
        viewModelScope.launch {
            repository.playlistFlow.collect { playlist ->
                updateState { current ->
                    val valid = playlist.mapTo(HashSet()) { mediaKey(it.uri).value }
                    val retained = current.selectedKeys.filterTo(LinkedHashSet()) { it in valid }
                    current.copy(
                        playlist = playlist,
                        selectedKeys = retained,
                        selectionMode = current.selectionMode && retained.isNotEmpty(),
                    )
                }
            }
        }
    }

    fun updateState(transform: (LibraryUiState) -> LibraryUiState) {
        _uiState.update(transform)
    }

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
