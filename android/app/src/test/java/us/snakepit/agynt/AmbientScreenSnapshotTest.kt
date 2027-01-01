package us.snakepit.agynt

import android.app.Application
import android.content.Context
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
import us.snakepit.agynt.accessibility.AmbientCaptureDisposition
import us.snakepit.agynt.accessibility.AmbientScreenContextFormatter
import us.snakepit.agynt.accessibility.AmbientScreenSnapshotPolicy
import us.snakepit.agynt.accessibility.PriorScreenSnapshot
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.VoiceModeCallPanel
import us.snakepit.agynt.voice.AndroidVoiceEngine
import us.snakepit.agynt.voice.VoiceModePhase
import us.snakepit.agynt.voice.VoiceModeUiState
import us.snakepit.agynt.voice.VoiceSessionScope

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class AmbientScreenSnapshotTest {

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
        children.forEach { child ->
            shadowRoot.addChild(child)
        }
        return root
    }

    private fun makeTextNode(
        pkg: String,
        text: String,
        isPassword: Boolean = false,
        bounds: Rect = Rect(20, 100, 900, 220),
    ): AccessibilityNodeInfo {
        val node = AccessibilityNodeInfo.obtain()
        node.packageName = pkg
        node.className = if (isPassword) "android.widget.EditText" else "android.widget.TextView"
        node.text = text
        node.isPassword = isPassword
        node.setBoundsInScreen(bounds)
        return node
    }

    private fun makeWindowEvent(eventType: Int, pkg: String): AccessibilityEvent {
        val event = AccessibilityEvent.obtain(eventType)
        event.packageName = pkg
        return event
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
    fun policyClassifiesAllowedTransientAndDeniedPackages() {
        val selfPkg = "us.snakepit.agynt"
        val launchers = setOf("com.custom.home.launcher")
        val userExcluded = setOf("com.example.privateapp")

        // Allowed apps (including Gmail for confirmation email scenario)
        assertEquals(
            AmbientCaptureDisposition.CAPTURE,
            AmbientScreenSnapshotPolicy.evaluate("com.google.android.gm", selfPkg, launchers, userExcluded),
        )
        assertEquals(
            AmbientCaptureDisposition.CAPTURE,
            AmbientScreenSnapshotPolicy.evaluate("com.android.chrome", selfPkg, launchers, userExcluded),
        )

        // Transient system surfaces: keep existing snapshot
        assertEquals(
            AmbientCaptureDisposition.IGNORE_TRANSIENT,
            AmbientScreenSnapshotPolicy.evaluate("com.android.systemui", selfPkg, launchers, userExcluded),
        )
        assertEquals(
            AmbientCaptureDisposition.IGNORE_TRANSIENT,
            AmbientScreenSnapshotPolicy.evaluate("com.google.android.apps.nexuslauncher", selfPkg, launchers, userExcluded),
        )
        assertEquals(
            AmbientCaptureDisposition.IGNORE_TRANSIENT,
            AmbientScreenSnapshotPolicy.evaluate("com.custom.home.launcher", selfPkg, launchers, userExcluded),
        )
        assertEquals(
            AmbientCaptureDisposition.IGNORE_TRANSIENT,
            AmbientScreenSnapshotPolicy.evaluate(selfPkg, selfPkg, launchers, userExcluded),
        )

        // Denied apps: banking, financial, password managers, user-excluded
        listOf(
            "com.chase.sig.android",
            "com.google.android.apps.walletnfcrel",
            "com.venmo",
            "com.paypal.android.p2pmobile",
            "com.example.mybank",
            "com.agilebits.onepassword",
            "com.x8bit.bitwarden",
            "com.lastpass.lpandroid",
            "keepass2android.keepass2android",
            "proton.android.pass",
            "com.example.privateapp",
        ).forEach { deniedPkg ->
            assertEquals(
                "Expected DENY_AND_CLEAR for $deniedPkg",
                AmbientCaptureDisposition.DENY_AND_CLEAR,
                AmbientScreenSnapshotPolicy.evaluate(deniedPkg, selfPkg, launchers, userExcluded),
            )
        }
    }

    @Test
    fun serviceCapturesRedactedSnapshotAndSurvivesSystemUiAndLauncher() {
        val service = startAccessibilityService()
        var nowMs = 10_000L
        service.clockMs = { nowMs }
        service.appLabelResolver = { pkg -> if (pkg == "com.google.android.gm") "Gmail" else pkg }
        service.ambientCaptureConfigProvider = { AmbientCaptureConfig(enabled = true) }

        service.rootInActiveWindowProvider = {
            makeRootWithNodes(
                "com.google.android.gm",
                makeTextNode("com.google.android.gm", "Flight UA 422 departs 08:30 AM"),
                makeTextNode("com.google.android.gm", "SuperSecretPass123!", isPassword = true),
                makeTextNode("com.google.android.gm", "Token: ghp_abcdefghijklmnopqrstuvwxyz1234567890"),
            )
        }

        // User views Gmail
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.gm"))

        // User pulls down Quick Settings (System UI) and switches to Agynt
        nowMs += 3_000L
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.android.systemui"))
        nowMs += 1_000L
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, service.packageName))

        val snapshot = service.consumeFreshPriorScreenSnapshot()
        assertNotNull("Expected Gmail snapshot to survive System UI and Agynt focus", snapshot)
        assertEquals("com.google.android.gm", snapshot!!.packageName)
        assertEquals("Gmail", snapshot.appLabel)
        assertEquals(4L, snapshot.ageSeconds(nowMs))
        assertTrue(snapshot.formattedTree.contains("Flight UA 422 departs 08:30 AM"))
        assertTrue(snapshot.formattedTree.contains("[PASSWORD]"))
        assertFalse("Raw password must never appear in snapshot", snapshot.formattedTree.contains("SuperSecretPass123!"))
        assertFalse("Raw GitHub token must be redacted", snapshot.formattedTree.contains("ghp_abcdefghijklmnopqrstuvwxyz1234567890"))

        // Consumption is single-use
        assertNull("Snapshot must be cleared after consumption", service.consumeFreshPriorScreenSnapshot())
    }

    @Test
    fun serviceClearsPriorSnapshotWhenEnteringDeniedBankingOrPasswordApp() {
        val service = startAccessibilityService()
        var nowMs = 20_000L
        service.clockMs = { nowMs }
        service.appLabelResolver = { "Gmail" }
        service.ambientCaptureConfigProvider = { AmbientCaptureConfig(enabled = true) }

        service.rootInActiveWindowProvider = {
            makeRootWithNodes(
                "com.google.android.gm",
                makeTextNode("com.google.android.gm", "Flight confirmation"),
            )
        }
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.gm"))
        assertNotNull(service.peekFreshPriorScreenSnapshot())

        // User opens Chase banking app -> must clear Gmail snapshot and not capture Chase
        nowMs += 2_000L
        service.rootInActiveWindowProvider = {
            makeRootWithNodes(
                "com.chase.sig.android",
                makeTextNode("com.chase.sig.android", "Checking balance $12,345"),
            )
        }
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.chase.sig.android"))

        assertNull("Switching to a banking app must clear prior snapshot", service.consumeFreshPriorScreenSnapshot())
    }

    @Test
    fun serviceExpiresSnapshotAfter30SecondsAndRespectsDisableToggle() {
        val service = startAccessibilityService()
        var nowMs = 50_000L
        var enabled = true
        service.clockMs = { nowMs }
        service.appLabelResolver = { "Gmail" }
        service.ambientCaptureConfigProvider = { AmbientCaptureConfig(enabled = enabled) }

        service.rootInActiveWindowProvider = {
            makeRootWithNodes(
                "com.google.android.gm",
                makeTextNode("com.google.android.gm", "Confirmation"),
            )
        }
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.gm"))
        assertNotNull(service.peekFreshPriorScreenSnapshot())

        // Advance past 30s TTL -> stale snapshot is rejected
        nowMs += 31_000L
        assertNull("Snapshot older than 30s must expire", service.consumeFreshPriorScreenSnapshot())

        // Re-capture while enabled, then disable setting -> returns null
        service.onAccessibilityEvent(makeWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.gm"))
        assertNotNull(service.peekFreshPriorScreenSnapshot())
        enabled = false
        assertNull("Disabled ambient capture must not return snapshots", service.consumeFreshPriorScreenSnapshot())
    }

    @Test
    fun voiceEngineAttachDismissAndConsumeLifecycle() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val engine = AndroidVoiceEngine(
            context = ctx,
            onVoiceModeUtterance = {},
            onVoiceRecoveryError = {},
        )
        var nowMs = 100_000L
        engine.elapsedRealtimeProvider = { nowMs }

        val snap = PriorScreenSnapshot(
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            formattedTree = "window_package: com.google.android.gm\n[n1] TextView \"Flight UA 422\"",
            nodeCount = 1,
            capturedAtElapsedMs = 96_000L,
        )

        engine.setAttachedPriorScreen(snap)
        assertEquals(snap, engine.state.value.attachedPriorScreen)
        assertEquals(4L, engine.state.value.attachedPriorScreenAgeSeconds)

        // Dismissing clears state and prevents consumption
        engine.setAttachedPriorScreen(null)
        assertNull(engine.state.value.attachedPriorScreen)
        assertNull(engine.consumeAttachedPriorScreenIfFresh())

        // Re-attach and consume on first turn
        engine.setAttachedPriorScreen(snap)
        val consumed = engine.consumeAttachedPriorScreenIfFresh()
        assertEquals(snap, consumed)
        assertNull("Consumed snapshot must be cleared from voice UI state", engine.state.value.attachedPriorScreen)

        // Formatted wire prompt includes redacted snapshot + user utterance
        val wirePrompt = AmbientScreenContextFormatter.prependToPrompt("Add this flight to my calendar", consumed!!)
        assertTrue(wirePrompt.contains("[Prior Screen Context (read-only, passwords & secrets redacted)]"))
        assertTrue(wirePrompt.contains("App: Gmail (com.google.android.gm)"))
        assertTrue(wirePrompt.contains("Flight UA 422"))
        assertTrue(wirePrompt.endsWith("Add this flight to my calendar"))

        engine.release()
    }

    @Test
    fun preferencesPersistAmbientCaptureToggleAndExcludedPackages() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val prefs = AgyntPreferences(ctx)
        assertTrue(prefs.ambientScreenCaptureEnabled.value)

        prefs.setAmbientScreenCaptureEnabled(false)
        assertFalse(prefs.ambientScreenCaptureEnabled.value)
        prefs.setAmbientScreenCaptureEnabled(true)
        assertTrue(prefs.ambientScreenCaptureEnabled.value)

        assertFalse("Invalid package should be rejected", prefs.addAmbientExcludedPackage("not a package"))
        assertTrue(prefs.addAmbientExcludedPackage("  Com.Example.SecretApp "))
        assertTrue("com.example.secretapp" in prefs.ambientExcludedPackages.value)

        prefs.removeAmbientExcludedPackage("com.example.secretapp")
        assertFalse("com.example.secretapp" in prefs.ambientExcludedPackages.value)
    }

    @Test
    fun voiceModeCallPanelDisplaysRemovableChipAndInvokesDismiss() {
        var dismissed = false
        val snap = PriorScreenSnapshot(
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            formattedTree = "window_package: com.google.android.gm\n[n1] TextView \"Flight UA 422\"",
            nodeCount = 1,
            capturedAtElapsedMs = 1_000L,
        )
        val voiceState = VoiceModeUiState(
            isActive = true,
            phase = VoiceModePhase.LISTENING,
            elapsedSeconds = 4L,
            partialTranscript = "Add this flight to my calendar for tomorrow morning",
            sessionScope = VoiceSessionScope.LOCAL_ISOLATED,
            sessionScopeLabel = "Local Voice · Isolated",
            attachedPriorScreen = snap,
            attachedPriorScreenAgeSeconds = 4L,
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    VoiceModeCallPanel(
                        voiceState = voiceState,
                        onToggleMicMuted = {},
                        onToggleAgentMuted = {},
                        onCycleSpeed = {},
                        onOpenVoicePicker = {},
                        onToggleMinimized = {},
                        onInterruptSpeaking = {},
                        onDismissPriorScreenContext = { dismissed = true },
                        onEndCall = {},
                    )
                }
            }
            ShadowLooper.idleMainLooper()

            val nodes = collectSemanticsNodes(activity)
            val allTexts = nodes.flatMap { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
            }
            val allTags = nodes.mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

            assertTrue("Expected prior screen context chip tag", "prior_screen_context_chip" in allTags)
            assertTrue("Expected 'Gmail · 4s ago' in chip, got: $allTexts", allTexts.contains("Gmail · 4s ago"))
            assertTrue("Expected 'Inspect' trigger in chip", allTexts.contains("Inspect"))
            assertTrue("Expected 'Local Voice · Isolated' badge", allTexts.contains("Local Voice · Isolated"))
            assertTrue(
                "Expected redaction helper text",
                allTexts.contains("Passwords redacted · Say 'bye' to end"),
            )

            val dismissNode = nodes.firstOrNull {
                it.config.getOrNull(SemanticsProperties.TestTag) == "prior_screen_context_dismiss"
            }
            assertNotNull("Expected dismiss control node", dismissNode)
            val onClick = dismissNode!!.config.getOrNull(SemanticsActions.OnClick)?.action
            assertNotNull("Expected clickable action on dismiss control", onClick)
            onClick!!.invoke()
            assertTrue("Tapping dismiss control must invoke callback", dismissed)
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }
}
