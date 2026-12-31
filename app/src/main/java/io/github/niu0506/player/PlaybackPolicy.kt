package io.github.niu0506.player

import androidx.media3.common.Player
import kotlin.math.abs

/*
 * 播放与媒体库的判定规则。
 * ============================================================
 * 本文件只放「纯函数 + 纯状态机」，不依赖 Android 框架组件（仅引用 Media3 的 Player 常量），全部可被 JVM 单测直接覆盖：
 *
 *   PlaybackProgressPolicy   进度完成判定、续播位置、写入裁决
 *   PlaybackErrorTracker     播放失败轮次状态机（按事件序列推演）
 *   PlaybackMode             顺序/循环/随机四态与 Media3 参数的互斥映射
 *   mediaKindOf / MediaFilter 媒体类型推导与筛选、搜索匹配、文件夹展示名
 *
 * 之所以合并：这些规则主题一致（播放与媒体库的判断规则）、都很短，
 * 且经常被同一批测试同时引用，分多个文件反而增加跳转成本。
 */

/**
 * 用户可感知的播放模式。
 *
 * 旧界面把「随机」与「循环」拆成两个独立按钮，二者可以同时开启（例如随机 + 单曲循环），
 * 既重复又容易出现状态互相打架。这里收敛成一个互斥状态：任一时刻只属于一种模式，
 * 随机与顺序/循环不会同时生效。
 */
internal enum class PlaybackMode {
    /** 顺序播放：按队列顺序播到末尾后停止。 */
    ORDER,

    /** 列表循环：播完最后一项后从头继续。 */
    REPEAT_ALL,

    /** 单曲循环：当前项循环播放。 */
    REPEAT_ONE,

    /** 随机播放：打乱队列顺序播放。 */
    SHUFFLE,
}

/** [PlaybackMode] 对应的 Media3 播放参数。 */
internal data class PlaybackModeConfig(
    val shuffleEnabled: Boolean,
    val repeatMode: Int,
)

/** 把互斥的播放模式映射为 Media3 的 shuffle / repeat 参数。 */
internal fun playbackModeConfig(mode: PlaybackMode): PlaybackModeConfig = when (mode) {
    PlaybackMode.ORDER -> PlaybackModeConfig(false, Player.REPEAT_MODE_OFF)
    PlaybackMode.REPEAT_ALL -> PlaybackModeConfig(false, Player.REPEAT_MODE_ALL)
    PlaybackMode.REPEAT_ONE -> PlaybackModeConfig(false, Player.REPEAT_MODE_ONE)
    // 随机模式保持 REPEAT_OFF：随机播完一轮后与顺序播放一样停在末尾，
    // 不把「随机」偷偷叠加成「随机 + 列表循环」。
    PlaybackMode.SHUFFLE -> PlaybackModeConfig(true, Player.REPEAT_MODE_OFF)
}

/**
 * 从 Media3 当前参数反推用户模式。
 *
 * 随机优先：若同时存在 shuffle = true 与循环参数，界面只显示随机。
 */
internal fun playbackModeOf(shuffleEnabled: Boolean, repeatMode: Int): PlaybackMode = when {
    shuffleEnabled -> PlaybackMode.SHUFFLE
    repeatMode == Player.REPEAT_MODE_ALL -> PlaybackMode.REPEAT_ALL
    repeatMode == Player.REPEAT_MODE_ONE -> PlaybackMode.REPEAT_ONE
    else -> PlaybackMode.ORDER
}

/** 倍速展示文案：整数速度写成 `2x`，其余沿用 Float 文本（如 `1.5x`）。 */
internal fun formatSpeedLabel(speed: Float): String =
    if (speed % 1f == 0f) "${speed.toInt()}x" else "${speed}x"

/** 倍速按钮单击后的下一档速度：1x 与 2x 两档互切，其他速度一律回到 2x。 */
internal fun nextSpeedOnTap(current: Float): Float =
    if (abs(current - 2f) < 0.001f) 1f else 2f

/**
 * Activity 进入 STOPPED 时是否要暂停播放。
 *
 * 关闭小窗时系统可能先 stop Activity、后回调 `onPictureInPictureModeChanged(false)`，
 * 因此不能只依赖退出回调设置的 [pipExitPendingPause]。此时 Activity 仍处于 PiP 且
 * 屏幕亮着，说明用户点了小窗的关闭按钮；锁屏同样会 stop，但屏幕已熄灭，应保持后台
 * 音频继续播放。
 */
internal fun shouldPauseOnStopped(
    pipExitPendingPause: Boolean,
    isInPipMode: Boolean,
    isScreenInteractive: Boolean,
): Boolean = pipExitPendingPause || (isInPipMode && isScreenInteractive)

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

/** 界面侧断点判定入口；实际规则统一由 [PlaybackProgressPolicy] 承担。 */
internal fun resumablePositionMs(positionMs: Long?, durationMs: Long): Long? =
    PlaybackProgressPolicy.resumablePosition(positionMs, durationMs)

/** 播放失败轮次状态机：独立于 Media3 回调，便于按事件序列做 JVM 测试。 */

internal data class ErrorSkipDecision(
    val nextIndex: Int,
    val exhausted: Boolean,
) {
    val hasNext: Boolean get() = nextIndex >= 0
}

/** 队列中第一条本轮还没试过的条目下标；都试过则为 -1。 */
internal fun firstUntriedIndex(itemUris: List<String?>, attempted: Set<MediaKey>): Int {
    for (index in itemUris.indices) {
        val uri = itemUris[index]
        if (uri == null || mediaKey(uri) !in attempted) return index
    }
    return -1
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
        val untriedIndex = firstUntriedIndex(itemUris, attemptedKeys)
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

/*
 * 息屏 / 亮屏的视频播放策略。
 * 只接管视频：音频在息屏后仍留在后台正常播放；用户手动暂停的视频也不接管。
 */

/**
 * 息屏时是否暂停当前视频并记住「亮屏后续播」。
 *
 * 只对视频生效：音频在息屏后仍留在后台正常播放；本来就没在播（用户已暂停）也不接管。
 */
internal fun shouldPauseVideoOnScreenOff(isVideo: Boolean, playWhenReady: Boolean): Boolean =
    isVideo && playWhenReady

/**
 * 亮屏时是否恢复由息屏暂停的视频。
 *
 * [pausedByScreenOff] 表示这次暂停是息屏触发的：用户手动暂停、或期间已切换到音频时不恢复。
 */
internal fun shouldResumeVideoOnScreenOn(isVideo: Boolean, pausedByScreenOff: Boolean): Boolean =
    isVideo && pausedByScreenOff
