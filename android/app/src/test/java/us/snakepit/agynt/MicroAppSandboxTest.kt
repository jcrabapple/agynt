package us.snakepit.agynt

import android.app.Application
import android.net.Uri
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.mcp.PhoneToolResult
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.microapp.MicroAppBridgeController
import us.snakepit.agynt.microapp.MicroAppQuotaExceededException
import us.snakepit.agynt.microapp.MicroAppRecord
import us.snakepit.agynt.microapp.MicroAppShortcutHelper
import us.snakepit.agynt.microapp.MicroAppStore
import us.snakepit.agynt.microapp.MicroAppToolAllowlist
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.ActiveMicroAppSession
import us.snakepit.agynt.ui.HtmlPreviewCard
import us.snakepit.agynt.ui.LocalMicroAppActions
import us.snakepit.agynt.ui.MicroAppCardActions
import us.snakepit.agynt.ui.MicroAppRunnerScreen
import us.snakepit.agynt.ui.PinnedMicroAppsShelf
import us.snakepit.agynt.ui.SANDBOX_ASSET_ORIGIN
import us.snakepit.agynt.ui.SandboxedAssetInterceptor
import us.snakepit.agynt.ui.SandboxedHtmlTemplates
import us.snakepit.agynt.ui.SandboxedWebViewPool
import java.io.File
import java.nio.file.Files

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MicroAppSandboxTest {

    private lateinit var tempWorkspaceDir: File
    private lateinit var workspaceManager: AssistantWorkspaceManager
    private lateinit var store: MicroAppStore
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        tempWorkspaceDir = Files.createTempDirectory("agynt_microapp_test_").toFile()
        workspaceManager = AssistantWorkspaceManager(
            workspaceDir = tempWorkspaceDir,
            agentFile = File(tempWorkspaceDir, ".gemini/config/agents/agynt.md"),
        )
        workspaceManager.seedIfMissing()
        store = MicroAppStore(workspaceManager.microAppsDir)
    }

    @After
    fun tearDown() {
        SandboxedWebViewPool.clear()
        tempWorkspaceDir.deleteRecursively()
    }

    @Test
    fun workspaceManagerSeedsMicroAppsDirectoryUnderWorkspaceRoot() {
        assertTrue(workspaceManager.microAppsDir.isDirectory)
        assertEquals(File(tempWorkspaceDir, "microapps"), workspaceManager.microAppsDir)
    }

    @Test
    fun microAppStoragePersistsAcrossRestartsAndIsolatesAppsAndEnforces1MbQuota() {
        val appA = store.saveOrPinApp(
            appId = "app_habit_tracker",
            title = "Daily Habit Tracker",
            language = "html",
            sourceHtml = "<h1>Daily Habit Tracker</h1>",
            pinned = true,
        )
        val appB = store.saveOrPinApp(
            appId = "app_currency_conv",
            title = "Travel Converter",
            language = "html",
            sourceHtml = "<h1>Travel Converter</h1>",
            pinned = true,
        )

        store.setStorageValue(appA.id, "streak", "7")
        store.setStorageValue(appB.id, "streak", "99")

        // Simulate app restart with a fresh MicroAppStore pointing at the same /root/agynt/microapps/ dir
        val restartedStore = MicroAppStore(workspaceManager.microAppsDir)
        assertEquals("7", restartedStore.getStorageValue(appA.id, "streak"))
        assertEquals("99", restartedStore.getStorageValue(appB.id, "streak"))
        assertEquals(2, restartedStore.listPinnedApps().size)

        // Verify isolated JSON files on disk
        val storageFileA = File(workspaceManager.microAppsDir, "${appA.id}/storage.json")
        val storageFileB = File(workspaceManager.microAppsDir, "${appB.id}/storage.json")
        assertTrue(storageFileA.isFile)
        assertTrue(storageFileB.isFile)

        // Enforce 1 MB per-app storage quota without corrupting existing keys
        val oversizePayload = "x".repeat(1_100_000)
        try {
            restartedStore.setStorageValue(appA.id, "huge_blob", oversizePayload)
            fail("Expected MicroAppQuotaExceededException when exceeding 1 MB quota")
        } catch (_: MicroAppQuotaExceededException) {
            // Expected
        }
        assertEquals("7", restartedStore.getStorageValue(appA.id, "streak"))
        assertNull(restartedStore.getStorageValue(appA.id, "huge_blob"))

        // Rename & delete lifecycle
        val renamed = restartedStore.renameApp(appA.id, "Morning Habits")
        assertEquals("Morning Habits", renamed?.title)
        assertTrue(restartedStore.deleteApp(appA.id))
        assertNull(restartedStore.getApp(appA.id))
        assertFalse(storageFileA.exists())
        // App B remains unaffected
        assertEquals("99", restartedStore.getStorageValue(appB.id, "streak"))
    }

    @Test
    fun microAppStoreRejectsPathTraversalIds() {
        val badIds = listOf("../escape", "a/b", "a\\b", "", "APP_UPPER", ".hidden")
        for (bad in badIds) {
            assertFalse("Expected invalid ID: $bad", MicroAppStore.isValidAppId(bad))
        }
    }

    @Test
    fun interactiveHtmlTemplateInjectsThemeColorsZeroNetworkCspAndStripsIframes() {
        val raw = """
            <h1>Habit Tracker</h1>
            <iframe src="https://evil.example/frame"></iframe>
            <object data="file:///etc/passwd"></object>
            <script>window.agynt.storage.set('day', '1');</script>
        """.trimIndent()

        val obsidianHtml = SandboxedHtmlTemplates.buildInteractiveMicroAppHtml(
            source = raw,
            language = "html",
            colors = AgyntThemePreset.OBSIDIAN.colors(),
            initialStorage = mapOf("streak" to "5"),
        )
        assertTrue(obsidianHtml.contains("connect-src 'none'"))
        assertTrue(obsidianHtml.contains("frame-src 'none'"))
        assertTrue(obsidianHtml.contains("object-src 'none'"))
        assertTrue(obsidianHtml.contains("data-agynt-theme=\"obsidian\""))
        assertTrue(obsidianHtml.contains("--agynt-bg: #111217"))
        assertTrue(obsidianHtml.contains("--agynt-accent: #8AB4F8"))
        assertTrue(obsidianHtml.contains("window.agynt.storage.set('day', '1')"))
        assertTrue(obsidianHtml.contains("agynt_bridge_init"))
        assertFalse(obsidianHtml.contains("<iframe"))
        assertFalse(obsidianHtml.contains("<object"))
        assertFalse(obsidianHtml.contains("addJavascriptInterface"))

        val daylightHtml = SandboxedHtmlTemplates.buildInteractiveMicroAppHtml(
            source = "<div>Converter</div>",
            language = "html",
            colors = AgyntThemePreset.WARM_DAYLIGHT.colors(),
        )
        assertTrue(daylightHtml.contains("data-agynt-theme=\"warm-daylight\""))
        assertTrue(daylightHtml.contains("--agynt-bg: #F4F2EE"))
        assertTrue(daylightHtml.contains("--agynt-accent: #0B57D0"))
    }

    @Test
    fun interactiveAssetInterceptorReturns403ForExternalFileContentAndFrameUrls() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val interceptor = SandboxedAssetInterceptor(ctx, allowBundledAssets = false)
        val blockedUrls = listOf(
            "https://api.example.com/data.json",
            "http://127.0.0.1:8787/mcp",
            "file:///etc/hosts",
            "file:///data/data/us.snakepit.agynt/files/vault.json",
            "content://com.android.calendar/events",
            "$SANDBOX_ASSET_ORIGIN/markdown/katex/katex.min.js",
        )
        for (url in blockedUrls) {
            val resp = interceptor.intercept(Uri.parse(url))
            assertEquals("Expected HTTP 403 for $url", 403, resp.statusCode)
        }
    }

    @Test
    fun bridgeBlocksHighRiskToolsWithoutInvokingActionGuardOrExecutor(): Unit = runBlocking {
        var guardTriggered = false
        var executorTriggered = false
        val broker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
            isInteractiveUiAvailable = {
                guardTriggered = true
                true
            },
        )
        val controller = MicroAppBridgeController(
            appId = "app_test_blocked",
            appTitle = "Test App",
            microAppStore = store,
            actionGuardBroker = broker,
            toolExecutor = { _, _ ->
                executorTriggered = true
                PhoneToolResult("should never run")
            },
        )

        val blockedTools = listOf(
            "screen_tap",
            "screen_type",
            "screen_scroll",
            "app_launch",
            "remote_task_dispatch",
            "remote_hosts_list",
            "web_fetch",
            "web_search",
            "intent_open_url",
        )
        for (tool in blockedTools) {
            val reply = controller.handleMessage("""{"id":"r1","type":"tool","tool":"$tool","args":{}}""")
            assertNotNull(reply)
            val parsed = json.parseToJsonElement(reply!!).jsonObject
            assertFalse("Expected $tool to be blocked", parsed["ok"]!!.jsonPrimitive.boolean)
            assertTrue(parsed["error"]!!.jsonPrimitive.content.contains("blocked"))
        }
        assertFalse(guardTriggered)
        assertFalse(executorTriggered)
    }

    @Test
    fun bridgeGatesAllowlistedToolsThroughActionGuardWithMicroAppNameAndPerAppRules(): Unit = runBlocking {
        val savedRules = mutableSetOf<String>()
        val broker = ActionGuardBroker(
            hasAllowRule = { tool -> tool in savedRules },
            saveAllowRule = { tool -> savedRules.add(tool) },
            isInteractiveUiAvailable = { true },
        )
        val executedCalls = mutableListOf<String>()
        val controller = MicroAppBridgeController(
            appId = "app_habit",
            appTitle = "Daily Habit Tracker",
            microAppStore = store,
            actionGuardBroker = broker,
            toolExecutor = { toolName, _ ->
                executedCalls.add(toolName)
                PhoneToolResult("Created reminder")
            },
        )

        // 1. Trigger reminders_create -> verify Action Guard displays micro-app name and tool
        val call1 = async {
            controller.handleMessage(
                """{"id":"req_1","type":"tool","tool":"reminders_create","args":{"title":"Evening stretch at 8:00 PM","delay_minutes":30}}""",
            )
        }
        val guard1 = broker.pendingGuard.first { it != null }!!
        assertEquals("reminders_create", guard1.toolName)
        assertEquals("Action Guard · Reminders", guard1.headline)
        assertTrue(guard1.summary.contains("Daily Habit Tracker"))
        assertTrue(guard1.summary.contains("Evening stretch at 8:00 PM"))
        assertTrue(guard1.allowAlways)

        // Approve for app -> saves per-app rule
        assertTrue(broker.resolve(guard1.requestId, ActionGuardDecision.ALLOW_ALWAYS))
        val reply1 = json.parseToJsonElement(call1.await()!!).jsonObject
        assertTrue(reply1["ok"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("reminders_create"), executedCalls)
        assertTrue("reminders_create" in savedRules)

        // 2. Second call to reminders_create succeeds automatically via saved per-app rule
        val reply2 = json.parseToJsonElement(
            controller.handleMessage(
                """{"id":"req_2","type":"tool","tool":"reminders_create","args":{"title":"Morning run"}}""",
            )!!,
        ).jsonObject
        assertTrue(reply2["ok"]!!.jsonPrimitive.boolean)
        assertEquals(2, executedCalls.size)

        // 3. Deny clipboard_write -> tool is NOT executed
        val call3 = async {
            controller.handleMessage(
                """{"id":"req_3","type":"tool","tool":"clipboard_write","args":{"text":"secret"}}""",
            )
        }
        val guard3 = broker.pendingGuard.first { it != null }!!
        assertEquals("Action Guard · Clipboard", guard3.headline)
        assertTrue(broker.resolve(guard3.requestId, ActionGuardDecision.DENY))
        val reply3 = json.parseToJsonElement(call3.await()!!).jsonObject
        assertFalse(reply3["ok"]!!.jsonPrimitive.boolean)
        assertEquals(2, executedCalls.size)

        // 4. Sensitive notes_append to SOUL.md disables "Allow for app"
        val call4 = async {
            controller.handleMessage(
                """{"id":"req_4","type":"tool","tool":"notes_append","args":{"relative_path":"SOUL.md","content":"hi"}}""",
            )
        }
        val guard4 = broker.pendingGuard.first { it != null }!!
        assertFalse(guard4.allowAlways)
        assertTrue(guard4.isSensitive)
        assertTrue(broker.resolve(guard4.requestId, ActionGuardDecision.DENY))
        call4.await()
        Unit
    }

    @Test
    fun bridgeHandlesStorageRoundTripAndWatchdogPong(): Unit = runBlocking {
        var lastPongSeq = 0L
        val broker = ActionGuardBroker(hasAllowRule = { false }, saveAllowRule = {})
        val controller = MicroAppBridgeController(
            appId = "app_kv_test",
            appTitle = "KV Test",
            microAppStore = store,
            actionGuardBroker = broker,
            toolExecutor = { _, _ -> PhoneToolResult("") },
            onWatchdogPong = { seq -> lastPongSeq = seq },
        )

        val setReply = json.parseToJsonElement(
            controller.handleMessage("""{"id":"1","type":"storage","op":"set","key":"theme","value":"dark"}""")!!,
        ).jsonObject
        assertTrue(setReply["ok"]!!.jsonPrimitive.boolean)

        val getReply = json.parseToJsonElement(
            controller.handleMessage("""{"id":"2","type":"storage","op":"get","key":"theme"}""")!!,
        ).jsonObject
        assertEquals("dark", getReply["result"]!!.jsonPrimitive.content)

        val keysReply = json.parseToJsonElement(
            controller.handleMessage("""{"id":"3","type":"storage","op":"keys"}""")!!,
        ).jsonObject
        assertEquals(listOf("theme"), keysReply["result"]!!.jsonArray.map { it.jsonPrimitive.content })

        assertNull(controller.handleMessage("""{"type":"watchdog_pong","seq":42}"""))
        assertEquals(42L, lastPongSeq)
    }

    @Test
    fun allowlistContainsExactEightDocumentedTools() {
        assertEquals(
            setOf(
                "device_status",
                "notes_search",
                "notes_append",
                "reminders_list",
                "reminders_create",
                "calendar_list_events",
                "clipboard_read",
                "clipboard_write",
            ),
            MicroAppToolAllowlist.ALLOWED_TOOLS,
        )
    }

    @Test
    fun shortcutHelperBuildsMainActivityLaunchIntentWithMicroAppId() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val record = MicroAppRecord(
            id = "app_habits_01",
            title = "Daily Habit Tracker",
            language = "html",
            sourceHtml = "<h1>Habits</h1>",
            pinned = true,
            createdAtMs = 1L,
            updatedAtMs = 1L,
            lastOpenedAtMs = 1L,
        )
        val shortcut = MicroAppShortcutHelper.buildShortcutInfo(ctx, record)
        assertEquals("microapp_app_habits_01", shortcut.id)
        assertEquals("Daily Habit Tracker", shortcut.shortLabel.toString())
        val launchIntent = shortcut.intent
        assertEquals(MicroAppShortcutHelper.ACTION_LAUNCH_MICROAPP, launchIntent.action)
        assertEquals("app_habits_01", launchIntent.getStringExtra(MainActivity.EXTRA_LAUNCH_MICROAPP_ID))
    }

    @Test
    fun htmlPreviewCardExposesRunAndPinActionsAndRunnerRendersActionGuardSheet() {
        val cardController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = cardController.get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    CompositionLocalProvider(LocalMicroAppActions provides MicroAppCardActions()) {
                        HtmlPreviewCard(
                            language = "html",
                            source = "<h1>Daily Habit Tracker</h1>",
                            isClosed = true,
                        )
                    }
                }
            }
            ShadowLooper.idleMainLooper()
            val cardTexts = collectTexts(activity)
            assertTrue("Expected Run action pill on HtmlPreviewCard, got $cardTexts", cardTexts.any { it == "Run" })
            assertTrue("Expected Pin action pill on HtmlPreviewCard, got $cardTexts", cardTexts.any { it == "Pin" })
        } finally {
            cardController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }

        val runnerController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val runnerActivity = runnerController.get()
            runnerActivity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    MicroAppRunnerScreen(
                        session = ActiveMicroAppSession(
                            appId = "app_habits_01",
                            title = "Daily Habit Tracker",
                            language = "html",
                            sourceHtml = "<h1>Daily Habit Tracker</h1>",
                            isPinned = false,
                            pendingGuard = PendingActionGuard(
                                requestId = "guard_1",
                                toolName = "reminders_create",
                                headline = "Action Guard · Reminders",
                                summary = "Daily Habit Tracker wants to create a local reminder: Evening stretch at 8:00 PM.",
                                rawArgsJson = """{"title":"Evening stretch at 8:00 PM"}""",
                                allowAlways = true,
                            ),
                        ),
                        onClose = {},
                        onTogglePin = {},
                        onAddHomeShortcut = {},
                        onBridgeMessage = { null },
                        onResolveActionGuard = { _, _ -> },
                    )
                }
            }
            ShadowLooper.idleMainLooper()
            val runnerTexts = collectTexts(runnerActivity)
            assertTrue(runnerTexts.any { it == "Daily Habit Tracker" })
            assertTrue(runnerTexts.any { it.contains("Offline sandbox") })
            assertTrue(runnerTexts.any { it == "Action Guard · Reminders" })
            assertTrue(runnerTexts.any { it == "Allow once" })
            assertTrue(runnerTexts.any { it == "Allow for app" })
            assertTrue(runnerTexts.any { it == "Deny" })
        } finally {
            runnerController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }

        val shelfController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val shelfActivity = shelfController.get()
            shelfActivity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    PinnedMicroAppsShelf(
                        pinnedApps = listOf(
                            MicroAppRecord(
                                id = "app_habits_01",
                                title = "Daily Habit Tracker",
                                language = "html",
                                sourceHtml = "<h1>Habits</h1>",
                                pinned = true,
                                createdAtMs = 1L,
                                updatedAtMs = 1L,
                                lastOpenedAtMs = 1L,
                                storageBytes = 2048L,
                            ),
                        ),
                        permissionRules = emptyList(),
                        onOpenApp = {},
                        onRenameApp = { _, _ -> },
                        onDeleteApp = {},
                        onPinToHomeScreen = {},
                        onRevokePermissionRule = {},
                    )
                }
            }
            ShadowLooper.idleMainLooper()
            val shelfTexts = collectTexts(shelfActivity)
            assertTrue(shelfTexts.any { it == "Pinned Tools" })
            assertTrue(shelfTexts.any { it == "Daily Habit Tracker" })
        } finally {
            shelfController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    private fun collectTexts(activity: ComponentActivity): List<String> {
        val composeView = findComposeView(activity.window.decorView) ?: return emptyList()
        val root = composeView.getChildAt(0) as? RootForTest ?: return emptyList()
        val nodes: List<SemanticsNode> = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
        return nodes.flatMap { node ->
            val texts = node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }
            val descs = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
            texts + descs
        }
    }

    private fun findComposeView(view: android.view.View): ComposeView? {
        if (view is ComposeView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findComposeView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}
