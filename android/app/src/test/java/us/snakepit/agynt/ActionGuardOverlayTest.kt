package us.snakepit.agynt

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Display
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.ViewCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import us.snakepit.agynt.accessibility.ActionGuardHighlightView
import us.snakepit.agynt.accessibility.ActionGuardOverlayController
import us.snakepit.agynt.accessibility.ActiveWindowPackageGuard
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.accessibility.ScreenBounds
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.service.ActionGuardNotificationReceiver
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.service.InlineActionGuardPrompt
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntViewModel

@RunWith(AgyntRobolectricTestRunner::class)
@Config(sdk = [34])
class ActionGuardOverlayTest {

    private class RecordingWindowManager(
        private val delegate: WindowManager,
        var failOnAddView: Boolean = false,
    ) : WindowManager by delegate {
        data class AddedWindow(val view: View, val params: WindowManager.LayoutParams)

        val addedWindows = mutableListOf<AddedWindow>()
        val removedViews = mutableListOf<View>()

        override fun addView(view: View?, params: ViewGroup.LayoutParams?) {
            if (failOnAddView) {
                throw WindowManager.BadTokenException("Simulated overlay attach failure")
            }
            requireNotNull(view)
            val lp = params as WindowManager.LayoutParams
            addedWindows.add(AddedWindow(view, lp))
            delegate.addView(view, params)
        }

        override fun removeView(view: View?) {
            if (view != null) {
                removedViews.add(view)
                addedWindows.removeAll { it.view === view }
            }
            delegate.removeView(view)
        }

        override fun removeViewImmediate(view: View?) {
            if (view != null) {
                removedViews.add(view)
                addedWindows.removeAll { it.view === view }
            }
            delegate.removeViewImmediate(view)
        }

        @Deprecated("Deprecated in Java")
        override fun getDefaultDisplay(): Display = delegate.defaultDisplay
    }

    @Test
    fun screenBoundsParsesValidAndRejectsInvalidStrings() {
        val parsed = ScreenBounds.parse("[880,1420][1020,1560]")
        assertEquals(ScreenBounds(880, 1420, 1020, 1560), parsed)
        assertEquals(140, parsed?.width)
        assertEquals(140, parsed?.height)
        assertFalse(parsed!!.isEmpty)

        assertNull(ScreenBounds.parse(null))
        assertNull(ScreenBounds.parse(""))
        assertNull(ScreenBounds.parse("[100,100][100,200]"))
        assertNull(ScreenBounds.parse("[200,200][100,100]"))
        assertNull(ScreenBounds.parse("invalid"))
    }

    @Test
    fun activeWindowPackageGuardBlocksAgyntAndSwitchedApps() {
        val selfPkg = "us.snakepit.agynt.debug"
        val targetPkg = "com.google.android.apps.messaging"

        // Matching target package is safe
        assertNull(
            ActiveWindowPackageGuard.validateTargetPackage(
                activePackage = targetPkg,
                expectedPackage = targetPkg,
                selfPackage = selfPkg,
            ),
        )

        // Blank / null active window is blocked
        val blankErr = ActiveWindowPackageGuard.validateTargetPackage(
            activePackage = null,
            expectedPackage = targetPkg,
            selfPackage = selfPkg,
        )
        assertNotNull(blankErr)
        assertTrue(blankErr!!.contains("screen_read_tree"))

        // Returning focus to Agynt itself is blocked
        val selfErr = ActiveWindowPackageGuard.validateTargetPackage(
            activePackage = selfPkg,
            expectedPackage = targetPkg,
            selfPackage = selfPkg,
        )
        assertNotNull(selfErr)
        assertTrue(selfErr!!.contains("Agynt"))
        assertTrue(selfErr.contains("screen_read_tree"))

        // User switching to another app is blocked
        val switchedErr = ActiveWindowPackageGuard.validateTargetPackage(
            activePackage = "com.android.launcher3",
            expectedPackage = targetPkg,
            selfPackage = selfPkg,
        )
        assertNotNull(switchedErr)
        assertTrue(switchedErr!!.contains(targetPkg))
        assertTrue(switchedErr.contains("com.android.launcher3"))
        assertTrue(switchedErr.contains("screen_read_tree"))
    }

    @Test
    fun sensitiveOverlayRendersCrimsonCardHighlightRingAndResolvesWithoutForegrounding() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val realWm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val wm = RecordingWindowManager(realWm)
        val resolved = mutableListOf<Pair<String, ActionGuardDecision>>()

        val controller = ActionGuardOverlayController(
            context = app,
            onResolve = { id, decision -> resolved.add(id to decision) },
            windowManager = wm,
        )

        val guard = PendingActionGuard(
            requestId = "guard_msg_1",
            toolName = "screen_tap",
            headline = "Tap on screen",
            summary = "Tap \"Send\" button in Messaging\nWarning: Message send or submit control (\"send\")",
            rawArgsJson = """{"node_id":"n14"}""",
            isSensitive = true,
            targetBounds = ScreenBounds(900, 1800, 1020, 1920),
            targetPackageName = "com.google.android.apps.messaging",
        )

        val shown = controller.showOrUpdate(guard, AgyntThemePreset.OBSIDIAN)
        assertTrue(shown)
        assertTrue(controller.isShowing)
        assertEquals(2, wm.addedWindows.size)

        val highlightWindow = wm.addedWindows.first { it.view is ActionGuardHighlightView }
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, highlightWindow.params.type)
        assertTrue((highlightWindow.params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertTrue((highlightWindow.params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)

        val cardWindow = wm.addedWindows.first { it.view !is ActionGuardHighlightView }
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, cardWindow.params.type)
        assertEquals(0, cardWindow.params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        assertTrue((cardWindow.params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0)
        assertEquals(0, cardWindow.params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)

        val root = cardWindow.view
        val label = root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_LABEL)
        val headline = root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_HEADLINE)
        val body = root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_BODY)
        val detailsBtn = root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_DETAILS_BTN)
        val denyBtn = root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_DENY_BTN)
        val alwaysBtn = root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_ALWAYS_BTN)
        val allowOnceBtn = root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_ALLOW_ONCE_BTN)

        assertEquals("Sensitive action · one-time approval only", label.text.toString())
        assertEquals(AgyntThemePreset.OBSIDIAN.colors().signalCrimson.toArgb(), label.currentTextColor)
        assertEquals("Tap on screen", headline.text.toString())
        assertEquals(guard.summary, body.text.toString())
        assertEquals(View.GONE, alwaysBtn.visibility)
        assertEquals(View.VISIBLE, denyBtn.visibility)
        assertEquals(View.VISIBLE, allowOnceBtn.visibility)

        // All interactive buttons meet 48dp minimum touch target height
        val min48Px = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            48f,
            app.resources.displayMetrics,
        ).toInt()
        assertTrue(detailsBtn.minHeight >= min48Px)
        assertTrue(denyBtn.minHeight >= min48Px)
        assertTrue(allowOnceBtn.minHeight >= min48Px)

        // Details toggles between plain-English summary and raw JSON args
        detailsBtn.performClick()
        assertEquals(guard.rawArgsJson, body.text.toString())
        assertEquals("Hide details", detailsBtn.text.toString())
        detailsBtn.performClick()
        assertEquals(guard.summary, body.text.toString())
        assertEquals("Details", detailsBtn.text.toString())

        // Tapping Allow once dismisses immediately and resolves without starting MainActivity
        allowOnceBtn.performClick()
        assertFalse(controller.isShowing)
        assertTrue(wm.addedWindows.isEmpty())
        assertEquals(listOf("guard_msg_1" to ActionGuardDecision.ALLOW_ONCE), resolved)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun nonSensitiveOverlayShowsAlwaysButtonSupportsWarmDaylightAndOmitsHighlightWithoutBounds() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val wm = RecordingWindowManager(app.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
        val resolved = mutableListOf<Pair<String, ActionGuardDecision>>()

        val controller = ActionGuardOverlayController(
            context = app,
            onResolve = { id, decision -> resolved.add(id to decision) },
            windowManager = wm,
        )

        val guard = PendingActionGuard(
            requestId = "guard_scroll_1",
            toolName = "screen_scroll",
            headline = "Scroll screen",
            summary = "Direction: down",
            rawArgsJson = """{"direction":"down"}""",
            isSensitive = false,
            targetBounds = null,
        )

        assertTrue(controller.showOrUpdate(guard, AgyntThemePreset.WARM_DAYLIGHT))
        assertEquals(1, wm.addedWindows.size)

        val root = wm.addedWindows.single().view
        val label = root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_LABEL)
        val alwaysBtn = root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_ALWAYS_BTN)

        assertEquals("Phone action approval", label.text.toString())
        assertEquals(AgyntThemePreset.WARM_DAYLIGHT.colors().signalAmber.toArgb(), label.currentTextColor)
        assertEquals(View.VISIBLE, alwaysBtn.visibility)

        alwaysBtn.performClick()
        assertFalse(controller.isShowing)
        assertEquals(listOf("guard_scroll_1" to ActionGuardDecision.ALLOW_ALWAYS), resolved)
    }

    @Test
    fun overlayReturnsFalseWhenWindowAttachFails() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val wm = RecordingWindowManager(
            delegate = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager,
            failOnAddView = true,
        )
        val controller = ActionGuardOverlayController(
            context = app,
            onResolve = { _, _ -> },
            windowManager = wm,
        )
        val guard = PendingActionGuard(
            requestId = "guard_fail_1",
            toolName = "screen_tap",
            headline = "Tap on screen",
            summary = "Tap button",
            rawArgsJson = """{"node_id":"n1"}""",
            isSensitive = false,
            targetBounds = ScreenBounds(10, 10, 100, 100),
        )

        assertFalse(controller.showOrUpdate(guard, AgyntThemePreset.OBSIDIAN))
        assertFalse(controller.isShowing)
    }

    @Test
    fun inlineNotificationFallbackBuildsExpectedActionsAndResolvesBrokerWithoutForegrounding() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        app.isInteractiveChatActive = true

        // Sensitive notification hides Always action
        val sensitiveNotif = AgyntNotifications.buildOngoingNotification(
            context = app,
            title = "Agynt",
            subtitle = "Waiting for your approval",
            needsAttention = true,
            inlineGuard = InlineActionGuardPrompt(
                requestId = "req_sens",
                headline = "Tap on screen",
                summary = "Tap Send button",
                isSensitive = true,
            ),
        )
        val sensitiveTitles = sensitiveNotif.actions.map { it.title.toString() }
        assertEquals(listOf("Deny", "Allow once"), sensitiveTitles)

        // Non-sensitive notification includes Trust 24h action
        val normalNotif = AgyntNotifications.buildOngoingNotification(
            context = app,
            title = "Agynt",
            subtitle = "Waiting for your approval",
            needsAttention = true,
            inlineGuard = InlineActionGuardPrompt(
                requestId = "req_norm",
                headline = "Scroll screen",
                summary = "Direction: down",
                isSensitive = false,
            ),
        )
        val normalTitles = normalNotif.actions.map { it.title.toString() }
        assertEquals(listOf("Deny", "Trust 24h", "Allow once"), normalTitles)

        // BroadcastReceiver resolves broker directly without starting MainActivity
        val deferred = async(Dispatchers.Default) {
            app.actionGuardBroker.requestApproval(
                toolName = "screen_tap",
                headline = "Tap on screen",
                summary = "Tap Send",
                rawArgsJson = """{"node_id":"n1"}""",
                allowSavedRule = false,
            )
        }
        var guard: PendingActionGuard? = null
        repeat(40) {
            guard = app.actionGuardBroker.pendingGuard.value
            if (guard != null) return@repeat
            delay(10)
        }
        assertNotNull(guard)

        val receiver = ActionGuardNotificationReceiver()
        receiver.onReceive(
            app,
            ActionGuardNotificationReceiver.createIntent(
                context = app,
                requestId = guard!!.requestId,
                decision = ActionGuardDecision.ALLOW_ONCE,
            ),
        )
        assertEquals(ActionGuardDecision.ALLOW_ONCE, deferred.await())
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun accessibilityServiceShowsOverlayOnlyWhenBackgroundedAndHidesInForeground() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        app.isInteractiveChatActive = true
        val serviceController = Robolectric.buildService(AgyntAccessibilityService::class.java).create()
        val service = serviceController.get()
        // Invoke protected onServiceConnected
        val onConnected = AgyntAccessibilityService::class.java.getDeclaredMethod("onServiceConnected")
        onConnected.isAccessible = true
        onConnected.invoke(service)

        try {
            assertFalse(app.foregroundTracker.isInForeground.value)
            val deferred = async(Dispatchers.Default) {
                app.actionGuardBroker.requestApproval(
                    toolName = "screen_tap",
                    headline = "Tap on screen",
                    summary = "Tap Send",
                    rawArgsJson = """{"node_id":"n14"}""",
                    allowSavedRule = false,
                    targetBounds = ScreenBounds(900, 1800, 1020, 1920),
                    targetPackageName = "com.google.android.apps.messaging",
                )
            }

            // Wait for pending guard and overlay attachment
            repeat(50) {
                Robolectric.flushForegroundThreadScheduler()
                if (AgyntAccessibilityService.isOverlayShowing.value) return@repeat
                delay(10)
            }
            assertTrue(AgyntAccessibilityService.isOverlayShowing.value)

            // Bringing Agynt to foreground must hide the overlay (no duplicate over ChatConsoleScreen)
            val dummyActivity = Activity()
            app.foregroundTracker.onActivityStarted(dummyActivity)
            repeat(30) {
                Robolectric.flushForegroundThreadScheduler()
                if (!AgyntAccessibilityService.isOverlayShowing.value) return@repeat
                delay(10)
            }
            assertFalse(AgyntAccessibilityService.isOverlayShowing.value)

            // Backgrounding Agynt again re-shows the overlay for the still-pending guard
            app.foregroundTracker.onActivityStopped(dummyActivity)
            repeat(30) {
                Robolectric.flushForegroundThreadScheduler()
                if (AgyntAccessibilityService.isOverlayShowing.value) return@repeat
                delay(10)
            }
            assertTrue(AgyntAccessibilityService.isOverlayShowing.value)

            // Resolve guard and confirm overlay dismisses
            val pending = app.actionGuardBroker.pendingGuard.value!!
            app.actionGuardBroker.resolve(pending.requestId, ActionGuardDecision.DENY)
            assertEquals(ActionGuardDecision.DENY, deferred.await())
            repeat(30) {
                Robolectric.flushForegroundThreadScheduler()
                if (!AgyntAccessibilityService.isOverlayShowing.value) return@repeat
                delay(10)
            }
            assertFalse(AgyntAccessibilityService.isOverlayShowing.value)
        } finally {
            serviceController.destroy()
        }
    }

    @Test
    fun phoneToolRegistryPopulatesTargetBoundsAndPackageNameOnPendingGuard() = runBlocking {
        val backend = object : PhoneToolBackend {
            override fun deviceStatus() = ""
            override fun notesSearch(query: String) = ""
            override fun notesAppend(relativePath: String, content: String) = ""
            override fun remindersList(includeFired: Boolean) = ""
            override fun remindersCreate(title: String, notes: String, triggerAtMs: Long) = ""
            override fun shareInboxList(limit: Int) = ""
            override fun clipboardRead() = ""
            override fun clipboardWrite(text: String) = ""
            override fun calendarListEvents(daysAhead: Int) = ""
            override fun calendarCreateEvent(title: String, startMs: Long, endMs: Long, description: String) = ""
            override fun openUrl(url: String) = ""
            override fun composeEmail(to: String, subject: String, body: String) = ""
            override fun composeSms(to: String, body: String) = ""
            override fun postNotification(title: String, body: String) = ""
            override fun remoteHostsList() = ""
            override fun dispatchRemoteTask(hostId: String, workspacePath: String, prompt: String, background: Boolean) = ""
            override fun screenReadTree(maxNodes: Int) = ""
            override fun screenDescribeNode(nodeId: String): UiNodeSummary? =
                if (nodeId == "n14") {
                    UiNodeSummary(
                        nodeId = "n14",
                        className = "android.widget.Button",
                        text = "Send",
                        contentDescription = "Send message",
                        packageName = "com.google.android.apps.messaging",
                        clickable = true,
                        editable = false,
                        scrollable = false,
                        password = false,
                        bounds = "[900,1800][1020,1920]",
                    )
                } else {
                    null
                }
            override fun screenTap(nodeId: String) = "tapped:$nodeId"
            override fun screenType(nodeId: String, text: String) = "typed:$nodeId"
            override fun screenScroll(direction: ScrollDirection) = "scrolled"
            override fun appLaunch(packageName: String) = "launched:$packageName"
        }
        val broker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = broker,
        )

        val call = async(Dispatchers.Default) {
            registry.callTool(
                name = "screen_tap",
                args = buildJsonObject { put("node_id", "n14") },
            )
        }

        var pending: PendingActionGuard? = null
        repeat(40) {
            pending = broker.pendingGuard.value
            if (pending != null) return@repeat
            delay(10)
        }
        assertNotNull(pending)
        assertTrue(pending!!.isSensitive)
        assertEquals(ScreenBounds(900, 1800, 1020, 1920), pending!!.targetBounds)
        assertEquals("com.google.android.apps.messaging", pending!!.targetPackageName)

        broker.resolve(pending!!.requestId, ActionGuardDecision.ALLOW_ONCE)
        val result = call.await()
        assertFalse(result.isError)
        assertEquals("tapped:n14", result.text)
    }

    @Test
    fun accessibilityServiceAbortsTapTypeAndScrollWhenActiveWindowChanges() {
        val serviceController = Robolectric.buildService(AgyntAccessibilityService::class.java).create()
        val service = serviceController.get()

        fun makeRoot(pkg: String): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain().apply {
            packageName = pkg
            className = "android.widget.EditText"
            text = "Hello"
            isClickable = true
            isEditable = true
            isScrollable = true
            @Suppress("DEPRECATION")
            setBoundsInScreen(Rect(100, 200, 500, 300))
        }

        try {
            // 1. Read screen tree in Messaging app
            var activePkg = "com.google.android.apps.messaging"
            service.rootInActiveWindowProvider = { makeRoot(activePkg) }
            val snapshot = service.readScreenTree()
            assertEquals("com.google.android.apps.messaging", snapshot.packageName)
            assertTrue(snapshot.nodes.isNotEmpty())
            val nodeId = snapshot.nodes.first().nodeId

            // 2. If active window switches back to Agynt, tap/type/scroll all throw safe errors
            activePkg = service.packageName
            val tapSelfErr = runCatching { service.tapNode(nodeId) }.exceptionOrNull()
            assertTrue(tapSelfErr is IllegalStateException)
            assertTrue(tapSelfErr!!.message!!.contains("Agynt"))

            val typeSelfErr = runCatching { service.typeIntoNode(nodeId, "hi") }.exceptionOrNull()
            assertTrue(typeSelfErr is IllegalStateException)
            assertTrue(typeSelfErr!!.message!!.contains("Agynt"))

            val scrollSelfErr = runCatching { service.scroll(ScrollDirection.DOWN) }.exceptionOrNull()
            assertTrue(scrollSelfErr is IllegalStateException)
            assertTrue(scrollSelfErr!!.message!!.contains("Agynt"))

            // 3. If user switches to a different app, tap/type/scroll abort and ask to re-read tree
            activePkg = "com.android.launcher3"
            val tapSwitchedErr = runCatching { service.tapNode(nodeId) }.exceptionOrNull()
            assertTrue(tapSwitchedErr is IllegalStateException)
            assertTrue(tapSwitchedErr!!.message!!.contains("screen_read_tree"))

            val typeSwitchedErr = runCatching { service.typeIntoNode(nodeId, "hi") }.exceptionOrNull()
            assertTrue(typeSwitchedErr is IllegalStateException)
            assertTrue(typeSwitchedErr!!.message!!.contains("screen_read_tree"))

            val scrollSwitchedErr = runCatching { service.scroll(ScrollDirection.DOWN) }.exceptionOrNull()
            assertTrue(scrollSwitchedErr is IllegalStateException)
            assertTrue(scrollSwitchedErr!!.message!!.contains("screen_read_tree"))
        } finally {
            serviceController.destroy()
        }
    }

    @Test
    fun manifestDoesNotRequestSystemAlertWindowPermission() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val pkgInfo = app.packageManager.getPackageInfo(
            app.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertFalse(
            "SYSTEM_ALERT_WINDOW must not be requested when using TYPE_ACCESSIBILITY_OVERLAY",
            android.Manifest.permission.SYSTEM_ALERT_WINDOW in requested,
        )
    }

    @Test
    fun overlayControlsAreFocusableHaveButtonRolesAndAnnouncePane() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val wm = RecordingWindowManager(app.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
        val controller = ActionGuardOverlayController(
            context = app,
            onResolve = { _, _ -> },
            windowManager = wm,
        )
        val guard = PendingActionGuard(
            requestId = "guard_a11y_1",
            toolName = "screen_scroll",
            headline = "Scroll screen",
            summary = "Direction: down",
            rawArgsJson = """{"direction":"down"}""",
            isSensitive = false,
            targetBounds = null,
        )

        assertTrue(controller.showOrUpdate(guard, AgyntThemePreset.OBSIDIAN))
        Robolectric.flushForegroundThreadScheduler()

        val cardWindow = wm.addedWindows.single()
        assertEquals(0, cardWindow.params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        assertTrue((cardWindow.params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0)

        val root = cardWindow.view
        val card = root.findViewWithTag<View>(ActionGuardOverlayController.TAG_CARD_CONTAINER)
        val paneTitle = ViewCompat.getAccessibilityPaneTitle(card)?.toString().orEmpty()
        assertTrue("Expected pane title to include headline, got: $paneTitle", paneTitle.contains("Scroll screen"))
        assertEquals(
            View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE,
            card.accessibilityLiveRegion,
        )

        val controls = listOf(
            root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_DETAILS_BTN),
            root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_DENY_BTN),
            root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_ALWAYS_BTN),
            root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_ALLOW_ONCE_BTN),
        )
        controls.forEach { control ->
            assertTrue("Control ${control.tag} must be focusable", control.isFocusable)
            assertFalse("Control ${control.tag} must keep single-tap touch activation", control.isFocusableInTouchMode)
            val info = control.createAccessibilityNodeInfo()
            assertEquals(
                "Control ${control.tag} must expose Button role",
                Button::class.java.name,
                info.className?.toString(),
            )
            val ripple = control.background as? RippleDrawable
            assertNotNull("Control ${control.tag} should have RippleDrawable background", ripple)
            assertTrue(
                "Control ${control.tag} ripple content should include focused state outline",
                ripple!!.getDrawable(0) is StateListDrawable,
            )
        }

        val denyBtn = root.findViewWithTag<TextView>(ActionGuardOverlayController.TAG_DENY_BTN)
        assertTrue("Initial keyboard focus should land on first visible action button", denyBtn.isFocused)

        controller.dismiss()
    }

    @Test
    fun escapeAndBackKeysDismissOverlayAndDenyPendingAction() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val wm = RecordingWindowManager(app.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
        val resolved = mutableListOf<Pair<String, ActionGuardDecision>>()
        val controller = ActionGuardOverlayController(
            context = app,
            onResolve = { id, decision -> resolved.add(id to decision) },
            windowManager = wm,
        )

        val escapeGuard = PendingActionGuard(
            requestId = "guard_esc_1",
            toolName = "screen_tap",
            headline = "Tap on screen",
            summary = "Tap button",
            rawArgsJson = """{"node_id":"n1"}""",
            isSensitive = true,
        )
        assertTrue(controller.showOrUpdate(escapeGuard, AgyntThemePreset.OBSIDIAN))
        val escRoot = wm.addedWindows.single().view
        assertTrue(escRoot.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)))
        assertTrue(escRoot.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE)))
        assertFalse(controller.isShowing)
        assertTrue(wm.addedWindows.isEmpty())
        assertEquals(listOf("guard_esc_1" to ActionGuardDecision.DENY), resolved)

        val backGuard = PendingActionGuard(
            requestId = "guard_back_1",
            toolName = "screen_tap",
            headline = "Tap on screen",
            summary = "Tap button",
            rawArgsJson = """{"node_id":"n2"}""",
            isSensitive = false,
        )
        assertTrue(controller.showOrUpdate(backGuard, AgyntThemePreset.OBSIDIAN))
        val backRoot = wm.addedWindows.single().view
        assertTrue(backRoot.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertTrue(backRoot.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        assertFalse(controller.isShowing)
        assertTrue(wm.addedWindows.isEmpty())
        assertEquals(
            listOf(
                "guard_esc_1" to ActionGuardDecision.DENY,
                "guard_back_1" to ActionGuardDecision.DENY,
            ),
            resolved,
        )
    }

    @Test
    fun inlineNotificationFallbackRemainsActiveWhileOverlayIsShowing() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        app.isInteractiveChatActive = true
        val serviceController = Robolectric.buildService(AgyntAccessibilityService::class.java).create()
        val service = serviceController.get()
        val onConnected = AgyntAccessibilityService::class.java.getDeclaredMethod("onServiceConnected")
        onConnected.isAccessible = true
        onConnected.invoke(service)

        val viewModelStore = ViewModelStore()
        val vm = ViewModelProvider(
            viewModelStore,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    AgyntViewModel(app, Dispatchers.IO) as T
            },
        )[AgyntViewModel::class.java]
        assertNotNull(vm)
        Robolectric.flushForegroundThreadScheduler()
        app.isInteractiveChatActive = true

        try {
            assertFalse(app.foregroundTracker.isInForeground.value)
            val deferred = async(Dispatchers.Default) {
                app.actionGuardBroker.requestApproval(
                    toolName = "screen_tap",
                    headline = "Tap on screen",
                    summary = "Tap Send",
                    rawArgsJson = """{"node_id":"n14"}""",
                    allowSavedRule = false,
                    targetBounds = ScreenBounds(900, 1800, 1020, 1920),
                    targetPackageName = "com.google.android.apps.messaging",
                )
            }

            repeat(50) {
                Robolectric.flushForegroundThreadScheduler()
                if (AgyntAccessibilityService.isOverlayShowing.value) return@repeat
                delay(10)
            }
            assertTrue(AgyntAccessibilityService.isOverlayShowing.value)

            val pending = app.actionGuardBroker.pendingGuard.value
            assertNotNull(pending)

            var foundInlineGuardIntent = false
            repeat(50) {
                Robolectric.flushForegroundThreadScheduler()
                while (true) {
                    val started = shadowOf(app).nextStartedService ?: break
                    if (started.component?.className == AgyntSessionService::class.java.name &&
                        started.getStringExtra("guard_request_id") == pending!!.requestId
                    ) {
                        foundInlineGuardIntent = true
                    }
                }
                if (foundInlineGuardIntent) return@repeat
                delay(10)
            }
            assertTrue(
                "Expected inline notification fallback intent while overlay is showing",
                foundInlineGuardIntent,
            )

            // Resolving from notification dismisses overlay via idempotent broker resolution
            val receiver = ActionGuardNotificationReceiver()
            receiver.onReceive(
                app,
                ActionGuardNotificationReceiver.createIntent(
                    context = app,
                    requestId = pending!!.requestId,
                    decision = ActionGuardDecision.ALLOW_ONCE,
                ),
            )
            assertEquals(ActionGuardDecision.ALLOW_ONCE, deferred.await())
            repeat(30) {
                Robolectric.flushForegroundThreadScheduler()
                if (!AgyntAccessibilityService.isOverlayShowing.value) return@repeat
                delay(10)
            }
            assertFalse(AgyntAccessibilityService.isOverlayShowing.value)
        } finally {
            viewModelStore.clear()
            serviceController.destroy()
        }
    }
}
