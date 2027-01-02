package us.snakepit.agynt.data

import android.content.ContentValues
import java.util.UUID

data class PermissionRuleRecord(
    val ruleId: String,
    val scope: String,
    val toolName: String,
    val matcherJson: String,
    val decision: String,
    val createdAt: String,
)

class PermissionRuleStore(private val dbHelper: AgyntDbHelper) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }

    fun listRules(scope: String? = null): List<PermissionRuleRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val sql = if (scope != null) {
            "SELECT rule_id, scope, tool_name, matcher_json, decision, created_at FROM permission_rules WHERE scope = ? ORDER BY created_at DESC"
        } else {
            "SELECT rule_id, scope, tool_name, matcher_json, decision, created_at FROM permission_rules ORDER BY created_at DESC"
        }
        val args = if (scope != null) arrayOf(scope) else emptyArray()
        val out = mutableListOf<PermissionRuleRecord>()
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(
                    PermissionRuleRecord(
                        ruleId = c.getString(0),
                        scope = c.getString(1),
                        toolName = c.getString(2),
                        matcherJson = c.getString(3),
                        decision = c.getString(4),
                        createdAt = c.getString(5),
                    ),
                )
            }
        }
        out
    }

    fun hasAllowRule(scope: String, toolName: String): Boolean = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT 1 FROM permission_rules WHERE scope = ? AND tool_name = ? AND decision = 'allow' LIMIT 1",
            arrayOf(scope, toolName),
        ).use { it.moveToFirst() }
    }

    fun hasAllowRule(scope: String, toolName: String, rawArgsJson: String): Boolean = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT matcher_json FROM permission_rules WHERE scope = ? AND tool_name = ? AND decision = 'allow'",
            arrayOf(scope, toolName),
        ).use { c ->
            while (c.moveToNext()) {
                val matcherJson = c.getString(0).orEmpty()
                if (PermissionRuleMatcher.matches(toolName, matcherJson, rawArgsJson)) {
                    return@withDbLock true
                }
            }
        }
        false
    }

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
                    put("decision", "allow")
                    put("created_at", now)
                }
                val updated = if (existingId != null) {
                    db.update("permission_rules", updateValues, "rule_id = ?", arrayOf(ruleId))
                } else {
                    0
                }
                if (updated == 0) {
                    val insertValues = ContentValues(updateValues).apply {
                        put("rule_id", ruleId)
                    }
                    db.insert("permission_rules", null, insertValues)
                }
                db.setTransactionSuccessful()
                PermissionRuleRecord(ruleId, scope, toolName, matcherJson, "allow", now)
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
    ): PermissionRuleRecord = withDbLock {
        val canonicalMatcher = PermissionRuleMatcher.canonicalizeMatcherJson(matcherJson, allowEmpty = false)
            ?: throw IllegalArgumentException("Invalid or empty scoped matcher JSON")
        val db = dbHelper.writableDatabase
        val now = ConversationStore.nowIso()
        db.beginTransaction()
        try {
            val existingId = db.rawQuery(
                "SELECT rule_id FROM permission_rules WHERE scope = ? AND tool_name = ? AND matcher_json = ? LIMIT 1",
                arrayOf(scope, toolName, canonicalMatcher),
            ).use { if (it.moveToFirst()) it.getString(0) else null }

            val ruleId = existingId ?: "rule_${UUID.randomUUID().toString().take(8)}"
            val values = ContentValues().apply {
                put("scope", scope)
                put("tool_name", toolName)
                put("matcher_json", canonicalMatcher)
                put("decision", "allow")
                put("created_at", now)
            }
            val updated = if (existingId != null) {
                db.update("permission_rules", values, "rule_id = ?", arrayOf(ruleId))
            } else {
                0
            }
            if (updated == 0) {
                val insertValues = ContentValues(values).apply {
                    put("rule_id", ruleId)
                }
                db.insert("permission_rules", null, insertValues)
            }
            db.setTransactionSuccessful()
            PermissionRuleRecord(ruleId, scope, toolName, canonicalMatcher, "allow", now)
        } finally {
            db.endTransaction()
        }
    }

    fun deleteRule(ruleId: String): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("permission_rules", "rule_id = ?", arrayOf(ruleId)) > 0
    }

    fun deleteRulesForScope(scope: String): Int = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("permission_rules", "scope = ?", arrayOf(scope))
    }
}
