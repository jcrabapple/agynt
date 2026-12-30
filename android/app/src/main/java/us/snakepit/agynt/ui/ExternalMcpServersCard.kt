package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.mcp.McpJsonImporter
import us.snakepit.agynt.mcp.McpTestResult
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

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
) {
    val colors = AgyntTheme.colors
    val scope = rememberCoroutineScope()
    var loadSecretJob by remember { mutableStateOf<Job?>(null) }
    var showEditorSheet by remember { mutableStateOf(false) }
    var editingServer by remember { mutableStateOf<McpServerRecord?>(null) }
    var editingSecret by remember { mutableStateOf(StoredMcpSecret()) }
    var showImportSheet by remember { mutableStateOf(false) }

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
                    text = "External MCP Servers",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                )
                Text(
                    text = "Keystore-encrypted · mirrored (0600) while enabled",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkMuted,
                )
            }
            TextButton(
                onClick = { showImportSheet = true },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Import JSON", color = colors.signalSky)
            }
        }

        // Server List
        if (servers.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumRaised)
                    .padding(14.dp),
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
                                editingServer = server
                                editingSecret = loaded
                                onClearTestResult()
                                showEditorSheet = true
                            }
                        },
                        onToggleEnabled = { enabled -> onToggleEnabled(server.serverId, enabled) },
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
                        text = "Config changed — reload runtime to apply",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkPrimary,
                    )
                }
                TextButton(
                    onClick = onReloadRuntime,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Reload", color = colors.signalCrimson)
                }
            }
        }

        // Full-width Primary Button
        Button(
            onClick = {
                editingServer = null
                editingSecret = StoredMcpSecret()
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
            Text("Add MCP Server")
        }
    }

    if (showEditorSheet) {
        McpServerEditorSheet(
            existing = editingServer,
            initialSecret = editingSecret,
            testInProgress = testInProgress,
            testResult = testResult,
            onDismiss = {
                showEditorSheet = false
                onClearTestResult()
            },
            onTestConnection = onTestConnection,
            onClearTestResult = onClearTestResult,
            onSave = { draft ->
                onSaveServer(draft)
                showEditorSheet = false
                onClearTestResult()
            },
            onDelete = { serverId ->
                onDeleteServer(serverId)
                showEditorSheet = false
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
) {
    val colors = AgyntTheme.colors
    val statusDotColor = when {
        !server.enabled -> colors.inkMuted
        server.lastTestStatus == McpServerRecord.TEST_STATUS_OK -> colors.signalEmerald
        server.lastTestStatus == McpServerRecord.TEST_STATUS_ERROR -> colors.signalCrimson
        else -> colors.inkMuted
    }
    val statusText = when {
        !server.enabled -> "Disabled · Tap to test"
        server.lastTestStatus == McpServerRecord.TEST_STATUS_OK -> {
            server.lastTestMessage
                ?: server.toolCount?.let { count ->
                    val suffix = if (count == 1) "tool" else "tools"
                    "Connected · $count $suffix"
                }
                ?: "Connected"
        }
        server.lastTestStatus == McpServerRecord.TEST_STATUS_ERROR -> {
            server.lastTestMessage ?: "Connection failed · Tap to edit"
        }
        else -> "Untested · Tap to test"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumRaised)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(statusDotColor),
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusDotColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Switch(
            checked = server.enabled,
            onCheckedChange = onToggleEnabled,
        )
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
    onDismiss: () -> Unit,
    onTestConnection: (McpServerDraft) -> Unit,
    onClearTestResult: () -> Unit,
    onSave: (McpServerDraft) -> Unit,
    onDelete: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    var name by remember(existing?.serverId) { mutableStateOf(existing?.name.orEmpty()) }
    var transport by remember(existing?.serverId) { mutableStateOf(existing?.transport ?: McpTransport.STREAMABLE_HTTP) }
    var endpointUrl by remember(existing?.serverId) { mutableStateOf(existing?.endpointUrl.orEmpty()) }
    var command by remember(existing?.serverId) { mutableStateOf(existing?.command.orEmpty()) }
    var argsText by remember(existing?.serverId) { mutableStateOf(formatCommandArgs(existing?.args.orEmpty())) }
    val bearerTokenState = rememberTextFieldState(initialSecret.bearerToken.orEmpty())
    var bearerRevealed by remember(existing?.serverId) { mutableStateOf(false) }
    var showDeleteConfirm by remember(existing?.serverId) { mutableStateOf(false) }

    LaunchedEffect(bearerTokenState) {
        snapshotFlow { bearerTokenState.text.toString() }
            .drop(1)
            .collect { onClearTestResult() }
    }

    val headerRows = remember(existing?.serverId) {
        mutableStateListOf<SecretKeyValueRow>().apply {
            initialSecret.headers.forEach { (k, v) ->
                add(SecretKeyValueRow(key = k, valueState = TextFieldState(initialText = v), revealed = false))
            }
        }
    }
    val envRows = remember(existing?.serverId) {
        mutableStateListOf<SecretKeyValueRow>().apply {
            initialSecret.env.forEach { (k, v) ->
                add(SecretKeyValueRow(key = k, valueState = TextFieldState(initialText = v), revealed = false))
            }
        }
    }

    val isReservedName = McpConfigRegistrar.isReservedServerName(name)
    val isValidTarget = when (transport) {
        McpTransport.STDIO -> command.isNotBlank()
        McpTransport.STREAMABLE_HTTP, McpTransport.SSE -> endpointUrl.isNotBlank()
    }
    val canSave = name.isNotBlank() && !isReservedName && isValidTarget

    fun buildDraft(): McpServerDraft = McpServerDraft(
        serverId = existing?.serverId,
        name = name.trim(),
        transport = transport,
        endpointUrl = endpointUrl.trim(),
        command = command.trim(),
        args = parseCommandArgs(argsText),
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
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Server Name") },
                placeholder = { Text("e.g. GitHub MCP") },
                isError = isReservedName,
                supportingText = if (isReservedName) {
                    { Text("'${McpConfigRegistrar.SERVER_NAME}' is reserved for Phone Tools.") }
                } else {
                    null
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
                                    transport = option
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
                OutlinedTextField(
                    value = command,
                    onValueChange = {
                        command = it
                        onClearTestResult()
                    },
                    label = { Text("Command") },
                    placeholder = { Text("npx") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = argsText,
                    onValueChange = {
                        argsText = it
                        onClearTestResult()
                    },
                    label = { Text("Arguments (space-separated)") },
                    placeholder = { Text("-y @modelcontextprotocol/server-postgres") },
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
                OutlinedTextField(
                    value = endpointUrl,
                    onValueChange = {
                        endpointUrl = it
                        onClearTestResult()
                    },
                    label = { Text("Endpoint URL") },
                    placeholder = {
                        Text(
                            if (transport == McpTransport.SSE) "https://mcp.example.com/sse"
                            else "https://api.example.com/mcp",
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedSecureTextField(
                    state = bearerTokenState,
                    label = { Text("Bearer Token (optional, Keystore-encrypted)") },
                    textObfuscationMode = if (bearerRevealed) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(onClick = { bearerRevealed = !bearerRevealed }) {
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
                onClick = { onTestConnection(buildDraft()) },
                enabled = isValidTarget && !testInProgress,
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                if (testInProgress) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Testing Connection...")
                } else {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Test Connection")
                }
            }

            if (testResult != null) {
                val bg = if (testResult.success) colors.signalEmeraldDim else colors.signalCrimsonDim
                val fg = if (testResult.success) colors.signalEmerald else colors.signalCrimson
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(bg)
                        .padding(12.dp),
                ) {
                    Text(
                        text = testResult.message,
                        style = MaterialTheme.typography.labelMedium,
                        color = fg,
                    )
                }
            }

            // Save Button
            Button(
                onClick = { onSave(buildDraft()) },
                enabled = canSave,
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(if (existing == null) "Save Server" else "Save Changes")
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
                    Text("Delete Server", color = colors.signalCrimson)
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }

    if (showDeleteConfirm && existing != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = colors.stratumRaised,
            title = { Text("Delete MCP server?", color = colors.inkPrimary) },
            text = {
                Text(
                    "Remove \"${existing.name}\" and delete its Keystore-encrypted credentials.",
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
                    Text("Delete", color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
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
                modifier = Modifier.weight(1f),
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
                        IconButton(onClick = { rows[idx] = row.copy(revealed = !row.revealed) }) {
                            Icon(
                                imageVector = if (row.revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (row.revealed) "Hide value" else "Reveal value",
                            )
                        }
                    },
                    modifier = Modifier.weight(0.58f),
                )
                IconButton(onClick = {
                    rows.removeAt(idx)
                    onMutated()
                }) {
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
    var rawJson by remember { mutableStateOf("") }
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
            )
            Text(
                text = "Paste a mcpServers block from Kelivo, Hermes Agent, or Claude Desktop. Secrets are encrypted in Android Keystore and mirrored (0600) to agy's runtime mcp_config.json only while a server is enabled.",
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
                                    contentDescription = "Warning",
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
                                        text = "${srv.secretCount} secret field(s) will be encrypted in Keystore",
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

private fun parseCommandArgs(raw: String): List<String> {
    val out = mutableListOf<String>()
    val current = StringBuilder()
    var inQuotes: Char? = null
    var escaped = false
    for (ch in raw) {
        if (escaped) {
            current.append(ch)
            escaped = false
            continue
        }
        when {
            ch == '\\' && inQuotes == '"' -> escaped = true
            inQuotes != null -> {
                if (ch == inQuotes) {
                    inQuotes = null
                } else {
                    current.append(ch)
                }
            }
            ch == '"' || ch == '\'' -> inQuotes = ch
            ch.isWhitespace() -> {
                if (current.isNotEmpty()) {
                    out.add(current.toString())
                    current.clear()
                }
            }
            else -> current.append(ch)
        }
    }
    if (escaped) current.append('\\')
    if (current.isNotEmpty()) out.add(current.toString())
    return out
}
