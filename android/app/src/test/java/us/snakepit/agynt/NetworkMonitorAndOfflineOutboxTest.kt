package us.snakepit.agynt

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.backup.BackupSyncReceiver
import us.snakepit.agynt.backup.BackupSyncService
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.data.QueuedPromptStore
import us.snakepit.agynt.network.NetworkTransportType
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.formatOfflineConnectivityStripLabel
import us.snakepit.agynt.ui.formatRemoteHeaderSubtitle
import us.snakepit.agynt.ui.resolveChatConnectionStatusLabel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class NetworkMonitorAndOfflineOutboxTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Context>() as AgyntApp
        BackupSyncService.serviceStarter = { ctx, intent -> ContextCompat.startForegroundService(ctx, intent) }
        BackupSyncService.isNetworkOnlineOverride = null
        // Start each test in a deterministic online state
        app.networkMonitor.updateStatusForTesting(
            isOnline = true,
            transportType = NetworkTransportType.WIFI,
            dnsServers = listOf("8.8.8.8"),
        )
    }

    @After
    fun tearDown() {
        BackupSyncService.serviceStarter = { ctx, intent -> ContextCompat.startForegroundService(ctx, intent) }
        BackupSyncService.isNetworkOnlineOverride = null
        app.preferences.setPendingDeferredBackup(false)
    }

    private fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(25L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    @Test
    fun `proot syncResolvConf refreshes across Wi-Fi to Cellular to VPN handoffs and is idempotent`() {
        val rootfs = File(app.filesDir, "rootfs")
        val etcDir = File(rootfs, "etc").apply { mkdirs() }
        val resolvFile = File(etcDir, "resolv.conf")

        // 1. Wi-Fi DNS
        app.runtimeManager.syncResolvConf(listOf("192.168.1.1", "8.8.8.8"))
        val wifiContent = resolvFile.readText()
        assertTrue(wifiContent.contains("nameserver 192.168.1.1"))
        assertTrue(wifiContent.contains("nameserver 8.8.8.8"))

        // Idempotent call with identical DNS should not rewrite file
        val beforeMtime = resolvFile.lastModified() - 5_000L
        resolvFile.setLastModified(beforeMtime)
        app.runtimeManager.syncResolvConf(listOf("192.168.1.1", "8.8.8.8"))
        assertEquals(beforeMtime, resolvFile.lastModified())

        // 2. Cellular DNS handoff
        app.runtimeManager.syncResolvConf(listOf("10.177.0.34", "1.1.1.1"))
        val cellContent = resolvFile.readText()
        assertTrue(cellContent.contains("nameserver 10.177.0.34"))
        assertFalse(cellContent.contains("nameserver 192.168.1.1"))

        // 3. VPN DNS handoff
        app.runtimeManager.syncResolvConf(listOf("100.100.100.100"))
        val vpnContent = resolvFile.readText()
        assertTrue(vpnContent.contains("nameserver 100.100.100.100"))
        assertFalse(vpnContent.contains("nameserver 10.177.0.34"))
    }

    @Test
    fun `network monitor emits debounced DNS updates and validated online events on handoff`() = runBlocking {
        val rootfs = File(app.filesDir, "rootfs")
        File(rootfs, "etc").mkdirs()
        val resolvFile = File(rootfs, "etc/resolv.conf")

        // Go offline first
        app.networkMonitor.updateStatusForTesting(
            isOnline = false,
            transportType = NetworkTransportType.NONE,
            dnsServers = emptyList(),
        )
        assertFalse(app.networkMonitor.isOnlineNow())

        // Transition back online on Cellular with new DNS -> should emit validatedOnlineEvents & refresh resolv.conf
        app.networkMonitor.updateStatusForTesting(
            isOnline = true,
            transportType = NetworkTransportType.CELLULAR,
            dnsServers = listOf("9.9.9.9", "149.112.112.112"),
        )
        assertTrue(app.networkMonitor.isOnlineNow())
        assertEquals(NetworkTransportType.CELLULAR, app.networkMonitor.status.value.transportType)

        awaitCondition(timeoutMs = 3_000L) {
            resolvFile.exists() && resolvFile.readText().contains("nameserver 9.9.9.9")
        }
    }

    @Test
    fun `sqlite v7 to v8 migration adds queue_reason default quota_reset and isolates offline prompts`() {
        val dbFile = app.getDatabasePath("test_v7_migration.db")
        if (dbFile.exists()) dbFile.delete()

        // Create a v7-like database with queued_prompts missing queue_reason
        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
                """
                CREATE TABLE queued_prompts (
                    prompt_id TEXT PRIMARY KEY,
                    conversation_id TEXT NOT NULL,
                    conversation_title TEXT NOT NULL,
                    mode TEXT NOT NULL DEFAULT 'assistant_local',
                    host_id TEXT,
                    project_id TEXT,
                    workspace_path TEXT NOT NULL,
                    agent_id TEXT,
                    model_id TEXT,
                    target_bucket TEXT NOT NULL,
                    prompt_text TEXT NOT NULL,
                    scheduled_for_iso TEXT,
                    scheduled_for_ms INTEGER NOT NULL,
                    status TEXT NOT NULL DEFAULT 'pending',
                    last_error TEXT,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                )
                """.trimIndent(),
            )
            rawDb.execSQL(
                """
                INSERT INTO queued_prompts (
                    prompt_id, conversation_id, conversation_title, mode, workspace_path,
                    model_id, target_bucket, prompt_text, scheduled_for_iso, scheduled_for_ms,
                    status, created_at, updated_at
                ) VALUES (
                    'qp_legacy_1', 'conv_1', 'Legacy', 'assistant_local', '/ws',
                    'claude-sonnet-4-5', 'third_party', 'Quota prompt', '2026-01-01T00:00:00Z', 1000,
                    'pending', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z'
                )
                """.trimIndent(),
            )
            rawDb.version = 7
        } finally {
            rawDb.close()
        }

        // Run AgyntDbHelper.onUpgrade(7 -> 8)
        val helper = AgyntDbHelper(app, dbName = "test_v7_migration.db")
        try {
            val store = QueuedPromptStore(helper)
            val migrated = store.getPrompt("qp_legacy_1")
            assertNotNull(migrated)
            assertEquals(QueuedPromptRecord.REASON_QUOTA_RESET, migrated!!.queueReason)

            // Enqueue an offline prompt with scheduledForMs = 0 and verify quota-reset queries ignore it
            val nowIso = ConversationStore.nowIso()
            store.enqueue(
                QueuedPromptRecord(
                    promptId = "qp_offline_1",
                    conversationId = "conv_1",
                    conversationTitle = "Offline",
                    mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                    workspacePath = "/ws",
                    modelId = "claude-sonnet-4-5",
                    targetBucket = "",
                    promptText = "Queued while offline",
                    scheduledForIso = nowIso,
                    scheduledForMs = 0L,
                    status = QueuedPromptRecord.STATUS_PENDING,
                    createdAt = nowIso,
                    updatedAt = nowIso,
                    queueReason = QueuedPromptRecord.REASON_OFFLINE,
                ),
            )

            val quotaDue = store.listDuePending(nowMs = 2000L)
            assertEquals(1, quotaDue.size)
            assertEquals("qp_legacy_1", quotaDue.first().promptId)
            assertEquals(1000L, store.earliestPendingScheduledMs())

            val offlinePending = store.listPendingForConversation(
                conversationId = "conv_1",
                queueReason = QueuedPromptRecord.REASON_OFFLINE,
            )
            assertEquals(1, offlinePending.size)
            assertEquals("qp_offline_1", offlinePending.first().promptId)

            // Edit queued prompt text
            assertTrue(store.updatePromptText("qp_offline_1", "Updated offline prompt"))
            assertEquals("Updated offline prompt", store.getPrompt("qp_offline_1")?.promptText)
        } finally {
            helper.close()
            dbFile.delete()
        }
    }

    @Test
    fun `ssh scheduleRemoteReconnect enters passive standby when offline and auto-reconnects when online`() {
        val vm = AgyntViewModel(app, Dispatchers.IO)
        val reconnectCalls = AtomicInteger(0)
        vm.reconnectRemoteOverride = {
            reconnectCalls.incrementAndGet()
        }

        // Go offline and configure an SSH host
        app.networkMonitor.updateStatusForTesting(
            isOnline = false,
            transportType = NetworkTransportType.NONE,
            dnsServers = emptyList(),
        )
        vm.setRemoteHostForTesting(
            hostId = "host_1",
            hostLabel = "devbox",
            workspacePath = "/home/jules/app",
        )
        vm.setTransportStateForTesting(TransportState.Error("Socket closed"))

        vm.triggerScheduleRemoteReconnectForTesting()
        awaitCondition(timeoutMs = 2_000L) { vm.isWaitingForNetwork.value }
        assertTrue("Expected SSH to enter passive standby while offline", vm.isWaitingForNetwork.value)
        assertEquals(0, reconnectCalls.get())

        // Restore validated connectivity -> should auto-trigger reconnectRemote and clear standby
        app.networkMonitor.updateStatusForTesting(
            isOnline = true,
            transportType = NetworkTransportType.WIFI,
            dnsServers = listOf("8.8.8.8"),
        )

        awaitCondition(timeoutMs = 3_000L) {
            reconnectCalls.get() == 1 && !vm.isWaitingForNetwork.value
        }
    }

    @Test
    fun `offline prompts queue in SQLite and drain FIFO per conversation while skipping edited and cancelled`() {
        val vm = AgyntViewModel(app, Dispatchers.IO)
        val dispatched = CopyOnWriteArrayList<String>()
        vm.offlinePromptDispatcherOverride = { record ->
            dispatched.add(record.promptText)
            true
        }

        if (vm.activeConversationId.value == null) {
            vm.startNewConversation()
        }
        val mode = vm.activeConversationMode.value

        // Go offline and queue 3 prompts in active conversation + 1 prompt in another conversation
        app.networkMonitor.updateStatusForTesting(
            isOnline = false,
            transportType = NetworkTransportType.NONE,
            dnsServers = emptyList(),
        )
        vm.setTransportStateForTesting(TransportState.Disconnected)

        vm.sendPrompt("First offline prompt")
        Thread.sleep(15L)
        vm.sendPrompt("Second offline prompt (to edit)")
        Thread.sleep(15L)
        vm.sendPrompt("Third offline prompt (to cancel)")

        awaitCondition(timeoutMs = 3_000L) {
            vm.activeOfflineQueuedPrompts.value.size == 3
        }

        // Enqueue another conversation's offline prompt directly to verify conversation scoping
        val otherIso = ConversationStore.nowIso()
        app.queuedPromptStore.enqueue(
            QueuedPromptRecord(
                promptId = "qp_other_conv",
                conversationId = "other_conv_999",
                conversationTitle = "Other",
                mode = mode,
                workspacePath = "/ws",
                modelId = "claude-sonnet-4-5",
                targetBucket = "",
                promptText = "Should not drain in convA",
                scheduledForIso = otherIso,
                scheduledForMs = 0L,
                status = QueuedPromptRecord.STATUS_PENDING,
                createdAt = otherIso,
                updatedAt = otherIso,
                queueReason = QueuedPromptRecord.REASON_OFFLINE,
            ),
        )

        val queued = vm.activeOfflineQueuedPrompts.value
        val second = queued[1]
        val third = queued[2]

        // Cancel the 3rd prompt and start editing the 2nd prompt before reconnecting
        vm.cancelOfflineQueuedPrompt(third.promptId)
        vm.startEditingOfflineQueuedPrompt(second.promptId)

        awaitCondition(timeoutMs = 3_000L) {
            vm.activeOfflineQueuedPrompts.value.size == 2 &&
                vm.editingOfflineQueuedPromptId.value == second.promptId
        }

        // Restore connectivity + Connected transport
        vm.setTransportStateForTesting(TransportState.Connected)
        app.networkMonitor.updateStatusForTesting(
            isOnline = true,
            transportType = NetworkTransportType.WIFI,
            dnsServers = listOf("8.8.8.8"),
        )

        // First prompt drains immediately; second is held because it's being edited; third was cancelled
        awaitCondition(timeoutMs = 3_000L) {
            dispatched.size == 1 &&
                dispatched[0] == "First offline prompt" &&
                vm.activeOfflineQueuedPrompts.value.size == 1
        }
        Thread.sleep(150L)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("First offline prompt"), dispatched.toList())
        assertEquals(1, vm.activeOfflineQueuedPrompts.value.size)

        // Save edit on second prompt -> should now drain with updated text
        vm.saveEditedOfflineQueuedPrompt(second.promptId, "Second offline prompt (edited)")
        awaitCondition(timeoutMs = 3_000L) {
            dispatched.size == 2 && vm.activeOfflineQueuedPrompts.value.isEmpty()
        }
        assertEquals(
            listOf("First offline prompt", "Second offline prompt (edited)"),
            dispatched.toList(),
        )
        assertTrue(vm.activeOfflineQueuedPrompts.value.isEmpty())

        // Other conversation's prompt MUST still be pending
        assertEquals(
            QueuedPromptRecord.STATUS_PENDING,
            app.queuedPromptStore.getPrompt("qp_other_conv")?.status,
        )
    }

    @Test
    fun `webdav backup defers silently while offline and flushes automatically on reconnect`() {
        app.preferences.setWebDavConfig(
            serverUrl = "https://dav.example.com",
            remotePath = "agynt-backups",
            autoSyncEnabled = true,
            syncIntervalHours = 12,
        )
        app.preferences.setPendingDeferredBackup(false)
        BackupSyncService.isNetworkOnlineOverride = { false }

        val controller = Robolectric.buildService(BackupSyncService::class.java, Intent(app, BackupSyncService::class.java))
        controller.create().startCommand(0, 1)

        awaitCondition(timeoutMs = 3_000L) {
            app.preferences.pendingDeferredBackup.value
        }

        // Must NOT post an error inbox item when offline
        val backupErrors = app.routineStore.listInboxItems().filter {
            it.source == BackupSyncReceiver.SOURCE_BACKUP_SYNC
        }
        assertTrue("Expected no error inbox items on offline deferral, saw: $backupErrors", backupErrors.isEmpty())

        // Now restore validated connectivity and verify AgyntApp triggers BackupSyncService.start
        val startLatch = CountDownLatch(1)
        BackupSyncService.serviceStarter = { _, _ ->
            startLatch.countDown()
        }
        app.networkMonitor.updateStatusForTesting(
            isOnline = false,
            transportType = NetworkTransportType.NONE,
            dnsServers = emptyList(),
        )
        app.networkMonitor.updateStatusForTesting(
            isOnline = true,
            transportType = NetworkTransportType.WIFI,
            dnsServers = listOf("8.8.8.8"),
        )

        assertTrue(
            "Expected deferred backup to auto-flush on validated reconnect",
            startLatch.await(3, TimeUnit.SECONDS),
        )
    }

    @Test
    fun `chat connectivity status labels reflect offline and waiting-for-network states`() {
        assertEquals(
            "Waiting for network",
            resolveChatConnectionStatusLabel(
                isCloudMode = false,
                isProjectMode = true,
                isReconnecting = false,
                projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                transportState = TransportState.Error("timeout"),
                isOffline = true,
                isWaitingForNetwork = true,
            ),
        )
        assertEquals(
            "Offline",
            resolveChatConnectionStatusLabel(
                isCloudMode = false,
                isProjectMode = false,
                isReconnecting = false,
                projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                transportState = TransportState.Connected,
                isOffline = true,
                isWaitingForNetwork = false,
            ),
        )
        assertEquals(
            "devbox · app · Waiting for network",
            formatRemoteHeaderSubtitle(
                isCloudMode = false,
                isProjectMode = true,
                projectHostLabel = "devbox",
                projectWorkspacePath = "/home/jules/app",
                isReconnecting = false,
                projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                transportState = TransportState.Error("timeout"),
                isOffline = true,
                isWaitingForNetwork = true,
            ),
        )
        assertEquals(
            "Offline · 2 queued",
            formatOfflineConnectivityStripLabel(
                isOffline = true,
                isWaitingForNetwork = false,
                queuedCount = 2,
                isProjectMode = false,
            ),
        )
    }
}
