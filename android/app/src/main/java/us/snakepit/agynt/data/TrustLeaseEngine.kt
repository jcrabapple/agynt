package us.snakepit.agynt.data

import us.snakepit.agynt.mcp.ActionGuardBroker
import java.util.concurrent.ConcurrentHashMap

enum class TrustLeaseChoice {
    ONCE,
    SESSION,
    LEASE_24H,
    DENY,
    NEVER_ALLOW,
}

enum class AcpPrecheckOutcome {
    AUTO_ALLOW,
    AUTO_DENY,
    PROMPT,
}

data class AcpPermissionPrecheck(
    val outcome: AcpPrecheckOutcome,
    val isDestructive: Boolean = false,
    val canGrantLease: Boolean = false,
    val approvalStreakCount: Int = 0,
    val suggestedLeaseLabel: String? = null,
    val projectScopeLabel: String? = null,
    val canonicalToolName: String = PermissionRuleMatcher.ACP_OTHER_TOOL,
    val canonicalMatcherJson: String? = null,
    val trustScope: String? = null,
    val scopeKind: String = PermissionRuleRecord.SCOPE_KIND_PROJECT,
    val scopeRef: String = "",
)

/**
 * Unified trust lease & guardrail engine for both ACP (local + remote SSH/cloud)
 * and Android MCP (`ActionGuardBroker`) approvals.
 *
 * Security invariants:
 * - Strict precedence: `deny` > `always_ask` > unexpired `allow` (session or persisted).
 * - Destructive ACP commands and mandatory one-time Android MCP tools NEVER auto-approve,
 *   NEVER allow saved leases, and NEVER trigger adaptive graduation.
 * - Adaptive graduation only suggests a lease after >= 2 `Allow once` approvals; it NEVER
 *   creates a lease without explicit user confirmation.
 */
class TrustLeaseEngine(
    private val ruleStore: PermissionRuleStore,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    // In-memory session-scoped allow leases: sessionKey -> set of "toolName|canonicalMatcher"
    private val sessionAllowLeases = ConcurrentHashMap<String, MutableSet<String>>()

    fun clearSessionLeases(sessionKey: String) {
        sessionAllowLeases.remove(sessionKey)
    }

    fun clearAllSessionLeases() {
        sessionAllowLeases.clear()
    }

    // ---- ACP Scope Construction & Evaluation ----

    fun buildAcpScopes(
        projectId: String? = null,
        hostId: String? = null,
        workspacePath: String? = null,
        cloudProjectName: String? = null,
    ): List<String> {
        val scopes = mutableListOf<String>()
        val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanHostId = hostId?.trim()?.takeIf { it.isNotEmpty() }
        val normWorkspace = PermissionRuleMatcher.normalizeWorkspacePath(workspacePath)
        val cleanCloud = cloudProjectName?.trim()?.takeIf { it.isNotEmpty() }

        if (cleanProjectId != null) {
            scopes.add("acp:project:$cleanProjectId")
        }
        if (cleanHostId != null && normWorkspace != null) {
            scopes.add("acp:host:$cleanHostId:$normWorkspace")
        } else if (cleanHostId != null) {
            scopes.add("acp:host:$cleanHostId")
        } else if (cleanCloud != null) {
            scopes.add("acp:cloud:$cleanCloud")
        } else if (normWorkspace != null) {
            scopes.add("acp:local:$normWorkspace")
        } else {
            scopes.add("acp:local")
        }
        return scopes.distinct()
    }

    fun primaryAcpLeaseScope(
        projectId: String? = null,
        hostId: String? = null,
        workspacePath: String? = null,
        cloudProjectName: String? = null,
    ): Pair<String, String> {
        val cleanHostId = hostId?.trim()?.takeIf { it.isNotEmpty() }
        val normWorkspace = PermissionRuleMatcher.normalizeWorkspacePath(workspacePath)
        val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanCloud = cloudProjectName?.trim()?.takeIf { it.isNotEmpty() }
        // Prefer host+workspace for remote SSH so both pinned project sessions and
        // orchestration child sessions on the same host+workspace share the lease.
        return when {
            cleanHostId != null && normWorkspace != null ->
                "acp:host:$cleanHostId:$normWorkspace" to PermissionRuleRecord.SCOPE_KIND_PROJECT
            cleanProjectId != null ->
                "acp:project:$cleanProjectId" to PermissionRuleRecord.SCOPE_KIND_PROJECT
            cleanHostId != null ->
                "acp:host:$cleanHostId" to PermissionRuleRecord.SCOPE_KIND_HOST
            cleanCloud != null ->
                "acp:cloud:$cleanCloud" to PermissionRuleRecord.SCOPE_KIND_PROJECT
            normWorkspace != null ->
                "acp:local:$normWorkspace" to PermissionRuleRecord.SCOPE_KIND_PROJECT
            else ->
                "acp:local" to PermissionRuleRecord.SCOPE_KIND_PROJECT
        }
    }

    fun deriveProjectLabel(
        projectLabel: String? = null,
        workspacePath: String? = null,
        cloudProjectName: String? = null,
    ): String {
        val explicit = projectLabel?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit != null) return explicit
        val cloud = cloudProjectName?.trim()?.takeIf { it.isNotEmpty() }
        if (cloud != null) return cloud
        val norm = PermissionRuleMatcher.normalizeWorkspacePath(workspacePath)
        if (norm != null) {
            val leaf = norm.substringAfterLast('/').trim()
            if (leaf.isNotEmpty() && leaf != "~") return leaf
            return norm
        }
        return "this project"
    }

    fun evaluateAcpPermission(
        sessionKey: String,
        kind: String,
        title: String,
        summary: String,
        rawInputJson: String?,
        projectId: String? = null,
        hostId: String? = null,
        workspacePath: String? = null,
        cloudProjectName: String? = null,
        projectLabel: String? = null,
    ): AcpPermissionPrecheck {
        val canonicalTool = PermissionRuleMatcher.resolveAcpToolName(kind, rawInputJson)
        val evalArgsJson = PermissionRuleMatcher.buildAcpEvaluationArgsJson(
            kind = kind,
            title = title,
            summary = summary,
            rawInputJson = rawInputJson,
            workspacePath = workspacePath,
        )
        val scopes = buildAcpScopes(
            projectId = projectId,
            hostId = hostId,
            workspacePath = workspacePath,
            cloudProjectName = cloudProjectName,
        )
        val (primaryScope, scopeKind) = primaryAcpLeaseScope(
            projectId = projectId,
            hostId = hostId,
            workspacePath = workspacePath,
            cloudProjectName = cloudProjectName,
        )
        val displayLabel = deriveProjectLabel(
            projectLabel = projectLabel,
            workspacePath = workspacePath,
            cloudProjectName = cloudProjectName,
        )

        val isDestructive = PermissionRuleMatcher.isDestructiveAcpCommand(summary, title)
        val canonicalMatcher = if (isDestructive) {
            null
        } else {
            PermissionRuleMatcher.extractAcpMatcherJson(
                kind = kind,
                title = title,
                summary = summary,
                rawInputJson = rawInputJson,
                workspacePath = workspacePath,
            )
        }
        val canGrantLease = !isDestructive && canonicalMatcher != null

        // 1. Check persisted rules first (strict precedence: deny > always_ask > allow)
        val persisted = ruleStore.evaluateRules(
            scopes = scopes,
            toolName = canonicalTool,
            rawArgsJson = evalArgsJson,
            nowMs = clockMs(),
            recordHit = true,
        )
        when (persisted.outcome) {
            RuleEvaluationOutcome.DENY -> {
                return AcpPermissionPrecheck(
                    outcome = AcpPrecheckOutcome.AUTO_DENY,
                    isDestructive = isDestructive,
                    canGrantLease = false,
                    projectScopeLabel = displayLabel,
                    canonicalToolName = canonicalTool,
                    canonicalMatcherJson = canonicalMatcher,
                    trustScope = primaryScope,
                    scopeKind = scopeKind,
                    scopeRef = displayLabel,
                )
            }
            RuleEvaluationOutcome.ALWAYS_ASK -> {
                return AcpPermissionPrecheck(
                    outcome = AcpPrecheckOutcome.PROMPT,
                    isDestructive = isDestructive,
                    canGrantLease = canGrantLease,
                    projectScopeLabel = displayLabel,
                    canonicalToolName = canonicalTool,
                    canonicalMatcherJson = canonicalMatcher,
                    trustScope = primaryScope,
                    scopeKind = scopeKind,
                    scopeRef = displayLabel,
                )
            }
            RuleEvaluationOutcome.ALLOW -> {
                // Safety invariant: never auto-approve destructive or chained commands even if a broad rule existed.
                if (canGrantLease) {
                    return AcpPermissionPrecheck(
                        outcome = AcpPrecheckOutcome.AUTO_ALLOW,
                        isDestructive = false,
                        canGrantLease = true,
                        projectScopeLabel = displayLabel,
                        canonicalToolName = canonicalTool,
                        canonicalMatcherJson = canonicalMatcher,
                        trustScope = primaryScope,
                        scopeKind = scopeKind,
                        scopeRef = displayLabel,
                    )
                }
            }
            RuleEvaluationOutcome.NONE -> Unit
        }

        // 2. Check in-memory session allow lease (only for eligible non-destructive commands)
        if (canGrantLease) {
            val entryKey = "$canonicalTool|$canonicalMatcher"
            if (sessionAllowLeases[sessionKey]?.contains(entryKey) == true) {
                return AcpPermissionPrecheck(
                    outcome = AcpPrecheckOutcome.AUTO_ALLOW,
                    isDestructive = false,
                    canGrantLease = true,
                    projectScopeLabel = displayLabel,
                    canonicalToolName = canonicalTool,
                    canonicalMatcherJson = canonicalMatcher,
                    trustScope = primaryScope,
                    scopeKind = scopeKind,
                    scopeRef = displayLabel,
                )
            }
        }

        // 3. Check adaptive graduation streak (>= 2 prior Allow once approvals)
        val streakCount = if (canGrantLease) {
            ruleStore.getApprovalStreak(primaryScope, canonicalTool, canonicalMatcher)
        } else {
            0
        }
        val suggestedLabel = if (canGrantLease && streakCount >= GRADUATION_THRESHOLD) {
            "Approved $streakCount times before · Save 24h lease for $displayLabel?"
        } else {
            null
        }

        return AcpPermissionPrecheck(
            outcome = AcpPrecheckOutcome.PROMPT,
            isDestructive = isDestructive,
            canGrantLease = canGrantLease,
            approvalStreakCount = streakCount,
            suggestedLeaseLabel = suggestedLabel,
            projectScopeLabel = displayLabel,
            canonicalToolName = canonicalTool,
            canonicalMatcherJson = canonicalMatcher,
            trustScope = primaryScope,
            scopeKind = scopeKind,
            scopeRef = displayLabel,
        )
    }

    /**
     * Records or persists the user's decision for an ACP permission prompt.
     * Returns true if persistent rules changed (so Mind UI can refresh).
     */
    fun recordAcpDecision(
        sessionKey: String,
        canonicalToolName: String,
        canonicalMatcherJson: String?,
        trustScope: String?,
        scopeKind: String,
        scopeRef: String,
        canGrantLease: Boolean,
        choice: TrustLeaseChoice,
    ): Boolean {
        val scope = trustScope?.takeIf { it.isNotBlank() } ?: return false
        val matcher = canonicalMatcherJson?.takeIf { it.isNotBlank() }

        return when (choice) {
            TrustLeaseChoice.ONCE -> {
                if (canGrantLease && matcher != null) {
                    ruleStore.recordAllowOnceStreak(scope, canonicalToolName, matcher)
                }
                false
            }
            TrustLeaseChoice.SESSION -> {
                if (canGrantLease && matcher != null) {
                    sessionAllowLeases.computeIfAbsent(sessionKey) {
                        ConcurrentHashMap.newKeySet()
                    }.add("$canonicalToolName|$matcher")
                    ruleStore.clearApprovalStreak(scope, canonicalToolName, matcher)
                }
                false
            }
            TrustLeaseChoice.LEASE_24H -> {
                if (canGrantLease && matcher != null) {
                    ruleStore.upsertLeaseRule(
                        scope = scope,
                        toolName = canonicalToolName,
                        matcherJson = matcher,
                        decision = PermissionRuleRecord.DECISION_ALLOW,
                        expiresAt = clockMs() + LEASE_DURATION_24H_MS,
                        scopeKind = scopeKind,
                        scopeRef = scopeRef,
                        allowEmptyMatcher = false,
                    )
                    ruleStore.clearApprovalStreak(scope, canonicalToolName, matcher)
                    true
                } else {
                    false
                }
            }
            TrustLeaseChoice.NEVER_ALLOW -> {
                val denyMatcher = matcher ?: "{}"
                ruleStore.upsertLeaseRule(
                    scope = scope,
                    toolName = canonicalToolName,
                    matcherJson = denyMatcher,
                    decision = PermissionRuleRecord.DECISION_DENY,
                    expiresAt = null,
                    scopeKind = scopeKind,
                    scopeRef = scopeRef,
                    allowEmptyMatcher = (matcher == null),
                )
                if (matcher != null) {
                    ruleStore.clearApprovalStreak(scope, canonicalToolName, matcher)
                }
                true
            }
            TrustLeaseChoice.DENY -> false
        }
    }

    // ---- Android MCP (`local_mcp`) Evaluation & Persistence ----

    fun hasMcpDenyRule(scope: String, toolName: String, rawArgsJson: String): Boolean {
        return ruleStore.evaluateRule(
            scope = scope,
            toolName = toolName,
            rawArgsJson = rawArgsJson,
            nowMs = clockMs(),
            recordHit = true,
        ).outcome == RuleEvaluationOutcome.DENY
    }

    fun hasMcpAllowRule(scope: String, toolName: String, rawArgsJson: String): Boolean {
        if (ActionGuardBroker.isMandatoryOneTimeTool(toolName)) return false
        return ruleStore.evaluateRule(
            scope = scope,
            toolName = toolName,
            rawArgsJson = rawArgsJson,
            nowMs = clockMs(),
            recordHit = true,
        ).outcome == RuleEvaluationOutcome.ALLOW
    }

    fun hasMcpSessionAllow(scope: String, toolName: String, rawArgsJson: String): Boolean {
        if (ActionGuardBroker.isMandatoryOneTimeTool(toolName)) return false
        val matcher = PermissionRuleMatcher.extractMatcherJson(toolName, rawArgsJson) ?: return false
        return sessionAllowLeases[MCP_SESSION_KEY]?.contains("$scope|$toolName|$matcher") == true
    }

    fun saveMcpSessionAllow(scope: String, toolName: String, rawArgsJson: String): Boolean {
        if (ActionGuardBroker.isMandatoryOneTimeTool(toolName)) return false
        val matcher = PermissionRuleMatcher.extractMatcherJson(toolName, rawArgsJson) ?: return false
        sessionAllowLeases.computeIfAbsent(MCP_SESSION_KEY) {
            ConcurrentHashMap.newKeySet()
        }.add("$scope|$toolName|$matcher")
        ruleStore.clearApprovalStreak(scope, toolName, matcher)
        return true
    }

    /**
     * Persists a target-scoped 24h allow lease for an eligible Android MCP tool call.
     * Fails closed: never writes an unscoped `{}` rule and rejects mandatory one-time tools.
     */
    fun saveMcpScopedLease24h(scope: String, toolName: String, rawArgsJson: String): PermissionRuleRecord? {
        if (ActionGuardBroker.isMandatoryOneTimeTool(toolName)) return null
        val matcher = PermissionRuleMatcher.extractMatcherJson(toolName, rawArgsJson) ?: return null
        val targetRef = PermissionRuleMatcher.formatMatcherSummary(matcher)
            .removePrefix("Allowed for ")
            .trim()
        val record = ruleStore.upsertLeaseRule(
            scope = scope,
            toolName = toolName,
            matcherJson = matcher,
            decision = PermissionRuleRecord.DECISION_ALLOW,
            expiresAt = clockMs() + LEASE_DURATION_24H_MS,
            scopeKind = PermissionRuleRecord.SCOPE_KIND_TARGET,
            scopeRef = targetRef,
            allowEmptyMatcher = false,
        )
        ruleStore.clearApprovalStreak(scope, toolName, matcher)
        return record
    }

    fun saveMcpDenyGuardrail(scope: String, toolName: String, rawArgsJson: String): PermissionRuleRecord {
        val matcher = PermissionRuleMatcher.extractMatcherJson(toolName, rawArgsJson)
        val targetRef = if (matcher != null) {
            PermissionRuleMatcher.formatMatcherSummary(matcher)
                .removePrefix("Allowed for ")
                .trim()
        } else {
            toolName
        }
        val record = ruleStore.upsertLeaseRule(
            scope = scope,
            toolName = toolName,
            matcherJson = matcher ?: "{}",
            decision = PermissionRuleRecord.DECISION_DENY,
            expiresAt = null,
            scopeKind = if (matcher != null) PermissionRuleRecord.SCOPE_KIND_TARGET else PermissionRuleRecord.SCOPE_KIND_GLOBAL,
            scopeRef = targetRef,
            allowEmptyMatcher = (matcher == null),
        )
        if (matcher != null) {
            ruleStore.clearApprovalStreak(scope, toolName, matcher)
        }
        return record
    }

    fun getMcpApprovalStreak(scope: String, toolName: String, rawArgsJson: String): Int {
        if (ActionGuardBroker.isMandatoryOneTimeTool(toolName)) return 0
        val matcher = PermissionRuleMatcher.extractMatcherJson(toolName, rawArgsJson) ?: return 0
        return ruleStore.getApprovalStreak(scope, toolName, matcher)
    }

    fun recordMcpAllowOnce(scope: String, toolName: String, rawArgsJson: String): Int {
        if (ActionGuardBroker.isMandatoryOneTimeTool(toolName)) return 0
        val matcher = PermissionRuleMatcher.extractMatcherJson(toolName, rawArgsJson) ?: return 0
        return ruleStore.recordAllowOnceStreak(scope, toolName, matcher)
    }

    companion object {
        const val LEASE_DURATION_24H_MS: Long = 24L * 60L * 60L * 1000L
        const val GRADUATION_THRESHOLD: Int = 2
        const val MCP_SESSION_KEY: String = "mcp_session"

        fun formatRemainingTtl(expiresAt: Long?, nowMs: Long = System.currentTimeMillis()): String {
            if (expiresAt == null) return "Permanent"
            val remainingMs = expiresAt - nowMs
            if (remainingMs <= 0L) return "Expired"
            val totalMinutes = (remainingMs / 60_000L).coerceAtLeast(1L)
            val hours = totalMinutes / 60L
            val minutes = totalMinutes % 60L
            return when {
                hours >= 1L && minutes > 0L -> "${hours}h ${minutes}m left"
                hours >= 1L -> "${hours}h left"
                else -> "${minutes}m left"
            }
        }
    }
}
