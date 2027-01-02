package us.snakepit.agynt

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.snapshots.Snapshot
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
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.SandboxBrowserUiState
import us.snakepit.agynt.ui.SandboxFilesEntryCard
import java.util.concurrent.TimeUnit

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class SandboxFilesCardComposeTest {

    @Test
    fun sandboxFilesEntryCardRendersFileCountAndQuickActions() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    SandboxFilesEntryCard(
                        sandboxState = SandboxBrowserUiState(rootFileCount = 12),
                        onOpenBrowser = {},
                        onOpenQuickShell = {},
                    )
                }
            }
            repeat(4) {
                Snapshot.sendApplyNotifications()
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
            }

            val texts = collectSemanticsTexts(activity.window.decorView)
            assertTrue("Expected Sandbox Files title, got $texts", texts.any { it.contains("Sandbox Files") })
            assertTrue("Expected 12 files subtitle, got $texts", texts.any { it.contains("12 files · /root/agynt") })
            assertTrue("Expected Browse action, got $texts", texts.any { it == "Browse" })
            assertTrue("Expected Quick Shell action, got $texts", texts.any { it == "Quick Shell" })
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    private fun collectSemanticsTexts(rootView: View): List<String> {
        val roots = mutableListOf<RootForTest>()
        fun walk(v: View) {
            if (v is RootForTest) roots.add(v)
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    walk(v.getChildAt(i))
                }
            }
        }
        walk(rootView)
        return roots.flatMap { root ->
            root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).flatMap { node ->
                val texts = node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
                val descs = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                texts + descs
            }
        }
    }
}
