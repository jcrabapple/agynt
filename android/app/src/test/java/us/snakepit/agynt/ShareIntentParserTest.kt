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
import org.robolectric.annotation.Config
import us.snakepit.agynt.service.ShareContentCategory
import us.snakepit.agynt.service.ShareIntentParser

@RunWith(AgyntRobolectricTestRunner::class)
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
        assertEquals(ShareContentCategory.URL, payload.category)
    }

    @Test
    fun classifiesUrlsStackTracesCodeAndGeneralText() {
        assertEquals(
            ShareContentCategory.URL,
            ShareIntentParser.classify("https://github.com/jcrabapple/agynt/pull/42"),
        )
        assertEquals(
            ShareContentCategory.URL,
            ShareIntentParser.classify("Check this PR https://github.com/jcrabapple/agynt/pull/42", "PR #42"),
        )
        assertEquals(
            ShareContentCategory.STACK_TRACE_OR_CODE,
            ShareIntentParser.classify(
                """
                NullPointerException in ShareIntentParser.kt:91
                  at dev.agynt.share.ShareIntentParser.extract(ShareIntentParser.kt:91)
                  at dev.agynt.share.ShareActivity.onCreate(ShareActivity.kt:44)
                """.trimIndent(),
            ),
        )
        assertEquals(
            ShareContentCategory.STACK_TRACE_OR_CODE,
            ShareIntentParser.classify(
                """
                Traceback (most recent call last):
                  File "app.py", line 12, in <module>
                ValueError: invalid literal
                """.trimIndent(),
            ),
        )
        assertEquals(
            ShareContentCategory.STACK_TRACE_OR_CODE,
            ShareIntentParser.classify(
                """
                fun greet(name: String): String {
                    return "Hello, ${'$'}name"
                }
                """.trimIndent(),
            ),
        )
        assertEquals(
            ShareContentCategory.GENERAL_TEXT,
            ShareIntentParser.classify("Remember to pick up coffee beans and review Q2 notes tomorrow."),
        )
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
