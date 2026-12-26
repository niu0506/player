package io.github.niu0506.player

import io.github.niu0506.player.domain.mergePlaylistOnLoad
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistLoadMergeTest {

    @Test
    fun `stored order wins and duplicates are dropped`() {
        val stored = listOf(item("content://video/2"), item("content://video/1"))
        val scanned = listOf(item("content://video/1"), item("content://video/2"))
        assertEquals(
            listOf("content://video/2", "content://video/1"),
            mergePlaylistOnLoad(stored, scanned).map { it.uri.toString() }
        )
    }

    @Test
    fun `scanned only items are appended`() {
        val stored = listOf(item("content://video/1"))
        val scanned = listOf(item("content://video/2"))
        assertEquals(
            listOf("content://video/1", "content://video/2"),
            mergePlaylistOnLoad(stored, scanned).map { it.uri.toString() }
        )
    }

    @Test
    fun `duplicate stored entries are collapsed`() {
        val stored = listOf(item("content://video/1"), item("content://video/1"))
        assertEquals(1, mergePlaylistOnLoad(stored, emptyList()).size)
    }
}
