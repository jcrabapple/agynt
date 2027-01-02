package us.snakepit.agynt.service

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.serialization.Serializable
import us.snakepit.agynt.runtime.AgyCliContract
import java.io.File
import java.nio.file.Files
import java.util.Locale

@Serializable
data class SharedAttachment(
    val relativePath: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
) {
    val guestPath: String
        get() = "${AgyCliContract.GUEST_WORKSPACE}/${relativePath.trimStart('/')}"

    val fileName: String
        get() = relativePath.substringAfterLast('/')

    val isImage: Boolean
        get() = mimeType.startsWith("image/", ignoreCase = true)

    val isPdf: Boolean
        get() = mimeType.equals("application/pdf", ignoreCase = true) ||
            fileName.endsWith(".pdf", ignoreCase = true)
}

data class ShareIngestionResult(
    val attachments: List<SharedAttachment>,
    val warnings: List<String>,
)

data class ShareQuickPrompt(
    val label: String,
    val prompt: String,
)

/**
 * Copies permitted Android `content://` share streams into `<workspaceDir>/shared/<shareId>/`
 * with OpenableColumns metadata inspection, path-traversal-safe filename sanitization,
 * MIME-derived extension fallback, and bounded per-file / per-share byte caps.
 */
class ShareAttachmentIngestor(
    private val workspaceDir: File,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_SHARE_BYTES,
    private val ownAuthority: String? = null,
    private val staleTempMaxAgeMs: Long = DEFAULT_STALE_TEMP_MAX_AGE_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    @Volatile
    internal var moveTempToTarget: ((temp: File, target: File) -> Unit)? = null

    fun ingest(
        contentResolver: ContentResolver,
        shareId: String,
        uris: List<Uri>,
        fallbackMimeType: String? = null,
    ): ShareIngestionResult {
        if (uris.isEmpty()) {
            return ShareIngestionResult(emptyList(), emptyList())
        }
        val safeShareId: String
        val root: File
        val sharedRoot: File
        val shareDir: File
        try {
            safeShareId = validateShareId(shareId)
            root = workspaceDir.canonicalFile
            sharedRoot = File(root, SHARED_DIR_NAME)
            if (Files.isSymbolicLink(sharedRoot.toPath())) {
                throw SecurityException("Refusing to traverse symlink in shared workspace: ${sharedRoot.toPath()}")
            }
            cleanupStaleShareTemps(sharedRoot, currentShareId = safeShareId)
            shareDir = File(sharedRoot, safeShareId)
            ensureNoSymlinkEscape(root, shareDir)
            if (!shareDir.exists() && !shareDir.mkdirs()) {
                return ShareIngestionResult(
                    emptyList(),
                    listOf("Could not create shared attachment directory."),
                )
            }
        } catch (se: SecurityException) {
            return ShareIngestionResult(
                emptyList(),
                listOf("Share blocked: ${se.message ?: "security policy rejected destination"}."),
            )
        } catch (e: Exception) {
            return ShareIngestionResult(
                emptyList(),
                listOf("Could not prepare shared directory: ${e.message ?: "I/O error"}."),
            )
        }

        val attachments = mutableListOf<SharedAttachment>()
        val warnings = mutableListOf<String>()
        val usedNames = mutableSetOf<String>()
        var totalCopiedBytes = 0L

        uris.forEachIndexed { index, uri ->
            if (!ShareIntentParser.isAllowedSharedUri(uri, ownAuthority)) {
                warnings.add("Skipped attachment ${index + 1}: unsupported or restricted source.")
                return@forEachIndexed
            }

            var displayLabel = "attachment-${index + 1}"
            var tempFile: File? = null
            var targetFile: File? = null
            var committed = false

            try {
                val meta = queryOpenableMetadata(contentResolver, uri)
                val resolvedMime = resolveMimeType(
                    resolverMime = runCatching { contentResolver.getType(uri) }.getOrNull(),
                    rawDisplayName = meta.displayName,
                    fallbackMimeType = fallbackMimeType,
                )
                val sanitizedBase = sanitizeFilename(
                    rawName = meta.displayName,
                    mimeType = resolvedMime,
                    index = index,
                )
                displayLabel = sanitizedBase

                if (meta.sizeBytes != null && meta.sizeBytes > maxFileBytes) {
                    warnings.add(
                        "Skipped $displayLabel: exceeds ${formatFileSize(maxFileBytes)} per-file limit.",
                    )
                    return@forEachIndexed
                }
                if (meta.sizeBytes != null && totalCopiedBytes + meta.sizeBytes > maxTotalBytes) {
                    warnings.add(
                        "Skipped $displayLabel: exceeds ${formatFileSize(maxTotalBytes)} total share limit.",
                    )
                    return@forEachIndexed
                }

                val uniqueFileName = deduplicateFileName(sanitizedBase, shareDir, usedNames)
                val resolvedTarget = File(shareDir, uniqueFileName)
                ensureNoSymlinkEscape(root, resolvedTarget)
                targetFile = resolvedTarget

                val createdTemp = File.createTempFile(TEMP_FILE_PREFIX, ".tmp", shareDir)
                tempFile = createdTemp

                val inputStream = contentResolver.openInputStream(uri)
                if (inputStream == null) {
                    warnings.add("Could not open $displayLabel: stream unavailable.")
                    return@forEachIndexed
                }

                var fileBytes = 0L
                val buffer = ByteArray(16 * 1024)
                var limitExceededMessage: String? = null

                inputStream.use { input ->
                    createdTemp.outputStream().use { out ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            fileBytes += read
                            if (fileBytes > maxFileBytes) {
                                limitExceededMessage =
                                    "Skipped $displayLabel: exceeds ${formatFileSize(maxFileBytes)} per-file limit."
                                break
                            }
                            if (totalCopiedBytes + fileBytes > maxTotalBytes) {
                                limitExceededMessage =
                                    "Skipped $displayLabel: exceeds ${formatFileSize(maxTotalBytes)} total share limit."
                                break
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                }

                if (limitExceededMessage != null) {
                    warnings.add(limitExceededMessage)
                    return@forEachIndexed
                }

                val mover = moveTempToTarget
                if (mover != null) {
                    mover(createdTemp, resolvedTarget)
                } else if (!createdTemp.renameTo(resolvedTarget)) {
                    try {
                        createdTemp.copyTo(resolvedTarget, overwrite = true)
                    } catch (t: Throwable) {
                        resolvedTarget.delete()
                        throw t
                    }
                }

                usedNames.add(uniqueFileName.lowercase(Locale.ROOT))
                totalCopiedBytes += fileBytes
                committed = true

                attachments.add(
                    SharedAttachment(
                        relativePath = "$SHARED_DIR_NAME/$safeShareId/$uniqueFileName",
                        displayName = uniqueFileName,
                        mimeType = resolvedMime,
                        sizeBytes = fileBytes,
                    ),
                )
            } catch (_: SecurityException) {
                warnings.add("Could not access $displayLabel: permission denied.")
            } catch (_: OutOfMemoryError) {
                warnings.add("Skipped $displayLabel: file too large for available memory.")
            } catch (e: Exception) {
                warnings.add("Failed to import $displayLabel: ${e.message ?: "I/O error"}.")
            } finally {
                tempFile?.delete()
                if (!committed) {
                    targetFile?.delete()
                }
            }
        }

        cleanupLeftoverTempFiles(shareDir)
        if (attachments.isEmpty() && shareDir.isDirectory && shareDir.list().isNullOrEmpty()) {
            shareDir.delete()
        }

        return ShareIngestionResult(attachments = attachments, warnings = warnings)
    }

    private fun cleanupStaleShareTemps(sharedRoot: File, currentShareId: String) {
        if (!sharedRoot.isDirectory || Files.isSymbolicLink(sharedRoot.toPath())) return
        val cutoffMs = clockMs() - staleTempMaxAgeMs
        val children = sharedRoot.listFiles() ?: return
        for (entry in children) {
            if (Files.isSymbolicLink(entry.toPath())) continue
            if (entry.isFile) {
                if (entry.name.startsWith(TEMP_FILE_PREFIX) && entry.lastModified() <= cutoffMs) {
                    entry.delete()
                }
                continue
            }
            if (!entry.isDirectory) continue
            if (entry.name.startsWith(TEMP_FILE_PREFIX)) {
                if (entry.lastModified() <= cutoffMs) {
                    entry.deleteRecursively()
                }
                continue
            }
            if (entry.name == currentShareId) continue
            val inner = entry.listFiles()
            if (inner != null) {
                for (child in inner) {
                    if (!Files.isSymbolicLink(child.toPath()) &&
                        child.isFile &&
                        child.name.startsWith(TEMP_FILE_PREFIX) &&
                        child.lastModified() <= cutoffMs
                    ) {
                        child.delete()
                    }
                }
            }
            if (entry.list().isNullOrEmpty() && entry.lastModified() <= cutoffMs) {
                entry.delete()
            }
        }
    }

    private fun cleanupLeftoverTempFiles(shareDir: File) {
        if (!shareDir.isDirectory || Files.isSymbolicLink(shareDir.toPath())) return
        shareDir.listFiles()?.forEach { child ->
            if (!Files.isSymbolicLink(child.toPath()) && child.isFile && child.name.startsWith(TEMP_FILE_PREFIX)) {
                child.delete()
            }
        }
    }

    private data class OpenableMetadata(
        val displayName: String?,
        val sizeBytes: Long?,
    )

    private fun queryOpenableMetadata(contentResolver: ContentResolver, uri: Uri): OpenableMetadata {
        return runCatching {
            val projection = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use OpenableMetadata(null, null)
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    cursor.getLong(sizeIdx).takeIf { it >= 0L }
                } else {
                    null
                }
                OpenableMetadata(name, size)
            } ?: OpenableMetadata(null, null)
        }.getOrDefault(OpenableMetadata(null, null))
    }

    private fun validateShareId(shareId: String): String {
        val trimmed = shareId.trim()
        if (
            trimmed.isEmpty() ||
            trimmed.contains('/') ||
            trimmed.contains('\\') ||
            trimmed.contains("..") ||
            !SHARE_ID_REGEX.matches(trimmed)
        ) {
            throw SecurityException("Invalid shareId: $shareId")
        }
        return trimmed
    }

    private fun ensureNoSymlinkEscape(root: File, target: File) {
        val rootPath = root.toPath().normalize()
        val targetPath = target.toPath().normalize()
        if (!targetPath.startsWith(rootPath)) {
            throw SecurityException("Shared attachment path escapes workspace root: $target")
        }
        var cursor = rootPath
        for (part in rootPath.relativize(targetPath)) {
            cursor = cursor.resolve(part)
            if (Files.isSymbolicLink(cursor)) {
                throw SecurityException("Refusing to traverse symlink in shared workspace: $cursor")
            }
        }
    }

    private fun deduplicateFileName(
        baseName: String,
        shareDir: File,
        usedNames: Set<String>,
    ): String {
        var candidate = baseName
        val dotIdx = baseName.lastIndexOf('.')
        val stem = if (dotIdx > 0) baseName.substring(0, dotIdx) else baseName
        val ext = if (dotIdx > 0) baseName.substring(dotIdx) else ""
        var counter = 2
        while (candidate.lowercase(Locale.ROOT) in usedNames || File(shareDir, candidate).exists()) {
            candidate = "$stem-$counter$ext"
            counter++
        }
        return candidate
    }

    companion object {
        const val SHARED_DIR_NAME = "shared"
        const val DEFAULT_MAX_FILE_BYTES = 20L * 1024 * 1024 // 20 MiB
        const val DEFAULT_MAX_TOTAL_SHARE_BYTES = 50L * 1024 * 1024 // 50 MiB
        internal const val TEMP_FILE_PREFIX = ".agynt_share_"
        internal const val DEFAULT_STALE_TEMP_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val MAX_FILENAME_LENGTH = 80
        private val SHARE_ID_REGEX = Regex("""^[A-Za-z0-9_-]{1,64}$""")

        private val MIME_TO_EXTENSION = mapOf(
            "image/jpeg" to "jpg",
            "image/jpg" to "jpg",
            "image/png" to "png",
            "image/webp" to "webp",
            "image/gif" to "gif",
            "image/heic" to "heic",
            "image/heif" to "heif",
            "image/bmp" to "bmp",
            "image/svg+xml" to "svg",
            "application/pdf" to "pdf",
            "text/plain" to "txt",
            "text/markdown" to "md",
            "text/csv" to "csv",
            "text/html" to "html",
            "application/json" to "json",
            "application/xml" to "xml",
            "text/xml" to "xml",
            "application/zip" to "zip",
            "audio/mpeg" to "mp3",
            "audio/mp4" to "m4a",
            "audio/ogg" to "ogg",
            "audio/wav" to "wav",
            "video/mp4" to "mp4",
            "video/webm" to "webm",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        )

        private val EXTENSION_TO_MIME = mapOf(
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "png" to "image/png",
            "webp" to "image/webp",
            "gif" to "image/gif",
            "heic" to "image/heic",
            "heif" to "image/heif",
            "bmp" to "image/bmp",
            "svg" to "image/svg+xml",
            "pdf" to "application/pdf",
            "txt" to "text/plain",
            "md" to "text/markdown",
            "csv" to "text/csv",
            "html" to "text/html",
            "json" to "application/json",
            "xml" to "application/xml",
            "zip" to "application/zip",
            "mp3" to "audio/mpeg",
            "m4a" to "audio/mp4",
            "wav" to "audio/wav",
            "mp4" to "video/mp4",
            "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        )

        fun resolveMimeType(
            resolverMime: String?,
            rawDisplayName: String?,
            fallbackMimeType: String?,
        ): String {
            val cleanResolver = resolverMime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            if (!cleanResolver.isNullOrBlank() && !cleanResolver.endsWith("/*") && cleanResolver != "application/octet-stream") {
                return cleanResolver
            }
            val ext = rawDisplayName
                ?.replace('\\', '/')
                ?.substringAfterLast('/')
                ?.substringAfterLast('.', missingDelimiterValue = "")
                ?.trim()
                ?.lowercase(Locale.ROOT)
            if (!ext.isNullOrBlank()) {
                EXTENSION_TO_MIME[ext]?.let { return it }
                runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { return it.lowercase(Locale.ROOT) }
            }
            val cleanFallback = fallbackMimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            if (!cleanFallback.isNullOrBlank() && !cleanFallback.endsWith("/*")) {
                return cleanFallback
            }
            if (!cleanResolver.isNullOrBlank() && !cleanResolver.endsWith("/*")) {
                return cleanResolver
            }
            if (cleanFallback != null && cleanFallback.startsWith("image/")) {
                return "image/jpeg"
            }
            return "application/octet-stream"
        }

        fun extensionForMimeType(mimeType: String?): String? {
            val normalized = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                ?: return null
            if (normalized.isEmpty() || normalized.endsWith("/*") || normalized == "application/octet-stream") {
                return null
            }
            MIME_TO_EXTENSION[normalized]?.let { return it }
            return runCatching { MimeTypeMap.getSingleton().getExtensionFromMimeType(normalized) }
                .getOrNull()
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() && it.all { ch -> ch.isLetterOrDigit() } }
        }

        fun sanitizeFilename(
            rawName: String?,
            mimeType: String?,
            index: Int = 0,
        ): String {
            // Strip any path components (both Unix and Windows separators) and control chars.
            val leaf = rawName
                .orEmpty()
                .replace('\\', '/')
                .substringAfterLast('/')
                .filter { ch -> ch.code >= 0x20 && ch.code != 0x7F }
                .replace("..", "_")
                .trim()

            // Keep only safe filename characters; collapse repeated underscores/spaces.
            val cleaned = leaf
                .replace(Regex("""[^A-Za-z0-9._ -]"""), "_")
                .replace(Regex("""_+"""), "_")
                .trim(' ', '.', '_')

            val fallbackStem = if (mimeType?.startsWith("image/", ignoreCase = true) == true) {
                "image-${index + 1}"
            } else {
                "attachment-${index + 1}"
            }

            val base = if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
                fallbackStem
            } else {
                cleaned
            }

            val dotIdx = base.lastIndexOf('.')
            val rawStem = if (dotIdx > 0 && dotIdx < base.lastIndex) base.substring(0, dotIdx) else base
            val rawExt = if (dotIdx > 0 && dotIdx < base.lastIndex) {
                base.substring(dotIdx + 1).filter { it.isLetterOrDigit() }.lowercase(Locale.ROOT).take(12)
            } else {
                ""
            }

            val ext = rawExt.ifEmpty { extensionForMimeType(mimeType).orEmpty() }
            val safeStem = rawStem.trim(' ', '.', '_').ifEmpty { fallbackStem }
            val maxStemLen = (MAX_FILENAME_LENGTH - (if (ext.isNotEmpty()) ext.length + 1 else 0)).coerceAtLeast(12)
            val truncatedStem = safeStem.take(maxStemLen).trimEnd(' ', '.', '_').ifEmpty { fallbackStem }
            return if (ext.isNotEmpty()) "$truncatedStem.$ext" else truncatedStem
        }

        fun formatFileSize(bytes: Long): String {
            if (bytes < 0L) return "0 B"
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) {
                return if (kb >= 100.0) "${kb.toInt()} KB" else String.format(Locale.US, "%.1f KB", kb).removeSuffix(".0 KB").let {
                    if (it.endsWith(" KB")) it else "$it KB"
                }
            }
            val mb = kb / 1024.0
            return String.format(Locale.US, "%.1f MB", mb).replace(".0 MB", " MB")
        }

        fun shortTypeLabel(mimeType: String, fileName: String): String {
            val ext = fileName.substringAfterLast('.', missingDelimiterValue = "")
                .trim()
                .uppercase(Locale.ROOT)
            if (ext.isNotEmpty() && ext.length <= 5 && ext.all { it.isLetterOrDigit() }) {
                return if (ext == "JPEG") "JPG" else ext
            }
            val derived = extensionForMimeType(mimeType)?.uppercase(Locale.ROOT)
            if (!derived.isNullOrEmpty()) return derived
            return when {
                mimeType.startsWith("image/", ignoreCase = true) -> "IMG"
                mimeType.startsWith("audio/", ignoreCase = true) -> "AUDIO"
                mimeType.startsWith("video/", ignoreCase = true) -> "VIDEO"
                mimeType.startsWith("text/", ignoreCase = true) -> "TXT"
                else -> "FILE"
            }
        }
    }
}

object SharePromptFormatter {

    fun quickPromptsFor(payload: PendingSharePayload): List<ShareQuickPrompt> {
        if (payload.isProcessText && !payload.isReadOnly) {
            return listOf(
                ShareQuickPrompt(
                    label = "Polish",
                    prompt = "Rewrite the selected text so it is clear, polished, and natural. Return only the rewritten text with no preamble or surrounding quotes.",
                ),
                ShareQuickPrompt(
                    label = "Shorten",
                    prompt = "Rewrite the selected text to be shorter and more concise while preserving its meaning. Return only the rewritten text with no preamble or surrounding quotes.",
                ),
                ShareQuickPrompt(
                    label = "Fix grammar",
                    prompt = "Fix grammar, spelling, and punctuation in the selected text without changing its tone or meaning. Return only the rewritten text with no preamble or surrounding quotes.",
                ),
                ShareQuickPrompt(
                    label = "Translate",
                    prompt = "Translate the selected text into clear, natural English (or into Spanish if it is already in English). Return only the translated text with no preamble or surrounding quotes.",
                ),
            )
        }
        when (payload.category) {
            ShareContentCategory.STACK_TRACE_OR_CODE -> return listOf(
                ShareQuickPrompt(
                    label = "Debug trace",
                    prompt = "Find the root cause of this stack trace and suggest a fix.",
                ),
                ShareQuickPrompt(
                    label = "Explain root cause",
                    prompt = "Explain the root cause of this error in simple terms.",
                ),
                ShareQuickPrompt(
                    label = "Summarize",
                    prompt = "Summarize this stack trace and affected components.",
                ),
            )
            ShareContentCategory.URL -> return listOf(
                ShareQuickPrompt(
                    label = "Review link",
                    prompt = "Review this link and pull out the key technical takeaways.",
                ),
                ShareQuickPrompt(
                    label = "Summarize",
                    prompt = "Summarize the main points from this link.",
                ),
                ShareQuickPrompt(
                    label = "Extract action items",
                    prompt = "Extract any action items or follow-ups from this link.",
                ),
            )
            ShareContentCategory.GENERAL_TEXT -> Unit
        }
        if (payload.isProcessText && payload.isReadOnly) {
            return listOf(
                ShareQuickPrompt(
                    label = "Explain",
                    prompt = "Explain this selected text clearly and concisely.",
                ),
                ShareQuickPrompt(
                    label = "Summarize",
                    prompt = "Summarize this and pull out key takeaways.",
                ),
                ShareQuickPrompt(
                    label = "Extract action items",
                    prompt = "Pull out any action items or next steps from this text.",
                ),
            )
        }
        val hasImages = payload.attachments.any { it.isImage }
        val hasDocs = payload.attachments.any { !it.isImage }
        return when {
            hasImages && hasDocs -> listOf(
                ShareQuickPrompt(
                    label = "Extract action items",
                    prompt = "Extract the action items from these shared files and cross-check any key details.",
                ),
                ShareQuickPrompt(
                    label = "Explain image",
                    prompt = "Describe and explain the shared image(s) in detail.",
                ),
                ShareQuickPrompt(
                    label = "Summarize",
                    prompt = "Summarize the key takeaways from these shared files.",
                ),
            )
            hasImages -> listOf(
                ShareQuickPrompt(
                    label = "Explain image",
                    prompt = "Describe what is in this image and pull out any key details.",
                ),
                ShareQuickPrompt(
                    label = "Extract text",
                    prompt = "Transcribe any visible text or notes from this image.",
                ),
                ShareQuickPrompt(
                    label = "Extract action items",
                    prompt = "Extract any action items or follow-ups shown in this image.",
                ),
            )
            hasDocs -> listOf(
                ShareQuickPrompt(
                    label = "Summarize",
                    prompt = "Summarize this document and pull out the key takeaways.",
                ),
                ShareQuickPrompt(
                    label = "Extract action items",
                    prompt = "Extract action items, key figures, and next steps from this file.",
                ),
                ShareQuickPrompt(
                    label = "Review",
                    prompt = "Review this file and highlight anything important or unusual.",
                ),
            )
            else -> listOf(
                ShareQuickPrompt(
                    label = "Summarize",
                    prompt = "Summarize this and pull out key takeaways.",
                ),
                ShareQuickPrompt(
                    label = "Extract action items",
                    prompt = "Pull out any action items or next steps from this text.",
                ),
                ShareQuickPrompt(
                    label = "Draft reply",
                    prompt = "Help me draft a concise reply to this.",
                ),
            )
        }
    }

    fun defaultInstructionFor(payload: PendingSharePayload): String =
        quickPromptsFor(payload).first().prompt

    fun buildAskPrompt(payload: PendingSharePayload, instruction: String): String {
        val cleanInstruction = instruction.trim()
        val cleanText = payload.formattedText()
        return buildString {
            if (cleanInstruction.isNotEmpty()) {
                append(cleanInstruction)
            }
            if (cleanText.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append(cleanText)
            }
            if (payload.attachments.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                appendLine("Shared files in workspace:")
                payload.attachments.forEach { att ->
                    appendLine(
                        "- ${att.guestPath} (${att.displayName}, ${att.mimeType}, ${ShareAttachmentIngestor.formatFileSize(att.sizeBytes)})",
                    )
                }
            }
        }.trim()
    }

    fun noteTitleFor(payload: PendingSharePayload): String =
        payload.subject?.trim()?.ifEmpty { null }
            ?: payload.attachments.firstOrNull()?.displayName?.substringBeforeLast('.')?.trim()?.ifEmpty { null }
            ?: "Shared Clipping"

    fun buildNoteMarkdown(payload: PendingSharePayload): String {
        val title = noteTitleFor(payload)
        val cleanText = payload.formattedText()
        return buildString {
            appendLine("# $title")
            if (cleanText.isNotEmpty()) {
                appendLine()
                appendLine(cleanText)
            }
            if (payload.attachments.isNotEmpty()) {
                appendLine()
                appendLine("## Attachments")
                appendLine()
                payload.attachments.forEach { att ->
                    val relLink = "../${att.relativePath.trimStart('/')}"
                    val meta = "${att.mimeType}, ${ShareAttachmentIngestor.formatFileSize(att.sizeBytes)}"
                    appendLine("- [${att.displayName}]($relLink) ($meta)")
                }
            }
        }.trimEnd() + "\n"
    }

    fun buildProcessTextNoteMarkdown(payload: PendingSharePayload, responseText: String?): String {
        val cleanOriginal = payload.formattedText()
        val cleanResponse = responseText?.trim().orEmpty()
        return buildString {
            appendLine("# Selected Text Note")
            if (cleanOriginal.isNotEmpty()) {
                appendLine()
                appendLine("## Original Selection")
                appendLine()
                appendLine(cleanOriginal)
            }
            if (cleanResponse.isNotEmpty()) {
                appendLine()
                appendLine("## Agynt Response")
                appendLine()
                appendLine(cleanResponse)
            }
        }.trimEnd() + "\n"
    }

    fun buildEscalationPrompt(
        payload: PendingSharePayload,
        instruction: String,
        responseText: String?,
    ): String {
        val basePrompt = buildAskPrompt(payload, instruction)
        val cleanResponse = responseText?.trim().orEmpty()
        if (cleanResponse.isEmpty()) return basePrompt
        return buildString {
            append(basePrompt)
            append("\n\nPrevious inline response:\n")
            append(cleanResponse)
            append("\n\nLet's continue working on this.")
        }.trim()
    }
}
