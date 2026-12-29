package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import us.snakepit.agynt.runtime.AgyAuthFlow
import us.snakepit.agynt.runtime.SecretRedactor

class AgyAuthFlowTest {

    @Test
    fun parsesGoogleOauthUrlStrippingAnsiSequences() {
        val raw = "\u001B[36mOpen this URL in your browser:\u001B[0m\n" +
            "  \u001B[4mhttps://accounts.google.com/o/oauth2/v2/auth?client_id=123&scope=openid\u001B[0m\n" +
            "Paste the authorization code:"
        assertEquals(
            "https://accounts.google.com/o/oauth2/v2/auth?client_id=123&scope=openid",
            AgyAuthFlow.parseAuthUrl(raw),
        )
    }

    @Test
    fun ignoresNonAuthUrls() {
        val noise = "Docs: https://antigravity.google/docs/cli and https://example.com/hello"
        assertNull(AgyAuthFlow.parseAuthUrl(noise))
    }

    @Test
    fun redactorMasksSensitiveTokens() {
        val sample = "Authorization: Bearer ya29.a0AfH6SMC_1234567890 AIzaSyD12345678901234567890123456 API_KEY=supersecret"
        val redacted = SecretRedactor.redact(sample)
        assertEquals(
            "Authorization: Bearer [REDACTED] [REDACTED_API_KEY] API_KEY=[REDACTED]",
            redacted,
        )
    }
}
