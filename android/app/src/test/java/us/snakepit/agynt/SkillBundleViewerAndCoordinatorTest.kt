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
import java.util.concurrent.TimeUnit
import us.snakepit.agynt.memory.SkillBundleFile
import us.snakepit.agynt.memory.SkillBundleFileContent
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.SkillEditorSheetContent
import us.snakepit.agynt.ui.SkillEditorTab

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class SkillBundleViewerAndCoordinatorTest {

    @Test
    fun skillEditorSheetRendersBundleFilesTreeAndReadOnlyTextPreview() {
        val skill = SkillEntry(
            slug = "pr-review",
            name = "pr-review",
            description = "Automated PR checklist and diff verification",
            enabled = true,
            relativePath = "skills/pr-review/SKILL.md",
            sizeBytes = 2450L,
            lastModifiedMs = 1L,
            bundledFiles = listOf(
                SkillBundleFile("scripts/check_diff.py", 1840L),
                SkillBundleFile("references/checklist.md", 3120L),
                SkillBundleFile("templates/review.md", 920L),
                SkillBundleFile("assets/rubric.json", 1230L),
            ),
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    SkillEditorSheetContent(
                        skill = skill,
                        skillEditorText = "---\nname: pr-review\ndescription: Automated PR checklist\n---\n",
                        onSkillEditorTextChange = {},
                        sheetInlineError = null,
                        isSavingSkill = false,
                        onDeleteClick = {},
                        onSaveClick = {},
                        onReadBundleFile = { path ->
                            SkillBundleFileContent.Text(
                                relativePath = path,
                                sizeBytes = 1840L,
                                content = "def get_changed_files():\n    return []",
                            )
                        },
                        initialTab = SkillEditorTab.BUNDLE_FILES,
                    )
                }
            }
            repeat(4) {
                Snapshot.sendApplyNotifications()
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
            }

            val texts = collectSemanticsTexts(activity.window.decorView)
            assertTrue("Expected /pr-review title, got $texts", texts.any { it.contains("/pr-review") })
            assertTrue("Expected bundled count subtitle, got $texts", texts.any { it.contains("4 bundled files") })
            assertTrue("Expected Bundle Files (4) tab, got $texts", texts.any { it.contains("Bundle Files (4)") })
            assertTrue("Expected scripts/check_diff.py row, got $texts", texts.any { it.contains("scripts/check_diff.py") })
            assertTrue("Expected references/checklist.md row, got $texts", texts.any { it.contains("references/checklist.md") })
            assertTrue("Expected templates/review.md row, got $texts", texts.any { it.contains("templates/review.md") })
            assertTrue("Expected assets/rubric.json row, got $texts", texts.any { it.contains("assets/rubric.json") })
            assertTrue("Expected read-only header, got $texts", texts.any { it.contains("scripts/check_diff.py · Read-only") })
            assertTrue("Expected file text preview, got $texts", texts.any { it.contains("def get_changed_files()") })
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun skillEditorSheetRendersSafeBinaryMetadataSummary() {
        val skill = SkillEntry(
            slug = "brand-kit",
            name = "brand-kit",
            description = "Brand assets and style guide",
            enabled = true,
            relativePath = "skills/brand-kit/SKILL.md",
            sizeBytes = 512L,
            lastModifiedMs = 1L,
            bundledFiles = listOf(
                SkillBundleFile("assets/logo.png", 4096L, isTextPreviewable = false),
            ),
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.WARM_DAYLIGHT) {
                    SkillEditorSheetContent(
                        skill = skill,
                        skillEditorText = "---\nname: brand-kit\ndescription: Brand assets\n---\n",
                        onSkillEditorTextChange = {},
                        sheetInlineError = null,
                        isSavingSkill = false,
                        onDeleteClick = {},
                        onSaveClick = {},
                        onReadBundleFile = { path ->
                            SkillBundleFileContent.Binary(
                                relativePath = path,
                                sizeBytes = 4096L,
                                mimeHint = "PNG image",
                            )
                        },
                        initialTab = SkillEditorTab.BUNDLE_FILES,
                    )
                }
            }
            repeat(4) {
                Snapshot.sendApplyNotifications()
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
            }

            val texts = collectSemanticsTexts(activity.window.decorView)
            assertTrue("Expected 1 bundled file subtitle, got $texts", texts.any { it.contains("1 bundled file") })
            assertTrue("Expected PNG image mime hint, got $texts", texts.any { it.contains("PNG image") })
            assertTrue(
                "Expected binary asset summary, got $texts",
                texts.any { it.contains("Binary asset", ignoreCase = true) },
            )
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    private fun collectSemanticsTexts(root: View): List<String> {
        val out = mutableListOf<String>()
        fun findRoots(v: View) {
            if (v is RootForTest) {
                v.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).forEach { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.forEach { out.add(it.text) }
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { out.add(it) }
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    findRoots(v.getChildAt(i))
                }
            }
        }
        findRoots(root)
        return out
    }
}
