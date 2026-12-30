package us.snakepit.agynt

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.PermissionRuleStore

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class PermissionRuleStoreTest {

    @Test
    fun upsertAllowRuleUpdatesInPlaceTransactionallyAndPreservesRuleId() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        val store = PermissionRuleStore(helper)
        try {
            val created = store.upsertAllowRule("local_mcp", "notes_read", """{"path":"*"}""")
            assertTrue(store.hasAllowRule("local_mcp", "notes_read"))
            assertEquals(1, store.listRules("local_mcp").size)

            val updated = store.upsertAllowRule("local_mcp", "notes_read", """{"path":"notes/*"}""")
            assertEquals(created.ruleId, updated.ruleId)
            assertEquals("""{"path":"notes/*"}""", updated.matcherJson)
            assertEquals(1, store.listRules("local_mcp").size)

            assertTrue(store.deleteRule(created.ruleId))
            assertFalse(store.hasAllowRule("local_mcp", "notes_read"))
        } finally {
            helper.close()
        }
    }

    @Test
    fun onDowngradePreservesExistingDataWithoutCrashing() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        try {
            val db = helper.writableDatabase
            val store = PermissionRuleStore(helper)
            store.upsertAllowRule("local_mcp", "clipboard_read")
            helper.onDowngrade(db, AgyntDbHelper.SCHEMA_VERSION + 1, AgyntDbHelper.SCHEMA_VERSION)
            assertTrue(store.hasAllowRule("local_mcp", "clipboard_read"))
        } finally {
            helper.close()
        }
    }
}
