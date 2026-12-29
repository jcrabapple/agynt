package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.data.ConversationRecord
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
}
