package us.snakepit.agynt

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.ReminderStore
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.mcp.AndroidPhoneToolBackend
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class RemoteHostStoreTest {

    @Test
    fun managesHostsPinnedProjectsCascadeDeleteAndHandoffCardPersistence() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        val hostStore = RemoteHostStore(helper)
        val convStore = ConversationStore(helper)
        try {
            val host = RemoteHostRecord(
                hostId = "h_devbox",
                label = "Devbox",
                hostname = "devbox.tail.ts.net",
                port = 2222,
                username = "dev",
                authType = RemoteHostRecord.AUTH_ED25519_GENERATED,
                vaultKeyRef = "vault_h_devbox",
                agyBinPath = "/home/dev/.local/bin/agy",
                defaultWorkspace = "~/projects",
                createdAt = "2026-12-29T01:00:00Z",
            )
            hostStore.upsertHost(host)
            assertEquals("Devbox", hostStore.getHost("h_devbox")?.label)
            assertEquals(1, hostStore.listHosts().size)

            hostStore.updateHostFingerprint("h_devbox", "SHA256:abc123")
            assertEquals("SHA256:abc123", hostStore.getHost("h_devbox")?.hostKeySha256)

            hostStore.updateHostVerification(
                hostId = "h_devbox",
                hostKeySha256 = "SHA256:def456",
                agyBinPath = "/usr/local/bin/agy",
                agyVersion = "1.6.5",
                verifiedAt = "2026-12-29T02:00:00Z",
            )
            val updated = hostStore.getHost("h_devbox")!!
            assertEquals("SHA256:def456", updated.hostKeySha256)
            assertEquals("/usr/local/bin/agy", updated.agyBinPath)
            assertEquals("1.6.5", updated.agyVersion)

            val proj = PinnedProjectRecord(
                projectId = "p_agynt",
                hostId = "h_devbox",
                label = "Agynt",
                workspacePath = "~/projects/agynt",
                defaultAttachMode = PinnedProjectRecord.ATTACH_SERVER_DETACHED,
                lastUsedAt = "2026-12-29T02:00:00Z",
            )
            hostStore.upsertProject(proj)
            assertEquals("Agynt", hostStore.getProject("p_agynt")?.label)
            assertEquals(1, hostStore.listProjects("h_devbox").size)

            hostStore.touchProject("p_agynt", "2026-12-29T03:00:00Z")
            assertEquals("2026-12-29T03:00:00Z", hostStore.getProject("p_agynt")?.lastUsedAt)

            // HandoffCard round-trip in ConversationStore
            convStore.upsertConversation(
                ConversationRecord(
                    conversationId = "c_local",
                    mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                    workspacePath = "/root/agynt",
                    title = "Local Chat",
                    updatedAt = "2026-12-29T03:00:00Z",
                    createdAt = "2026-12-29T03:00:00Z",
                ),
            )
            convStore.upsertConversation(
                ConversationRecord(
                    conversationId = "c_remote",
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hostId = "h_devbox",
                    projectId = "p_agynt",
                    workspacePath = "~/projects/agynt",
                    title = "Remote Fix",
                    updatedAt = "2026-12-29T03:01:00Z",
                    createdAt = "2026-12-29T03:01:00Z",
                ),
            )
            convStore.replaceMessages(
                "c_local",
                listOf(
                    TimelineItem.UserMessage("u1", "Fix tests on devbox"),
                    TimelineItem.HandoffCard(
                        id = "ho_1",
                        targetConversationId = "c_remote",
                        hostLabel = "Devbox",
                        workspacePath = "~/projects/agynt",
                        promptPreview = "Run ./gradlew test and fix failures",
                        status = "started",
                    ),
                ),
            )
            val messages = convStore.loadMessages("c_local")
            assertEquals(2, messages.size)
            val card = messages[1] as TimelineItem.HandoffCard
            assertEquals("c_remote", card.targetConversationId)
            assertEquals("Devbox", card.hostLabel)
            assertEquals("~/projects/agynt", card.workspacePath)
            assertEquals("Run ./gradlew test and fix failures", card.promptPreview)
            assertEquals("started", card.status)

            // Deleting host cascades to pinned_projects and sets conversations.host_id to NULL
            assertTrue(hostStore.deleteHost("h_devbox"))
            assertNull(hostStore.getHost("h_devbox"))
            assertNull(hostStore.getProject("p_agynt"))
            assertTrue(hostStore.listProjects().isEmpty())
            assertNull(convStore.getConversation("c_remote")?.hostId)
        } finally {
            helper.close()
        }
    }

    @Test
    fun schemaUpgradeCreatesPinnedProjectsHostUsedIndexAndExplainQueryPlanUsesIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // Create a legacy v2 database without idx_pinned_projects_host_used
        val rawDb = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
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
            rawDb.execSQL(
                """
                CREATE TABLE pinned_projects (
                    project_id TEXT PRIMARY KEY,
                    target_type TEXT NOT NULL,
                    host_id TEXT,
                    label TEXT NOT NULL,
                    workspace_path TEXT NOT NULL,
                    default_agent TEXT,
                    default_model TEXT,
                    default_attach_mode TEXT NOT NULL DEFAULT 'acp_direct',
                    last_used_at TEXT NOT NULL
                )
                """.trimIndent(),
            )
            rawDb.execSQL(
                """
                INSERT INTO remote_hosts (host_id, label, hostname, port, username, auth_type, created_at)
                VALUES ('h1', 'Box1', 'box1.local', 22, 'dev', 'ed25519_generated', '2026-12-29T00:00:00Z')
                """.trimIndent(),
            )
            rawDb.execSQL(
                """
                INSERT INTO pinned_projects (project_id, target_type, host_id, label, workspace_path, last_used_at)
                VALUES ('p1', 'remote_ssh', 'h1', 'App', '~/app', '2026-12-29T01:00:00Z')
                """.trimIndent(),
            )
            rawDb.version = 2
        } finally {
            rawDb.close()
        }

        val helper = AgyntDbHelper(context)
        try {
            val db = helper.readableDatabase
            assertEquals(AgyntDbHelper.SCHEMA_VERSION, db.version)

            val hasIndex = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'idx_pinned_projects_host_used'",
                null,
            ).use { it.moveToFirst() }
            assertTrue("Expected idx_pinned_projects_host_used to exist after upgrade", hasIndex)

            val planDetails = mutableListOf<String>()
            db.rawQuery(
                "EXPLAIN QUERY PLAN SELECT * FROM pinned_projects WHERE host_id = ? ORDER BY last_used_at DESC",
                arrayOf("h1"),
            ).use { c ->
                val detailIdx = c.getColumnIndex("detail").takeIf { it >= 0 } ?: (c.columnCount - 1)
                while (c.moveToNext()) {
                    planDetails.add(c.getString(detailIdx))
                }
            }
            assertTrue(
                "Expected EXPLAIN QUERY PLAN to use idx_pinned_projects_host_used, got: $planDetails",
                planDetails.any { it.contains("idx_pinned_projects_host_used") },
            )

            // Existing data survived upgrade intact and share_memory_by_default defaults to true
            val store = RemoteHostStore(helper)
            assertEquals(listOf("p1"), store.listProjects("h1").map { it.projectId })
            val upgradedHost = store.getHost("h1")
            assertNotNull(upgradedHost)
            assertTrue("Expected share_memory_by_default to default to true after v2->v${AgyntDbHelper.SCHEMA_VERSION} upgrade", upgradedHost!!.shareMemoryByDefault)
        } finally {
            helper.close()
        }
    }

    @Test
    fun upsertHostAndUpsertProjectPreservePinnedProjectsAndConversationsWithoutCascadeLoss() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = AgyntDbHelper(context)
        val hostStore = RemoteHostStore(helper)
        val convStore = ConversationStore(helper)
        try {
            val host = RemoteHostRecord(
                hostId = "h_crit01",
                label = "Original Host",
                hostname = "orig.tail.ts.net",
                port = 22,
                username = "dev",
                authType = RemoteHostRecord.AUTH_ED25519_GENERATED,
                vaultKeyRef = "vault_crit01",
                hostKeySha256 = "SHA256:orig",
                agyBinPath = "/usr/local/bin/agy",
                defaultWorkspace = "~/code",
                shareMemoryByDefault = true,
                createdAt = "2026-12-29T01:00:00Z",
            )
            hostStore.upsertHost(host)

            val proj = PinnedProjectRecord(
                projectId = "p_crit01",
                hostId = "h_crit01",
                label = "Repo One",
                workspacePath = "~/code/repo1",
                defaultAttachMode = PinnedProjectRecord.ATTACH_ACP_DIRECT,
                lastUsedAt = "2026-12-29T01:05:00Z",
            )
            hostStore.upsertProject(proj)

            convStore.upsertConversation(
                ConversationRecord(
                    conversationId = "c_crit01",
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hostId = "h_crit01",
                    projectId = "p_crit01",
                    workspacePath = "~/code/repo1",
                    title = "SSH Session",
                    updatedAt = "2026-12-29T01:10:00Z",
                    createdAt = "2026-12-29T01:10:00Z",
                ),
            )

            // Edit / re-verify existing host via upsertHost()
            hostStore.upsertHost(
                host.copy(
                    label = "Edited Host",
                    port = 2222,
                    agyBinPath = "/opt/agy/bin/agy",
                    shareMemoryByDefault = false,
                    lastVerifiedAt = "2026-12-29T02:00:00Z",
                ),
            )

            val editedHost = hostStore.getHost("h_crit01")
            assertNotNull(editedHost)
            assertEquals("Edited Host", editedHost!!.label)
            assertEquals(2222, editedHost.port)
            assertFalse(editedHost.shareMemoryByDefault)

            // Both pinned_projects (ON DELETE CASCADE) and conversations.host_id (ON DELETE SET NULL) must survive intact
            val survivingProjects = hostStore.listProjects("h_crit01")
            assertEquals(listOf("p_crit01"), survivingProjects.map { it.projectId })
            val survivingConvo = convStore.getConversation("c_crit01")
            assertNotNull(survivingConvo)
            assertEquals("h_crit01", survivingConvo!!.hostId)
            assertEquals("p_crit01", survivingConvo.projectId)

            // Edit existing project via upsertProject() and verify project + conversation survive intact
            hostStore.upsertProject(
                proj.copy(
                    label = "Repo One Renamed",
                    defaultAttachMode = PinnedProjectRecord.ATTACH_SERVER_DETACHED,
                    lastUsedAt = "2026-12-29T03:00:00Z",
                ),
            )
            val editedProj = hostStore.getProject("p_crit01")
            assertNotNull(editedProj)
            assertEquals("Repo One Renamed", editedProj!!.label)
            assertEquals(PinnedProjectRecord.ATTACH_SERVER_DETACHED, editedProj.defaultAttachMode)
            assertEquals("p_crit01", convStore.getConversation("c_crit01")?.projectId)
        } finally {
            helper.close()
        }
    }

    @Test
    fun schemaUpgradeFromV3AddsShareMemoryColumnDefaultTrueAndIndexes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val rawDb = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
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
            rawDb.execSQL(
                """
                CREATE TABLE pinned_projects (
                    project_id TEXT PRIMARY KEY,
                    target_type TEXT NOT NULL,
                    host_id TEXT,
                    label TEXT NOT NULL,
                    workspace_path TEXT NOT NULL,
                    default_agent TEXT,
                    default_model TEXT,
                    default_attach_mode TEXT NOT NULL DEFAULT 'acp_direct',
                    last_used_at TEXT NOT NULL
                )
                """.trimIndent(),
            )
            rawDb.execSQL(
                """
                INSERT INTO remote_hosts (host_id, label, hostname, port, username, auth_type, created_at)
                VALUES ('h3', 'Box3', 'box3.local', 22, 'dev', 'ed25519_generated', '2026-12-29T00:00:00Z')
                """.trimIndent(),
            )
            rawDb.execSQL(
                """
                INSERT INTO pinned_projects (project_id, target_type, host_id, label, workspace_path, last_used_at)
                VALUES ('p3', 'remote_ssh', 'h3', 'Proj3', '~/p3', '2026-12-29T01:00:00Z')
                """.trimIndent(),
            )
            rawDb.version = 3
        } finally {
            rawDb.close()
        }

        val helper = AgyntDbHelper(context)
        try {
            val db = helper.readableDatabase
            assertEquals(AgyntDbHelper.SCHEMA_VERSION, db.version)
            val hasShareCol = db.rawQuery("PRAGMA table_info(remote_hosts)", null).use { c ->
                val idx = c.getColumnIndex("name")
                var found = false
                while (c.moveToNext()) {
                    if (idx >= 0 && c.getString(idx) == "share_memory_by_default") found = true
                }
                found
            }
            assertTrue("Expected share_memory_by_default column after v3 upgrade", hasShareCol)
            val hasIndex = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'idx_pinned_projects_host_used'",
                null,
            ).use { it.moveToFirst() }
            assertTrue("Expected idx_pinned_projects_host_used after v3 upgrade", hasIndex)

            val store = RemoteHostStore(helper)
            val host = store.getHost("h3")
            assertNotNull(host)
            assertTrue("Expected shareMemoryByDefault == true for upgraded v3 host", host!!.shareMemoryByDefault)
            assertEquals(listOf("p3"), store.listProjects("h3").map { it.projectId })
        } finally {
            helper.close()
        }
    }

    @Test
    fun schemaUpgradeFromV4WithoutIndexCreatesPinnedProjectsIndexAndShareMemoryColumn() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // Simulate a v4 DB that arrived via PR #31 branch without idx_pinned_projects_host_used or share_memory_by_default
        val rawDb = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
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
            rawDb.execSQL(
                """
                CREATE TABLE pinned_projects (
                    project_id TEXT PRIMARY KEY,
                    target_type TEXT NOT NULL,
                    host_id TEXT,
                    label TEXT NOT NULL,
                    workspace_path TEXT NOT NULL,
                    default_agent TEXT,
                    default_model TEXT,
                    default_attach_mode TEXT NOT NULL DEFAULT 'acp_direct',
                    last_used_at TEXT NOT NULL
                )
                """.trimIndent(),
            )
            rawDb.execSQL(
                """
                INSERT INTO remote_hosts (host_id, label, hostname, port, username, auth_type, created_at)
                VALUES ('h4', 'Box4', 'box4.local', 22, 'dev', 'ed25519_generated', '2026-12-29T00:00:00Z')
                """.trimIndent(),
            )
            rawDb.version = 4
        } finally {
            rawDb.close()
        }

        val helper = AgyntDbHelper(context)
        try {
            val db = helper.readableDatabase
            assertEquals(AgyntDbHelper.SCHEMA_VERSION, db.version)
            val hasIndex = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'idx_pinned_projects_host_used'",
                null,
            ).use { it.moveToFirst() }
            assertTrue("N1: Expected upgradeToV5 to create idx_pinned_projects_host_used for v4-without-index DB", hasIndex)

            val store = RemoteHostStore(helper)
            val host = store.getHost("h4")
            assertNotNull(host)
            assertTrue("Expected shareMemoryByDefault == true for upgraded v4 host", host!!.shareMemoryByDefault)
        } finally {
            helper.close()
        }
    }

    @Test
    fun schemaUpgradeFromV5ToV6CreatesAllSecondaryIndexes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val rawDb = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL("CREATE TABLE conversations (conversation_id TEXT PRIMARY KEY, mode TEXT NOT NULL, host_id TEXT, project_id TEXT, acp_session_id TEXT, workspace_path TEXT NOT NULL, title TEXT NOT NULL, preview TEXT NOT NULL DEFAULT '', status TEXT NOT NULL DEFAULT 'idle', model_id TEXT, thought_level TEXT, agent_id TEXT, parent_conversation_id TEXT, is_pinned INTEGER NOT NULL DEFAULT 0, updated_at TEXT NOT NULL, created_at TEXT NOT NULL)")
            rawDb.execSQL("CREATE TABLE inbox_items (item_id TEXT PRIMARY KEY, source TEXT NOT NULL, title TEXT NOT NULL, summary_markdown TEXT NOT NULL, conversation_id TEXT, is_read INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL)")
            rawDb.execSQL("CREATE TABLE reminders (reminder_id TEXT PRIMARY KEY, title TEXT NOT NULL, notes TEXT NOT NULL DEFAULT '', trigger_at_ms INTEGER NOT NULL, fired INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL)")
            rawDb.execSQL("CREATE TABLE permission_rules (rule_id TEXT PRIMARY KEY, scope TEXT NOT NULL, tool_name TEXT NOT NULL, matcher_json TEXT NOT NULL DEFAULT '{}', decision TEXT NOT NULL, created_at TEXT NOT NULL)")
            rawDb.version = 5
        } finally {
            rawDb.close()
        }

        val helper = AgyntDbHelper(context)
        try {
            val db = helper.readableDatabase
            assertEquals(AgyntDbHelper.SCHEMA_VERSION, db.version)
            val expectedIndexes = listOf(
                "idx_conversations_host_id",
                "idx_inbox_items_read_created",
                "idx_reminders_fired_trigger",
                "idx_permission_rules_scope_tool",
            )
            for (indexName in expectedIndexes) {
                val exists = db.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?",
                    arrayOf(indexName),
                ).use { it.moveToFirst() }
                assertTrue("Expected index $indexName after v5->v6 upgrade", exists)
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun remoteHostsListUsesTwoConstantQueriesMatchesLegacyOutputAndBenchmarks25Hosts200Projects() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = AgyntDbHelper(context)
        val hostStore = RemoteHostStore(helper)
        try {
            for (h in 1..25) {
                val hostId = String.format("host_%02d", h)
                hostStore.upsertHost(
                    RemoteHostRecord(
                        hostId = hostId,
                        label = String.format("Server %02d", h),
                        hostname = "srv$h.internal",
                        port = 2200 + h,
                        username = "dev$h",
                        authType = RemoteHostRecord.AUTH_ED25519_GENERATED,
                        defaultWorkspace = "~/work/$h",
                        agyVersion = if (h % 2 == 0) "1.6.$h" else null,
                        createdAt = "2026-12-29T00:00:00Z",
                    ),
                )
            }
            // Seed 200 pinned projects distributed across the 25 hosts (8 per host)
            for (p in 1..200) {
                val hostIdx = ((p - 1) % 25) + 1
                val hostId = String.format("host_%02d", hostIdx)
                val ts = String.format("2026-12-29T%02d:%02d:%02dZ", (p / 3600) % 24, (p / 60) % 60, p % 60)
                hostStore.upsertProject(
                    PinnedProjectRecord(
                        projectId = "proj_$p",
                        hostId = hostId,
                        label = "Repo $p",
                        workspacePath = "~/repos/repo_$p",
                        lastUsedAt = ts,
                    ),
                )
            }

            // Legacy N+1 reference implementation
            fun legacyRemoteHostsList(): String {
                val hosts = hostStore.listHosts()
                if (hosts.isEmpty()) return "No remote SSH hosts configured yet. The user can add one in the Projects tab."
                return hosts.joinToString("\n\n") { h ->
                    val projects = hostStore.listProjects(h.hostId)
                    buildString {
                        appendLine("host_id: ${h.hostId}")
                        appendLine("label: ${h.label}")
                        appendLine("target: ${h.username}@${h.hostname}:${h.port}")
                        appendLine("default_workspace: ${h.defaultWorkspace}")
                        h.agyVersion?.let { appendLine("agy_version: $it") }
                        if (projects.isNotEmpty()) {
                            appendLine("pinned_projects: " + projects.joinToString(", ") { "${it.label} (${it.workspacePath})" })
                        }
                    }.trimEnd()
                }
            }

            val backend = AndroidPhoneToolBackend(
                context = context,
                workspaceManager = AssistantWorkspaceManager(
                    File(context.cacheDir, "ws_test"),
                    File(context.cacheDir, "agent_test.yaml"),
                ),
                reminderStore = ReminderStore(helper),
                shareInboxStore = ShareInboxStore(helper),
                remoteHostStore = hostStore,
                onDispatchRemoteTask = { _, _, _, _ -> "" },
            )

            // Verify legacy query count is 1 + 25 = 26
            val legacyQueries = AtomicInteger(0)
            helper.onDbAccess = { legacyQueries.incrementAndGet() }
            val expectedOutput = legacyRemoteHostsList()
            assertEquals(26, legacyQueries.get())

            // Verify optimized remoteHostsList() uses exactly 2 queries and matches output byte-for-byte
            val batchedQueries = AtomicInteger(0)
            helper.onDbAccess = { batchedQueries.incrementAndGet() }
            val actualOutput = backend.remoteHostsList()
            assertEquals(
                "Expected constant 2 SQLite queries across 25 hosts (listHosts + listProjectsGroupedByHost)",
                2,
                batchedQueries.get(),
            )
            assertEquals(expectedOutput, actualOutput)

            // Repeatable benchmark: 25 hosts, 200 pinned projects
            helper.onDbAccess = null
            repeat(5) {
                legacyRemoteHostsList()
                backend.remoteHostsList()
            }
            val runs = 25
            val legacyDurationsNs = LongArray(runs)
            val batchedDurationsNs = LongArray(runs)
            for (r in 0 until runs) {
                val t0 = System.nanoTime()
                legacyRemoteHostsList()
                legacyDurationsNs[r] = System.nanoTime() - t0

                val t1 = System.nanoTime()
                backend.remoteHostsList()
                batchedDurationsNs[r] = System.nanoTime() - t1
            }
            legacyDurationsNs.sort()
            batchedDurationsNs.sort()
            val legacyMedianUs = legacyDurationsNs[runs / 2] / 1_000L
            val batchedMedianUs = batchedDurationsNs[runs / 2] / 1_000L
            println(
                "BENCHMARK_REMOTE_HOSTS_25x200: baseline_queries=26 baseline_median_us=$legacyMedianUs " +
                    "optimized_queries=2 optimized_median_us=$batchedMedianUs",
            )
            assertTrue(
                "Expected batched remoteHostsList median (${batchedMedianUs}us) < legacy N+1 (${legacyMedianUs}us)",
                batchedMedianUs < legacyMedianUs,
            )
        } finally {
            helper.onDbAccess = null
            helper.close()
        }
    }
}
