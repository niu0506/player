package io.github.niu0506.player

import io.github.niu0506.player.domain.naturalCompare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChineseNumeralOrderTest {

    private val comparator = Comparator<String> { a, b -> naturalCompare(a, b) }

    private fun sign(x: Int): Int = if (x > 0) 1 else if (x < 0) -1 else 0

    @Test
    fun `chinese season numbers sort by value not by code point`() {
        // 码位序是 五 < 八 < 六，直接比较会排出「五、八、六」
        assertTrue(naturalCompare("万妖图录传第五季.mp4", "万妖图录传第六季.mp4") < 0)
        assertTrue(naturalCompare("万妖图录传第六季.mp4", "万妖图录传第八季.mp4") < 0)
        assertTrue(naturalCompare("万妖图录传第五季.mp4", "万妖图录传第八季.mp4") < 0)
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
        assertTrue(naturalCompare("第5季", "第六季") < 0)
        assertTrue(naturalCompare("第五季", "第6季") < 0)
        assertTrue(naturalCompare("第十季", "第11季") < 0)
    }

    @Test
    fun `title starting with wan is not treated as a number`() {
        // 「万妖图录传」以「万」开头，不能被当成数词段
        assertTrue(naturalCompare("万妖图录传第五季.mp4", "万妖图录传第六季.mp4") < 0)
        assertTrue(naturalCompare("万妖图录传.mp4", "万妖图录传第五季.mp4") < 0)
    }

    @Test
    fun `chinese numeral ordering is a total order`() {
        val names = listOf(
            "第一季", "第二季", "第五季", "第六季", "第八季",
            "第九季", "第十季", "第十一季", "第二十季", "第5季", "第10季"
        )
        for (a in names) {
            assertEquals(0, naturalCompare(a, a))
            for (b in names) {
                assertEquals(sign(naturalCompare(a, b)), -sign(naturalCompare(b, a)))
            }
        }
        val sorted = names.sortedWith(comparator)
        assertEquals(sorted, names.reversed().sortedWith(comparator))
        assertEquals(sorted, sorted.sortedWith(comparator))
    }

    @Test
    fun `huge chinese numerals do not overflow`() {
        val huge = "第九千九百九十九万九千九百九十九亿季"
        assertTrue(naturalCompare("第九季", huge) < 0)
        assertTrue(naturalCompare(huge, "第九季") > 0)
    }
}
