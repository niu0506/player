package io.github.niu0506.player.playback

import android.content.Context
import io.github.niu0506.player.data.ExternalMediaStore
import io.github.niu0506.player.data.PlayerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 本地数据重置的单一事务边界。
 *
 * 调用方只发起一次 [reset]；这里统一完成“停播并禁止旧写入 → 删除并重建数据库 → 恢复落盘”，
 * 关键区不随 Activity 销毁而取消，避免 UI 生命周期把重置切成半截状态。
 */
internal class LibraryResetCoordinator(
    private val playback: PlaybackCoordinator,
    private val repository: PlayerRepository,
) {
    private val resetMutex = Mutex()

    suspend fun reset(context: Context): Boolean = resetMutex.withLock {
        val appContext = context.applicationContext
        withContext(Dispatchers.Main.immediate + NonCancellable) {
            playback.beginReset()
            try {
                val reset = repository.resetAllData()
                if (reset) {
                    // 数据库重置成功后再删副本；删除失败不影响数据重置结果。
                    withContext(Dispatchers.IO) {
                        ExternalMediaStore.deleteAllCopies(appContext)
                        ExternalMediaStore.releaseAllPersistedReadPermissions(appContext)
                    }
                }
                reset
            } finally {
                playback.endReset()
            }
        }
    }
}
