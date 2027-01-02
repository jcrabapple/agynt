package us.snakepit.agynt

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.accessibility.AmbientCaptureConfig
import us.snakepit.agynt.accessibility.AmbientScreenContextFormatter
import us.snakepit.agynt.accessibility.PriorScreenSnapshot
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.SemanticNodeLocator
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.AttachmentStagingManager
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.AgyntAndroidMcpServer
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolImageBlock
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.mcp.PhoneToolResult
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.ChatComposerBar
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class UnifiedMultimodalScreenContextTest {

    private var activeServiceController: org.robolectric.android.controller.ServiceController<AgyntAccessibilityService>? = null

    @After
    fun tearDown() {
        activeServiceController?.destroy()
        activeServiceController = null
    }

    private fun startAccessibilityService(): AgyntAccessibilityService {
        val controller = Robolectric.buildService(AgyntAccessibilityService::class.java).create()
        activeServiceController = controller
        val service = controller.get()
        val onConnected = AgyntAccessibilityService::class.java.getDeclaredMethod("onServiceConnected")
        onConnected.isAccessible = true
        onConnected.invoke(service)
        service.launcherPackagesProvider = { setOf("com.google.android.apps.nexuslauncher") }
        return service
    }

    private fun makeRootWithNodes(
        pkg: String,
        vararg children: AccessibilityNodeInfo,
    ): AccessibilityNodeInfo {
        val root = AccessibilityNodeInfo.obtain()
        root.packageName = pkg
        root.className = "android.widget.FrameLayout"
        root.setBoundsInScreen(Rect(0, 0, 1080, 2400))
        val shadowRoot = Shadows.shadowOf(root)
        children.forEach { child -> shadowRoot.addChild(child) }
        return root
    }

    private fun makeTextNode(pkg: String, text: String): AccessibilityNodeInfo {
        val node = AccessibilityNodeInfo.obtain()
        node.packageName = pkg
        node.className = "android.widget.TextView"
        node.text = text
        node.setBoundsInScreen(Rect(20, 100, 900, 220))
        return node
    }

    private fun makeWindowEvent(eventType: Int, pkg: String): AccessibilityEvent {
        val event = AccessibilityEvent.obtain(eventType)
        event.packageName = pkg
        return event
    }

    private fun createSampleJpeg(width: Int = 120, height: Int = 200): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(32, 64, 96))
        val paint = Paint().apply { color = Color.rgb(220, 230, 240) }
        canvas.drawRect(10f, 10f, (width - 10).toFloat(), (height - 10).toFloat(), paint)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
        bmp.recycle()
        return out.toByteArray()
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

    private fun findComposeView(group: ViewGroup): ComposeView? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is ComposeView) return child
            if (child is ViewGroup) {
                findComposeView(child)?.let { return it }
            }
        }
        return null
    }

    @Test
    fun visualOnlySnapshotCapturedOnApi30PlusWhenTreeEmpty() {
        val service = startAccessibilityService()
        var nowMs = 5_000L
        val sampleJpeg = createSampleJpeg()
        service.clockMs = { nowMs }
        service.sdkIntProvider = { 33 }
        service.appLabelResolver = { "CanvasApp" }
        service.ambientCaptureConfigProvider = {
            AmbientCaptureConfig(
                enabled = true,
                visualCaptureEnabled = true,
                excludedPackages = emptySet(),
            )
        }
        service.screenshotCapturer = { onResult ->
            onResult(AttachmentStagingManager.EncodedJpeg(sampleJpeg, 120, 200))
        }

        // Canvas/game app with zero accessibility text nodes
        val emptyRoot = makeRootWithNodes("com.example.canvasapp")
        service.rootInActiveWindowProvider = { emptyRoot }
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.example.canvasapp"))

        nowMs += 1_000L
        val snap = service.peekFreshPriorScreenSnapshot()
        assertNotNull("Expected visual-only snapshot when tree is empty on API 30+", snap)
        assertEquals("com.example.canvasapp", snap!!.packageName)
        assertTrue(snap.visualOnly)
        assertTrue(snap.hasScreenshot)
        assertEquals(120, snap.screenshotWidth)
        assertEquals(200, snap.screenshotHeight)
        assertTrue(snap.formattedTree.isEmpty())

        val formatted = AmbientScreenContextFormatter.prependToPrompt("What is on my screen?", snap)
        assertTrue(formatted.contains("Visual-only screen"))
        assertTrue(formatted.contains("What is on my screen?"))
    }

    @Test
    fun skipsScreenshotBelowApi30AndFallsBackToTextOnly() {
        val service = startAccessibilityService()
        var nowMs = 10_000L
        var screenshotCalls = 0
        service.clockMs = { nowMs }
        service.sdkIntProvider = { 29 }
        service.appLabelResolver = { "Gmail" }
        service.ambientCaptureConfigProvider = {
            AmbientCaptureConfig(enabled = true, visualCaptureEnabled = true)
        }
        service.screenshotCapturer = { onResult ->
            screenshotCalls++
            onResult(AttachmentStagingManager.EncodedJpeg(createSampleJpeg(), 120, 200))
        }

        val root = makeRootWithNodes("com.google.android.gm", makeTextNode("com.google.android.gm", "Flight confirmation"))
        service.rootInActiveWindowProvider = { root }
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.gm"))

        assertEquals(0, screenshotCalls)
        nowMs += 500L
        val snap = service.peekFreshPriorScreenSnapshot()
        assertNotNull(snap)
        assertFalse(snap!!.hasScreenshot)
        assertFalse(snap.visualOnly)
        assertTrue(snap.formattedTree.contains("Flight confirmation"))
    }

    @Test
    fun throttlesRepeatedScreenshotsWithin2SecondsOnSameAppAndAllowsOnForegroundChange() {
        val service = startAccessibilityService()
        var nowMs = 20_000L
        var screenshotCalls = 0
        service.clockMs = { nowMs }
        service.sdkIntProvider = { 34 }
        service.appLabelResolver = { pkg -> if (pkg.contains("gm")) "Gmail" else "Chrome" }
        service.ambientCaptureConfigProvider = {
            AmbientCaptureConfig(enabled = true, visualCaptureEnabled = true)
        }
        service.screenshotCapturer = { onResult ->
            screenshotCalls++
            onResult(AttachmentStagingManager.EncodedJpeg(createSampleJpeg(), 120, 200))
        }

        val gmailRoot = makeRootWithNodes("com.google.android.gm", makeTextNode("com.google.android.gm", "Inbox"))
        service.rootInActiveWindowProvider = { gmailRoot }
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.gm"))
        assertEquals(1, screenshotCalls)

        // Content change on same app 1s later (>650ms debounce, <2000ms screenshot throttle) -> reuses previous screenshot
        nowMs += 1_000L
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "com.google.android.gm"))
        assertEquals(1, screenshotCalls)
        assertTrue(service.peekFreshPriorScreenSnapshot()!!.hasScreenshot)

        // Foreground transition to a different app 800ms later -> captures fresh screenshot immediately
        nowMs += 800L
        val chromeRoot = makeRootWithNodes("com.android.chrome", makeTextNode("com.android.chrome", "Docs"))
        service.rootInActiveWindowProvider = { chromeRoot }
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.android.chrome"))
        assertEquals(2, screenshotCalls)
        assertEquals("com.android.chrome", service.peekFreshPriorScreenSnapshot()!!.packageName)
    }

    @Test
    fun denyAndClearWipesScreenshotBytes() {
        val service = startAccessibilityService()
        var nowMs = 30_000L
        service.clockMs = { nowMs }
        service.sdkIntProvider = { 34 }
        service.appLabelResolver = { "Gmail" }
        service.ambientCaptureConfigProvider = {
            AmbientCaptureConfig(enabled = true, visualCaptureEnabled = true)
        }
        service.screenshotCapturer = { onResult ->
            onResult(AttachmentStagingManager.EncodedJpeg(createSampleJpeg(), 120, 200))
        }

        val root = makeRootWithNodes("com.google.android.gm", makeTextNode("com.google.android.gm", "Message"))
        service.rootInActiveWindowProvider = { root }
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.gm"))
        assertNotNull(service.peekFreshPriorScreenSnapshot())

        nowMs += 1_000L
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.onepassword.android"))
        assertNull(service.peekFreshPriorScreenSnapshot())
    }

    @Test
    fun encodeBitmapToJpegBytesDownscalesCapsSizeAndDetectsBlankFrame() {
        val bigBmp = Bitmap.createBitmap(2048, 1024, Bitmap.Config.ARGB_8888)
        bigBmp.eraseColor(Color.rgb(20, 40, 80))
        // Populate varied pixels directly so Robolectric getPixel() sees non-blank content
        for (x in 100..1900 step 20) {
            for (y in 100..900 step 20) {
                bigBmp.setPixel(x, y, Color.rgb(240, 180, 50))
            }
        }

        assertFalse(AttachmentStagingManager.isBlankScreenshot(bigBmp))

        val encoded = AttachmentStagingManager.encodeBitmapToJpegBytes(
            bitmap = bigBmp,
            maxDimensionPx = PriorScreenSnapshot.MAX_SCREENSHOT_DIM_PX,
            maxBytes = PriorScreenSnapshot.MAX_SCREENSHOT_BYTES,
        )
        bigBmp.recycle()

        assertNotNull(encoded)
        assertTrue(maxOf(encoded!!.width, encoded.height) <= PriorScreenSnapshot.MAX_SCREENSHOT_DIM_PX)
        assertTrue(encoded.bytes.size <= PriorScreenSnapshot.MAX_SCREENSHOT_BYTES)
        assertEquals("image/jpeg", encoded.mimeType)

        // Solid-black frame (e.g. FLAG_SECURE) must be detected as blank
        val blackBmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        blackBmp.eraseColor(Color.BLACK)
        assertTrue(AttachmentStagingManager.isBlankScreenshot(blackBmp))
        blackBmp.recycle()
    }

    private class FakeAcpTransport : AcpTransport {
        private val _state = MutableStateFlow<TransportState>(TransportState.Disconnected)
        override val state: StateFlow<TransportState> = _state.asStateFlow()

        private val _incoming = MutableSharedFlow<JsonObject>(extraBufferCapacity = 64)
        override val incomingFrames: SharedFlow<JsonObject> = _incoming.asSharedFlow()

        private val _stderr = MutableStateFlow<List<String>>(emptyList())
        override val stderrTail: StateFlow<List<String>> = _stderr.asStateFlow()

        val sentFrames = mutableListOf<JsonObject>()
        var onSend: (suspend (JsonObject) -> Unit)? = null

        override suspend fun connect() {
            _state.value = TransportState.Connected
        }

        override suspend fun send(frame: JsonObject) {
            sentFrames.add(frame)
            onSend?.invoke(frame)
        }

        override suspend fun disconnect(graceful: Boolean) {
            _state.value = TransportState.Disconnected
        }

        suspend fun emitFromServer(frame: JsonObject) {
            _incoming.emit(frame)
        }
    }

    @Test
    fun acpSendPromptIncludesEphemeralImageBlockAndRetriesOnMultimodalRejection() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
        )

        var promptAttempts = 0
        transport.onSend = { frame ->
            val method = frame["method"]?.jsonPrimitive?.contentOrNull
            val id = frame["id"]?.jsonPrimitive?.int
            when (method) {
                "initialize" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put(
                            "result",
                            buildJsonObject {
                                put("protocolVersion", 1)
                                put("agentInfo", buildJsonObject { put("name", "TestAgent"); put("version", "1.0") })
                            },
                        )
                    },
                )
                "session/new" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put("result", buildJsonObject { put("sessionId", "sess-mm") })
                    },
                )
                "session/prompt" -> {
                    promptAttempts++
                    if (promptAttempts == 1) {
                        // First attempt rejects multimodal image block
                        transport.emitFromServer(
                            buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("id", id!!)
                                put(
                                    "error",
                                    buildJsonObject {
                                        put("code", -32602)
                                        put("message", "Model does not support image content blocks")
                                    },
                                )
                            },
                        )
                    } else {
                        transport.emitFromServer(
                            buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("id", id!!)
                                put("result", buildJsonObject { put("stopReason", "end_turn") })
                            },
                        )
                    }
                }
            }
        }

        controller.initialize()
        controller.newSession("/root/agynt")
        val jpegBytes = createSampleJpeg()
        controller.sendPrompt(
            text = "What does this chart say?",
            ephemeralImages = listOf(
                AcpSessionController.EphemeralImageBlock(jpegBytes = jpegBytes, mimeType = "image/jpeg"),
            ),
        )

        val promptFrames = transport.sentFrames.filter { it["method"]?.jsonPrimitive?.contentOrNull == "session/prompt" }
        assertEquals(2, promptFrames.size)

        // First prompt must contain both text and image blocks
        val firstBlocks = promptFrames[0]["params"]!!.jsonObject["prompt"]!!.jsonArray
        assertTrue(firstBlocks.any { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "text" })
        val imageBlock = firstBlocks.firstOrNull { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "image" }?.jsonObject
        assertNotNull("Expected ACP image block on first attempt", imageBlock)
        assertEquals("image/jpeg", imageBlock!!["mimeType"]?.jsonPrimitive?.contentOrNull)
        assertTrue(imageBlock["data"]?.jsonPrimitive?.contentOrNull?.isNotBlank() == true)

        // Retry prompt must fall back to text-only
        val retryBlocks = promptFrames[1]["params"]!!.jsonObject["prompt"]!!.jsonArray
        assertFalse(retryBlocks.any { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "image" })
        assertTrue(retryBlocks.any { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "text" })
    }

    @Test
    fun mcpScreenReadTreeEmitsImageBlockWhenIncludeScreenshotTrue() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fakeB64 = AttachmentStagingManager.encodeJpegBytesToBase64(createSampleJpeg())!!.second
        val backend = object : PhoneToolBackend {
            override fun deviceStatus(): String = "ok"
            override fun notesSearch(query: String): String = ""
            override fun notesAppend(relativePath: String, content: String): String = ""
            override fun remindersList(includeFired: Boolean): String = ""
            override fun remindersCreate(title: String, notes: String, triggerAtMs: Long): String = ""
            override fun shareInboxList(limit: Int): String = ""
            override fun clipboardRead(): String = ""
            override fun clipboardWrite(text: String): String = ""
            override fun calendarListEvents(daysAhead: Int): String = ""
            override fun calendarCreateEvent(title: String, startMs: Long, endMs: Long, description: String): String = ""
            override fun openUrl(url: String): String = ""
            override fun composeEmail(to: String, subject: String, body: String): String = ""
            override fun composeSms(to: String, body: String): String = ""
            override fun postNotification(title: String, body: String): String = ""
            override fun remoteHostsList(): String = ""
            override fun dispatchRemoteTask(hostId: String, workspacePath: String, prompt: String, background: Boolean): String = ""
            override fun screenReadTree(maxNodes: Int): String = "window_package: com.example.app\n[n1] Submit"
            override suspend fun screenReadTreeWithScreenshot(
                maxNodes: Int,
                includeScreenshot: Boolean,
            ): PhoneToolResult = PhoneToolResult(
                text = screenReadTree(maxNodes),
                images = if (includeScreenshot) {
                    listOf(PhoneToolImageBlock(base64Data = fakeB64, mimeType = "image/jpeg"))
                } else {
                    emptyList()
                },
            )
            override fun screenDescribeNode(nodeId: String): UiNodeSummary? = null
            override fun screenTap(nodeId: String): String = ""
            override fun screenType(nodeId: String, text: String): String = ""
            override fun screenScroll(direction: ScrollDirection): String = ""
            override fun appLaunch(packageName: String): String = ""
            override fun getUiRecipe(idOrName: String): UiRecipe? = null
            override fun screenTapSemanticNode(locator: SemanticNodeLocator): String = ""
        }

        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = ActionGuardBroker(hasAllowRule = { true }, saveAllowRule = {}),
        )
        val server = AgyntAndroidMcpServer(registry, serverVersion = "0.1.0", scope = scope)
        val client = OkHttpClient()
        val json = Json { ignoreUnknownKeys = true }
        val mediaType = "application/json; charset=utf-8".toMediaType()

        server.start()
        try {
            fun callTool(id: Int, args: JsonObject): JsonObject {
                val payload = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("method", "tools/call")
                    put(
                        "params",
                        buildJsonObject {
                            put("name", "screen_read_tree")
                            put("arguments", args)
                        },
                    )
                }
                client.newCall(
                    Request.Builder()
                        .url(server.serverUrl)
                        .header("Authorization", "Bearer ${server.bearerToken}")
                        .post(payload.toString().toRequestBody(mediaType))
                        .build(),
                ).execute().use { resp ->
                    assertEquals(200, resp.code)
                    return json.parseToJsonElement(resp.body!!.string()).jsonObject
                }
            }

            // Without include_screenshot -> text only
            val textOnlyResp = callTool(1, buildJsonObject { put("max_nodes", 40) })
            val textOnlyContent = textOnlyResp["result"]!!.jsonObject["content"]!!.jsonArray
            assertEquals(1, textOnlyContent.size)
            assertEquals("text", textOnlyContent[0].jsonObject["type"]?.jsonPrimitive?.contentOrNull)

            // With include_screenshot: true -> text + image
            val multimodalResp = callTool(
                2,
                buildJsonObject {
                    put("max_nodes", 40)
                    put("include_screenshot", true)
                },
            )
            val mmContent = multimodalResp["result"]!!.jsonObject["content"]!!.jsonArray
            assertEquals(2, mmContent.size)
            assertEquals("text", mmContent[0].jsonObject["type"]?.jsonPrimitive?.contentOrNull)
            assertEquals("image", mmContent[1].jsonObject["type"]?.jsonPrimitive?.contentOrNull)
            assertEquals("image/jpeg", mmContent[1].jsonObject["mimeType"]?.jsonPrimitive?.contentOrNull)
            assertEquals(fakeB64, mmContent[1].jsonObject["data"]?.jsonPrimitive?.contentOrNull)
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun preferencesPersistsAmbientVisualCaptureEnabled() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AgyntPreferences(ctx)
        assertTrue(prefs.ambientVisualCaptureEnabled.value)
        prefs.setAmbientVisualCaptureEnabled(false)
        assertFalse(prefs.ambientVisualCaptureEnabled.value)
        prefs.setAmbientVisualCaptureEnabled(true)
        assertTrue(prefs.ambientVisualCaptureEnabled.value)
    }

    @Test
    fun chatComposerRendersPriorScreenChipAndDismissesIt() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var dismissed = false
        val snap = PriorScreenSnapshot(
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            formattedTree = "window_package: com.google.android.gm\n[n1] TextView \"Confirm flight booking\"",
            nodeCount = 12,
            capturedAtElapsedMs = 1_000L,
            screenshotJpeg = createSampleJpeg(),
            screenshotWidth = 120,
            screenshotHeight = 200,
        )

        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                ChatComposerBar(
                    draftText = "",
                    attachedPriorScreen = snap,
                    attachedPriorScreenAgeSeconds = 5L,
                    attachedPriorScreenIncludeImage = true,
                    isStreaming = false,
                    voiceActive = false,
                    onDraftChange = {},
                    onSendPrompt = {},
                    onCancelTurn = {},
                    onStartVoiceMode = {},
                    onStopVoiceMode = {},
                    onDismissPriorScreenContext = { dismissed = true },
                )
            }
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val nodes = collectSemanticsNodes(activity, mergingEnabled = false)
        val texts = nodes.mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString("") }
        assertTrue("Expected PriorScreenContextChip text with Gmail", texts.any { it.contains("Gmail") })

        val removeNode = nodes.firstOrNull {
            it.config.getOrNull(SemanticsProperties.ContentDescription)
                ?.any { desc -> desc.contains("Dismiss screen context", ignoreCase = true) } == true
        }
        assertNotNull("Expected dismiss button on PriorScreenContextChip", removeNode)
        removeNode!!.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        assertTrue("Expected onDismissPriorScreenContext callback to fire", dismissed)
    }
}
