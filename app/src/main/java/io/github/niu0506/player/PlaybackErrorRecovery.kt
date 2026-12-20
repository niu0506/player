/** 播放失败轮次状态机：独立于 Media3 回调，便于按事件序列做 JVM 测试。 */
package io.github.niu0506.player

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
