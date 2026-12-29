package io.github.niu0506.player

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.niu0506.player.data.PlayerDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Room 显式迁移回归：v1→v2、v2→v3 以及 v1→v3 全链路都必须保留数据并通过 schema 校验。
 *
 * schema JSON 由 `androidTest` assets 提供（见 app/build.gradle.kts 的 sourceSets 配置）。
 */
@RunWith(AndroidJUnit4::class)
class PlayerDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PlayerDatabase::class.java,
    )

    @Test
    fun migrate1To2_addsFolderColumnWithEmptyDefault() {
        helper.createDatabase(TEST_DB, 1).apply {
            execSQL(
                "INSERT INTO playlist (uri, name, duration, sortOrder) " +
                    "VALUES ('$URI_A', 'a.mp4', 70000, 0)"
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(TEST_DB, 2, true, PlayerDatabase.MIGRATION_1_2)
        db.query("SELECT name, folder FROM playlist").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("a.mp4", cursor.getString(0))
            assertEquals("", cursor.getString(1))
        }
        db.close()
    }

    @Test
    fun migrate1To3_preservesPlaylistProgressAndKv() {
        helper.createDatabase(TEST_DB, 1).apply {
            execSQL(
                "INSERT INTO playlist (uri, name, duration, sortOrder) " +
                    "VALUES ('$URI_A', 'sample.mp4', 60000, 0)"
            )
            execSQL("INSERT INTO progress (uri, positionMs) VALUES ('$URI_A', 12000)")
            execSQL("INSERT INTO kv (`key`, value) VALUES ('order_mode', 'manual')")
            close()
        }

        val db = helper.runMigrationsAndValidate(
            TEST_DB,
            3,
            true,
            PlayerDatabase.MIGRATION_1_2,
            PlayerDatabase.MIGRATION_2_3,
        )
        db.query("SELECT name, folder FROM playlist").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("sample.mp4", cursor.getString(0))
            assertEquals("", cursor.getString(1))
        }
        db.query("SELECT positionMs FROM progress").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(12000L, cursor.getLong(0))
        }
        db.query("SELECT value FROM kv WHERE `key` = 'order_mode'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("manual", cursor.getString(0))
        }
        db.close()
    }

    @Test
    fun migrate2To3_rebuildsPlaylistAndKeepsFolderAndOrder() {
        helper.createDatabase(TEST_DB, 2).apply {
            execSQL(
                "INSERT INTO playlist (uri, name, duration, sortOrder, folder) " +
                    "VALUES ('$URI_A', 'a.mp4', 70000, 0, 'Movies')"
            )
            execSQL(
                "INSERT INTO playlist (uri, name, duration, sortOrder, folder) " +
                    "VALUES ('$URI_B', 'b.mp4', 80000, 1, '')"
            )
            execSQL("INSERT INTO progress (uri, positionMs) VALUES ('$URI_A', 35000)")
            execSQL("INSERT INTO kv (`key`, value) VALUES ('last_item', '$URI_A')")
            close()
        }

        val db = helper.runMigrationsAndValidate(TEST_DB, 3, true, PlayerDatabase.MIGRATION_2_3)
        db.query(
            "SELECT uri, name, duration, sortOrder, folder FROM playlist ORDER BY sortOrder ASC"
        ).use { cursor ->
            assertEquals(2, cursor.count)
            assertTrue(cursor.moveToFirst())
            assertEquals(URI_A, cursor.getString(0))
            assertEquals("a.mp4", cursor.getString(1))
            assertEquals(70000L, cursor.getLong(2))
            assertEquals(0, cursor.getInt(3))
            assertEquals("Movies", cursor.getString(4))
            assertTrue(cursor.moveToNext())
            assertEquals(URI_B, cursor.getString(0))
            assertEquals("b.mp4", cursor.getString(1))
            assertEquals(1, cursor.getInt(3))
            assertEquals("", cursor.getString(4))
        }
        db.query("SELECT positionMs FROM progress").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(35000L, cursor.getLong(0))
        }
        db.query("SELECT value FROM kv WHERE `key` = 'last_item'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(URI_A, cursor.getString(0))
        }
        db.close()
    }

    private companion object {
        const val TEST_DB = "migration-test.db"
        const val URI_A = "content://media/external/video/media/1"
        const val URI_B = "content://media/external/audio/media/2"
    }
}
