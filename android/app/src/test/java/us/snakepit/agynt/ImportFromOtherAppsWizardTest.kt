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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.backup.ExternalAppSource
import us.snakepit.agynt.backup.ExternalImportPlan
import us.snakepit.agynt.backup.ExternalImportResult
import us.snakepit.agynt.backup.ParsedExternalConversation
import us.snakepit.agynt.backup.ParsedExternalMessage
import us.snakepit.agynt.backup.ParsedExternalSkill
import us.snakepit.agynt.backup.ParsedWorkspaceFile
import us.snakepit.agynt.backup.SnapshotMetadata
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.ExternalImportUiState
import us.snakepit.agynt.ui.ImportFromOtherAppsWizardContent

@RunWith(AgyntRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ImportFromOtherAppsWizardTest {

    private fun findComposeRoot(view: android.view.View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findComposeRoot(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun collectAllText(activity: ComponentActivity): List<String> {
        ShadowLooper.idleMainLooper()
        val contentView = activity.findViewById<ViewGroup>(android.R.id.content)
        val root = findComposeRoot(contentView)
            ?: error("Could not find Compose RootForTest in activity hierarchy")
        val nodes: List<SemanticsNode> = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
        return nodes.flatMap { node ->
            val texts = mutableListOf<String>()
            if (SemanticsProperties.Text in node.config) {
                texts.addAll(node.config[SemanticsProperties.Text].map { it.text })
            }
            if (SemanticsProperties.ContentDescription in node.config) {
                texts.addAll(node.config[SemanticsProperties.ContentDescription])
            }
            texts
        }
    }

    @Test
    fun reviewStepDisplaysDetectedBadgeCategoriesConflictWarningAndRollbackAssurance() {
        val plan = ExternalImportPlan(
            fileName = "workspace-export-2026.zip",
            fileSizeBytes = 14_889_779L,
            detectedSources = listOf(ExternalAppSource.CHERRY_STUDIO, ExternalAppSource.OPENCLAW),
            conversations = listOf(
                ParsedExternalConversation(
                    externalId = "c1",
                    title = "Architecture Review",
                    createdAtIso = "2026-01-01T00:00:00Z",
                    updatedAtIso = "2026-01-01T00:05:00Z",
                    messages = listOf(
                        ParsedExternalMessage("user", "Hello"),
                        ParsedExternalMessage("assistant", "Hi!"),
                    ),
                    source = ExternalAppSource.CHERRY_STUDIO,
                    isDuplicate = true,
                ),
                ParsedExternalConversation(
                    externalId = "c2",
                    title = "Kotlin Coroutines",
                    createdAtIso = "2026-01-02T00:00:00Z",
                    updatedAtIso = "2026-01-02T00:05:00Z",
                    messages = listOf(ParsedExternalMessage("user", "Explain structured concurrency")),
                    source = ExternalAppSource.CHERRY_STUDIO,
                    isDuplicate = false,
                ),
            ),
            workspaceFiles = listOf(
                ParsedWorkspaceFile("SOUL.md", "SOUL.md", "# Soul", isCore = true, conflictsWithExisting = true, source = ExternalAppSource.OPENCLAW),
                ParsedWorkspaceFile("USER.md", "USER.md", "# User", isCore = true, conflictsWithExisting = false, source = ExternalAppSource.OPENCLAW),
                ParsedWorkspaceFile("MEMORY.md", "MEMORY.md", "# Memory", isCore = true, conflictsWithExisting = false, source = ExternalAppSource.OPENCLAW),
            ),
            skills = listOf(
                ParsedExternalSkill("pr-review", "PR Review", "Audits PRs", "---\nname: PR Review\ndescription: Audits PRs\n---\nCheck tests.", false, ExternalAppSource.OPENCLAW),
            ),
            mcpServers = listOf(
                ParsedMcpServer(
                    name = "linear",
                    transport = McpTransport.STREAMABLE_HTTP,
                    endpointUrl = "https://mcp.linear.app/mcp",
                    bearerToken = "secret",
                ),
            ),
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    ImportFromOtherAppsWizardContent(
                        state = ExternalImportUiState(visible = true, plan = plan),
                        onPickFile = {},
                        onCommitImport = {},
                        onBackToPicker = {},
                        onDismiss = {},
                    )
                }
            }

            val allText = collectAllText(activity).joinToString("\n")
            assertTrue("Expected header title", allText.contains("Import from Other Apps"))
            assertTrue("Expected step subtitle", allText.contains("Step 2 of 2 · Review & Import"))
            assertTrue("Expected detection badge", allText.contains("Detected · Cherry Studio & OpenClaw Bundle"))
            assertTrue("Expected filename", allText.contains("workspace-export-2026.zip"))
            assertTrue("Expected Conversations row", allText.contains("Conversations"))
            assertTrue("Expected Personas & Memory row", allText.contains("Personas & Memory"))
            assertTrue("Expected SOUL.md merge warning", allText.contains("Will merge with existing SOUL.md"))
            assertTrue("Expected Skills row", allText.contains("Skills"))
            assertTrue("Expected MCP Servers row", allText.contains("MCP Servers"))
            assertTrue("Expected Keystore secrets note", allText.contains("secrets stored in Keystore"))
            assertTrue("Expected Skip duplicates toggle", allText.contains("Skip duplicates"))
            assertTrue("Expected Import as copies toggle", allText.contains("Import as copies"))
            assertTrue("Expected rollback assurance", allText.contains("Pre-import rollback snapshot will be saved automatically"))
            assertTrue("Expected CTA label", allText.contains("Import Selected (4 categories)"))
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun errorAndSummaryStepsRenderPlainLanguageFeedback() {
        val errorController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val errorActivity = errorController.get()
            errorActivity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    ImportFromOtherAppsWizardContent(
                        state = ExternalImportUiState(
                            visible = true,
                            error = "Unsupported or malformed file. Supported formats: Chatbox, Cherry Studio, ChatGPT, Claude, OpenClaw, Claude Code.",
                        ),
                        onPickFile = {},
                        onCommitImport = {},
                        onBackToPicker = {},
                        onDismiss = {},
                    )
                }
            }
            val errorText = collectAllText(errorActivity).joinToString("\n")
            assertTrue(errorText.contains("Could not import file"))
            assertTrue(errorText.contains("Choose Another File"))
        } finally {
            errorController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }

        val summaryController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val summaryActivity = summaryController.get()
            summaryActivity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    ImportFromOtherAppsWizardContent(
                        state = ExternalImportUiState(
                            visible = true,
                            result = ExternalImportResult(
                                detectedSourceLabel = "ChatGPT Export",
                                importedConversations = 5,
                                importedMessages = 42,
                                skippedItems = listOf("Skipped 1 duplicate conversation(s)."),
                                snapshot = SnapshotMetadata("snap_1.zip", "snap_1.zip", 1700000000000L, 4096L, "import-other-apps"),
                            ),
                        ),
                        onPickFile = {},
                        onCommitImport = {},
                        onBackToPicker = {},
                        onDismiss = {},
                    )
                }
            }
            val summaryText = collectAllText(summaryActivity).joinToString("\n")
            assertTrue(summaryText.contains("Import complete"))
            assertTrue(summaryText.contains("Conversations: 5 imported (42 messages)"))
            assertTrue(summaryText.contains("Skipped & Unsupported Items"))
            assertTrue(summaryText.contains("Pre-import rollback snapshot saved"))
        } finally {
            summaryController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }
}
