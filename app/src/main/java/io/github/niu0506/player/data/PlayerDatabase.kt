// Room 数据库：实体、DAO、数据库与显式迁移（schema 保存在 app/schemas）。
package io.github.niu0506.player.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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
