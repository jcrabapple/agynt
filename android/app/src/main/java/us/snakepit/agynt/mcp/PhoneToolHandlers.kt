package us.snakepit.agynt.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import us.snakepit.agynt.accessibility.AndroidPackageNameValidator
import us.snakepit.agynt.accessibility.ScreenBounds
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.SensitiveUiActionDetector
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.data.ActiveTurnContext
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.SideEffectActionKind
import us.snakepit.agynt.runtime.SecretRedactor
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class PhoneToolReceiptData(
    val actionKind: String,
    val title: String,
    val summary: String,
    val inversePayloadJson: String,
    val reversible: Boolean = true,
)

data class PhoneToolExecutionResult(
    val text: String,
    val receipt: PhoneToolReceiptData? = null,
)

data class SideEffectRecordInput(
    val conversationId: String,
    val turnMessageId: String,
    val toolName: String,
    val actionKind: String,
    val reversible: Boolean,
    val title: String,
    val summary: String,
    val inversePayloadJson: String = "{}",
    val toolCallId: String? = null,
)

data class PhoneToolResult(
    val text: String,
    val isError: Boolean = false,
)

data class PhoneToolDefinition(
    val name: String,
    val group: PhoneToolGroup,
    val isTier2: Boolean,
    val description: String,
    val inputSchema: JsonObject,
)

/**
 * Pure JVM backend contract so all 14 Wave 3 MCP tools can be unit-tested
 * without Android instrumentation.
 */
interface PhoneToolBackend {
    fun deviceStatus(): String
    fun notesSearch(query: String): String
    fun notesAppend(relativePath: String, content: String): String
    fun notesAppendWithReceipt(relativePath: String, content: String): PhoneToolExecutionResult =
        PhoneToolExecutionResult(notesAppend(relativePath, content))
    fun conversationsSearch(query: String, mode: String? = null, limit: Int = 10): String = "No matching conversations."
    fun remindersList(includeFired: Boolean): String
    fun remindersCreate(title: String, notes: String, triggerAtMs: Long): String
    fun remindersCreateWithReceipt(title: String, notes: String, triggerAtMs: Long): PhoneToolExecutionResult =
        PhoneToolExecutionResult(remindersCreate(title, notes, triggerAtMs))
    fun shareInboxList(limit: Int): String
    fun shareInboxList(limit: Int, unconsumedOnly: Boolean): String = shareInboxList(limit)
    fun clipboardRead(): String
    fun clipboardWrite(text: String): String
    fun clipboardWriteWithReceipt(text: String): PhoneToolExecutionResult =
        PhoneToolExecutionResult(clipboardWrite(text))
    fun calendarListEvents(daysAhead: Int): String
    fun calendarCreateEvent(title: String, startMs: Long, endMs: Long, description: String): String
    fun calendarCreateEventWithReceipt(
        title: String,
        startMs: Long,
        endMs: Long,
        description: String,
    ): PhoneToolExecutionResult = PhoneToolExecutionResult(calendarCreateEvent(title, startMs, endMs, description))
    fun openUrl(url: String): String
    fun composeEmail(to: String, subject: String, body: String): String
    fun composeSms(to: String, body: String): String
    fun postNotification(title: String, body: String): String
    fun remoteHostsList(): String
    fun dispatchRemoteTask(hostId: String, workspacePath: String, prompt: String, background: Boolean): String =
        throw UnsupportedOperationException("dispatchRemoteTask not implemented")
    fun dispatchRemoteTask(
        hostId: String?,
        workspacePath: String?,
        projectId: String?,
        prompt: String,
        background: Boolean,
    ): String = dispatchRemoteTask(
        hostId = hostId?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing required string argument: host_id"),
        workspacePath = workspacePath?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing required string argument: workspace_path"),
        prompt = prompt,
        background = background,
    )
    fun remoteTasksList(limit: Int = 10, parentConversationId: String? = null): String = "No remote tasks."
    fun remoteTaskStatus(conversationId: String): String = "Unknown remote task: $conversationId"
    fun remoteTaskFollowup(conversationId: String, prompt: String, background: Boolean = false): String =
        throw UnsupportedOperationException("remoteTaskFollowup not implemented")
    fun screenReadTree(maxNodes: Int): String
    fun screenDescribeNode(nodeId: String): UiNodeSummary?
    fun screenTap(nodeId: String): String
    fun screenType(nodeId: String, text: String): String
    fun screenScroll(direction: ScrollDirection): String
    fun appLaunch(packageName: String): String
    fun webSearch(query: String, maxResults: Int = WebResearchEngine.DEFAULT_MAX_RESULTS): String =
        throw UnsupportedOperationException("webSearch not implemented")
    fun webFetch(url: String, maxChars: Int = WebResearchEngine.MAX_FETCH_CHARS): String =
        throw UnsupportedOperationException("webFetch not implemented")
}

class PhoneToolRegistry(
    private val backend: PhoneToolBackend,
    private val enabledGroupsProvider: () -> Set<PhoneToolGroup>,
    private val actionGuardBroker: ActionGuardBroker,
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val activeTurnContextProvider: (() -> ActiveTurnContext?)? = null,
    private val ledgerRecorder: ((SideEffectRecordInput) -> Unit)? = null,
) {
    val definitions: List<PhoneToolDefinition> = listOf(
        // Tier 1: Device, Notes & Reminders
        PhoneToolDefinition(
            name = "device_status",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = false,
            description = "Get phone battery level, charging state, network type, local time, and timezone.",
            inputSchema = emptyObjectSchema(),
        ),
        PhoneToolDefinition(
            name = "notes_search",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = false,
            description = "Search the user's personal Markdown memory and notes in /root/agynt/.",
            inputSchema = objectSchema(
                "query" to stringProp("Search text"),
                required = listOf("query"),
            ),
        ),
        PhoneToolDefinition(
            name = "notes_append",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = false,
            description = "Append Markdown text to a memory file or note (or create a new note if path starts with notes/).",
            inputSchema = objectSchema(
                "relative_path" to stringProp("Relative path inside /root/agynt/, e.g. MEMORY.md or notes/ideas.md"),
                "content" to stringProp("Markdown text to append"),
                required = listOf("relative_path", "content"),
            ),
        ),
        PhoneToolDefinition(
            name = "conversations_search",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = false,
            description = "Search past conversations across Local Assistant, SSH, Cloud, and Routine sessions by keyword. Returns redacted snippets with mode, title, and date.",
            inputSchema = objectSchema(
                "query" to stringProp("Search keywords"),
                "mode" to stringProp("Optional mode filter: all, local, assistant, ssh, cloud, projects, or routine"),
                "limit" to buildJsonObject { put("type", "integer"); put("description", "Max results (default 10, max 25)") },
                required = listOf("query"),
            ),
        ),
        PhoneToolDefinition(
            name = "reminders_list",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = false,
            description = "List upcoming local reminders.",
            inputSchema = objectSchema(
                "include_fired" to buildJsonObject { put("type", "boolean"); put("description", "Include past fired reminders") },
            ),
        ),
        PhoneToolDefinition(
            name = "reminders_create",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = true,
            description = "Schedule a local Android notification reminder via AlarmManager (requires user approval).",
            inputSchema = objectSchema(
                "title" to stringProp("Short reminder title"),
                "notes" to stringProp("Optional details"),
                "trigger_at_iso" to stringProp("ISO-8601 timestamp (e.g. 2026-12-29T18:00:00Z)"),
                "delay_minutes" to buildJsonObject { put("type", "integer"); put("description", "Alternative: minutes from now") },
                required = listOf("title"),
            ),
        ),
        PhoneToolDefinition(
            name = "share_inbox_list",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = false,
            description = "List recent items shared into Agynt from other Android apps.",
            inputSchema = objectSchema(
                "limit" to buildJsonObject { put("type", "integer"); put("description", "Max items (default 10)") },
                "unconsumed_only" to buildJsonObject { put("type", "boolean"); put("description", "Return only unconsumed queued shares (default false)") },
            ),
        ),
        // Tier 1: Web Search & Fetch (read-only)
        PhoneToolDefinition(
            name = "web_search",
            group = PhoneToolGroup.WEB_RESEARCH,
            isTier2 = false,
            description = "Search the public web and return ranked results with titles, URLs, and snippets. Uses the configured search provider with automatic keyless fallback.",
            inputSchema = objectSchema(
                "query" to stringProp("Search query"),
                "max_results" to buildJsonObject { put("type", "integer"); put("description", "Max results to return (default 5, max 10)") },
                required = listOf("query"),
            ),
        ),
        PhoneToolDefinition(
            name = "web_fetch",
            group = PhoneToolGroup.WEB_RESEARCH,
            isTier2 = false,
            description = "Fetch a public http:// or https:// web page and extract clean readable text (blocks private/local IPs and binary content, max 16,000 characters).",
            inputSchema = objectSchema(
                "url" to stringProp("Public http:// or https:// URL to fetch"),
                "max_chars" to buildJsonObject { put("type", "integer"); put("description", "Maximum characters to return (default 16000, max 16000)") },
                required = listOf("url"),
            ),
        ),
        // Clipboard
        PhoneToolDefinition(
            name = "clipboard_read",
            group = PhoneToolGroup.CLIPBOARD,
            isTier2 = false,
            description = "Read the current text on the Android clipboard.",
            inputSchema = emptyObjectSchema(),
        ),
        PhoneToolDefinition(
            name = "clipboard_write",
            group = PhoneToolGroup.CLIPBOARD,
            isTier2 = true,
            description = "Copy text to the Android clipboard (requires user approval).",
            inputSchema = objectSchema(
                "text" to stringProp("Text to place on the clipboard"),
                required = listOf("text"),
            ),
        ),
        // Calendar
        PhoneToolDefinition(
            name = "calendar_list_events",
            group = PhoneToolGroup.CALENDAR,
            isTier2 = false,
            description = "List upcoming calendar events over the next N days.",
            inputSchema = objectSchema(
                "days_ahead" to buildJsonObject { put("type", "integer"); put("description", "Days ahead (default 7, max 60)") },
            ),
        ),
        PhoneToolDefinition(
            name = "calendar_create_event",
            group = PhoneToolGroup.CALENDAR,
            isTier2 = true,
            description = "Create a new Android calendar event (requires user approval).",
            inputSchema = objectSchema(
                "title" to stringProp("Event title"),
                "start_iso" to stringProp("Event start ISO-8601 timestamp"),
                "end_iso" to stringProp("Event end ISO-8601 timestamp (optional, defaults to +1h)"),
                "description" to stringProp("Optional event description"),
                required = listOf("title", "start_iso"),
            ),
        ),
        // Tier 2 Android Intents & Notifications
        PhoneToolDefinition(
            name = "intent_open_url",
            group = PhoneToolGroup.ANDROID_INTENTS,
            isTier2 = true,
            description = "Open an http:// or https:// URL in the phone browser (requires user approval).",
            inputSchema = objectSchema(
                "url" to stringProp("URL starting with http:// or https://"),
                required = listOf("url"),
            ),
        ),
        PhoneToolDefinition(
            name = "intent_compose_email",
            group = PhoneToolGroup.ANDROID_INTENTS,
            isTier2 = true,
            description = "Open the email app with a pre-filled draft; never auto-sends (requires user approval).",
            inputSchema = objectSchema(
                "to" to stringProp("Recipient email address"),
                "subject" to stringProp("Email subject"),
                "body" to stringProp("Email body"),
                required = listOf("to"),
            ),
        ),
        PhoneToolDefinition(
            name = "intent_compose_sms",
            group = PhoneToolGroup.ANDROID_INTENTS,
            isTier2 = true,
            description = "Open the SMS app with a pre-filled draft; never auto-sends (requires user approval).",
            inputSchema = objectSchema(
                "to" to stringProp("Recipient phone number"),
                "body" to stringProp("Message body"),
                required = listOf("to"),
            ),
        ),
        PhoneToolDefinition(
            name = "notification_post",
            group = PhoneToolGroup.ANDROID_INTENTS,
            isTier2 = true,
            description = "Post a local Android notification from Agynt (requires user approval).",
            inputSchema = objectSchema(
                "title" to stringProp("Notification title"),
                "body" to stringProp("Notification text"),
                required = listOf("title", "body"),
            ),
        ),
        // Remote Project Mode Handoff (SSH hosts & Cloud Agent projects)
        PhoneToolDefinition(
            name = "remote_hosts_list",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = false,
            description = "List configured remote SSH hosts, default workspaces, pinned SSH projects, and pinned Cloud Agent projects (never returns keys or credentials).",
            inputSchema = emptyObjectSchema(),
        ),
        PhoneToolDefinition(
            name = "dispatch_remote_task",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = true,
            description = "Hand off a coding task to a remote SSH host (host_id + workspace_path) or a pinned Cloud Agent / SSH project (project_id) and link a live handoff card in this chat (requires user approval).",
            inputSchema = objectSchema(
                "host_id" to stringProp("SSH host ID from remote_hosts_list (required when project_id is omitted)"),
                "workspace_path" to stringProp("Remote workspace directory path for SSH targets"),
                "project_id" to stringProp("Pinned project ID from remote_hosts_list (supports Cloud Agent and pinned SSH projects)"),
                "prompt" to stringProp("Task prompt for remote agy"),
                "background" to buildJsonObject { put("type", "boolean"); put("description", "Run detached via agy server on SSH host") },
                required = listOf("prompt"),
            ),
        ),
        PhoneToolDefinition(
            name = "remote_tasks_list",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = false,
            description = "List delegated and recent remote Project Mode conversations across SSH hosts and Cloud Agents with their live status.",
            inputSchema = objectSchema(
                "limit" to buildJsonObject { put("type", "integer"); put("description", "Max tasks to return (default 10, max 50)") },
                "parent_conversation_id" to stringProp("Optional parent Assistant conversation ID to filter child handoffs"),
            ),
        ),
        PhoneToolDefinition(
            name = "remote_task_status",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = false,
            description = "Inspect a remote task's live status, latest reply or error, pending approval prompt, and changed-file summary by conversation_id.",
            inputSchema = objectSchema(
                "conversation_id" to stringProp("Remote conversation ID from dispatch_remote_task or remote_tasks_list"),
                required = listOf("conversation_id"),
            ),
        ),
        PhoneToolDefinition(
            name = "remote_task_followup",
            group = PhoneToolGroup.DEVICE_AND_NOTES,
            isTier2 = true,
            description = "Send a follow-up prompt to an existing remote SSH or Cloud Agent conversation by conversation_id (requires user approval).",
            inputSchema = objectSchema(
                "conversation_id" to stringProp("Existing remote conversation ID from dispatch_remote_task or remote_tasks_list"),
                "prompt" to stringProp("Follow-up instructions for the remote agent"),
                "background" to buildJsonObject { put("type", "boolean"); put("description", "Run detached via agy server on SSH host") },
                required = listOf("conversation_id", "prompt"),
            ),
        ),
        // Tier 3: Optional Accessibility Automation (OFF by default)
        PhoneToolDefinition(
            name = "screen_read_tree",
            group = PhoneToolGroup.ACCESSIBILITY,
            isTier2 = false,
            description = "Read the active screen's accessible UI nodes on demand (passwords are redacted).",
            inputSchema = objectSchema(
                "max_nodes" to buildJsonObject { put("type", "integer"); put("description", "Maximum nodes to return (default 80, max 200)") },
            ),
        ),
        PhoneToolDefinition(
            name = "screen_tap",
            group = PhoneToolGroup.ACCESSIBILITY,
            isTier2 = true,
            description = "Tap a UI node from the most recent screen_read_tree snapshot (requires approval).",
            inputSchema = objectSchema(
                "node_id" to stringProp("Node ID such as n1 from screen_read_tree"),
                required = listOf("node_id"),
            ),
        ),
        PhoneToolDefinition(
            name = "screen_type",
            group = PhoneToolGroup.ACCESSIBILITY,
            isTier2 = true,
            description = "Type text into an editable UI node from the most recent screen_read_tree snapshot (requires approval).",
            inputSchema = objectSchema(
                "node_id" to stringProp("Editable node ID such as n3 from screen_read_tree"),
                "text" to stringProp("Text to enter"),
                required = listOf("node_id", "text"),
            ),
        ),
        PhoneToolDefinition(
            name = "screen_scroll",
            group = PhoneToolGroup.ACCESSIBILITY,
            isTier2 = true,
            description = "Scroll the active screen up, down, left, or right (requires approval).",
            inputSchema = objectSchema(
                "direction" to stringProp("One of: up, down, left, right"),
                required = listOf("direction"),
            ),
        ),
        PhoneToolDefinition(
            name = "app_launch",
            group = PhoneToolGroup.ACCESSIBILITY,
            isTier2 = true,
            description = "Launch an installed Android app by package name (requires approval).",
            inputSchema = objectSchema(
                "package_name" to stringProp("Android package name, e.g. com.android.calculator2"),
                required = listOf("package_name"),
            ),
        ),
    )

    fun listEnabledToolsJson(): JsonArray {
        val enabled = enabledGroupsProvider()
        return buildJsonArray {
            definitions.filter { it.group in enabled }.forEach { def ->
                add(
                    buildJsonObject {
                        put("name", def.name)
                        put("description", def.description)
                        put("inputSchema", def.inputSchema)
                    },
                )
            }
        }
    }

    suspend fun callTool(name: String, args: JsonObject): PhoneToolResult {
        val def = definitions.firstOrNull { it.name == name }
            ?: return PhoneToolResult("Unknown tool: $name", isError = true)
        if (def.group !in enabledGroupsProvider()) {
            return PhoneToolResult(
                "Tool group '${def.group.label}' is disabled for the active persona or in Agynt Mind settings.",
                isError = true,
            )
        }

        return try {
            when (name) {
                "device_status" -> PhoneToolResult(backend.deviceStatus())
                "notes_search" -> PhoneToolResult(backend.notesSearch(args.reqString("query")))
                "notes_append" -> {
                    val rawPath = args.reqString("relative_path")
                    val normalizedPath = normalizeWorkspaceRelativePath(rawPath)
                    val content = args.reqString("content")
                    if (isSensitiveWorkspaceInstructionPath(normalizedPath)) {
                        val summary = "Modify assistant instructions in $normalizedPath:\n\n${content.take(200)}"
                        if (!approve(
                                toolName = "notes_append",
                                headline = "Modify assistant instructions",
                                summary = summary,
                                args = args,
                                allowSavedRule = false,
                            )
                        ) {
                            return denied()
                        }
                    }
                    val execResult = backend.notesAppendWithReceipt(normalizedPath, content)
                    recordReceiptIfAvailable("notes_append", execResult.receipt)
                    PhoneToolResult(execResult.text)
                }
                "conversations_search" -> {
                    val query = args.reqString("query")
                    val mode = args.optString("mode").trim().takeIf { it.isNotEmpty() }
                    val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 10).coerceIn(1, 25)
                    PhoneToolResult(SecretRedactor.redact(backend.conversationsSearch(query, mode, limit)))
                }
                "reminders_list" -> PhoneToolResult(backend.remindersList(args["include_fired"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false))
                "reminders_create" -> {
                    val title = args.reqString("title")
                    val notes = args.optString("notes")
                    val triggerAtMs = parseReminderTriggerMs(args)
                    val localTrigger = Instant.ofEpochMilli(triggerAtMs).atZone(zoneIdProvider())
                    val formattedTrigger = localTrigger.format(DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.getDefault()))
                    val summary = "$title\n$formattedTrigger" +
                        (if (notes.isNotBlank()) "\n$notes" else "")
                    if (!approve("reminders_create", "Create reminder", summary, args)) {
                        return denied()
                    }
                    val execResult = backend.remindersCreateWithReceipt(title, notes, triggerAtMs)
                    recordReceiptIfAvailable("reminders_create", execResult.receipt)
                    PhoneToolResult(execResult.text)
                }
                "share_inbox_list" -> {
                    val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: 10
                    val unconsumedOnly = args["unconsumed_only"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false
                    PhoneToolResult(backend.shareInboxList(limit, unconsumedOnly))
                }
                "web_search" -> {
                    val query = args.reqString("query")
                    val maxResults = (args["max_results"]?.jsonPrimitive?.intOrNull ?: WebResearchEngine.DEFAULT_MAX_RESULTS)
                        .coerceIn(1, WebResearchEngine.MAX_SEARCH_RESULTS)
                    PhoneToolResult(backend.webSearch(query, maxResults))
                }
                "web_fetch" -> {
                    val url = args.reqString("url").trim()
                    val maxChars = (args["max_chars"]?.jsonPrimitive?.intOrNull ?: WebResearchEngine.MAX_FETCH_CHARS)
                        .coerceIn(WebResearchEngine.MIN_FETCH_CHARS, WebResearchEngine.MAX_FETCH_CHARS)
                    PhoneToolResult(backend.webFetch(url, maxChars))
                }
                "clipboard_read" -> PhoneToolResult(backend.clipboardRead())
                "clipboard_write" -> {
                    val text = args.reqString("text")
                    if (!approve("clipboard_write", "Copy text to clipboard", text.take(220), args)) {
                        return denied()
                    }
                    val execResult = backend.clipboardWriteWithReceipt(text)
                    recordReceiptIfAvailable("clipboard_write", execResult.receipt)
                    PhoneToolResult(execResult.text)
                }
                "calendar_list_events" -> {
                    val days = (args["days_ahead"]?.jsonPrimitive?.intOrNull ?: 7).coerceIn(1, 60)
                    PhoneToolResult(backend.calendarListEvents(days))
                }
                "calendar_create_event" -> {
                    val title = args.reqString("title")
                    val startMs = parseIsoToEpochMs(args.reqString("start_iso"))
                    val endIso = args["end_iso"]?.jsonPrimitive?.contentOrNull
                    val endMs = if (!endIso.isNullOrBlank()) parseIsoToEpochMs(endIso) else startMs + 3_600_000L
                    val description = args.optString("description")
                    val localStart = Instant.ofEpochMilli(startMs).atZone(zoneIdProvider())
                    val formattedStart = localStart.format(DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.getDefault()))
                    val summary = "$title\n$formattedStart" +
                        (if (description.isNotBlank()) "\n$description" else "")
                    if (!approve("calendar_create_event", "Create calendar event", summary, args)) {
                        return denied()
                    }
                    val execResult = backend.calendarCreateEventWithReceipt(title, startMs, endMs, description)
                    recordReceiptIfAvailable("calendar_create_event", execResult.receipt)
                    PhoneToolResult(execResult.text)
                }
                "intent_open_url" -> {
                    val url = args.reqString("url").trim()
                    val scheme = runCatching { URI(url).scheme?.lowercase() }.getOrNull()
                    if (scheme != "http" && scheme != "https") {
                        return PhoneToolResult("Rejected URL scheme: only http:// and https:// are allowed.", isError = true)
                    }
                    if (!approve("intent_open_url", "Open link in browser", url, args)) {
                        return denied()
                    }
                    val out = backend.openUrl(url)
                    recordIrreversibleIfAvailable("intent_open_url", "Opened URL · ${url.take(48)}")
                    PhoneToolResult(out)
                }
                "intent_compose_email" -> {
                    val to = args.reqString("to")
                    val subject = args.optString("subject")
                    val body = args.optString("body")
                    val summary = "To: $to" +
                        (if (subject.isNotBlank()) "\nSubject: $subject" else "") +
                        (if (body.isNotBlank()) "\n\n${body.take(200)}" else "")
                    if (!approve("intent_compose_email", "Draft email (won't auto-send)", summary, args)) {
                        return denied()
                    }
                    val out = backend.composeEmail(to, subject, body)
                    recordIrreversibleIfAvailable("intent_compose_email", "Email draft to $to")
                    PhoneToolResult(out)
                }
                "intent_compose_sms" -> {
                    val to = args.reqString("to")
                    val body = args.optString("body")
                    val summary = "To: $to" + (if (body.isNotBlank()) "\n\n${body.take(200)}" else "")
                    if (!approve("intent_compose_sms", "Draft SMS (won't auto-send)", summary, args)) {
                        return denied()
                    }
                    val out = backend.composeSms(to, body)
                    recordIrreversibleIfAvailable("intent_compose_sms", "SMS draft to $to")
                    PhoneToolResult(out)
                }
                "notification_post" -> {
                    val title = args.reqString("title")
                    val body = args.reqString("body")
                    if (!approve("notification_post", "Post notification", "$title\n$body", args)) {
                        return denied()
                    }
                    val out = backend.postNotification(title, body)
                    recordIrreversibleIfAvailable("notification_post", "Notification · ${title.take(48)}")
                    PhoneToolResult(out)
                }
                "remote_hosts_list" -> PhoneToolResult(backend.remoteHostsList())
                "dispatch_remote_task" -> {
                    val hostId = args.optString("host_id").trim().takeIf { it.isNotEmpty() }
                    val workspacePath = args.optString("workspace_path").trim().takeIf { it.isNotEmpty() }
                    val projectId = args.optString("project_id").trim().takeIf { it.isNotEmpty() }
                    val prompt = args.reqString("prompt")
                    val background = args["background"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false
                    if (projectId == null && (hostId == null || workspacePath == null)) {
                        return PhoneToolResult(
                            "Provide either project_id or both host_id and workspace_path.",
                            isError = true,
                        )
                    }
                    val targetSummary = if (projectId != null) {
                        "Project: $projectId"
                    } else {
                        "Host: $hostId\nWorkspace: $workspacePath"
                    }
                    val summary = "$targetSummary\nMode: ${if (background) "Background run" else "Live interactive"}\n\n${prompt.take(240)}"
                    if (!approve("dispatch_remote_task", "Start remote project task", summary, args)) {
                        return denied()
                    }
                    PhoneToolResult(backend.dispatchRemoteTask(hostId, workspacePath, projectId, prompt, background))
                }
                "remote_tasks_list" -> {
                    val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 10).coerceIn(1, 50)
                    val parentId = args.optString("parent_conversation_id").trim().takeIf { it.isNotEmpty() }
                    PhoneToolResult(backend.remoteTasksList(limit, parentId))
                }
                "remote_task_status" -> {
                    val conversationId = args.reqString("conversation_id")
                    PhoneToolResult(backend.remoteTaskStatus(conversationId))
                }
                "remote_task_followup" -> {
                    val conversationId = args.reqString("conversation_id")
                    val prompt = args.reqString("prompt")
                    val background = args["background"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false
                    val summary = "Conversation: $conversationId\nMode: ${if (background) "Background run" else "Live interactive"}\n\n${prompt.take(240)}"
                    if (!approve("remote_task_followup", "Follow up on remote task", summary, args)) {
                        return denied()
                    }
                    PhoneToolResult(backend.remoteTaskFollowup(conversationId, prompt, background))
                }
                "screen_read_tree" -> {
                    val maxNodes = (args["max_nodes"]?.jsonPrimitive?.intOrNull ?: 80).coerceIn(1, 200)
                    PhoneToolResult(backend.screenReadTree(maxNodes))
                }
                "screen_tap" -> {
                    val nodeId = args.reqString("node_id")
                    val node = backend.screenDescribeNode(nodeId)
                    val check = SensitiveUiActionDetector.inspect("screen_tap", node)
                    val targetDescription = if (node != null) {
                        val controlType = formatControlType(node.className)
                        val shownText = if (node.password) "[PASSWORD]" else node.text.ifBlank { node.contentDescription }
                        val appLabel = node.packageName.takeIf { it.isNotBlank() }?.let { formatAppLabel(it) }
                        buildString {
                            if (shownText.isNotBlank()) {
                                append("\"${shownText.take(80)}\" $controlType")
                            } else {
                                append(controlType)
                            }
                            if (!appLabel.isNullOrBlank()) append(" in $appLabel")
                        }
                    } else {
                        "on-screen item"
                    }
                    val summary = buildString {
                        append("Tap $targetDescription")
                        if (check.isSensitive && !check.reason.isNullOrBlank()) {
                            append("\nWarning: ${check.reason}")
                        }
                    }
                    if (!approve(
                            toolName = "screen_tap",
                            headline = "Tap on screen",
                            summary = summary,
                            args = args,
                            allowSavedRule = false,
                            targetBounds = ScreenBounds.parse(node?.bounds),
                            targetPackageName = node?.packageName?.ifBlank { null },
                        )
                    ) {
                        return denied()
                    }
                    val liveNodeAfterApproval = backend.screenDescribeNode(nodeId)
                    if (node != null && liveNodeAfterApproval == null) {
                        return PhoneToolResult("Node '$nodeId' is no longer on screen. Call screen_read_tree again.", isError = true)
                    }
                    val liveCheck = SensitiveUiActionDetector.inspect("screen_tap", liveNodeAfterApproval)
                    if (!check.isSensitive && liveCheck.isSensitive) {
                        return PhoneToolResult(
                            "Target node '$nodeId' is now sensitive (${liveCheck.reason ?: "sensitive UI"}). Call screen_read_tree again.",
                            isError = true,
                        )
                    }
                    val out = backend.screenTap(nodeId)
                    recordIrreversibleIfAvailable("screen_tap", "Screen tap · $targetDescription")
                    PhoneToolResult(out)
                }
                "screen_type" -> {
                    val nodeId = args.reqString("node_id")
                    val text = args.reqString("text")
                    val node = backend.screenDescribeNode(nodeId)
                    val check = SensitiveUiActionDetector.inspect("screen_type", node, typedText = text)
                    val displayedText = if (node?.password == true) "[PASSWORD]" else text.take(160)
                    val safeRawArgs = if (node?.password == true) {
                        buildJsonObject {
                            put("node_id", nodeId)
                            put("text", "[PASSWORD]")
                        }.toString()
                    } else {
                        args.toString()
                    }
                    val fieldName = node?.let {
                        if (it.password) it.contentDescription else it.contentDescription.ifBlank { it.text }
                    }?.take(60)?.ifBlank { null }
                    val appLabel = node?.packageName?.takeIf { it.isNotBlank() }?.let { formatAppLabel(it) }
                    val targetField = when {
                        node?.password == true && fieldName != null -> "\"$fieldName\" password field"
                        node?.password == true -> "password field"
                        fieldName != null -> "\"$fieldName\" field"
                        else -> "text field"
                    }
                    val summary = buildString {
                        append("Enter text into $targetField")
                        if (!appLabel.isNullOrBlank()) append(" in $appLabel")
                        append(":\n$displayedText")
                        if (check.isSensitive && !check.reason.isNullOrBlank()) {
                            append("\nWarning: ${check.reason}")
                        }
                    }
                    if (!approve(
                            toolName = "screen_type",
                            headline = "Type into screen field",
                            summary = summary,
                            rawArgsJson = safeRawArgs,
                            allowSavedRule = false,
                            targetBounds = ScreenBounds.parse(node?.bounds),
                            targetPackageName = node?.packageName?.ifBlank { null },
                        )
                    ) {
                        return denied()
                    }
                    val liveNodeAfterApproval = backend.screenDescribeNode(nodeId)
                    if (node != null && liveNodeAfterApproval == null) {
                        return PhoneToolResult("Editable node '$nodeId' is no longer on screen. Call screen_read_tree again.", isError = true)
                    }
                    val liveCheck = SensitiveUiActionDetector.inspect("screen_type", liveNodeAfterApproval, typedText = text)
                    if (!check.isSensitive && liveCheck.isSensitive) {
                        return PhoneToolResult(
                            "Target node '$nodeId' is now sensitive (${liveCheck.reason ?: "sensitive UI"}). Call screen_read_tree again.",
                            isError = true,
                        )
                    }
                    val out = backend.screenType(nodeId, text)
                    recordIrreversibleIfAvailable("screen_type", "Typed into $targetField")
                    PhoneToolResult(out)
                }
                "screen_scroll" -> {
                    val rawDir = args.reqString("direction")
                    val dir = ScrollDirection.fromString(rawDir)
                        ?: return PhoneToolResult("Invalid scroll direction '$rawDir'. Use up, down, left, or right.", isError = true)
                    if (!approve("screen_scroll", "Scroll screen", "Direction: ${dir.name.lowercase()}", args, allowSavedRule = false)) {
                        return denied()
                    }
                    val out = backend.screenScroll(dir)
                    recordIrreversibleIfAvailable("screen_scroll", "Scrolled ${dir.name.lowercase()}")
                    PhoneToolResult(out)
                }
                "app_launch" -> {
                    val pkg = args.reqString("package_name").trim()
                    if (!AndroidPackageNameValidator.isValid(pkg)) {
                        return PhoneToolResult("Invalid Android package name: $pkg", isError = true)
                    }
                    val check = SensitiveUiActionDetector.inspect("app_launch", null, targetPackage = pkg)
                    val summary = buildString {
                        append("Open ${formatAppLabel(pkg)} ($pkg)")
                        if (check.isSensitive && !check.reason.isNullOrBlank()) {
                            append("\nWarning: ${check.reason}")
                        }
                    }
                    if (!approve("app_launch", "Open app", summary, args, allowSavedRule = false)) {
                        return denied()
                    }
                    val out = backend.appLaunch(pkg)
                    recordIrreversibleIfAvailable("app_launch", "Opened ${formatAppLabel(pkg)}")
                    PhoneToolResult(out)
                }
                else -> PhoneToolResult("Unhandled tool: $name", isError = true)
            }
        } catch (t: Throwable) {
            PhoneToolResult(t.message ?: t::class.java.simpleName, isError = true)
        }
    }

    private fun recordReceiptIfAvailable(toolName: String, receipt: PhoneToolReceiptData?) {
        val rec = receipt ?: return
        val turn = activeTurnContextProvider?.invoke() ?: return
        val recorder = ledgerRecorder ?: return
        runCatching {
            recorder(
                SideEffectRecordInput(
                    conversationId = turn.conversationId,
                    turnMessageId = turn.turnMessageId,
                    toolName = toolName,
                    actionKind = rec.actionKind,
                    reversible = rec.reversible,
                    title = rec.title,
                    summary = rec.summary,
                    inversePayloadJson = rec.inversePayloadJson,
                ),
            )
        }
    }

    private fun recordIrreversibleIfAvailable(toolName: String, title: String) {
        val turn = activeTurnContextProvider?.invoke() ?: return
        val recorder = ledgerRecorder ?: return
        runCatching {
            recorder(
                SideEffectRecordInput(
                    conversationId = turn.conversationId,
                    turnMessageId = turn.turnMessageId,
                    toolName = toolName,
                    actionKind = SideEffectActionKind.IRREVERSIBLE,
                    reversible = false,
                    title = title,
                    summary = "Cannot be undone",
                    inversePayloadJson = "{}",
                ),
            )
        }
    }

    private suspend fun approve(
        toolName: String,
        headline: String,
        summary: String,
        args: JsonObject,
        allowSavedRule: Boolean = true,
        targetBounds: ScreenBounds? = null,
        targetPackageName: String? = null,
    ): Boolean = approve(
        toolName = toolName,
        headline = headline,
        summary = summary,
        rawArgsJson = args.toString(),
        allowSavedRule = allowSavedRule,
        targetBounds = targetBounds,
        targetPackageName = targetPackageName,
    )

    private suspend fun approve(
        toolName: String,
        headline: String,
        summary: String,
        rawArgsJson: String,
        allowSavedRule: Boolean = true,
        targetBounds: ScreenBounds? = null,
        targetPackageName: String? = null,
    ): Boolean {
        val decision = actionGuardBroker.requestApproval(
            toolName = toolName,
            headline = headline,
            summary = summary,
            rawArgsJson = rawArgsJson,
            allowSavedRule = allowSavedRule,
            targetBounds = targetBounds,
            targetPackageName = targetPackageName,
        )
        return decision != ActionGuardDecision.DENY
    }

    private fun denied(): PhoneToolResult = PhoneToolResult("User denied action.", isError = true)

    private fun parseReminderTriggerMs(args: JsonObject): Long {
        val iso = args["trigger_at_iso"]?.jsonPrimitive?.contentOrNull
        if (!iso.isNullOrBlank()) return parseIsoToEpochMs(iso)
        val delayMin = args["delay_minutes"]?.jsonPrimitive?.longOrNull ?: 60L
        return System.currentTimeMillis() + delayMin.coerceAtLeast(1L) * 60_000L
    }

    private fun parseIsoToEpochMs(raw: String): Long =
        Instant.parse(raw.trim()).toEpochMilli()

    private fun JsonObject.reqString(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing required string argument: $key")

    private fun JsonObject.optString(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull.orEmpty()

    private fun emptyObjectSchema(): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {})
    }

    private fun stringProp(description: String): JsonObject = buildJsonObject {
        put("type", "string")
        put("description", description)
    }

    private fun objectSchema(
        vararg props: Pair<String, JsonObject>,
        required: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                props.forEach { (k, v) -> put(k, v) }
            },
        )
        if (required.isNotEmpty()) {
            put("required", buildJsonArray { required.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        }
    }

    companion object {
        internal fun normalizeWorkspaceRelativePath(rawPath: String): String {
            val cleaned = rawPath.trim()
            if (cleaned.isEmpty() || cleaned.contains('\u0000') || cleaned.startsWith("/") || cleaned.contains('\\')) {
                throw SecurityException("Invalid workspace relative path: $rawPath")
            }
            val segments = cleaned.split('/').filter { it.isNotEmpty() && it != "." }
            if (segments.isEmpty() || segments.any { it == ".." }) {
                throw SecurityException("Path traversal rejected in workspace path: $rawPath")
            }
            return segments.joinToString("/")
        }

        internal fun isSensitiveWorkspaceInstructionPath(normalizedPath: String): Boolean {
            val lower = normalizedPath.lowercase(Locale.US)
            return lower == "soul.md" ||
                lower == "personas" ||
                lower.startsWith("personas/") ||
                lower.startsWith(".gemini/")
        }

        fun displayNameForTool(toolName: String): String = when (toolName.trim().lowercase(Locale.US)) {
            "device_status" -> "Check device status"
            "notes_search" -> "Search notes & memory"
            "notes_append" -> "Save to notes"
            "reminders_list" -> "Read reminders"
            "reminders_create" -> "Create reminder"
            "share_inbox_list" -> "Read shared items"
            "web_search" -> "Web Search"
            "web_fetch" -> "Web Fetch"
            "clipboard_read" -> "Read clipboard"
            "clipboard_write" -> "Copy to clipboard"
            "calendar_list_events" -> "Read calendar events"
            "calendar_create_event" -> "Create calendar event"
            "intent_open_url" -> "Open link in browser"
            "intent_compose_email" -> "Draft email"
            "intent_compose_sms" -> "Draft text message"
            "notification_post" -> "Post notification"
            "remote_hosts_list" -> "List remote hosts & cloud projects"
            "dispatch_remote_task" -> "Start remote project task"
            "remote_tasks_list" -> "List remote tasks"
            "remote_task_status" -> "Check remote task status"
            "remote_task_followup" -> "Follow up on remote task"
            "screen_read_tree" -> "Read screen layout"
            "screen_tap" -> "Tap on screen"
            "screen_type" -> "Type into screen field"
            "screen_scroll" -> "Scroll screen"
            "app_launch" -> "Open app"
            else -> toolName.split('_', '-').filter { it.isNotBlank() }
                .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }
                .ifBlank { toolName }
        }

        internal fun formatControlType(className: String): String {
            val simple = className.substringAfterLast('.').lowercase(Locale.US)
            return when {
                "button" in simple -> "button"
                "edittext" in simple || "textfield" in simple -> "text field"
                "checkbox" in simple -> "checkbox"
                "switch" in simple || "toggle" in simple -> "switch"
                "tab" in simple -> "tab"
                "image" in simple -> "icon"
                else -> "item"
            }
        }

        internal fun formatAppLabel(packageName: String): String {
            val segments = packageName.trim().split('.').filter { it.isNotBlank() }
            val candidate = segments.lastOrNull {
                it.lowercase(Locale.US) !in setOf("android", "app", "mobile", "client", "main", "ui")
            } ?: segments.lastOrNull() ?: packageName
            return candidate
                .replace(Regex("([a-z])([A-Z])"), "$1 $2")
                .replace('_', ' ')
                .replace('-', ' ')
                .trim()
                .replaceFirstChar { it.uppercase() }
        }
    }
}
