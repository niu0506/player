package io.github.niu0506.player

import android.net.FakeUri
import androidx.media3.common.Player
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

class SeekToZeroTest {

    @Test
    fun `same item seek from positive to zero clears`() {
        assertTrue(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, true, 5_000, 0)
        )
    }

    @Test
    fun `seek from zero does not clear`() {
        assertFalse(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, true, 0, 0)
        )
    }

    @Test
    fun `cross item seek does not clear`() {
        assertFalse(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, false, 5_000, 0)
        )
    }

    @Test
    fun `non seek discontinuity does not clear`() {
        assertFalse(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_INTERNAL, true, 5_000, 0)
        )
    }
}

class RestoreLastPlayedSeekTest {

    @Test
    fun `resume point is restored when the current item still sits at the start`() {
        // 队列刚重建：播放器停在开头，按记忆续播
        assertTrue(
            shouldSeekOnRestore(hasResumePosition = true, isCurrentItem = true, livePositionMs = 0)
        )
    }

    @Test
    fun `background playback is never rewound to a stale record`() {
        // 后台已经播到 30 分钟，落盘记录还停在 10 分钟：不能 seek 回去
        assertFalse(
            shouldSeekOnRestore(
                hasResumePosition = true,
                isCurrentItem = true,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `finished current item keeps its position and memory`() {
        val duration = 180_000L
        assertFalse(
            shouldSeekOnRestore(
                hasResumePosition = false,
                isCurrentItem = true,
                livePositionMs = duration,
            )
        )
        assertFalse(
            shouldSeekOnRestore(hasResumePosition = false, isCurrentItem = true, livePositionMs = 0)
        )
    }

    @Test
    fun `another item is always selected`() {
        assertTrue(
            shouldSeekOnRestore(hasResumePosition = false, isCurrentItem = false, livePositionMs = 0)
        )
        assertTrue(
            shouldSeekOnRestore(hasResumePosition = true, isCurrentItem = false, livePositionMs = 0)
        )
        // 播放器停在别的条目上时，即使它位置很靠后也要切回上次播放的条目
        assertTrue(
            shouldSeekOnRestore(
                hasResumePosition = true,
                isCurrentItem = false,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `internal seek to zero would be mistaken for an explicit restart`() {
        val duration = 180_000L
        // 后台播完写入的是完成标记（总时长），随后不再有可续播位置
        assertEquals(
            ProgressWriteDecision.Store(duration),
            PlaybackProgressPolicy.writeDecision(duration, duration)
        )
        assertNull(resumablePositionMs(duration, duration))
        // 这时若还 seek 回 0，服务会按「用户显式回到开头」清掉这条播放记忆
        assertTrue(isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, true, duration, 0))
        // 所以恢复上次播放时必须跳过这次 seek
        assertFalse(
            shouldSeekOnRestore(
                hasResumePosition = false,
                isCurrentItem = true,
                livePositionMs = duration,
            )
        )
    }
}

class SelectPlayingItemSeekTest {

    @Test
    fun `tapping the item that is already playing keeps the live position`() {
        assertTrue(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = true,
                ended = false,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `tapping a finished item still restarts from the beginning`() {
        assertFalse(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = true,
                ended = true,
                livePositionMs = 180_000L,
            )
        )
    }

    @Test
    fun `tapping another item resumes that item`() {
        assertFalse(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = false,
                ended = false,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `item sitting at the start is positioned by its record`() {
        assertFalse(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = true,
                ended = false,
                livePositionMs = 0,
            )
        )
    }
}

class DisplayedProgressTest {

    @Test
    fun `playing item follows the live position`() {
        assertEquals(60_000L, displayedProgressValue(50_000, 60_000, 180_000))
    }

    @Test
    fun `live position at the end shows the stored completion marker`() {
        // 列表时长 190s 大于播放器时长 180s：实时位置在末尾，但必须显示完成标记
        assertEquals(190_000L, displayedProgressValue(190_000, 180_000, 180_000))
    }

    @Test
    fun `missing record or unknown player duration keeps the live position`() {
        assertEquals(180_000L, displayedProgressValue(0, 180_000, 180_000))
        assertEquals(180_000L, displayedProgressValue(190_000, 180_000, 0))
        assertEquals(60_000L, displayedProgressValue(190_000, 60_000, 0))
    }
}

class MediaQueueLookupTest {

    @Test
    fun `finds queue item by normalized uri`() {
        val queue = listOf(FakeUri("content://media/audio/1"), null, FakeUri("content://media/audio/2"))

        assertEquals(
            0,
            findMediaItemIndexByUri(queue.size, { queue[it] }, FakeUri("content://media/audio/1"))
        )
        assertEquals(
            2,
            findMediaItemIndexByUri(queue.size, { queue[it] }, FakeUri("content://media/audio/2?x=1"))
        )
    }

    @Test
    fun `missing uri returns minus one`() {
        val queue = listOf(FakeUri("content://media/audio/1"))
        assertEquals(
            -1,
            findMediaItemIndexByUri(queue.size, { queue[it] }, FakeUri("content://media/audio/9"))
        )
    }

    @Test
    fun `empty queue returns minus one`() {
        assertEquals(-1, findMediaItemIndexByUri(0, { null }, FakeUri("content://media/audio/1")))
    }
}

class CrossItemProgressCacheTest {

    @Test
    fun `auto advance and user seek both cache the previous item`() {
        assertTrue(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION))
        assertTrue(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_SEEK))
    }

    @Test
    fun `removal adjustment and internal changes do not write progress`() {
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_REMOVE))
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT))
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_INTERNAL))
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_SILENCE_SKIP))
    }

    @Test
    fun `storing the next item duration would read as unfinished`() {
        val finished = 600_000L
        // 修复前：换项时把下一项（3 分钟）的时长当成上一项（10 分钟）的完成标记
        val nextItemDuration = 180_000L
        assertFalse(PlaybackProgressPolicy.isFinished(nextItemDuration, finished))
        assertEquals(nextItemDuration, resumablePositionMs(nextItemDuration, finished))

        // 上一项自己的时长才是完成标记：读侧认「已看完」且不再留续播点
        assertTrue(PlaybackProgressPolicy.isFinished(finished, finished))
        assertNull(resumablePositionMs(finished, finished))
    }
}

class UpdateCheckerTest {

    @Test
    fun `newer patch is newer`() {
        assertTrue(UpdateChecker.isNewer("1.2.1", "1.2.0"))
    }

    @Test
    fun `same version is not newer`() {
        assertFalse(UpdateChecker.isNewer("1.2.0", "1.2.0"))
    }

    @Test
    fun `older patch is not newer`() {
        assertFalse(UpdateChecker.isNewer("1.1.9", "1.2.0"))
    }

    @Test
    fun `major takes precedence`() {
        assertTrue(UpdateChecker.isNewer("2.0.0", "1.9.9"))
    }

    @Test
    fun `minor takes precedence over patch`() {
        assertTrue(UpdateChecker.isNewer("1.10.0", "1.9.9"))
    }

    @Test
    fun `shorter version treated as zero padded`() {
        assertFalse(UpdateChecker.isNewer("1.2", "1.2.0"))
        assertFalse(UpdateChecker.isNewer("1.2", "1.2.1"))
    }

    @Test
    fun `non numeric segments treated as zero and do not crash`() {
        assertTrue(UpdateChecker.isNewer("1.3", "1.2.5"))
        assertFalse(UpdateChecker.isNewer("1.x", "1.9"))
    }
}

class UpdateIntegrityTest {

    private val hex64 = SHA256_ABC

    @Test
    fun `null blank and garbage digests return null`() {
        assertEquals(null, parseSha256Digest(null))
        assertEquals(null, parseSha256Digest(""))
        assertEquals(null, parseSha256Digest("   "))
        assertEquals(null, parseSha256Digest("sha256:"))
        assertEquals(null, parseSha256Digest("not-a-hash"))
    }

    @Test
    fun `wrong length or non hex digests are rejected`() {
        assertEquals(null, parseSha256Digest("abcdef"))
        assertEquals(null, parseSha256Digest("z".repeat(64)))
        assertEquals(null, parseSha256Digest(hex64.dropLast(1)))
    }

    @Test
    fun `bare hex and sha256 prefixed hex are both accepted`() {
        assertEquals(hex64, parseSha256Digest(hex64))
        assertEquals(hex64, parseSha256Digest("sha256:$hex64"))
        assertEquals(hex64, parseSha256Digest("  sha256:$hex64  "))
    }

    @Test
    fun `uppercase digest is normalized to lowercase`() {
        assertEquals(hex64, parseSha256Digest(hex64.uppercase()))
        assertEquals(hex64, parseSha256Digest("SHA256:${hex64.uppercase()}"))
    }

    @Test
    fun `toHex encodes bytes as lowercase two digit pairs`() {
        assertEquals("", toHex(ByteArray(0)))
        assertEquals("616263", toHex(byteArrayOf(0x61, 0x62, 0x63)))
        assertEquals("00ff10", toHex(byteArrayOf(0x00, 0xff.toByte(), 0x10)))
    }

    @Test
    fun `toHex matches SHA-256 of known input`() {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest("abc".toByteArray())
        assertEquals(hex64, toHex(digest))
    }
}

class DownloadedVersionInstalledTest {

    @Test
    fun `same version counts as installed`() {
        assertTrue(isDownloadedVersionInstalled("1.5.15", "1.5.15"))
    }

    @Test
    fun `newer installed version counts as installed`() {
        assertTrue(isDownloadedVersionInstalled("1.5.15", "1.5.16"))
    }

    @Test
    fun `older installed version is not installed yet`() {
        assertFalse(isDownloadedVersionInstalled("1.5.15", "1.5.14"))
    }

    @Test
    fun `unknown installed version is not treated as installed`() {
        assertFalse(isDownloadedVersionInstalled("1.5.15", null))
    }
}

class ApkValidationTest {

    @Test
    fun `missing expected checksum is rejected`() {
        assertEquals(ApkValidation.MISSING_CHECKSUM, verifyApkChecksum(null, SHA256_ABC))
        assertEquals(ApkValidation.MISSING_CHECKSUM, verifyApkChecksum("", SHA256_ABC))
    }

    @Test
    fun `matching checksum is accepted`() {
        assertEquals(ApkValidation.OK, verifyApkChecksum(SHA256_ABC, SHA256_ABC))
    }

    @Test
    fun `checksum comparison ignores case`() {
        assertEquals(ApkValidation.OK, verifyApkChecksum(SHA256_ABC.uppercase(), SHA256_ABC))
        assertEquals(ApkValidation.OK, verifyApkChecksum(SHA256_ABC, SHA256_ABC.uppercase()))
    }

    @Test
    fun `mismatched checksum is flagged`() {
        assertEquals(
            ApkValidation.INVALID,
            verifyApkChecksum(SHA256_ABC.dropLast(1) + "0", SHA256_ABC)
        )
    }
}
