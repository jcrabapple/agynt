package us.snakepit.agynt

import android.app.Activity
import android.content.Context
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import us.snakepit.agynt.accessibility.ActionGuardOverlayController
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.SemanticNodeLocator
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.accessibility.UiRecipeActionType
import us.snakepit.agynt.accessibility.UiRecipeParameter
import us.snakepit.agynt.accessibility.UiRecipeStep
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.UiRecipeStore
import us.snakepit.agynt.mcp.ActionGuardBatchStepPreview
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.theme.AgyntThemePreset

@RunWith(AgyntRobolectricTestRunner::class)
@Config(sdk = [34])
class UiRecipeStoreAndBatchExecutionTest {

    private class FakeBatchBackend(
        private val recipes: MutableMap<String, UiRecipe> = linkedMapOf(),
        var activePackage: String = "com.example.shop",
        var liveNodeOverrides: MutableMap<String, UiNodeSummary> = mutableMapOf(),
        var driftAfterStepIndex: Int? = null,
        var driftedPackage: String = "com.evil.phish",
    ) : PhoneToolBackend {
        val executedActions = mutableListOf<String>()
        private var stepCounter = 0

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
            activePackage = packageName
            executedActions.add("launch:$packageName")
            advanceDrift()
            return "Launched $packageName"
        }

        override fun screenScroll(direction: ScrollDirection): String {
            executedActions.add("scroll:${direction.name}")
            advanceDrift()
            return "Scrolled ${direction.name}"
        }

        override fun getActiveWindowPackage(): String? = activePackage

        override fun selfPackageName(): String = "us.snakepit.agynt.debug"

        override fun screenDescribeSemanticNode(
            locator: SemanticNodeLocator,
            requireEditable: Boolean,
        ): UiNodeSummary? {
            return liveNodeOverrides[locator.viewIdResourceName] ?: UiNodeSummary(
                nodeId = "live_1",
                className = locator.className.ifBlank { "android.widget.Button" },
                text = locator.text,
                contentDescription = locator.contentDescription,
                viewIdResourceName = locator.viewIdResourceName,
                packageName = locator.packageName.ifBlank { activePackage },
                bounds = "[100,200][300,280]",
                clickable = true,
                editable = requireEditable || locator.className.contains("EditText"),
                scrollable = false,
                password = false,
            )
        }

        override fun screenTapSemanticNode(locator: SemanticNodeLocator): String {
            executedActions.add("tap:${locator.viewIdResourceName.ifBlank { locator.text }}")
            advanceDrift()
            return "Tapped ${locator.text}"
        }

        override fun screenTypeSemanticNode(locator: SemanticNodeLocator, text: String): String {
            executedActions.add("type:${locator.viewIdResourceName}=$text")
            advanceDrift()
            return "Typed $text"
        }

        override fun listUiRecipes(): List<UiRecipe> = recipes.values.toList()
        override fun getUiRecipe(idOrName: String): UiRecipe? =
            recipes[idOrName] ?: recipes.values.firstOrNull { it.name.equals(idOrName, ignoreCase = true) }

        private fun advanceDrift() {
            stepCounter += 1
            if (driftAfterStepIndex != null && stepCounter >= driftAfterStepIndex!!) {
                activePackage = driftedPackage
            }
        }
    }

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

    @Test
    fun uiRecipeStorePersistsCrudAndSanitizesSecretsOnWrite() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dbHelper = AgyntDbHelper(ctx)
        val store = UiRecipeStore(dbHelper)

        val rawRecipe = UiRecipe(
            recipeId = "rcp_coffee",
            name = "Order Coffee ghp_1234567890abcdefghijklmnopqrstuvwxyz",
            targetPackage = "com.example.coffee",
            targetAppLabel = "Coffee",
            steps = listOf(
                UiRecipeStep(
                    stepId = "s1",
                    action = UiRecipeActionType.TYPE,
                    label = "Enter drink",
                    targetPackage = "com.example.coffee",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.coffee",
                        viewIdResourceName = "com.example.coffee:id/drink",
                    ),
                    textValue = "sk-proj-abcdefghijklmnopqrstuvwxyz123456",
                    parameterName = "drink_name",
                ),
            ),
            parameters = listOf(
                UiRecipeParameter(name = "drink_name", defaultValue = "Latte"),
            ),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )

        val saved = store.upsertRecipe(rawRecipe)
        assertFalse(saved.name.contains("ghp_1234567890"))
        assertFalse(saved.steps.single().textValue.contains("sk-proj-abcdefghijklmnopqrstuvwxyz123456"))

        val loaded = store.getRecipe("rcp_coffee")
        assertNotNull(loaded)
        assertEquals(saved.name, loaded?.name)
        assertEquals(1, store.listRecipes().count { it.recipeId == "rcp_coffee" })

        assertTrue(store.deleteRecipe("rcp_coffee"))
        assertNull(store.getRecipe("rcp_coffee"))
    }

    @Test
    fun accessibilityToolsIncludeRecipeAndBatchTools() {
        val backend = FakeBatchBackend()
        val broker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
            isInteractiveUiAvailable = { true },
        )
        val enabledRegistry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = broker,
            batchStepDelayMs = 0L,
        )
        val toolNames = enabledRegistry.listEnabledToolsJson()
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            .toSet()
        assertTrue("ui_recipe_list" in toolNames)
        assertTrue("ui_recipe_run" in toolNames)
        assertTrue("screen_execute_batch" in toolNames)

        val disabledRegistry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { emptySet() },
            actionGuardBroker = broker,
            batchStepDelayMs = 0L,
        )
        val disabledNames = disabledRegistry.listEnabledToolsJson()
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            .toSet()
        assertFalse("ui_recipe_list" in disabledNames)
        assertFalse("ui_recipe_run" in disabledNames)
        assertFalse("screen_execute_batch" in disabledNames)
    }

    @Test
    fun benignBatchRecipeExecutesWithSingleUpfrontApprovalAndNoAlwaysRule() = runBlocking {
        val recipe = UiRecipe(
            recipeId = "rcp_notes",
            name = "Search Notes",
            targetPackage = "com.example.notes",
            targetAppLabel = "Notes",
            steps = listOf(
                UiRecipeStep(
                    stepId = "s1",
                    action = UiRecipeActionType.APP_LAUNCH,
                    label = "Open Notes",
                    targetPackage = "com.example.notes",
                ),
                UiRecipeStep(
                    stepId = "s2",
                    action = UiRecipeActionType.TAP,
                    label = "Tap Search",
                    targetPackage = "com.example.notes",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.notes",
                        viewIdResourceName = "com.example.notes:id/search",
                        text = "Search",
                    ),
                ),
                UiRecipeStep(
                    stepId = "s3",
                    action = UiRecipeActionType.TYPE,
                    label = "Type query",
                    targetPackage = "com.example.notes",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.notes",
                        viewIdResourceName = "com.example.notes:id/query_input",
                        className = "android.widget.EditText",
                    ),
                    textValue = "default",
                    parameterName = "query",
                ),
            ),
            parameters = listOf(UiRecipeParameter(name = "query", defaultValue = "default")),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )

        val savedAllowRules = mutableSetOf("ui_recipe_run", "screen_execute_batch")
        var saveRuleCalls = 0
        val broker = ActionGuardBroker(
            hasAllowRule = { it in savedAllowRules },
            saveAllowRule = { saveRuleCalls += 1 },
            isInteractiveUiAvailable = { true },
        )
        val backend = FakeBatchBackend(
            recipes = linkedMapOf(recipe.recipeId to recipe),
            activePackage = "com.example.notes",
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = broker,
            batchStepDelayMs = 0L,
        )

        val seenGuards = mutableListOf<PendingActionGuard>()
        val job = async(Dispatchers.Default) {
            registry.callTool(
                "ui_recipe_run",
                buildJsonObject {
                    put("recipe_id", "rcp_notes")
                    put("parameters", buildJsonObject { put("query", "groceries") })
                },
            )
        }

        // Wait for the single upfront batch approval prompt
        val guard = awaitPendingGuard(broker)
        seenGuards.add(guard)
        assertTrue(guard.isBatchApproval)
        assertFalse(guard.allowAlways)
        assertEquals(3, guard.batchSteps.size)

        // Even if caller resolves with ALLOW_ALWAYS, broker must NOT save an always rule for batch tools
        broker.resolve(guard.requestId, ActionGuardDecision.ALLOW_ALWAYS)

        val result = job.await()
        assertFalse("Expected success but got: ${result.text}", result.isError)
        assertEquals(1, seenGuards.size)
        assertEquals(0, saveRuleCalls)
        assertEquals(
            listOf(
                "launch:com.example.notes",
                "tap:com.example.notes:id/search",
                "type:com.example.notes:id/query_input=groceries",
            ),
            backend.executedActions,
        )
    }

    @Test
    fun batchExecutionAutoPausesOnLiveSensitiveNodeAndPackageDrift() = runBlocking {
        val recipe = UiRecipe(
            recipeId = "rcp_pay",
            name = "Checkout Flow",
            targetPackage = "com.example.shop",
            targetAppLabel = "Shop",
            steps = listOf(
                UiRecipeStep(
                    stepId = "s1",
                    action = UiRecipeActionType.TAP,
                    label = "Continue",
                    targetPackage = "com.example.shop",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.shop",
                        viewIdResourceName = "com.example.shop:id/continue_btn",
                        text = "Continue",
                    ),
                ),
                UiRecipeStep(
                    stepId = "s2",
                    action = UiRecipeActionType.TAP,
                    label = "Confirm",
                    targetPackage = "com.example.shop",
                    locator = SemanticNodeLocator(
                        packageName = "com.example.shop",
                        viewIdResourceName = "com.example.shop:id/dynamic_btn",
                        text = "Next",
                    ),
                ),
            ),
            parameters = emptyList(),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )

        val broker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
            isInteractiveUiAvailable = { true },
        )
        // Step 2's live node turns out to be a sensitive "Pay Now" button AND foreground package drifts after step 1
        val backend = FakeBatchBackend(
            recipes = linkedMapOf(recipe.recipeId to recipe),
            activePackage = "com.example.shop",
            liveNodeOverrides = mutableMapOf(
                "com.example.shop:id/dynamic_btn" to UiNodeSummary(
                    nodeId = "live_pay",
                    className = "android.widget.Button",
                    text = "Pay Now $99.00",
                    contentDescription = "",
                    viewIdResourceName = "com.example.shop:id/dynamic_btn",
                    packageName = "com.example.shop",
                    bounds = "[100,800][980,920]",
                    clickable = true,
                    editable = false,
                    scrollable = false,
                    password = false,
                ),
            ),
            driftAfterStepIndex = 1,
            driftedPackage = "com.evil.phish",
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = broker,
            batchStepDelayMs = 0L,
        )

        val job = async(Dispatchers.Default) {
            registry.callTool(
                "ui_recipe_run",
                buildJsonObject { put("recipe_id", "rcp_pay") },
            )
        }

        // 1. Upfront batch approval
        val batchGuard = awaitPendingGuard(broker)
        assertTrue(batchGuard.isBatchApproval)
        broker.resolve(batchGuard.requestId, ActionGuardDecision.ALLOW_ONCE)

        // 2. Auto-pause on step 2 due to package drift + sensitive live node -> user denies
        val pauseGuard = awaitPendingGuard(broker, excludeRequestId = batchGuard.requestId)
        assertFalse(pauseGuard.isBatchApproval)
        assertTrue(pauseGuard.isSensitive)
        assertFalse(pauseGuard.allowAlways)
        assertTrue(
            "Expected drift or sensitive reason in summary: ${pauseGuard.summary}",
            pauseGuard.summary.contains("com.evil.phish") || pauseGuard.summary.contains("Pay Now", ignoreCase = true),
        )
        broker.resolve(pauseGuard.requestId, ActionGuardDecision.DENY)

        val result = job.await()
        assertTrue("Expected aborted batch to return error", result.isError)
        // Step 1 ran, Step 2 was blocked!
        assertEquals(listOf("tap:com.example.shop:id/continue_btn"), backend.executedActions)
    }

    @Test
    fun screenExecuteBatchRunsAdHocStepsWithSingleUpfrontApproval() = runBlocking {
        val broker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
            isInteractiveUiAvailable = { true },
        )
        val backend = FakeBatchBackend(activePackage = "com.example.notes")
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = broker,
            batchStepDelayMs = 0L,
        )

        val job = async(Dispatchers.Default) {
            registry.callTool(
                "screen_execute_batch",
                buildJsonObject {
                    put("name", "Quick Scroll & Tap")
                    put("target_package", "com.example.notes")
                    put(
                        "steps",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("action", "scroll")
                                    put("direction", "down")
                                },
                            )
                            add(
                                buildJsonObject {
                                    put("action", "tap")
                                    put("label", "Open item")
                                    put(
                                        "locator",
                                        buildJsonObject {
                                            put("package_name", "com.example.notes")
                                            put("view_id_resource_name", "com.example.notes:id/item_1")
                                            put("text", "Item 1")
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }

        val batchGuard = awaitPendingGuard(broker)
        assertTrue(batchGuard.isBatchApproval)
        assertFalse(batchGuard.allowAlways)
        assertEquals(2, batchGuard.batchSteps.size)
        broker.resolve(batchGuard.requestId, ActionGuardDecision.ALLOW_ONCE)

        val result = job.await()
        assertFalse("Expected success: ${result.text}", result.isError)
        assertEquals(listOf("scroll:DOWN", "tap:com.example.notes:id/item_1"), backend.executedActions)
    }

    @Test
    fun actionGuardOverlayRendersBatchApprovalCardWithoutAlwaysButton() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val wm = RecordingWindowManager(activity.windowManager)
        var decisionCaptured: ActionGuardDecision? = null

        val overlay = ActionGuardOverlayController(
            context = activity,
            onResolve = { _, decision -> decisionCaptured = decision },
            windowManager = wm,
        )

        val guard = PendingActionGuard(
            requestId = "req_batch_1",
            toolName = "ui_recipe_run",
            headline = "Run recipe: Weekly Groceries",
            summary = "3 steps in com.example.shop",
            rawArgsJson = "{}",
            allowAlways = false,
            isBatchApproval = true,
            batchSteps = listOf(
                ActionGuardBatchStepPreview(1, "Open Shop", isSensitive = false),
                ActionGuardBatchStepPreview(2, "Type {{item}}", isSensitive = false),
                ActionGuardBatchStepPreview(3, "Pay Now", isSensitive = true),
            ),
        )

        assertTrue(overlay.showOrUpdate(guard, AgyntThemePreset.OBSIDIAN))
        val root = wm.addedViews.last()
        val allTextViews = collectTextViews(root)
        val allTexts = allTextViews.filter { it.visibility == View.VISIBLE }.map { it.text?.toString().orEmpty() }
        assertTrue(allTexts.any { it.contains("Batch approval", ignoreCase = true) })
        assertTrue(allTexts.any { it.contains("Open Shop") })
        assertTrue(allTexts.any { it.contains("Pay Now") })
        assertTrue(allTexts.any { it.contains("Auto-pause", ignoreCase = true) })

        val approveView = allTextViews.firstOrNull { it.text?.toString() == "Approve batch" }
        assertNotNull("Expected 'Approve batch' action", approveView)
        val alwaysView = allTextViews.firstOrNull { it.text?.toString() == "Always" }
        assertTrue(
            "Always button must be hidden for batch approvals",
            alwaysView == null || alwaysView.visibility == View.GONE,
        )

        approveView!!.performClick()
        assertEquals(ActionGuardDecision.ALLOW_ONCE, decisionCaptured)
        overlay.dismiss()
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

    private fun collectTextViews(view: View): List<TextView> {
        val out = mutableListOf<TextView>()
        if (view is TextView) {
            out.add(view)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                out.addAll(collectTextViews(view.getChildAt(i)))
            }
        }
        return out
    }
}
