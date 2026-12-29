package us.snakepit.agynt

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.ui.ChatFindEngine
import us.snakepit.agynt.ui.groupChatTimeline

class ChatFindEngineTest {

    private val timeline = listOf(
        TimelineItem.UserMessage("u1", "Check the sqlite migration script"),
        TimelineItem.ToolCallBlock("t1", "tc1", "File AgyntDbHelper.kt", "read", "completed", "SCHEMA_VERSION = 2"),
        TimelineItem.ToolCallBlock("t2", "tc2", "File ConversationStore.kt", "read", "completed", "sqlite search_index"),
        TimelineItem.AssistantMessage("a1", "Here is the SQLite migration summary."),
        TimelineItem.ThoughtBlock("th1", "Verify FTS4 fallback."),
    )

    @Test
    fun findsMatchingEntriesAndStepsWithWrapAround() {
        val entries = groupChatTimeline(timeline)
        // t1 and t2 collapse into a single ToolGroup at index 1
        assertEquals(4, entries.size)

        val matches = ChatFindEngine.findMatchingEntryIndices(entries, "sqlite")
        assertEquals(listOf(0, 1, 2), matches)

        assertEquals(1, ChatFindEngine.stepMatchIndex(0, matches.size, forward = true))
        assertEquals(2, ChatFindEngine.stepMatchIndex(1, matches.size, forward = true))
        assertEquals(0, ChatFindEngine.stepMatchIndex(2, matches.size, forward = true))
        assertEquals(2, ChatFindEngine.stepMatchIndex(0, matches.size, forward = false))
        assertEquals(-1, ChatFindEngine.stepMatchIndex(0, 0, forward = true))
    }

    @Test
    fun mapsPersistedMessageSeqAcrossGroupedTools() {
        val entries = groupChatTimeline(timeline)

        assertEquals(0, ChatFindEngine.findEntryIndexForMessageSeq(timeline, entries, 1))
        // seq 2 and seq 3 are both inside the ToolGroup at display entry index 1
        assertEquals(1, ChatFindEngine.findEntryIndexForMessageSeq(timeline, entries, 2))
        assertEquals(1, ChatFindEngine.findEntryIndexForMessageSeq(timeline, entries, 3))
        assertEquals(2, ChatFindEngine.findEntryIndexForMessageSeq(timeline, entries, 4))
        assertEquals(3, ChatFindEngine.findEntryIndexForMessageSeq(timeline, entries, 5))
        assertNull(ChatFindEngine.findEntryIndexForMessageSeq(timeline, entries, 0))
        assertNull(ChatFindEngine.findEntryIndexForMessageSeq(timeline, entries, 99))
    }

    @Test
    fun buildsHighlightedSpansCaseInsensitively() {
        val annotated = ChatFindEngine.buildHighlightedText(
            text = "Run SQLite migration before sqlite sync.",
            terms = listOf("sqlite", "migration"),
            highlightInk = Color.Cyan,
            highlightBg = Color.DarkGray,
        )
        assertEquals("Run SQLite migration before sqlite sync.", annotated.text)
        assertEquals(3, annotated.spanStyles.size)
        assertEquals(4, annotated.spanStyles[0].start)
        assertEquals(10, annotated.spanStyles[0].end)
        assertEquals(11, annotated.spanStyles[1].start)
        assertEquals(20, annotated.spanStyles[1].end)
        assertEquals(28, annotated.spanStyles[2].start)
        assertEquals(34, annotated.spanStyles[2].end)
    }
}
