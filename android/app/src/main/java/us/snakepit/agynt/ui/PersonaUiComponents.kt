package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PersonaSlugValidator
import us.snakepit.agynt.data.PersonaToolScope
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.theme.AgyntColors
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import java.util.Locale

data class PersonaVisualStyle(
    val icon: ImageVector,
    val iconTint: Color,
    val badgeBg: Color,
)

fun personaVisualStyle(iconKey: String, colors: AgyntColors): PersonaVisualStyle = when (iconKey) {
    PersonaRecord.ICON_CODE -> PersonaVisualStyle(
        icon = Icons.Rounded.Code,
        iconTint = colors.signalSky,
        badgeBg = colors.signalSkyDim,
    )
    PersonaRecord.ICON_EDIT -> PersonaVisualStyle(
        icon = Icons.Rounded.Edit,
        iconTint = colors.signalViolet,
        badgeBg = colors.signalVioletDim,
    )
    PersonaRecord.ICON_EXPLORE -> PersonaVisualStyle(
        icon = Icons.Rounded.Explore,
        iconTint = colors.signalEmerald,
        badgeBg = colors.signalEmeraldDim,
    )
    PersonaRecord.ICON_PSYCHOLOGY -> PersonaVisualStyle(
        icon = Icons.Rounded.Psychology,
        iconTint = colors.signalViolet,
        badgeBg = colors.signalVioletDim,
    )
    PersonaRecord.ICON_SCIENCE -> PersonaVisualStyle(
        icon = Icons.Rounded.Science,
        iconTint = colors.signalEmerald,
        badgeBg = colors.signalEmeraldDim,
    )
    PersonaRecord.ICON_SCHOOL -> PersonaVisualStyle(
        icon = Icons.Rounded.School,
        iconTint = colors.signalAmber,
        badgeBg = colors.signalAmberDim,
    )
    PersonaRecord.ICON_SMART_TOY -> PersonaVisualStyle(
        icon = Icons.Rounded.SmartToy,
        iconTint = colors.signalSky,
        badgeBg = colors.signalSkyDim,
    )
    else -> PersonaVisualStyle(
        icon = Icons.Rounded.AutoAwesome,
        iconTint = colors.signalAmber,
        badgeBg = colors.signalAmberDim,
    )
}

fun formatPersonaSummary(
    persona: PersonaRecord,
    globalEnabledGroups: Set<PhoneToolGroup>,
): String {
    val parts = mutableListOf<String>()
    if (persona.description.isNotBlank()) {
        parts.add(persona.description)
    }
    val modelOrEffort = when {
        !persona.defaultModelId.isNullOrBlank() && !persona.defaultThoughtLevel.isNullOrBlank() ->
            "${persona.defaultModelId} (${persona.defaultThoughtLevel})"
        !persona.defaultModelId.isNullOrBlank() -> persona.defaultModelId
        !persona.defaultThoughtLevel.isNullOrBlank() ->
            "${persona.defaultThoughtLevel.replaceFirstChar { it.titlecase(Locale.US) }} effort"
        else -> "Default model"
    }
    parts.add(modelOrEffort)

    val effective = PersonaToolScope.effectiveToolGroups(globalEnabledGroups, persona.enabledToolGroups)
    val toolLabel = when {
        effective.isEmpty() -> "No phone tools"
        persona.enabledToolGroups.size >= PhoneToolGroup.entries.size -> "All phone tools"
        effective.size == 1 -> shortToolGroupName(effective.first()) + " only"
        else -> effective.take(2).joinToString(" & ") { shortToolGroupName(it) } +
            if (effective.size > 2) " +${effective.size - 2}" else ""
    }
    parts.add(toolLabel)
    return parts.joinToString(" · ")
}

private fun shortToolGroupName(group: PhoneToolGroup): String = when (group) {
    PhoneToolGroup.DEVICE_AND_NOTES -> "Notes"
    PhoneToolGroup.WEB_RESEARCH -> "Web"
    PhoneToolGroup.CLIPBOARD -> "Clipboard"
    PhoneToolGroup.CALENDAR -> "Calendar"
    PhoneToolGroup.ANDROID_INTENTS -> "Actions"
    PhoneToolGroup.ACCESSIBILITY -> "Screen"
}

@Composable
fun PersonaBadgePill(
    persona: PersonaRecord,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val visual = personaVisualStyle(persona.iconKey, colors)
    Row(
        modifier = modifier
            .clip(AgyntShapes.pill)
            .background(visual.badgeBg)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = visual.icon,
            contentDescription = null,
            tint = visual.iconTint,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = persona.displayName,
            style = AgyntTextStyles.monoMicro,
            color = visual.iconTint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwitchPersonaBottomSheet(
    personas: List<PersonaRecord>,
    activePersonaSlug: String,
    globalEnabledGroups: Set<PhoneToolGroup>,
    onDismiss: () -> Unit,
    onSelectPersona: (PersonaRecord) -> Unit,
    onManageInMind: () -> Unit,
    onCreateCustomPersona: () -> Unit,
    isRemoteMode: Boolean = false,
) {
    val colors = AgyntTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 8.dp)
                    .size(width = 32.dp, height = 4.dp)
                    .clip(AgyntShapes.pill)
                    .background(colors.hairlineStrong),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Switch Persona",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                )
                TextButton(
                    onClick = {
                        onDismiss()
                        onManageInMind()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Manage in Mind",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.signalSky,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                personas.forEach { persona ->
                    val isSelected = persona.slug == activePersonaSlug
                    val visual = personaVisualStyle(persona.iconKey, colors)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 68.dp)
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumRaised)
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) colors.signalSky else colors.hairline,
                                shape = AgyntShapes.compactRow,
                            )
                            .clickable {
                                onDismiss()
                                onSelectPersona(persona)
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(visual.badgeBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = visual.icon,
                                contentDescription = null,
                                tint = visual.iconTint,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = persona.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = formatPersonaSummary(persona, globalEnabledGroups),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Selected",
                                tint = colors.signalSky,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            OutlinedButton(
                onClick = {
                    onDismiss()
                    onCreateCustomPersona()
                },
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    text = "+ Create Custom Persona",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPrimary,
                )
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = if (isRemoteMode) {
                    "Remote chats apply persona instructions and effort without phone tools."
                } else {
                    "Switching starts a fresh session with the selected persona."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun PersonaEditorDialog(
    editingPersona: PersonaRecord?,
    initialInstructions: String,
    globalEnabledGroups: Set<PhoneToolGroup>,
    onDismiss: () -> Unit,
    onSave: (
        displayName: String,
        slugInput: String,
        description: String,
        iconKey: String,
        defaultModelId: String?,
        defaultThoughtLevel: String?,
        enabledToolGroups: Set<PhoneToolGroup>,
        instructions: String,
        allowedMcpServerIds: Set<String>,
    ) -> Unit,
    externalMcpServers: List<McpServerRecord> = emptyList(),
) {
    val colors = AgyntTheme.colors
    val isEditing = editingPersona != null
    var displayName by remember(editingPersona) { mutableStateOf(editingPersona?.displayName.orEmpty()) }
    var slugText by remember(editingPersona) { mutableStateOf(editingPersona?.slug.orEmpty()) }
    var slugTouched by remember(editingPersona) { mutableStateOf(isEditing) }
    var description by remember(editingPersona) { mutableStateOf(editingPersona?.description.orEmpty()) }
    var iconKey by remember(editingPersona) { mutableStateOf(editingPersona?.iconKey ?: PersonaRecord.ICON_AUTO_AWESOME) }
    var defaultModelId by remember(editingPersona) { mutableStateOf(editingPersona?.defaultModelId.orEmpty()) }
    var defaultThoughtLevel by remember(editingPersona) { mutableStateOf(editingPersona?.defaultThoughtLevel.orEmpty()) }
    var enabledGroups by remember(editingPersona) {
        mutableStateOf(
            editingPersona?.enabledToolGroups ?: setOf(PhoneToolGroup.DEVICE_AND_NOTES),
        )
    }
    var allowedMcpServerIds by remember(editingPersona) {
        mutableStateOf(editingPersona?.allowedMcpServerIds ?: emptySet())
    }
    var instructions by remember(editingPersona, initialInstructions) {
        mutableStateOf(
            if (initialInstructions.isNotBlank()) {
                initialInstructions
            } else {
                BuiltinPersonas.defaultInstructionsFor(editingPersona?.slug ?: "custom")
            },
        )
    }

    val effectiveSlug = if (editingPersona != null) {
        editingPersona.slug
    } else if (slugText.isNotBlank()) {
        slugText.trim()
    } else {
        PersonaSlugValidator.slugify(displayName)
    }
    val slugValid = isEditing || PersonaSlugValidator.isValid(effectiveSlug)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.stratumRaised,
        title = {
            Text(
                text = if (editingPersona != null) "Edit ${editingPersona.displayName}" else "New Persona",
                color = colors.inkPrimary,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { next ->
                        displayName = next
                        if (!slugTouched && !isEditing) {
                            slugText = PersonaSlugValidator.slugify(next, fallback = "")
                        }
                    },
                    label = { Text("Display name") },
                    placeholder = { Text("e.g. Code Reviewer") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (editingPersona != null) {
                    Text(
                        text = "Agent slug: @${editingPersona.slug} · ${editingPersona.promptFilePath}",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkMuted,
                    )
                } else {
                    OutlinedTextField(
                        value = slugText,
                        onValueChange = {
                            slugTouched = true
                            slugText = it.lowercase(Locale.US)
                        },
                        label = { Text("Agent slug (filename)") },
                        placeholder = { Text("e.g. code-reviewer") },
                        isError = slugText.isNotBlank() && !slugValid,
                        supportingText = {
                            Text(
                                if (slugText.isNotBlank() && !slugValid) {
                                    "Use lowercase letters, digits, hyphens, or underscores."
                                } else {
                                    "Synced to .gemini/config/agents/${effectiveSlug.ifBlank { "persona" }}.md"
                                },
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Short description") },
                    placeholder = { Text("e.g. Strict code audit") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Icon picker
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Icon",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PersonaRecord.AVAILABLE_ICONS.forEach { key ->
                            val visual = personaVisualStyle(key, colors)
                            val selected = key == iconKey
                            val iconLabel = key.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.US) }
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(visual.badgeBg)
                                    .border(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) colors.signalSky else colors.hairline,
                                        shape = CircleShape,
                                    )
                                    .clickable { iconKey = key },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = visual.icon,
                                    contentDescription = iconLabel,
                                    tint = visual.iconTint,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }

                // Default model & effort
                OutlinedTextField(
                    value = defaultModelId,
                    onValueChange = { defaultModelId = it },
                    label = { Text("Default model ID (optional)") },
                    placeholder = { Text("Leave blank for CLI default") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Default effort",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val options = listOf("" to "Default") + PersonaRecord.THOUGHT_LEVELS.map {
                            it to it.replaceFirstChar { c -> c.titlecase(Locale.US) }
                        }
                        options.forEach { (value, label) ->
                            FilterChip(
                                selected = defaultThoughtLevel == value,
                                onClick = { defaultThoughtLevel = value },
                                label = { Text(label) },
                            )
                        }
                    }
                }

                // Tool group scoping
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Allowed phone tool groups",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                    )
                    Text(
                        text = "Scoped to the intersection with global Mind tool toggles.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkMuted,
                    )
                    PhoneToolGroup.entries.forEach { group ->
                        val checked = group in enabledGroups
                        val globallyEnabled = group in globalEnabledGroups
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .clickable {
                                    enabledGroups = if (checked) enabledGroups - group else enabledGroups + group
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    enabledGroups = if (isChecked) enabledGroups + group else enabledGroups - group
                                },
                            )
                            Spacer(Modifier.width(4.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = group.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.inkPrimary,
                                )
                                if (!globallyEnabled) {
                                    Text(
                                        text = "Disabled globally in Mind settings",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.signalAmber,
                                    )
                                }
                            }
                        }
                    }
                }

                // External MCP server scoping
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Allowed external MCP servers",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                    )
                    Text(
                        text = "Scoped to the intersection with globally enabled MCP servers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkMuted,
                    )
                    if (externalMcpServers.isEmpty()) {
                        Text(
                            text = "No external MCP servers configured yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkMuted,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    } else {
                        externalMcpServers.forEach { server ->
                            val checked = server.serverId in allowedMcpServerIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .clickable {
                                        allowedMcpServerIds = if (checked) {
                                            allowedMcpServerIds - server.serverId
                                        } else {
                                            allowedMcpServerIds + server.serverId
                                        }
                                    }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        allowedMcpServerIds = if (isChecked) {
                                            allowedMcpServerIds + server.serverId
                                        } else {
                                            allowedMcpServerIds - server.serverId
                                        }
                                    },
                                )
                                Spacer(Modifier.width(4.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = server.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.inkPrimary,
                                    )
                                    if (!server.enabled) {
                                        Text(
                                            text = "Disabled globally in MCP settings",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.signalAmber,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Markdown instructions
                OutlinedTextField(
                    value = instructions,
                    onValueChange = { instructions = it },
                    label = { Text("Persona instructions (Markdown)") },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        displayName.trim(),
                        if (editingPersona != null) editingPersona.slug else slugText.trim(),
                        description.trim(),
                        iconKey,
                        defaultModelId.trim().takeIf { it.isNotEmpty() },
                        defaultThoughtLevel.trim().takeIf { it.isNotEmpty() },
                        enabledGroups,
                        instructions,
                        allowedMcpServerIds,
                    )
                },
                enabled = displayName.isNotBlank() && slugValid,
            ) {
                Text("Save", color = colors.signalSky)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.inkSecondary)
            }
        },
    )
}
