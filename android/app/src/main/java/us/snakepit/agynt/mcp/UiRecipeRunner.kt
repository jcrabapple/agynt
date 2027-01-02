package us.snakepit.agynt.mcp

import kotlinx.coroutines.delay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import us.snakepit.agynt.accessibility.ActiveWindowPackageGuard
import us.snakepit.agynt.accessibility.ScreenBounds
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.SemanticNodeLocator
import us.snakepit.agynt.accessibility.SensitiveActionCheck
import us.snakepit.agynt.accessibility.SensitiveUiActionDetector
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.accessibility.UiRecipeActionType
import us.snakepit.agynt.accessibility.UiRecipeParameterResolver
import us.snakepit.agynt.accessibility.UiRecipeSanitizer
import us.snakepit.agynt.accessibility.UiRecipeStep
import us.snakepit.agynt.runtime.SecretRedactor

data class UiRecipeBatchStep(
    val action: UiRecipeActionType,
    val label: String,
    val targetPackage: String,
    val nodeId: String?,
    val locator: SemanticNodeLocator?,
    val text: String,
    val direction: ScrollDirection?,
    val redactedSecret: Boolean = false,
    val outputKey: String? = null,
    val waitTimeoutMs: Long? = null,
)

data class UiRecipeRunResult(
    val success: Boolean,
    val summaryText: String,
    val completedSteps: List<String> = emptyList(),
    val extractedValues: Map<String, String> = emptyMap(),
    val errorMessage: String? = null,
    val isStaged: Boolean = false,
    val isDenied: Boolean = false,
) {
    fun toPhoneToolResult(): PhoneToolResult = PhoneToolResult(
        text = summaryText,
        isError = !success,
    )
}

/**
 * Shared execution engine for saved UI recipes and ad-hoc UI batches.
 * Used by both `ui_recipe_run` / `screen_execute_batch` MCP tools and direct
 * non-LLM launches from Mind → Tools or pinned Android home-screen shortcuts.
 *
 * Guarantees:
 * - Single upfront Action Guard batch approval card (never allows saved "Always" rules)
 * - Bounded adaptive polling against [SemanticNodeLocator] (<= 4000ms implicit, <= 15000ms explicit)
 * - Mandatory pause-and-confirm checkpoints on sensitive controls or package drift
 * - Password refusal and [SecretRedactor] scrubbing on all `EXTRACT_TEXT` outputs
 */
class UiRecipeRunner(
    private val backend: PhoneToolBackend,
    private val actionGuardBroker: ActionGuardBroker,
    private val implicitWaitTimeoutMs: Long = UiRecipeStep.IMPLICIT_WAIT_TIMEOUT_MS,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val delayFn: suspend (Long) -> Unit = { ms -> if (ms > 0L) delay(ms) },
) {
    suspend fun runRecipe(
        recipe: UiRecipe,
        providedParams: Map<String, String> = emptyMap(),
        formatAppLabel: (String) -> String = { PhoneToolRegistry.formatAppLabel(it) },
    ): UiRecipeRunResult {
        if (recipe.steps.isEmpty()) {
            val msg = "UI recipe '${recipe.name}' has no steps."
            return UiRecipeRunResult(success = false, summaryText = msg, errorMessage = msg)
        }
        val defaults = recipe.parameters.associate { it.name to it.defaultValue }
        val plannedSteps = try {
            recipe.steps.map { step ->
                val resolvedText = if (step.action == UiRecipeActionType.TYPE) {
                    UiRecipeParameterResolver.resolveText(step, providedParams, defaults)
                } else {
                    ""
                }
                UiRecipeBatchStep(
                    action = step.action,
                    label = step.label,
                    targetPackage = step.targetPackage.ifBlank { recipe.targetPackage },
                    nodeId = null,
                    locator = step.locator,
                    text = resolvedText,
                    direction = step.scrollDirection,
                    redactedSecret = step.redactedSecret,
                    outputKey = step.outputKey,
                    waitTimeoutMs = step.waitTimeoutMs,
                )
            }
        } catch (t: Throwable) {
            val msg = t.message ?: t::class.java.simpleName
            return UiRecipeRunResult(success = false, summaryText = msg, errorMessage = msg)
        }

        val appLabel = recipe.targetAppLabel.ifBlank {
            recipe.targetPackage.takeIf { it.isNotBlank() }?.let { formatAppLabel(it) }.orEmpty()
        }
        val paramLines = if (providedParams.isNotEmpty()) {
            providedParams.entries.joinToString(", ") { (k, v) ->
                val safeVal = if (SecretRedactor.redact(v) != v) "[REDACTED]" else "\"${v.take(40)}\""
                "$k=$safeVal"
            }
        } else {
            ""
        }
        val summary = buildString {
            append("Run recipe \"${recipe.name}\"")
            if (appLabel.isNotBlank()) append(" in $appLabel")
            append(" (${plannedSteps.size} ${if (plannedSteps.size == 1) "step" else "steps"})")
            if (paramLines.isNotBlank()) append("\nParameters: $paramLines")
        }
        val safeRawArgs = buildJsonObject {
            put("recipe_id", recipe.recipeId)
            put("name", recipe.name)
            if (providedParams.isNotEmpty()) {
                put(
                    "parameters",
                    buildJsonObject {
                        providedParams.forEach { (k, v) ->
                            put(k, if (SecretRedactor.redact(v) != v) "[REDACTED]" else v)
                        }
                    },
                )
            }
        }.toString()

        return executeBatchPlan(
            toolName = "ui_recipe_run",
            headline = "Run recipe: ${recipe.name}",
            summary = summary,
            rawArgsJson = safeRawArgs,
            initialExpectedPackage = recipe.targetPackage.ifBlank { null },
            steps = plannedSteps,
            formatAppLabel = formatAppLabel,
        )
    }

    suspend fun executeBatchPlan(
        toolName: String,
        headline: String,
        summary: String,
        rawArgsJson: String,
        initialExpectedPackage: String?,
        steps: List<UiRecipeBatchStep>,
        formatAppLabel: (String) -> String = { PhoneToolRegistry.formatAppLabel(it) },
    ): UiRecipeRunResult {
        val previews = steps.mapIndexed { idx, step ->
            val plannedCheck = inspectPlannedStepSensitivity(step)
            ActionGuardBatchStepPreview(
                stepNumber = idx + 1,
                description = formatBatchStepDescription(step),
                isSensitive = plannedCheck.isSensitive,
                sensitivityReason = plannedCheck.reason,
            )
        }

        // Single upfront batch approval card (never allows saved "Always" rules)
        val batchDecision = actionGuardBroker.requestApproval(
            toolName = toolName,
            headline = headline,
            summary = summary,
            rawArgsJson = rawArgsJson,
            allowSavedRule = false,
            targetPackageName = initialExpectedPackage,
            isBatchApproval = true,
            batchSteps = previews,
            isSensitiveOverride = false,
        )
        when (batchDecision) {
            ActionGuardDecision.ALLOW_ONCE,
            ActionGuardDecision.ALLOW_ALWAYS,
            -> Unit
            ActionGuardDecision.STAGED -> {
                val msg = "Action staged in Inbox for user approval ($toolName: $headline). Continue or inform the user it awaits approval."
                return UiRecipeRunResult(success = true, summaryText = msg, isStaged = true)
            }
            ActionGuardDecision.DENY -> {
                val msg = "Action denied by user."
                return UiRecipeRunResult(success = false, summaryText = msg, errorMessage = msg, isDenied = true)
            }
        }

        val completedResults = mutableListOf<String>()
        val extractedValues = LinkedHashMap<String, String>()
        var expectedPackage = initialExpectedPackage?.takeIf { it.isNotBlank() }
        var justLaunchedPackage: String? = null
        val selfPackage = backend.selfPackageName()
        val boundedImplicitTimeout = implicitWaitTimeoutMs.coerceIn(0L, UiRecipeStep.IMPLICIT_WAIT_TIMEOUT_MS)

        for ((index, step) in steps.withIndex()) {
            val stepNum = index + 1

            if (step.action == UiRecipeActionType.APP_LAUNCH) {
                val pkg = step.targetPackage
                val launchCheck = SensitiveUiActionDetector.inspect("app_launch", null, targetPackage = pkg)
                if (launchCheck.isSensitive) {
                    val approved = requestBatchCheckpointApproval(
                        toolName = "app_launch",
                        headline = "Sensitive step $stepNum/${steps.size}: Open app",
                        summary = "Open ${formatAppLabel(pkg)} ($pkg)\nWarning: ${launchCheck.reason ?: "Sensitive app"}",
                        rawArgsJson = buildJsonObject { put("package_name", pkg) }.toString(),
                        targetBounds = null,
                        targetPackageName = pkg,
                    )
                    if (!approved) {
                        return batchPausedResult(
                            completedResults,
                            extractedValues,
                            stepNum,
                            steps.size,
                            "User denied sensitive app launch ($pkg).",
                        )
                    }
                }
                val res = backend.appLaunch(pkg)
                expectedPackage = pkg
                justLaunchedPackage = pkg
                completedResults.add("$stepNum. $res")
                continue
            }

            // If the previous step launched an app, wait adaptively for it to foreground before checking package guard.
            val activePkg = if (justLaunchedPackage != null) {
                val launched = justLaunchedPackage
                justLaunchedPackage = null
                awaitExpectedPackage(launched, boundedImplicitTimeout)
            } else {
                backend.getActiveWindowPackage()
            }

            val stepExpectedPkg = step.targetPackage.ifBlank { expectedPackage.orEmpty() }.ifBlank { null }
            if (activePkg != null) {
                val guardError = ActiveWindowPackageGuard.validateTargetPackage(
                    activePackage = activePkg,
                    expectedPackage = stepExpectedPkg,
                    selfPackage = selfPackage,
                )
                if (guardError != null) {
                    if (selfPackage.isNotBlank() && activePkg == selfPackage) {
                        return batchPausedResult(completedResults, extractedValues, stepNum, steps.size, guardError)
                    }
                    // Unexpected third-party foreground package drift -> mandatory one-time confirmation
                    val driftApproved = requestBatchCheckpointApproval(
                        toolName = step.action.toolName(),
                        headline = "Package changed at step $stepNum/${steps.size}",
                        summary = "$guardError\n\nPlanned step: ${formatBatchStepDescription(step)}",
                        rawArgsJson = buildJsonObject {
                            put("expected_package", stepExpectedPkg.orEmpty())
                            put("active_package", activePkg)
                            put("step", stepNum)
                        }.toString(),
                        targetBounds = null,
                        targetPackageName = activePkg,
                    )
                    if (!driftApproved) {
                        return batchPausedResult(
                            completedResults,
                            extractedValues,
                            stepNum,
                            steps.size,
                            "Paused due to unexpected foreground app '$activePkg' (expected '${stepExpectedPkg.orEmpty()}').",
                        )
                    }
                    expectedPackage = activePkg
                }
            }

            when (step.action) {
                UiRecipeActionType.WAIT_FOR_ELEMENT -> {
                    val timeoutMs = (step.waitTimeoutMs ?: UiRecipeStep.DEFAULT_WAIT_TIMEOUT_MS)
                        .coerceIn(UiRecipeStep.MIN_WAIT_TIMEOUT_MS, UiRecipeStep.MAX_EXPLICIT_WAIT_TIMEOUT_MS)
                    val matched = awaitLiveNodeForStep(
                        step = step,
                        requireEditable = false,
                        timeoutMs = timeoutMs,
                    )
                    if (matched == null) {
                        return batchPausedResult(
                            completedResults,
                            extractedValues,
                            stepNum,
                            steps.size,
                            "Timed out after ${timeoutMs}ms waiting for ${step.label}.",
                        )
                    }
                    completedResults.add("$stepNum. Found ${step.label}.")
                }

                UiRecipeActionType.TAP -> {
                    val liveNode = awaitLiveNodeForStep(
                        step = step,
                        requireEditable = false,
                        timeoutMs = boundedImplicitTimeout,
                    )
                    if (liveNode == null && step.locator != null) {
                        return batchPausedResult(
                            completedResults,
                            extractedValues,
                            stepNum,
                            steps.size,
                            "Could not find target control (${step.locator.primaryMatchHint()}) after ${boundedImplicitTimeout}ms.",
                        )
                    }
                    val plannedCheck = inspectPlannedStepSensitivity(step)
                    val liveCheck = SensitiveUiActionDetector.inspect(
                        action = "screen_tap",
                        node = liveNode,
                        targetPackage = activePkg ?: stepExpectedPkg,
                    )
                    val effectiveSensitive = liveCheck.isSensitive || plannedCheck.isSensitive
                    if (effectiveSensitive) {
                        val reason = liveCheck.reason ?: plannedCheck.reason ?: "Sensitive control"
                        val approved = requestBatchCheckpointApproval(
                            toolName = "screen_tap",
                            headline = "Sensitive step $stepNum/${steps.size}: Tap on screen",
                            summary = "${formatBatchStepDescription(step)}\nWarning: $reason",
                            rawArgsJson = buildJsonObject {
                                put("step", stepNum)
                                put("action", "screen_tap")
                                put("label", step.label)
                            }.toString(),
                            targetBounds = ScreenBounds.parse(liveNode?.bounds),
                            targetPackageName = liveNode?.packageName?.ifBlank { null } ?: activePkg ?: stepExpectedPkg,
                        )
                        if (!approved) {
                            return batchPausedResult(
                                completedResults,
                                extractedValues,
                                stepNum,
                                steps.size,
                                "User denied sensitive tap (${step.label}).",
                            )
                        }
                        val rechecked = resolveLiveNodeForStep(step, requireEditable = false)
                        if (liveNode != null && rechecked == null) {
                            return batchPausedResult(
                                completedResults,
                                extractedValues,
                                stepNum,
                                steps.size,
                                "Target control for step $stepNum is no longer on screen.",
                            )
                        }
                    }
                    val res = if (step.nodeId != null) {
                        backend.screenTap(step.nodeId)
                    } else {
                        backend.screenTapSemanticNode(requireNotNull(step.locator))
                    }
                    completedResults.add("$stepNum. $res")
                }

                UiRecipeActionType.TYPE -> {
                    val liveNode = awaitLiveNodeForStep(
                        step = step,
                        requireEditable = true,
                        timeoutMs = boundedImplicitTimeout,
                    )
                    if (liveNode == null && step.locator != null) {
                        return batchPausedResult(
                            completedResults,
                            extractedValues,
                            stepNum,
                            steps.size,
                            "Could not find editable target field (${step.locator.primaryMatchHint()}) after ${boundedImplicitTimeout}ms.",
                        )
                    }
                    val plannedCheck = inspectPlannedStepSensitivity(step)
                    val liveCheck = SensitiveUiActionDetector.inspect(
                        action = "screen_type",
                        node = liveNode,
                        typedText = step.text,
                        targetPackage = activePkg ?: stepExpectedPkg,
                    )
                    val effectiveSensitive = liveCheck.isSensitive || plannedCheck.isSensitive
                    if (effectiveSensitive) {
                        val reason = liveCheck.reason ?: plannedCheck.reason ?: "Sensitive input"
                        val approved = requestBatchCheckpointApproval(
                            toolName = "screen_type",
                            headline = "Sensitive step $stepNum/${steps.size}: Type text",
                            summary = "${formatBatchStepDescription(step)}\nWarning: $reason",
                            rawArgsJson = buildJsonObject {
                                put("step", stepNum)
                                put("action", "screen_type")
                                put("label", step.label)
                                put(
                                    "text",
                                    if (liveNode?.password == true || step.redactedSecret) {
                                        "[PASSWORD]"
                                    } else {
                                        SecretRedactor.redact(step.text)
                                    },
                                )
                            }.toString(),
                            targetBounds = ScreenBounds.parse(liveNode?.bounds),
                            targetPackageName = liveNode?.packageName?.ifBlank { null } ?: activePkg ?: stepExpectedPkg,
                        )
                        if (!approved) {
                            return batchPausedResult(
                                completedResults,
                                extractedValues,
                                stepNum,
                                steps.size,
                                "User denied sensitive text entry (${step.label}).",
                            )
                        }
                        val rechecked = resolveLiveNodeForStep(step, requireEditable = true)
                        if (liveNode != null && rechecked == null) {
                            return batchPausedResult(
                                completedResults,
                                extractedValues,
                                stepNum,
                                steps.size,
                                "Editable field for step $stepNum is no longer on screen.",
                            )
                        }
                    }
                    val res = if (step.nodeId != null) {
                        backend.screenType(step.nodeId, step.text)
                    } else {
                        backend.screenTypeSemanticNode(requireNotNull(step.locator), step.text)
                    }
                    completedResults.add("$stepNum. $res")
                }

                UiRecipeActionType.EXTRACT_TEXT -> {
                    if (step.locator?.password == true || step.redactedSecret) {
                        return batchPausedResult(
                            completedResults,
                            extractedValues,
                            stepNum,
                            steps.size,
                            "Refused to extract text from a password field.",
                        )
                    }
                    val liveNode = awaitLiveNodeForStep(
                        step = step,
                        requireEditable = false,
                        timeoutMs = boundedImplicitTimeout,
                    )
                    if (liveNode == null && step.locator != null) {
                        return batchPausedResult(
                            completedResults,
                            extractedValues,
                            stepNum,
                            steps.size,
                            "Could not find target text node (${step.locator.primaryMatchHint()}) after ${boundedImplicitTimeout}ms.",
                        )
                    }
                    if (liveNode?.password == true) {
                        return batchPausedResult(
                            completedResults,
                            extractedValues,
                            stepNum,
                            steps.size,
                            "Refused to extract text from a password field.",
                        )
                    }
                    val plannedCheck = inspectPlannedStepSensitivity(step)
                    val liveCheck = SensitiveUiActionDetector.inspect(
                        action = "screen_extract_text",
                        node = liveNode,
                        targetPackage = activePkg ?: stepExpectedPkg,
                    )
                    if (liveCheck.isSensitive || plannedCheck.isSensitive) {
                        val reason = liveCheck.reason ?: plannedCheck.reason ?: "Sensitive app"
                        val approved = requestBatchCheckpointApproval(
                            toolName = "screen_extract_text",
                            headline = "Sensitive step $stepNum/${steps.size}: Extract text",
                            summary = "${formatBatchStepDescription(step)}\nWarning: $reason",
                            rawArgsJson = buildJsonObject {
                                put("step", stepNum)
                                put("action", "screen_extract_text")
                                put("output_key", UiRecipeSanitizer.sanitizeOutputKey(step.outputKey.orEmpty()))
                            }.toString(),
                            targetBounds = ScreenBounds.parse(liveNode?.bounds),
                            targetPackageName = liveNode?.packageName?.ifBlank { null } ?: activePkg ?: stepExpectedPkg,
                        )
                        if (!approved) {
                            return batchPausedResult(
                                completedResults,
                                extractedValues,
                                stepNum,
                                steps.size,
                                "User denied text extraction (${step.label}).",
                            )
                        }
                    }
                    val rawExtracted = if (step.locator != null) {
                        backend.screenExtractTextSemanticNode(step.locator)
                    } else {
                        val node = liveNode
                            ?: throw IllegalStateException("Could not find target node to extract text.")
                        if (node.password) {
                            throw IllegalStateException("Refused to extract text from a password field.")
                        }
                        node.text.ifBlank { node.contentDescription }.trim()
                    }
                    val safeExtracted = SecretRedactor.redact(rawExtracted)
                    val key = UiRecipeSanitizer.sanitizeOutputKey(step.outputKey.orEmpty())
                    extractedValues[key] = safeExtracted
                    completedResults.add("$stepNum. Extracted $key = $safeExtracted")
                }

                UiRecipeActionType.SCROLL -> {
                    val dir = step.direction ?: ScrollDirection.DOWN
                    val scrollCheck = SensitiveUiActionDetector.inspect(
                        action = "screen_scroll",
                        node = null,
                        targetPackage = activePkg ?: stepExpectedPkg,
                    )
                    if (scrollCheck.isSensitive) {
                        val approved = requestBatchCheckpointApproval(
                            toolName = "screen_scroll",
                            headline = "Sensitive step $stepNum/${steps.size}: Scroll screen",
                            summary = "Scroll ${dir.name.lowercase()}\nWarning: ${scrollCheck.reason ?: "Sensitive app"}",
                            rawArgsJson = buildJsonObject { put("direction", dir.name.lowercase()) }.toString(),
                            targetBounds = null,
                            targetPackageName = activePkg ?: stepExpectedPkg,
                        )
                        if (!approved) {
                            return batchPausedResult(
                                completedResults,
                                extractedValues,
                                stepNum,
                                steps.size,
                                "User denied scroll in sensitive app.",
                            )
                        }
                    }
                    val res = backend.screenScroll(dir)
                    completedResults.add("$stepNum. $res")
                }

                UiRecipeActionType.APP_LAUNCH -> Unit
            }
        }

        val summaryText = buildString {
            appendLine("Completed ${completedResults.size}/${steps.size} steps:")
            completedResults.forEach { appendLine(it) }
            if (extractedValues.isNotEmpty()) {
                appendLine()
                appendLine("Extracted values:")
                extractedValues.forEach { (k, v) ->
                    appendLine("$k: $v")
                }
            }
        }.trimEnd()

        return UiRecipeRunResult(
            success = true,
            summaryText = summaryText,
            completedSteps = completedResults,
            extractedValues = extractedValues,
        )
    }

    private suspend fun awaitExpectedPackage(
        expectedPackage: String,
        timeoutMs: Long,
    ): String? {
        val safeInterval = pollIntervalMs.coerceIn(10L, 500L)
        val deadline = clockMs() + timeoutMs.coerceAtLeast(0L)
        var latest = backend.getActiveWindowPackage()
        while (latest != expectedPackage) {
            val remaining = deadline - clockMs()
            if (remaining <= 0L) break
            delayFn(minOf(safeInterval, remaining))
            latest = backend.getActiveWindowPackage()
        }
        return latest
    }

    private suspend fun awaitLiveNodeForStep(
        step: UiRecipeBatchStep,
        requireEditable: Boolean,
        timeoutMs: Long,
    ): UiNodeSummary? {
        val safeInterval = pollIntervalMs.coerceIn(10L, 500L)
        val deadline = clockMs() + timeoutMs.coerceAtLeast(0L)
        while (true) {
            val node = resolveLiveNodeForStep(step, requireEditable = requireEditable)
            if (node != null) return node
            val remaining = deadline - clockMs()
            if (remaining <= 0L) return null
            delayFn(minOf(safeInterval, remaining))
        }
    }

    private fun resolveLiveNodeForStep(step: UiRecipeBatchStep, requireEditable: Boolean): UiNodeSummary? =
        when {
            step.nodeId != null -> backend.screenDescribeNode(step.nodeId)
            step.locator != null -> backend.screenDescribeSemanticNode(step.locator, requireEditable = requireEditable)
            else -> null
        }

    private fun inspectPlannedStepSensitivity(step: UiRecipeBatchStep): SensitiveActionCheck {
        if (step.redactedSecret || step.locator?.password == true) {
            return SensitiveActionCheck(true, "Password or secret input field")
        }
        val plannedNode = step.locator?.toSummary()
            ?: step.nodeId?.let { backend.screenDescribeNode(it) }
            ?: UiNodeSummary(
                nodeId = "planned",
                className = "",
                text = step.label,
                contentDescription = "",
                packageName = step.targetPackage,
                clickable = step.action == UiRecipeActionType.TAP,
                editable = step.action == UiRecipeActionType.TYPE,
                scrollable = step.action == UiRecipeActionType.SCROLL,
                password = false,
                bounds = "",
            )
        val typed = if (step.action == UiRecipeActionType.TYPE) step.text.ifBlank { null } else null
        return SensitiveUiActionDetector.inspect(
            action = step.action.toolName(),
            node = plannedNode,
            typedText = typed,
            targetPackage = step.targetPackage.ifBlank { null },
        )
    }

    private fun formatBatchStepDescription(step: UiRecipeBatchStep): String = when (step.action) {
        UiRecipeActionType.APP_LAUNCH -> "Launch app — ${step.label}"
        UiRecipeActionType.TAP -> "Tap — ${step.label}"
        UiRecipeActionType.TYPE -> {
            val previewVal = when {
                step.locator?.password == true || step.redactedSecret -> "[PASSWORD]"
                SecretRedactor.redact(step.text) != step.text -> "[REDACTED]"
                else -> "\"${step.text.take(40)}\""
            }
            "Type $previewVal into ${step.label}"
        }
        UiRecipeActionType.SCROLL -> "Scroll ${step.direction?.name?.lowercase() ?: step.label}"
        UiRecipeActionType.WAIT_FOR_ELEMENT -> {
            val secs = ((step.waitTimeoutMs ?: UiRecipeStep.DEFAULT_WAIT_TIMEOUT_MS) / 1000.0)
            val labelSecs = if (secs % 1.0 == 0.0) "${secs.toInt()}s" else "${"%.1f".format(secs)}s"
            "Wait up to $labelSecs — ${step.label}"
        }
        UiRecipeActionType.EXTRACT_TEXT -> {
            val key = UiRecipeSanitizer.sanitizeOutputKey(step.outputKey.orEmpty())
            "Extract $key — ${step.label}"
        }
    }

    private suspend fun requestBatchCheckpointApproval(
        toolName: String,
        headline: String,
        summary: String,
        rawArgsJson: String,
        targetBounds: ScreenBounds?,
        targetPackageName: String?,
    ): Boolean {
        val decision = actionGuardBroker.requestApproval(
            toolName = toolName,
            headline = headline,
            summary = summary,
            rawArgsJson = rawArgsJson,
            allowSavedRule = false,
            targetBounds = targetBounds,
            targetPackageName = targetPackageName,
            isBatchApproval = false,
            isSensitiveOverride = true,
        )
        return decision == ActionGuardDecision.ALLOW_ONCE ||
            decision == ActionGuardDecision.ALLOW_ALWAYS
    }

    private fun batchPausedResult(
        completedResults: List<String>,
        extractedValues: Map<String, String>,
        stoppedAtStep: Int,
        totalSteps: Int,
        reason: String,
    ): UiRecipeRunResult {
        val text = buildString {
            appendLine("Batch paused at step $stoppedAtStep/$totalSteps: $reason")
            if (completedResults.isNotEmpty()) {
                appendLine("Completed before pause:")
                completedResults.forEach { appendLine(it) }
            }
            if (extractedValues.isNotEmpty()) {
                appendLine("Extracted values before pause:")
                extractedValues.forEach { (k, v) -> appendLine("$k: $v") }
            }
        }.trimEnd()
        return UiRecipeRunResult(
            success = false,
            summaryText = text,
            completedSteps = completedResults,
            extractedValues = extractedValues,
            errorMessage = reason,
        )
    }

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 100L
    }
}
