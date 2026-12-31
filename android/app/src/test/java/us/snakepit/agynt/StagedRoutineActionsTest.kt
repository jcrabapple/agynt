package us.snakepit.agynt

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.PermissionRuleMatcher
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PermissionRuleStore
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.RoutineStore
import us.snakepit.agynt.data.StagedActionClaimResult
import us.snakepit.agynt.data.StagedActionRecord
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.service.NtfyPushSubscriber
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.BackupUiState
import us.snakepit.agynt.ui.MindScreen
import us.snakepit.agynt.ui.MindSection
import us.snakepit.agynt.ui.controllers.RoutineAndPushCoordinator
import us.snakepit.agynt.ui.formatStagedActionExpiry
import java.io.File
import java.time.Instant

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class StagedRoutineActionsTest {

    private class RecordingBackend : PhoneToolBackend {
        val calls = mutableListOf<String>()
        override fun deviceStatus(): String = "ok"
        override fun notesSearch(query: String): String = "none"
        override fun notesAppend(relativePath: String, content: String): String {
            calls.add("notes_append:$relativePath")
            return "appended:$relativePath"
        }
        override fun remindersList(includeFired: Boolean): String = "none"
        override fun remindersCreate(title: String, notes: String, triggerAtMs: Long): String {
            calls.add("reminders_create:$title")
            return "reminder:$title"
        }
        override fun shareInboxList(limit: Int): String = "none"
        override fun clipboardRead(): String = "clip"
        override fun clipboardWrite(text: String): String {
            calls.add("clipboard_write:$text")
            return "copied"
        }
        override fun calendarListEvents(daysAhead: Int): String = "none"
        override fun calendarCreateEvent(title: String, startMs: Long, endMs: Long, description: String): String {
            calls.add("calendar_create_event:$title")
            return "created:$title"
        }
        override fun openUrl(url: String): String {
            calls.add("intent_open_url:$url")
            return "opened:$url"
        }
        override fun composeEmail(to: String, subject: String, body: String): String {
            calls.add("intent_compose_email:$to")
            return "draft-email:$to"
        }
        override fun composeSms(to: String, body: String): String {
            calls.add("intent_compose_sms:$to")
            return "draft-sms:$to"
        }
        override fun postNotification(title: String, body: String): String {
            calls.add("notification_post:$title")
            return "notified:$title"
        }
        override fun remoteHostsList(): String = "devbox"
        override fun dispatchRemoteTask(
            hostId: String,
            workspacePath: String,
            prompt: String,
            background: Boolean,
        ): String {
            calls.add("dispatch_remote_task:$hostId:$workspacePath")
            return "dispatched:$hostId:$workspacePath"
        }
        override fun screenReadTree(maxNodes: Int): String = "tree"
        override fun screenDescribeNode(nodeId: String): UiNodeSummary? = null
        override fun screenTap(nodeId: String): String {
            calls.add("screen_tap:$nodeId")
            return "tapped"
        }
        override fun screenType(nodeId: String, text: String): String {
            calls.add("screen_type:$nodeId")
            return "typed"
        }
        override fun screenScroll(direction: ScrollDirection): String {
            calls.add("screen_scroll:$direction")
            return "scrolled"
        }
        override fun appLaunch(packageName: String): String {
            calls.add("app_launch:$packageName")
            return "launched"
        }
    }

    @Test
    fun backgroundRoutineStagesAllSupportedTier2ToolsAndExcludesScreenAutomation() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val helper = AgyntDbHelper(context)
        val routineStore = RoutineStore(helper)
        val ruleStore = PermissionRuleStore(helper)
        val backend = RecordingBackend()
        val stagedIds = mutableListOf<String>()
        val nowMs = 1_767_100_000_000L

        val broker = ActionGuardBroker(
            hasAllowRuleForCall = { toolName, rawArgs ->
                ruleStore.hasAllowRule(AgyntApp.MCP_RULE_SCOPE, toolName, rawArgs)
            },
            saveAllowRuleForCall = { toolName, _ ->
                ruleStore.upsertAllowRule(AgyntApp.MCP_RULE_SCOPE, toolName)
            },
            isInteractiveUiAvailable = { false },
            onStageAction = { proposal ->
                val actionId = "staged_${stagedIds.size + 1}"
                val matcher = if (proposal.allowSavedRule) {
                    PermissionRuleMatcher.extractMatcherJson(proposal.toolName, proposal.rawArgsJson)
                } else {
                    null
                }
                routineStore.insertStagedAction(
                    StagedActionRecord(
                        actionId = actionId,
                        routineId = "rt_morning",
                        toolName = proposal.toolName,
                        headline = proposal.headline,
                        summary = proposal.summary,
                        rawArgsJson = proposal.rawArgsJson,
                        matcherJson = matcher,
                        allowSavedRule = proposal.allowSavedRule,
                        createdAt = Instant.ofEpochMilli(nowMs).toString(),
                        expiresAtMs = nowMs + StagedActionRecord.DEFAULT_EXPIRATION_MS,
                    ),
                )
                stagedIds.add(actionId)
                true
            },
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { PhoneToolGroup.entries.toSet() },
            actionGuardBroker = broker,
        )

        try {
            val calRes = registry.callTool(
                "calendar_create_event",
                buildJsonObject {
                    put("title", "Flight AA 412 Departure")
                    put("start_iso", "2026-12-30T14:30:00Z")
                },
            )
            assertFalse("calendar_create_event should return non-error deferred message", calRes.isError)
            assertTrue(calRes.text.contains("staged", ignoreCase = true))

            val emailRes = registry.callTool(
                "intent_compose_email",
                buildJsonObject {
                    put("to", "alex@example.com")
                    put("subject", "Flight update")
                    put("body", "Moved to 2:30 PM")
                },
            )
            assertFalse(emailRes.isError)

            val smsRes = registry.callTool(
                "intent_compose_sms",
                buildJsonObject {
                    put("to", "+15551234567")
                    put("body", "On my way")
                },
            )
            assertFalse(smsRes.isError)

            val notifRes = registry.callTool(
                "notification_post",
                buildJsonObject {
                    put("title", "Briefing ready")
                    put("body", "1 flight change detected")
                },
            )
            assertFalse(notifRes.isError)

            val remoteRes = registry.callTool(
                "dispatch_remote_task",
                buildJsonObject {
                    put("host_id", "devbox")
                    put("workspace_path", "/srv/api")
                    put("prompt", "Run nightly CI check")
                },
            )
            assertFalse(remoteRes.isError)

            // Sensitive notes_append (allowSavedRule = false) still stages for one-time review
            val soulRes = registry.callTool(
                "notes_append",
                buildJsonObject {
                    put("relative_path", "SOUL.md")
                    put("content", "New persona instruction")
                },
            )
            assertFalse(soulRes.isError)

            // Accessibility screen automation tools must NOT stage and must return DENY
            val tapRes = registry.callTool("screen_tap", buildJsonObject { put("node_id", "n1") })
            assertTrue(tapRes.isError)
            assertEquals("User denied action.", tapRes.text)

            val typeRes = registry.callTool(
                "screen_type",
                buildJsonObject {
                    put("node_id", "n2")
                    put("text", "hello")
                },
            )
            assertTrue(typeRes.isError)
            assertEquals("User denied action.", typeRes.text)

            // Zero backend side effects occurred during background staging
            assertTrue(backend.calls.isEmpty())
            assertEquals(6, stagedIds.size)

            // Link staged actions to an Inbox item
            val inboxId = "inbox_morning_1"
            routineStore.addInboxItem(
                InboxItemRecord(
                    itemId = inboxId,
                    source = InboxItemRecord.SOURCE_ROUTINE,
                    title = "Morning Briefing",
                    summaryMarkdown = "Proposed 6 actions.",
                    createdAt = Instant.ofEpochMilli(nowMs).toString(),
                ),
            )
            routineStore.linkStagedActionsToInboxItem(stagedIds, inboxId)

            val linked = routineStore.listStagedActionsForInboxItem(inboxId)
            assertEquals(6, linked.size)
            assertEquals(
                listOf(
                    "calendar_create_event",
                    "intent_compose_email",
                    "intent_compose_sms",
                    "notification_post",
                    "dispatch_remote_task",
                    "notes_append",
                ),
                linked.map { it.toolName },
            )
            val soulStaged = linked.last()
            assertFalse(soulStaged.allowSavedRule)
            assertFalse(soulStaged.canSaveScopedRule)
            assertNull(soulStaged.matcherJson)

            val remoteStaged = linked[4]
            assertTrue(remoteStaged.allowSavedRule)
            assertTrue(remoteStaged.canSaveScopedRule)
            assertEquals("""{"host_id":"devbox","workspace_path":"/srv/api"}""", remoteStaged.matcherJson)
        } finally {
            helper.close()
        }
    }

    @Test
    fun approveAlwaysAllowDismissAndExpiryEnforceIdempotencyAndScopedMatching() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val helper = AgyntDbHelper(context)
        val routineStore = RoutineStore(helper)
        val ruleStore = PermissionRuleStore(helper)
        val backend = RecordingBackend()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var currentNowMs = 1_767_100_000_000L
        var rulesRefreshedCount = 0

        val broker = ActionGuardBroker(
            hasAllowRuleForCall = { toolName, rawArgs ->
                ruleStore.hasAllowRule(AgyntApp.MCP_RULE_SCOPE, toolName, rawArgs)
            },
            saveAllowRuleForCall = { toolName, _ ->
                ruleStore.upsertAllowRule(AgyntApp.MCP_RULE_SCOPE, toolName)
            },
            isInteractiveUiAvailable = { false },
            onStageAction = { true },
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { PhoneToolGroup.entries.toSet() },
            actionGuardBroker = broker,
        )
        val prefs = AgyntPreferences(context)
        val vault = SshKeyVault(File(context.filesDir, "test_vault_staged.json"))
        val runtimeManager = ProotRuntimeManager(context)
        val ntfy = NtfyPushSubscriber(context, prefs, vault, routineStore)
        val coordinator = RoutineAndPushCoordinator(
            app = context,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            routineStore = routineStore,
            preferences = prefs,
            sshKeyVault = vault,
            ntfySubscriber = ntfy,
            runtimeManager = runtimeManager,
            onNavigateToChatConversation = {},
            onStartNewChatWithPrompt = {},
            onWidgetsRefresh = {},
            permissionRuleStore = ruleStore,
            phoneToolRegistryProvider = { registry },
            onPermissionRulesChanged = { rulesRefreshedCount++ },
            stagedActionClockMs = { currentNowMs },
            emitNotice = { _, _, _ -> },
        )

        try {
            val inboxId = "inbox_exec_1"
            routineStore.addInboxItem(
                InboxItemRecord(
                    itemId = inboxId,
                    source = InboxItemRecord.SOURCE_ROUTINE,
                    title = "Morning Briefing",
                    summaryMarkdown = "Review actions",
                    createdAt = Instant.ofEpochMilli(currentNowMs).toString(),
                ),
            )

            // 1. One-time approve + idempotency
            val calAction = StagedActionRecord(
                actionId = "act_cal",
                inboxItemId = inboxId,
                toolName = "calendar_create_event",
                headline = "Create calendar event",
                summary = "Standup",
                rawArgsJson = """{"title":"Standup","start_iso":"2026-12-30T14:00:00Z"}""",
                matcherJson = """{"title":"Standup"}""",
                createdAt = Instant.ofEpochMilli(currentNowMs).toString(),
                expiresAtMs = currentNowMs + StagedActionRecord.DEFAULT_EXPIRATION_MS,
            )
            routineStore.insertStagedAction(calAction)

            coordinator.approveStagedAction("act_cal", saveScopedRule = false)
            assertEquals(listOf("calendar_create_event:Standup"), backend.calls)
            assertEquals(StagedActionRecord.STATUS_EXECUTED, routineStore.getStagedAction("act_cal")?.status)

            // Duplicate approval must NOT replay
            coordinator.approveStagedAction("act_cal", saveScopedRule = false)
            assertEquals(listOf("calendar_create_event:Standup"), backend.calls)

            // 2. Always allow for target saves scoped matcher and auto-allows matching background calls
            val remoteAction = StagedActionRecord(
                actionId = "act_remote",
                inboxItemId = inboxId,
                toolName = "dispatch_remote_task",
                headline = "Start remote project task",
                summary = "Host: devbox · Workspace: /srv/api",
                rawArgsJson = """{"host_id":"devbox","workspace_path":"/srv/api","prompt":"Run CI"}""",
                matcherJson = """{"host_id":"devbox","workspace_path":"/srv/api"}""",
                createdAt = Instant.ofEpochMilli(currentNowMs).toString(),
                expiresAtMs = currentNowMs + StagedActionRecord.DEFAULT_EXPIRATION_MS,
            )
            routineStore.insertStagedAction(remoteAction)

            coordinator.approveStagedAction("act_remote", saveScopedRule = true)
            assertEquals(StagedActionRecord.STATUS_EXECUTED, routineStore.getStagedAction("act_remote")?.status)
            assertEquals(1, rulesRefreshedCount)
            val savedRules = ruleStore.listRules(AgyntApp.MCP_RULE_SCOPE)
            assertEquals(1, savedRules.size)
            assertEquals("dispatch_remote_task", savedRules.first().toolName)
            assertEquals("""{"host_id":"devbox","workspace_path":"/srv/api"}""", savedRules.first().matcherJson)

            // Future matching background call executes immediately
            val matchingRes = registry.callTool(
                "dispatch_remote_task",
                buildJsonObject {
                    put("host_id", "devbox")
                    put("workspace_path", "/srv/api")
                    put("prompt", "Run tests")
                },
            )
            assertFalse(matchingRes.isError)
            assertEquals("dispatched:devbox:/srv/api", matchingRes.text)

            // Future non-matching background call is still staged, not executed
            val nonMatchingRes = registry.callTool(
                "dispatch_remote_task",
                buildJsonObject {
                    put("host_id", "prodbox")
                    put("workspace_path", "/srv/api")
                    put("prompt", "Deploy")
                },
            )
            assertFalse(nonMatchingRes.isError)
            assertTrue(nonMatchingRes.text.contains("staged", ignoreCase = true))
            assertFalse(backend.calls.any { it.contains("prodbox") })

            // 3. Dismiss marks dismissed without invoking backend
            val dismissAction = StagedActionRecord(
                actionId = "act_dismiss",
                inboxItemId = inboxId,
                toolName = "notification_post",
                headline = "Post notification",
                summary = "Noise",
                rawArgsJson = """{"title":"Noise","body":"Ignore"}""",
                matcherJson = """{"title":"Noise"}""",
                createdAt = Instant.ofEpochMilli(currentNowMs).toString(),
                expiresAtMs = currentNowMs + StagedActionRecord.DEFAULT_EXPIRATION_MS,
            )
            routineStore.insertStagedAction(dismissAction)
            coordinator.dismissStagedAction("act_dismiss")
            assertEquals(StagedActionRecord.STATUS_DISMISSED, routineStore.getStagedAction("act_dismiss")?.status)
            assertFalse(backend.calls.any { it.startsWith("notification_post:") })

            // 4. Expired proposal cannot be replayed
            val expiredAction = StagedActionRecord(
                actionId = "act_expired",
                inboxItemId = inboxId,
                toolName = "notification_post",
                headline = "Post notification",
                summary = "Stale alert",
                rawArgsJson = """{"title":"Stale","body":"Old"}""",
                matcherJson = """{"title":"Stale"}""",
                createdAt = Instant.ofEpochMilli(currentNowMs).toString(),
                expiresAtMs = currentNowMs + 60_000L,
            )
            routineStore.insertStagedAction(expiredAction)
            currentNowMs += 120_000L
            coordinator.approveStagedAction("act_expired", saveScopedRule = false)
            assertEquals(StagedActionRecord.STATUS_EXPIRED, routineStore.getStagedAction("act_expired")?.status)
            assertFalse(backend.calls.any { it.contains("Stale") })
        } finally {
            scope.cancel()
            helper.close()
        }
    }

    @Test
    fun permissionRuleMatcherFailsClosedAndFormatsHumanReadableSummary() {
        // Fail closed on blank, malformed, or empty-value matcher JSON
        assertFalse(PermissionRuleMatcher.matches("dispatch_remote_task", "", """{"host_id":"devbox"}"""))
        assertFalse(PermissionRuleMatcher.matches("dispatch_remote_task", "not-json", """{"host_id":"devbox"}"""))
        assertFalse(PermissionRuleMatcher.matches("dispatch_remote_task", """{"host_id":""}""", """{"host_id":"devbox"}"""))
        assertFalse(PermissionRuleMatcher.matches("dispatch_remote_task", """{"host_id":"devbox"}""", "not-json"))
        assertFalse(PermissionRuleMatcher.matches("dispatch_remote_task", """{"host_id":"devbox"}""", """{}"""))

        // Explicit `{}` tool-wide legacy rule still matches
        assertTrue(PermissionRuleMatcher.matches("dispatch_remote_task", "{}", """{"host_id":"devbox"}"""))

        // URL domain matching
        val domainMatcher = PermissionRuleMatcher.extractMatcherJson(
            "intent_open_url",
            """{"url":"https://docs.example.com/guide"}""",
        )
        assertEquals("""{"domain":"docs.example.com"}""", domainMatcher)
        assertTrue(
            PermissionRuleMatcher.matches(
                "intent_open_url",
                domainMatcher!!,
                """{"url":"https://docs.example.com/other"}""",
            ),
        )
        assertFalse(
            PermissionRuleMatcher.matches(
                "intent_open_url",
                domainMatcher,
                """{"url":"https://evil.example.org/phish"}""",
            ),
        )

        // Human-readable summaries
        assertEquals(
            "Allowed for host: devbox · workspace: /srv/api",
            PermissionRuleMatcher.formatMatcherSummary("""{"host_id":"devbox","workspace_path":"/srv/api"}"""),
        )
        assertEquals("All calls", PermissionRuleMatcher.formatMatcherSummary("{}"))
        assertEquals("Invalid matcher (blocked)", PermissionRuleMatcher.formatMatcherSummary("{broken"))
    }

    @Test
    fun migratesV7DatabaseToV8AndCascadesDeletesFromInboxItems() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        if (dbFile.exists()) dbFile.delete()
        dbFile.parentFile?.mkdirs()

        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
                """
                CREATE TABLE inbox_items (
                    item_id          TEXT PRIMARY KEY,
                    source           TEXT NOT NULL,
                    title            TEXT NOT NULL,
                    summary_markdown TEXT NOT NULL,
                    conversation_id  TEXT,
                    is_read          INTEGER NOT NULL DEFAULT 0,
                    created_at       TEXT NOT NULL
                )
                """.trimIndent(),
            )
            rawDb.execSQL(
                """
                INSERT INTO inbox_items (item_id, source, title, summary_markdown, is_read, created_at)
                VALUES ('inbox_v7', 'routine', 'Daily', 'Summary', 0, '2026-12-30T07:00:00Z')
                """.trimIndent(),
            )
            rawDb.version = 7
        } finally {
            rawDb.close()
        }

        val helper = AgyntDbHelper(context)
        val store = RoutineStore(helper)
        try {
            assertNotNull(store.getInboxItem("inbox_v7"))
            store.insertStagedAction(
                StagedActionRecord(
                    actionId = "act_cascade",
                    inboxItemId = "inbox_v7",
                    toolName = "calendar_create_event",
                    headline = "Create calendar event",
                    summary = "Demo",
                    rawArgsJson = """{"title":"Demo","start_iso":"2026-12-30T15:00:00Z"}""",
                    createdAt = "2026-12-30T07:00:00Z",
                    expiresAtMs = 2_000_000_000_000L,
                ),
            )
            assertEquals(1, store.listStagedActionsForInboxItem("inbox_v7").size)

            // Claim is atomic and fails on second call
            val firstClaim = store.claimStagedActionForExecution("act_cascade", nowMs = 1_767_100_000_000L)
            assertTrue(firstClaim is StagedActionClaimResult.Claimed)
            val secondClaim = store.claimStagedActionForExecution("act_cascade", nowMs = 1_767_100_000_000L)
            assertTrue(secondClaim is StagedActionClaimResult.AlreadyResolved)

            // Deleting the inbox item cascades to staged_actions
            assertTrue(store.deleteInboxItem("inbox_v7"))
            assertNull(store.getStagedAction("act_cascade"))
        } finally {
            helper.close()
        }
    }

    @Test
    fun mindScreenComposesStagedActionsAndScopedAllowRulesWithoutCrash() {
        val nowMs = System.currentTimeMillis()
        assertEquals("Expires in 22h", formatStagedActionExpiry(nowMs + 22L * 3_600_000L + 60_000L, nowMs))
        assertEquals("Expired", formatStagedActionExpiry(nowMs - 1_000L, nowMs))

        val inboxItems = listOf(
            InboxItemRecord(
                itemId = "inbox_1",
                source = InboxItemRecord.SOURCE_ROUTINE,
                title = "Morning Briefing",
                summaryMarkdown = "Found a flight change in your notes and drafted a calendar update for 2:30 PM.",
                isRead = false,
                createdAt = "2026-12-30T07:30:00Z",
            ),
            InboxItemRecord(
                itemId = "inbox_2",
                source = InboxItemRecord.SOURCE_ROUTINE,
                title = "Nightly CI Check",
                summaryMarkdown = "Start remote Project Mode task · host: devbox",
                isRead = true,
                createdAt = "2026-12-30T03:00:00Z",
            ),
        )
        val stagedByInbox = mapOf(
            "inbox_1" to listOf(
                StagedActionRecord(
                    actionId = "a_pending",
                    inboxItemId = "inbox_1",
                    toolName = "calendar_create_event",
                    headline = "Create calendar event",
                    summary = "Flight AA 412 Departure · Today 2:30 PM - 4:00 PM",
                    rawArgsJson = """{"title":"Flight AA 412 Departure","start_iso":"2026-12-30T14:30:00Z"}""",
                    matcherJson = """{"title":"Flight AA 412 Departure"}""",
                    allowSavedRule = true,
                    status = StagedActionRecord.STATUS_PENDING,
                    createdAt = "2026-12-30T07:30:00Z",
                    expiresAtMs = nowMs + 22L * 3_600_000L,
                ),
                StagedActionRecord(
                    actionId = "a_sensitive",
                    inboxItemId = "inbox_1",
                    toolName = "notes_append",
                    headline = "Modify assistant instructions",
                    summary = "Modify SOUL.md",
                    rawArgsJson = """{"relative_path":"SOUL.md","content":"Update"}""",
                    matcherJson = null,
                    allowSavedRule = false,
                    status = StagedActionRecord.STATUS_PENDING,
                    createdAt = "2026-12-30T07:31:00Z",
                    expiresAtMs = nowMs + 22L * 3_600_000L,
                ),
            ),
            "inbox_2" to listOf(
                StagedActionRecord(
                    actionId = "a_executed",
                    inboxItemId = "inbox_2",
                    toolName = "dispatch_remote_task",
                    headline = "Start remote project task",
                    summary = "Host: devbox · Workspace: /srv/api",
                    rawArgsJson = """{"host_id":"devbox","workspace_path":"/srv/api","prompt":"Check CI"}""",
                    matcherJson = """{"host_id":"devbox","workspace_path":"/srv/api"}""",
                    status = StagedActionRecord.STATUS_EXECUTED,
                    resultMessage = "Dispatched to devbox",
                    createdAt = "2026-12-30T03:00:00Z",
                    expiresAtMs = nowMs + 10L * 3_600_000L,
                ),
            ),
        )
        val scopedRules = listOf(
            PermissionRuleRecord(
                ruleId = "rule_1",
                scope = AgyntApp.MCP_RULE_SCOPE,
                toolName = "dispatch_remote_task",
                matcherJson = """{"host_id":"devbox","workspace_path":"/srv/api"}""",
                decision = "allow",
                createdAt = "2026-12-30T03:00:00Z",
            ),
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                MindScreen(
                    bootstrapState = BootstrapState.Ready(
                        agyVersion = "0.1.0-test",
                        storage = StorageMetrics(
                            rootfsBytes = 1024L,
                            homeBytes = 512L,
                            agyBinaryBytes = 256L,
                            oldBackupsBytes = 128L,
                            cacheBytes = 64L,
                        ),
                        bootstrapElapsedMs = 42L,
                    ),
                    selectedSection = MindSection.INBOX,
                    onSelectSection = {},
                    runtimeAwake = true,
                    memoryFiles = emptyList(),
                    memorySearchResults = emptyList(),
                    skills = emptyList(),
                    skillImporting = false,
                    statusMessage = null,
                    bootstrapLogs = emptyList(),
                    stderrTail = emptyList(),
                    doctorReport = null,
                    doctorRunning = false,
                    themePreset = AgyntThemePreset.OBSIDIAN,
                    keepaliveEnabled = false,
                    idleTimeoutMinutes = 10,
                    mcpPort = 18791,
                    enabledToolGroups = emptySet(),
                    permissionRules = scopedRules,
                    mcpServers = emptyList(),
                    mcpConfigDirty = false,
                    mcpTestInProgress = false,
                    mcpTestResult = null,
                    routines = emptyList(),
                    routineRunCounts = emptyMap(),
                    activeRoutineRuns = emptyList(),
                    runningRoutineIds = emptySet(),
                    pinnedProjects = emptyList(),
                    inboxItems = inboxItems,
                    stagedActionsByInboxItem = stagedByInbox,
                    executingStagedActionIds = emptySet(),
                    unreadInboxCount = 1,
                    quotaSnapshot = null,
                    quotaRefreshing = false,
                    ntfyEnabled = false,
                    ntfyServerUrl = "https://ntfy.sh",
                    ntfyTopic = "",
                    ntfyConnected = false,
                    hasNtfyToken = false,
                    upEndpoint = null,
                    upRegistrationError = null,
                    detectedPushDistributor = null,
                    backupUiState = BackupUiState(),
                    onSearchMemory = {},
                    onSaveMemoryFile = { _, _ -> },
                    onCreateNote = { _, _ -> },
                    onDeleteMemoryFile = {},
                    onReadSkill = { "" },
                    onCreateSkill = { _, _, _ -> },
                    onSaveSkill = { _, _ -> },
                    onToggleSkillEnabled = { _, _ -> },
                    onDeleteSkill = {},
                    onImportSkillMarkdown = {},
                    onImportSkillFile = {},
                    onImportSkillFromGitHub = {},
                    onSaveWebDavConfig = { _, _, _, _, _, _, _ -> },
                    onTestWebDavConnection = { _, _, _, _ -> },
                    onBackupNow = {},
                    onRefreshRemoteBackups = {},
                    onRestoreFromWebDav = { _, _, _ -> },
                    onExportEncryptedBackup = { _, _ -> },
                    onRestoreFromLocalUri = { _, _, _ -> },
                    onRollbackSnapshot = {},
                    onDismissRestoredSshNotice = {},
                    onSelectTheme = {},
                    onToggleKeepalive = {},
                    onSelectIdleTimeout = {},
                    onToggleToolGroup = { _, _ -> },
                    onRevokePermissionRule = {},
                    onSaveRoutine = {},
                    onLoadRoutineRuns = {},
                    onLoadMcpServerSecret = { us.snakepit.agynt.security.StoredMcpSecret() },
                    onSaveMcpServer = {},
                    onToggleMcpServerEnabled = { _, _ -> },
                    onDeleteMcpServer = {},
                    onTestMcpServerConnection = {},
                    onClearMcpTestResult = {},
                    onImportMcpServers = {},
                    onReloadRuntimeForMcp = {},
                    onToggleRoutineEnabled = { _, _ -> },
                    onDeleteRoutine = {},
                    onRunRoutineNow = {},
                    onOpenConversation = {},
                    onOpenInboxItem = {},
                    onMarkInboxRead = {},
                    onApproveStagedAction = {},
                    onAlwaysAllowStagedAction = {},
                    onDismissStagedAction = {},
                    onMarkAllInboxRead = {},
                    onDeleteInboxItem = {},
                    onSaveNtfyConfig = { _, _, _, _ -> },
                    onSendTestNtfyAlert = {},
                    onRefreshPushDistributor = {},
                    onAutoConfigureNtfy = {},
                    onDisconnectUnifiedPush = {},
                    onRefreshQuota = {},
                    onSleepRuntimeNow = {},
                    onUpdateAgy = {},
                    onRunSystemDoctor = {},
                    onBuildRedactedBundle = { "" },
                    onPruneBackups = {},
                    onCompactConversations = {},
                    onSignOut = {},
                    onClearStatusMessage = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()
    }
}
