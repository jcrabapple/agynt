package us.snakepit.agynt

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.ui.ShareDestination

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ShareOverlayRoutingTest {

    @Before
    fun setUp() {
        RoutedShareHandoffStore.clear()
    }

    @After
    fun tearDown() {
        RoutedShareHandoffStore.clear()
    }

    @Test
    fun manifestDeclaresShareOverlayActivityExcludedFromRecentsForSendIntents() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pm = context.packageManager

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage(context.packageName)
        }
        val sendMatches = pm.queryIntentActivities(sendIntent, PackageManager.MATCH_DEFAULT_ONLY)
        val overlayMatch = sendMatches.firstOrNull { it.activityInfo.name == ShareOverlayActivity::class.java.name }
        assertNotNull("ShareOverlayActivity must handle ACTION_SEND", overlayMatch)
        assertTrue(
            "ShareOverlayActivity must set excludeFromRecents=true",
            (overlayMatch!!.activityInfo.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS) != 0,
        )

        val multiIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            setPackage(context.packageName)
        }
        val multiMatches = pm.queryIntentActivities(multiIntent, PackageManager.MATCH_DEFAULT_ONLY)
        assertTrue(
            "ShareOverlayActivity must handle ACTION_SEND_MULTIPLE",
            multiMatches.any { it.activityInfo.name == ShareOverlayActivity::class.java.name },
        )

        val processTextIntent = Intent(Intent.ACTION_PROCESS_TEXT).apply {
            type = "text/plain"
            setPackage(context.packageName)
        }
        val processTextMatches = pm.queryIntentActivities(processTextIntent, PackageManager.MATCH_DEFAULT_ONLY)
        val processTextMatch = processTextMatches.firstOrNull { it.activityInfo.name == ShareOverlayActivity::class.java.name }
        assertNotNull("ShareOverlayActivity must handle ACTION_PROCESS_TEXT", processTextMatch)
        assertTrue(
            "ShareOverlayActivity must set excludeFromRecents=true for ACTION_PROCESS_TEXT",
            (processTextMatch!!.activityInfo.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS) != 0,
        )
        assertEquals("Ask Agynt", processTextMatch.loadLabel(pm).toString())
    }

    @Test
    fun processTextIncompleteOnboardingHandoffAndReplaceResultIntent() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val payload = PendingSharePayload(
            text = "Draft text needing setup first",
            mimeType = "text/plain",
            isProcessText = true,
            isReadOnly = false,
        )
        val handoff = ShareOverlayActivity.buildIncompleteOnboardingHandoffIntent(
            context = context,
            payload = payload,
            sourceAction = Intent.ACTION_PROCESS_TEXT,
            sourceType = "text/plain",
        )
        assertEquals(MainActivity::class.java.name, handoff.component?.className)
        assertEquals(Intent.ACTION_SEND, handoff.action)
        assertEquals("Draft text needing setup first", handoff.getStringExtra(Intent.EXTRA_TEXT))

        val replaceResult = ShareOverlayActivity.buildReplaceSelectionResultIntent("Polished replacement text")
        assertEquals("Polished replacement text", replaceResult.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString())
    }

    @Test
    fun incompleteOnboardingHandoffForwardsOnlySafeContentUrisWithReadGrant() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val safeUri = Uri.parse("content://com.android.browser.provider/items/42")
        val unsafeFileUri = Uri.parse("file:///data/user/0/secret.txt")
        val ownProviderUri = Uri.parse("content://${context.packageName}.fileprovider/cache/leak.txt")

        val payload = PendingSharePayload(
            text = "https://github.com/jcrabapple/agynt/issues/412",
            subject = "Issue #412",
            mimeType = "text/plain",
            uris = listOf(safeUri, unsafeFileUri, ownProviderUri),
        )

        val handoff = ShareOverlayActivity.buildIncompleteOnboardingHandoffIntent(
            context = context,
            payload = payload,
            sourceAction = Intent.ACTION_SEND_MULTIPLE,
            sourceType = "*/*",
        )

        assertEquals(MainActivity::class.java.name, handoff.component?.className)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, handoff.action)
        assertEquals("https://github.com/jcrabapple/agynt/issues/412", handoff.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals("Issue #412", handoff.getStringExtra(Intent.EXTRA_SUBJECT))
        assertTrue((handoff.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

        @Suppress("DEPRECATION")
        val forwardedUris = handoff.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        assertEquals(listOf(safeUri), forwardedUris)
        assertNotNull(handoff.clipData)
        assertEquals(1, handoff.clipData!!.itemCount)
        assertEquals(safeUri, handoff.clipData!!.getItemAt(0).uri)
    }

    @Test
    fun routedShareIntentCarriesOpaqueOneTimeTokenOnly() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = MainActivity.createRoutedShareIntent(
            context = context,
            shareId = "shr_12345678",
            prompt = "Find the root cause of this stack trace.",
            projectId = "proj_api_server",
            useCurrentChat = false,
        )

        assertEquals(MainActivity::class.java.name, intent.component?.className)
        val token = intent.getStringExtra(MainActivity.EXTRA_SHARE_ROUTE_TOKEN)
        assertNotNull("Routed share intent must carry an opaque one-time token", token)
        assertTrue(token!!.isNotBlank())
        assertEquals(setOf(MainActivity.EXTRA_SHARE_ROUTE_TOKEN), intent.extras?.keySet())

        val consumed = RoutedShareHandoffStore.consume(token)
        assertEquals(
            PendingRoutedShare(
                shareId = "shr_12345678",
                prompt = "Find the root cause of this stack trace.",
                projectId = "proj_api_server",
                useCurrentChat = false,
            ),
            consumed,
        )
        assertNull("Token must be single-use", RoutedShareHandoffStore.consume(token))
    }

    @Test
    @Config(application = AgyntApp::class, sdk = [34])
    fun mainActivityIgnoresSpoofedRawShareRouteExtrasInOnCreateAndOnNewIntent() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val spoofedCreateIntent = Intent().apply {
            setClassName(app.packageName, MainActivity::class.java.name)
            putExtra("us.snakepit.agynt.extra.SHARE_ROUTE_SHARE_ID", "shr_spoofed")
            putExtra("us.snakepit.agynt.extra.SHARE_ROUTE_PROMPT", "PING_MARKER_TEST_ON_CREATE")
            putExtra("us.snakepit.agynt.extra.SHARE_ROUTE_PROJECT_ID", "proj_spoofed")
            putExtra("us.snakepit.agynt.extra.SHARE_ROUTE_USE_CURRENT_CHAT", true)
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, spoofedCreateIntent).create()
        try {
            val createState = Bundle()
            controller.saveInstanceState(createState)
            assertNull(createState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROMPT))
            assertNull(createState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_ID))
            assertNull(createState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROJECT_ID))

            val spoofedNewIntent = Intent().apply {
                setClassName(app.packageName, MainActivity::class.java.name)
                putExtra("us.snakepit.agynt.extra.SHARE_ROUTE_SHARE_ID", "shr_spoofed_new")
                putExtra("us.snakepit.agynt.extra.SHARE_ROUTE_PROMPT", "PING_MARKER_TEST_ON_NEW_INTENT")
                putExtra("us.snakepit.agynt.extra.SHARE_ROUTE_PROJECT_ID", "proj_spoofed_new")
                putExtra("us.snakepit.agynt.extra.SHARE_ROUTE_USE_CURRENT_CHAT", true)
            }
            controller.newIntent(spoofedNewIntent)

            val newIntentState = Bundle()
            controller.saveInstanceState(newIntentState)
            assertNull(newIntentState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROMPT))
            assertNull(newIntentState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_ID))
            assertNull(newIntentState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROJECT_ID))
        } finally {
            controller.destroy()
            ShadowLooper.idleMainLooper()
            cleanupAgyntApp(app)
        }
    }

    @Test
    @Config(application = AgyntApp::class, sdk = [34])
    fun mainActivityIgnoresUnknownShareRouteTokensInOnCreateAndOnNewIntent() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val unknownCreateIntent = Intent().apply {
            setClassName(app.packageName, MainActivity::class.java.name)
            putExtra(MainActivity.EXTRA_SHARE_ROUTE_TOKEN, "forged-token-on-create")
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, unknownCreateIntent).create()
        try {
            assertFalse(controller.get().intent.hasExtra(MainActivity.EXTRA_SHARE_ROUTE_TOKEN))
            val createState = Bundle()
            controller.saveInstanceState(createState)
            assertNull(createState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROMPT))

            val unknownNewIntent = Intent().apply {
                setClassName(app.packageName, MainActivity::class.java.name)
                putExtra(MainActivity.EXTRA_SHARE_ROUTE_TOKEN, "forged-token-on-new-intent")
            }
            controller.newIntent(unknownNewIntent)
            assertFalse(unknownNewIntent.hasExtra(MainActivity.EXTRA_SHARE_ROUTE_TOKEN))

            val newIntentState = Bundle()
            controller.saveInstanceState(newIntentState)
            assertNull(newIntentState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROMPT))
        } finally {
            controller.destroy()
            ShadowLooper.idleMainLooper()
            cleanupAgyntApp(app)
        }
    }

    @Test
    @Config(application = AgyntApp::class, sdk = [34])
    fun mainActivityAcceptsLegitimateRoutedShareOnceAndRejectsReplay() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val legitimateIntent = MainActivity.createRoutedShareIntent(
            context = app,
            shareId = "shr_legit_1",
            prompt = "Summarize this error log.",
            projectId = "proj_api_server",
            useCurrentChat = true,
        )
        val originalToken = legitimateIntent.getStringExtra(MainActivity.EXTRA_SHARE_ROUTE_TOKEN)
        assertNotNull(originalToken)

        val controller1 = Robolectric.buildActivity(MainActivity::class.java, legitimateIntent).create()
        try {
            assertFalse(controller1.get().intent.hasExtra(MainActivity.EXTRA_SHARE_ROUTE_TOKEN))
            val state1 = Bundle()
            controller1.saveInstanceState(state1)
            assertEquals("shr_legit_1", state1.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_ID))
            assertEquals("Summarize this error log.", state1.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROMPT))
            assertEquals("proj_api_server", state1.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROJECT_ID))
            assertTrue(state1.getBoolean(MainActivity.STATE_PENDING_SHARE_ROUTE_USE_CURRENT_CHAT, false))

            // Replay of the already-consumed token via onCreate must be ignored.
            val replayCreateIntent = Intent(app, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_SHARE_ROUTE_TOKEN, originalToken)
            }
            val controller2 = Robolectric.buildActivity(MainActivity::class.java, replayCreateIntent).create()
            try {
                val replayCreateState = Bundle()
                controller2.saveInstanceState(replayCreateState)
                assertNull(replayCreateState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROMPT))

                // Replay via onNewIntent must also be ignored.
                val replayNewIntent = Intent(app, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_SHARE_ROUTE_TOKEN, originalToken)
                }
                controller2.newIntent(replayNewIntent)
                val replayNewState = Bundle()
                controller2.saveInstanceState(replayNewState)
                assertNull(replayNewState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROMPT))

                // A fresh legitimate handoff delivered via onNewIntent must succeed once.
                val freshNewIntent = MainActivity.createRoutedShareIntent(
                    context = app,
                    shareId = "shr_legit_2",
                    prompt = "Inspect the failing test.",
                    projectId = null,
                    useCurrentChat = false,
                )
                val freshToken = freshNewIntent.getStringExtra(MainActivity.EXTRA_SHARE_ROUTE_TOKEN)
                assertNotNull(freshToken)
                controller2.newIntent(freshNewIntent)
                assertFalse(freshNewIntent.hasExtra(MainActivity.EXTRA_SHARE_ROUTE_TOKEN))

                val freshState = Bundle()
                controller2.saveInstanceState(freshState)
                assertEquals("shr_legit_2", freshState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_ID))
                assertEquals("Inspect the failing test.", freshState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROMPT))
                assertNull(freshState.getString(MainActivity.STATE_PENDING_SHARE_ROUTE_PROJECT_ID))
                assertFalse(freshState.getBoolean(MainActivity.STATE_PENDING_SHARE_ROUTE_USE_CURRENT_CHAT, true))

                assertNull("Fresh token must not be replayable", RoutedShareHandoffStore.consume(freshToken))
            } finally {
                controller2.destroy()
                ShadowLooper.idleMainLooper()
            }
        } finally {
            controller1.destroy()
            ShadowLooper.idleMainLooper()
            cleanupAgyntApp(app)
        }
    }

    @Test
    fun routedShareHandoffStoreExpiresStaleEntriesAndBoundsCapacity() {
        var nowMs = 1_000L
        val store = RoutedShareHandoffStore(
            clockMs = { nowMs },
            ttlMs = 60_000L,
            maxEntries = 2,
        )

        val payload1 = PendingRoutedShare("s1", "prompt 1", null, false)
        val payload2 = PendingRoutedShare("s2", "prompt 2", "p2", true)
        val payload3 = PendingRoutedShare("s3", "prompt 3", "p3", false)

        val token1 = store.register(payload1)
        nowMs += 10_000L
        val token2 = store.register(payload2)
        nowMs += 10_000L
        // Exceeding maxEntries (2) must evict the oldest entry (token1).
        val token3 = store.register(payload3)

        assertNull("Oldest entry should be evicted when capacity is exceeded", store.consume(token1))
        assertEquals(payload2, store.consume(token2))
        assertNull("Consumed entry must not be replayable", store.consume(token2))

        // Advance past TTL for token3 (registered at 21_000L, TTL 60_000L -> expires at 81_000L).
        nowMs = 81_000L
        assertNull("Expired entry must not be consumable", store.consume(token3))
    }

    private fun cleanupAgyntApp(app: AgyntApp) {
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
    }

    @Test
    fun shareDestinationsFormatLocalSshAndCloudLabels() {
        val sshProject = PinnedProjectRecord(
            projectId = "proj_1",
            targetType = PinnedProjectRecord.TARGET_REMOTE_SSH,
            hostId = "host_1",
            label = "api-server",
            workspacePath = "/srv/api-server",
            lastUsedAt = "2026-12-30T10:00:00Z",
        )
        val cloudProject = PinnedProjectRecord(
            projectId = "proj_2",
            targetType = PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT,
            hostId = null,
            label = "web-app",
            workspacePath = "web-app",
            lastUsedAt = "2026-12-30T10:00:00Z",
        )

        assertEquals("Local Chat", ShareDestination.LocalChat.chipLabel)
        assertEquals("Local Chat", ShareDestination.LocalChat.sendTargetLabel)
        assertNull(ShareDestination.LocalChat.projectId)

        val sshDest = ShareDestination.PinnedProject(sshProject)
        assertEquals("api-server · SSH", sshDest.chipLabel)
        assertEquals("api-server", sshDest.sendTargetLabel)
        assertEquals("proj_1", sshDest.projectId)

        val cloudDest = ShareDestination.PinnedProject(cloudProject)
        assertEquals("web-app · Cloud", cloudDest.chipLabel)
        assertEquals("web-app", cloudDest.sendTargetLabel)
        assertEquals("proj_2", cloudDest.projectId)
    }
}
