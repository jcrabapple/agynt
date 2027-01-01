package us.snakepit.agynt.orchestration

import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.OrchestrationBatchRecord
import us.snakepit.agynt.data.OrchestrationBatchTaskRecord

internal data class SynthesisTaskContext(
    val task: OrchestrationBatchTaskRecord,
    val latestReply: String? = null,
    val changedFiles: List<String> = task.changedFiles,
    val errorText: String? = task.errorMessage,
)

/**
 * Builds a structured cross-host synthesis prompt for the parent Assistant using
 * outcomes and changed files extracted by [us.snakepit.agynt.ui.RemoteOutcomeExtractor].
 */
internal object OrchestrationSynthesisPromptBuilder {

    fun buildPrompt(
        batch: OrchestrationBatchRecord,
        taskContexts: List<SynthesisTaskContext>,
        isEarlySynthesis: Boolean = false,
    ): String = buildString {
        appendLine("[Orchestration Batch Synthesis — batch_id=${batch.batchId}]")
        if (isEarlySynthesis) {
            appendLine("The user requested an early synthesis of the delegated remote tasks below (some tasks may still be in progress).")
        } else {
            appendLine("All delegated remote tasks in this orchestration batch have finished. Synthesize their outcomes into one concise, unified response for the user with recommended next actions.")
        }
        appendLine("Important: This is an automatic synthesis pass (depth ${batch.synthesisDepth}/${OrchestrationBatchRecord.MAX_SYNTHESIS_DEPTH}). Do NOT dispatch new remote tasks during this synthesis turn.")
        appendLine()

        taskContexts.forEachIndexed { idx, ctx ->
            val t = ctx.task
            val kindLabel = if (t.targetType == TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT) {
                "Cloud Agent"
            } else {
                "SSH Host"
            }
            appendLine("### Task ${idx + 1}: $kindLabel · ${t.hostLabel}")
            appendLine("- conversation_id: ${t.childConversationId}")
            appendLine("- workspace: ${t.workspacePath}")
            appendLine("- status: ${t.status}")
            if (ctx.changedFiles.isNotEmpty()) {
                appendLine("- changed_files (${ctx.changedFiles.size}): ${ctx.changedFiles.take(15).joinToString(", ")}")
            }
            if (!ctx.errorText.isNullOrBlank()) {
                appendLine("- error: ${ctx.errorText}")
            }
            val outcome = ctx.latestReply?.takeIf { it.isNotBlank() } ?: t.outcomeSummary
            if (!outcome.isNullOrBlank()) {
                appendLine("- outcome:")
                appendLine(outcome.take(1600))
            }
            appendLine()
        }

        appendLine("Provide a clear summary across all hosts, highlight any errors or changed files, and list concise next actions.")
    }.trim()

    fun buildFallbackSummary(
        batch: OrchestrationBatchRecord,
        taskContexts: List<SynthesisTaskContext>,
    ): String = buildString {
        val completed = taskContexts.count { it.task.status == OrchestrationBatchTaskRecord.STATUS_COMPLETED }
        val failed = taskContexts.count { it.task.status == OrchestrationBatchTaskRecord.STATUS_ERROR }
        appendLine("Synthesized ${taskContexts.size} remote task(s) ($completed completed, $failed failed):")
        appendLine()
        taskContexts.forEach { ctx ->
            val t = ctx.task
            val filesPart = if (ctx.changedFiles.isNotEmpty()) {
                " (${ctx.changedFiles.size} file${if (ctx.changedFiles.size == 1) "" else "s"} changed)"
            } else {
                ""
            }
            val summary = when {
                t.status == OrchestrationBatchTaskRecord.STATUS_ERROR ->
                    ctx.errorText ?: t.errorMessage ?: "Task failed."
                !t.outcomeSummary.isNullOrBlank() -> t.outcomeSummary
                !ctx.latestReply.isNullOrBlank() -> ctx.latestReply.take(240)
                else -> "Status: ${t.status}"
            }
            appendLine("- **${t.hostLabel}** [${t.status}]$filesPart: $summary")
        }
    }.trim()
}
