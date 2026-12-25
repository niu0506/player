/** 界面级保留状态：跨配置重建存活，并把待处理的外部播放请求写入 SavedStateHandle。 */
package io.github.niu0506.player

import android.app.Application
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import java.io.File

internal class MainViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application) {

    /** 列表是否已完成首次装载；配置重建复用，进程重建后重新从仓库装载。 */
    var playlistLoaded: Boolean = false

    var pendingOpenUri: Uri?
        get() = savedStateHandle.get<String>(KEY_PENDING_OPEN_URI)?.toUri()
        set(value) {
            if (value == null) savedStateHandle.remove<String>(KEY_PENDING_OPEN_URI)
            else savedStateHandle[KEY_PENDING_OPEN_URI] = value.toString()
        }

    var pendingOpenName: String?
        get() = savedStateHandle.get<String>(KEY_PENDING_OPEN_NAME)
        set(value) {
            if (value == null) savedStateHandle.remove<String>(KEY_PENDING_OPEN_NAME)
            else savedStateHandle[KEY_PENDING_OPEN_NAME] = value
        }

    var pendingPlayUri: String?
        get() = savedStateHandle.get<String>(KEY_PENDING_PLAY_URI)
        set(value) {
            if (value == null) savedStateHandle.remove<String>(KEY_PENDING_PLAY_URI)
            else savedStateHandle[KEY_PENDING_PLAY_URI] = value
        }

    /** 系统删除确认期间需要跨 Activity 重建保留的当前操作。只保存当前批次，避免 Bundle 膨胀。 */
    var pendingFileDeleteUri: Uri?
        get() = savedStateHandle.get<String>(KEY_PENDING_DELETE_URI)?.toUri()
        set(value) {
            if (value == null) savedStateHandle.remove<String>(KEY_PENDING_DELETE_URI)
            else savedStateHandle[KEY_PENDING_DELETE_URI] = value.toString()
        }

    var pendingBatchDeleteUris: List<Uri>?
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
    var pendingBatchDeleteRemainderUris: List<Uri>?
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
