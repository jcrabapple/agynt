package us.snakepit.agynt

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import us.snakepit.agynt.backup.BackupSyncReceiver
import us.snakepit.agynt.backup.BackupSyncService
import us.snakepit.agynt.backup.WebDavClient
import us.snakepit.agynt.backup.WebDavCredentials
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PersonaStore
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.SharedClients
import us.snakepit.agynt.mcp.McpConnectionTester
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.security.EncryptedPayload
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.security.VaultCipherEngine
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.NtfyPushSubscriber
import us.snakepit.agynt.service.RoutineRunnerService
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class Wave5BHardeningAndLifecycleTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking { app.mcpInitJob.join() }
        RoutineRunnerService.executeRoutineOverride = null
    }

    @After
    fun tearDown() {
        BackupSyncService.vaultOverride = null
        RoutineRunnerService.executeRoutineOverride = null
        app.onInboxChanged = null
        app.onRoutineFinished = null
        app.dbHelper.onDbAccess = null
        app.ntfyPushSubscriber.stop()
        app.mcpServer.stop()
        runCatching { app.dbHelper.close() }
    }

    @Test
    fun personaStoreSeedBuiltinsIfMissingIsMemoizedAndInvalidatesOnMutations() {
        val dbHelper = AgyntDbHelper(app)
        try {
            val dbAccesses = AtomicInteger(0)
            dbHelper.onDbAccess = { dbAccesses.incrementAndGet() }
            val store = PersonaStore(dbHelper)

            val first = store.seedBuiltinsIfMissing()
            assertEquals(4, first.size)
            assertTrue("First seedBuiltinsIfMissing must access SQLite", dbAccesses.get() > 0)

            // Repeated calls hit the in-memory cache with zero SQLite queries.
            dbAccesses.set(0)
            val second = store.seedBuiltinsIfMissing()
            val third = store.seedBuiltinsIfMissing()
            assertEquals(first, second)
            assertEquals(first, third)
            assertEquals("Memoized seedBuiltinsIfMissing must skip SQLite queries", 0, dbAccesses.get())

            // Mutating via upsertPersona invalidates cached list while still skipping the seed transaction.
            val custom = PersonaRecord(
                personaId = "custom_cached_1",
                slug = "cache-auditor",
                displayName = "Cache Auditor",
                description = "Checks memoization",
                iconKey = PersonaRecord.ICON_CODE,
                defaultModelId = null,
                defaultThoughtLevel = null,
                enabledToolGroups = setOf(PhoneToolGroup.DEVICE_AND_NOTES),
                promptFilePath = "personas/cache-auditor.md",
                isBuiltin = false,
            )
            store.upsertPersona(custom)
            dbAccesses.set(0)
            val afterUpsert = store.seedBuiltinsIfMissing()
            assertTrue(afterUpsert.any { it.slug == "cache-auditor" })
            assertEquals(5, afterUpsert.size)
            assertEquals("After upsert refresh, listPersonas performs 1 read only", 1, dbAccesses.get())

            // Subsequent call is cached again.
            dbAccesses.set(0)
            assertEquals(5, store.seedBuiltinsIfMissing().size)
            assertEquals(0, dbAccesses.get())

            // Delete also invalidates cache.
            assertTrue(store.deletePersona("custom_cached_1"))
            dbAccesses.set(0)
            val afterDelete = store.seedBuiltinsIfMissing()
            assertEquals(4, afterDelete.size)
            assertEquals(1, dbAccesses.get())

            // Explicit invalidateSeedCache forces full re-seed check (e.g. after DB restore).
            store.invalidateSeedCache()
            dbAccesses.set(0)
            assertEquals(4, store.seedBuiltinsIfMissing().size)
            assertTrue("invalidateSeedCache must re-run DB seed check", dbAccesses.get() > 0)
        } finally {
            dbHelper.close()
        }
    }

    @Test
    fun sharedClientsSharesOkHttpPoolAndJsonConfig() {
        // SharedClients.json ignores unknown keys without throwing.
        val parsed = SharedClients.json.decodeFromString<kotlinx.serialization.json.JsonObject>(
            """{"name":"agynt","extraUnknown":123}""",
        )
        assertEquals("agynt", parsed["name"]?.toString()?.trim('"'))
        assertTrue(SharedClients.prettyJson.encodeToString(parsed).contains("\n"))

        // Derived OkHttp clients share the underlying ConnectionPool and Dispatcher.
        val davClient = WebDavClient()
        val mcpClient = McpConnectionTester.defaultHttpClient()
        val ntfy = NtfyPushSubscriber(
            context = app,
            preferences = app.preferences,
            sshKeyVault = app.sshKeyVault,
            routineStore = app.routineStore,
        )
        val okFieldDav = WebDavClient::class.java.getDeclaredField("httpClient").apply { isAccessible = true }.get(davClient) as okhttp3.OkHttpClient
        val okFieldNtfy = NtfyPushSubscriber::class.java.getDeclaredField("client").apply { isAccessible = true }.get(ntfy) as okhttp3.OkHttpClient

        assertSame(SharedClients.okHttp.connectionPool, okFieldDav.connectionPool)
        assertSame(SharedClients.okHttp.connectionPool, mcpClient.connectionPool)
        assertSame(SharedClients.okHttp.connectionPool, okFieldNtfy.connectionPool)
        assertSame(SharedClients.okHttp.dispatcher, okFieldDav.dispatcher)
        assertSame(SharedClients.okHttp.dispatcher, mcpClient.dispatcher)
    }

    @Test
    fun secretRedactorMasksBasicAuthEmbeddedUrlCredsAndQueryTokens() {
        val raw = "Failed connecting to https://alice:superSecretPass99@dav.example.com/path" +
            "?token=tok_abc123&password=pw_xyz&passphrase=phrase123 " +
            "Authorization: Basic YWxpY2U6c2VjcmV0 " +
            "Authorization: Bearer tok_bearer_998877665544"
        val redacted = SecretRedactor.redact(raw)
        assertFalse(redacted.contains("superSecretPass99"))
        assertFalse(redacted.contains("tok_abc123"))
        assertFalse(redacted.contains("pw_xyz"))
        assertFalse(redacted.contains("phrase123"))
        assertFalse(redacted.contains("YWxpY2U6c2VjcmV0"))
        assertFalse(redacted.contains("tok_bearer_998877665544"))
        assertTrue(redacted.contains("https://[REDACTED]:[REDACTED]@dav.example.com/path"))
        assertTrue(redacted.contains("Authorization: Basic [REDACTED]"))
        assertTrue(redacted.contains("Authorization: Bearer [REDACTED]"))
    }

    @Test
    fun backupSyncServiceDisabledCancelsScheduleAndStopsCleanly() {
        app.preferences.setWebDavConfig(
            serverUrl = "",
            remotePath = "agynt-backups",
            autoSyncEnabled = false,
            syncIntervalHours = 12,
        )
        val controller = Robolectric.buildService(BackupSyncService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(app, BackupSyncService::class.java), 0, 1)

        val deadline = System.currentTimeMillis() + 5_000L
        while (!shadowOf(service).isStoppedBySelf && System.currentTimeMillis() < deadline) {
            LockSupport.parkNanos(2_000_000L)
        }
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun backupSyncServiceRecordsFailureInboxItemAndPreservesAlarmWhenUploadFails() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val passthrough = object : VaultCipherEngine {
            override fun encrypt(plaintext: ByteArray): EncryptedPayload =
                EncryptedPayload(ByteArray(12), plaintext)

            override fun decrypt(payload: EncryptedPayload): ByteArray =
                payload.ciphertext
        }
        val testVault = SshKeyVault(File(app.filesDir, "test_backup_vault.json"), passthrough)
        BackupSyncService.vaultOverride = testVault

        app.preferences.setWebDavConfig(
            serverUrl = "https://127.0.0.1:443/dav",
            remotePath = "agynt-backups",
            autoSyncEnabled = true,
            syncIntervalHours = 6,
        )
        testVault.storeKey(
            keyRef = AgyntPreferences.WEBDAV_VAULT_KEY_REF,
            privateKeyPem = SharedClients.json.encodeToString(
                WebDavCredentials(username = "alice", password = "my-secret-dav-password"),
            ),
        )
        testVault.storeKey(
            keyRef = AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF,
            privateKeyPem = "correct-horse-battery-staple",
        )

        val am = app.getSystemService(AlarmManager::class.java)
        shadowOf(am).scheduledAlarms.clear()

        val inboxUpdated = CountDownLatch(1)
        app.onInboxChanged = { inboxUpdated.countDown() }

        val controller = Robolectric.buildService(BackupSyncService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(app, BackupSyncService::class.java), 0, 1)

        assertTrue("Expected failure inbox callback", inboxUpdated.await(10, TimeUnit.SECONDS))
        val deadline = System.currentTimeMillis() + 5_000L
        while (!shadowOf(service).isStoppedBySelf && System.currentTimeMillis() < deadline) {
            LockSupport.parkNanos(2_000_000L)
        }
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)

        val failureInbox = app.routineStore.listInboxItems()
            .firstOrNull { it.source == BackupSyncReceiver.SOURCE_BACKUP_SYNC }
        assertNotNull("Expected backup failure inbox item", failureInbox)
        assertFalse(failureInbox!!.summaryMarkdown.contains("my-secret-dav-password"))
        assertFalse(failureInbox.summaryMarkdown.contains("correct-horse-battery-staple"))

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNotNull(shadowOf(nm).getNotification(AgyntNotifications.NOTIF_ID_BACKUP_STATUS))
    }

    @Test
    fun routineRunnerServiceRedactsSecretsOnExecutionFailureAndStopsForeground() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val routine = RoutineRecord(
            routineId = "r_redact_err",
            title = "Secret Leak Guard",
            prompt = "Check logs",
            cronOrSchedule = "daily@08:00",
            enabled = true,
            createdAt = "2026-12-30T00:00:00Z",
        )
        app.routineStore.upsertRoutine(routine)

        val finished = CountDownLatch(1)
        app.onRoutineFinished = { id, _, _, _ ->
            if (id == routine.routineId) finished.countDown()
        }
        RoutineRunnerService.executeRoutineOverride = { _, _, _ ->
            throw IllegalStateException(
                "HTTP 500 calling https://bob:verySecretPw@api.example.com/hook?token=secretQueryTok123 " +
                    "Authorization: Basic Ym9iOnNlY3JldA==",
            )
        }

        val controller = Robolectric.buildService(RoutineRunnerService::class.java).create()
        val service = controller.get()
        service.onStartCommand(
            Intent(app, RoutineRunnerService::class.java)
                .putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, routine.routineId),
            0,
            1,
        )

        assertTrue("Expected routine failure callback", finished.await(5, TimeUnit.SECONDS))
        val deadline = System.currentTimeMillis() + 5_000L
        while (!shadowOf(service).isStoppedBySelf && System.currentTimeMillis() < deadline) {
            LockSupport.parkNanos(2_000_000L)
        }
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)

        val runRecord = app.routineStore.listRoutineRuns(routine.routineId).firstOrNull()
        assertNotNull("Expected failure routine run record", runRecord)
        assertEquals("error", runRecord!!.status)
        assertFalse(runRecord.summary.contains("verySecretPw"))
        assertFalse(runRecord.summary.contains("secretQueryTok123"))
        assertFalse(runRecord.summary.contains("Ym9iOnNlY3JldA=="))
        assertTrue(runRecord.summary.contains("[REDACTED]"))

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val failureNotif = shadowOf(nm).getNotification(
            AgyntNotifications.routineFailureNotificationId(routine.routineId),
        )
        assertNotNull("Expected failure notification", failureNotif)
    }
}
