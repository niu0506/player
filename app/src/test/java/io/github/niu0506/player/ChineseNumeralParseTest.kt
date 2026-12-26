package io.github.niu0506.player

import io.github.niu0506.player.domain.parseChineseNumeral
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
