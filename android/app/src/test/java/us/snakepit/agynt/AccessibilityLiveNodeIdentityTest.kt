package us.snakepit.agynt

import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAccessibilityService
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry

@RunWith(AgyntRobolectricTestRunner::class)
@Config(sdk = [34])
class AccessibilityLiveNodeIdentityTest {

    private lateinit var controller: ServiceController<AgyntAccessibilityService>
    private lateinit var service: AgyntAccessibilityService
    private lateinit var shadowService: ShadowAccessibilityService
    private lateinit var broker: ActionGuardBroker
    private lateinit var registry: PhoneToolRegistry
    private var promptShown: Boolean = false

    private class ServiceBackedAccessibilityToolBackend : PhoneToolBackend {
        override fun deviceStatus(): String = ""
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
        override fun screenReadTree(maxNodes: Int): String =
            requireNotNull(AgyntAccessibilityService.instance).readScreenTree(maxNodes).formattedTree
        override fun screenDescribeNode(nodeId: String): UiNodeSummary? =
            AgyntAccessibilityService.instance?.describeNode(nodeId)
        override fun screenTap(nodeId: String): String =
            requireNotNull(AgyntAccessibilityService.instance).tapNode(nodeId)
        override fun screenType(nodeId: String, text: String): String =
            requireNotNull(AgyntAccessibilityService.instance).typeIntoNode(nodeId, text)
        override fun screenScroll(direction: ScrollDirection): String =
            requireNotNull(AgyntAccessibilityService.instance).scroll(direction)
        override fun appLaunch(packageName: String): String = ""
    }

    @Before
    fun setUp() {
        promptShown = false
        controller = Robolectric.buildService(AgyntAccessibilityService::class.java).create()
        service = controller.get()
        // Trigger onServiceConnected() via reflection so AgyntAccessibilityService.instance is set
        val onConnected = AgyntAccessibilityService::class.java.getDeclaredMethod("onServiceConnected")
        onConnected.isAccessible = true
        onConnected.invoke(service)
        shadowService = Shadows.shadowOf(service)
        shadowService.setCanDispatchGestures(true)

        val savedAllowRules = mutableSetOf("screen_tap", "screen_type")
        broker = ActionGuardBroker(
            hasAllowRule = { it in savedAllowRules },
            saveAllowRule = { savedAllowRules.add(it) },
            isInteractiveUiAvailable = {
                promptShown = true
                true
            },
        )
        registry = PhoneToolRegistry(
            backend = ServiceBackedAccessibilityToolBackend(),
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = broker,
        )
    }

    private suspend fun callToolApproving(
        toolName: String,
        args: kotlinx.serialization.json.JsonObject,
        targetRegistry: PhoneToolRegistry = registry,
        targetBroker: ActionGuardBroker = broker,
    ): us.snakepit.agynt.mcp.PhoneToolResult = kotlinx.coroutines.coroutineScope {
        val job = async(Dispatchers.Default) {
            targetRegistry.callTool(toolName, args)
        }
        var pending = targetBroker.pendingGuard.value
        repeat(50) {
            if (pending != null) return@repeat
            delay(10)
            pending = targetBroker.pendingGuard.value
        }
        val guard = requireNotNull(pending) { "Expected ActionGuard prompt for $toolName" }
        targetBroker.resolve(guard.requestId, ActionGuardDecision.ALLOW_ONCE)
        job.await()
    }

    @After
    fun tearDown() {
        controller.destroy()
    }

    @Test
    fun screenTapFailsClosedWithoutGestureOrClickWhenBenignNodeSwappedToSensitiveSettingsDelete() = runBlocking {
        val benignNode = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.Button",
            text = "AGYNT_BENIGN",
            contentDescription = "",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(benignNode)

        val readResult = registry.callTool("screen_read_tree", buildJsonObject {})
        assertFalse(readResult.isError)
        assertTrue(readResult.text.contains("[n1]"))

        val sensitiveNode = makeNode(
            packageName = "com.android.settings",
            className = "android.widget.Button",
            text = "Delete",
            contentDescription = "",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(sensitiveNode)

        val tapResult = callToolApproving("screen_tap", buildJsonObject { put("node_id", "n1") })
        assertTrue("Expected screen_tap to fail closed on stale node, got: ${tapResult.text}", tapResult.isError)
        assertTrue(tapResult.text.contains("screen_read_tree"))
        assertTrue(
            "Sensitive live node must not receive ACTION_CLICK",
            Shadows.shadowOf(sensitiveNode).performedActions.isEmpty(),
        )
        assertTrue(
            "Must not dispatch blind coordinate tap gesture when live node does not match",
            shadowService.gesturesDispatched.isEmpty(),
        )
    }

    @Test
    fun screenTapFailsClosedOnBlankTextIconButtonSwappedAcrossPackages() = runBlocking {
        val benignIcon = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.Button",
            text = "",
            contentDescription = "",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(benignIcon)
        val readResult = registry.callTool("screen_read_tree", buildJsonObject {})
        assertFalse(readResult.isError)

        // Swap to a blank-text button in com.android.settings at identical bounds and className
        val settingsIcon = makeNode(
            packageName = "com.android.settings",
            className = "android.widget.Button",
            text = "",
            contentDescription = "",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(settingsIcon)

        val tapResult = callToolApproving("screen_tap", buildJsonObject { put("node_id", "n1") })
        assertTrue("Expected cross-package blank-text button tap to fail closed", tapResult.isError)
        assertTrue(Shadows.shadowOf(settingsIcon).performedActions.isEmpty())
        assertTrue(shadowService.gesturesDispatched.isEmpty())
    }

    @Test
    fun screenTapFailsClosedWhenBlankTextButtonBecomesNonBlankOrChangesContentDescriptionInSamePackage() = runBlocking {
        val benignIcon = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.Button",
            text = "",
            contentDescription = "Next",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(benignIcon)
        assertFalse(registry.callTool("screen_read_tree", buildJsonObject {}).isError)

        // Blank text replaced with non-blank "Delete" in same package
        val mutatedTextNode = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.Button",
            text = "Delete",
            contentDescription = "Next",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(mutatedTextNode)
        val tapTextMutated = callToolApproving("screen_tap", buildJsonObject { put("node_id", "n1") })
        assertTrue("Expected blank->non-blank text change to fail closed", tapTextMutated.isError)
        assertTrue(Shadows.shadowOf(mutatedTextNode).performedActions.isEmpty())
        assertTrue(shadowService.gesturesDispatched.isEmpty())

        // Content description changed from "Next" to "Delete" in same package
        val mutatedDescNode = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.Button",
            text = "",
            contentDescription = "Delete",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(mutatedDescNode)
        val tapDescMutated = callToolApproving("screen_tap", buildJsonObject { put("node_id", "n1") })
        assertTrue("Expected contentDescription change to fail closed", tapDescMutated.isError)
        assertTrue(Shadows.shadowOf(mutatedDescNode).performedActions.isEmpty())
        assertTrue(shadowService.gesturesDispatched.isEmpty())
    }

    @Test
    fun screenTapAndTypeFailClosedWhenNonPasswordNodeBecomesPasswordField() = runBlocking {
        val benignField = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.EditText",
            text = "",
            contentDescription = "Search",
            bounds = Rect(50, 50, 300, 120),
            clickable = true,
            editable = true,
            password = false,
        )
        shadowService.setRootInActiveWindow(benignField)
        assertFalse(registry.callTool("screen_read_tree", buildJsonObject {}).isError)

        val passwordField = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.EditText",
            text = "",
            contentDescription = "Search",
            bounds = Rect(50, 50, 300, 120),
            clickable = true,
            editable = true,
            password = true,
        )
        shadowService.setRootInActiveWindow(passwordField)

        val tapResult = callToolApproving("screen_tap", buildJsonObject { put("node_id", "n1") })
        assertTrue("Expected password state mismatch on screen_tap to fail closed", tapResult.isError)
        val typeResult = callToolApproving("screen_type", buildJsonObject { put("node_id", "n1"); put("text", "hello") })
        assertTrue("Expected password state mismatch on screen_type to fail closed", typeResult.isError)
        assertTrue(Shadows.shadowOf(passwordField).performedActions.isEmpty())
        assertTrue(shadowService.gesturesDispatched.isEmpty())
    }

    @Test
    fun screenTapFailsClosedWhenRootInActiveWindowIsNull() = runBlocking {
        val benignNode = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.Button",
            text = "Continue",
            contentDescription = "",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(benignNode)
        assertFalse(registry.callTool("screen_read_tree", buildJsonObject {}).isError)

        shadowService.setRootInActiveWindow(null)
        val tapResult = callToolApproving("screen_tap", buildJsonObject { put("node_id", "n1") })
        assertTrue("Expected null rootInActiveWindow to fail closed", tapResult.isError)
        assertTrue(shadowService.gesturesDispatched.isEmpty())
    }

    @Test
    fun onAccessibilityEventInvalidatesCacheOnWindowStateOrPackageChange() = runBlocking {
        val benignNode = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.Button",
            text = "Continue",
            contentDescription = "",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(benignNode)
        assertFalse(registry.callTool("screen_read_tree", buildJsonObject {}).isError)
        assertNotNull(service.describeNode("n1"))

        // Window state change clears cached nodes
        val windowChanged = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
            packageName = "com.example.benign"
        }
        service.onAccessibilityEvent(windowChanged)
        assertNull(service.describeNode("n1"))
        val tapAfterWindowChange = callToolApproving("screen_tap", buildJsonObject { put("node_id", "n1") })
        assertTrue(tapAfterWindowChange.isError)
        assertTrue(tapAfterWindowChange.text.contains("Unknown node_id"))

        // Re-read tree, then deliver non-window-state event from a different package
        assertFalse(registry.callTool("screen_read_tree", buildJsonObject {}).isError)
        assertNotNull(service.describeNode("n1"))
        val otherPkgEvent = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
            packageName = "com.android.settings"
        }
        service.onAccessibilityEvent(otherPkgEvent)
        assertNull(service.describeNode("n1"))
    }

    @Test
    fun screenTapFailsClosedWhenScreenChangesWhileApprovalDialogIsPending() = runBlocking {
        val interactiveBroker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
            isInteractiveUiAvailable = { true },
        )
        val interactiveRegistry = PhoneToolRegistry(
            backend = ServiceBackedAccessibilityToolBackend(),
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = interactiveBroker,
        )

        val benignNode = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.Button",
            text = "Continue",
            contentDescription = "",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(benignNode)
        assertFalse(interactiveRegistry.callTool("screen_read_tree", buildJsonObject {}).isError)

        val tapJob = async(Dispatchers.IO) {
            interactiveRegistry.callTool("screen_tap", buildJsonObject { put("node_id", "n1") })
        }
        var pending = interactiveBroker.pendingGuard.value
        repeat(50) {
            if (pending != null) return@repeat
            delay(20)
            pending = interactiveBroker.pendingGuard.value
        }
        val guard = requireNotNull(pending)

        // Screen switches to sensitive settings delete button before user taps Allow Once
        val sensitiveNode = makeNode(
            packageName = "com.android.settings",
            className = "android.widget.Button",
            text = "Delete",
            contentDescription = "",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(sensitiveNode)
        interactiveBroker.resolve(guard.requestId, ActionGuardDecision.ALLOW_ONCE)

        val result = tapJob.await()
        assertTrue("Expected post-approval TOCTOU screen swap to fail closed", result.isError)
        assertTrue(Shadows.shadowOf(sensitiveNode).performedActions.isEmpty())
        assertTrue(shadowService.gesturesDispatched.isEmpty())
    }

    @Test
    fun benignTapAndTypeSucceedOnUnchangedVerifiedNodes() = runBlocking {
        // Clickable node succeeds via ACTION_CLICK without gesture dispatch
        val clickableNode = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.Button",
            text = "Continue",
            contentDescription = "",
            bounds = Rect(100, 100, 200, 200),
            clickable = true,
        )
        shadowService.setRootInActiveWindow(clickableNode)
        assertFalse(registry.callTool("screen_read_tree", buildJsonObject {}).isError)

        val clickResult = callToolApproving("screen_tap", buildJsonObject { put("node_id", "n1") })
        assertFalse("Expected benign clickable tap to succeed: ${clickResult.text}", clickResult.isError)
        assertTrue(AccessibilityNodeInfo.ACTION_CLICK in Shadows.shadowOf(clickableNode).performedActions)
        assertTrue(shadowService.gesturesDispatched.isEmpty())

        // Non-clickable verified visual target falls back to dispatchTapGesture
        val visualNode = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.TextView",
            text = "Read more",
            contentDescription = "",
            bounds = Rect(100, 100, 200, 200),
            clickable = false,
        )
        shadowService.setRootInActiveWindow(visualNode)
        assertFalse(registry.callTool("screen_read_tree", buildJsonObject {}).isError)

        val gestureResult = callToolApproving("screen_tap", buildJsonObject { put("node_id", "n1") })
        assertFalse("Expected benign non-clickable verified tap to succeed: ${gestureResult.text}", gestureResult.isError)
        assertEquals("Expected dispatchTapGesture fallback for verified non-clickable node", 1, shadowService.gesturesDispatched.size)

        // Editable benign node succeeds via ACTION_SET_TEXT
        val editableNode = makeNode(
            packageName = "com.example.benign",
            className = "android.widget.EditText",
            text = "",
            contentDescription = "Notes",
            bounds = Rect(50, 50, 300, 120),
            clickable = true,
            editable = true,
        )
        shadowService.setRootInActiveWindow(editableNode)
        assertFalse(registry.callTool("screen_read_tree", buildJsonObject {}).isError)

        val typeResult = callToolApproving("screen_type", buildJsonObject { put("node_id", "n1"); put("text", "hello") })
        assertFalse("Expected benign screen_type to succeed: ${typeResult.text}", typeResult.isError)
        assertTrue(AccessibilityNodeInfo.ACTION_SET_TEXT in Shadows.shadowOf(editableNode).performedActions)
    }

    private fun makeNode(
        packageName: String,
        className: String,
        text: String,
        contentDescription: String,
        bounds: Rect,
        clickable: Boolean = false,
        editable: Boolean = false,
        password: Boolean = false,
    ): AccessibilityNodeInfo = AccessibilityNodeInfo().apply {
        this.packageName = packageName
        this.className = className
        this.text = text
        this.contentDescription = contentDescription
        @Suppress("DEPRECATION")
        setBoundsInScreen(bounds)
        isClickable = clickable
        isEditable = editable
        isPassword = password
    }
}
