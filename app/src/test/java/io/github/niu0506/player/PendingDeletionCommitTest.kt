package io.github.niu0506.player

import io.github.niu0506.player.domain.PendingDeletion
import io.github.niu0506.player.domain.shouldCommitPendingDeletion
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
