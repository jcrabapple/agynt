package us.snakepit.agynt.memory

import java.util.Locale

data class SkillFrontmatter(
    val name: String,
    val description: String,
    val enabled: Boolean = true,
)

data class SkillBundleFile(
    val relativePath: String,
    val sizeBytes: Long,
    val isTextPreviewable: Boolean = isTextPreviewableSkillFile(relativePath),
) {
    val folderGroup: String
        get() {
            val slash = relativePath.indexOf('/')
            return if (slash > 0) "${relativePath.substring(0, slash)}/" else ""
        }
}

sealed class SkillBundleFileContent {
    data class Text(
        val relativePath: String,
        val sizeBytes: Long,
        val content: String,
        val truncated: Boolean = false,
    ) : SkillBundleFileContent()

    data class Binary(
        val relativePath: String,
        val sizeBytes: Long,
        val mimeHint: String,
    ) : SkillBundleFileContent()
}

data class SkillEntry(
    val slug: String,
    val name: String,
    val description: String,
    val enabled: Boolean,
    val relativePath: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val bundledFiles: List<SkillBundleFile> = emptyList(),
    val totalFileCount: Int = 1 + bundledFiles.size,
) {
    val bundledFileCount: Int get() = bundledFiles.size
}

private val SKILL_BUNDLE_TEXT_EXTENSIONS = setOf(
    "md", "markdown", "txt", "json", "yaml", "yml", "toml", "xml", "csv", "tsv",
    "py", "sh", "bash", "zsh", "js", "mjs", "cjs", "ts", "tsx", "jsx",
    "kt", "kts", "java", "go", "rs", "rb", "php", "pl", "lua", "r",
    "c", "h", "cpp", "hpp", "cc", "cs", "swift", "sql", "html", "htm", "css", "scss",
    "ini", "cfg", "conf", "env", "properties", "gitignore", "dockerfile", "makefile",
)

private val SKILL_BUNDLE_BINARY_EXTENSIONS = setOf(
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "heic", "avif",
    "pdf", "zip", "gz", "tar", "tgz", "xz", "bz2", "7z", "rar",
    "mp3", "wav", "ogg", "m4a", "flac", "mp4", "mov", "webm", "mkv",
    "ttf", "otf", "woff", "woff2", "eot",
    "so", "dll", "exe", "dylib", "class", "jar", "apk", "dex", "wasm", "bin", "dat",
)

private val SKILL_BUNDLE_FOLDER_ORDER = listOf(
    "scripts/",
    "references/",
    "templates/",
    "assets/",
)

fun skillBundleFolderSortRank(folderGroup: String): Int {
    val idx = SKILL_BUNDLE_FOLDER_ORDER.indexOf(folderGroup.lowercase(Locale.US))
    return when {
        idx >= 0 -> idx
        folderGroup.isNotEmpty() -> SKILL_BUNDLE_FOLDER_ORDER.size
        else -> SKILL_BUNDLE_FOLDER_ORDER.size + 1
    }
}

fun isTextPreviewableSkillFile(relativePath: String): Boolean {
    val fileName = relativePath.substringAfterLast('/')
    val dot = fileName.lastIndexOf('.')
    if (dot <= 0 || dot == fileName.length - 1) {
        val lowerName = fileName.lowercase(Locale.US)
        return lowerName in setOf("makefile", "dockerfile", "license", "readme", "changelog")
    }
    val ext = fileName.substring(dot + 1).lowercase(Locale.US)
    if (ext in SKILL_BUNDLE_BINARY_EXTENSIONS) return false
    if (ext in SKILL_BUNDLE_TEXT_EXTENSIONS) return true
    return true
}

fun skillBundleMimeHint(relativePath: String): String {
    val ext = relativePath.substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.US)
    return when (ext) {
        "png" -> "PNG image"
        "jpg", "jpeg" -> "JPEG image"
        "gif" -> "GIF image"
        "webp" -> "WebP image"
        "pdf" -> "PDF document"
        "zip", "gz", "tar", "tgz", "xz", "7z" -> "Compressed archive (.$ext)"
        "mp3", "wav", "ogg", "m4a", "flac" -> "Audio file (.$ext)"
        "mp4", "mov", "webm", "mkv" -> "Video file (.$ext)"
        "ttf", "otf", "woff", "woff2" -> "Font file (.$ext)"
        "wasm" -> "WebAssembly binary"
        "" -> "Binary file"
        else -> "Binary asset (.$ext)"
    }
}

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
