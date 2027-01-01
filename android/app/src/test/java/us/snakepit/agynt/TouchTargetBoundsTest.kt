package us.snakepit.agynt

import android.app.Application
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.memory.CompiledMemoryBrief
import us.snakepit.agynt.memory.PendingMemoryFact
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.AccessibleIconButton
import us.snakepit.agynt.ui.AccessiblePillTarget
import us.snakepit.agynt.ui.AccessibleRowTarget
import us.snakepit.agynt.ui.AgyntTouchTargets
import us.snakepit.agynt.ui.CardActionPill
import us.snakepit.agynt.ui.DiffCommentTarget
import us.snakepit.agynt.ui.DiffParser
import us.snakepit.agynt.ui.DiffReviewComment
import us.snakepit.agynt.ui.DiffSection
import us.snakepit.agynt.ui.DiffUiState
import us.snakepit.agynt.ui.DiffViewerContent
import us.snakepit.agynt.ui.EditQueuedPromptBanner
import us.snakepit.agynt.ui.InlineReviewCommentCard
import us.snakepit.agynt.ui.OfflineOutboxDockTray
import us.snakepit.agynt.ui.OfflineQueueActionPill
import us.snakepit.agynt.ui.ParentThreadBackPill
import us.snakepit.agynt.ui.PreviewSourceSegmentedToggle
import us.snakepit.agynt.ui.ProjectMemoryContextChipBar
import us.snakepit.agynt.ui.QueuedReviewCommentRow
import us.snakepit.agynt.ui.ShareIntakeSheetContent
import us.snakepit.agynt.ui.SuggestedMemoryReviewCard
import us.snakepit.agynt.ui.WebCitation
import us.snakepit.agynt.ui.WebCitationSourcesRow
import java.io.File

/**
 * Robolectric Compose layout bound tests verifying that every interactive touch target across
 * `AccessibleTargetPrimitives.kt`, `DiffViewer.kt`, `ChatConsoleScreen.kt`,
 * `MarkdownRichCards.kt`, `ShareIntakeSheet.kt`, and `ProjectMemoryUiComponents.kt` measures at
 * least 48 dp x 48 dp at both 1.0x and 2.0x font scale, and that adjacent interactive siblings
 * expose non-overlapping clickable bounds.
 */
@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class TouchTargetBoundsTest {

    private val minTargetDp = AgyntTouchTargets.MinSize.value // 48f
    private val epsilon = 0.5f
    private val controllers = mutableListOf<ActivityController<ComponentActivity>>()

    @After
    fun tearDown() {
        controllers.forEach { runCatching { it.pause().stop().destroy() } }
        controllers.clear()
        ShadowLooper.idleMainLooper()
    }

    private fun renderTree(
        fontScale: Float = 1.0f,
        viewportWidthDp: Int = 412,
        viewportHeightDp: Int = 900,
        content: @Composable () -> Unit,
    ): RootForTest {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controllers += controller
        val activity = controller.get()
        activity.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(density = 1.0f, fontScale = fontScale),
            ) {
                AgyntTheme {
                    Column(
                        modifier = Modifier.size(
                            width = viewportWidthDp.dp,
                            height = viewportHeightDp.dp,
                        ),
                    ) {
                        content()
                    }
                }
            }
        }
        ShadowLooper.idleMainLooper()
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content)
        val composeView = findComposeView(contentRoot)
            ?: error("Expected ComposeView inside activity content")
        return (0 until composeView.childCount)
            .map { composeView.getChildAt(it) }
            .filterIsInstance<RootForTest>()
            .firstOrNull()
            ?: error("Expected RootForTest child inside ComposeView")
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

    private fun <T> SemanticsConfiguration.getOrNullCompat(
        key: SemanticsPropertyKey<T>,
    ): T? = if (contains(key)) get(key) else null

    private fun SemanticsNode.describe(): String {
        val parts = mutableListOf<String>()
        config.getOrNullCompat(SemanticsProperties.Text)?.forEach { parts += it.text }
        config.getOrNullCompat(SemanticsProperties.ContentDescription)?.let { parts += it }
        config.getOrNullCompat(SemanticsActions.OnClick)?.label?.let { parts += "onClick=$it" }
        val role = config.getOrNullCompat(SemanticsProperties.Role)
        return "[${role ?: "NoRole"}] ${parts.joinToString(" | ")}"
    }

    private fun SemanticsNode.allLabels(): List<String> {
        val out = mutableListOf<String>()
        config.getOrNullCompat(SemanticsProperties.Text)?.forEach { out += it.text }
        config.getOrNullCompat(SemanticsProperties.ContentDescription)?.let { out += it }
        config.getOrNullCompat(SemanticsActions.OnClick)?.label?.let { out += it }
        return out
    }

    private fun SemanticsNode.isInteractive(): Boolean =
        config.contains(SemanticsActions.OnClick) ||
            config.contains(SemanticsProperties.Selected) ||
            config.contains(SemanticsProperties.ToggleableState)

    private fun SemanticsNode.measuredRect(): Rect {
        val pos = positionInRoot
        return Rect(
            left = pos.x,
            top = pos.y,
            right = pos.x + size.width.toFloat(),
            bottom = pos.y + size.height.toFloat(),
        )
    }

    private fun assertAtLeast48Dp(label: String, rect: Rect, fontScale: Float) {
        assertTrue(
            "$label width measured ${rect.width} dp at ${fontScale}x fontScale (expected >= $minTargetDp dp)",
            rect.width >= minTargetDp - epsilon,
        )
        assertTrue(
            "$label height measured ${rect.height} dp at ${fontScale}x fontScale (expected >= $minTargetDp dp)",
            rect.height >= minTargetDp - epsilon,
        )
    }

    private fun assertNonOverlapping(firstLabel: String, first: Rect, secondLabel: String, second: Rect) {
        val horizontalOverlap = minOf(first.right, second.right) - maxOf(first.left, second.left)
        val verticalOverlap = minOf(first.bottom, second.bottom) - maxOf(first.top, second.top)
        val overlaps = horizontalOverlap > epsilon && verticalOverlap > epsilon
        assertFalse(
            "Expected non-overlapping touch bounds for $firstLabel ($first) and $secondLabel ($second)",
            overlaps,
        )
    }

    @Test
    fun sharedPrimitivesEnforce48DpLayoutCoordinatesAt1xAnd2xFontScale() {
        for (fontScale in listOf(1.0f, 2.0f)) {
            val measured = linkedMapOf<String, LayoutCoordinates>()
            renderTree(fontScale = fontScale) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    AccessiblePillTarget(
                        onClick = {},
                        minWidth = 20.dp,
                        minHeight = 20.dp,
                        modifier = Modifier.onGloballyPositioned { measured["pill"] = it },
                    ) {
                        Text("OK")
                    }
                    AccessibleIconButton(
                        onClick = {},
                        icon = Icons.Rounded.Close,
                        contentDescription = "Close",
                        minSize = 24.dp,
                        modifier = Modifier.onGloballyPositioned { measured["icon"] = it },
                    )
                    AccessibleRowTarget(
                        onClick = {},
                        minWidth = 16.dp,
                        minHeight = 16.dp,
                        modifier = Modifier.onGloballyPositioned { measured["row"] = it },
                    ) {
                        Text("Row")
                    }
                }
            }

            listOf("pill", "icon", "row").forEach { key ->
                val coords = measured[key]
                assertNotNull("Expected LayoutCoordinates for $key", coords)
                assertAtLeast48Dp("AccessibleTargetPrimitives.$key", coords!!.boundsInRoot(), fontScale)
            }
            assertNonOverlapping(
                "pill",
                measured["pill"]!!.boundsInRoot(),
                "icon",
                measured["icon"]!!.boundsInRoot(),
            )
            assertNonOverlapping(
                "icon",
                measured["icon"]!!.boundsInRoot(),
                "row",
                measured["row"]!!.boundsInRoot(),
            )
        }
    }

    @Test
    fun diffViewerControlsAndDiffLinesMeet48DpAndDoNotOverlap() {
        val sampleDiff = """
            diff --git a/src/Sample.kt b/src/Sample.kt
            index 1111111..2222222 100644
            --- a/src/Sample.kt
            +++ b/src/Sample.kt
            @@ -1,3 +1,3 @@
             fun greet() {
            -    println("old")
            +    println("new")
             }
        """.trimIndent()
        val parsed = DiffParser.parseToState(sampleDiff)
        val diffState = DiffUiState(parsed = parsed, isLoading = false, errorMessage = null)

        for (fontScale in listOf(1.0f, 2.0f)) {
            val root = renderTree(fontScale = fontScale, viewportWidthDp = 480, viewportHeightDp = 1200) {
                DiffViewerContent(
                    title = "Files Changed",
                    diffState = diffState,
                    enableGitActions = true,
                    onStageFile = {},
                    onRevertFile = {},
                    onInsertIntoDraft = {},
                    onSendReview = {},
                )
            }
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

            // 1. Section tabs
            val tabs = nodes.filter { it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Tab }
            assertTrue("Expected 3 DiffViewer section tabs", tabs.size == 3)
            tabs.forEach { tab ->
                assertAtLeast48Dp("DiffViewer tab ${tab.describe()}", tab.measuredRect(), fontScale)
            }
            for (i in 0 until tabs.lastIndex) {
                assertNonOverlapping(
                    "tab[$i]",
                    tabs[i].measuredRect(),
                    "tab[${i + 1}]",
                    tabs[i + 1].measuredRect(),
                )
            }

            // 2. File header expand button, file-path row, and CompactGitActionButton (Stage / Revert)
            val expandBtn = nodes.firstOrNull {
                it.allLabels().any { lbl -> lbl.startsWith("Collapse ") || lbl.startsWith("Expand ") }
            }
            assertNotNull("Expected file header expand/collapse button", expandBtn)
            assertAtLeast48Dp("DiffViewer file expand", expandBtn!!.measuredRect(), fontScale)

            val filePathRow = nodes.firstOrNull {
                it.allLabels().any { lbl -> lbl.startsWith("Comment on src/Sample.kt") }
            }
            assertNotNull("Expected clickable file-path row", filePathRow)
            assertAtLeast48Dp("DiffViewer file-path row", filePathRow!!.measuredRect(), fontScale)

            val stageBtn = nodes.firstOrNull { "Stage" in it.allLabels() }
            val revertBtn = nodes.firstOrNull { "Revert" in it.allLabels() }
            assertNotNull("Expected Stage CompactGitActionButton", stageBtn)
            assertNotNull("Expected Revert CompactGitActionButton", revertBtn)
            assertAtLeast48Dp("DiffViewer Stage button", stageBtn!!.measuredRect(), fontScale)
            assertAtLeast48Dp("DiffViewer Revert button", revertBtn!!.measuredRect(), fontScale)

            assertNonOverlapping("file expand", expandBtn.measuredRect(), "file path row", filePathRow.measuredRect())
            assertNonOverlapping("file path row", filePathRow.measuredRect(), "Stage", stageBtn.measuredRect())
            assertNonOverlapping("Stage", stageBtn.measuredRect(), "Revert", revertBtn.measuredRect())

            // 3. Clickable diff lines (hunk + non-hunk)
            val diffLines = nodes.filter {
                it.config.getOrNullCompat(SemanticsActions.OnClick)?.label == "Comment on diff line"
            }
            assertTrue("Expected at least 3 clickable diff lines, found ${diffLines.size}", diffLines.size >= 3)
            diffLines.forEachIndexed { idx, lineNode ->
                assertAtLeast48Dp("DiffViewer diffLine[$idx]", lineNode.measuredRect(), fontScale)
            }
            for (i in 0 until diffLines.lastIndex) {
                assertNonOverlapping(
                    "diffLine[$i]",
                    diffLines[i].measuredRect(),
                    "diffLine[${i + 1}]",
                    diffLines[i + 1].measuredRect(),
                )
            }

            // 4. InlineReviewCommentCard close button
            val inlineRoot = renderTree(fontScale = fontScale) {
                InlineReviewCommentCard(
                    target = DiffCommentTarget(
                        section = DiffSection.UNSTAGED,
                        filePath = "src/Sample.kt",
                        startLine = 2,
                        endLine = 2,
                    ),
                    text = "Check this line",
                    onTextChange = {},
                    onCancel = {},
                    onAddToReview = {},
                )
            }
            val closeEditorBtn = inlineRoot.semanticsOwner
                .getAllSemanticsNodes(mergingEnabled = true)
                .firstOrNull { "Close comment editor" in it.allLabels() }
            assertNotNull("Expected Close comment editor icon button", closeEditorBtn)
            assertAtLeast48Dp("InlineReviewCommentCard close button", closeEditorBtn!!.measuredRect(), fontScale)

            // 5. Review queue remove button
            val queueRoot = renderTree(fontScale = fontScale) {
                QueuedReviewCommentRow(
                    comment = DiffReviewComment(
                        id = "rc-1",
                        filePath = "src/Sample.kt",
                        startLine = 2,
                        endLine = 2,
                        note = "Looks good",
                    ),
                    onRemove = {},
                )
            }
            val removeCommentBtn = queueRoot.semanticsOwner
                .getAllSemanticsNodes(mergingEnabled = true)
                .firstOrNull { "Remove comment" in it.allLabels() }
            assertNotNull("Expected queued comment Remove comment button", removeCommentBtn)
            assertAtLeast48Dp("DiffViewer review queue remove button", removeCommentBtn!!.measuredRect(), fontScale)
        }
    }

    @Test
    fun diffViewerVirtualizationRemainsBoundedWith48DpDiffLines() {
        val sb = StringBuilder()
        for (f in 0 until 20) {
            val path = "src/File$f.kt"
            sb.append("diff --git a/").append(path).append(" b/").append(path).append('\n')
            sb.append("--- a/").append(path).append('\n')
            sb.append("+++ b/").append(path).append('\n')
            sb.append("@@ -1,50 +1,50 @@\n")
            for (l in 0 until 50) {
                sb.append(if (l % 2 == 0) '+' else '-').append("val line_").append(f).append('_').append(l).append(" = ").append(l).append('\n')
            }
        }
        val parsed = DiffParser.parseToState(sb.toString())
        val diffState = DiffUiState(parsed = parsed, isLoading = false, errorMessage = null)
        val composedRowIds = LinkedHashSet<String>()
        renderTree(fontScale = 1.0f, viewportWidthDp = 360, viewportHeightDp = 640) {
            DiffViewerContent(
                title = "Files Changed",
                diffState = diffState,
                modifier = Modifier.size(width = 360.dp, height = 640.dp),
                onRowComposedForTest = { composedRowIds.add(it) },
            )
        }
        assertTrue("Expected visible rows to compose", composedRowIds.isNotEmpty())
        assertTrue(
            "Expected O(V) LazyColumn virtualization (< 100 composed rows out of ${parsed.rows.size}), got ${composedRowIds.size}",
            composedRowIds.size < 100,
        )
    }

    @Test
    fun chatConsoleControlsMeet48DpAndOutboxControlsDoNotOverlap() {
        val sampleQueued = listOf(
            QueuedPromptRecord(
                promptId = "qp-1",
                conversationId = "conv-1",
                conversationTitle = "Assistant",
                workspacePath = "/tmp/ws",
                targetBucket = "offline",
                promptText = "Summarize today's notes when back online",
                scheduledForMs = 0L,
                createdAt = "2026-01-01T00:00:00Z",
                updatedAt = "2026-01-01T00:00:00Z",
                queueReason = QueuedPromptRecord.REASON_OFFLINE,
            ),
        )
        val sampleCitations = listOf(
            WebCitation(url = "https://example.com/a", domain = "example.com", title = "Spec"),
            WebCitation(url = "https://w3.org/TR/WCAG22/", domain = "w3.org", title = "WCAG 2.2"),
        )

        for (fontScale in listOf(1.0f, 2.0f)) {
            val topControlsRoot = renderTree(fontScale = fontScale) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ParentThreadBackPill(parentTitle = "Main Chat", onClick = {})
                    EditQueuedPromptBanner(onCancel = {})
                    WebCitationSourcesRow(citations = sampleCitations, onOpenUrl = {})
                    OfflineQueueActionPill(enabled = true, onClick = {})
                }
            }
            val topNodes = topControlsRoot.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

            val backPill = topNodes.firstOrNull { it.allLabels().any { l -> l.startsWith("From Main Chat") } }
            assertNotNull("Expected From {parent} back pill", backPill)
            assertAtLeast48Dp("ChatConsole ParentThreadBackPill", backPill!!.measuredRect(), fontScale)

            val editBannerCancel = topNodes.firstOrNull { "Cancel" in it.allLabels() && it.isInteractive() }
            assertNotNull("Expected edit-queued-prompt Cancel button", editBannerCancel)
            assertAtLeast48Dp("ChatConsole EditQueuedPromptBanner Cancel", editBannerCancel!!.measuredRect(), fontScale)

            val citationChips = topNodes.filter { node ->
                node.isInteractive() && node.allLabels().any { it.contains("example.com") || it.contains("w3.org") || it == "Spec" || it == "WCAG 2.2" }
            }
            assertTrue("Expected 2 WebCitationSourcesRow chips, found ${citationChips.size}", citationChips.size == 2)
            citationChips.forEach { chip ->
                assertAtLeast48Dp("WebCitationSourcesRow chip ${chip.describe()}", chip.measuredRect(), fontScale)
            }

            val queuePill = topNodes.firstOrNull { "Queue" in it.allLabels() && it.isInteractive() }
            assertNotNull("Expected offline Queue pill", queuePill)
            assertAtLeast48Dp("ChatConsole OfflineQueueActionPill", queuePill!!.measuredRect(), fontScale)

            val outboxRoot = renderTree(fontScale = fontScale) {
                OfflineOutboxDockTray(
                    isOffline = true,
                    isWaitingForNetwork = false,
                    isProjectMode = false,
                    queuedPrompts = sampleQueued,
                    editingPromptId = null,
                    onEdit = {},
                    onSendNow = {},
                    onCancel = {},
                )
            }
            val outboxNodes = outboxRoot.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

            val outboxHeader = outboxNodes.firstOrNull {
                it.isInteractive() && it.config.getOrNullCompat(SemanticsProperties.StateDescription) == "Expanded"
            }
            assertNotNull("Expected OfflineOutboxDockTray clickable header row", outboxHeader)
            assertAtLeast48Dp("OfflineOutboxDockTray header", outboxHeader!!.measuredRect(), fontScale)

            val outboxEdit = outboxNodes.firstOrNull { "Edit" in it.allLabels() && it.isInteractive() }
            val outboxSendNow = outboxNodes.firstOrNull { "Send now" in it.allLabels() && it.isInteractive() }
            val outboxCancel = outboxNodes.firstOrNull { "Cancel" in it.allLabels() && it.isInteractive() }
            assertNotNull("Expected OfflineOutboxDockTray Edit pill", outboxEdit)
            assertNotNull("Expected OfflineOutboxDockTray Send now pill", outboxSendNow)
            assertNotNull("Expected OfflineOutboxDockTray Cancel pill", outboxCancel)

            assertAtLeast48Dp("OfflineOutboxDockTray Edit", outboxEdit!!.measuredRect(), fontScale)
            assertAtLeast48Dp("OfflineOutboxDockTray Send now", outboxSendNow!!.measuredRect(), fontScale)
            assertAtLeast48Dp("OfflineOutboxDockTray Cancel", outboxCancel!!.measuredRect(), fontScale)

            assertNonOverlapping("Outbox header", outboxHeader.measuredRect(), "Outbox Edit", outboxEdit.measuredRect())
            assertNonOverlapping("Outbox Edit", outboxEdit.measuredRect(), "Outbox Send now", outboxSendNow.measuredRect())
            assertNonOverlapping("Outbox Send now", outboxSendNow.measuredRect(), "Outbox Cancel", outboxCancel.measuredRect())
        }
    }

    @Test
    fun markdownRichCardsSegmentedToggleAndCardActionPillMeet48DpWithoutOverlap() {
        for (fontScale in listOf(1.0f, 2.0f)) {
            val root = renderTree(fontScale = fontScale) {
                val colors = AgyntTheme.colors
                Column {
                    PreviewSourceSegmentedToggle(
                        showSource = false,
                        colors = colors,
                        onSelectPreview = {},
                        onSelectSource = {},
                    )
                    CardActionPill(
                        label = "Copy",
                        icon = Icons.Rounded.ContentCopy,
                        a11yDescription = "Copy code",
                        colors = colors,
                        onClick = {},
                    )
                }
            }
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

            val tabs = nodes.filter { it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Tab }
            assertTrue("Expected 2 SegmentPillButton tabs, found ${tabs.size}", tabs.size == 2)
            tabs.forEach { tab ->
                assertAtLeast48Dp("PreviewSourceSegmentedToggle ${tab.describe()}", tab.measuredRect(), fontScale)
            }
            assertNonOverlapping("Preview tab", tabs[0].measuredRect(), "Source tab", tabs[1].measuredRect())

            val copyPill = nodes.firstOrNull { "Copy code" in it.allLabels() }
            assertNotNull("Expected CardActionPill", copyPill)
            assertAtLeast48Dp("CardActionPill", copyPill!!.measuredRect(), fontScale)
        }
    }

    @Test
    fun shareIntakeSaveNotePillAndDestinationChipsMeet48Dp() {
        val payload = PendingSharePayload(
            text = "Shared snippet for accessibility test",
            subject = "Note",
        )
        val pinned = listOf(
            PinnedProjectRecord(
                projectId = "proj-1",
                hostId = "host-1",
                label = "Agynt",
                workspacePath = "/workspace/agynt",
                lastUsedAt = "2026-01-01T00:00:00Z",
            ),
        )

        for (fontScale in listOf(1.0f, 2.0f)) {
            val root = renderTree(fontScale = fontScale, viewportWidthDp = 480, viewportHeightDp = 1200) {
                ShareIntakeSheetContent(
                    payload = payload,
                    workspaceDir = File("/tmp"),
                    pinnedProjects = pinned,
                    hasActiveLocalChat = false,
                    showDragHandle = false,
                    onSend = { _, _, _, _ -> },
                    onQueueForLater = {},
                    onSaveToNotes = {},
                )
            }
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

            val saveNotePill = nodes.firstOrNull { "Save note" in it.allLabels() && it.isInteractive() }
            assertNotNull("Expected Save note pill", saveNotePill)
            assertAtLeast48Dp("ShareIntakeSheet Save note", saveNotePill!!.measuredRect(), fontScale)

            val radioChips = nodes.filter { it.config.getOrNullCompat(SemanticsProperties.Role) == Role.RadioButton }
            assertTrue("Expected at least 2 destination radio chips, found ${radioChips.size}", radioChips.size >= 2)
            radioChips.forEach { chip ->
                assertAtLeast48Dp("ShareIntakeSheet DestinationChip ${chip.describe()}", chip.measuredRect(), fontScale)
            }
            for (i in 0 until radioChips.lastIndex) {
                assertNonOverlapping(
                    "DestinationChip[$i]",
                    radioChips[i].measuredRect(),
                    "DestinationChip[${i + 1}]",
                    radioChips[i + 1].measuredRect(),
                )
            }
        }
    }

    @Test
    fun projectMemoryControlsMeet48DpWithoutOverlappingRowTapArea() {
        val brief = CompiledMemoryBrief(
            markdown = "# Memory",
            includedFiles = listOf("MEMORY.md", "USER.md"),
            charCount = 1200,
            maxChars = 4096,
            wasTruncated = false,
        )
        val facts = listOf(
            PendingMemoryFact(id = "f1", text = "Prefers Kotlin"),
            PendingMemoryFact(id = "f2", text = "Uses TalkBack"),
        )

        for (fontScale in listOf(1.0f, 2.0f)) {
            val root = renderTree(fontScale = fontScale, viewportWidthDp = 480, viewportHeightDp = 1200) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ProjectMemoryContextChipBar(
                        enabled = true,
                        selectedFiles = setOf("MEMORY.md"),
                        brief = brief,
                        isDistilling = false,
                        onOpenSheet = {},
                        onToggleEnabled = {},
                    )
                    SuggestedMemoryReviewCard(
                        facts = facts,
                        onApprove = { _, _ -> },
                        onDismiss = {},
                        onDismissAll = {},
                    )
                }
            }
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

            val openSheetRow = nodes.firstOrNull {
                it.config.getOrNullCompat(SemanticsActions.OnClick)?.label == "Manage project memory context"
            }
            val onOffButton = nodes.firstOrNull {
                it.isInteractive() && it.allLabels().any { l -> l.startsWith("Memory sharing On") || l == "On" }
            }
            assertNotNull("Expected ProjectMemoryStatusPill leading row target", openSheetRow)
            assertNotNull("Expected ProjectMemoryStatusPill On/Off target", onOffButton)
            assertAtLeast48Dp("ProjectMemoryStatusPill main row", openSheetRow!!.measuredRect(), fontScale)
            assertAtLeast48Dp("ProjectMemoryStatusPill On/Off button", onOffButton!!.measuredRect(), fontScale)
            assertNonOverlapping(
                "ProjectMemoryStatusPill main row",
                openSheetRow.measuredRect(),
                "ProjectMemoryStatusPill On/Off",
                onOffButton.measuredRect(),
            )

            val dismissAllBtn = nodes.firstOrNull { "Dismiss all suggestions" in it.allLabels() }
            assertNotNull("Expected Dismiss all suggestions icon button", dismissAllBtn)
            assertAtLeast48Dp("SuggestedMemoryReviewCard dismiss all", dismissAllBtn!!.measuredRect(), fontScale)
        }
    }
}
