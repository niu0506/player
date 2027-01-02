package io.github.niu0506.player

import android.content.Context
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

// 全新存储 v1：数据库是唯一事实源，表结构按职责拆分，不再保留旧版兼容字段。

@Entity(tableName = "playlist_item")
data class PlaylistItemEntity(
    @PrimaryKey @ColumnInfo(name = "media_key") val mediaKey: String,
    val uri: String,
    val title: String,
    val folder: String,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
)

@Entity(tableName = "playback_progress")
data class PlaybackProgressEntity(
    @PrimaryKey @ColumnInfo(name = "media_key") val mediaKey: String,
    @ColumnInfo(name = "position_ms") val positionMs: Long,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
    val completed: Boolean,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * 应用私有目录中受管副本的登记表。
 *
 * [sizeBytes] / [createdAt] 属于 v1 持久化列：随记录写入，当前业务尚未读取；
 * 保留它们以维持 Room schema 基线（app/schemas/.../1.json），删列需走版本迁移。
 */
@Entity(tableName = "managed_file")
data class ManagedFileEntity(
    @PrimaryKey @ColumnInfo(name = "media_key") val mediaKey: String,
    @ColumnInfo(name = "file_name") val fileName: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(tableName = "missing_record")
data class MissingRecordEntity(
    @PrimaryKey @ColumnInfo(name = "media_key") val mediaKey: String,
    @ColumnInfo(name = "first_missing_at") val firstMissingAt: Long,
    @ColumnInfo(name = "miss_count") val missCount: Int,
)

@Entity(tableName = "app_state")
data class AppStateEntity(
    @PrimaryKey val id: Int = 1,
    @ColumnInfo(name = "last_played_key") val lastPlayedKey: String?,
)

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlist_item")
    suspend fun getAll(): List<PlaylistItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<PlaylistItemEntity>)

    @Query("DELETE FROM playlist_item WHERE media_key IN (:keys)")
    suspend fun deleteByKeys(keys: List<String>)

    @Query("DELETE FROM playlist_item")
    suspend fun clear()
}

@Dao
interface ProgressDao {
    @Query("SELECT * FROM playback_progress")
    suspend fun getAll(): List<PlaybackProgressEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<PlaybackProgressEntity>)

    @Query("DELETE FROM playback_progress WHERE media_key IN (:keys)")
    suspend fun deleteByKeys(keys: List<String>)

    @Query("DELETE FROM playback_progress WHERE updated_at < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long)

    @Query("DELETE FROM playback_progress")
    suspend fun clear()
}

@Dao
interface ManagedFileDao {
    @Query("SELECT * FROM managed_file")
    suspend fun getAll(): List<ManagedFileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ManagedFileEntity>)

    @Query("DELETE FROM managed_file WHERE media_key IN (:keys)")
    suspend fun deleteByKeys(keys: List<String>)

    @Query("DELETE FROM managed_file")
    suspend fun clear()
}

@Dao
interface MissingRecordDao {
    @Query("SELECT * FROM missing_record")
    suspend fun getAll(): List<MissingRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<MissingRecordEntity>)

    @Query("DELETE FROM missing_record")
    suspend fun clear()
}

@Dao
interface AppStateDao {
    @Query("SELECT last_played_key FROM app_state WHERE id = 1")
    suspend fun getLastPlayedKey(): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: AppStateEntity)

    @Query("DELETE FROM app_state")
    suspend fun clear()
}

/** 全新数据库 v1；升级只允许显式迁移，禁止破坏性回退。 */
@Database(
    entities = [
        PlaylistItemEntity::class,
        PlaybackProgressEntity::class,
        ManagedFileEntity::class,
        MissingRecordEntity::class,
        AppStateEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class PlayerDatabase : RoomDatabase() {
    abstract fun playlistDao(): PlaylistDao

    abstract fun progressDao(): ProgressDao

    abstract fun managedFileDao(): ManagedFileDao

    abstract fun missingRecordDao(): MissingRecordDao

    abstract fun appStateDao(): AppStateDao

    companion object {
        private const val NAME = "player_v2.db"

        fun open(context: Context): PlayerDatabase =
            Room.databaseBuilder(context.applicationContext, PlayerDatabase::class.java, NAME).build()
    }
}
