package us.snakepit.agynt.service

import android.content.Intent
import android.net.Uri
import android.os.Build
import us.snakepit.agynt.runtime.SecretRedactor
import java.util.Locale

enum class ShareContentCategory(val badgeLabel: String) {
    URL("Link"),
    STACK_TRACE_OR_CODE("Stack trace"),
    GENERAL_TEXT("Text"),
}

data class PendingSharePayload(
    val shareId: String? = null,
    val text: String = "",
    val subject: String? = null,
    val mimeType: String? = null,
    val uris: List<Uri> = emptyList(),
    val attachments: List<SharedAttachment> = emptyList(),
    val ingestionWarnings: List<String> = emptyList(),
    val category: ShareContentCategory = ShareIntentParser.classify(text, subject),
    val isProcessText: Boolean = false,
    val isReadOnly: Boolean = false,
    val wasTruncated: Boolean = false,
    val originalCharCount: Int = text.length,
    val redactionApplied: Boolean = false,
) {
    val hasContent: Boolean
        get() = text.isNotBlank() || !subject.isNullOrBlank() || uris.isNotEmpty() || attachments.isNotEmpty()

    fun formattedText(): String {
        val cleanSubj = subject?.trim().orEmpty()
        val cleanText = text.trim()
        return when {
            cleanSubj.isNotEmpty() && cleanText.isNotEmpty() && !cleanText.contains(cleanSubj) ->
                "$cleanSubj\n\n$cleanText"
            cleanText.isNotEmpty() -> cleanText
            cleanSubj.isNotEmpty() -> cleanSubj
            else -> ""
        }
    }
}

/**
 * Security-hardened parser for incoming Android ACTION_SEND, ACTION_SEND_MULTIPLE,
 * and ACTION_PROCESS_TEXT intents.
 * Accepts external `content://` URIs only; rejects `file://`, userInfo/port spoofing,
 * and Agynt's own authority.
 */
object ShareIntentParser {
    const val MAX_PROCESS_TEXT_CHARS = 8_000

    private val OWN_AUTHORITIES = setOf(
        "us.snakepit.agynt.fileprovider",
        "us.snakepit.agynt.debug.fileprovider",
    )

    private val URL_REGEX = Regex("""https?://[^\s<>()]+""", RegexOption.IGNORE_CASE)
    private val STACK_TRACE_FRAME_REGEX = Regex("""(?m)^\s*at\s+[\w.$<>]+\([^)]+\)""")
    private val EXCEPTION_REGEX = Regex("""\b[\w.]*(?:Exception|Error|Throwable)\b(?::|\s+in\b)""")
    private val PYTHON_TRACEBACK_REGEX = Regex("""Traceback \(most recent call last\):|File "[^"]+", line \d+""")
    private val GO_OR_RUST_PANIC_REGEX = Regex("""(?m)^(?:panic:|goroutine \d+ \[|thread '[^']+' panicked at)""")
    private val CODE_KEYWORD_REGEX = Regex("""(?m)^\s*(?:fun |class |interface |object |val |var |def |function |const |let |import |package |export |public |private |protected |return |async |#include\b)""")

    fun classify(text: String, subject: String? = null): ShareContentCategory {
        val combined = buildString {
            val cleanSubject = subject?.trim().orEmpty()
            val cleanText = text.trim()
            if (cleanSubject.isNotEmpty()) append(cleanSubject)
            if (cleanText.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append(cleanText)
            }
        }.trim()

        if (combined.isEmpty()) return ShareContentCategory.GENERAL_TEXT

        if (looksLikeStackTraceOrCode(combined)) {
            return ShareContentCategory.STACK_TRACE_OR_CODE
        }

        if (looksLikeUrl(text.trim(), subject?.trim().orEmpty())) {
            return ShareContentCategory.URL
        }

        return ShareContentCategory.GENERAL_TEXT
    }

    private fun looksLikeStackTraceOrCode(content: String): Boolean {
        if (content.contains("FATAL EXCEPTION", ignoreCase = true)) return true
        if (content.contains("Caused by:")) return true
        if (STACK_TRACE_FRAME_REGEX.containsMatchIn(content)) return true
        if (PYTHON_TRACEBACK_REGEX.containsMatchIn(content)) return true
        if (GO_OR_RUST_PANIC_REGEX.containsMatchIn(content)) return true
        if (EXCEPTION_REGEX.containsMatchIn(content)) return true
        if (content.contains("```")) return true

        val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size >= 2) {
            val codeKeywordLines = lines.count { CODE_KEYWORD_REGEX.containsMatchIn(it) }
            val hasBracesOrSemicolons = (content.contains('{') && content.contains('}')) ||
                lines.count { it.endsWith(";") } >= 2
            if (codeKeywordLines >= 2 || (codeKeywordLines >= 1 && hasBracesOrSemicolons)) {
                return true
            }
        }
        return false
    }

    private fun looksLikeUrl(text: String, subject: String): Boolean {
        val target = text.ifEmpty { subject }
        if (target.isEmpty()) return false
        val match = URL_REGEX.find(target) ?: return false
        // Entire trimmed text is a URL, or the URL is the primary content (short title/share prefix + link).
        if (match.value.length == target.length) return true
        val nonUrlRemainder = target.replace(URL_REGEX, "").trim()
        return nonUrlRemainder.length <= 160 && target.lines().size <= 3
    }

    private fun normalizeAuthority(authority: String?): String =
        authority?.substringAfterLast('@')?.trim()?.lowercase(Locale.ROOT).orEmpty()

    fun isAllowedSharedUri(uri: Uri, ownAuthority: String? = null): Boolean {
        if (!uri.scheme.equals("content", ignoreCase = true)) return false
        if (uri.userInfo != null || uri.encodedUserInfo != null) return false
        if (uri.port != -1) return false

        val encodedAuth = uri.encodedAuthority
        if (encodedAuth.isNullOrBlank()) return false
        if (
            encodedAuth.contains('@') ||
            encodedAuth.contains(':') ||
            encodedAuth.contains("%40", ignoreCase = true) ||
            encodedAuth.contains("%3a", ignoreCase = true) ||
            encodedAuth.any { it.isWhitespace() }
        ) {
            return false
        }

        val rawAuth = uri.authority
        if (rawAuth.isNullOrBlank() || rawAuth.contains('@') || rawAuth.contains(':') || rawAuth.any { it.isWhitespace() }) {
            return false
        }

        val norm = normalizeAuthority(rawAuth)
        if (norm.isEmpty() || norm in OWN_AUTHORITIES) return false
        val customOwn = normalizeAuthority(ownAuthority)
        if (customOwn.isNotEmpty() && norm == customOwn) return false
        return true
    }

    fun isSupportedAction(action: String?): Boolean =
        action == Intent.ACTION_SEND ||
            action == Intent.ACTION_SEND_MULTIPLE ||
            action == Intent.ACTION_PROCESS_TEXT

    fun redactIfNeeded(payload: PendingSharePayload): PendingSharePayload {
        val redactedText = SecretRedactor.redact(payload.text)
        val redactedSubject = payload.subject?.let { SecretRedactor.redact(it) }
        val changed = redactedText != payload.text || redactedSubject != payload.subject
        return if (changed) {
            payload.copy(
                text = redactedText,
                subject = redactedSubject,
                redactionApplied = true,
            )
        } else {
            payload
        }
    }

    @Suppress("DEPRECATION")
    fun extract(intent: Intent?, ownAuthority: String? = null): PendingSharePayload? {
        if (intent == null) return null
        val action = intent.action
        if (!isSupportedAction(action)) return null

        if (action == Intent.ACTION_PROCESS_TEXT) {
            val rawText = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty().trim()
            if (rawText.isEmpty()) return null
            val wasTruncated = rawText.length > MAX_PROCESS_TEXT_CHARS
            val cappedText = if (wasTruncated) rawText.take(MAX_PROCESS_TEXT_CHARS) else rawText
            val readOnly = intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
            return PendingSharePayload(
                text = cappedText,
                mimeType = intent.type ?: "text/plain",
                category = classify(cappedText),
                isProcessText = true,
                isReadOnly = readOnly,
                wasTruncated = wasTruncated,
                originalCharCount = rawText.length,
            )
        }

        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().trim()
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.ifEmpty { null }
        val uris = LinkedHashSet<Uri>()

        fun addIfAllowed(uri: Uri?) {
            if (uri != null && isAllowedSharedUri(uri, ownAuthority)) {
                uris.add(uri)
            }
        }

        if (action == Intent.ACTION_SEND) {
            val stream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
            }
            addIfAllowed(stream)
        } else {
            val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            }
            list?.forEach(::addIfAllowed)
        }

        val payload = PendingSharePayload(
            text = text,
            subject = subject,
            mimeType = intent.type,
            uris = uris.toList(),
        )
        return if (payload.hasContent) payload else null
    }
}
