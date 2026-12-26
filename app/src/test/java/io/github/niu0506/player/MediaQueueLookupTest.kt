package io.github.niu0506.player

import android.net.FakeUri
import io.github.niu0506.player.data.findMediaItemIndexByUri
import org.junit.Assert.assertEquals
import org.junit.Test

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
