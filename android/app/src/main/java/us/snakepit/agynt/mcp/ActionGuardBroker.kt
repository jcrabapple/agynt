package us.snakepit.agynt.mcp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import us.snakepit.agynt.accessibility.ScreenBounds
import java.util.Locale
import java.util.UUID

enum class ActionGuardDecision {
    ALLOW_ONCE,
    ALLOW_SESSION,
    ALLOW_ALWAYS,
    DENY,
    DENY_NEVER,
    STAGED,
}

data class ActionGuardBatchStepPreview(
    val stepNumber: Int,
    val description: String,
    val isSensitive: Boolean = false,
    val sensitivityReason: String? = null,
)

data class StagedActionProposal(
    val toolName: String,
    val headline: String,
    val summary: String,
    val rawArgsJson: String,
    val allowSavedRule: Boolean,
)

data class PendingActionGuard(
    val requestId: String,
    val toolName: String,
    val headline: String,
    val summary: String,
    val rawArgsJson: String,
    val isSensitive: Boolean = false,
    val targetBounds: ScreenBounds? = null,
    val targetPackageName: String? = null,
    val allowAlways: Boolean = !isSensitive,
    val isBatchApproval: Boolean = false,
    val batchSteps: List<ActionGuardBatchStepPreview> = emptyList(),
    val approvalStreakCount: Int = 0,
    val suggestedLeaseLabel: String? = null,
    val canGrantLease: Boolean = allowAlways && !isSensitive && !isBatchApproval,
)

/**
 * Suspends Tier 2 Android MCP tool calls until the user approves or denies them
 * through the docked plain-English Action Guard card, the accessibility overlay,
 * or an existing saved rule. When interactive UI is unavailable during background
 * routine runs, eligible Tier 2 calls can be staged for one-tap Inbox review.
 */
class ActionGuardBroker(
    private val hasAllowRuleForCall: (toolName: String, rawArgsJson: String) -> Boolean,
    private val saveAllowRuleForCall: (toolName: String, rawArgsJson: String) -> Unit,
    private val isInteractiveUiAvailable: () -> Boolean = { true },
    private val onStageAction: ((StagedActionProposal) -> Boolean)? = null,
    private val hasDenyRuleForCall: (toolName: String, rawArgsJson: String) -> Boolean = { _, _ -> false },
    private val saveDenyRuleForCall: (toolName: String, rawArgsJson: String) -> Unit = { _, _ -> },
    private val hasSessionAllowForCall: (toolName: String, rawArgsJson: String) -> Boolean = { _, _ -> false },
    private val saveSessionAllowForCall: (toolName: String, rawArgsJson: String) -> Unit = { _, _ -> },
    private val getApprovalStreakForCall: (toolName: String, rawArgsJson: String) -> Int = { _, _ -> 0 },
    private val recordAllowOnceForCall: (toolName: String, rawArgsJson: String) -> Unit = { _, _ -> },
) {
    constructor(
        hasAllowRule: (toolName: String) -> Boolean,
        saveAllowRule: (toolName: String) -> Unit,
        isInteractiveUiAvailable: () -> Boolean = { true },
    ) : this(
        hasAllowRuleForCall = { toolName, _ -> hasAllowRule(toolName) },
        saveAllowRuleForCall = { toolName, _ -> saveAllowRule(toolName) },
        isInteractiveUiAvailable = isInteractiveUiAvailable,
        onStageAction = null,
    )

    private val mutex = Mutex()
    private val _pendingGuard = MutableStateFlow<PendingActionGuard?>(null)
    val pendingGuard: StateFlow<PendingActionGuard?> = _pendingGuard.asStateFlow()

    @Volatile
    private var activeDeferred: Pair<String, CompletableDeferred<ActionGuardDecision>>? = null

    suspend fun requestApproval(
        toolName: String,
        headline: String,
        summary: String,
        rawArgsJson: String,
        allowSavedRule: Boolean = true,
        targetBounds: ScreenBounds? = null,
        targetPackageName: String? = null,
        isBatchApproval: Boolean = false,
        batchSteps: List<ActionGuardBatchStepPreview> = emptyList(),
        isSensitiveOverride: Boolean? = null,
    ): ActionGuardDecision {
        // Hard deny guardrails always reject immediately without queuing UI, notifications, or voice.
        if (hasDenyRuleForCall(toolName, rawArgsJson)) {
            return ActionGuardDecision.DENY
        }
        val effectiveAllowSavedRule = allowSavedRule && !isMandatoryOneTimeTool(toolName) && !isBatchApproval
        if (effectiveAllowSavedRule &&
            (hasSessionAllowForCall(toolName, rawArgsJson) || hasAllowRuleForCall(toolName, rawArgsJson))
        ) {
            return ActionGuardDecision.ALLOW_ALWAYS
        }
        if (!isInteractiveUiAvailable()) {
            val stager = onStageAction
            if (stager != null && !isExcludedFromBackgroundStaging(toolName)) {
                val staged = stager(
                    StagedActionProposal(
                        toolName = toolName,
                        headline = headline,
                        summary = summary,
                        rawArgsJson = rawArgsJson,
                        allowSavedRule = effectiveAllowSavedRule,
                    ),
                )
                if (staged) {
                    return ActionGuardDecision.STAGED
                }
            }
            return ActionGuardDecision.DENY
        }

        // Serialize approval cards so two concurrent Tier 2 calls never overwrite each other.
        return mutex.withLock {
            if (hasDenyRuleForCall(toolName, rawArgsJson)) {
                return@withLock ActionGuardDecision.DENY
            }
            if (effectiveAllowSavedRule &&
                (hasSessionAllowForCall(toolName, rawArgsJson) || hasAllowRuleForCall(toolName, rawArgsJson))
            ) {
                return@withLock ActionGuardDecision.ALLOW_ALWAYS
            }
            val requestId = "guard_${UUID.randomUUID().toString().take(8)}"
            val deferred = CompletableDeferred<ActionGuardDecision>()
            activeDeferred = requestId to deferred
            val effectiveSensitive = isSensitiveOverride ?: (!effectiveAllowSavedRule && !isBatchApproval)
            val canGrantLease = effectiveAllowSavedRule && !effectiveSensitive && !isBatchApproval
            val streakCount = if (canGrantLease) {
                runCatching { getApprovalStreakForCall(toolName, rawArgsJson) }.getOrDefault(0)
            } else {
                0
            }
            val suggestedLabel = if (canGrantLease && streakCount >= 2) {
                "Approved $streakCount times before · Save 24h lease for this target?"
            } else {
                null
            }
            _pendingGuard.value = PendingActionGuard(
                requestId = requestId,
                toolName = toolName,
                headline = headline,
                summary = summary,
                rawArgsJson = rawArgsJson,
                isSensitive = effectiveSensitive,
                targetBounds = targetBounds,
                targetPackageName = targetPackageName,
                allowAlways = effectiveAllowSavedRule,
                isBatchApproval = isBatchApproval,
                batchSteps = batchSteps,
                approvalStreakCount = streakCount,
                suggestedLeaseLabel = suggestedLabel,
                canGrantLease = canGrantLease,
            )
            try {
                val decision = deferred.await()
                when (decision) {
                    ActionGuardDecision.ALLOW_ONCE -> {
                        if (canGrantLease) {
                            runCatching { recordAllowOnceForCall(toolName, rawArgsJson) }
                        }
                        ActionGuardDecision.ALLOW_ONCE
                    }
                    ActionGuardDecision.ALLOW_SESSION -> {
                        if (canGrantLease) {
                            runCatching { saveSessionAllowForCall(toolName, rawArgsJson) }
                        }
                        ActionGuardDecision.ALLOW_ONCE
                    }
                    ActionGuardDecision.ALLOW_ALWAYS -> {
                        if (effectiveAllowSavedRule) {
                            saveAllowRuleForCall(toolName, rawArgsJson)
                            ActionGuardDecision.ALLOW_ALWAYS
                        } else {
                            ActionGuardDecision.ALLOW_ONCE
                        }
                    }
                    ActionGuardDecision.DENY_NEVER -> {
                        runCatching { saveDenyRuleForCall(toolName, rawArgsJson) }
                        ActionGuardDecision.DENY
                    }
                    ActionGuardDecision.DENY -> ActionGuardDecision.DENY
                    ActionGuardDecision.STAGED -> ActionGuardDecision.STAGED
                }
            } finally {
                if (activeDeferred?.first == requestId) {
                    activeDeferred = null
                }
                if (_pendingGuard.value?.requestId == requestId) {
                    _pendingGuard.value = null
                }
            }
        }
    }

    fun resolve(requestId: String, decision: ActionGuardDecision): Boolean {
        val current = activeDeferred ?: return false
        if (current.first != requestId) return false
        return current.second.complete(decision)
    }

    fun cancelAll() {
        activeDeferred?.second?.complete(ActionGuardDecision.DENY)
        activeDeferred = null
        _pendingGuard.value = null
    }

    companion object {
        private val MANDATORY_ONE_TIME_TOOLS = setOf(
            "clipboard_read",
            "screen_tap",
            "screen_type",
            "screen_scroll",
            "app_launch",
            "ui_recipe_run",
            "screen_execute_batch",
        )

        /**
         * Ephemeral-state tools (clipboard contents and live accessibility UI nodes) cannot be
         * meaningfully staged for delayed background Inbox approval.
         */
        private val EXCLUDED_FROM_BACKGROUND_STAGING_TOOLS = setOf(
            "clipboard_read",
            "screen_tap",
            "screen_type",
            "screen_scroll",
            "app_launch",
            "ui_recipe_run",
            "screen_execute_batch",
        )

        fun isMandatoryOneTimeTool(toolName: String): Boolean =
            toolName.trim().lowercase(Locale.US) in MANDATORY_ONE_TIME_TOOLS

        fun isExcludedFromBackgroundStaging(toolName: String): Boolean =
            toolName.trim().lowercase(Locale.US) in EXCLUDED_FROM_BACKGROUND_STAGING_TOOLS
    }
}
