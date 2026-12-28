package com.openminis.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.openminis.app.multiagent.db.AgentTeamDao
import com.openminis.app.multiagent.db.AgentTeamEntity
import com.openminis.app.multiagent.db.BlackboardEntryEntity
import com.openminis.app.multiagent.db.TeamMessageEntity
import com.openminis.app.multiagent.db.TeamSessionEntity
import com.openminis.app.multiagent.db.TeamSubTaskEntity
import com.openminis.app.multiagent.db.RunTraceEntity

const val APP_DATABASE_VERSION = 14

@Database(
    entities = [
        ChatSessionEntity::class,
        MessageEntity::class,
        CompactMarkerEntity::class,
        WebAppShortcutEntity::class,
        FolderEntity::class,
        BotEntity::class,
        AgentTeamEntity::class,
        TeamSessionEntity::class,
        TeamMessageEntity::class,
        BlackboardEntryEntity::class,
        TeamSubTaskEntity::class,
        RunTraceEntity::class,
    ],
    version = APP_DATABASE_VERSION,
    // [T-android-downgrade-compat] Kept ON so MigrationTestHelper and CI can
    // validate every migration (and its downgrade counterpart) against the
    // committed schema json. Without it the upgrade/downgrade chain has no
    // automated check at all and only a real device install can catch a break.
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun webAppShortcutDao(): WebAppShortcutDao
    abstract fun botDao(): BotDao
    abstract fun agentTeamDao(): AgentTeamDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN last_message TEXT")
                db.execSQL("ALTER TABLE sessions ADD COLUMN model_binding TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN reasoning_content TEXT")
            }
        }

        /**
         * compact_markers: add Phase-A id-first boundary columns. The legacy
         * sort_order columns stay for backfill; when both are present the
         * id-first fields win on lookup (see ChatDao.latestCompactMarker).
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE compact_markers ADD COLUMN first_kept_message_id TEXT")
                db.execSQL("ALTER TABLE compact_markers ADD COLUMN last_compacted_message_id TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_compact_markers_first_kept_message_id ON compact_markers(first_kept_message_id)")
            }
        }

        /**
         * T239: per-session thinking-mode override. Nullable so existing
         * sessions transparently keep "unset" semantics; only sessions where
         * the user explicitly chooses a level start storing a non-null value.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN thinking_override TEXT")
            }
        }

        /**
         * T-pwa-1: pwa_shortcuts table backs the home-screen PWA pinning
         * flow. Pure additive migration — no existing entity is modified
         * and no data is rewritten.
         *
         * Superseded by MIGRATION_8_9 below (Pwa → WebApp rename); kept
         * here so users who already migrated from <=6 land on a
         * consistent state before the rename runs.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS pwa_shortcuts (
                        id TEXT NOT NULL PRIMARY KEY,
                        html_path TEXT NOT NULL,
                        path_scope TEXT NOT NULL,
                        scope_context TEXT,
                        title TEXT NOT NULL,
                        icon_ref TEXT NOT NULL,
                        icon_cache_path TEXT,
                        created_at INTEGER NOT NULL,
                        source_session_id TEXT
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * compact_markers: add `version` column for marker schema versioning.
         * Mirrors iOS Phase v2 — version=1 = legacy multi-field model,
         * version=2 = simplified id-only anchor model. Existing rows default
         * to 1 so legacy resolution code keeps running for them.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE compact_markers ADD COLUMN version INTEGER NOT NULL DEFAULT 1")
            }
        }

        /**
         * Pwa → WebApp rename: copy every row from `pwa_shortcuts` into a
         * new `webapp_shortcuts` table with identical schema, then drop
         * the old table. Row contents (UUIDs, html paths, icon refs) are
         * preserved verbatim — only the table name changes — so existing
         * in-app shortcut lists keep showing the same entries.
         *
         * Note: pinned launcher icons created before this rename still
         * carry the old `ACTION_OPEN_PWA` intent action and will be dead
         * after the upgrade (manifest no longer registers it). The user
         * has to re-pin from inside the app. Per
         * `feedback_no_destructive_git` we do NOT silently delete data —
         * the DB row stays, only the launcher-side icon dies.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS webapp_shortcuts (
                        id TEXT NOT NULL PRIMARY KEY,
                        html_path TEXT NOT NULL,
                        path_scope TEXT NOT NULL,
                        scope_context TEXT,
                        title TEXT NOT NULL,
                        icon_ref TEXT NOT NULL,
                        icon_cache_path TEXT,
                        created_at INTEGER NOT NULL,
                        source_session_id TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO webapp_shortcuts (
                        id, html_path, path_scope, scope_context, title,
                        icon_ref, icon_cache_path, created_at, source_session_id
                    )
                    SELECT
                        id, html_path, path_scope, scope_context, title,
                        icon_ref, icon_cache_path, created_at, source_session_id
                    FROM pwa_shortcuts
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE IF EXISTS pwa_shortcuts")
            }
        }

        /**
         * [T-error-persist-android] messages.error_info — persist the terminal
         * error sticker on an assistant turn so the inline error survives a
         * session reload (mirrors iOS messages.error_info). Pure additive,
         * nullable column; existing rows read back NULL (= no error). No data
         * rewrite.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN error_info TEXT")
            }
        }

        /**
         * [T-android-session-grouping] Session groups. Adds the `folders` table
         * and `sessions.folder_id`.
         *
         * Purely additive: existing sessions read back `folder_id = NULL`
         * (= ungrouped), which is exactly the pre-migration behaviour, so no
         * data is rewritten and a downgrade loses only the grouping.
         *
         * `folder_id` carries NO foreign key on purpose — an id pointing at a
         * group that is not present locally must render as ungrouped rather
         * than fail a constraint (see ChatSessionEntity.folderId). The index is
         * plain and non-unique: many sessions share one group.
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS folders (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        icon TEXT,
                        color TEXT,
                        origin TEXT NOT NULL DEFAULT 'manual',
                        sort_index INTEGER NOT NULL DEFAULT 0,
                        pinned_at INTEGER,
                        description TEXT,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL("ALTER TABLE sessions ADD COLUMN folder_id TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sessions_folder_id ON sessions(folder_id)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // sessions: add iOS-parity columns
                db.execSQL("ALTER TABLE sessions ADD COLUMN source TEXT")
                db.execSQL("ALTER TABLE sessions ADD COLUMN memory_enabled INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE sessions ADD COLUMN pinned_at INTEGER")
                db.execSQL("ALTER TABLE sessions ADD COLUMN edit_count INTEGER NOT NULL DEFAULT 0")

                // messages: add iOS-parity columns
                db.execSQL("ALTER TABLE messages ADD COLUMN stream_interrupt_count INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN updated_at INTEGER")

                // compact_markers: new table mirroring iOS
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS compact_markers (
                        id TEXT NOT NULL PRIMARY KEY,
                        session_id TEXT NOT NULL,
                        summary TEXT NOT NULL,
                        first_kept_sort_order INTEGER NOT NULL,
                        compacted_count INTEGER NOT NULL,
                        created_at INTEGER NOT NULL,
                        ui_boundary_sort_order INTEGER,
                        boundary_message_id TEXT,
                        FOREIGN KEY (session_id) REFERENCES sessions(id) ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_compact_markers_session_id ON compact_markers(session_id)")
            }
        }

        /**
         * [T-token-attribution-snapshot] Per-message model attribution.
         *
         * Four nullable columns, no DEFAULT. `ADD COLUMN` is an O(1) metadata
         * change in SQLite — existing rows are untouched and simply read NULL,
         * which is the signal the Usage page uses to mark a row "estimated"
         * rather than "measured". A `NOT NULL DEFAULT ''` would make old rows
         * indistinguishable from new ones that genuinely have no model.
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN model_id TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN model_display_name TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN provider_type TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN provider_instance_id TEXT")
            }
        }

        /**
         * [T-android-downgrade-compat] Downgrade 12 → 11. Deliberately a NO-OP.
         *
         * ## Why this exists
         *
         * Room resolves a downgrade by calling `onUpgrade(from, to)` and
         * looking for a migration path; when none exists it consults
         * `isMigrationRequired`, which either throws or — with a destructive
         * fallback enabled — calls `dropAllTables`. We enable no fallback, so
         * before this migration existed, installing an older build on top of a
         * newer database threw `IllegalStateException` at first DB access and
         * the app could not start at all. Data survived on disk, but the user
         * experience was "the app is broken".
         *
         * Registering any 12 → 11 path is enough for Room to proceed; it does
         * not inspect what the migration does. So the cheapest correct answer
         * is to do nothing and let the four extra columns stay.
         *
         * ## Why NOT `DROP COLUMN`
         *
         * Dropping would genuinely delete the attribution captured by the
         * newer build, so a user who downgrades to look at something and then
         * upgrades back would silently lose it — violating the "no data loss"
         * constraint this whole mechanism exists to uphold. Keeping the
         * columns costs a few dozen bytes per row and makes the round trip
         * lossless. (`ALTER TABLE ... DROP COLUMN` also needs SQLite 3.35+ /
         * API 34+, and a full table rebuild below that.)
         *
         * ## Why leaving the columns is safe for the older build
         *
         * - Room's generated DAOs bind by column NAME, never by position.
         * - Room's schema validation checks that every column the entity
         *   REQUIRES exists; extra columns in the table are ignored.
         * - `SELECT *` is likewise resolved by name.
         * - The one place this codebase reads a cursor positionally
         *   (`VoiceCorrectionDb`, `ConfigAuditLog`) uses explicit column lists
         *   in separate databases, so the projection is fixed regardless.
         * - Old `INSERT` statements omit the new columns, which is fine
         *   precisely because they are nullable with no DEFAULT.
         *
         * ## Scope
         *
         * This pattern generalises to ADD COLUMN / ADD TABLE / ADD INDEX. It
         * does NOT cover renames, drops, type changes, or changes to the
         * MEANING of existing data (Room cannot detect the last one at all).
         * Those need a real reverse migration — or the version pre-check in
         * [com.openminis.app.data.db.DatabaseVersionGuard], which is the
         * backstop for exactly this case.
         */
        val MIGRATION_12_11 = object : Migration(12, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Intentionally empty. See the doc comment above — the four
                // columns added by MIGRATION_11_12 are left in place.
            }
        }

        /** Lab & Bots: additive schema only; existing sessions remain bot_id=NULL. */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS bots (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        icon_key TEXT NOT NULL,
                        description TEXT NOT NULL,
                        system_prompt TEXT NOT NULL,
                        model_entry_id TEXT NOT NULL,
                        provider_instance_id TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL,
                        is_archived INTEGER NOT NULL DEFAULT 0,
                        memory_policy TEXT NOT NULL DEFAULT 'INHERIT',
                        mcp_ids_json TEXT NOT NULL DEFAULT '[]',
                        config_version INTEGER NOT NULL DEFAULT 1
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_bots_updated_at ON bots(updated_at)")
                db.execSQL("ALTER TABLE sessions ADD COLUMN bot_id TEXT")
                db.execSQL("ALTER TABLE sessions ADD COLUMN bot_system_prompt_snapshot TEXT")
                db.execSQL("ALTER TABLE sessions ADD COLUMN bot_config_version INTEGER")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sessions_bot_id ON sessions(bot_id)")
            }
        }

        /** No-op reverse path preserves additive columns during downgrade. */
        val MIGRATION_13_12 = object : Migration(13, 12) {
            override fun migrate(db: SupportSQLiteDatabase) = Unit
        }

        /** Multi-agent tables only; all existing application tables remain untouched. */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS agent_teams (
                    id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, description TEXT NOT NULL,
                    orchestration_mode TEXT NOT NULL, captain_bot_id TEXT NOT NULL,
                    member_bot_ids_json TEXT NOT NULL, auto_send_enabled INTEGER NOT NULL,
                    require_approval_for_destructive_tools INTEGER NOT NULL, max_rounds INTEGER NOT NULL,
                    max_hops_per_turn INTEGER NOT NULL, max_tokens_per_run INTEGER NOT NULL,
                    max_cost_usd_per_run REAL, per_agent_timeout_sec INTEGER NOT NULL,
                    show_internal_deliberation_by_default INTEGER NOT NULL, created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL)""")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_agent_teams_updated_at ON agent_teams(updated_at)")
                db.execSQL("""CREATE TABLE IF NOT EXISTS team_sessions (
                    id TEXT NOT NULL PRIMARY KEY, team_id TEXT NOT NULL, title TEXT NOT NULL,
                    status TEXT NOT NULL, active_turn_id TEXT, total_input_tokens INTEGER NOT NULL,
                    total_output_tokens INTEGER NOT NULL, estimated_cost REAL NOT NULL,
                    current_round INTEGER NOT NULL, current_hop INTEGER NOT NULL,
                    created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)""")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_team_sessions_team_id ON team_sessions(team_id)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_team_sessions_updated_at ON team_sessions(updated_at)")
                db.execSQL("""CREATE TABLE IF NOT EXISTS team_messages (
                    id TEXT NOT NULL PRIMARY KEY, session_id TEXT NOT NULL, turn_id TEXT NOT NULL,
                    sender_type TEXT NOT NULL, sender_bot_id TEXT, target_bot_ids_json TEXT NOT NULL,
                    message_kind TEXT NOT NULL, content TEXT NOT NULL, structured_payload_json TEXT,
                    is_internal_deliberation INTEGER NOT NULL, round_index INTEGER NOT NULL,
                    hop_index INTEGER NOT NULL, model_used TEXT, input_tokens INTEGER NOT NULL,
                    output_tokens INTEGER NOT NULL, latency_ms INTEGER, reply_to_message_id TEXT,
                    status TEXT NOT NULL, created_at INTEGER NOT NULL)""")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_team_messages_session_id ON team_messages(session_id)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_team_messages_turn_id ON team_messages(turn_id)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_team_messages_created_at ON team_messages(created_at)")
                db.execSQL("""CREATE TABLE IF NOT EXISTS blackboard_entries (
                    id TEXT NOT NULL PRIMARY KEY, session_id TEXT NOT NULL, key TEXT NOT NULL,
                    category TEXT NOT NULL, value_json TEXT NOT NULL, author_bot_id TEXT,
                    version INTEGER NOT NULL, updated_at INTEGER NOT NULL)""")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_blackboard_entries_session_id_key ON blackboard_entries(session_id, key)")
                db.execSQL("""CREATE TABLE IF NOT EXISTS team_subtasks (
                    id TEXT NOT NULL PRIMARY KEY, session_id TEXT NOT NULL, turn_id TEXT NOT NULL,
                    parent_task_id TEXT, assigned_bot_id TEXT NOT NULL, title TEXT NOT NULL,
                    instructions TEXT NOT NULL, expected_output_format TEXT NOT NULL,
                    depends_on_task_ids_json TEXT NOT NULL, status TEXT NOT NULL,
                    result_artifact_key TEXT, retry_count INTEGER NOT NULL, max_retries INTEGER NOT NULL,
                    error_message TEXT)""")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_team_subtasks_session_id ON team_subtasks(session_id)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_team_subtasks_parent_task_id ON team_subtasks(parent_task_id)")
                db.execSQL("""CREATE TABLE IF NOT EXISTS team_run_traces (
                    id TEXT NOT NULL PRIMARY KEY, session_id TEXT NOT NULL, turn_id TEXT NOT NULL,
                    actor_bot_id TEXT NOT NULL, target_bot_ids_json TEXT NOT NULL, event TEXT NOT NULL,
                    started_at INTEGER NOT NULL, duration_ms INTEGER NOT NULL, input_tokens INTEGER NOT NULL,
                    output_tokens INTEGER NOT NULL, error TEXT, metadata_json TEXT, created_at INTEGER NOT NULL)""")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_team_run_traces_session_id ON team_run_traces(session_id)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_team_run_traces_turn_id ON team_run_traces(turn_id)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_team_run_traces_created_at ON team_run_traces(created_at)")
            }
        }

        /**
         * Reverse compatibility path. It intentionally does not DROP any table:
         * Room accepts the downgrade while preserving all team data, and the
         * newer schema can be reopened losslessly after upgrading again.
         */
        val MIGRATION_14_13 = object : Migration(14, 13) {
            override fun migrate(db: SupportSQLiteDatabase) = Unit
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "minis.db"
                )
                    // MIGRATION_12_11 is the downgrade counterpart of
                    // MIGRATION_11_12 — registering it is what lets an older
                    // build open a newer database instead of failing to start.
                    .addMigrations(
                        MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
                        MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11,
                        MIGRATION_11_12, MIGRATION_12_11, MIGRATION_12_13, MIGRATION_13_12,
                        MIGRATION_13_14, MIGRATION_14_13,
                    )
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
