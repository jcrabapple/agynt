package us.snakepit.agynt.ui

import us.snakepit.agynt.acp.AvailableCommand
import us.snakepit.agynt.data.PromptSnippetKind
import us.snakepit.agynt.data.PromptSnippetRecord
import us.snakepit.agynt.memory.CompiledInlineSkills
import us.snakepit.agynt.memory.InlineSkillCompiler
import us.snakepit.agynt.memory.SkillEntry

sealed interface SlashPickerItem {
    val key: String
    val slashLabel: String
    val description: String
    val badge: String

    data class Skill(val entry: SkillEntry) : SlashPickerItem {
        override val key: String = "skill:${entry.slug}"
        override val slashLabel: String = "/${entry.slug}"
        override val description: String = entry.description
        override val badge: String = "Skill"
    }

    data class QuickPhrase(val snippet: PromptSnippetRecord) : SlashPickerItem {
        override val key: String = "phrase:${snippet.snippetId}"
        override val slashLabel: String = "/${snippet.triggerSlug}"
        override val description: String = snippet.title.ifBlank { snippet.content.lineSequence().firstOrNull().orEmpty() }
        override val badge: String = "Phrase"
    }

    data class InstructionCard(
        val snippet: PromptSnippetRecord,
        val isActive: Boolean = snippet.enabled,
    ) : SlashPickerItem {
        override val key: String = "card:${snippet.snippetId}"
        override val slashLabel: String = "/${snippet.triggerSlug}"
        override val description: String = snippet.title.ifBlank { snippet.content.lineSequence().firstOrNull().orEmpty() }
        override val badge: String = if (isActive) "Active Card" else "Card"
    }

    data class Command(val command: AvailableCommand) : SlashPickerItem {
        private val cleanName: String = command.name.trim().removePrefix("/")
        override val key: String = "cmd:$cleanName"
        override val slashLabel: String = "/$cleanName"
        override val description: String = command.description.ifBlank { "Built-in agy command" }
        override val badge: String = "Command"
    }
}

enum class BuiltInClientCommand {
    COMPRESS,
    USAGE,
}

data class ParsedClientCommand(
    val command: BuiltInClientCommand,
    val argument: String = "",
)

object SlashPromptBuilder {
    const val MAX_STACKED_SKILLS = 5

    val BUILT_IN_CLIENT_COMMANDS: List<AvailableCommand> = listOf(
        AvailableCommand(
            name = "compress",
            description = "Summarize and fork into a clean chat",
        ),
        AvailableCommand(
            name = "usage",
            description = "Show current context token counts",
        ),
    )

    /**
     * Parses a built-in client slash command (`/usage` or `/compress`) from [rawPrompt].
     * Returns null for normal prompts or unknown slash commands.
     */
    fun parseBuiltInClientCommand(rawPrompt: String): ParsedClientCommand? {
        val trimmed = rawPrompt.trim()
        if (!trimmed.startsWith("/")) return null
        val firstSpace = trimmed.indexOfFirst { it.isWhitespace() }
        val commandToken = if (firstSpace < 0) trimmed else trimmed.substring(0, firstSpace)
        val arg = if (firstSpace < 0) "" else trimmed.substring(firstSpace + 1).trim()
        return when (commandToken.lowercase()) {
            "/usage" -> if (arg.isEmpty()) ParsedClientCommand(BuiltInClientCommand.USAGE) else null
            "/compress" -> ParsedClientCommand(BuiltInClientCommand.COMPRESS, arg)
            else -> null
        }
    }

    /**
     * Returns the filter query when the composer starts with `/` and has not yet
     * moved past the first token (no whitespace). Returns null otherwise.
     */
    fun extractSlashQuery(draftText: String): String? {
        if (!draftText.startsWith("/")) return null
        if (draftText.any { it.isWhitespace() }) return null
        return draftText.removePrefix("/")
    }

    /**
     * Merges enabled local skills, quick phrases, toggleable instruction cards,
     * built-in client commands (when [includeBuiltInCommands] is true),
     * and ACP `availableCommands` and filters by [query].
     * Disabled skills and disabled quick phrases are never exposed; instruction cards
     * are always exposed so users can toggle them on or off from the slash picker.
     */
    fun filterItems(
        skills: List<SkillEntry>,
        commands: List<AvailableCommand>,
        query: String,
        includeLocalSkills: Boolean = true,
        quickPhrases: List<PromptSnippetRecord> = emptyList(),
        instructionCards: List<PromptSnippetRecord> = emptyList(),
        activeInstructionCardIds: Set<String> = emptySet(),
        includeBuiltInCommands: Boolean = false,
    ): List<SlashPickerItem> {
        val needle = query.trim().removePrefix("/")
        val needleLower = needle.lowercase()
        val skillItems = if (includeLocalSkills) {
            val matchingSkills = skills.asSequence()
                .filter { it.enabled }
                .filter { skill ->
                    needle.isEmpty() ||
                        skill.slug.contains(needle, ignoreCase = true) ||
                        skill.name.contains(needle, ignoreCase = true) ||
                        skill.description.contains(needle, ignoreCase = true)
                }
                .toList()
            val ordered = if (needleLower.isEmpty()) {
                matchingSkills
            } else {
                matchingSkills.sortedBy { skill ->
                    when {
                        skill.slug.lowercase().startsWith(needleLower) ||
                            skill.name.lowercase().startsWith(needleLower) -> 0
                        else -> 1
                    }
                }
            }
            ordered.map { SlashPickerItem.Skill(it) }
        } else {
            emptyList()
        }

        val matchingPhrases = quickPhrases.asSequence()
            .filter { it.kind == PromptSnippetKind.QUICK_PHRASE && it.enabled }
            .filter { snippet ->
                needle.isEmpty() ||
                    snippet.triggerSlug.contains(needle, ignoreCase = true) ||
                    snippet.title.contains(needle, ignoreCase = true) ||
                    snippet.content.contains(needle, ignoreCase = true)
            }
            .toList()
        val orderedPhrases = if (needleLower.isEmpty()) {
            matchingPhrases
        } else {
            matchingPhrases.sortedBy { snippet ->
                when {
                    snippet.triggerSlug.lowercase().startsWith(needleLower) ||
                        snippet.title.lowercase().startsWith(needleLower) -> 0
                    else -> 1
                }
            }
        }
        val phraseItems = orderedPhrases.map { SlashPickerItem.QuickPhrase(it) }

        val matchingCards = instructionCards.asSequence()
            .filter { it.kind == PromptSnippetKind.INSTRUCTION_CARD }
            .filter { snippet ->
                needle.isEmpty() ||
                    snippet.triggerSlug.contains(needle, ignoreCase = true) ||
                    snippet.title.contains(needle, ignoreCase = true) ||
                    snippet.content.contains(needle, ignoreCase = true)
            }
            .toList()
        val orderedCards = if (needleLower.isEmpty()) {
            matchingCards.sortedByDescending { it.snippetId in activeInstructionCardIds || it.enabled }
        } else {
            matchingCards.sortedBy { snippet ->
                when {
                    snippet.triggerSlug.lowercase().startsWith(needleLower) ||
                        snippet.title.lowercase().startsWith(needleLower) -> 0
                    else -> 1
                }
            }
        }
        val cardItems = orderedCards.map { card ->
            val isActive = if (activeInstructionCardIds.isNotEmpty()) {
                card.snippetId in activeInstructionCardIds
            } else {
                card.enabled
            }
            SlashPickerItem.InstructionCard(card, isActive = isActive)
        }

        val skillSlugs = skillItems.mapTo(HashSet()) { it.entry.slug.lowercase() }
        val effectiveCommands = if (includeBuiltInCommands) {
            val seen = HashSet<String>()
            buildList {
                BUILT_IN_CLIENT_COMMANDS.forEach { cmd ->
                    val clean = cmd.name.trim().removePrefix("/").lowercase()
                    if (clean.isNotEmpty() && seen.add(clean)) {
                        add(cmd)
                    }
                }
                commands.forEach { cmd ->
                    val clean = cmd.name.trim().removePrefix("/").lowercase()
                    if (clean.isNotEmpty() && seen.add(clean)) {
                        add(cmd)
                    }
                }
            }
        } else {
            commands
        }
        val matchingCommands = effectiveCommands.asSequence()
            .filter { cmd ->
                val cleanName = cmd.name.trim().removePrefix("/")
                cleanName.isNotEmpty() && cleanName.lowercase() !in skillSlugs
            }
            .filter { cmd ->
                needle.isEmpty() ||
                    cmd.name.contains(needle, ignoreCase = true) ||
                    cmd.description.contains(needle, ignoreCase = true)
            }
            .toList()
        val orderedCommands = if (needleLower.isEmpty()) {
            matchingCommands
        } else {
            matchingCommands.sortedBy { cmd ->
                if (cmd.name.trim().removePrefix("/").lowercase().startsWith(needleLower)) 0 else 1
            }
        }
        val commandItems = orderedCommands.map { SlashPickerItem.Command(it) }

        return skillItems + phraseItems + cardItems + commandItems
    }

    /**
     * Expands a [PromptSnippetKind.QUICK_PHRASE] into the composer draft.
     * Replaces the typed `/query` token when triggered via slash input, or appends
     * cleanly to an existing draft when selected from the `+` menu.
     */
    fun expandQuickPhrase(
        currentDraft: String,
        phraseContent: String,
        hadSlashQuery: Boolean,
    ): String {
        val cleanPhrase = phraseContent.trim()
        if (cleanPhrase.isEmpty()) return currentDraft
        if (hadSlashQuery || currentDraft.isBlank()) {
            return cleanPhrase
        }
        val sep = if (currentDraft.endsWith(" ") || currentDraft.endsWith("\n")) "" else " "
        return "$currentDraft$sep$cleanPhrase"
    }

    /**
     * Adds [skill] to [current] up to [MAX_STACKED_SKILLS], avoiding duplicates.
     */
    fun addStackedSkill(current: List<SkillEntry>, skill: SkillEntry): List<SkillEntry> {
        if (!skill.enabled) return current
        if (current.any { it.slug == skill.slug }) return current
        if (current.size >= MAX_STACKED_SKILLS) return current
        return current + skill
    }

    /**
     * Removes a stacked skill by [slug].
     */
    fun removeStackedSkill(current: List<SkillEntry>, slug: String): List<SkillEntry> =
        current.filterNot { it.slug == slug }

    /**
     * Clean user-facing display text without `/root/agynt/skills/...` or instruction card boilerplate.
     */
    fun formatDisplayPrompt(userPrompt: String, stackedSkills: List<SkillEntry>): String {
        val cleanPrompt = userPrompt.trim()
        val uniqueSkills = stackedSkills
            .filter { it.enabled }
            .distinctBy { it.slug }
            .take(MAX_STACKED_SKILLS)
        if (uniqueSkills.isEmpty()) return cleanPrompt
        val prefix = uniqueSkills.joinToString(" ") { "/${it.slug}" }
        return if (cleanPrompt.isEmpty()) prefix else "$prefix $cleanPrompt"
    }

    /**
     * Assembles the outgoing prompt with progressive-disclosure references for up to
     * [MAX_STACKED_SKILLS] stacked skills and any active [PromptSnippetKind.INSTRUCTION_CARD]
     * guidance blocks. Returns [userPrompt] trimmed when neither skills nor cards are active.
     */
    fun assemblePrompt(
        userPrompt: String,
        stackedSkills: List<SkillEntry>,
        activeInstructionCards: List<PromptSnippetRecord> = emptyList(),
    ): String {
        val cleanPrompt = userPrompt.trim()
        val uniqueSkills = stackedSkills
            .filter { it.enabled }
            .distinctBy { it.slug }
            .take(MAX_STACKED_SKILLS)
        val validCards = activeInstructionCards
            .filter { it.kind == PromptSnippetKind.INSTRUCTION_CARD && it.enabled && it.content.isNotBlank() }
            .distinctBy { it.snippetId }

        if (uniqueSkills.isEmpty() && validCards.isEmpty()) return cleanPrompt

        val sections = mutableListOf<String>()
        if (uniqueSkills.isNotEmpty()) {
            sections.add(
                buildString {
                    appendLine("[Active Skills — read and follow each SKILL.md for this request:")
                    uniqueSkills.forEach { skill ->
                        appendLine("- /${skill.slug} (/root/agynt/skills/${skill.slug}/SKILL.md)")
                    }
                    append("]")
                },
            )
        }
        if (validCards.isNotEmpty()) {
            sections.add(
                buildString {
                    appendLine("[Active Instruction Cards — follow these instructions for this request:")
                    validCards.forEach { card ->
                        appendLine("- ${card.title.trim()}: ${card.content.trim()}")
                    }
                    append("]")
                },
            )
        }

        val header = sections.joinToString("\n\n")
        return if (cleanPrompt.isEmpty()) {
            "$header\n\nApply the selected instructions."
        } else {
            "$header\n\n$cleanPrompt"
        }
    }

    /**
     * Assembles an outgoing remote (SSH / Cloud) prompt by prepending compiled,
     * secret-redacted inline `<active_skills>` instructions instead of local container paths.
     */
    fun assembleInlinePrompt(
        userPrompt: String,
        compiledSkills: CompiledInlineSkills?,
    ): String = InlineSkillCompiler.prependCompiledSkills(userPrompt, compiledSkills)
}
