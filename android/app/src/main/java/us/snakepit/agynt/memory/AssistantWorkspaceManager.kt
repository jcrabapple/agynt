package us.snakepit.agynt.memory

import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PersonaSlugValidator
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class MemoryFileEntry(
    val relativePath: String,
    val displayName: String,
    val category: String, // core | daily | notes | other
    val isCore: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

data class MemorySearchHit(
    val relativePath: String,
    val displayName: String,
    val lineNumber: Int,
    val snippet: String,
)

/**
 * Pure File-based manager for the Hermes-inspired Markdown assistant workspace
 * (`/root/agynt/`) and built-in `agynt` agent profile.
 */
class AssistantWorkspaceManager(
    val workspaceDir: File,
    val agentFile: File,
) {
    fun seedIfMissing() {
        workspaceDir.mkdirs()
        File(workspaceDir, "daily").mkdirs()
        File(workspaceDir, "notes").mkdirs()
        File(workspaceDir, "personas").mkdirs()

        val soul = File(workspaceDir, "SOUL.md")
        if (!soul.exists()) {
            soul.writeText(DEFAULT_SOUL)
        }
        val user = File(workspaceDir, "USER.md")
        if (!user.exists()) {
            user.writeText(DEFAULT_USER)
        }
        val memory = File(workspaceDir, "MEMORY.md")
        if (!memory.exists()) {
            memory.writeText(DEFAULT_MEMORY)
        }

        val resolvedAgentFile = resolveAgentFileForHost(agentFile) ?: return
        resolvedAgentFile.parentFile?.mkdirs()
        if (!resolvedAgentFile.exists()) {
            resolvedAgentFile.writeText(DEFAULT_AGENT_PROFILE)
        }
    }

    /**
     * Reads Markdown instructions for a persona from `/root/agynt/personas/<slug>.md`.
     * For the built-in `agynt` persona, falls back to `SOUL.md` if `personas/agynt.md`
     * has not been created yet so existing user edits to `SOUL.md` are preserved.
     */
    fun readPersonaInstructions(slug: String): String {
        val validSlug = PersonaSlugValidator.requireValid(slug)
        seedIfMissing()
        val personaRel = "personas/$validSlug.md"
        val personaFile = resolveSafeFile(personaRel)
        if (personaFile.isFile) {
            return readFile(personaRel)
        }
        if (validSlug == BuiltinPersonas.SLUG_AGYNT) {
            val soulFile = resolveSafeFile("SOUL.md")
            if (soulFile.isFile) {
                return readFile("SOUL.md")
            }
        }
        return BuiltinPersonas.defaultInstructionsFor(validSlug)
    }

    /**
     * Writes `/root/agynt/personas/<slug>.md` (and mirrors `SOUL.md` for `agynt`)
     * and syncs `.gemini/config/agents/<slug>.md` with YAML frontmatter so
     * `agy acp --stdio --agent <slug>` loads the exact persona profile.
     */
    fun writePersonaAndSyncAgent(persona: PersonaRecord, instructionsMarkdown: String) {
        val validSlug = PersonaSlugValidator.requireValid(persona.slug)
        seedIfMissing()
        val cleanBody = instructionsMarkdown.trimEnd() + "\n"
        writeFile("personas/$validSlug.md", cleanBody)
        if (validSlug == BuiltinPersonas.SLUG_AGYNT) {
            writeRawWorkspaceFile("SOUL.md", cleanBody)
        }
        writeAgentProfile(persona.copy(slug = validSlug), cleanBody)
    }

    /**
     * Ensures every persona in SQLite has a Markdown file under `/root/agynt/personas/<slug>.md`
     * and a synced agent file under `.gemini/config/agents/<slug>.md`.
     * Preserves any existing user edits to `SOUL.md` for the default `agynt` persona.
     */
    fun syncAllPersonas(personas: List<PersonaRecord>) {
        seedIfMissing()
        for (persona in personas) {
            val validSlug = runCatching { PersonaSlugValidator.requireValid(persona.slug) }.getOrNull() ?: continue
            val personaRel = "personas/$validSlug.md"
            val personaFile = resolveSafeFile(personaRel)
            val instructions = when {
                personaFile.isFile -> readFile(personaRel)
                validSlug == BuiltinPersonas.SLUG_AGYNT && resolveSafeFile("SOUL.md").isFile -> {
                    val soulContent = readFile("SOUL.md")
                    writeRawWorkspaceFile(personaRel, soulContent)
                    soulContent
                }
                else -> {
                    val seeded = BuiltinPersonas.defaultInstructionsFor(validSlug)
                    writeRawWorkspaceFile(personaRel, seeded)
                    seeded
                }
            }
            writeAgentProfile(persona.copy(slug = validSlug), instructions)
        }
    }

    /**
     * Deletes a custom persona's prompt file and synced agent profile.
     * Refuses to delete the built-in `agynt` persona.
     */
    fun deletePersonaFiles(slug: String) {
        val validSlug = PersonaSlugValidator.requireValid(slug)
        if (validSlug == BuiltinPersonas.SLUG_AGYNT) {
            throw SecurityException("Built-in agynt persona files cannot be deleted.")
        }
        val promptFile = resolveSafeFile("personas/$validSlug.md")
        if (promptFile.isFile) {
            promptFile.delete()
        }
        val agentTarget = resolveAgentFileForSlug(validSlug)
        if (agentTarget != null && agentTarget.isFile) {
            agentTarget.delete()
        }
    }

    private fun resolveAgentFileForSlug(slug: String): File? {
        val parent = agentFile.parentFile ?: return null
        return resolveAgentFileForHost(File(parent, "$slug.md"))
    }

    private fun writeAgentProfile(persona: PersonaRecord, instructionsMarkdown: String) {
        val target = resolveAgentFileForSlug(persona.slug) ?: return
        target.parentFile?.mkdirs()
        val profileContent = buildAgentProfileMarkdown(persona, instructionsMarkdown)
        val temp = File.createTempFile(".agynt_agent_", ".md", target.parentFile)
        try {
            temp.writeText(profileContent, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private fun buildAgentProfileMarkdown(persona: PersonaRecord, instructionsMarkdown: String): String {
        val cleanDesc = persona.description
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .ifEmpty { "${persona.displayName} persona running on-device via Agynt." }
        val body = instructionsMarkdown.trim()
        return buildString {
            appendLine("---")
            appendLine("name: ${persona.slug}")
            appendLine("description: $cleanDesc")
            appendLine("---")
            appendLine()
            if (body.isNotEmpty()) {
                appendLine(body)
                appendLine()
            }
            appendLine(SHARED_RUNTIME_INSTRUCTIONS)
        }
    }

    /**
     * When `agy` runs inside proot (`HOME=/root`), it may migrate directories like
     * `.gemini/antigravity-cli/agents` into `.gemini/config/agents` and leave an
     * absolute guest symlink pointing to `/root/...`. On the Android host (outside
     * proot), map `/root/...` targets back under the host home dir instead of
     * failing with ENOENT.
     */
    private fun resolveAgentFileForHost(candidate: File): File? {
        val parent = candidate.parentFile ?: return null
        val parentPath = parent.toPath()
        if (Files.isSymbolicLink(parentPath) && !parent.isDirectory) {
            val linkTarget = runCatching { Files.readSymbolicLink(parentPath).toString() }.getOrNull()
                ?: return null
            val hostHome = workspaceDir.parentFile ?: return null
            if (linkTarget.startsWith("/root/")) {
                val mappedParent = File(hostHome, linkTarget.removePrefix("/root/"))
                return File(mappedParent, candidate.name)
            }
            return null
        }
        return candidate
    }

    fun listFiles(): List<MemoryFileEntry> {
        seedIfMissing()
        val root = workspaceDir.canonicalFile
        val core = CORE_FILES.mapNotNull { name ->
            val file = File(root, name)
            if (!file.isFile) return@mapNotNull null
            MemoryFileEntry(
                relativePath = name,
                displayName = name,
                category = "core",
                isCore = true,
                sizeBytes = file.length(),
                lastModifiedMs = file.lastModified(),
            )
        }

        val daily = listSubdirMarkdown(File(root, "daily"), "daily")
        val notes = listSubdirMarkdown(File(root, "notes"), "notes")
        return core + daily + notes
    }

    fun readFile(relativePath: String): String {
        val target = resolveSafeFile(relativePath)
        if (!target.isFile) throw IOException("Memory file not found: $relativePath")
        if (target.length() > MAX_FILE_BYTES) {
            throw IOException("Memory file exceeds 2 MiB limit: $relativePath")
        }
        return target.readText(Charsets.UTF_8)
    }

    fun writeFile(relativePath: String, content: String) {
        val normalized = normalizeRelativePath(relativePath)
        writeRawWorkspaceFile(normalized, content)
        if (normalized == "SOUL.md") {
            // Keep default agynt persona file and synced agent profile aligned when SOUL.md is edited directly.
            val personasDir = File(workspaceDir, "personas")
            if (personasDir.isDirectory) {
                writeRawWorkspaceFile("personas/${BuiltinPersonas.SLUG_AGYNT}.md", content)
                val defaultPersona = BuiltinPersonas.defaults().first()
                writeAgentProfile(defaultPersona, content)
            }
        }
    }

    private fun writeRawWorkspaceFile(relativePath: String, content: String) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) {
            throw IOException("File content exceeds 2 MiB limit.")
        }
        val target = resolveSafeFile(relativePath)
        val parent = target.parentFile ?: throw IOException("Invalid target path.")
        parent.mkdirs()

        val temp = File.createTempFile(".agynt_tmp_", ".md", parent)
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    fun createNote(title: String, content: String): MemoryFileEntry {
        seedIfMissing()
        val cleanTitle = title.trim().ifEmpty { "note" }
        val baseSlug = cleanTitle.lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9]+"""), "-")
            .trim('-')
            .take(48)
            .ifEmpty { "note" }
        val notesDir = File(workspaceDir.canonicalFile, "notes")
        notesDir.mkdirs()

        var candidateName = "$baseSlug.md"
        var suffix = 2
        while (File(notesDir, candidateName).exists()) {
            candidateName = "$baseSlug-$suffix.md"
            suffix++
        }
        val relPath = "notes/$candidateName"
        val body = if (content.isBlank()) "# $cleanTitle\n" else content
        writeFile(relPath, body)
        val created = resolveSafeFile(relPath)
        return MemoryFileEntry(
            relativePath = relPath,
            displayName = created.name,
            category = "notes",
            isCore = false,
            sizeBytes = created.length(),
            lastModifiedMs = created.lastModified(),
        )
    }

    fun deleteFile(relativePath: String): Boolean {
        val normalized = normalizeRelativePath(relativePath)
        if (normalized in CORE_FILES) {
            throw SecurityException("Core memory file cannot be deleted: $normalized")
        }
        val target = resolveSafeFile(normalized)
        return target.isFile && target.delete()
    }

    fun search(query: String): List<MemorySearchHit> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val hits = mutableListOf<MemorySearchHit>()
        for (entry in listFiles()) {
            val content = runCatching { readFile(entry.relativePath) }.getOrNull() ?: continue
            content.lineSequence().forEachIndexed { idx, line ->
                if (line.contains(needle, ignoreCase = true)) {
                    hits.add(
                        MemorySearchHit(
                            relativePath = entry.relativePath,
                            displayName = entry.displayName,
                            lineNumber = idx + 1,
                            snippet = line.trim().take(180),
                        ),
                    )
                }
            }
            if (hits.size >= MAX_SEARCH_HITS) break
        }
        return hits.take(MAX_SEARCH_HITS)
    }

    fun exportZip(outputStream: OutputStream): Int {
        seedIfMissing()
        val root = workspaceDir.canonicalFile
        var count = 0
        ZipOutputStream(outputStream.buffered()).use { zos ->
            root.walkTopDown().forEach { file ->
                if (file == root || Files.isSymbolicLink(file.toPath())) return@forEach
                val rel = root.toPath().relativize(file.toPath()).toString().replace('\\', '/')
                if (file.isFile) {
                    val entry = ZipEntry(rel)
                    zos.putNextEntry(entry)
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                    count++
                }
            }
        }
        return count
    }

    fun importZip(inputStream: InputStream): Int {
        seedIfMissing()
        val root = workspaceDir.canonicalFile
        var extracted = 0
        var totalBytes = 0L
        val buffer = ByteArray(16 * 1024)

        ZipInputStream(inputStream.buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.isDirectory) {
                    val safeDir = resolveSafeFile(entry.name.trimEnd('/'))
                    safeDir.mkdirs()
                    zis.closeEntry()
                    continue
                }
                val safeFile = resolveSafeFile(entry.name)
                safeFile.parentFile?.mkdirs()

                val temp = File.createTempFile(".agynt_imp_", ".tmp", safeFile.parentFile)
                try {
                    var fileBytes = 0L
                    temp.outputStream().use { out ->
                        while (true) {
                            val n = zis.read(buffer)
                            if (n <= 0) break
                            totalBytes += n
                            fileBytes += n
                            if (totalBytes > MAX_ZIP_TOTAL_BYTES || fileBytes > MAX_FILE_BYTES) {
                                throw IOException("ZIP archive exceeds safety size limits.")
                            }
                            out.write(buffer, 0, n)
                        }
                    }
                    if (!temp.renameTo(safeFile)) {
                        temp.copyTo(safeFile, overwrite = true)
                        temp.delete()
                    }
                    extracted++
                } catch (t: Throwable) {
                    temp.delete()
                    throw t
                } finally {
                    zis.closeEntry()
                }
            }
        }
        return extracted
    }

    private fun listSubdirMarkdown(dir: File, category: String): List<MemoryFileEntry> {
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { f -> f.isFile && !Files.isSymbolicLink(f.toPath()) && f.name.endsWith(".md") }
            ?.sortedByDescending { it.lastModified() }
            ?.map { f ->
                MemoryFileEntry(
                    relativePath = "$category/${f.name}",
                    displayName = f.name,
                    category = category,
                    isCore = false,
                    sizeBytes = f.length(),
                    lastModifiedMs = f.lastModified(),
                )
            }
            .orEmpty()
    }

    private fun normalizeRelativePath(raw: String): String {
        val cleaned = raw.replace('\\', '/').trim()
        if (cleaned.isEmpty() || cleaned.startsWith("/")) {
            throw SecurityException("Invalid relative memory path: $raw")
        }
        val parts = cleaned.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) {
            throw SecurityException("Path traversal rejected in memory workspace: $raw")
        }
        return parts.joinToString("/")
    }

    private fun resolveSafeFile(relativePath: String): File {
        val normalized = normalizeRelativePath(relativePath)
        val root = workspaceDir.canonicalFile
        val rootPath = root.toPath().normalize()
        val targetPath = rootPath.resolve(normalized).normalize()
        if (!targetPath.startsWith(rootPath)) {
            throw SecurityException("Memory path escapes workspace root: $relativePath")
        }
        // Check existing path segments are not symlinks escaping workspace.
        var cursor = rootPath
        for (part in rootPath.relativize(targetPath)) {
            cursor = cursor.resolve(part)
            if (Files.isSymbolicLink(cursor)) {
                throw SecurityException("Refusing to traverse symlink in memory workspace: $cursor")
            }
        }
        return targetPath.toFile()
    }

    companion object {
        val CORE_FILES = listOf("SOUL.md", "USER.md", "MEMORY.md")
        const val MAX_FILE_BYTES = 2 * 1024 * 1024
        const val MAX_ZIP_TOTAL_BYTES = 20L * 1024 * 1024
        private const val MAX_SEARCH_HITS = 80

        private val DEFAULT_SOUL = """
            # Agynt Persona

            You are **Agynt**, a calm, concise, practical personal assistant running on the user's phone via Google Antigravity.

            - Lead with clear, direct answers.
            - Respect privacy and confirm before external or destructive actions.
            - Remember durable preferences and facts inside `MEMORY.md` and `USER.md`.
        """.trimIndent() + "\n"

        private const val DEFAULT_USER = "# User Profile\n\nAdd preferences, timezone, and context here.\n"
        private const val DEFAULT_MEMORY = "# Memory\n\nDurable facts learned over time.\n"

        private val SHARED_RUNTIME_INSTRUCTIONS = """
            At the start of conversations involving personal context, read `/root/agynt/USER.md` and `/root/agynt/MEMORY.md` if relevant.
            You have access to the `agynt-android` MCP tools (scoped to the groups enabled for this persona and Mind settings) for phone status, notes, reminders, share inbox, clipboard, calendar, opening links, drafting email/SMS, and posting notifications.
            You can also inspect configured remote workstations via `remote_hosts_list` and hand off coding tasks to Project Mode via `dispatch_remote_task` (requires user approval).
            If Screen Automation (Tier 3) is enabled globally and for this persona, you can use `screen_read_tree`, `screen_tap`, `screen_type`, `screen_scroll`, and `app_launch`; sensitive controls always require explicit one-time approval.
            Actions that write to external apps, hand off tasks, or notify the user require explicit approval through Agynt's Action Guard card.
            Keep replies concise, clear, and well-suited to a mobile screen.
        """.trimIndent()

        private val DEFAULT_AGENT_PROFILE = """
            ---
            name: agynt
            description: Calm personal assistant running on-device via Agynt.
            ---

            You are Agynt, a personal AI assistant running directly on the user's Android phone.
            At the start of conversations involving personal context, read `/root/agynt/SOUL.md`, `/root/agynt/USER.md`, and `/root/agynt/MEMORY.md` if relevant.
            You also have access to the `agynt-android` MCP tools (when enabled by the user) for phone status, notes, reminders, share inbox, clipboard, calendar, opening links, drafting email/SMS, and posting notifications.
            You can also inspect configured remote workstations via `remote_hosts_list` and hand off coding tasks to Project Mode via `dispatch_remote_task` (requires user approval).
            If the user explicitly opts into Screen Automation (Tier 3), you can use `screen_read_tree`, `screen_tap`, `screen_type`, `screen_scroll`, and `app_launch`; sensitive controls always require explicit one-time approval.
            Actions that write to external apps, hand off tasks, or notify the user require explicit approval through Agynt's Action Guard card.
            Keep replies concise, warm, and well-suited to a mobile screen.
        """.trimIndent() + "\n"
    }
}
