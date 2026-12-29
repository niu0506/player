package io.github.niu0506.player

import android.net.FakeUri
import androidx.recyclerview.widget.RecyclerView
import io.github.niu0506.player.data.ScanReconcileResult
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.ui.library.LibraryAdapter
import io.github.niu0506.player.ui.library.LibraryEntry
import io.github.niu0506.player.ui.library.ScanCommands
import io.github.niu0506.player.ui.library.ScanFeedbackController
import io.github.niu0506.player.ui.library.ScanHost
import io.github.niu0506.player.ui.library.ScanUi
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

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
        list.forEachIndexed { index, item ->
            adapter.entries.add(LibraryEntry.Media(item, index + 1))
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

/** 扫描反馈编排：权限闸门、扫描中界面、终态提示与退后台复原。 */
class ScanFeedbackControllerTest {

    private class FakeScanCommands : ScanCommands {
        val started = mutableListOf<Boolean>()
        var cancelCount = 0

        override fun startScan(silent: Boolean): Job {
            started += silent
            return Job()
        }

        override fun cancelScans() {
            cancelCount++
        }
    }

    private class FakeScanUi : ScanUi {
        val scanning = mutableListOf<Pair<Boolean, Boolean>>()
        var flashCount = 0
        val silentAddedNotices = mutableListOf<Int>()
        val manualResultNotices = mutableListOf<Pair<Int, Int>>()
        var failureBannerCount = 0
        var failureRetry: (() -> Unit)? = null
        var refreshCount = 0

        override fun setScanning(active: Boolean, manual: Boolean) {
            scanning += active to manual
        }

        override fun flashScanButtonNoChange() {
            flashCount++
        }

        override fun showSilentAddedNotice(count: Int) {
            silentAddedNotices += count
        }

        override fun showManualResultNotice(removedCount: Int, addedCount: Int) {
            manualResultNotices += removedCount to addedCount
        }

        override fun showFailureBanner(onRetry: () -> Unit) {
            failureBannerCount++
            failureRetry = onRetry
        }

        override fun refreshLibraryChrome() {
            refreshCount++
        }
    }

    private class FakeScanHost : ScanHost {
        val replaced = mutableListOf<List<MediaItemData>>()
        var rebuildCount = 0
        var syncAdapterCount = 0

        override fun replacePlaylist(list: List<MediaItemData>) {
            replaced += list
        }

        override fun rebuildQueue() {
            rebuildCount++
        }

        override fun syncAdapterPlayingState() {
            syncAdapterCount++
        }
    }

    private class Env(hasPermission: Boolean = true) {
        var permission = hasPermission
        val commands = FakeScanCommands()
        val ui = FakeScanUi()
        val host = FakeScanHost()
        var permissionRequests = 0
        val controller = ScanFeedbackController(
            commands = commands,
            ui = ui,
            hasStoragePermission = { permission },
            requestPermission = { permissionRequests++ },
            host = host,
        )
    }

    private fun finished(
        playlist: List<MediaItemData> = emptyList(),
        added: Int = 0,
        removed: Int = 0,
        silent: Boolean,
        changed: Boolean,
    ) = ScanOutcome.Finished(
        result = ScanReconcileResult(playlist, added, removed),
        silent = silent,
        changed = changed,
    )

    @Test
    fun `manual scan enters scanning state and disables the button`() {
        val env = Env()

        env.controller.onScanTapped(silent = false)

        assertEquals(listOf(true to true), env.ui.scanning)
        assertEquals(listOf(false), env.commands.started)
    }

    @Test
    fun `silent scan keeps the button label and only shows progress conditionally`() {
        val env = Env()

        env.controller.onScanTapped(silent = true)

        assertEquals(listOf(true to false), env.ui.scanning)
        assertEquals(listOf(true), env.commands.started)
    }

    @Test
    fun `missing permission never enters scanning state`() {
        val env = Env(hasPermission = false)

        env.controller.onScanTapped(silent = false)

        assertEquals(listOf(false to false), env.ui.scanning)
        assertEquals(listOf(false), env.commands.started)
        assertEquals(0, env.ui.refreshCount)
    }

    @Test
    fun `manual scan with no change flashes the button instead of a notice`() {
        val env = Env()

        env.controller.onOutcome(finished(silent = false, changed = false))

        assertEquals(1, env.ui.flashCount)
        assertTrue(env.ui.manualResultNotices.isEmpty())
        assertTrue(env.ui.silentAddedNotices.isEmpty())
        assertTrue(env.host.replaced.isEmpty())
        assertEquals(1, env.ui.refreshCount)
    }

    @Test
    fun `silent scan with no change does not flash the button`() {
        val env = Env()

        env.controller.onOutcome(finished(silent = true, changed = false))

        assertEquals(0, env.ui.flashCount)
        assertTrue(env.ui.manualResultNotices.isEmpty())
        assertEquals(1, env.ui.refreshCount)
    }

    @Test
    fun `silent scan with newly added items shows the compact notice and replaces the playlist`() {
        val env = Env()
        val playlist = listOf(item("content://video/1", "第1集.mp4"))

        env.controller.onOutcome(
            finished(playlist = playlist, added = 2, silent = true, changed = true)
        )

        assertEquals(listOf(2), env.ui.silentAddedNotices)
        assertTrue(env.ui.manualResultNotices.isEmpty())
        assertEquals(listOf(playlist), env.host.replaced)
        assertEquals(1, env.host.rebuildCount)
        assertEquals(0, env.host.syncAdapterCount)
        assertEquals(1, env.ui.refreshCount)
    }

    @Test
    fun `manual scan merges removed and added counts into one notice`() {
        val env = Env()
        val playlist = listOf(item("content://video/1", "第1集.mp4"))

        env.controller.onOutcome(
            finished(playlist = playlist, added = 3, removed = 1, silent = false, changed = true)
        )

        assertEquals(listOf(1 to 3), env.ui.manualResultNotices)
        assertTrue(env.ui.silentAddedNotices.isEmpty())
        assertEquals(1, env.host.syncAdapterCount)
        assertEquals(listOf(playlist), env.host.replaced)
        assertEquals(1, env.host.rebuildCount)
        assertEquals(1, env.ui.refreshCount)
    }

    @Test
    fun `manual scan with only removals still syncs the adapter playing state`() {
        val env = Env()

        env.controller.onOutcome(
            finished(playlist = emptyList(), removed = 1, silent = false, changed = true)
        )

        assertEquals(1, env.host.syncAdapterCount)
        assertEquals(listOf(1 to 0), env.ui.manualResultNotices)
    }

    @Test
    fun `silent scan failure does not show a banner`() {
        val env = Env()

        env.controller.onOutcome(ScanOutcome.Failed(silent = true))

        assertEquals(0, env.ui.failureBannerCount)
        assertTrue(env.ui.scanning.last() == (false to false))
    }

    @Test
    fun `manual scan failure shows a retry banner that restarts a manual scan`() {
        val env = Env()

        env.controller.onOutcome(ScanOutcome.Failed(silent = false))

        assertEquals(1, env.ui.failureBannerCount)
        env.ui.failureRetry!!()
        assertEquals(listOf(false), env.commands.started)
        assertEquals(0, env.permissionRequests)
    }

    @Test
    fun `retry banner action requests permission when storage access is missing`() {
        val env = Env()
        env.controller.onOutcome(ScanOutcome.Failed(silent = false))
        env.permission = false

        env.ui.failureRetry!!()

        assertEquals(1, env.permissionRequests)
        assertTrue(env.commands.started.isEmpty())
    }

    @Test
    fun `stopping restores the scan button and cancelling delegates to the coordinator`() {
        val env = Env()

        env.controller.onStopped()
        env.controller.cancelScans()

        assertEquals(listOf(false to false), env.ui.scanning)
        assertEquals(1, env.commands.cancelCount)
    }
}
