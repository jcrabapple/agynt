package us.snakepit.agynt.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.ModelIdValidator
import us.snakepit.agynt.data.PersonaModelCatalogState
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PersonaSlugValidator
import us.snakepit.agynt.data.PersonaToolScope
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PromptSnippetKind
import us.snakepit.agynt.data.PromptSnippetRecord
import us.snakepit.agynt.data.PromptSnippetSlugValidator
import us.snakepit.agynt.memory.PromptVariableContext
import us.snakepit.agynt.memory.PromptVariableEngine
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
    modelCatalog: PersonaModelCatalogState = PersonaModelCatalogState(),
): String {
    val parts = mutableListOf<String>()
    if (persona.description.isNotBlank()) {
        parts.add(persona.description)
    }
    val modelLabel = persona.defaultModelId?.takeIf { it.isNotBlank() }?.let { id ->
        modelCatalog.resolveDisplayName(id)
    }
    val modelOrEffort = when {
        !modelLabel.isNullOrBlank() && !persona.defaultThoughtLevel.isNullOrBlank() ->
            "$modelLabel (${persona.defaultThoughtLevel})"
        !modelLabel.isNullOrBlank() -> modelLabel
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
    PhoneToolGroup.NOTIFICATIONS -> "Notifications"
    PhoneToolGroup.ACCESSIBILITY -> "Screen"
}

/**
 * Pure helper that inserts [token] at the active cursor/selection range in [current]
 * and places the cursor immediately after the inserted token.
 */
internal fun insertPromptVariableAtCursor(
    current: TextFieldValue,
    token: String,
): TextFieldValue {
    val text = current.text
    val start = current.selection.min.coerceIn(0, text.length)
    val end = current.selection.max.coerceIn(start, text.length)
    val updated = buildString {
        append(text.substring(0, start))
        append(token)
        append(text.substring(end))
    }
    val nextCursor = start + token.length
    return TextFieldValue(
        text = updated,
        selection = TextRange(nextCursor),
    )
}

@Suppress("DEPRECATION")
private class PromptVariableVisualTransformation(
    private val tokenColor: Color,
    private val tokenBackground: Color,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val ranges = PromptVariableEngine.findKnownTokenRanges(raw)
        if (ranges.isEmpty()) {
            return TransformedText(text, OffsetMapping.Identity)
        }
        val highlighted = buildAnnotatedString {
            append(raw)
            ranges.forEach { range ->
                addStyle(
                    style = SpanStyle(
                        color = tokenColor,
                        background = tokenBackground,
                        fontFamily = FontFamily.Monospace,
                    ),
                    start = range.first,
                    end = range.last + 1,
                )
            }
        }
        return TransformedText(highlighted, OffsetMapping.Identity)
    }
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
    modelCatalog: PersonaModelCatalogState = PersonaModelCatalogState(),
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
                    .selectableGroup()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                personas.forEach { persona ->
                    val isSelected = persona.slug == activePersonaSlug
                    val visual = personaVisualStyle(persona.iconKey, colors)
                    AgyntRadioRow(
                        selected = isSelected,
                        onClick = {
                            onDismiss()
                            onSelectPersona(persona)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumRaised)
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) colors.signalSky else colors.hairline,
                                shape = AgyntShapes.compactRow,
                            ),
                        minHeight = 68.dp,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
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
                                text = formatPersonaSummary(persona, globalEnabledGroups, modelCatalog),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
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

private enum class PersonaEditorTab(val label: String) {
    GENERAL("General"),
    PROMPT("Prompt"),
    SNIPPETS("Snippets"),
}

@Composable
fun PersonaEditorDialog(
    editingPersona: PersonaRecord?,
    initialInstructions: String,
    globalEnabledGroups: Set<PhoneToolGroup>,
    modelCatalog: PersonaModelCatalogState = PersonaModelCatalogState(),
    snippets: List<PromptSnippetRecord> = emptyList(),
    onSaveSnippet: (
        existingSnippetId: String?,
        kind: PromptSnippetKind,
        title: String,
        triggerSlug: String,
        content: String,
        personaSlug: String?,
        enabled: Boolean,
    ) -> Unit = { _, _, _, _, _, _, _ -> },
    onToggleSnippetEnabled: (snippetId: String, enabled: Boolean) -> Unit = { _, _ -> },
    onDeleteSnippet: (snippetId: String) -> Unit = {},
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
    var selectedTab by remember(editingPersona) {
        mutableStateOf(if (isEditing) PersonaEditorTab.PROMPT else PersonaEditorTab.GENERAL)
    }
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
    var instructionsValue by remember(editingPersona, initialInstructions) {
        val seed = if (initialInstructions.isNotBlank()) {
            initialInstructions
        } else {
            BuiltinPersonas.defaultInstructionsFor(editingPersona?.slug ?: "custom")
        }
        mutableStateOf(TextFieldValue(text = seed, selection = TextRange(seed.length)))
    }
    var showLivePreview by remember(editingPersona) { mutableStateOf(true) }
    var showModelPickerSheet by remember { mutableStateOf(false) }
    var showSnippetEditor by remember { mutableStateOf(false) }
    var editingSnippet by remember { mutableStateOf<PromptSnippetRecord?>(null) }

    val effectiveSlug = if (editingPersona != null) {
        editingPersona.slug
    } else if (slugText.isNotBlank()) {
        slugText.trim()
    } else {
        PersonaSlugValidator.slugify(displayName)
    }
    val slugValid = isEditing || PersonaSlugValidator.isValid(effectiveSlug)
    val canSave = displayName.isNotBlank() && slugValid

    val effortLabel = defaultThoughtLevel.trim().takeIf { it.isNotEmpty() }
        ?.replaceFirstChar { it.titlecase(Locale.US) }

    val relevantSnippets = remember(snippets, effectiveSlug) {
        snippets.filter { it.personaSlug == null || it.personaSlug == effectiveSlug }
    }

    val previewContext = remember(
        displayName,
        effectiveSlug,
        defaultModelId,
        modelCatalog,
    ) {
        val cleanModelId = defaultModelId.trim().takeIf { it.isNotEmpty() }
        PromptVariableContext(
            modelId = cleanModelId,
            modelName = cleanModelId?.let { modelCatalog.resolveDisplayName(it) },
            personaName = displayName.trim().ifEmpty { effectiveSlug.ifBlank { "Persona" } },
        )
    }
    val resolvedPreviewText = remember(instructionsValue.text, previewContext) {
        PromptVariableEngine.interpolate(instructionsValue.text, previewContext)
    }
    val variableTransformation = remember(colors.signalSky, colors.signalSkyDim) {
        PromptVariableVisualTransformation(
            tokenColor = colors.signalSky,
            tokenBackground = colors.signalSkyDim,
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.chassisVoid)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // TopAppBar matching Stitch mockup
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close editor",
                            tint = colors.inkSecondary,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (editingPersona != null) {
                                "Edit ${editingPersona.displayName}"
                            } else {
                                "New Persona"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            color = colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "@${effectiveSlug.ifBlank { "persona" }}",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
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
                            instructionsValue.text,
                            allowedMcpServerIds,
                        )
                    },
                    enabled = canSave,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Save",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (canSave) colors.signalSky else colors.inkMuted,
                    )
                }
            }

            // 3-Segment Pill Tab Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(AgyntShapes.pill)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline, AgyntShapes.pill)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PersonaEditorTab.entries.forEach { tab ->
                    val selected = tab == selectedTab
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(AgyntShapes.pill)
                            .background(if (selected) colors.signalSkyDim else Color.Transparent)
                            .clickable(role = Role.Tab) { selectedTab = tab },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) colors.signalSky else colors.inkSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Tab content
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                when (selectedTab) {
                    PersonaEditorTab.GENERAL -> {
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
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Icon",
                                style = MaterialTheme.typography.labelLarge,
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
                                    AgyntRadioRow(
                                        selected = selected,
                                        onClick = { iconKey = key },
                                        contentDescription = iconLabel,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .background(visual.badgeBg)
                                            .border(
                                                width = if (selected) 2.dp else 1.dp,
                                                color = if (selected) colors.signalSky else colors.hairline,
                                                shape = CircleShape,
                                            ),
                                        horizontalArrangement = Arrangement.Center,
                                    ) {
                                        Icon(
                                            imageVector = visual.icon,
                                            contentDescription = null,
                                            tint = visual.iconTint,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }

                        // Curated Default model selector card
                        PersonaModelSelectorSection(
                            modelId = defaultModelId.trim().takeIf { it.isNotEmpty() },
                            effortLabel = effortLabel,
                            modelCatalog = modelCatalog,
                            onClick = { showModelPickerSheet = true },
                        )

                        // Default effort
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Default effort",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.inkSecondary,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val options = listOf("" to "Default") + PersonaRecord.THOUGHT_LEVELS.map {
                                    it to it.replaceFirstChar { c -> c.titlecase(Locale.US) }
                                }
                                options.forEach { (value, label) ->
                                    FilterChip(
                                        selected = defaultThoughtLevel == value,
                                        onClick = { defaultThoughtLevel = value },
                                        label = { Text(label) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                        }

                        // Tool group scoping
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Allowed phone tool groups",
                                style = MaterialTheme.typography.labelLarge,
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
                                AgyntCheckboxRow(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        enabledGroups = if (isChecked) enabledGroups + group else enabledGroups - group
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(AgyntShapes.compactRow),
                                    minHeight = 48.dp,
                                    contentPadding = PaddingValues(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.Start,
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = null,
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

                        // External MCP server scoping (PR #51)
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
                                            .clickable(role = Role.Checkbox) {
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
                                            onCheckedChange = null,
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
                    }

                    PersonaEditorTab.PROMPT -> {
                        // 1. Curated Model Selector Card
                        PersonaModelSelectorSection(
                            modelId = defaultModelId.trim().takeIf { it.isNotEmpty() },
                            effortLabel = effortLabel,
                            modelCatalog = modelCatalog,
                            onClick = { showModelPickerSheet = true },
                        )

                        // 2. Persona Instructions Card
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.cardExpressive)
                                .background(colors.stratumBase)
                                .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Persona instructions",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.inkPrimary,
                                    modifier = Modifier.semantics { heading() },
                                )
                                Row(
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .clip(AgyntShapes.pill)
                                        .background(if (showLivePreview) colors.signalSkyDim else colors.stratumRaised)
                                        .clickable(role = Role.Switch) { showLivePreview = !showLivePreview }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = if (showLivePreview) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                        contentDescription = null,
                                        tint = if (showLivePreview) colors.signalSky else colors.inkSecondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "Live preview",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (showLivePreview) colors.signalSky else colors.inkSecondary,
                                    )
                                }
                            }

                            // Recessed Markdown Editor Box with inline {{variable}} highlighting
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 140.dp)
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.stratumWell)
                                    .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                                    .padding(14.dp),
                            ) {
                                BasicTextField(
                                    value = instructionsValue,
                                    onValueChange = { instructionsValue = it },
                                    textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                                    cursorBrush = SolidColor(colors.signalSky),
                                    visualTransformation = variableTransformation,
                                    modifier = Modifier.fillMaxWidth(),
                                    decorationBox = { innerTextField ->
                                        if (instructionsValue.text.isEmpty()) {
                                            Text(
                                                text = "Describe how this persona should behave. Tap a variable chip below to insert dynamic context.",
                                                style = AgyntTextStyles.monoCode,
                                                color = colors.inkMuted,
                                            )
                                        }
                                        innerTextField()
                                    },
                                )
                            }

                            // Horizontally scrollable clickable variable chips
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PromptVariableEngine.BUILTIN_VARIABLES.forEach { spec ->
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clip(AgyntShapes.compactRow)
                                            .background(colors.stratumWell)
                                            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                                            .semantics {
                                                contentDescription = "Insert ${spec.label} (${spec.token})"
                                            }
                                            .clickable(role = Role.Button) {
                                                instructionsValue = insertPromptVariableAtCursor(
                                                    current = instructionsValue,
                                                    token = spec.token,
                                                )
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = spec.token,
                                            style = AgyntTextStyles.monoMicro,
                                            color = colors.inkSecondary,
                                        )
                                    }
                                }
                            }
                        }

                        // 3. Collapsible Resolved Preview Well
                        AnimatedVisibility(visible = showLivePreview) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.cardExpressive)
                                    .background(colors.stratumBase)
                                    .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Bolt,
                                        contentDescription = null,
                                        tint = colors.signalSky,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "Resolved preview",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.inkSecondary,
                                        modifier = Modifier.semantics { heading() },
                                    )
                                }
                                Text(
                                    text = resolvedPreviewText.ifBlank { "Resolved instructions preview appears here." },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (resolvedPreviewText.isBlank()) colors.inkMuted else colors.inkPrimary,
                                )
                            }
                        }

                        // 4. Quick phrases & Instruction cards summary section
                        PersonaSnippetsSection(
                            snippets = relevantSnippets,
                            personaSlug = effectiveSlug,
                            onAddClick = {
                                editingSnippet = null
                                showSnippetEditor = true
                            },
                            onEditSnippet = { snippet ->
                                editingSnippet = snippet
                                showSnippetEditor = true
                            },
                            onToggleEnabled = onToggleSnippetEnabled,
                            onDeleteSnippet = null,
                        )
                    }

                    PersonaEditorTab.SNIPPETS -> {
                        Text(
                            text = "Reusable quick phrases expand via /slash in chat, while active instruction cards automatically inject guidance before messages send.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                        )
                        PersonaSnippetsSection(
                            snippets = relevantSnippets,
                            personaSlug = effectiveSlug,
                            onAddClick = {
                                editingSnippet = null
                                showSnippetEditor = true
                            },
                            onEditSnippet = { snippet ->
                                editingSnippet = snippet
                                showSnippetEditor = true
                            },
                            onToggleEnabled = onToggleSnippetEnabled,
                            onDeleteSnippet = onDeleteSnippet,
                        )
                    }
                }
            }
        }
    }

    if (showModelPickerSheet) {
        PersonaModelPickerSheet(
            selectedModelId = defaultModelId.trim().takeIf { it.isNotEmpty() },
            modelCatalog = modelCatalog,
            onDismiss = { showModelPickerSheet = false },
            onSelectModel = { nextModelId ->
                defaultModelId = nextModelId.orEmpty()
                showModelPickerSheet = false
            },
        )
    }

    if (showSnippetEditor) {
        PromptSnippetEditorDialog(
            editingSnippet = editingSnippet,
            defaultPersonaSlug = effectiveSlug.takeIf { PersonaSlugValidator.isValid(it) },
            onDismiss = {
                showSnippetEditor = false
                editingSnippet = null
            },
            onSave = { kind, title, triggerSlug, content, scopePersonaSlug, enabled ->
                onSaveSnippet(
                    editingSnippet?.snippetId,
                    kind,
                    title,
                    triggerSlug,
                    content,
                    scopePersonaSlug,
                    enabled,
                )
                showSnippetEditor = false
                editingSnippet = null
            },
            onDelete = editingSnippet?.let { target ->
                {
                    onDeleteSnippet(target.snippetId)
                    showSnippetEditor = false
                    editingSnippet = null
                }
            },
        )
    }
}

@Composable
private fun PersonaModelSelectorSection(
    modelId: String?,
    effortLabel: String?,
    modelCatalog: PersonaModelCatalogState,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Default model",
            style = MaterialTheme.typography.labelLarge,
            color = colors.inkSecondary,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .semantics { heading() },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clip(AgyntShapes.cardExpressive)
                .background(colors.stratumBase)
                .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(colors.signalSkyDim),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = colors.signalSky,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = modelCatalog.resolveDisplayName(modelId),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = modelCatalog.sourceSubtitle(modelId, effortLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = "Choose default model",
                tint = colors.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonaModelPickerSheet(
    selectedModelId: String?,
    modelCatalog: PersonaModelCatalogState,
    onDismiss: () -> Unit,
    onSelectModel: (String?) -> Unit,
) {
    val colors = AgyntTheme.colors
    var customInput by remember(selectedModelId, modelCatalog) {
        val initial = selectedModelId?.takeIf { !modelCatalog.isKnownModelId(it) }.orEmpty()
        mutableStateOf(initial)
    }
    var customTouched by remember { mutableStateOf(false) }
    val customError = if (customTouched && customInput.isNotBlank()) {
        ModelIdValidator.validationError(customInput)
    } else {
        null
    }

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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Default model",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = when {
                    modelCatalog.isLive -> "Live ACP models from your active runtime."
                    modelCatalog.cachedChoices.isNotEmpty() -> "Cached ACP models from your last session."
                    else -> "Start a chat once to populate live ACP models, or enter a custom model ID below."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )

            // Clear to CLI default option
            val isCliDefault = selectedModelId.isNullOrBlank()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumRaised)
                    .border(
                        width = if (isCliDefault) 1.5.dp else 1.dp,
                        color = if (isCliDefault) colors.signalSky else colors.hairline,
                        shape = AgyntShapes.compactRow,
                    )
                    .clickable(role = Role.RadioButton) { onSelectModel(null) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Clear to CLI default",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = "Use whatever default model agy selects",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
                if (isCliDefault) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Selected",
                        tint = colors.signalSky,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Curated ACP choices
            if (modelCatalog.effectiveChoices.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    modelCatalog.effectiveChoices.forEach { choice ->
                        val isSelected = selectedModelId == choice.value
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised)
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) colors.signalSky else colors.hairline,
                                    shape = AgyntShapes.compactRow,
                                )
                                .clickable(role = Role.RadioButton) { onSelectModel(choice.value) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = choice.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = choice.value,
                                    style = AgyntTextStyles.monoMicro,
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
            }

            // Custom model ID fallback
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumWell)
                    .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Custom model ID",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkSecondary,
                )
                OutlinedTextField(
                    value = customInput,
                    onValueChange = {
                        customTouched = true
                        customInput = it
                    },
                    label = { Text("Model identifier") },
                    placeholder = { Text("e.g. gemini-2.5-pro") },
                    isError = customError != null,
                    supportingText = {
                        Text(
                            text = customError ?: "Fallback for models not yet listed by the active runtime.",
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = {
                        customTouched = true
                        val trimmed = customInput.trim()
                        if (ModelIdValidator.isValid(trimmed)) {
                            onSelectModel(trimmed)
                        }
                    },
                    enabled = ModelIdValidator.isValid(customInput),
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("Use custom model ID")
                }
            }
        }
    }
}

@Composable
fun PersonaSnippetsSection(
    snippets: List<PromptSnippetRecord>,
    personaSlug: String?,
    onAddClick: () -> Unit,
    onEditSnippet: (PromptSnippetRecord) -> Unit,
    onToggleEnabled: (snippetId: String, enabled: Boolean) -> Unit,
    onDeleteSnippet: ((snippetId: String) -> Unit)? = null,
    isTopLevelCard: Boolean = false,
) {
    val colors = AgyntTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (isTopLevelCard) 0.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (isTopLevelCard) "Quick Phrases & Instructions" else "Quick phrases & Instruction cards",
                style = if (isTopLevelCard) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
                color = if (isTopLevelCard) colors.inkPrimary else colors.inkSecondary,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            TextButton(
                onClick = onAddClick,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = colors.signalSky,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "Add",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.signalSky,
                )
            }
        }

        if (snippets.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(if (isTopLevelCard) AgyntShapes.compactRow else AgyntShapes.cardExpressive)
                    .background(if (isTopLevelCard) colors.stratumWell else colors.stratumBase)
                    .border(
                        1.dp,
                        colors.hairline,
                        if (isTopLevelCard) AgyntShapes.compactRow else AgyntShapes.cardExpressive,
                    )
                    .padding(if (isTopLevelCard) 12.dp else 16.dp),
            ) {
                Text(
                    text = "No quick phrases or instruction cards yet. Tap + Add to create reusable slash prompts or auto-injected rules.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                snippets.forEach { snippet ->
                    val scopeTag = if (snippet.isGlobal) {
                        "Global"
                    } else if (snippet.personaSlug == personaSlug) {
                        "This persona"
                    } else {
                        "@${snippet.personaSlug}"
                    }
                    if (snippet.kind == PromptSnippetKind.INSTRUCTION_CARD) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.cardExpressive)
                                .background(colors.stratumBase)
                                .border(1.dp, colors.hairline, AgyntShapes.cardExpressive),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AgyntSplitToggleRow(
                                checked = snippet.enabled,
                                onCheckedChange = { onToggleEnabled(snippet.snippetId, it) },
                                switchContentDescription = "Toggle ${snippet.title}",
                                onRowClick = { onEditSnippet(snippet) },
                                modifier = Modifier.weight(1f),
                                minHeight = 64.dp,
                                bodyPadding = PaddingValues(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
                                trailingPadding = PaddingValues(end = if (onDeleteSnippet != null) 0.dp else 12.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = snippet.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.inkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "Instruction card · ${if (snippet.enabled) "Auto-inject" else "Paused"} · $scopeTag",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.inkSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (onDeleteSnippet != null) {
                                IconButton(
                                    onClick = { onDeleteSnippet(snippet.snippetId) },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "Delete ${snippet.title}",
                                        tint = colors.signalCrimson,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp)
                                .clip(AgyntShapes.cardExpressive)
                                .background(colors.stratumBase)
                                .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                                .clickable(role = Role.Button) { onEditSnippet(snippet) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "/${snippet.triggerSlug}",
                                    style = AgyntTextStyles.monoCode,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Quick phrase · Slash insert · $scopeTag",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = "Edit ${snippet.title}",
                                tint = colors.inkSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                            if (onDeleteSnippet != null) {
                                IconButton(
                                    onClick = { onDeleteSnippet(snippet.snippetId) },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "Delete ${snippet.title}",
                                        tint = colors.signalCrimson,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PromptSnippetEditorDialog(
    editingSnippet: PromptSnippetRecord?,
    defaultPersonaSlug: String?,
    onDismiss: () -> Unit,
    onSave: (
        kind: PromptSnippetKind,
        title: String,
        triggerSlug: String,
        content: String,
        personaSlug: String?,
        enabled: Boolean,
    ) -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    val colors = AgyntTheme.colors
    var kind by remember(editingSnippet) {
        mutableStateOf(editingSnippet?.kind ?: PromptSnippetKind.QUICK_PHRASE)
    }
    var title by remember(editingSnippet) { mutableStateOf(editingSnippet?.title.orEmpty()) }
    var triggerSlug by remember(editingSnippet) { mutableStateOf(editingSnippet?.triggerSlug.orEmpty()) }
    var triggerTouched by remember(editingSnippet) { mutableStateOf(editingSnippet != null) }
    var content by remember(editingSnippet) { mutableStateOf(editingSnippet?.content.orEmpty()) }
    var isGlobalScope by remember(editingSnippet, defaultPersonaSlug) {
        mutableStateOf(
            when {
                editingSnippet != null -> editingSnippet.isGlobal
                defaultPersonaSlug.isNullOrBlank() -> true
                else -> false
            },
        )
    }
    var enabled by remember(editingSnippet) { mutableStateOf(editingSnippet?.enabled ?: true) }

    val normalizedTrigger = PromptSnippetSlugValidator.normalize(triggerSlug, title)
    val canSave = title.isNotBlank() && content.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.stratumRaised,
        title = {
            Text(
                text = if (editingSnippet != null) "Edit Snippet" else "New Snippet",
                color = colors.inkPrimary,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PromptSnippetKind.entries.forEach { option ->
                        FilterChip(
                            selected = kind == option,
                            onClick = { kind = option },
                            label = { Text(option.label) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        )
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { next ->
                        title = next
                        if (!triggerTouched) {
                            triggerSlug = PromptSnippetSlugValidator.normalize("", next)
                        }
                    },
                    label = { Text("Title") },
                    placeholder = {
                        Text(
                            if (kind == PromptSnippetKind.QUICK_PHRASE) "e.g. Audit PR" else "e.g. Strict security checklist",
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = triggerSlug,
                    onValueChange = {
                        triggerTouched = true
                        triggerSlug = it.removePrefix("/").lowercase(Locale.US)
                    },
                    label = { Text("Slash trigger") },
                    placeholder = { Text("e.g. audit-pr") },
                    prefix = { Text("/") },
                    supportingText = { Text("Invoked as /$normalizedTrigger in the chat slash picker.") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (!defaultPersonaSlug.isNullOrBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = !isGlobalScope,
                            onClick = { isGlobalScope = false },
                            label = { Text("@$defaultPersonaSlug") },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        )
                        FilterChip(
                            selected = isGlobalScope,
                            onClick = { isGlobalScope = true },
                            label = { Text("Global") },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        )
                    }
                }

                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = {
                        Text(
                            if (kind == PromptSnippetKind.QUICK_PHRASE) {
                                "Phrase text to insert"
                            } else {
                                "Instruction guidance to prepend"
                            },
                        )
                    },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (kind == PromptSnippetKind.INSTRUCTION_CARD) {
                    AgyntToggleRow(
                        checked = enabled,
                        onCheckedChange = { enabled = it },
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 48.dp,
                    ) {
                        Text(
                            text = "Auto-inject before sending",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkPrimary,
                        )
                        Switch(
                            checked = enabled,
                            onCheckedChange = null,
                        )
                    }
                }

                if (onDelete != null) {
                    TextButton(
                        onClick = onDelete,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = null,
                            tint = colors.signalCrimson,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Delete snippet", color = colors.signalCrimson)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        kind,
                        title.trim(),
                        normalizedTrigger,
                        content.trim(),
                        if (isGlobalScope) null else defaultPersonaSlug,
                        enabled,
                    )
                },
                enabled = canSave,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Save", color = if (canSave) colors.signalSky else colors.inkMuted)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel", color = colors.inkSecondary)
            }
        },
    )
}
