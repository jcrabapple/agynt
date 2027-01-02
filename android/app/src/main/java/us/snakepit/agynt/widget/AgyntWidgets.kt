package us.snakepit.agynt.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.MainActivity
import us.snakepit.agynt.R
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.ConversationWidgetRow
import us.snakepit.agynt.data.ConversationWidgetSummary
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.QuotaTier
import us.snakepit.agynt.service.goAsyncOn
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object AgyntWidgets {
    const val ACTION_REFRESH_QUOTA = "us.snakepit.agynt.widget.ACTION_REFRESH_QUOTA"

    private val updateLock = Any()

    internal val defaultWidgetScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    internal var widgetScopeOverride: CoroutineScope? = null

    @Volatile
    internal var onRefreshAll: ((Thread) -> Unit)? = null

    internal data class WidgetDataSnapshot(
        val summary: ConversationWidgetSummary,
        val unreadInboxCount: Int,
    ) {
        constructor(
            conversations: List<ConversationRecord>,
            unreadInboxCount: Int,
        ) : this(
            summary = ConversationWidgetSummary(
                awaitingApprovalCount = conversations.count { it.status == "awaiting_approval" },
                runningCount = conversations.count { it.status == "streaming" || it.status == "connecting" },
                topRows = conversations
                    .sortedWith(
                        compareByDescending<ConversationRecord> {
                            it.status == "awaiting_approval" || it.status == "streaming" || it.status == "connecting"
                        }.thenByDescending { it.updatedAt },
                    )
                    .take(3)
                    .map { convo ->
                        ConversationWidgetRow(
                            conversationId = convo.conversationId,
                            mode = convo.mode,
                            title = convo.title,
                            preview = convo.preview,
                            status = convo.status,
                            updatedAt = convo.updatedAt,
                        )
                    },
            ),
            unreadInboxCount = unreadInboxCount,
        )
    }

    private fun loadSnapshot(
        context: Context,
        includeUnread: Boolean = true,
    ): WidgetDataSnapshot {
        val app = context.applicationContext as? AgyntApp
        val summary = app?.let {
            runCatching { it.conversationStore.getWidgetSummary() }
                .getOrDefault(ConversationWidgetSummary.EMPTY)
        } ?: ConversationWidgetSummary.EMPTY
        val unread = if (includeUnread) {
            app?.let { runCatching { it.routineStore.unreadCount() }.getOrDefault(0) } ?: 0
        } else {
            0
        }
        return WidgetDataSnapshot(summary = summary, unreadInboxCount = unread)
    }

    fun refreshAll(context: Context) {
        onRefreshAll?.invoke(Thread.currentThread())
        val appCtx = context.applicationContext
        val manager = AppWidgetManager.getInstance(appCtx)
        val quickAskIds = manager?.getAppWidgetIds(ComponentName(appCtx, QuickAskWidgetProvider::class.java)) ?: IntArray(0)
        val activeTasksIds = manager?.getAppWidgetIds(ComponentName(appCtx, ActiveTasksWidgetProvider::class.java)) ?: IntArray(0)
        val hasQuickAsk = quickAskIds.isNotEmpty()
        val hasActiveTasks = activeTasksIds.isNotEmpty()
        val snapshot = if (hasQuickAsk || hasActiveTasks) {
            loadSnapshot(appCtx, includeUnread = hasQuickAsk)
        } else {
            null
        }
        if (hasQuickAsk) {
            runCatching { renderQuickAsk(appCtx, snapshot) }
        }
        if (hasActiveTasks) {
            runCatching { renderActiveTasks(appCtx, snapshot) }
        }
        runCatching { renderQuotaGauge(appCtx) }
    }

    internal fun renderQuickAsk(context: Context, snapshot: WidgetDataSnapshot? = null) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val ids = manager.getAppWidgetIds(ComponentName(context, QuickAskWidgetProvider::class.java))
        if (ids.isEmpty()) return

        val data = snapshot ?: loadSnapshot(context, includeUnread = true)
        val summary = data.summary
        val unread = data.unreadInboxCount
        val state = AgyntWidgetModels.buildQuickAskState(unread, summary)

        val views = RemoteViews(context.packageName, R.layout.widget_quick_ask)
        views.setTextViewText(R.id.qa_subtitle, state.subtitle)
        views.setImageViewResource(
            R.id.qa_status_dot,
            if (summary.awaitingApprovalCount > 0) {
                R.drawable.widget_dot_amber
            } else if (summary.runningCount > 0) {
                R.drawable.widget_dot_emerald
            } else {
                R.drawable.widget_dot_sky
            },
        )
        if (state.unreadInboxCount > 0) {
            views.setViewVisibility(R.id.qa_inbox_badge, View.VISIBLE)
            views.setTextViewText(
                R.id.qa_inbox_badge,
                if (state.unreadInboxCount > 9) "9+" else state.unreadInboxCount.toString(),
            )
        } else {
            views.setViewVisibility(R.id.qa_inbox_badge, View.GONE)
        }

        views.setOnClickPendingIntent(
            R.id.qa_ask_btn,
            activityPendingIntent(context, 9101, MainActivity.LAUNCH_ACTION_NEW_CHAT),
        )
        views.setOnClickPendingIntent(
            R.id.qa_voice_btn,
            activityPendingIntent(
                context,
                9102,
                MainActivity.LAUNCH_ACTION_AMBIENT_VOICE,
                isolateVoiceSession = true,
            ),
        )
        views.setOnClickPendingIntent(
            R.id.qa_snap_btn,
            activityPendingIntent(context, 9104, MainActivity.LAUNCH_ACTION_SNAP_ASK),
        )
        views.setOnClickPendingIntent(
            R.id.qa_inbox_btn,
            activityPendingIntent(context, 9103, MainActivity.LAUNCH_ACTION_INBOX),
        )
        synchronized(updateLock) {
            manager.updateAppWidget(ids, views)
        }
    }

    internal fun renderActiveTasks(context: Context, snapshot: WidgetDataSnapshot? = null) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val ids = manager.getAppWidgetIds(ComponentName(context, ActiveTasksWidgetProvider::class.java))
        if (ids.isEmpty()) return

        val data = snapshot ?: loadSnapshot(context, includeUnread = false)
        val state = AgyntWidgetModels.buildActiveTasksState(data.summary, data.unreadInboxCount)

        val views = RemoteViews(context.packageName, R.layout.widget_active_tasks)
        views.setTextViewText(R.id.at_summary, state.summaryLine)
        val summaryColorRes = when {
            data.summary.awaitingApprovalCount > 0 -> R.color.widget_amber
            data.summary.runningCount > 0 -> R.color.widget_emerald
            else -> R.color.widget_sky
        }
        views.setTextColor(R.id.at_summary, context.getColor(summaryColorRes))
        val openAppPi = activityPendingIntent(context, 9200, null)
        views.setOnClickPendingIntent(R.id.at_root, openAppPi)
        views.setOnClickPendingIntent(R.id.at_header, openAppPi)
        views.setOnClickPendingIntent(R.id.at_empty, openAppPi)

        val rowIds = listOf(
            Triple(R.id.at_row_1, R.id.at_row_1_title, R.id.at_row_1_sub) to R.id.at_row_1_dot,
            Triple(R.id.at_row_2, R.id.at_row_2_title, R.id.at_row_2_sub) to R.id.at_row_2_dot,
            Triple(R.id.at_row_3, R.id.at_row_3_title, R.id.at_row_3_sub) to R.id.at_row_3_dot,
        )

        if (state.rows.isEmpty()) {
            views.setViewVisibility(R.id.at_empty, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.at_empty, View.GONE)
        }

        rowIds.forEachIndexed { idx, (idsTriple, dotId) ->
            val (rowId, titleId, subId) = idsTriple
            val row = state.rows.getOrNull(idx)
            if (row == null) {
                views.setViewVisibility(rowId, View.GONE)
            } else {
                views.setViewVisibility(rowId, View.VISIBLE)
                views.setTextViewText(titleId, row.title)
                views.setTextViewText(subId, row.subtitle)
                views.setImageViewResource(
                    dotId,
                    when (row.status) {
                        ActiveTaskStatus.APPROVAL -> R.drawable.widget_dot_amber
                        ActiveTaskStatus.RUNNING -> R.drawable.widget_dot_emerald
                        ActiveTaskStatus.ERROR -> R.drawable.widget_dot_crimson
                        ActiveTaskStatus.IDLE -> if (row.isRemoteOrCloud) {
                            R.drawable.widget_dot_sky
                        } else {
                            R.drawable.widget_dot_muted
                        }
                    },
                )
                views.setOnClickPendingIntent(
                    rowId,
                    conversationPendingIntent(context, 9210 + idx, row.conversationId),
                )
            }
        }
        synchronized(updateLock) {
            manager.updateAppWidget(ids, views)
        }
    }

    internal fun renderQuotaGauge(
        context: Context,
        syncStatus: QuotaSyncStatus = QuotaSyncStatus.IDLE,
    ) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val ids = manager.getAppWidgetIds(ComponentName(context, QuotaGaugeWidgetProvider::class.java))
        if (ids.isEmpty()) return

        val app = context.applicationContext as? AgyntApp
        val raw = app?.preferences?.cachedQuotaJson?.value
        val fetchedAt = app?.preferences?.cachedQuotaFetchedAt?.value
        val snapshot = raw?.let { AgyQuotaParser.parse(it, fetchedAt) }
        val state = AgyntWidgetModels.buildQuotaGaugeState(snapshot, syncStatus = syncStatus)

        val views = RemoteViews(context.packageName, R.layout.widget_quota_gauge)
        views.setTextViewText(R.id.qg_subtitle, state.subtitle)
        views.setTextColor(
            R.id.qg_subtitle,
            context.getColor(
                if (syncStatus == QuotaSyncStatus.FAILED) R.color.widget_crimson else R.color.widget_ink_secondary,
            ),
        )
        views.setTextViewText(R.id.qg_gemini_5h_pct, state.gemini5hPct)
        views.setTextViewText(R.id.qg_gemini_5h_reset, state.gemini5hReset)
        views.setProgressBar(R.id.qg_gemini_5h_bar, 100, state.gemini5hProgress, false)
        views.setTextViewText(R.id.qg_gemini_weekly_pct, state.geminiWeeklyPct)
        views.setProgressBar(R.id.qg_gemini_weekly_bar, 100, state.geminiWeeklyProgress, false)
        views.setTextViewText(R.id.qg_3p_5h_pct, state.thirdParty5hPct)
        views.setProgressBar(R.id.qg_3p_5h_bar, 100, state.thirdParty5hProgress, false)

        val g5Color = context.getColor(tierColorRes(state.gemini5hTier))
        val gwColor = context.getColor(tierColorRes(state.geminiWeeklyTier))
        val tp5Color = context.getColor(tierColorRes(state.thirdParty5hTier))

        views.setTextColor(R.id.qg_gemini_5h_pct, g5Color)
        views.setTextColor(
            R.id.qg_gemini_weekly_pct,
            if (state.geminiWeeklyTier == QuotaTier.HEALTHY) context.getColor(R.color.widget_ink_primary) else gwColor,
        )
        views.setTextColor(R.id.qg_3p_5h_pct, tp5Color)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setColorStateList(R.id.qg_gemini_5h_bar, "setProgressTintList", ColorStateList.valueOf(g5Color))
            views.setColorStateList(R.id.qg_gemini_weekly_bar, "setProgressTintList", ColorStateList.valueOf(gwColor))
            views.setColorStateList(R.id.qg_3p_5h_bar, "setProgressTintList", ColorStateList.valueOf(tp5Color))
        }

        val refreshIntent = Intent(context, QuotaRefreshReceiver::class.java).apply {
            action = ACTION_REFRESH_QUOTA
        }
        val refreshPi = PendingIntent.getBroadcast(
            context,
            9301,
            refreshIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        views.setOnClickPendingIntent(R.id.qg_refresh_btn, refreshPi)
        views.setOnClickPendingIntent(
            R.id.qg_open_root,
            activityPendingIntent(context, 9302, null),
        )
        synchronized(updateLock) {
            manager.updateAppWidget(ids, views)
        }
    }

    private fun tierColorRes(tier: QuotaTier): Int = when (tier) {
        QuotaTier.CRITICAL -> R.color.widget_crimson
        QuotaTier.WARNING -> R.color.widget_amber
        QuotaTier.HEALTHY -> R.color.widget_sky
    }

    private fun activityPendingIntent(
        context: Context,
        requestCode: Int,
        launchAction: String?,
        isolateVoiceSession: Boolean = false,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (launchAction != null) {
                putExtra(MainActivity.EXTRA_LAUNCH_ACTION, launchAction)
            }
            if (isolateVoiceSession) {
                putExtra(MainActivity.EXTRA_ISOLATE_VOICE_SESSION, true)
            }
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun conversationPendingIntent(
        context: Context,
        requestCode: Int,
        conversationId: String,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID, conversationId)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

private fun AppWidgetProvider.launchWidgetAsync(
    context: Context,
    block: suspend (Context) -> Unit,
) {
    val appCtx = context.applicationContext ?: context
    val scope = AgyntWidgets.widgetScopeOverride ?: (appCtx as? AgyntApp)?.appScope ?: AgyntWidgets.defaultWidgetScope
    goAsyncOn(scope) {
        block(appCtx)
    }
}

class QuickAskWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        launchWidgetAsync(context) { AgyntWidgets.renderQuickAsk(it) }
    }
}

class ActiveTasksWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        launchWidgetAsync(context) { AgyntWidgets.renderActiveTasks(it) }
    }
}

class QuotaGaugeWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        launchWidgetAsync(context) { AgyntWidgets.renderQuotaGauge(it) }
    }
}

class QuotaRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != AgyntWidgets.ACTION_REFRESH_QUOTA) return
        val appCtx = context.applicationContext ?: context
        val manager = AppWidgetManager.getInstance(appCtx) ?: return
        val ids = manager.getAppWidgetIds(ComponentName(appCtx, QuotaGaugeWidgetProvider::class.java))
        if (ids.isEmpty()) return

        if (!tryAcquireRefreshSlot()) return

        val targetScope = scopeOverride ?: (appCtx as? AgyntApp)?.appScope ?: defaultScope
        targetScope.launch {
            var succeeded = false
            try {
                runCatching { AgyntWidgets.renderQuotaGauge(appCtx, QuotaSyncStatus.SYNCING) }
                val res = quotaRunner(appCtx)
                val nowIso = ConversationStore.nowIso()
                val parsed = if (res != null && res.exitCode == 0) AgyQuotaParser.parse(res.stdout, nowIso) else null
                if (res != null && parsed != null) {
                    (appCtx as? AgyntApp)?.let { app ->
                        app.preferences.saveQuotaSnapshot(res.stdout, nowIso)
                        us.snakepit.agynt.service.QuotaResetScheduler.syncResetAlarm(app, parsed)
                    }
                    succeeded = true
                }
            } catch (_: Throwable) {
                succeeded = false
            } finally {
                refreshInFlight.set(false)
                runCatching {
                    AgyntWidgets.renderQuotaGauge(
                        appCtx,
                        if (succeeded) QuotaSyncStatus.IDLE else QuotaSyncStatus.FAILED,
                    )
                }
            }
        }
    }

    companion object {
        internal const val COOLDOWN_MS = 15_000L

        private val refreshInFlight = AtomicBoolean(false)
        private val lastRefreshStartedAtMs = AtomicLong(Long.MIN_VALUE)
        private val defaultScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        internal var clockMs: () -> Long = { SystemClock.elapsedRealtime() }

        @Volatile
        internal var quotaRunner: (Context) -> ProcessResult? = { ctx ->
            val app = ctx.applicationContext as? AgyntApp
            app?.runtimeManager?.runProotOneShot(
                command = listOf(AgyCliContract.GUEST_AGY_BIN, "usage", "--json"),
                guestCwd = AgyCliContract.GUEST_WORKSPACE,
                timeoutMs = 25_000L,
            )
        }

        @Volatile
        internal var scopeOverride: CoroutineScope? = null

        internal var scope: CoroutineScope
            get() = scopeOverride ?: defaultScope
            set(value) {
                scopeOverride = value
            }

        private fun tryAcquireRefreshSlot(): Boolean {
            if (!refreshInFlight.compareAndSet(false, true)) return false
            val now = clockMs()
            val last = lastRefreshStartedAtMs.get()
            if (last != Long.MIN_VALUE && now - last < COOLDOWN_MS) {
                refreshInFlight.set(false)
                return false
            }
            lastRefreshStartedAtMs.set(now)
            return true
        }

        internal fun resetForTesting() {
            refreshInFlight.set(false)
            lastRefreshStartedAtMs.set(Long.MIN_VALUE)
            clockMs = { SystemClock.elapsedRealtime() }
            quotaRunner = { ctx ->
                val app = ctx.applicationContext as? AgyntApp
                app?.runtimeManager?.runProotOneShot(
                    command = listOf(AgyCliContract.GUEST_AGY_BIN, "usage", "--json"),
                    guestCwd = AgyCliContract.GUEST_WORKSPACE,
                    timeoutMs = 25_000L,
                )
            }
            scopeOverride = null
        }
    }
}
