package io.github.niu0506.player

import io.github.niu0506.player.data.MissingInfo
import io.github.niu0506.player.data.canonicalizeMissingMap
import io.github.niu0506.player.data.canonicalizeProgressMap
import io.github.niu0506.player.model.mediaKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** 媒体身份键与旧库兼容归并。 */
class MediaKeyTest {

    @Test
    fun `provider resource query identity is preserved while transient parameters are ignored`() {
        assertNotEquals(
            mediaKey("content://example.provider/video?id=100"),
            mediaKey("content://example.provider/video?id=200"),
        )
        assertEquals(
            mediaKey("content://example.provider/video?id=100&token=old"),
            mediaKey("content://example.provider/video?token=new&id=100"),
        )
    }

    @Test
    fun `query and trailing slash collapse to the same media key`() {
        assertEquals(
            mediaKey("content://media/video/1"),
            mediaKey("content://media/video/1/?token=abc"),
        )
        assertEquals("content://media/video/1", mediaKey("content://media/video/1?x=1").value)
    }

    @Test
    fun `external primary volume aliases the external volume`() {
        assertEquals(
            mediaKey("content://media/external/video/media/42"),
            mediaKey("content://media/external_primary/video/media/42?token=old"),
        )
    }

    @Test
    fun `duplicate progress aliases keep the furthest position`() {
        val canonical = canonicalizeProgressMap(
            mapOf(
                "content://media/video/1" to 10_000L,
                "content://media/video/1?token=old" to 45_000L,
            )
        )

        assertEquals(mapOf("content://media/video/1" to 45_000L), canonical)
    }

    @Test
    fun `duplicate missing aliases keep earliest time and largest miss count`() {
        val canonical = canonicalizeMissingMap(
            mapOf(
                "content://media/video/1" to MissingInfo(firstMissingMs = 200, missCount = 1),
                "content://media/video/1?token=old" to MissingInfo(firstMissingMs = 100, missCount = 3),
            )
        )

        assertEquals(
            mapOf("content://media/video/1" to MissingInfo(firstMissingMs = 100, missCount = 3)),
            canonical,
        )
    }
}
