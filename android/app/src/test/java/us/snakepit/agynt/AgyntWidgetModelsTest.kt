package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.QuotaBucketSnapshot
import us.snakepit.agynt.runtime.QuotaTier
import us.snakepit.agynt.widget.AgyntWidgetModels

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
        )

        val quick = AgyntWidgetModels.buildQuickAskState(unreadInboxCount = 2, conversations = convos)
        assertEquals(2, quick.unreadInboxCount)
        assertEquals("1 awaiting approval", quick.runtimeStatusLabel)

        val active = AgyntWidgetModels.buildActiveTasksState(convos, unreadInboxCount = 2)
        assertEquals(3, active.rows.size)
        assertEquals("c2", active.rows[0].conversationId)
        assertTrue(active.rows[0].isActive)
        assertTrue(active.rows[0].isRemoteOrCloud)
        assertEquals("Cloud · Approval", active.rows[1].subtitle)

        val emptyQuota = AgyntWidgetModels.buildQuotaGaugeState(null)
        assertFalse(emptyQuota.hasData)
        assertEquals("—", emptyQuota.gemini5hPct)

        val snap = AgyQuotaSnapshot(
            geminiFiveHour = QuotaBucketSnapshot("gemini-5h", "5h", "5h", 83.2, "2026-12-29T15:00:00Z", QuotaTier.HEALTHY),
            geminiWeekly = QuotaBucketSnapshot("gemini-weekly", "Weekly", "weekly", 84.1, "2027-01-03T14:00:00Z", QuotaTier.HEALTHY),
            thirdPartyFiveHour = QuotaBucketSnapshot("3p-5h", "5h", "5h", 100.0, null, QuotaTier.HEALTHY),
            thirdPartyWeekly = null,
            fetchedAtIso = "2026-12-29T14:45:00Z",
        )
        val quotaState = AgyntWidgetModels.buildQuotaGaugeState(snap, nowEpochMillis = 1798555500000L)
        assertTrue(quotaState.hasData)
        assertEquals("83%", quotaState.gemini5hPct)
        assertEquals(83, quotaState.gemini5hProgress)
        assertEquals("84%", quotaState.geminiWeeklyPct)
        assertEquals("100%", quotaState.thirdParty5hPct)
    }
}
