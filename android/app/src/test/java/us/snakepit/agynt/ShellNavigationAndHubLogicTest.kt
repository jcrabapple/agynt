package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import us.snakepit.agynt.data.ChatModeFilter
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.ui.formatProjectModeTag
import us.snakepit.agynt.ui.formatUnreadBadgeText
import us.snakepit.agynt.ui.mergeHubConversations
import us.snakepit.agynt.ui.navItemContentDescription

class ShellNavigationAndHubLogicTest {

    private fun convo(
        id: String,
        mode: String = ConversationRecord.MODE_ASSISTANT_LOCAL,
        workspacePath: String = "",
        isPinned: Boolean = false,
        updatedAt: String = "2026-04-01T10:00:00Z",
    ): ConversationRecord = ConversationRecord(
        conversationId = id,
        mode = mode,
        workspacePath = workspacePath,
        title = "Title $id",
        isPinned = isPinned,
        updatedAt = updatedAt,
        createdAt = updatedAt,
    )

    @Test
    fun formatUnreadBadgeTextCapsAtNinetyNinePlusAndHidesZero() {
        assertNull(formatUnreadBadgeText(-1))
        assertNull(formatUnreadBadgeText(0))
        assertEquals("1", formatUnreadBadgeText(1))
        assertEquals("2", formatUnreadBadgeText(2))
        assertEquals("99", formatUnreadBadgeText(99))
        assertEquals("99+", formatUnreadBadgeText(100))
        assertEquals("99+", formatUnreadBadgeText(250))
    }

    @Test
    fun navItemContentDescriptionIncludesAccessibleUnreadCount() {
        assertEquals("Mind", navItemContentDescription("Mind", 0))
        assertEquals("Mind, 1 unread alert", navItemContentDescription("Mind", 1))
        assertEquals("Mind, 2 unread alerts", navItemContentDescription("Mind", 2))
        assertEquals("Mind, 99+ unread alerts", navItemContentDescription("Mind", 140))
    }

    @Test
    fun mergeHubConversationsDeduplicatesFiltersAndSortsPinnedFirstThenUpdatedAt() {
        val localOldPinned = convo(
            id = "local-pinned",
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            isPinned = true,
            updatedAt = "2026-04-01T08:00:00Z",
        )
        val localRecent = convo(
            id = "local-recent",
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            isPinned = false,
            updatedAt = "2026-04-01T11:00:00Z",
        )
        val sshNewest = convo(
            id = "ssh-newest",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            workspacePath = "/home/dev/workstation",
            isPinned = false,
            updatedAt = "2026-04-01T12:00:00Z",
        )
        val cloudPinned = convo(
            id = "cloud-pinned",
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            workspacePath = "api-gateway",
            isPinned = true,
            updatedAt = "2026-04-01T09:00:00Z",
        )

        val all = mergeHubConversations(
            conversations = listOf(localRecent, localOldPinned, sshNewest),
            projectConversations = listOf(sshNewest, cloudPinned),
            modeFilter = ChatModeFilter.ALL,
        )
        assertEquals(
            listOf("cloud-pinned", "local-pinned", "ssh-newest", "local-recent"),
            all.map { it.conversationId },
        )

        val assistantOnly = mergeHubConversations(
            conversations = listOf(localRecent, localOldPinned, sshNewest),
            projectConversations = listOf(sshNewest, cloudPinned),
            modeFilter = ChatModeFilter.ASSISTANT,
        )
        assertEquals(
            listOf("local-pinned", "local-recent"),
            assistantOnly.map { it.conversationId },
        )

        val projectsOnly = mergeHubConversations(
            conversations = listOf(localRecent, localOldPinned, sshNewest),
            projectConversations = listOf(sshNewest, cloudPinned),
            modeFilter = ChatModeFilter.PROJECTS,
        )
        assertEquals(
            listOf("cloud-pinned", "ssh-newest"),
            projectsOnly.map { it.conversationId },
        )
    }

    @Test
    fun formatProjectModeTagLabelsSshAndCloudWhileKeepingAssistantClean() {
        assertNull(formatProjectModeTag(convo("a1", mode = ConversationRecord.MODE_ASSISTANT_LOCAL, workspacePath = "/local")))
        assertEquals(
            "SSH · workstation",
            formatProjectModeTag(convo("p1", mode = ConversationRecord.MODE_PROJECT_SSH, workspacePath = "/home/dev/workstation/")),
        )
        assertEquals(
            "SSH",
            formatProjectModeTag(convo("p2", mode = ConversationRecord.MODE_PROJECT_SSH, workspacePath = "~")),
        )
        assertEquals(
            "SSH",
            formatProjectModeTag(convo("p3", mode = ConversationRecord.MODE_PROJECT_SSH, workspacePath = "")),
        )
        assertEquals(
            "Cloud · api-gateway",
            formatProjectModeTag(convo("c1", mode = ConversationRecord.MODE_PROJECT_CLOUD, workspacePath = "api-gateway")),
        )
        assertEquals(
            "Cloud",
            formatProjectModeTag(convo("c2", mode = ConversationRecord.MODE_PROJECT_CLOUD, workspacePath = "default")),
        )
        assertEquals(
            "Cloud",
            formatProjectModeTag(convo("c3", mode = ConversationRecord.MODE_PROJECT_CLOUD, workspacePath = "")),
        )
    }
}
