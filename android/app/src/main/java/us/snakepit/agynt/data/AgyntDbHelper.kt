package us.snakepit.agynt.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Local SQLite (WAL) database matching docs/SPEC.md D13.
 * Zero private keys, passphrases, or OAuth tokens are ever stored here.
 */
class AgyntDbHelper(context: Context) : SQLiteOpenHelper(
    context,
    DB_NAME,
    null,
    SCHEMA_VERSION,
) {
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.setForeignKeyConstraintsEnabled(true)
        db.rawQuery("PRAGMA synchronous=NORMAL", null).use { }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS remote_hosts (
                host_id              TEXT PRIMARY KEY,
                label                TEXT NOT NULL,
                hostname             TEXT NOT NULL,
                port                 INTEGER NOT NULL DEFAULT 22,
                username             TEXT NOT NULL,
                auth_type            TEXT NOT NULL,
                vault_key_ref        TEXT,
                host_key_sha256      TEXT,
                agy_bin_path         TEXT NOT NULL DEFAULT '~/.local/bin/agy',
                default_workspace    TEXT NOT NULL DEFAULT '~',
                agy_version          TEXT,
                last_verified_at     TEXT,
                created_at           TEXT NOT NULL
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS pinned_projects (
                project_id           TEXT PRIMARY KEY,
                target_type          TEXT NOT NULL,
                host_id              TEXT,
                label                TEXT NOT NULL,
                workspace_path       TEXT NOT NULL,
                default_agent        TEXT,
                default_model        TEXT,
                default_attach_mode  TEXT NOT NULL DEFAULT 'acp_direct',
                last_used_at         TEXT NOT NULL,
                FOREIGN KEY (host_id) REFERENCES remote_hosts(host_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS conversations (
                conversation_id      TEXT PRIMARY KEY,
                mode                 TEXT NOT NULL,
                host_id              TEXT,
                project_id           TEXT,
                acp_session_id       TEXT,
                workspace_path       TEXT NOT NULL,
                title                TEXT NOT NULL,
                preview              TEXT NOT NULL DEFAULT '',
                status               TEXT NOT NULL DEFAULT 'idle',
                model_id             TEXT,
                thought_level        TEXT,
                agent_id             TEXT,
                parent_conversation_id TEXT,
                is_pinned            INTEGER NOT NULL DEFAULT 0,
                updated_at           TEXT NOT NULL,
                created_at           TEXT NOT NULL,
                FOREIGN KEY (host_id) REFERENCES remote_hosts(host_id) ON DELETE SET NULL
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_conversations_mode_updated
                ON conversations(mode, is_pinned DESC, updated_at DESC)
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS messages (
                id                   INTEGER PRIMARY KEY AUTOINCREMENT,
                conversation_id      TEXT NOT NULL,
                seq                  INTEGER NOT NULL,
                role                 TEXT NOT NULL,
                content_markdown     TEXT NOT NULL DEFAULT '',
                metadata_json        TEXT NOT NULL DEFAULT '{}',
                created_at           TEXT NOT NULL,
                FOREIGN KEY (conversation_id) REFERENCES conversations(conversation_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_messages_conv_seq
                ON messages(conversation_id, seq ASC)
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS composer_drafts (
                conversation_id      TEXT PRIMARY KEY,
                draft_text           TEXT NOT NULL DEFAULT '',
                attachments_json     TEXT NOT NULL DEFAULT '[]',
                updated_at           TEXT NOT NULL
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS permission_rules (
                rule_id              TEXT PRIMARY KEY,
                scope                TEXT NOT NULL,
                tool_name            TEXT NOT NULL,
                matcher_json         TEXT NOT NULL DEFAULT '{}',
                decision             TEXT NOT NULL,
                created_at           TEXT NOT NULL
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS routines (
                routine_id           TEXT PRIMARY KEY,
                title                TEXT NOT NULL,
                prompt               TEXT NOT NULL,
                target_mode          TEXT NOT NULL DEFAULT 'assistant_local',
                project_id           TEXT,
                cron_or_schedule     TEXT NOT NULL,
                enabled              INTEGER NOT NULL DEFAULT 1,
                require_wifi         INTEGER NOT NULL DEFAULT 0,
                require_charging     INTEGER NOT NULL DEFAULT 0,
                silent_unless_notable INTEGER NOT NULL DEFAULT 0,
                last_run_at          TEXT,
                last_status          TEXT,
                last_summary         TEXT,
                last_conversation_id TEXT,
                created_at           TEXT NOT NULL
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS inbox_items (
                item_id              TEXT PRIMARY KEY,
                source               TEXT NOT NULL,
                title                TEXT NOT NULL,
                summary_markdown     TEXT NOT NULL,
                conversation_id      TEXT,
                is_read              INTEGER NOT NULL DEFAULT 0,
                created_at           TEXT NOT NULL
            )
            """.trimIndent(),
        )

        createV2Tables(db)
        createV3Tables(db)
    }

    private fun createV2Tables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS reminders (
                reminder_id          TEXT PRIMARY KEY,
                title                TEXT NOT NULL,
                notes                TEXT NOT NULL DEFAULT '',
                trigger_at_ms        INTEGER NOT NULL,
                fired                INTEGER NOT NULL DEFAULT 0,
                created_at           TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS share_inbox (
                share_id             TEXT PRIMARY KEY,
                subject              TEXT,
                text_content         TEXT NOT NULL DEFAULT '',
                mime_type            TEXT,
                source_uri           TEXT,
                saved_note_path      TEXT,
                consumed             INTEGER NOT NULL DEFAULT 0,
                created_at           TEXT NOT NULL
            )
            """.trimIndent(),
        )
    }

    private fun createV3Tables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS routine_runs (
                run_id               TEXT PRIMARY KEY,
                routine_id           TEXT NOT NULL,
                run_at               TEXT NOT NULL,
                status               TEXT NOT NULL,
                summary              TEXT NOT NULL DEFAULT '',
                conversation_id      TEXT,
                FOREIGN KEY (routine_id) REFERENCES routines(routine_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_routine_runs_routine_at
                ON routine_runs(routine_id, run_at DESC)
            """.trimIndent(),
        )
    }

    private fun hasColumn(db: SQLiteDatabase, table: String, column: String): Boolean {
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            if (nameIdx < 0) return false
            while (c.moveToNext()) {
                if (c.getString(nameIdx).equals(column, ignoreCase = true)) return true
            }
        }
        return false
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createV2Tables(db)
        }
        if (oldVersion < 3) {
            if (!hasColumn(db, "routines", "silent_unless_notable")) {
                db.execSQL(
                    "ALTER TABLE routines ADD COLUMN silent_unless_notable INTEGER NOT NULL DEFAULT 0",
                )
            }
            createV3Tables(db)
        }
    }

    companion object {
        const val DB_NAME = "agynt.db"
        const val SCHEMA_VERSION = 3
    }
}
