package us.snakepit.agynt.mcp

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.SemanticNodeLocator
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.data.ChatModeFilter
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.ReminderStore
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.data.ShareInboxRecord
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.data.SideEffectActionKind
import us.snakepit.agynt.data.TurnActionLedgerStore
import us.snakepit.agynt.data.UiRecipeStore
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.service.AgyntNotificationListenerService
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.BufferedNotification
import us.snakepit.agynt.service.ReminderScheduler
import us.snakepit.agynt.service.ShareAttachmentIngestor
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone

class AndroidPhoneToolBackend(
    private val context: Context,
    private val workspaceManager: AssistantWorkspaceManager,
    private val reminderStore: ReminderStore,
    private val shareInboxStore: ShareInboxStore,
    private val remoteHostStore: RemoteHostStore,
    private val onDispatchRemoteTask: (hostId: String?, workspacePath: String?, projectId: String?, prompt: String, background: Boolean) -> String,
    private val onRemoteTasksList: (limit: Int, parentConversationId: String?) -> String = { _, _ -> "No remote tasks." },
    private val onRemoteTaskStatus: (conversationId: String) -> String = { id -> "Unknown remote task: $id" },
    private val onRemoteTaskFollowup: (conversationId: String, prompt: String, background: Boolean) -> String = { _, _, _ ->
        throw IllegalStateException("Agynt UI is not ready to send remote follow-ups.")
    },
    private val conversationStore: ConversationStore? = null,
    private val webResearchEngine: WebResearchEngine = WebResearchEngine(),
    private val uiRecipeStore: UiRecipeStore? = null,
) : PhoneToolBackend {
    constructor(
        context: Context,
        workspaceManager: AssistantWorkspaceManager,
        reminderStore: ReminderStore,
        shareInboxStore: ShareInboxStore,
        remoteHostStore: RemoteHostStore,
        onDispatchRemoteTask: (hostId: String, workspacePath: String, prompt: String, background: Boolean) -> String,
    ) : this(
        context = context,
        workspaceManager = workspaceManager,
        reminderStore = reminderStore,
        shareInboxStore = shareInboxStore,
        remoteHostStore = remoteHostStore,
        onDispatchRemoteTask = { hostId, workspacePath, _, prompt, background ->
            onDispatchRemoteTask(
                hostId ?: throw IllegalArgumentException("Missing host_id"),
                workspacePath ?: "~",
                prompt,
                background,
            )
        },
    )

    override fun deviceStatus(): String {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val network = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "connected"
        }

        val now = ZonedDateTime.now()
        return buildString {
            appendLine("battery_percent: $pct%")
            appendLine("charging: $charging")
            appendLine("network: $network")
            appendLine("local_time: $now")
            appendLine("timezone: ${TimeZone.getDefault().id}")
        }.trim()
    }

    override fun notesSearch(query: String): String {
        val hits = workspaceManager.search(query)
        if (hits.isEmpty()) return "No matches for '$query'."
        return hits.joinToString("\n") { "${it.relativePath}:${it.lineNumber}: ${it.snippet}" }
    }

    override fun notesAppend(relativePath: String, content: String): String =
        notesAppendWithReceipt(relativePath, content).text

    override fun notesAppendWithReceipt(relativePath: String, content: String): PhoneToolExecutionResult {
        val targetFile = runCatching { workspaceManager.resolveSafeWorkspaceFile(relativePath) }.getOrNull()
        val existedBefore = targetFile?.isFile == true
        val existing = if (existedBefore) runCatching { workspaceManager.readFile(relativePath) }.getOrDefault("") else ""
        val updated = if (existing.isEmpty()) {
            content.trimEnd() + "\n"
        } else {
            existing.trimEnd() + "\n\n" + content.trimEnd() + "\n"
        }
        workspaceManager.writeFile(relativePath, updated)
        val postSha = TurnActionLedgerStore.sha256Hex(updated)
        val payload = buildJsonObject {
            put("relativePath", relativePath)
            put("existedBefore", existedBefore)
            put("postSha256", postSha)
            if (existedBefore && existing.length <= 65_536) {
                put("priorContent", existing)
            }
        }.toString()
        val receipt = PhoneToolReceiptData(
            actionKind = SideEffectActionKind.NOTES_APPEND,
            title = relativePath,
            summary = if (existedBefore) "Restore prior version" else "Delete created file",
            inversePayloadJson = payload,
            reversible = true,
        )
        return PhoneToolExecutionResult(
            text = "Appended to $relativePath.",
            receipt = receipt,
        )
    }

    override fun conversationsSearch(query: String, mode: String?, limit: Int): String {
        val store = conversationStore ?: return "Conversation search is unavailable."
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return "Query cannot be empty."
        val clampedLimit = limit.coerceIn(1, 25)
        val normalizedMode = mode?.trim()?.lowercase(java.util.Locale.US)?.takeIf { it.isNotEmpty() }
        val modeFilter = when (normalizedMode) {
            null, "all" -> ChatModeFilter.ALL
            "local", "assistant", ConversationRecord.MODE_ASSISTANT_LOCAL -> ChatModeFilter.ASSISTANT
            "projects", "ssh", "cloud", ConversationRecord.MODE_PROJECT_SSH, ConversationRecord.MODE_PROJECT_CLOUD -> ChatModeFilter.PROJECTS
            "routine", "routines" -> ChatModeFilter.ALL
            else -> return "Unsupported mode filter '$mode'. Use all, local, ssh, cloud, projects, or routine."
        }
        val rawHits = store.searchConversations(cleanQuery, modeFilter)
        val filteredHits = when (normalizedMode) {
            "ssh", ConversationRecord.MODE_PROJECT_SSH -> rawHits.filter {
                it.conversation.mode == ConversationRecord.MODE_PROJECT_SSH &&
                    !it.conversation.conversationId.startsWith("rconv_")
            }
            "cloud", ConversationRecord.MODE_PROJECT_CLOUD -> rawHits.filter {
                it.conversation.mode == ConversationRecord.MODE_PROJECT_CLOUD
            }
            "routine", "routines" -> rawHits.filter {
                it.conversation.conversationId.startsWith("rconv_")
            }
            else -> rawHits
        }.take(clampedLimit)

        if (filteredHits.isEmpty()) {
            val scopeHint = normalizedMode?.let { " in mode '$it'" }.orEmpty()
            return "No matching conversations for '$cleanQuery'$scopeHint."
        }

        return filteredHits.joinToString("\n") { hit ->
            val conv = hit.conversation
            val modeLabel = when {
                conv.conversationId.startsWith("rconv_") -> "Routine"
                conv.mode == ConversationRecord.MODE_PROJECT_SSH -> "SSH"
                conv.mode == ConversationRecord.MODE_PROJECT_CLOUD -> "Cloud"
                else -> "Local"
            }
            val dateStr = conv.updatedAt.take(10).ifBlank { "unknown-date" }
            val safeTitle = SecretRedactor.redact(conv.title.ifBlank { "Untitled" })
                .replace('\n', ' ')
                .trim()
            val safeSnippet = SecretRedactor.redact(hit.snippet)
                .replace('\n', ' ')
                .trim()
            "- [$modeLabel · $dateStr] $safeTitle (${conv.conversationId}): $safeSnippet"
        }
    }

    override fun remindersList(includeFired: Boolean): String {
        val list = reminderStore.listReminders(includeFired)
        if (list.isEmpty()) return "No reminders."
        return list.joinToString("\n") { rem ->
            val whenIso = Instant.ofEpochMilli(rem.triggerAtMs).toString()
            "- [${if (rem.fired) "fired" else "pending"}] ${rem.title} @ $whenIso (${rem.reminderId})" +
                if (rem.notes.isNotBlank()) " — ${rem.notes}" else ""
        }
    }

    override fun remindersCreate(title: String, notes: String, triggerAtMs: Long): String =
        remindersCreateWithReceipt(title, notes, triggerAtMs).text

    override fun remindersCreateWithReceipt(
        title: String,
        notes: String,
        triggerAtMs: Long,
    ): PhoneToolExecutionResult {
        val rec = reminderStore.createReminder(title, notes, triggerAtMs)
        val outcome = ReminderScheduler.scheduleReminderWithOutcome(context, rec)
        val notifOk = AgyntNotifications.hasNotificationPermission(context)
        val warnings = mutableListOf<String>()
        if (!outcome.scheduled) {
            warnings.add("alarm scheduling unavailable")
        } else if (!outcome.exact) {
            warnings.add("timing may be approximate because exact alarm permission is not granted")
        }
        if (!notifOk) {
            warnings.add("POST_NOTIFICATIONS permission is disabled — ask the user to enable notifications in Mind → Appearance & Behavior so they see this reminder")
        }
        val suffix = if (warnings.isEmpty()) "." else " (warning: ${warnings.joinToString("; ")})."
        val formattedTime = Instant.ofEpochMilli(triggerAtMs)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("EEE h:mm a", Locale.getDefault()))
        val payload = buildJsonObject {
            put("reminderId", rec.reminderId)
            put("title", rec.title)
            put("triggerAtMs", rec.triggerAtMs)
        }.toString()
        val receipt = PhoneToolReceiptData(
            actionKind = SideEffectActionKind.REMINDER_CREATE,
            title = "${rec.title} · $formattedTime",
            summary = "Cancel reminder",
            inversePayloadJson = payload,
            reversible = true,
        )
        return PhoneToolExecutionResult(
            text = "Created reminder '${rec.title}' (${rec.reminderId}) for ${Instant.ofEpochMilli(triggerAtMs)}$suffix",
            receipt = receipt,
        )
    }

    override fun shareInboxList(limit: Int): String =
        shareInboxList(limit, unconsumedOnly = false)

    override fun shareInboxList(limit: Int, unconsumedOnly: Boolean): String =
        formatShareInboxRecords(shareInboxStore.listRecent(limit, unconsumedOnly))

    override fun clipboardRead(): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return "Clipboard unavailable."
        val clip = cm.primaryClip ?: return "(clipboard empty)"
        if (clip.itemCount == 0) return "(clipboard empty)"
        return clip.getItemAt(0).coerceToText(context)?.toString().orEmpty().ifEmpty { "(clipboard empty)" }
    }

    override fun clipboardWrite(text: String): String =
        clipboardWriteWithReceipt(text).text

    override fun clipboardWriteWithReceipt(text: String): PhoneToolExecutionResult {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return PhoneToolExecutionResult("Clipboard unavailable.")
        val priorClip = cm.primaryClip
        val priorText = if (priorClip != null && priorClip.itemCount > 0) {
            priorClip.getItemAt(0).coerceToText(context)?.toString()
        } else {
            null
        }
        val hadPriorClip = priorText != null
        cm.setPrimaryClip(ClipData.newPlainText("Agynt", text))
        val payload = buildJsonObject {
            put("writtenText", text)
            put("hadPriorClip", hadPriorClip)
            if (priorText != null) {
                put("priorText", priorText)
            }
        }.toString()
        val preview = text.trim().replace("\n", " ").take(36)
        val receipt = PhoneToolReceiptData(
            actionKind = SideEffectActionKind.CLIPBOARD_WRITE,
            title = if (preview.isNotBlank()) "Clipboard · $preview" else "Clipboard",
            summary = if (hadPriorClip) "Restore prior clipboard" else "Clear clipboard",
            inversePayloadJson = payload,
            reversible = true,
        )
        return PhoneToolExecutionResult(
            text = "Copied ${text.length} character(s) to clipboard.",
            receipt = receipt,
        )
    }

    override fun calendarListEvents(daysAhead: Int): String {
        if (!hasPermission(Manifest.permission.READ_CALENDAR)) {
            throw SecurityException("READ_CALENDAR permission not granted.")
        }
        val start = System.currentTimeMillis()
        val end = start + daysAhead * 86_400_000L
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(start.toString())
            .appendPath(end.toString())
            .build()
        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION,
        )
        val lines = mutableListOf<String>()
        context.contentResolver.query(uri, projection, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext() && lines.size < 40) {
                val title = c.getString(0) ?: "(untitled)"
                val begin = Instant.ofEpochMilli(c.getLong(1))
                val loc = c.getString(3).orEmpty()
                lines.add("- $begin: $title" + if (loc.isNotBlank()) " @ $loc" else "")
            }
        }
        return if (lines.isEmpty()) "No events in the next $daysAhead day(s)." else lines.joinToString("\n")
    }

    override fun calendarCreateEvent(
        title: String,
        startMs: Long,
        endMs: Long,
        description: String,
    ): String = calendarCreateEventWithReceipt(title, startMs, endMs, description).text

    override fun calendarCreateEventWithReceipt(
        title: String,
        startMs: Long,
        endMs: Long,
        description: String,
    ): PhoneToolExecutionResult {
        if (!hasPermission(Manifest.permission.WRITE_CALENDAR)) {
            throw SecurityException("WRITE_CALENDAR permission not granted.")
        }
        val calId = findPrimaryCalendarId()
            ?: throw IllegalStateException("No writable calendar found on device.")
        val effectiveEndMs = endMs.coerceAtLeast(startMs + 60_000L)
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DESCRIPTION, description)
            put(CalendarContract.Events.DTSTART, startMs)
            put(CalendarContract.Events.DTEND, effectiveEndMs)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        }
        val inserted = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            ?: throw IllegalStateException("Failed to insert calendar event.")
        val eventId = inserted.lastPathSegment
        val formattedTime = Instant.ofEpochMilli(startMs)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("EEE h:mm a", Locale.getDefault()))
        val fingerprint = TurnActionLedgerStore.sha256Hex("$title|$startMs|$effectiveEndMs|$description")
        val payload = buildJsonObject {
            if (eventId != null) put("eventId", eventId)
            put("title", title)
            put("startMs", startMs)
            put("endMs", effectiveEndMs)
            put("description", description)
            put("fingerprint", fingerprint)
        }.toString()
        val receipt = if (!eventId.isNullOrBlank()) {
            PhoneToolReceiptData(
                actionKind = SideEffectActionKind.CALENDAR_CREATE_EVENT,
                title = "$title · $formattedTime",
                summary = "Delete event",
                inversePayloadJson = payload,
                reversible = true,
            )
        } else {
            null
        }
        return PhoneToolExecutionResult(
            text = "Created calendar event '$title' (${inserted.lastPathSegment}).",
            receipt = receipt,
        )
    }

    override fun openUrl(url: String): String {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return "Opened $url"
    }

    override fun webSearch(query: String, maxResults: Int): String =
        webResearchEngine.webSearch(query = query, maxResults = maxResults)

    override fun webFetch(url: String, maxChars: Int): String =
        webResearchEngine.webFetch(url = url, maxChars = maxChars)

    override fun composeEmail(to: String, subject: String, body: String): String {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "Opened email composer draft to $to."
    }

    override fun composeSms(to: String, body: String): String {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("smsto:${Uri.encode(to)}")
            putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "Opened SMS composer draft to $to."
    }

    override fun postNotification(title: String, body: String): String {
        if (!AgyntNotifications.hasNotificationPermission(context)) {
            return "Notification not shown: POST_NOTIFICATIONS permission is disabled. Ask the user to enable notifications in Mind → Appearance & Behavior."
        }
        val id = 70_000 + ((title.hashCode() and 0x7fffffff) % 10_000)
        val posted = AgyntNotifications.safeNotify(
            context = context,
            id = id,
            notification = AgyntNotifications.buildAgentNotification(context, title, body),
        )
        return if (posted) {
            "Posted notification '$title'."
        } else {
            "Failed to post notification '$title'."
        }
    }

    override fun remoteHostsList(): String {
        val hosts = remoteHostStore.listHosts()
        val allProjects = remoteHostStore.listProjects()
        val projectsByHost = allProjects
            .mapNotNull { project -> project.hostId?.let { hostId -> hostId to project } }
            .groupBy({ it.first }, { it.second })
        val cloudProjects = allProjects.filter {
            it.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT && it.hostId == null
        }
        if (hosts.isEmpty() && cloudProjects.isEmpty()) {
            return "No remote SSH hosts or Cloud Agent projects configured yet. The user can add one in the Projects tab."
        }
        val sections = mutableListOf<String>()
        hosts.forEach { h ->
            val projects = projectsByHost[h.hostId].orEmpty()
            sections.add(
                buildString {
                    appendLine("host_id: ${h.hostId}")
                    appendLine("label: ${h.label}")
                    appendLine("target: ${h.username}@${h.hostname}:${h.port}")
                    appendLine("default_workspace: ${h.defaultWorkspace}")
                    h.agyVersion?.let { appendLine("agy_version: $it") }
                    if (projects.isNotEmpty()) {
                        appendLine("pinned_projects: " + projects.joinToString(", ") { "${it.label} (${it.workspacePath})" })
                    }
                }.trimEnd(),
            )
        }
        cloudProjects.forEach { p ->
            sections.add(
                buildString {
                    appendLine("target_type: ${PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT}")
                    appendLine("project_id: ${p.projectId}")
                    appendLine("label: ${p.label}")
                    appendLine("workspace_path: ${p.workspacePath.ifBlank { "default" }}")
                }.trimEnd(),
            )
        }
        return sections.joinToString("\n\n")
    }

    override fun dispatchRemoteTask(
        hostId: String?,
        workspacePath: String?,
        projectId: String?,
        prompt: String,
        background: Boolean,
    ): String {
        val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanProjectId != null) {
            val project = remoteHostStore.getProject(cleanProjectId)
                ?: throw IllegalArgumentException("Unknown project_id: $cleanProjectId")
            if (project.targetType == PinnedProjectRecord.TARGET_REMOTE_SSH) {
                val resolvedHostId = project.hostId
                    ?: throw IllegalArgumentException("Pinned SSH project '$cleanProjectId' is missing host_id.")
                remoteHostStore.getHost(resolvedHostId)
                    ?: throw IllegalArgumentException("Unknown remote host_id: $resolvedHostId")
                return onDispatchRemoteTask(
                    resolvedHostId,
                    workspacePath?.trim()?.takeIf { it.isNotEmpty() } ?: project.workspacePath,
                    cleanProjectId,
                    prompt,
                    background,
                )
            }
            return onDispatchRemoteTask(
                null,
                project.workspacePath.ifBlank { "default" },
                cleanProjectId,
                prompt,
                background,
            )
        }
        val cleanHostId = hostId?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("Provide either project_id or host_id with workspace_path.")
        val cleanWorkspace = workspacePath?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("Missing required workspace_path for SSH host_id: $cleanHostId")
        remoteHostStore.getHost(cleanHostId)
            ?: throw IllegalArgumentException("Unknown remote host_id: $cleanHostId")
        return onDispatchRemoteTask(cleanHostId, cleanWorkspace, null, prompt, background)
    }

    override fun remoteTasksList(limit: Int, parentConversationId: String?): String =
        onRemoteTasksList(limit, parentConversationId)

    override fun remoteTaskStatus(conversationId: String): String =
        onRemoteTaskStatus(conversationId)

    override fun remoteTaskFollowup(conversationId: String, prompt: String, background: Boolean): String =
        onRemoteTaskFollowup(conversationId, prompt, background)

    override fun screenReadTree(maxNodes: Int): String =
        requireAccessibilityService().readScreenTree(maxNodes).formattedTree

    override fun screenDescribeNode(nodeId: String): UiNodeSummary? =
        AgyntAccessibilityService.instance?.describeNode(nodeId)

    override fun screenTap(nodeId: String): String =
        requireAccessibilityService().tapNode(nodeId)

    override fun screenType(nodeId: String, text: String): String =
        requireAccessibilityService().typeIntoNode(nodeId, text)

    override fun screenScroll(direction: ScrollDirection): String =
        requireAccessibilityService().scroll(direction)

    override fun appLaunch(packageName: String): String {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: throw IllegalStateException("App '$packageName' is not installed or has no launch activity.")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return "Launched $packageName."
    }

    override fun listUiRecipes(): List<UiRecipe> = uiRecipeStore?.listRecipes().orEmpty()

    override fun getUiRecipe(idOrName: String): UiRecipe? = uiRecipeStore?.findRecipeByIdOrName(idOrName)

    override fun getActiveWindowPackage(): String? = AgyntAccessibilityService.instance?.getActiveWindowPackage()

    override fun selfPackageName(): String = context.packageName

    override fun screenDescribeSemanticNode(
        locator: SemanticNodeLocator,
        requireEditable: Boolean,
    ): UiNodeSummary? = AgyntAccessibilityService.instance?.describeNodeByLocator(locator, requireEditable)

    override fun screenTapSemanticNode(locator: SemanticNodeLocator): String =
        requireAccessibilityService().tapNodeByLocator(locator)

    override fun screenTypeSemanticNode(locator: SemanticNodeLocator, text: String): String =
        requireAccessibilityService().typeIntoNodeByLocator(locator, text)

    override fun notificationsRecent(
        appPackage: String?,
        sinceMinutes: Int?,
        limit: Int,
    ): String {
        if (!AgyntNotificationListenerService.isEnabledInSettings(context)) {
            return "Notification access is not enabled in Android Settings. Enable Notification access in Mind → Tools and grant Agynt notification access in Android Notification Access Settings."
        }
        val items = AgyntNotificationListenerService.buffer.recent(
            packageFilter = appPackage,
            sinceMinutes = sinceMinutes,
            limit = limit,
        )
        return formatRecentNotifications(items, appPackage = appPackage, sinceMinutes = sinceMinutes)
    }

    private fun requireAccessibilityService(): AgyntAccessibilityService =
        AgyntAccessibilityService.instance
            ?: throw IllegalStateException(
                "Agynt Accessibility Service is not enabled. Turn on Screen Automation (Tier 3) in Mind → Phone Tools (MCP) and enable Agynt in Android Accessibility Settings.",
            )

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun findPrimaryCalendarId(): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        )
        var fallback: Long? = null
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val primary = c.getInt(1) != 0
                val access = c.getInt(2)
                if (access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) {
                    if (primary) return id
                    if (fallback == null) fallback = id
                }
            }
        }
        return fallback
    }

    companion object {
        fun formatRecentNotifications(
            items: List<BufferedNotification>,
            appPackage: String? = null,
            sinceMinutes: Int? = null,
            zoneId: ZoneId = ZoneId.systemDefault(),
        ): String {
            if (items.isEmpty()) {
                val scopeParts = buildList {
                    if (!appPackage.isNullOrBlank()) add("for '$appPackage'")
                    if (sinceMinutes != null) add("in the last ${sinceMinutes}m")
                }
                val suffix = if (scopeParts.isEmpty()) "" else " " + scopeParts.joinToString(" ")
                return "No recent notifications$suffix in the in-memory buffer."
            }
            val fmt = DateTimeFormatter.ofPattern("MMM d HH:mm", Locale.US)
            return items.joinToString("\n\n") { item ->
                val ts = runCatching {
                    Instant.ofEpochMilli(item.postedAtMs).atZone(zoneId).format(fmt)
                }.getOrElse { item.postedAtMs.toString() }
                buildString {
                    append("[$ts] ${item.appLabel} (${item.packageName})")
                    if (item.title.isNotBlank()) {
                        append("\nTitle: ${item.title}")
                    }
                    if (item.text.isNotBlank()) {
                        append("\nText: ${item.text}")
                    }
                    if (item.subText.isNotBlank()) {
                        append("\nSubtext: ${item.subText}")
                    }
                }
            }
        }

        fun formatShareInboxRecords(items: List<ShareInboxRecord>): String {
            if (items.isEmpty()) return "Share inbox is empty."
            return items.joinToString("\n\n") { s ->
                buildString {
                    append("[${s.shareId}] ")
                    if (!s.subject.isNullOrBlank()) append("${s.subject} — ")
                    val text = s.textContent.take(300)
                    if (text.isNotBlank()) {
                        append(text)
                    } else if (s.attachments.isNotEmpty()) {
                        append("${s.attachments.size} attachment(s)")
                    }
                    s.attachments.forEach { att ->
                        append(
                            "\nfile: ${att.guestPath} (${att.displayName}, ${att.mimeType}, ${ShareAttachmentIngestor.formatFileSize(att.sizeBytes)})",
                        )
                    }
                    if (!s.savedNotePath.isNullOrBlank()) append("\nsaved: ${s.savedNotePath}")
                }.trimEnd()
            }
        }
    }
}
