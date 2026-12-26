package io.github.niu0506.player

import io.github.niu0506.player.ui.common.MIN_SCREEN_BRIGHTNESS
import io.github.niu0506.player.ui.common.brightnessTarget
import io.github.niu0506.player.ui.common.seekMsPerPx
import io.github.niu0506.player.ui.common.seekTargetMs
import io.github.niu0506.player.ui.common.volumePercent
import io.github.niu0506.player.ui.common.volumeTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手势换算的回归测试：多指/指针切换之所以会跳变，根因就在这几处换算上。 */
class GestureMathTest {

    @Test
    fun `seek maps a full width swipe to a bit more than the duration`() {
        val duration = 1_000_000L
        val width = 1_000

        assertEquals(1_200f, seekMsPerPx(duration, width), 0.001f)
        // 整屏滑动约等于 1.2 倍时长，超出部分被夹回总时长
        assertEquals(duration, seekTargetMs(0L, width.toFloat(), duration, width))
    }

    @Test
    fun `seek has a floor so short media is not over sensitive`() {
        // 时长很短时 duration/width 很小，需要下限兜底
        assertEquals(300f, seekMsPerPx(10_000L, 1_000), 0.001f)
    }

    @Test
    fun `seek target stays inside the media range`() {
        val duration = 60_000L

        assertEquals(0L, seekTargetMs(1_000L, -10_000f, duration, 1_000))
        assertEquals(duration, seekTargetMs(duration - 1_000L, 10_000f, duration, 1_000))
    }

    @Test
    fun `seek tolerates an unmeasured view width`() {
        // 宽度为 0 时不能除零、也不能把 NaN/无穷传下去
        val target = seekTargetMs(5_000L, 100f, 60_000L, 0)

        assertTrue(target in 0L..60_000L)
    }

    @Test
    fun `a full height drag covers the whole range`() {
        assertEquals(1f, brightnessTarget(0.5f, 500f, 1_000), 0.0001f)
        assertEquals(100, volumeTarget(50, 500f, 1_000, 100))
    }

    @Test
    fun `vertical targets are clamped to their range`() {
        assertEquals(MIN_SCREEN_BRIGHTNESS, brightnessTarget(0.5f, -10_000f, 1_000), 0.0001f)
        assertEquals(1f, brightnessTarget(0.5f, 10_000f, 1_000), 0.0001f)
        assertEquals(0, volumeTarget(50, -10_000f, 1_000, 100))
        assertEquals(100, volumeTarget(50, 10_000f, 1_000, 100))
    }

    @Test
    fun `volume survives a device without audio output`() {
        assertEquals(0, volumeTarget(3, 100f, 1_000, 0))
        assertEquals(0, volumePercent(3, 0))
        assertEquals(50, volumePercent(50, 100))
    }

    @Test
    fun `upward drag increases brightness and volume`() {
        // 上为正：向上滑应该变亮、变响（与原来的 start.y - e2.y 同号）
        assertTrue(brightnessTarget(0.4f, 200f, 1_000) > 0.4f)
        assertTrue(volumeTarget(40, 200f, 1_000, 100) > 40)
    }
}
