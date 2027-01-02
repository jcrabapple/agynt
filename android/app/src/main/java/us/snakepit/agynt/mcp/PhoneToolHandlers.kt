package us.snakepit.agynt.mcp

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import us.snakepit.agynt.accessibility.ActiveWindowPackageGuard
import us.snakepit.agynt.accessibility.AndroidPackageNameValidator
import us.snakepit.agynt.accessibility.RelativeBounds
import us.snakepit.agynt.accessibility.ScreenBounds
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.SemanticNodeLocator
import us.snakepit.agynt.accessibility.SensitiveUiActionDetector
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.accessibility.UiRecipeActionType
import us.snakepit.agynt.accessibility.UiRecipeParameterResolver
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
    fun listUiRecipes(): List<UiRecipe> = emptyList()
    fun getUiRecipe(idOrName: String): UiRecipe? = null
    fun getActiveWindowPackage(): String? = null
    fun selfPackageName(): String = ""
    fun screenDescribeSemanticNode(locator: SemanticNodeLocator, requireEditable: Boolean = false): UiNodeSummary? = null
    fun screenTapSemanticNode(locator: SemanticNodeLocator): String =
        throw UnsupportedOperationException("screenTapSemanticNode not implemented")
    fun screenTypeSemanticNode(locator: SemanticNodeLocator, text: String): String =
        throw UnsupportedOperationException("screenTypeSemanticNode not implemented")
    fun webSearch(query: String, maxResults: Int = WebResearchEngine.DEFAULT_MAX_RESULTS): String =
        throw UnsupportedOperationException("webSearch not implemented")
    fun webFetch(url: String, maxChars: Int = WebResearchEngine.MAX_FETCH_CHARS): String =
        throw UnsupportedOperationException("webFetch not implemented")
    fun notificationsRecent(
        appPackage: String? = null,
        sinceMinutes: Int? = null,
        limit: Int = 25,
    ): String = "Notification access is not enabled in Android Settings. Enable Notification access in Mind → Tools and grant Agynt notification access in Android Notification Access Settings."
}

class PhoneToolRegistry(
    private val backend: PhoneToolBackend,
    private val enabledGroupsProvider: () -> Set<PhoneToolGroup>,
    private val actionGuardBroker: ActionGuardBroker,
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val activeTurnContextProvider: (() -> ActiveTurnContext?)? = null,
    private val ledgerRecorder: ((SideEffectRecordInput) -> Unit)? = null,
    private val batchStepDelayMs: Long = 200L,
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
            isTier2 = true,
            description = "Read the current text on the Android clipboard (requires one-time user approval).",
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
        // Tier 1: Opt-in Notification Listener read-only buffer (OFF by default)
        PhoneToolDefinition(
            name = "notifications_recent",
            group = PhoneToolGroup.NOTIFICATIONS,
            isTier2 = false,
            description = "Read recent incoming Android notifications from Agynt's redacted, in-memory buffer (last 24 hours, max 100 items). Sensitive apps (password managers, OTP, banking, excluded apps) are never recorded.",
            inputSchema = objectSchema(
                "app_package" to stringProp("Optional app package name or app name filter (e.g. com.Slack or Slack)"),
                "since_minutes" to buildJsonObject {
                    put("type", "integer")
                    put("description", "Optional time window in minutes (1 to 1440, default 1440)")
                },
                "limit" to buildJsonObject {
                    put("type", "integer")
                    put("description", "Maximum notifications to return (default 25, max 100)")
                },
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
        PhoneToolDefinition(
            name = "ui_recipe_list",
            group = PhoneToolGroup.ACCESSIBILITY,
            isTier2 = false,
            description = "List saved teach-by-demonstration UI recipes, their target apps, parameter slots, and step counts.",
            inputSchema = emptyObjectSchema(),
        ),
        PhoneToolDefinition(
            name = "ui_recipe_run",
            group = PhoneToolGroup.ACCESSIBILITY,
            isTier2 = true,
            description = "Run a saved UI recipe by recipe_id or name with optional parameter values using a single upfront batch approval card; automatically pauses for one-time confirmation on sensitive controls or package drift.",
            inputSchema = objectSchema(
                "recipe_id" to stringProp("Saved recipe ID or exact recipe name from ui_recipe_list"),
                "parameters" to buildJsonObject {
                    put("type", "object")
                    put("description", "Optional key-value map of parameter values for {{param}} slots")
                },
                required = listOf("recipe_id"),
            ),
        ),
        PhoneToolDefinition(
            name = "screen_execute_batch",
            group = PhoneToolGroup.ACCESSIBILITY,
            isTier2 = true,
            description = "Execute an ordered multi-step UI automation plan in a single tool call with one upfront batch approval card for benign steps and automatic pause-and-confirm checkpoints on sensitive controls or package drift.",
            inputSchema = objectSchema(
                "target_package" to stringProp("Optional expected Android package name for the workflow"),
                "steps" to buildJsonObject {
                    put("type", "array")
                    put("description", "Ordered list of step objects: {action: app_launch|screen_tap|screen_type|screen_scroll, package_name?, node_id?, locator?, text?, direction?, label?}")
                },
                required = listOf("steps"),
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

    suspend fun callTool(name: String, args: JsonObject): PhoneToolResult =
        callTool(name = name, args = args, preApproved = false)

    suspend fun callTool(name: String, args: JsonObject, preApproved: Boolean): PhoneToolResult {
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
                        approve(
                            toolName = "notes_append",
                            headline = "Modify assistant instructions",
                            summary = summary,
                            args = args,
                            allowSavedRule = false,
                            preApproved = preApproved,
                        )?.let { return it }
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
                    approve("reminders_create", "Create reminder", summary, args, preApproved = preApproved)?.let { return it }
                    val execResult = backend.remindersCreateWithReceipt(title, notes, triggerAtMs)
                    recordReceiptIfAvailable("reminders_create", execResult.receipt)
                    PhoneToolResult(execResult.text)
                }
                "share_inbox_list" -> {
                    val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: 10
                    val unconsumedOnly = args["unconsumed_only"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false
                    PhoneToolResult(backend.shareInboxList(limit, unconsumedOnly))
                }
                "notifications_recent" -> {
                    val appPackage = args.optString("app_package").trim().takeIf { it.isNotEmpty() }
                    val sinceMinutes = args["since_minutes"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 24 * 60)
                    val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 25).coerceIn(1, 100)
                    PhoneToolResult(SecretRedactor.redact(backend.notificationsRecent(appPackage, sinceMinutes, limit)))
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
                "clipboard_read" -> {
                    approve(
                        toolName = "clipboard_read",
                        headline = "Read clipboard",
                        summary = "Allow assistant to read the current text on your device clipboard.",
                        args = args,
                        allowSavedRule = false,
                        preApproved = preApproved,
                    )?.let { return it }
                    PhoneToolResult(backend.clipboardRead())
                }
                "clipboard_write" -> {
                    val text = args.reqString("text")
                    approve("clipboard_write", "Copy text to clipboard", text.take(220), args, preApproved = preApproved)?.let { return it }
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
                    approve("calendar_create_event", "Create calendar event", summary, args, preApproved = preApproved)?.let { return it }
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
                    approve("intent_open_url", "Open link in browser", url, args, preApproved = preApproved)?.let { return it }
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
                    approve("intent_compose_email", "Draft email (won't auto-send)", summary, args, preApproved = preApproved)?.let { return it }
                    val out = backend.composeEmail(to, subject, body)
                    recordIrreversibleIfAvailable("intent_compose_email", "Email draft to $to")
                    PhoneToolResult(out)
                }
                "intent_compose_sms" -> {
                    val to = args.reqString("to")
                    val body = args.optString("body")
                    val summary = "To: $to" + (if (body.isNotBlank()) "\n\n${body.take(200)}" else "")
                    approve("intent_compose_sms", "Draft SMS (won't auto-send)", summary, args, preApproved = preApproved)?.let { return it }
                    val out = backend.composeSms(to, body)
                    recordIrreversibleIfAvailable("intent_compose_sms", "SMS draft to $to")
                    PhoneToolResult(out)
                }
                "notification_post" -> {
                    val title = args.reqString("title")
                    val body = args.reqString("body")
                    approve("notification_post", "Post notification", "$title\n$body", args, preApproved = preApproved)?.let { return it }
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
                    approve("dispatch_remote_task", "Start remote project task", summary, args, preApproved = preApproved)?.let { return it }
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
                    approve("remote_task_followup", "Follow up on remote task", summary, args, preApproved = preApproved)?.let { return it }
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
                    approve(
                        toolName = "screen_tap",
                        headline = "Tap on screen",
                        summary = summary,
                        args = args,
                        allowSavedRule = false,
                        targetBounds = ScreenBounds.parse(node?.bounds),
                        targetPackageName = node?.packageName?.ifBlank { null },
                        preApproved = preApproved,
                    )?.let { return it }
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
                    approve(
                        toolName = "screen_type",
                        headline = "Type into screen field",
                        summary = summary,
                        rawArgsJson = safeRawArgs,
                        allowSavedRule = false,
                        targetBounds = ScreenBounds.parse(node?.bounds),
                        targetPackageName = node?.packageName?.ifBlank { null },
                        preApproved = preApproved,
                    )?.let { return it }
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
                    approve("screen_scroll", "Scroll screen", "Direction: ${dir.name.lowercase()}", args, allowSavedRule = false, preApproved = preApproved)?.let { return it }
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
                    approve("app_launch", "Open app", summary, args, allowSavedRule = false, preApproved = preApproved)?.let { return it }
                    val out = backend.appLaunch(pkg)
                    recordIrreversibleIfAvailable("app_launch", "Opened ${formatAppLabel(pkg)}")
                    PhoneToolResult(out)
                }
                "ui_recipe_list" -> {
                    val recipes = backend.listUiRecipes()
                    if (recipes.isEmpty()) {
                        PhoneToolResult("No saved UI recipes yet. Record one in Mind → Tools → UI Recipes.")
                    } else {
                        val formatted = recipes.joinToString("\n\n") { recipe ->
                            buildString {
                                appendLine("recipe_id: ${recipe.recipeId}")
                                appendLine("name: ${recipe.name}")
                                if (recipe.targetPackage.isNotBlank()) {
                                    val appLabel = recipe.targetAppLabel.ifBlank { formatAppLabel(recipe.targetPackage) }
                                    appendLine("target_app: $appLabel (${recipe.targetPackage})")
                                }
                                appendLine("steps: ${recipe.steps.size}")
                                if (recipe.parameters.isNotEmpty()) {
                                    val paramNames = recipe.parameters.joinToString(", ") { "{{${it.name}}}" }
                                    appendLine("parameters: $paramNames")
                                }
                            }.trimEnd()
                        }
                        PhoneToolResult(formatted)
                    }
                }
                "ui_recipe_run" -> {
                    val recipeKey = args.reqString("recipe_id").trim()
                    val recipe = backend.getUiRecipe(recipeKey)
                        ?: return PhoneToolResult("Unknown UI recipe: '$recipeKey'. Call ui_recipe_list first.", isError = true)
                    if (recipe.steps.isEmpty()) {
                        return PhoneToolResult("UI recipe '${recipe.name}' has no steps.", isError = true)
                    }
                    val providedParams = parseStringMap(args["parameters"] as? JsonObject)
                    val defaults = recipe.parameters.associate { it.name to it.defaultValue }
                    val plannedSteps = recipe.steps.map { step ->
                        val resolvedText = if (step.action == UiRecipeActionType.TYPE) {
                            UiRecipeParameterResolver.resolveText(step, providedParams, defaults)
                        } else {
                            ""
                        }
                        BatchPlanStep(
                            action = step.action,
                            label = step.label,
                            targetPackage = step.targetPackage.ifBlank { recipe.targetPackage },
                            nodeId = null,
                            locator = step.locator,
                            text = resolvedText,
                            direction = step.scrollDirection,
                            redactedSecret = step.redactedSecret,
                        )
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
                    executeBatchPlan(
                        toolName = "ui_recipe_run",
                        headline = "Run recipe: ${recipe.name}",
                        summary = summary,
                        rawArgsJson = safeRawArgs,
                        initialExpectedPackage = recipe.targetPackage.ifBlank { null },
                        steps = plannedSteps,
                    )
                }
                "screen_execute_batch" -> {
                    val targetPkg = args.optString("target_package").trim().ifBlank { null }
                    if (targetPkg != null && !AndroidPackageNameValidator.isValid(targetPkg)) {
                        return PhoneToolResult("Invalid target_package: $targetPkg", isError = true)
                    }
                    val rawSteps = args["steps"]?.jsonArray
                        ?: return PhoneToolResult("Missing required array argument: steps", isError = true)
                    if (rawSteps.isEmpty()) {
                        return PhoneToolResult("steps array must contain at least one step.", isError = true)
                    }
                    if (rawSteps.size > MAX_BATCH_STEPS) {
                        return PhoneToolResult("Batch exceeds maximum of $MAX_BATCH_STEPS steps.", isError = true)
                    }
                    val plannedSteps = rawSteps.mapIndexed { idx, elem ->
                        parseBatchStep(elem.jsonObject, idx + 1, targetPkg)
                    }
                    val inferredPkg = targetPkg
                        ?: plannedSteps.firstOrNull { it.targetPackage.isNotBlank() }?.targetPackage
                    val appLabel = inferredPkg?.let { formatAppLabel(it) }.orEmpty()
                    val summary = buildString {
                        append("Run ${plannedSteps.size} UI ${if (plannedSteps.size == 1) "step" else "steps"}")
                        if (appLabel.isNotBlank()) append(" in $appLabel")
                    }
                    val safeRawArgs = SecretRedactor.redact(args.toString())
                    executeBatchPlan(
                        toolName = "screen_execute_batch",
                        headline = if (appLabel.isNotBlank()) "Run batch in $appLabel" else "Run UI batch",
                        summary = summary,
                        rawArgsJson = safeRawArgs,
                        initialExpectedPackage = inferredPkg,
                        steps = plannedSteps,
                    )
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

    private data class BatchPlanStep(
        val action: UiRecipeActionType,
        val label: String,
        val targetPackage: String,
        val nodeId: String?,
        val locator: SemanticNodeLocator?,
        val text: String,
        val direction: ScrollDirection?,
        val redactedSecret: Boolean = false,
    )

    private fun parseStringMap(obj: JsonObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        obj.forEach { (k, v) ->
            val str = v.jsonPrimitive.contentOrNull
            if (str != null) {
                out[k] = str
            }
        }
        return out
    }

    private fun parseBatchStep(
        obj: JsonObject,
        stepIndex: Int,
        defaultTargetPackage: String?,
    ): BatchPlanStep {
        val rawAction = obj["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.US)
            ?: throw IllegalArgumentException("Step $stepIndex is missing required 'action'.")
        val action = when (rawAction) {
            "app_launch", "launch" -> UiRecipeActionType.APP_LAUNCH
            "screen_tap", "tap" -> UiRecipeActionType.TAP
            "screen_type", "type" -> UiRecipeActionType.TYPE
            "screen_scroll", "scroll" -> UiRecipeActionType.SCROLL
            else -> throw IllegalArgumentException("Step $stepIndex has unsupported action '$rawAction'.")
        }
        val pkg = obj["package_name"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: defaultTargetPackage.orEmpty()
        val nodeId = obj["node_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val locator = (obj["locator"] as? JsonObject)?.let { parseSemanticLocator(it, pkg) }
        val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val direction = obj["direction"]?.jsonPrimitive?.contentOrNull?.let { raw ->
            ScrollDirection.fromString(raw)
                ?: throw IllegalArgumentException("Step $stepIndex has invalid scroll direction '$raw'.")
        }
        val explicitLabel = obj["label"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        when (action) {
            UiRecipeActionType.APP_LAUNCH -> {
                if (pkg.isBlank() || !AndroidPackageNameValidator.isValid(pkg)) {
                    throw IllegalArgumentException("Step $stepIndex requires a valid package_name.")
                }
            }
            UiRecipeActionType.TAP -> {
                if (nodeId == null && locator == null) {
                    throw IllegalArgumentException("Step $stepIndex (tap) requires either node_id or locator.")
                }
            }
            UiRecipeActionType.TYPE -> {
                if (nodeId == null && locator == null) {
                    throw IllegalArgumentException("Step $stepIndex (type) requires either node_id or locator.")
                }
            }
            UiRecipeActionType.SCROLL -> {
                if (direction == null) {
                    throw IllegalArgumentException("Step $stepIndex (scroll) requires direction.")
                }
            }
        }

        val label = explicitLabel.ifBlank {
            when (action) {
                UiRecipeActionType.APP_LAUNCH -> "\"${formatAppLabel(pkg)}\""
                UiRecipeActionType.TAP -> locator?.text?.takeIf { it.isNotBlank() }?.let { "\"$it\"" }
                    ?: locator?.contentDescription?.takeIf { it.isNotBlank() }?.let { "\"$it\"" }
                    ?: nodeId
                    ?: "on-screen control"
                UiRecipeActionType.TYPE -> locator?.contentDescription?.takeIf { it.isNotBlank() }?.let { "field \"$it\"" }
                    ?: nodeId
                    ?: "text field"
                UiRecipeActionType.SCROLL -> direction?.name?.lowercase().orEmpty()
            }
        }

        return BatchPlanStep(
            action = action,
            label = label,
            targetPackage = pkg,
            nodeId = nodeId,
            locator = locator,
            text = text,
            direction = direction,
        )
    }

    private fun parseSemanticLocator(obj: JsonObject, defaultPkg: String): SemanticNodeLocator {
        val pkg = obj["package_name"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: defaultPkg
        val relObj = obj["relative_bounds"] as? JsonObject
        val relBounds = if (relObj != null) {
            val l = relObj["left"]?.jsonPrimitive?.doubleOrNull?.toFloat()
            val t = relObj["top"]?.jsonPrimitive?.doubleOrNull?.toFloat()
            val r = relObj["right"]?.jsonPrimitive?.doubleOrNull?.toFloat()
            val b = relObj["bottom"]?.jsonPrimitive?.doubleOrNull?.toFloat()
            if (l != null && t != null && r != null && b != null) {
                RelativeBounds(l, t, r, b)
            } else {
                null
            }
        } else {
            null
        }
        return SemanticNodeLocator(
            packageName = pkg,
            viewIdResourceName = obj["view_id_resource_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            contentDescription = obj["content_description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            className = obj["class_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            relativeBounds = relBounds,
            clickable = obj["clickable"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false,
            editable = obj["editable"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false,
            scrollable = obj["scrollable"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false,
            password = obj["password"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false,
        )
    }

    private fun inspectPlannedStepSensitivity(step: BatchPlanStep): us.snakepit.agynt.accessibility.SensitiveActionCheck {
        if (step.redactedSecret || step.locator?.password == true) {
            return us.snakepit.agynt.accessibility.SensitiveActionCheck(true, "Password or secret input field")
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

    private fun formatBatchStepDescription(step: BatchPlanStep): String = when (step.action) {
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
    }

    private suspend fun executeBatchPlan(
        toolName: String,
        headline: String,
        summary: String,
        rawArgsJson: String,
        initialExpectedPackage: String?,
        steps: List<BatchPlanStep>,
    ): PhoneToolResult {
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
            ActionGuardDecision.STAGED -> return staged(toolName, headline)
            ActionGuardDecision.DENY -> return denied()
        }

        val completedResults = mutableListOf<String>()
        var expectedPackage = initialExpectedPackage?.takeIf { it.isNotBlank() }
        val selfPackage = backend.selfPackageName()

        for ((index, step) in steps.withIndex()) {
            val stepNum = index + 1
            if (index > 0 && batchStepDelayMs > 0L) {
                delay(batchStepDelayMs)
            }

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
                        return batchPausedResult(completedResults, stepNum, steps.size, "User denied sensitive app launch ($pkg).")
                    }
                }
                val res = backend.appLaunch(pkg)
                expectedPackage = pkg
                completedResults.add("$stepNum. $res")
                continue
            }

            // Verify foreground package against ActiveWindowPackageGuard before interacting
            val activePkg = backend.getActiveWindowPackage()
            val stepExpectedPkg = step.targetPackage.ifBlank { expectedPackage.orEmpty() }.ifBlank { null }
            if (activePkg != null) {
                val guardError = ActiveWindowPackageGuard.validateTargetPackage(
                    activePackage = activePkg,
                    expectedPackage = stepExpectedPkg,
                    selfPackage = selfPackage,
                )
                if (guardError != null) {
                    if (selfPackage.isNotBlank() && activePkg == selfPackage) {
                        return batchPausedResult(completedResults, stepNum, steps.size, guardError)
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
                            stepNum,
                            steps.size,
                            "Paused due to unexpected foreground app '$activePkg' (expected '${stepExpectedPkg.orEmpty()}').",
                        )
                    }
                    expectedPackage = activePkg
                }
            }

            when (step.action) {
                UiRecipeActionType.TAP -> {
                    val liveNode = resolveLiveNodeForStep(step, requireEditable = false)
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
                            return batchPausedResult(completedResults, stepNum, steps.size, "User denied sensitive tap (${step.label}).")
                        }
                        val rechecked = resolveLiveNodeForStep(step, requireEditable = false)
                        if (liveNode != null && rechecked == null) {
                            return batchPausedResult(
                                completedResults,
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
                    val liveNode = resolveLiveNodeForStep(step, requireEditable = true)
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
                                put("text", if (liveNode?.password == true || step.redactedSecret) "[PASSWORD]" else SecretRedactor.redact(step.text))
                            }.toString(),
                            targetBounds = ScreenBounds.parse(liveNode?.bounds),
                            targetPackageName = liveNode?.packageName?.ifBlank { null } ?: activePkg ?: stepExpectedPkg,
                        )
                        if (!approved) {
                            return batchPausedResult(completedResults, stepNum, steps.size, "User denied sensitive text entry (${step.label}).")
                        }
                        val rechecked = resolveLiveNodeForStep(step, requireEditable = true)
                        if (liveNode != null && rechecked == null) {
                            return batchPausedResult(
                                completedResults,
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
                            return batchPausedResult(completedResults, stepNum, steps.size, "User denied scroll in sensitive app.")
                        }
                    }
                    val res = backend.screenScroll(dir)
                    completedResults.add("$stepNum. $res")
                }

                UiRecipeActionType.APP_LAUNCH -> Unit
            }
        }

        return PhoneToolResult(
            buildString {
                appendLine("Completed ${completedResults.size}/${steps.size} steps:")
                completedResults.forEach { appendLine(it) }
            }.trimEnd(),
        )
    }

    private fun resolveLiveNodeForStep(step: BatchPlanStep, requireEditable: Boolean): UiNodeSummary? =
        when {
            step.nodeId != null -> backend.screenDescribeNode(step.nodeId)
            step.locator != null -> backend.screenDescribeSemanticNode(step.locator, requireEditable = requireEditable)
            else -> null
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
        stoppedAtStep: Int,
        totalSteps: Int,
        reason: String,
    ): PhoneToolResult = PhoneToolResult(
        buildString {
            appendLine("Batch paused at step $stoppedAtStep/$totalSteps: $reason")
            if (completedResults.isNotEmpty()) {
                appendLine("Completed before pause:")
                completedResults.forEach { appendLine(it) }
            }
        }.trimEnd(),
        isError = true,
    )

    private suspend fun approve(
        toolName: String,
        headline: String,
        summary: String,
        args: JsonObject,
        allowSavedRule: Boolean = true,
        targetBounds: ScreenBounds? = null,
        targetPackageName: String? = null,
        preApproved: Boolean = false,
    ): PhoneToolResult? = approve(
        toolName = toolName,
        headline = headline,
        summary = summary,
        rawArgsJson = args.toString(),
        allowSavedRule = allowSavedRule,
        targetBounds = targetBounds,
        targetPackageName = targetPackageName,
        preApproved = preApproved,
    )

    private suspend fun approve(
        toolName: String,
        headline: String,
        summary: String,
        rawArgsJson: String,
        allowSavedRule: Boolean = true,
        targetBounds: ScreenBounds? = null,
        targetPackageName: String? = null,
        preApproved: Boolean = false,
    ): PhoneToolResult? {
        if (preApproved) return null
        val decision = actionGuardBroker.requestApproval(
            toolName = toolName,
            headline = headline,
            summary = summary,
            rawArgsJson = rawArgsJson,
            allowSavedRule = allowSavedRule,
            targetBounds = targetBounds,
            targetPackageName = targetPackageName,
        )
        return when (decision) {
            ActionGuardDecision.ALLOW_ONCE,
            ActionGuardDecision.ALLOW_ALWAYS,
            -> null
            ActionGuardDecision.STAGED -> staged(toolName, headline)
            ActionGuardDecision.DENY -> denied()
        }
    }

    private fun denied(): PhoneToolResult = PhoneToolResult("User denied action.", isError = true)

    private fun staged(toolName: String, headline: String): PhoneToolResult = PhoneToolResult(
        text = "Action staged in Agynt Inbox for user review: $headline ($toolName). Do not retry; include this pending proposal in your summary.",
        isError = false,
    )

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
        private const val MAX_BATCH_STEPS = 30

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
            "ui_recipe_list" -> "List UI recipes"
            "ui_recipe_run" -> "Run UI recipe"
            "screen_execute_batch" -> "Run UI batch"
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
