package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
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

    fun listRules(scope: String? = null): List<PermissionRuleRecord> = synchronized(lock) {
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

    fun hasAllowRule(scope: String, toolName: String): Boolean = synchronized(lock) {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT 1 FROM permission_rules WHERE scope = ? AND tool_name = ? AND decision = 'allow' LIMIT 1",
            arrayOf(scope, toolName),
        ).use { it.moveToFirst() }
    }

    fun upsertAllowRule(scope: String, toolName: String, matcherJson: String = "{}"): PermissionRuleRecord =
        synchronized(lock) {
            val db = dbHelper.writableDatabase
            val existingId = db.rawQuery(
                "SELECT rule_id FROM permission_rules WHERE scope = ? AND tool_name = ? LIMIT 1",
                arrayOf(scope, toolName),
            ).use { if (it.moveToFirst()) it.getString(0) else null }

            val ruleId = existingId ?: "rule_${UUID.randomUUID().toString().take(8)}"
            val now = ConversationStore.nowIso()
            val values = ContentValues().apply {
                put("rule_id", ruleId)
                put("scope", scope)
                put("tool_name", toolName)
                put("matcher_json", matcherJson)
                put("decision", "allow")
                put("created_at", now)
            }
            db.insertWithOnConflict("permission_rules", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            PermissionRuleRecord(ruleId, scope, toolName, matcherJson, "allow", now)
        }

    fun deleteRule(ruleId: String): Boolean = synchronized(lock) {
        val db = dbHelper.writableDatabase
        db.delete("permission_rules", "rule_id = ?", arrayOf(ruleId)) > 0
    }
}
