package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.accessibility.AccessibilityTreeFormatter
import us.snakepit.agynt.accessibility.AndroidPackageNameValidator
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.SensitiveUiActionDetector
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.runtime.SecretRedactor

class Wave6HardeningTest {

    @Test
    fun accessibilityToolGroupIsOffByDefault() {
        assertFalse(PhoneToolGroup.ACCESSIBILITY in AgyntPreferences.DEFAULT_TOOL_GROUPS)
    }

    @Test
    fun redactsPrivateKeysTokensAndHeaders() {
        val sample = buildString {
            appendLine("Authorization: Bearer abcdef1234567890SECRET")
            appendLine("AIzaSyFakeKeyValue1234567890abcdef")
            appendLine("ya29.a0FakeOAuthTokenValue")
            appendLine("sk-1234567890abcdefghijklmnop")
            appendLine("ghp_1234567890abcdefghijKLMN")
            appendLine("API_TOKEN=supersecretvalue")
            appendLine("-----BEGIN OPENSSH PRIVATE KEY-----")
            appendLine("b3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAA=")
            appendLine("-----END OPENSSH PRIVATE KEY-----")
        }
        val redacted = SecretRedactor.redact(sample)
        assertFalse(redacted.contains("abcdef1234567890SECRET"))
        assertFalse(redacted.contains("AIzaSyFakeKeyValue"))
        assertFalse(redacted.contains("ya29.a0FakeOAuthTokenValue"))
        assertFalse(redacted.contains("sk-1234567890abcdef"))
        assertFalse(redacted.contains("ghp_1234567890abcdef"))
        assertFalse(redacted.contains("supersecretvalue"))
        assertFalse(redacted.contains("b3BlbnNzaC1rZXktdjE"))
        assertTrue(redacted.contains("[REDACTED_PRIVATE_KEY]"))
        assertTrue(redacted.contains("[REDACTED_GITHUB_TOKEN]"))
    }

    @Test
    fun formatsAccessibilityTreeMaskingPasswordsAndSecrets() {
        val nodes = listOf(
            UiNodeSummary("n1", "android.widget.EditText", "hunter2", "Password", "com.example.auth", true, true, false, true, "[0,0][200,80]"),
            UiNodeSummary("n2", "android.widget.TextView", "Bearer secret_token_1234567890", "", "com.example.app", false, false, false, false, "[0,90][200,140]"),
        )
        val formatted = AccessibilityTreeFormatter.format("com.example.auth", nodes)
        assertFalse(formatted.contains("hunter2"))
        assertFalse(formatted.contains("secret_token_1234567890"))
        assertTrue(formatted.contains("[PASSWORD]"))
        assertTrue(formatted.contains("[REDACTED]"))
    }

    @Test
    fun detectsSensitiveActionsAndValidatesPackageNames() {
        val benign = UiNodeSummary("n1", "android.widget.Button", "Open article", "", "com.example.news", true, false, false, false, "[0,0][100,100]")
        assertFalse(SensitiveUiActionDetector.inspect("screen_tap", benign).isSensitive)

        val sendBtn = UiNodeSummary("n2", "android.widget.Button", "Send", "", "com.example.chat", true, false, false, false, "[0,0][100,100]")
        assertTrue(SensitiveUiActionDetector.inspect("screen_tap", sendBtn).isSensitive)

        val payBtn = UiNodeSummary("n3", "android.widget.Button", "Place Order", "", "com.example.shop", true, false, false, false, "[0,0][100,100]")
        assertTrue(SensitiveUiActionDetector.inspect("screen_tap", payBtn).isSensitive)

        val deleteBtn = UiNodeSummary("n4", "android.widget.Button", "Delete account", "", "com.example.app", true, false, false, false, "[0,0][100,100]")
        assertTrue(SensitiveUiActionDetector.inspect("screen_tap", deleteBtn).isSensitive)

        assertTrue(SensitiveUiActionDetector.inspect("app_launch", null, targetPackage = "com.android.settings").isSensitive)
        assertTrue(SensitiveUiActionDetector.inspect("app_launch", null, targetPackage = "com.google.android.apps.walletnfcrel").isSensitive)
        assertTrue(SensitiveUiActionDetector.inspect("app_launch", null, targetPackage = "com.whatsapp").isSensitive)
        assertTrue(SensitiveUiActionDetector.inspect("app_launch", null, targetPackage = "org.thoughtcrime.securesms").isSensitive)
        assertTrue(SensitiveUiActionDetector.inspect("app_launch", null, targetPackage = "com.chase.sig.android").isSensitive)

        // SEC-H05: Tighten package token matching to avoid false positives on substring coincidences
        assertFalse(SensitiveUiActionDetector.inspect("app_launch", null, targetPackage = "com.example.mailroom").isSensitive)
        assertFalse(SensitiveUiActionDetector.inspect("app_launch", null, targetPackage = "com.example.chased").isSensitive)
        assertFalse(SensitiveUiActionDetector.inspect("app_launch", null, targetPackage = "com.example.signaling").isSensitive)
        assertFalse(SensitiveUiActionDetector.inspect("app_launch", null, targetPackage = "com.example.embankment").isSensitive)

        // SEC-H05: Catch camelCase and snake_case sensitive control labels (no false negatives)
        val snakePay = UiNodeSummary("n5", "android.widget.Button", "confirm_payment", "", "com.example.shop", true, false, false, false, "[0,0][100,100]")
        assertTrue(SensitiveUiActionDetector.inspect("screen_tap", snakePay).isSensitive)
        val camelDelete = UiNodeSummary("n6", "android.widget.Button", "DeleteAccount", "", "com.example.app", true, false, false, false, "[0,0][100,100]")
        assertTrue(SensitiveUiActionDetector.inspect("screen_tap", camelDelete).isSensitive)
        val camelPay = UiNodeSummary("n7", "android.widget.Button", "PayNow", "", "com.example.app", true, false, false, false, "[0,0][100,100]")
        assertTrue(SensitiveUiActionDetector.inspect("screen_tap", camelPay).isSensitive)

        assertTrue(AndroidPackageNameValidator.isValid("com.android.calculator2"))
        assertFalse(AndroidPackageNameValidator.isValid("com.evil;id"))
        assertFalse(AndroidPackageNameValidator.isValid("../etc/passwd"))
        assertFalse(AndroidPackageNameValidator.isValid("single"))

        assertEquals(ScrollDirection.DOWN, ScrollDirection.fromString("down"))
        assertNull(ScrollDirection.fromString("sideways"))
    }
}
