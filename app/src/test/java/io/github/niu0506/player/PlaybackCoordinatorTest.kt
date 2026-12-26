package io.github.niu0506.player

import io.github.niu0506.player.playback.PlaybackCoordinator
import io.github.niu0506.player.playback.PlaybackErrorEvent
import io.github.niu0506.player.playback.PlaybackHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放协调器的命令转发、致命失败消费与重置闸门（不依赖 Android 服务）。 */
class PlaybackCoordinatorTest {

    private class FakeHost : PlaybackHost {
        var resetErrorRuns = 0
        var dropCalls = 0
        var clearPendingDrops = 0
        var persistCalls = 0
        var clearProgressCalls = 0
        var prepareResetCalls = 0

        override fun resetErrorRun() { resetErrorRuns++ }
        override fun dropProgressForSession(keys: Set<String>) { dropCalls++ }
        override fun clearPendingDropsForSession() { clearPendingDrops++ }
        override fun persistProgressNow() { persistCalls++ }
        override fun clearProgressForReset() { clearProgressCalls++ }
        override fun prepareForLibraryReset() { prepareResetCalls++ }
    }

    @Test
    fun `commands forward to host only while attached`() {
        val coordinator = PlaybackCoordinator()
        val host = FakeHost()

        coordinator.flushCurrentPosition()
        assertEquals(0, host.persistCalls)

        coordinator.attach(host)
        coordinator.flushCurrentPosition()
        coordinator.clearAllPendingDrops()
        coordinator.resetErrorCount()
        assertEquals(1, host.persistCalls)
        assertEquals(1, host.clearPendingDrops)
        assertEquals(1, host.resetErrorRuns)

        coordinator.detach(host)
        coordinator.flushCurrentPosition()
        assertEquals(1, host.persistCalls)
    }

    @Test
    fun `exhausted failure is retained until consumed`() {
        val coordinator = PlaybackCoordinator()
        val event = PlaybackErrorEvent("u", exhausted = true, hasNext = false, errorCode = 1)

        coordinator.onPlaybackError(event)

        assertEquals(event, coordinator.fatalFailures.value)
        coordinator.resetErrorCount()
        assertNull(coordinator.fatalFailures.value)
    }

    @Test
    fun `begin and end reset gate progress and prepare player`() {
        val coordinator = PlaybackCoordinator()
        val host = FakeHost()
        coordinator.attach(host)

        coordinator.beginReset()
        assertTrue(coordinator.isResetting)
        assertEquals(1, host.clearProgressCalls)
        assertEquals(1, host.prepareResetCalls)

        coordinator.endReset()
        assertFalse(coordinator.isResetting)
        assertEquals(2, host.clearProgressCalls)
    }

    @Test
    fun `drop progress reaches the injected progress store without a host`() {
        var deleted: Set<String>? = null
        val coordinator = PlaybackCoordinator(deleteProgress = { deleted = it })

        coordinator.dropProgress(listOf("content://song/2", "content://song/1"))

        assertEquals(setOf("content://song/2", "content://song/1"), deleted)
    }
}
