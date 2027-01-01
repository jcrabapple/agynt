package us.snakepit.agynt.ui

import us.snakepit.agynt.acp.AvailableCommand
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

    data class Command(val command: AvailableCommand) : SlashPickerItem {
        private val cleanName: String = command.name.trim().removePrefix("/")
        override val key: String = "cmd:$cleanName"
        override val slashLabel: String = "/$cleanName"
        override val description: String = command.description.ifBlank { "Built-in agy command" }
        override val badge: String = "Command"
    }
}

object SlashPromptBuilder {
    const val MAX_STACKED_SKILLS = 5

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
     * Merges enabled local skills with ACP `availableCommands` and filters by [query].
     * Disabled skills are never exposed.
     */
    fun filterItems(
        skills: List<SkillEntry>,
        commands: List<AvailableCommand>,
        query: String,
        includeLocalSkills: Boolean = true,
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

        val skillSlugs = skillItems.mapTo(HashSet()) { it.entry.slug.lowercase() }
        val matchingCommands = commands.asSequence()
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

        return skillItems + commandItems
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
     * Clean user-facing display text without `/root/agynt/skills/...` boilerplate.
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
     * [MAX_STACKED_SKILLS] stacked skills. Returns [userPrompt] trimmed when no skills
     * are stacked.
     */
    fun assemblePrompt(userPrompt: String, stackedSkills: List<SkillEntry>): String {
        val cleanPrompt = userPrompt.trim()
        val uniqueSkills = stackedSkills
            .filter { it.enabled }
            .distinctBy { it.slug }
            .take(MAX_STACKED_SKILLS)
        if (uniqueSkills.isEmpty()) return cleanPrompt

        val header = buildString {
            appendLine("[Active Skills — read and follow each SKILL.md for this request:")
            uniqueSkills.forEach { skill ->
                appendLine("- /${skill.slug} (/root/agynt/skills/${skill.slug}/SKILL.md)")
            }
            append("]")
        }
        return if (cleanPrompt.isEmpty()) {
            "$header\n\nApply the selected skill(s)."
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
