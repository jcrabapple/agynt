package us.snakepit.agynt.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * Local SQLite (WAL) database matching docs/SPEC.md D13.
 * Zero private keys, passphrases, or OAuth tokens are ever stored here.
 */
class AgyntDbHelper(
    context: Context,
    dbName: String = DB_NAME,
) : SQLiteOpenHelper(
    context,
    dbName,
    null,
    SCHEMA_VERSION,
) {
    @PublishedApi
    internal val accessLock = ReentrantReadWriteLock()
    private val databaseRestoredListeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    internal var onDbAccess: ((Thread) -> Unit)? = null

    /**
     * Acquires a shared lock for normal repository database reads and writes.
     * Multiple repository operations can run concurrently under WAL while blocking
     * destructive database close/swap restores from closing handles mid-operation.
     */
    inline fun <T> withSharedLock(block: () -> T): T {
        val readLock = accessLock.readLock()
        readLock.lock()
        return try {
            block()
        } finally {
            readLock.unlock()
        }
    }

    /**
     * Acquires an exclusive lock for database file replacement or full-database merge restores,
     * ensuring no repository holds an open handle across close/swap/reopen or observes
     * partially applied security rules or stale store caches.
     */
    inline fun <T> withExclusiveLock(block: () -> T): T {
        val writeLock = accessLock.writeLock()
        writeLock.lock()
        return try {
            block()
        } finally {
            writeLock.unlock()
        }
    }

    /**
     * Registers a callback invoked whenever the underlying SQLite database is replaced or merged
     * by a backup restore or rollback, allowing stores to clear in-memory caches atomically.
     */
    fun registerDatabaseRestoredListener(listener: () -> Unit) {
        databaseRestoredListeners.addIfAbsent(listener)
    }

    internal fun notifyDatabaseRestored() {
        for (listener in databaseRestoredListeners) {
            runCatching { listener() }
        }
    }

    override fun getReadableDatabase(): SQLiteDatabase {
        onDbAccess?.invoke(Thread.currentThread())
        return super.getReadableDatabase()
    }

    override fun getWritableDatabase(): SQLiteDatabase {
        onDbAccess?.invoke(Thread.currentThread())
        return super.getWritableDatabase()
    }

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
                share_memory_by_default INTEGER NOT NULL DEFAULT 1,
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
            CREATE INDEX IF NOT EXISTS idx_pinned_projects_host_used
                ON pinned_projects(host_id, last_used_at DESC)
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
                created_at           TEXT NOT NULL,
                expires_at           INTEGER,
                scope_kind           TEXT NOT NULL DEFAULT 'global',
                scope_ref            TEXT NOT NULL DEFAULT '',
                hit_count            INTEGER NOT NULL DEFAULT 0,
                last_hit_at          TEXT
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_permission_rules_scope_tool
                ON permission_rules(scope, tool_name, decision)
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS approval_streaks (
                streak_key           TEXT PRIMARY KEY,
                scope                TEXT NOT NULL,
                tool_name            TEXT NOT NULL,
                matcher_json         TEXT NOT NULL,
                count                INTEGER NOT NULL DEFAULT 0,
                last_seen_at         TEXT NOT NULL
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
                skill_slugs          TEXT NOT NULL DEFAULT '',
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
        upgradeToV3(db)
        upgradeToV4(db)
        upgradeToV5(db)
        upgradeToV6(db)
        upgradeToV7(db)
        upgradeToV8(db)
        upgradeToV9(db)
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

    private fun upgradeToV3(db: SQLiteDatabase) {
        if (tableExists(db, "share_inbox") && !hasColumn(db, "share_inbox", "attachments_json")) {
            db.execSQL(
                "ALTER TABLE share_inbox ADD COLUMN attachments_json TEXT NOT NULL DEFAULT '[]'",
            )
        }
        if (tableExists(db, "routines") && !hasColumn(db, "routines", "silent_unless_notable")) {
            db.execSQL(
                "ALTER TABLE routines ADD COLUMN silent_unless_notable INTEGER NOT NULL DEFAULT 0",
            )
        }
        createV3RoutineRunsTable(db)
        createV3McpServersTable(db)
        createV3PersonasTable(db)
        createV3SearchIndex(db)
        backfillSearchIndex(db)
    }

    internal fun createV3PersonasTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS personas (
                persona_id               TEXT PRIMARY KEY,
                slug                     TEXT NOT NULL UNIQUE,
                display_name             TEXT NOT NULL,
                description              TEXT NOT NULL DEFAULT '',
                icon_key                 TEXT NOT NULL DEFAULT 'auto_awesome',
                default_model_id         TEXT,
                default_thought_level    TEXT,
                enabled_tool_groups_json TEXT NOT NULL DEFAULT '[]',
                allowed_mcp_server_ids_json TEXT NOT NULL DEFAULT '[]',
                prompt_file_path         TEXT NOT NULL,
                is_builtin               INTEGER NOT NULL DEFAULT 0,
                updated_at               TEXT NOT NULL DEFAULT '',
                created_at               TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_personas_builtin_name
                ON personas(is_builtin DESC, display_name COLLATE NOCASE ASC)
            """.trimIndent(),
        )
    }

    internal fun createV3McpServersTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mcp_servers (
                server_id            TEXT PRIMARY KEY,
                name                 TEXT NOT NULL UNIQUE COLLATE NOCASE,
                transport            TEXT NOT NULL,
                endpoint_url         TEXT,
                command              TEXT,
                args_json            TEXT NOT NULL DEFAULT '[]',
                header_keys_json     TEXT NOT NULL DEFAULT '[]',
                env_keys_json        TEXT NOT NULL DEFAULT '[]',
                vault_key_ref        TEXT,
                enabled              INTEGER NOT NULL DEFAULT 1,
                last_test_status     TEXT,
                last_test_message    TEXT,
                tool_count           INTEGER,
                last_tested_at       TEXT,
                created_at           TEXT NOT NULL,
                updated_at           TEXT NOT NULL
            )
            """.trimIndent(),
        )
    }

    internal fun createV3RoutineRunsTable(db: SQLiteDatabase) {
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

    internal fun tableExists(db: SQLiteDatabase, table: String): Boolean {
        db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
            arrayOf(table),
        ).use { cursor ->
            return cursor.moveToFirst()
        }
    }

    private fun hasColumn(db: SQLiteDatabase, table: String, column: String): Boolean {
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            if (nameIndex < 0) return false
            while (cursor.moveToNext()) {
                if (nameIndex >= 0 && cursor.getString(nameIndex).equals(column, ignoreCase = true)) {
                    return true
                }
            }
        }
        return false
    }

    internal fun createV3SearchIndex(db: SQLiteDatabase, forceFts4: Boolean = false) {
        if (!forceFts4) {
            val fts5Created = runCatching {
                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS search_index USING fts5(
                        conversation_id UNINDEXED,
                        message_seq UNINDEXED,
                        role UNINDEXED,
                        title,
                        body,
                        tokenize = 'unicode61'
                    )
                    """.trimIndent(),
                )
            }.isSuccess
            if (fts5Created) return
        }

        db.execSQL(
            """
            CREATE VIRTUAL TABLE IF NOT EXISTS search_index USING fts4(
                conversation_id,
                message_seq,
                role,
                title,
                body,
                notindexed=conversation_id,
                notindexed=message_seq,
                notindexed=role,
                tokenize=unicode61
            )
            """.trimIndent(),
        )
    }

    internal fun createSearchIndexMapTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS search_index_map (
                conversation_id TEXT NOT NULL,
                message_seq     INTEGER NOT NULL,
                fts_rowid       INTEGER NOT NULL,
                PRIMARY KEY (conversation_id, message_seq)
            )
            """.trimIndent(),
        )
    }

    internal fun populateSearchIndexMapFromSearchIndex(db: SQLiteDatabase) {
        if (!tableExists(db, "search_index") || !tableExists(db, "search_index_map")) return
        db.execSQL("DELETE FROM search_index_map")
        db.execSQL(
            """
            INSERT OR REPLACE INTO search_index_map(conversation_id, message_seq, fts_rowid)
            SELECT conversation_id, message_seq, rowid
            FROM search_index
            """.trimIndent(),
        )
    }

    internal fun backfillSearchIndex(db: SQLiteDatabase) {
        if (!tableExists(db, "search_index")) return
        db.beginTransaction()
        try {
            createSearchIndexMapTable(db)
            db.execSQL("DELETE FROM search_index")
            db.execSQL("DELETE FROM search_index_map")
            if (tableExists(db, "conversations")) {
                db.execSQL(
                    """
                    INSERT INTO search_index(conversation_id, message_seq, role, title, body)
                    SELECT conversation_id, 0, 'title', title, preview
                    FROM conversations
                    """.trimIndent(),
                )
            }
            if (tableExists(db, "messages")) {
                db.execSQL(
                    """
                    INSERT INTO search_index(conversation_id, message_seq, role, title, body)
                    SELECT conversation_id, seq, role, '', content_markdown
                    FROM messages
                    WHERE role NOT IN ('tool', 'handoff') AND content_markdown != ''
                    """.trimIndent(),
                )
                insertToolAndHandoffSearchIndex(db)
            }
            populateSearchIndexMapFromSearchIndex(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun insertToolAndHandoffSearchIndex(db: SQLiteDatabase) {
        if (!tableExists(db, "search_index") || !tableExists(db, "messages")) return
        val stmt = db.compileStatement(
            "INSERT INTO search_index(conversation_id, message_seq, role, title, body) VALUES (?, ?, ?, '', ?)",
        )
        try {
            db.rawQuery(
                """
                SELECT conversation_id, seq, role, content_markdown, metadata_json
                FROM messages
                WHERE role IN ('tool', 'handoff')
                """.trimIndent(),
                null,
            ).use { c ->
                while (c.moveToNext()) {
                    val conversationId = c.getString(0) ?: continue
                    val seq = c.getLong(1)
                    val role = c.getString(2) ?: continue
                    val contentMarkdown = c.getString(3).orEmpty()
                    val metaRaw = c.getString(4).orEmpty()
                    val meta = runCatching { JSONObject(metaRaw) }.getOrNull()
                    val body = when (role) {
                        "tool" -> {
                            val title = meta.optNonNullString("title")
                            listOf(title, contentMarkdown)
                                .filter { it.isNotBlank() }
                                .joinToString(" ")
                        }
                        "handoff" -> {
                            val hostLabel = meta.optNonNullString("hostLabel")
                            val workspacePath = meta.optNonNullString("workspacePath")
                            listOf(hostLabel, workspacePath, contentMarkdown)
                                .filter { it.isNotBlank() }
                                .joinToString(" ")
                        }
                        else -> contentMarkdown
                    }
                    if (body.isNotBlank()) {
                        stmt.clearBindings()
                        stmt.bindString(1, conversationId)
                        stmt.bindLong(2, seq)
                        stmt.bindString(3, role)
                        stmt.bindString(4, body)
                        stmt.executeInsert()
                    }
                }
            }
        } finally {
            stmt.close()
        }
    }

    private fun JSONObject?.optNonNullString(key: String): String =
        if (this == null || isNull(key)) "" else optString(key, "")

    fun isUsingFts5(db: SQLiteDatabase): Boolean =
        db.rawQuery(
            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'search_index' LIMIT 1",
            null,
        ).use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.contains("fts5", ignoreCase = true) == true
            } else {
                false
            }
        }

    private fun upgradeToV4(db: SQLiteDatabase) {
        if (tableExists(db, "pinned_projects")) {
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS idx_pinned_projects_host_used
                    ON pinned_projects(host_id, last_used_at DESC)
                """.trimIndent(),
            )
        }
    }

    private fun upgradeToV5(db: SQLiteDatabase) {
        if (tableExists(db, "remote_hosts") && !hasColumn(db, "remote_hosts", "share_memory_by_default")) {
            db.execSQL(
                "ALTER TABLE remote_hosts ADD COLUMN share_memory_by_default INTEGER NOT NULL DEFAULT 1",
            )
        }
        // N1: Ensure v4-without-index fixtures gain idx_pinned_projects_host_used idempotently.
        if (tableExists(db, "pinned_projects")) {
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS idx_pinned_projects_host_used
                    ON pinned_projects(host_id, last_used_at DESC)
                """.trimIndent(),
            )
        }
    }

    private fun upgradeToV6(db: SQLiteDatabase) {
        if (tableExists(db, "conversations")) {
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS idx_conversations_host_id
                    ON conversations(host_id)
                """.trimIndent(),
            )
        }
        if (tableExists(db, "inbox_items")) {
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS idx_inbox_items_read_created
                    ON inbox_items(is_read, created_at DESC)
                """.trimIndent(),
            )
        }
        if (tableExists(db, "reminders")) {
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS idx_reminders_fired_trigger
                    ON reminders(fired, trigger_at_ms ASC)
                """.trimIndent(),
            )
        }
        if (tableExists(db, "permission_rules")) {
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS idx_permission_rules_scope_tool
                    ON permission_rules(scope, tool_name)
                """.trimIndent(),
            )
        }
        if (tableExists(db, "search_index") && tableExists(db, "messages")) {
            db.delete("search_index", "message_seq > 0 AND role IN ('tool', 'handoff')", null)
            insertToolAndHandoffSearchIndex(db)
        }
    }

    private fun upgradeToV7(db: SQLiteDatabase) {
        if (tableExists(db, "routines")) {
            if (!hasColumn(db, "routines", "quota_policy")) {
                db.execSQL(
                    "ALTER TABLE routines ADD COLUMN quota_policy TEXT NOT NULL DEFAULT 'defer_critical'",
                )
            }
            if (!hasColumn(db, "routines", "deferred_until_iso")) {
                db.execSQL(
                    "ALTER TABLE routines ADD COLUMN deferred_until_iso TEXT",
                )
            }
        }
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS queued_prompts (
                prompt_id            TEXT PRIMARY KEY,
                conversation_id      TEXT NOT NULL,
                conversation_title   TEXT NOT NULL,
                mode                 TEXT NOT NULL DEFAULT 'assistant_local',
                host_id              TEXT,
                project_id           TEXT,
                workspace_path       TEXT NOT NULL,
                agent_id             TEXT,
                model_id             TEXT,
                target_bucket        TEXT NOT NULL,
                prompt_text          TEXT NOT NULL,
                scheduled_for_iso    TEXT,
                scheduled_for_ms     INTEGER NOT NULL,
                status               TEXT NOT NULL DEFAULT 'pending',
                last_error           TEXT,
                created_at           TEXT NOT NULL,
                updated_at           TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_queued_prompts_status_sched
                ON queued_prompts(status, scheduled_for_ms ASC)
            """.trimIndent(),
        )
    }

    private fun upgradeToV8(db: SQLiteDatabase) {
        if (tableExists(db, "queued_prompts") && !hasColumn(db, "queued_prompts", "queue_reason")) {
            db.execSQL(
                "ALTER TABLE queued_prompts ADD COLUMN queue_reason TEXT NOT NULL DEFAULT 'quota_reset'",
            )
        }
        if (tableExists(db, "queued_prompts")) {
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS idx_queued_prompts_reason_conv_created
                    ON queued_prompts(queue_reason, conversation_id, status, created_at ASC)
                """.trimIndent(),
            )
        }
    }

    private fun upgradeToV9(db: SQLiteDatabase) {
        db.beginTransaction()
        try {
            createSearchIndexMapTable(db)
            if (tableExists(db, "search_index")) {
                populateSearchIndexMapFromSearchIndex(db)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        // PR #48: orchestration batches & tasks
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS orchestration_batches (
                batch_id               TEXT PRIMARY KEY,
                parent_conversation_id TEXT NOT NULL,
                parent_turn_key        TEXT NOT NULL,
                auto_synthesize        INTEGER NOT NULL DEFAULT 1,
                status                 TEXT NOT NULL DEFAULT 'running',
                synthesis_depth        INTEGER NOT NULL DEFAULT 0,
                synthesis_triggered    INTEGER NOT NULL DEFAULT 0,
                synthesized_message_id TEXT,
                created_at             TEXT NOT NULL,
                updated_at             TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_orch_batches_parent_created
                ON orchestration_batches(parent_conversation_id, created_at DESC)
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS orchestration_batch_tasks (
                batch_id               TEXT NOT NULL,
                child_conversation_id  TEXT NOT NULL,
                target_type            TEXT NOT NULL,
                host_label             TEXT NOT NULL,
                workspace_path         TEXT NOT NULL,
                status                 TEXT NOT NULL DEFAULT 'starting',
                outcome_summary        TEXT,
                error_message          TEXT,
                changed_files_json     TEXT NOT NULL DEFAULT '[]',
                pending_approval_id    TEXT,
                pending_approval_title TEXT,
                updated_at             TEXT NOT NULL,
                PRIMARY KEY (batch_id, child_conversation_id),
                FOREIGN KEY (batch_id) REFERENCES orchestration_batches(batch_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_orch_batch_tasks_child
                ON orchestration_batch_tasks(child_conversation_id)
            """.trimIndent(),
        )
        // PR #52: per-turn response version archival
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS message_response_versions (
                id                   INTEGER PRIMARY KEY AUTOINCREMENT,
                conversation_id      TEXT NOT NULL,
                turn_group_id        TEXT NOT NULL,
                version_index        INTEGER NOT NULL,
                message_id           TEXT NOT NULL,
                content_markdown     TEXT NOT NULL DEFAULT '',
                metadata_json        TEXT NOT NULL DEFAULT '{}',
                is_active            INTEGER NOT NULL DEFAULT 0,
                created_at           TEXT NOT NULL,
                FOREIGN KEY (conversation_id) REFERENCES conversations(conversation_id) ON DELETE CASCADE,
                UNIQUE (conversation_id, turn_group_id, version_index)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_message_response_versions_conv_group
                ON message_response_versions(conversation_id, turn_group_id, version_index ASC)
            """.trimIndent(),
        )
        // PR #58: turn-scoped side-effect ledger & workspace checkpoints
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS side_effect_ledger (
                receipt_id           TEXT PRIMARY KEY,
                conversation_id      TEXT NOT NULL,
                turn_message_id      TEXT NOT NULL,
                tool_call_id         TEXT,
                tool_name            TEXT NOT NULL,
                action_kind          TEXT NOT NULL,
                reversible           INTEGER NOT NULL DEFAULT 1,
                status               TEXT NOT NULL DEFAULT 'pending',
                title                TEXT NOT NULL,
                summary              TEXT NOT NULL DEFAULT '',
                inverse_payload_json TEXT NOT NULL DEFAULT '{}',
                created_at_ms        INTEGER NOT NULL,
                reverted_at_ms       INTEGER,
                status_detail        TEXT
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_side_effect_ledger_conv_turn
                ON side_effect_ledger(conversation_id, turn_message_id, created_at_ms DESC)
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_side_effect_ledger_conv_created
                ON side_effect_ledger(conversation_id, created_at_ms DESC)
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS workspace_checkpoints (
                checkpoint_id        TEXT PRIMARY KEY,
                conversation_id      TEXT NOT NULL,
                turn_message_id      TEXT NOT NULL,
                relative_path        TEXT NOT NULL,
                existed_before       INTEGER NOT NULL,
                snapshot_file_path   TEXT,
                snapshot_bytes       INTEGER NOT NULL DEFAULT 0,
                pre_sha256           TEXT,
                post_sha256          TEXT,
                post_modified_ms     INTEGER,
                status               TEXT NOT NULL DEFAULT 'pending',
                created_at_ms        INTEGER NOT NULL,
                reverted_at_ms       INTEGER,
                status_detail        TEXT,
                UNIQUE(conversation_id, turn_message_id, relative_path)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_workspace_checkpoints_conv_turn
                ON workspace_checkpoints(conversation_id, turn_message_id, created_at_ms DESC)
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_workspace_checkpoints_created
                ON workspace_checkpoints(created_at_ms ASC)
            """.trimIndent(),
        )
        // PR #65: teach-by-demonstration UI recipes
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ui_recipes (
                recipe_id            TEXT PRIMARY KEY,
                name                 TEXT NOT NULL,
                target_package       TEXT NOT NULL DEFAULT '',
                target_app_label     TEXT NOT NULL DEFAULT '',
                steps_json           TEXT NOT NULL DEFAULT '[]',
                parameters_json      TEXT NOT NULL DEFAULT '[]',
                created_at           TEXT NOT NULL,
                updated_at           TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_ui_recipes_updated
                ON ui_recipes(updated_at DESC)
            """.trimIndent(),
        )
        // PR #41: routine skill bindings
        if (tableExists(db, "routines") && !hasColumn(db, "routines", "skill_slugs")) {
            db.execSQL(
                "ALTER TABLE routines ADD COLUMN skill_slugs TEXT NOT NULL DEFAULT ''",
            )
        }
        // PR #51: persona MCP bindings & routine persona bindings
        if (tableExists(db, "personas") && !hasColumn(db, "personas", "allowed_mcp_server_ids_json")) {
            db.execSQL(
                "ALTER TABLE personas ADD COLUMN allowed_mcp_server_ids_json TEXT NOT NULL DEFAULT '[]'",
            )
        }
        if (tableExists(db, "routines") && !hasColumn(db, "routines", "persona_slug")) {
            db.execSQL(
                "ALTER TABLE routines ADD COLUMN persona_slug TEXT NOT NULL DEFAULT 'agynt'",
            )
        }
        // PR #61: prompt snippets & instruction cards
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS prompt_snippets (
                snippet_id           TEXT PRIMARY KEY,
                kind                 TEXT NOT NULL,
                title                TEXT NOT NULL,
                trigger_slug         TEXT NOT NULL,
                content              TEXT NOT NULL,
                persona_slug         TEXT,
                enabled              INTEGER NOT NULL DEFAULT 1,
                updated_at           TEXT NOT NULL,
                created_at           TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_prompt_snippets_scope_kind
                ON prompt_snippets(persona_slug, kind, updated_at DESC)
            """.trimIndent(),
        )
        // PR #44: staged background routine actions
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS staged_actions (
                action_id            TEXT PRIMARY KEY,
                inbox_item_id        TEXT,
                routine_id           TEXT,
                tool_name            TEXT NOT NULL,
                headline             TEXT NOT NULL,
                summary              TEXT NOT NULL,
                raw_args_json        TEXT NOT NULL DEFAULT '{}',
                matcher_json         TEXT,
                allow_saved_rule     INTEGER NOT NULL DEFAULT 1,
                status               TEXT NOT NULL DEFAULT 'pending',
                result_message       TEXT,
                created_at           TEXT NOT NULL,
                expires_at_ms        INTEGER NOT NULL,
                resolved_at          TEXT,
                FOREIGN KEY (inbox_item_id) REFERENCES inbox_items(item_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_staged_actions_inbox_status
                ON staged_actions(inbox_item_id, status, created_at ASC)
            """.trimIndent(),
        )
        // PR #46: event triggers & constraint-aware routine queue
        if (tableExists(db, "routines")) {
            if (!hasColumn(db, "routines", "trigger_kind")) {
                db.execSQL(
                    "ALTER TABLE routines ADD COLUMN trigger_kind TEXT NOT NULL DEFAULT 'schedule'",
                )
            }
            if (!hasColumn(db, "routines", "trigger_filter")) {
                db.execSQL(
                    "ALTER TABLE routines ADD COLUMN trigger_filter TEXT NOT NULL DEFAULT ''",
                )
            }
            if (!hasColumn(db, "routines", "constraint_policy")) {
                db.execSQL(
                    "ALTER TABLE routines ADD COLUMN constraint_policy TEXT NOT NULL DEFAULT 'wait_until_met'",
                )
            }
            if (!hasColumn(db, "routines", "expiry_minutes")) {
                db.execSQL(
                    "ALTER TABLE routines ADD COLUMN expiry_minutes INTEGER NOT NULL DEFAULT 360",
                )
            }
            if (!hasColumn(db, "routines", "cooldown_minutes")) {
                db.execSQL(
                    "ALTER TABLE routines ADD COLUMN cooldown_minutes INTEGER NOT NULL DEFAULT 15",
                )
            }
            if (!hasColumn(db, "routines", "queued_constraints_until_iso")) {
                db.execSQL(
                    "ALTER TABLE routines ADD COLUMN queued_constraints_until_iso TEXT",
                )
            }
            if (!hasColumn(db, "routines", "last_event_triggered_at_ms")) {
                db.execSQL(
                    "ALTER TABLE routines ADD COLUMN last_event_triggered_at_ms INTEGER",
                )
            }
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS idx_routines_enabled_trigger
                    ON routines(enabled, trigger_kind)
                """.trimIndent(),
            )
            // PR #69: cron/one-shot timezone, repeat limits, and output delivery routing
            if (!hasColumn(db, "routines", "timezone_id")) {
                db.execSQL("ALTER TABLE routines ADD COLUMN timezone_id TEXT")
            }
            if (!hasColumn(db, "routines", "max_runs")) {
                db.execSQL("ALTER TABLE routines ADD COLUMN max_runs INTEGER")
            }
            if (!hasColumn(db, "routines", "completed_runs")) {
                db.execSQL("ALTER TABLE routines ADD COLUMN completed_runs INTEGER DEFAULT 0")
            }
            if (!hasColumn(db, "routines", "delivery_target")) {
                db.execSQL("ALTER TABLE routines ADD COLUMN delivery_target TEXT")
            }
            if (!hasColumn(db, "routines", "delivery_conversation_id")) {
                db.execSQL("ALTER TABLE routines ADD COLUMN delivery_conversation_id TEXT")
            }
        }
    }

    private fun upgradeToV10(db: SQLiteDatabase) {
        if (tableExists(db, "permission_rules")) {
            if (!hasColumn(db, "permission_rules", "expires_at")) {
                db.execSQL("ALTER TABLE permission_rules ADD COLUMN expires_at INTEGER")
            }
            if (!hasColumn(db, "permission_rules", "scope_kind")) {
                db.execSQL("ALTER TABLE permission_rules ADD COLUMN scope_kind TEXT NOT NULL DEFAULT 'global'")
            }
            if (!hasColumn(db, "permission_rules", "scope_ref")) {
                db.execSQL("ALTER TABLE permission_rules ADD COLUMN scope_ref TEXT NOT NULL DEFAULT ''")
            }
            if (!hasColumn(db, "permission_rules", "hit_count")) {
                db.execSQL("ALTER TABLE permission_rules ADD COLUMN hit_count INTEGER NOT NULL DEFAULT 0")
            }
            if (!hasColumn(db, "permission_rules", "last_hit_at")) {
                db.execSQL("ALTER TABLE permission_rules ADD COLUMN last_hit_at TEXT")
            }
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS idx_permission_rules_scope_tool
                    ON permission_rules(scope, tool_name, decision)
                """.trimIndent(),
            )
        }
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS approval_streaks (
                streak_key           TEXT PRIMARY KEY,
                scope                TEXT NOT NULL,
                tool_name            TEXT NOT NULL,
                matcher_json         TEXT NOT NULL,
                count                INTEGER NOT NULL DEFAULT 0,
                last_seen_at         TEXT NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createV2Tables(db)
        }
        if (oldVersion < 3) {
            upgradeToV3(db)
        }
        if (oldVersion < 4) {
            upgradeToV4(db)
        }
        if (oldVersion < 5) {
            upgradeToV5(db)
        }
        if (oldVersion < 6) {
            upgradeToV6(db)
        }
        if (oldVersion < 7) {
            upgradeToV7(db)
        }
        if (oldVersion < 8) {
            upgradeToV8(db)
        }
        if (oldVersion < 9) {
            upgradeToV9(db)
        }
        if (oldVersion < 10) {
            upgradeToV10(db)
        }
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Additive schema migrations + idempotent onUpgrade allow preserving user data across
        // version rollbacks rather than crashing on open.
    }

    companion object {
        const val DB_NAME = "agynt.db"
        const val SCHEMA_VERSION = 10
    }
}
