package com.openminis.app.data.db

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Contract test for the additive Lab & Bots 12→13 migration. */
@RunWith(AndroidJUnit4::class)
class LabBotsMigrationTest {
    private lateinit var file: File
    private lateinit var db: SQLiteDatabase

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        file = File(context.cacheDir, "lab-bots-migration-test.db")
        file.delete()
        db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.execSQL(
            """
            CREATE TABLE sessions (
                id TEXT NOT NULL PRIMARY KEY,
                title TEXT,
                model_id TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                model_binding TEXT,
                source TEXT,
                memory_enabled INTEGER NOT NULL DEFAULT 1,
                pinned_at INTEGER,
                edit_count INTEGER NOT NULL DEFAULT 0,
                folder_id TEXT
            )
            """.trimIndent(),
        )
        db.execSQL("INSERT INTO sessions(id, title, created_at, updated_at) VALUES ('public', 'Public', 1, 1)")
        db.version = 12
    }

    @After
    fun tearDown() {
        db.close()
        file.delete()
    }

    @Test
    fun upgrade12To13_addsBotSchemaAndPreservesPublicSession() {
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(
                InstrumentationRegistry.getInstrumentation().targetContext,
            ).name(file.absolutePath).callback(
                object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(12) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            ).build(),
        )
        try {
            val supportDb = helper.writableDatabase
            AppDatabase.MIGRATION_12_13.migrate(supportDb)
            db.rawQuery("SELECT COUNT(*) FROM sessions WHERE id='public' AND bot_id IS NULL", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
            db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND name='bots'",
                null,
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("bots", cursor.getString(0))
            }
            db.execSQL(
                "INSERT INTO bots(id, name, icon_key, description, system_prompt, model_entry_id, provider_instance_id, created_at, updated_at) " +
                    "VALUES ('b1', 'Bot', 'smart_toy', '', 'Be helpful', 'm1', 'p1', 1, 1)",
            )
            db.execSQL(
                "UPDATE sessions SET bot_id='b1', bot_system_prompt_snapshot='Be helpful', bot_config_version=1 WHERE id='public'",
            )
            db.rawQuery("SELECT bot_id, bot_system_prompt_snapshot FROM sessions WHERE id='public'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("b1", cursor.getString(0))
                assertEquals("Be helpful", cursor.getString(1))
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun upgrade13To14_addsTeamTablesAndPreservesBotAndSessionRows() {
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(
                InstrumentationRegistry.getInstrumentation().targetContext,
            ).name(file.absolutePath).callback(
                object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(13) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            ).build(),
        )
        try {
            val supportDb = helper.writableDatabase
            AppDatabase.MIGRATION_12_13.migrate(supportDb)
            db.execSQL("INSERT INTO bots(id, name, icon_key, description, system_prompt, model_entry_id, provider_instance_id, created_at, updated_at) VALUES ('b1', 'Bot', 'smart_toy', '', 'Prompt', 'm1', 'p1', 1, 1)")
            AppDatabase.MIGRATION_13_14.migrate(supportDb)
            listOf("agent_teams", "team_sessions", "team_messages", "blackboard_entries", "team_subtasks", "team_run_traces").forEach { table ->
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { cursor ->
                    assertTrue("missing $table", cursor.moveToFirst())
                }
            }
            listOf("index_team_run_traces_session_id", "index_team_run_traces_turn_id", "index_team_run_traces_created_at").forEach { index ->
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='index' AND name=?", arrayOf(index)).use { cursor ->
                    assertTrue("missing $index", cursor.moveToFirst())
                }
            }
            db.rawQuery("SELECT name, system_prompt FROM bots WHERE id='b1'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Bot", cursor.getString(0))
                assertEquals("Prompt", cursor.getString(1))
            }
            db.rawQuery("SELECT bot_id FROM sessions WHERE id='public'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(cursor.isNull(0))
            }
        } finally {
            helper.close()
        }
    }
}
