package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.ui.ChatDisplayEntry
import us.snakepit.agynt.ui.groupChatTimeline

class ChatTimelineGroupingTest {

    @Test
    fun foldsConsecutiveCompletedReadToolCallsAndKeepsOthersSeparate() {
        val items = listOf(
            TimelineItem.UserMessage("u1", "hello"),
            TimelineItem.ToolCallBlock("t1", "c1", "File SOUL.md", "other", "completed"),
            TimelineItem.ToolCallBlock("t2", "c2", "File USER.md", "read", "completed"),
            TimelineItem.ToolCallBlock("t3", "c3", "File MEMORY.md", "read", "completed"),
            TimelineItem.AssistantMessage("a1", "Hi!"),
            TimelineItem.ToolCallBlock("t4", "c4", "File notes.md", "read", "completed"),
            TimelineItem.ToolCallBlock("t5", "c5", "File notes.md", "read", "pending"),
            TimelineItem.ToolCallBlock("t6", "c6", "Run ls", "execute", "completed"),
            TimelineItem.ToolCallBlock("t7", "c7", "Run pwd", "execute", "completed"),
        )

        val entries = groupChatTimeline(items)
        assertEquals(7, entries.size)
        assertTrue(entries[0] is ChatDisplayEntry.Single)
        val grp = entries[1] as ChatDisplayEntry.ToolGroup
        assertEquals(3, grp.tools.size)
        assertTrue(entries[2] is ChatDisplayEntry.Single)
        // Single completed read stays single
        assertTrue(entries[3] is ChatDisplayEntry.Single)
        // Pending read stays single
        assertTrue(entries[4] is ChatDisplayEntry.Single)
        // Non-read completed calls stay single
        assertTrue(entries[5] is ChatDisplayEntry.Single)
        assertTrue(entries[6] is ChatDisplayEntry.Single)
    }
}
