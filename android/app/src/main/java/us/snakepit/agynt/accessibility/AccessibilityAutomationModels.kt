package us.snakepit.agynt.accessibility

import us.snakepit.agynt.runtime.SecretRedactor
import java.util.Locale

data class UiNodeSummary(
    val nodeId: String,
    val className: String,
    val text: String,
    val contentDescription: String,
    val packageName: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val password: Boolean,
    val bounds: String,
)

enum class ScrollDirection {
    UP,
    DOWN,
    LEFT,
    RIGHT,
    ;

    companion object {
        fun fromString(raw: String): ScrollDirection? =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }
}

data class ScreenTreeSnapshot(
    val packageName: String,
    val nodes: List<UiNodeSummary>,
    val formattedTree: String,
)

data class SensitiveActionCheck(
    val isSensitive: Boolean,
    val reason: String? = null,
)

object AccessibilityTreeFormatter {
    fun format(
        packageName: String,
        nodes: List<UiNodeSummary>,
        maxNodes: Int = 100,
    ): String = buildString {
        appendLine("window_package: ${packageName.ifBlank { "unknown" }}")
        val shown = nodes.take(maxNodes.coerceIn(1, 200))
        if (shown.isEmpty()) {
            append("(no interactive nodes found)")
            return@buildString
        }
        for (node in shown) {
            val shortClass = node.className.substringAfterLast('.').ifBlank { "Node" }
            val safeText = when {
                node.password -> "[PASSWORD]"
                node.text.isNotBlank() -> SecretRedactor.redact(node.text).replace('\n', ' ').take(120)
                else -> ""
            }
            val safeDesc = if (node.contentDescription.isNotBlank()) {
                SecretRedactor.redact(node.contentDescription).replace('\n', ' ').take(100)
            } else {
                ""
            }
            val flags = buildList {
                if (node.clickable) add("clickable")
                if (node.editable) add("editable")
                if (node.scrollable) add("scrollable")
                if (node.password) add("password")
            }
            append("[${node.nodeId}] $shortClass")
            if (safeText.isNotBlank()) append(" \"$safeText\"")
            if (safeDesc.isNotBlank() && safeDesc != safeText) append(" desc=\"$safeDesc\"")
            if (flags.isNotEmpty()) append(" (${flags.joinToString(",")})")
            if (node.bounds.isNotBlank()) append(" bounds=${node.bounds}")
            appendLine()
        }
        if (nodes.size > shown.size) {
            append("... (${nodes.size - shown.size} more nodes truncated)")
        }
    }.trimEnd()
}

object SensitiveUiActionDetector {
    private val sendKeywords = listOf("send", "post", "reply", "submit", "publish")
    private val paymentKeywords = listOf(
        "confirm payment",
        "place order",
        "checkout",
        "purchase",
        "transfer",
        "payment",
        "order",
        "pay",
        "buy",
    )
    private val destructiveKeywords = listOf(
        "uninstall",
        "factory",
        "delete",
        "remove",
        "erase",
        "wipe",
        "reset",
    )
    private val sensitivePackageTokens = listOf(
        "bank",
        "wallet",
        "venmo",
        "paypal",
        "cashapp",
        "zelle",
        "chase",
        "banking",
        "mms",
        "sms",
        "messaging",
        "messages",
        "whatsapp",
        "signal",
        "telegram",
        "gmail",
        "email",
        "mail",
        "packageinstaller",
    )
    private val exactSensitivePackages = setOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.settings",
    )

    fun inspect(
        action: String,
        node: UiNodeSummary?,
        typedText: String? = null,
        targetPackage: String? = null,
    ): SensitiveActionCheck {
        if (node?.password == true) {
            return SensitiveActionCheck(true, "Password or PIN input field")
        }

        val pkg = (targetPackage ?: node?.packageName).orEmpty().trim().lowercase(Locale.US)
        if (pkg.isNotEmpty()) {
            if (pkg in exactSensitivePackages) {
                return SensitiveActionCheck(true, "System settings or installer app ($pkg)")
            }
            if (sensitivePackageTokens.any { token -> matchesPackageToken(pkg, token) }) {
                return SensitiveActionCheck(true, "Messaging, email, banking, or payment app ($pkg)")
            }
        }

        val labelBlob = buildString {
            append(node?.text.orEmpty())
            append(' ')
            append(node?.contentDescription.orEmpty())
        }.lowercase(Locale.US)

        if (action == "screen_tap" || action == "screen_type") {
            matchKeyword(labelBlob, paymentKeywords)?.let { kw ->
                return SensitiveActionCheck(true, "Payment or checkout control (\"$kw\")")
            }
            matchKeyword(labelBlob, destructiveKeywords)?.let { kw ->
                return SensitiveActionCheck(true, "Destructive action control (\"$kw\")")
            }
            matchKeyword(labelBlob, sendKeywords)?.let { kw ->
                return SensitiveActionCheck(true, "Message send or submit control (\"$kw\")")
            }
        }

        if (!typedText.isNullOrBlank() && SecretRedactor.redact(typedText) != typedText) {
            return SensitiveActionCheck(true, "Text appears to contain a secret or token")
        }

        return SensitiveActionCheck(false, null)
    }

    private fun matchKeyword(text: String, keywords: List<String>): String? {
        for (kw in keywords) {
            val regex = Regex("""\b${Regex.escape(kw)}\b""")
            if (regex.containsMatchIn(text)) return kw
        }
        return null
    }

    private fun matchesPackageToken(pkg: String, token: String): Boolean =
        pkg.split('.', '_', '-').any { segment -> segment == token || segment.contains(token) }
}

data class ScreenBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val isEmpty: Boolean get() = left >= right || top >= bottom

    companion object {
        private val BOUNDS_REGEX = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""")

        fun parse(raw: String?): ScreenBounds? {
            if (raw.isNullOrBlank()) return null
            val match = BOUNDS_REGEX.matchEntire(raw.trim()) ?: return null
            val left = match.groupValues[1].toIntOrNull() ?: return null
            val top = match.groupValues[2].toIntOrNull() ?: return null
            val right = match.groupValues[3].toIntOrNull() ?: return null
            val bottom = match.groupValues[4].toIntOrNull() ?: return null
            val bounds = ScreenBounds(left, top, right, bottom)
            return if (bounds.isEmpty) null else bounds
        }
    }
}

object ActiveWindowPackageGuard {
    /**
     * Validates that the currently active accessibility window belongs to [expectedPackage]
     * and never to Agynt itself ([selfPackage]). Returns an error message when invalid,
     * or null when execution is safe.
     */
    fun validateTargetPackage(
        activePackage: String?,
        expectedPackage: String?,
        selfPackage: String,
    ): String? {
        val active = activePackage?.trim().orEmpty()
        val expected = expectedPackage?.trim().orEmpty()
        val self = selfPackage.trim()

        if (active.isEmpty()) {
            return "No active screen window is accessible right now. Return to the target app and call screen_read_tree again."
        }
        if (self.isNotEmpty() && active == self) {
            return if (expected.isNotEmpty() && expected != self) {
                "Active window switched back to Agynt ($self) instead of '$expected'. Return to the target app and call screen_read_tree again."
            } else {
                "Active window is Agynt ($self). Switch to the target app and call screen_read_tree before acting."
            }
        }
        if (expected.isNotEmpty() && active != expected) {
            return "Active window changed from '$expected' to '$active'. Call screen_read_tree again before acting."
        }
        return null
    }
}

object AndroidPackageNameValidator {
    private val pkgRegex = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z0-9_]+)+$""")

    fun isValid(pkg: String): Boolean {
        val clean = pkg.trim()
        return clean.length in 3..128 && pkgRegex.matches(clean)
    }
}
