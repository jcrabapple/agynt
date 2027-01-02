package us.snakepit.agynt.data

import android.content.ContentValues
import java.util.UUID

enum class RuleEvaluationOutcome {
    DENY,
    ALWAYS_ASK,
    ALLOW,
    NONE,
}

data class RuleEvaluationResult(
    val outcome: RuleEvaluationOutcome,
    val matchedRule: PermissionRuleRecord? = null,
)

data class PermissionRuleRecord(
    val ruleId: String,
    val scope: String,
    val toolName: String,
    val matcherJson: String,
    val decision: String,
    val createdAt: String,
    val expiresAt: Long? = null,
    val scopeKind: String = SCOPE_KIND_GLOBAL,
    val scopeRef: String = "",
    val hitCount: Int = 0,
    val lastHitAt: String? = null,
) {
    fun isExpired(nowMs: Long): Boolean = expiresAt != null && expiresAt <= nowMs

    companion object {
        const val DECISION_ALLOW = "allow"
        const val DECISION_DENY = "deny"
        const val DECISION_ALWAYS_ASK = "always_ask"

        const val SCOPE_KIND_GLOBAL = "global"
        const val SCOPE_KIND_SESSION = "session"
        const val SCOPE_KIND_PROJECT = "project"
        const val SCOPE_KIND_HOST = "host"
        const val SCOPE_KIND_TARGET = "target"
    }
}

class PermissionRuleStore(
    private val dbHelper: AgyntDbHelper,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }

    fun listRules(scope: String? = null): List<PermissionRuleRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val sql = if (scope != null) {
            """
            SELECT rule_id, scope, tool_name, matcher_json, decision, created_at,
                   expires_at, scope_kind, scope_ref, hit_count, last_hit_at
            FROM permission_rules
            WHERE scope = ?
            ORDER BY created_at DESC
            """.trimIndent()
        } else {
            """
            SELECT rule_id, scope, tool_name, matcher_json, decision, created_at,
                   expires_at, scope_kind, scope_ref, hit_count, last_hit_at
            FROM permission_rules
            ORDER BY created_at DESC
            """.trimIndent()
        }
        val args = if (scope != null) arrayOf(scope) else emptyArray()
        val out = mutableListOf<PermissionRuleRecord>()
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(readRuleRow(c))
            }
        }
        out
    }

    /**
     * Prunes expired rules and returns all active (unexpired) rules, optionally filtered by [scope].
     */
    fun listActiveRules(scope: String? = null, nowMs: Long = clockMs()): List<PermissionRuleRecord> = withDbLock {
        pruneExpiredLocked(nowMs)
        listRules(scope).filterNot { it.isExpired(nowMs) }
    }

    /**
     * Evaluates rules for a single [scope] in strict precedence order:
     * 1. `deny` (unexpired / permanent)
     * 2. `always_ask` (unexpired / permanent)
     * 3. `allow` (unexpired / permanent)
     *
     * Expired rules are ignored and pruned. When a rule matches and [recordHit] is true,
     * increments `hit_count` and updates `last_hit_at`.
     */
    fun evaluateRule(
        scope: String,
        toolName: String,
        rawArgsJson: String = "{}",
        nowMs: Long = clockMs(),
        recordHit: Boolean = true,
    ): RuleEvaluationResult = evaluateRules(
        scopes = listOf(scope),
        toolName = toolName,
        rawArgsJson = rawArgsJson,
        nowMs = nowMs,
        recordHit = recordHit,
    )

    fun evaluateRules(
        scopes: List<String>,
        toolName: String,
        rawArgsJson: String = "{}",
        nowMs: Long = clockMs(),
        recordHit: Boolean = true,
    ): RuleEvaluationResult = withDbLock {
        val cleanScopes = scopes.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanScopes.isEmpty()) return@withDbLock RuleEvaluationResult(RuleEvaluationOutcome.NONE)

        val db = dbHelper.readableDatabase
        val placeholders = cleanScopes.joinToString(",") { "?" }
        val args = (cleanScopes + toolName).toTypedArray()
        val candidates = mutableListOf<PermissionRuleRecord>()
        val expiredIds = mutableListOf<String>()

        db.rawQuery(
            """
            SELECT rule_id, scope, tool_name, matcher_json, decision, created_at,
                   expires_at, scope_kind, scope_ref, hit_count, last_hit_at
            FROM permission_rules
            WHERE scope IN ($placeholders) AND tool_name = ?
            ORDER BY created_at DESC
            """.trimIndent(),
            args,
        ).use { c ->
            while (c.moveToNext()) {
                val rec = readRuleRow(c)
                if (rec.isExpired(nowMs)) {
                    expiredIds.add(rec.ruleId)
                } else {
                    candidates.add(rec)
                }
            }
        }

        if (expiredIds.isNotEmpty()) {
            deleteRuleIdsLocked(expiredIds)
        }

        val matching = candidates.filter { rec ->
            PermissionRuleMatcher.matches(toolName, rec.matcherJson, rawArgsJson)
        }
        if (matching.isEmpty()) {
            return@withDbLock RuleEvaluationResult(RuleEvaluationOutcome.NONE)
        }

        val winner = matching.firstOrNull { it.decision == PermissionRuleRecord.DECISION_DENY }
            ?: matching.firstOrNull { it.decision == PermissionRuleRecord.DECISION_ALWAYS_ASK }
            ?: matching.firstOrNull { it.decision == PermissionRuleRecord.DECISION_ALLOW }
            ?: return@withDbLock RuleEvaluationResult(RuleEvaluationOutcome.NONE)

        val outcome = when (winner.decision) {
            PermissionRuleRecord.DECISION_DENY -> RuleEvaluationOutcome.DENY
            PermissionRuleRecord.DECISION_ALWAYS_ASK -> RuleEvaluationOutcome.ALWAYS_ASK
            PermissionRuleRecord.DECISION_ALLOW -> RuleEvaluationOutcome.ALLOW
            else -> RuleEvaluationOutcome.NONE
        }

        val finalRule = if (recordHit && outcome != RuleEvaluationOutcome.NONE) {
            recordHitLocked(winner)
        } else {
            winner
        }

        RuleEvaluationResult(outcome = outcome, matchedRule = finalRule)
    }

    fun hasAllowRule(scope: String, toolName: String): Boolean = withDbLock {
        val nowMs = clockMs()
        val db = dbHelper.readableDatabase
        val rules = mutableListOf<PermissionRuleRecord>()
        db.rawQuery(
            """
            SELECT rule_id, scope, tool_name, matcher_json, decision, created_at,
                   expires_at, scope_kind, scope_ref, hit_count, last_hit_at
            FROM permission_rules
            WHERE scope = ? AND tool_name = ?
            """.trimIndent(),
            arrayOf(scope, toolName),
        ).use { c ->
            while (c.moveToNext()) {
                val rec = readRuleRow(c)
                if (!rec.isExpired(nowMs)) {
                    rules.add(rec)
                }
            }
        }
        if (rules.any { it.decision == PermissionRuleRecord.DECISION_DENY }) return@withDbLock false
        if (rules.any { it.decision == PermissionRuleRecord.DECISION_ALWAYS_ASK }) return@withDbLock false
        rules.any { it.decision == PermissionRuleRecord.DECISION_ALLOW }
    }

    fun hasAllowRule(scope: String, toolName: String, rawArgsJson: String): Boolean =
        evaluateRule(
            scope = scope,
            toolName = toolName,
            rawArgsJson = rawArgsJson,
            nowMs = clockMs(),
            recordHit = true,
        ).outcome == RuleEvaluationOutcome.ALLOW

    fun upsertAllowRule(scope: String, toolName: String, matcherJson: String = "{}"): PermissionRuleRecord =
        withDbLock {
            val db = dbHelper.writableDatabase
            val now = ConversationStore.nowIso()
            db.beginTransaction()
            try {
                val existingId = db.rawQuery(
                    "SELECT rule_id FROM permission_rules WHERE scope = ? AND tool_name = ? LIMIT 1",
                    arrayOf(scope, toolName),
                ).use { if (it.moveToFirst()) it.getString(0) else null }

                val ruleId = existingId ?: "rule_${UUID.randomUUID().toString().take(8)}"
                val updateValues = ContentValues().apply {
                    put("scope", scope)
                    put("tool_name", toolName)
                    put("matcher_json", matcherJson)
                    put("decision", PermissionRuleRecord.DECISION_ALLOW)
                    put("created_at", now)
                    putNull("expires_at")
                    put("scope_kind", PermissionRuleRecord.SCOPE_KIND_GLOBAL)
                    put("scope_ref", "")
                }
                val updated = if (existingId != null) {
                    db.update("permission_rules", updateValues, "rule_id = ?", arrayOf(ruleId))
                } else {
                    0
                }
                if (updated == 0) {
                    val insertValues = ContentValues(updateValues).apply {
                        put("rule_id", ruleId)
                        put("hit_count", 0)
                    }
                    db.insert("permission_rules", null, insertValues)
                }
                db.setTransactionSuccessful()
                PermissionRuleRecord(
                    ruleId = ruleId,
                    scope = scope,
                    toolName = toolName,
                    matcherJson = matcherJson,
                    decision = PermissionRuleRecord.DECISION_ALLOW,
                    createdAt = now,
                )
            } finally {
                db.endTransaction()
            }
        }

    /**
     * Inserts or updates a target-scoped allow rule deduplicated by `(scope, tool_name, matcher_json)`.
     * Fails closed by rejecting blank or malformed matcher JSON.
     */
    fun upsertScopedAllowRule(
        scope: String,
        toolName: String,
        matcherJson: String,
        expiresAt: Long? = null,
        scopeKind: String = PermissionRuleRecord.SCOPE_KIND_TARGET,
        scopeRef: String = "",
    ): PermissionRuleRecord = upsertLeaseRule(
        scope = scope,
        toolName = toolName,
        matcherJson = matcherJson,
        decision = PermissionRuleRecord.DECISION_ALLOW,
        expiresAt = expiresAt,
        scopeKind = scopeKind,
        scopeRef = scopeRef,
        allowEmptyMatcher = false,
    )

    /**
     * Inserts or updates a scoped trust lease (`allow`), `always_ask`, or `deny` guardrail,
     * deduplicated by `(scope, tool_name, matcher_json)`.
     * Fails closed on invalid/blank matcher JSON.
     */
    fun upsertLeaseRule(
        scope: String,
        toolName: String,
        matcherJson: String,
        decision: String = PermissionRuleRecord.DECISION_ALLOW,
        expiresAt: Long? = null,
        scopeKind: String = PermissionRuleRecord.SCOPE_KIND_TARGET,
        scopeRef: String = "",
        allowEmptyMatcher: Boolean = false,
    ): PermissionRuleRecord = withDbLock {
        require(
            decision in setOf(
                PermissionRuleRecord.DECISION_ALLOW,
                PermissionRuleRecord.DECISION_DENY,
                PermissionRuleRecord.DECISION_ALWAYS_ASK,
            ),
        ) { "Unsupported permission decision: $decision" }
        val canonicalMatcher = PermissionRuleMatcher.canonicalizeMatcherJson(
            matcherJson,
            allowEmpty = allowEmptyMatcher,
        ) ?: throw IllegalArgumentException("Invalid or empty scoped matcher JSON")

        val db = dbHelper.writableDatabase
        val now = ConversationStore.nowIso()
        db.beginTransaction()
        try {
            var existingId: String? = null
            var existingHits = 0
            var existingLastHit: String? = null
            db.rawQuery(
                "SELECT rule_id, hit_count, last_hit_at FROM permission_rules WHERE scope = ? AND tool_name = ? AND matcher_json = ? LIMIT 1",
                arrayOf(scope, toolName, canonicalMatcher),
            ).use { c ->
                if (c.moveToFirst()) {
                    existingId = c.getString(0)
                    existingHits = c.getInt(1)
                    existingLastHit = if (c.isNull(2)) null else c.getString(2)
                }
            }

            val ruleId = existingId ?: "rule_${UUID.randomUUID().toString().take(8)}"
            val values = ContentValues().apply {
                put("scope", scope)
                put("tool_name", toolName)
                put("matcher_json", canonicalMatcher)
                put("decision", decision)
                put("created_at", now)
                if (expiresAt != null) put("expires_at", expiresAt) else putNull("expires_at")
                put("scope_kind", scopeKind)
                put("scope_ref", scopeRef)
            }
            val updated = if (existingId != null) {
                db.update("permission_rules", values, "rule_id = ?", arrayOf(ruleId))
            } else {
                0
            }
            if (updated == 0) {
                val insertValues = ContentValues(values).apply {
                    put("rule_id", ruleId)
                    put("hit_count", 0)
                    putNull("last_hit_at")
                }
                db.insert("permission_rules", null, insertValues)
            }
            db.setTransactionSuccessful()
            PermissionRuleRecord(
                ruleId = ruleId,
                scope = scope,
                toolName = toolName,
                matcherJson = canonicalMatcher,
                decision = decision,
                createdAt = now,
                expiresAt = expiresAt,
                scopeKind = scopeKind,
                scopeRef = scopeRef,
                hitCount = if (updated > 0) existingHits else 0,
                lastHitAt = if (updated > 0) existingLastHit else null,
            )
        } finally {
            db.endTransaction()
        }
    }

    fun pruneExpiredRules(nowMs: Long = clockMs()): Int = withDbLock {
        pruneExpiredLocked(nowMs)
    }

    fun deleteRule(ruleId: String): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("permission_rules", "rule_id = ?", arrayOf(ruleId)) > 0
    }

    fun deleteRulesForScope(scope: String): Int = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("permission_rules", "scope = ?", arrayOf(scope))
    }

    // ---- Adaptive graduation streak tracking (`approval_streaks`) ----

    fun getApprovalStreak(scope: String, toolName: String, matcherJson: String): Int = withDbLock {
        val canonicalMatcher = PermissionRuleMatcher.canonicalizeMatcherJson(matcherJson, allowEmpty = false)
            ?: return@withDbLock 0
        val key = buildStreakKey(scope, toolName, canonicalMatcher)
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT count FROM approval_streaks WHERE streak_key = ? LIMIT 1",
            arrayOf(key),
        ).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun recordAllowOnceStreak(scope: String, toolName: String, matcherJson: String): Int = withDbLock {
        val canonicalMatcher = PermissionRuleMatcher.canonicalizeMatcherJson(matcherJson, allowEmpty = false)
            ?: return@withDbLock 0
        val key = buildStreakKey(scope, toolName, canonicalMatcher)
        val now = ConversationStore.nowIso()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val current = db.rawQuery(
                "SELECT count FROM approval_streaks WHERE streak_key = ? LIMIT 1",
                arrayOf(key),
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            val next = current + 1
            val values = ContentValues().apply {
                put("streak_key", key)
                put("scope", scope)
                put("tool_name", toolName)
                put("matcher_json", canonicalMatcher)
                put("count", next)
                put("last_seen_at", now)
            }
            db.insertWithOnConflict("approval_streaks", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
            next
        } finally {
            db.endTransaction()
        }
    }

    fun clearApprovalStreak(scope: String, toolName: String, matcherJson: String) = withDbLock {
        val canonicalMatcher = PermissionRuleMatcher.canonicalizeMatcherJson(matcherJson, allowEmpty = false)
            ?: return@withDbLock
        val key = buildStreakKey(scope, toolName, canonicalMatcher)
        val db = dbHelper.writableDatabase
        db.delete("approval_streaks", "streak_key = ?", arrayOf(key))
    }

    private fun buildStreakKey(scope: String, toolName: String, canonicalMatcher: String): String =
        "$scope|$toolName|$canonicalMatcher"

    private fun readRuleRow(c: android.database.Cursor): PermissionRuleRecord = PermissionRuleRecord(
        ruleId = c.getString(0),
        scope = c.getString(1),
        toolName = c.getString(2),
        matcherJson = c.getString(3),
        decision = c.getString(4),
        createdAt = c.getString(5),
        expiresAt = if (c.isNull(6)) null else c.getLong(6),
        scopeKind = if (c.isNull(7)) PermissionRuleRecord.SCOPE_KIND_GLOBAL else c.getString(7),
        scopeRef = if (c.isNull(8)) "" else c.getString(8),
        hitCount = if (c.isNull(9)) 0 else c.getInt(9),
        lastHitAt = if (c.isNull(10)) null else c.getString(10),
    )

    private fun pruneExpiredLocked(nowMs: Long): Int {
        val db = dbHelper.writableDatabase
        return db.delete(
            "permission_rules",
            "expires_at IS NOT NULL AND expires_at <= ?",
            arrayOf(nowMs.toString()),
        )
    }

    private fun deleteRuleIdsLocked(ruleIds: List<String>) {
        if (ruleIds.isEmpty()) return
        val db = dbHelper.writableDatabase
        val placeholders = ruleIds.joinToString(",") { "?" }
        db.delete("permission_rules", "rule_id IN ($placeholders)", ruleIds.toTypedArray())
    }

    private fun recordHitLocked(rule: PermissionRuleRecord): PermissionRuleRecord {
        val nowIso = ConversationStore.nowIso()
        val db = dbHelper.writableDatabase
        db.execSQL(
            "UPDATE permission_rules SET hit_count = hit_count + 1, last_hit_at = ? WHERE rule_id = ?",
            arrayOf(nowIso, rule.ruleId),
        )
        return rule.copy(hitCount = rule.hitCount + 1, lastHitAt = nowIso)
    }
}
