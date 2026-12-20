package io.github.niu0506.player

/** 仅用于展示与上下文动作的媒体类型推导；不修改数据层模型。 */
internal enum class MediaKind { VIDEO, AUDIO }

private val AUDIO_EXTENSIONS = setOf(
    "mp3", "m4a", "m4b", "aac", "flac", "wav", "ogg", "oga", "opus", "wma", "amr", "mka", "mid", "midi", "aiff", "ape",
)

internal fun mediaKindOf(item: MediaItemData): MediaKind {
    val uri = item.uri.toString().lowercase()
    if (uri.contains("/audio/") || uri.startsWith("content://media/external/audio")) return MediaKind.AUDIO
    if (uri.contains("/video/") || uri.startsWith("content://media/external/video")) return MediaKind.VIDEO
    val ext = item.name.substringAfterLast('.', "").lowercase()
    return if (ext in AUDIO_EXTENSIONS) MediaKind.AUDIO else MediaKind.VIDEO
}

internal enum class MediaFilter { ALL, VIDEO, AUDIO }

internal fun mediaMatchesFilter(item: MediaItemData, filter: MediaFilter): Boolean = when (filter) {
    MediaFilter.ALL -> true
    MediaFilter.VIDEO -> mediaKindOf(item) == MediaKind.VIDEO
    MediaFilter.AUDIO -> mediaKindOf(item) == MediaKind.AUDIO
}

internal fun mediaMatchesQuery(item: MediaItemData, query: String): Boolean {
    val q = query.trim()
    if (q.isEmpty()) return true
    return item.name.contains(q, ignoreCase = true) || item.folderKey.contains(q, ignoreCase = true)
}

/** 文件夹展示标题：把相对路径的分隔符排成「电影 / 科幻」。 */
internal fun displayFolderName(folderKey: String): String {
    val parts = folderKey.split('/').map { it.trim() }.filter { it.isNotEmpty() }
    return if (parts.isEmpty()) "" else parts.joinToString(" / ")
}
