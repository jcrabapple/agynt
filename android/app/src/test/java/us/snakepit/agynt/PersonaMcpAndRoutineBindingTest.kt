package us.snakepit.agynt

import android.content.Context
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.acp.CloudCommandBuilder
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.data.PersonaToolScope
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.ProotCommandBuilder
import us.snakepit.agynt.runtime.ProotLaunchConfig
import us.snakepit.agynt.service.RoutineRunnerService
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshExecAcpTransport
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.RoutineDraft
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class PersonaMcpAndRoutineBindingTest {
    private lateinit var app: AgyntApp
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Context>().applicationContext as AgyntApp
        runBlocking { app.mcpInitJob.join() }
        RoutineRunnerService.executeRoutineOverride = null
    }

    @Test
    fun personaToolScopeIntersectsGlobalEnabledAndPersonaAllowlist() {
        val now = ConversationStore.nowIso()
        val httpTransport = McpTransport.entries.first { it != McpTransport.STDIO }
        val s1 = McpServerRecord("srv_github", "GitHub", httpTransport, endpointUrl = "https://gh.example/mcp", enabled = true, createdAt = now, updatedAt = now)
        val s2 = McpServerRecord("srv_linear", "Linear", httpTransport, endpointUrl = "https://lin.example/mcp", enabled = true, createdAt = now, updatedAt = now)
        val s3 = McpServerRecord("srv_slack", "Slack", httpTransport, endpointUrl = "https://slk.example/mcp", enabled = false, createdAt = now, updatedAt = now)

        val effective = PersonaToolScope.effectiveMcpServers(
            globalServers = listOf(s1, s2, s3),
            allowedServerIds = setOf("srv_github", "srv_slack"),
        )
        // srv_slack is disabled globally so persona cannot expand beyond global enabled state
        assertEquals(listOf("srv_github"), effective.map { it.serverId })

        // Empty allowlist mounts 0 external servers
        val emptyEffective = PersonaToolScope.effectiveMcpServers(
            globalServers = listOf(s1, s2, s3),
            allowedServerIds = emptySet(),
        )
        assertTrue(emptyEffective.isEmpty())
    }

    @Test
    fun personaAndRoutineStoresPersistMcpAllowlistAndPersonaSlug() {
        val now = ConversationStore.nowIso()
        val coder = app.personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_CODER)!!
        app.personaStore.upsertPersona(
            coder.copy(allowedMcpServerIds = setOf("srv_github", "srv_linear")),
        )
        val reloadedPersona = app.personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_CODER)!!
        assertEquals(setOf("srv_github", "srv_linear"), reloadedPersona.allowedMcpServerIds)

        val routine = RoutineRecord(
            routineId = "rt_cloud_review",
            title = "Nightly Cloud Audit",
            prompt = "Check open PRs",
            targetMode = ConversationRecord.MODE_PROJECT_CLOUD,
            projectId = "proj_cloud_1",
            personaSlug = BuiltinPersonas.SLUG_CODER,
            cronOrSchedule = "daily:07:30",
            enabled = true,
            createdAt = now,
        )
        app.routineStore.upsertRoutine(routine)
        val reloadedRoutine = app.routineStore.getRoutine("rt_cloud_review")!!
        assertEquals(ConversationRecord.MODE_PROJECT_CLOUD, reloadedRoutine.targetMode)
        assertEquals("proj_cloud_1", reloadedRoutine.projectId)
        assertEquals(BuiltinPersonas.SLUG_CODER, reloadedRoutine.personaSlug)
    }

    @Test
    fun prootCommandBuilderEmitsExtraBindMountsAfterHomeMount() {
        val tmpRoot = File(app.cacheDir, "proot_bind_test").apply { mkdirs() }
        val isolatedCfg = File(tmpRoot, "routine_mcp_123.json").apply { writeText("{}") }
        val config = ProotLaunchConfig(
            guestCommand = listOf("/usr/bin/true"),
            extraBindMounts = listOf(isolatedCfg to AgyCliContract.GUEST_MCP_CONFIG_FILE),
        )
        val argv = ProotCommandBuilder.buildCommand(app.runtimeManager.paths, config)
        val homeIdx = argv.indexOf("${app.runtimeManager.paths.homeDir.absolutePath}:/root")
        val cfgIdx = argv.indexOf("${isolatedCfg.absolutePath}:${AgyCliContract.GUEST_MCP_CONFIG_FILE}")
        assertTrue("Expected /root bind mount", homeIdx > 0)
        assertTrue("Expected isolated mcp_config.json bind mount after /root", cfgIdx > homeIdx)
    }

    @Test
    fun routineBoundToCoderMountsZeroExternalMcpServersAndLeavesSharedConfigUntouched() {
        val now = ConversationStore.nowIso()
        val httpTransport = McpTransport.entries.first { it != McpTransport.STDIO }
        val gh = McpServerRecord("srv_gh_iso", "GitHub", httpTransport, endpointUrl = "https://gh.example/mcp", enabled = true, createdAt = now, updatedAt = now)
        val lin = McpServerRecord("srv_lin_iso", "Linear", httpTransport, endpointUrl = "https://lin.example/mcp", enabled = true, createdAt = now, updatedAt = now)
        app.mcpServerStore.upsertServer(gh)
        app.mcpServerStore.upsertServer(lin)

        // Allow GitHub on Agynt, 0 external servers on Coder
        val agynt = app.personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT)!!
        app.personaStore.upsertPersona(agynt.copy(allowedMcpServerIds = setOf("srv_gh_iso")))
        val coder = app.personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_CODER)!!
        app.personaStore.upsertPersona(coder.copy(allowedMcpServerIds = emptySet()))

        // Active UI chat is Agynt with GitHub mounted in shared config
        app.activePersonaSlug = BuiltinPersonas.SLUG_AGYNT
        app.syncMcpConfig(personaSlug = BuiltinPersonas.SLUG_AGYNT)
        val sharedFile = File(app.runtimeManager.paths.homeDir, ".gemini/config/mcp_config.json")
        val sharedBefore = sharedFile.readText()
        assertTrue("Shared config should contain GitHub for active Agynt persona", sharedBefore.contains("GitHub"))

        val routine = RoutineRecord(
            routineId = "rt_coder_iso",
            title = "Coder Local Check",
            prompt = "Audit workspace",
            targetMode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            personaSlug = BuiltinPersonas.SLUG_CODER,
            cronOrSchedule = "daily@08:00",
            enabled = true,
            createdAt = now,
        )
        app.routineStore.upsertRoutine(routine)

        var routineMcpKeys: Set<String> = emptySet()
        var capturedCommand: List<String> = emptyList()
        val latch = CountDownLatch(1)
        app.runtimeManager.prootRunner = { cmd, _, _ ->
            if (cmd.contains(BuiltinPersonas.SLUG_CODER)) {
                capturedCommand = cmd
                val isolatedFile = app.runtimeManager.lastOneShotBindMounts
                    .first { it.second == AgyCliContract.GUEST_MCP_CONFIG_FILE }
                    .first
                val serversObj = json.parseToJsonElement(isolatedFile.readText()).jsonObject["mcpServers"]!!.jsonObject
                routineMcpKeys = serversObj.keys
                assertEquals("Shared mcp_config.json must remain untouched during routine", sharedBefore, sharedFile.readText())
                latch.countDown()
            }
            ProcessResult(exitCode = 0, stdout = """{"response":"Audit clean","status":"SUCCESS"}""", stderr = "")
        }

        val intent = Intent(app, RoutineRunnerService::class.java).apply {
            putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, routine.routineId)
            putExtra(RoutineRunnerService.EXTRA_FORCE_RUN, true)
        }
        val controller = Robolectric.buildService(RoutineRunnerService::class.java, intent).create()
        try {
            controller.startCommand(0, 1)
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            val deadline = System.currentTimeMillis() + 5_000L
            while (controller.get().activeRunCountForTesting() > 0 && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(20)
            }
            // Only agynt-android loopback is mounted; 0 external MCP servers mounted for Coder
            assertEquals(setOf("agynt-android"), routineMcpKeys)
            assertTrue("Routine must run with --agent coder", capturedCommand.contains(BuiltinPersonas.SLUG_CODER))
            assertEquals("Shared mcp_config.json must remain untouched after routine", sharedBefore, sharedFile.readText())
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun cloudAgentRoutineExecutesWithPersonaInstructionsAndRecordsInboxResult() {
        val now = ConversationStore.nowIso()
        val cloudProject = PinnedProjectRecord(
            projectId = "proj_cloud_agynt",
            targetType = PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT,
            hostId = null,
            label = "agynt-core",
            workspacePath = "agynt-core",
            lastUsedAt = now,
        )
        app.remoteHostStore.upsertProject(cloudProject)

        val coder = app.personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_CODER)!!
        app.personaStore.upsertPersona(coder.copy(defaultThoughtLevel = "high"))
        app.workspaceManager.writePersonaAndSyncAgent(coder, "Always review diffs for security regressions.")

        val routine = RoutineRecord(
            routineId = "rt_cloud_audit",
            title = "Cloud Security Audit",
            prompt = "Check latest commits",
            targetMode = ConversationRecord.MODE_PROJECT_CLOUD,
            projectId = cloudProject.projectId,
            personaSlug = BuiltinPersonas.SLUG_CODER,
            cronOrSchedule = "daily@09:00",
            enabled = true,
            createdAt = now,
        )
        app.routineStore.upsertRoutine(routine)

        var capturedCmd: List<String> = emptyList()
        val latch = CountDownLatch(1)
        app.runtimeManager.prootRunner = { cmd, _, _ ->
            if (cmd.contains("--remote-agent")) {
                capturedCmd = cmd
                latch.countDown()
                val ndjson = listOf(
                    """{"event":"init","conversation_id":"cloud_sess_42"}""",
                    """{"event":"step_update","step_update":{"step_type":"agent_response","text_delta":"Cloud review found 0 issues."}}""",
                ).joinToString("\n")
                ProcessResult(exitCode = 0, stdout = ndjson, stderr = "")
            } else {
                ProcessResult(exitCode = 0, stdout = "{}", stderr = "")
            }
        }

        val intent = Intent(app, RoutineRunnerService::class.java).apply {
            putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, routine.routineId)
            putExtra(RoutineRunnerService.EXTRA_FORCE_RUN, true)
        }
        val controller = Robolectric.buildService(RoutineRunnerService::class.java, intent).create()
        try {
            controller.startCommand(0, 1)
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            val deadline = System.currentTimeMillis() + 5_000L
            while (controller.get().activeRunCountForTesting() > 0 && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(20)
            }

            assertTrue(capturedCmd.contains("--remote-agent"))
            assertTrue(capturedCmd.contains("--project"))
            assertTrue(capturedCmd.contains("agynt-core"))
            assertTrue(capturedCmd.contains("--thought-level"))
            assertTrue(capturedCmd.contains("high"))
            val promptArg = capturedCmd.first { it.startsWith("-p=") }
            assertTrue(promptArg.contains("Always review diffs for security regressions."))
            assertTrue(promptArg.contains("Check latest commits"))

            val updated = app.routineStore.getRoutine(routine.routineId)!!
            assertEquals("ok", updated.lastStatus)
            assertNotNull(updated.lastConversationId)
            val conv = app.conversationStore.getConversation(updated.lastConversationId!!)!!
            assertEquals(ConversationRecord.MODE_PROJECT_CLOUD, conv.mode)
            assertEquals(BuiltinPersonas.SLUG_CODER, conv.agentId)
            assertEquals("cloud_sess_42", conv.acpSessionId)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun sshAndCloudTransportsInjectPersonaInstructionsAndEffort() {
        val cloudCmd = CloudCommandBuilder.buildCommand(
            promptText = "Audit PR #42",
            projectName = "agynt-core",
            conversationId = null,
            personaInstructions = "Be strict about error handling.",
            thoughtLevel = "high",
        )
        assertTrue(cloudCmd.contains("--thought-level"))
        assertTrue(cloudCmd.contains("high"))
        val cloudPrompt = cloudCmd.first { it.startsWith("-p=") }
        assertTrue(cloudPrompt.contains("[Persona Instructions]"))
        assertTrue(cloudPrompt.contains("Be strict about error handling."))
        assertTrue(cloudPrompt.contains("Audit PR #42"))

        val sshCmd = SshExecAcpTransport.buildExecCommand(
            agyBinPath = "~/.local/bin/agy",
            resolvedWorkspacePath = "/home/dev/repo",
            personaInstructions = "Focus on concurrency bugs.",
            thoughtLevel = "medium",
        )
        assertTrue(sshCmd.contains("AGYNT_PERSONA_INSTRUCTIONS="))
        assertTrue(sshCmd.contains("AGYNT_THOUGHT_LEVEL="))
        assertTrue(sshCmd.contains("medium"))

        val dummyHost = RemoteHostRecord(
            hostId = "h1",
            label = "dev",
            hostname = "10.0.0.1",
            username = "dev",
            authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
            createdAt = ConversationStore.nowIso(),
        )
        val transport = SshExecAcpTransport(
            sshClient = app.sshClientManager,
            host = dummyHost,
            auth = SshAuthConfig.TailscaleSsh,
            workspacePath = "/home/dev/repo",
            personaInstructions = "Focus on concurrency bugs.",
            thoughtLevel = "medium",
        )
        val promptFrame = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 7)
            put("method", "session/prompt")
            put(
                "params",
                buildJsonObject {
                    put("sessionId", "s1")
                    put(
                        "prompt",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("type", "text")
                                    put("text", "Check locks")
                                },
                            )
                        },
                    )
                },
            )
        }
        val injected = transport.maybeInjectPersonaIntoFrame(promptFrame)
        val text1 = injected["params"]!!.jsonObject["prompt"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(text1.contains("[Persona Instructions]"))
        assertTrue(text1.contains("Focus on concurrency bugs."))
        assertTrue(text1.contains("Check locks"))

        // Second prompt on same session must NOT double-inject
        val second = transport.maybeInjectPersonaIntoFrame(promptFrame)
        val text2 = second["params"]!!.jsonObject["prompt"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertEquals("Check locks", text2)
    }

    @Test
    fun viewModelPersistsAndRestoresPersonaOnRemoteSshAndCloudConversations() {
        val now = ConversationStore.nowIso()
        val host = RemoteHostRecord(
            hostId = "h_persona_test",
            label = "devbox",
            hostname = "10.0.0.5",
            username = "dev",
            authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
            createdAt = now,
        )
        app.remoteHostStore.upsertHost(host)

        val vm = AgyntViewModel(app, SavedStateHandle())
        val deadlineInit = System.currentTimeMillis() + 3_000L
        while (vm.personas.value.isEmpty() && System.currentTimeMillis() < deadlineInit) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }

        // Start SSH chat and switch persona to Coder
        vm.startHostChat(
            host = host,
            workspacePath = "~/repo",
            attachMode = RemoteAttachMode.ACP_DIRECT,
        )
        val sshConvId = vm.activeConversationId.value!!
        val waitCreate = System.currentTimeMillis() + 3_000L
        while (app.conversationStore.getConversation(sshConvId) == null && System.currentTimeMillis() < waitCreate) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }

        vm.switchPersona(BuiltinPersonas.SLUG_CODER)
        val waitSwitch = System.currentTimeMillis() + 3_000L
        while (app.conversationStore.getConversation(sshConvId)?.agentId != BuiltinPersonas.SLUG_CODER && System.currentTimeMillis() < waitSwitch) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        assertEquals(BuiltinPersonas.SLUG_CODER, vm.activePersonaSlug.value)
        assertEquals(BuiltinPersonas.SLUG_CODER, app.conversationStore.getConversation(sshConvId)?.agentId)

        // Open a local Agynt chat, then reopen the SSH chat and verify Coder is restored
        vm.startNewConversation(personaSlug = BuiltinPersonas.SLUG_AGYNT)
        assertEquals(BuiltinPersonas.SLUG_AGYNT, vm.activePersonaSlug.value)

        vm.openConversation(sshConvId)
        val waitReopen = System.currentTimeMillis() + 3_000L
        while (vm.activePersonaSlug.value != BuiltinPersonas.SLUG_CODER && System.currentTimeMillis() < waitReopen) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        assertEquals(BuiltinPersonas.SLUG_CODER, vm.activePersonaSlug.value)

        // Save a Cloud routine via ViewModel and verify personaSlug + targetMode persist
        vm.saveRoutine(
            RoutineDraft(
                title = "Cloud Daily",
                prompt = "Check CI",
                schedule = "daily@07:30",
                targetMode = ConversationRecord.MODE_PROJECT_CLOUD,
                projectId = "proj_cloud_agynt",
                personaSlug = BuiltinPersonas.SLUG_WRITER,
            ),
        )
        val waitRoutine = System.currentTimeMillis() + 3_000L
        while (app.routineStore.listRoutines().none { it.title == "Cloud Daily" } && System.currentTimeMillis() < waitRoutine) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        val savedRt = app.routineStore.listRoutines().first { it.title == "Cloud Daily" }
        assertEquals(ConversationRecord.MODE_PROJECT_CLOUD, savedRt.targetMode)
        assertEquals("proj_cloud_agynt", savedRt.projectId)
        assertEquals(BuiltinPersonas.SLUG_WRITER, savedRt.personaSlug)
    }
}
