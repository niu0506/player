// 播放列表条目模型。
package io.github.niu0506.player.model

import android.net.Uri

/** 播放列表条目；[folderKey] 为空表示未分组（排序时置后）。 */
data class MediaItemData(
    val uri: Uri,
    val name: String,
    val duration: Long = 0L,
    val folderKey: String = "",
)
