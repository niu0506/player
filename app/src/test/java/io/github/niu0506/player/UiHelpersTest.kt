package io.github.niu0506.player

import androidx.media3.common.Format
import io.github.niu0506.player.ui.MIN_SCREEN_BRIGHTNESS
import io.github.niu0506.player.ui.brightnessTarget
import io.github.niu0506.player.ui.doubleTapSeekTarget
import io.github.niu0506.player.ui.formatTrackLabel
import io.github.niu0506.player.ui.seekMsPerPx
import io.github.niu0506.player.ui.seekTargetMs
import io.github.niu0506.player.ui.systemBrightnessToFraction
import io.github.niu0506.player.ui.topEdgeBandPx
import io.github.niu0506.player.ui.volumePercent
import io.github.niu0506.player.ui.volumeTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChineseNumeralParseTest {

    @Test
    fun `single digits map to their value`() {
        assertEquals(1L, parseChineseNumeral("一"))
        assertEquals(5L, parseChineseNumeral("五"))
        assertEquals(8L, parseChineseNumeral("八"))
        assertEquals(9L, parseChineseNumeral("九"))
        assertEquals(0L, parseChineseNumeral("零"))
        assertEquals(0L, parseChineseNumeral("〇"))
        assertEquals(2L, parseChineseNumeral("两"))
    }

    @Test
    fun `tens accept both eleven spellings`() {
        assertEquals(10L, parseChineseNumeral("十"))
        assertEquals(11L, parseChineseNumeral("十一"))
        assertEquals(11L, parseChineseNumeral("一十一"))
        assertEquals(20L, parseChineseNumeral("二十"))
        assertEquals(25L, parseChineseNumeral("二十五"))
    }

    @Test
    fun `hundreds and thousands compose`() {
        assertEquals(100L, parseChineseNumeral("一百"))
        assertEquals(105L, parseChineseNumeral("一百零五"))
        assertEquals(120L, parseChineseNumeral("一百二十"))
        assertEquals(1000L, parseChineseNumeral("一千"))
        assertEquals(2020L, parseChineseNumeral("两千零二十"))
    }

    @Test
    fun `wan and yi segment the number`() {
        assertEquals(10_000L, parseChineseNumeral("一万"))
        assertEquals(12_000L, parseChineseNumeral("一万二千"))
        assertEquals(100_000_000L, parseChineseNumeral("一亿"))
        assertEquals(123_456_789L, parseChineseNumeral("一亿二千三百四十五万六千七百八十九"))
    }

    @Test
    fun `non numeral text returns null`() {
        assertNull(parseChineseNumeral("季"))
        assertNull(parseChineseNumeral("第五季"))
        assertNull(parseChineseNumeral(""))
        assertNull(parseChineseNumeral("abc"))
    }
}

class ChineseNumeralOrderTest {

    private val comparator = Comparator<String> { a, b -> naturalOrder(a, b) }

    private fun sign(x: Int): Int = if (x > 0) 1 else if (x < 0) -1 else 0

    @Test
    fun `chinese season numbers sort by value not by code point`() {
        // 码位序是 五 < 八 < 六，直接比较会排出「五、八、六」
        assertTrue(naturalOrder("万妖图录传第五季.mp4", "万妖图录传第六季.mp4") < 0)
        assertTrue(naturalOrder("万妖图录传第六季.mp4", "万妖图录传第八季.mp4") < 0)
        assertTrue(naturalOrder("万妖图录传第五季.mp4", "万妖图录传第八季.mp4") < 0)
    }

    @Test
    fun `reported season list sorts ascending`() {
        // 截图里实际问题：第五季、第八季、第六季
        val names = listOf(
            "万妖图录传第五季.mp4",
            "万妖图录传第八季.mp4",
            "万妖图录传第六季.mp4",
        )
        val expected = listOf(
            "万妖图录传第五季.mp4",
            "万妖图录传第六季.mp4",
            "万妖图录传第八季.mp4",
        )
        assertEquals(expected, names.sortedWith(comparator))
        assertEquals(expected, names.reversed().sortedWith(comparator))
    }

    @Test
    fun `two character numerals sort by value`() {
        val names = listOf("第十一季", "第二季", "第十季", "第一季", "第十季")
        assertEquals(
            listOf("第一季", "第二季", "第十季", "第十一季"),
            names.distinct().sortedWith(comparator)
        )
    }

    @Test
    fun `chinese and arabic numerals compare on the same scale`() {
        assertTrue(naturalOrder("第5季", "第六季") < 0)
        assertTrue(naturalOrder("第五季", "第6季") < 0)
        assertTrue(naturalOrder("第十季", "第11季") < 0)
    }

    @Test
    fun `title starting with wan is not treated as a number`() {
        // 「万妖图录传」以「万」开头，不能被当成数词段
        assertTrue(naturalOrder("万妖图录传第五季.mp4", "万妖图录传第六季.mp4") < 0)
        assertTrue(naturalOrder("万妖图录传.mp4", "万妖图录传第五季.mp4") < 0)
    }

    @Test
    fun `chinese numeral ordering is a total order`() {
        val names = listOf(
            "第一季", "第二季", "第五季", "第六季", "第八季",
            "第九季", "第十季", "第十一季", "第二十季", "第5季", "第10季"
        )
        for (a in names) {
            assertEquals(0, naturalOrder(a, a))
            for (b in names) {
                assertEquals(sign(naturalOrder(a, b)), -sign(naturalOrder(b, a)))
            }
        }
        val sorted = names.sortedWith(comparator)
        assertEquals(sorted, names.reversed().sortedWith(comparator))
        assertEquals(sorted, sorted.sortedWith(comparator))
    }

    @Test
    fun `huge chinese numerals do not overflow`() {
        val huge = "第九千九百九十九万九千九百九十九亿季"
        assertTrue(naturalOrder("第九季", huge) < 0)
        assertTrue(naturalOrder(huge, "第九季") > 0)
    }
}

class TrackLabelTest {

    @Test
    fun `label and language are joined`() {
        val format = Format.Builder()
            .setLabel("English")
            .setLanguage("en")
            .build()

        assertEquals("English · en", formatTrackLabel(format, "轨道 1"))
    }

    @Test
    fun `undefined language is ignored`() {
        val format = Format.Builder()
            .setLabel("Commentary")
            .setLanguage("und")
            .build()

        assertEquals("Commentary", formatTrackLabel(format, "轨道 1"))
    }

    @Test
    fun `codecs are used when no label exists`() {
        val format = Format.Builder()
            .setCodecs("avc1.64001f")
            .build()

        assertEquals("avc1", formatTrackLabel(format, "轨道 1"))
    }

    @Test
    fun `mime type is used when codecs are missing`() {
        val format = Format.Builder()
            .setSampleMimeType("audio/mp4a-latm")
            .build()

        assertEquals("audio/mp4a-latm", formatTrackLabel(format, "轨道 1"))
    }

    @Test
    fun `fallback is used when format has no metadata`() {
        val format = Format.Builder().build()

        assertEquals("轨道 3", formatTrackLabel(format, "轨道 3"))
    }
}

class FormatTimeTest {

    @Test
    fun zero_is_00_00() {
        assertEquals("00:00", formatTime(0))
    }

    @Test
    fun under_one_minute_formats_m_s() {
        assertEquals("00:05", formatTime(5_000))
    }

    @Test
    fun minutes_and_seconds() {
        assertEquals("12:34", formatTime(12 * 60_000 + 34_000))
    }

    @Test
    fun over_one_hour_includes_hours() {
        assertEquals("1:02:03", formatTime((3600 + 2 * 60 + 3) * 1000L))
    }

    @Test
    fun truncates_milliseconds() {
        assertEquals("00:07", formatTime(7_999))
    }
}

class SpeedLabelFormatTest {

    @Test
    fun `integer speeds drop the decimal part`() {
        assertEquals("1x", formatSpeedLabel(1f))
        assertEquals("2x", formatSpeedLabel(2f))
        assertEquals("3x", formatSpeedLabel(3f))
    }

    @Test
    fun `fractional speeds keep their decimal text`() {
        assertEquals("0.5x", formatSpeedLabel(0.5f))
        assertEquals("1.25x", formatSpeedLabel(1.25f))
        assertEquals("1.5x", formatSpeedLabel(1.5f))
    }

    @Test
    fun `tap toggles between normal and double speed`() {
        assertEquals(2f, nextSpeedOnTap(1f), 0.001f)
        assertEquals(1f, nextSpeedOnTap(2f), 0.001f)
    }

    @Test
    fun `other speeds jump to double speed`() {
        assertEquals(2f, nextSpeedOnTap(0.5f), 0.001f)
        assertEquals(2f, nextSpeedOnTap(1.5f), 0.001f)
        assertEquals(2f, nextSpeedOnTap(3f), 0.001f)
    }

    @Test
    fun `near double speed counts as double`() {
        assertEquals(1f, nextSpeedOnTap(2.0005f), 0.001f)
    }
}

class BrightnessFractionTest {

    @Test
    fun `zero and max map to ends`() {
        assertEquals(0f, systemBrightnessToFraction(0), 0.001f)
        assertEquals(1f, systemBrightnessToFraction(255), 0.001f)
    }

    @Test
    fun `unknown falls back to half`() {
        assertEquals(0.5f, systemBrightnessToFraction(null), 0.001f)
    }

    @Test
    fun `out of range is clamped`() {
        assertEquals(0f, systemBrightnessToFraction(-10), 0.001f)
        assertEquals(1f, systemBrightnessToFraction(999), 0.001f)
    }
}

class TopEdgeBandTest {

    @Test
    fun `fallback wins when insets are zero`() {
        assertEquals(96, topEdgeBandPx(fallbackPx = 96, gestureInsetPx = 0, statusInsetPx = 0))
    }

    @Test
    fun `largest inset wins over fallback`() {
        assertEquals(120, topEdgeBandPx(fallbackPx = 96, gestureInsetPx = 120, statusInsetPx = 0))
        assertEquals(150, topEdgeBandPx(fallbackPx = 96, gestureInsetPx = 0, statusInsetPx = 150))
    }

    @Test
    fun `negative insets fall back to the fixed band`() {
        assertEquals(96, topEdgeBandPx(fallbackPx = 96, gestureInsetPx = -1, statusInsetPx = -1))
    }
}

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

class DoubleTapSeekTest {

    @Test
    fun `double tap seeks fifteen seconds per tap`() {
        assertEquals(15_000L, doubleTapSeekTarget(0L, forward = true, durationMs = 0L))
        assertEquals(35_000L, doubleTapSeekTarget(20_000L, forward = true, durationMs = 0L))
        assertEquals(5_000L, doubleTapSeekTarget(20_000L, forward = false, durationMs = 0L))
    }

    @Test
    fun `repeated double taps keep stepping fifteen seconds without a cap`() {
        // 不再按连击次数累加到 20 秒封顶：每次双击都从当前位置跳 15 秒
        var position = 0L
        repeat(4) {
            position = doubleTapSeekTarget(position, forward = true, durationMs = 600_000L)
        }
        assertEquals(60_000L, position)
    }

    @Test
    fun `target is clamped to the media bounds`() {
        assertEquals(100_000L, doubleTapSeekTarget(95_000L, forward = true, durationMs = 100_000L))
        assertEquals(0L, doubleTapSeekTarget(5_000L, forward = false, durationMs = 100_000L))
    }

    @Test
    fun `unknown duration only clamps at zero`() {
        assertEquals(15_000L, doubleTapSeekTarget(0L, forward = true, durationMs = 0L))
        assertEquals(0L, doubleTapSeekTarget(3_000L, forward = false, durationMs = 0L))
    }
}
