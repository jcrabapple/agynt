package us.snakepit.agynt.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.R
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpToolInfo
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.mcp.McpJsonImporter
import us.snakepit.agynt.mcp.McpTestResult
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

internal data class CommandArgsParseResult(
    val args: List<String>,
    val error: String? = null,
)

internal data class McpServerValidationResult(
    val nameError: String? = null,
    val endpointUrlError: String? = null,
    val commandError: String? = null,
    val argsError: String? = null,
    val parsedArgs: List<String> = emptyList(),
) {
    val isValidForTarget: Boolean
        get() = endpointUrlError == null && commandError == null && argsError == null

    val isValid: Boolean
        get() = nameError == null && isValidForTarget

    val firstError: String?
        get() = nameError ?: endpointUrlError ?: commandError ?: argsError
}

internal fun parseCommandArgsStrict(raw: String): CommandArgsParseResult {
    val out = mutableListOf<String>()
    val current = StringBuilder()
    var inQuotes: Char? = null
    var quoteStartPos = -1
    var escaped = false
    for (idx in raw.indices) {
        val ch = raw[idx]
        if (escaped) {
            current.append(ch)
            escaped = false
            continue
        }
        when {
            ch == '\\' && inQuotes != '\'' -> escaped = true
            inQuotes != null -> {
                if (ch == inQuotes) {
                    inQuotes = null
                    quoteStartPos = -1
                } else {
                    current.append(ch)
                }
            }
            ch == '"' || ch == '\'' -> {
                inQuotes = ch
                quoteStartPos = idx
            }
            ch.isWhitespace() -> {
                if (current.isNotEmpty()) {
                    out.add(current.toString())
                    current.clear()
                }
            }
            else -> current.append(ch)
        }
    }
    if (escaped) {
        return CommandArgsParseResult(out, "Trailing backslash in arguments.")
    }
    if (inQuotes != null) {
        val kind = if (inQuotes == '"') "double" else "single"
        return CommandArgsParseResult(out, "Unterminated $kind quote at character ${quoteStartPos + 1}.")
    }
    if (current.isNotEmpty()) out.add(current.toString())
    return CommandArgsParseResult(out, null)
}

internal fun validateMcpServerDraft(
    name: String,
    transport: McpTransport,
    endpointUrl: String,
    command: String,
    argsText: String,
): McpServerValidationResult {
    val cleanName = name.trim()
    val nameError = when {
        cleanName.isEmpty() -> "Server name is required."
        McpConfigRegistrar.isReservedServerName(cleanName) ->
            "'${McpConfigRegistrar.SERVER_NAME}' is reserved for Phone Tools."
        else -> null
    }
    return if (transport == McpTransport.STDIO) {
        val cleanCmd = command.trim()
        val cmdError = when {
            cleanCmd.isEmpty() -> "Command is required (e.g. npx or python3)."
            cleanCmd.any { it.isWhitespace() } -> "Enter only the executable name; put arguments below."
            else -> null
        }
        val parsed = parseCommandArgsStrict(argsText)
        McpServerValidationResult(
            nameError = nameError,
            commandError = cmdError,
            argsError = parsed.error,
            parsedArgs = parsed.args,
        )
    } else {
        val cleanUrl = endpointUrl.trim()
        val parsedUrl = cleanUrl.toHttpUrlOrNull()
        val urlError = when {
            cleanUrl.isEmpty() -> "Endpoint URL is required."
            cleanUrl.any { it.isWhitespace() } -> "Endpoint URL cannot contain spaces."
            parsedUrl == null || (parsedUrl.scheme != "http" && parsedUrl.scheme != "https") ->
                "Enter a valid http:// or https:// URL."
            else -> null
        }
        McpServerValidationResult(
            nameError = nameError,
            endpointUrlError = urlError,
        )
    }
}

private data class SecretKeyValueRow(
    val key: String = "",
    val valueState: TextFieldState = TextFieldState(),
    val revealed: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExternalMcpServersCard(
    servers: List<McpServerRecord>,
    runtimeAwake: Boolean,
    configDirty: Boolean,
    testInProgress: Boolean,
    testResult: McpTestResult?,
    onLoadSecret: suspend (String) -> StoredMcpSecret,
    onSaveServer: (McpServerDraft) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onDeleteServer: (String) -> Unit,
    onTestConnection: (McpServerDraft) -> Unit,
    onClearTestResult: () -> Unit,
    onImportServers: (List<ParsedMcpServer>) -> Unit,
    onReloadRuntime: () -> Unit,
    onToggleTool: (serverId: String, toolName: String, enabled: Boolean) -> Unit = { _, _, _ -> },
    onSetAllToolsEnabled: (serverId: String, enabled: Boolean) -> Unit = { _, _ -> },
    statusMessage: String? = null,
    onConsumeStatusMessage: () -> Unit = {},
) {
    val colors = AgyntTheme.colors
    val scope = rememberCoroutineScope()
    var loadSecretJob by remember { mutableStateOf<Job?>(null) }
    var showEditorSheet by rememberSaveable { mutableStateOf(false) }
    var editingServerId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingServer = editingServerId?.let { id -> servers.firstOrNull { it.serverId == id } }
    var editingSecret by remember { mutableStateOf(StoredMcpSecret()) }
    var showImportSheet by rememberSaveable { mutableStateOf(false) }
    var awaitingSave by remember { mutableStateOf(false) }
    var saveError by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(editingServerId, showEditorSheet) {
        val id = editingServerId
        if (showEditorSheet && id != null && editingSecret == StoredMcpSecret()) {
            editingSecret = onLoadSecret(id)
        }
    }

    LaunchedEffect(statusMessage, awaitingSave) {
        val msg = statusMessage?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (!awaitingSave) return@LaunchedEffect
        if (msg.startsWith("Added MCP server ") || msg.startsWith("Updated MCP server ")) {
            awaitingSave = false
            saveError = null
            showEditorSheet = false
            editingServerId = null
            onClearTestResult()
        } else {
            awaitingSave = false
            saveError = msg
            onConsumeStatusMessage()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = stringResource(R.string.mcp_servers_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.mcp_servers_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkMuted,
                )
            }
            TextButton(
                onClick = { showImportSheet = true },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.mcp_import_json), color = colors.signalSky)
            }
        }

        // Server List
        if (servers.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumWell)
                    .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                    .padding(12.dp),
            ) {
                Text(
                    text = "No external MCP servers configured. Add a Streamable HTTP, SSE, or STDIO server, or import a mcpServers JSON snippet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                servers.forEach { server ->
                    ExternalMcpServerRow(
                        server = server,
                        onClick = {
                            loadSecretJob?.cancel()
                            loadSecretJob = scope.launch {
                                val loaded = onLoadSecret(server.serverId)
                                editingServerId = server.serverId
                                editingSecret = loaded
                                saveError = null
                                onClearTestResult()
                                showEditorSheet = true
                            }
                        },
                        onToggleEnabled = { enabled -> onToggleEnabled(server.serverId, enabled) },
                        onToggleTool = { toolName, enabled -> onToggleTool(server.serverId, toolName, enabled) },
                        onSetAllToolsEnabled = { enabled -> onSetAllToolsEnabled(server.serverId, enabled) },
                    )
                }
            }
        }

        // Inline Reload Runtime Banner
        if (runtimeAwake && configDirty) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.signalCrimsonDim)
                    .border(1.dp, colors.signalCrimson.copy(alpha = 0.35f), AgyntShapes.compactRow)
                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = colors.signalCrimson,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.mcp_reload_required),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkPrimary,
                    )
                }
                TextButton(
                    onClick = onReloadRuntime,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.mcp_reload_action), color = colors.signalCrimson)
                }
            }
        }

        // Full-width Primary Button
        Button(
            onClick = {
                editingServerId = null
                editingSecret = StoredMcpSecret()
                saveError = null
                onClearTestResult()
                showEditorSheet = true
            },
            shape = AgyntShapes.pill,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.mcp_add_server))
        }
    }

    if (showEditorSheet) {
        McpServerEditorSheet(
            existing = editingServer,
            initialSecret = editingSecret,
            testInProgress = testInProgress,
            testResult = testResult,
            isSaving = awaitingSave,
            saveError = saveError,
            onDismiss = {
                if (!awaitingSave) {
                    showEditorSheet = false
                    editingServerId = null
                    saveError = null
                    onClearTestResult()
                }
            },
            onTestConnection = onTestConnection,
            onClearTestResult = {
                saveError = null
                onClearTestResult()
            },
            onSave = { draft ->
                saveError = null
                awaitingSave = true
                onSaveServer(draft)
            },
            onDelete = { serverId ->
                awaitingSave = false
                saveError = null
                onDeleteServer(serverId)
                showEditorSheet = false
                editingServerId = null
                onClearTestResult()
            },
        )
    }

    if (showImportSheet) {
        McpJsonImportSheet(
            onDismiss = { showImportSheet = false },
            onConfirmImport = { parsed ->
                onImportServers(parsed)
                showImportSheet = false
            },
        )
    }
}

@Composable
private fun ExternalMcpServerRow(
    server: McpServerRecord,
    onClick: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleTool: (toolName: String, enabled: Boolean) -> Unit,
    onSetAllToolsEnabled: (enabled: Boolean) -> Unit,
) {
    val colors = AgyntTheme.colors
    var expanded by rememberSaveable(server.serverId) { mutableStateOf(false) }
    val hasDiscoveredTools = server.discoveredTools.isNotEmpty()
    val statusDotColor = when {
        !server.enabled -> colors.inkMuted
        server.lastTestStatus == McpServerRecord.TEST_STATUS_OK -> colors.signalEmerald
        server.lastTestStatus == McpServerRecord.TEST_STATUS_ERROR -> colors.signalCrimson
        else -> colors.inkMuted
    }
    val statusText = when {
        !server.enabled -> "Disabled · Tap to configure"
        server.lastTestStatus == McpServerRecord.TEST_STATUS_OK -> {
            if (hasDiscoveredTools) {
                val total = server.discoveredTools.size
                val suffix = if (total == 1) "tool" else "tools"
                "Connected · ${server.enabledToolCount} of $total $suffix enabled"
            } else {
                server.lastTestMessage
                    ?: server.toolCount?.let { count ->
                        val suffix = if (count == 1) "tool" else "tools"
                        "Connected · $count $suffix"
                    }
                    ?: "Connected"
            }
        }
        server.lastTestStatus == McpServerRecord.TEST_STATUS_ERROR -> {
            server.lastTestMessage ?: "Connection failed · Tap to edit"
        }
        else -> "Not yet tested · Tap to configure"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumRaised),
    ) {
        AgyntSplitToggleRow(
            checked = server.enabled,
            onCheckedChange = onToggleEnabled,
            switchContentDescription = "Enable ${server.name}",
            onRowClick = onClick,
            onClickLabel = "Configure ${server.name}",
            bodyPadding = PaddingValues(
                start = 14.dp,
                top = 12.dp,
                bottom = if (hasDiscoveredTools) 4.dp else 12.dp,
                end = 10.dp,
            ),
            trailingPadding = PaddingValues(end = 14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = server.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    TransportBadge(transport = server.transport)
                }
                if (server.summaryTarget.isNotBlank()) {
                    Text(
                        text = server.summaryTarget,
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!hasDiscoveredTools) {
                    McpServerStatusLine(
                        serverName = server.name,
                        lastTestStatus = server.lastTestStatus,
                        statusText = statusText,
                        statusDotColor = statusDotColor,
                    )
                }
            }
        }

        if (hasDiscoveredTools) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) {
                        stateDescription = agyntExpandedStateDescription(expanded)
                    }
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Collapse tools for ${server.name}" else "Expand tools for ${server.name}",
                        onClick = { expanded = !expanded },
                    )
                    .padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                McpServerStatusLine(
                    serverName = server.name,
                    lastTestStatus = server.lastTestStatus,
                    statusText = statusText,
                    statusDotColor = statusDotColor,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }

            AnimatedVisibility(visible = expanded) {
                McpToolChecklist(
                    tools = server.discoveredTools,
                    disabledTools = server.disabledToolSet,
                    onToggleTool = onToggleTool,
                    onSetAllEnabled = onSetAllToolsEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun McpServerStatusLine(
    serverName: String,
    lastTestStatus: String?,
    statusText: String,
    statusDotColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(statusDotColor),
        )
        val probeSeverity = when (lastTestStatus) {
            McpServerRecord.TEST_STATUS_ERROR -> NoticeSeverity.ERROR
            McpServerRecord.TEST_STATUS_OK -> NoticeSeverity.SUCCESS
            else -> null
        }
        val debouncedProbeStatus = rememberDebouncedStatusAnnouncement(
            rawStatus = if (probeSeverity != null) "$serverName: $statusText" else "",
            immediatePredicate = { probeSeverity == NoticeSeverity.ERROR },
        )
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelSmall,
            color = statusDotColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (probeSeverity != null) {
                Modifier.noticeLiveRegion(
                    severity = probeSeverity,
                    announcement = debouncedProbeStatus,
                )
            } else {
                Modifier
            },
        )
    }
}

@Composable
private fun McpToolChecklist(
    tools: List<McpToolInfo>,
    disabledTools: Set<String>,
    onToggleTool: (toolName: String, enabled: Boolean) -> Unit,
    onSetAllEnabled: (enabled: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val enabledCount = tools.count { it.name !in disabledTools }
    Row(
        modifier = modifier.height(IntrinsicSize.Min),
    ) {
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(colors.hairline),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Tools ($enabledCount/${tools.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = { onSetAllEnabled(true) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = "Enable all",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.signalSky,
                        )
                    }
                    TextButton(
                        onClick = { onSetAllEnabled(false) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = "Disable all",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.signalSky,
                        )
                    }
                }
            }

            tools.forEachIndexed { index, tool ->
                if (index > 0) {
                    HorizontalDivider(
                        color = colors.hairline.copy(alpha = 0.5f),
                        thickness = 1.dp,
                    )
                }
                val isToolEnabled = tool.name !in disabledTools
                AgyntToggleRow(
                    checked = isToolEnabled,
                    onCheckedChange = { checked -> onToggleTool(tool.name, checked) },
                    contentPadding = PaddingValues(vertical = 8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = tool.name,
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (tool.description.isNotBlank()) {
                            Text(
                                text = tool.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TransportBadge(transport: McpTransport) {
    val colors = AgyntTheme.colors
    val (bg, fg) = when (transport) {
        McpTransport.STREAMABLE_HTTP -> colors.signalSkyDim to colors.signalSky
        McpTransport.SSE -> colors.signalVioletDim to colors.signalViolet
        McpTransport.STDIO -> colors.stratumElevated to colors.inkSecondary
    }
    Box(
        modifier = Modifier
            .clip(AgyntShapes.pill)
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = transport.displayLabel,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun McpServerEditorSheet(
    existing: McpServerRecord?,
    initialSecret: StoredMcpSecret,
    testInProgress: Boolean,
    testResult: McpTestResult?,
    isSaving: Boolean,
    saveError: String?,
    onDismiss: () -> Unit,
    onTestConnection: (McpServerDraft) -> Unit,
    onClearTestResult: () -> Unit,
    onSave: (McpServerDraft) -> Unit,
    onDelete: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    val draftKey = existing?.serverId ?: "__new__"
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    var name by rememberSaveable(draftKey) { mutableStateOf(existing?.name.orEmpty()) }
    var transportName by rememberSaveable(draftKey) { mutableStateOf((existing?.transport ?: McpTransport.STREAMABLE_HTTP).name) }
    val transport = McpTransport.entries.firstOrNull { it.name == transportName } ?: McpTransport.STREAMABLE_HTTP
    var endpointUrl by rememberSaveable(draftKey) { mutableStateOf(existing?.endpointUrl.orEmpty()) }
    var command by rememberSaveable(draftKey) { mutableStateOf(existing?.command.orEmpty()) }
    var argsText by rememberSaveable(draftKey) { mutableStateOf(formatCommandArgs(existing?.args.orEmpty())) }
    val bearerTokenState = remember(draftKey, initialSecret.bearerToken) {
        TextFieldState(initialText = initialSecret.bearerToken.orEmpty())
    }
    var bearerRevealed by rememberSaveable(draftKey) { mutableStateOf(false) }
    var showDeleteConfirm by rememberSaveable(draftKey) { mutableStateOf(false) }
    var attemptedSubmit by rememberSaveable(draftKey) { mutableStateOf(false) }
    var attemptedTest by rememberSaveable(draftKey) { mutableStateOf(false) }
    var nameTouched by rememberSaveable(draftKey) { mutableStateOf(false) }
    var targetTouched by rememberSaveable(draftKey) { mutableStateOf(false) }
    var argsTouched by rememberSaveable(draftKey) { mutableStateOf(false) }
    var disabledTools by rememberSaveable(draftKey) { mutableStateOf(existing?.disabledTools.orEmpty()) }
    val previewTools = when {
        testResult != null && testResult.success && testResult.toolCount != null -> testResult.discoveredTools
        else -> existing?.discoveredTools.orEmpty()
    }

    LaunchedEffect(bearerTokenState) {
        snapshotFlow { bearerTokenState.text.toString() }
            .drop(1)
            .collect { onClearTestResult() }
    }

    val headerRows = remember(draftKey, initialSecret.headers) {
        mutableStateListOf<SecretKeyValueRow>().apply {
            initialSecret.headers.forEach { (k, v) ->
                add(SecretKeyValueRow(key = k, valueState = TextFieldState(initialText = v), revealed = false))
            }
        }
    }
    val envRows = remember(draftKey, initialSecret.env) {
        mutableStateListOf<SecretKeyValueRow>().apply {
            initialSecret.env.forEach { (k, v) ->
                add(SecretKeyValueRow(key = k, valueState = TextFieldState(initialText = v), revealed = false))
            }
        }
    }

    val validation = remember(name, transport, endpointUrl, command, argsText) {
        validateMcpServerDraft(
            name = name,
            transport = transport,
            endpointUrl = endpointUrl,
            command = command,
            argsText = argsText,
        )
    }

    fun buildDraft(): McpServerDraft = McpServerDraft(
        serverId = existing?.serverId,
        name = name.trim(),
        transport = transport,
        endpointUrl = endpointUrl.trim(),
        command = command.trim(),
        args = validation.parsedArgs,
        bearerToken = bearerTokenState.text.toString(),
        headers = headerRows
            .mapNotNull { row ->
                val k = row.key.trim()
                if (k.isEmpty()) null else k to row.valueState.text.toString()
            }
            .toMap(linkedMapOf()),
        env = envRows
            .mapNotNull { row ->
                val k = row.key.trim()
                if (k.isEmpty()) null else k to row.valueState.text.toString()
            }
            .toMap(linkedMapOf()),
        enabled = existing?.enabled ?: true,
        lastTestResult = testResult,
        discoveredTools = previewTools,
        disabledTools = disabledTools,
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (existing == null) "Add External MCP Server" else "Edit MCP Server",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )

            val showNameError = (nameTouched || attemptedSubmit || McpConfigRegistrar.isReservedServerName(name)) &&
                validation.nameError != null
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    nameTouched = true
                    onClearTestResult()
                },
                label = { Text("Server Name") },
                placeholder = { Text("e.g. GitHub MCP") },
                isError = showNameError,
                supportingText = validation.nameError?.takeIf { showNameError }?.let { msg ->
                    { Text(msg, color = colors.signalCrimson) }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            // Transport Selector
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Transport",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    McpTransport.entries.forEach { option ->
                        FilterChip(
                            selected = transport == option,
                            onClick = {
                                if (transport != option) {
                                    transportName = option.name
                                    onClearTestResult()
                                }
                            },
                            label = { Text(option.displayLabel) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }

            if (transport == McpTransport.STDIO) {
                val showCmdError = (targetTouched || attemptedSubmit || attemptedTest) && validation.commandError != null
                OutlinedTextField(
                    value = command,
                    onValueChange = {
                        command = it
                        targetTouched = true
                        onClearTestResult()
                    },
                    label = { Text("Command") },
                    placeholder = { Text("npx") },
                    isError = showCmdError,
                    supportingText = validation.commandError?.takeIf { showCmdError }?.let { msg ->
                        { Text(msg, color = colors.signalCrimson) }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val showArgsError = (argsTouched || attemptedSubmit || attemptedTest) && validation.argsError != null
                OutlinedTextField(
                    value = argsText,
                    onValueChange = {
                        argsText = it
                        argsTouched = true
                        onClearTestResult()
                    },
                    label = { Text("Arguments (space-separated)") },
                    placeholder = { Text("-y @modelcontextprotocol/server-postgres") },
                    isError = showArgsError,
                    supportingText = validation.argsError?.takeIf { showArgsError }?.let { msg ->
                        { Text(msg, color = colors.signalCrimson) }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SecretKeyValueEditorSection(
                    title = "Environment Variables (Keystore-encrypted)",
                    keyLabel = "Variable",
                    valueLabel = "Secret Value",
                    addButtonLabel = "Add Env Var",
                    rows = envRows,
                    onMutated = onClearTestResult,
                )
            } else {
                val showUrlError = (targetTouched || attemptedSubmit || attemptedTest) && validation.endpointUrlError != null
                OutlinedTextField(
                    value = endpointUrl,
                    onValueChange = {
                        endpointUrl = it
                        targetTouched = true
                        onClearTestResult()
                    },
                    label = { Text("Endpoint URL") },
                    placeholder = {
                        Text(
                            if (transport == McpTransport.SSE) "https://mcp.example.com/sse"
                            else "https://api.example.com/mcp",
                        )
                    },
                    isError = showUrlError,
                    supportingText = validation.endpointUrlError?.takeIf { showUrlError }?.let { msg ->
                        { Text(msg, color = colors.signalCrimson) }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedSecureTextField(
                    state = bearerTokenState,
                    label = { Text("Bearer Token (optional, Keystore-encrypted)") },
                    textObfuscationMode = if (bearerRevealed) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(
                            onClick = { bearerRevealed = !bearerRevealed },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = if (bearerRevealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (bearerRevealed) "Hide token" else "Reveal token",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                SecretKeyValueEditorSection(
                    title = "Custom HTTP Headers (Keystore-encrypted)",
                    keyLabel = "Header Name",
                    valueLabel = "Header Value",
                    addButtonLabel = "Add Header",
                    rows = headerRows,
                    onMutated = onClearTestResult,
                )
            }

            // Test Connection Button + Result
            OutlinedButton(
                onClick = {
                    attemptedTest = true
                    if (!validation.isValidForTarget) return@OutlinedButton
                    onTestConnection(buildDraft())
                },
                enabled = !testInProgress && !isSaving,
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                if (testInProgress) {
                    val testingAnnouncement = rememberDebouncedStatusAnnouncement(
                        rawStatus = "Testing MCP server connection…",
                    )
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Testing Connection...",
                        modifier = Modifier.statusLiveRegion(announcement = testingAnnouncement),
                    )
                } else {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Test Connection")
                }
            }

            if (testResult != null) {
                val bg = if (testResult.success) colors.signalEmeraldDim else colors.signalCrimsonDim
                val fg = if (testResult.success) colors.signalEmerald else colors.signalCrimson
                AccessibleStatusBanner(
                    severity = if (testResult.success) NoticeSeverity.SUCCESS else NoticeSeverity.ERROR,
                    containerColor = bg,
                    contentPadding = PaddingValues(12.dp),
                ) {
                    Text(
                        text = testResult.message,
                        style = MaterialTheme.typography.labelMedium,
                        color = fg,
                    )
                }
            }

            if (previewTools.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumRaised)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    McpToolChecklist(
                        tools = previewTools,
                        disabledTools = disabledTools.toSet(),
                        onToggleTool = { toolName, enabled ->
                            disabledTools = if (enabled) {
                                disabledTools.filterNot { it == toolName }
                            } else {
                                (disabledTools + toolName).distinct()
                            }
                        },
                        onSetAllEnabled = { enabled ->
                            disabledTools = if (enabled) {
                                emptyList()
                            } else {
                                previewTools.map { it.name }.distinct()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            val inlineSaveError = saveError ?: if (attemptedSubmit && !validation.isValid) {
                validation.firstError
            } else {
                null
            }
            if (!inlineSaveError.isNullOrBlank()) {
                AccessibleStatusBanner(
                    severity = NoticeSeverity.ERROR,
                    containerColor = colors.signalCrimsonDim,
                    contentPadding = PaddingValues(12.dp),
                ) {
                    Text(
                        text = inlineSaveError,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.signalCrimson,
                    )
                }
            }

            // Save Button
            Button(
                onClick = {
                    attemptedSubmit = true
                    if (!validation.isValid) return@Button
                    onSave(buildDraft())
                },
                enabled = !isSaving,
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    when {
                        isSaving -> stringResource(R.string.action_saving)
                        existing == null -> "Save Server"
                        else -> "Save Changes"
                    },
                )
            }

            if (existing != null) {
                TextButton(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = null,
                        tint = colors.signalCrimson,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.delete_mcp_server_action), color = colors.signalCrimson)
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }

    if (showDeleteConfirm && existing != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = colors.stratumRaised,
            title = { Text(stringResource(R.string.delete_mcp_server_title), color = colors.inkPrimary) },
            text = {
                Text(
                    "Remove \"${existing.name}\", delete its Keystore-encrypted credentials, and omit it from runtime mcp_config.json.",
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete(existing.serverId)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_delete), color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }
}

@Composable
private fun SecretKeyValueEditorSection(
    title: String,
    keyLabel: String,
    valueLabel: String,
    addButtonLabel: String,
    rows: MutableList<SecretKeyValueRow>,
    onMutated: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPrimary,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            TextButton(
                onClick = { rows.add(SecretKeyValueRow()) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(addButtonLabel, color = colors.signalSky)
            }
        }
        rows.forEachIndexed { idx, row ->
            LaunchedEffect(row.valueState) {
                snapshotFlow { row.valueState.text.toString() }
                    .drop(1)
                    .collect { onMutated() }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = row.key,
                    onValueChange = {
                        rows[idx] = row.copy(key = it)
                        onMutated()
                    },
                    label = { Text(keyLabel) },
                    singleLine = true,
                    modifier = Modifier.weight(0.42f),
                )
                OutlinedSecureTextField(
                    state = row.valueState,
                    label = { Text(valueLabel) },
                    textObfuscationMode = if (row.revealed) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(
                            onClick = { rows[idx] = row.copy(revealed = !row.revealed) },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = if (row.revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (row.revealed) "Hide value" else "Reveal value",
                            )
                        }
                    },
                    modifier = Modifier.weight(0.58f),
                )
                IconButton(
                    onClick = {
                        rows.removeAt(idx)
                        onMutated()
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = "Remove",
                        tint = colors.signalCrimson,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun McpJsonImportSheet(
    onDismiss: () -> Unit,
    onConfirmImport: (List<ParsedMcpServer>) -> Unit,
) {
    val colors = AgyntTheme.colors
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    var rawJson by rememberSaveable { mutableStateOf("") }
    val parsedResult = remember(rawJson) {
        if (rawJson.isBlank()) null else McpJsonImporter.parse(rawJson)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Import MCP Servers JSON",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Paste a mcpServers block from Kelivo, Hermes Agent, or Claude Desktop. Secrets are encrypted in Android Keystore and mirrored (0600) to agy's runtime mcp_config.json only while enabled (omitted when disabled or deleted).",
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )
            OutlinedTextField(
                value = rawJson,
                onValueChange = { rawJson = it },
                label = { Text("mcpServers JSON") },
                placeholder = {
                    Text(
                        """{"mcpServers": {"github": {"serverUrl": "https://api.githubcopilot.com/mcp", "headers": {"Authorization": "Bearer ..."}}}}""",
                        style = AgyntTextStyles.monoMicro,
                    )
                },
                textStyle = AgyntTextStyles.monoMicro,
                minLines = 6,
                maxLines = 12,
                modifier = Modifier.fillMaxWidth(),
            )

            if (parsedResult != null) {
                if (parsedResult.error != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.signalCrimsonDim)
                            .padding(12.dp),
                    ) {
                        Text(
                            text = parsedResult.error,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalCrimson,
                        )
                    }
                }
                if (parsedResult.skippedReasons.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.signalAmberDim)
                            .padding(12.dp),
                    ) {
                        Text(
                            text = parsedResult.skippedReasons.joinToString("\n"),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalAmber,
                        )
                    }
                }
                if (parsedResult.servers.isNotEmpty()) {
                    val stdioWarning = stdioImportWarningFor(parsedResult.servers)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Preview (${parsedResult.servers.size} server${if (parsedResult.servers.size == 1) "" else "s"})",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkPrimary,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (stdioWarning != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.signalAmberDim)
                                    .border(1.dp, colors.signalAmber.copy(alpha = 0.45f), AgyntShapes.compactRow)
                                    .padding(12.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = colors.signalAmber,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stdioWarning,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.signalAmber,
                                )
                            }
                        }
                        parsedResult.servers.forEach { srv ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.stratumRaised)
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = srv.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.inkPrimary,
                                    )
                                    TransportBadge(transport = srv.transport)
                                }
                                val target = srv.endpointUrl
                                    ?: listOfNotNull(srv.command).plus(srv.args).joinToString(" ")
                                Text(
                                    text = target,
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (srv.transport == McpTransport.STDIO) {
                                    Text(
                                        text = "Runs local command \"${srv.command.orEmpty()}\" inside Agynt Linux runtime",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.signalAmber,
                                    )
                                }
                                if (srv.secretCount > 0) {
                                    Text(
                                        text = "${srv.secretCount} secret field(s) encrypted in Keystore · mirrored (0600) while enabled",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.signalEmerald,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Button(
                onClick = {
                    val serversToImport = parsedResult?.servers.orEmpty()
                    if (serversToImport.isNotEmpty()) {
                        onConfirmImport(serversToImport)
                    }
                },
                enabled = parsedResult != null && parsedResult.servers.isNotEmpty(),
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                val count = parsedResult?.servers?.size ?: 0
                Text(if (count > 0) "Import $count Server${if (count == 1) "" else "s"}" else "Import")
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}

internal fun stdioImportWarningFor(servers: List<ParsedMcpServer>): String? {
    val stdioServers = servers.filter { it.transport == McpTransport.STDIO }
    if (stdioServers.isEmpty()) return null
    val names = stdioServers.joinToString(", ") { it.name }
    val verb = if (stdioServers.size == 1) "executes a local program" else "execute local programs"
    return "Local command execution warning: $names $verb inside the Agynt Linux runtime with access to workspace files and enabled MCP config."
}

private fun formatCommandArgs(args: List<String>): String =
    args.joinToString(" ") { arg ->
        if (arg.isEmpty() || arg.any { it.isWhitespace() || it == '"' || it == '\'' }) {
            "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        } else {
            arg
        }
    }

private fun parseCommandArgs(raw: String): List<String> = parseCommandArgsStrict(raw).args
