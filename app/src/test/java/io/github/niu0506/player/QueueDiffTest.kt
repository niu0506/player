package io.github.niu0506.player

import android.net.FakeUri
import android.net.Uri
import androidx.annotation.StringRes
import io.github.niu0506.player.ui.DeletePendingState
import io.github.niu0506.player.ui.DeletionCoordinator
import io.github.niu0506.player.ui.DeletionUi
import io.github.niu0506.player.ui.FileDeletePlatform
import io.github.niu0506.player.ui.FileDeletionController
import io.github.niu0506.player.ui.HintHandle
import io.github.niu0506.player.ui.HintKind
import io.github.niu0506.player.ui.PlaylistEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

/** SHA-256("abc") 的已知向量。 */
internal const val SHA256_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

/** 仅用于比较 URI 的列表条目。 */
internal fun item(uri: String): MediaItemData = MediaItemData(FakeUri(uri), uri)

/** 构造带元数据的列表条目。 */
internal fun item(uri: String, name: String, duration: Long = 0L, folder: String = "") =
    MediaItemData(FakeUri(uri), name, duration, folder)

internal class FakePlaylistEditor(initial: List<MediaItemData>) : PlaylistEditor {
    var items: List<MediaItemData> = initial

    override fun getPlaylist(): List<MediaItemData> = items

    override fun removeItem(uri: Uri): List<MediaItemData> {
        items = items.filterNot { mediaKey(it.uri) == mediaKey(uri) }
        return items
    }

    override fun removeItems(uris: Collection<String>): List<MediaItemData> {
        val keys = uris.mapTo(HashSet()) { mediaKey(it) }
        items = items.filterNot { mediaKey(it.uri) in keys }
        return items
    }

    override fun restoreItem(item: MediaItemData, index: Int): List<MediaItemData> {
        if (indexOfMediaUri(items, item.uri.toString()) >= 0) return items
        val restored = items.toMutableList()
        restored.add(index.coerceIn(0, restored.size), item)
        items = restored
        return items
    }
}

internal class FakeDeletePendingState : DeletePendingState {
    override var pendingFileDeleteUri: Uri? = null

    override var pendingBatchDeleteUris: List<Uri>? = null

    override var pendingBatchDeleteRemainderUris: List<Uri>? = null
}

internal class FakeFileDeletePlatform : FileDeletePlatform {
    val systemDeleteRequests = mutableListOf<List<Uri>>()
    var systemDeleteAccepted = true

    override fun requestSystemDelete(uris: List<Uri>): Boolean {
        systemDeleteRequests += uris
        return systemDeleteAccepted
    }
}

internal data class UndoHintCall(
    val messageRes: Int,
    val arg: Int?,
    val onAction: () -> Unit,
    val onDismissed: () -> Unit,
)

internal data class SnackCall(
    val messageRes: Int,
    val arg: Int?,
    val kind: HintKind,
    val long: Boolean,
)

internal data class BatchConfirmCall(
    val selectedCount: Int,
    val storeCount: Int,
    val externalCount: Int,
)

internal class FakeDeletionUi : DeletionUi {
    val snacks = mutableListOf<SnackCall>()
    val undoHints = mutableListOf<UndoHintCall>()
    val removeFromQueueCalls = mutableListOf<Uri>()
    val batchConfirms = mutableListOf<BatchConfirmCall>()
    var rebuildQueueCalls = 0
    var syncPlaybackUiCalls = 0
    var exitSelectionCalls = 0
    var batchConfirmAction: (() -> Unit)? = null

    override fun syncAdapterPlayingState() = Unit

    override fun renderPlaylist(list: List<MediaItemData>) = Unit

    override fun rebuildQueue() {
        rebuildQueueCalls++
    }

    override fun rebuildQueueAndClearPending() = Unit

    override fun syncPlaybackUi() {
        syncPlaybackUiCalls++
    }

    override fun removeFromQueue(uri: Uri) {
        removeFromQueueCalls += uri
    }

    override fun showUndoHint(
        @StringRes messageRes: Int,
        arg: Int?,
        onAction: () -> Unit,
        onDismissed: () -> Unit,
    ): HintHandle {
        undoHints += UndoHintCall(messageRes, arg, onAction, onDismissed)
        return HintHandle()
    }

    override fun snack(
        @StringRes messageRes: Int,
        arg: Int?,
        kind: HintKind,
        long: Boolean,
    ) {
        snacks += SnackCall(messageRes, arg, kind, long)
    }

    override fun showBatchDeleteConfirm(
        selectedCount: Int,
        storeCount: Int,
        externalCount: Int,
        onConfirm: () -> Unit,
    ) {
        batchConfirms += BatchConfirmCall(selectedCount, storeCount, externalCount)
        batchConfirmAction = onConfirm
    }

    override fun exitSelection() {
        exitSelectionCalls++
    }
}

internal class DeletionTestEnv(items: List<MediaItemData>) {
    val editor = FakePlaylistEditor(items)
    val pending = FakeDeletePendingState()
    val platform = FakeFileDeletePlatform()
    val ui = FakeDeletionUi()
    val droppedProgress = mutableListOf<Set<String>>()
    val discardedUris = mutableListOf<List<Uri>>()
    val coordinator = DeletionCoordinator(
        editor = editor,
        playback = PlaybackCoordinator(deleteProgress = { droppedProgress += it }),
        ui = ui,
        cleaner = { uris, _ -> discardedUris += uris },
        fileDeletionFactory = { callbacks ->
            FileDeletionController(
                pending = pending,
                platform = platform,
                ui = ui,
                callbacks = callbacks,
            )
        },
    )
}
