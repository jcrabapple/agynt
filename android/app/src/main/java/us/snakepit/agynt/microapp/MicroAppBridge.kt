package us.snakepit.agynt.microapp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.mcp.PhoneToolResult
import java.util.Locale

/**
 * Allowlist of local Android phone tools exposed to offline micro-apps over the
 * structured postWebMessage bridge. High-risk accessibility, app launch, web,
 * intent, and SSH remote dispatch tools are explicitly excluded.
 */
object MicroAppToolAllowlist {
    val ALLOWED_TOOLS: Set<String> = setOf(
        "device_status",
        "notes_search",
        "notes_append",
        "reminders_list",
        "reminders_create",
        "calendar_list_events",
        "clipboard_read",
        "clipboard_write",
    )

    fun isAllowed(toolName: String): Boolean =
        toolName.trim().lowercase(Locale.US) in ALLOWED_TOOLS

    fun categoryLabel(toolName: String): String = when (toolName.trim().lowercase(Locale.US)) {
        "device_status" -> "Device Status"
        "notes_search", "notes_append" -> "Notes"
        "reminders_list", "reminders_create" -> "Reminders"
        "calendar_list_events" -> "Calendar"
        "clipboard_read", "clipboard_write" -> "Clipboard"
        else -> "Phone Tool"
    }

    fun formatActionSummary(appTitle: String, toolName: String, args: JsonObject): String {
        val cleanApp = appTitle.ifBlank { "This micro-app" }
        return when (toolName.trim().lowercase(Locale.US)) {
            "device_status" -> "$cleanApp wants to read device status (battery, network, and local time)."
            "notes_search" -> {
                val query = args["query"]?.jsonPrimitive?.contentOrNull?.take(80).orEmpty()
                if (query.isNotBlank()) {
                    "$cleanApp wants to search your local notes for \"$query\"."
                } else {
                    "$cleanApp wants to search your local notes."
                }
            }
            "notes_append" -> {
                val path = args["relative_path"]?.jsonPrimitive?.contentOrNull?.take(80).orEmpty()
                val preview = args["content"]?.jsonPrimitive?.contentOrNull?.trim()?.take(120).orEmpty()
                buildString {
                    append("$cleanApp wants to append to note ")
                    append(if (path.isNotBlank()) "$path" else "in workspace")
                    if (preview.isNotBlank()) {
                        append(": $preview")
                    } else {
                        append(".")
                    }
                }
            }
            "reminders_list" -> "$cleanApp wants to read your local reminders."
            "reminders_create" -> {
                val title = args["title"]?.jsonPrimitive?.contentOrNull?.take(100).orEmpty()
                val triggerIso = args["trigger_at_iso"]?.jsonPrimitive?.contentOrNull?.take(40).orEmpty()
                val delayMins = args["delay_minutes"]?.jsonPrimitive?.intOrNull
                buildString {
                    append("$cleanApp wants to create a local reminder")
                    if (title.isNotBlank()) {
                        append(": $title")
                    }
                    when {
                        triggerIso.isNotBlank() -> append(" ($triggerIso).")
                        delayMins != null -> append(" (in $delayMins min).")
                        else -> append(".")
                    }
                }
            }
            "calendar_list_events" -> {
                val days = args["days_ahead"]?.jsonPrimitive?.intOrNull ?: 7
                "$cleanApp wants to read your calendar events for the next $days days."
            }
            "clipboard_read" -> "$cleanApp wants to read your device clipboard."
            "clipboard_write" -> {
                val text = args["text"]?.jsonPrimitive?.contentOrNull?.trim()?.take(100).orEmpty()
                if (text.isNotBlank()) {
                    "$cleanApp wants to copy text to your clipboard: \"$text\"."
                } else {
                    "$cleanApp wants to write to your device clipboard."
                }
            }
            else -> "$cleanApp wants to invoke $toolName."
        }
    }

    fun isSensitiveNotesAppend(toolName: String, args: JsonObject): Boolean {
        if (!toolName.equals("notes_append", ignoreCase = true)) return false
        val path = args["relative_path"]?.jsonPrimitive?.contentOrNull
            ?.trim()
            ?.replace('\\', '/')
            ?.trimStart('/')
            .orEmpty()
        return path.equals("SOUL.md", ignoreCase = true) ||
            path.lowercase(Locale.US).startsWith("personas/")
    }
}

/**
 * Handles structured JSON messages arriving over the WebView `WebMessagePort`
 * for a single running micro-app session.
 *
 * Message schema from micro-app:
 * - Storage: `{ "id": "req_1", "type": "storage", "op": "get"|"set"|"remove"|"clear"|"keys", "key": "...", "value": "..." }`
 * - Tool:    `{ "id": "req_2", "type": "tool", "tool": "reminders_create", "args": { ... } }`
 * - Heartbeat: `{ "type": "watchdog_pong", "seq": 42 }`
 */
class MicroAppBridgeController(
    val appId: String,
    val appTitle: String,
    private val microAppStore: MicroAppStore,
    private val actionGuardBroker: ActionGuardBroker,
    private val toolExecutor: suspend (toolName: String, args: JsonObject) -> PhoneToolResult,
    private val onStorageChanged: (Long) -> Unit = {},
    private val onWatchdogPong: (Long) -> Unit = {},
) {
    constructor(
        appId: String,
        appTitle: String,
        microAppStore: MicroAppStore,
        actionGuardBroker: ActionGuardBroker,
        phoneToolRegistry: PhoneToolRegistry,
        onStorageChanged: (Long) -> Unit = {},
        onWatchdogPong: (Long) -> Unit = {},
    ) : this(
        appId = appId,
        appTitle = appTitle,
        microAppStore = microAppStore,
        actionGuardBroker = actionGuardBroker,
        toolExecutor = { toolName, args ->
            phoneToolRegistry.callTool(name = toolName, args = args, preApproved = true)
        },
        onStorageChanged = onStorageChanged,
        onWatchdogPong = onWatchdogPong,
    )

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Processes a single JSON message from the micro-app's `WebMessagePort` and returns
     * a JSON response string (or `null` for one-way messages like `watchdog_pong`).
     */
    suspend fun handleMessage(rawJson: String): String? {
        val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return errorResponse(id = "", error = "Malformed bridge message.")

        val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (type == "watchdog_pong") {
            val seq = obj["seq"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
            onWatchdogPong(seq)
            return null
        }

        val id = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return when (type) {
            "storage" -> handleStorage(id, obj)
            "tool" -> handleToolCall(id, obj)
            else -> errorResponse(id = id, error = "Unsupported bridge message type: $type")
        }
    }

    private fun handleStorage(id: String, obj: JsonObject): String {
        val op = obj["op"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return try {
            when (op) {
                "get" -> {
                    val key = obj["key"]?.jsonPrimitive?.contentOrNull
                        ?: return errorResponse(id, "Missing storage key.")
                    val value = microAppStore.getStorageValue(appId, key)
                    okResponse(
                        id = id,
                        result = if (value != null) JsonPrimitive(value) else JsonNull,
                    )
                }
                "set" -> {
                    val key = obj["key"]?.jsonPrimitive?.contentOrNull
                        ?: return errorResponse(id, "Missing storage key.")
                    val value = obj["value"]?.jsonPrimitive?.contentOrNull
                        ?: return errorResponse(id, "Missing storage value.")
                    val usedBytes = microAppStore.setStorageValue(appId, key, value)
                    onStorageChanged(usedBytes)
                    okResponse(
                        id = id,
                        result = buildJsonObject { put("bytesUsed", usedBytes) },
                    )
                }
                "remove" -> {
                    val key = obj["key"]?.jsonPrimitive?.contentOrNull
                        ?: return errorResponse(id, "Missing storage key.")
                    val usedBytes = microAppStore.removeStorageValue(appId, key)
                    onStorageChanged(usedBytes)
                    okResponse(
                        id = id,
                        result = buildJsonObject { put("bytesUsed", usedBytes) },
                    )
                }
                "clear" -> {
                    val usedBytes = microAppStore.clearStorage(appId)
                    onStorageChanged(usedBytes)
                    okResponse(
                        id = id,
                        result = buildJsonObject { put("bytesUsed", usedBytes) },
                    )
                }
                "keys" -> {
                    val keys = microAppStore.listStorageKeys(appId)
                    okResponse(
                        id = id,
                        result = buildJsonArray {
                            keys.forEach { add(JsonPrimitive(it)) }
                        },
                    )
                }
                else -> errorResponse(id, "Unsupported storage operation: $op")
            }
        } catch (q: MicroAppQuotaExceededException) {
            errorResponse(id, q.message ?: "Storage quota exceeded.")
        } catch (e: Exception) {
            errorResponse(id, e.message ?: "Storage operation failed.")
        }
    }

    private suspend fun handleToolCall(id: String, obj: JsonObject): String {
        val toolName = obj["tool"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (toolName.isEmpty()) {
            return errorResponse(id, "Missing tool name.")
        }
        if (!MicroAppToolAllowlist.isAllowed(toolName)) {
            return errorResponse(id, "Tool '$toolName' is blocked in micro-app sandbox.")
        }
        val args = runCatching { obj["args"]?.jsonObject }.getOrNull() ?: JsonObject(emptyMap())
        val isSensitive = MicroAppToolAllowlist.isSensitiveNotesAppend(toolName, args)
        val category = MicroAppToolAllowlist.categoryLabel(toolName)
        val headline = "Action Guard · $category"
        val summary = MicroAppToolAllowlist.formatActionSummary(appTitle, toolName, args)

        val decision = actionGuardBroker.requestApproval(
            toolName = toolName,
            headline = headline,
            summary = summary,
            rawArgsJson = args.toString(),
            allowSavedRule = !isSensitive,
            isSensitiveOverride = isSensitive,
        )

        if (decision != ActionGuardDecision.ALLOW_ONCE && decision != ActionGuardDecision.ALLOW_ALWAYS) {
            return errorResponse(id, "Tool call '$toolName' was denied by user.")
        }

        val result = runCatching {
            toolExecutor(toolName, args)
        }.getOrElse { err ->
            PhoneToolResult(err.message ?: "Tool execution failed.", isError = true)
        }

        return okResponse(
            id = id,
            result = buildJsonObject {
                put("text", result.text)
                put("isError", result.isError)
            },
        )
    }

    private fun okResponse(id: String, result: JsonElement): String =
        buildJsonObject {
            put("id", id)
            put("ok", true)
            put("result", result)
        }.toString()

    private fun errorResponse(id: String, error: String): String =
        buildJsonObject {
            put("id", id)
            put("ok", false)
            put("error", error)
        }.toString()
}
