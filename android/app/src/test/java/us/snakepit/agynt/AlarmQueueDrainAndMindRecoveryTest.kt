package us.snakepit.agynt

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.acp.CloudCommandBuilder
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.QuotaBucketFamily
import us.snakepit.agynt.runtime.QuotaBucketSnapshot
import us.snakepit.agynt.runtime.QuotaTier
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.service.QuotaResetReceiver
import us.snakepit.agynt.service.QuotaResetScheduler
import us.snakepit.agynt.service.QuotaSyncCoordinator
import us.snakepit.agynt.service.ReminderBootReceiver
import us.snakepit.agynt.service.RoutineCommandBuilder
import us.snakepit.agynt.service.RoutineRunnerService
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.BackupUiState
import us.snakepit.agynt.ui.MindScreen
import us.snakepit.agynt.ui.MindSection
import us.snakepit.agynt.ui.QUOTA_TICKER_FAST_INTERVAL_MS
import us.snakepit.agynt.ui.QUOTA_TICKER_NORMAL_INTERVAL_MS
import us.snakepit.agynt.ui.computeQuotaTickerIntervalMs
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.widget.AgyntWidgets
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class AlarmQueueDrainAndMindRecoveryTest {

    private var app: AgyntApp? = null
    private lateinit var defaultServiceStarter: (Context, Intent) -> Unit

    private fun requireApp(): AgyntApp = requireNotNull(app)

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Context>() as? AgyntApp
        defaultServiceStarter = RoutineRunnerService.serviceStarter
        QuotaSyncCoordinator.resetForTesting()
        RoutineRunnerService.executeQueuedPromptOverride = null
        RoutineRunnerService.prootOneShotOverride = null
        app?.let { agyntApp ->
            runBlocking { agyntApp.startupInitJob.join() }
            agyntApp.preferences.resetQuotaRefreshBackoffAttempts()
        }
    }

    @After
    fun tearDown() {
        RoutineRunnerService.serviceStarter = defaultServiceStarter
        RoutineRunnerService.executeQueuedPromptOverride = null
        RoutineRunnerService.prootOneShotOverride = null
        QuotaSyncCoordinator.resetForTesting()
        AgyntWidgets.onRefreshAll = null
        app?.let { agyntApp ->
            runBlocking { agyntApp.mcpInitJob.join() }
            agyntApp.mcpServer.stop()
        }
    }

    private fun quotaJson(geminiPct: Double, thirdPartyPct: Double, resetIso: String): String =
        """
        {
          "groups": [
            {
              "name": "Gemini",
              "buckets": [
                { "id": "gemini-5h", "name": "Gemini 5h", "window": "5h", "remaining_percent": $geminiPct, "reset_time": "$resetIso" }
              ]
            },
            {
              "name": "Claude & GPT",
              "buckets": [
                { "id": "3p-5h", "name": "Claude & GPT 5h", "window": "5h", "remaining_percent": $thirdPartyPct, "reset_time": "$resetIso" }
              ]
            }
          ]
        }
        """.trimIndent()

    @Test
    fun `null snapshot in handleQuotaResetDrain schedules exponential backoff and resets on success`() = runBlocking {
        val app = requireApp()
        val baseNowMs = 1_800_000_000_000L
        QuotaSyncCoordinator.quotaRunner = {
            ProcessResult(exitCode = 1, stdout = "", stderr = "network unreachable")
        }

        val service = RoutineRunnerService()
        val expectedDelays = listOf(2L * 60_000L, 5L * 60_000L, 15L * 60_000L, 30L * 60_000L, 30L * 60_000L)
        expectedDelays.forEachIndexed { idx, expectedDelayMs ->
            val attemptNowMs = baseNowMs + idx * 10_000L
            service.drainQuotaResetQueueForTesting(app, attemptNowMs)
            assertEquals(idx + 1, app.preferences.quotaRefreshBackoffAttempts)
            assertEquals(attemptNowMs + expectedDelayMs, app.preferences.nextQuotaResetWakeupMs.value)
        }

        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarms = Shadows.shadowOf(alarmManager)
        assertTrue("Expected retry wakeup alarm to be scheduled", shadowAlarms.scheduledAlarms.isNotEmpty())

        // Subsequent successful quota refresh resets backoff attempts back to 0.
        val futureResetIso = Instant.ofEpochMilli(baseNowMs + 3_600_000L).toString()
        QuotaSyncCoordinator.quotaRunner = {
            ProcessResult(exitCode = 0, stdout = quotaJson(90.0, 85.0, futureResetIso), stderr = "")
        }
        service.drainQuotaResetQueueForTesting(app, baseNowMs + 100_000L)
        assertEquals(0, app.preferences.quotaRefreshBackoffAttempts)
    }

    @Test
    fun `QuotaResetReceiver fallback schedules backoff alarm when refresh returns null snapshot`() {
        val app = requireApp()
        val nowMs = 1_800_000_500_000L
        QuotaSyncCoordinator.clockMs = { nowMs }
        val refreshAttempted = CountDownLatch(1)
        QuotaSyncCoordinator.quotaRunner = {
            refreshAttempted.countDown()
            ProcessResult(exitCode = 1, stdout = "", stderr = "offline")
        }
        RoutineRunnerService.serviceStarter = { _, _ ->
            throw IllegalStateException("ForegroundServiceStartNotAllowedException")
        }

        QuotaResetReceiver().onReceive(app, Intent(QuotaResetReceiver.ACTION_QUOTA_RESET_WAKEUP))
        assertTrue("Expected fallback refresh to execute", refreshAttempted.await(5, TimeUnit.SECONDS))

        val deadline = System.currentTimeMillis() + 3_000L
        while (
            (app.preferences.quotaRefreshBackoffAttempts == 0 || app.preferences.nextQuotaResetWakeupMs.value != nowMs + 2L * 60_000L) &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(15)
        }
        assertEquals(1, app.preferences.quotaRefreshBackoffAttempts)
        assertEquals(nowMs + 2L * 60_000L, app.preferences.nextQuotaResetWakeupMs.value)
    }

    @Test
    fun `RoutineCommandBuilder and CloudCommandBuilder include --model when non-blank and omit otherwise`() {
        val localWithModel = RoutineCommandBuilder.buildCommand(
            prompt = "Check status",
            modelId = " claude-sonnet-4 ",
        )
        val modelIdx = localWithModel.indexOf("--model")
        assertTrue("Expected --model flag in local command", modelIdx >= 0)
        assertEquals("claude-sonnet-4", localWithModel[modelIdx + 1])

        val localNoModel = RoutineCommandBuilder.buildCommand(prompt = "Check status", modelId = "   ")
        assertFalse(localNoModel.contains("--model"))

        val remoteWithModel = RoutineCommandBuilder.buildRemoteShellCommand(
            agyBinPath = "agy",
            workspacePath = "/srv/app",
            prompt = "Run tests",
            agentName = "agynt",
            modelId = "gemini-2.5-pro",
        )
        assertTrue(remoteWithModel.contains("--model 'gemini-2.5-pro'"))

        val remoteNoModel = RoutineCommandBuilder.buildRemoteShellCommand(
            agyBinPath = "agy",
            workspacePath = "/srv/app",
            prompt = "Run tests",
            agentName = "agynt",
            modelId = null,
        )
        assertFalse(remoteNoModel.contains("--model"))

        val cloudWithModel = CloudCommandBuilder.buildCommand(
            promptText = "Audit webhooks",
            projectName = "payments-api",
            conversationId = "cloud_conv_123",
            modelId = "claude-sonnet-4",
        )
        val cloudModelIdx = cloudWithModel.indexOf("--model")
        assertTrue("Expected --model flag in cloud command", cloudModelIdx >= 0)
        assertEquals("claude-sonnet-4", cloudWithModel[cloudModelIdx + 1])
        assertTrue(cloudWithModel.contains("--remote-agent"))
        assertTrue(cloudWithModel.contains("--project"))
        assertTrue(cloudWithModel.contains("payments-api"))
        assertTrue(cloudWithModel.contains("--conversation"))
        assertTrue(cloudWithModel.contains("cloud_conv_123"))

        val cloudNoModel = CloudCommandBuilder.buildCommand(
            promptText = "Audit webhooks",
            projectName = "payments-api",
            conversationId = null,
            modelId = "",
        )
        assertFalse(cloudNoModel.contains("--model"))
    }

    @Test
    fun `queued MODE_PROJECT_CLOUD prompt invokes CloudCommandBuilder parses NDJSON and delivers reply`() = runBlocking {
        val app = requireApp()
        val nowMs = System.currentTimeMillis()
        val nowIso = ConversationStore.nowIso()
        val convId = "conv_cloud_queued"
        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = convId,
                mode = ConversationRecord.MODE_PROJECT_CLOUD,
                acpSessionId = "remote_sess_42",
                workspacePath = "payments-api",
                title = "API Refactor",
                modelId = "claude-sonnet-4",
                updatedAt = nowIso,
                createdAt = nowIso,
            ),
        )
        app.queuedPromptStore.enqueue(
            QueuedPromptRecord(
                promptId = "qp_cloud_1",
                conversationId = convId,
                conversationTitle = "API Refactor",
                mode = ConversationRecord.MODE_PROJECT_CLOUD,
                workspacePath = "payments-api",
                modelId = "claude-sonnet-4",
                targetBucket = QuotaBucketFamily.THIRD_PARTY.storageKey,
                promptText = "Audit payment webhook retries",
                scheduledForIso = Instant.ofEpochMilli(nowMs - 5_000L).toString(),
                scheduledForMs = nowMs - 5_000L,
                status = QueuedPromptRecord.STATUS_PENDING,
                createdAt = nowIso,
                updatedAt = nowIso,
            ),
        )

        var capturedCmd: List<String>? = null
        RoutineRunnerService.prootOneShotOverride = { cmd ->
            capturedCmd = cmd
            val ndjson = listOf(
                """{"event":"init","conversation_id":"remote_sess_99"}""",
                """{"event":"step_update","step_update":{"step_type":"agent_response","text_delta":"Webhook retries look "}}""",
                """{"event":"step_update","step_update":{"step_type":"agent_response","text_delta":"idempotent."}}""",
                """{"event":"result","result":{"conversation_id":"remote_sess_99","response":"Webhook retries are idempotent and safe."}}""",
            ).joinToString("\n")
            ProcessResult(exitCode = 0, stdout = ndjson, stderr = "")
        }

        val nextResetIso = Instant.ofEpochMilli(nowMs + 3_600_000L).toString()
        QuotaSyncCoordinator.quotaRunner = {
            ProcessResult(exitCode = 0, stdout = quotaJson(90.0, 92.0, nextResetIso), stderr = "")
        }

        val service = RoutineRunnerService()
        service.drainQuotaResetQueueForTesting(app, nowMs)

        val cmd = requireNotNull(capturedCmd) { "Expected Cloud command to be executed" }
        assertTrue(cmd.contains("--remote-agent"))
        assertEquals("payments-api", cmd[cmd.indexOf("--project") + 1])
        assertEquals("remote_sess_42", cmd[cmd.indexOf("--conversation") + 1])
        assertEquals("claude-sonnet-4", cmd[cmd.indexOf("--model") + 1])
        assertTrue(cmd.contains("stream-json"))

        assertEquals(QueuedPromptRecord.STATUS_COMPLETED, app.queuedPromptStore.getPrompt("qp_cloud_1")?.status)
        val updatedConv = app.conversationStore.getConversation(convId)
        assertEquals("remote_sess_99", updatedConv?.acpSessionId)
        val messages = app.conversationStore.loadMessages(convId)
        assertEquals(2, messages.size)
        assertEquals("Audit payment webhook retries", (messages[0] as TimelineItem.UserMessage).text)
        assertEquals("Webhook retries are idempotent and safe.", (messages[1] as TimelineItem.AssistantMessage).text)
    }

    @Test
    fun `CancellationException and boot reschedule reset stale STATUS_RUNNING rows and listVisible returns all active states`() = runBlocking {
        val app = requireApp()
        val nowMs = System.currentTimeMillis()
        val nowIso = ConversationStore.nowIso()

        fun sample(id: String, status: String, lastError: String? = null) = QueuedPromptRecord(
            promptId = id,
            conversationId = "conv_$id",
            conversationTitle = "Title $id",
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            workspacePath = "/home/agynt/workspace",
            modelId = "gemini-2.5-flash",
            targetBucket = QuotaBucketFamily.GEMINI.storageKey,
            promptText = "Prompt $id",
            scheduledForIso = Instant.ofEpochMilli(nowMs + 60_000L).toString(),
            scheduledForMs = nowMs + 60_000L,
            status = status,
            lastError = lastError,
            createdAt = nowIso,
            updatedAt = nowIso,
        )

        app.queuedPromptStore.enqueue(sample("qp_run", QueuedPromptRecord.STATUS_RUNNING))
        app.queuedPromptStore.enqueue(sample("qp_fail", QueuedPromptRecord.STATUS_FAILED, "Timed out"))
        app.queuedPromptStore.enqueue(sample("qp_pend", QueuedPromptRecord.STATUS_PENDING))
        app.queuedPromptStore.enqueue(sample("qp_done", QueuedPromptRecord.STATUS_COMPLETED))

        // listVisible returns running, failed, pending in priority order and omits completed.
        val visible = app.queuedPromptStore.listVisible(QueuedPromptRecord.REASON_QUOTA_RESET)
        assertEquals(listOf("qp_run", "qp_fail", "qp_pend"), visible.map { it.promptId })

        // App restart / boot reschedule recovers stale STATUS_RUNNING rows to STATUS_PENDING.
        ReminderBootReceiver.rescheduleAll(app, nowMs)
        assertEquals(QueuedPromptRecord.STATUS_PENDING, app.queuedPromptStore.getPrompt("qp_run")?.status)
        assertEquals(QueuedPromptRecord.STATUS_FAILED, app.queuedPromptStore.getPrompt("qp_fail")?.status)

        // CancellationException during execution resets STATUS_RUNNING back to STATUS_PENDING.
        RoutineRunnerService.executeQueuedPromptOverride = { _, _ ->
            throw CancellationException("simulated service timeout")
        }
        val service = RoutineRunnerService()
        var caughtCancel = false
        try {
            service.runQueuedPromptNowForTesting(app, "qp_pend")
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue("Expected CancellationException to be rethrown", caughtCancel)
        assertEquals(
            QueuedPromptRecord.STATUS_PENDING,
            app.queuedPromptStore.getPrompt("qp_pend")?.status,
        )
    }

    @Test
    fun `ViewModel runQueuedPromptNow emits ERROR notice on service start failure and ACTION_RUN_QUEUED_PROMPT retries STATUS_FAILED`() = runBlocking {
        val app = requireApp()
        val nowMs = System.currentTimeMillis()
        val nowIso = ConversationStore.nowIso()
        val failedRecord = QueuedPromptRecord(
            promptId = "qp_retry_failed",
            conversationId = "conv_retry",
            conversationTitle = "Release Notes",
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            workspacePath = "/home/agynt/workspace",
            modelId = "claude-sonnet-4",
            targetBucket = QuotaBucketFamily.THIRD_PARTY.storageKey,
            promptText = "Draft release notes",
            scheduledForIso = Instant.ofEpochMilli(nowMs + 60_000L).toString(),
            scheduledForMs = nowMs + 60_000L,
            status = QueuedPromptRecord.STATUS_FAILED,
            lastError = "Previous timeout",
            createdAt = nowIso,
            updatedAt = nowIso,
        )
        app.queuedPromptStore.enqueue(failedRecord)

        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(app, Dispatchers.IO) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        try {
            assertTrue(initDone.await(5, TimeUnit.SECONDS))
            // Failed prompt is visible in ViewModel.queuedPrompts via listVisible().
            assertTrue(vm.queuedPrompts.value.any { it.promptId == "qp_retry_failed" })

            RoutineRunnerService.serviceStarter = { _, _ ->
                throw IllegalStateException("Background start restricted")
            }
            vm.runQueuedPromptNow("qp_retry_failed")
            val notice = vm.mindNotice.value
            assertNotNull("Expected mindNotice on start failure", notice)
            assertEquals(NoticeSeverity.ERROR, notice!!.severity)
            assertTrue(notice.message.contains("Background start restricted"))
        } finally {
            store.clear()
        }

        // Retrying a STATUS_FAILED prompt through ACTION_RUN_QUEUED_PROMPT succeeds and completes it.
        RoutineRunnerService.prootOneShotOverride = {
            ProcessResult(exitCode = 0, stdout = """{"response":"Release notes ready."}""", stderr = "")
        }
        val service = RoutineRunnerService()
        service.runQueuedPromptNowForTesting(app, "qp_retry_failed")
        assertEquals(QueuedPromptRecord.STATUS_COMPLETED, app.queuedPromptStore.getPrompt("qp_retry_failed")?.status)
        val messages = app.conversationStore.loadMessages("conv_retry")
        assertEquals(2, messages.size)
        assertEquals("Release notes ready.", (messages[1] as TimelineItem.AssistantMessage).text)
    }

    @Test
    @Config(application = Application::class)
    fun `MindScreen renders running failed and pending queue cards and updates countdown via ticker`() {
        ShadowChoreographer.setPostFrameCallbackDelay(16)
        var activityController: org.robolectric.android.controller.ActivityController<ComponentActivity>? = null
        try {
        val fakeNowMs = AtomicLong(1_800_000_000_000L)
        // Reset is 58 seconds away -> sub-minute ticker (1s interval) and transitions to "Resetting soon" after 60s.
        val subMinuteResetIso = Instant.ofEpochMilli(fakeNowMs.get() + 58_000L).toString()
        val snapshot = AgyQuotaSnapshot(
            geminiFiveHour = QuotaBucketSnapshot(
                id = "gemini-5h",
                name = "Gemini 5h",
                window = "5h",
                remainingPercent = 68.0,
                resetTimeIso = subMinuteResetIso,
                tier = QuotaTier.HEALTHY,
            ),
            geminiWeekly = null,
            thirdPartyFiveHour = QuotaBucketSnapshot(
                id = "3p-5h",
                name = "Claude & GPT 5h",
                window = "5h",
                remainingPercent = 4.0,
                resetTimeIso = subMinuteResetIso,
                tier = QuotaTier.CRITICAL,
            ),
            thirdPartyWeekly = null,
            fetchedAtIso = Instant.ofEpochMilli(fakeNowMs.get() - 12_000L).toString(),
        )
        assertEquals(
            QUOTA_TICKER_FAST_INTERVAL_MS,
            computeQuotaTickerIntervalMs(fakeNowMs.get(), snapshot, null, emptyList(), emptyList()),
        )
        assertEquals(
            QUOTA_TICKER_NORMAL_INTERVAL_MS,
            computeQuotaTickerIntervalMs(fakeNowMs.get(), null, fakeNowMs.get() + 120_000L, emptyList(), emptyList()),
        )

        val nowIso = Instant.ofEpochMilli(fakeNowMs.get()).toString()
        val prompts = listOf(
            QueuedPromptRecord(
                promptId = "qp_ui_run",
                conversationId = "c1",
                conversationTitle = "API Refactor",
                mode = ConversationRecord.MODE_PROJECT_CLOUD,
                workspacePath = "payments-api",
                modelId = "claude-sonnet-4",
                targetBucket = QuotaBucketFamily.THIRD_PARTY.storageKey,
                promptText = "Audit the payment webhook retries.",
                scheduledForIso = subMinuteResetIso,
                scheduledForMs = fakeNowMs.get() + 58_000L,
                status = QueuedPromptRecord.STATUS_RUNNING,
                createdAt = nowIso,
                updatedAt = nowIso,
            ),
            QueuedPromptRecord(
                promptId = "qp_ui_fail",
                conversationId = "c2",
                conversationTitle = "Release Notes Draft",
                mode = ConversationRecord.MODE_PROJECT_CLOUD,
                workspacePath = "agynt",
                modelId = "claude-sonnet-4",
                targetBucket = QuotaBucketFamily.THIRD_PARTY.storageKey,
                promptText = "Draft release notes for v0.9.4.",
                scheduledForIso = subMinuteResetIso,
                scheduledForMs = fakeNowMs.get() + 58_000L,
                status = QueuedPromptRecord.STATUS_FAILED,
                lastError = "Timed out waiting for Cloud Agent with token sk-secret1234567890abcdef.",
                createdAt = nowIso,
                updatedAt = nowIso,
            ),
            QueuedPromptRecord(
                promptId = "qp_ui_pend",
                conversationId = "c3",
                conversationTitle = "Daily Inbox Triage",
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/home/agynt/workspace",
                modelId = "gemini-2.5-flash",
                targetBucket = QuotaBucketFamily.GEMINI.storageKey,
                promptText = "Summarize unread inbox items.",
                scheduledForIso = subMinuteResetIso,
                scheduledForMs = fakeNowMs.get() + 58_000L,
                status = QueuedPromptRecord.STATUS_PENDING,
                createdAt = nowIso,
                updatedAt = nowIso,
            ),
        )

        val retriedIds = mutableListOf<String>()
        val dismissedIds = mutableListOf<String>()
        val tickGate = Channel<Unit>(Channel.UNLIMITED)
        val requestedIntervals = mutableListOf<Long>()
        val readyState = BootstrapState.Ready(
            agyVersion = "1.6.5",
            storage = StorageMetrics(1024, 1024, 1024, 0, 0),
            bootstrapElapsedMs = 10L,
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activityController = controller
        controller.get().setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                MindScreen(
                    bootstrapState = readyState,
                    selectedSection = MindSection.SETTINGS,
                    onSelectSection = {},
                    updatingAgyCli = false,
                    pruningBackups = false,
                    compactingConversations = false,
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
                    permissionRules = emptyList(),
                    mcpServers = emptyList(),
                    mcpConfigDirty = false,
                    mcpTestInProgress = false,
                    mcpTestResult = null,
                    routines = emptyList(),
                    routineRunCounts = emptyMap(),
                    activeRoutineRuns = emptyList(),
                    runningRoutineIds = emptySet(),
                    pinnedProjects = emptyList(),
                    inboxItems = emptyList(),
                    unreadInboxCount = 0,
                    quotaSnapshot = snapshot,
                    quotaRefreshing = false,
                    quotaAutoSyncEnabled = true,
                    nextQuotaResetWakeupMs = fakeNowMs.get() + 58_000L,
                    queuedPrompts = prompts,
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
                    onLoadMcpServerSecret = { StoredMcpSecret(null, emptyMap()) },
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
                    onMarkAllInboxRead = {},
                    onDeleteInboxItem = {},
                    onSaveNtfyConfig = { _, _, _, _ -> },
                    onSendTestNtfyAlert = {},
                    onRefreshPushDistributor = {},
                    onAutoConfigureNtfy = {},
                    onDisconnectUnifiedPush = {},
                    onRefreshQuota = {},
                    onRunQueuedPromptNow = { retriedIds.add(it) },
                    onCancelQueuedPrompt = { dismissedIds.add(it) },
                    onSleepRuntimeNow = {},
                    onUpdateAgy = {},
                    onPruneBackups = {},
                    onRunSystemDoctor = {},
                    onBuildRedactedBundle = { "" },
                    onCompactConversations = {},
                    onSignOut = {},
                    onClearStatusMessage = {},
                    clockMs = { fakeNowMs.get() },
                    tickerDelay = { intervalMs ->
                        requestedIntervals.add(intervalMs)
                        tickGate.receive()
                    },
                )
            }
        }
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)

        assertTrue("Expected sub-minute 1s ticker interval", requestedIntervals.contains(QUOTA_TICKER_FAST_INTERVAL_MS))

        val initialNodes = collectSemanticsNodes(controller.get(), mergingEnabled = true)
        val initialTexts = initialNodes.flatMap { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }
        }

        // Running card shows Running... and has a disabled Run now button.
        assertTrue("Expected Running... indicator", initialTexts.any { it.contains("Running...") })
        assertTrue("Expected Cloud · claude-sonnet-4 metadata", initialTexts.any { it == "Cloud · claude-sonnet-4" })
        assertTrue("Expected Local · gemini-2.5-flash metadata", initialTexts.any { it == "Local · gemini-2.5-flash" })
        val runNowButtons = initialNodes.filter { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == "Run now" }
        }
        assertTrue("Expected at least one disabled Run now button for running row", runNowButtons.any {
            it.config.contains(SemanticsProperties.Disabled)
        })
        assertTrue("Expected at least one enabled Run now button for pending row", runNowButtons.any {
            !it.config.contains(SemanticsProperties.Disabled)
        })

        // Failed card renders redacted error and working Retry now + Dismiss actions.
        assertTrue("Expected failed error line", initialTexts.any { it.contains("Timed out waiting for Cloud Agent") })
        assertFalse("Expected secret token to be redacted in MindScreen", initialTexts.any { it.contains("sk-secret1234567890abcdef") })
        val retryBtn = initialNodes.firstOrNull { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == "Retry now" }
        }
        assertNotNull("Expected Retry now button for failed row", retryBtn)
        retryBtn!!.config[SemanticsActions.OnClick].action?.invoke()
        assertEquals(listOf("qp_ui_fail"), retriedIds)

        val dismissBtn = initialNodes.firstOrNull { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == "Dismiss" }
        }
        assertNotNull("Expected Dismiss button for failed row", dismissBtn)
        dismissBtn!!.config[SemanticsActions.OnClick].action?.invoke()
        assertEquals(listOf("qp_ui_fail"), dismissedIds)

        // Initial countdown shows "Resets in <1m" before ticker advances past the reset window.
        assertTrue("Expected initial countdown text", initialTexts.any { it.contains("Resets in <1m") })

        // Advance clock past reset time and release one ticker step so MindScreen recomposes.
        fakeNowMs.addAndGet(65_000L)
        tickGate.trySend(Unit)
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)

        val updatedNodes = collectSemanticsNodes(controller.get(), mergingEnabled = true)
        val updatedTexts = updatedNodes.flatMap { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }
        }
        assertTrue("Expected live ticker to update countdown to Resetting soon", updatedTexts.any { it.contains("Resetting soon") })
        } finally {
            activityController?.pause()?.stop()?.destroy()
            ShadowLooper.idleMainLooper()
            ShadowChoreographer.reset()
        }
    }

    private fun collectSemanticsNodes(
        activity: ComponentActivity,
        mergingEnabled: Boolean = false,
    ): List<SemanticsNode> {
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content)
        val composeView = findComposeView(contentRoot)
            ?: error("Expected ComposeView inside activity content")
        val rootForTest = (0 until composeView.childCount)
            .map { composeView.getChildAt(it) }
            .filterIsInstance<RootForTest>()
            .firstOrNull()
            ?: error("Expected RootForTest child inside ComposeView")
        return rootForTest.semanticsOwner.getAllSemanticsNodes(mergingEnabled = mergingEnabled)
    }

    private fun findComposeView(view: View): ComposeView? {
        if (view is ComposeView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findComposeView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}
