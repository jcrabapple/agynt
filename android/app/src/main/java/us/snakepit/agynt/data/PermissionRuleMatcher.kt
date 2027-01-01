package us.snakepit.agynt.data

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/**
 * Extracts, canonicalizes, evaluates, and formats argument-scoped permission matchers
 * stored in `permission_rules.matcher_json`.
 *
 * Security invariant: evaluation fails CLOSED on malformed, blank, or missing JSON fields
 * so a corrupted rule never grants unintended tool-wide access.
 */
object PermissionRuleMatcher {

    /**
     * Extracts a canonical non-empty matcher JSON object representing the target of a
     * Tier 2 tool call. Returns null when required target fields are missing or invalid.
     */
    fun extractMatcherJson(toolName: String, rawArgsJson: String): String? {
        val args = parseObjectOrNull(rawArgsJson) ?: return null
        val normalizedTool = toolName.trim().lowercase(Locale.US)
        val matcher = JSONObject()

        when (normalizedTool) {
            "dispatch_remote_task" -> {
                val projectId = args.optTrimmedString("project_id")
                val hostId = args.optTrimmedString("host_id")
                val workspacePath = args.optTrimmedString("workspace_path")
                when {
                    projectId != null -> matcher.put("project_id", projectId)
                    hostId != null && workspacePath != null -> {
                        matcher.put("host_id", hostId)
                        matcher.put("workspace_path", workspacePath)
                    }
                    hostId != null -> matcher.put("host_id", hostId)
                    else -> return null
                }
            }
            "remote_task_followup" -> {
                val conversationId = args.optTrimmedString("conversation_id") ?: return null
                matcher.put("conversation_id", conversationId)
            }
            "intent_open_url" -> {
                val url = args.optTrimmedString("url") ?: return null
                val host = extractUrlHost(url) ?: return null
                matcher.put("domain", host)
            }
            "intent_compose_email" -> {
                val to = args.optTrimmedString("to")?.lowercase(Locale.US) ?: return null
                matcher.put("to", to)
            }
            "intent_compose_sms" -> {
                val to = args.optTrimmedString("to") ?: return null
                matcher.put("to", to)
            }
            "calendar_create_event", "reminders_create", "notification_post" -> {
                val title = args.optTrimmedString("title") ?: return null
                matcher.put("title", title)
            }
            "clipboard_write" -> {
                val text = args.optTrimmedString("text") ?: return null
                matcher.put("text", text)
            }
            else -> return null
        }

        return canonicalizeMatcherJson(matcher.toString())
    }

    /**
     * Canonicalizes a matcher JSON object by sorting keys alphabetically so equivalent
     * matchers deduplicate reliably in SQLite. Returns null if invalid or empty when
     * [allowEmpty] is false.
     */
    fun canonicalizeMatcherJson(rawMatcherJson: String, allowEmpty: Boolean = false): String? {
        val parsed = parseObjectOrNull(rawMatcherJson) ?: return null
        val keys = parsed.keys().asSequence().toList().sorted()
        if (keys.isEmpty()) {
            return if (allowEmpty) "{}" else null
        }
        val entries = mutableListOf<Pair<String, String>>()
        for (key in keys) {
            val cleanKey = key.trim()
            if (cleanKey.isEmpty() || parsed.isNull(key)) return null
            val value = parsed.opt(key) as? String ?: return null
            val trimmedValue = value.trim()
            if (trimmedValue.isEmpty()) return null
            entries.add(cleanKey to trimmedValue)
        }
        return buildJsonObject {
            entries.forEach { (k, v) -> put(k, v) }
        }.toString()
    }

    /**
     * Evaluates whether a stored [matcherJson] allows a tool invocation with [rawArgsJson].
     *
     * - An explicit empty object `{}` represents a legacy tool-wide allow rule and returns true.
     * - Blank or malformed [matcherJson] fails CLOSED and returns false.
     * - Any scoped constraint whose field is missing, blank, or non-matching fails CLOSED.
     */
    fun matches(toolName: String, matcherJson: String, rawArgsJson: String): Boolean {
        val trimmedMatcher = matcherJson.trim()
        if (trimmedMatcher.isEmpty()) return false
        val matcher = parseObjectOrNull(trimmedMatcher) ?: return false
        if (matcher.length() == 0) {
            // Explicit `{}` tool-wide allow rule.
            return true
        }

        val args = parseObjectOrNull(rawArgsJson) ?: return false
        val normalizedTool = toolName.trim().lowercase(Locale.US)

        val keys = matcher.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.isBlank() || matcher.isNull(key)) return false
            val expectedRaw = matcher.opt(key) as? String ?: return false
            val expected = expectedRaw.trim()
            if (expected.isEmpty()) return false

            val matched = when (key) {
                "domain" -> {
                    val url = args.optTrimmedString("url") ?: return false
                    val actualHost = extractUrlHost(url) ?: return false
                    actualHost.equals(expected, ignoreCase = true)
                }
                "to" -> {
                    val actualTo = args.optTrimmedString("to") ?: return false
                    if (normalizedTool == "intent_compose_email") {
                        actualTo.equals(expected, ignoreCase = true)
                    } else {
                        actualTo == expected
                    }
                }
                "path" -> {
                    val actualPath = args.optTrimmedString("path")
                        ?: args.optTrimmedString("relative_path")
                        ?: return false
                    matchesPathPattern(expected, actualPath)
                }
                "host_id" -> {
                    val actualHostId = args.optTrimmedString("host_id") ?: return false
                    actualHostId.equals(expected, ignoreCase = true)
                }
                else -> {
                    val actualValue = args.optTrimmedString(key) ?: return false
                    actualValue == expected
                }
            }
            if (!matched) return false
        }
        return true
    }

    /**
     * Formats a stored [matcherJson] into a concise human-readable summary for MindScreen.
     */
    fun formatMatcherSummary(matcherJson: String): String {
        val trimmed = matcherJson.trim()
        if (trimmed.isEmpty()) return "Invalid matcher (blocked)"
        val matcher = parseObjectOrNull(trimmed) ?: return "Invalid matcher (blocked)"
        if (matcher.length() == 0) return "All calls"

        val parts = mutableListOf<String>()
        val keys = matcher.keys().asSequence().toList().sorted()
        for (key in keys) {
            if (matcher.isNull(key)) return "Invalid matcher (blocked)"
            val value = (matcher.opt(key) as? String)?.trim().orEmpty()
            if (value.isEmpty()) return "Invalid matcher (blocked)"
            val label = when (key) {
                "host_id" -> "host"
                "workspace_path" -> "workspace"
                "project_id" -> "project"
                "conversation_id" -> "task"
                "domain" -> "domain"
                "to" -> "to"
                "title" -> "title"
                "text" -> "text"
                else -> key
            }
            parts.add("$label: $value")
        }
        return if (parts.isEmpty()) "All calls" else "Allowed for ${parts.joinToString(" · ")}"
    }

    fun isScopedMatcher(matcherJson: String): Boolean {
        val parsed = parseObjectOrNull(matcherJson) ?: return false
        return parsed.length() > 0
    }

    private fun parseObjectOrNull(raw: String): JSONObject? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        return runCatching { JSONObject(trimmed) }.getOrNull()
    }

    private fun JSONObject.optTrimmedString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = opt(key) as? String ?: return null
        return value.trim().takeIf { it.isNotEmpty() }
    }

    private fun extractUrlHost(rawUrl: String): String? {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") return null
        return uri.host?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
    }

    private fun matchesPathPattern(pattern: String, actual: String): Boolean {
        if (pattern == "*") return true
        if (pattern.endsWith("/*")) {
            val prefix = pattern.removeSuffix("*")
            return actual.startsWith(prefix)
        }
        return actual == pattern
    }
}
