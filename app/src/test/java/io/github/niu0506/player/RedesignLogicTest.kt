package io.github.niu0506.player

import android.net.FakeUri
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun media(uri: String, name: String, duration: Long = 0L, folder: String = "") =
    MediaItemData(FakeUri(uri), name, duration, folder)

class PlaylistOrderModeTest {

    private val items = listOf(
        media("u1", "第10集.mkv", 120_000, "剧集/第1季"),
        media("u2", "第2集.mkv", 60_000, "剧集/第1季"),
        media("u3", "Alpha.mp3", 300_000, "音乐"),
        media("u4", "未知.mp3", 0, "音乐"),
    )

    @Test
    fun `default mode keeps folder then natural name order`() {
        assertEquals(
            listOf("u2", "u1", "u3", "u4"),
            sortPlaylistForMode(items, PlaylistOrderMode.DEFAULT).map { it.uri.toString() },
        )
    }

    @Test
    fun `name mode sorts across folders with natural numerals`() {
        val sorted = sortPlaylistForMode(items, PlaylistOrderMode.NAME).map { it.name }
        // Alpha < 未知 < 第2集 < 第10集：自然序按数词段数值比较。
        assertEquals(listOf("Alpha.mp3", "未知.mp3", "第2集.mkv", "第10集.mkv"), sorted)
    }

    @Test
    fun `duration mode sorts short to long and unknown last`() {
        assertEquals(
            listOf("u2", "u1", "u3", "u4"),
            sortPlaylistForMode(items, PlaylistOrderMode.DURATION).map { it.uri.toString() },
        )
    }

    @Test
    fun `manual mode preserves the given order`() {
        val manual = listOf(items[2], items[3], items[0], items[1])
        assertEquals(manual, sortPlaylistForMode(manual, PlaylistOrderMode.MANUAL))
    }

    @Test
    fun `unknown stored mode falls back to default`() {
        assertEquals(PlaylistOrderMode.DEFAULT, PlaylistOrderMode.fromKey(null))
        assertEquals(PlaylistOrderMode.DEFAULT, PlaylistOrderMode.fromKey("garbage"))
        assertEquals(PlaylistOrderMode.MANUAL, PlaylistOrderMode.fromKey("MANUAL"))
    }

    @Test
    fun `move item uses final position semantics`() {
        val original = listOf("a", "b", "c", "d").mapIndexed { i, s -> media("u$i", s) }
        // 0 -> 2：移除 A 后插到最终下标 2
        assertEquals(
            listOf("b", "c", "a", "d"),
            movePlaylistItem(original, 0, 2).map { it.name },
        )
        // 3 -> 1
        assertEquals(
            listOf("a", "d", "b", "c"),
            movePlaylistItem(original, 3, 1).map { it.name },
        )
        // 3 -> 0：移到队首
        assertEquals(
            listOf("d", "a", "b", "c"),
            movePlaylistItem(original, 3, 0).map { it.name },
        )
    }

    @Test
    fun `invalid or identity moves return same instance`() {
        val original = listOf(media("u0", "a"), media("u1", "b"))
        assertTrue(movePlaylistItem(original, 0, 0) === original)
        assertTrue(movePlaylistItem(original, -1, 1) === original)
        assertTrue(movePlaylistItem(original, 0, 2) === original)
        assertTrue(movePlaylistItemByKey(original, "missing", "u1") === original)
    }

    @Test
    fun `move by key matches normalized uri`() {
        val original = listOf(media("content://x/a?token=1", "a"), media("content://x/b", "b"), media("content://x/c", "c"))
        val moved = movePlaylistItemByKey(original, "content://x/c", "content://x/a/")
        assertEquals(listOf("c", "a", "b"), moved.map { it.name })
    }

    @Test
    fun `batch removal drops missing keys and duplicates safely`() {
        val original = listOf(media("a", "a"), media("b", "b"), media("c", "c"))
        val result = playlistWithoutUris(original, listOf("a?t=1", "c", "missing"))
        assertEquals(listOf("b"), result.map { it.name })
        assertTrue(playlistWithoutUris(original, emptyList()) === original)
    }

    @Test
    fun `external item appends at end in manual mode and sorts otherwise`() {
        val manual = listOf(media("a", "a"), media("c", "c"))
        val appended = playlistWithExternalItem(manual, media("b", "b"), PlaylistOrderMode.MANUAL)
        assertEquals(listOf("a", "c", "b"), appended.map { it.name })
        val sorted = playlistWithExternalItem(manual, media("b", "b"), PlaylistOrderMode.NAME)
        assertEquals(listOf("a", "b", "c"), sorted.map { it.name })
    }

    @Test
    fun `scan keeps manual order and appends new items`() {
        val current = listOf(
            media("v1", "第3集.mkv", 60_000, "剧集"),
            media("v2", "第1集.mkv", 60_000, "剧集"),
        )
        val scanned = listOf(
            media("v1", "第3集.mkv", 60_000, "剧集"),
            media("v2", "第1集.mkv", 60_000, "剧集"),
            media("v3", "第2集.mkv", 60_000, "剧集"),
        )
        val result = reconcilePlaylist(current, scanned, emptyList(), emptySet(), PlaylistOrderMode.MANUAL)
        assertEquals(listOf("v1", "v2", "v3"), result.playlist.map { it.uri.toString() })
        assertEquals(1, result.addedCount)
    }

    @Test
    fun `scan removes missing items without disturbing manual order of survivors`() {
        val current = listOf(
            media("v1", "c.mkv", 60_000, "剧集"),
            media("v2", "a.mkv", 60_000, "剧集"),
            media("v3", "b.mkv", 60_000, "剧集"),
        )
        val scanned = listOf(
            media("v1", "c.mkv", 60_000, "剧集"),
            media("v3", "b.mkv", 60_000, "剧集"),
        )
        val result = reconcilePlaylist(current, scanned, null, setOf("v2"), PlaylistOrderMode.MANUAL)
        assertEquals(listOf("v1", "v3"), result.playlist.map { it.uri.toString() })
        assertEquals(1, result.removedCount)
        assertEquals(0, result.addedCount)
    }

    @Test
    fun `scan still sorts when mode is name or duration`() {
        val scanned = listOf(
            media("v1", "b.mkv", 60_000, "剧集"),
            media("v2", "a.mkv", 120_000, "剧集"),
        )
        assertEquals(
            listOf("v2", "v1"),
            reconcilePlaylist(emptyList(), scanned, null, emptySet(), PlaylistOrderMode.NAME)
                .playlist.map { it.uri.toString() },
        )
        assertEquals(
            listOf("v1", "v2"),
            reconcilePlaylist(emptyList(), scanned, null, emptySet(), PlaylistOrderMode.DURATION)
                .playlist.map { it.uri.toString() },
        )
    }

    @Test
    fun `scan default mode behavior is unchanged`() {
        val current = listOf(media("v2", "a.mkv", 60_000, "剧集"))
        val scanned = listOf(
            media("v2", "a.mkv", 60_000, "剧集"),
            media("v1", "b.mkv", 60_000, "剧集"),
        )
        val result = reconcilePlaylist(current, scanned, null, emptySet())
        assertEquals(listOf("v2", "v1"), result.playlist.map { it.uri.toString() })
    }
}

class PlaybackModeTest {

    @Test
    fun `order mode disables shuffle and repeat`() {
        val config = playbackModeConfig(PlaybackMode.ORDER)
        assertEquals(false, config.shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_OFF, config.repeatMode)
    }

    @Test
    fun `repeat modes are exclusive with shuffle`() {
        assertEquals(false, playbackModeConfig(PlaybackMode.REPEAT_ALL).shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, playbackModeConfig(PlaybackMode.REPEAT_ALL).repeatMode)
        assertEquals(false, playbackModeConfig(PlaybackMode.REPEAT_ONE).shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_ONE, playbackModeConfig(PlaybackMode.REPEAT_ONE).repeatMode)
        assertEquals(true, playbackModeConfig(PlaybackMode.SHUFFLE).shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_OFF, playbackModeConfig(PlaybackMode.SHUFFLE).repeatMode)
    }

    @Test
    fun `mode round trips through player state`() {
        PlaybackMode.entries.forEach { mode ->
            val config = playbackModeConfig(mode)
            assertEquals(mode, playbackModeOf(config.shuffleEnabled, config.repeatMode))
        }
    }

    @Test
    fun `shuffle wins over stale repeat state`() {
        // 旧版本允许随机与列表循环同时存在；合并入口后统一显示随机，下一次应用模式会纠正互斥值。
        assertEquals(PlaybackMode.SHUFFLE, playbackModeOf(true, Player.REPEAT_MODE_ALL))
        assertEquals(PlaybackMode.SHUFFLE, playbackModeOf(true, Player.REPEAT_MODE_ONE))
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
}
