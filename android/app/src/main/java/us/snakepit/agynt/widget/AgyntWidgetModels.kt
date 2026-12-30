package us.snakepit.agynt.widget

import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationWidgetRow
import us.snakepit.agynt.data.ConversationWidgetSummary
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.QuotaTier
import kotlin.math.roundToInt

data class QuickAskWidgetState(
    val subtitle: String,
    val unreadInboxCount: Int,
    val runtimeStatusLabel: String,
)

enum class ActiveTaskStatus {
    APPROVAL,
    RUNNING,
    ERROR,
    IDLE,
}

enum class QuotaSyncStatus {
    IDLE,
    SYNCING,
    FAILED,
}

data class ActiveTaskRow(
    val conversationId: String,
    val title: String,
    val subtitle: String,
    val isRemoteOrCloud: Boolean,
    val status: ActiveTaskStatus,
)

data class ActiveTasksWidgetState(
    val rows: List<ActiveTaskRow>,
    val unreadInboxCount: Int,
    val summaryLine: String,
)

data class QuotaGaugeWidgetState(
    val subtitle: String,
    val gemini5hPct: String,
    val gemini5hProgress: Int,
    val gemini5hReset: String,
    val gemini5hTier: QuotaTier,
    val geminiWeeklyPct: String,
    val geminiWeeklyProgress: Int,
    val geminiWeeklyTier: QuotaTier,
    val thirdParty5hPct: String,
    val thirdParty5hProgress: Int,
    val thirdParty5hTier: QuotaTier,
    val hasData: Boolean,
)

object AgyntWidgetModels {

    fun buildQuickAskState(
        unreadInboxCount: Int,
        conversations: List<ConversationRecord>,
        activeLabel: String? = null,
    ): QuickAskWidgetState {
        val waitingApproval = conversations.count { it.status == "awaiting_approval" }
        val running = conversations.count { it.status == "streaming" || it.status == "connecting" }
        return buildQuickAskState(
            unreadInboxCount = unreadInboxCount,
            summary = ConversationWidgetSummary(
                awaitingApprovalCount = waitingApproval,
                runningCount = running,
            ),
            activeLabel = activeLabel,
        )
    }

    fun buildQuickAskState(
        unreadInboxCount: Int,
        summary: ConversationWidgetSummary,
        activeLabel: String? = null,
    ): QuickAskWidgetState {
        val waitingApproval = summary.awaitingApprovalCount
        val activeCount = summary.activeCount
        val statusLabel = when {
            waitingApproval > 0 -> "$waitingApproval awaiting approval"
            activeCount > 0 -> "$activeCount active"
            else -> "Ready on device"
        }
        val subtitle = activeLabel?.takeIf { it.isNotBlank() } ?: when {
            waitingApproval > 0 -> "$waitingApproval awaiting approval"
            activeCount > 0 -> "$activeCount task(s) running"
            unreadInboxCount > 0 -> "$unreadInboxCount unread in Inbox"
            else -> "Private on-device assistant"
        }
        return QuickAskWidgetState(
            subtitle = subtitle,
            unreadInboxCount = unreadInboxCount.coerceAtLeast(0),
            runtimeStatusLabel = statusLabel,
        )
    }

    fun buildActiveTasksState(
        conversations: List<ConversationRecord>,
        unreadInboxCount: Int,
        maxRows: Int = 3,
    ): ActiveTasksWidgetState {
        val sorted = conversations.sortedWith(
            compareByDescending<ConversationRecord> {
                it.status == "awaiting_approval" || it.status == "streaming" || it.status == "connecting"
            }.thenByDescending { it.updatedAt },
        )
        val topRows = sorted.take(maxRows.coerceAtLeast(0)).map { convo ->
            ConversationWidgetRow(
                conversationId = convo.conversationId,
                mode = convo.mode,
                title = convo.title,
                preview = convo.preview,
                status = convo.status,
                updatedAt = convo.updatedAt,
            )
        }
        val summary = ConversationWidgetSummary(
            awaitingApprovalCount = conversations.count { it.status == "awaiting_approval" },
            runningCount = conversations.count { it.status == "streaming" || it.status == "connecting" },
            topRows = topRows,
        )
        return buildActiveTasksState(
            summary = summary,
            unreadInboxCount = unreadInboxCount,
            maxRows = maxRows,
        )
    }

    fun buildActiveTasksState(
        summary: ConversationWidgetSummary,
        unreadInboxCount: Int = 0,
        maxRows: Int = 3,
    ): ActiveTasksWidgetState {
        val rows = summary.topRows.take(maxRows.coerceAtLeast(0)).map { convo ->
            val isRemoteOrCloud = convo.mode != ConversationRecord.MODE_ASSISTANT_LOCAL
            val status = when (convo.status) {
                "awaiting_approval" -> ActiveTaskStatus.APPROVAL
                "streaming", "connecting" -> ActiveTaskStatus.RUNNING
                "error" -> ActiveTaskStatus.ERROR
                else -> ActiveTaskStatus.IDLE
            }
            val modeTag = when (convo.mode) {
                ConversationRecord.MODE_PROJECT_SSH -> "SSH"
                ConversationRecord.MODE_PROJECT_CLOUD -> "Cloud"
                else -> "Local"
            }
            val stateTag = when (status) {
                ActiveTaskStatus.APPROVAL -> "Approval"
                ActiveTaskStatus.RUNNING -> "Running"
                ActiveTaskStatus.ERROR -> "Error"
                ActiveTaskStatus.IDLE -> convo.preview.ifBlank { "Idle" }.take(38)
            }
            ActiveTaskRow(
                conversationId = convo.conversationId,
                title = convo.title.ifBlank { "New Chat" },
                subtitle = "$modeTag · $stateTag",
                isRemoteOrCloud = isRemoteOrCloud,
                status = status,
            )
        }
        val running = summary.runningCount
        val approval = summary.awaitingApprovalCount
        val summaryLine = when {
            approval > 0 -> "$approval awaiting approval"
            running > 0 -> "$running running"
            rows.isEmpty() -> "No recent chats"
            else -> "${rows.size} recent"
        }
        return ActiveTasksWidgetState(
            rows = rows,
            unreadInboxCount = unreadInboxCount.coerceAtLeast(0),
            summaryLine = summaryLine,
        )
    }

    fun buildQuotaGaugeState(
        snapshot: AgyQuotaSnapshot?,
        nowEpochMillis: Long = System.currentTimeMillis(),
        syncStatus: QuotaSyncStatus = QuotaSyncStatus.IDLE,
    ): QuotaGaugeWidgetState {
        val statusSubtitleOverride = when (syncStatus) {
            QuotaSyncStatus.SYNCING -> "Syncing..."
            QuotaSyncStatus.FAILED -> "Sync failed · Tap to retry"
            QuotaSyncStatus.IDLE -> null
        }
        if (snapshot == null) {
            return QuotaGaugeWidgetState(
                subtitle = statusSubtitleOverride ?: "Tap refresh to sync",
                gemini5hPct = "—",
                gemini5hProgress = 0,
                gemini5hReset = "No cached snapshot",
                gemini5hTier = QuotaTier.HEALTHY,
                geminiWeeklyPct = "—",
                geminiWeeklyProgress = 0,
                geminiWeeklyTier = QuotaTier.HEALTHY,
                thirdParty5hPct = "—",
                thirdParty5hProgress = 0,
                thirdParty5hTier = QuotaTier.HEALTHY,
                hasData = false,
            )
        }
        val age = AgyQuotaParser.formatRelativeAge(snapshot.fetchedAtIso, nowEpochMillis) ?: "Cached"
        val g5 = snapshot.geminiFiveHour
        val gw = snapshot.geminiWeekly
        val tp5 = snapshot.thirdPartyFiveHour
        return QuotaGaugeWidgetState(
            subtitle = statusSubtitleOverride ?: "Synced · $age",
            gemini5hPct = g5?.let { AgyQuotaParser.formatPercent(it.remainingPercent) } ?: "—",
            gemini5hProgress = g5?.remainingPercent?.roundToInt()?.coerceIn(0, 100) ?: 0,
            gemini5hReset = g5?.let { AgyQuotaParser.formatFriendlyReset(it.resetTimeIso, nowEpochMillis) } ?: "No 5h window",
            gemini5hTier = g5?.tier ?: QuotaTier.HEALTHY,
            geminiWeeklyPct = gw?.let { AgyQuotaParser.formatPercent(it.remainingPercent) } ?: "—",
            geminiWeeklyProgress = gw?.remainingPercent?.roundToInt()?.coerceIn(0, 100) ?: 0,
            geminiWeeklyTier = gw?.tier ?: QuotaTier.HEALTHY,
            thirdParty5hPct = tp5?.let { AgyQuotaParser.formatPercent(it.remainingPercent) } ?: "—",
            thirdParty5hProgress = tp5?.remainingPercent?.roundToInt()?.coerceIn(0, 100) ?: 0,
            thirdParty5hTier = tp5?.tier ?: QuotaTier.HEALTHY,
            hasData = true,
        )
    }
}
