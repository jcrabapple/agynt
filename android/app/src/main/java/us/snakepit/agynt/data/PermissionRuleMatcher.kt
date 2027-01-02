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

    const val ACP_SHELL_TOOL = "acp_shell"
    const val ACP_FILE_TOOL = "acp_file"
    const val ACP_OTHER_TOOL = "acp_tool"

    private val DESTRUCTIVE_ACP_PATTERNS = listOf(
        "rm -rf", "rm -fr", "rm -r ", "rmdir ",
        "git reset --hard", "git push --force", "git push -f",
        "git clean -f", "git clean -d", "git checkout --",
        "mkfs", "dd if=", "shutdown", "reboot", "poweroff", "halt",
        "drop table", "drop database", "truncate ", "chmod 777",
        "chown -r", "sudo ", "su -", "> /dev/", "kill -9", "pkill -9",
        "systemctl stop", "systemctl disable", "docker rm", "docker rmi",
        "kubectl delete", "terraform destroy",
    )

    private val SHELL_CHAINING_TOKENS = listOf(
        "&&", "||", ";", "|", "`", "$(", "\n", "\r", ">", "<",
    )

    fun containsShellChaining(commandLine: String): Boolean {
        if (commandLine.isBlank()) return true
        return SHELL_CHAINING_TOKENS.any { commandLine.contains(it) }
    }

    fun isDestructiveAcpCommand(commandLine: String, title: String = ""): Boolean {
        val combined = "${title.trim()} ${commandLine.trim()}".lowercase(Locale.US)
        if (DESTRUCTIVE_ACP_PATTERNS.any { combined.contains(it) }) return true
        // Also fail closed on destructive standalone `rm <target>` commands
        if (Regex("""(^|\s)rm\s+""").containsMatchIn(commandLine.lowercase(Locale.US))) return true
        return false
    }

    /**
     * Extracts a canonical command prefix (up to 3 whitespace-separated tokens) from a safe
     * single shell command. Fails closed (returns null) on blank input, shell chaining operators,
     * or destructive patterns.
     */
    fun extractCanonicalCommandPrefix(commandLine: String, title: String = ""): String? {
        val trimmed = commandLine.trim()
        if (trimmed.isEmpty()) return null
        if (containsShellChaining(trimmed)) return null
        if (isDestructiveAcpCommand(trimmed, title)) return null
        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return null
        val prefixTokens = tokens.take(3)
        return prefixTokens.joinToString(" ")
    }

    fun normalizeWorkspacePath(workspacePath: String?): String? {
        val trimmed = workspacePath?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return if (trimmed.length > 1) trimmed.trimEnd('/') else trimmed
    }

    /**
     * Resolves the canonical ACP tool key for permission storage and matching.
     */
    fun resolveAcpToolName(kind: String, rawInputJson: String?): String {
        val parsed = rawInputJson?.takeIf { it.isNotBlank() }?.let { parseObjectOrNull(it) }
        val hasCommand = parsed?.optTrimmedString("CommandLine") != null ||
            parsed?.optTrimmedString("command") != null
        if (hasCommand) return ACP_SHELL_TOOL
        val hasPath = parsed?.optTrimmedString("path") != null ||
            parsed?.optTrimmedString("AbsolutePath") != null
        if (hasPath) return ACP_FILE_TOOL
        val normKind = kind.trim().lowercase(Locale.US)
        return when {
            normKind in setOf("execute", "bash", "shell", "terminal", "command", "run_command") -> ACP_SHELL_TOOL
            normKind in setOf("edit", "write", "read", "file", "delete") -> ACP_FILE_TOOL
            normKind.isNotEmpty() -> "acp_$normKind"
            else -> ACP_OTHER_TOOL
        }
    }

    /**
     * Extracts a canonical non-empty matcher JSON object for an ACP permission request.
     * Fails closed (returns null) on malformed JSON, blank inputs, shell chaining operators,
     * or destructive command patterns.
     */
    fun extractAcpMatcherJson(
        kind: String,
        title: String,
        summary: String,
        rawInputJson: String?,
        workspacePath: String? = null,
    ): String? {
        val parsedInput: JSONObject? = if (!rawInputJson.isNullOrBlank()) {
            parseObjectOrNull(rawInputJson) ?: return null
        } else {
            null
        }

        val commandLine = parsedInput?.optTrimmedString("CommandLine")
            ?: parsedInput?.optTrimmedString("command")
            ?: summary.takeIf {
                val normKind = kind.trim().lowercase(Locale.US)
                normKind in setOf("execute", "bash", "shell", "terminal", "command", "run_command")
            }?.trim()?.takeIf { it.isNotEmpty() }

        val filePath = parsedInput?.optTrimmedString("path")
            ?: parsedInput?.optTrimmedString("AbsolutePath")

        val normalizedWorkspace = normalizeWorkspacePath(workspacePath)
        val matcher = JSONObject()

        if (commandLine != null) {
            val prefix = extractCanonicalCommandPrefix(commandLine, title) ?: return null
            matcher.put("command_prefix", prefix)
            if (normalizedWorkspace != null) {
                matcher.put("workspace_path", normalizedWorkspace)
            }
            return canonicalizeMatcherJson(matcher.toString(), allowEmpty = false)
        }

        if (filePath != null) {
            if (isDestructiveAcpCommand(filePath, title)) return null
            matcher.put("path", filePath)
            if (normalizedWorkspace != null) {
                matcher.put("workspace_path", normalizedWorkspace)
            }
            return canonicalizeMatcherJson(matcher.toString(), allowEmpty = false)
        }

        // Fallback for non-shell, non-file ACP tools: require non-destructive non-blank summary
        val cleanSummary = summary.trim()
        if (cleanSummary.isEmpty() || isDestructiveAcpCommand(cleanSummary, title)) return null
        matcher.put("title", title.trim().ifEmpty { cleanSummary })
        if (normalizedWorkspace != null) {
            matcher.put("workspace_path", normalizedWorkspace)
        }
        return canonicalizeMatcherJson(matcher.toString(), allowEmpty = false)
    }

    /**
     * Builds canonical rawArgsJson for evaluating an ACP request against stored rules.
     */
    fun buildAcpEvaluationArgsJson(
        kind: String,
        title: String,
        summary: String,
        rawInputJson: String?,
        workspacePath: String? = null,
    ): String {
        val parsedInput = rawInputJson?.takeIf { it.isNotBlank() }?.let { parseObjectOrNull(it) }
        val commandLine = parsedInput?.optTrimmedString("CommandLine")
            ?: parsedInput?.optTrimmedString("command")
            ?: summary.takeIf {
                val normKind = kind.trim().lowercase(Locale.US)
                normKind in setOf("execute", "bash", "shell", "terminal", "command", "run_command")
            }?.trim()?.takeIf { it.isNotEmpty() }
        val filePath = parsedInput?.optTrimmedString("path")
            ?: parsedInput?.optTrimmedString("AbsolutePath")
        val normalizedWorkspace = normalizeWorkspacePath(workspacePath)

        return buildJsonObject {
            if (commandLine != null) put("CommandLine", commandLine)
            if (filePath != null) put("path", filePath)
            if (normalizedWorkspace != null) put("workspace_path", normalizedWorkspace)
            val cleanTitle = title.trim().ifEmpty { summary.trim() }
            if (cleanTitle.isNotEmpty()) put("title", cleanTitle)
        }.toString()
    }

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
                "command_prefix" -> {
                    val actualCmd = args.optTrimmedString("CommandLine")
                        ?: args.optTrimmedString("command")
                        ?: args.optTrimmedString("command_prefix")
                        ?: return false
                    if (containsShellChaining(actualCmd)) return false
                    if (isDestructiveAcpCommand(actualCmd)) return false
                    val normalizedActual = actualCmd.split(Regex("\\s+")).filter { it.isNotBlank() }.joinToString(" ")
                    val normalizedExpected = expected.split(Regex("\\s+")).filter { it.isNotBlank() }.joinToString(" ")
                    normalizedActual == normalizedExpected || normalizedActual.startsWith("$normalizedExpected ")
                }
                "workspace_path" -> {
                    val actualWs = normalizeWorkspacePath(args.optTrimmedString("workspace_path")) ?: return false
                    val expectedWs = normalizeWorkspacePath(expected) ?: return false
                    actualWs == expectedWs || actualWs.startsWith("$expectedWs/")
                }
                "path" -> {
                    val actualPath = args.optTrimmedString("path")
                        ?: args.optTrimmedString("AbsolutePath")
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
                "command_prefix" -> "cmd"
                "host_id" -> "host"
                "workspace_path" -> "workspace"
                "project_id" -> "project"
                "conversation_id" -> "task"
                "domain" -> "domain"
                "to" -> "to"
                "title" -> "title"
                "text" -> "text"
                "path" -> "path"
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
