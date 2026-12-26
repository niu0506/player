package io.github.niu0506.player

import io.github.niu0506.player.domain.compareFolderPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderPathOrderTest {

    private fun sign(x: Int): Int = if (x > 0) 1 else if (x < 0) -1 else 0

    private val paths = listOf(
        "Movies/剧A",
        "Movies/剧A/第1季",
        "Movies/剧A/第2季",
        "Movies/剧A/第10季",
        "Movies/剧A/第11季",
        "Movies/剧A/第20季",
        "Movies/剧A/Season 2",
        "Movies/剧A/Season 10",
        "Movies/剧A2/第1季",
        "Movies/剧B/第1季",
        "剧C/第1季",
    )

    @Test
    fun `season folder numbers compare by value`() {
        assertTrue(compareFolderPath("Movies/剧A/第2季", "Movies/剧A/第10季") < 0)
        assertTrue(compareFolderPath("Movies/剧A/第10季", "Movies/剧A/第2季") > 0)
        assertTrue(compareFolderPath("Movies/剧A/Season 2", "Movies/剧A/Season 10") < 0)
        assertTrue(compareFolderPath("Movies/剧A/第1季", "Movies/剧A/第11季") < 0)
    }

    @Test
    fun `season folders sort ascending regardless of input order`() {
        val shuffled = listOf(
            "Movies/剧A/第10季",
            "Movies/剧A/第1季",
            "Movies/剧A/第20季",
            "Movies/剧A/第2季",
            "Movies/剧A/第11季",
        )
        val expected = listOf(
            "Movies/剧A/第1季",
            "Movies/剧A/第2季",
            "Movies/剧A/第10季",
            "Movies/剧A/第11季",
            "Movies/剧A/第20季",
        )
        val comparator = Comparator<String> { a, b -> compareFolderPath(a, b) }
        assertEquals(expected, shuffled.sortedWith(comparator))
        assertEquals(expected, shuffled.reversed().sortedWith(comparator))
    }

    @Test
    fun `parent folder comes before its own subfolders`() {
        assertTrue(compareFolderPath("Movies/剧A", "Movies/剧A/第1季") < 0)
        assertTrue(compareFolderPath("Movies/剧A/第1季", "Movies/剧A") > 0)
    }

    @Test
    fun `different show folders do not interleave by level`() {
        // 目录段比较完成后仍按段序，剧A 的全部内容都在 剧A2 之前
        assertTrue(compareFolderPath("Movies/剧A/第2季", "Movies/剧A2/第1季") < 0)
        assertTrue(compareFolderPath("Movies/剧A/第10季", "Movies/剧B/第1季") < 0)
    }

    @Test
    fun `folder path compare is a total order`() {
        val comparator = Comparator<String> { a, b -> compareFolderPath(a, b) }
        for (a in paths) {
            assertEquals(0, compareFolderPath(a, a))
            for (b in paths) {
                assertEquals(sign(compareFolderPath(a, b)), -sign(compareFolderPath(b, a)))
            }
        }
        // 传递性：任意排列排序结果一致，且再排一次不变
        val sorted = paths.sortedWith(comparator)
        assertEquals(sorted, paths.reversed().sortedWith(comparator))
        assertEquals(sorted, sorted.sortedWith(comparator))
        for (i in sorted.indices) {
            for (j in i + 1 until sorted.size) {
                assertTrue(compareFolderPath(sorted[i], sorted[j]) < 0)
            }
        }
    }
}
