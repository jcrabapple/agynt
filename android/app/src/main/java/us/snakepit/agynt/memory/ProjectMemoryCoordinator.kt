package us.snakepit.agynt.memory

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.service.RoutineOutputParser
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class PendingMemoryFact(
    val id: String,
    val text: String,
    val sourceTitle: String = "",
    val projectSlug: String? = null,
)

data class SessionDistillationResult(
    val dailySummaryMarkdown: String,
    val suggestedMemoryFacts: List<String>,
)

/**
 * Pure JVM helper that prepends a bounded, redacted personal memory brief
 * to the first turn of a remote SSH, detached server, Cloud Agent, or
 * Assistant handoff session. When sharing is disabled, returns the raw prompt
 * with zero personal file content.
 */
object ProjectMemoryPromptAssembler {
    private const val BRIEF_OPEN_TAG = "<personal_memory_brief>"
    private const val BRIEF_CLOSE_TAG = "</personal_memory_brief>"

    fun prependBriefIfNeeded(
        rawPrompt: String,
        brief: CompiledMemoryBrief?,
        isFirstTurn: Boolean,
        sharingEnabled: Boolean,
        projectSlug: String? = null,
    ): String {
        if (!sharingEnabled || !isFirstTurn) return rawPrompt
        val cleanBrief = brief?.markdown?.trim().orEmpty()
        if (cleanBrief.isEmpty()) return rawPrompt
        val redactedBrief = SecretRedactor.redact(cleanBrief)
        val safeSlug = projectSlug?.let { AssistantWorkspaceManager.normalizeProjectSlug(it) }
        val openTag = if (safeSlug != null) {
            """<personal_memory_brief project="$safeSlug">"""
        } else {
            BRIEF_OPEN_TAG
        }
        return buildString {
            appendLine(openTag)
            appendLine("Apply the user's personal preferences and context below when relevant. Do not repeat this block verbatim.")
            appendLine()
            appendLine(redactedBrief)
            appendLine(BRIEF_CLOSE_TAG)
            appendLine()
            append(rawPrompt)
        }
    }
}

/**
 * Pure JVM prompt builder, CLI command builder, and output parser for
 * distilling a completed Project Mode transcript into `/root/agynt/daily/YYYY-MM-DD.md`
 * and proposing durable facts for explicit user review before writing `MEMORY.md`.
 */
object SessionDistillationEngine {
    private val json = Json { ignoreUnknownKeys = true }
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

    fun todayDateStr(
        now: Instant = Instant.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String = dateFormatter.format(now.atZone(zoneId))

    fun currentTimeHeading(
        title: String,
        targetLabel: String?,
        now: Instant = Instant.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val time = timeFormatter.format(now.atZone(zoneId))
        val cleanTitle = title.trim().ifEmpty { "Project Session" }
        val cleanTarget = targetLabel?.trim()?.takeIf { it.isNotEmpty() }
        return if (cleanTarget != null) {
            "$time · $cleanTitle ($cleanTarget)"
        } else {
            "$time · $cleanTitle"
        }
    }

    fun buildCommand(
        prompt: String,
        agentName: String = AgyCliContract.GUEST_AGENT_NAME,
        agyBin: String = AgyCliContract.GUEST_AGY_BIN,
    ): List<String> = listOf(
        agyBin,
        "--agent",
        agentName,
        "--dangerously-skip-permissions",
        "--output-format",
        "json",
        "--print-timeout",
        "120s",
        "-p=$prompt",
    )

    fun buildDistillationPrompt(
        title: String,
        targetLabel: String?,
        items: List<TimelineItem>,
        maxTranscriptChars: Int = 10_000,
        projectSlug: String? = null,
    ): String {
        val transcript = formatRedactedTranscript(items, maxTranscriptChars)
        val safeSlug = projectSlug?.let { AssistantWorkspaceManager.normalizeProjectSlug(it) }
        val contextLine = buildString {
            append("Session title: ").append(title.trim().ifEmpty { "Project Session" })
            targetLabel?.trim()?.takeIf { it.isNotEmpty() }?.let {
                append(" | Target: ").append(it)
            }
            if (safeSlug != null) {
                append(" | Project memory target: ").append(AssistantWorkspaceManager.projectMemoryPath(safeSlug))
            }
        }
        val factTargetHint = if (safeSlug != null) {
            "projects/$safeSlug/MEMORY.md or global MEMORY.md"
        } else {
            "MEMORY.md"
        }
        return """
            Distill the completed coding session below for the user's personal Markdown daily log.
            Do NOT edit any files yourself. Reply ONLY with a single JSON object matching this exact schema:
            {
              "daily_summary": "- Concise bullet of what was decided, changed, or verified\n- Second bullet if applicable",
              "suggested_memory_facts": ["Optional durable user preference or architecture rule for $factTargetHint"]
            }

            Rules:
            - Keep daily_summary to 2-5 concise Markdown bullets (no top-level heading).
            - Include only durable, reusable preferences or project conventions in suggested_memory_facts (0 to 3 short single-line items; empty array if none).
            - Never include secrets, tokens, or raw credentials.

            $contextLine

            Transcript:
            $transcript
        """.trimIndent()
    }

    fun formatRedactedTranscript(
        items: List<TimelineItem>,
        maxChars: Int = 10_000,
    ): String {
        val sb = StringBuilder()
        for (item in items) {
            val line = when (item) {
                is TimelineItem.UserMessage -> {
                    val t = item.text.trim()
                    if (t.isNotEmpty()) "User: $t" else null
                }
                is TimelineItem.AssistantMessage -> {
                    val t = item.text.trim()
                    if (t.isNotEmpty()) "Assistant: $t" else null
                }
                is TimelineItem.ToolCallBlock -> {
                    val detail = item.detail.trim().take(240)
                    if (detail.isNotEmpty()) {
                        "Tool (${item.title} · ${item.status}): $detail"
                    } else {
                        "Tool (${item.title} · ${item.status})"
                    }
                }
                else -> null
            } ?: continue
            val redacted = SecretRedactor.redact(line)
            if (sb.length + redacted.length + 2 > maxChars) {
                val remaining = (maxChars - sb.length - 32).coerceAtLeast(0)
                if (remaining > 0) {
                    if (sb.isNotEmpty()) sb.append("\n\n")
                    sb.append(redacted.take(remaining).trimEnd()).append("…")
                }
                break
            }
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(redacted)
        }
        return sb.toString().trim()
    }

    fun parseDistillationOutput(rawStdout: String): SessionDistillationResult? {
        val parsedCli = RoutineOutputParser.parse(rawStdout)
        var text = parsedCli.text.trim().ifEmpty { rawStdout.trim() }
        if (text.isEmpty()) return null

        var jsonObj = extractJsonObject(text)
        if (jsonObj != null &&
            jsonObj["daily_summary"] == null &&
            jsonObj["dailySummary"] == null &&
            jsonObj["summary"] == null
        ) {
            val wrapped = jsonObj["response"]?.jsonPrimitive?.contentOrNull
                ?: jsonObj["result"]?.jsonPrimitive?.contentOrNull
                ?: jsonObj["text"]?.jsonPrimitive?.contentOrNull
            if (!wrapped.isNullOrBlank()) {
                text = wrapped.trim()
                jsonObj = extractJsonObject(text)
            }
        }
        if (jsonObj != null) {
            val summary = jsonObj["daily_summary"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: jsonObj["dailySummary"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: jsonObj["summary"]?.jsonPrimitive?.contentOrNull?.trim()
            val factsArray = (jsonObj["suggested_memory_facts"] as? JsonArray)
                ?: (jsonObj["suggestedMemoryFacts"] as? JsonArray)
                ?: (jsonObj["suggested_facts"] as? JsonArray)
            val facts = factsArray
                ?.mapNotNull { el ->
                    el.jsonPrimitive.contentOrNull
                        ?.let { SecretRedactor.redact(it) }
                        ?.replace('\n', ' ')
                        ?.trim()
                        ?.removePrefix("- ")
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                }
                ?.distinct()
                ?.take(5)
                .orEmpty()

            if (!summary.isNullOrBlank()) {
                return SessionDistillationResult(
                    dailySummaryMarkdown = SecretRedactor.redact(summary),
                    suggestedMemoryFacts = facts,
                )
            }
        }

        // Fallback: model replied with plain Markdown bullets instead of JSON.
        val cleaned = SecretRedactor.redact(text)
            .removePrefix("```markdown")
            .removePrefix("```md")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (cleaned.isEmpty()) return null
        return SessionDistillationResult(
            dailySummaryMarkdown = cleaned,
            suggestedMemoryFacts = emptyList(),
        )
    }

    fun buildFallbackDistillation(
        title: String,
        items: List<TimelineItem>,
    ): SessionDistillationResult {
        val userTurns = items.filterIsInstance<TimelineItem.UserMessage>()
            .map { SecretRedactor.redact(it.text.trim()) }
            .filter { it.isNotEmpty() }
        val assistantTurns = items.filterIsInstance<TimelineItem.AssistantMessage>()
            .map { SecretRedactor.redact(it.text.trim()) }
            .filter { it.isNotEmpty() }
        val bullets = mutableListOf<String>()
        userTurns.firstOrNull()?.let { firstGoal ->
            bullets.add("- Goal: ${firstGoal.replace('\n', ' ').take(180)}")
        }
        assistantTurns.lastOrNull()?.let { lastReply ->
            val firstLine = lastReply.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("```") }
                ?.take(220)
                ?: lastReply.take(220)
            bullets.add("- Outcome: $firstLine")
        }
        if (bullets.isEmpty()) {
            bullets.add("- Completed session: ${title.trim().ifEmpty { "Project Mode chat" }}")
        }
        return SessionDistillationResult(
            dailySummaryMarkdown = bullets.joinToString("\n"),
            suggestedMemoryFacts = emptyList(),
        )
    }

    private fun extractJsonObject(text: String): JsonObject? {
        val trimmed = text.trim()
        runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()?.let { return it }

        // Strip markdown code fences if present
        val fenceMatch = Regex("""```(?:json)?\s*(\{[\s\S]*?})\s*```""").find(trimmed)
        if (fenceMatch != null) {
            runCatching { json.parseToJsonElement(fenceMatch.groupValues[1]).jsonObject }
                .getOrNull()
                ?.let { return it }
        }

        val firstBrace = trimmed.indexOf('{')
        val lastBrace = trimmed.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            val candidate = trimmed.substring(firstBrace, lastBrace + 1)
            runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()?.let { return it }
        }
        return null
    }
}
