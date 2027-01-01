package us.snakepit.agynt

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.graphics.Rect
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.accessibility.RecipeRecorderOverlayController
import us.snakepit.agynt.accessibility.RelativeBounds
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.SemanticNodeLocator
import us.snakepit.agynt.accessibility.SemanticNodeMatcher
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.accessibility.UiRecipeActionType
import us.snakepit.agynt.accessibility.UiRecipeSanitizer
import us.snakepit.agynt.accessibility.UiRecipeStep
import us.snakepit.agynt.theme.AgyntThemePreset

@RunWith(AgyntRobolectricTestRunner::class)
@Config(sdk = [34])
class UiRecipeRecorderAndLocatorTest {

    private lateinit var controller: ServiceController<AgyntAccessibilityService>
    private lateinit var service: AgyntAccessibilityService

    private class RecordingWindowManager(
        private val delegate: WindowManager,
    ) : WindowManager by delegate {
        data class AddedWindow(val view: View, val params: WindowManager.LayoutParams)

        val addedWindows = mutableListOf<AddedWindow>()
        val removedViews = mutableListOf<View>()

        override fun addView(view: View?, params: ViewGroup.LayoutParams?) {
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

    @Before
    fun setUp() {
        controller = Robolectric.buildService(AgyntAccessibilityService::class.java).create()
        service = controller.get()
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
        controller.destroy()
    }

    @Test
    fun startAndStopRecordingDynamicallyTogglesServiceInfoEventTypes() {
        val appliedInfos = mutableListOf<AccessibilityServiceInfo>()
        service.serviceInfoApplier = { info -> appliedInfos.add(info) }

        assertTrue(service.startRecording())
        assertTrue(AgyntAccessibilityService.isRecording.value)
        assertEquals(1, appliedInfos.size)

        val recordingTypes = appliedInfos[0].eventTypes
        assertTrue((recordingTypes and AccessibilityEvent.TYPE_VIEW_CLICKED) != 0)
        assertTrue((recordingTypes and AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) != 0)
        assertTrue((recordingTypes and AccessibilityEvent.TYPE_VIEW_SCROLLED) != 0)
        assertTrue((recordingTypes and AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) != 0)

        service.stopRecording(openEditorInApp = false)
        assertFalse(AgyntAccessibilityService.isRecording.value)
        assertEquals(2, appliedInfos.size)

        val restoredTypes = appliedInfos[1].eventTypes
        assertEquals(AgyntAccessibilityService.DEFAULT_EVENT_TYPES, restoredTypes)
        assertEquals(0, restoredTypes and AccessibilityEvent.TYPE_VIEW_CLICKED)
        assertEquals(0, restoredTypes and AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)
        assertEquals(0, restoredTypes and AccessibilityEvent.TYPE_VIEW_SCROLLED)
    }

    @Test
    fun recordingCapturesAppLaunchTapCoalescedTextAndScrollWhileIgnoringSelfPackage() {
        val targetPkg = "com.example.notes"
        val selfPkg = service.packageName

        service.startRecording()

        // 1. Target app foregrounded -> APP_LAUNCH
        service.onAccessibilityEvent(
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
                packageName = targetPkg
            },
        )

        // 2. Own package click -> ignored
        val selfNode = AccessibilityNodeInfo.obtain().apply {
            packageName = selfPkg
            text = "Stop"
            className = "android.widget.Button"
            isClickable = true
        }
        service.onAccessibilityEvent(
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
                packageName = selfPkg
                Shadows.shadowOf(this).setSourceNode(selfNode)
            },
        )

        // 3. Target app click -> TAP
        val searchNode = AccessibilityNodeInfo.obtain().apply {
            packageName = targetPkg
            viewIdResourceName = "$targetPkg:id/search_button"
            text = "Search"
            contentDescription = "Search notes"
            className = "android.widget.ImageButton"
            isClickable = true
            @Suppress("DEPRECATION")
            setBoundsInScreen(Rect(100, 100, 220, 180))
        }
        service.onAccessibilityEvent(
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
                packageName = targetPkg
                Shadows.shadowOf(this).setSourceNode(searchNode)
            },
        )

        // 4. Three rapid text edits on same input field -> coalesced into 1 TYPE step
        val inputNode = AccessibilityNodeInfo.obtain().apply {
            packageName = targetPkg
            viewIdResourceName = "$targetPkg:id/search_input"
            className = "android.widget.EditText"
            isEditable = true
            @Suppress("DEPRECATION")
            setBoundsInScreen(Rect(40, 200, 1000, 290))
        }
        listOf("m", "mi", "milk").forEach { partial ->
            inputNode.text = partial
            service.onAccessibilityEvent(
                AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED).apply {
                    packageName = targetPkg
                    text.add(partial)
                    Shadows.shadowOf(this).setSourceNode(inputNode)
                },
            )
        }

        // 5. Scroll down -> SCROLL
        service.onAccessibilityEvent(
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED).apply {
                packageName = targetPkg
                scrollDeltaY = 120
            },
        )

        val draft = service.stopRecording(openEditorInApp = false)
        assertNotNull(draft)
        val recipe = requireNotNull(draft)
        assertEquals(targetPkg, recipe.targetPackage)
        assertEquals(4, recipe.steps.size)
        assertEquals(UiRecipeActionType.APP_LAUNCH, recipe.steps[0].action)
        assertEquals(UiRecipeActionType.TAP, recipe.steps[1].action)
        assertEquals("$targetPkg:id/search_button", recipe.steps[1].locator?.viewIdResourceName)
        assertEquals(UiRecipeActionType.TYPE, recipe.steps[2].action)
        assertEquals("milk", recipe.steps[2].textValue)
        assertEquals("$targetPkg:id/search_input", recipe.steps[2].locator?.viewIdResourceName)
        assertEquals(UiRecipeActionType.SCROLL, recipe.steps[3].action)
        assertEquals(ScrollDirection.DOWN, recipe.steps[3].scrollDirection)
    }

    @Test
    fun recordingRedactsPasswordFieldsAndSecretTokens() {
        val targetPkg = "com.example.vault"
        service.startRecording()

        val passwordNode = AccessibilityNodeInfo.obtain().apply {
            packageName = targetPkg
            viewIdResourceName = "$targetPkg:id/password_field"
            className = "android.widget.EditText"
            isPassword = true
            isEditable = true
            text = "SuperSecret123!"
        }
        service.onAccessibilityEvent(
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED).apply {
                packageName = targetPkg
                isPassword = true
                text.add("SuperSecret123!")
                Shadows.shadowOf(this).setSourceNode(passwordNode)
            },
        )

        val tokenNode = AccessibilityNodeInfo.obtain().apply {
            packageName = targetPkg
            viewIdResourceName = "$targetPkg:id/api_key_field"
            className = "android.widget.EditText"
            isEditable = true
            text = "ghp_1234567890abcdefghijklmnopqrstuvwxyz"
        }
        service.onAccessibilityEvent(
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED).apply {
                packageName = targetPkg
                text.add("ghp_1234567890abcdefghijklmnopqrstuvwxyz")
                Shadows.shadowOf(this).setSourceNode(tokenNode)
            },
        )

        val draft = requireNotNull(service.stopRecording(openEditorInApp = false))
        assertEquals(2, draft.steps.size)

        val pwStep = draft.steps[0]
        assertTrue(pwStep.redactedSecret)
        assertNotNull(pwStep.autoPauseReason())
        assertFalse(pwStep.textValue.contains("SuperSecret123!"))

        val tokenStep = draft.steps[1]
        assertFalse(tokenStep.textValue.contains("ghp_1234567890abcdefghijklmnopqrstuvwxyz"))

        // Defense-in-depth sanitizer check
        val dirtyRecipe = UiRecipe(
            recipeId = "rcp_test",
            name = "Token ghp_1234567890abcdefghijklmnopqrstuvwxyz",
            targetPackage = targetPkg,
            targetAppLabel = "Vault",
            steps = listOf(
                UiRecipeStep(
                    stepId = "s1",
                    action = UiRecipeActionType.TYPE,
                    label = "Type secret",
                    targetPackage = targetPkg,
                    textValue = "sk-proj-abcdefghijklmnopqrstuvwxyz123456",
                ),
            ),
            parameters = emptyList(),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )
        val clean = UiRecipeSanitizer.sanitize(dirtyRecipe)
        assertFalse(clean.name.contains("ghp_1234567890"))
        assertFalse(clean.steps[0].textValue.contains("sk-proj-abcdefghijklmnopqrstuvwxyz123456"))
    }

    @Test
    fun semanticNodeMatcherSurvivesLayoutShiftsAcrossResourceIdDescriptionTextAndBounds() {
        val screenW = 1080
        val screenH = 2000
        val locator = SemanticNodeLocator(
            packageName = "com.example.shop",
            viewIdResourceName = "com.example.shop:id/add_to_cart",
            contentDescription = "Add item to cart",
            text = "Add to Cart",
            className = "android.widget.Button",
            relativeBounds = RelativeBounds(0.1f, 0.8f, 0.9f, 0.9f),
        )

        val distractor = UiNodeSummary(
            nodeId = "n1",
            className = "android.widget.Button",
            text = "Cancel",
            contentDescription = "Cancel",
            viewIdResourceName = "com.example.shop:id/cancel",
            packageName = "com.example.shop",
            bounds = "[108,1600][972,1800]",
            clickable = true,
            editable = false,
            scrollable = false,
            password = false,
        )
        // Target button moved from bottom (y=0.8..0.9) to top (y=0.1..0.2) after layout update
        val shiftedTarget = UiNodeSummary(
            nodeId = "n2",
            className = "android.widget.Button",
            text = "Add to Cart",
            contentDescription = "Add item to cart",
            viewIdResourceName = "com.example.shop:id/add_to_cart",
            packageName = "com.example.shop",
            bounds = "[108,200][972,400]",
            clickable = true,
            editable = false,
            scrollable = false,
            password = false,
        )

        val match = SemanticNodeMatcher.findBestMatch(
            locator = locator,
            candidates = listOf(distractor, shiftedTarget),
            screenWidth = screenW,
            screenHeight = screenH,
        )
        assertNotNull(match)
        assertEquals("n2", match?.summary?.nodeId)

        // Without resource ID, still matches by contentDescription/text even when shifted
        val noIdLocator = locator.copy(viewIdResourceName = "")
        val matchWithoutId = SemanticNodeMatcher.findBestMatch(
            locator = noIdLocator,
            candidates = listOf(distractor, shiftedTarget.copy(viewIdResourceName = "")),
            screenWidth = screenW,
            screenHeight = screenH,
        )
        assertNotNull(matchWithoutId)
        assertEquals("n2", matchWithoutId?.summary?.nodeId)

        // Falls back to relative bounds when semantic attributes are blank
        val boundsOnlyLocator = SemanticNodeLocator(
            packageName = "com.example.shop",
            className = "android.widget.Button",
            relativeBounds = RelativeBounds(0.1f, 0.8f, 0.9f, 0.9f),
        )
        val boundsMatch = SemanticNodeMatcher.findBestMatch(
            locator = boundsOnlyLocator,
            candidates = listOf(distractor, shiftedTarget),
            screenWidth = screenW,
            screenHeight = screenH,
        )
        assertNotNull(boundsMatch)
        assertEquals("n1", boundsMatch?.summary?.nodeId)
    }

    @Test
    fun recorderOverlayPillUsesAccessibilityOverlayAndNotFocusable() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val wm = RecordingWindowManager(activity.windowManager)
        var stopped = false

        val overlay = RecipeRecorderOverlayController(
            context = activity,
            onStopClicked = { stopped = true },
            windowManager = wm,
        )

        assertTrue(overlay.showOrUpdate(stepCount = 3, themePreset = AgyntThemePreset.OBSIDIAN))
        assertTrue(overlay.isShowing)
        assertEquals(1, wm.addedWindows.size)

        val added = wm.addedWindows.single()
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, added.params.type)
        assertTrue((added.params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)

        val stopView = findStopView(added.view)
        assertNotNull("Expected Stop control inside floating recorder pill", stopView)
        stopView!!.performClick()
        assertTrue(stopped)

        overlay.dismiss()
        assertFalse(overlay.isShowing)
    }

    private fun findStopView(view: View): View? {
        if (view is TextView && view.text?.toString()?.equals("Stop", ignoreCase = true) == true) {
            return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findStopView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }
}
