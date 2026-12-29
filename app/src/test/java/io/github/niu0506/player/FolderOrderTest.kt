package io.github.niu0506.player

import io.github.niu0506.player.data.folderKeyFromAbsolutePath
import io.github.niu0506.player.data.folderKeyFromRelativePath
import io.github.niu0506.player.domain.compareFolderPath
import io.github.niu0506.player.domain.naturalCompare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalOrderTest {

    private val comparator = Comparator<String> { a, b -> naturalCompare(a, b) }

    private fun sign(x: Int): Int = if (x > 0) 1 else if (x < 0) -1 else 0

    @Test
    fun `episode numbers compare by value not by text`() {
        assertTrue(naturalCompare("第2集", "第10集") < 0)
        assertTrue(naturalCompare("第10集", "第100集") < 0)
        assertTrue(naturalCompare("E02", "E10") < 0)
    }

    @Test
    fun `episodes are ordered naturally`() {
        val names = listOf("第10集", "第2集", "第11集", "第1集", "第9集")
        assertEquals(
            listOf("第1集", "第2集", "第9集", "第10集", "第11集"),
            names.sortedWith(comparator)
        )
    }

    @Test
    fun `leading zeros are resolved deterministically`() {
        assertTrue(naturalCompare("1", "01") < 0)
        assertEquals(
            sign(naturalCompare("01", "1")),
            -sign(naturalCompare("1", "01"))
        )
    }

    @Test
    fun `shorter name with the same prefix comes first`() {
        assertTrue(naturalCompare("第2集", "第2集B") < 0)
        assertTrue(naturalCompare("第2集", "第2集 完") < 0)
        assertEquals(
            sign(naturalCompare("第2集B", "第2集 完")),
            -sign(naturalCompare("第2集 完", "第2集B"))
        )
    }

    @Test
    fun `case differences are broken deterministically`() {
        assertTrue(naturalCompare("e02", "E02") != 0)
        assertEquals(sign(naturalCompare("e02", "E02")), -sign(naturalCompare("E02", "e02")))
        assertTrue(naturalCompare("ep01", "EP01") != 0)
    }

    @Test
    fun `mixed languages stay deterministic`() {
        assertEquals(
            sign(naturalCompare("第1集", "EP01")),
            -sign(naturalCompare("EP01", "第1集"))
        )
    }

    @Test
    fun `names without digits do not crash and stay deterministic`() {
        assertTrue(naturalCompare("番外.mp4", "第1集.mp4") != 0)
        assertEquals(
            sign(naturalCompare("番外.mp4", "第1集.mp4")),
            -sign(naturalCompare("第1集.mp4", "番外.mp4"))
        )
    }

    @Test
    fun `very long digit runs compare without overflow`() {
        val huge = "第999999999999999999999集"
        assertTrue(naturalCompare("第2集", huge) < 0)
        assertTrue(naturalCompare(huge, "第2集") > 0)
    }

    @Test
    fun `natural compare is a total order`() {
        val names = listOf(
            "第1集", "第2集", "第10集", "第11集", "第2集 完",
            "E02", "E10", "ep01", "番外.mp4", "01", "1"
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
}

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

class FolderKeyTest {

    private val root = "/storage/emulated/0"

    @Test
    fun `relative path trims slashes and blanks`() {
        assertEquals("Movies/剧A", folderKeyFromRelativePath("Movies/剧A/"))
        assertEquals("Movies/剧A", folderKeyFromRelativePath(" Movies/剧A/ "))
        assertEquals("Movies/剧A/Season 1", folderKeyFromRelativePath("Movies/剧A/Season 1/"))
    }

    @Test
    fun `blank relative path means ungrouped`() {
        assertEquals("", folderKeyFromRelativePath(null))
        assertEquals("", folderKeyFromRelativePath(""))
        assertEquals("", folderKeyFromRelativePath("   "))
        assertEquals("", folderKeyFromRelativePath("/"))
    }

    @Test
    fun `absolute path parent is relative to storage root`() {
        assertEquals("Movies/剧A", folderKeyFromAbsolutePath("$root/Movies/剧A/第01集.mp4", root))
        assertEquals("Movies", folderKeyFromAbsolutePath("$root/Movies/第01集.mp4", root))
    }

    @Test
    fun `file directly in storage root is ungrouped`() {
        assertEquals("", folderKeyFromAbsolutePath("$root/散装.mp4", root))
    }

    @Test
    fun `another volume keeps the absolute parent`() {
        assertEquals(
            "/storage/1234-5678/Movies/剧A",
            folderKeyFromAbsolutePath("/storage/1234-5678/Movies/剧A/第01集.mp4", root)
        )
    }

    @Test
    fun `unknown storage root keeps the absolute parent`() {
        assertEquals(
            "$root/Movies/剧A",
            folderKeyFromAbsolutePath("$root/Movies/剧A/第01集.mp4", null)
        )
    }

    @Test
    fun `null or unusable absolute path is ungrouped`() {
        assertEquals("", folderKeyFromAbsolutePath(null, root))
        assertEquals("", folderKeyFromAbsolutePath("", root))
        assertEquals("", folderKeyFromAbsolutePath("第01集.mp4", root))
    }
}
