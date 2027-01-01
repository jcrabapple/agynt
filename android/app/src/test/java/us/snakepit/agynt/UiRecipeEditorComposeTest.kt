package us.snakepit.agynt

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.accessibility.SemanticNodeLocator
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.accessibility.UiRecipeActionType
import us.snakepit.agynt.accessibility.UiRecipeParameter
import us.snakepit.agynt.accessibility.UiRecipeStep
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.UiRecipeEditorScreen
import us.snakepit.agynt.ui.UiRecipesCard

@RunWith(AgyntRobolectricTestRunner::class)
@Config(sdk = [34])
class UiRecipeEditorComposeTest {

    @Test
    fun uiRecipeEditorDisplaysRecipeStepsParameterChipAndSensitiveAutoPause() {
        val recipe = UiRecipe(
            recipeId = "rcp_coffee",
            name = "Pay for coffee",
            targetPackage = "com.venmo",
            targetAppLabel = "Venmo",
            steps = listOf(
                UiRecipeStep(
                    stepId = "s1",
                    action = UiRecipeActionType.APP_LAUNCH,
                    label = "Open Venmo",
                    targetPackage = "com.venmo",
                ),
                UiRecipeStep(
                    stepId = "s2",
                    action = UiRecipeActionType.TYPE,
                    label = "Type recipient",
                    targetPackage = "com.venmo",
                    locator = SemanticNodeLocator(
                        packageName = "com.venmo",
                        viewIdResourceName = "com.venmo:id/recipient",
                    ),
                    textValue = "Alex",
                    parameterName = "contact_name",
                ),
                UiRecipeStep(
                    stepId = "s3",
                    action = UiRecipeActionType.TAP,
                    label = "Pay Now",
                    targetPackage = "com.venmo",
                    locator = SemanticNodeLocator(
                        packageName = "com.venmo",
                        viewIdResourceName = "com.venmo:id/pay_btn",
                        text = "Pay Now",
                    ),
                ),
            ),
            parameters = listOf(
                UiRecipeParameter(name = "contact_name", defaultValue = "Alex"),
            ),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                UiRecipeEditorScreen(
                    recipe = recipe,
                    onBack = {},
                    onSave = {},
                    onDiscard = {},
                    onRecordAgain = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()

        val texts = collectSemanticsStrings(activity)
        assertTrue("Expected Edit UI Recipe header", texts.any { it.contains("Edit UI Recipe") })
        assertTrue("Expected recipe name", texts.any { it.contains("Pay for coffee") })
        assertTrue("Expected parameter chip {{contact_name}}", texts.any { it.contains("{{contact_name}}") })
        assertTrue(
            "Expected sensitive auto-pause copy",
            texts.any { it.contains("Auto-pause:", ignoreCase = true) },
        )
        assertTrue("Expected Save recipe CTA", texts.any { it.contains("Save recipe") })
    }

    @Test
    fun uiRecipesCardDisplaysSavedRecipesAndRecordingControls() {
        val recipe = UiRecipe(
            recipeId = "rcp_1",
            name = "Morning Briefing",
            targetPackage = "com.example.news",
            targetAppLabel = "News",
            steps = listOf(
                UiRecipeStep(
                    stepId = "s1",
                    action = UiRecipeActionType.APP_LAUNCH,
                    label = "Open News",
                    targetPackage = "com.example.news",
                ),
            ),
            parameters = emptyList(),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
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
                )
            }
        }
        ShadowLooper.idleMainLooper()

        val texts = collectSemanticsStrings(activity)
        assertTrue(texts.any { it.contains("UI Recipes") })
        assertTrue(texts.any { it.contains("Record") })
        assertTrue(texts.any { it.contains("Morning Briefing") })
    }

    private fun collectSemanticsStrings(activity: ComponentActivity): List<String> {
        val result = mutableListOf<String>()
        fun traverseView(view: android.view.View) {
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
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) {
                    traverseView(view.getChildAt(i))
                }
            }
        }
        traverseView(activity.window.decorView)
        return result
    }
}
