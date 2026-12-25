/** 本地 JVM 单元测试：扫描对账、进度状态机、更新校验、排序等纯逻辑。 */
package io.github.niu0506.player

import android.content.Intent
import android.net.FakeUri
import android.os.Build
import androidx.media3.common.Player
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** SHA-256("abc") 的已知向量。 */
private const val SHA256_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

/** 仅用于比较 URI 的列表条目。 */
private fun item(uri: String): MediaItemData = MediaItemData(FakeUri(uri), uri)

/** 构造带元数据的列表条目。 */
private fun item(uri: String, name: String, duration: Long = 0L, folder: String = "") =
    MediaItemData(FakeUri(uri), name, duration, folder)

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

class PlaybackProgressTest {

    @Test
    fun `empty disk keeps only positive writes`() {
        val result = mergeProgressMap(emptyMap(), mapOf("a" to 1000L, "b" to 0L), emptySet())
        assertEquals(mapOf("a" to 1000L), result)
    }

    @Test
    fun `zero value does not overwrite existing positive progress`() {
        val result = mergeProgressMap(mapOf("a" to 1000L), mapOf("a" to 0L), emptySet())
        assertEquals(mapOf("a" to 1000L), result)
    }

    @Test
    fun `positive write overwrites existing value`() {
        val result = mergeProgressMap(
            mapOf("a" to 1000L, "b" to 500L),
            mapOf("a" to 8000L),
            emptySet()
        )
        assertEquals(mapOf("a" to 8000L, "b" to 500L), result)
    }

    @Test
    fun `removed then written same uri ends up written`() {

        val result = mergeProgressMap(
            emptyMap(),
            mapOf("a" to 1000L),
            setOf("a")
        )
        assertEquals(mapOf("a" to 1000L), result)
    }

    @Test
    fun `removes take precedence over existing disk value`() {
        val result = mergeProgressMap(
            mapOf("a" to 1000L, "b" to 500L),
            mapOf("b" to 5000L),
            setOf("a")
        )
        assertEquals(mapOf("b" to 5000L), result)
    }

    @Test
    fun `empty writes and removes leave disk unchanged`() {
        val disk = mapOf("a" to 1000L)
        assertEquals(disk, mergeProgressMap(disk, emptyMap(), emptySet()))
    }
}

class ProgressDecisionTest {

    private val duration = 180_000L

    @Test
    fun `position well before end is stored`() {
        assertEquals(ProgressWriteDecision.Store(60_000L), PlaybackProgressPolicy.writeDecision(60_000, duration))
    }

    @Test
    fun `position inside tail is stored as completion`() {
        assertEquals(
            ProgressWriteDecision.Store(duration),
            PlaybackProgressPolicy.writeDecision(duration - 2_000, duration)
        )
    }

    @Test
    fun `exact end and beyond store completion at duration`() {
        assertEquals(ProgressWriteDecision.Store(duration), PlaybackProgressPolicy.writeDecision(duration, duration))
        assertEquals(
            ProgressWriteDecision.Store(duration),
            PlaybackProgressPolicy.writeDecision(duration + 1, duration)
        )
    }

    @Test
    fun `completion marker follows the list duration when the player duration is shorter`() {
        val playerDuration = 180_000L
        val playlistDuration = 190_000L
        // 播放器已到末尾，但列表（扫描）时长更大：标记要按列表时长写，
        // 读侧（列表进度与续播判定）才认得出「已看完」。
        assertEquals(
            ProgressWriteDecision.Store(playlistDuration),
            PlaybackProgressPolicy.writeDecision(playerDuration, playerDuration, playlistDuration)
        )
    }

    @Test
    fun `reaching the list duration also counts as completion`() {
        val playerDuration = 190_000L
        val playlistDuration = 180_000L
        assertEquals(
            ProgressWriteDecision.Store(playlistDuration),
            PlaybackProgressPolicy.writeDecision(playlistDuration - 1_000, playerDuration, playlistDuration)
        )
    }

    @Test
    fun `mid item position keeps the resume point`() {
        assertEquals(
            PlaybackProgressPolicy.writeDecision(60_000, 180_000, 190_000),
            ProgressWriteDecision.Store(60_000L)
        )
    }

    @Test
    fun `zero position is skipped rather than cleared`() {
        assertEquals(ProgressWriteDecision.Skip, PlaybackProgressPolicy.writeDecision(0, duration))
    }

    @Test
    fun `unknown duration keeps legacy semantics`() {
        assertEquals(ProgressWriteDecision.Skip, PlaybackProgressPolicy.writeDecision(0, 0))
        assertEquals(
            PlaybackProgressPolicy.writeDecision(5_000, 0),
            ProgressWriteDecision.Store(5_000L)
        )
        assertEquals(
            PlaybackProgressPolicy.writeDecision(5_000, -1),
            ProgressWriteDecision.Store(5_000L)
        )
    }

    @Test
    fun `tail is capped at ten percent of short media`() {

        assertFalse(PlaybackProgressPolicy.isFinished(8_900, 10_000))
        assertTrue(PlaybackProgressPolicy.isFinished(9_000, 10_000))
    }

    @Test
    fun `long media finishes inside the tail window`() {
        // 时长足够长时，决定边界的是 5 秒尾巴而不是 10%
        val duration = 10 * PROGRESS_FINISH_TAIL_MS

        assertFalse(PlaybackProgressPolicy.isFinished(duration - PROGRESS_FINISH_TAIL_MS - 1, duration))
        assertTrue(PlaybackProgressPolicy.isFinished(duration - PROGRESS_FINISH_TAIL_MS, duration))
    }

    @Test
    fun `resumable position ignores missing zero and finished entries`() {
        assertEquals(60_000L, resumablePositionMs(60_000, duration))
        assertNull(resumablePositionMs(null, duration))
        assertNull(resumablePositionMs(0, duration))
        assertNull(resumablePositionMs(duration, duration))
        assertNull(resumablePositionMs(duration - 1_000, duration))
    }

    @Test
    fun `unknown duration still allows resuming`() {
        assertEquals(60_000L, resumablePositionMs(60_000, 0))
    }

    @Test
    fun `auto transition restores even when callback is delayed`() {
        assertTrue(
            shouldRestoreResume(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, 60_000, 1_000)
        )
        assertFalse(
            shouldRestoreResume(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, 60_000, 1_000)
        )
        assertTrue(
            shouldRestoreResume(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, 500, 1_000)
        )
    }

    @Test
    fun `playlist change restores only when the playing item is replaced`() {
        // 删除正在播放的条目：新条目需要按记忆续播
        assertTrue(
            shouldRestoreResumeOnTransition(
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                "content://media/video/1",
                "content://media/video/2",
            )
        )
        // 启动建队：没有上一项，不能抢占当前项
        assertFalse(
            shouldRestoreResumeOnTransition(
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                null,
                "content://media/video/1",
            )
        )
        // 整体重建但当前项未变：保留当前位置
        assertFalse(
            shouldRestoreResumeOnTransition(
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                "content://media/video/1",
                "content://media/video/1",
            )
        )
    }
}

class CrossItemProgressCacheTest {

    @Test
    fun `auto advance and user seek both cache the previous item`() {
        assertTrue(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION))
        assertTrue(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_SEEK))
    }

    @Test
    fun `removal adjustment and internal changes do not write progress`() {
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_REMOVE))
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT))
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_INTERNAL))
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_SILENCE_SKIP))
    }

    @Test
    fun `storing the next item duration would read as unfinished`() {
        val finished = 600_000L
        // 修复前：换项时把下一项（3 分钟）的时长当成上一项（10 分钟）的完成标记
        val nextItemDuration = 180_000L
        assertFalse(PlaybackProgressPolicy.isFinished(nextItemDuration, finished))
        assertEquals(nextItemDuration, resumablePositionMs(nextItemDuration, finished))

        // 上一项自己的时长才是完成标记：读侧认「已看完」且不再留续播点
        assertTrue(PlaybackProgressPolicy.isFinished(finished, finished))
        assertNull(resumablePositionMs(finished, finished))
    }
}

class DisplayedProgressTest {

    @Test
    fun `playing item follows the live position`() {
        assertEquals(60_000L, displayedProgressValue(50_000, 60_000, 180_000))
    }

    @Test
    fun `live position at the end shows the stored completion marker`() {
        // 列表时长 190s 大于播放器时长 180s：实时位置在末尾，但必须显示完成标记
        assertEquals(190_000L, displayedProgressValue(190_000, 180_000, 180_000))
    }

    @Test
    fun `missing record or unknown player duration keeps the live position`() {
        assertEquals(180_000L, displayedProgressValue(0, 180_000, 180_000))
        assertEquals(180_000L, displayedProgressValue(190_000, 180_000, 0))
        assertEquals(60_000L, displayedProgressValue(190_000, 60_000, 0))
    }
}

/**
 * LibraryAdapter 的当前项/进度通知行为。
 *
 * 历史：这段测试原本针对已删除的 `MediaListAdapter`（旧版单行适配器）。
 * 现版 UI 使用 `LibraryAdapter`，其条目模型是「分组头 + 媒体行」的混合列表，
 * 因此这里改为直接验证「按 key 定位条目并发出通知」的行为契约，
 * 覆盖范围与旧测试等价：只在状态真的变化时通知、旧/新位置都通知、列表收缩后不越界。
 */
class LibraryAdapterCurrentPlayingTest {

    private class RecordingObserver : RecyclerView.AdapterDataObserver() {
        val changedPositions = mutableListOf<Int>()
        override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
            repeat(itemCount) { changedPositions.add(positionStart + it) }
        }
    }

    private lateinit var adapter: LibraryAdapter
    private lateinit var observer: RecordingObserver

    @Before
    fun setUp() {
        adapter = LibraryAdapter(
            onClick = {},
            onLongClick = {},
            onMoreClick = { _, _ -> },
            getProgress = { 0L },
        )
        adapter.grouped = false
        observer = RecordingObserver()
        attachObserver(adapter, observer)
    }

    private fun uri(n: Int) = "content://media/external/audio/media/$n"

    private fun item(n: Int) = MediaItemData(FakeUri(uri(n)), "t$n.mp3", 60_000L, "Music")

    /**
     * 同步注入条目。
     *
     * `submitList` 会在 Dispatchers.Default 上用 DiffUtil 异步计算再回主线程派发，
     * 单测（桩化 android.jar）没有 Looper，异步结果无法稳定落地。
     * 所以这里通过 internal 测试接缝同步装配 `entries` / `rawPlaylist`；
     * 之后各用例只验证「按 key 定位并发出精确通知」这一行为契约。
     * 注意：这里的 notifyDataSetChanged 只用于测试装填，生产代码不使用整表刷新。
     */
    private fun submit(count: Int) {
        val list = (0 until count).map { item(it) }
        adapter.rawPlaylist = list
        adapter.entries.clear()
        list.forEachIndexed { index, it ->
            adapter.entries.add(LibraryEntry.Media(it, index + 1))
        }
        adapter.notifyDataSetChanged()
    }

    /**
     * 绕过桩化的 `android.database.Observable`。
     *
     * `RecyclerView.Adapter` 的通知最终走 framework 的 `android.database.Observable`；
     * JVM 单测里它的构造与 `registerObserver` 是桩实现（`mObservers` 为 null、注册是空操作），
     * 所以只能直接装配 `mObservable.mObservers`。这是测试桩环境限制，不是生产耦合。
     */
    @Suppress("UNCHECKED_CAST")
    private fun attachObserver(adapter: RecyclerView.Adapter<*>, observer: RecordingObserver) {
        val observableField = RecyclerView.Adapter::class.java.getDeclaredField("mObservable")
            .apply { isAccessible = true }
        val observable = observableField.get(adapter)
            ?: throw IllegalStateException("未取到 Adapter.mObservable")
        var cls: Class<*>? = observable.javaClass
        var observersField: java.lang.reflect.Field? = null
        while (cls != null && observersField == null) {
            observersField = cls.declaredFields.firstOrNull { it.name == "mObservers" }
            cls = cls.superclass
        }
        observersField ?: throw IllegalStateException("未找到 mObservers 字段")
        observersField.isAccessible = true
        if (observersField.get(observable) == null) {
            observersField.set(observable, ArrayList<Any>())
        }
        (observersField.get(observable) as ArrayList<Any>).add(observer)
    }

    @Test
    fun `uri beyond empty items notifies nothing`() {
        adapter.setCurrentPlaying(uri(0), true)
        observer.changedPositions.clear()
        adapter.setCurrentPlaying(uri(5), true)
        assertTrue(observer.changedPositions.isEmpty())
    }

    @Test
    fun `null uri notifies nothing`() {
        adapter.setCurrentPlaying(null)
        adapter.setCurrentPlaying(null, true)
        assertTrue(observer.changedPositions.isEmpty())
    }

    @Test
    fun `known uri and old uri both notify`() {
        submit(3)
        adapter.setCurrentPlaying(uri(1))
        assertEquals(listOf(1), observer.changedPositions)
        observer.changedPositions.clear()

        adapter.setCurrentPlaying(uri(2), true)
        assertEquals(listOf(1, 2), observer.changedPositions)
    }

    @Test
    fun `state is recorded even when uri is not in items yet`() {
        adapter.setCurrentPlaying(uri(5), true)
        assertEquals(uri(5), adapter.currentPlayingUri)
        assertTrue(observer.changedPositions.isEmpty())

        submit(6)
        adapter.setCurrentPlaying(uri(2), true)
        // 旧位置（5）与新位置（2）都会收到通知
        assertEquals(setOf(2, 5), observer.changedPositions.toSet())
    }

    @Test
    fun `stale old uri is suppressed after list shrinks`() {
        submit(2)
        adapter.setCurrentPlaying(uri(1))
        assertEquals(listOf(1), observer.changedPositions)
        observer.changedPositions.clear()

        submit(0)
        observer.changedPositions.clear()

        adapter.setCurrentPlaying(uri(0))
        assertTrue(observer.changedPositions.isEmpty())
    }

    @Test
    fun `same uri and unchanged playing state notifies nothing`() {
        submit(3)
        adapter.setCurrentPlaying(uri(1), true)
        observer.changedPositions.clear()

        adapter.setCurrentPlaying(uri(1), true)
        assertTrue(observer.changedPositions.isEmpty())
    }

    @Test
    fun `same uri with playing toggle notifies the row once`() {
        submit(3)
        adapter.setCurrentPlaying(uri(1), false)
        observer.changedPositions.clear()

        adapter.setCurrentPlaying(uri(1), true)
        assertEquals(listOf(1), observer.changedPositions)
    }

    @Test
    fun `progress refresh only touches the matching row`() {
        submit(4)
        adapter.refreshProgress(uri(2))
        assertEquals(listOf(2), observer.changedPositions)
    }

    @Test
    fun `selection update notifies when caller reuses the same mutable set`() {
        submit(3)
        val selected = linkedSetOf<String>()
        adapter.updateSelection(true, selected)
        observer.changedPositions.clear()

        // MainActivity 原地修改同一个 LinkedHashSet 后再次传入：旧实现会把引用相等
        // 当成内容相等直接 return，导致数量变了但列表项没有重绑、勾选图标不更新。
        selected.add(uri(1))
        adapter.updateSelection(true, selected)
        // 只 notify 勾选状态实际变化的那一行，避免重绑全部可见行
        // （全表重绑会让正在播放行的均衡器动画相位归零）。
        assertEquals(listOf(1), observer.changedPositions)
        assertEquals(setOf(uri(1)), adapter.selectedKeys)

        observer.changedPositions.clear()
        selected.remove(uri(1))
        adapter.updateSelection(true, selected)
        assertEquals(listOf(1), observer.changedPositions)
        assertTrue(adapter.selectedKeys.isEmpty())
    }

    @Test
    fun `entering and leaving selection mode refreshes all rows`() {
        submit(3)
        adapter.updateSelection(true, setOf(uri(0)))
        observer.changedPositions.clear()

        // 进入/退出多选会互换 ⋮ 与勾选框，行结构变化必须整表刷新。
        adapter.updateSelection(false, emptySet())
        assertEquals(listOf(0, 1, 2), observer.changedPositions)
    }

    @Test
    fun `selection stores an immutable snapshot instead of caller set`() {
        submit(2)
        val selected = linkedSetOf(uri(0))
        adapter.updateSelection(true, selected)
        selected.add(uri(1))

        // 调用方后续的原地修改不能偷偷改变适配器已记录的状态，必须再次显式 updateSelection。
        assertEquals(setOf(uri(0)), adapter.selectedKeys)
    }
}

class MissingRecordsTest {

    @Test
    fun `null or empty json returns empty map`() {
        assertEquals(emptyMap<String, MissingInfo>(), parseMissingJson(null))
        assertEquals(emptyMap<String, MissingInfo>(), parseMissingJson(""))
    }

    @Test
    fun `garbage json returns empty map`() {
        assertEquals(emptyMap<String, MissingInfo>(), parseMissingJson("{not valid json"))
    }

    @Test
    fun `encode then parse round trips`() {
        val state = mapOf(
            "content://video/1" to MissingInfo(1_700_000_000_000L, 3),
            "content://audio/2" to MissingInfo(1_700_000_001_000L, 0)
        )
        assertEquals(state, parseMissingJson(encodeMissingJson(state)))
    }

    @Test
    fun `empty map round trips to empty string map`() {
        assertEquals(emptyMap<String, MissingInfo>(), parseMissingJson(encodeMissingJson(emptyMap())))
    }

    @Test
    fun `entries with non positive first missing time are dropped`() {
        val json = """{"a":{"first":0,"count":5},"b":{"first":-1,"count":2},"c":{"first":123,"count":1}}"""
        assertEquals(mapOf("c" to MissingInfo(123L, 1)), parseMissingJson(json))
    }

    @Test
    fun `entry with missing time but no count defaults count to zero`() {
        assertEquals(mapOf("a" to MissingInfo(100L, 0)), parseMissingJson("""{"a":{"first":100}}"""))
    }

    @Test
    fun `non object values are skipped`() {
        val json = """{"a":123,"b":"x"}"""
        assertEquals(emptyMap<String, MissingInfo>(), parseMissingJson(json))
    }
}

class UpdateIntegrityTest {

    private val hex64 = SHA256_ABC

    @Test
    fun `null blank and garbage digests return null`() {
        assertEquals(null, parseSha256Digest(null))
        assertEquals(null, parseSha256Digest(""))
        assertEquals(null, parseSha256Digest("   "))
        assertEquals(null, parseSha256Digest("sha256:"))
        assertEquals(null, parseSha256Digest("not-a-hash"))
    }

    @Test
    fun `wrong length or non hex digests are rejected`() {
        assertEquals(null, parseSha256Digest("abcdef"))
        assertEquals(null, parseSha256Digest("z".repeat(64)))
        assertEquals(null, parseSha256Digest(hex64.dropLast(1)))
    }

    @Test
    fun `bare hex and sha256 prefixed hex are both accepted`() {
        assertEquals(hex64, parseSha256Digest(hex64))
        assertEquals(hex64, parseSha256Digest("sha256:$hex64"))
        assertEquals(hex64, parseSha256Digest("  sha256:$hex64  "))
    }

    @Test
    fun `uppercase digest is normalized to lowercase`() {
        assertEquals(hex64, parseSha256Digest(hex64.uppercase()))
        assertEquals(hex64, parseSha256Digest("SHA256:${hex64.uppercase()}"))
    }

    @Test
    fun `toHex encodes bytes as lowercase two digit pairs`() {
        assertEquals("", toHex(ByteArray(0)))
        assertEquals("616263", toHex(byteArrayOf(0x61, 0x62, 0x63)))
        assertEquals("00ff10", toHex(byteArrayOf(0x00, 0xff.toByte(), 0x10)))
    }

    @Test
    fun `toHex matches SHA-256 of known input`() {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest("abc".toByteArray())
        assertEquals(hex64, toHex(digest))
    }
}

class ApkValidationTest {

    @Test
    fun `missing expected checksum is rejected`() {
        assertEquals(ApkValidation.MISSING_CHECKSUM, verifyApkChecksum(null, SHA256_ABC))
        assertEquals(ApkValidation.MISSING_CHECKSUM, verifyApkChecksum("", SHA256_ABC))
    }

    @Test
    fun `matching checksum is accepted`() {
        assertEquals(ApkValidation.OK, verifyApkChecksum(SHA256_ABC, SHA256_ABC))
    }

    @Test
    fun `checksum comparison ignores case`() {
        assertEquals(ApkValidation.OK, verifyApkChecksum(SHA256_ABC.uppercase(), SHA256_ABC))
        assertEquals(ApkValidation.OK, verifyApkChecksum(SHA256_ABC, SHA256_ABC.uppercase()))
    }

    @Test
    fun `mismatched checksum is flagged`() {
        assertEquals(
            ApkValidation.INVALID,
            verifyApkChecksum(SHA256_ABC.dropLast(1) + "0", SHA256_ABC)
        )
    }
}

class DownloadedVersionInstalledTest {

    @Test
    fun `same version counts as installed`() {
        assertTrue(isDownloadedVersionInstalled("1.5.15", "1.5.15"))
    }

    @Test
    fun `newer installed version counts as installed`() {
        assertTrue(isDownloadedVersionInstalled("1.5.15", "1.5.16"))
    }

    @Test
    fun `older installed version is not installed yet`() {
        assertFalse(isDownloadedVersionInstalled("1.5.15", "1.5.14"))
    }

    @Test
    fun `unknown installed version is not treated as installed`() {
        assertFalse(isDownloadedVersionInstalled("1.5.15", null))
    }
}

class UpdateCheckerTest {

    @Test
    fun `newer patch is newer`() {
        assertTrue(UpdateChecker.isNewer("1.2.1", "1.2.0"))
    }

    @Test
    fun `same version is not newer`() {
        assertFalse(UpdateChecker.isNewer("1.2.0", "1.2.0"))
    }

    @Test
    fun `older patch is not newer`() {
        assertFalse(UpdateChecker.isNewer("1.1.9", "1.2.0"))
    }

    @Test
    fun `major takes precedence`() {
        assertTrue(UpdateChecker.isNewer("2.0.0", "1.9.9"))
    }

    @Test
    fun `minor takes precedence over patch`() {
        assertTrue(UpdateChecker.isNewer("1.10.0", "1.9.9"))
    }

    @Test
    fun `shorter version treated as zero padded`() {
        assertFalse(UpdateChecker.isNewer("1.2", "1.2.0"))
        assertFalse(UpdateChecker.isNewer("1.2", "1.2.1"))
    }

    @Test
    fun `non numeric segments treated as zero and do not crash`() {
        assertTrue(UpdateChecker.isNewer("1.3", "1.2.5"))
        assertFalse(UpdateChecker.isNewer("1.x", "1.9"))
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

class PlaylistSortTest {

    private fun episode(name: String, folder: String = "") =
        MediaItemData(FakeUri("content://video/$folder/$name"), name, 0L, folder)

    @Test
    fun `episodes of one folder stay together and naturally ordered`() {
        val items = listOf(
            episode("第10集.mp4", "Movies/剧B"),
            episode("第2集.mp4", "Movies/剧A"),
            episode("第1集.mp4", "Movies/剧B"),
            episode("第10集.mp4", "Movies/剧A"),
            episode("第1集.mp4", "Movies/剧A")
        )
        assertEquals(
            listOf(
                "Movies/剧A" to "第1集.mp4",
                "Movies/剧A" to "第2集.mp4",
                "Movies/剧A" to "第10集.mp4",
                "Movies/剧B" to "第1集.mp4",
                "Movies/剧B" to "第10集.mp4"
            ),
            sortPlaylist(items).map { it.folderKey to it.name }
        )
    }

    @Test
    fun `ungrouped items are placed last`() {
        val items = listOf(
            episode("散2.mp4"),
            episode("第1集.mp4", "Movies/剧A"),
            episode("散1.mp4"),
            episode("第2集.mp4", "Movies/剧A")
        )
        val sorted = sortPlaylist(items)
        assertEquals("Movies/剧A", sorted[0].folderKey)
        assertEquals("Movies/剧A", sorted[1].folderKey)
        assertTrue(sorted.drop(2).all { it.folderKey.isEmpty() })
    }

    @Test
    fun `season folders stay ascending inside one show`() {
        val items = listOf(
            episode("第1集.mp4", "Movies/剧A/第10季"),
            episode("第1集.mp4", "Movies/剧A/第2季"),
            episode("第2集.mp4", "Movies/剧A/第2季"),
            episode("第1集.mp4", "Movies/剧A/第1季"),
            episode("第10集.mp4", "Movies/剧A/第1季"),
        )
        assertEquals(
            listOf(
                "Movies/剧A/第1季" to "第1集.mp4",
                "Movies/剧A/第1季" to "第10集.mp4",
                "Movies/剧A/第2季" to "第1集.mp4",
                "Movies/剧A/第2季" to "第2集.mp4",
                "Movies/剧A/第10季" to "第1集.mp4",
            ),
            sortPlaylist(items).map { it.folderKey to it.name }
        )
    }

    @Test
    fun `chinese season files sort ascending by season value`() {
        // 复现截图里的真实数据：文件名带中文季数，无目录分组
        val items = listOf(
            episode("万妖图录传第五季.mp4"),
            episode("万妖图录传第八季.mp4"),
            episode("万妖图录传第六季.mp4"),
        )
        assertEquals(
            listOf(
                "万妖图录传第五季.mp4",
                "万妖图录传第六季.mp4",
                "万妖图录传第八季.mp4",
            ),
            sortPlaylist(items).map { it.name }
        )
    }

    @Test
    fun `chinese season folders sort ascending`() {
        val items = listOf(
            episode("第1集.mp4", "万妖图录传/第八季"),
            episode("第1集.mp4", "万妖图录传/第六季"),
            episode("第1集.mp4", "万妖图录传/第五季"),
        )
        assertEquals(
            listOf("第五季", "第六季", "第八季"),
            sortPlaylist(items).map { it.folderKey.substringAfterLast('/') }
                .distinct()
        )
    }

    @Test
    fun `sorting is independent of input order and idempotent`() {
        val items = listOf(
            episode("第3集.mp4", "Movies/剧A"),
            episode("第1集.mp4", "Movies/剧A"),
            episode("第10集.mp4", "Movies/剧B"),
            episode("第2集.mp4", "Movies/剧B")
        )
        val sorted = sortPlaylist(items)
        assertEquals(sorted, sortPlaylist(items.reversed()))
        assertEquals(sorted, sortPlaylist(sorted))
    }

    @Test
    fun `same name in one folder falls back to uri`() {
        val a = MediaItemData(FakeUri("content://video/1"), "同名.mp4", 0L, "Movies/剧A")
        val b = MediaItemData(FakeUri("content://video/2"), "同名.mp4", 0L, "Movies/剧A")
        assertTrue(comparePlaylistItems(a, b) < 0)
        assertEquals(0, comparePlaylistItems(a, a))
    }
}

class PlaylistLoadOrderTest {

    @Test
    fun `stale stored order is re-sorted on load`() {
        // 库里存的是旧比较器排出来的顺序：第10季压在第2季前面
        val stored = listOf(
            item("content://video/a", "第1集.mp4", 0L, "Movies/剧A/第10季"),
            item("content://video/b", "第1集.mp4", 0L, "Movies/剧A/第1季"),
            item("content://video/c", "第1集.mp4", 0L, "Movies/剧A/第2季"),
        )
        val scanned = listOf(
            item("content://video/d", "第1集.mp4", 0L, "Movies/剧A/第3季"),
        )
        assertEquals(
            listOf("第1季", "第2季", "第3季", "第10季"),
            sortPlaylist(mergePlaylistOnLoad(stored, scanned))
                .map { it.folderKey.substringAfterLast('/') }
        )
    }

    @Test
    fun `load keeps stored order for equal items`() {
        // 名称与目录完全相同时由 uri 兜底，库内先后不影响结果（保证顺序确定）
        val stored = listOf(
            item("content://video/2", "同名.mp4", 0L, "Movies/剧A"),
            item("content://video/1", "同名.mp4", 0L, "Movies/剧A"),
        )
        val expected = listOf("content://video/1", "content://video/2")
        assertEquals(expected, sortPlaylist(mergePlaylistOnLoad(stored, emptyList())).map { it.uri.toString() })
        assertEquals(expected, sortPlaylist(mergePlaylistOnLoad(stored.reversed(), emptyList())).map { it.uri.toString() })
    }

    @Test
    fun `load is idempotent`() {
        val stored = listOf(
            item("content://video/a", "第10集.mp4", 0L, "Movies/剧A/第10季"),
            item("content://video/b", "第2集.mp4", 0L, "Movies/剧A/第2季"),
        )
        val first = sortPlaylist(mergePlaylistOnLoad(stored, emptyList()))
        assertEquals(first, sortPlaylist(mergePlaylistOnLoad(first, emptyList())))
    }
}

class ScannedMetadataMergeTest {

    @Test
    fun `existing item metadata is refreshed from scan`() {
        val items = listOf(item("content://video/1", "旧名.mp4", 10_000, "旧目录"))
        val scanned = listOf(item("content://video/1", "新名.mp4", 20_000, "新目录"))

        val result = mergeScannedMetadata(items, scanned)

        assertEquals("新名.mp4", result.single().name)
        assertEquals(20_000L, result.single().duration)
        assertEquals("新目录", result.single().folderKey)
    }

    @Test
    fun `blank name and zero duration keep existing values`() {
        val items = listOf(item("content://video/1", "旧名.mp4", 10_000, "目录"))
        val scanned = listOf(item("content://video/1", "  ", 0, "目录"))

        val result = mergeScannedMetadata(items, scanned)

        assertEquals("旧名.mp4", result.single().name)
        assertEquals(10_000L, result.single().duration)
    }

    @Test
    fun `moving to root clears the folder key`() {
        val items = listOf(item("content://video/1", "剧.mp4", 10_000, "Movies/剧A"))
        val scanned = listOf(item("content://video/1", "剧.mp4", 10_000, ""))

        assertEquals("", mergeScannedMetadata(items, scanned).single().folderKey)
    }

    @Test
    fun `items not present in scan keep their metadata`() {
        val items = listOf(item("content://video/9", "第9集.mp4", 10_000, "Movies/剧A"))
        val scanned = listOf(item("content://video/1", "第1集.mp4", 10_000, "Movies/剧A"))

        val result = mergeScannedMetadata(items, scanned)

        assertEquals(items, result)
        assertTrue(result === items)
    }

    @Test
    fun `empty scan returns the original list`() {
        val items = listOf(item("content://video/1", "第1集.mp4"))
        assertTrue(mergeScannedMetadata(items, emptyList()) === items)
    }

    @Test
    fun `uri set and size are preserved`() {
        val items = listOf(
            item("content://video/1", "第1集.mp4"),
            item("content://video/2", "第2集.mp4"),
        )
        val scanned = listOf(item("content://video/1", "第1集（重命名）.mp4", 10_000, "Movies"))
        val result = mergeScannedMetadata(items, scanned)

        assertEquals(items.size, result.size)
        assertEquals(
            items.map { it.uri.toString() }.toSet(),
            result.map { it.uri.toString() }.toSet(),
        )
    }
}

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

class MissingRecordsMergeTest {

    private val now = 1_700_000_000_000L

    @Test
    fun `first miss starts at count one`() {
        val result = mergeMissingRecords(emptyMap(), listOf("a"), emptyList(), emptySet(), now)
        assertEquals(mapOf("a" to MissingInfo(now, 1)), result)
    }

    @Test
    fun `repeated miss keeps first time and increments count`() {
        val current = mapOf("a" to MissingInfo(now - 1_000, 2))
        val result = mergeMissingRecords(current, listOf("a"), emptyList(), emptySet(), now)
        assertEquals(mapOf("a" to MissingInfo(now - 1_000, 3)), result)
    }

    @Test
    fun `observed uri is removed`() {
        val current = mapOf(
            "a" to MissingInfo(now - 1_000, 1),
            "b" to MissingInfo(now - 1_000, 1)
        )
        val result = mergeMissingRecords(current, emptyList(), listOf("a"), emptySet(), now)
        assertEquals(mapOf("b" to MissingInfo(now - 1_000, 1)), result)
    }

    @Test
    fun `removed uri wins over missing and observed`() {
        val current = mapOf("a" to MissingInfo(now - 1_000, 1))
        val result = mergeMissingRecords(current, listOf("a"), listOf("a"), setOf("a"), now)
        assertEquals(emptyMap<String, MissingInfo>(), result)
    }

    @Test
    fun `same uri observed and missing stays missing and increments`() {
        val current = mapOf("a" to MissingInfo(now - 1_000, 1))
        val result = mergeMissingRecords(current, listOf("a"), listOf("a"), emptySet(), now)
        assertEquals(mapOf("a" to MissingInfo(now - 1_000, 2)), result)
    }
}

class SeekToZeroTest {

    @Test
    fun `same item seek from positive to zero clears`() {
        assertTrue(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, true, 5_000, 0)
        )
    }

    @Test
    fun `seek from zero does not clear`() {
        assertFalse(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, true, 0, 0)
        )
    }

    @Test
    fun `cross item seek does not clear`() {
        assertFalse(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, false, 5_000, 0)
        )
    }

    @Test
    fun `non seek discontinuity does not clear`() {
        assertFalse(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_INTERNAL, true, 5_000, 0)
        )
    }
}

class RestoreLastPlayedSeekTest {

    @Test
    fun `resume point is restored when the current item still sits at the start`() {
        // 队列刚重建：播放器停在开头，按记忆续播
        assertTrue(
            shouldSeekOnRestore(hasResumePosition = true, isCurrentItem = true, livePositionMs = 0)
        )
    }

    @Test
    fun `background playback is never rewound to a stale record`() {
        // 后台已经播到 30 分钟，落盘记录还停在 10 分钟：不能 seek 回去
        assertFalse(
            shouldSeekOnRestore(
                hasResumePosition = true,
                isCurrentItem = true,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `finished current item keeps its position and memory`() {
        val duration = 180_000L
        assertFalse(
            shouldSeekOnRestore(
                hasResumePosition = false,
                isCurrentItem = true,
                livePositionMs = duration,
            )
        )
        assertFalse(
            shouldSeekOnRestore(hasResumePosition = false, isCurrentItem = true, livePositionMs = 0)
        )
    }

    @Test
    fun `another item is always selected`() {
        assertTrue(
            shouldSeekOnRestore(hasResumePosition = false, isCurrentItem = false, livePositionMs = 0)
        )
        assertTrue(
            shouldSeekOnRestore(hasResumePosition = true, isCurrentItem = false, livePositionMs = 0)
        )
        // 播放器停在别的条目上时，即使它位置很靠后也要切回上次播放的条目
        assertTrue(
            shouldSeekOnRestore(
                hasResumePosition = true,
                isCurrentItem = false,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `internal seek to zero would be mistaken for an explicit restart`() {
        val duration = 180_000L
        // 后台播完写入的是完成标记（总时长），随后不再有可续播位置
        assertEquals(
            ProgressWriteDecision.Store(duration),
            PlaybackProgressPolicy.writeDecision(duration, duration)
        )
        assertNull(resumablePositionMs(duration, duration))
        // 这时若还 seek 回 0，服务会按「用户显式回到开头」清掉这条播放记忆
        assertTrue(isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, true, duration, 0))
        // 所以恢复上次播放时必须跳过这次 seek
        assertFalse(
            shouldSeekOnRestore(
                hasResumePosition = false,
                isCurrentItem = true,
                livePositionMs = duration,
            )
        )
    }
}

class SelectPlayingItemSeekTest {

    @Test
    fun `tapping the item that is already playing keeps the live position`() {
        assertTrue(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = true,
                ended = false,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `tapping a finished item still restarts from the beginning`() {
        assertFalse(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = true,
                ended = true,
                livePositionMs = 180_000L,
            )
        )
    }

    @Test
    fun `tapping another item resumes that item`() {
        assertFalse(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = false,
                ended = false,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `item sitting at the start is positioned by its record`() {
        assertFalse(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = true,
                ended = false,
                livePositionMs = 0,
            )
        )
    }
}

class OrderedRetryTest {

    @Test
    fun `retry holds the lock so later writes cannot overtake`() = runBlocking {
        val mutex = Mutex()
        val events = mutableListOf<String>()
        val firstStarted = CompletableDeferred<Unit>()
        var firstAttempts = 0

        val first = launch(Dispatchers.Default) {
            withOrderedRetry(mutex, maxAttempts = 2, retryDelayMs = 20) {
                firstAttempts++
                if (firstAttempts == 1) {
                    firstStarted.complete(Unit)
                    throw IllegalStateException("first attempt fails")
                }
                events += "first-success"
            }
        }
        firstStarted.await()
        val second = launch(Dispatchers.Default) {
            withOrderedRetry(mutex, maxAttempts = 1, retryDelayMs = 0) {
                events += "second-success"
            }
        }
        first.join()
        second.join()

        assertEquals(listOf("first-success", "second-success"), events)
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

class ScanReconcileTest {

    @Test
    fun `manual scan appends new items that are long enough`() {
        val current = listOf(item("content://video/1", "第1集.mp4", 10_000, "剧A"))
        val scanned = listOf(
            item("content://video/1", "第1集.mp4", 10_000, "剧A"),
            item("content://video/2", "第2集.mp4", 10_000, "剧A"),
        )

        val result = reconcilePlaylist(current, scanned, null, emptySet())

        assertEquals(1, result.addedCount)
        assertEquals(0, result.removedCount)
        assertEquals(2, result.playlist.size)
        assertTrue(result.playlist.any { it.name == "第2集.mp4" })
    }

    @Test
    fun `short clips are not imported`() {
        val scanned = listOf(item("content://video/short", "提示音.mp4", MIN_SCAN_DURATION_MS - 1))

        val result = reconcilePlaylist(emptyList(), scanned, null, emptySet())

        assertEquals(0, result.addedCount)
        assertTrue(result.playlist.isEmpty())
    }

    @Test
    fun `clip exactly at the minimum duration is imported`() {
        val scanned = listOf(item("content://video/exact", "刚好.mp4", MIN_SCAN_DURATION_MS))

        val result = reconcilePlaylist(emptyList(), scanned, null, emptySet())

        assertEquals(1, result.addedCount)
        assertEquals(1, result.playlist.size)
    }

    @Test
    fun `scan appends new files without manual trigger`() {
        val current = listOf(item("content://video/1", "第1集.mp4", 10_000))
        val scanned = listOf(
            item("content://video/1", "第1集.mp4", 10_000),
            item("content://video/2", "第2集.mp4", 10_000),
        )

        val result = reconcilePlaylist(current, scanned, null, emptySet())

        assertEquals(1, result.addedCount)
        assertEquals(2, result.playlist.size)
        assertTrue(result.playlist.any { it.uri.toString() == "content://video/2" })
    }

    @Test
    fun `removed uris are pruned and counted`() {
        val current = listOf(
            item("content://video/1", "第1集.mp4", 10_000),
            item("content://video/2", "第2集.mp4", 10_000),
        )
        val scanned = listOf(item("content://video/2", "第2集.mp4", 10_000))

        val result = reconcilePlaylist(
            current,
            scanned,
            null,
            removedUris = setOf("content://video/1"),
        )

        assertEquals(1, result.removedCount)
        assertEquals(listOf("content://video/2"), result.playlist.map { it.uri.toString() })
    }

    @Test
    fun `duplicate scan entries are added once`() {
        val scanned = listOf(
            item("content://video/1", "第1集.mp4", 10_000),
            item("content://video/1", "第1集.mp4", 10_000),
        )

        val result = reconcilePlaylist(emptyList(), scanned, null, emptySet())

        assertEquals(1, result.addedCount)
        assertEquals(1, result.playlist.size)
    }

    @Test
    fun `existing metadata is refreshed without adding or removing items`() {
        val current = listOf(item("content://video/1", "旧名.mp4", 10_000, "剧A"))
        val scanned = listOf(item("content://video/1", "新名.mp4", 20_000, "剧A"))

        val result = reconcilePlaylist(current, scanned, null, emptySet())

        assertEquals(listOf("新名.mp4"), result.playlist.map { it.name })
        assertEquals(20_000L, result.playlist.single().duration)
        assertEquals(0, result.addedCount)
        assertEquals(0, result.removedCount)
    }

    @Test
    fun `folder changes reorder grouped items before ungrouped ones`() {
        val current = listOf(
            item("content://video/1", "Z.mp4", 10_000, ""),
            item("content://video/2", "A.mp4", 10_000, ""),
        )
        val scanned = listOf(
            item("content://video/1", "Z.mp4", 10_000, "Movies"),
            item("content://video/2", "A.mp4", 10_000, "Movies"),
        )

        val result = reconcilePlaylist(current, scanned, null, emptySet())

        assertEquals(listOf("A.mp4", "Z.mp4"), result.playlist.map { it.name })
    }

    @Test
    fun `items missing from scan keep their old metadata`() {
        val current = listOf(item("content://video/9", "离线.mp4", 10_000, "剧A"))
        val scanned = listOf(item("content://video/1", "在线.mp4", 10_000, "剧A"))

        val result = reconcilePlaylist(current, scanned, null, emptySet())

        val offline = result.playlist.first { it.uri.toString() == "content://video/9" }
        assertEquals("离线.mp4", offline.name)
        assertEquals("剧A", offline.folderKey)
        // 新扫描到的文件照常导入，不再因为静默扫描而丢弃
        assertEquals(1, result.addedCount)
        assertEquals(2, result.playlist.size)
    }
}

class PruneDecisionTest {

    private val videoPrefix = "content://media/external/video/media/"
    private val audioPrefix = "content://media/external/audio/media/"
    private val graceMs = PlayerRepository.MISSING_DELETE_GRACE_MS

    @Test
    fun `confirmed deletion removes the item immediately`() {
        val uri = "${videoPrefix}1"
        var confirmations = 0

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = true,
            missingInfo = { null },
            confirmedDeleted = { confirmations++; true },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.removedUris.contains(uri))
        assertTrue(result.missingUris.contains(uri))
        assertTrue(result.observedUris.contains(uri))
        assertEquals(1, confirmations)
    }

    @Test
    fun `unconfirmed first miss is kept and recorded`() {
        val uri = "${videoPrefix}1"

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = false,
            missingInfo = { null },
            confirmedDeleted = { error("卷不可用时不应做单条确认") },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.removedUris.isEmpty())
        assertTrue(result.missingUris.contains(uri))
        assertTrue(result.observedUris.contains(uri))
    }

    @Test
    fun `grace expiry removes an item after repeated misses`() {
        val uri = "${videoPrefix}1"
        val now = 10 * graceMs
        val missing = mapOf(uri to MissingInfo(now - graceMs - 1, 1))

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = false,
            missingInfo = { missing[it] },
            confirmedDeleted = { error("卷不可用时不应做单条确认") },
            now = now,
            graceMs = graceMs,
        )

        assertTrue(result.removedUris.contains(uri))
    }

    @Test
    fun `grace expiry is disabled while a removable volume is offline`() {
        val uri = "${videoPrefix}1"
        val now = 10 * graceMs
        val missing = mapOf(uri to MissingInfo(now - graceMs - 1, 3))

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = false,
            missingInfo = { missing[it] },
            confirmedDeleted = { error("卷不可用时不应做单条确认") },
            now = now,
            graceMs = graceMs,
            allowGraceDelete = false,
        )

        assertTrue(result.missingUris.contains(uri))
        assertTrue(result.removedUris.isEmpty())
    }

    @Test
    fun `grace not expired still keeps the item`() {
        val uri = "${videoPrefix}1"
        val now = 10 * graceMs
        val missing = mapOf(uri to MissingInfo(now - graceMs + 1, 3))

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = false,
            missingInfo = { missing[it] },
            confirmedDeleted = { false },
            now = now,
            graceMs = graceMs,
        )

        assertTrue(result.removedUris.isEmpty())
    }

    @Test
    fun `video is skipped when only partial visual permission is granted`() {
        val videoUri = "${videoPrefix}1"

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(videoUri)),
            videoKeys = null,
            audioKeys = emptySet(),
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = true,
            missingInfo = { null },
            confirmedDeleted = { error("部分授权时不应查询视频") },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.removedUris.isEmpty())
        assertTrue(result.missingUris.isEmpty())
        assertTrue(result.observedUris.isEmpty())
    }

    @Test
    fun `audio-only permission still checks audio entries`() {
        val videoUri = "${videoPrefix}1"
        val audioUri = "${audioPrefix}2"

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(videoUri), item(audioUri)),
            videoKeys = null,
            audioKeys = emptySet(),
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = false,
            missingInfo = { null },
            confirmedDeleted = { false },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.missingUris.contains(audioUri))
        assertFalse(result.missingUris.contains(videoUri))
        assertTrue(result.observedUris.contains(audioUri))
        assertFalse(result.observedUris.contains(videoUri))
    }

    @Test
    fun `unrelated uris are ignored`() {
        val uri = "file:///sdcard/movie.mp4"

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = emptySet(),
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = true,
            missingInfo = { null },
            confirmedDeleted = { error("非 MediaStore 条目不应查询") },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.missingUris.isEmpty())
        assertTrue(result.observedUris.isEmpty())
        assertTrue(result.removedUris.isEmpty())
    }

    @Test
    fun `external primary uri is matched against external volume keys`() {
        val uri = "content://media/external_primary/video/media/1"

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = true,
            missingInfo = { null },
            confirmedDeleted = { true },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.missingUris.contains(uri))
        assertTrue(result.removedUris.contains(uri))
    }
}

class ProgressCacheTest {

    private fun newCache(uri: String = "u", position: Long = 10_000, duration: Long = 60_000) =
        ProgressCache().apply { cache(uri, position, duration) }

    @Test
    fun `stored position becomes a write`() {
        val progress = newCache()

        assertEquals(mapOf("u" to 10_000L), progress.writes())
    }

    @Test
    fun `position inside the tail is stored as a completion marker`() {
        val progress = newCache(position = 59_000)

        assertEquals(mapOf("u" to 60_000L), progress.writes())
        assertTrue(progress.pendingRemovals().isEmpty())
    }

    @Test
    fun `completion marker is cached in list duration units`() {
        val progress = ProgressCache()
        progress.cache("u", positionMs = 59_000, durationMs = 60_000, markerDurationMs = 65_000)

        assertEquals(mapOf("u" to 65_000L), progress.writes())
    }

    @Test
    fun `pending changes report writes and removals`() {
        val progress = ProgressCache()
        progress.cache("u", 10_000, 60_000)

        assertTrue(progress.hasPendingChanges())

        progress.markPersisted(progress.snapshot(), progress.pendingRemovals())
        assertFalse(progress.hasPendingChanges())

        progress.clear("u")
        assertTrue(progress.hasPendingChanges())
    }

    @Test
    fun `failed persist keeps pending changes for the retry ticker`() {
        val progress = newCache()
        progress.markPersisted(progress.snapshot(), emptyMap())
        progress.cache("u", 20_000, 60_000)

        progress.markFailed()

        assertTrue(progress.hasPendingChanges())
    }

    @Test
    fun `zero position is skipped`() {
        val progress = newCache(position = 0)

        assertTrue(progress.writes().isEmpty())
        assertTrue(progress.pendingRemovals().isEmpty())
    }

    @Test
    fun `dropped current item is not recached until it leaves the queue`() {
        val progress = newCache()
        progress.drop(listOf("u"), currentUri = "u")

        progress.cache("u", 20_000, 60_000)
        assertTrue(progress.writes().isEmpty())
        assertTrue(progress.hasPendingDrops())

        progress.retainPending(emptySet())
        progress.cache("u", 30_000, 60_000)
        assertEquals(mapOf("u" to 30_000L), progress.writes())
    }

    @Test
    fun `dropping a non current item does not suppress it`() {
        val progress = newCache()
        progress.drop(listOf("u"), currentUri = "other")

        progress.cache("u", 20_000, 60_000)
        assertEquals(mapOf("u" to 20_000L), progress.writes())
    }

    @Test
    fun `writes skip positions already persisted`() {
        val progress = newCache()
        progress.markPersisted(progress.snapshot(), emptyMap())

        assertTrue(progress.writes().isEmpty())

        progress.cache("u", 20_000, 60_000)
        assertEquals(mapOf("u" to 20_000L), progress.writes())
    }

    @Test
    fun `successful persist clears submitted removals`() {
        val progress = newCache()
        progress.clear("u")

        progress.markPersisted(progress.snapshot(), progress.pendingRemovals())

        assertTrue(progress.pendingRemovals().isEmpty())
    }

    @Test
    fun `removal re-created during in flight write survives the callback`() {
        val progress = newCache()
        progress.clear("u")
        // 提交这一版删除（快照带着它的版本号）
        val submitted = progress.pendingRemovals()

        // 提交之后同一个 uri 又被清了一次（例如用户再次显式回到开头）
        progress.clear("u")
        progress.markPersisted(progress.snapshot(), submitted)

        // 旧回调只能清掉它提交时那一版，不能吃掉新的这笔删除，
        // 否则磁盘上仍留着进度、重启后复活
        assertEquals(setOf("u"), progress.pendingRemovals().keys)
    }

    @Test
    fun `failed persist keeps removals for a retry`() {
        val progress = newCache()
        progress.clear("u")

        progress.markFailed()

        assertEquals(setOf("u"), progress.pendingRemovals().keys)
    }

    @Test
    fun `drop removes cached value and snapshot entry`() {
        val progress = newCache()
        progress.markPersisted(progress.snapshot(), emptyMap())
        progress.drop(listOf("u"), currentUri = null)

        progress.cache("u", 20_000, 60_000)
        assertEquals(mapOf("u" to 20_000L), progress.writes())
    }

    @Test
    fun `clearAllPendingDrops releases all suppression`() {
        val progress = newCache()
        progress.drop(listOf("u"), currentUri = "u")
        progress.clearAllPendingDrops()

        progress.cache("u", 20_000, 60_000)
        assertEquals(mapOf("u" to 20_000L), progress.writes())
    }

    @Test
    fun `drop during in flight write is not resurrected by stale snapshot`() {
        val progress = newCache()
        val snapshot = progress.snapshot()

        progress.drop(listOf("u"), currentUri = null)
        progress.markPersisted(snapshot, emptyMap())
        progress.cache("u", 10_000, 60_000)

        assertEquals(mapOf("u" to 10_000L), progress.writes())
    }

    @Test
    fun `clear during in flight write is not resurrected by stale snapshot`() {
        val progress = newCache()
        val snapshot = progress.snapshot()

        progress.clear("u")
        progress.markPersisted(snapshot, emptyMap())
        progress.cache("u", 10_000, 60_000)

        assertEquals(mapOf("u" to 10_000L), progress.writes())
    }

    @Test
    fun `clearAll removes every cached state`() {
        val progress = newCache()
        progress.markPersisted(progress.snapshot(), emptyMap())
        progress.clearAll()

        assertTrue(progress.writes().isEmpty())
        assertFalse(progress.hasPendingChanges())
        assertFalse(progress.hasPendingDrops())

        progress.cache("u", 10_000, 60_000)
        assertEquals(mapOf("u" to 10_000L), progress.writes())
    }
}

class MediaScanFilterTest {

    @Test
    fun `null display name uses fallback`() {
        assertEquals("未知文件", scanDisplayNameOrFallback(null, "未知文件"))
    }

    @Test
    fun `blank display name uses fallback`() {
        assertEquals("未知文件", scanDisplayNameOrFallback("  \t ", "未知文件"))
    }

    @Test
    fun `normal display name is kept`() {
        assertEquals("第 1 集.mp4", scanDisplayNameOrFallback("第 1 集.mp4", "未知文件"))
    }

    @Test
    fun `ringtone notification and alarm are excluded`() {
        assertTrue(isExcludedAudioType(1, 0, 0))
        assertTrue(isExcludedAudioType(0, 1, 0))
        assertTrue(isExcludedAudioType(0, 0, 1))
        assertFalse(isExcludedAudioType(0, 0, 0))
    }

    @Test
    fun `music rows are kept`() {
        assertFalse(isExcludedAudioRow(0, 0, 0, isMusic = 1, isRecording = 0))
    }

    @Test
    fun `non music rows are excluded`() {
        assertTrue(isExcludedAudioRow(0, 0, 0, isMusic = 0, isRecording = 0))
    }

    @Test
    fun `recording rows are excluded`() {
        assertTrue(isExcludedAudioRow(0, 0, 0, isMusic = 1, isRecording = 1))
    }

    @Test
    fun `ringtone rows are excluded even when marked as music`() {
        assertTrue(isExcludedAudioRow(1, 0, 0, isMusic = 1, isRecording = 0))
    }
}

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

class MediaStoreUriTest {

    @Test
    fun `media library uris are deletable`() {
        assertTrue(isMediaStoreMediaUri("content://media/external/video/media/42"))
        assertTrue(isMediaStoreMediaUri("content://media/external/audio/media/7?x=1"))
    }

    @Test
    fun `external provider uris are not deletable`() {
        assertFalse(isMediaStoreMediaUri("content://com.android.providers.downloads.documents/document/1"))
        assertFalse(isMediaStoreMediaUri("content://com.example.fileprovider/sdcard/movie.mp4"))
        assertFalse(isMediaStoreMediaUri("file:///sdcard/movie.mp4"))
    }
}

class QueueDragCommitTest {

    private fun media(uri: String, name: String) = MediaItemData(FakeUri(uri), name)

    /** 对 4 项列表枚举所有「起点 + 最多 4 次任意换位」的拖拽路径。 */
    @Test
    fun `committed order matches ui order for every drag path`() {
        val original = listOf("A", "B", "C", "D")
        var pathCount = 0
        var mismatchCount = 0

        fun verify(start: Int, moves: List<Int>) {
            val local = original.toMutableList()
            val dragged = original[start]
            for (target in moves) {
                val from = local.indexOf(dragged)
                local.removeAt(from)
                local.add(target, dragged)
            }
            val finalIndex = local.indexOf(dragged)
            if (finalIndex == start) return
            pathCount++
            val anchorIndex = queueDragAnchorIndex(start, finalIndex) ?: return
            val anchorKey = local[anchorIndex]
            val repoItems = original.map { media("u$it", it) }
            val saved = movePlaylistItemByKey(repoItems, "u$dragged", "u$anchorKey")
                .map { it.name }
            if (saved != local) mismatchCount++
        }

        fun walk(start: Int, current: Int, moves: MutableList<Int>, remaining: Int) {
            verify(start, moves)
            if (remaining == 0) return
            for (target in original.indices) {
                if (target == current) continue
                moves.add(target)
                walk(start, target, moves, remaining - 1)
                moves.removeAt(moves.lastIndex)
            }
        }

        for (start in original.indices) walk(start, start, mutableListOf(), 4)

        assertTrue(pathCount > 300)
        assertEquals(0, mismatchCount)
    }

    @Test
    fun `reverse drag uses final neighbour as anchor`() {
        assertEquals(0, queueDragAnchorIndex(from = 0, to = 1))
        val original = listOf("A", "B", "C", "D").map { media("u$it", it) }
        assertEquals(
            listOf("B", "A", "C", "D"),
            movePlaylistItemByKey(original, "uA", "uB").map { it.name },
        )
    }

    @Test
    fun `invalid drag positions have no anchor`() {
        assertNull(queueDragAnchorIndex(1, 1))
        assertNull(queueDragAnchorIndex(-1, 0))
        assertNull(queueDragAnchorIndex(0, -1))
    }
}

class PipStopPolicyTest {

    @Test
    fun `closing pip while screen is on pauses playback`() {
        assertTrue(shouldPauseOnStopped(
            pipExitPendingPause = false,
            isInPipMode = true,
            isScreenInteractive = true,
        ))
    }

    @Test
    fun `locking screen in pip keeps background audio playing`() {
        assertFalse(shouldPauseOnStopped(
            pipExitPendingPause = false,
            isInPipMode = true,
            isScreenInteractive = false,
        ))
    }

    @Test
    fun `explicit pip exit still pauses even if the screen is off`() {
        assertTrue(shouldPauseOnStopped(
            pipExitPendingPause = true,
            isInPipMode = true,
            isScreenInteractive = false,
        ))
    }

    @Test
    fun `ordinary stop outside pip does not pause`() {
        assertFalse(shouldPauseOnStopped(
            pipExitPendingPause = false,
            isInPipMode = false,
            isScreenInteractive = true,
        ))
    }
}

class QueueDiffTest {

    private fun snap(uri: String, title: String = uri) = QueueItemSnapshot(uri, title)

    private fun applyEdits(
        current: List<QueueItemSnapshot>,
        target: List<QueueItemSnapshot>,
        edits: List<QueueEdit>,
    ): List<QueueItemSnapshot> {
        val working = current.toMutableList()
        for (edit in edits) {
            when (edit) {
                is QueueEdit.Add -> working.add(edit.index, target[edit.index])
                is QueueEdit.Remove -> working.removeAt(edit.index)
                is QueueEdit.Move -> working.add(edit.toIndex, working.removeAt(edit.fromIndex))
                is QueueEdit.Replace -> working[edit.index] = target[edit.index]
            }
        }
        return working
    }

    private fun assertPlanTransforms(
        current: List<QueueItemSnapshot>,
        target: List<QueueItemSnapshot>,
        currentUri: String? = null,
    ) {
        val plan = planQueueDiff(current, target, currentUri)
        assertFalse("当前项仍在目标中时不应整体重建", plan.requiresFullReset)
        assertEquals(target, applyEdits(current, target, plan.edits))
    }

    @Test
    fun `equal queues need no edits`() {
        val queue = listOf(snap("a"), snap("b"))
        val plan = planQueueDiff(queue, queue, "a")

        assertTrue(plan.edits.isEmpty())
        assertFalse(plan.requiresFullReset)
    }

    @Test
    fun `inserts item at target position`() {
        assertPlanTransforms(
            listOf(snap("a"), snap("c")),
            listOf(snap("a"), snap("b"), snap("c")),
            currentUri = "a",
        )
    }

    @Test
    fun `removes item missing from target`() {
        assertPlanTransforms(
            listOf(snap("a"), snap("b"), snap("c")),
            listOf(snap("a"), snap("c")),
            currentUri = "a",
        )
    }

    @Test
    fun `moves item to new position`() {
        assertPlanTransforms(
            listOf(snap("a"), snap("b"), snap("c")),
            listOf(snap("c"), snap("a"), snap("b")),
            currentUri = "a",
        )
    }

    @Test
    fun `insert before current keeps current item`() {
        val plan = planQueueDiff(
            listOf(snap("a"), snap("b")),
            listOf(snap("x"), snap("a"), snap("b")),
            currentUri = "a",
        )

        assertFalse(plan.requiresFullReset)
        assertEquals(listOf(QueueEdit.Add(0)), plan.edits)
    }

    @Test
    fun `title only change uses replace`() {
        val plan = planQueueDiff(
            listOf(snap("a", "旧标题")),
            listOf(snap("a", "新标题")),
            currentUri = "a",
        )

        assertFalse(plan.requiresFullReset)
        assertEquals(listOf(QueueEdit.Replace(0)), plan.edits)
    }

    @Test
    fun `reorder and title changes apply in order`() {
        assertPlanTransforms(
            listOf(snap("a", "旧 A"), snap("b", "旧 B")),
            listOf(snap("b", "新 B"), snap("a", "新 A")),
            currentUri = "a",
        )
    }

    @Test
    fun `current item removed requires full reset`() {
        val plan = planQueueDiff(
            listOf(snap("a"), snap("b")),
            listOf(snap("b")),
            currentUri = "a",
        )

        assertTrue(plan.requiresFullReset)
        assertTrue(plan.edits.isEmpty())
    }

    @Test
    fun `empty queue fills from target`() {
        assertPlanTransforms(
            emptyList(),
            listOf(snap("a"), snap("b")),
            currentUri = null,
        )
    }

    @Test
    fun `empty target removes everything`() {
        assertPlanTransforms(
            listOf(snap("a"), snap("b")),
            emptyList(),
            currentUri = null,
        )
    }

    @Test
    fun `duplicate uris still reach target order`() {
        assertPlanTransforms(
            listOf(snap("a"), snap("b"), snap("a")),
            listOf(snap("a"), snap("a")),
            currentUri = "a",
        )
    }

    @Test
    fun `non adjacent add edits are not merged into one insertion`() {
        val plan = planQueueDiff(
            listOf(snap("a"), snap("c")),
            listOf(snap("a"), snap("b"), snap("c"), snap("d")),
            currentUri = "a",
        )

        assertEquals(listOf(QueueEdit.Add(1), QueueEdit.Add(3)), plan.edits)
        // 第二个 Add 的下标是 3，不是第一个 Add 的下标加已插入条数（2），不能合并。
        assertEquals(1, contiguousAddEnd(plan.edits, 0))
        assertEquals(2, contiguousAddEnd(plan.edits, 1))
    }

    @Test
    fun `contiguous add edits form one insertion group`() {
        val plan = planQueueDiff(
            emptyList(),
            listOf(snap("a"), snap("b"), snap("c")),
            currentUri = null,
        )

        assertEquals(listOf(QueueEdit.Add(0), QueueEdit.Add(1), QueueEdit.Add(2)), plan.edits)
        assertEquals(3, contiguousAddEnd(plan.edits, 0))
    }

    @Test
    fun `fallback queue start index keeps the old successor`() {
        val old = listOf("a", "b", "c", "d")
        assertEquals(
            1,
            fallbackQueueStartIndex(oldQueueUris = old, currentIndex = 1, targetUris = listOf("a", "d")),
        )
        assertEquals(
            1,
            fallbackQueueStartIndex(oldQueueUris = old, currentIndex = 2, targetUris = listOf("a", "b")),
        )
        assertEquals(
            0,
            fallbackQueueStartIndex(oldQueueUris = old, currentIndex = 0, targetUris = listOf("b", "c")),
        )
        assertEquals(
            0,
            fallbackQueueStartIndex(oldQueueUris = old, currentIndex = -1, targetUris = listOf("a")),
        )
        assertEquals(
            0,
            fallbackQueueStartIndex(oldQueueUris = old, currentIndex = 1, targetUris = emptyList()),
        )
    }
}

class ExternalMediaStoreTest {

    @Test
    fun `only persistable intent grants can be persisted`() {
        assertFalse(ExternalMediaStore.canPersist(0))
        assertFalse(ExternalMediaStore.canPersist(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        assertTrue(
            ExternalMediaStore.canPersist(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        )
    }

    @Test
    fun `media store uris are used directly only with matching partition permission`() {
        assertTrue(
            canUseOriginalMediaUri(
                "content://media/external/video/media/1",
                hasVideoAccess = true,
                hasAudioAccess = false,
            )
        )
        assertFalse(
            canUseOriginalMediaUri(
                "content://media/external/video/media/1",
                hasVideoAccess = false,
                hasAudioAccess = true,
            )
        )
        assertTrue(
            canUseOriginalMediaUri(
                "content://media/external_primary/audio/media/2",
                hasVideoAccess = false,
                hasAudioAccess = true,
            )
        )
        assertFalse(
            canUseOriginalMediaUri(
                "content://com.android.providers.downloads.documents/document/1",
                hasVideoAccess = true,
                hasAudioAccess = true,
            )
        )
    }
}

/** 「提示关闭回调只结算产生它的那一笔删除」的回归测试。 */
class PendingDeletionCommitTest {

    private fun pending(uri: String, index: Int) = PendingDeletion(item(uri), index)

    @Test
    fun `dismiss callback of the previous deletion cannot settle the new one`() {
        val first = pending("a", 0)
        val second = pending("b", 1)

        // 连删两条：上一条提示的关闭回调晚到，此时待提交项已经是新的那一笔
        assertFalse(shouldCommitPendingDeletion(current = second, dismissed = first))
        // 新一笔自己的回调仍然有效
        assertTrue(shouldCommitPendingDeletion(current = second, dismissed = second))
    }

    @Test
    fun `dismiss callback settles the deletion it was created for`() {
        val only = pending("a", 0)

        assertTrue(shouldCommitPendingDeletion(current = only, dismissed = only))
    }

    @Test
    fun `undo clears the pending deletion so a late dismiss is a no-op`() {
        val pending = pending("a", 0)

        // 撤销把待提交项置空后，提示收起时的回调不应再清理进度
        assertFalse(shouldCommitPendingDeletion(current = null, dismissed = pending))
    }
}

/** 媒体文件删除路径选择：版本边界与旧版写权限的组合。 */
class DeleteStrategyTest {

    @Test
    fun `api 30 and above always uses the system delete request`() {
        // 写权限在 Q 及以上不参与判定
        listOf(Build.VERSION_CODES.R, Build.VERSION_CODES.TIRAMISU, 37).forEach { sdk ->
            assertEquals(
                DeleteStrategy.SYSTEM_DELETE_REQUEST,
                resolveDeleteStrategy(sdk, hasLegacyWritePermission = false),
            )
            assertEquals(
                DeleteStrategy.SYSTEM_DELETE_REQUEST,
                resolveDeleteStrategy(sdk, hasLegacyWritePermission = true),
            )
        }
    }

    @Test
    fun `api 29 deletes directly and may reuse the system consent flow`() {
        listOf(false, true).forEach { granted ->
            assertEquals(
                DeleteStrategy.DIRECT_DELETE_WITH_CONSENT,
                resolveDeleteStrategy(Build.VERSION_CODES.Q, hasLegacyWritePermission = granted),
            )
        }
    }

    @Test
    fun `api 28 and below deletes directly when write permission is granted`() {
        listOf(Build.VERSION_CODES.P, Build.VERSION_CODES.N).forEach { sdk ->
            assertEquals(
                DeleteStrategy.DIRECT_DELETE_LEGACY,
                resolveDeleteStrategy(sdk, hasLegacyWritePermission = true),
            )
        }
    }

    @Test
    fun `api 28 and below asks for write permission first when it is missing`() {
        listOf(Build.VERSION_CODES.P, Build.VERSION_CODES.N).forEach { sdk ->
            assertEquals(
                DeleteStrategy.REQUEST_WRITE_PERMISSION,
                resolveDeleteStrategy(sdk, hasLegacyWritePermission = false),
            )
        }
    }
}

/** 「整份列表都无法播放」判定与出错跳项的回归测试。 */
class ErrorSkipPlanTest {

    @Test
    fun `list is exhausted only after every item has been attempted`() {
        assertFalse(isPlaylistExhausted(itemCount = 5, attemptedCount = 3, attempts = 3))
        assertFalse(isPlaylistExhausted(itemCount = 5, attemptedCount = 4, attempts = 4))
        assertTrue(isPlaylistExhausted(itemCount = 5, attemptedCount = 5, attempts = 5))
    }

    @Test
    fun `attempt bound converges when no uri can be collected`() {
        // uri 为 null 时集合不增长，靠尝试次数收敛，避免无限跳项
        assertFalse(isPlaylistExhausted(itemCount = 3, attemptedCount = 0, attempts = 2))
        assertTrue(isPlaylistExhausted(itemCount = 3, attemptedCount = 0, attempts = 3))
    }

    @Test
    fun `empty queue is never exhausted`() {
        assertFalse(isPlaylistExhausted(itemCount = 0, attemptedCount = 0, attempts = 0))
    }

    @Test
    fun `skip follows the queue forward while items remain`() {
        assertEquals(
            4,
            planErrorSkip(
                exhausted = false,
                hasNext = true,
                nextIndex = 4,
                repeatOne = false,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `skip wraps to the first untried item at the end of the queue`() {
        // 从列表中间开始播、后面全失败时回到前面没试过的条目继续：
        // 否则「整份列表都无法播放」永远不成立，阻断弹窗不会出现
        assertEquals(
            0,
            planErrorSkip(
                exhausted = false,
                hasNext = false,
                nextIndex = -1,
                repeatOne = false,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `repeat one never wraps to another item`() {
        assertEquals(
            -1,
            planErrorSkip(
                exhausted = false,
                hasNext = false,
                nextIndex = -1,
                repeatOne = true,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `exhausted list stops skipping`() {
        assertEquals(
            -1,
            planErrorSkip(
                exhausted = true,
                hasNext = true,
                nextIndex = 4,
                repeatOne = false,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `first untried index skips attempted items`() {
        assertEquals(0, firstUntriedIndex(listOf("a", "b"), emptySet()))
        assertEquals(1, firstUntriedIndex(listOf("a", "b"), setOf(MediaKey("a"))))
        assertEquals(
            1,
            firstUntriedIndex(listOf("a", "b", "c"), setOf(MediaKey("a"), MediaKey("c"))),
        )
        assertEquals(
            -1,
            firstUntriedIndex(listOf("a", "b"), setOf(MediaKey("a"), MediaKey("b"))),
        )
        assertEquals(-1, firstUntriedIndex(emptyList(), emptySet()))
    }

    @Test
    fun `item without uri still counts as untried`() {
        // 拿不到 uri 的条目仍需尝试，否则永远无法计入失败覆盖
        assertEquals(1, firstUntriedIndex(listOf("a", null), setOf(MediaKey("a"))))
    }
}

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

/** 播放列表原子命令对应的纯变换。 */
class PlaylistMutationTest {

    @Test
    fun `remove matches aliases by media key`() {
        val items = listOf(
            item("content://video/1?token=old", "第1集.mp4"),
            item("content://video/2", "第2集.mp4"),
        )

        assertEquals(
            listOf(item("content://video/2", "第2集.mp4")),
            playlistWithoutUri(items, FakeUri("content://video/1")),
        )
    }

    @Test
    fun `restore does not duplicate an item already re-added by scan`() {
        val existing = item("content://video/1?token=new", "第1集.mp4")
        val items = listOf(existing)

        val restored = playlistWithRestoredItem(items, item("content://video/1", "旧标题"), 0)

        assertTrue(restored === items)
        assertEquals(1, restored.size)
    }

    @Test
    fun `restore inserts missing item at coerced original position`() {
        val items = listOf(item("content://video/2", "第2集.mp4"))

        val restored = playlistWithRestoredItem(items, item("content://video/1", "第1集.mp4"), 1)

        assertEquals(listOf("content://video/2", "content://video/1"), restored.map { it.uri.toString() })
    }

    @Test
    fun `external item is sorted and aliases are not added twice`() {
        val graded = listOf(item("content://video/10", "第10集.mp4"))
        val added = playlistWithExternalItem(graded, item("content://video/2", "第2集.mp4"))
        assertEquals(listOf("第2集.mp4", "第10集.mp4"), added.map { it.name })

        val alias = item("content://video/2?token=1", "第2集.mp4")
        assertTrue(playlistWithExternalItem(added, alias) === added)
    }

    @Test
    fun `duration update keeps the exact uri contract`() {
        val items = listOf(item("content://video/1", "第1集.mp4", duration = 10_000L))

        val updated = playlistWithDuration(items, FakeUri("content://video/1"), 12_000L)
        assertEquals(12_000L, updated.single().duration)
        assertTrue(playlistWithDuration(updated, FakeUri("content://video/1?x=1"), 20_000L) === updated)
    }

    @Test
    fun `external item binary insertion matches full sort in every sorted mode`() {
        val base = listOf(
            item("content://video/10", "第10集.mp4", duration = 30_000L, folder = "剧/第2季"),
            item("content://audio/5", "第五首.mp3", duration = 10_000L, folder = "音乐"),
            item("content://video/2", "第2集.mp4", duration = 0L, folder = "剧/第1季"),
            item("content://audio/1", "Alpha.mp3", duration = 20_000L, folder = ""),
        )
        val incoming = item("content://video/3", "第3集.mp4", duration = 15_000L, folder = "剧/第1季")
        for (mode in listOf(
            PlaylistOrderMode.DEFAULT,
            PlaylistOrderMode.NAME,
            PlaylistOrderMode.DURATION,
        )) {
            val sorted = sortPlaylistForMode(base, mode)
            val inserted = playlistWithExternalItem(sorted, incoming, mode)
            val expected = sortPlaylistForMode(base + incoming, mode)
            assertEquals("mode=$mode", expected, inserted)
        }
    }
}

/** 播放列表增量落盘只处理真正变化的行。 */
class PlaylistPersistDiffTest {

    private fun entity(
        uri: String,
        name: String = uri,
        duration: Long = 0L,
        sortOrder: Int = 0,
        folder: String = "",
    ) = PlaylistItemEntity(uri, name, duration, sortOrder, folder)

    @Test
    fun `identical snapshots produce no database work`() {
        val snapshot = listOf(entity("a"), entity("b", sortOrder = 1))
        assertEquals(PlaylistPersistDiff(emptySet(), emptyList()), diffPlaylistEntities(snapshot, snapshot))
    }

    @Test
    fun `added changed and removed rows are isolated`() {
        val before = listOf(
            entity("a", duration = 10, sortOrder = 0),
            entity("b", sortOrder = 1),
            entity("c", sortOrder = 2),
        )
        val after = listOf(
            entity("a", duration = 10, sortOrder = 0),
            entity("b", duration = 20, sortOrder = 1),
            entity("d", sortOrder = 2),
        )
        val diff = diffPlaylistEntities(before, after)
        assertEquals(setOf("c"), diff.deletes)
        assertEquals(listOf(after[1], after[2]), diff.upserts)
    }

    @Test
    fun `reorder only upserts rows whose index changed`() {
        val before = listOf(entity("a", sortOrder = 0), entity("b", sortOrder = 1), entity("c", sortOrder = 2))
        val after = listOf(entity("b", sortOrder = 0), entity("a", sortOrder = 1), entity("c", sortOrder = 2))
        val diff = diffPlaylistEntities(before, after)
        assertTrue(diff.deletes.isEmpty())
        assertEquals(listOf("b", "a"), diff.upserts.map { it.uri })
    }

    @Test
    fun `entities use stable indices as sort order`() {
        val entities = PlayerRepository.playlistEntities(
            listOf(
                item("content://video/2", "第2集", duration = 20, folder = "剧"),
                item("content://video/1", "第1集", duration = 10, folder = "剧"),
            )
        )
        assertEquals(listOf(0, 1), entities.map { it.sortOrder })
        assertEquals(listOf("第2集", "第1集"), entities.map { it.name })
    }
}

/** 队列差分与适配器统一使用媒体身份键。 */
class QueueDiffMediaKeyTest {

    private fun snap(uri: String, title: String? = uri) = QueueItemSnapshot(uri, title)

    @Test
    fun `equivalent uri aliases do not rebuild or edit the queue`() {
        val current = listOf(
            snap("content://video/1?token=old", "第1集.mp4"),
            snap("content://video/2", "第2集.mp4"),
        )
        val target = listOf(
            snap("content://video/1", "第1集.mp4"),
            snap("content://video/2", "第2集.mp4"),
        )

        val plan = planQueueDiff(current, target, "content://video/1?token=old")

        assertFalse(plan.requiresFullReset)
        assertTrue(plan.edits.isEmpty())
    }

    @Test
    fun `current item remains safe when target only carries its canonical uri`() {
        val plan = planQueueDiff(
            current = listOf(snap("content://video/1?token=old")),
            target = listOf(snap("content://video/1")),
            currentUri = "content://video/1?token=old",
        )

        assertFalse(plan.requiresFullReset)
    }
}

/** ProgressCache 的 key 统一到 MediaKey，删除抑制不被别名绕过。 */
class ProgressCacheMediaKeyTest {

    @Test
    fun `cache writes under canonical key`() {
        val progress = ProgressCache()
        progress.cache("content://audio/1?token=old", 10_000L, 60_000L)

        assertEquals(mapOf("content://audio/1" to 10_000L), progress.writes())
    }

    @Test
    fun `drop suppresses alias rewrites for the current item`() {
        val progress = ProgressCache()
        progress.cache("content://audio/1?token=old", 10_000L, 60_000L)
        progress.drop(listOf("content://audio/1?token=new"), currentUri = "content://audio/1?player=1")

        progress.cache("content://audio/1", 20_000L, 60_000L)

        assertTrue(progress.writes().isEmpty())
    }

    @Test
    fun `pending drop is retained while any canonical alias remains in queue`() {
        val progress = ProgressCache()
        progress.drop(listOf("u?x=1"), currentUri = "u")

        progress.retainPending(setOf("u?another=2"))

        progress.cache("u", 20_000L, 60_000L)
        assertTrue(progress.writes().isEmpty())
    }
}

/** 统一进度策略的完成标记与展示口径。 */
class PlaybackProgressPolicyTest {

    @Test
    fun `completion marker uses list duration when either source says finished`() {
        assertEquals(
            65_000L,
            PlaybackProgressPolicy.completionMarkerDuration(
                positionMs = 59_000L,
                playerDurationMs = 60_000L,
                playlistDurationMs = 65_000L,
            ),
        )
        // 列表时长更短时，靠近列表末尾也按完成处理，标记写列表口径
        assertEquals(
            52_000L,
            PlaybackProgressPolicy.completionMarkerDuration(
                positionMs = 50_000L,
                playerDurationMs = 60_000L,
                playlistDurationMs = 52_000L,
            ),
        )
    }

    @Test
    fun `completion marker falls back to player duration when list duration is unknown`() {
        assertEquals(
            60_000L,
            PlaybackProgressPolicy.completionMarkerDuration(10_000L, 60_000L, 0L),
        )
    }

    @Test
    fun `display position keeps stored completion marker at player end`() {
        assertEquals(
            65_000L,
            PlaybackProgressPolicy.displayPosition(
                storedProgressMs = 65_000L,
                livePositionMs = 60_000L,
                playerDurationMs = 60_000L,
            ),
        )
        assertEquals(
            12_000L,
            PlaybackProgressPolicy.displayPosition(10_000L, 12_000L, 60_000L),
        )
    }
}

/** 播放失败轮次状态机：别名归一、从中间开始与回绕。 */
class PlaybackErrorTrackerTest {

    @Test
    fun `all failed items exhaust the queue even when player reports raw aliases`() {
        val tracker = PlaybackErrorTracker()
        val items = listOf(
            "content://video/1?token=1",
            "content://video/2",
            "content://video/3",
        )

        tracker.recordFailure("content://video/1")
        val first = tracker.planNext(items, hasNext = true, nextIndex = 1, repeatOne = false)
        assertEquals(1, first.nextIndex)
        assertFalse(first.exhausted)

        tracker.recordFailure("content://video/2?token=2")
        val second = tracker.planNext(items, hasNext = true, nextIndex = 2, repeatOne = false)
        assertEquals(2, second.nextIndex)
        assertFalse(second.exhausted)

        tracker.recordFailure("content://video/3")
        val last = tracker.planNext(items, hasNext = true, nextIndex = 2, repeatOne = false)
        assertEquals(-1, last.nextIndex)
        assertTrue(last.exhausted)
    }

    @Test
    fun `starting in the middle wraps to earlier untried items`() {
        val tracker = PlaybackErrorTracker()
        val items = listOf("1", "2", "3")

        tracker.recordFailure("2")
        tracker.recordFailure("3")
        val decision = tracker.planNext(items, hasNext = false, nextIndex = -1, repeatOne = false)

        assertEquals(0, decision.nextIndex)
        assertFalse(decision.exhausted)
    }

    @Test
    fun `reset clears both attempted items and attempt fallback`() {
        val tracker = PlaybackErrorTracker()
        tracker.recordFailure("1")
        tracker.reset()

        val decision = tracker.planNext(listOf("1"), hasNext = false, nextIndex = -1, repeatOne = false)

        assertEquals(0, decision.nextIndex)
        assertFalse(decision.exhausted)
    }
}

/** 播放协调器的命令转发、致命失败消费与重置闸门（不依赖 Android 服务）。 */
class PlaybackCoordinatorTest {

    private class FakeHost : PlaybackHost {
        var resetErrorRuns = 0
        var dropCalls = 0
        var clearPendingDrops = 0
        var persistCalls = 0
        var clearProgressCalls = 0
        var prepareResetCalls = 0

        override fun resetErrorRun() { resetErrorRuns++ }
        override fun dropProgressForSession(keys: Set<String>) { dropCalls++ }
        override fun clearPendingDropsForSession() { clearPendingDrops++ }
        override fun persistProgressNow() { persistCalls++ }
        override fun clearProgressForReset() { clearProgressCalls++ }
        override fun prepareForLibraryReset() { prepareResetCalls++ }
    }

    @Test
    fun `commands forward to host only while attached`() {
        val coordinator = PlaybackCoordinator()
        val host = FakeHost()

        coordinator.flushCurrentPosition()
        assertEquals(0, host.persistCalls)

        coordinator.attach(host)
        coordinator.flushCurrentPosition()
        coordinator.clearAllPendingDrops()
        coordinator.resetErrorCount()
        assertEquals(1, host.persistCalls)
        assertEquals(1, host.clearPendingDrops)
        assertEquals(1, host.resetErrorRuns)

        coordinator.detach(host)
        coordinator.flushCurrentPosition()
        assertEquals(1, host.persistCalls)
    }

    @Test
    fun `exhausted failure is retained until consumed`() {
        val coordinator = PlaybackCoordinator()
        val event = PlaybackErrorEvent("u", exhausted = true, hasNext = false, errorCode = 1)

        coordinator.onPlaybackError(event)

        assertEquals(event, coordinator.fatalFailures.value)
        coordinator.resetErrorCount()
        assertNull(coordinator.fatalFailures.value)
    }

    @Test
    fun `begin and end reset gate progress and prepare player`() {
        val coordinator = PlaybackCoordinator()
        val host = FakeHost()
        coordinator.attach(host)

        coordinator.beginReset()
        assertTrue(coordinator.isResetting)
        assertEquals(1, host.clearProgressCalls)
        assertEquals(1, host.prepareResetCalls)

        coordinator.endReset()
        assertFalse(coordinator.isResetting)
        assertEquals(2, host.clearProgressCalls)
    }
}
