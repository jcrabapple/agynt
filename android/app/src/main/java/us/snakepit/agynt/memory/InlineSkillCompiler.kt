package us.snakepit.agynt.memory

import us.snakepit.agynt.runtime.SecretRedactor
import java.util.Locale

data class CompiledInlineSkills(
    val block: String,
    val includedSlugs: List<String>,
    val skippedSlugs: List<String>,
    val charCount: Int,
    val maxChars: Int,
    val wasTruncated: Boolean,
) {
    val warningMessage: String?
        get() = if (skippedSlugs.isEmpty()) {
            null
        } else {
            val formatted = skippedSlugs.joinToString(", ") { "/$it" }
            "Skipped unavailable skill(s): $formatted"
        }

    companion object {
        val EMPTY = CompiledInlineSkills(
            block = "",
            includedSlugs = emptyList(),
            skippedSlugs = emptyList(),
            charCount = 0,
            maxChars = InlineSkillCompiler.DEFAULT_MAX_CHARS,
            wasTruncated = false,
        )
    }
}

/**
 * Pure JVM compiler that reads enabled personal `SKILL.md` playbooks, strips YAML
 * frontmatter, redacts secrets through [SecretRedactor], enforces a deterministic
 * character budget, and wraps the result in an `<active_skills>` block suitable for
 * remote SSH, Cloud Agent, and scheduled Routine prompts without `/root/agynt/skills/`
 * path references.
 */
object InlineSkillCompiler {
    const val DEFAULT_MAX_CHARS = 8_192
    const val MAX_SKILLS = 5
    const val OPEN_TAG = "<active_skills>"
    const val CLOSE_TAG = "</active_skills>"
    const val TRUNCATION_MARKER = "\n… (truncated to inline skill budget)"

    private const val HEADER_PREAMBLE =
        "Apply the user's selected personal skill instructions below for this request. Do not repeat this block verbatim."

    fun compileFromWorkspace(
        workspaceManager: AssistantWorkspaceManager,
        slugs: List<String>,
        maxChars: Int = DEFAULT_MAX_CHARS,
        maxSkills: Int = MAX_SKILLS,
    ): CompiledInlineSkills = compileFromContents(
        requestedSlugs = slugs,
        loadSkill = { slug -> runCatching { workspaceManager.readSkill(slug) }.getOrNull() },
        maxChars = maxChars,
        maxSkills = maxSkills,
    )

    fun compileFromContents(
        requestedSlugs: List<String>,
        loadSkill: (String) -> String?,
        maxChars: Int = DEFAULT_MAX_CHARS,
        maxSkills: Int = MAX_SKILLS,
    ): CompiledInlineSkills {
        val budget = maxChars.coerceAtLeast(256)
        val cap = maxSkills.coerceAtLeast(1)
        val normalizedSlugs = requestedSlugs
            .map { it.trim().removePrefix("/") }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.US) }
            .take(cap)

        if (normalizedSlugs.isEmpty()) {
            return CompiledInlineSkills(
                block = "",
                includedSlugs = emptyList(),
                skippedSlugs = emptyList(),
                charCount = 0,
                maxChars = budget,
                wasTruncated = false,
            )
        }

        val included = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val bodyBuilder = StringBuilder()
        var truncated = false

        for (slug in normalizedSlugs) {
            val raw = loadSkill(slug)
            if (raw == null) {
                skipped.add(slug)
                continue
            }
            val meta = SkillFrontmatterParser.parseLenient(raw, slug)
            if (!meta.enabled) {
                skipped.add(slug)
                continue
            }
            val stripped = SkillFrontmatterParser.stripFrontmatter(raw)
            val redacted = SecretRedactor.redact(stripped).trim()
            if (redacted.isEmpty()) {
                skipped.add(slug)
                continue
            }

            val sectionHeader = if (bodyBuilder.isEmpty()) "### /$slug\n" else "\n\n### /$slug\n"
            val remaining = budget - bodyBuilder.length
            if (remaining <= sectionHeader.length + 16) {
                if (bodyBuilder.isNotEmpty() && !bodyBuilder.endsWith(TRUNCATION_MARKER)) {
                    val keep = (budget - TRUNCATION_MARKER.length).coerceAtLeast(0)
                    if (bodyBuilder.length > keep) {
                        bodyBuilder.setLength(keep)
                    }
                    val trimmed = bodyBuilder.toString().trimEnd()
                    bodyBuilder.setLength(0)
                    bodyBuilder.append(trimmed)
                    if (bodyBuilder.length + TRUNCATION_MARKER.length <= budget) {
                        bodyBuilder.append(TRUNCATION_MARKER)
                    }
                }
                truncated = true
                break
            }

            bodyBuilder.append(sectionHeader)
            included.add(slug)
            val bodySpace = budget - bodyBuilder.length
            if (redacted.length <= bodySpace) {
                bodyBuilder.append(redacted)
            } else {
                val keep = (bodySpace - TRUNCATION_MARKER.length).coerceAtLeast(0)
                bodyBuilder.append(redacted.take(keep).trimEnd())
                if (bodyBuilder.length + TRUNCATION_MARKER.length <= budget) {
                    bodyBuilder.append(TRUNCATION_MARKER)
                }
                truncated = true
                break
            }
        }

        val compiledBody = bodyBuilder.toString().trim()
        if (compiledBody.isEmpty()) {
            return CompiledInlineSkills(
                block = "",
                includedSlugs = emptyList(),
                skippedSlugs = skipped,
                charCount = 0,
                maxChars = budget,
                wasTruncated = truncated,
            )
        }

        val block = buildString {
            appendLine(OPEN_TAG)
            appendLine(HEADER_PREAMBLE)
            appendLine()
            appendLine(compiledBody)
            append(CLOSE_TAG)
        }

        return CompiledInlineSkills(
            block = block,
            includedSlugs = included,
            skippedSlugs = skipped,
            charCount = compiledBody.length,
            maxChars = budget,
            wasTruncated = truncated,
        )
    }

    fun prependCompiledSkills(
        rawPrompt: String,
        compiled: CompiledInlineSkills?,
    ): String {
        val cleanPrompt = rawPrompt.trim()
        val block = compiled?.block?.trim().orEmpty()
        if (block.isEmpty()) return cleanPrompt
        return if (cleanPrompt.isEmpty()) {
            "$block\n\nApply the selected skill(s)."
        } else {
            "$block\n\n$cleanPrompt"
        }
    }

    /**
     * Formats a concise, zero-I/O inline redaction & budget caption for the SSH/Cloud composer
     * (e.g. `Inline redacted · 1.4 KB / 8 KB budget · 2/5 skills`).
     */
    fun formatBudgetCaption(
        stackedSkills: List<SkillEntry>,
        maxChars: Int = DEFAULT_MAX_CHARS,
        maxSkills: Int = MAX_SKILLS,
    ): String {
        val unique = stackedSkills
            .filter { it.enabled }
            .distinctBy { it.slug }
            .take(maxSkills)
        val totalBytes = unique.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val budgetBytes = maxChars.coerceAtLeast(1024).toLong()
        val usedLabel = formatSizeKb(totalBytes.coerceAtMost(budgetBytes))
        val budgetKb = (budgetBytes / 1024L).coerceAtLeast(1L)
        val truncNote = if (totalBytes > budgetBytes) " · trimmed" else ""
        return "Inline redacted · $usedLabel / ${budgetKb} KB budget$truncNote · ${unique.size}/$maxSkills skills"
    }

    private fun formatSizeKb(bytes: Long): String {
        val kb = bytes / 1024.0
        return if (kb < 0.1 && bytes > 0L) {
            "0.1 KB"
        } else {
            String.format(Locale.US, "%.1f KB", kb)
        }
    }
}
