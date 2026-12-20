/** 播放进度统一策略：完成判定、续播、写入裁决与界面展示都只走这里。 */
package io.github.niu0506.player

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
