package us.snakepit.agynt.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import us.snakepit.agynt.acp.TimelineItem
import java.time.Instant

enum class ExportFormat(
    val extension: String,
    val mimeType: String,
    val label: String,
    val description: String,
) {
    MARKDOWN(
        extension = "md",
        mimeType = "text/markdown",
        label = "Markdown (.md)",
        description = "Readable transcript for notes",
    ),
    JSON(
        extension = "json",
        mimeType = "application/json",
        label = "JSON (.json)",
        description = "Structured messages and metadata",
    ),
}

data class ExportOptions(
    val format: ExportFormat = ExportFormat.MARKDOWN,
    val includeReasoningAndTools: Boolean = true,
)

/**
 * Pure-JVM transcript exporter supporting Markdown (.md) and structured JSON (.json).
 * Only exports conversation metadata and persisted timeline items — never private keys,
 * SSH passphrases, or OAuth tokens.
 */
object ConversationExporter {
    private val prettyJson = Json { prettyPrint = true }
    private val invalidFilenameChars = Regex("""[^a-zA-Z0-9._-]+""")

    fun export(
        conversation: ConversationRecord,
        items: List<TimelineItem>,
        options: ExportOptions,
        exportedAt: String = Instant.now().toString(),
    ): String = when (options.format) {
        ExportFormat.MARKDOWN -> exportToMarkdown(
            conversation = conversation,
            items = items,
            includeReasoningAndTools = options.includeReasoningAndTools,
            exportedAt = exportedAt,
        )
        ExportFormat.JSON -> exportToJson(
            conversation = conversation,
            items = items,
            includeReasoningAndTools = options.includeReasoningAndTools,
            exportedAt = exportedAt,
        )
    }

    fun exportToMarkdown(
        conversation: ConversationRecord,
        items: List<TimelineItem>,
        includeReasoningAndTools: Boolean = true,
        exportedAt: String = Instant.now().toString(),
    ): String {
        val filtered = filterItems(items, includeReasoningAndTools)
        return buildString {
            appendLine("# ${conversation.title.ifBlank { "Untitled Chat" }}")
            appendLine()
            appendLine("- **Mode:** ${modeDisplayName(conversation.mode)}")
            appendLine("- **Workspace:** `${conversation.workspacePath}`")
            conversation.modelId?.takeIf { it.isNotBlank() }?.let {
                appendLine("- **Model:** `$it`")
            }
            appendLine("- **Created:** ${conversation.createdAt}")
            appendLine("- **Updated:** ${conversation.updatedAt}")
            appendLine("- **Exported:** $exportedAt")
            appendLine()
            appendLine("---")
            appendLine()

            if (filtered.isEmpty()) {
                appendLine("_No messages in this conversation._")
                return@buildString
            }

            filtered.forEachIndexed { index, item ->
                if (index > 0) appendLine()
                when (item) {
                    is TimelineItem.UserMessage -> {
                        appendLine("## You")
                        appendLine()
                        appendLine(item.text.trimEnd())
                    }
                    is TimelineItem.AssistantMessage -> {
                        appendLine("## Agynt")
                        appendLine()
                        appendLine(item.text.trimEnd())
                    }
                    is TimelineItem.ThoughtBlock -> {
                        appendLine("### Reasoning")
                        appendLine()
                        item.text.trimEnd().lines().forEach { line ->
                            appendLine("> $line")
                        }
                    }
                    is TimelineItem.ToolCallBlock -> {
                        appendLine("### Tool: ${item.title} (${item.status})")
                        appendLine()
                        appendLine("- **Kind:** `${item.kind}`")
                        if (item.detail.isNotBlank()) {
                            appendLine()
                            appendLine("```text")
                            appendLine(item.detail.trimEnd())
                            appendLine("```")
                        }
                    }
                    is TimelineItem.SystemNotice -> {
                        val label = if (item.isError) "Error" else "Notice"
                        appendLine("> **$label:** ${item.message.trim()}")
                    }
                    is TimelineItem.HandoffCard -> {
                        appendLine("> **Project Handoff** (${item.hostLabel} · `${item.workspacePath}` · ${item.status}): ${item.promptPreview.trim()}")
                    }
                }
            }
        }
    }

    fun exportToJson(
        conversation: ConversationRecord,
        items: List<TimelineItem>,
        includeReasoningAndTools: Boolean = true,
        exportedAt: String = Instant.now().toString(),
    ): String {
        val filtered = filterItems(items, includeReasoningAndTools)
        val root = buildJsonObject {
            put("schemaVersion", 1)
            put("exportedAt", exportedAt)
            put("includeReasoningAndTools", includeReasoningAndTools)
            put(
                "conversation",
                buildJsonObject {
                    put("conversationId", conversation.conversationId)
                    put("title", conversation.title)
                    put("mode", conversation.mode)
                    put("workspacePath", conversation.workspacePath)
                    conversation.modelId?.let { put("modelId", it) }
                    conversation.thoughtLevel?.let { put("thoughtLevel", it) }
                    put("isPinned", conversation.isPinned)
                    put("createdAt", conversation.createdAt)
                    put("updatedAt", conversation.updatedAt)
                },
            )
            put(
                "messages",
                buildJsonArray {
                    filtered.forEachIndexed { idx, item ->
                        add(
                            buildJsonObject {
                                put("seq", idx + 1)
                                put("id", item.id)
                                when (item) {
                                    is TimelineItem.UserMessage -> {
                                        put("role", "user")
                                        put("content", item.text)
                                    }
                                    is TimelineItem.AssistantMessage -> {
                                        put("role", "assistant")
                                        put("content", item.text)
                                    }
                                    is TimelineItem.ThoughtBlock -> {
                                        put("role", "thought")
                                        put("content", item.text)
                                    }
                                    is TimelineItem.ToolCallBlock -> {
                                        put("role", "tool")
                                        put("toolCallId", item.toolCallId)
                                        put("title", item.title)
                                        put("kind", item.kind)
                                        put("status", item.status)
                                        put("content", item.detail)
                                    }
                                    is TimelineItem.SystemNotice -> {
                                        put("role", "system")
                                        put("isError", item.isError)
                                        put("content", item.message)
                                    }
                                    is TimelineItem.HandoffCard -> {
                                        put("role", "handoff")
                                        put("targetConversationId", item.targetConversationId)
                                        put("hostLabel", item.hostLabel)
                                        put("workspacePath", item.workspacePath)
                                        put("status", item.status)
                                        put("content", item.promptPreview)
                                    }
                                }
                            },
                        )
                    }
                },
            )
        }
        return prettyJson.encodeToString(root) + "\n"
    }

    fun suggestFilename(title: String, format: ExportFormat): String {
        val slug = title
            .trim()
            .lowercase()
            .replace(invalidFilenameChars, "-")
            .trim('-', '.')
            .take(60)
            .ifBlank { "agynt-chat" }
        return "$slug.${format.extension}"
    }

    private fun filterItems(
        items: List<TimelineItem>,
        includeReasoningAndTools: Boolean,
    ): List<TimelineItem> = if (includeReasoningAndTools) {
        items
    } else {
        items.filterNot { it is TimelineItem.ThoughtBlock || it is TimelineItem.ToolCallBlock }
    }

    private fun modeDisplayName(mode: String): String = when (mode) {
        ConversationRecord.MODE_PROJECT_SSH -> "Project (SSH)"
        ConversationRecord.MODE_PROJECT_CLOUD -> "Project (Cloud)"
        else -> "Assistant (On Device)"
    }
}
