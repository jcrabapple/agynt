package us.snakepit.agynt

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.io.File
import java.io.PrintWriter
import java.net.ServerSocket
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
class NtfyPushSubscriberTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: AgyntApp
    private lateinit var vault: SshKeyVault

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
        vault = SshKeyVault(
            vaultFile = File(tempFolder.root, "ntfy-vault.json"),
            cipherEngine = TestAesGcmCipherEngine(),
        )
    }

    @After
    fun tearDown() {
        app.onInboxChanged = null
        runBlocking { app.mcpInitJob.join() }
        app.onTerminate()
        app.dbHelper.close()
    }

    @Test
    fun stopCancelsActiveStreamingCallAndPreventsPostCancelAlertWrites() {
        val server = ServerSocket(0)
        val firstEventReceived = CountDownLatch(1)
        val clientConnected = CountDownLatch(1)
        val serverDone = CountDownLatch(1)

        val serverThread = Thread {
            try {
                server.accept().use { sock ->
                    clientConnected.countDown()
                    val reader = sock.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val out = PrintWriter(sock.getOutputStream(), true)
                    out.print("HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson\r\nTransfer-Encoding: chunked\r\n\r\n")
                    out.flush()
                    val msg1 = """{"id":"ev_1","time":1700000001,"event":"message","title":"First","message":"Hello"}""" + "\n"
                    out.print("${msg1.length.toString(16)}\r\n$msg1\r\n")
                    out.flush()

                    // Wait until client receives msg1 and calls stop(); then try to send msg2.
                    firstEventReceived.await(5, TimeUnit.SECONDS)
                    Thread.sleep(100)
                    runCatching {
                        val msg2 = """{"id":"ev_2","time":1700000002,"event":"message","title":"Second","message":"AfterStop"}""" + "\n"
                        out.print("${msg2.length.toString(16)}\r\n$msg2\r\n")
                        out.flush()
                    }
                }
            } catch (_: Throwable) {
            } finally {
                serverDone.countDown()
            }
        }
        serverThread.isDaemon = true
        serverThread.start()

        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .build()

        val subscriber = NtfyPushSubscriber(
            context = app,
            preferences = app.preferences,
            sshKeyVault = vault,
            routineStore = app.routineStore,
            onInboxUpdated = { firstEventReceived.countDown() },
            client = client,
            allowInsecureHttpForTest = true,
        )
        try {
            app.preferences.setNtfyConfig(
                enabled = true,
                serverUrl = "http://127.0.0.1:${server.localPort}",
                topic = "test-topic",
            )
            subscriber.syncWithPreferences()

            assertTrue(clientConnected.await(5, TimeUnit.SECONDS))
            assertTrue(firstEventReceived.await(5, TimeUnit.SECONDS))

            // Stopping must cancel the active OkHttp Call and prevent post-cancel alert writes.
            subscriber.stop()
            assertFalse(subscriber.isConnected.value)

            assertTrue(serverDone.await(5, TimeUnit.SECONDS))
            val items = app.routineStore.listInboxItems()
            assertEquals(1, items.size)
            assertEquals("First", items.first().title)
        } finally {
            subscriber.stop()
            runCatching { server.close() }
        }
    }

    @Test
    fun permanent4xxStopsInfiniteRetryAndSurfacesError() {
        val requestCount = AtomicInteger(0)
        val firstResponseServed = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    requestCount.incrementAndGet()
                    firstResponseServed.countDown()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(401)
                        .message("Unauthorized")
                        .body("unauthorized".toResponseBody("text/plain".toMediaType()))
                        .build()
                },
            )
            .build()

        val subscriber = NtfyPushSubscriber(
            context = app,
            preferences = app.preferences,
            sshKeyVault = vault,
            routineStore = app.routineStore,
            client = client,
        )
        subscriber.initialBackoffMs = 10L
        try {
            app.preferences.setNtfyConfig(
                enabled = true,
                serverUrl = "https://ntfy.example.com",
                topic = "locked-topic",
            )
            subscriber.syncWithPreferences()

            assertTrue(firstResponseServed.await(5, TimeUnit.SECONDS))
            val deadline = System.currentTimeMillis() + 2_000L
            while (subscriber.lastError.value == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            // Wait well past initialBackoffMs to prove permanent 401 does NOT loop/retry
            Thread.sleep(150)

            assertEquals(1, requestCount.get())
            assertFalse(subscriber.isConnected.value)
            assertNotNull(subscriber.lastError.value)
            assertTrue(subscriber.lastError.value!!.contains("401"))
        } finally {
            subscriber.stop()
        }
    }

    @Test
    fun ntfyNotificationIdsStayStrictlyIn40000To69999AndNeverOverlapPhoneTools() {
        val phoneToolRange = 70_000..79_999
        val ntfyIds = (0 until 1_000).map { NtfyPushSubscriber.notificationIdFor("alert_$it") }
        assertTrue(ntfyIds.all { it in 40_000..69_999 })
        assertTrue(ntfyIds.none { it in phoneToolRange })
    }

    @Test
    fun syncWithPreferencesAndSendTestAlertRejectInsecureAndLoopbackUrlsWithoutLeakingToken() = runBlocking {
        val listener = ServerSocket(0)
        val listenerConnected = CountDownLatch(1)
        val serverThread = Thread {
            try {
                listener.soTimeout = 1_000
                listener.accept().use {
                    listenerConnected.countDown()
                }
            } catch (_: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }

        val requestCount = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    requestCount.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("ok".toResponseBody("text/plain".toMediaType()))
                        .build()
                },
            )
            .build()

        vault.storeKey(AgyntPreferences.NTFY_VAULT_KEY_REF, "secret-ntfy-canary-token")

        val subscriber = NtfyPushSubscriber(
            context = app,
            preferences = app.preferences,
            sshKeyVault = vault,
            routineStore = app.routineStore,
            client = client,
        )
        subscriber.initialBackoffMs = 10L
        try {
            val disallowedUrls = listOf(
                "http://127.0.0.1:${listener.localPort}",
                "http://ntfy.example.com",
                "https://127.0.0.1:${listener.localPort}",
                "https://localhost:${listener.localPort}",
                "https://[::1]:${listener.localPort}",
                "https://169.254.169.254",
                "https://user:pass@ntfy.example.com",
                "https://ntfy.example.com?token=abc",
            )
            for (badUrl in disallowedUrls) {
                app.preferences.setNtfyConfig(
                    enabled = true,
                    serverUrl = badUrl,
                    topic = "canary-topic",
                )
                subscriber.syncWithPreferences()
                val deadline = System.currentTimeMillis() + 1_000L
                while (subscriber.lastError.value == null && System.currentTimeMillis() < deadline) {
                    Thread.sleep(10)
                }
                assertFalse("Expected disconnected for $badUrl", subscriber.isConnected.value)
                assertNotNull("Expected validation error for $badUrl", subscriber.lastError.value)
                assertEquals("No HTTP call should be issued for $badUrl", 0, requestCount.get())

                val testAlertResult = subscriber.sendTestAlert()
                assertTrue("Expected sendTestAlert failure for $badUrl", testAlertResult.isFailure)
                assertEquals("No HTTP call should be issued by sendTestAlert for $badUrl", 0, requestCount.get())
            }
            assertFalse(listenerConnected.await(200, TimeUnit.MILLISECONDS))
        } finally {
            subscriber.stop()
            runCatching { listener.close() }
            serverThread.join(1_000)
        }
    }
}
