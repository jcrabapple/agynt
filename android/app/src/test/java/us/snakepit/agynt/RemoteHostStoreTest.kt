package us.snakepit.agynt

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RemoteHostStore

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class RemoteHostStoreTest {

    @Test
    fun managesHostsPinnedProjectsCascadeDeleteAndHandoffCardPersistence() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        val hostStore = RemoteHostStore(helper)
        val convStore = ConversationStore(helper)
        try {
            val host = RemoteHostRecord(
                hostId = "h_devbox",
                label = "Devbox",
                hostname = "devbox.tail.ts.net",
                port = 2222,
                username = "jason",
                authType = RemoteHostRecord.AUTH_ED25519_GENERATED,
                vaultKeyRef = "vault_h_devbox",
                agyBinPath = "/home/jason/.local/bin/agy",
                defaultWorkspace = "~/projects",
                createdAt = "2026-12-29T01:00:00Z",
            )
            hostStore.upsertHost(host)
            assertEquals("Devbox", hostStore.getHost("h_devbox")?.label)
            assertEquals(1, hostStore.listHosts().size)

            hostStore.updateHostFingerprint("h_devbox", "SHA256:abc123")
            assertEquals("SHA256:abc123", hostStore.getHost("h_devbox")?.hostKeySha256)

            hostStore.updateHostVerification(
                hostId = "h_devbox",
                hostKeySha256 = "SHA256:def456",
                agyBinPath = "/usr/local/bin/agy",
                agyVersion = "1.6.5",
                verifiedAt = "2026-12-29T02:00:00Z",
            )
            val updated = hostStore.getHost("h_devbox")!!
            assertEquals("SHA256:def456", updated.hostKeySha256)
            assertEquals("/usr/local/bin/agy", updated.agyBinPath)
            assertEquals("1.6.5", updated.agyVersion)

            val proj = PinnedProjectRecord(
                projectId = "p_agynt",
                hostId = "h_devbox",
                label = "Agynt",
                workspacePath = "~/projects/agynt",
                defaultAttachMode = PinnedProjectRecord.ATTACH_SERVER_DETACHED,
                lastUsedAt = "2026-12-29T02:00:00Z",
            )
            hostStore.upsertProject(proj)
            assertEquals("Agynt", hostStore.getProject("p_agynt")?.label)
            assertEquals(1, hostStore.listProjects("h_devbox").size)

            hostStore.touchProject("p_agynt", "2026-12-29T03:00:00Z")
            assertEquals("2026-12-29T03:00:00Z", hostStore.getProject("p_agynt")?.lastUsedAt)

            // HandoffCard round-trip in ConversationStore
            convStore.upsertConversation(
                ConversationRecord(
                    conversationId = "c_local",
                    mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                    workspacePath = "/root/agynt",
                    title = "Local Chat",
                    updatedAt = "2026-12-29T03:00:00Z",
                    createdAt = "2026-12-29T03:00:00Z",
                ),
            )
            convStore.upsertConversation(
                ConversationRecord(
                    conversationId = "c_remote",
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hostId = "h_devbox",
                    projectId = "p_agynt",
                    workspacePath = "~/projects/agynt",
                    title = "Remote Fix",
                    updatedAt = "2026-12-29T03:01:00Z",
                    createdAt = "2026-12-29T03:01:00Z",
                ),
            )
            convStore.replaceMessages(
                "c_local",
                listOf(
                    TimelineItem.UserMessage("u1", "Fix tests on devbox"),
                    TimelineItem.HandoffCard(
                        id = "ho_1",
                        targetConversationId = "c_remote",
                        hostLabel = "Devbox",
                        workspacePath = "~/projects/agynt",
                        promptPreview = "Run ./gradlew test and fix failures",
                        status = "started",
                    ),
                ),
            )
            val messages = convStore.loadMessages("c_local")
            assertEquals(2, messages.size)
            val card = messages[1] as TimelineItem.HandoffCard
            assertEquals("c_remote", card.targetConversationId)
            assertEquals("Devbox", card.hostLabel)
            assertEquals("~/projects/agynt", card.workspacePath)
            assertEquals("Run ./gradlew test and fix failures", card.promptPreview)
            assertEquals("started", card.status)

            // Deleting host cascades to pinned_projects and sets conversations.host_id to NULL
            assertTrue(hostStore.deleteHost("h_devbox"))
            assertNull(hostStore.getHost("h_devbox"))
            assertNull(hostStore.getProject("p_agynt"))
            assertTrue(hostStore.listProjects().isEmpty())
            assertNull(convStore.getConversation("c_remote")?.hostId)
        } finally {
            helper.close()
        }
    }
}
