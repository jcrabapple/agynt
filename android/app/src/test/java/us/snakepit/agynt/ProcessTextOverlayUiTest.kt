package us.snakepit.agynt

import android.app.Application
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.service.InlineProcessTextPhase
import us.snakepit.agynt.service.InlineProcessTextUiState
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.theme.wcagContrastRatio
import us.snakepit.agynt.ui.ProcessTextOverlaySheetContent

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ProcessTextOverlayUiTest {

    private fun composeAndCollectNodes(
        preset: AgyntThemePreset = AgyntThemePreset.OBSIDIAN,
        payload: PendingSharePayload,
        uiState: InlineProcessTextUiState,
    ): List<SemanticsNode> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            AgyntTheme(preset = preset) {
                ProcessTextOverlaySheetContent(
                    payload = payload,
                    uiState = uiState,
                    pinnedProjects = emptyList(),
                    onSelectPreset = {},
                    onCancelTurn = {},
                    onRetry = {},
                    onCopy = {},
                    onSaveNote = {},
                    onOpenInAgynt = {},
                    onReplaceSelection = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()
        val contentRoot = activity.window.decorView.findViewById<ViewGroup>(android.R.id.content)
        val composeView = findComposeView(contentRoot)
        val rootForTest = findRootForTest(composeView)
            ?: error("Could not locate RootForTest inside ComposeView")
        return rootForTest.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

    private fun findComposeView(group: ViewGroup): ComposeView {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is ComposeView) return child
            if (child is ViewGroup) {
                runCatching { return findComposeView(child) }
            }
        }
        error("ComposeView not found")
    }

    private fun findRootForTest(view: android.view.View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findRootForTest(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun List<SemanticsNode>.allTexts(): List<String> = flatMap { node ->
        node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }
    }

    @Test
    fun editableModeShowsRewriteChipsAndReplaceSelectionButton() {
        val payload = PendingSharePayload(
            text = "hey team just wanted to check if deploy went thru ok",
            isProcessText = true,
            isReadOnly = false,
        )
        val uiState = InlineProcessTextUiState(
            phase = InlineProcessTextPhase.COMPLETED,
            responseText = "Hi team, checking in to confirm whether tonight's deployment succeeded.",
            activePresetLabel = "Polish",
        )
        val texts = composeAndCollectNodes(payload = payload, uiState = uiState).allTexts()
        assertTrue(texts.contains("Ask Agynt"))
        assertTrue(texts.contains("Editable"))
        assertTrue(texts.contains("Polish"))
        assertTrue(texts.contains("Shorten"))
        assertTrue(texts.contains("Fix grammar"))
        assertTrue(texts.contains("Rewritten selection"))
        assertTrue(texts.contains("Copy"))
        assertTrue(texts.contains("Open in Agynt"))
        assertTrue(texts.contains("Replace selection"))
    }

    @Test
    fun readOnlyModeHidesReplaceSelectionAndShowsDebugChips() {
        val payload = PendingSharePayload(
            text = "FATAL EXCEPTION: main\njava.lang.NullPointerException: null\n\tat us.snakepit.agynt.App.run(App.kt:12)",
            isProcessText = true,
            isReadOnly = true,
        )
        val uiState = InlineProcessTextUiState(
            phase = InlineProcessTextPhase.COMPLETED,
            responseText = "The crash occurs because a nullable extra was dereferenced in App.kt:12.",
            activePresetLabel = "Debug trace",
        )
        val texts = composeAndCollectNodes(payload = payload, uiState = uiState).allTexts()
        assertTrue(texts.contains("Ask Agynt"))
        assertTrue(texts.contains("Stack trace"))
        assertTrue(texts.contains("Debug trace"))
        assertTrue(texts.contains("Explain root cause"))
        assertTrue(texts.contains("Copy"))
        assertTrue(texts.contains("Save note"))
        assertTrue(texts.contains("Open in Agynt"))
        assertFalse("Read-only mode must hide Replace selection", texts.contains("Replace selection"))
    }

    @Test
    fun redactionWarningAndTruncationNoticeRenderInOverlay() {
        val payload = PendingSharePayload(
            text = "Authorization: Bearer [REDACTED] ...",
            isProcessText = true,
            isReadOnly = true,
            wasTruncated = true,
            originalCharCount = 9_500,
            redactionApplied = true,
        )
        val uiState = InlineProcessTextUiState(
            phase = InlineProcessTextPhase.AWAITING_CONFIRMATION,
            activePresetLabel = "Explain",
        )
        val texts = composeAndCollectNodes(
            preset = AgyntThemePreset.WARM_DAYLIGHT,
            payload = payload,
            uiState = uiState,
        ).allTexts()

        assertTrue(texts.any { it.contains("Credentials redacted", ignoreCase = true) })
        assertTrue(texts.any { it.contains("truncated", ignoreCase = true) })
        assertTrue(texts.any { it.contains("Run Explain", ignoreCase = true) })
    }

    @Test
    fun primaryAndSecondaryOverlayTokensMeetWcagAaContrastInBothThemes() {
        for (preset in listOf(AgyntThemePreset.OBSIDIAN, AgyntThemePreset.WARM_DAYLIGHT)) {
            val c = preset.colors()
            assertTrue(
                "${preset.label}: inkPrimary on stratumWell must meet 4.5:1",
                wcagContrastRatio(c.inkPrimary, c.stratumWell) >= 4.5,
            )
            assertTrue(
                "${preset.label}: inkInverse on signalSky (Replace selection CTA) must meet 4.5:1",
                wcagContrastRatio(c.inkInverse, c.signalSky) >= 4.5,
            )
            assertTrue(
                "${preset.label}: signalAmber on signalAmberDim (redaction banner) must meet 4.5:1",
                wcagContrastRatio(c.signalAmber, c.signalAmberDim) >= 4.5,
            )
        }
    }
}
