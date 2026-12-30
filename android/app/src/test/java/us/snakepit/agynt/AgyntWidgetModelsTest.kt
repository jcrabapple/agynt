package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationWidgetRow
import us.snakepit.agynt.data.ConversationWidgetSummary
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.QuotaBucketSnapshot
import us.snakepit.agynt.runtime.QuotaTier
import us.snakepit.agynt.widget.ActiveTaskStatus
import us.snakepit.agynt.widget.AgyntWidgetModels
import us.snakepit.agynt.widget.QuotaSyncStatus

class AgyntWidgetModelsTest {

    @Test
    fun buildsQuickAskActiveTasksAndQuotaGaugeStates() {
        val convos = listOf(
            ConversationRecord(
                conversationId = "c1",
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/root/agynt",
                title = "Local Chat",
                preview = "Hi",
                status = "idle",
                updatedAt = "2026-12-29T10:00:00Z",
                createdAt = "2026-12-29T09:00:00Z",
            ),
            ConversationRecord(
                conversationId = "c2",
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = "h1",
                workspacePath = "/home/dev/projects/agynt",
                title = "Workstation",
                preview = "Running tests",
                status = "streaming",
                updatedAt = "2026-12-29T11:00:00Z",
                createdAt = "2026-12-29T10:00:00Z",
            ),
            ConversationRecord(
                conversationId = "c3",
                mode = ConversationRecord.MODE_PROJECT_CLOUD,
                workspacePath = "demo-app",
                title = "demo-app",
                preview = "Waiting",
                status = "awaiting_approval",
                updatedAt = "2026-12-29T09:30:00Z",
                createdAt = "2026-12-29T09:00:00Z",
            ),
            ConversationRecord(
                conversationId = "c4",
                mode = ConversationRecord.MODE_PROJECT_CLOUD,
                workspacePath = "staging",
                title = "Deploy staging",
                preview = "Failed",
                status = "error",
                updatedAt = "2026-12-29T10:30:00Z",
                createdAt = "2026-12-29T09:00:00Z",
            ),
        )

        val quick = AgyntWidgetModels.buildQuickAskState(unreadInboxCount = 2, conversations = convos)
        assertEquals(2, quick.unreadInboxCount)
        assertEquals("1 awaiting approval", quick.runtimeStatusLabel)

        val active = AgyntWidgetModels.buildActiveTasksState(convos, unreadInboxCount = 2, maxRows = 4)
        assertEquals(4, active.rows.size)
        assertEquals("c2", active.rows[0].conversationId)
        assertEquals(ActiveTaskStatus.RUNNING, active.rows[0].status)
        assertTrue(active.rows[0].isRemoteOrCloud)
        assertEquals("Cloud · Approval", active.rows[1].subtitle)
        assertEquals(ActiveTaskStatus.APPROVAL, active.rows[1].status)
        assertEquals("Cloud · Error", active.rows[2].subtitle)
        assertEquals(ActiveTaskStatus.ERROR, active.rows[2].status)
        assertEquals(ActiveTaskStatus.IDLE, active.rows[3].status)

        val emptyQuota = AgyntWidgetModels.buildQuotaGaugeState(null)
        assertFalse(emptyQuota.hasData)
        assertEquals("—", emptyQuota.gemini5hPct)
        assertEquals("Tap refresh to sync", emptyQuota.subtitle)

        val syncingQuota = AgyntWidgetModels.buildQuotaGaugeState(null, syncStatus = QuotaSyncStatus.SYNCING)
        assertEquals("Syncing...", syncingQuota.subtitle)

        val failedQuota = AgyntWidgetModels.buildQuotaGaugeState(null, syncStatus = QuotaSyncStatus.FAILED)
        assertEquals("Sync failed · Tap to retry", failedQuota.subtitle)

        val snap = AgyQuotaSnapshot(
            geminiFiveHour = QuotaBucketSnapshot("gemini-5h", "5h", "5h", 18.0, "2026-12-29T15:00:00Z", QuotaTier.WARNING),
            geminiWeekly = QuotaBucketSnapshot("gemini-weekly", "Weekly", "weekly", 74.1, "2027-01-03T14:00:00Z", QuotaTier.HEALTHY),
            thirdPartyFiveHour = QuotaBucketSnapshot("3p-5h", "5h", "5h", 8.0, null, QuotaTier.CRITICAL),
            thirdPartyWeekly = null,
            fetchedAtIso = "2026-12-29T14:45:00Z",
        )
        val quotaState = AgyntWidgetModels.buildQuotaGaugeState(snap, nowEpochMillis = 1798555500000L)
        assertTrue(quotaState.hasData)
        assertEquals("18%", quotaState.gemini5hPct)
        assertEquals(18, quotaState.gemini5hProgress)
        assertEquals(QuotaTier.WARNING, quotaState.gemini5hTier)
        assertEquals("74%", quotaState.geminiWeeklyPct)
        assertEquals(QuotaTier.HEALTHY, quotaState.geminiWeeklyTier)
        assertEquals("8.0%", quotaState.thirdParty5hPct)
        assertEquals(QuotaTier.CRITICAL, quotaState.thirdParty5hTier)
    }

    @Test
    fun summaryBuildersMatchListBuildersAcrossAllStatusAndModeDatasets() {
        fun toSummary(convos: List<ConversationRecord>, maxRows: Int = 3): ConversationWidgetSummary {
            val sorted = convos.sortedWith(
                compareByDescending<ConversationRecord> {
                    it.status == "awaiting_approval" || it.status == "streaming" || it.status == "connecting"
                }.thenByDescending { it.updatedAt },
            )
            return ConversationWidgetSummary(
                awaitingApprovalCount = convos.count { it.status == "awaiting_approval" },
                runningCount = convos.count { it.status == "streaming" || it.status == "connecting" },
                topRows = sorted.take(maxRows).map {
                    ConversationWidgetRow(
                        conversationId = it.conversationId,
                        mode = it.mode,
                        title = it.title,
                        preview = it.preview,
                        status = it.status,
                        updatedAt = it.updatedAt,
                    )
                },
            )
        }

        fun convo(
            id: String,
            mode: String = ConversationRecord.MODE_ASSISTANT_LOCAL,
            title: String = "Chat $id",
            preview: String = "Preview $id",
            status: String = "idle",
            updatedAt: String = "2026-12-29T10:00:00Z",
        ) = ConversationRecord(
            conversationId = id,
            mode = mode,
            workspacePath = "/root/agynt",
            title = title,
            preview = preview,
            status = status,
            updatedAt = updatedAt,
            createdAt = "2026-12-29T08:00:00Z",
        )

        val datasets = listOf(
            // Empty
            emptyList(),
            // Idle only (including blank title & blank preview)
            listOf(
                convo("i1", title = "", preview = "", status = "idle", updatedAt = "2026-12-29T10:00:00Z"),
                convo("i2", mode = ConversationRecord.MODE_PROJECT_SSH, preview = "A".repeat(60), status = "idle", updatedAt = "2026-12-29T11:00:00Z"),
            ),
            // Streaming only
            listOf(
                convo("s1", mode = ConversationRecord.MODE_PROJECT_SSH, status = "streaming", updatedAt = "2026-12-29T10:01:00Z"),
            ),
            // Connecting only
            listOf(
                convo("c1", mode = ConversationRecord.MODE_PROJECT_CLOUD, status = "connecting", updatedAt = "2026-12-29T10:02:00Z"),
            ),
            // Awaiting approval only
            listOf(
                convo("a1", mode = ConversationRecord.MODE_ASSISTANT_LOCAL, status = "awaiting_approval", updatedAt = "2026-12-29T10:03:00Z"),
            ),
            // Mixed modes & statuses (>3 rows)
            listOf(
                convo("m1", mode = ConversationRecord.MODE_ASSISTANT_LOCAL, status = "idle", updatedAt = "2026-12-29T12:00:00Z"),
                convo("m2", mode = ConversationRecord.MODE_PROJECT_SSH, status = "streaming", updatedAt = "2026-12-29T10:00:00Z"),
                convo("m3", mode = ConversationRecord.MODE_PROJECT_CLOUD, status = "connecting", updatedAt = "2026-12-29T11:00:00Z"),
                convo("m4", mode = ConversationRecord.MODE_PROJECT_SSH, status = "awaiting_approval", updatedAt = "2026-12-29T09:00:00Z"),
                convo("m5", mode = ConversationRecord.MODE_ASSISTANT_LOCAL, status = "error", updatedAt = "2026-12-29T11:30:00Z"),
            ),
        )

        for (dataset in datasets) {
            val summary = toSummary(dataset, maxRows = 3)
            for (unread in listOf(-1, 0, 3, 12)) {
                assertEquals(
                    AgyntWidgetModels.buildQuickAskState(unread, dataset),
                    AgyntWidgetModels.buildQuickAskState(unread, summary),
                )
                assertEquals(
                    AgyntWidgetModels.buildQuickAskState(unread, dataset, activeLabel = "Custom"),
                    AgyntWidgetModels.buildQuickAskState(unread, summary, activeLabel = "Custom"),
                )
                assertEquals(
                    AgyntWidgetModels.buildActiveTasksState(dataset, unread),
                    AgyntWidgetModels.buildActiveTasksState(summary, unread),
                )
            }
        }
    }
}
