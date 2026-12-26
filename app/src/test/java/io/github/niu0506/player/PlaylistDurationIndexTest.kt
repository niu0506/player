package io.github.niu0506.player

import io.github.niu0506.player.domain.playlistDurationFor
import io.github.niu0506.player.domain.playlistDurationIndex
import org.junit.Assert.assertEquals
import org.junit.Test

/** 列表时长索引 / 查询的回归测试。 */
class PlaylistDurationIndexTest {

    @Test
    fun `index keeps only positive durations`() {
        val index = playlistDurationIndex(
            listOf(
                item("content://video/1", "第1集.mp4", 60_000),
                item("content://video/2", "第2集.mp4", 0),
            )
        )

        assertEquals(60_000L, playlistDurationFor(index, "content://video/1"))
        assertEquals(0L, playlistDurationFor(index, "content://video/2"))
        assertEquals(0L, playlistDurationFor(index, "content://video/3"))
        assertEquals(0L, playlistDurationFor(index, null))
    }

    @Test
    fun `lookup normalizes query and trailing slash like the rest of the app`() {
        val index = playlistDurationIndex(listOf(item("content://video/1", "第1集.mp4", 60_000)))

        // 播放器给出的 uri 可能带查询参数 / 尾斜杠，查询口径必须与去重、扫描匹配一致
        assertEquals(60_000L, playlistDurationFor(index, "content://video/1?foo=1"))
        assertEquals(60_000L, playlistDurationFor(index, "content://video/1/"))
    }

    @Test
    fun `duplicate keys keep the first positive duration`() {
        val index = playlistDurationIndex(
            listOf(
                item("content://video/1", "a.mp4", 60_000),
                item("content://video/1?x=1", "b.mp4", 90_000),
            )
        )

        assertEquals(60_000L, playlistDurationFor(index, "content://video/1"))
    }
}
