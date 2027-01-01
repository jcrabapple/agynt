package us.snakepit.agynt

import android.app.Application
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ChatModeFilter
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.FtsQuerySanitizer

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ConversationSearchFtsTest {

    private fun newStore(): Pair<AgyntDbHelper, ConversationStore> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        return helper to ConversationStore(helper)
    }

    @Test
    fun upgradeFromV2ToV3BackfillsExistingConversationsAndMessages() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase(AgyntDbHelper.DB_NAME)

        // Seed a schema version 2 database with pre-existing conversations & messages
        val v2Helper = object : SQLiteOpenHelper(context, AgyntDbHelper.DB_NAME, null, 2) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE remote_hosts (
                        host_id TEXT PRIMARY KEY,
                        label TEXT NOT NULL,
                        hostname TEXT NOT NULL,
                        port INTEGER NOT NULL DEFAULT 22,
                        username TEXT NOT NULL,
                        auth_type TEXT NOT NULL,
                        vault_key_ref TEXT,
                        host_key_sha256 TEXT,
                        agy_bin_path TEXT NOT NULL DEFAULT '~/.local/bin/agy',
                        default_workspace TEXT NOT NULL DEFAULT '~',
                        agy_version TEXT,
                        last_verified_at TEXT,
                        created_at TEXT NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE conversations (
                        conversation_id TEXT PRIMARY KEY,
                        mode TEXT NOT NULL,
                        host_id TEXT,
                        project_id TEXT,
                        acp_session_id TEXT,
                        workspace_path TEXT NOT NULL,
                        title TEXT NOT NULL,
                        preview TEXT NOT NULL DEFAULT '',
                        status TEXT NOT NULL DEFAULT 'idle',
                        model_id TEXT,
                        thought_level TEXT,
                        agent_id TEXT,
                        parent_conversation_id TEXT,
                        is_pinned INTEGER NOT NULL DEFAULT 0,
                        updated_at TEXT NOT NULL,
                        created_at TEXT NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE messages (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        conversation_id TEXT NOT NULL,
                        seq INTEGER NOT NULL,
                        role TEXT NOT NULL,
                        content_markdown TEXT NOT NULL DEFAULT '',
                        metadata_json TEXT NOT NULL DEFAULT '{}',
                        created_at TEXT NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE composer_drafts (
                        conversation_id TEXT PRIMARY KEY,
                        draft_text TEXT NOT NULL DEFAULT '',
                        attachments_json TEXT NOT NULL DEFAULT '[]',
                        updated_at TEXT NOT NULL
                    )
                    """.trimIndent(),
                )

                db.insert("conversations", null, ContentValues().apply {
                    put("conversation_id", "legacy-assistant")
                    put("mode", ConversationRecord.MODE_ASSISTANT_LOCAL)
                    put("workspace_path", "/root/agynt")
                    put("title", "Legacy Local Plan")
                    put("preview", "Backup strategy")
                    put("is_pinned", 1)
                    put("updated_at", "2026-12-28T10:00:00Z")
                    put("created_at", "2026-12-28T10:00:00Z")
                })
                db.insert("messages", null, ContentValues().apply {
                    put("conversation_id", "legacy-assistant")
                    put("seq", 1)
                    put("role", "user")
                    put("content_markdown", "How do we schedule the sqlite migration safely?")
                    put("metadata_json", """{"id":"u1"}""")
                    put("created_at", "2026-12-28T10:00:00Z")
                })
                db.insert("messages", null, ContentValues().apply {
                    put("conversation_id", "legacy-assistant")
                    put("seq", 2)
                    put("role", "assistant")
                    put("content_markdown", "Run a transactional sqlite migration during onUpgrade.")
                    put("metadata_json", """{"id":"a1"}""")
                    put("created_at", "2026-12-28T10:00:01Z")
                })
                db.insert("messages", null, ContentValues().apply {
                    put("conversation_id", "legacy-assistant")
                    put("seq", 3)
                    put("role", "tool")
                    put("content_markdown", "")
                    put("metadata_json", """{"id":"t1","toolCallId":"tc1","title":"GradleVerifyTool","kind":"execute","status":"completed"}""")
                    put("created_at", "2026-12-28T10:00:02Z")
                })
                db.insert("messages", null, ContentValues().apply {
                    put("conversation_id", "legacy-assistant")
                    put("seq", 4)
                    put("role", "handoff")
                    put("content_markdown", "")
                    put("metadata_json", """{"id":"h1","targetConversationId":"c_rem","hostLabel":"WorkstationAlpha","workspacePath":"/srv/nebula","status":"started"}""")
                    put("created_at", "2026-12-28T10:00:03Z")
                })
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        v2Helper.writableDatabase.close()
        v2Helper.close()

        // Reopen with AgyntDbHelper (v6) to trigger onUpgrade + backfill
        val v6Helper = AgyntDbHelper(context)
        try {
            assertEquals(AgyntDbHelper.SCHEMA_VERSION, v6Helper.readableDatabase.version)
            val store = ConversationStore(v6Helper)
            // Verify zero data loss
            assertNotNull(store.getConversation("legacy-assistant"))
            assertEquals(4, store.loadMessages("legacy-assistant").size)

            // Verify FTS search finds backfilled messages & titles
            val hits = store.searchConversations("sqlite migration", ChatModeFilter.ALL)
            assertEquals(1, hits.size)
            assertEquals("legacy-assistant", hits.first().conversation.conversationId)
            assertEquals(2, hits.first().matchedMessageSeq)
            assertTrue(hits.first().snippet.contains("sqlite migration", ignoreCase = true))

            // Verify ARCH-11: tool title & handoff hostLabel/workspacePath metadata are also indexed on backfill
            val toolHits = store.searchConversations("GradleVerifyTool", ChatModeFilter.ALL)
            assertEquals(1, toolHits.size)
            assertEquals("legacy-assistant", toolHits.first().conversation.conversationId)

            val handoffHostHits = store.searchConversations("WorkstationAlpha", ChatModeFilter.ALL)
            assertEquals(1, handoffHostHits.size)
            assertEquals("legacy-assistant", handoffHostHits.first().conversation.conversationId)

            val handoffWorkspaceHits = store.searchConversations("nebula", ChatModeFilter.ALL)
            assertEquals(1, handoffWorkspaceHits.size)
            assertEquals("legacy-assistant", handoffWorkspaceHits.first().conversation.conversationId)
        } finally {
            v6Helper.close()
        }
    }

    @Test
    fun upgradeFromV5ToV6BackfillsToolAndHandoffMetadataIntoSearchIndex() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase(AgyntDbHelper.DB_NAME)

        val v5Helper = object : SQLiteOpenHelper(context, AgyntDbHelper.DB_NAME, null, 5) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE conversations (conversation_id TEXT PRIMARY KEY, mode TEXT NOT NULL, host_id TEXT, project_id TEXT, acp_session_id TEXT, workspace_path TEXT NOT NULL, title TEXT NOT NULL, preview TEXT NOT NULL DEFAULT '', status TEXT NOT NULL DEFAULT 'idle', model_id TEXT, thought_level TEXT, agent_id TEXT, parent_conversation_id TEXT, is_pinned INTEGER NOT NULL DEFAULT 0, updated_at TEXT NOT NULL, created_at TEXT NOT NULL)")
                db.execSQL("CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, conversation_id TEXT NOT NULL, seq INTEGER NOT NULL, role TEXT NOT NULL, content_markdown TEXT NOT NULL DEFAULT '', metadata_json TEXT NOT NULL DEFAULT '{}', created_at TEXT NOT NULL)")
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

                db.insert("conversations", null, ContentValues().apply {
                    put("conversation_id", "c-v5")
                    put("mode", ConversationRecord.MODE_ASSISTANT_LOCAL)
                    put("workspace_path", "/root/agynt")
                    put("title", "V5 Conversation")
                    put("preview", "Earlier work")
                    put("updated_at", "2026-12-28T10:00:00Z")
                    put("created_at", "2026-12-28T10:00:00Z")
                })
                db.insert("search_index", null, ContentValues().apply {
                    put("conversation_id", "c-v5")
                    put("message_seq", 0)
                    put("role", "title")
                    put("title", "V5 Conversation")
                    put("body", "Earlier work")
                })
                db.insert("messages", null, ContentValues().apply {
                    put("conversation_id", "c-v5")
                    put("seq", 1)
                    put("role", "tool")
                    put("content_markdown", "")
                    put("metadata_json", """{"id":"t1","toolCallId":"tc1","title":"V5BackfillTool","kind":"read","status":"completed"}""")
                    put("created_at", "2026-12-28T10:00:01Z")
                })
                db.insert("messages", null, ContentValues().apply {
                    put("conversation_id", "c-v5")
                    put("seq", 2)
                    put("role", "handoff")
                    put("content_markdown", "Check logs")
                    put("metadata_json", """{"id":"h1","targetConversationId":"c_rem","hostLabel":"AtlasHost","workspacePath":"/opt/atlas","status":"started"}""")
                    put("created_at", "2026-12-28T10:00:02Z")
                })
                // Malformed metadata and explicit JSON null must not crash or index literal "null"
                db.insert("messages", null, ContentValues().apply {
                    put("conversation_id", "c-v5")
                    put("seq", 3)
                    put("role", "tool")
                    put("content_markdown", "ok")
                    put("metadata_json", """{"title":null}""")
                    put("created_at", "2026-12-28T10:00:03Z")
                })
                db.insert("messages", null, ContentValues().apply {
                    put("conversation_id", "c-v5")
                    put("seq", 4)
                    put("role", "tool")
                    put("content_markdown", "still_indexed")
                    put("metadata_json", "not-json")
                    put("created_at", "2026-12-28T10:00:04Z")
                })
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        v5Helper.writableDatabase.close()
        v5Helper.close()

        val v6Helper = AgyntDbHelper(context)
        try {
            assertEquals(AgyntDbHelper.SCHEMA_VERSION, v6Helper.readableDatabase.version)
            val store = ConversationStore(v6Helper)
            assertEquals(1, store.searchConversations("V5BackfillTool").size)
            assertEquals(1, store.searchConversations("AtlasHost").size)
            assertEquals(1, store.searchConversations("still_indexed").size)
            assertTrue(store.searchConversations("null").isEmpty())
        } finally {
            v6Helper.close()
        }
    }

    @Test
    fun syncsIndexOnUpsertRenameReplaceDeleteAndFiltersByMode() {
        val (helper, store) = newStore()
        try {
            val assistantConvo = ConversationRecord(
                conversationId = "c-assistant",
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/root/agynt",
                title = "Morning notes",
                preview = "Check calendar",
                isPinned = true,
                updatedAt = "2026-12-29T01:00:00Z",
                createdAt = "2026-12-29T01:00:00Z",
            )
            val sshConvo = ConversationRecord(
                conversationId = "c-ssh",
                mode = ConversationRecord.MODE_PROJECT_SSH,
                workspacePath = "/home/dev/agynt",
                title = "workstation · agynt",
                preview = "Run gradle tests",
                updatedAt = "2026-12-29T02:00:00Z",
                createdAt = "2026-12-29T02:00:00Z",
            )
            val cloudConvo = ConversationRecord(
                conversationId = "c-cloud",
                mode = ConversationRecord.MODE_PROJECT_CLOUD,
                workspacePath = "agynt-cloud",
                title = "Cloud refactor",
                preview = "FTS indexing",
                updatedAt = "2026-12-29T03:00:00Z",
                createdAt = "2026-12-29T03:00:00Z",
            )

            store.upsertConversation(assistantConvo)
            store.upsertConversation(sshConvo)
            store.upsertConversation(cloudConvo)

            store.replaceMessages(
                "c-assistant",
                listOf(
                    TimelineItem.UserMessage("u1", "Remind me about the kubernetes deploy checklist"),
                    TimelineItem.AssistantMessage("a1", "Your kubernetes checklist is saved in notes."),
                ),
            )
            store.replaceMessages(
                "c-ssh",
                listOf(
                    TimelineItem.UserMessage("u2", "Fix the kubernetes helm chart"),
                    TimelineItem.AssistantMessage("a2", "Updated helm values for kubernetes."),
                ),
            )
            store.replaceMessages(
                "c-cloud",
                listOf(
                    TimelineItem.AssistantMessage("a3", "Cloud kubernetes runner is green."),
                ),
            )

            // Search across all modes
            val allHits = store.searchConversations("kubernetes", ChatModeFilter.ALL)
            assertEquals(listOf("c-assistant", "c-cloud", "c-ssh"), allHits.map { it.conversation.conversationId })

            // Filter Assistant only
            val assistantHits = store.searchConversations("kubernetes", ChatModeFilter.ASSISTANT)
            assertEquals(listOf("c-assistant"), assistantHits.map { it.conversation.conversationId })

            // Filter Projects only (SSH + Cloud)
            val projectHits = store.searchConversations("kubernetes", ChatModeFilter.PROJECTS)
            assertEquals(listOf("c-cloud", "c-ssh"), projectHits.map { it.conversation.conversationId })

            // Rename updates search index
            store.updateTitle("c-ssh", "workstation · terraform-ops")
            val renamedHits = store.searchConversations("terraform", ChatModeFilter.PROJECTS)
            assertEquals(listOf("c-ssh"), renamedHits.map { it.conversation.conversationId })

            // Replacing messages removes old terms from search index
            store.replaceMessages("c-ssh", listOf(TimelineItem.AssistantMessage("a2-new", "Switched to nomad.")))
            val afterReplace = store.searchConversations("kubernetes", ChatModeFilter.PROJECTS)
            assertEquals(listOf("c-cloud"), afterReplace.map { it.conversation.conversationId })

            // Deleting conversation removes it from search index
            store.deleteConversation("c-cloud")
            val afterDelete = store.searchConversations("kubernetes", ChatModeFilter.ALL)
            assertEquals(listOf("c-assistant"), afterDelete.map { it.conversation.conversationId })
        } finally {
            helper.close()
        }
    }

    @Test
    fun fts4FallbackWorksWithUnicode61Tokenizer() {
        val (helper, store) = newStore()
        try {
            val db = helper.writableDatabase
            db.execSQL("DROP TABLE IF EXISTS search_index")
            helper.createV3SearchIndex(db, forceFts4 = true)
            assertFalse(helper.isUsingFts5(db))

            store.upsertConversation(
                ConversationRecord(
                    conversationId = "fts4-1",
                    mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                    workspacePath = "/root/agynt",
                    title = "API 26 Compatibility",
                    updatedAt = "2026-12-29T04:00:00Z",
                    createdAt = "2026-12-29T04:00:00Z",
                ),
            )
            store.replaceMessages(
                "fts4-1",
                listOf(TimelineItem.AssistantMessage("a1", "FTS4 unicode61 handles café and sqlite-migration cleanly.")),
            )

            val hits = store.searchConversations("cafe", ChatModeFilter.ALL)
            assertEquals(1, hits.size)
            assertEquals("fts4-1", hits.first().conversation.conversationId)

            val punctuated = store.searchConversations(""""sqlite-migration" : *""", ChatModeFilter.ALL)
            assertEquals(1, punctuated.size)

            val operatorsOnly = store.searchConversations("""AND OR NOT "unclosed : *""", ChatModeFilter.ALL)
            assertEquals(0, operatorsOnly.size)
        } finally {
            helper.close()
        }
    }

    @Test
    fun sanitizerHandlesPunctuationAndSnippets() {
        assertEquals("sqlite* migration*", FtsQuerySanitizer.buildFtsMatchQuery("sqlite-migration!"))
        assertEquals("and* or* not*", FtsQuerySanitizer.buildFtsMatchQuery("AND OR NOT"))
        assertEquals("", FtsQuerySanitizer.buildFtsMatchQuery("   ---   "))

        val snippet = FtsQuerySanitizer.extractSnippet(
            plainText = "This is a long introductory paragraph about Android storage before we mention the sqlite migration strategy in the middle of the text and continue with more details.",
            terms = listOf("sqlite", "migration"),
            maxChars = 80,
        )
        assertTrue(snippet.contains("sqlite migration", ignoreCase = true))
        assertTrue(snippet.length <= 82)
    }

    @Test
    fun globalSearchAcrossTenThousandMessagesCompletesUnder100Ms() {
        val (helper, store) = newStore()
        try {
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                for (c in 1..20) {
                    db.insert("conversations", null, ContentValues().apply {
                        put("conversation_id", "perf-$c")
                        put("mode", if (c % 2 == 0) ConversationRecord.MODE_PROJECT_SSH else ConversationRecord.MODE_ASSISTANT_LOCAL)
                        put("workspace_path", "/root/agynt")
                        put("title", "Conversation $c")
                        put("preview", "Preview $c")
                        put("updated_at", "2026-12-29T00:%02d:00Z".format(c))
                        put("created_at", "2026-12-29T00:%02d:00Z".format(c))
                    })
                    db.insert("search_index", null, ContentValues().apply {
                        put("conversation_id", "perf-$c")
                        put("message_seq", 0)
                        put("role", "title")
                        put("title", "Conversation $c")
                        put("body", "Preview $c")
                    })
                }
                // Insert 10,000 messages (500 per conversation), with a unique needle in 3 conversations
                for (i in 1..10_000) {
                    val convIdx = ((i - 1) % 20) + 1
                    val seq = ((i - 1) / 20) + 1
                    val body = if (i == 4200 || i == 7777 || i == 9999) {
                        "Important needle_quantum_index_token discovered at message $i."
                    } else {
                        "Routine conversation message number $i discussing daily schedule and notes."
                    }
                    db.insert("messages", null, ContentValues().apply {
                        put("conversation_id", "perf-$convIdx")
                        put("seq", seq)
                        put("role", "assistant")
                        put("content_markdown", body)
                        put("metadata_json", """{"id":"m_$i"}""")
                        put("created_at", "2026-12-29T01:00:00Z")
                    })
                    db.insert("search_index", null, ContentValues().apply {
                        put("conversation_id", "perf-$convIdx")
                        put("message_seq", seq)
                        put("role", "assistant")
                        put("title", "")
                        put("body", body)
                    })
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }

            // Warm query plan once, then measure
            store.searchConversations("needle_quantum_index_token", ChatModeFilter.ALL)

            val startNs = System.nanoTime()
            val hits = store.searchConversations("needle_quantum_index_token", ChatModeFilter.ALL)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertEquals(3, hits.size)
            assertTrue("Expected FTS search over 10,000 messages < 100ms, took ${elapsedMs}ms", elapsedMs < 100L)
        } finally {
            helper.close()
        }
    }

    @Test
    fun syncMessagesKeepsFtsSearchAccurateAcrossAppendUpdateAndTruncate() {
        val helper = AgyntDbHelper(ApplicationProvider.getApplicationContext())
        try {
            val store = ConversationStore(helper)
            store.upsertConversation(
                ConversationRecord(
                    conversationId = "conv-sync-fts",
                    mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                    workspacePath = "/root/agynt",
                    title = "Sync FTS Test",
                    preview = "Start",
                    updatedAt = "2026-12-29T00:00:00Z",
                    createdAt = "2026-12-29T00:00:00Z",
                ),
            )

            // Append
            val v1 = listOf(
                TimelineItem.UserMessage(id = "u1", text = "Explain alpha_signal"),
                TimelineItem.AssistantMessage(id = "a1", text = "Initial beta_token"),
            )
            store.syncMessages("conv-sync-fts", v1)
            assertEquals(1, store.searchConversations("alpha_signal").size)
            assertEquals(1, store.searchConversations("beta_token").size)

            // In-place streaming update
            val v2 = listOf(
                TimelineItem.UserMessage(id = "u1", text = "Explain alpha_signal"),
                TimelineItem.AssistantMessage(id = "a1", text = "Final gamma_token"),
            )
            store.syncMessages("conv-sync-fts", v2)
            assertTrue(store.searchConversations("beta_token").isEmpty())
            assertEquals(1, store.searchConversations("gamma_token").size)

            // Mid-list tool update + append
            val v3 = v2 + listOf(
                TimelineItem.ToolCallBlock(
                    id = "t1",
                    toolCallId = "tc1",
                    title = "delta_tool",
                    kind = "other",
                    status = "running",
                    detail = "",
                ),
            )
            store.syncMessages("conv-sync-fts", v3)
            assertEquals(1, store.searchConversations("delta_tool").size)

            // Truncate
            store.syncMessages("conv-sync-fts", v2.take(1))
            assertTrue(store.searchConversations("gamma_token").isEmpty())
            assertTrue(store.searchConversations("delta_tool").isEmpty())
            assertEquals(1, store.searchConversations("alpha_signal").size)
        } finally {
            helper.close()
        }
    }

    private fun readSearchIndexRowMap(db: SQLiteDatabase): Map<Pair<String, Int>, Long> {
        val map = mutableMapOf<Pair<String, Int>, Long>()
        db.rawQuery("SELECT conversation_id, message_seq, rowid FROM search_index", null).use { c ->
            while (c.moveToNext()) {
                map[c.getString(0) to c.getInt(1)] = c.getLong(2)
            }
        }
        return map
    }

    private fun readSearchIndexMapTable(db: SQLiteDatabase): Map<Pair<String, Int>, Long> {
        val map = mutableMapOf<Pair<String, Int>, Long>()
        db.rawQuery("SELECT conversation_id, message_seq, fts_rowid FROM search_index_map", null).use { c ->
            while (c.moveToNext()) {
                map[c.getString(0) to c.getInt(1)] = c.getLong(2)
            }
        }
        return map
    }

    private fun explainQueryPlan(db: SQLiteDatabase, sql: String, args: Array<String>): List<String> {
        val details = mutableListOf<String>()
        db.rawQuery("EXPLAIN QUERY PLAN $sql", args).use { c ->
            val detailIdx = c.getColumnIndex("detail").takeIf { it >= 0 } ?: (c.columnCount - 1)
            while (c.moveToNext()) {
                details.add(c.getString(detailIdx).orEmpty())
            }
        }
        return details
    }

    @Test
    fun upgradeFromV8ToV9CreatesAndPopulatesSearchIndexMapIdempotently() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase(AgyntDbHelper.DB_NAME)

        val v8Helper = object : SQLiteOpenHelper(context, AgyntDbHelper.DB_NAME, null, 8) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE conversations (conversation_id TEXT PRIMARY KEY, mode TEXT NOT NULL, host_id TEXT, project_id TEXT, acp_session_id TEXT, workspace_path TEXT NOT NULL, title TEXT NOT NULL, preview TEXT NOT NULL DEFAULT '', status TEXT NOT NULL DEFAULT 'idle', model_id TEXT, thought_level TEXT, agent_id TEXT, parent_conversation_id TEXT, is_pinned INTEGER NOT NULL DEFAULT 0, updated_at TEXT NOT NULL, created_at TEXT NOT NULL)")
                db.execSQL("CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, conversation_id TEXT NOT NULL, seq INTEGER NOT NULL, role TEXT NOT NULL, content_markdown TEXT NOT NULL DEFAULT '', metadata_json TEXT NOT NULL DEFAULT '{}', created_at TEXT NOT NULL)")
                db.execSQL("CREATE TABLE composer_drafts (conversation_id TEXT PRIMARY KEY, draft_text TEXT NOT NULL DEFAULT '', attachments_json TEXT NOT NULL DEFAULT '[]', updated_at TEXT NOT NULL)")
                val fts5Ok = runCatching {
                    db.execSQL(
                        """
                        CREATE VIRTUAL TABLE search_index USING fts5(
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
                if (!fts5Ok) {
                    db.execSQL(
                        """
                        CREATE VIRTUAL TABLE search_index USING fts4(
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
                db.insert("conversations", null, ContentValues().apply {
                    put("conversation_id", "c-v8")
                    put("mode", ConversationRecord.MODE_ASSISTANT_LOCAL)
                    put("workspace_path", "/root/agynt")
                    put("title", "V8 Header Title")
                    put("preview", "V8 Preview")
                    put("updated_at", "2026-12-28T10:00:00Z")
                    put("created_at", "2026-12-28T10:00:00Z")
                })
                db.insert("search_index", null, ContentValues().apply {
                    put("conversation_id", "c-v8")
                    put("message_seq", 0)
                    put("role", "title")
                    put("title", "V8 Header Title")
                    put("body", "V8 Preview")
                })
                db.insert("messages", null, ContentValues().apply {
                    put("conversation_id", "c-v8")
                    put("seq", 1)
                    put("role", "user")
                    put("content_markdown", "First v8 message alpha_v8")
                    put("metadata_json", """{"id":"u1"}""")
                    put("created_at", "2026-12-28T10:00:01Z")
                })
                db.insert("search_index", null, ContentValues().apply {
                    put("conversation_id", "c-v8")
                    put("message_seq", 1)
                    put("role", "user")
                    put("title", "")
                    put("body", "First v8 message alpha_v8")
                })
                db.insert("messages", null, ContentValues().apply {
                    put("conversation_id", "c-v8")
                    put("seq", 2)
                    put("role", "assistant")
                    put("content_markdown", "Second v8 message beta_v8")
                    put("metadata_json", """{"id":"a1"}""")
                    put("created_at", "2026-12-28T10:00:02Z")
                })
                db.insert("search_index", null, ContentValues().apply {
                    put("conversation_id", "c-v8")
                    put("message_seq", 2)
                    put("role", "assistant")
                    put("title", "")
                    put("body", "Second v8 message beta_v8")
                })
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        v8Helper.writableDatabase.close()
        v8Helper.close()

        val v9Helper = AgyntDbHelper(context)
        try {
            val db = v9Helper.writableDatabase
            assertEquals(AgyntDbHelper.SCHEMA_VERSION, db.version)
            assertTrue(v9Helper.tableExists(db, "search_index_map"))

            val expectedMap = readSearchIndexRowMap(db)
            val actualMap = readSearchIndexMapTable(db)
            assertEquals("Expected header + 2 messages mapped", 3, actualMap.size)
            assertEquals(expectedMap, actualMap)
            assertTrue(("c-v8" to 0) in actualMap)
            assertTrue(("c-v8" to 1) in actualMap)
            assertTrue(("c-v8" to 2) in actualMap)

            // Idempotent downgrade + re-upgrade preserves data and mapping
            v9Helper.onDowngrade(db, AgyntDbHelper.SCHEMA_VERSION, 8)
            v9Helper.onUpgrade(db, 8, AgyntDbHelper.SCHEMA_VERSION)
            assertEquals(readSearchIndexRowMap(db), readSearchIndexMapTable(db))

            val store = ConversationStore(v9Helper)
            assertEquals(2, store.loadMessages("c-v8").size)
            store.updateTitle("c-v8", "Renamed V9 Title")
            assertTrue(store.searchConversations("V8 Header Title").isEmpty())
            assertEquals(1, store.searchConversations("Renamed V9 Title").size)
            assertEquals(readSearchIndexRowMap(db), readSearchIndexMapTable(db))

            store.deleteConversation("c-v8")
            assertTrue(readSearchIndexRowMap(db).isEmpty())
            assertTrue(readSearchIndexMapTable(db).isEmpty())
        } finally {
            v9Helper.close()
        }
    }

    @Test
    fun explainQueryPlanUsesIndexedSearchIndexMapWithZeroFullSearchIndexScans() {
        fun verifyPlans(forceFts4: Boolean) {
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            context.deleteDatabase(AgyntDbHelper.DB_NAME)
            val helper = AgyntDbHelper(context)
            try {
                val db = helper.writableDatabase
                if (forceFts4) {
                    db.execSQL("DROP TABLE IF EXISTS search_index")
                    helper.createV3SearchIndex(db, forceFts4 = true)
                    assertFalse(helper.isUsingFts5(db))
                }

                val mapLookupQueries = listOf(
                    "loadMessages/syncMessages cold-cache" to (ConversationStore.SQL_LOAD_MESSAGE_FTS_ROWIDS to arrayOf("c1")),
                    "lookupFtsRowId (header/single row)" to (ConversationStore.SQL_LOOKUP_FTS_ROWID to arrayOf("c1", "0")),
                )

                for ((label, queryAndArgs) in mapLookupQueries) {
                    val (sql, args) = queryAndArgs
                    val plan = explainQueryPlan(db, sql, args)
                    val joined = plan.joinToString(" | ")
                    assertTrue(
                        "[$label, forceFts4=$forceFts4] Expected SEARCH search_index_map USING INDEX, got: $joined",
                        plan.any { it.contains("SEARCH search_index_map USING", ignoreCase = true) && it.contains("INDEX", ignoreCase = true) },
                    )
                    assertFalse(
                        "[$label, forceFts4=$forceFts4] Unexpected full scan of search_index: $joined",
                        plan.any { it.contains("SCAN search_index", ignoreCase = true) },
                    )
                }

                val deleteQueries = listOf(
                    "deleteConversation" to (ConversationStore.SQL_DELETE_CONVERSATION_FTS_ROWS to arrayOf("c1")),
                    "replaceMessages/forceFullRewrite" to (ConversationStore.SQL_DELETE_CONVERSATION_MESSAGE_FTS_ROWS to arrayOf("c1")),
                    "syncMessages truncate" to (ConversationStore.SQL_DELETE_TRUNCATED_FTS_ROWS to arrayOf("c1", "5")),
                    "deleteByRowId" to (ConversationStore.SQL_DELETE_FTS_BY_ROWID to arrayOf("1")),
                )

                for ((label, queryAndArgs) in deleteQueries) {
                    val (sql, args) = queryAndArgs
                    val deletePlan = explainQueryPlan(db, sql, args)
                    val deleteJoined = deletePlan.joinToString(" | ")
                    if (sql.contains("search_index_map")) {
                        assertTrue(
                            "[$label, forceFts4=$forceFts4] Expected SEARCH search_index_map USING INDEX, got: $deleteJoined",
                            deletePlan.any { it.contains("SEARCH search_index_map USING", ignoreCase = true) && it.contains("INDEX", ignoreCase = true) },
                        )
                    }
                    // Full virtual-table scan is "VIRTUAL TABLE INDEX 0:" with nothing after the colon.
                    // Rowid lookup is "VIRTUAL TABLE INDEX 0:=" (FTS5) or "VIRTUAL TABLE INDEX 1:" (FTS4).
                    val isFullFtsScan = deletePlan.any { line ->
                        line.contains("VIRTUAL TABLE INDEX 0:", ignoreCase = true) &&
                            !line.contains("VIRTUAL TABLE INDEX 0:=", ignoreCase = true)
                    }
                    assertFalse(
                        "[$label, forceFts4=$forceFts4] Expected rowid lookup, got full FTS scan: $deleteJoined",
                        isFullFtsScan,
                    )
                }
            } finally {
                helper.close()
            }
        }

        verifyPlans(forceFts4 = false)
        verifyPlans(forceFts4 = true)
    }

    @Test
    fun fts4ModeSupportsFullStoreLifecycleWithSearchIndexMap() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase(AgyntDbHelper.DB_NAME)
        val helper = AgyntDbHelper(context)
        try {
            val db = helper.writableDatabase
            db.execSQL("DROP TABLE IF EXISTS search_index")
            helper.createV3SearchIndex(db, forceFts4 = true)
            helper.backfillSearchIndex(db)
            assertFalse(helper.isUsingFts5(db))

            val store = ConversationStore(helper)
            store.upsertConversation(
                ConversationRecord(
                    conversationId = "fts4-life",
                    mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                    workspacePath = "/root/agynt",
                    title = "Initial FTS4 Title",
                    preview = "Start",
                    updatedAt = "2026-12-29T04:00:00Z",
                    createdAt = "2026-12-29T04:00:00Z",
                ),
            )
            store.syncMessages(
                "fts4-life",
                listOf(
                    TimelineItem.UserMessage("u1", "first_fts4_term"),
                    TimelineItem.AssistantMessage("a1", "second_fts4_term"),
                    TimelineItem.AssistantMessage("a2", "third_fts4_term"),
                ),
            )
            assertEquals(readSearchIndexRowMap(db), readSearchIndexMapTable(db))

            // Cold store reload + truncate + update + rename + replace + delete
            val coldStore = ConversationStore(helper)
            assertEquals(3, coldStore.loadMessages("fts4-life").size)
            coldStore.syncMessages(
                "fts4-life",
                listOf(
                    TimelineItem.UserMessage("u1", "first_fts4_term"),
                    TimelineItem.AssistantMessage("a1", "updated_fts4_term"),
                ),
            )
            assertTrue(coldStore.searchConversations("second_fts4_term").isEmpty())
            assertTrue(coldStore.searchConversations("third_fts4_term").isEmpty())
            assertEquals(1, coldStore.searchConversations("updated_fts4_term").size)
            assertEquals(readSearchIndexRowMap(db), readSearchIndexMapTable(db))

            coldStore.updateTitle("fts4-life", "Renamed FTS4 Title")
            assertTrue(coldStore.searchConversations("Initial FTS4 Title").isEmpty())
            assertEquals(1, coldStore.searchConversations("Renamed FTS4 Title").size)
            assertEquals(readSearchIndexRowMap(db), readSearchIndexMapTable(db))

            coldStore.replaceMessages("fts4-life", listOf(TimelineItem.UserMessage("u2", "replaced_fts4_term")))
            assertTrue(coldStore.searchConversations("first_fts4_term").isEmpty())
            assertEquals(1, coldStore.searchConversations("replaced_fts4_term").size)
            assertEquals(readSearchIndexRowMap(db), readSearchIndexMapTable(db))

            coldStore.deleteConversation("fts4-life")
            assertTrue(readSearchIndexRowMap(db).isEmpty())
            assertTrue(readSearchIndexMapTable(db).isEmpty())
        } finally {
            helper.close()
        }
    }

    @Test
    fun benchmark200Conversations50MessagesFtsMapVsFullScan() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase(AgyntDbHelper.DB_NAME)
        val helper = AgyntDbHelper(context)
        try {
            val db = helper.writableDatabase
            val store = ConversationStore(helper)
            val convCount = 200
            val msgsPerConv = 50
            val filler = "x".repeat(1_950)

            db.rawQuery("PRAGMA synchronous=OFF", null).use { }
            db.beginTransaction()
            try {
                val convStmt = db.compileStatement(
                    "INSERT INTO conversations(conversation_id, mode, workspace_path, title, preview, updated_at, created_at) VALUES (?, ?, '/root/agynt', ?, ?, '2026-12-29T00:00:00Z', '2026-12-29T00:00:00Z')",
                )
                val msgStmt = db.compileStatement(
                    "INSERT INTO messages(conversation_id, seq, role, content_markdown, metadata_json, created_at) VALUES (?, ?, 'assistant', ?, ?, '2026-12-29T00:00:00Z')",
                )
                val ftsStmt = db.compileStatement(
                    "INSERT INTO search_index(conversation_id, message_seq, role, title, body) VALUES (?, ?, ?, ?, ?)",
                )
                val mapStmt = db.compileStatement(
                    "INSERT OR REPLACE INTO search_index_map(conversation_id, message_seq, fts_rowid) VALUES (?, ?, ?)",
                )
                try {
                    for (c in 1..convCount) {
                        val convId = "bench-$c"
                        convStmt.clearBindings()
                        convStmt.bindString(1, convId)
                        convStmt.bindString(2, ConversationRecord.MODE_ASSISTANT_LOCAL)
                        convStmt.bindString(3, "Bench Conversation $c")
                        convStmt.bindString(4, "Preview $c")
                        convStmt.executeInsert()

                        ftsStmt.clearBindings()
                        ftsStmt.bindString(1, convId)
                        ftsStmt.bindLong(2, 0L)
                        ftsStmt.bindString(3, "title")
                        ftsStmt.bindString(4, "Bench Conversation $c")
                        ftsStmt.bindString(5, "Preview $c")
                        val headerRowId = ftsStmt.executeInsert()

                        mapStmt.clearBindings()
                        mapStmt.bindString(1, convId)
                        mapStmt.bindLong(2, 0L)
                        mapStmt.bindLong(3, headerRowId)
                        mapStmt.executeInsert()

                        for (s in 1..msgsPerConv) {
                            val body = "conv_${c}_msg_${s}_$filler"
                            msgStmt.clearBindings()
                            msgStmt.bindString(1, convId)
                            msgStmt.bindLong(2, s.toLong())
                            msgStmt.bindString(3, body)
                            msgStmt.bindString(4, """{"id":"m_${c}_$s"}""")
                            msgStmt.executeInsert()

                            ftsStmt.clearBindings()
                            ftsStmt.bindString(1, convId)
                            ftsStmt.bindLong(2, s.toLong())
                            ftsStmt.bindString(3, "assistant")
                            ftsStmt.bindString(4, "")
                            ftsStmt.bindString(5, body)
                            val msgRowId = ftsStmt.executeInsert()

                            mapStmt.clearBindings()
                            mapStmt.bindString(1, convId)
                            mapStmt.bindLong(2, s.toLong())
                            mapStmt.bindLong(3, msgRowId)
                            mapStmt.executeInsert()
                        }
                    }
                } finally {
                    convStmt.close()
                    msgStmt.close()
                    ftsStmt.close()
                    mapStmt.close()
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }

            // Confirm 10,200 FTS rows (200 headers + 10,000 messages)
            val totalFtsRows = db.rawQuery("SELECT COUNT(*) FROM search_index", null).use { c ->
                c.moveToFirst(); c.getInt(0)
            }
            assertEquals(10_200, totalFtsRows)

            val runs = 11

            // 1. loadMessages FTS metadata lookup: legacy unindexed scan vs indexed search_index_map lookup
            val loadLegacyNs = LongArray(runs)
            val loadIndexedNs = LongArray(runs)
            repeat(3) {
                db.rawQuery("SELECT rowid, message_seq FROM search_index WHERE conversation_id = ? AND message_seq > 0", arrayOf("bench-100")).use { c -> while (c.moveToNext()) {} }
                db.rawQuery(ConversationStore.SQL_LOAD_MESSAGE_FTS_ROWIDS, arrayOf("bench-100")).use { c -> while (c.moveToNext()) {} }
            }
            for (r in 0 until runs) {
                val target = "bench-${50 + r}"
                val t0 = System.nanoTime()
                db.rawQuery(
                    "SELECT rowid, message_seq FROM search_index WHERE conversation_id = ? AND message_seq > 0",
                    arrayOf(target),
                ).use { c -> while (c.moveToNext()) {} }
                loadLegacyNs[r] = System.nanoTime() - t0

                val t1 = System.nanoTime()
                db.rawQuery(ConversationStore.SQL_LOAD_MESSAGE_FTS_ROWIDS, arrayOf(target)).use { c ->
                    while (c.moveToNext()) {}
                }
                loadIndexedNs[r] = System.nanoTime() - t1
            }

            // 2. replaceMessages FTS delete step: legacy unindexed delete vs indexed map+rowid delete
            val replaceLegacyNs = LongArray(runs)
            val replaceIndexedNs = LongArray(runs)
            for (r in 0 until runs) {
                val legacyTarget = "bench-${1 + r}"
                val t0 = System.nanoTime()
                db.beginTransaction()
                try {
                    db.delete("search_index", "conversation_id = ? AND message_seq > 0", arrayOf(legacyTarget))
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                replaceLegacyNs[r] = System.nanoTime() - t0

                val indexedTarget = "bench-${20 + r}"
                val t1 = System.nanoTime()
                db.beginTransaction()
                try {
                    db.execSQL(ConversationStore.SQL_DELETE_CONVERSATION_MESSAGE_FTS_ROWS, arrayOf(indexedTarget))
                    db.delete("search_index_map", "conversation_id = ? AND message_seq > 0", arrayOf(indexedTarget))
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                replaceIndexedNs[r] = System.nanoTime() - t1
            }

            // 3. deleteConversation FTS delete step: legacy unindexed delete vs indexed map+rowid delete
            val deleteLegacyNs = LongArray(runs)
            val deleteIndexedNs = LongArray(runs)
            for (r in 0 until runs) {
                val legacyTarget = "bench-${100 + r}"
                val t0 = System.nanoTime()
                db.beginTransaction()
                try {
                    db.delete("search_index", "conversation_id = ?", arrayOf(legacyTarget))
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                deleteLegacyNs[r] = System.nanoTime() - t0

                val indexedTarget = "bench-${150 + r}"
                val t1 = System.nanoTime()
                db.beginTransaction()
                try {
                    db.execSQL(ConversationStore.SQL_DELETE_CONVERSATION_FTS_ROWS, arrayOf(indexedTarget))
                    db.delete("search_index_map", "conversation_id = ?", arrayOf(indexedTarget))
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                deleteIndexedNs[r] = System.nanoTime() - t1
            }

            // 4. syncConversationHeaderIndex single-row FTS delete: legacy unindexed delete vs indexed lookup+rowid delete
            val headerLegacyNs = LongArray(runs)
            val headerIndexedNs = LongArray(runs)
            for (r in 0 until runs) {
                val legacyTarget = "bench-${70 + r}"
                val t0 = System.nanoTime()
                db.beginTransaction()
                try {
                    db.delete("search_index", "conversation_id = ? AND message_seq = 0", arrayOf(legacyTarget))
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                headerLegacyNs[r] = System.nanoTime() - t0

                val indexedTarget = "bench-${85 + r}"
                val t1 = System.nanoTime()
                db.beginTransaction()
                try {
                    val rowId = db.rawQuery(ConversationStore.SQL_LOOKUP_FTS_ROWID, arrayOf(indexedTarget, "0")).use { c ->
                        if (c.moveToFirst()) c.getLong(0) else null
                    }
                    if (rowId != null) {
                        db.delete("search_index", "rowid = ?", arrayOf(rowId.toString()))
                    }
                    db.delete("search_index_map", "conversation_id = ? AND message_seq = 0", arrayOf(indexedTarget))
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                headerIndexedNs[r] = System.nanoTime() - t1
            }

            loadLegacyNs.sort()
            loadIndexedNs.sort()
            replaceLegacyNs.sort()
            replaceIndexedNs.sort()
            deleteLegacyNs.sort()
            deleteIndexedNs.sort()
            headerLegacyNs.sort()
            headerIndexedNs.sort()

            val mid = runs / 2
            val loadLegacyUs = loadLegacyNs[mid] / 1_000L
            val loadIndexedUs = (loadIndexedNs[mid] / 1_000L).coerceAtLeast(1L)
            val replaceLegacyUs = replaceLegacyNs[mid] / 1_000L
            val replaceIndexedUs = (replaceIndexedNs[mid] / 1_000L).coerceAtLeast(1L)
            val deleteLegacyUs = deleteLegacyNs[mid] / 1_000L
            val deleteIndexedUs = (deleteIndexedNs[mid] / 1_000L).coerceAtLeast(1L)
            val headerLegacyUs = headerLegacyNs[mid] / 1_000L
            val headerIndexedUs = (headerIndexedNs[mid] / 1_000L).coerceAtLeast(1L)

            val loadSpeedup = loadLegacyUs.toDouble() / loadIndexedUs.toDouble()
            val replaceSpeedup = replaceLegacyUs.toDouble() / replaceIndexedUs.toDouble()
            val deleteSpeedup = deleteLegacyUs.toDouble() / deleteIndexedUs.toDouble()
            val headerSpeedup = headerLegacyUs.toDouble() / headerIndexedUs.toDouble()

            println(
                "BENCHMARK_FTS_ROWID_MAP_10200_ROWS: " +
                    "load_lookup(before=${loadLegacyUs}us, after=${loadIndexedUs}us, speedup=${"%.1f".format(loadSpeedup)}x) " +
                    "header_delete(before=${headerLegacyUs}us, after=${headerIndexedUs}us, speedup=${"%.1f".format(headerSpeedup)}x) " +
                    "replace_fts_delete(before=${replaceLegacyUs}us, after=${replaceIndexedUs}us, speedup=${"%.1f".format(replaceSpeedup)}x) " +
                    "delete_conversation(before=${deleteLegacyUs}us, after=${deleteIndexedUs}us, speedup=${"%.1f".format(deleteSpeedup)}x)",
            )

            assertTrue(
                "Expected >= 10x speedup for loadMessages FTS lookup (before=${loadLegacyUs}us, after=${loadIndexedUs}us, speedup=${"%.1f".format(loadSpeedup)}x)",
                loadSpeedup >= 10.0,
            )
            assertTrue(
                "Expected >= 10x speedup for single-row header FTS delete (before=${headerLegacyUs}us, after=${headerIndexedUs}us, speedup=${"%.1f".format(headerSpeedup)}x)",
                headerSpeedup >= 10.0,
            )
            assertTrue(
                "Expected >= 3x speedup for 50-row replaceMessages FTS delete (before=${replaceLegacyUs}us, after=${replaceIndexedUs}us, speedup=${"%.1f".format(replaceSpeedup)}x)",
                replaceSpeedup >= 3.0,
            )
            assertTrue(
                "Expected >= 3x speedup for 51-row deleteConversation FTS delete (before=${deleteLegacyUs}us, after=${deleteIndexedUs}us, speedup=${"%.1f".format(deleteSpeedup)}x)",
                deleteSpeedup >= 3.0,
            )
        } finally {
            helper.close()
        }
    }
}
