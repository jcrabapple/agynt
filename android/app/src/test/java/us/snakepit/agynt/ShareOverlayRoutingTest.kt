package us.snakepit.agynt

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.ui.ShareDestination

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ShareOverlayRoutingTest {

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
    fun routedShareIntentCarriesShareIdPromptAndProjectTarget() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = MainActivity.createRoutedShareIntent(
            context = context,
            shareId = "shr_12345678",
            prompt = "Find the root cause of this stack trace.",
            projectId = "proj_api_server",
            useCurrentChat = false,
        )

        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals("shr_12345678", intent.getStringExtra(MainActivity.EXTRA_SHARE_ROUTE_SHARE_ID))
        assertEquals("Find the root cause of this stack trace.", intent.getStringExtra(MainActivity.EXTRA_SHARE_ROUTE_PROMPT))
        assertEquals("proj_api_server", intent.getStringExtra(MainActivity.EXTRA_SHARE_ROUTE_PROJECT_ID))
        assertFalse(intent.getBooleanExtra(MainActivity.EXTRA_SHARE_ROUTE_USE_CURRENT_CHAT, true))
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
