package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.R
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.OrchestrationBatchRecord
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.memory.SkillFrontmatterParser
import us.snakepit.agynt.service.RoutineTriggerDispatcher
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTheme

/**
 * Pre-filled draft seed for creating a portable `SKILL.md` file from Chat or Mind.
 */
data class SkillDraft(
    val name: String = "",
    val description: String = "",
    val instructions: String = "",
)

enum class AutomationGraduationTab {
    ROUTINE,
    SKILL,
}

/**
 * Pure, deterministic on-device graduation helper that converts a live chat message
 * or multi-host orchestration batch into pre-filled [RoutineDraft] and [SkillDraft] seeds
 * without any extra LLM calls or network requests.
 */
object AutomationGraduationHelper {
    private val MARKDOWN_PREFIX_REGEX = Regex("""^(#{1,6}\s+|[-*+]\s+|\d+[.)]\s+|>\s+)+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    fun deriveTitle(rawText: String, fallback: String): String {
        val firstLine = rawText
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("```") }
            ?.replace(MARKDOWN_PREFIX_REGEX, "")
            ?.replace("`", "")
            ?.replace("*", "")
            ?.replace(WHITESPACE_REGEX, " ")
            ?.trim()
            .orEmpty()
        if (firstLine.isEmpty()) return fallback
        return if (firstLine.length <= 56) firstLine else firstLine.take(53).trimEnd() + "…"
    }

    fun deriveDescription(rawText: String, fallback: String): String {
        val cleaned = rawText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("```") }
            .take(2)
            .joinToString(" ") { it.replace(MARKDOWN_PREFIX_REGEX, "").trim() }
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        if (cleaned.isEmpty()) return fallback
        return if (cleaned.length <= 120) cleaned else cleaned.take(117).trimEnd() + "…"
    }

    fun buildContextBadgeLabel(
        conversationMode: String,
        hostLabel: String?,
        workspacePath: String?,
    ): String {
        val workspaceLeaf = workspacePath?.trim()?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
        val cleanHost = hostLabel?.trim()?.takeIf { it.isNotEmpty() }
        return when (conversationMode) {
            ConversationRecord.MODE_PROJECT_SSH -> {
                val target = listOfNotNull(cleanHost, workspaceLeaf).joinToString(" · ").ifEmpty { "SSH Project" }
                "Pre-filled from $target"
            }
            ConversationRecord.MODE_PROJECT_CLOUD -> {
                val target = listOfNotNull("Cloud", workspaceLeaf ?: cleanHost).joinToString(" · ")
                "Pre-filled from $target"
            }
            else -> "Pre-filled from Assistant"
        }
    }

    fun findMatchingPinnedProjectId(
        pinnedProjects: List<PinnedProjectRecord>,
        conversationMode: String,
        hostLabel: String?,
        workspacePath: String?,
    ): String? {
        val targetType = when (conversationMode) {
            ConversationRecord.MODE_PROJECT_SSH -> PinnedProjectRecord.TARGET_REMOTE_SSH
            ConversationRecord.MODE_PROJECT_CLOUD -> PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT
            else -> return null
        }
        val candidates = pinnedProjects.filter { it.targetType == targetType }
        if (candidates.isEmpty()) return null
        val cleanWorkspace = workspacePath?.trim()?.trimEnd('/')
        if (!cleanWorkspace.isNullOrEmpty()) {
            candidates.firstOrNull {
                it.workspacePath.trim().trimEnd('/').equals(cleanWorkspace, ignoreCase = true)
            }?.let { return it.projectId }
        }
        val cleanHost = hostLabel?.trim()
        if (!cleanHost.isNullOrEmpty()) {
            candidates.firstOrNull {
                it.label.contains(cleanHost, ignoreCase = true)
            }?.let { return it.projectId }
        }
        return candidates.firstOrNull()?.projectId
    }

    fun seedRoutineFromMessage(
        messageText: String,
        conversationMode: String,
        projectId: String?,
        personaSlug: String,
        skillSlugs: List<String> = emptyList(),
        hostLabel: String? = null,
        workspacePath: String? = null,
    ): RoutineDraft {
        val cleanPrompt = messageText.trim()
        val effectiveMode = when {
            conversationMode == ConversationRecord.MODE_PROJECT_SSH && !projectId.isNullOrBlank() ->
                ConversationRecord.MODE_PROJECT_SSH
            conversationMode == ConversationRecord.MODE_PROJECT_CLOUD && !projectId.isNullOrBlank() ->
                ConversationRecord.MODE_PROJECT_CLOUD
            else -> ConversationRecord.MODE_ASSISTANT_LOCAL
        }
        val titleFallback = when (effectiveMode) {
            ConversationRecord.MODE_PROJECT_SSH ->
                hostLabel?.takeIf { it.isNotBlank() }?.let { "$it Routine" } ?: "SSH Project Routine"
            ConversationRecord.MODE_PROJECT_CLOUD ->
                workspacePath?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                    ?.let { "$it Routine" } ?: "Cloud Routine"
            else -> "Chat Routine"
        }
        return RoutineDraft(
            title = deriveTitle(cleanPrompt, titleFallback),
            prompt = cleanPrompt,
            schedule = "weekdays@08:30",
            targetMode = effectiveMode,
            projectId = if (effectiveMode == ConversationRecord.MODE_ASSISTANT_LOCAL) null else projectId,
            personaSlug = personaSlug.trim().ifEmpty { BuiltinPersonas.SLUG_AGYNT },
            skillSlugs = skillSlugs.distinct().take(SlashPromptBuilder.MAX_STACKED_SKILLS),
            triggerKind = RoutineRecord.TRIGGER_KIND_SCHEDULE,
        )
    }

    fun seedSkillFromMessage(
        messageText: String,
        fallbackLabel: String? = null,
    ): SkillDraft {
        val cleanBody = messageText.trim()
        val titleSource = deriveTitle(cleanBody, fallbackLabel?.trim()?.ifEmpty { null } ?: "chat-skill")
        val suggestedSlug = SkillFrontmatterParser.toSlug(titleSource)
        val description = deriveDescription(
            cleanBody,
            "Reusable checklist distilled from chat.",
        )
        return SkillDraft(
            name = suggestedSlug,
            description = description,
            instructions = cleanBody,
        )
    }

    fun seedRoutineFromBatch(
        cards: List<TimelineItem.HandoffCard>,
        batchRecord: OrchestrationBatchRecord?,
        pinnedProjects: List<PinnedProjectRecord>,
        personaSlug: String,
        skillSlugs: List<String> = emptyList(),
    ): RoutineDraft {
        val primaryCard = cards.firstOrNull()
        val hostLabels = cards.map { it.hostLabel.trim() }.filter { it.isNotEmpty() }.distinct()
        val batchPrompt = cards
            .map { it.promptPreview.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: batchRecord?.tasks?.mapNotNull { it.outcomeSummary?.trim()?.takeIf { s -> s.isNotEmpty() } }?.firstOrNull()
            ?: "Review the completed remote batch results and summarize next actions."

        val isSingleCloud = primaryCard?.targetType == TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT
        val matchedProjectId = if (primaryCard != null) {
            findMatchingPinnedProjectId(
                pinnedProjects = pinnedProjects,
                conversationMode = if (isSingleCloud) {
                    ConversationRecord.MODE_PROJECT_CLOUD
                } else {
                    ConversationRecord.MODE_PROJECT_SSH
                },
                hostLabel = primaryCard.hostLabel,
                workspacePath = primaryCard.workspacePath,
            )
        } else {
            null
        }
        val effectiveMode = when {
            matchedProjectId != null && isSingleCloud -> ConversationRecord.MODE_PROJECT_CLOUD
            matchedProjectId != null -> ConversationRecord.MODE_PROJECT_SSH
            else -> ConversationRecord.MODE_ASSISTANT_LOCAL
        }
        val targetFilter = hostLabels.take(2).joinToString(", ")
        val titleFallback = if (hostLabels.isNotEmpty()) {
            "Follow-up · ${hostLabels.first()}"
        } else {
            "Remote Batch Follow-up"
        }
        return RoutineDraft(
            title = deriveTitle(batchPrompt, titleFallback),
            prompt = batchPrompt,
            schedule = "weekdays@08:30",
            targetMode = effectiveMode,
            projectId = if (effectiveMode == ConversationRecord.MODE_ASSISTANT_LOCAL) null else matchedProjectId,
            personaSlug = personaSlug.trim().ifEmpty { BuiltinPersonas.SLUG_AGYNT },
            skillSlugs = skillSlugs.distinct().take(SlashPromptBuilder.MAX_STACKED_SKILLS),
            triggerKind = RoutineRecord.TRIGGER_KIND_REMOTE_TASK_FINISHED,
            triggerFilter = RoutineTriggerDispatcher.serializeRemoteTaskFilter(
                outcome = RoutineRecord.REMOTE_TASK_OUTCOME_ANY,
                targetFilter = targetFilter,
            ),
        )
    }
}

/**
 * Segmented pill toggle (`Routine` | `Portable Skill`) styled to match the approved
 * Obsidian Dark `Promote to Automation` mockup with >= 48dp touch targets.
 */
@Composable
internal fun AutomationModeToggle(
    selectedTab: AutomationGraduationTab,
    onSelectTab: (AutomationGraduationTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    AgyntSelectableTabBar(
        modifier = modifier
            .fillMaxWidth()
            .clip(AgyntShapes.pill)
            .background(colors.stratumWell)
            .border(1.dp, colors.hairline, AgyntShapes.pill)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf(
            AutomationGraduationTab.ROUTINE to "Routine",
            AutomationGraduationTab.SKILL to "Portable Skill",
        ).forEach { (tab, label) ->
            val selected = selectedTab == tab
            AgyntSelectableTab(
                selected = selected,
                onClick = { onSelectTab(tab) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(AgyntShapes.pill)
                    .background(if (selected) colors.signalSky else colors.stratumWell),
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) colors.inkInverse else colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Emerald context summary pill (`Pre-filled from workstation · my-app`) paired with
 * the active persona label.
 */
@Composable
internal fun GraduationContextStrip(
    contextBadgeLabel: String,
    personaLabel: String?,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier
                .weight(1f, fill = false)
                .clip(AgyntShapes.pill)
                .background(colors.signalEmeraldDim.copy(alpha = 0.7f))
                .border(1.dp, colors.signalEmerald.copy(alpha = 0.35f), AgyntShapes.pill)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(colors.signalEmerald),
            )
            Text(
                text = contextBadgeLabel,
                style = MaterialTheme.typography.labelMedium,
                color = colors.signalEmerald,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!personaLabel.isNullOrBlank()) {
            Text(
                text = personaLabel,
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}

/**
 * Reusable portable `SKILL.md` creation sheet callable from both Chat and Mind.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkillCreationSheet(
    initialDraft: SkillDraft? = null,
    headerTitle: String = "New Skill",
    saveButtonLabel: String? = null,
    contextBadgeLabel: String? = null,
    personaBadgeLabel: String? = null,
    topModeToggle: (@Composable () -> Unit)? = null,
    isSaving: Boolean = false,
    externalError: String? = null,
    onClearError: () -> Unit = {},
    onDismiss: () -> Unit,
    onCreateSkill: (name: String, description: String, instructions: String) -> Unit,
) {
    val colors = AgyntTheme.colors
    val draftKey = remember(initialDraft) {
        if (initialDraft == null) {
            "__new_skill__"
        } else {
            "seed_skill_${initialDraft.name.hashCode()}_${initialDraft.instructions.hashCode()}"
        }
    }
    var skillName by rememberSaveable(draftKey) { mutableStateOf(initialDraft?.name.orEmpty()) }
    var skillDescription by rememberSaveable(draftKey) { mutableStateOf(initialDraft?.description.orEmpty()) }
    var skillInstructions by rememberSaveable(draftKey) { mutableStateOf(initialDraft?.instructions.orEmpty()) }
    var attemptedSave by rememberSaveable(draftKey) { mutableStateOf(false) }

    val nameError = if (attemptedSave && skillName.trim().isEmpty()) "Enter a skill name or slug." else null
    val descError = if (attemptedSave && skillDescription.trim().isEmpty()) "Enter a short description." else null
    val isValid = skillName.trim().isNotEmpty() && skillDescription.trim().isNotEmpty()

    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        confirmValueChange = { target ->
            if (target == SheetValue.Hidden) !isSaving else true
        },
    )

    ModalBottomSheet(
        onDismissRequest = { if (!isSaving) onDismiss() },
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding(),
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
            }

            // Scrollable form body
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                topModeToggle?.invoke()

                if (!contextBadgeLabel.isNullOrBlank()) {
                    GraduationContextStrip(
                        contextBadgeLabel = contextBadgeLabel,
                        personaLabel = personaBadgeLabel,
                    )
                }

                Text(
                    text = "Creates a portable SKILL.md bundle with guided YAML frontmatter ready for routines and remote runs.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )

                OutlinedTextField(
                    value = skillName,
                    onValueChange = {
                        skillName = it
                        onClearError()
                    },
                    label = { Text("Skill name (e.g. meeting-notes)") },
                    isError = nameError != null,
                    supportingText = nameError?.let { msg -> { Text(msg, color = colors.signalCrimson) } },
                    singleLine = true,
                    shape = AgyntShapes.compactRow,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = skillDescription,
                    onValueChange = {
                        skillDescription = it
                        onClearError()
                    },
                    label = { Text("Short description") },
                    isError = descError != null,
                    supportingText = descError?.let { msg -> { Text(msg, color = colors.signalCrimson) } },
                    singleLine = true,
                    shape = AgyntShapes.compactRow,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = skillInstructions,
                    onValueChange = { skillInstructions = it },
                    label = { Text("Instructions (optional)") },
                    minLines = 4,
                    shape = AgyntShapes.compactRow,
                    modifier = Modifier.fillMaxWidth(),
                )

                externalError?.takeIf { it.isNotBlank() }?.let { errText ->
                    Text(
                        text = errText,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.signalCrimson,
                    )
                }
            }

            // Sticky bottom bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.stratumBase)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isSaving,
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
                Button(
                    onClick = {
                        attemptedSave = true
                        if (!isValid) return@Button
                        onClearError()
                        onCreateSkill(skillName.trim(), skillDescription.trim(), skillInstructions.trim())
                    },
                    enabled = !isSaving && skillName.isNotBlank() && skillDescription.isNotBlank(),
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1.4f)
                        .heightIn(min = 48.dp),
                ) {
                    val ctaText = when {
                        isSaving -> stringResource(R.string.action_creating)
                        !saveButtonLabel.isNullOrBlank() -> saveButtonLabel
                        else -> stringResource(R.string.action_create)
                    }
                    Text(ctaText)
                }
            }
        }
    }
}
