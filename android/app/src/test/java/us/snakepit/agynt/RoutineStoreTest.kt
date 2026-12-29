package us.snakepit.agynt

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineStore

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class RoutineStoreTest {

    @Test
    fun managesRoutinesAndInboxLifecycle() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        val store = RoutineStore(helper)
        try {
            val rt = RoutineRecord(
                routineId = "rt_1",
                title = "Morning Briefing",
                prompt = "Summarize my day.",
                cronOrSchedule = "daily@07:30",
                enabled = true,
                requireWifi = true,
                createdAt = "2026-12-29T01:00:00Z",
            )
            store.upsertRoutine(rt)
            assertEquals(1, store.listRoutines().size)
            assertEquals(1, store.listRoutines(enabledOnly = true).size)

            store.setRoutineEnabled("rt_1", false)
            assertFalse(store.getRoutine("rt_1")!!.enabled)
            assertTrue(store.listRoutines(enabledOnly = true).isEmpty())

            store.recordRunResult("rt_1", "2026-12-29T07:30:00Z", "ok", "All clear", "rconv_1")
            val ran = store.getRoutine("rt_1")!!
            assertEquals("ok", ran.lastStatus)
            assertEquals("All clear", ran.lastSummary)
            assertEquals("rconv_1", ran.lastConversationId)

            assertTrue(store.deleteRoutine("rt_1"))
            assertNull(store.getRoutine("rt_1"))

            // Inbox CRUD
            store.addInboxItem(
                InboxItemRecord("i1", InboxItemRecord.SOURCE_ROUTINE, "Morning", "Summary 1", "rconv_1", false, "2026-12-29T07:30:00Z"),
            )
            store.addInboxItem(
                InboxItemRecord("i2", InboxItemRecord.SOURCE_PUSH_HOOK, "Workstation", "Build passed", null, false, "2026-12-29T08:00:00Z"),
            )
            assertEquals(2, store.unreadCount())
            assertEquals("i2", store.listInboxItems().first().itemId)

            store.markInboxRead("i2")
            assertEquals(1, store.unreadCount())
            assertEquals(listOf("i1"), store.listInboxItems(unreadOnly = true).map { it.itemId })

            store.markAllInboxRead()
            assertEquals(0, store.unreadCount())

            assertTrue(store.deleteInboxItem("i1"))
            assertEquals(1, store.listInboxItems().size)
        } finally {
            helper.close()
        }
    }
}
