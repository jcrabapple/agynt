package us.snakepit.agynt

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Context
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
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
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.accessibility.RecipeRecorderOverlayController
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.SemanticNodeLocator
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.accessibility.UiRecipeActionType
import us.snakepit.agynt.accessibility.UiRecipeParameter
import us.snakepit.agynt.accessibility.UiRecipeShortcutHelper
import us.snakepit.agynt.accessibility.UiRecipeStep
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.UiRecipeStore
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.mcp.UiRecipeRunResult
import us.snakepit.agynt.mcp.UiRecipeRunner
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.UiRecipeEditorScreen
import us.snakepit.agynt.ui.UiRecipesCard

@RunWith(AgyntRobolectricTestRunner::class)
@Config(sdk = [34])
class UiRecipeExtractionPollingShortcutTest {

    private lateinit var serviceController: ServiceController<AgyntAccessibilityService>
    private lateinit var service: AgyntAccessibilityService
    private val json = Json { ignoreUnknownKeys = true }

    private class RecordingWindowManager(
        private val delegate: WindowManager,
    ) : WindowManager by delegate {
        val addedViews = mutableListOf<View>()
        override fun addView(view: View?, params: ViewGroup.LayoutParams?) {
            if (view != null) addedViews.add(view)
            delegate.addView(view, params)
        }

        override fun removeView(view: View?) {
            if (view != null) addedViews.remove(view)
            delegate.removeView(view)
        }

        override fun removeViewImmediate(view: View?) {
            if (view != null) addedViews.remove(view)
            delegate.removeViewImmediate(view)
        }

        @Deprecated("Deprecated in Java")
        override fun getDefaultDisplay(): Display = delegate.defaultDisplay
    }

    private class PollingExtractionBackend(
        private val clockMs: () -> Long,
        private val recipes: MutableMap<String, UiRecipe> = linkedMapOf(),
        var activePackage: String = "com.example.wallet",
    ) : PhoneToolBackend {
        val executedActions = mutableListOf<String>()
        var nodeAvailableAtMs: MutableMap<String, Long> = mutableMapOf()
        var liveNodes: MutableMap<String, UiNodeSummary> = mutableMapOf()
        var extractedTexts: MutableMap<String, String> = mutableMapOf()
        var launchCompletesAtMs: Long = 0L
        var pendingLaunchedPackage: String? = null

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
        override fun screenReadTree(maxNodes: Int): String = ""
        override fun screenDescribeNode(nodeId: String): UiNodeSummary? = null
        override fun screenTap(nodeId: String): String = ""
        override fun screenType(nodeId: String, text: String): String = ""

        override fun appLaunch(packageName: String): String {
            executedActions.add("launch:$packageName")
            if (launchCompletesAtMs > clockMs()) {
                pendingLaunchedPackage = packageName
            } else {
                activePackage = packageName
            }
            return "Launched $packageName"
        }

        override fun screenScroll(direction: ScrollDirection): String {
            executedActions.add("scroll:${direction.name}")
            return "Scrolled ${direction.name}"
        }

        override fun getActiveWindowPackage(): String? {
            val pending = pendingLaunchedPackage
            if (pending != null && clockMs() >= launchCompletesAtMs) {
                activePackage = pending
                pendingLaunchedPackage = null
            }
            return activePackage
        }

        override fun selfPackageName(): String = "us.snakepit.agynt.debug"

        override fun screenDescribeSemanticNode(
            locator: SemanticNodeLocator,
            requireEditable: Boolean,
        ): UiNodeSummary? {
            val key = locator.viewIdResourceName.ifBlank { locator.text }
            val readyAt = nodeAvailableAtMs[key] ?: 0L
            if (clockMs() < readyAt) return null
            return liveNodes[key] ?: UiNodeSummary(
                nodeId = "live_$key",
                className = locator.className.ifBlank { "android.widget.TextView" },
                text = extractedTexts[key] ?: locator.text,
                contentDescription = locator.contentDescription,
                viewIdResourceName = locator.viewIdResourceName,
                packageName = locator.packageName.ifBlank { activePackage },
                bounds = "[100,200][400,280]",
                clickable = true,
                editable = requireEditable,
                scrollable = false,
                password = false,
            )
        }

        override fun screenTapSemanticNode(locator: SemanticNodeLocator): String {
            val key = locator.viewIdResourceName.ifBlank { locator.text }
            executedActions.add("tap:$key")
            return "Tapped $key"
        }

        override fun screenTypeSemanticNode(locator: SemanticNodeLocator, text: String): String {
            val key = locator.viewIdResourceName.ifBlank { locator.text }
            executedActions.add("type:$key=$text")
            return "Typed $text"
        }

        override fun screenExtractTextSemanticNode(locator: SemanticNodeLocator): String {
            val key = locator.viewIdResourceName.ifBlank { locator.text }
            val node = screenDescribeSemanticNode(locator, requireEditable = false)
                ?: throw IllegalStateException("No matching UI element found.")
            if (node.password) {
                throw IllegalStateException("Refused to extract text from a password field.")
            }
            executedActions.add("extract:$key")
            return extractedTexts[key] ?: node.text
        }

        override fun listUiRecipes(): List<UiRecipe> = recipes.values.toList()
        override fun getUiRecipe(idOrName: String): UiRecipe? =
            recipes[idOrName] ?: recipes.values.firstOrNull { it.name.equals(idOrName, ignoreCase = true) }
    }

    @Before
    fun setUp() {
        serviceController = Robolectric.buildService(AgyntAccessibilityService::class.java).create()
        service = serviceController.get()
        service.serviceInfo = AccessibilityServiceInfo().apply {
            eventTypes = AgyntAccessibilityService.DEFAULT_EVENT_TYPES
        }
        val onConnected = AgyntAccessibilityService::class.java.getDeclaredMethod("onServiceConnected")
        onConnected.isAccessible = true
        onConnected.invoke(service)
    }

    @After
    fun tearDown() {
        if (AgyntAccessibilityService.isRecording.value) {
            service.stopRecording(openEditorInApp = false)
        }
        AgyntAccessibilityService.consumeCompletedRecordingDraft()
        serviceController.destroy()
    }

    @Test
    fun legacyRecipeJsonWithoutNewFieldsDeserializesAndNewStepsRoundTripInSqlite() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AgyntDbHelper(context)
        val store = UiRecipeStore(db)

        // Insert a legacy row whose steps_json predates outputKey / waitTimeoutMs
        val legacyStepsJson = """
            [
              {
                "stepId": "s1",
                "action": "TAP",
                "label": "Tap Go",
                "targetPackage": "com.example.app",
                "locator": {
                  "packageName": "com.example.app",
                  "text": "Go"
                }
              }
            ]
        """.trimIndent()
        val cv = android.content.ContentValues().apply {
            put("recipe_id", "rcp_legacy")
            put("name", "Legacy Tap")
            put("target_package", "com.example.app")
            put("target_app_label", "App")
            put("steps_json", legacyStepsJson)
            put("parameters_json", "[]")
            put("created_at", "2026-12-01T00:00:00Z")
            put("updated_at", "2026-12-01T00:00:00Z")
        }
        db.writableDatabase.insert("ui_recipes", null, cv)

        val decoded = store.getRecipe("rcp_legacy")
        assertNotNull(decoded)
        assertEquals("rcp_legacy", decoded!!.recipeId)
        assertEquals(1, decoded.steps.size)
        assertNull(decoded.steps[0].outputKey)
        assertNull(decoded.steps[0].waitTimeoutMs)
        assertEquals(UiRecipeStep.IMPLICIT_WAIT_TIMEOUT_MS, decoded.steps[0].effectiveWaitTimeoutMs())

        val recipe = UiRecipe(
            recipeId = "rcp_extract_roundtrip",
            name = "Check Credit Balance",
            targetPackage = "com.example.wallet",
            targetAppLabel = "Wallet",
            steps = listOf(
                UiRecipeStep(
                    stepId = "s1",
                    action = UiRecipeActionType.WAIT_FOR_ELEMENT,
                    label = "Wait for balance",
                    targetPackage = "com.example.wallet",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.wallet",
                        viewIdResourceName = "com.example.wallet:id/balance",
                    ),
                    waitTimeoutMs = 99_999L, // should clamp to 15_000L
                ),
                UiRecipeStep(
                    stepId = "s2",
                    action = UiRecipeActionType.EXTRACT_TEXT,
                    label = "Read balance",
                    targetPackage = "com.example.wallet",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.wallet",
                        viewIdResourceName = "com.example.wallet:id/balance",
                    ),
                    outputKey = "Credit Balance!",
                ),
            ),
            parameters = emptyList(),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )
        store.upsertRecipe(recipe)
        val reloaded = store.getRecipe("rcp_extract_roundtrip")
        assertNotNull(reloaded)
        assertEquals(UiRecipeActionType.WAIT_FOR_ELEMENT, reloaded!!.steps[0].action)
        assertEquals(UiRecipeStep.MAX_EXPLICIT_WAIT_TIMEOUT_MS, reloaded.steps[0].waitTimeoutMs)
        assertEquals(UiRecipeActionType.EXTRACT_TEXT, reloaded.steps[1].action)
        assertEquals("credit_balance", reloaded.steps[1].outputKey)
        assertEquals(listOf("credit_balance"), reloaded.outputKeys())
        db.close()
    }

    @Test
    fun recorderOverlayPickValueToggleAndServiceCaptureExtractTextRefusingPassword() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val wm = RecordingWindowManager(activity.windowManager)
        var toggleCount = 0
        val overlay = RecipeRecorderOverlayController(
            context = activity,
            windowManager = wm,
            onStopClicked = {},
            onTogglePickValue = { toggleCount += 1 },
        )

        overlay.showOrUpdate(stepCount = 2, themePreset = AgyntThemePreset.OBSIDIAN, isPickValueMode = false)
        assertEquals(1, wm.addedViews.size)
        val pickBtn = wm.addedViews[0].findViewWithTag<TextView>(RecipeRecorderOverlayController.TAG_RECORDER_PICK_VALUE_BTN)
        assertNotNull(pickBtn)
        assertEquals("Pick value", pickBtn.text.toString())
        pickBtn.performClick()
        assertEquals(1, toggleCount)

        overlay.showOrUpdate(stepCount = 2, themePreset = AgyntThemePreset.OBSIDIAN, isPickValueMode = true)
        assertEquals("Tap value…", pickBtn.text.toString())
        overlay.dismiss()

        // Test service recording EXTRACT_TEXT when Pick value mode is toggled on
        val targetPkg = "com.example.wallet"
        service.startRecording()
        service.onAccessibilityEvent(
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
                packageName = targetPkg
            },
        )

        service.togglePickValueMode()
        assertTrue(AgyntAccessibilityService.isPickValueMode.value)

        // Password node click must be refused and not recorded
        val passwordNode = AccessibilityNodeInfo.obtain().apply {
            packageName = targetPkg
            viewIdResourceName = "$targetPkg:id/pin_input"
            text = "1234"
            className = "android.widget.EditText"
            isPassword = true
        }
        service.onAccessibilityEvent(
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
                packageName = targetPkg
                Shadows.shadowOf(this).setSourceNode(passwordNode)
            },
        )
        assertEquals(1, AgyntAccessibilityService.recordedStepCount.value)

        // Non-password value node click records EXTRACT_TEXT and clears pick mode
        val balanceNode = AccessibilityNodeInfo.obtain().apply {
            packageName = targetPkg
            viewIdResourceName = "$targetPkg:id/credit_balance"
            text = "$142.50"
            className = "android.widget.TextView"
            isPassword = false
        }
        service.onAccessibilityEvent(
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
                packageName = targetPkg
                Shadows.shadowOf(this).setSourceNode(balanceNode)
            },
        )
        assertFalse(AgyntAccessibilityService.isPickValueMode.value)

        val draft = service.stopRecording(openEditorInApp = false)
        assertNotNull(draft)
        assertEquals(2, draft!!.steps.size)
        val extractStep = draft.steps[1]
        assertEquals(UiRecipeActionType.EXTRACT_TEXT, extractStep.action)
        assertEquals("credit_balance", extractStep.outputKey)
    }

    @Test
    fun boundedAdaptivePollingWaitsForDelayedNodeAndReturnsExtractedValues() = runBlocking {
        var nowMs = 1_000L
        val recipe = UiRecipe(
            recipeId = "rcp_balance",
            name = "Check Points Balance",
            targetPackage = "com.example.rewards",
            targetAppLabel = "Rewards",
            steps = listOf(
                UiRecipeStep(
                    stepId = "s1",
                    action = UiRecipeActionType.APP_LAUNCH,
                    label = "Open Rewards",
                    targetPackage = "com.example.rewards",
                ),
                UiRecipeStep(
                    stepId = "s2",
                    action = UiRecipeActionType.WAIT_FOR_ELEMENT,
                    label = "Wait for points balance",
                    targetPackage = "com.example.rewards",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.rewards",
                        viewIdResourceName = "com.example.rewards:id/points_balance",
                    ),
                    waitTimeoutMs = 8_000L,
                ),
                UiRecipeStep(
                    stepId = "s3",
                    action = UiRecipeActionType.EXTRACT_TEXT,
                    label = "Extract points balance",
                    targetPackage = "com.example.rewards",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.rewards",
                        viewIdResourceName = "com.example.rewards:id/points_balance",
                    ),
                    outputKey = "credit_balance",
                ),
            ),
            parameters = emptyList(),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )

        val backend = PollingExtractionBackend(
            clockMs = { nowMs },
            recipes = linkedMapOf(recipe.recipeId to recipe),
            activePackage = "com.android.launcher",
        ).apply {
            launchCompletesAtMs = 1_400L // App foregrounds 400ms after launch
            nodeAvailableAtMs["com.example.rewards:id/points_balance"] = 2_500L // Node appears after 1500ms total delay
            extractedTexts["com.example.rewards:id/points_balance"] = "$142.50"
        }

        val broker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
            isInteractiveUiAvailable = { true },
        )
        val runner = UiRecipeRunner(
            backend = backend,
            actionGuardBroker = broker,
            clockMs = { nowMs },
            delayFn = { ms -> nowMs += ms },
        )

        // Direct run (zero LLM calls) with single upfront Action Guard batch approval
        val runDeferred = async(Dispatchers.Default) {
            runner.runRecipe(recipe = recipe, providedParams = emptyMap())
        }
        val guard = awaitPendingGuard(broker)
        assertEquals("ui_recipe_run", guard.toolName)
        assertEquals(3, guard.batchSteps.size)
        broker.resolve(guard.requestId, ActionGuardDecision.ALLOW_ONCE)

        val result = withTimeout(10_000) { runDeferred.await() }
        assertTrue("Expected recipe to succeed after adaptive polling: ${result.summaryText}", result.success)
        assertEquals(mapOf("credit_balance" to "$142.50"), result.extractedValues)
        assertTrue("Elapsed virtual time should be >= 1500ms", nowMs - 1_000L >= 1_500L)
        assertTrue("Elapsed virtual time should be bounded <= 4000ms", nowMs - 1_000L <= 4_000L)
        assertTrue(result.summaryText.contains("credit_balance: $142.50"))
    }

    @Test
    fun extractTextRefusesPasswordNodesAndRedactsSecretsInToolOutput() = runBlocking {
        var nowMs = 0L
        val secretRecipe = UiRecipe(
            recipeId = "rcp_secret",
            name = "Read Status Note",
            targetPackage = "com.example.notes",
            targetAppLabel = "Notes",
            steps = listOf(
                UiRecipeStep(
                    stepId = "s1",
                    action = UiRecipeActionType.EXTRACT_TEXT,
                    label = "Read status note",
                    targetPackage = "com.example.notes",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.notes",
                        viewIdResourceName = "com.example.notes:id/status_note",
                    ),
                    outputKey = "status_note",
                ),
            ),
            parameters = emptyList(),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )
        val passwordRecipe = secretRecipe.copy(
            recipeId = "rcp_pwd",
            name = "Read Password",
            steps = listOf(
                secretRecipe.steps[0].copy(
                    locator = SemanticNodeLocator(
                        packageName = "com.example.notes",
                        viewIdResourceName = "com.example.notes:id/pwd_field",
                    ),
                    outputKey = "pwd",
                ),
            ),
        )

        val backend = PollingExtractionBackend(
            clockMs = { nowMs },
            recipes = linkedMapOf(
                secretRecipe.recipeId to secretRecipe,
                passwordRecipe.recipeId to passwordRecipe,
            ),
            activePackage = "com.example.notes",
        ).apply {
            extractedTexts["com.example.notes:id/status_note"] = "Note sk-1234567890abcdefghijklmnop1234"
            liveNodes["com.example.notes:id/pwd_field"] = UiNodeSummary(
                nodeId = "pwd_1",
                className = "android.widget.EditText",
                text = "super-secret-password",
                contentDescription = "",
                viewIdResourceName = "com.example.notes:id/pwd_field",
                packageName = "com.example.notes",
                bounds = "[0,0][100,50]",
                clickable = true,
                editable = true,
                scrollable = false,
                password = true,
            )
        }

        val broker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
            isInteractiveUiAvailable = { true },
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = broker,
            batchStepDelayMs = 0L,
        )

        // 1. Secret redaction through ui_recipe_run tool
        val secretDeferred = async(Dispatchers.Default) {
            registry.callTool(
                "ui_recipe_run",
                buildJsonObject { put("recipe_id", "rcp_secret") },
            )
        }
        val secretGuard = awaitPendingGuard(broker)
        broker.resolve(secretGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
        val secretResult = withTimeout(10_000) { secretDeferred.await() }
        assertFalse("Expected success: ${secretResult.text}", secretResult.isError)
        assertTrue(secretResult.text.contains("status_note:"))
        assertFalse(
            "Raw OpenAI-style secret must be redacted: ${secretResult.text}",
            secretResult.text.contains("sk-1234567890abcdefghijklmnop1234"),
        )

        // 2. Password node refusal
        val pwdDeferred = async(Dispatchers.Default) {
            registry.callTool(
                "ui_recipe_run",
                buildJsonObject { put("recipe_id", "rcp_pwd") },
            )
        }
        val pwdGuard = awaitPendingGuard(broker, excludeRequestId = secretGuard.requestId)
        broker.resolve(pwdGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
        val pwdResult = withTimeout(10_000) { pwdDeferred.await() }
        assertTrue("Expected error for password node: ${pwdResult.text}", pwdResult.isError)
        assertTrue("Expected password refusal error: ${pwdResult.text}", pwdResult.text.contains("password", ignoreCase = true))
        assertFalse(pwdResult.text.contains("super-secret-password"))
    }

    @Test
    fun waitForElementTimesOutCleanlyAtBoundedCap() = runBlocking {
        var nowMs = 0L
        val recipe = UiRecipe(
            recipeId = "rcp_timeout",
            name = "Missing Element",
            targetPackage = "com.example.rewards",
            targetAppLabel = "Rewards",
            steps = listOf(
                UiRecipeStep(
                    stepId = "s1",
                    action = UiRecipeActionType.WAIT_FOR_ELEMENT,
                    label = "Wait for missing banner",
                    targetPackage = "com.example.rewards",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.rewards",
                        viewIdResourceName = "com.example.rewards:id/never_appears",
                    ),
                    waitTimeoutMs = 2_000L,
                ),
            ),
            parameters = emptyList(),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )
        val backend = PollingExtractionBackend(
            clockMs = { nowMs },
            recipes = linkedMapOf(recipe.recipeId to recipe),
            activePackage = "com.example.rewards",
        ).apply {
            nodeAvailableAtMs["com.example.rewards:id/never_appears"] = Long.MAX_VALUE
        }
        val broker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
            isInteractiveUiAvailable = { true },
        )
        val runner = UiRecipeRunner(
            backend = backend,
            actionGuardBroker = broker,
            clockMs = { nowMs },
            delayFn = { ms -> nowMs += ms },
        )

        val runDeferred = async(Dispatchers.Default) {
            runner.runRecipe(recipe = recipe)
        }
        val guard = awaitPendingGuard(broker)
        broker.resolve(guard.requestId, ActionGuardDecision.ALLOW_ONCE)

        val result = withTimeout(10_000) { runDeferred.await() }
        assertFalse(result.success)
        assertTrue("Expected timeout message: ${result.errorMessage}", result.errorMessage?.contains("Timed out") == true)
        assertTrue("Virtual clock should reach timeout (~2000ms), was $nowMs", nowMs >= 2_000L)
        assertTrue("Virtual clock should not exceed timeout cap, was $nowMs", nowMs <= 2_500L)
    }

    @Test
    fun shortcutIntentAndComposeSurfacesRenderRunPinWaitExtractAndResultActions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val recipe = UiRecipe(
            recipeId = "rcp_credit",
            name = "Check Credit Balance",
            targetPackage = "com.example.wallet",
            targetAppLabel = "Wallet",
            steps = listOf(
                UiRecipeStep(
                    stepId = "s1",
                    action = UiRecipeActionType.APP_LAUNCH,
                    label = "Open Wallet",
                    targetPackage = "com.example.wallet",
                ),
                UiRecipeStep(
                    stepId = "s2",
                    action = UiRecipeActionType.WAIT_FOR_ELEMENT,
                    label = "Wait for balance",
                    targetPackage = "com.example.wallet",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.wallet",
                        viewIdResourceName = "com.example.wallet:id/balance",
                    ),
                    waitTimeoutMs = 8_000L,
                ),
                UiRecipeStep(
                    stepId = "s3",
                    action = UiRecipeActionType.EXTRACT_TEXT,
                    label = "Extract balance",
                    targetPackage = "com.example.wallet",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.wallet",
                        viewIdResourceName = "com.example.wallet:id/balance",
                    ),
                    outputKey = "credit_balance",
                ),
            ),
            parameters = listOf(
                UiRecipeParameter(name = "account_name", defaultValue = ""),
            ),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )

        val launchIntent = UiRecipeShortcutHelper.buildLaunchIntent(context, recipe.recipeId)
        assertEquals(UiRecipeShortcutHelper.ACTION_RUN_UI_RECIPE, launchIntent.action)
        assertEquals(recipe.recipeId, launchIntent.getStringExtra(UiRecipeShortcutHelper.EXTRA_RECIPE_ID))
        assertEquals(RecipeShortcutActivity::class.java.name, launchIntent.component?.className)

        // Editor screen shows Run now, Pin to Home Screen, Wait up to 8s, Output: credit_balance
        val editorActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        editorActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                UiRecipeEditorScreen(
                    recipe = recipe,
                    onBack = {},
                    onSave = {},
                    onDiscard = {},
                    onRecordAgain = {},
                    onRunNow = {},
                    onPinToHomeScreen = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()
        val editorTexts = collectSemanticsStrings(editorActivity)
        assertTrue(editorTexts.any { it.contains("Run now") })
        assertTrue(editorTexts.any { it.contains("Pin to Home Screen") })
        assertTrue(editorTexts.any { it.contains("Wait up to 8s") })
        assertTrue(editorTexts.any { it.contains("Output: credit_balance") })

        // Card shows Run / Pin content descriptions and Output chip
        val cardActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        cardActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                UiRecipesCard(
                    recipes = listOf(recipe),
                    accessibilityReady = true,
                    isRecording = false,
                    recordedStepCount = 0,
                    onStartRecording = {},
                    onStopRecording = {},
                    onEditRecipe = {},
                    onDeleteRecipe = {},
                    onRunRecipe = {},
                    onPinRecipe = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()
        val cardTexts = collectSemanticsStrings(cardActivity)
        assertTrue(cardTexts.any { it.contains("Run Check Credit Balance") })
        assertTrue(cardTexts.any { it.contains("Pin Check Credit Balance to Home Screen") })
        assertTrue(cardTexts.any { it.contains("Output: credit_balance") })

        // Result sheet shows extracted values, Copy, and Send to Chat
        val resultActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        resultActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                RecipeRunResultSheetContent(
                    recipe = recipe,
                    result = UiRecipeRunResult(
                        success = true,
                        summaryText = "Completed",
                        extractedValues = mapOf("credit_balance" to "$142.50"),
                    ),
                    copied = false,
                    onCopy = {},
                    onSendToChat = {},
                    onDone = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()
        val resultTexts = collectSemanticsStrings(resultActivity)
        assertTrue(resultTexts.any { it.contains("Check Credit Balance") })
        assertTrue(resultTexts.any { it.contains("credit_balance") })
        assertTrue(resultTexts.any { it.contains("$142.50") })
        assertTrue(resultTexts.any { it.contains("Copy") })
        assertTrue(resultTexts.any { it.contains("Send to Chat") })

        // Parameter prompt sheet shows parameter name and Run now CTA
        val paramActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        paramActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                RecipeParameterPromptSheetContent(
                    recipe = recipe,
                    missingParameters = recipe.parameters,
                    onCancel = {},
                    onRun = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()
        val paramTexts = collectSemanticsStrings(paramActivity)
        assertTrue(paramTexts.any { it.contains("account_name") })
        assertTrue(paramTexts.any { it.contains("Run now") })
    }

    private suspend fun awaitPendingGuard(
        broker: ActionGuardBroker,
        excludeRequestId: String? = null,
    ): PendingActionGuard {
        repeat(100) {
            val current = broker.pendingGuard.value
            if (current != null && current.requestId != excludeRequestId) {
                return current
            }
            delay(10)
        }
        error("Timed out waiting for ActionGuardBroker pendingGuard")
    }

    private fun collectSemanticsStrings(activity: ComponentActivity): List<String> {
        val result = mutableListOf<String>()
        fun traverseView(view: View) {
            if (view is RootForTest) {
                val nodes = view.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
                nodes.forEach { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.forEach { annotated ->
                        result.add(annotated.text)
                    }
                    node.config.getOrNull(SemanticsProperties.EditableText)?.let { annotated ->
                        result.add(annotated.text)
                    }
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { desc ->
                        result.add(desc)
                    }
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    traverseView(view.getChildAt(i))
                }
            }
        }
        traverseView(activity.window.decorView)
        return result
    }
}
