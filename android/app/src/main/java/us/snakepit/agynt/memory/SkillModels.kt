package us.snakepit.agynt.memory

import java.util.Locale

data class SkillFrontmatter(
    val name: String,
    val description: String,
    val enabled: Boolean = true,
)

data class SkillEntry(
    val slug: String,
    val name: String,
    val description: String,
    val enabled: Boolean,
    val relativePath: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

/**
 * Pure parser and serializer for portable `SKILL.md` YAML frontmatter
 * (`name`, `description`, optional `enabled`).
 */
object SkillFrontmatterParser {
    private val FRONTMATTER_REGEX = Regex(
        """^\uFEFF?---[ \t]*\r?\n(.*?)\r?\n---[ \t]*(?:\r?\n|$)""",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )

    fun parseStrict(markdown: String): SkillFrontmatter {
        val match = FRONTMATTER_REGEX.find(markdown)
            ?: throw IllegalArgumentException("SKILL.md must start with YAML frontmatter delimited by '---'.")
        val fields = parseKeyValues(match.groupValues[1])
        val name = fields["name"]?.trim().orEmpty()
        val description = fields["description"]?.trim().orEmpty()
        if (name.isEmpty()) {
            throw IllegalArgumentException("SKILL.md frontmatter must include a non-empty 'name'.")
        }
        if (description.isEmpty()) {
            throw IllegalArgumentException("SKILL.md frontmatter must include a non-empty 'description'.")
        }
        val enabled = parseBoolean(fields["enabled"], defaultValue = true)
        return SkillFrontmatter(
            name = name,
            description = description,
            enabled = enabled,
        )
    }

    fun parseLenient(markdown: String, fallbackSlug: String): SkillFrontmatter {
        val match = FRONTMATTER_REGEX.find(markdown)
        if (match == null) {
            return SkillFrontmatter(
                name = fallbackSlug,
                description = extractFallbackDescription(markdown),
                enabled = true,
            )
        }
        val fields = parseKeyValues(match.groupValues[1])
        val name = fields["name"]?.trim().takeIf { !it.isNullOrEmpty() } ?: fallbackSlug
        val description = fields["description"]?.trim().takeIf { !it.isNullOrEmpty() }
            ?: extractFallbackDescription(markdown.substring(match.range.last + 1))
        val enabled = parseBoolean(fields["enabled"], defaultValue = true)
        return SkillFrontmatter(
            name = name,
            description = description,
            enabled = enabled,
        )
    }

    /**
     * Strips leading YAML frontmatter (`--- ... ---`) from a `SKILL.md` document
     * and returns the trimmed Markdown instruction body.
     */
    fun stripFrontmatter(markdown: String): String {
        val match = FRONTMATTER_REGEX.find(markdown) ?: return markdown.removePrefix("\uFEFF").trim()
        return markdown.substring(match.range.last + 1).trim()
    }

    fun setEnabled(markdown: String, enabled: Boolean): String {
        val lineEnding = if (markdown.contains("\r\n")) "\r\n" else "\n"
        val match = FRONTMATTER_REGEX.find(markdown)
        if (match == null) {
            return buildString {
                append("---").append(lineEnding)
                append("enabled: ").append(enabled).append(lineEnding)
                append("---").append(lineEnding)
                append(markdown)
            }
        }
        val headerLines = match.groupValues[1].lines().toMutableList()
        var replaced = false
        for (i in headerLines.indices) {
            val trimmed = headerLines[i].trimStart()
            if (trimmed.startsWith("enabled:")) {
                headerLines[i] = "enabled: $enabled"
                replaced = true
                break
            }
        }
        if (!replaced) {
            headerLines.add("enabled: $enabled")
        }
        val body = markdown.substring(match.range.last + 1)
        return buildString {
            append("---").append(lineEnding)
            append(headerLines.joinToString(lineEnding)).append(lineEnding)
            append("---").append(lineEnding)
            append(body)
        }
    }

    fun toSlug(raw: String): String {
        val cleaned = raw.trim()
            .removePrefix("/")
            .lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9]+"""), "-")
            .trim('-')
            .take(48)
        return cleaned.ifEmpty { "skill" }
    }

    fun buildTemplate(
        name: String,
        description: String,
        instructions: String = "",
    ): String {
        val cleanName = name.trim().ifEmpty { "custom-skill" }
        val cleanDesc = description.trim().ifEmpty { "Describe when and how to apply this skill." }
        val safeName = formatYamlValue(cleanName)
        val safeDesc = formatYamlValue(cleanDesc)
        val body = instructions.trim().ifEmpty {
            """
            # $cleanName

            ## When to use
            Use this skill when the user asks for $cleanDesc.

            ## Instructions
            - Follow a clear, concise structure suited to mobile reading.
            - Ask for clarification only when required details are missing.
            """.trimIndent()
        }
        return buildString {
            appendLine("---")
            appendLine("name: $safeName")
            appendLine("description: $safeDesc")
            appendLine("enabled: true")
            appendLine("---")
            appendLine()
            appendLine(body)
        }
    }

    private fun parseKeyValues(yamlBlock: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val lines = yamlBlock.lines()
        var i = 0
        while (i < lines.size) {
            val rawLine = lines[i]
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                i++
                continue
            }
            // Ignore indented nested list/map lines for top-level scalar extraction
            if (rawLine.startsWith(" ") || rawLine.startsWith("\t")) {
                i++
                continue
            }
            val colonIdx = rawLine.indexOf(':')
            if (colonIdx <= 0) {
                i++
                continue
            }
            val key = rawLine.substring(0, colonIdx).trim().lowercase(Locale.US)
            val rawVal = rawLine.substring(colonIdx + 1).trim()
            if (rawVal == "|" || rawVal == ">" || rawVal == "|-" || rawVal == ">-") {
                val folded = mutableListOf<String>()
                i++
                while (i < lines.size && (lines[i].startsWith(" ") || lines[i].startsWith("\t") || lines[i].isBlank())) {
                    folded.add(lines[i].trim())
                    i++
                }
                result[key] = folded.filter { it.isNotEmpty() }.joinToString(" ").trim()
                continue
            }
            result[key] = unquoteYamlScalar(rawVal)
            i++
        }
        return result
    }

    private fun unquoteYamlScalar(value: String): String {
        if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
        }
        if (value.length >= 2 && value.startsWith("'") && value.endsWith("'")) {
            return value.substring(1, value.length - 1).replace("''", "'")
        }
        return value
    }

    private fun formatYamlValue(value: String): String {
        val needsQuotes = value.any { it in listOf(':', '#', '"', '\'', '\n', '\r') } ||
            value.startsWith("-") ||
            value.startsWith("[") ||
            value.startsWith("{")
        return if (needsQuotes) {
            "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""
        } else {
            value
        }
    }

    private fun parseBoolean(raw: String?, defaultValue: Boolean): Boolean {
        if (raw == null) return defaultValue
        return when (raw.trim().lowercase(Locale.US)) {
            "true", "yes", "on", "1" -> true
            "false", "no", "off", "0" -> false
            else -> defaultValue
        }
    }

    private fun extractFallbackDescription(body: String): String {
        val firstLine = body.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") && it != "---" }
            .orEmpty()
        return firstLine.take(120).ifEmpty { "Personal assistant skill" }
    }
}
