package io.github.niu0506.player

/*
 * 播放与媒体库的判定规则。
 * ============================================================
 * 本文件只放「纯函数 + 纯状态机」，不依赖 Android 框架，全部可被 JVM 单测直接覆盖：
 *
 *   PlaybackProgressPolicy   进度完成判定、续播位置、写入裁决
 *   PlaybackErrorTracker     播放失败轮次状态机（按事件序列推演）
 *   mediaKindOf / MediaFilter 媒体类型推导与筛选、搜索匹配、文件夹展示名
 *
 * 之所以合并：三者主题一致（播放与媒体库的判断规则）、都很短，
 * 且经常被同一批测试同时引用，分三个文件反而增加跳转成本。
 */

/** 播放进度统一策略：完成判定、续播、写入裁决与界面展示都只走这里。 */

internal sealed interface ProgressWriteDecision {

    /** 记录位置；已看完时记录总时长。 */
    data class Store(val positionMs: Long) : ProgressWriteDecision

    data object Skip : ProgressWriteDecision
}

/** 距末尾 5 秒内视为已看完。 */
internal const val PROGRESS_FINISH_TAIL_MS = 5_000L

internal object PlaybackProgressPolicy {

    /** 是否到达末尾（5 秒或 10% 容差）。 */
    fun isFinished(positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0) return false
        val tail = minOf(PROGRESS_FINISH_TAIL_MS, durationMs / 10)
        return positionMs >= durationMs - tail
    }

    /** 可续播位置；无记录、开头或已看完时返回 null。 */
    fun resumablePosition(positionMs: Long?, durationMs: Long): Long? =
        if (positionMs != null && positionMs > 0 && !isFinished(positionMs, durationMs)) {
            positionMs
        } else {
            null
        }

    /**
     * 完成标记写入的时长。
     *
     * [playerDurationMs] 是播放器解析时长，[playlistDurationMs] 是列表/扫描时长。列表时长
     * 不可用时沿用播放器时长；任一来源判定播完时，按列表口径写 marker，保证读侧一致。
     */
    fun completionMarkerDuration(
        positionMs: Long,
        playerDurationMs: Long,
        playlistDurationMs: Long,
    ): Long {
        if (playlistDurationMs <= 0L) return playerDurationMs
        val finished = isFinished(positionMs, playerDurationMs) ||
            isFinished(positionMs, playlistDurationMs)
        return if (finished) playlistDurationMs else playerDurationMs
    }

    /**
     * 进度写入裁决。
     *
     * 位置或时长未知时按位置记录，0 跳过（0 不覆盖旧值）。
     */
    fun writeDecision(
        positionMs: Long,
        durationMs: Long,
        markerDurationMs: Long = durationMs,
    ): ProgressWriteDecision {
        if (isFinished(positionMs, durationMs) || isFinished(positionMs, markerDurationMs)) {
            return ProgressWriteDecision.Store(markerDurationMs)
        }
        if (positionMs <= 0) return ProgressWriteDecision.Skip
        return ProgressWriteDecision.Store(positionMs)
    }

    /**
     * 列表展示值：当前条目以实时位置为准；播放器已到末尾时优先保留已落盘的完成标记，
     * 避免播放器时长与列表时长口径差异把“已看完”显示成未播完。
     */
    fun displayPosition(
        storedProgressMs: Long,
        livePositionMs: Long,
        playerDurationMs: Long,
    ): Long = if (livePositionMs > 0L &&
        playerDurationMs > 0L &&
        isFinished(livePositionMs, playerDurationMs)
    ) {
        maxOf(livePositionMs, storedProgressMs)
    } else {
        livePositionMs
    }
}

/** 兼容既有调用与单测的薄入口；实际规则统一由 [PlaybackProgressPolicy] 承担。 */
internal fun isProgressFinished(positionMs: Long, durationMs: Long): Boolean =
    PlaybackProgressPolicy.isFinished(positionMs, durationMs)

internal fun resumablePositionMs(positionMs: Long?, durationMs: Long): Long? =
    PlaybackProgressPolicy.resumablePosition(positionMs, durationMs)

internal fun decideProgressWrite(
    positionMs: Long,
    durationMs: Long,
    markerDurationMs: Long = durationMs,
): ProgressWriteDecision = PlaybackProgressPolicy.writeDecision(positionMs, durationMs, markerDurationMs)

/** 播放失败轮次状态机：独立于 Media3 回调，便于按事件序列做 JVM 测试。 */

internal data class ErrorSkipDecision(
    val nextIndex: Int,
    val exhausted: Boolean,
) {
    val hasNext: Boolean get() = nextIndex >= 0
}

internal class PlaybackErrorTracker {

    private val attemptedKeys = mutableSetOf<MediaKey>()
    private var attempts = 0

    fun reset() {
        attemptedKeys.clear()
        attempts = 0
    }

    fun recordFailure(uri: String?) {
        uri?.let { attemptedKeys.add(mediaKey(it)) }
        attempts++
    }

    /**
     * 根据本轮已失败集合决定下一项；[itemUris] 是当前播放器队列，顺序与播放器一致。
     * URI 无法识别时仍按尝试次数收敛，避免无限跳项。
     */
    fun planNext(
        itemUris: List<String?>,
        hasNext: Boolean,
        nextIndex: Int,
        repeatOne: Boolean,
    ): ErrorSkipDecision {
        val attemptedCount = itemUris.count { uri ->
            uri != null && mediaKey(uri) in attemptedKeys
        }
        val exhausted = isPlaylistExhausted(
            itemCount = itemUris.size,
            attemptedCount = attemptedCount,
            attempts = attempts,
        )
        val untriedIndex = itemUris.indexOfFirst { uri ->
            uri == null || mediaKey(uri) !in attemptedKeys
        }
        return ErrorSkipDecision(
            nextIndex = planErrorSkip(
                exhausted = exhausted,
                hasNext = hasNext,
                nextIndex = nextIndex,
                repeatOne = repeatOne,
                untriedIndex = untriedIndex,
            ),
            exhausted = exhausted,
        )
    }
}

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
    return q.isEmpty() || item.name.contains(q, ignoreCase = true) || item.folderKey.contains(q, ignoreCase = true)
}

/** 文件夹展示标题：把相对路径的分隔符排成「电影 / 科幻」。 */
internal fun displayFolderName(folderKey: String): String {
    val parts = folderKey.split('/').map { it.trim() }.filter { it.isNotEmpty() }
    return if (parts.isEmpty()) "" else parts.joinToString(" / ")
}
