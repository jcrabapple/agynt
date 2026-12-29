package us.snakepit.agynt

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.ConversationExporter
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ExportFormat
import us.snakepit.agynt.data.ExportOptions

class ConversationExporterTest {

    private val sampleConversation = ConversationRecord(
        conversationId = "conv-42",
        mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
        workspacePath = "/root/agynt",
        title = "Agynt local storage plan",
        preview = "We should schedule the sqlite migration...",
        modelId = "gemini-2.5-pro",
        thoughtLevel = "medium",
        isPinned = true,
        updatedAt = "2026-12-29T08:00:00Z",
        createdAt = "2026-12-29T07:30:00Z",
    )

    private val sampleItems = listOf(
        TimelineItem.UserMessage("u1", "Plan the sqlite migration."),
        TimelineItem.ThoughtBlock("th1", "Check FTS5 support and API 26 fallback."),
        TimelineItem.ToolCallBlock(
            id = "tc1",
            toolCallId = "call_1",
            title = "Read AgyntDbHelper.kt",
            kind = "read",
            status = "completed",
            detail = "SCHEMA_VERSION = 2",
        ),
        TimelineItem.AssistantMessage("a1", "Upgrade to schema version 3 with FTS5 and FTS4 fallback."),
        TimelineItem.SystemNotice("s1", "Session saved.", isError = false),
        TimelineItem.HandoffCard(
            id = "h1",
            targetConversationId = "conv-remote",
            hostLabel = "workstation",
            workspacePath = "~/src/agynt",
            promptPreview = "Run unit tests",
            status = "completed",
        ),
    )

    @Test
    fun exportsMarkdownWithAndWithoutReasoningAndTools() {
        val fullMd = ConversationExporter.export(
            conversation = sampleConversation,
            items = sampleItems,
            options = ExportOptions(format = ExportFormat.MARKDOWN, includeReasoningAndTools = true),
            exportedAt = "2026-12-29T09:00:00Z",
        )
        assertTrue(fullMd.contains("# Agynt local storage plan"))
        assertTrue(fullMd.contains("## You"))
        assertTrue(fullMd.contains("## Agynt"))
        assertTrue(fullMd.contains("### Reasoning"))
        assertTrue(fullMd.contains("Check FTS5 support"))
        assertTrue(fullMd.contains("### Tool: Read AgyntDbHelper.kt (completed)"))
        assertTrue(fullMd.contains("SCHEMA_VERSION = 2"))
        assertTrue(fullMd.contains("Project Handoff"))

        val cleanMd = ConversationExporter.export(
            conversation = sampleConversation,
            items = sampleItems,
            options = ExportOptions(format = ExportFormat.MARKDOWN, includeReasoningAndTools = false),
            exportedAt = "2026-12-29T09:00:00Z",
        )
        assertTrue(cleanMd.contains("Plan the sqlite migration."))
        assertTrue(cleanMd.contains("Upgrade to schema version 3"))
        assertFalse(cleanMd.contains("### Reasoning"))
        assertFalse(cleanMd.contains("Check FTS5 support"))
        assertFalse(cleanMd.contains("Read AgyntDbHelper.kt"))
    }

    @Test
    fun exportsValidJsonWithOptionalFiltering() {
        val fullJsonStr = ConversationExporter.export(
            conversation = sampleConversation,
            items = sampleItems,
            options = ExportOptions(format = ExportFormat.JSON, includeReasoningAndTools = true),
            exportedAt = "2026-12-29T09:00:00Z",
        )
        val fullRoot = Json.parseToJsonElement(fullJsonStr).jsonObject
        assertEquals(1, fullRoot["schemaVersion"]!!.jsonPrimitive.int)
        assertTrue(fullRoot["includeReasoningAndTools"]!!.jsonPrimitive.boolean)
        assertEquals("Agynt local storage plan", fullRoot["conversation"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        val fullMessages = fullRoot["messages"]!!.jsonArray
        assertEquals(6, fullMessages.size)
        assertEquals("thought", fullMessages[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("tool", fullMessages[2].jsonObject["role"]!!.jsonPrimitive.content)

        val cleanJsonStr = ConversationExporter.export(
            conversation = sampleConversation,
            items = sampleItems,
            options = ExportOptions(format = ExportFormat.JSON, includeReasoningAndTools = false),
            exportedAt = "2026-12-29T09:00:00Z",
        )
        val cleanRoot = Json.parseToJsonElement(cleanJsonStr).jsonObject
        assertFalse(cleanRoot["includeReasoningAndTools"]!!.jsonPrimitive.boolean)
        val cleanMessages = cleanRoot["messages"]!!.jsonArray
        assertEquals(4, cleanMessages.size)
        val roles = cleanMessages.map { it.jsonObject["role"]!!.jsonPrimitive.content }
        assertFalse("thought" in roles)
        assertFalse("tool" in roles)
        assertEquals(listOf("user", "assistant", "system", "handoff"), roles)
    }

    @Test
    fun suggestsSafeFilenames() {
        assertEquals(
            "agynt-local-storage-plan.md",
            ConversationExporter.suggestFilename("Agynt local storage plan", ExportFormat.MARKDOWN),
        )
        assertEquals(
            "workstation-agynt.json",
            ConversationExporter.suggestFilename("workstation · agynt / main", ExportFormat.JSON).take(17) + ".json",
        )
        assertEquals(
            "agynt-chat.md",
            ConversationExporter.suggestFilename("   ///   ", ExportFormat.MARKDOWN),
        )
    }
}
