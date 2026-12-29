package us.snakepit.agynt.service

import android.content.Intent
import android.net.Uri
import android.os.Build
import java.util.Locale

data class PendingSharePayload(
    val shareId: String? = null,
    val text: String = "",
    val subject: String? = null,
    val mimeType: String? = null,
    val uris: List<Uri> = emptyList(),
    val attachments: List<SharedAttachment> = emptyList(),
    val ingestionWarnings: List<String> = emptyList(),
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
 * Security-hardened parser for incoming Android ACTION_SEND / ACTION_SEND_MULTIPLE intents.
 * Accepts external `content://` URIs only; rejects `file://`, userInfo/port spoofing,
 * and Agynt's own authority.
 */
object ShareIntentParser {
    private val OWN_AUTHORITIES = setOf(
        "us.snakepit.agynt.fileprovider",
        "us.snakepit.agynt.debug.fileprovider",
    )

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

    @Suppress("DEPRECATION")
    fun extract(intent: Intent?, ownAuthority: String? = null): PendingSharePayload? {
        if (intent == null) return null
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return null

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
