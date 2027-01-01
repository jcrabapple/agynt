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
    val viewIdResourceName: String = "",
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
    private val sendKeywordRegexes = compileKeywordRegexes(sendKeywords)
    private val paymentKeywordRegexes = compileKeywordRegexes(paymentKeywords)
    private val destructiveKeywordRegexes = compileKeywordRegexes(destructiveKeywords)

    internal val financialPackageTokens = setOf(
        "bank",
        "wallet",
        "venmo",
        "paypal",
        "cashapp",
        "zelle",
        "chase",
        "banking",
    )

    private val sensitivePackageTokens = financialPackageTokens + setOf(
        "mms",
        "sms",
        "securesms",
        "messaging",
        "messages",
        "whatsapp",
        "signal",
        "telegram",
        "gmail",
        "email",
        "mail",
        "outlook",
        "protonmail",
        "fastmail",
        "webmail",
        "k9mail",
        "packageinstaller",
    )

    internal val exactFinancialPackages = setOf(
        "com.google.android.apps.walletnfcrel",
    )

    private val exactSensitivePackages = exactFinancialPackages + setOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.settings",
        "org.thoughtcrime.securesms",
        "com.google.android.apps.messaging",
        "com.google.android.gm",
        "com.whatsapp",
        "org.telegram.messenger",
    )
    private val camelBoundaryRegex = Regex("""([a-z0-9])([A-Z])""")
    private val separatorRegex = Regex("""[_\-/.]+""")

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
                return SensitiveActionCheck(true, "System settings or sensitive app ($pkg)")
            }
            if (matchesSensitivePackage(pkg)) {
                return SensitiveActionCheck(true, "Messaging, email, banking, or payment app ($pkg)")
            }
        }

        val rawLabel = buildString {
            append(node?.text.orEmpty())
            append(' ')
            append(node?.contentDescription.orEmpty())
        }
        val normalizedLabel = normalizeLabelForKeywordMatch(rawLabel)

        if (action == "screen_tap" || action == "screen_type") {
            matchKeyword(normalizedLabel, paymentKeywordRegexes)?.let { kw ->
                return SensitiveActionCheck(true, "Payment or checkout control (\"$kw\")")
            }
            matchKeyword(normalizedLabel, destructiveKeywordRegexes)?.let { kw ->
                return SensitiveActionCheck(true, "Destructive action control (\"$kw\")")
            }
            matchKeyword(normalizedLabel, sendKeywordRegexes)?.let { kw ->
                return SensitiveActionCheck(true, "Message send or submit control (\"$kw\")")
            }
        }

        if (!typedText.isNullOrBlank() && SecretRedactor.redact(typedText) != typedText) {
            return SensitiveActionCheck(true, "Text appears to contain a secret or token")
        }

        return SensitiveActionCheck(false, null)
    }

    private fun compileKeywordRegexes(keywords: List<String>): List<Pair<String, Regex>> =
        keywords.map { kw -> kw to Regex("""\b${Regex.escape(kw)}\b""") }

    private fun normalizeLabelForKeywordMatch(raw: String): String {
        val withCamelSpaces = camelBoundaryRegex.replace(raw, "$1 $2")
        return separatorRegex.replace(withCamelSpaces, " ").lowercase(Locale.US)
    }

    private fun matchKeyword(normalizedText: String, patterns: List<Pair<String, Regex>>): String? {
        for ((kw, regex) in patterns) {
            if (regex.containsMatchIn(normalizedText)) return kw
        }
        return null
    }

    private fun matchesSensitivePackage(pkg: String): Boolean {
        val segments = pkg.split('.', '_', '-').filter { it.isNotEmpty() }
        return segments.any { segment -> segment in sensitivePackageTokens }
    }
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
