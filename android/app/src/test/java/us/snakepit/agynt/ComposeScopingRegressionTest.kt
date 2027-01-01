package us.snakepit.agynt

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.MarkdownContent
import us.snakepit.agynt.ui.onInlineSpanBuiltForTest

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ComposeScopingRegressionTest {

    @Test
    fun markdownContentSkipsInlineSpanBuildForUnchangedPrefixBlocksOnStreamingAppend() {
        val builtTexts = mutableListOf<String>()
        onInlineSpanBuiltForTest = { builtTexts.add(it) }
        var activityController: org.robolectric.android.controller.ActivityController<ComponentActivity>? = null
        try {
            val markdownState = mutableStateOf(
                """
                # Overview

                First **bold** paragraph with [link](https://example.com).

                - Bullet *one*
                - Bullet `two`

                > Quoted ~~text~~

                Trailing
                """.trimIndent(),
            )
            val themeState = mutableStateOf(AgyntThemePreset.OBSIDIAN)

            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            activityController = controller
            controller.get().setContent {
                AgyntTheme(preset = themeState.value) {
                    MarkdownContent(markdown = markdownState.value)
                }
            }
            ShadowLooper.idleMainLooper()

            val completedPrefixTexts = setOf(
                "Overview",
                "First **bold** paragraph with [link](https://example.com).",
                "Bullet *one*",
                "Bullet `two`",
                "Quoted ~~text~~",
            )
            assertTrue(
                "Initial render should build inline spans for all prefix blocks",
                builtTexts.containsAll(completedPrefixTexts),
            )

            // Clear counter and append 20 streaming tokens to the trailing block + a new block
            builtTexts.clear()
            for (i in 1..20) {
                markdownState.value += " tok$i"
                ShadowLooper.idleMainLooper()
            }
            markdownState.value += "\n\nNew **final** paragraph."
            ShadowLooper.idleMainLooper()

            val redundantPrefixBuilds = builtTexts.filter { it in completedPrefixTexts }
            assertEquals(
                "Expected zero redundant buildInlineAnnotatedString calls for completed prefix blocks, got: $redundantPrefixBuilds",
                emptyList<String>(),
                redundantPrefixBuilds,
            )
            assertTrue(
                "New block should still build inline spans",
                builtTexts.contains("New **final** paragraph."),
            )

            // Changing theme palette must invalidate remember(block.text, colors)
            builtTexts.clear()
            themeState.value = AgyntThemePreset.WARM_DAYLIGHT
            ShadowLooper.idleMainLooper()
            assertTrue(
                "Theme change should rebuild inline spans with new palette",
                builtTexts.containsAll(completedPrefixTexts),
            )
        } finally {
            onInlineSpanBuiltForTest = null
            activityController?.pause()?.stop()?.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Composable
    private fun ScopedTimeline(
        streamFlow: MutableStateFlow<String>,
        onCompose: () -> Unit,
    ) {
        val streamText by streamFlow.collectAsState()
        onCompose()
        Text(text = streamText)
    }

    @Composable
    private fun ScopedComposer(
        draft: MutableStateFlow<String>,
        onCompose: () -> Unit,
    ) {
        val text by draft.collectAsState()
        onCompose()
        Text(text = text)
    }

    @Test
    fun keyedEdgeToEdgeAndScopedDraftCollectionAvoidRootAndTimelineRecompositions() {
        val themeFlow = MutableStateFlow(AgyntThemePreset.OBSIDIAN)
        val draftFlow = MutableStateFlow("")
        val streamTokenFlow = MutableStateFlow("start")

        var edgeToEdgeCalls = 0
        var rootCompositions = 0
        var timelineCompositions = 0
        var composerCompositions = 0

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                rootCompositions++
                val themePreset by themeFlow.collectAsState()

                LaunchedEffect(themePreset.isLight) {
                    edgeToEdgeCalls++
                }

                AgyntTheme(preset = themePreset) {
                    Column {
                        ScopedTimeline(streamTokenFlow) { timelineCompositions++ }
                        ScopedComposer(draftFlow) { composerCompositions++ }
                    }
                }
            }
            ShadowLooper.idleMainLooper()

            assertEquals(1, edgeToEdgeCalls)
            assertEquals(1, rootCompositions)
            val initialTimelineCompositions = timelineCompositions

            // 50 draft keystrokes: 0 edge-to-edge calls, 0 root recompositions, 0 timeline recompositions
            for (i in 1..50) {
                draftFlow.value += "a"
                ShadowLooper.idleMainLooper()
            }
            assertEquals(1, edgeToEdgeCalls)
            assertEquals(1, rootCompositions)
            assertEquals(initialTimelineCompositions, timelineCompositions)
            assertTrue(composerCompositions > 1)

            // 100 streaming tokens: 0 edge-to-edge calls, 0 root recompositions
            for (i in 1..100) {
                streamTokenFlow.value += " tok$i"
                ShadowLooper.idleMainLooper()
            }
            assertEquals(1, edgeToEdgeCalls)
            assertEquals(1, rootCompositions)

            // Switching light/dark polarity triggers edge-to-edge once
            themeFlow.value = AgyntThemePreset.WARM_DAYLIGHT
            ShadowLooper.idleMainLooper()
            assertEquals(2, edgeToEdgeCalls)
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }
}
