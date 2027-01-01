package us.snakepit.agynt.microapp

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

@Serializable
data class MicroAppMetadata(
    val id: String,
    val title: String,
    val language: String,
    val pinned: Boolean = false,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val lastOpenedAtMs: Long,
)

data class MicroAppRecord(
    val id: String,
    val title: String,
    val language: String,
    val sourceHtml: String,
    val pinned: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val lastOpenedAtMs: Long,
    val storageBytes: Long = 0L,
)

class MicroAppQuotaExceededException(message: String) : IOException(message)

/**
 * Isolated file-backed store for offline interactive micro-apps under
 * `/root/agynt/microapps/<appId>/`.
 *
 * Each micro-app gets its own directory containing:
 * - `meta.json`: title, language, pinned flag, timestamps
 * - `source.html`: raw HTML or SVG source
 * - `storage.json`: per-artifact key-value store capped at [maxStorageBytes] (default 1 MB)
 */
class MicroAppStore(
    private val microAppsDir: File,
    private val maxStorageBytes: Long = DEFAULT_MAX_STORAGE_BYTES,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    fun listPinnedApps(): List<MicroAppRecord> = synchronized(lock) {
        if (!microAppsDir.isDirectory) return@synchronized emptyList()
        val dirs = microAppsDir.listFiles()?.filter { it.isDirectory } ?: return@synchronized emptyList()
        dirs.mapNotNull { dir ->
            val id = dir.name
            if (!isValidAppId(id)) return@mapNotNull null
            readAppLocked(id)?.takeIf { it.pinned }
        }.sortedWith(
            compareByDescending<MicroAppRecord> { it.lastOpenedAtMs }
                .thenByDescending { it.updatedAtMs }
                .thenBy { it.title.lowercase(Locale.US) },
        )
    }

    fun getApp(appId: String): MicroAppRecord? = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        readAppLocked(safeId)
    }

    fun isPinned(appId: String): Boolean = synchronized(lock) {
        val safeId = runCatching { requireValidAppId(appId) }.getOrNull() ?: return@synchronized false
        readMetadataLocked(safeId)?.pinned == true
    }

    fun saveOrPinApp(
        appId: String,
        title: String,
        language: String,
        sourceHtml: String,
        pinned: Boolean,
    ): MicroAppRecord = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        val appDir = appDirLocked(safeId)
        appDir.mkdirs()

        val now = clock()
        val existing = readMetadataLocked(safeId)
        val cleanTitle = sanitizeTitle(title, language)
        val cleanLanguage = normalizeLanguage(language)

        val meta = MicroAppMetadata(
            id = safeId,
            title = cleanTitle,
            language = cleanLanguage,
            pinned = pinned,
            createdAtMs = existing?.createdAtMs ?: now,
            updatedAtMs = now,
            lastOpenedAtMs = now,
        )
        writeAtomicLocked(File(appDir, SOURCE_FILENAME), sourceHtml.toByteArray(Charsets.UTF_8))
        writeAtomicLocked(File(appDir, META_FILENAME), json.encodeToString(meta).toByteArray(Charsets.UTF_8))

        val storageFile = File(appDir, STORAGE_FILENAME)
        MicroAppRecord(
            id = meta.id,
            title = meta.title,
            language = meta.language,
            sourceHtml = sourceHtml,
            pinned = meta.pinned,
            createdAtMs = meta.createdAtMs,
            updatedAtMs = meta.updatedAtMs,
            lastOpenedAtMs = meta.lastOpenedAtMs,
            storageBytes = if (storageFile.isFile) storageFile.length() else 0L,
        )
    }

    fun markOpened(appId: String): MicroAppRecord? = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        val existing = readAppLocked(safeId) ?: return@synchronized null
        val now = clock()
        val updatedMeta = MicroAppMetadata(
            id = existing.id,
            title = existing.title,
            language = existing.language,
            pinned = existing.pinned,
            createdAtMs = existing.createdAtMs,
            updatedAtMs = existing.updatedAtMs,
            lastOpenedAtMs = now,
        )
        val appDir = appDirLocked(safeId)
        writeAtomicLocked(File(appDir, META_FILENAME), json.encodeToString(updatedMeta).toByteArray(Charsets.UTF_8))
        existing.copy(lastOpenedAtMs = now)
    }

    fun renameApp(appId: String, newTitle: String): MicroAppRecord? = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        val existing = readAppLocked(safeId) ?: return@synchronized null
        val cleanTitle = sanitizeTitle(newTitle, existing.language)
        val now = clock()
        val updatedMeta = MicroAppMetadata(
            id = existing.id,
            title = cleanTitle,
            language = existing.language,
            pinned = existing.pinned,
            createdAtMs = existing.createdAtMs,
            updatedAtMs = now,
            lastOpenedAtMs = existing.lastOpenedAtMs,
        )
        val appDir = appDirLocked(safeId)
        writeAtomicLocked(File(appDir, META_FILENAME), json.encodeToString(updatedMeta).toByteArray(Charsets.UTF_8))
        existing.copy(title = cleanTitle, updatedAtMs = now)
    }

    fun setPinned(appId: String, pinned: Boolean): MicroAppRecord? = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        val existing = readAppLocked(safeId) ?: return@synchronized null
        val now = clock()
        val updatedMeta = MicroAppMetadata(
            id = existing.id,
            title = existing.title,
            language = existing.language,
            pinned = pinned,
            createdAtMs = existing.createdAtMs,
            updatedAtMs = now,
            lastOpenedAtMs = existing.lastOpenedAtMs,
        )
        val appDir = appDirLocked(safeId)
        writeAtomicLocked(File(appDir, META_FILENAME), json.encodeToString(updatedMeta).toByteArray(Charsets.UTF_8))
        existing.copy(pinned = pinned, updatedAtMs = now)
    }

    fun deleteApp(appId: String): Boolean = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        val appDir = appDirLocked(safeId)
        if (!appDir.exists()) return@synchronized false
        appDir.deleteRecursively()
    }

    fun getStorageValue(appId: String, key: String): String? = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        readStorageMapLocked(safeId)[key]
    }

    fun setStorageValue(appId: String, key: String, value: String): Long = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        if (key.isEmpty() || key.length > MAX_KEY_LENGTH) {
            throw IllegalArgumentException("Storage key must be 1..$MAX_KEY_LENGTH characters.")
        }
        val map = readStorageMapLocked(safeId).toMutableMap()
        map[key] = value
        writeStorageMapLocked(safeId, map)
    }

    fun removeStorageValue(appId: String, key: String): Long = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        val map = readStorageMapLocked(safeId).toMutableMap()
        if (map.remove(key) == null) {
            return@synchronized getStorageBytesLocked(safeId)
        }
        writeStorageMapLocked(safeId, map)
    }

    fun clearStorage(appId: String): Long = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        writeStorageMapLocked(safeId, emptyMap())
    }

    fun listStorageKeys(appId: String): List<String> = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        readStorageMapLocked(safeId).keys.sorted()
    }

    fun getAllStorage(appId: String): Map<String, String> = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        readStorageMapLocked(safeId)
    }

    fun getStorageBytes(appId: String): Long = synchronized(lock) {
        val safeId = requireValidAppId(appId)
        getStorageBytesLocked(safeId)
    }

    private fun getStorageBytesLocked(safeId: String): Long {
        val file = File(appDirLocked(safeId), STORAGE_FILENAME)
        return if (file.isFile) file.length() else 0L
    }

    private fun readStorageMapLocked(safeId: String): Map<String, String> {
        val file = File(appDirLocked(safeId), STORAGE_FILENAME)
        if (!file.isFile) return emptyMap()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) emptyMap() else json.decodeFromString<Map<String, String>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun writeStorageMapLocked(safeId: String, map: Map<String, String>): Long {
        val serialized = json.encodeToString(map)
        val bytes = serialized.toByteArray(Charsets.UTF_8)
        if (bytes.size.toLong() > maxStorageBytes) {
            throw MicroAppQuotaExceededException(
                "Micro-app storage quota exceeded (${bytes.size} bytes > $maxStorageBytes bytes limit).",
            )
        }
        val appDir = appDirLocked(safeId)
        appDir.mkdirs()
        val storageFile = File(appDir, STORAGE_FILENAME)
        writeAtomicLocked(storageFile, bytes)
        return bytes.size.toLong()
    }

    private fun readMetadataLocked(safeId: String): MicroAppMetadata? {
        val metaFile = File(appDirLocked(safeId), META_FILENAME)
        if (!metaFile.isFile) return null
        return runCatching {
            json.decodeFromString<MicroAppMetadata>(metaFile.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun readAppLocked(safeId: String): MicroAppRecord? {
        val appDir = appDirLocked(safeId)
        val meta = readMetadataLocked(safeId) ?: return null
        val sourceFile = File(appDir, SOURCE_FILENAME)
        if (!sourceFile.isFile) return null
        val source = runCatching { sourceFile.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val storageFile = File(appDir, STORAGE_FILENAME)
        return MicroAppRecord(
            id = meta.id,
            title = meta.title,
            language = meta.language,
            sourceHtml = source,
            pinned = meta.pinned,
            createdAtMs = meta.createdAtMs,
            updatedAtMs = meta.updatedAtMs,
            lastOpenedAtMs = meta.lastOpenedAtMs,
            storageBytes = if (storageFile.isFile) storageFile.length() else 0L,
        )
    }

    private fun appDirLocked(safeId: String): File {
        val root = microAppsDir.canonicalFile
        val target = File(root, safeId).canonicalFile
        val rootPath = root.path.trimEnd(File.separatorChar) + File.separator
        if (!target.path.startsWith(rootPath)) {
            throw SecurityException("Micro-app ID escapes microapps directory: $safeId")
        }
        return target
    }

    private fun writeAtomicLocked(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw IOException("Missing parent directory for ${target.name}")
        parent.mkdirs()
        val tmp = File.createTempFile(".microapp_tmp_", ".json", parent)
        try {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    companion object {
        const val DEFAULT_MAX_STORAGE_BYTES: Long = 1_048_576L // 1 MB
        private const val MAX_KEY_LENGTH = 256
        private const val MAX_TITLE_LENGTH = 64
        private const val META_FILENAME = "meta.json"
        private const val SOURCE_FILENAME = "source.html"
        private const val STORAGE_FILENAME = "storage.json"
        private val VALID_ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")
        private val TITLE_TAG_REGEX = Regex("""(?is)<title\b[^>]*>(.*?)</title>""")
        private val H1_TAG_REGEX = Regex("""(?is)<h1\b[^>]*>(.*?)</h1>""")
        private val HTML_TAG_STRIP_REGEX = Regex("""<[^>]+>""")

        fun isValidAppId(appId: String): Boolean = VALID_ID_REGEX.matches(appId)

        fun requireValidAppId(appId: String): String {
            val trimmed = appId.trim()
            if (!isValidAppId(trimmed)) {
                throw IllegalArgumentException("Invalid micro-app ID: $appId")
            }
            return trimmed
        }

        fun computeArtifactId(source: String, language: String): String {
            val normalizedLang = normalizeLanguage(language)
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$normalizedLang\n$source".toByteArray(Charsets.UTF_8))
            val hex = digest.take(6).joinToString("") { "%02x".format(it) }
            return "app_$hex"
        }

        fun deriveTitleFromSource(source: String, language: String): String {
            val titleMatch = TITLE_TAG_REGEX.find(source)?.groupValues?.getOrNull(1)
            val h1Match = H1_TAG_REGEX.find(source)?.groupValues?.getOrNull(1)
            val rawCandidate = (titleMatch ?: h1Match).orEmpty()
                .replace(HTML_TAG_STRIP_REGEX, " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            return sanitizeTitle(rawCandidate, language)
        }

        fun sanitizeTitle(title: String, language: String): String {
            val cleaned = title.replace(Regex("""[\r\n\t]+"""), " ").trim().take(MAX_TITLE_LENGTH)
            if (cleaned.isNotBlank()) return cleaned
            return if (normalizeLanguage(language) == "svg") "SVG Tool" else "Micro-App"
        }

        fun normalizeLanguage(language: String): String =
            if (language.trim().equals("svg", ignoreCase = true)) "svg" else "html"

        fun permissionScopeFor(appId: String): String = "microapp:${requireValidAppId(appId)}"
    }
}
