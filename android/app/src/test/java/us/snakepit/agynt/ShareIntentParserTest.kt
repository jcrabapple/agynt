package us.snakepit.agynt

import android.app.Application
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import us.snakepit.agynt.service.ShareIntentParser

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ShareIntentParserTest {

    @Test
    fun extractsTextSubjectAndSafeContentUris() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Cool Article")
            putExtra(Intent.EXTRA_TEXT, "https://example.com/post")
            putExtra(Intent.EXTRA_STREAM, Uri.parse("content://com.android.browser.provider/items/1"))
        }

        val payload = ShareIntentParser.extract(intent)
        assertNotNull(payload)
        assertEquals("Cool Article\n\nhttps://example.com/post", payload!!.formattedText())
        assertEquals(1, payload.uris.size)
    }

    @Test
    fun rejectsUnsafeSchemesUserInfoPortsAndOwnAuthority() {
        assertFalse(ShareIntentParser.isAllowedSharedUri(Uri.parse("file:///data/user/0/secret")))
        assertFalse(ShareIntentParser.isAllowedSharedUri(Uri.parse("content://user@evil.provider/1")))
        assertFalse(ShareIntentParser.isAllowedSharedUri(Uri.parse("content://evil.provider:8080/1")))
        assertFalse(ShareIntentParser.isAllowedSharedUri(Uri.parse("content://us.snakepit.agynt.fileprovider/cache/x")))
        assertFalse(ShareIntentParser.isAllowedSharedUri(Uri.parse("content://us.snakepit.agynt.debug.fileprovider/cache/x")))
        assertTrue(ShareIntentParser.isAllowedSharedUri(Uri.parse("content://com.google.android.apps.docs.storage/document/1")))
    }
}
