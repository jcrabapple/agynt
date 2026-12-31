package us.snakepit.agynt.memory

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.service.RoutineOutputParser
import java.util.Locale

data class MemoryConsolidationMerge(
    val id: String,
    val section: String,
    val mergedBullet: String,
    val replacesBullets: List<String>,
    val rationale: String,
)

data class MemoryConsolidationPrune(
    val id: String,
    val targetBullet: String,
    val rationale: String,
)

data class DraftSkillCandidate(
    val id: String,
    val slug: String,
    val name: String,
    val description: String,
    val rationale: String,
    val instructionsPreview: String,
    val fullInstructions: String,
)

data class MemoryConsolidationProposal(
    val sourceDailyFiles: List<String>,
    val merges: List<MemoryConsolidationMerge>,
    val prunes: List<MemoryConsolidationPrune>,
    val skillDrafts: List<DraftSkillCandidate>,
) {
    val totalItemCount: Int
        get() = merges.size + prunes.size + skillDrafts.size

    val isEmpty: Boolean
        get() = totalItemCount == 0
}

sealed interface MemoryConsolidationState {
    data object Idle : MemoryConsolidationState
    data object Loading : MemoryConsolidationState
    data class Ready(val proposal: MemoryConsolidationProposal) : MemoryConsolidationState
    data class Error(val message: String) : MemoryConsolidationState
}

/**
 * Pure JVM prompt builder, CLI command builder, JSON parser, fallback detector,
 * and deterministic MEMORY.md applier for review-first memory consolidation.
 *
 * Guardrails:
 * - Redacts all secrets through [SecretRedactor.redact] before building prompts,
 *   when parsing proposals, and before applying approved edits.
 * - Never writes workspace files directly; callers apply only user-approved items.
 */
object MemoryConsolidationEngine {
    private val json = Json { ignoreUnknownKeys = true }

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

    fun buildConsolidationPrompt(
        memoryMarkdown: String,
        dailyLogs: List<Pair<String, String>>,
        existingSkillSlugs: Set<String> = emptySet(),
        maxDailyChars: Int = 8_000,
    ): String {
        val redactedMemory = SecretRedactor.redact(memoryMarkdown).trim().take(6_000)
        val dailyBuilder = StringBuilder()
        for ((path, content) in dailyLogs) {
            val redacted = SecretRedactor.redact(content).trim()
            if (redacted.isEmpty()) continue
            val block = "### $path\n$redacted\n\n"
            if (dailyBuilder.length + block.length > maxDailyChars) {
                val remaining = (maxDailyChars - dailyBuilder.length - 32).coerceAtLeast(0)
                if (remaining > 0) {
                    dailyBuilder.append(block.take(remaining).trimEnd()).append("…\n")
                }
                break
            }
            dailyBuilder.append(block)
        }
        val dailyText = dailyBuilder.toString().trim().ifEmpty { "(No recent daily logs)" }
        val existingSlugsText = if (existingSkillSlugs.isEmpty()) {
            "(none)"
        } else {
            existingSkillSlugs.sorted().joinToString(", ")
        }

        return """
            Review the user's MEMORY.md and recent daily logs below to propose memory consolidation updates.
            Do NOT edit or create any files yourself. Reply ONLY with a single JSON object matching this exact schema:
            {
              "merges": [
                {
                  "section": "Preferences",
                  "merged_bullet": "Concise consolidated durable rule or preference",
                  "replaces_bullets": ["Original bullet 1 from MEMORY.md", "Original bullet 2 from MEMORY.md"],
                  "rationale": "Combines 2 entries from daily/YYYY-MM-DD.md"
                }
              ],
              "prunes": [
                {
                  "target_bullet": "Exact stale bullet line from MEMORY.md to remove",
                  "rationale": "Superseded or temporary entry no longer needed"
                }
              ],
              "skill_drafts": [
                {
                  "slug": "deploy-staging",
                  "name": "Deploy Staging",
                  "description": "Repeatable checklist to verify and deploy to staging",
                  "rationale": "Detected 3 times in recent sessions",
                  "instructions": "1. Run ./gradlew testDebugUnitTest\n2. Tag release\n3. Trigger staging deploy"
                }
              ]
            }

            Rules:
            - Only propose merges when duplicate/overlapping facts exist or daily logs clearly consolidate into a durable MEMORY.md entry (0 to 5 items).
            - Only propose prunes for clearly stale, temporary, or contradicted bullets already present in MEMORY.md (0 to 5 items).
            - Only propose skill_drafts when a repeated multi-step workflow appears across sessions and does NOT duplicate an existing skill slug: $existingSlugsText (0 to 2 items).
            - Never include secrets, tokens, passwords, or raw credentials.
            - Return empty arrays when no changes are warranted.

            Current MEMORY.md:
            $redactedMemory

            Recent daily logs:
            $dailyText
        """.trimIndent()
    }

    fun parseConsolidationOutput(
        rawStdout: String,
        sourceDailyFiles: List<String>,
        existingSkillSlugs: Set<String> = emptySet(),
    ): MemoryConsolidationProposal? {
        val parsedCli = RoutineOutputParser.parse(rawStdout)
        var text = parsedCli.text.trim().ifEmpty { rawStdout.trim() }
        if (text.isEmpty()) return null

        var jsonObj = extractJsonObject(text)
        if (jsonObj != null &&
            jsonObj["merges"] == null &&
            jsonObj["prunes"] == null &&
            jsonObj["skill_drafts"] == null &&
            jsonObj["skillDrafts"] == null
        ) {
            val wrapped = jsonObj["response"]?.jsonPrimitive?.contentOrNull
                ?: jsonObj["result"]?.jsonPrimitive?.contentOrNull
                ?: jsonObj["text"]?.jsonPrimitive?.contentOrNull
            if (!wrapped.isNullOrBlank()) {
                text = wrapped.trim()
                jsonObj = extractJsonObject(text)
            }
        }
        val root = jsonObj ?: return null
        val hasAnyKey = root.containsKey("merges") ||
            root.containsKey("prunes") ||
            root.containsKey("skill_drafts") ||
            root.containsKey("skillDrafts")
        if (!hasAnyKey) return null

        val merges = ((root["merges"] as? JsonArray) ?: JsonArray(emptyList()))
            .mapIndexedNotNull { idx, element ->
                val obj = runCatching { element.jsonObject }.getOrNull() ?: return@mapIndexedNotNull null
                val bullet = cleanSingleLine(
                    obj["merged_bullet"]?.jsonPrimitive?.contentOrNull
                        ?: obj["mergedBullet"]?.jsonPrimitive?.contentOrNull
                        ?: obj["bullet"]?.jsonPrimitive?.contentOrNull,
                ) ?: return@mapIndexedNotNull null
                val section = cleanSingleLine(obj["section"]?.jsonPrimitive?.contentOrNull)
                    ?.take(48)
                    ?: "General"
                val replaces = ((obj["replaces_bullets"] as? JsonArray)
                    ?: (obj["replacesBullets"] as? JsonArray)
                    ?: JsonArray(emptyList()))
                    .mapNotNull { cleanSingleLine(it.jsonPrimitive.contentOrNull) }
                    .distinct()
                val rationale = cleanSingleLine(obj["rationale"]?.jsonPrimitive?.contentOrNull)
                    ?: if (replaces.size >= 2) "Combines ${replaces.size} overlapping entries" else "Consolidated from recent daily logs"
                MemoryConsolidationMerge(
                    id = "merge_${idx + 1}",
                    section = section,
                    mergedBullet = bullet,
                    replacesBullets = replaces,
                    rationale = rationale,
                )
            }
            .take(8)

        val prunes = ((root["prunes"] as? JsonArray) ?: JsonArray(emptyList()))
            .mapIndexedNotNull { idx, element ->
                val obj = runCatching { element.jsonObject }.getOrNull() ?: return@mapIndexedNotNull null
                val target = cleanSingleLine(
                    obj["target_bullet"]?.jsonPrimitive?.contentOrNull
                        ?: obj["targetBullet"]?.jsonPrimitive?.contentOrNull
                        ?: obj["bullet"]?.jsonPrimitive?.contentOrNull,
                ) ?: return@mapIndexedNotNull null
                val rationale = cleanSingleLine(obj["rationale"]?.jsonPrimitive?.contentOrNull)
                    ?: "Stale or superseded memory entry"
                MemoryConsolidationPrune(
                    id = "prune_${idx + 1}",
                    targetBullet = target,
                    rationale = rationale,
                )
            }
            .take(8)

        val normalizedExistingSlugs = existingSkillSlugs.map { it.lowercase(Locale.US) }.toSet()
        val seenDraftSlugs = mutableSetOf<String>()
        val skillDrafts = ((root["skill_drafts"] as? JsonArray)
            ?: (root["skillDrafts"] as? JsonArray)
            ?: JsonArray(emptyList()))
            .mapIndexedNotNull { idx, element ->
                val obj = runCatching { element.jsonObject }.getOrNull() ?: return@mapIndexedNotNull null
                val rawName = cleanSingleLine(obj["name"]?.jsonPrimitive?.contentOrNull)
                val rawSlug = cleanSingleLine(obj["slug"]?.jsonPrimitive?.contentOrNull) ?: rawName
                val slug = sanitizeSkillSlug(rawSlug) ?: return@mapIndexedNotNull null
                if (slug in normalizedExistingSlugs || !seenDraftSlugs.add(slug)) return@mapIndexedNotNull null

                val name = rawName ?: slug.split('-').joinToString(" ") { part ->
                    part.replaceFirstChar { c -> c.titlecase(Locale.US) }
                }
                val description = cleanSingleLine(obj["description"]?.jsonPrimitive?.contentOrNull)
                    ?: "Reusable workflow drafted from recent sessions"
                val rationale = cleanSingleLine(obj["rationale"]?.jsonPrimitive?.contentOrNull)
                    ?: "Detected repeated workflow in recent sessions"
                val rawInstructions = obj["instructions"]?.jsonPrimitive?.contentOrNull
                    ?.let { SecretRedactor.redact(it).trim() }
                    ?.takeIf { it.isNotEmpty() }
                    ?: return@mapIndexedNotNull null
                val preview = rawInstructions
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("  ")
                    .take(220)
                DraftSkillCandidate(
                    id = "skill_${idx + 1}_$slug",
                    slug = slug,
                    name = name,
                    description = description,
                    rationale = rationale,
                    instructionsPreview = preview,
                    fullInstructions = rawInstructions,
                )
            }
            .take(4)

        return MemoryConsolidationProposal(
            sourceDailyFiles = sourceDailyFiles,
            merges = merges,
            prunes = prunes,
            skillDrafts = skillDrafts,
        )
    }

    /**
     * Pure local heuristic fallback when proot is unavailable or returns non-JSON:
     * detects duplicate bullet lines inside `MEMORY.md` without modifying files.
     */
    fun buildFallbackProposal(
        memoryMarkdown: String,
        dailyLogs: List<Pair<String, String>>,
    ): MemoryConsolidationProposal {
        val redacted = SecretRedactor.redact(memoryMarkdown)
        val seenByNormalized = linkedMapOf<String, MutableList<String>>()
        for (line in redacted.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("- ") && !trimmed.startsWith("* ")) continue
            val bullet = trimmed.removePrefix("- ").removePrefix("* ").trim()
            if (bullet.isEmpty()) continue
            val key = normalizeBulletKey(bullet)
            seenByNormalized.getOrPut(key) { mutableListOf() }.add(bullet)
        }
        val merges = seenByNormalized.values
            .filter { it.size >= 2 }
            .mapIndexed { idx, duplicates ->
                val canonical = duplicates.maxByOrNull { it.length } ?: duplicates.first()
                MemoryConsolidationMerge(
                    id = "merge_${idx + 1}",
                    section = "Memory",
                    mergedBullet = canonical,
                    replacesBullets = duplicates.distinct(),
                    rationale = "Combines ${duplicates.size} duplicate entries in MEMORY.md",
                )
            }
            .take(5)

        return MemoryConsolidationProposal(
            sourceDailyFiles = dailyLogs.map { it.first },
            merges = merges,
            prunes = emptyList(),
            skillDrafts = emptyList(),
        )
    }

    /**
     * Deterministically applies ONLY user-approved merges and prunes to `MEMORY.md`.
     * All written content is redacted through [SecretRedactor.redact].
     */
    fun applyApprovedEditsToMemory(
        existingMemoryMarkdown: String,
        approvedMerges: List<MemoryConsolidationMerge>,
        approvedPrunes: List<MemoryConsolidationPrune>,
    ): String {
        if (approvedMerges.isEmpty() && approvedPrunes.isEmpty()) {
            return existingMemoryMarkdown
        }

        val pruneKeys = approvedPrunes
            .map { normalizeBulletKey(it.targetBullet) }
            .filter { it.isNotEmpty() }
            .toSet()

        val replaceKeyToMerge = mutableMapOf<String, MemoryConsolidationMerge>()
        for (merge in approvedMerges) {
            for (oldBullet in merge.replacesBullets) {
                val key = normalizeBulletKey(oldBullet)
                if (key.isNotEmpty()) {
                    replaceKeyToMerge[key] = merge
                }
            }
        }

        val emittedMergeIds = mutableSetOf<String>()
        val existingBulletKeys = mutableSetOf<String>()
        val outLines = mutableListOf<String>()

        for (rawLine in existingMemoryMarkdown.lineSequence()) {
            val trimmed = rawLine.trim()
            val isBullet = trimmed.startsWith("- ") || trimmed.startsWith("* ")
            if (!isBullet) {
                outLines.add(rawLine)
                continue
            }
            val bulletBody = trimmed.removePrefix("- ").removePrefix("* ").trim()
            val key = normalizeBulletKey(bulletBody)

            if (key in pruneKeys) {
                continue
            }

            val merge = replaceKeyToMerge[key]
            if (merge != null) {
                if (emittedMergeIds.add(merge.id)) {
                    val safeMerged = SecretRedactor.redact(merge.mergedBullet).trim()
                    if (safeMerged.isNotEmpty()) {
                        outLines.add("- $safeMerged")
                        existingBulletKeys.add(normalizeBulletKey(safeMerged))
                    }
                }
                continue
            }

            outLines.add(rawLine)
            existingBulletKeys.add(key)
        }

        // Append any approved merge whose replaced bullets were not already in MEMORY.md
        // (e.g., distilled directly from recent daily logs).
        for (merge in approvedMerges) {
            if (merge.id in emittedMergeIds) continue
            val safeMerged = SecretRedactor.redact(merge.mergedBullet).trim()
            if (safeMerged.isEmpty()) continue
            val mergedKey = normalizeBulletKey(safeMerged)
            if (mergedKey !in existingBulletKeys) {
                if (outLines.isNotEmpty() && outLines.last().isNotBlank() && !outLines.last().trimStart().startsWith("- ")) {
                    outLines.add("")
                }
                outLines.add("- $safeMerged")
                existingBulletKeys.add(mergedKey)
            }
        }

        return outLines.joinToString("\n").trimEnd() + "\n"
    }

    private fun cleanSingleLine(raw: String?): String? = raw
        ?.let { SecretRedactor.redact(it) }
        ?.replace('\n', ' ')
        ?.replace('\r', ' ')
        ?.trim()
        ?.removePrefix("- ")
        ?.removePrefix("* ")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    private fun normalizeBulletKey(bullet: String): String = bullet
        .trim()
        .removePrefix("- ")
        .removePrefix("* ")
        .trim()
        .replace(Regex("""\s+"""), " ")
        .lowercase(Locale.US)

    private fun sanitizeSkillSlug(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val slug = raw.trim()
            .lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9]+"""), "-")
            .trim('-')
            .take(48)
        return slug.takeIf { it.length >= 2 }
    }

    private fun extractJsonObject(text: String): JsonObject? {
        val cleaned = text.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val candidate = cleaned.substring(start, end + 1)
        return runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
    }
}
