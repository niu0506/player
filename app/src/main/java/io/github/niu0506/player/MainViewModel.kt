/** 界面级保留状态：跨配置重建存活，并把待处理的外部播放请求写入 SavedStateHandle。 */
package io.github.niu0506.player

import android.app.Application
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle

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

    private companion object {
        const val KEY_PENDING_OPEN_URI = "pending_open_uri"
        const val KEY_PENDING_OPEN_NAME = "pending_open_name"
        const val KEY_PENDING_PLAY_URI = "pending_play_uri"
    }
}
