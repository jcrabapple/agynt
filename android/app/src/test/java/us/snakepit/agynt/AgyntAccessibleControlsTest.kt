package us.snakepit.agynt

import android.app.Application
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.AgyntActionChip
import us.snakepit.agynt.ui.AgyntActionRow
import us.snakepit.agynt.ui.AgyntCheckboxRow
import us.snakepit.agynt.ui.AgyntOverlayScrim
import us.snakepit.agynt.ui.AgyntRadioRow
import us.snakepit.agynt.ui.AgyntSelectableChipRow
import us.snakepit.agynt.ui.AgyntSelectableTab
import us.snakepit.agynt.ui.AgyntSelectableTabBar
import us.snakepit.agynt.ui.AgyntSplitToggleRow
import us.snakepit.agynt.ui.AgyntToggleRow
import us.snakepit.agynt.ui.AgyntTouchTargets
import us.snakepit.agynt.ui.ExternalMcpServersCard
import us.snakepit.agynt.ui.PreviewSourceSegmentedToggle
import us.snakepit.agynt.ui.agyntExpandedStateDescription

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AgyntAccessibleControlsTest {

    private val controllers = mutableListOf<ActivityController<ComponentActivity>>()

    @After
    fun tearDown() {
        controllers.forEach { runCatching { it.pause().stop().destroy() } }
        controllers.clear()
        ShadowLooper.idleMainLooper()
    }

    private data class RenderedSemantics(
        val nodes: List<SemanticsNode>,
        val density: Float,
    )

    private fun renderAndCollectWithDensity(
        mergingEnabled: Boolean = true,
        content: @Composable () -> Unit,
    ): RenderedSemantics {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controllers += controller
        val activity = controller.get()
        activity.setContent {
            AgyntTheme {
                content()
            }
        }
        ShadowLooper.idleMainLooper()
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content)
        val composeView = findComposeView(contentRoot)
            ?: error("Expected ComposeView inside activity content")
        val rootForTest = (0 until composeView.childCount)
            .map { composeView.getChildAt(it) }
            .filterIsInstance<RootForTest>()
            .firstOrNull()
            ?: error("Expected RootForTest child inside ComposeView")
        val density = activity.resources.displayMetrics.density
        return RenderedSemantics(
            nodes = rootForTest.semanticsOwner.getAllSemanticsNodes(mergingEnabled = mergingEnabled),
            density = density,
        )
    }

    private fun renderAndCollectNodes(
        mergingEnabled: Boolean = true,
        content: @Composable () -> Unit,
    ): List<SemanticsNode> = renderAndCollectWithDensity(mergingEnabled, content).nodes

    private fun assertMinTouchTarget48Dp(node: SemanticsNode, density: Float, label: String) {
        val bounds = node.boundsInRoot
        val widthDp = bounds.width / density
        val heightDp = bounds.height / density
        val minDp = AgyntTouchTargets.MinSize.value
        assertTrue(
            "Expected $label width >= ${minDp}dp, was ${widthDp}dp (px=${bounds.width}, density=$density)",
            widthDp >= minDp - 0.5f,
        )
        assertTrue(
            "Expected $label height >= ${minDp}dp, was ${heightDp}dp (px=${bounds.height}, density=$density)",
            heightDp >= minDp - 0.5f,
        )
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

    private fun SemanticsNode.allTextAndDescriptions(): List<String> {
        val out = mutableListOf<String>()
        config.getOrNullCompat(SemanticsProperties.Text)?.forEach { out += it.text }
        config.getOrNullCompat(SemanticsProperties.ContentDescription)?.let { out += it }
        return out
    }

    @Test
    fun agyntToggleRowExposesMergedSwitchRoleAndToggleState() {
        val nodes = renderAndCollectNodes(mergingEnabled = true) {
            Column {
                AgyntToggleRow(checked = true, onCheckedChange = {}) {
                    Text("Auto-sync quota")
                }
                AgyntToggleRow(checked = false, onCheckedChange = {}) {
                    Text("Keepalive notifications")
                }
            }
        }

        val switchNodes = nodes.filter {
            it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Switch
        }
        assertEquals("Expected exactly two merged Switch nodes", 2, switchNodes.size)

        val autoSyncNode = switchNodes.first { "Auto-sync quota" in it.allTextAndDescriptions() }
        assertEquals(
            ToggleableState.On,
            autoSyncNode.config.getOrNullCompat(SemanticsProperties.ToggleableState),
        )

        val keepaliveNode = switchNodes.first { "Keepalive notifications" in it.allTextAndDescriptions() }
        assertEquals(
            ToggleableState.Off,
            keepaliveNode.config.getOrNullCompat(SemanticsProperties.ToggleableState),
        )
    }

    @Test
    fun agyntCheckboxRowExposesCheckboxRoleAndToggleState() {
        val nodes = renderAndCollectNodes(mergingEnabled = true) {
            Column {
                AgyntCheckboxRow(checked = true, onCheckedChange = {}) {
                    Checkbox(checked = true, onCheckedChange = null)
                    Text("GitHub skill")
                }
                AgyntCheckboxRow(checked = false, onCheckedChange = {}) {
                    Checkbox(checked = false, onCheckedChange = null)
                    Text("Linear skill")
                }
            }
        }

        val checkboxNodes = nodes.filter {
            it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Checkbox
        }
        assertEquals("Expected exactly two merged Checkbox nodes", 2, checkboxNodes.size)

        val checkedNode = checkboxNodes.first { "GitHub skill" in it.allTextAndDescriptions() }
        assertEquals(
            ToggleableState.On,
            checkedNode.config.getOrNullCompat(SemanticsProperties.ToggleableState),
        )

        val uncheckedNode = checkboxNodes.first { "Linear skill" in it.allTextAndDescriptions() }
        assertEquals(
            ToggleableState.Off,
            uncheckedNode.config.getOrNullCompat(SemanticsProperties.ToggleableState),
        )
    }

    @Test
    fun agyntSplitToggleRowSeparatesButtonBodyAndNamedSwitch() {
        val nodes = renderAndCollectNodes(mergingEnabled = true) {
            AgyntSplitToggleRow(
                checked = true,
                onCheckedChange = {},
                switchContentDescription = "Toggle GitHub MCP server",
                onRowClick = {},
                onClickLabel = "Edit server",
                stateDescription = agyntExpandedStateDescription(true),
            ) {
                Text("GitHub MCP")
            }
        }

        val bodyButton = nodes.firstOrNull {
            it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Button &&
                "GitHub MCP" in it.allTextAndDescriptions()
        }
        assertNotNull("Expected leading body node with Role.Button", bodyButton)
        assertEquals(
            "Edit server",
            bodyButton!!.config.getOrNullCompat(SemanticsActions.OnClick)?.label,
        )
        assertEquals(
            "Expanded",
            bodyButton.config.getOrNullCompat(SemanticsProperties.StateDescription),
        )

        val switchNode = nodes.firstOrNull {
            it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Switch &&
                "Toggle GitHub MCP server" in it.allTextAndDescriptions()
        }
        assertNotNull("Expected sibling Switch node with explicit contentDescription", switchNode)
        assertEquals(
            ToggleableState.On,
            switchNode!!.config.getOrNullCompat(SemanticsProperties.ToggleableState),
        )
    }

    @Test
    fun agyntSelectableTabBarAndTabsExposeSelectableGroupAndTabRole() {
        val nodes = renderAndCollectNodes(mergingEnabled = true) {
            AgyntSelectableTabBar {
                AgyntSelectableTab(selected = true, onClick = {}) {
                    Text("Chats")
                }
                AgyntSelectableTab(selected = false, onClick = {}) {
                    Text("Projects")
                }
                AgyntSelectableTab(selected = false, onClick = {}) {
                    Text("Mind")
                }
            }
        }

        assertTrue(
            "Expected SelectableGroup on AgyntSelectableTabBar",
            nodes.any { it.config.contains(SemanticsProperties.SelectableGroup) },
        )

        val tabs = nodes.filter { it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Tab }
        assertEquals("Expected 3 Tab nodes", 3, tabs.size)
        assertEquals(
            true,
            tabs.first { "Chats" in it.allTextAndDescriptions() }
                .config.getOrNullCompat(SemanticsProperties.Selected),
        )
        assertEquals(
            false,
            tabs.first { "Projects" in it.allTextAndDescriptions() }
                .config.getOrNullCompat(SemanticsProperties.Selected),
        )
    }

    @Test
    fun agyntActionRowAndActionChipExposeButtonRoleAndExpandedState() {
        val nodes = renderAndCollectNodes(mergingEnabled = true) {
            Column {
                AgyntActionRow(
                    onClick = {},
                    onClickLabel = "Toggle diagnostics",
                    stateDescription = agyntExpandedStateDescription(false),
                ) {
                    Text("Bootstrap diagnostics")
                }
                AgyntActionChip(
                    onClick = {},
                    onClickLabel = "Copy response",
                ) {
                    Text("Copy")
                }
            }
        }

        val rowNode = nodes.firstOrNull {
            it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Button &&
                "Bootstrap diagnostics" in it.allTextAndDescriptions()
        }
        assertNotNull("Expected AgyntActionRow button node", rowNode)
        assertEquals(
            "Collapsed",
            rowNode!!.config.getOrNullCompat(SemanticsProperties.StateDescription),
        )
        assertEquals(
            "Toggle diagnostics",
            rowNode.config.getOrNullCompat(SemanticsActions.OnClick)?.label,
        )

        val chipNode = nodes.firstOrNull {
            it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Button &&
                "Copy" in it.allTextAndDescriptions()
        }
        assertNotNull("Expected AgyntActionChip button node", chipNode)
        assertEquals(
            "Copy response",
            chipNode!!.config.getOrNullCompat(SemanticsActions.OnClick)?.label,
        )
    }

    @Test
    fun agyntRadioRowAndSelectableChipRowExposeSelectableGroupAndRadioRole() {
        val nodes = renderAndCollectNodes(mergingEnabled = true) {
            Column {
                Column(modifier = Modifier.selectableGroup()) {
                    AgyntRadioRow(selected = true, onClick = {}) {
                        Text("Default persona")
                    }
                    AgyntRadioRow(selected = false, onClick = {}) {
                        Text("Researcher")
                    }
                }
                AgyntSelectableChipRow(
                    items = listOf("Alpha", "Beta"),
                    isSelected = { it == "Beta" },
                    label = { it },
                    onSelect = {},
                )
            }
        }

        val selectableGroups = nodes.filter { it.config.contains(SemanticsProperties.SelectableGroup) }
        assertTrue("Expected at least 2 SelectableGroup containers", selectableGroups.size >= 2)

        val radioNodes = nodes.filter {
            it.config.getOrNullCompat(SemanticsProperties.Role) == Role.RadioButton
        }
        assertEquals("Expected 4 RadioButton nodes across AgyntRadioRow and AgyntSelectableChipRow", 4, radioNodes.size)
        assertEquals(
            true,
            radioNodes.first { "Default persona" in it.allTextAndDescriptions() }
                .config.getOrNullCompat(SemanticsProperties.Selected),
        )
        assertEquals(
            false,
            radioNodes.first { "Alpha" in it.allTextAndDescriptions() }
                .config.getOrNullCompat(SemanticsProperties.Selected),
        )
        assertEquals(
            true,
            radioNodes.first { "Beta" in it.allTextAndDescriptions() }
                .config.getOrNullCompat(SemanticsProperties.Selected),
        )
    }

    @Test
    fun agyntOverlayScrimExposesDismissButtonWithoutClickableSheetSurface() {
        val nodes = renderAndCollectNodes(mergingEnabled = true) {
            AgyntOverlayScrim(
                onDismiss = {},
                dismissLabel = "Dismiss share sheet",
            ) {
                Text("Share to Agynt")
            }
        }

        val scrimButton = nodes.firstOrNull {
            it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Button &&
                "Dismiss share sheet" in it.allTextAndDescriptions()
        }
        assertNotNull("Expected scrim node with Role.Button and dismiss label", scrimButton)

        val sheetTextNode = nodes.firstOrNull { "Share to Agynt" in it.allTextAndDescriptions() }
        assertNotNull("Expected sheet content text node", sheetTextNode)
        assertNull(
            "Sheet content container must not expose clickable semantics",
            sheetTextNode!!.config.getOrNullCompat(SemanticsActions.OnClick),
        )
        assertFalse(
            "Sheet content container must not expose Role.Button",
            sheetTextNode.config.getOrNullCompat(SemanticsProperties.Role) == Role.Button,
        )
    }

    @Test
    fun migratedExternalMcpServersCardExposesSplitToggleSemantics() {
        val server = McpServerRecord(
            serverId = "mcp-1",
            name = "Context7",
            transport = McpTransport.STREAMABLE_HTTP,
            endpointUrl = "https://example.com/mcp",
            enabled = true,
            createdAt = "2026-12-29T00:00:00Z",
            updatedAt = "2026-12-29T00:00:00Z",
        )
        val nodes = renderAndCollectNodes(mergingEnabled = true) {
            ExternalMcpServersCard(
                servers = listOf(server),
                runtimeAwake = false,
                configDirty = false,
                testInProgress = false,
                testResult = null,
                onLoadSecret = { us.snakepit.agynt.security.StoredMcpSecret() },
                onSaveServer = {},
                onToggleEnabled = { _, _ -> },
                onDeleteServer = {},
                onTestConnection = {},
                onClearTestResult = {},
                onImportServers = {},
                onReloadRuntime = {},
            )
        }

        val editRow = nodes.firstOrNull {
            it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Button &&
                it.allTextAndDescriptions().any { text -> text.contains("Context7") }
        }
        assertNotNull("Expected MCP server row body to expose Role.Button", editRow)

        val toggleSwitch = nodes.firstOrNull {
            it.config.getOrNullCompat(SemanticsProperties.Role) == Role.Switch &&
                it.allTextAndDescriptions().any { text -> text.contains("Context7") }
        }
        assertNotNull("Expected MCP server trailing Switch to expose Role.Switch with server name", toggleSwitch)
    }

    @Test
    fun hardenedSharedPrimitivesEnforce48DpBoundsEvenIfMinHeightIsUndersizedOrUnspecified() {
        val rendered = renderAndCollectWithDensity(mergingEnabled = true) {
            Column {
                AgyntActionChip(
                    onClick = {},
                    minHeight = Dp.Unspecified,
                    onClickLabel = "Copy snippet",
                    visualModifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(AgyntShapes.pill)
                        .background(Color.DarkGray),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("Copy")
                }
                AgyntActionRow(
                    onClick = {},
                    minHeight = 32.dp,
                    onClickLabel = "Inspect diff line",
                    visualModifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(AgyntShapes.pill)
                        .background(Color.DarkGray),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text("Diff line")
                }
                AgyntSelectableTabBar {
                    AgyntSelectableTab(
                        selected = true,
                        onClick = {},
                        minHeight = Dp.Unspecified,
                        visualModifier = Modifier
                            .heightIn(min = 26.dp)
                            .clip(AgyntShapes.pill)
                            .background(Color.DarkGray),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("Preview")
                    }
                    AgyntSelectableTab(
                        selected = false,
                        onClick = {},
                        minHeight = 30.dp,
                    ) {
                        Text("Source")
                    }
                }
                AgyntToggleRow(
                    checked = true,
                    onCheckedChange = {},
                    minHeight = Dp.Unspecified,
                ) {
                    Text("Compact toggle")
                }
                AgyntCheckboxRow(
                    checked = false,
                    onCheckedChange = {},
                    minHeight = 28.dp,
                ) {
                    Checkbox(checked = false, onCheckedChange = null)
                    Text("Compact checkbox")
                }
                AgyntRadioRow(
                    selected = true,
                    onClick = {},
                    minHeight = Dp.Unspecified,
                ) {
                    Text("Compact radio")
                }
            }
        }

        val labelsAndRoles = listOf(
            "Copy" to Role.Button,
            "Diff line" to Role.Button,
            "Preview" to Role.Tab,
            "Source" to Role.Tab,
            "Compact toggle" to Role.Switch,
            "Compact checkbox" to Role.Checkbox,
            "Compact radio" to Role.RadioButton,
        )

        labelsAndRoles.forEach { (label, expectedRole) ->
            val node = rendered.nodes.firstOrNull {
                it.config.getOrNullCompat(SemanticsProperties.Role) == expectedRole &&
                    label in it.allTextAndDescriptions()
            }
            assertNotNull("Expected $label with role $expectedRole", node)
            assertMinTouchTarget48Dp(node!!, rendered.density, label)
        }
    }

    @Test
    fun migratedMaterialButtonsAndSegmentedToggleMeet48DpBounds() {
        val rendered = renderAndCollectWithDensity(mergingEnabled = true) {
            Column {
                PreviewSourceSegmentedToggle(
                    showSource = false,
                    colors = AgyntTheme.colors,
                    onSelectPreview = {},
                    onSelectSource = {},
                )
                TextButton(
                    onClick = {},
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.defaultMinSize(
                        minWidth = AgyntTouchTargets.MinSize,
                        minHeight = AgyntTouchTargets.MinSize,
                    ),
                ) {
                    Text("Undo")
                }
                IconButton(
                    onClick = {},
                    modifier = Modifier.size(AgyntTouchTargets.MinSize),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = "Show changes",
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(
                    onClick = {},
                    modifier = Modifier.size(AgyntTouchTargets.MinSize),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close Memory Review",
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        val expectedNodes = listOf(
            "Preview" to Role.Tab,
            "Source" to Role.Tab,
            "Undo" to Role.Button,
            "Show changes" to Role.Button,
            "Close Memory Review" to Role.Button,
        )

        expectedNodes.forEach { (label, expectedRole) ->
            val node = rendered.nodes.firstOrNull {
                it.config.getOrNullCompat(SemanticsProperties.Role) == expectedRole &&
                    label in it.allTextAndDescriptions()
            }
            assertNotNull("Expected $label with role $expectedRole", node)
            assertMinTouchTarget48Dp(node!!, rendered.density, label)
        }
    }
}
