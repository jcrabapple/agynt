package us.snakepit.agynt

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.ReminderStore
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.AndroidPhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.memory.AssistantWorkspaceManager

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class BidirectionalRemoteMcpTest {

    private lateinit var context: Context
    private lateinit var dbHelper: AgyntDbHelper
    private lateinit var hostStore: RemoteHostStore
    private lateinit var conversationStore: ConversationStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase("agynt.db")
        dbHelper = AgyntDbHelper(context)
        hostStore = RemoteHostStore(dbHelper)
        conversationStore = ConversationStore(dbHelper)
    }

    @After
    fun tearDown() {
        dbHelper.close()
        context.deleteDatabase("agynt.db")
    }

    private fun createBackend(
        onDispatch: (String?, String?, String?, String, Boolean) -> String = { _, _, _, _, _ -> "ok" },
        onListTasks: (Int, String?) -> String = { _, _ -> "tasks" },
        onTaskStatus: (String) -> String = { "status" },
        onTaskFollowup: (String, String, Boolean) -> String = { _, _, _ -> "followup" },
    ): AndroidPhoneToolBackend = AndroidPhoneToolBackend(
        context = context,
        workspaceManager = AssistantWorkspaceManager(
            File(context.cacheDir, "ws_bidir_test"),
            File(context.cacheDir, "agent_bidir_test.yaml"),
        ),
        reminderStore = ReminderStore(dbHelper),
        shareInboxStore = ShareInboxStore(dbHelper),
        remoteHostStore = hostStore,
        onDispatchRemoteTask = onDispatch,
        onRemoteTasksList = onListTasks,
        onRemoteTaskStatus = onTaskStatus,
        onRemoteTaskFollowup = onTaskFollowup,
    )

    @Test
    fun remoteHostsListIncludesBothSshHostsAndCloudAgentProjects() {
        hostStore.upsertHost(
            RemoteHostRecord(
                hostId = "host_ws",
                label = "workstation",
                hostname = "10.0.0.5",
                port = 22,
                username = "dev",
                authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
                defaultWorkspace = "~/src/agynt",
                createdAt = "2026-01-01T00:00:00Z",
            ),
        )
        hostStore.upsertProject(
            PinnedProjectRecord(
                projectId = "proj_cloud_agynt",
                hostId = null,
                label = "Agynt Cloud",
                workspacePath = "agynt/main",
                targetType = PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT,
                lastUsedAt = "2026-01-01T00:00:00Z",
            ),
        )

        val output = createBackend().remoteHostsList()
        assertTrue(output.contains("host_id: host_ws"))
        assertTrue(output.contains("label: workstation"))
        assertTrue(output.contains("target_type: cloud_remote_agent"))
        assertTrue(output.contains("project_id: proj_cloud_agynt"))
        assertTrue(output.contains("label: Agynt Cloud"))
        assertTrue(output.contains("workspace_path: agynt/main"))
    }

    @Test
    fun dispatchRemoteTaskAcceptsCloudProjectIdAndEnforcesActionGuard() = runBlocking {
        hostStore.upsertProject(
            PinnedProjectRecord(
                projectId = "proj_cloud_1",
                hostId = null,
                label = "Agynt Cloud",
                workspacePath = "agynt",
                targetType = PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT,
                lastUsedAt = "2026-01-01T00:00:00Z",
            ),
        )

        var dispatchedArgs: List<Any?>? = null
        val backend = createBackend(
            onDispatch = { hostId, workspace, projectId, prompt, bg ->
                dispatchedArgs = listOf(hostId, workspace, projectId, prompt, bg)
                "Dispatched Cloud Agent task"
            },
        )
        val allowRules = mutableSetOf<String>()
        val broker = ActionGuardBroker(
            hasAllowRule = { it in allowRules },
            saveAllowRule = { allowRules.add(it) },
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { PhoneToolGroup.entries.toSet() },
            actionGuardBroker = broker,
        )

        // Deny via Action Guard -> must not execute dispatcher
        val deniedResult = run {
            val job = async {
                registry.callTool(
                    "dispatch_remote_task",
                    buildJsonObject {
                        put("project_id", JsonPrimitive("proj_cloud_1"))
                        put("prompt", JsonPrimitive("Run ktlintCheck"))
                    },
                )
            }
            while (broker.pendingGuard.value == null) delay(5)
            val pending = broker.pendingGuard.value!!
            assertEquals("dispatch_remote_task", pending.toolName)
            broker.resolve(pending.requestId, ActionGuardDecision.DENY)
            job.await()
        }
        assertTrue(deniedResult.isError)
        assertNull(dispatchedArgs)

        // Allow via Action Guard -> executes Cloud Agent dispatcher with project_id
        val allowedResult = run {
            val job = async {
                registry.callTool(
                    "dispatch_remote_task",
                    buildJsonObject {
                        put("project_id", JsonPrimitive("proj_cloud_1"))
                        put("prompt", JsonPrimitive("Run ktlintCheck"))
                    },
                )
            }
            while (broker.pendingGuard.value == null) delay(5)
            val pending = broker.pendingGuard.value!!
            broker.resolve(pending.requestId, ActionGuardDecision.ALLOW_ONCE)
            job.await()
        }
        assertFalse(allowedResult.isError)
        assertEquals("Dispatched Cloud Agent task", allowedResult.text)
        assertEquals(listOf(null, "agynt", "proj_cloud_1", "Run ktlintCheck", false), dispatchedArgs)
    }

    @Test
    fun remoteTasksListStatusAndFollowupRespectTier1AndTier2GuardRules() = runBlocking {
        var lastLimit: Int? = null
        var lastStatusConvId: String? = null
        var lastFollowup: Triple<String, String, Boolean>? = null

        val backend = createBackend(
            onListTasks = { limit, _ ->
                lastLimit = limit
                "conversation_id: rconv_1\nstatus: completed"
            },
            onTaskStatus = { convId ->
                lastStatusConvId = convId
                "conversation_id: $convId\nstatus: completed\nchanged_files_count: 2"
            },
            onTaskFollowup = { convId, prompt, bg ->
                lastFollowup = Triple(convId, prompt, bg)
                "Sent follow-up to $convId"
            },
        )
        val allowRules = mutableSetOf<String>()
        val broker = ActionGuardBroker(
            hasAllowRule = { it in allowRules },
            saveAllowRule = { allowRules.add(it) },
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { PhoneToolGroup.entries.toSet() },
            actionGuardBroker = broker,
        )

        // Tier 1 reads succeed immediately without triggering Action Guard
        val listRes = registry.callTool(
            "remote_tasks_list",
            buildJsonObject { put("limit", JsonPrimitive(5)) },
        )
        assertFalse(listRes.isError)
        assertEquals(5, lastLimit)
        assertNull(broker.pendingGuard.value)

        val statusRes = registry.callTool(
            "remote_task_status",
            buildJsonObject { put("conversation_id", JsonPrimitive("rconv_1")) },
        )
        assertFalse(statusRes.isError)
        assertEquals("rconv_1", lastStatusConvId)
        assertTrue(statusRes.text.contains("changed_files_count: 2"))
        assertNull(broker.pendingGuard.value)

        // Tier 2 followup requires Action Guard approval
        val followupRes = run {
            val job = async {
                registry.callTool(
                    "remote_task_followup",
                    buildJsonObject {
                        put("conversation_id", JsonPrimitive("rconv_1"))
                        put("prompt", JsonPrimitive("Also run the integration suite"))
                    },
                )
            }
            while (broker.pendingGuard.value == null) delay(5)
            val pending = broker.pendingGuard.value!!
            assertEquals("remote_task_followup", pending.toolName)
            broker.resolve(pending.requestId, ActionGuardDecision.ALLOW_ONCE)
            job.await()
        }
        assertFalse(followupRes.isError)
        assertEquals(Triple("rconv_1", "Also run the integration suite", false), lastFollowup)
    }

    @Test
    fun conversationStoreRoundTripsLiveHandoffCardFieldsAndAppendsNotices() {
        val parentId = "conv_parent_1"
        val childId = "cconv_child_1"
        val now = "2026-01-01T00:00:00Z"

        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = parentId,
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                title = "Release Prep",
                workspacePath = "/workspace",
                createdAt = now,
                updatedAt = now,
            ),
        )
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = childId,
                mode = ConversationRecord.MODE_PROJECT_CLOUD,
                title = "agynt",
                workspacePath = "agynt/main",
                parentConversationId = parentId,
                createdAt = now,
                updatedAt = now,
            ),
        )

        val initialCard = TimelineItem.HandoffCard(
            id = "ho_1",
            targetConversationId = childId,
            hostLabel = "agynt",
            workspacePath = "cloud://agynt/main",
            promptPreview = "Run ktlintCheck",
            status = "starting",
            targetType = TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT,
        )
        conversationStore.replaceMessages(parentId, listOf(initialCard))

        // Update handoff card with needs approval metadata
        val updatedApproval = conversationStore.updateHandoffCard(parentId, childId) { card ->
            card.copy(
                status = "needs approval",
                pendingApprovalId = "perm_42",
                pendingApprovalTitle = "Allow running ./gradlew ktlintFormat?",
            )
        }
        assertTrue(updatedApproval)

        val afterApproval = conversationStore.loadMessages(parentId)
        val approvalCard = afterApproval.single() as TimelineItem.HandoffCard
        assertEquals("needs approval", approvalCard.status)
        assertEquals(TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT, approvalCard.targetType)
        assertEquals("perm_42", approvalCard.pendingApprovalId)
        assertEquals("Allow running ./gradlew ktlintFormat?", approvalCard.pendingApprovalTitle)

        // Transition to completed with outcome summary & changed files, and append outcome notice
        val updatedDone = conversationStore.updateHandoffCard(parentId, childId) { card ->
            card.copy(
                status = "completed",
                outcomeSummary = "Formatting fixed and lint passed",
                changedFilesCount = 3,
                pendingApprovalId = null,
                pendingApprovalTitle = null,
            )
        }
        assertTrue(updatedDone)
        conversationStore.appendMessage(
            parentId,
            TimelineItem.SystemNotice("ho_notice_1", "Cloud Agent · agynt completed (3 files changed)"),
        )

        val finalMessages = conversationStore.loadMessages(parentId)
        assertEquals(2, finalMessages.size)
        val completedCard = finalMessages[0] as TimelineItem.HandoffCard
        assertEquals("completed", completedCard.status)
        assertEquals("Formatting fixed and lint passed", completedCard.outcomeSummary)
        assertEquals(3, completedCard.changedFilesCount)
        assertNull(completedCard.pendingApprovalId)
        assertNull(completedCard.pendingApprovalTitle)

        val notice = finalMessages[1] as TimelineItem.SystemNotice
        assertNotNull(notice.message)
        assertTrue(notice.message.contains("3 files changed"))

        // Verify child still links back to parentConversationId
        val childRec = conversationStore.getConversation(childId)
        assertEquals(parentId, childRec?.parentConversationId)
    }
}
