package io.github.niu0506.player

import android.net.FakeUri
import android.os.Build
import io.github.niu0506.player.domain.DeleteStrategy
import io.github.niu0506.player.domain.PendingDeletion
import io.github.niu0506.player.domain.resolveDeleteStrategy
import io.github.niu0506.player.domain.shouldCommitPendingDeletion
import io.github.niu0506.player.model.mediaKey
import io.github.niu0506.player.ui.deletion.DirectDeleteOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 删除与撤销协调：外部条目撤销窗口、连续删除结算与批量混合条目分流。 */
class DeletionCoordinatorTest {

    @Test
    fun `external item removal offers undo and restores the original position`() {
        val env = DeletionTestEnv(
            listOf(
                item("content://provider/1", "第1集.mp4"),
                item("content://provider/2", "第2集.mp4"),
                item("content://provider/3", "第3集.mp4"),
            )
        )

        env.coordinator.requestDeleteItem("content://provider/2")

        assertEquals(
            listOf("content://provider/1", "content://provider/3"),
            env.editor.items.map { it.uri.toString() },
        )
        assertEquals(listOf("content://provider/2"), env.ui.removeFromQueueCalls.map { it.toString() })
        val hint = env.ui.undoHints.single()
        assertEquals(R.string.toast_deleted, hint.messageRes)
        assertNull(hint.arg)

        hint.onAction()

        assertEquals(
            listOf("content://provider/1", "content://provider/2", "content://provider/3"),
            env.editor.items.map { it.uri.toString() },
        )
        assertEquals(1, env.ui.rebuildQueueCalls)
        assertTrue(env.droppedProgress.isEmpty())
        assertTrue(env.discardedUris.isEmpty())
    }

    @Test
    fun `dismissing the undo hint commits progress cleanup and copy cleanup`() {
        val env = DeletionTestEnv(listOf(item("content://provider/1", "第1集.mp4")))

        env.coordinator.requestDeleteItem("content://provider/1")
        env.ui.undoHints.single().onDismissed()

        assertEquals(listOf(setOf("content://provider/1")), env.droppedProgress)
        assertEquals(listOf("content://provider/1"), env.discardedUris.single().map { it.toString() })
    }

    @Test
    fun `late dismiss callback after undo does not clean up progress or copies`() {
        val env = DeletionTestEnv(listOf(item("content://provider/1", "第1集.mp4")))

        env.coordinator.requestDeleteItem("content://provider/1")
        val hint = env.ui.undoHints.single()
        hint.onAction()
        hint.onDismissed()

        assertEquals(listOf("content://provider/1"), env.editor.items.map { it.uri.toString() })
        assertTrue(env.droppedProgress.isEmpty())
        assertTrue(env.discardedUris.isEmpty())
    }

    @Test
    fun `a second deletion settles the first before opening its own undo window`() {
        val env = DeletionTestEnv(
            listOf(item("content://provider/1", "第1集.mp4"), item("content://provider/2", "第2集.mp4"))
        )

        env.coordinator.requestDeleteItem("content://provider/1")
        env.coordinator.requestDeleteItem("content://provider/2")

        assertEquals(listOf(setOf("content://provider/1")), env.droppedProgress)
        assertEquals(2, env.ui.undoHints.size)

        env.ui.undoHints.last().onAction()
        assertEquals(listOf("content://provider/2"), env.editor.items.map { it.uri.toString() })
    }

    @Test
    fun `mixed selection removes external items first and deletes device files through the system`() {
        val env = DeletionTestEnv(
            listOf(
                item("content://provider/a.mp4", "a.mp4"),
                item("content://media/external/video/media/1", "v1.mp4"),
                item("content://media/external/video/media/2", "v2.mp4"),
            )
        )
        env.coordinator.deleteSelectedItems(env.editor.items.map { mediaKey(it.uri).value })

        assertEquals(
            BatchConfirmCall(selectedCount = 3, storeCount = 2, externalCount = 1),
            env.ui.batchConfirms.single(),
        )
        assertTrue(env.platform.systemDeleteRequests.isEmpty())

        env.ui.batchConfirmAction!!()

        assertEquals(1, env.ui.exitSelectionCalls)
        assertEquals(
            listOf("content://media/external/video/media/1", "content://media/external/video/media/2"),
            env.editor.items.map { it.uri.toString() },
        )
        assertEquals(
            listOf(listOf("content://media/external/video/media/1", "content://media/external/video/media/2")),
            env.platform.systemDeleteRequests.map { batch -> batch.map { it.toString() } },
        )
        assertEquals(R.string.selection_removed_external, env.ui.undoHints.single().messageRes)
        assertEquals(1, env.ui.undoHints.single().arg)

        env.coordinator.fileDeletion.onSystemDeleteResult(true)

        assertTrue(env.editor.items.isEmpty())
        assertEquals(R.string.selection_deleted, env.ui.snacks.last().messageRes)
        assertEquals(2, env.ui.snacks.last().arg)
    }

    @Test
    fun `media store deletion asks for confirmation then delegates to the system`() {
        val uriString = "content://media/external/video/media/7"
        val env = DeletionTestEnv(listOf(item(uriString, "视频7.mp4")))

        env.coordinator.requestDeleteItem(uriString)

        assertEquals(uriString, env.ui.deleteConfirmItem?.uri.toString())
        assertTrue(env.platform.systemDeleteRequests.isEmpty())

        env.ui.deleteConfirmAction!!()

        assertEquals(
            listOf(listOf(uriString)),
            env.platform.systemDeleteRequests.map { batch -> batch.map { it.toString() } },
        )
        assertEquals(FakeUri(uriString), env.pending.pendingFileDeleteUri)

        env.coordinator.fileDeletion.onSystemDeleteResult(true)

        assertTrue(env.editor.items.isEmpty())
        assertTrue(env.ui.undoHints.isEmpty())
        assertEquals(R.string.toast_deleted, env.ui.snacks.last().messageRes)
    }

    @Test
    fun `settling pending undo on stop keeps the removal and cleans progress`() {
        val env = DeletionTestEnv(listOf(item("content://provider/1", "第1集.mp4")))
        env.coordinator.requestDeleteItem("content://provider/1")

        env.coordinator.settlePending()

        assertTrue(env.editor.items.isEmpty())
        assertEquals(listOf(setOf("content://provider/1")), env.droppedProgress)
        assertEquals(listOf("content://provider/1"), env.discardedUris.single().map { it.toString() })
    }

    @Test
    fun `reset discards pending undo and clears pending delete state`() {
        val env = DeletionTestEnv(listOf(item("content://provider/1", "第1集.mp4")))
        env.pending.pendingFileDeleteUri = FakeUri("content://media/external/video/media/1")
        env.coordinator.requestDeleteItem("content://provider/1")

        env.coordinator.reset()

        assertNull(env.pending.pendingFileDeleteUri)
        env.ui.undoHints.single().onDismissed()
        assertTrue(env.droppedProgress.isEmpty())
        assertTrue(env.discardedUris.isEmpty())
    }

    @Test
    fun `undoing an external batch restores every item in the original order`() {
        val env = DeletionTestEnv(
            listOf(
                item("content://provider/1", "第1集.mp4"),
                item("content://provider/2", "第2集.mp4"),
                item("content://provider/3", "第3集.mp4"),
            )
        )
        env.coordinator.deleteSelectedItems(listOf("content://provider/1", "content://provider/3"))
        env.ui.batchConfirmAction!!()

        assertEquals(listOf("content://provider/2"), env.editor.items.map { it.uri.toString() })
        assertEquals(2, env.ui.undoHints.single().arg)

        env.ui.undoHints.single().onAction()

        assertEquals(
            listOf("content://provider/1", "content://provider/2", "content://provider/3"),
            env.editor.items.map { it.uri.toString() },
        )
        assertEquals(1, env.ui.syncPlaybackUiCalls)
        assertTrue(env.droppedProgress.isEmpty())
    }
}

/** 文件删除调度：系统版本分流、可恢复授权、旧版写权限与批量分片。 */
class FileDeletionControllerTest {

    @Test
    fun `system delete approval removes the item for api 30`() {
        val uriString = "content://media/external/video/media/1"
        val env = DeletionTestEnv(listOf(item(uriString, "视频1.mp4")), sdkInt = Build.VERSION_CODES.R)

        env.coordinator.fileDeletion.deleteFile(FakeUri(uriString))

        assertEquals(FakeUri(uriString), env.pending.pendingFileDeleteUri)
        assertEquals(1, env.platform.systemDeleteRequests.size)

        env.coordinator.fileDeletion.onSystemDeleteResult(true)

        assertTrue(env.editor.items.isEmpty())
        assertNull(env.pending.pendingFileDeleteUri)
        assertEquals(R.string.toast_deleted, env.ui.snacks.last().messageRes)
    }

    @Test
    fun `system delete cancellation keeps the item and reports it`() {
        val uriString = "content://media/external/video/media/2"
        val env = DeletionTestEnv(listOf(item(uriString, "视频2.mp4")), sdkInt = Build.VERSION_CODES.R)

        env.coordinator.fileDeletion.deleteFile(FakeUri(uriString))
        env.coordinator.fileDeletion.onSystemDeleteResult(false)

        assertEquals(1, env.editor.items.size)
        assertNull(env.pending.pendingFileDeleteUri)
        assertEquals(R.string.delete_file_cancelled, env.ui.snacks.last().messageRes)
    }

    @Test
    fun `system delete request failure reports an error and clears pending state`() {
        val uriString = "content://media/external/video/media/3"
        val env = DeletionTestEnv(listOf(item(uriString, "视频3.mp4")), sdkInt = Build.VERSION_CODES.R)
        env.platform.systemDeleteAccepted = false

        env.coordinator.fileDeletion.deleteFile(FakeUri(uriString))

        assertEquals(1, env.editor.items.size)
        assertNull(env.pending.pendingFileDeleteUri)
        assertEquals(R.string.delete_file_failed, env.ui.snacks.last().messageRes)
    }

    @Test
    fun `api 29 direct delete removes the item without a system dialog`() {
        val uriString = "content://media/external/video/media/4"
        val env = DeletionTestEnv(listOf(item(uriString, "视频4.mp4")), sdkInt = Build.VERSION_CODES.Q)

        env.coordinator.fileDeletion.deleteFile(FakeUri(uriString))

        assertEquals(1, env.platform.directDeleteCalls)
        assertTrue(env.platform.systemDeleteRequests.isEmpty())
        assertTrue(env.editor.items.isEmpty())
        assertEquals(R.string.toast_deleted, env.ui.snacks.last().messageRes)
    }

    @Test
    fun `api 29 recoverable error asks for consent then retries without consent`() {
        val uriString = "content://media/external/video/media/5"
        val env = DeletionTestEnv(listOf(item(uriString, "视频5.mp4")), sdkInt = Build.VERSION_CODES.Q)
        env.platform.directDelete = { _, _ -> DirectDeleteOutcome.NeedsConsent("token") }

        env.coordinator.fileDeletion.deleteFile(FakeUri(uriString))

        assertEquals(listOf<Any>("token"), env.platform.consentTokens)
        assertEquals(FakeUri(uriString), env.pending.pendingFileDeleteUri)

        env.platform.directDelete = { _, allowConsent ->
            if (allowConsent) error("授权后不应再请求确认")
            DirectDeleteOutcome.Deleted
        }
        env.coordinator.fileDeletion.onSystemDeleteResult(true)

        assertTrue(env.editor.items.isEmpty())
        assertEquals(2, env.platform.directDeleteCalls)
        assertEquals(R.string.toast_deleted, env.ui.snacks.last().messageRes)
    }

    @Test
    fun `direct delete failure keeps the item and reports an error`() {
        val uriString = "content://media/external/video/media/6"
        val env = DeletionTestEnv(listOf(item(uriString, "视频6.mp4")), sdkInt = Build.VERSION_CODES.Q)
        env.platform.directDelete = { _, _ -> DirectDeleteOutcome.Failed }

        env.coordinator.fileDeletion.deleteFile(FakeUri(uriString))

        assertEquals(1, env.editor.items.size)
        assertEquals(R.string.delete_file_failed, env.ui.snacks.last().messageRes)
    }

    @Test
    fun `api 28 asks for write permission and stops the batch when denied`() {
        val first = "content://media/external/video/media/11"
        val second = "content://media/external/video/media/12"
        val env = DeletionTestEnv(
            listOf(item(first, "视频11.mp4"), item(second, "视频12.mp4")),
            sdkInt = Build.VERSION_CODES.P,
        )

        env.coordinator.fileDeletion.deleteFiles(listOf(FakeUri(first), FakeUri(second)))
        assertEquals(1, env.platform.writePermissionRequests)
        assertEquals(FakeUri(first), env.pending.pendingFileDeleteUri)

        env.coordinator.fileDeletion.onWritePermissionResult(false)

        assertEquals(R.string.delete_file_permission_denied, env.ui.snacks.last().messageRes)
        assertEquals(1, env.ui.snacks.size)
        assertEquals(0, env.platform.directDeleteCalls)
        assertNull(env.pending.pendingFileDeleteUri)
        assertEquals(2, env.editor.items.size)
    }

    @Test
    fun `api 28 continues the queued batch after write permission is granted`() {
        val first = "content://media/external/video/media/21"
        val second = "content://media/external/video/media/22"
        val env = DeletionTestEnv(
            listOf(item(first, "视频21.mp4"), item(second, "视频22.mp4")),
            sdkInt = Build.VERSION_CODES.P,
        )

        env.coordinator.fileDeletion.deleteFiles(listOf(FakeUri(first), FakeUri(second)))
        env.coordinator.fileDeletion.onWritePermissionResult(true)

        assertEquals(2, env.platform.writePermissionRequests)
        assertEquals(FakeUri(second), env.pending.pendingFileDeleteUri)
        assertEquals(1, env.editor.items.size)

        env.coordinator.fileDeletion.onWritePermissionResult(true)

        assertTrue(env.editor.items.isEmpty())
        assertEquals(2, env.platform.directDeleteCalls)
    }

    @Test
    fun `system batch delete splits large selections into chunks of 200`() {
        val uris = (0 until 201).map { FakeUri("content://media/external/video/media/$it") }
        val env = DeletionTestEnv(emptyList(), sdkInt = Build.VERSION_CODES.R)

        env.coordinator.fileDeletion.deleteFiles(uris)

        assertEquals(listOf(200), env.platform.systemDeleteRequests.map { it.size })
        assertEquals(200, env.pending.pendingBatchDeleteUris?.size)
        assertEquals(1, env.pending.pendingBatchDeleteRemainderUris?.size)

        env.coordinator.fileDeletion.onSystemDeleteResult(true)

        assertEquals(listOf(200, 1), env.platform.systemDeleteRequests.map { it.size })
        assertEquals(1, env.pending.pendingBatchDeleteUris?.size)
        assertNull(env.pending.pendingBatchDeleteRemainderUris)
    }

    @Test
    fun `cancelling the first batch drops the remaining batches`() {
        val uris = (0 until 201).map { FakeUri("content://media/external/video/media/$it") }
        val env = DeletionTestEnv(emptyList(), sdkInt = Build.VERSION_CODES.R)

        env.coordinator.fileDeletion.deleteFiles(uris)
        env.coordinator.fileDeletion.onSystemDeleteResult(false)

        assertNull(env.pending.pendingBatchDeleteRemainderUris)
        assertEquals(1, env.platform.systemDeleteRequests.size)
        assertEquals(R.string.delete_file_cancelled, env.ui.snacks.last().messageRes)
    }

    @Test
    fun `batch state restored from pending storage resumes the delete flow`() {
        val uriString = "content://media/external/video/media/31"
        val env = DeletionTestEnv(listOf(item(uriString, "视频31.mp4")), sdkInt = Build.VERSION_CODES.R)
        env.pending.pendingBatchDeleteUris = listOf(FakeUri(uriString))

        env.coordinator.fileDeletion.onSystemDeleteResult(true)

        assertTrue(env.editor.items.isEmpty())
        assertNull(env.pending.pendingBatchDeleteUris)
        assertEquals(R.string.selection_deleted, env.ui.snacks.last().messageRes)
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
