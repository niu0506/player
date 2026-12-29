// 仓库持久化引擎（数据库生命周期、写代际、串行落盘与失败重试）、KV 键与 Room 数据库定义。
package io.github.niu0506.player.data

import android.content.Context
import android.util.Log
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.time.Duration.Companion.milliseconds

/** 在锁内重试；最终失败回调 [onFinalFailure] 并返回 null。 */
internal suspend fun <T> withOrderedRetry(
    mutex: Mutex,
    maxAttempts: Int,
    retryDelayMs: Long,
    onFinalFailure: (Exception) -> Unit = {},
    block: suspend () -> T
): T? = mutex.withLock {
    repeat(maxAttempts) { attempt ->
        try {
            return@withLock block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (attempt == maxAttempts - 1) {
                onFinalFailure(e)
                return@withLock null
            }
            delay(retryDelayMs.milliseconds)
        }
    }
    null
}

/**
 * 数据层的共享持久化核心。
 *
 * 所有 store 共用同一个数据库句柄、写代际与单线程落盘队列；store 的内存状态由
 * [stateLock] 保护，加载完成后才对外承诺可写。
 */
internal class RepositoryCore(context: Context) {
    private val appContext = context.applicationContext

    /** 单线程 IO 作用域，保证写库按提交顺序串行。 */
    internal val persistScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    internal val stateLock = Any()

    private val writeMutex = Mutex()

    private val writeFailureChannel = Channel<Unit>(Channel.CONFLATED)
    val writeFailures: Flow<Unit> = writeFailureChannel.receiveAsFlow()

    @Volatile
    private var db: PlayerDatabase? = null
    private var loadJob: Deferred<Unit>? = null
    private val loadLock = Any()

    @Volatile
    private var lastLoadAttemptMs = 0L

    @Volatile
    private var resetting = false

    /** 写代际：重置时自增；旧代际的写任务会在提交前被丢弃。 */
    @Volatile
    private var writeGeneration = 0L

    @Volatile
    private var loadSucceeded = false

    private var loadStores: suspend (PlayerDatabase) -> Unit = {}
    private var finishLoadLocked: () -> Unit = {}
    private var clearAllStoresLocked: () -> Unit = {}
    private var clearNonPlaylistStoresLocked: () -> Unit = {}

    internal val isLoaded: Boolean get() = loadSucceeded

    internal val isResetting: Boolean get() = resetting

    /**
     * 绑定各 store 的加载与清理回调；必须在任何加载开始前调用一次。
     *
     * 放在构造之后绑定，避免核心与 store 之间构造顺序上的循环引用。
     */
    fun configure(
        loadStores: suspend (PlayerDatabase) -> Unit,
        finishLoadLocked: () -> Unit,
        clearAllStoresLocked: () -> Unit,
        clearNonPlaylistStoresLocked: () -> Unit,
    ) {
        this.loadStores = loadStores
        this.finishLoadLocked = finishLoadLocked
        this.clearAllStoresLocked = clearAllStoresLocked
        this.clearNonPlaylistStoresLocked = clearNonPlaylistStoresLocked
    }

    fun ensureLoaded() {
        synchronized(loadLock) {
            if (resetting) return
            val running = loadJob?.isCompleted == false
            if (!running && !loadSucceeded) restartLoadLocked()
        }
    }

    suspend fun awaitLoaded(): Boolean {
        ensureLoaded()
        val job = synchronized(loadLock) { loadJob } ?: return false
        val failure = job.awaitOrNull() ?: return true
        Log.e(TAG, "数据库加载失败", failure)
        synchronized(loadLock) {
            if (loadJob === job && !loadSucceeded) {
                synchronized(stateLock) { clearNonPlaylistStoresLocked() }
            }
        }
        return loadSucceeded
    }

    suspend fun resetAllData(): Boolean = withContext(Dispatchers.IO) {
        synchronized(loadLock) {
            resetting = true
            // 推进代际，使在途写任务在提交前放弃
            writeGeneration++
        }
        try {
            // 等当前加载结束再关闭数据库
            synchronized(loadLock) { loadJob }?.join()
            val reset = writeMutex.withLock {
                synchronized(loadLock) {
                    loadJob = null
                    loadSucceeded = false
                    closeDb("关闭数据库失败")
                    synchronized(stateLock) { clearAllStoresLocked() }
                }
                val dbFile = appContext.getDatabasePath(DB_NAME)
                if (!deleteDatabaseFiles(appContext, dbFile)) {
                    Log.e(TAG, "重置失败：数据库文件仍存在")
                    false
                } else {
                    synchronized(loadLock) {
                        lastLoadAttemptMs = 0L
                        restartLoadLocked()
                    }
                    true
                }
            }
            if (!reset) return@withContext false
            val job = synchronized(loadLock) { loadJob } ?: return@withContext false
            job.awaitOrNull() == null && loadSucceeded
        } finally {
            synchronized(loadLock) { resetting = false }
        }
    }

    /** 非重置状态下返回当前写代际；重置期间返回 null。 */
    fun captureWriteGeneration(): Long? = synchronized(loadLock) {
        if (resetting) null else writeGeneration
    }

    fun currentWriteGeneration(): Long = writeGeneration

    fun <T> withStateLock(block: () -> T): T = synchronized(stateLock, block)

    fun dispatchWrite(
        memPart: () -> Unit,
        dbPart: suspend PlayerDatabase.() -> Unit,
        onComplete: (Boolean) -> Unit = {}
    ) {
        // 重置开始后的写入一律丢弃
        val snapshot = synchronized(loadLock) {
            if (resetting) null else loadJob to writeGeneration
        } ?: run {
            Log.w(TAG, "仓库正在重置，丢弃一次写任务")
            onComplete(false)
            return
        }
        val job = snapshot.first
        val generation = snapshot.second
        if (job == null) {
            Log.w(TAG, "仓库尚未初始化，丢弃一次写任务")
            onComplete(false)
            return
        }
        if (loadSucceeded) {
            persistScope.launch {
                if (!applyMemoryPart(generation, memPart)) {
                    Log.w(TAG, "仓库已重置，丢弃一次写任务")
                    onComplete(false)
                    return@launch
                }
                onComplete(persist(dbPart, generation))
            }
        } else {
            persistScope.launch {
                val failure = job.awaitOrNull()
                // 等待期间已重置：本次写入作废
                if (writeGeneration != generation) {
                    Log.w(TAG, "仓库已重置，丢弃一次写任务")
                    onComplete(false)
                    return@launch
                }
                if (failure != null && !reloadAfterFailure(generation)) {
                    Log.e(TAG, "数据库加载失败且重试未成功，本次写入未落盘")
                    onComplete(false)
                    return@launch
                }
                if (!applyMemoryPart(generation, memPart)) {
                    Log.w(TAG, "仓库已重置，丢弃一次写任务")
                    onComplete(false)
                    return@launch
                }
                onComplete(persist(dbPart, generation))
            }
        }
    }

    private fun applyMemoryPart(generation: Long, memPart: () -> Unit): Boolean =
        synchronized(stateLock) {
            if (writeGeneration != generation) {
                false
            } else {
                memPart()
                true
            }
        }

    private suspend fun reloadAfterFailure(generation: Long): Boolean {
        val job = synchronized(loadLock) {
            // 重置期间/重置之后不重新加载，交由 resetAllData 自己启动新库
            if (writeGeneration != generation || resetting) return false
            if (loadSucceeded) return true
            val running = loadJob?.isCompleted == false
            if (!running && nowMs() - lastLoadAttemptMs >= LOAD_RETRY_COOLDOWN_MS) {
                restartLoadLocked()
            }
            loadJob
        } ?: return false
        return job.awaitOrNull() == null
    }

    private fun closeDb(logMessage: String? = null) {
        try {
            db?.close()
        } catch (e: Exception) {
            if (logMessage != null) Log.w(TAG, logMessage, e)
        }
        db = null
    }

    private fun deleteDatabaseFiles(appCtx: Context, dbFile: File): Boolean {
        val deleted = try {
            appCtx.deleteDatabase(DB_NAME)
        } catch (e: Exception) {
            Log.e(TAG, "删除数据库失败", e)
            false
        }
        if (!deleted) {
            for (suffix in DB_SIDECAR_SUFFIXES) {
                File(dbFile.path + suffix).delete()
            }
        }
        return !dbFile.exists()
    }

    /** 重启加载（调用方持有 loadLock）。 */
    private fun restartLoadLocked() {
        loadJob = null
        loadSucceeded = false
        lastLoadAttemptMs = nowMs()
        loadJob = persistScope.async {
            // 关闭旧句柄与写任务排在同一个单并发 scope 上，才能保证不会关掉正在写入的句柄。
            // 调用 restartLoadLocked 的可能是主线程，不能在这里直接 close。
            closeDb()
            openAndLoad()
        }
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000

    /** 写锁内事务落盘；重试保持顺序。 */
    private suspend fun persist(
        block: suspend PlayerDatabase.() -> Unit,
        generation: Long,
    ): Boolean {
        // 等锁前先快速判断，避免为已作废的写任务排队
        if (writeGeneration != generation) return false
        val result = withOrderedRetry(
            mutex = writeMutex,
            maxAttempts = PERSIST_MAX_ATTEMPTS,
            retryDelayMs = PERSIST_RETRY_DELAY_MS,
            onFinalFailure = { e ->
                Log.e(TAG, "数据库写入 $PERSIST_MAX_ATTEMPTS 次失败，本次变更未落盘", e)
                writeFailureChannel.trySend(Unit)
            }
        ) {
            // 拿锁后再次核对代际，避免向重建后的库写旧数据
            if (writeGeneration != generation) return@withOrderedRetry false
            // 锁内读取：句柄的关闭同样排在 persistScope 上（见 restartLoadLocked），
            // 拿锁后读到的句柄不会在本次事务期间被关掉
            val database = db ?: error("数据库尚未初始化")
            database.withTransaction { database.block() }
            true
        }
        return result == true
    }

    private suspend fun openAndLoad() {
        val database = Room.databaseBuilder(appContext, PlayerDatabase::class.java, DB_NAME)
            .addMigrations(PlayerDatabase.MIGRATION_1_2, PlayerDatabase.MIGRATION_2_3)
            .build()
        db = database
        loadStores(database)
        synchronized(stateLock) {
            finishLoadLocked()
            loadSucceeded = true
        }
    }

    /** 等待任务：成功返回 null，普通异常返回，取消异常继续抛出。 */
    private suspend fun Deferred<Unit>.awaitOrNull(): Exception? = try {
        await()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e
    }

    private companion object {
        const val TAG = "PlayerRepository"
        const val DB_NAME = "player.db"
        val DB_SIDECAR_SUFFIXES = arrayOf("", "-wal", "-shm", "-journal")
        const val LOAD_RETRY_COOLDOWN_MS = 30_000L
        const val PERSIST_MAX_ATTEMPTS = 2
        const val PERSIST_RETRY_DELAY_MS = 200L
    }
}

/** 仓库 KV 键：排序模式、上次播放项与缺失记录。 */
internal const val KEY_LAST_ITEM = "lastItem"
internal const val KEY_ORDER_MODE = "playlistOrderMode"
internal const val KEY_MISSING_URIS = "missingUris"

// Room 数据库：实体、DAO、数据库与显式迁移（schema 保存在 app/schemas）。

@Entity(tableName = "playlist")
data class PlaylistItemEntity(
    @PrimaryKey val uri: String,
    val name: String,
    val duration: Long,
    val sortOrder: Int,
    val folder: String = "",
)

@Entity(tableName = "progress")
data class ProgressEntity(
    @PrimaryKey val uri: String,
    val positionMs: Long,
)

@Entity(tableName = "kv")
data class KvEntity(
    @PrimaryKey @ColumnInfo(name = "key") val key: String,
    val value: String?,
)

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlist ORDER BY sortOrder ASC")
    suspend fun getAll(): List<PlaylistItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<PlaylistItemEntity>)

    @Query("DELETE FROM playlist")
    suspend fun clear()

    /** 整体替换：先清空再插入（调用方已开启事务）。 */
    suspend fun replaceAll(items: List<PlaylistItemEntity>) {
        clear()
        insertAll(items)
    }

    /** 批量删除指定 URI；调用方按 SQLite 绑定参数上限分块。 */
    @Query("DELETE FROM playlist WHERE uri IN (:uris)")
    suspend fun deleteAll(uris: Set<String>)
}

@Dao
interface ProgressDao {
    @Query("SELECT * FROM progress")
    suspend fun getAll(): List<ProgressEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ProgressEntity>)

    @Query("DELETE FROM progress WHERE uri IN (:uris)")
    suspend fun deleteAll(uris: Set<String>)

    @Query("DELETE FROM progress")
    suspend fun clear()
}

@Dao
interface KvDao {
    @Query("SELECT value FROM kv WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entry: KvEntity)
}

/** Room 数据库：所有版本变更都必须显式迁移，不能静默清空用户数据。 */
@Database(
    entities = [PlaylistItemEntity::class, ProgressEntity::class, KvEntity::class],
    version = 3,
    exportSchema = true,
)
abstract class PlayerDatabase : RoomDatabase() {
    abstract fun playlistDao(): PlaylistDao
    abstract fun progressDao(): ProgressDao
    abstract fun kvDao(): KvDao

    companion object {
        /** v1→v2：playlist 新增 folder 列。 */
        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playlist ADD COLUMN folder TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * v2→v3：v3 的实体去掉了 folder 列上的 SQL DEFAULT 元数据。
         * 旧 v2 表带 DEFAULT ''，必须重建单表并原样搬运数据，避免 Room
         * 在打开旧库时因为 defaultValue 不一致而拒绝迁移。
         */
        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlist_new` " +
                        "(`uri` TEXT NOT NULL, `name` TEXT NOT NULL, `duration` INTEGER NOT NULL, " +
                        "`sortOrder` INTEGER NOT NULL, `folder` TEXT NOT NULL, PRIMARY KEY(`uri`))"
                )
                db.execSQL(
                    "INSERT INTO `playlist_new` (`uri`, `name`, `duration`, `sortOrder`, `folder`) " +
                        "SELECT `uri`, `name`, `duration`, `sortOrder`, `folder` FROM `playlist`"
                )
                db.execSQL("DROP TABLE `playlist`")
                db.execSQL("ALTER TABLE `playlist_new` RENAME TO `playlist`")
            }
        }
    }
}
