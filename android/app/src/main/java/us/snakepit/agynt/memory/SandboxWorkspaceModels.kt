package us.snakepit.agynt.memory

import java.util.Locale

enum class SandboxFileType {
    DIRECTORY,
    MARKDOWN,
    CSV,
    JSON,
    CODE,
    TEXT,
    IMAGE,
    BINARY,
    ;

    companion object {
        private val CODE_EXTENSIONS = mapOf(
            "py" to ("Python" to "python"),
            "kt" to ("Kotlin" to "kotlin"),
            "kts" to ("Kotlin" to "kotlin"),
            "java" to ("Java" to "kotlin"),
            "js" to ("JavaScript" to "javascript"),
            "mjs" to ("JavaScript" to "javascript"),
            "cjs" to ("JavaScript" to "javascript"),
            "jsx" to ("JSX" to "javascript"),
            "ts" to ("TypeScript" to "typescript"),
            "tsx" to ("TSX" to "typescript"),
            "sh" to ("Shell" to "bash"),
            "bash" to ("Bash" to "bash"),
            "zsh" to ("Zsh" to "bash"),
            "sql" to ("SQL" to "sql"),
            "go" to ("Go" to "go"),
            "rs" to ("Rust" to "plain"),
            "c" to ("C" to "plain"),
            "h" to ("C Header" to "plain"),
            "cpp" to ("C++" to "plain"),
            "hpp" to ("C++ Header" to "plain"),
            "html" to ("HTML" to "html"),
            "htm" to ("HTML" to "html"),
            "xml" to ("XML" to "html"),
            "css" to ("CSS" to "plain"),
            "yaml" to ("YAML" to "plain"),
            "yml" to ("YAML" to "plain"),
            "toml" to ("TOML" to "plain"),
            "ini" to ("INI" to "plain"),
            "conf" to ("Config" to "plain"),
            "cfg" to ("Config" to "plain"),
            "env" to ("Env" to "bash"),
            "rb" to ("Ruby" to "python"),
            "php" to ("PHP" to "plain"),
            "r" to ("R" to "plain"),
            "dockerfile" to ("Dockerfile" to "bash"),
        )

        private val TEXT_EXTENSIONS = setOf(
            "txt", "log", "out", "err", "tsv", "diff", "patch", "gitignore", "properties",
        )

        private val IMAGE_EXTENSIONS = mapOf(
            "png" to ("PNG Image" to "image/png"),
            "jpg" to ("JPEG Image" to "image/jpeg"),
            "jpeg" to ("JPEG Image" to "image/jpeg"),
            "webp" to ("WebP Image" to "image/webp"),
        )

        fun classify(name: String, isDirectory: Boolean): SandboxFileType {
            if (isDirectory) return DIRECTORY
            val ext = extensionOf(name)
            return when {
                ext == "md" || ext == "markdown" -> MARKDOWN
                ext == "csv" -> CSV
                ext == "json" || ext == "jsonl" -> JSON
                ext in IMAGE_EXTENSIONS -> IMAGE
                ext in CODE_EXTENSIONS || name.equals("Dockerfile", ignoreCase = true) ||
                    name.equals("Makefile", ignoreCase = true) -> CODE
                ext in TEXT_EXTENSIONS || ext.isEmpty() -> TEXT
                else -> BINARY
            }
        }

        fun typeLabel(name: String, isDirectory: Boolean, isProtected: Boolean): String {
            if (isProtected) return "Core"
            if (isDirectory) return "Folder"
            val ext = extensionOf(name)
            return when {
                ext == "md" || ext == "markdown" -> "Markdown"
                ext == "csv" -> "CSV"
                ext == "json" -> "JSON"
                ext == "jsonl" -> "JSONL"
                ext in IMAGE_EXTENSIONS -> IMAGE_EXTENSIONS.getValue(ext).first
                ext in CODE_EXTENSIONS -> CODE_EXTENSIONS.getValue(ext).first
                name.equals("Dockerfile", ignoreCase = true) -> "Dockerfile"
                name.equals("Makefile", ignoreCase = true) -> "Makefile"
                ext in TEXT_EXTENSIONS -> ext.uppercase(Locale.US)
                ext.isEmpty() -> "Text"
                else -> ext.uppercase(Locale.US)
            }
        }

        fun languageHint(name: String): String {
            val ext = extensionOf(name)
            if (ext == "json" || ext == "jsonl") return "json"
            if (ext in CODE_EXTENSIONS) return CODE_EXTENSIONS.getValue(ext).second
            if (name.equals("Dockerfile", ignoreCase = true) || name.equals("Makefile", ignoreCase = true)) {
                return "bash"
            }
            return "plain"
        }

        fun mimeTypeFor(name: String): String {
            val ext = extensionOf(name)
            return when {
                ext in IMAGE_EXTENSIONS -> IMAGE_EXTENSIONS.getValue(ext).second
                ext == "md" || ext == "markdown" -> "text/markdown"
                ext == "csv" -> "text/csv"
                ext == "json" || ext == "jsonl" -> "application/json"
                ext == "html" || ext == "htm" -> "text/html"
                ext == "xml" -> "application/xml"
                ext == "pdf" -> "application/pdf"
                ext == "zip" -> "application/zip"
                ext in CODE_EXTENSIONS || ext in TEXT_EXTENSIONS -> "text/plain"
                else -> "application/octet-stream"
            }
        }

        private fun extensionOf(name: String): String {
            val clean = name.substringAfterLast('/')
            val dot = clean.lastIndexOf('.')
            if (dot <= 0 || dot == clean.length - 1) return ""
            return clean.substring(dot + 1).lowercase(Locale.US)
        }
    }
}

data class SandboxFileEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val itemCount: Int = 0,
    val fileType: SandboxFileType,
    val typeLabel: String,
    val isProtected: Boolean,
    val lastModifiedMs: Long,
    val isSymlink: Boolean = false,
)

sealed interface SandboxFilePreview {
    val relativePath: String
    val sizeBytes: Long

    data class Text(
        override val relativePath: String,
        val content: String,
        val fileType: SandboxFileType,
        val languageHint: String,
        override val sizeBytes: Long,
    ) : SandboxFilePreview

    data class Csv(
        override val relativePath: String,
        val headers: List<String>,
        val rows: List<List<String>>,
        val rawContent: String,
        val totalRows: Int,
        val truncatedRows: Boolean,
        override val sizeBytes: Long,
    ) : SandboxFilePreview

    data class Image(
        override val relativePath: String,
        val bytes: ByteArray,
        val mimeType: String,
        override val sizeBytes: Long,
    ) : SandboxFilePreview {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Image) return false
            return relativePath == other.relativePath &&
                mimeType == other.mimeType &&
                sizeBytes == other.sizeBytes &&
                bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int {
            var result = relativePath.hashCode()
            result = 31 * result + bytes.contentHashCode()
            result = 31 * result + mimeType.hashCode()
            result = 31 * result + sizeBytes.hashCode()
            return result
        }
    }

    data class TooLarge(
        override val relativePath: String,
        override val sizeBytes: Long,
        val maxPreviewBytes: Long,
    ) : SandboxFilePreview

    data class Binary(
        override val relativePath: String,
        override val sizeBytes: Long,
        val mimeType: String,
    ) : SandboxFilePreview
}

data class DeletedSandboxBackup(
    val relativePath: String,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DeletedSandboxBackup) return false
        return relativePath == other.relativePath && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * relativePath.hashCode() + bytes.contentHashCode()
}

/**
 * RFC 4180-compatible CSV parser for inline workspace table previews.
 * Handles quoted fields, escaped double-quotes (`""`), and embedded commas/newlines.
 */
object SandboxCsvParser {
    const val MAX_PREVIEW_ROWS = 100
    const val MAX_PREVIEW_COLUMNS = 24

    fun parse(
        relativePath: String,
        rawContent: String,
        sizeBytes: Long,
        maxRows: Int = MAX_PREVIEW_ROWS,
        maxColumns: Int = MAX_PREVIEW_COLUMNS,
    ): SandboxFilePreview.Csv {
        val parsedRows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        val len = rawContent.length

        while (i < len) {
            val ch = rawContent[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < len && rawContent[i + 1] == '"') {
                        field.append('"')
                        i += 2
                    } else {
                        inQuotes = false
                        i++
                    }
                } else {
                    field.append(ch)
                    i++
                }
            } else {
                when (ch) {
                    '"' -> {
                        inQuotes = true
                        i++
                    }
                    ',' -> {
                        currentRow.add(field.toString().trim())
                        field.clear()
                        i++
                    }
                    '\r' -> {
                        currentRow.add(field.toString().trim())
                        field.clear()
                        if (currentRow.any { it.isNotEmpty() }) {
                            parsedRows.add(currentRow.take(maxColumns))
                        }
                        currentRow.clear()
                        i += if (i + 1 < len && rawContent[i + 1] == '\n') 2 else 1
                    }
                    '\n' -> {
                        currentRow.add(field.toString().trim())
                        field.clear()
                        if (currentRow.any { it.isNotEmpty() }) {
                            parsedRows.add(currentRow.take(maxColumns))
                        }
                        currentRow.clear()
                        i++
                    }
                    else -> {
                        field.append(ch)
                        i++
                    }
                }
            }
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString().trim())
            if (currentRow.any { it.isNotEmpty() }) {
                parsedRows.add(currentRow.take(maxColumns))
            }
        }

        if (parsedRows.isEmpty()) {
            return SandboxFilePreview.Csv(
                relativePath = relativePath,
                headers = emptyList(),
                rows = emptyList(),
                rawContent = rawContent,
                totalRows = 0,
                truncatedRows = false,
                sizeBytes = sizeBytes,
            )
        }

        val headers = parsedRows.first()
        val dataRows = parsedRows.drop(1)
        val truncated = dataRows.size > maxRows
        val colCount = headers.size.coerceAtLeast(1)
        val normalizedRows = dataRows.take(maxRows).map { row ->
            if (row.size >= colCount) {
                row.take(colCount)
            } else {
                row + List(colCount - row.size) { "" }
            }
        }
        return SandboxFilePreview.Csv(
            relativePath = relativePath,
            headers = headers,
            rows = normalizedRows,
            rawContent = rawContent,
            totalRows = dataRows.size,
            truncatedRows = truncated,
            sizeBytes = sizeBytes,
        )
    }
}
