package us.snakepit.agynt

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.SavedStateViewModelFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.UserAuthNoneFactory
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowWindowManagerImpl
import us.snakepit.agynt.acp.ChatRecoveryCategory
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationPersistenceScheduler
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ExportFormat
import us.snakepit.agynt.data.ExportOptions
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.mcp.McpConnectionTester
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.SystemDoctor
import us.snakepit.agynt.security.EncryptedPayload
import us.snakepit.agynt.security.SshCryptoInit
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.security.VaultCipherEngine
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import us.snakepit.agynt.ssh.SshProbeProgress
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntAdaptiveTabsScaffold
import us.snakepit.agynt.ui.AgyntShellRoute
import us.snakepit.agynt.ui.AgyntTab
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.ChatConsoleScreenContent
import us.snakepit.agynt.ui.ChatOverflowMenuItems
import us.snakepit.agynt.ui.DiffUiState
import us.snakepit.agynt.ui.HandOffToProjectSheet
import us.snakepit.agynt.ui.HostDraftRequest
import us.snakepit.agynt.ui.McpServerDraft
import us.snakepit.agynt.ui.ProjectsScreen
import us.snakepit.agynt.ui.RoutineDraft
import us.snakepit.agynt.ui.SwitchWorkspaceSheet
import us.snakepit.agynt.ui.TABLET_CONTENT_MAX_WIDTH_DP
import us.snakepit.agynt.ui.TABLET_LIST_PANE_MAX_WIDTH_DP
import us.snakepit.agynt.ui.TABLET_LIST_PANE_MIN_WIDTH_DP
import us.snakepit.agynt.ui.computeTabletListPaneWidth
import us.snakepit.agynt.ui.controllers.DetachedSshTurnCoordinator
import us.snakepit.agynt.ui.controllers.HostProjectsCoordinator
import us.snakepit.agynt.ui.controllers.McpAndDiagnosticsCoordinator
import us.snakepit.agynt.ui.controllers.NoticeScope
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.ui.controllers.RoutineAndPushCoordinator
import us.snakepit.agynt.ui.controllers.ScopedNoticeChannel
import us.snakepit.agynt.ui.controllers.ScopedUiNotice
import us.snakepit.agynt.ui.shouldUseNavigationRail
import us.snakepit.agynt.voice.VoiceModeUiState
import us.snakepit.agynt.voice.VoiceRecoveryMode
import us.snakepit.agynt.widget.AgyntWidgets
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class Wave5ArchitectureAndAdaptiveLayoutTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        AgyntWidgets.onRefreshAll = null
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
    }

    private class PassthroughCipher : VaultCipherEngine {
        override fun encrypt(plaintext: ByteArray): EncryptedPayload =
            EncryptedPayload(iv = ByteArray(12), ciphertext = plaintext)

        override fun decrypt(payload: EncryptedPayload): ByteArray = payload.ciphertext
    }

    private fun newViewModel(
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        vaultOverride: SshKeyVault? = null,
    ): Pair<AgyntViewModel, ViewModelStore> {
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(
                    application = app,
                    ioDispatcher = Dispatchers.IO,
                    sshKeyVaultOverride = vaultOverride,
                    savedStateHandle = savedStateHandle,
                ) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        return vm to store
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(15)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private fun findRootsForTest(group: ViewGroup, out: MutableList<RootForTest>) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is RootForTest) out += child
            if (child is ViewGroup) findRootsForTest(child, out)
        }
    }

    private fun collectAllWindowSemanticsNodes(
        activity: ComponentActivity,
        includeDialogs: Boolean = true,
    ): List<SemanticsNode> {
        val roots = mutableListOf<RootForTest>()
        (activity.window.decorView as? ViewGroup)?.let { findRootsForTest(it, roots) }
        if (includeDialogs) {
            ShadowDialog.getShownDialogs().filter { it.isShowing }.forEach { dialog ->
                (dialog.window?.decorView as? ViewGroup)?.let { findRootsForTest(it, roots) }
            }
            runCatching {
                val shadowWm = Shadow.extract<ShadowWindowManagerImpl>(activity.windowManager)
                shadowWm.views.forEach { view ->
                    if (view is ViewGroup) findRootsForTest(view, roots)
                }
            }
        }
        return roots.distinct().flatMap {
            it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
        }
    }

    private fun SemanticsNode.textsAndDescs(): List<String> {
        val out = mutableListOf<String>()
        if (config.contains(SemanticsProperties.Text)) {
            config[SemanticsProperties.Text].forEach { out += it.text }
        }
        if (config.contains(SemanticsProperties.EditableText)) {
            out += config[SemanticsProperties.EditableText].text
        }
        if (config.contains(SemanticsProperties.ContentDescription)) {
            out += config[SemanticsProperties.ContentDescription]
        }
        return out
    }

    private fun pumpComposeFrames(steps: Int = 15) {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        repeat(steps) {
            ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
        }
    }

    private fun clickNodeWithTextOrDesc(activity: ComponentActivity, label: String) {
        val nodes = collectAllWindowSemanticsNodes(activity)
        var target: SemanticsNode? = nodes.firstOrNull { node ->
            node.textsAndDescs().any { it == label }
        }
        while (target != null && !target.config.contains(SemanticsActions.OnClick)) {
            target = target.parent
        }
        assertNotNull("Expected clickable node for '$label'", target)
        target!!.config[SemanticsActions.OnClick].action?.invoke()
        pumpComposeFrames()
    }

    // ── HIGH-13: SavedStateHandle & MainActivity process-death restoration ────

    @Test
    fun savedStateHandleRestoresTabConversationHostSelectionAndNonSecretDraftAcrossRecreation() {
        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }

        val host = RemoteHostRecord(
            hostId = "host_saved_1",
            label = "Build Box",
            hostname = "buildbox.tailnet.ts.net",
            port = 22,
            username = "dev",
            authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
            defaultWorkspace = "/srv/repo",
            createdAt = "2026-12-30T00:00:00Z",
        )
        app.remoteHostStore.upsertHost(host)

        val convId = "pconv_saved_1"
        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = convId,
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = host.hostId,
                workspacePath = "/srv/repo",
                title = "Build Repo",
                updatedAt = "2026-12-30T00:01:00Z",
                createdAt = "2026-12-30T00:00:00Z",
            ),
        )
        app.conversationStore.replaceMessages(
            convId,
            listOf(
                TimelineItem.UserMessage("u1", "Run tests"),
                TimelineItem.AssistantMessage("a1", "All green"),
            ),
        )

        val firstHandle = SavedStateHandle()
        val (vm1, store1) = newViewModel(savedStateHandle = firstHandle)
        try {
            assertTrue(initDone.await(5, TimeUnit.SECONDS))
            vm1.selectTab(AgyntTab.PROJECTS)
            vm1.openConversation(convId)
            waitUntil { vm1.activeConversationId.value == convId && vm1.sessionState.value.items.size == 2 }
            vm1.toggleAttachMode()
            vm1.onDraftChange("Unsent prompt across process death")
            assertEquals(AgyntTab.PROJECTS, vm1.currentTab.value)
            assertEquals(RemoteAttachMode.SERVER_DETACHED, vm1.activeAttachMode.value)
        } finally {
            store1.clear()
        }

        // Simulate process death recreation: serialize SavedStateHandle keys into a fresh SavedStateHandle.
        val snapshotMap = firstHandle.keys().associateWith { key -> firstHandle.get<Any?>(key) }
        val allowedSafeKeys = setOf(
            AgyntViewModel.STATE_SELECTED_TAB,
            AgyntViewModel.STATE_SELECTED_MIND_SECTION,
            AgyntViewModel.STATE_ACTIVE_CONVERSATION_ID,
            AgyntViewModel.STATE_ACTIVE_CONVERSATION_MODE,
            AgyntViewModel.STATE_ACTIVE_HOST_ID,
            AgyntViewModel.STATE_ACTIVE_HOST_LABEL,
            AgyntViewModel.STATE_ACTIVE_WORKSPACE_PATH,
            AgyntViewModel.STATE_ACTIVE_ATTACH_MODE,
            AgyntViewModel.STATE_ACTIVE_PERSONA_SLUG,
            AgyntViewModel.STATE_ACTIVE_DRAFT,
            AgyntViewModel.STATE_CHAT_MODE_FILTER,
            AgyntViewModel.STATE_CHAT_SEARCH_QUERY,
            AgyntViewModel.STATE_PENDING_SHARE_ID,
        )
        assertTrue("Expected non-empty SavedStateHandle keys", snapshotMap.keys.isNotEmpty())
        assertTrue(
            "SavedStateHandle keys must be strictly a subset of known-safe non-secret agynt_* allowlist; unexpected=${snapshotMap.keys - allowedSafeKeys}",
            allowedSafeKeys.containsAll(snapshotMap.keys),
        )
        assertTrue(
            "Every SavedStateHandle key must start with agynt_; found=${snapshotMap.keys}",
            snapshotMap.keys.all { it.startsWith("agynt_") },
        )
        val recreatedHandle = SavedStateHandle(snapshotMap)
        val init2Done = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { init2Done.countDown() }
        val (vm2, store2) = newViewModel(savedStateHandle = recreatedHandle)
        try {
            assertTrue(init2Done.await(5, TimeUnit.SECONDS))
            waitUntil { vm2.sessionState.value.items.size == 2 }

            assertEquals(AgyntTab.PROJECTS, vm2.currentTab.value)
            assertEquals(convId, vm2.activeConversationId.value)
            assertEquals(ConversationRecord.MODE_PROJECT_SSH, vm2.activeConversationMode.value)
            assertEquals("Build Box", vm2.activeHostLabel.value)
            assertEquals("/srv/repo", vm2.activeWorkspacePath.value)
            assertEquals(RemoteAttachMode.SERVER_DETACHED, vm2.activeAttachMode.value)
            assertEquals("Unsent prompt across process death", vm2.activeDraft.value)
            assertEquals("Build Repo", vm2.sessionState.value.title)
            assertEquals(2, vm2.sessionState.value.items.size)
        } finally {
            store2.clear()
        }
    }

    @Test
    fun mainActivitySavesAndRestoresPendingDeepLinkExportAndAudioModeViaSavedInstanceState() {
        val launchIntent = Intent(app, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID, "conv_deeplink_99")
            putExtra(MainActivity.EXTRA_LAUNCH_ACTION, MainActivity.LAUNCH_ACTION_INBOX)
        }
        val controller1 = Robolectric.buildActivity(MainActivity::class.java, launchIntent).create()
        val activity1 = controller1.get()
        try {
            // Verify SavedStateViewModelFactory can construct AgyntViewModel with SavedStateHandle cleanly.
            val factoryVm = ViewModelProvider(
                activity1,
                SavedStateViewModelFactory(app, activity1),
            )[AgyntViewModel::class.java]
            assertNotNull(factoryVm)

            // Populate pendingSaveExport and pendingAudioMode via reflection to test full onSaveInstanceState round-trip.
            val exportField = MainActivity::class.java.getDeclaredField("pendingSaveExport\$delegate")
            exportField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val exportState = exportField.get(activity1) as androidx.compose.runtime.MutableState<Pair<String, ExportOptions>?>
            exportState.value = "conv_export_42" to ExportOptions(format = ExportFormat.JSON, includeReasoningAndTools = false)

            val audioField = MainActivity::class.java.getDeclaredField("pendingAudioMode\$delegate")
            audioField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val audioState = audioField.get(activity1) as androidx.compose.runtime.MutableState<VoiceRecoveryMode?>
            audioState.value = VoiceRecoveryMode.DICTATE

            val savedBundle = Bundle()
            controller1.saveInstanceState(savedBundle)
            assertEquals("conv_deeplink_99", savedBundle.getString(MainActivity.STATE_PENDING_OPEN_CONVERSATION_ID))
            assertEquals(MainActivity.LAUNCH_ACTION_INBOX, savedBundle.getString(MainActivity.STATE_PENDING_LAUNCH_ACTION))
            assertEquals("conv_export_42", savedBundle.getString(MainActivity.STATE_PENDING_EXPORT_CONV_ID))
            assertEquals(ExportFormat.JSON.name, savedBundle.getString(MainActivity.STATE_PENDING_EXPORT_FORMAT))
            assertFalse(savedBundle.getBoolean(MainActivity.STATE_PENDING_EXPORT_REASONING))
            assertEquals(VoiceRecoveryMode.DICTATE.name, savedBundle.getString(MainActivity.STATE_PENDING_AUDIO_MODE))

            // Recreate Activity with empty Intent and savedBundle -> all pending states restored.
            val controller2 = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).create(savedBundle)
            try {
                val activity2 = controller2.get()

                val restoredLaunchField = MainActivity::class.java.getDeclaredField("pendingLaunchAction\$delegate")
                restoredLaunchField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val restoredLaunch = (restoredLaunchField.get(activity2) as androidx.compose.runtime.MutableState<String?>).value
                assertEquals(MainActivity.LAUNCH_ACTION_INBOX, restoredLaunch)

                val restoredOpenField = MainActivity::class.java.getDeclaredField("pendingOpenConversationId\$delegate")
                restoredOpenField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val restoredOpen = (restoredOpenField.get(activity2) as androidx.compose.runtime.MutableState<String?>).value
                assertEquals("conv_deeplink_99", restoredOpen)

                @Suppress("UNCHECKED_CAST")
                val restoredExport = (exportField.get(activity2) as androidx.compose.runtime.MutableState<Pair<String, ExportOptions>?>).value
                assertEquals("conv_export_42" to ExportOptions(ExportFormat.JSON, includeReasoningAndTools = false), restoredExport)

                @Suppress("UNCHECKED_CAST")
                val restoredAudio = (audioField.get(activity2) as androidx.compose.runtime.MutableState<VoiceRecoveryMode?>).value
                assertEquals(VoiceRecoveryMode.DICTATE, restoredAudio)
            } finally {
                controller2.destroy()
            }
        } finally {
            controller1.destroy()
        }
        pumpComposeFrames(steps = 5)
    }

    // ── HIGH-12: Detached SSH StringBuilder coalescing & ChatErrorMapper ────

    @Test
    fun detachedTextCoalescerAndCoordinatorCoalesceStreamingChunksToolCardsAndMapErrors() = runBlocking {
        // 1. StringBuilder coalescer handles high-volume chunks cleanly.
        val coalescer = SshClientManager.DetachedTextCoalescer()
        assertTrue(coalescer.isBlank())
        assertNull(coalescer.flushIfDirty())
        val expected = StringBuilder()
        repeat(2_000) { idx ->
            val chunk = "tok$idx "
            expected.append(chunk)
            assertTrue(coalescer.append(chunk))
        }
        assertFalse(coalescer.isBlank())
        assertEquals(expected.length, coalescer.length())
        assertEquals(expected.toString(), coalescer.flushIfDirty())
        assertNull("Second flush without new chunks should return null", coalescer.flushIfDirty())

        // 2. Shared ChatErrorMapper error mapping for detached SSH failures & mid-turn disconnects.
        val timeoutMapped = DetachedSshTurnCoordinator.mapFailure(
            throwable = java.net.SocketTimeoutException("Read timed out"),
            rawError = "Read timed out",
            hadPartialOutput = true,
            hasDraft = false,
            target = ExecutionTarget.RemoteSsh("h1", "/repo", RemoteAttachMode.SERVER_DETACHED),
            failedPrompt = "do work",
        )
        assertTrue(timeoutMapped.notice.isError)
        assertEquals("reconnect", timeoutMapped.notice.recoveryAction)
        assertEquals(ChatRecoveryCategory.SSH_DISCONNECTED, timeoutMapped.recoveryState.category)

        // 3. End-to-end DetachedSshTurnCoordinator against embedded SSHD streaming deltas + tool events.
        SshCryptoInit.ensureBouncyCastle()
        val hostKeyFile = File(tempFolder.root, "hostkey_w5_${System.nanoTime()}.ser").toPath()
        val keyProvider = SimpleGeneratorHostKeyProvider(hostKeyFile).apply {
            algorithm = "RSA"
            keySize = 2048
        }
        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            CoreModuleProperties.TCP_NODELAY.set(this, true)
            setKeyPairProvider(keyProvider)
            userAuthFactories = listOf(UserAuthNoneFactory.INSTANCE)
            commandFactory = CommandFactory { _, cmd ->
                object : Command {
                    private var out: OutputStream? = null
                    private var err: OutputStream? = null
                    private var cb: ExitCallback? = null
                    override fun setInputStream(inStream: InputStream?) = Unit
                    override fun setOutputStream(out: OutputStream?) { this.out = out }
                    override fun setErrorStream(err: OutputStream?) { this.err = err }
                    override fun setExitCallback(callback: ExitCallback?) { this.cb = callback }
                    override fun start(channel: ChannelSession?, env: Environment?) {
                        thread(isDaemon = true) {
                            val o = out!!
                            if (cmd.contains("fail-detached")) {
                                err?.write("Permission denied (publickey)".toByteArray(StandardCharsets.UTF_8))
                                err?.flush()
                                cb?.onExit(1)
                                return@thread
                            }
                            val lines = listOf(
                                """{"event":"init","conversation_id":"det_real_77"}""",
                                """{"event":"step_update","step_update":{"step_type":"tool","tool_name":"read_file","state":"ACTIVE","step_index":"1"}}""",
                                """{"event":"step_update","step_update":{"step_type":"tool","tool_name":"read_file","state":"DONE","step_index":"1","output":"ok"}}""",
                                """{"event":"step_update","step_update":{"step_type":"agent_response","text_delta":"Hello "}}""",
                                """{"event":"step_update","step_update":{"step_type":"agent_response","text_delta":"from detached!"}}""",
                            )
                            lines.forEach { line ->
                                o.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
                            }
                            o.flush()
                            cb?.onExit(0)
                        }
                    }
                    override fun destroy(channel: ChannelSession?) = Unit
                }
            }
        }
        sshd.start()
        try {
            val serverKey = keyProvider.loadKeys(null).first().public
            val buf = org.apache.sshd.common.util.buffer.ByteArrayBuffer()
            buf.putRawPublicKey(serverKey)
            val fp = SshKeyVault.computeSha256Fingerprint(buf.compactData)
            val host = RemoteHostRecord(
                hostId = "h_det",
                label = "Detached Box",
                hostname = "127.0.0.1",
                port = sshd.port,
                username = "dev",
                authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
                hostKeySha256 = fp,
                createdAt = "2026-12-30T00:00:00Z",
            )
            val convId = "pconv_det_1"
            app.conversationStore.upsertConversation(
                ConversationRecord(
                    conversationId = convId,
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hostId = host.hostId,
                    workspacePath = "/repo",
                    title = "repo",
                    updatedAt = "2026-12-30T00:00:00Z",
                    createdAt = "2026-12-30T00:00:00Z",
                ),
            )
            val coordScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val scheduler = ConversationPersistenceScheduler(
                scope = coordScope,
                conversationStore = app.conversationStore,
                ioDispatcher = Dispatchers.IO,
            )
            val sessionState = MutableStateFlow(SessionUiState(title = "repo"))
            val completed = CompletableDeferred<SessionUiState>()
            val coordinator = DetachedSshTurnCoordinator(
                scope = coordScope,
                ioDispatcher = Dispatchers.IO,
                sshClient = SshClientManager(),
                conversationStore = app.conversationStore,
                persistenceScheduler = scheduler,
                loadAuthForHost = { SshAuthConfig.TailscaleSsh },
                isActiveConversation = { it == convId },
                readSessionState = { sessionState.value },
                writeSessionState = { next ->
                    sessionState.value = next
                    if (next.status == "idle" || next.status == "error") {
                        completed.complete(next)
                    }
                },
                writeChatRecoveryState = {},
                onClearDraftAfterDispatch = { _, _ -> },
                onPreserveDraftOnFailure = { _, _ -> },
                onUpdateHandoffCardStatus = { _, _ -> },
                onShouldDistill = { false },
                onDistillSession = {},
                onRefreshAfterHandoff = {},
                flushDelayMs = 5L,
            )
            coordinator.runInteractiveDetachedTurn(
                conversationId = convId,
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspace = "/repo",
                existingSid = null,
                prompt = "hello",
            )
            val finalState = withTimeout(5_000L) { completed.await() }
            assertEquals("det_real_77", finalState.sessionId)
            assertEquals("idle", finalState.status)
            val tool = finalState.items.filterIsInstance<TimelineItem.ToolCallBlock>().single()
            assertEquals("read_file", tool.title)
            assertEquals("completed", tool.status)
            val assistant = finalState.items.filterIsInstance<TimelineItem.AssistantMessage>().single()
            assertEquals("Hello from detached!", assistant.text)
            coordScope.cancel()
        } finally {
            sshd.stop(true)
        }
    }

    // ── HIGH-16: ScopedNoticeChannel & extracted coordinator unit tests ─────

    @Test
    fun scopedNoticeChannelIsolatesScopesProtectsErrorsAndCoordinatorsEmitCleanly() = runBlocking {
        val channel = ScopedNoticeChannel()
        val capturedEvents = mutableListOf<ScopedUiNotice>()
        val collectScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val collectJob = collectScope.launch {
            channel.events.collect { capturedEvents += it }
        }

        // Emit ERROR in CHAT, then INFO in MIND and INFO in CHAT -> CHAT error must survive!
        channel.emit(NoticeScope.CHAT, "Export failed.", NoticeSeverity.ERROR)
        channel.emit(NoticeScope.MIND, "Saved MEMORY.md", NoticeSeverity.SUCCESS)
        channel.emit(NoticeScope.CHAT, "Forked to new chat.", NoticeSeverity.INFO)

        assertEquals("Export failed.", channel.chatNotice.value?.message)
        assertEquals(NoticeSeverity.ERROR, channel.chatNotice.value?.severity)
        assertEquals("Saved MEMORY.md", channel.mindNotice.value?.message)
        assertNull(channel.projectsNotice.value)
        assertEquals(3, capturedEvents.size)

        // Clearing CHAT removes the error and lets subsequent INFO appear.
        channel.clear(NoticeScope.CHAT)
        assertNull(channel.chatNotice.value)
        channel.emit(NoticeScope.CHAT, "Message deleted.", NoticeSeverity.SUCCESS)
        assertEquals("Message deleted.", channel.chatNotice.value?.message)
        collectJob.cancel()
        collectScope.cancel()

        // Test extracted coordinators directly (HostProjectsCoordinator, RoutineAndPushCoordinator, McpAndDiagnosticsCoordinator).
        val coordScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val testVault = SshKeyVault(File(tempFolder.root, "coord_vault.json"), PassthroughCipher())
            val hostCoord = HostProjectsCoordinator(
                scope = coordScope,
                ioDispatcher = Dispatchers.IO,
                defaultDispatcher = Dispatchers.Default,
                sshClient = SshClientManager(),
                remoteHostStore = app.remoteHostStore,
                sshKeyVault = testVault,
                remoteDiffFetcher = { _, _, _ -> "" },
                activeHostIdProvider = { null },
                activeWorkspaceProvider = { null },
                onStartHostChat = { _, _, _, _ -> },
                onHostMemoryDefaultChanged = { _, _ -> },
                emitNotice = { s, m, sev -> channel.emit(s, m, sev) },
            )
            hostCoord.verifyAndSaveHost(
                HostDraftRequest(
                    hostId = null,
                    label = "Bad Key Host",
                    hostname = "example.com",
                    port = 22,
                    username = "dev",
                    authType = RemoteHostRecord.AUTH_ED25519_GENERATED,
                    defaultWorkspace = "~",
                    generatedKeypair = null,
                    importedPrivateKeyPem = null,
                    importedPassphrase = null,
                ),
            )
            waitUntil { hostCoord.lastProbeResult.value != null }
            assertEquals(1, hostCoord.lastProbeResult.value?.errorLeg)

            val routineCoord = RoutineAndPushCoordinator(
                app = app,
                scope = coordScope,
                ioDispatcher = Dispatchers.IO,
                routineStore = app.routineStore,
                preferences = app.preferences,
                sshKeyVault = testVault,
                ntfySubscriber = app.ntfyPushSubscriber,
                runtimeManager = app.runtimeManager,
                onNavigateToChatConversation = {},
                onStartNewChatWithPrompt = {},
                emitNotice = { s, m, sev -> channel.emit(s, m, sev) },
            )
            routineCoord.saveRoutine(RoutineDraft(title = "", prompt = "check", schedule = "daily@09:00"))
            assertEquals("Enter a routine title.", channel.mindNotice.value?.message)
            assertEquals(NoticeSeverity.ERROR, channel.mindNotice.value?.severity)
            // CHAT notice remains isolated and intact!
            assertEquals("Message deleted.", channel.chatNotice.value?.message)

            val mcpCoord = McpAndDiagnosticsCoordinator(
                scope = coordScope,
                ioDispatcher = Dispatchers.IO,
                mcpServerStore = app.mcpServerStore,
                mcpSecretVault = app.mcpSecretVault,
                permissionRuleStore = app.permissionRuleStore,
                mcpConnectionTester = McpConnectionTester(
                    clientVersion = "test",
                    prootExecutableChecker = { ProcessResult(exitCode = 0, stdout = "", stderr = "") },
                ),
                runtimeManager = app.runtimeManager,
                systemDoctor = SystemDoctor(
                    us.snakepit.agynt.runtime.AndroidSystemDoctorProbe(
                        app.runtimeManager,
                        app.mcpServer,
                        app.workspaceManager,
                    ),
                ),
                awaitMcpInit = {},
                syncMcpConfig = {},
                isRuntimeAwake = { false },
                disconnectLocalRuntime = {},
                sessionStateProvider = { SessionUiState() },
                bootstrapStateProvider = { BootstrapState.Ready("0.1.0", bootstrapElapsedMs = 1L) },
                bootstrapLogsProvider = { emptyList() },
                emitNotice = { s, m, sev -> channel.emit(s, m, sev) },
            )
            mcpCoord.saveMcpServer(McpServerDraft(name = McpConfigRegistrar.SERVER_NAME, transport = McpTransport.SSE))
            assertTrue(channel.mindNotice.value?.message?.contains("reserved") == true)
        } finally {
            coordScope.cancel()
        }
    }

    // ── UX-09: Responsive >=600dp NavigationRail vs <600dp bottom bar ───────

    @Test
    @Config(application = AgyntApp::class, sdk = [34], qualifiers = "w360dp-h800dp")
    fun adaptiveTabsScaffoldUsesBottomBarAt360dp() {
        assertFalse(shouldUseNavigationRail(360f))
        assertFalse(shouldUseNavigationRail(599.9f))

        val activity360 = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var selected360: AgyntTab? = null
        activity360.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                AgyntAdaptiveTabsScaffold(
                    currentTab = AgyntTab.CHAT,
                    unreadInboxCount = 3,
                    onSelectTab = { selected360 = it },
                ) {
                    Text("Hub Body")
                }
            }
        }
        pumpComposeFrames()
        val nodes360 = collectAllWindowSemanticsNodes(activity360)
        val tags360 = nodes360.mapNotNull {
            if (it.config.contains(SemanticsProperties.TestTag)) it.config[SemanticsProperties.TestTag] else null
        }
        assertTrue("360dp viewport must render phone bottom bar", "phone_bottom_nav_bar" in tags360)
        assertFalse("360dp viewport must NOT render tablet NavigationRail", "tablet_navigation_rail" in tags360)
        clickNodeWithTextOrDesc(activity360, "Projects")
        assertEquals(AgyntTab.PROJECTS, selected360)
    }

    @Test
    @Config(application = AgyntApp::class, sdk = [34], qualifiers = "w840dp-h600dp")
    fun adaptiveTabsScaffoldUsesNavigationRailAndCapsContentWidthAt840dp() {
        assertTrue(shouldUseNavigationRail(600f))
        assertTrue(shouldUseNavigationRail(840f))

        val activity840 = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var selected840: AgyntTab? = null
        activity840.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                AgyntAdaptiveTabsScaffold(
                    currentTab = AgyntTab.CHAT,
                    unreadInboxCount = 3,
                    onSelectTab = { selected840 = it },
                ) {
                    Text("Wide Body")
                }
            }
        }
        pumpComposeFrames()
        val nodes840 = collectAllWindowSemanticsNodes(activity840)
        val tags840 = nodes840.mapNotNull {
            if (it.config.contains(SemanticsProperties.TestTag)) it.config[SemanticsProperties.TestTag] else null
        }
        assertTrue("840dp viewport must render tablet NavigationRail", "tablet_navigation_rail" in tags840)
        assertFalse("840dp viewport must NOT render phone bottom bar", "phone_bottom_nav_bar" in tags840)
        val descs840 = nodes840.flatMap { it.textsAndDescs() }
        assertTrue(descs840.contains("Mind, 3 unread alerts"))
        clickNodeWithTextOrDesc(activity840, "Mind, 3 unread alerts")
        assertEquals(AgyntTab.MIND, selected840)
        assertTrue(TABLET_CONTENT_MAX_WIDTH_DP == 840.dp)
    }

    private fun seedTwoConversations(prefix: String): Pair<String, String> {
        val conv1 = "${prefix}_conv_1"
        val conv2 = "${prefix}_conv_2"
        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = conv1,
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/workspace",
                title = "Weekly planning & notes",
                preview = "Agenda for Tuesday",
                isPinned = true,
                updatedAt = "2026-12-30T10:00:00Z",
                createdAt = "2026-12-30T09:00:00Z",
            ),
        )
        app.conversationStore.replaceMessages(
            conv1,
            listOf(
                TimelineItem.UserMessage("u1_$prefix", "Summarize my Tuesday schedule"),
                TimelineItem.AssistantMessage("a1_$prefix", "Tuesday is light in the morning."),
            ),
        )
        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = conv2,
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/workspace",
                title = "Refactor adaptive tablet shell",
                preview = "Keep navigation rail persistent",
                updatedAt = "2026-12-30T09:30:00Z",
                createdAt = "2026-12-30T08:30:00Z",
            ),
        )
        app.conversationStore.replaceMessages(
            conv2,
            listOf(
                TimelineItem.UserMessage("u2_$prefix", "Review two-pane layout"),
                TimelineItem.AssistantMessage("a2_$prefix", "Rail stays visible at 600dp and 840dp."),
            ),
        )
        return conv1 to conv2
    }

    private fun collectTestTags(activity: ComponentActivity): Set<String> =
        collectAllWindowSemanticsNodes(activity)
            .mapNotNull {
                if (it.config.contains(SemanticsProperties.TestTag)) it.config[SemanticsProperties.TestTag] else null
            }
            .toSet()

    private fun pumpComposeUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
            if (predicate()) return
            Thread.sleep(10)
        }
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
    }

    @Test
    @Config(application = AgyntApp::class, sdk = [34], qualifiers = "w360dp-h800dp")
    fun shellRouteAt360dpPreservesPhoneBottomBarAndFullScreenChat() {
        val (conv1, _) = seedTwoConversations("phone360")
        val (vm, store) = newViewModel()
        try {
            waitUntil { vm.conversations.value.any { it.conversationId == conv1 } }
            val ready = BootstrapState.Ready("1.7.0", bootstrapElapsedMs = 1L)
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    AgyntShellRoute(
                        bootstrapState = ready,
                        vm = vm,
                        onStartVoiceMode = {},
                        onVoiceRecoveryAction = {},
                    )
                }
            }
            pumpComposeFrames()

            val hubTags = collectTestTags(activity)
            assertTrue("360dp hub must render phone_bottom_nav_bar", "phone_bottom_nav_bar" in hubTags)
            assertFalse("360dp hub must NOT render tablet_navigation_rail", "tablet_navigation_rail" in hubTags)
            assertFalse("360dp hub must NOT render tablet_chat_two_pane", "tablet_chat_two_pane" in hubTags)

            vm.openConversation(conv1)
            waitUntil { vm.activeConversationId.value == conv1 }
            pumpComposeUntil { "phone_bottom_nav_bar" !in collectTestTags(activity) }

            val chatTags = collectTestTags(activity)
            assertFalse("360dp active chat must NOT render tablet_navigation_rail", "tablet_navigation_rail" in chatTags)
            assertFalse("360dp active chat must NOT render phone_bottom_nav_bar", "phone_bottom_nav_bar" in chatTags)
            assertFalse("360dp active chat must NOT render tablet_chat_two_pane", "tablet_chat_two_pane" in chatTags)
            val chatTexts = collectAllWindowSemanticsNodes(activity).flatMap { it.textsAndDescs() }
            assertTrue("360dp active chat must keep Back button", "Back" in chatTexts)
            assertTrue("360dp active chat must display conversation title", "Weekly planning & notes" in chatTexts)
        } finally {
            store.clear()
        }
    }

    @Test
    @Config(application = AgyntApp::class, sdk = [34], qualifiers = "w600dp-h800dp")
    fun shellRouteAt600dpKeepsNavigationRailAndTwoPaneChatAndPreservesStateAcrossTabs() {
        val (conv1, conv2) = seedTwoConversations("tablet600")
        val (vm, store) = newViewModel()
        try {
            waitUntil {
                vm.conversations.value.any { it.conversationId == conv1 } &&
                    vm.conversations.value.any { it.conversationId == conv2 }
            }
            vm.openConversation(conv1)
            waitUntil { vm.activeConversationId.value == conv1 }

            val ready = BootstrapState.Ready("1.7.0", bootstrapElapsedMs = 1L)
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    AgyntShellRoute(
                        bootstrapState = ready,
                        vm = vm,
                        onStartVoiceMode = {},
                        onVoiceRecoveryAction = {},
                    )
                }
            }
            pumpComposeFrames()

            val initialTags = collectTestTags(activity)
            assertTrue("600dp active chat must keep tablet_navigation_rail", "tablet_navigation_rail" in initialTags)
            assertTrue("600dp active chat must render tablet_chat_two_pane", "tablet_chat_two_pane" in initialTags)
            assertTrue("600dp active chat must render tablet_chat_list_pane", "tablet_chat_list_pane" in initialTags)
            assertTrue("600dp active chat must render tablet_chat_detail_pane", "tablet_chat_detail_pane" in initialTags)
            assertFalse("600dp active chat must NOT render phone_bottom_nav_bar", "phone_bottom_nav_bar" in initialTags)

            val initialNodes = collectAllWindowSemanticsNodes(activity)
            val initialTexts = initialNodes.flatMap { it.textsAndDescs() }
            assertFalse("Two-pane detail header should hide redundant Back button", "Back" in initialTexts)
            val conv1Card = initialNodes.firstOrNull {
                it.config.contains(SemanticsProperties.TestTag) &&
                    it.config[SemanticsProperties.TestTag] == "conversation_card_$conv1"
            }
            assertNotNull("Expected conversation card for active conversation $conv1", conv1Card)
            assertTrue(
                "Active conversation card should be marked selected",
                conv1Card!!.config.contains(SemanticsProperties.Selected) &&
                    conv1Card.config[SemanticsProperties.Selected],
            )

            // Switch to the second conversation directly from the left list pane
            clickNodeWithTextOrDesc(activity, "Refactor adaptive tablet shell")
            waitUntil { vm.activeConversationId.value == conv2 }
            pumpComposeUntil {
                collectAllWindowSemanticsNodes(activity).any {
                    it.config.contains(SemanticsProperties.TestTag) &&
                        it.config[SemanticsProperties.TestTag] == "conversation_card_$conv2" &&
                        it.config.contains(SemanticsProperties.Selected) &&
                        it.config[SemanticsProperties.Selected]
                }
            }

            val switchedTags = collectTestTags(activity)
            assertTrue("Switching thread must keep tablet_navigation_rail", "tablet_navigation_rail" in switchedTags)
            assertTrue("Switching thread must stay in tablet_chat_two_pane", "tablet_chat_two_pane" in switchedTags)
            val switchedNodes = collectAllWindowSemanticsNodes(activity)
            val conv2Card = switchedNodes.firstOrNull {
                it.config.contains(SemanticsProperties.TestTag) &&
                    it.config[SemanticsProperties.TestTag] == "conversation_card_$conv2"
            }
            assertNotNull("Expected conversation card for $conv2", conv2Card)
            assertTrue(
                "Newly selected conversation card should be marked selected",
                conv2Card!!.config.contains(SemanticsProperties.Selected) &&
                    conv2Card.config[SemanticsProperties.Selected],
            )

            // Set draft text and switch to Projects and Mind via the persistent rail without losing activeConversationId
            vm.onDraftChange("Draft preserved across tablet tabs")
            clickNodeWithTextOrDesc(activity, "Projects")
            pumpComposeFrames()
            assertEquals(AgyntTab.PROJECTS, vm.currentTab.value)
            assertEquals(conv2, vm.activeConversationId.value)
            assertTrue("Projects tab must keep tablet_navigation_rail", "tablet_navigation_rail" in collectTestTags(activity))

            clickNodeWithTextOrDesc(activity, "Mind")
            pumpComposeFrames()
            assertEquals(AgyntTab.MIND, vm.currentTab.value)
            assertEquals(conv2, vm.activeConversationId.value)
            assertTrue("Mind tab must keep tablet_navigation_rail", "tablet_navigation_rail" in collectTestTags(activity))

            clickNodeWithTextOrDesc(activity, "Chat")
            pumpComposeFrames()
            assertEquals(AgyntTab.CHAT, vm.currentTab.value)
            assertEquals(conv2, vm.activeConversationId.value)
            assertEquals("Draft preserved across tablet tabs", vm.activeDraft.value)
            val restoredTags = collectTestTags(activity)
            assertTrue("Returning to Chat must restore tablet_navigation_rail, got=$restoredTags", "tablet_navigation_rail" in restoredTags)
            assertTrue("Returning to Chat must restore tablet_chat_two_pane, got=$restoredTags", "tablet_chat_two_pane" in restoredTags)
            assertTrue("Returning to Chat must restore tablet_chat_detail_pane, got=$restoredTags", "tablet_chat_detail_pane" in restoredTags)
        } finally {
            store.clear()
        }
    }

    @Test
    @Config(application = AgyntApp::class, sdk = [34], qualifiers = "w840dp-h600dp")
    fun shellRouteAt840dpShowsEmptyDetailAndTwoPaneActiveChat() {
        assertEquals(TABLET_LIST_PANE_MIN_WIDTH_DP, computeTabletListPaneWidth(520f))
        assertEquals(TABLET_LIST_PANE_MAX_WIDTH_DP, computeTabletListPaneWidth(1200f))
        assertTrue(computeTabletListPaneWidth(860f) in TABLET_LIST_PANE_MIN_WIDTH_DP..TABLET_LIST_PANE_MAX_WIDTH_DP)

        val (conv1, _) = seedTwoConversations("tablet840")
        val (vm, store) = newViewModel()
        try {
            waitUntil { vm.conversations.value.any { it.conversationId == conv1 } }
            val ready = BootstrapState.Ready("1.7.0", bootstrapElapsedMs = 1L)
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    AgyntShellRoute(
                        bootstrapState = ready,
                        vm = vm,
                        onStartVoiceMode = {},
                        onVoiceRecoveryAction = {},
                    )
                }
            }
            pumpComposeFrames()

            // No active conversation -> left list pane + calm empty detail canvas in right pane
            val emptyTags = collectTestTags(activity)
            assertTrue("840dp must render tablet_navigation_rail", "tablet_navigation_rail" in emptyTags)
            assertTrue("840dp must render tablet_chat_two_pane", "tablet_chat_two_pane" in emptyTags)
            assertTrue("840dp must render tablet_chat_list_pane", "tablet_chat_list_pane" in emptyTags)
            assertTrue("840dp must render tablet_chat_detail_pane", "tablet_chat_detail_pane" in emptyTags)
            assertTrue("840dp with no active chat must render tablet_chat_empty_detail", "tablet_chat_empty_detail" in emptyTags)
            val emptyTexts = collectAllWindowSemanticsNodes(activity).flatMap { it.textsAndDescs() }
            assertTrue("Empty detail canvas must show welcome title", "How can I help?" in emptyTexts)

            // Open conversation -> detail pane renders active chat alongside rail and list
            vm.openConversation(conv1)
            waitUntil { vm.activeConversationId.value == conv1 && vm.sessionState.value.items.size == 2 }
            pumpComposeUntil { "tablet_chat_empty_detail" !in collectTestTags(activity) }

            val activeTags = collectTestTags(activity)
            assertTrue("840dp active chat must keep tablet_navigation_rail", "tablet_navigation_rail" in activeTags)
            assertTrue("840dp active chat must keep tablet_chat_two_pane", "tablet_chat_two_pane" in activeTags)
            assertTrue("840dp active chat must keep tablet_chat_list_pane", "tablet_chat_list_pane" in activeTags)
            assertTrue("840dp active chat must keep tablet_chat_detail_pane", "tablet_chat_detail_pane" in activeTags)
            assertFalse("840dp active chat must hide tablet_chat_empty_detail", "tablet_chat_empty_detail" in activeTags)
            val activeTexts = collectAllWindowSemanticsNodes(activity).flatMap { it.textsAndDescs() }
            assertFalse("840dp two-pane detail must hide redundant Back button", "Back" in activeTexts)
            assertTrue(
                "840dp detail must display active conversation header and menu, got=$activeTexts",
                activeTexts.count { it == "Weekly planning & notes" } >= 2 && "Menu" in activeTexts,
            )
        } finally {
            store.clear()
        }
    }

    // ── ARCH-14: Latency badge, Hand off to Project, Switch Workspace, Honest copy ──

    @Test
    @Config(application = AgyntApp::class, sdk = [34], qualifiers = "w412dp-h2400dp")
    fun projectsScreenExposesMeasuredLatencyAndHonestRemoteHistoryCopy() {
        val host = RemoteHostRecord(
            hostId = "h_arch14",
            label = "Workstation",
            hostname = "ws.tailnet.ts.net",
            port = 22,
            username = "jason",
            authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
            defaultWorkspace = "/home/jason/repo",
            agyVersion = "1.7.0",
            lastVerifiedAt = "2026-12-30T00:00:00Z",
            createdAt = "2026-12-30T00:00:00Z",
        )
        val pinned = PinnedProjectRecord(
            projectId = "p_arch14",
            hostId = host.hostId,
            label = "agynt",
            workspacePath = "/home/jason/projects/agynt",
            lastUsedAt = "2026-12-30T00:00:00Z",
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val projectsActivity = controller.get()
        projectsActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                ProjectsScreen(
                    hosts = listOf(host),
                    pinnedProjects = listOf(pinned),
                    projectConversations = emptyList(),
                    probeInProgress = false,
                    probeProgress = SshProbeProgress(),
                    lastProbeResult = null,
                    pendingTofuFingerprint = null,
                    browsingHost = null,
                    browsingPath = "~",
                    browsingEntries = emptyList(),
                    browsingLoading = false,
                    browsingError = null,
                    statusMessage = null,
                    onGenerateEd25519Key = { throw UnsupportedOperationException() },
                    onVerifyAndSaveHost = {},
                    onConfirmTofuAndSave = { _, _ -> },
                    onDismissTofu = {},
                    onClearProbeState = {},
                    onReverifyHost = {},
                    onDeleteHost = {},
                    onStartHostChat = { _, _, _ -> },
                    onStartCloudChat = {},
                    onPinCloudProject = { _, _ -> },
                    onOpenPinnedProject = {},
                    onDeletePinnedProject = {},
                    onOpenConversation = {},
                    onOpenFolderBrowser = { _, _ -> },
                    onNavigateFolder = {},
                    onCloseFolderBrowser = {},
                    onPinAndOpenFolder = { _, _, _ -> },
                    onClearStatusMessage = {},
                    hostLatenciesMs = mapOf(host.hostId to 42L),
                )
            }
        }
        pumpComposeFrames()
        val projectTexts = collectAllWindowSemanticsNodes(projectsActivity).flatMap { it.textsAndDescs() }
        assertTrue("Expected measured latency badge '42 ms'", projectTexts.contains("42 ms"))
        assertTrue(
            "Expected honest local-only remote history message",
            projectTexts.any {
                it.contains("Project chats started from this device") &&
                    it.contains("Remote host history")
            },
        )
    }

    @Test
    @Config(application = AgyntApp::class, sdk = [34], qualifiers = "w412dp-h2400dp")
    fun chatConsoleExposesHandOffToProjectInLocalModeAndSwitchWorkspaceInProjectMode() {
        val host = RemoteHostRecord(
            hostId = "h_arch14",
            label = "Workstation",
            hostname = "ws.tailnet.ts.net",
            port = 22,
            username = "jason",
            authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
            defaultWorkspace = "/home/jason/repo",
            agyVersion = "1.7.0",
            lastVerifiedAt = "2026-12-30T00:00:00Z",
            createdAt = "2026-12-30T00:00:00Z",
        )
        val pinned = PinnedProjectRecord(
            projectId = "p_arch14",
            hostId = host.hostId,
            label = "PinnedAgyntRepo",
            workspacePath = "/home/jason/projects/agynt",
            lastUsedAt = "2026-12-30T00:00:00Z",
        )

        var handoffHost: RemoteHostRecord? = null
        var handoffPath: String? = null
        var handoffPrompt: String? = null
        val localChatActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        localChatActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                ChatConsoleScreenContent(
                    bootstrapState = BootstrapState.Ready("1.0.0", bootstrapElapsedMs = 10L),
                    sessionState = SessionUiState(items = listOf(TimelineItem.UserMessage("u1", "Plan feature"))),
                    isProjectMode = false,
                    isCloudMode = false,
                    projectHostLabel = null,
                    projectWorkspacePath = null,
                    projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                    isReconnecting = false,
                    runtimeAwake = true,
                    bootstrapLogs = emptyList(),
                    pendingActionGuard = null,
                    remoteDiffState = DiffUiState(),
                    remoteFiles = emptyList(),
                    remoteFilesLoading = false,
                    voiceState = VoiceModeUiState(),
                    voiceRecoveryBanner = null,
                    onBack = {},
                    onAppendFileMention = {},
                    onNewChat = {},
                    onOpenConversation = {},
                    onReconnectRemote = {},
                    onToggleAttachMode = {},
                    onFetchRemoteDiff = {},
                    onFetchRemoteFiles = {},
                    onSelectConfigOption = { _, _ -> },
                    onResolvePermission = { _, _, _ -> },
                    onResolveQuestion = { _, _, _ -> },
                    onResolveActionGuard = { _, _ -> },
                    onStopVoiceMode = {},
                    onToggleVoiceMicMuted = {},
                    onToggleVoiceAgentMuted = {},
                    onCycleVoiceSpeed = {},
                    onSetVoiceMinimized = {},
                    onSetShowVoicePicker = {},
                    onSelectVoice = {},
                    onInterruptVoiceSpeaking = {},
                    onVoiceRecoveryAction = {},
                    onDismissVoiceRecoveryBanner = {},
                    onPruneBackups = {},
                    onRunSystemDoctor = {},
                    onBuildRedactedBundle = { "" },
                    onSignOut = {},
                    onOpenMind = {},
                    remoteHosts = listOf(host),
                    pinnedProjects = listOf(pinned),
                    onHandOffToProject = { h, p, pr, _, _ ->
                        handoffHost = h
                        handoffPath = p
                        handoffPrompt = pr
                    },
                    composer = { _, _, _, _, _ -> },
                )
            }
        }
        pumpComposeFrames()
        val localChatNodes = collectAllWindowSemanticsNodes(localChatActivity).flatMap { it.textsAndDescs() }
        assertTrue("Expected overflow 'Menu' button in ChatConsoleScreenContent", localChatNodes.contains("Menu"))

        var handoffMenuTriggered = false
        val localMenuActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        localMenuActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                Column {
                    ChatOverflowMenuItems(
                        isProjectMode = false,
                        isCloudMode = false,
                        projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                        onShowHandOffSheet = { handoffMenuTriggered = true },
                    )
                }
            }
        }
        pumpComposeFrames()
        val localMenuTexts = collectAllWindowSemanticsNodes(localMenuActivity, includeDialogs = false).flatMap { it.textsAndDescs() }
        assertTrue("Expected 'Hand off to Project' in overflow menu, got=$localMenuTexts", localMenuTexts.contains("Hand off to Project"))
        assertFalse("Local mode should not show 'Switch Workspace'", localMenuTexts.contains("Switch Workspace"))
        clickNodeWithTextOrDesc(localMenuActivity, "Hand off to Project")
        assertTrue(handoffMenuTriggered)

        // Verify HandOffToProjectSheet renders workspace list and triggers callback cleanly.
        val handoffController = Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume()
        val handoffActivity = handoffController.get()
        val showHandoffDialog = androidx.compose.runtime.mutableStateOf(true)
        handoffActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                if (showHandoffDialog.value) {
                    HandOffToProjectSheet(
                        initialPrompt = "Continue this task",
                        remoteHosts = listOf(host),
                        pinnedProjects = listOf(pinned),
                        onHandOffToSsh = { h, p, pr, _, _ ->
                            handoffHost = h
                            handoffPath = p
                            handoffPrompt = pr
                            showHandoffDialog.value = false
                        },
                        onHandOffToCloud = { _, _, _ -> showHandoffDialog.value = false },
                        onOpenProjects = {},
                        onDismiss = { showHandoffDialog.value = false },
                    )
                }
            }
        }
        handoffController.visible()
        pumpComposeFrames()
        val handoffTexts = collectAllWindowSemanticsNodes(handoffActivity).flatMap { it.textsAndDescs() }
        assertTrue(handoffTexts.contains("PinnedAgyntRepo"))
        clickNodeWithTextOrDesc(handoffActivity, "PinnedAgyntRepo")
        assertEquals(host.hostId, handoffHost?.hostId)
        assertEquals(pinned.workspacePath, handoffPath)
        assertEquals("Continue this task", handoffPrompt)
        ShadowDialog.getShownDialogs().filter { it.isShowing }.forEach { it.dismiss() }
        pumpComposeFrames(steps = 3)

        // Verify project mode overflow menu shows Switch Workspace and SwitchWorkspaceSheet triggers switch + honest note.
        var switchedProject: PinnedProjectRecord? = null
        var switchMenuTriggered = false
        val projectMenuActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        projectMenuActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                Column {
                    ChatOverflowMenuItems(
                        isProjectMode = true,
                        isCloudMode = false,
                        projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                        onShowSwitchWorkspaceSheet = { switchMenuTriggered = true },
                    )
                }
            }
        }
        pumpComposeFrames()
        val projectMenuTexts = collectAllWindowSemanticsNodes(projectMenuActivity, includeDialogs = false).flatMap { it.textsAndDescs() }
        assertTrue("Expected 'Switch Workspace' in overflow menu, got=$projectMenuTexts", projectMenuTexts.contains("Switch Workspace"))
        assertFalse("Project mode should not show 'Hand off to Project'", projectMenuTexts.contains("Hand off to Project"))
        clickNodeWithTextOrDesc(projectMenuActivity, "Switch Workspace")
        assertTrue(switchMenuTriggered)

        val switchController = Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume()
        val switchActivity = switchController.get()
        switchActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                SwitchWorkspaceSheet(
                    currentWorkspacePath = "/other/path",
                    remoteHosts = listOf(host),
                    pinnedProjects = listOf(pinned),
                    onSelectPinnedProject = { switchedProject = it },
                    onSelectHostDefault = { _ -> },
                    onOpenProjects = {},
                    onDismiss = {},
                )
            }
        }
        switchController.visible()
        pumpComposeFrames()
        val switchTexts = collectAllWindowSemanticsNodes(switchActivity).flatMap { it.textsAndDescs() }
        assertTrue(switchTexts.any { it.contains("remote agy CLI lacks remote quota") })
        clickNodeWithTextOrDesc(switchActivity, "PinnedAgyntRepo")
        assertEquals(pinned.projectId, switchedProject?.projectId)
    }
}
