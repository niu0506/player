package io.github.niu0506.player

import android.net.FakeUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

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
    fun `media store deletion goes straight to the system confirmation`() {
        val uriString = "content://media/external/video/media/7"
        val env = DeletionTestEnv(listOf(item(uriString, "视频7.mp4")))

        env.coordinator.requestDeleteItem(uriString)

        assertEquals(
            listOf(listOf(uriString)),
            env.platform.systemDeleteRequests.map { batch -> batch.map { it.toString() } },
        )
        assertEquals(FakeUri(uriString), env.pending.pendingFileDeleteUri)
        assertEquals(1, env.editor.items.size)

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

/** 文件删除调度：系统删除确认、取消与批量分片。 */
class FileDeletionControllerTest {

    @Test
    fun `system delete approval removes the item`() {
        val uriString = "content://media/external/video/media/1"
        val env = DeletionTestEnv(listOf(item(uriString, "视频1.mp4")))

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
        val env = DeletionTestEnv(listOf(item(uriString, "视频2.mp4")))

        env.coordinator.fileDeletion.deleteFile(FakeUri(uriString))
        env.coordinator.fileDeletion.onSystemDeleteResult(false)

        assertEquals(1, env.editor.items.size)
        assertNull(env.pending.pendingFileDeleteUri)
        assertEquals(R.string.delete_file_cancelled, env.ui.snacks.last().messageRes)
    }

    @Test
    fun `system delete request failure reports an error and clears pending state`() {
        val uriString = "content://media/external/video/media/3"
        val env = DeletionTestEnv(listOf(item(uriString, "视频3.mp4")))
        env.platform.systemDeleteAccepted = false

        env.coordinator.fileDeletion.deleteFile(FakeUri(uriString))

        assertEquals(1, env.editor.items.size)
        assertNull(env.pending.pendingFileDeleteUri)
        assertEquals(R.string.delete_file_failed, env.ui.snacks.last().messageRes)
    }

    @Test
    fun `system batch delete splits large selections into chunks of 200`() {
        val uris = (0 until 201).map { FakeUri("content://media/external/video/media/$it") }
        val env = DeletionTestEnv(emptyList())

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
        val env = DeletionTestEnv(emptyList())

        env.coordinator.fileDeletion.deleteFiles(uris)
        env.coordinator.fileDeletion.onSystemDeleteResult(false)

        assertNull(env.pending.pendingBatchDeleteRemainderUris)
        assertEquals(1, env.platform.systemDeleteRequests.size)
        assertEquals(R.string.delete_file_cancelled, env.ui.snacks.last().messageRes)
    }

    @Test
    fun `batch state restored from pending storage resumes the delete flow`() {
        val uriString = "content://media/external/video/media/31"
        val env = DeletionTestEnv(listOf(item(uriString, "视频31.mp4")))
        env.pending.pendingBatchDeleteUris = listOf(FakeUri(uriString))

        env.coordinator.fileDeletion.onSystemDeleteResult(true)

        assertTrue(env.editor.items.isEmpty())
        assertNull(env.pending.pendingBatchDeleteUris)
        assertEquals(R.string.selection_deleted, env.ui.snacks.last().messageRes)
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

/**
 * 备份 / 换机规则一致性：两份 XML 的排除项必须同步。
 *
 * 数据库、外部副本、待删除队列与更新下载登记都只属于当前安装；新增可重建数据时
 * 如果只改了一边，这里会失败，提醒把 backup_rules.xml 与 data_extraction_rules.xml 一起更新。
 */
class BackupRulesTest {

    private val xmlDir = File("src/main/res/xml")

    private val expectedExcludes = setOf(
        "database/player.db",
        "database/player.db-wal",
        "database/player.db-shm",
        "file/external_media/",
        "file/pending_deletes/",
        "sharedpref/update_download.xml",
    )

    private fun parse(name: String): Element =
        DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(File(xmlDir, name))
            .documentElement

    private fun childElement(root: Element, tag: String): Element =
        root.getElementsByTagName(tag).item(0) as Element

    private fun excludes(root: Element, scopeTag: String? = null): Set<String> {
        val scope = if (scopeTag == null) root else childElement(root, scopeTag)
        val nodes = scope.getElementsByTagName("exclude")
        val result = mutableSetOf<String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as Element
            result += "${element.getAttribute("domain")}/${element.getAttribute("path")}"
        }
        return result
    }

    @Test
    fun `legacy full backup excludes the same set as cloud and device transfer`() {
        assertEquals(expectedExcludes, excludes(parse(BACKUP_RULES)))
    }

    @Test
    fun `cloud backup and device transfer exclude the same set`() {
        val root = parse(DATA_EXTRACTION_RULES)

        assertEquals(expectedExcludes, excludes(root, "cloud-backup"))
        assertEquals(expectedExcludes, excludes(root, "device-transfer"))
    }

    @Test
    fun `cloud backup requires encryption capabilities`() {
        val root = parse(DATA_EXTRACTION_RULES)
        val cloud = childElement(root, "cloud-backup")

        assertEquals("true", cloud.getAttribute("disableIfNoEncryptionCapabilities"))
    }

    @Test
    fun `only the update download prefs are excluded from shared prefs`() {
        val excludedSharedPrefs = excludes(parse(BACKUP_RULES))
            .filter { it.startsWith("sharedpref/") }
            .map { it.removePrefix("sharedpref/") }
            .toSet()

        assertEquals(setOf("update_download.xml"), excludedSharedPrefs)
        // 主题与亮度偏好是用户设置，应继续参与备份
        assertFalse(excludedSharedPrefs.contains("appearance.xml"))
        assertFalse(excludedSharedPrefs.contains("gesture_settings.xml"))
    }

    private companion object {
        const val BACKUP_RULES = "backup_rules.xml"
        const val DATA_EXTRACTION_RULES = "data_extraction_rules.xml"
    }
}
