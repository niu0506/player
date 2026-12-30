package io.github.niu0506.player

import android.net.FakeUri
import androidx.media3.common.Player
import io.github.niu0506.player.data.mergeProgressMap
import io.github.niu0506.player.data.withOrderedRetry
import io.github.niu0506.player.domain.MediaKind
import io.github.niu0506.player.domain.PlaybackErrorTracker
import io.github.niu0506.player.domain.PlaybackMode
import io.github.niu0506.player.domain.PlaybackProgressPolicy
import io.github.niu0506.player.domain.firstUntriedIndex
import io.github.niu0506.player.domain.mediaKindOf
import io.github.niu0506.player.domain.playbackModeConfig
import io.github.niu0506.player.domain.playbackModeOf
import io.github.niu0506.player.domain.shouldPauseOnStopped
import io.github.niu0506.player.domain.shouldPauseVideoOnScreenOff
import io.github.niu0506.player.domain.shouldResumeVideoOnScreenOn
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.MediaKey
import io.github.niu0506.player.playback.isPlaylistExhausted
import io.github.niu0506.player.playback.planErrorSkip
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackModeTest {

    @Test
    fun `order mode disables shuffle and repeat`() {
        val config = playbackModeConfig(PlaybackMode.ORDER)
        assertEquals(false, config.shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_OFF, config.repeatMode)
    }

    @Test
    fun `repeat modes are exclusive with shuffle`() {
        assertEquals(false, playbackModeConfig(PlaybackMode.REPEAT_ALL).shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, playbackModeConfig(PlaybackMode.REPEAT_ALL).repeatMode)
        assertEquals(false, playbackModeConfig(PlaybackMode.REPEAT_ONE).shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_ONE, playbackModeConfig(PlaybackMode.REPEAT_ONE).repeatMode)
        assertEquals(true, playbackModeConfig(PlaybackMode.SHUFFLE).shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_OFF, playbackModeConfig(PlaybackMode.SHUFFLE).repeatMode)
    }

    @Test
    fun `mode round trips through player state`() {
        PlaybackMode.entries.forEach { mode ->
            val config = playbackModeConfig(mode)
            assertEquals(mode, playbackModeOf(config.shuffleEnabled, config.repeatMode))
        }
    }

    @Test
    fun `shuffle wins over stale repeat state`() {
        // 旧版本允许随机与列表循环同时存在；合并入口后统一显示随机，下一次应用模式会纠正互斥值。
        assertEquals(PlaybackMode.SHUFFLE, playbackModeOf(true, Player.REPEAT_MODE_ALL))
        assertEquals(PlaybackMode.SHUFFLE, playbackModeOf(true, Player.REPEAT_MODE_ONE))
    }
}

/** 统一进度策略的完成标记与展示口径。 */
class PlaybackProgressPolicyTest {

    @Test
    fun `completion marker uses list duration when either source says finished`() {
        assertEquals(
            65_000L,
            PlaybackProgressPolicy.completionMarkerDuration(
                positionMs = 59_000L,
                playerDurationMs = 60_000L,
                playlistDurationMs = 65_000L,
            ),
        )
        // 列表时长更短时，靠近列表末尾也按完成处理，标记写列表口径
        assertEquals(
            52_000L,
            PlaybackProgressPolicy.completionMarkerDuration(
                positionMs = 50_000L,
                playerDurationMs = 60_000L,
                playlistDurationMs = 52_000L,
            ),
        )
    }

    @Test
    fun `completion marker falls back to player duration when list duration is unknown`() {
        assertEquals(
            60_000L,
            PlaybackProgressPolicy.completionMarkerDuration(10_000L, 60_000L, 0L),
        )
    }

    @Test
    fun `display position keeps stored completion marker at player end`() {
        assertEquals(
            65_000L,
            PlaybackProgressPolicy.displayPosition(
                storedProgressMs = 65_000L,
                livePositionMs = 60_000L,
                playerDurationMs = 60_000L,
            ),
        )
        assertEquals(
            12_000L,
            PlaybackProgressPolicy.displayPosition(10_000L, 12_000L, 60_000L),
        )
    }
}

class PlaybackProgressTest {

    @Test
    fun `empty disk keeps only positive writes`() {
        val result = mergeProgressMap(emptyMap(), mapOf("a" to 1000L, "b" to 0L), emptySet())
        assertEquals(mapOf("a" to 1000L), result)
    }

    @Test
    fun `zero value does not overwrite existing positive progress`() {
        val result = mergeProgressMap(mapOf("a" to 1000L), mapOf("a" to 0L), emptySet())
        assertEquals(mapOf("a" to 1000L), result)
    }

    @Test
    fun `positive write overwrites existing value`() {
        val result = mergeProgressMap(
            mapOf("a" to 1000L, "b" to 500L),
            mapOf("a" to 8000L),
            emptySet()
        )
        assertEquals(mapOf("a" to 8000L, "b" to 500L), result)
    }

    @Test
    fun `removed then written same uri ends up written`() {

        val result = mergeProgressMap(
            emptyMap(),
            mapOf("a" to 1000L),
            setOf("a")
        )
        assertEquals(mapOf("a" to 1000L), result)
    }

    @Test
    fun `removes take precedence over existing disk value`() {
        val result = mergeProgressMap(
            mapOf("a" to 1000L, "b" to 500L),
            mapOf("b" to 5000L),
            setOf("a")
        )
        assertEquals(mapOf("b" to 5000L), result)
    }

    @Test
    fun `empty writes and removes leave disk unchanged`() {
        val disk = mapOf("a" to 1000L)
        assertEquals(disk, mergeProgressMap(disk, emptyMap(), emptySet()))
    }
}

class PipStopPolicyTest {

    @Test
    fun `closing pip while screen is on pauses playback`() {
        assertTrue(shouldPauseOnStopped(
            pipExitPendingPause = false,
            isInPipMode = true,
            isScreenInteractive = true,
        ))
    }

    @Test
    fun `locking screen in pip keeps background audio playing`() {
        assertFalse(shouldPauseOnStopped(
            pipExitPendingPause = false,
            isInPipMode = true,
            isScreenInteractive = false,
        ))
    }

    @Test
    fun `explicit pip exit still pauses even if the screen is off`() {
        assertTrue(shouldPauseOnStopped(
            pipExitPendingPause = true,
            isInPipMode = true,
            isScreenInteractive = false,
        ))
    }

    @Test
    fun `ordinary stop outside pip does not pause`() {
        assertFalse(shouldPauseOnStopped(
            pipExitPendingPause = false,
            isInPipMode = false,
            isScreenInteractive = true,
        ))
    }
}

/** 息屏暂停 / 亮屏续播只接管视频，音频留在后台继续播放。 */
class ScreenOffVideoPolicyTest {

    @Test
    fun `video playing pauses when screen turns off`() {
        assertTrue(shouldPauseVideoOnScreenOff(isVideo = true, playWhenReady = true))
    }

    @Test
    fun `audio keeps playing when screen turns off`() {
        assertFalse(shouldPauseVideoOnScreenOff(isVideo = false, playWhenReady = true))
    }

    @Test
    fun `user paused video is not taken over`() {
        assertFalse(shouldPauseVideoOnScreenOff(isVideo = true, playWhenReady = false))
    }

    @Test
    fun `screen on resumes video paused by screen off`() {
        assertTrue(shouldResumeVideoOnScreenOn(isVideo = true, pausedByScreenOff = true))
    }

    @Test
    fun `screen on does not resume user paused video`() {
        assertFalse(shouldResumeVideoOnScreenOn(isVideo = true, pausedByScreenOff = false))
    }

    @Test
    fun `screen on does not resume audio after item switch`() {
        assertFalse(shouldResumeVideoOnScreenOn(isVideo = false, pausedByScreenOff = true))
    }

    @Test
    fun `media kind falls back to uri path and file extension`() {
        assertEquals(
            MediaKind.AUDIO,
            mediaKindOf(MediaItemData(FakeUri("content://media/external/audio/media/1"), "song.mp3")),
        )
        assertEquals(
            MediaKind.VIDEO,
            mediaKindOf(MediaItemData(FakeUri("content://media/external/video/media/2"), "movie.mp4")),
        )
        assertEquals(
            MediaKind.AUDIO,
            mediaKindOf(MediaItemData(FakeUri("content://private/copy"), "voice.flac")),
        )
        assertEquals(
            MediaKind.VIDEO,
            mediaKindOf(MediaItemData(FakeUri("content://private/copy"), "clip.mkv")),
        )
    }
}

/** 「整份列表都无法播放」判定与出错跳项的回归测试。 */
class ErrorSkipPlanTest {

    @Test
    fun `list is exhausted only after every item has been attempted`() {
        assertFalse(isPlaylistExhausted(itemCount = 5, attemptedCount = 3, attempts = 3))
        assertFalse(isPlaylistExhausted(itemCount = 5, attemptedCount = 4, attempts = 4))
        assertTrue(isPlaylistExhausted(itemCount = 5, attemptedCount = 5, attempts = 5))
    }

    @Test
    fun `attempt bound converges when no uri can be collected`() {
        // uri 为 null 时集合不增长，靠尝试次数收敛，避免无限跳项
        assertFalse(isPlaylistExhausted(itemCount = 3, attemptedCount = 0, attempts = 2))
        assertTrue(isPlaylistExhausted(itemCount = 3, attemptedCount = 0, attempts = 3))
    }

    @Test
    fun `empty queue is never exhausted`() {
        assertFalse(isPlaylistExhausted(itemCount = 0, attemptedCount = 0, attempts = 0))
    }

    @Test
    fun `skip follows the queue forward while items remain`() {
        assertEquals(
            4,
            planErrorSkip(
                exhausted = false,
                hasNext = true,
                nextIndex = 4,
                repeatOne = false,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `skip wraps to the first untried item at the end of the queue`() {
        // 从列表中间开始播、后面全失败时回到前面没试过的条目继续：
        // 否则「整份列表都无法播放」永远不成立，阻断弹窗不会出现
        assertEquals(
            0,
            planErrorSkip(
                exhausted = false,
                hasNext = false,
                nextIndex = -1,
                repeatOne = false,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `repeat one never wraps to another item`() {
        assertEquals(
            -1,
            planErrorSkip(
                exhausted = false,
                hasNext = false,
                nextIndex = -1,
                repeatOne = true,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `exhausted list stops skipping`() {
        assertEquals(
            -1,
            planErrorSkip(
                exhausted = true,
                hasNext = true,
                nextIndex = 4,
                repeatOne = false,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `first untried index skips attempted items`() {
        assertEquals(0, firstUntriedIndex(listOf("a", "b"), emptySet()))
        assertEquals(1, firstUntriedIndex(listOf("a", "b"), setOf(MediaKey("a"))))
        assertEquals(
            1,
            firstUntriedIndex(listOf("a", "b", "c"), setOf(MediaKey("a"), MediaKey("c"))),
        )
        assertEquals(
            -1,
            firstUntriedIndex(listOf("a", "b"), setOf(MediaKey("a"), MediaKey("b"))),
        )
        assertEquals(-1, firstUntriedIndex(emptyList(), emptySet()))
    }

    @Test
    fun `item without uri still counts as untried`() {
        // 拿不到 uri 的条目仍需尝试，否则永远无法计入失败覆盖
        assertEquals(1, firstUntriedIndex(listOf("a", null), setOf(MediaKey("a"))))
    }
}

class OrderedRetryTest {

    @Test
    fun `retry holds the lock so later writes cannot overtake`() = runBlocking {
        val mutex = Mutex()
        val events = mutableListOf<String>()
        val firstStarted = CompletableDeferred<Unit>()
        var firstAttempts = 0

        val first = launch(Dispatchers.Default) {
            withOrderedRetry(mutex, maxAttempts = 2, retryDelayMs = 20) {
                firstAttempts++
                if (firstAttempts == 1) {
                    firstStarted.complete(Unit)
                    throw IllegalStateException("first attempt fails")
                }
                events += "first-success"
            }
        }
        firstStarted.await()
        val second = launch(Dispatchers.Default) {
            withOrderedRetry(mutex, maxAttempts = 1, retryDelayMs = 0) {
                events += "second-success"
            }
        }
        first.join()
        second.join()

        assertEquals(listOf("first-success", "second-success"), events)
    }
}

/** 播放失败轮次状态机：别名归一、从中间开始与回绕。 */
class PlaybackErrorTrackerTest {

    @Test
    fun `all failed items exhaust the queue even when player reports raw aliases`() {
        val tracker = PlaybackErrorTracker()
        val items = listOf(
            "content://video/1?token=1",
            "content://video/2",
            "content://video/3",
        )

        tracker.recordFailure("content://video/1")
        val first = tracker.planNext(items, hasNext = true, nextIndex = 1, repeatOne = false)
        assertEquals(1, first.nextIndex)
        assertFalse(first.exhausted)

        tracker.recordFailure("content://video/2?token=2")
        val second = tracker.planNext(items, hasNext = true, nextIndex = 2, repeatOne = false)
        assertEquals(2, second.nextIndex)
        assertFalse(second.exhausted)

        tracker.recordFailure("content://video/3")
        val last = tracker.planNext(items, hasNext = true, nextIndex = 2, repeatOne = false)
        assertEquals(-1, last.nextIndex)
        assertTrue(last.exhausted)
    }

    @Test
    fun `starting in the middle wraps to earlier untried items`() {
        val tracker = PlaybackErrorTracker()
        val items = listOf("1", "2", "3")

        tracker.recordFailure("2")
        tracker.recordFailure("3")
        val decision = tracker.planNext(items, hasNext = false, nextIndex = -1, repeatOne = false)

        assertEquals(0, decision.nextIndex)
        assertFalse(decision.exhausted)
    }

    @Test
    fun `reset clears both attempted items and attempt fallback`() {
        val tracker = PlaybackErrorTracker()
        tracker.recordFailure("1")
        tracker.reset()

        val decision = tracker.planNext(listOf("1"), hasNext = false, nextIndex = -1, repeatOne = false)

        assertEquals(0, decision.nextIndex)
        assertFalse(decision.exhausted)
    }
}
