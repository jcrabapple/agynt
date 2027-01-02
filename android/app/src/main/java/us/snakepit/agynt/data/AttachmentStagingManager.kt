package us.snakepit.agynt.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.runtime.AgyCliContract
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.Locale
import java.util.UUID

/**
 * Stages user-selected photos and documents into `<workspaceDir>/incoming/`,
 * which ProotCommandBuilder bind-mounts at `/root/agynt/incoming/`.
 *
 * Enforces the 25 MB per-file limit, sanitizes filenames against path traversal,
 * downscales images for multimodal ACP blocks, and cleans up unreferenced files.
 */
class AttachmentStagingManager(
    private val workspaceDir: File,
    private val guestWorkspacePath: String = AgyCliContract.GUEST_WORKSPACE,
) {
    val incomingDir: File
        get() = File(workspaceDir, INCOMING_DIR_NAME)

    fun stageUri(contentResolver: ContentResolver, uri: Uri): Result<ComposerAttachment> {
        var displayName: String? = null
        var reportedSize: Long = -1L

        runCatching {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        reportedSize = cursor.getLong(sizeIdx)
                    }
                }
            }
        }

        val mimeType = contentResolver.getType(uri)
            ?.takeIf { it.isNotBlank() }
            ?: guessMimeTypeFromName(displayName.orEmpty())
        val fallbackName = displayName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: defaultNameForMime(mimeType)

        if (reportedSize > MAX_ATTACHMENT_BYTES) {
            return Result.failure(
                IOException("File \"$fallbackName\" exceeds the 25 MB limit (${formatFileSize(reportedSize)})."),
            )
        }

        val input = runCatching { contentResolver.openInputStream(uri) }.getOrNull()
            ?: return Result.failure(IOException("Could not read selected file \"$fallbackName\"."))

        return input.use { stream ->
            stageStream(
                inputStream = stream,
                rawDisplayName = fallbackName,
                mimeType = mimeType,
                reportedSizeBytes = reportedSize.takeIf { it >= 0L },
            )
        }
    }

    fun stageStream(
        inputStream: InputStream,
        rawDisplayName: String,
        mimeType: String,
        reportedSizeBytes: Long? = null,
    ): Result<ComposerAttachment> {
        val cleanDisplay = sanitizeFileName(rawDisplayName)
        if (reportedSizeBytes != null && reportedSizeBytes > MAX_ATTACHMENT_BYTES) {
            return Result.failure(
                IOException("File \"$cleanDisplay\" exceeds the 25 MB limit (${formatFileSize(reportedSizeBytes)})."),
            )
        }

        val dir = incomingDir
        if (java.nio.file.Files.isSymbolicLink(dir.toPath())) {
            return Result.failure(SecurityException("Rejected symlinked incoming staging directory."))
        }
        if (!dir.exists() && !dir.mkdirs()) {
            return Result.failure(IOException("Could not create incoming staging directory."))
        }
        val workspaceRootPath = workspaceDir.canonicalFile.toPath().normalize()
        val canonicalDir = dir.canonicalFile
        val canonicalRootPath = canonicalDir.toPath().normalize()
        if (!canonicalRootPath.startsWith(workspaceRootPath)) {
            return Result.failure(SecurityException("Incoming staging directory escaped workspace root."))
        }

        val id = "att_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val storedName = "${id.takeLast(8)}_$cleanDisplay"
        val targetPath = canonicalRootPath.resolve(storedName).normalize()
        if (!targetPath.startsWith(canonicalRootPath) || targetPath.parent != canonicalRootPath) {
            return Result.failure(SecurityException("Rejected unsafe attachment filename: $rawDisplayName"))
        }
        val targetFile = targetPath.toFile()

        val tempFile = try {
            File.createTempFile(".agynt_att_", ".tmp", canonicalDir)
        } catch (t: Throwable) {
            return Result.failure(t)
        }

        return try {
            var totalBytes = 0L
            val buffer = ByteArray(16 * 1024)
            tempFile.outputStream().use { out ->
                while (true) {
                    val read = inputStream.read(buffer)
                    if (read <= 0) break
                    totalBytes += read
                    if (totalBytes > MAX_ATTACHMENT_BYTES) {
                        throw IOException("File \"$cleanDisplay\" exceeds the 25 MB limit.")
                    }
                    out.write(buffer, 0, read)
                }
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            val effectiveMime = mimeType.ifBlank { guessMimeTypeFromName(cleanDisplay) }
            val guestBase = guestWorkspacePath.trimEnd('/')
            Result.success(
                ComposerAttachment(
                    id = id,
                    displayName = cleanDisplay,
                    storedName = storedName,
                    guestPath = "$guestBase/$INCOMING_DIR_NAME/$storedName",
                    localPath = targetFile.absolutePath,
                    mimeType = effectiveMime,
                    sizeBytes = totalBytes,
                    isImage = isImageMimeOrName(effectiveMime, cleanDisplay),
                ),
            )
        } catch (t: Throwable) {
            tempFile.delete()
            targetFile.delete()
            Result.failure(t)
        }
    }

    /**
     * Deletes any files inside `incoming/` that are not in [referencedLocalPaths].
     */
    fun cleanupUnreferencedFiles(referencedLocalPaths: Set<String>): Int {
        val dir = incomingDir
        if (!dir.isDirectory) return 0
        val canonicalReferenced = referencedLocalPaths.mapNotNull { path ->
            runCatching { File(path).canonicalPath }.getOrNull()
        }.toSet()
        var deleted = 0
        dir.listFiles()?.forEach { file ->
            if (!file.isFile || Files.isSymbolicLink(file.toPath())) return@forEach
            val canon = runCatching { file.canonicalPath }.getOrNull() ?: return@forEach
            if (canon !in canonicalReferenced && file.delete()) {
                deleted++
            }
        }
        return deleted
    }

    data class EncodedJpeg(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
        val mimeType: String = "image/jpeg",
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is EncodedJpeg) return false
            return width == other.width &&
                height == other.height &&
                mimeType == other.mimeType &&
                bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int {
            var result = bytes.contentHashCode()
            result = 31 * result + width
            result = 31 * result + height
            result = 31 * result + mimeType.hashCode()
            return result
        }
    }

    companion object {
        const val INCOMING_DIR_NAME = "incoming"
        const val MAX_ATTACHMENT_BYTES = 25L * 1024L * 1024L // 25 MB
        const val DEFAULT_MAX_IMAGE_DIM_PX = 1536
        const val DEFAULT_JPEG_QUALITY = 82

        private val unsafeCharsRegex = Regex("""[^A-Za-z0-9._\- ]+""")
        private val multiSpaceRegex = Regex("""\s+""")
        private val multiUnderscoreRegex = Regex("""_+""")

        /**
         * Strips path separators, traversal segments (`..`), leading dots, and control
         * characters so the resulting filename is strictly a single safe file name.
         */
        fun sanitizeFileName(rawName: String): String {
            val leaf = rawName
                .replace('\\', '/')
                .substringAfterLast('/')
                .trim()
            val noTraversal = leaf.replace("..", "_")
            val cleaned = unsafeCharsRegex.replace(noTraversal, "_")
                .let { multiSpaceRegex.replace(it, "_") }
                .let { multiUnderscoreRegex.replace(it, "_") }
                .trim('.', '_', '-', ' ')
            if (cleaned.isEmpty()) return "attachment.bin"

            val dotIdx = cleaned.lastIndexOf('.')
            return if (dotIdx > 0 && dotIdx < cleaned.lastIndex) {
                val base = cleaned.substring(0, dotIdx).take(72).trimEnd('.', '_')
                val ext = cleaned.substring(dotIdx + 1).take(12).lowercase(Locale.US)
                val safeBase = base.ifEmpty { "attachment" }
                if (ext.isEmpty()) safeBase else "$safeBase.$ext"
            } else {
                cleaned.take(80).ifEmpty { "attachment.bin" }
            }
        }

        fun isImageMimeOrName(mimeType: String, name: String): Boolean {
            if (mimeType.lowercase(Locale.US).startsWith("image/")) return true
            val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
            return ext in setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp")
        }

        fun guessMimeTypeFromName(name: String): String {
            return when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "heic" -> "image/heic"
                "pdf" -> "application/pdf"
                "txt", "log" -> "text/plain"
                "md", "markdown" -> "text/markdown"
                "csv" -> "text/csv"
                "json" -> "application/json"
                "xml" -> "application/xml"
                "html", "htm" -> "text/html"
                "doc" -> "application/msword"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "xls" -> "application/vnd.ms-excel"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                "zip" -> "application/zip"
                else -> "application/octet-stream"
            }
        }

        private fun defaultNameForMime(mimeType: String): String {
            val low = mimeType.lowercase(Locale.US)
            return when {
                low == "image/png" -> "photo.png"
                low == "image/webp" -> "photo.webp"
                low.startsWith("image/") -> "photo.jpg"
                low == "application/pdf" -> "document.pdf"
                low.startsWith("text/") -> "note.txt"
                else -> "attachment.bin"
            }
        }

        /**
         * Downscales an in-memory [Bitmap] to at most [maxDimensionPx] on its longest edge
         * and compresses to JPEG under [maxBytes] (stepping down quality if needed).
         * Never writes to disk.
         */
        fun encodeBitmapToJpegBytes(
            bitmap: Bitmap,
            maxDimensionPx: Int = 1024,
            jpegQuality: Int = DEFAULT_JPEG_QUALITY,
            maxBytes: Int = 250 * 1024,
        ): EncodedJpeg? {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
            return runCatching {
                val scaled = scaleDownIfNeeded(bitmap, maxDimensionPx)
                try {
                    val out = ByteArrayOutputStream()
                    val qualities = intArrayOf(jpegQuality, 65, 50, 35, 25)
                    var bestBytes: ByteArray? = null
                    for (q in qualities) {
                        out.reset()
                        if (!scaled.compress(Bitmap.CompressFormat.JPEG, q.coerceIn(15, 95), out)) {
                            continue
                        }
                        val candidate = out.toByteArray()
                        bestBytes = candidate
                        if (candidate.size <= maxBytes) {
                            return@runCatching EncodedJpeg(
                                bytes = candidate,
                                width = scaled.width,
                                height = scaled.height,
                            )
                        }
                    }
                    // If still over maxBytes, downscale by half once more at low quality.
                    if (bestBytes != null && bestBytes.size > maxBytes && maxOf(scaled.width, scaled.height) > 320) {
                        val smaller = scaleDownIfNeeded(scaled, maxOf(320, maxDimensionPx / 2))
                        try {
                            out.reset()
                            if (smaller.compress(Bitmap.CompressFormat.JPEG, 40, out)) {
                                val shrunk = out.toByteArray()
                                if (shrunk.size <= maxBytes) {
                                    return@runCatching EncodedJpeg(
                                        bytes = shrunk,
                                        width = smaller.width,
                                        height = smaller.height,
                                    )
                                }
                            }
                        } finally {
                            if (smaller !== scaled) smaller.recycle()
                        }
                    }
                    bestBytes?.takeIf { it.size <= maxBytes }?.let {
                        EncodedJpeg(bytes = it, width = scaled.width, height = scaled.height)
                    }
                } finally {
                    if (scaled !== bitmap) scaled.recycle()
                }
            }.getOrNull()
        }

        /**
         * Encodes already-compressed JPEG bytes into `(base64Data, mimeType)` for ACP/MCP image blocks.
         */
        fun encodeJpegBytesToBase64(
            jpegBytes: ByteArray,
            mimeType: String = "image/jpeg",
        ): Pair<String, String>? {
            if (jpegBytes.isEmpty()) return null
            return runCatching {
                Base64.encodeToString(jpegBytes, Base64.NO_WRAP) to mimeType
            }.getOrNull()
        }

        /**
         * Detects blank/all-black screenshots (commonly returned on `FLAG_SECURE` surfaces).
         */
        fun isBlankScreenshot(bitmap: Bitmap): Boolean {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return true
            return runCatching {
                val samplesX = minOf(12, bitmap.width)
                val samplesY = minOf(12, bitmap.height)
                val stepX = (bitmap.width / samplesX).coerceAtLeast(1)
                val stepY = (bitmap.height / samplesY).coerceAtLeast(1)
                var y = stepY / 2
                while (y < bitmap.height) {
                    var x = stepX / 2
                    while (x < bitmap.width) {
                        val pixel = bitmap.getPixel(x, y)
                        val r = (pixel shr 16) and 0xFF
                        val g = (pixel shr 8) and 0xFF
                        val b = pixel and 0xFF
                        if (r > 4 || g > 4 || b > 4) {
                            return@runCatching false
                        }
                        x += stepX
                    }
                    y += stepY
                }
                true
            }.getOrDefault(true)
        }

        /**
         * Downscales an image file on disk and returns `(base64Data, mimeType)` suitable
         * for an ACP `image` content block, or `null` if decoding fails.
         */
        fun encodeImageToBase64(
            localPath: String,
            maxDimensionPx: Int = DEFAULT_MAX_IMAGE_DIM_PX,
            jpegQuality: Int = DEFAULT_JPEG_QUALITY,
        ): Pair<String, String>? {
            val file = File(localPath)
            if (!file.isFile) return null
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

                var sampleSize = 1
                while (
                    (bounds.outWidth / sampleSize) > maxDimensionPx * 2 ||
                    (bounds.outHeight / sampleSize) > maxDimensionPx * 2
                ) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
                val scaled = scaleDownIfNeeded(decoded, maxDimensionPx)
                val out = ByteArrayOutputStream()
                val compressed = scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
                if (scaled !== decoded) scaled.recycle()
                decoded.recycle()
                if (!compressed) return null
                val encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                encoded to "image/jpeg"
            }.getOrNull()
        }

        private fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
            val w = bitmap.width
            val h = bitmap.height
            val longest = maxOf(w, h)
            if (longest <= maxDim) return bitmap
            val ratio = maxDim.toFloat() / longest.toFloat()
            val targetW = (w * ratio).toInt().coerceAtLeast(1)
            val targetH = (h * ratio).toInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        }

        fun formatFileSize(bytes: Long): String {
            return when {
                bytes < 1024L -> "$bytes B"
                bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
                else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            }
        }
    }
}
