package us.snakepit.agynt

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.security.EncryptedPayload
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.security.VaultCipherEngine
import us.snakepit.agynt.service.NtfyPushSubscriber
import us.snakepit.agynt.service.UnifiedPushManager
import us.snakepit.agynt.service.UnifiedPushReceiver
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class UnifiedPushReceiverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: AgyntApp
    private val receiver = UnifiedPushReceiver()

    private class TestAesGcmCipherEngine : VaultCipherEngine {
        private val secretKey: SecretKey = KeyGenerator.getInstance("AES").apply {
            init(256, SecureRandom())
        }.generateKey()

        override fun encrypt(plaintext: ByteArray): EncryptedPayload {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            return EncryptedPayload(iv = cipher.iv, ciphertext = cipher.doFinal(plaintext))
        }

        override fun decrypt(payload: EncryptedPayload): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, payload.iv))
            return cipher.doFinal(payload.ciphertext)
        }
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.preferences.clearUpRegistration(dismissAutoConfig = true)
        UnifiedPushReceiver.resetDedupeCacheForTesting(app)
        UnifiedPushReceiver.clockMs = { System.currentTimeMillis() }
    }

    @After
    fun tearDown() {
        app.onInboxChanged = null
        UnifiedPushReceiver.resetDedupeCacheForTesting(app)
        UnifiedPushReceiver.clockMs = { System.currentTimeMillis() }
        runBlocking { app.mcpInitJob.join() }
        app.onTerminate()
        app.dbHelper.close()
    }

    @Test
    fun rejectsAllActionsWhenTokenMissingBlankOrMismatched() {
        val expectedToken = app.preferences.getOrCreateUpToken()
        app.preferences.setUpPendingRegistration(UnifiedPushManager.NTFY_PACKAGE)
        app.preferences.saveUpEndpoint(
            endpoint = "https://ntfy.sh/legitTopic?up=1",
            serverUrl = "https://ntfy.sh",
            topic = "legitTopic",
        )

        val invalidTokens = listOf<String?>(null, "", "   ", "wrong-token", "${expectedToken}x")
        for (badToken in invalidTokens) {
            val endpointIntent = Intent(UnifiedPushReceiver.ACTION_NEW_ENDPOINT)
                .putExtra(UnifiedPushReceiver.EXTRA_ENDPOINT, "https://evil.example/hijacked?up=1")
            if (badToken != null) endpointIntent.putExtra(UnifiedPushReceiver.EXTRA_TOKEN, badToken)
            receiver.onReceive(app, endpointIntent)
            assertEquals("https://ntfy.sh/legitTopic?up=1", app.preferences.upEndpoint.value)

            val msgIntent = Intent(UnifiedPushReceiver.ACTION_MESSAGE)
                .putExtra(UnifiedPushReceiver.EXTRA_MESSAGE, "AGYNT_INERT_PUSH_MARKER")
            if (badToken != null) msgIntent.putExtra(UnifiedPushReceiver.EXTRA_TOKEN, badToken)
            receiver.onReceive(app, msgIntent)
            assertTrue(app.routineStore.listInboxItems().isEmpty())

            val failIntent = Intent(UnifiedPushReceiver.ACTION_REGISTRATION_FAILED)
                .putExtra(UnifiedPushReceiver.EXTRA_REASON, "spoofed failure")
            if (badToken != null) failIntent.putExtra(UnifiedPushReceiver.EXTRA_TOKEN, badToken)
            receiver.onReceive(app, failIntent)
            assertNull(app.preferences.upRegistrationError.value)

            val unregIntent = Intent(UnifiedPushReceiver.ACTION_UNREGISTERED)
            if (badToken != null) unregIntent.putExtra(UnifiedPushReceiver.EXTRA_TOKEN, badToken)
            receiver.onReceive(app, unregIntent)
            assertEquals("https://ntfy.sh/legitTopic?up=1", app.preferences.upEndpoint.value)
            assertEquals(UnifiedPushManager.NTFY_PACKAGE, app.preferences.upDistributorPackage.value)
        }
    }

    @Test
    fun rejectsBroadcastsWhenUnregisteredOrMissingDistributor() {
        // Unregistered: no token, no distributor
        app.preferences.clearUpRegistration(dismissAutoConfig = true)
        val unregisteredEndpoint = Intent(UnifiedPushReceiver.ACTION_NEW_ENDPOINT)
            .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, "unregistered-arbitrary-token")
            .putExtra(UnifiedPushReceiver.EXTRA_ENDPOINT, "https://ntfy.sh/unregistered?up=1")
        receiver.onReceive(app, unregisteredEndpoint)
        assertNull(app.preferences.upEndpoint.value)

        val unregisteredMsg = Intent(UnifiedPushReceiver.ACTION_MESSAGE)
            .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, "unregistered-arbitrary-token")
            .putExtra(UnifiedPushReceiver.EXTRA_MESSAGE, "spoofed")
        receiver.onReceive(app, unregisteredMsg)
        assertTrue(app.routineStore.listInboxItems().isEmpty())

        // Token exists, but distributor package is not registered
        val token = app.preferences.getOrCreateUpToken()
        assertNull(app.preferences.upDistributorPackage.value)
        val noDistributorEndpoint = Intent(UnifiedPushReceiver.ACTION_NEW_ENDPOINT)
            .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, token)
            .putExtra(UnifiedPushReceiver.EXTRA_ENDPOINT, "https://ntfy.sh/noDistributor?up=1")
        receiver.onReceive(app, noDistributorEndpoint)
        assertNull(app.preferences.upEndpoint.value)

        val noDistributorMsg = Intent(UnifiedPushReceiver.ACTION_MESSAGE)
            .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, token)
            .putExtra(UnifiedPushReceiver.EXTRA_MESSAGE, "spoofed without distributor")
        receiver.onReceive(app, noDistributorMsg)
        assertTrue(app.routineStore.listInboxItems().isEmpty())
    }

    @Test
    fun acceptsValidMatchingTokenAndRejectsInsecureEndpoints() {
        val expectedToken = app.preferences.getOrCreateUpToken()
        app.preferences.setUpPendingRegistration(UnifiedPushManager.NTFY_PACKAGE)

        // Even with a valid token, cleartext/loopback endpoints must be rejected
        val insecureEndpointIntent = Intent(UnifiedPushReceiver.ACTION_NEW_ENDPOINT)
            .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, expectedToken)
            .putExtra(UnifiedPushReceiver.EXTRA_ENDPOINT, "http://127.0.0.1:18080/agynt-inert-marker")
        receiver.onReceive(app, insecureEndpointIntent)
        assertNull(app.preferences.upEndpoint.value)
        assertEquals("Unrecognized UnifiedPush endpoint received.", app.preferences.upRegistrationError.value)

        // Valid HTTPS endpoint succeeds
        val validEndpointIntent = Intent(UnifiedPushReceiver.ACTION_NEW_ENDPOINT)
            .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, expectedToken)
            .putExtra(UnifiedPushReceiver.EXTRA_ENDPOINT, "https://ntfy.sh/upValidTopic?up=1")
        receiver.onReceive(app, validEndpointIntent)
        assertEquals("https://ntfy.sh/upValidTopic?up=1", app.preferences.upEndpoint.value)
        assertEquals("https://ntfy.sh", app.preferences.ntfyServerUrl.value)
        assertEquals("upValidTopic", app.preferences.ntfyTopic.value)
        assertNull(app.preferences.upRegistrationError.value)

        // Valid message succeeds
        val inboxLatch = CountDownLatch(1)
        app.onInboxChanged = { inboxLatch.countDown() }
        val validMessageIntent = Intent(UnifiedPushReceiver.ACTION_MESSAGE)
            .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, expectedToken)
            .putExtra(UnifiedPushReceiver.EXTRA_MESSAGE, """{"title":"Build","message":"Tests green"}""")
        receiver.onReceive(app, validMessageIntent)
        assertTrue(inboxLatch.await(5, TimeUnit.SECONDS))
        val items = app.routineStore.listInboxItems()
        assertEquals(1, items.size)
        assertEquals("Build", items.first().title)
        assertEquals("Tests green", items.first().summaryMarkdown)

        // Valid registration failed updates error
        val validFailedIntent = Intent(UnifiedPushReceiver.ACTION_REGISTRATION_FAILED)
            .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, expectedToken)
            .putExtra(UnifiedPushReceiver.EXTRA_REASON, "Quota exceeded")
        receiver.onReceive(app, validFailedIntent)
        assertEquals("Quota exceeded", app.preferences.upRegistrationError.value)

        // Valid unregistered clears state
        val validUnregisteredIntent = Intent(UnifiedPushReceiver.ACTION_UNREGISTERED)
            .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, expectedToken)
        receiver.onReceive(app, validUnregisteredIntent)
        assertNull(app.preferences.upEndpoint.value)
        assertNull(app.preferences.upDistributorPackage.value)
    }

    @Test
    fun sendTestAlertOmitsBearerTokenForUnifiedPushAndValidatesEndpoint() = runTest {
        val vault = SshKeyVault(
            vaultFile = File(tempFolder.root, "vault.json"),
            cipherEngine = TestAesGcmCipherEngine(),
        )
        vault.storeKey(
            keyRef = AgyntPreferences.NTFY_VAULT_KEY_REF,
            privateKeyPem = "secret-ntfy-bearer-token",
            passphrase = null,
            publicKeyOpenSsh = "",
        )

        val capturedRequests = mutableListOf<Request>()
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedRequests.add(req)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("ok".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()

        val subscriber = NtfyPushSubscriber(
            context = app,
            preferences = app.preferences,
            sshKeyVault = vault,
            routineStore = app.routineStore,
            client = fakeClient,
        )

        // 1. Valid UnifiedPush endpoint must NOT receive Authorization header
        app.preferences.saveUpEndpoint(
            endpoint = "https://ntfy.sh/upCapToken123?up=1",
            serverUrl = "https://ntfy.sh",
            topic = "upCapToken123",
        )
        val upResult = subscriber.sendTestAlert()
        assertTrue(upResult.isSuccess)
        assertEquals(1, capturedRequests.size)
        assertEquals("https://ntfy.sh/upCapToken123?up=1", capturedRequests[0].url.toString())
        assertNull(capturedRequests[0].header("Authorization"))

        // 2. Legacy/invalid cleartext loopback endpoint must be rejected before network I/O
        app.preferences.saveUpEndpoint(
            endpoint = "http://127.0.0.1:18080/agynt-inert-marker",
            serverUrl = "http://127.0.0.1:18080",
            topic = "agynt-inert-marker",
        )
        val invalidUpResult = subscriber.sendTestAlert()
        assertTrue(invalidUpResult.isFailure)
        assertEquals(1, capturedRequests.size)

        // 3. Direct ntfy test alert (no UnifiedPush endpoint) still attaches Bearer token
        app.preferences.clearUpRegistration(dismissAutoConfig = true)
        app.preferences.setNtfyConfig(
            enabled = true,
            serverUrl = "https://ntfy.sh",
            topic = "direct-topic",
        )
        val directResult = subscriber.sendTestAlert()
        assertTrue(directResult.isSuccess)
        assertEquals(2, capturedRequests.size)
        assertEquals("https://ntfy.sh/direct-topic", capturedRequests[1].url.toString())
        assertEquals("Bearer secret-ntfy-bearer-token", capturedRequests[1].header("Authorization"))
    }

    @Test
    fun deduplicatesRedeliveredMessagesAcrossStringBytesAndSimulatedRestart() {
        val expectedToken = app.preferences.getOrCreateUpToken()
        app.preferences.setUpPendingRegistration(UnifiedPushManager.NTFY_PACKAGE)
        app.preferences.saveUpEndpoint(
            endpoint = "https://ntfy.sh/dedupeTopic?up=1",
            serverUrl = "https://ntfy.sh",
            topic = "dedupeTopic",
        )

        val inboxEvents = AtomicInteger(0)
        var firstLatch = CountDownLatch(1)
        app.onInboxChanged = {
            inboxEvents.incrementAndGet()
            firstLatch.countDown()
        }

        // 1. Ntfy JSON envelope with explicit id delivered twice -> single inbox item
        val envelope = """{"id":"msg_abc_1","time":1700000000,"event":"message","title":"Deploy","message":"v1.2 live"}"""
        receiver.onReceive(
            app,
            Intent(UnifiedPushReceiver.ACTION_MESSAGE)
                .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, expectedToken)
                .putExtra(UnifiedPushReceiver.EXTRA_MESSAGE, envelope),
        )
        assertTrue(firstLatch.await(5, TimeUnit.SECONDS))

        // Redeliver same message via EXTRA_BYTES_MESSAGE
        receiver.onReceive(
            app,
            Intent(UnifiedPushReceiver.ACTION_MESSAGE)
                .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, expectedToken)
                .putExtra(UnifiedPushReceiver.EXTRA_BYTES_MESSAGE, envelope.toByteArray(StandardCharsets.UTF_8)),
        )

        // Simulate process restart by clearing in-memory cache while preserving persisted prefs
        UnifiedPushReceiver.resetDedupeCacheForTesting(app, clearPrefs = false)
        receiver.onReceive(
            app,
            Intent(UnifiedPushReceiver.ACTION_MESSAGE)
                .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, expectedToken)
                .putExtra(UnifiedPushReceiver.EXTRA_MESSAGE, envelope),
        )

        // 2. Plain JSON without explicit id delivered via string then bytes -> single inbox item
        val secondLatch = CountDownLatch(1)
        firstLatch = secondLatch
        val plainJson = """{"title":"CI","message":"All green"}"""
        receiver.onReceive(
            app,
            Intent(UnifiedPushReceiver.ACTION_MESSAGE)
                .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, expectedToken)
                .putExtra(UnifiedPushReceiver.EXTRA_MESSAGE, plainJson),
        )
        assertTrue(secondLatch.await(5, TimeUnit.SECONDS))

        receiver.onReceive(
            app,
            Intent(UnifiedPushReceiver.ACTION_MESSAGE)
                .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, expectedToken)
                .putExtra(UnifiedPushReceiver.EXTRA_BYTES_MESSAGE, plainJson.toByteArray(StandardCharsets.UTF_8)),
        )

        // 3. Distinct third message arrives -> waits for background queue to flush everything prior too
        val thirdLatch = CountDownLatch(1)
        firstLatch = thirdLatch
        receiver.onReceive(
            app,
            Intent(UnifiedPushReceiver.ACTION_MESSAGE)
                .putExtra(UnifiedPushReceiver.EXTRA_TOKEN, expectedToken)
                .putExtra(UnifiedPushReceiver.EXTRA_MESSAGE, """{"id":"msg_abc_3","time":1700000001,"event":"message","title":"Alert","message":"Disk 80%"}"""),
        )
        assertTrue(thirdLatch.await(5, TimeUnit.SECONDS))

        val items = app.routineStore.listInboxItems()
        assertEquals(3, items.size)
        assertEquals(3, inboxEvents.get())
        assertEquals(setOf("Deploy", "CI", "Alert"), items.map { it.title }.toSet())
    }
}
