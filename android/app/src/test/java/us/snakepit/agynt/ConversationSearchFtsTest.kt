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
}
