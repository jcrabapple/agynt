package us.snakepit.agynt

import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.backup.BackupSecurityDiff
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.McpJsonImporter
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.service.RoutineRunnerService
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.BackupSyncCard
import us.snakepit.agynt.ui.BackupUiState
import us.snakepit.agynt.ui.ExternalMcpServersCard
import us.snakepit.agynt.ui.RestoreSecurityReview
import us.snakepit.agynt.ui.stdioImportWarningFor
import us.snakepit.agynt.widget.AgyntWidgets
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class Wave3SecurityRegressionTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking { app.mcpInitJob.join() }
    }

    @After
    fun tearDown() {
        app.runtimeManager.prootRunner = null
        app.activePersonaToolGroups = null
        AgyntWidgets.onRefreshAll = null
        app.mcpServer.stop()
    }

    @Test
    fun routineRunnerUsesScopedAgyntMcpServerWithoutInheritingOrMutatingActiveUiPersona() {
        // Global settings allow DEVICE_AND_NOTES + CLIPBOARD + CALENDAR
        app.preferences.setToolGroupEnabled(PhoneToolGroup.DEVICE_AND_NOTES, true)
        app.preferences.setToolGroupEnabled(PhoneToolGroup.CLIPBOARD, true)
        app.preferences.setToolGroupEnabled(PhoneToolGroup.CALENDAR, true)

        // UI currently has restricted `writer` persona active (DEVICE_AND_NOTES only)
        val writerGroups = setOf(PhoneToolGroup.DEVICE_AND_NOTES)
        app.activePersonaToolGroups = writerGroups
        app.syncMcpConfig()

        val routine = RoutineRecord(
            routineId = "rout_iso_1",
            title = "Morning Calendar Check",
            prompt = "Check my calendar",
            cronOrSchedule = "daily@08:00",
            targetMode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            enabled = true,
            createdAt = "2026-12-29T00:00:00Z",
        )
        app.routineStore.upsertRoutine(routine)

        val routineToolsSeen = mutableSetOf<String>()
        val uiToolsSeenDuringRoutine = mutableSetOf<String>()
        var personaGroupsDuringRoutine: Set<PhoneToolGroup>? = null
        val prootRan = CountDownLatch(1)
        val json = Json { ignoreUnknownKeys = true }
        val client = OkHttpClient()
        val mediaType = "application/json; charset=utf-8".toMediaType()

        app.runtimeManager.prootRunner = { _, _, _ ->
            personaGroupsDuringRoutine = app.activePersonaToolGroups

            // Read the isolated per-run mcp_config.json bind-mounted for the routine's agy process
            val isolatedCfgFile = app.runtimeManager.lastOneShotBindMounts
                .firstOrNull { it.second == us.snakepit.agynt.runtime.AgyCliContract.GUEST_MCP_CONFIG_FILE }
                ?.first
                ?: error("Expected isolated mcp_config.json bind mount for routine run")
            val cfgObj = json.parseToJsonElement(isolatedCfgFile.readText()).jsonObject["mcpServers"]!!.jsonObject
            val agyntEntry = cfgObj["agynt-android"]!!.jsonObject
            val routineUrl = agyntEntry["serverUrl"]!!.jsonPrimitive.content
            val routineAuth = agyntEntry["headers"]!!.jsonObject["Authorization"]!!.jsonPrimitive.content

            // Shared mcp_config.json must NOT be overwritten while the background routine runs
            val sharedCfg = json.parseToJsonElement(
                File(app.runtimeManager.paths.homeDir, ".gemini/config/mcp_config.json").readText(),
            ).jsonObject["mcpServers"]!!.jsonObject["agynt-android"]!!.jsonObject
            assertEquals(app.mcpServer.serverUrl, sharedCfg["serverUrl"]!!.jsonPrimitive.content)

            fun fetchTools(url: String, authHeader: String): Set<String> {
                val payload = """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}"""
                client.newCall(
                    Request.Builder()
                        .url(url)
                        .header("Authorization", authHeader)
                        .post(payload.toRequestBody(mediaType))
                        .build(),
                ).execute().use { resp ->
                    assertEquals(200, resp.code)
                    val tools = json.parseToJsonElement(resp.body.string())
                        .jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
                    return tools.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()
                }
            }

            routineToolsSeen.addAll(fetchTools(routineUrl, routineAuth))
            uiToolsSeenDuringRoutine.addAll(fetchTools(app.mcpServer.serverUrl, "Bearer ${app.mcpServer.bearerToken}"))
            prootRan.countDown()

            ProcessResult(
                exitCode = 0,
                stdout = """{"response":"Checked calendar","status":"SUCCESS"}""",
                stderr = "",
            )
        }

        val intent = Intent(app, RoutineRunnerService::class.java).apply {
            putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, routine.routineId)
            putExtra(RoutineRunnerService.EXTRA_FORCE_RUN, true)
        }
        val controller = Robolectric.buildService(RoutineRunnerService::class.java, intent).create()
        try {
            controller.startCommand(0, 1)

            assertTrue("Expected prootRunner to execute", prootRan.await(5, TimeUnit.SECONDS))
            val deadline = System.currentTimeMillis() + 5_000L
            while (controller.get().activeRunCountForTesting() > 0 && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(20)
            }

            assertEquals(writerGroups, personaGroupsDuringRoutine)
            assertEquals(writerGroups, app.activePersonaToolGroups)
            assertTrue("Routine must see agynt's calendar tool", "calendar_list_events" in routineToolsSeen)
            assertTrue("Routine must see agynt's clipboard tool", "clipboard_read" in routineToolsSeen)
            assertFalse("UI server must remain restricted to writer persona", "calendar_list_events" in uiToolsSeenDuringRoutine)
            assertFalse("UI server must remain restricted to writer persona", "clipboard_read" in uiToolsSeenDuringRoutine)
            assertTrue("UI server must still expose writer's device_status", "device_status" in uiToolsSeenDuringRoutine)

            // mcp_config.json must be restored to UI server URL after routine ends
            val restoredCfg = json.parseToJsonElement(
                File(app.runtimeManager.paths.homeDir, ".gemini/config/mcp_config.json").readText(),
            ).jsonObject["mcpServers"]!!.jsonObject["agynt-android"]!!.jsonObject
            assertEquals(app.mcpServer.serverUrl, restoredCfg["serverUrl"]!!.jsonPrimitive.content)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun openConversationRefusesToSwitchOrClobberWhileLocalTurnIsBusy() = runBlocking {
        val stateField = app.runtimeManager.javaClass.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (stateField.get(app.runtimeManager) as MutableStateFlow<BootstrapState>).value =
            BootstrapState.Ready("0.1.0-test", StorageMetrics(0, 0, 0, 0, 0), 10L)

        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "conv_other_1",
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/root/agynt",
                title = "Other Chat",
                agentId = BuiltinPersonas.SLUG_CODER,
                updatedAt = "2026-12-29T00:00:00Z",
                createdAt = "2026-12-29T00:00:00Z",
            ),
        )

        val promptGate = CompletableDeferred<Unit>()
        val busyTransport = object : AcpTransport {
            private val _state = MutableStateFlow<TransportState>(TransportState.Disconnected)
            override val state: StateFlow<TransportState> = _state.asStateFlow()
            private val _frames = MutableSharedFlow<JsonObject>(replay = 0, extraBufferCapacity = 32)
            override val incomingFrames: SharedFlow<JsonObject> = _frames.asSharedFlow()
            private val _stderr = MutableStateFlow<List<String>>(emptyList())
            override val stderrTail: StateFlow<List<String>> = _stderr.asStateFlow()

            override suspend fun connect() {
                _state.value = TransportState.Connected
            }

            override suspend fun send(frame: JsonObject) {
                val id = frame["id"] ?: return
                val method = frame["method"]?.jsonPrimitive?.content ?: return
                when (method) {
                    "initialize" -> _frames.emit(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id)
                            put("result", buildJsonObject {
                                put("protocolVersion", 1)
                                put("agentInfo", buildJsonObject { put("name", "fake"); put("version", "1.0") })
                            })
                        },
                    )
                    "session/new" -> _frames.emit(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id)
                            put("result", buildJsonObject {
                                put("sessionId", "sid_busy")
                                put("configOptions", buildJsonArray {})
                            })
                        },
                    )
                    "session/prompt" -> {
                        promptGate.await()
                        _frames.emit(
                            buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("id", id)
                                put("result", buildJsonObject { put("stopReason", "end_turn") })
                            },
                        )
                    }
                }
            }

            override suspend fun disconnect(graceful: Boolean) {
                _state.value = TransportState.Disconnected
            }
        }

        val store = ViewModelStore()
        val vm = ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = AgyntViewModel(
                    application = app,
                    ioDispatcher = Dispatchers.IO,
                    localTransportFactory = { _, _ -> busyTransport },
                ) as T
            },
        )[AgyntViewModel::class.java]

        try {
            vm.startNewConversation()
            val originalConvId = vm.activeConversationId.value
            assertNotNull(originalConvId)

            val turnJob = async(Dispatchers.IO) {
                vm.sendPrompt("Long running task")
            }
            val deadline = System.currentTimeMillis() + 3_000L
            while (!vm.isLocalSessionBusy() && System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(15)
            }
            assertTrue("Expected local session to be busy", vm.isLocalSessionBusy())

            // Attempt to open another conversation while streaming
            vm.openConversation("conv_other_1")
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals("Must not switch conversation while local session is busy", originalConvId, vm.activeConversationId.value)
            assertTrue(
                "Expected busy warning in statusMessage, got: ${vm.statusMessage.value}",
                vm.statusMessage.value?.contains("Finish or stop", ignoreCase = true) == true,
            )

            promptGate.complete(Unit)
            turnJob.await()
        } finally {
            promptGate.complete(Unit)
            store.clear()
        }
    }

    @Test
    fun actionGuardBrokerForcesOneTimeApprovalForTier3EvenWhenCallerPassesAllowSavedRuleTrue() = runBlocking {
        var saveCalled = false
        val broker = ActionGuardBroker(
            hasAllowRule = { true },
            saveAllowRule = { saveCalled = true },
            isInteractiveUiAvailable = { true },
        )

        for (tool in listOf("screen_tap", "screen_type", "screen_scroll", "app_launch")) {
            val job = async(Dispatchers.Default) {
                broker.requestApproval(
                    toolName = tool,
                    headline = "Tier 3 $tool",
                    summary = "Test",
                    rawArgsJson = "{}",
                    allowSavedRule = true,
                )
            }
            var pending = broker.pendingGuard.value
            repeat(40) {
                if (pending != null) return@repeat
                delay(10)
                pending = broker.pendingGuard.value
            }
            val guard = requireNotNull(pending) { "Expected prompt for $tool despite saved rule" }
            assertTrue("Expected isSensitive=true for Tier 3 tool $tool", guard.isSensitive)
            broker.resolve(guard.requestId, ActionGuardDecision.ALLOW_ALWAYS)
            assertEquals(
                "ALLOW_ALWAYS must downgrade to ALLOW_ONCE for $tool",
                ActionGuardDecision.ALLOW_ONCE,
                job.await(),
            )
            assertFalse("saveAllowRule must never be called for $tool", saveCalled)
        }
    }

    @Test
    fun viewModelRestoreStagesSecurityReviewDialogWhenBackupWidensPermissions() = runBlocking {
        val store = ViewModelStore()
        val vm = ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    AgyntViewModel(app, ioDispatcher = Dispatchers.IO) as T
            },
        )[AgyntViewModel::class.java]
        try {
            vm.handleInspectedRestore(
                bytes = ByteArray(0),
                passphrase = "pw",
                mode = RestoreMode.MERGE,
                sourceLabel = "remote-backup.agyntbak",
                diff = BackupSecurityDiff(
                    isLegacyMemoryZip = false,
                    addedAllowRules = listOf("clipboard_write"),
                    addedToolGroups = listOf(PhoneToolGroup.ACCESSIBILITY),
                    addedMcpServers = listOf("local-shell"),
                ),
            )
            val review = vm.backupUiState.value.pendingSecurityReview
            assertNotNull("Expected pendingSecurityReview when backup widens permissions", review)
            assertEquals("remote-backup.agyntbak", review!!.sourceLabel)
            assertEquals(listOf("clipboard_write"), review.addedAllowRules)
            assertEquals(listOf(PhoneToolGroup.ACCESSIBILITY), review.addedToolGroups)
            assertEquals(listOf("local-shell"), review.addedMcpServers)

            review.onCancel()
            assertNull(vm.backupUiState.value.pendingSecurityReview)
            assertEquals("Backup restore cancelled.", vm.statusMessage.value)
        } finally {
            store.clear()
        }
    }

    @Test
    fun backupSyncCardAndExternalMcpCardRenderSecurityWarningsWithoutCrash() {
        val parsed = McpJsonImporter.parse(
            """
            {
              "mcpServers": {
                "remote-gh": { "serverUrl": "https://api.githubcopilot.com/mcp" },
                "local-shell": { "command": "npx", "args": ["-y", "mcp-fs"] }
              }
            }
            """.trimIndent(),
        )
        assertNull(parsed.error)
        assertNull(stdioImportWarningFor(parsed.servers.filter { it.transport != McpTransport.STDIO }))
        val warning = stdioImportWarningFor(parsed.servers)
        assertNotNull("Expected STDIO import warning", warning)
        assertTrue(warning!!.contains("local-shell"))
        assertTrue(warning.contains("local program"))

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                BackupSyncCard(
                    state = BackupUiState(
                        lastSkippedSecurityNotice = "Kept local security settings (skipped 1 auto-allow rule(s), 1 tool group(s)).",
                        pendingSecurityReview = RestoreSecurityReview(
                            sourceLabel = "test.agyntbak",
                            mode = RestoreMode.MERGE,
                            addedAllowRules = listOf("clipboard_write"),
                            addedToolGroups = listOf(PhoneToolGroup.ACCESSIBILITY),
                            addedMcpServers = listOf("local-shell"),
                            onConfirmKeepLocal = {},
                            onConfirmApplySecurity = {},
                            onCancel = {},
                        ),
                    ),
                    onSaveWebDavConfig = { _, _, _, _, _, _, _ -> },
                    onTestWebDavConnection = { _, _, _, _ -> },
                    onBackupNow = {},
                    onRefreshRemoteBackups = {},
                    onRestoreFromWebDav = { _, _, _ -> },
                    onExportEncryptedBackup = { _, _ -> },
                    onRestoreFromLocalUri = { _, _, _ -> },
                    onRollbackSnapshot = {},
                    onDismissSshNotice = {},
                )
                ExternalMcpServersCard(
                    servers = emptyList(),
                    runtimeAwake = false,
                    configDirty = false,
                    testInProgress = false,
                    testResult = null,
                    onLoadSecret = { us.snakepit.agynt.security.StoredMcpSecret() },
                    onSaveServer = {},
                    onToggleEnabled = { _, _ -> },
                    onDeleteServer = {},
                    onTestConnection = {},
                    onClearTestResult = {},
                    onImportServers = {},
                    onReloadRuntime = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()
    }
}
