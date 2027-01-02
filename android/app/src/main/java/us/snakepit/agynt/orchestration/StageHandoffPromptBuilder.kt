package us.snakepit.agynt.orchestration

internal data class StageHandoffSourceContext(
    val childConversationId: String,
    val hostLabel: String,
    val workspacePath: String,
    val outcomeSummary: String? = null,
    val changedFiles: List<String> = emptyList(),
    val rawDiffExcerpt: String? = null,
)

/**
 * Packages selected Stage-1 orchestration outcomes and bounded diff excerpts into
 * a structured Stage-2 handoff prompt while protecting model context budgets.
 */
internal object StageHandoffPromptBuilder {
    const val MAX_DIFF_EXCERPT_CHARS_PER_HOST = 4000
    private const val TRUNCATION_NOTICE = "\n... [diff truncated to 4000 chars]"

    fun boundDiffExcerpt(
        rawDiff: String,
        maxChars: Int = MAX_DIFF_EXCERPT_CHARS_PER_HOST,
    ): String {
        val trimmed = rawDiff.trim()
        if (trimmed.isEmpty() || maxChars <= 0) return ""
        if (trimmed.length <= maxChars) return trimmed
        if (maxChars <= TRUNCATION_NOTICE.length) {
            return trimmed.take(maxChars)
        }
        val sliceLimit = maxChars - TRUNCATION_NOTICE.length
        return trimmed.take(sliceLimit).trimEnd() + TRUNCATION_NOTICE
    }

    fun buildStage2Prompt(
        instruction: String,
        selectedSources: List<StageHandoffSourceContext>,
        maxDiffCharsPerHost: Int = MAX_DIFF_EXCERPT_CHARS_PER_HOST,
    ): String {
        val cleanInstruction = instruction.trim()
        return buildString {
            appendLine("[Stage 2 Handoff]")
            if (cleanInstruction.isNotEmpty()) {
                appendLine(cleanInstruction)
            }
            if (selectedSources.isNotEmpty()) {
                appendLine()
                appendLine("Context from Stage 1 hosts:")
                selectedSources.forEachIndexed { index, source ->
                    appendLine()
                    appendLine("### Stage 1 Host ${index + 1}: ${source.hostLabel}")
                    appendLine("- workspace: ${source.workspacePath}")
                    if (source.changedFiles.isNotEmpty()) {
                        appendLine("- changed_files: ${source.changedFiles.take(15).joinToString(", ")}")
                    }
                    val summary = source.outcomeSummary?.trim().orEmpty()
                    if (summary.isNotEmpty()) {
                        appendLine("- summary: ${summary.take(1600)}")
                    }
                    val boundedDiff = source.rawDiffExcerpt?.let {
                        boundDiffExcerpt(it, maxChars = maxDiffCharsPerHost)
                    }.orEmpty()
                    if (boundedDiff.isNotEmpty()) {
                        appendLine("- diff_excerpt:")
                        appendLine("```diff")
                        appendLine(boundedDiff)
                        appendLine("```")
                    }
                }
            }
        }.trim()
    }
}
