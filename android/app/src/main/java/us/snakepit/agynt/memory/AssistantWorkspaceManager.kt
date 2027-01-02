package us.snakepit.agynt.memory

import org.apache.commons.compress.archivers.zip.ZipFile
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PersonaSlugValidator
import us.snakepit.agynt.runtime.SecretRedactor
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class MemoryFileEntry(
    val relativePath: String,
    val displayName: String,
    val category: String, // core | project | daily | notes | other
    val isCore: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val projectSlug: String? = null,
)

data class MemorySearchHit(
    val relativePath: String,
    val displayName: String,
    val lineNumber: Int,
    val snippet: String,
)

data class MemoryBriefFileSummary(
    val relativePath: String,
    val displayName: String,
    val summary: String,
    val sizeBytes: Long,
    val isDefaultSelected: Boolean,
)

data class CompiledMemoryBrief(
    val markdown: String,
    val includedFiles: List<String>,
    val charCount: Int,
    val maxChars: Int,
    val wasTruncated: Boolean,
)

enum class AssistantTone(
    val label: String,
    val summary: String,
    val guidance: String,
) {
    CALM_CONCISE(
        label = "Calm & Concise",
        summary = "calm, concise, practical",
        guidance = "Lead with clear, direct answers and keep replies crisp.",
    ),
    WARM_FRIENDLY(
        label = "Warm & Friendly",
        summary = "warm, approachable, supportive",
        guidance = "Be encouraging, conversational, and easy to talk to while staying helpful.",
    ),
    DIRECT_TECHNICAL(
        label = "Direct & Technical",
        summary = "direct, precise, technical",
        guidance = "Prioritize technical accuracy, structured details, and minimal filler.",
    ),
}

data class ZipImportResult(
    val fileCount: Int,
    val importedPaths: Set<String>,
) {
    val includesSoul: Boolean
        get() = importedPaths.any { it.equals("SOUL.md", ignoreCase = true) }
}

data class ZipPreviewEntry(
    val relativePath: String,
    val sizeBytes: Long,
    val willOverwrite: Boolean,
    val isCore: Boolean,
)

data class ZipImportPreview(
    val entries: List<ZipPreviewEntry>,
    val totalBytes: Long,
) {
    val toAdd: List<ZipPreviewEntry>
        get() = entries.filterNot { it.willOverwrite }

    val toOverwrite: List<ZipPreviewEntry>
        get() = entries.filter { it.willOverwrite }

    val coreOverwrites: List<ZipPreviewEntry>
        get() = entries.filter { it.willOverwrite && it.isCore }
}

object PersonalizationRules {
    fun shouldAutoCompleteForReturningUser(
        alreadyCompleted: Boolean,
        hasSavedConversations: Boolean,
        hasModifiedSoul: Boolean,
    ): Boolean = !alreadyCompleted && (hasSavedConversations || hasModifiedSoul)

    fun shouldPreserveRestoredSoul(
        backupSoulRestoreCount: Int,
        hasEditedPersonaAfterRestore: Boolean,
    ): Boolean = backupSoulRestoreCount > 0 && !hasEditedPersonaAfterRestore
}

interface WorkspaceCheckpointRecorder {
    fun capturePreMutation(relativePath: String, targetFile: File)
    fun recordPostMutation(relativePath: String, targetFile: File)
}

/**
 * Pure File-based manager for the Hermes-inspired Markdown assistant workspace
 * (`/root/agynt/`) and built-in `agynt` agent profile.
 */
class AssistantWorkspaceManager(
    val workspaceDir: File,
    val agentFile: File,
) {
    @Volatile
    var checkpointRecorder: WorkspaceCheckpointRecorder? = null

    val microAppsDir: File
        get() = File(workspaceDir, MICROAPPS_DIR)

    fun seedIfMissing() {
        workspaceDir.mkdirs()
        File(workspaceDir, "daily").mkdirs()
        File(workspaceDir, "notes").mkdirs()
        File(workspaceDir, PROJECTS_DIR).mkdirs()
        val skillsDir = File(workspaceDir, SKILLS_DIR)
        skillsDir.mkdirs()
        File(workspaceDir, "personas").mkdirs()
        File(workspaceDir, MICROAPPS_DIR).mkdirs()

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
        val starterSkillDir = File(skillsDir, STARTER_SKILL_SLUG)
        val starterSkillFile = File(starterSkillDir, SKILL_FILENAME)
        if (!starterSkillFile.exists()) {
            starterSkillDir.mkdirs()
            starterSkillFile.writeText(DEFAULT_SKILL_CREATOR)
        }

        val resolvedAgentFile = resolveAgentFileForHost(agentFile) ?: return
        if (!ensureContainedAgentParent(resolvedAgentFile)) return
        if (Files.isSymbolicLink(resolvedAgentFile.toPath())) return
        if (!resolvedAgentFile.exists()) {
            resolvedAgentFile.writeText(DEFAULT_AGENT_PROFILE)
        } else {
            val existingProfile = runCatching { resolvedAgentFile.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
            if (!existingProfile.contains("/root/agynt/skills/")) {
                val sep = if (existingProfile.endsWith("\n")) "" else "\n"
                runCatching {
                    resolvedAgentFile.writeText(existingProfile + sep + SKILLS_PROFILE_PARAGRAPH + "\n")
                }
            }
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
     * with raw template tokens intact, and syncs `.gemini/config/agents/<slug>.md`
     * with YAML frontmatter and resolved dynamic `{{variable}}` placeholders so
     * `agy acp --stdio --agent <slug>` loads the live persona profile.
     */
    fun writePersonaAndSyncAgent(
        persona: PersonaRecord,
        instructionsMarkdown: String,
        variableContext: PromptVariableContext? = null,
    ) {
        val validSlug = PersonaSlugValidator.requireValid(persona.slug)
        seedIfMissing()
        val cleanBody = instructionsMarkdown.trimEnd() + "\n"
        writeFile("personas/$validSlug.md", cleanBody)
        if (validSlug == BuiltinPersonas.SLUG_AGYNT) {
            writeRawWorkspaceFile("SOUL.md", cleanBody)
        }
        val normalizedPersona = persona.copy(slug = validSlug)
        writeAgentProfile(
            persona = normalizedPersona,
            instructionsMarkdown = cleanBody,
            variableContext = variableContext ?: PromptVariableContext.forPersona(normalizedPersona),
        )
    }

    /**
     * Re-evaluates dynamic `{{variable}}` placeholders from the raw template in
     * `personas/<slug>.md` (or `SOUL.md` for `agynt`) and writes the resolved
     * agent profile to `.gemini/config/agents/<slug>.md` without altering the raw template.
     */
    fun syncPersonaAgentProfile(
        persona: PersonaRecord,
        variableContext: PromptVariableContext = PromptVariableContext.forPersona(persona),
    ) {
        val validSlug = PersonaSlugValidator.requireValid(persona.slug)
        val rawInstructions = readPersonaInstructions(validSlug)
        writeAgentProfile(
            persona = persona.copy(slug = validSlug),
            instructionsMarkdown = rawInstructions,
            variableContext = variableContext,
        )
    }

    /**
     * Ensures every persona in SQLite has a Markdown file under `/root/agynt/personas/<slug>.md`
     * and a synced agent file under `.gemini/config/agents/<slug>.md`.
     * Preserves any existing user edits to `SOUL.md` for the default `agynt` persona.
     */
    fun syncAllPersonas(
        personas: List<PersonaRecord>,
        variableContextProvider: (PersonaRecord) -> PromptVariableContext = { PromptVariableContext.forPersona(it) },
    ) {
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
            val normalizedPersona = persona.copy(slug = validSlug)
            writeAgentProfile(
                persona = normalizedPersona,
                instructionsMarkdown = instructions,
                variableContext = variableContextProvider(normalizedPersona),
            )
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
        if (agentTarget != null &&
            isContainedHostParent(agentTarget.parentFile) &&
            !Files.isSymbolicLink(agentTarget.toPath())
        ) {
            runCatching { Files.deleteIfExists(agentTarget.toPath()) }
        }
    }

    private fun resolveAgentFileForSlug(
        slug: String,
        allowReplaceContainedGuestSymlink: Boolean = false,
    ): File? {
        val parent = agentFile.parentFile ?: return null
        return resolveAgentFileForHost(
            candidate = File(parent, "$slug.md"),
            allowReplaceContainedGuestSymlink = allowReplaceContainedGuestSymlink,
        )
    }

    private fun writeAgentProfile(
        persona: PersonaRecord,
        instructionsMarkdown: String,
        variableContext: PromptVariableContext = PromptVariableContext.forPersona(persona),
    ) {
        val target = resolveAgentFileForSlug(
            slug = persona.slug,
            allowReplaceContainedGuestSymlink = true,
        ) ?: return
        if (!ensureContainedAgentParent(target)) return
        val targetPath = target.toPath()
        if (Files.isSymbolicLink(targetPath) && !isContainedDanglingGuestRootSymlink(targetPath)) {
            return
        }
        val profileContent = buildAgentProfileMarkdown(persona, instructionsMarkdown, variableContext)
        val temp = File.createTempFile(".agynt_agent_", ".md", target.parentFile)
        try {
            temp.writeText(profileContent, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                if (Files.isSymbolicLink(targetPath)) {
                    Files.move(temp.toPath(), targetPath, StandardCopyOption.REPLACE_EXISTING)
                } else {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private fun buildAgentProfileMarkdown(
        persona: PersonaRecord,
        instructionsMarkdown: String,
        variableContext: PromptVariableContext = PromptVariableContext.forPersona(persona),
    ): String {
        val cleanDisplayName = persona.displayName
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .ifEmpty { persona.slug }
        val cleanDesc = persona.description
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .ifEmpty { "$cleanDisplayName persona running on-device via Agynt." }
        val quotedDesc = "\"" + cleanDesc.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val body = PromptVariableEngine.interpolate(instructionsMarkdown, variableContext).trim()
        return buildString {
            appendLine("---")
            appendLine("name: ${persona.slug}")
            appendLine("description: $quotedDesc")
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
     * failing with ENOENT, while strictly enforcing hostHome containment and
     * rejecting symlink escapes on ancestors, parent dirs, mapped destinations,
     * and target files.
     */
    private fun resolveAgentFileForHost(
        candidate: File,
        allowReplaceContainedGuestSymlink: Boolean = false,
    ): File? {
        val hostHome = workspaceDir.parentFile ?: return null
        val hostHomeCanonical = runCatching { hostHome.canonicalFile.toPath().normalize() }.getOrNull()
            ?: return null
        val hostHomeAbs = hostHome.toPath().toAbsolutePath().normalize()
        val candidateName = candidate.name
        if (candidateName.isEmpty() ||
            candidateName == "." ||
            candidateName == ".." ||
            candidateName.contains('/') ||
            candidateName.contains('\\') ||
            candidateName.contains('\u0000')
        ) {
            return null
        }

        val candidateAbs = candidate.toPath().toAbsolutePath().normalize()
        val relCandidate = when {
            candidateAbs.startsWith(hostHomeAbs) && candidateAbs != hostHomeAbs ->
                hostHomeAbs.relativize(candidateAbs)
            candidateAbs.startsWith(hostHomeCanonical) && candidateAbs != hostHomeCanonical ->
                hostHomeCanonical.relativize(candidateAbs)
            else -> return null
        }
        val rebasedCandidate = hostHomeCanonical.resolve(relCandidate).normalize()
        if (!rebasedCandidate.startsWith(hostHomeCanonical) || rebasedCandidate == hostHomeCanonical) {
            return null
        }
        val rebasedParent = rebasedCandidate.parent ?: return null
        if (!rebasedParent.startsWith(hostHomeCanonical)) {
            return null
        }

        var resolvedParent = hostHomeCanonical
        if (rebasedParent != hostHomeCanonical) {
            val relParent = hostHomeCanonical.relativize(rebasedParent)
            val segmentCount = relParent.nameCount
            var cursor = hostHomeCanonical
            for (i in 0 until segmentCount) {
                cursor = cursor.resolve(relParent.getName(i))
                if (Files.isSymbolicLink(cursor)) {
                    if (i < segmentCount - 1) {
                        // Reject any symlink on intermediate ancestors (e.g. .gemini or .gemini/config).
                        return null
                    }
                    val linkTarget = runCatching { Files.readSymbolicLink(cursor).toString() }.getOrNull()
                        ?: return null
                    val mappedParent = resolveContainedGuestRootPath(hostHomeCanonical, linkTarget)
                        ?: return null
                    cursor = mappedParent
                }
            }
            resolvedParent = cursor
        }

        val resolvedTarget = resolvedParent.resolve(candidateName).normalize()
        if (!resolvedTarget.startsWith(hostHomeCanonical) ||
            resolvedTarget == hostHomeCanonical ||
            resolvedTarget.parent != resolvedParent
        ) {
            return null
        }
        if (Files.isSymbolicLink(resolvedTarget)) {
            if (!allowReplaceContainedGuestSymlink ||
                !isContainedDanglingGuestRootSymlink(resolvedTarget, hostHomeCanonical)
            ) {
                return null
            }
        }
        return resolvedTarget.toFile()
    }

    private fun resolveContainedGuestRootPath(hostHomeCanonical: Path, linkTarget: String): Path? {
        if (linkTarget.contains('\u0000') || linkTarget.contains('\\')) {
            return null
        }
        val mapped = when {
            linkTarget == "/root" || linkTarget == "/root/" -> hostHomeCanonical
            linkTarget.startsWith("/root/") -> {
                val rawRel = linkTarget.removePrefix("/root/")
                val segments = rawRel.split('/')
                if (segments.any { it == ".." }) {
                    return null
                }
                val cleanParts = segments.filter { it.isNotEmpty() && it != "." }
                if (cleanParts.isEmpty()) {
                    hostHomeCanonical
                } else {
                    hostHomeCanonical.resolve(cleanParts.joinToString("/")).normalize()
                }
            }
            else -> return null
        }
        if (!mapped.startsWith(hostHomeCanonical)) {
            return null
        }
        if (!hasNoSymlinkSegmentsUnder(hostHomeCanonical, mapped)) {
            return null
        }
        return mapped
    }

    private fun isContainedDanglingGuestRootSymlink(
        targetPath: Path,
        hostHomeCanonical: Path? = hostHomeCanonicalPath(),
    ): Boolean {
        val canonicalHome = hostHomeCanonical ?: return false
        if (!Files.isSymbolicLink(targetPath) || Files.exists(targetPath)) {
            return false
        }
        val linkTarget = runCatching { Files.readSymbolicLink(targetPath).toString() }.getOrNull()
            ?: return false
        val mapped = resolveContainedGuestRootPath(canonicalHome, linkTarget) ?: return false
        return mapped != canonicalHome
    }

    private fun hostHomeCanonicalPath(): Path? {
        val hostHome = workspaceDir.parentFile ?: return null
        return runCatching { hostHome.canonicalFile.toPath().normalize() }.getOrNull()
    }

    private fun hasNoSymlinkSegmentsUnder(rootCanonical: Path, descendant: Path): Boolean {
        if (!descendant.startsWith(rootCanonical)) return false
        if (descendant == rootCanonical) return true
        var cursor = rootCanonical
        for (part in rootCanonical.relativize(descendant)) {
            cursor = cursor.resolve(part)
            if (Files.isSymbolicLink(cursor)) {
                return false
            }
        }
        return true
    }

    private fun isContainedHostParent(parent: File?): Boolean {
        val dir = parent ?: return false
        val hostHomeCanonical = hostHomeCanonicalPath() ?: return false
        val parentCanonical = runCatching { dir.canonicalFile.toPath().normalize() }.getOrNull()
            ?: return false
        if (!parentCanonical.startsWith(hostHomeCanonical)) {
            return false
        }
        val parentAbs = dir.toPath().toAbsolutePath().normalize()
        if (parentAbs.startsWith(hostHomeCanonical) && !hasNoSymlinkSegmentsUnder(hostHomeCanonical, parentAbs)) {
            return false
        }
        return hasNoSymlinkSegmentsUnder(hostHomeCanonical, parentCanonical)
    }

    private fun ensureContainedAgentParent(target: File): Boolean {
        val parent = target.parentFile ?: return false
        if (!isContainedHostParent(parent)) {
            return false
        }
        parent.mkdirs()
        return isContainedHostParent(parent)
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

        val projects = listProjectMemoryEntries(root)
        val daily = listSubdirMarkdown(File(root, "daily"), "daily")
        val notes = listSubdirMarkdown(File(root, "notes"), "notes")
        return projects + core + daily + notes
    }

    private fun listProjectMemoryEntries(root: File): List<MemoryFileEntry> {
        val projectsDir = File(root, PROJECTS_DIR)
        if (!projectsDir.isDirectory || Files.isSymbolicLink(projectsDir.toPath())) return emptyList()
        return projectsDir.listFiles { f ->
            f.isDirectory && !Files.isSymbolicLink(f.toPath()) && normalizeProjectSlug(f.name) == f.name
        }
            ?.sortedBy { it.name.lowercase(Locale.US) }
            ?.mapNotNull { dir ->
                val memFile = File(dir, PROJECT_MEMORY_FILENAME)
                if (!memFile.isFile || Files.isSymbolicLink(memFile.toPath())) return@mapNotNull null
                val slug = dir.name
                val relPath = projectMemoryPath(slug)
                MemoryFileEntry(
                    relativePath = relPath,
                    displayName = relPath,
                    category = "project",
                    isCore = false,
                    sizeBytes = memFile.length(),
                    lastModifiedMs = memFile.lastModified(),
                    projectSlug = slug,
                )
            }
            .orEmpty()
    }

    fun listProjectSlugs(): List<String> {
        seedIfMissing()
        return listProjectMemoryEntries(workspaceDir.canonicalFile)
            .mapNotNull { it.projectSlug }
    }

    fun listProjectMemoryContents(): List<Pair<String, String>> {
        seedIfMissing()
        return listProjectMemoryEntries(workspaceDir.canonicalFile)
            .mapNotNull { entry ->
                val raw = runCatching { readFile(entry.relativePath) }.getOrNull()?.trim() ?: return@mapNotNull null
                if (raw.isEmpty()) return@mapNotNull null
                entry.relativePath to SecretRedactor.redact(raw)
            }
    }

    fun readProjectMemory(projectSlug: String): String? {
        val validSlug = normalizeProjectSlug(projectSlug) ?: return null
        val relPath = projectMemoryPath(validSlug)
        val file = runCatching { resolveSafeFile(relPath) }.getOrNull() ?: return null
        if (!file.isFile) return null
        return runCatching { readFile(relPath) }.getOrNull()
    }

    fun saveStagedConsolidationProposal(proposal: MemoryConsolidationProposal) {
        seedIfMissing()
        val encoded = MemoryConsolidationEngine.encodeProposal(proposal)
        writeRawWorkspaceFile(STAGED_CONSOLIDATION_FILENAME, encoded, recordCheckpoint = false)
    }

    fun loadStagedConsolidationProposal(): MemoryConsolidationProposal? {
        val target = runCatching { resolveSafeFile(STAGED_CONSOLIDATION_FILENAME) }.getOrNull() ?: return null
        if (!target.isFile) return null
        val raw = runCatching { readFile(STAGED_CONSOLIDATION_FILENAME) }.getOrNull() ?: return null
        return MemoryConsolidationEngine.decodeProposal(raw)?.takeUnless { it.isEmpty }
    }

    fun clearStagedConsolidationProposal(): Boolean {
        val target = runCatching { resolveSafeFile(STAGED_CONSOLIDATION_FILENAME) }.getOrNull() ?: return false
        return target.isFile && target.delete()
    }

    @Volatile
    internal var onFileRead: ((Thread) -> Unit)? = null

    fun readFile(relativePath: String): String {
        onFileRead?.invoke(Thread.currentThread())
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
                val existingAgentFile = resolveAgentFileForSlug(BuiltinPersonas.SLUG_AGYNT)
                val existingDesc = existingAgentFile?.takeIf { it.isFile }?.let { file ->
                    runCatching {
                        file.useLines { lines ->
                            lines.drop(1).takeWhile { it.trim() != "---" }
                                .firstOrNull { it.trimStart().startsWith("description:") }
                                ?.substringAfter(":")?.trim()
                                ?.removeSurrounding("\"")
                                ?.replace("\\\"", "\"")
                                ?.replace("\\\\", "\\")
                        }
                    }.getOrNull()
                }
                val defaultPersona = BuiltinPersonas.defaults().first().let { def ->
                    if (!existingDesc.isNullOrBlank()) def.copy(description = existingDesc) else def
                }
                writeAgentProfile(defaultPersona, content)
            }
        }
    }

    private fun writeRawWorkspaceFile(
        relativePath: String,
        content: String,
        recordCheckpoint: Boolean = true,
    ) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) {
            throw IOException("File content exceeds 2 MiB limit.")
        }
        val normalized = normalizeRelativePath(relativePath)
        val target = resolveSafeFile(normalized)
        val parent = target.parentFile ?: throw IOException("Invalid target path.")
        parent.mkdirs()

        val recorder = if (recordCheckpoint) checkpointRecorder else null
        recorder?.capturePreMutation(normalized, target)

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
        recorder?.recordPostMutation(normalized, target)
    }

    internal fun resolveSafeWorkspaceFile(relativePath: String): File =
        resolveSafeFile(normalizeRelativePath(relativePath))

    /**
     * Restores raw file bytes from a saved workspace checkpoint without recording a new checkpoint.
     */
    fun restoreFileFromCheckpoint(relativePath: String, bytes: ByteArray) {
        if (bytes.size > MAX_FILE_BYTES) {
            throw IOException("Restored file content exceeds 2 MiB limit.")
        }
        val normalized = normalizeRelativePath(relativePath)
        val target = resolveSafeFile(normalized)
        val parent = target.parentFile ?: throw IOException("Invalid target path.")
        parent.mkdirs()
        val temp = File.createTempFile(".agynt_restore_", ".md", parent)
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

    /**
     * Deletes a workspace file created during a rolled-back turn without recording a new checkpoint.
     */
    fun deleteFileFromCheckpoint(relativePath: String): Boolean {
        val normalized = normalizeRelativePath(relativePath)
        if (normalized in CORE_FILES) {
            throw SecurityException("Core memory file cannot be deleted: $normalized")
        }
        val target = resolveSafeFile(normalized)
        return target.isFile && target.delete()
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
        if (!target.isFile) return false
        val recorder = checkpointRecorder
        recorder?.capturePreMutation(normalized, target)
        val deleted = target.delete()
        if (deleted) {
            recorder?.recordPostMutation(normalized, target)
        }
        return deleted
    }

    // ── Project Mode Memory Brief & Daily Log Writer ─────────────────────────

    /**
     * Lists workspace files eligible to attach to a Project Mode memory brief:
     * `USER.md`, `MEMORY.md`, user notes under `notes/`, and up to 3 most recent
     * `daily/YYYY-MM-DD.md` logs.
     */
    fun listSelectableBriefFiles(activeProjectSlug: String? = null): List<MemoryBriefFileSummary> {
        seedIfMissing()
        val root = workspaceDir.canonicalFile
        val result = mutableListOf<MemoryBriefFileSummary>()

        val validProjectSlug = activeProjectSlug?.let { normalizeProjectSlug(it) }
        if (validProjectSlug != null) {
            val relPath = projectMemoryPath(validProjectSlug)
            val file = runCatching { resolveSafeFile(relPath) }.getOrNull()
            if (file != null && file.isFile && !Files.isSymbolicLink(file.toPath())) {
                val snippet = extractBriefSummaryLine(
                    raw = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault(""),
                    fallback = "Project memory for $validProjectSlug",
                )
                result.add(
                    MemoryBriefFileSummary(
                        relativePath = relPath,
                        displayName = relPath,
                        summary = snippet,
                        sizeBytes = file.length(),
                        isDefaultSelected = true,
                    ),
                )
            }
        }

        for (coreName in DEFAULT_BRIEF_FILES) {
            val file = File(root, coreName)
            if (!file.isFile || Files.isSymbolicLink(file.toPath())) continue
            val snippet = extractBriefSummaryLine(
                raw = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault(""),
                fallback = when (coreName) {
                    "USER.md" -> "Coding conventions & personal preferences"
                    "MEMORY.md" -> "Durable project context & architecture notes"
                    else -> coreName
                },
            )
            result.add(
                MemoryBriefFileSummary(
                    relativePath = coreName,
                    displayName = coreName,
                    summary = snippet,
                    sizeBytes = file.length(),
                    isDefaultSelected = true,
                ),
            )
        }

        val notesDir = File(root, "notes")
        if (notesDir.isDirectory && !Files.isSymbolicLink(notesDir.toPath())) {
            notesDir.listFiles { f -> f.isFile && !Files.isSymbolicLink(f.toPath()) && f.name.endsWith(".md") }
                ?.sortedBy { it.name.lowercase(Locale.US) }
                ?.forEach { noteFile ->
                    val relPath = "notes/${noteFile.name}"
                    val snippet = extractBriefSummaryLine(
                        raw = runCatching { noteFile.readText(Charsets.UTF_8) }.getOrDefault(""),
                        fallback = "Personal note",
                    )
                    result.add(
                        MemoryBriefFileSummary(
                            relativePath = relPath,
                            displayName = relPath,
                            summary = snippet,
                            sizeBytes = noteFile.length(),
                            isDefaultSelected = false,
                        ),
                    )
                }
        }

        val dailyDir = File(root, "daily")
        if (dailyDir.isDirectory && !Files.isSymbolicLink(dailyDir.toPath())) {
            dailyDir.listFiles { f ->
                f.isFile && !Files.isSymbolicLink(f.toPath()) && DAILY_BRIEF_FILENAME_REGEX.matches(f.name)
            }
                ?.sortedByDescending { it.name }
                ?.take(MAX_RECENT_DAILY_BRIEF_FILES)
                ?.forEach { dailyFile ->
                    val relPath = "daily/${dailyFile.name}"
                    val snippet = extractBriefSummaryLine(
                        raw = runCatching { dailyFile.readText(Charsets.UTF_8) }.getOrDefault(""),
                        fallback = "Recent daily summary",
                    )
                    result.add(
                        MemoryBriefFileSummary(
                            relativePath = relPath,
                            displayName = relPath,
                            summary = snippet,
                            sizeBytes = dailyFile.length(),
                            isDefaultSelected = false,
                        ),
                    )
                }
        }
        return result
    }

    /**
     * Reads up to [limit] most recent `daily/YYYY-MM-DD.md` files (newest first)
     * with secrets redacted, for review-first memory consolidation.
     */
    fun listRecentDailyLogContents(limit: Int = 7): List<Pair<String, String>> {
        seedIfMissing()
        val root = workspaceDir.canonicalFile
        val dailyDir = File(root, "daily")
        if (!dailyDir.isDirectory || Files.isSymbolicLink(dailyDir.toPath())) return emptyList()
        return dailyDir.listFiles { f ->
            f.isFile && !Files.isSymbolicLink(f.toPath()) && DAILY_BRIEF_FILENAME_REGEX.matches(f.name)
        }
            ?.sortedByDescending { it.name }
            ?.take(limit.coerceAtLeast(1))
            ?.mapNotNull { file ->
                val relPath = "daily/${file.name}"
                val raw = runCatching { readFile(relPath) }.getOrNull()?.trim() ?: return@mapNotNull null
                if (raw.isEmpty()) return@mapNotNull null
                relPath to SecretRedactor.redact(raw)
            }
            .orEmpty()
    }

    /**
     * Reads a workspace file for preview in Project Mode with all detected secrets redacted.
     */
    fun readRedactedPreview(relativePath: String, maxChars: Int = DEFAULT_MEMORY_BRIEF_MAX_CHARS): String {
        val raw = readFile(relativePath)
        val redacted = SecretRedactor.redact(raw).trim()
        return if (redacted.length <= maxChars) redacted else redacted.take(maxChars - 1).trimEnd() + "…"
    }

    /**
     * Compiles a bounded, secret-redacted Markdown memory brief from `USER.md`,
     * `MEMORY.md`, optional user-selected `notes/` Markdown files, and recent
     * `daily/YYYY-MM-DD.md` logs. Preserves `USER.md` and `MEMORY.md` priority
     * before truncating notes or daily logs.
     */
    fun compileMemoryBrief(
        selectedRelativePaths: Collection<String> = DEFAULT_BRIEF_FILES,
        maxChars: Int = DEFAULT_MEMORY_BRIEF_MAX_CHARS,
        projectSlug: String? = null,
    ): CompiledMemoryBrief {
        seedIfMissing()
        val budget = maxChars.coerceAtLeast(256)
        val validProjectSlug = projectSlug?.let { normalizeProjectSlug(it) }
        val activeProjectPath = validProjectSlug?.let { projectMemoryPath(it) }

        val allowedSelected = linkedSetOf<String>()
        for (raw in selectedRelativePaths) {
            val normalized = runCatching { normalizeRelativePath(raw) }.getOrNull() ?: continue
            if (!isAllowedBriefPath(normalized)) continue
            // Never allow another project's MEMORY.md to leak into this brief.
            if (isProjectMemoryPath(normalized) && normalized != activeProjectPath) continue
            allowedSelected.add(normalized)
        }

        val corePaths = mutableListOf<String>()
        if ("USER.md" in allowedSelected) corePaths.add("USER.md")
        if ("MEMORY.md" in allowedSelected) corePaths.add("MEMORY.md")

        val extraPaths = mutableListOf<String>()
        allowedSelected.filterTo(extraPaths) { it.startsWith("notes/") }
        val dailyPaths = allowedSelected
            .filter { DAILY_BRIEF_PATH_REGEX.matches(it) }
            .sortedDescending()
            .take(MAX_RECENT_DAILY_BRIEF_FILES)
        extraPaths.addAll(dailyPaths)

        fun loadRedacted(relPath: String): String? {
            val file = runCatching { resolveSafeFile(relPath) }.getOrNull() ?: return null
            if (!file.isFile) return null
            val rawContent = runCatching { readFile(relPath) }.getOrNull() ?: return null
            return SecretRedactor.redact(rawContent).trim().takeIf { it.isNotEmpty() }
        }

        val projectContent = activeProjectPath?.let { loadRedacted(it) }
        if (corePaths.isEmpty() && projectContent == null && extraPaths.isEmpty()) {
            return CompiledMemoryBrief(
                markdown = "",
                includedFiles = emptyList(),
                charCount = 0,
                maxChars = budget,
                wasTruncated = false,
            )
        }

        val included = mutableListOf<String>()
        val builder = StringBuilder()
        var truncated = false
        val truncSuffix = "\n… (truncated to memory brief budget)"

        fun appendEntry(relPath: String, redacted: String, maxAllowedTotal: Int): Boolean {
            val header = if (builder.isEmpty()) "### $relPath\n" else "\n\n### $relPath\n"
            val remaining = maxAllowedTotal - builder.length
            if (remaining <= header.length + 16) {
                truncated = true
                return false
            }
            builder.append(header)
            included.add(relPath)
            val bodySpace = maxAllowedTotal - builder.length
            if (redacted.length <= bodySpace) {
                builder.append(redacted)
                return true
            }
            val keep = (bodySpace - truncSuffix.length).coerceAtLeast(0)
            builder.append(redacted.take(keep).trimEnd())
            if (builder.length + truncSuffix.length <= maxAllowedTotal) {
                builder.append(truncSuffix)
            }
            truncated = true
            return false
        }

        // Reserve a bounded slice for the active project memory file so global core files
        // cannot crowd it out (and vice versa) under DEFAULT_MEMORY_BRIEF_MAX_CHARS.
        val reservedProjectChars = if (activeProjectPath != null && projectContent != null) {
            val neededWithHeader = projectContent.length + "\n\n### $activeProjectPath\n".length
            minOf(neededWithHeader, (budget * PROJECT_BRIEF_RESERVED_PERCENT) / 100)
        } else {
            0
        }
        val globalCoreLimit = (budget - reservedProjectChars).coerceAtLeast(128)

        for (relPath in corePaths) {
            val redacted = loadRedacted(relPath) ?: continue
            if (!appendEntry(relPath, redacted, globalCoreLimit)) {
                break
            }
        }

        if (activeProjectPath != null && projectContent != null) {
            appendEntry(activeProjectPath, projectContent, budget)
        }

        if (builder.length < budget) {
            for (relPath in extraPaths) {
                val redacted = loadRedacted(relPath) ?: continue
                if (!appendEntry(relPath, redacted, budget)) {
                    break
                }
            }
        }

        val finalMarkdown = builder.toString().trim()
        return CompiledMemoryBrief(
            markdown = finalMarkdown,
            includedFiles = included,
            charCount = finalMarkdown.length,
            maxChars = budget,
            wasTruncated = truncated,
        )
    }

    /**
     * Creates or appends a timestamped distillation section to `/root/agynt/daily/YYYY-MM-DD.md`.
     */
    fun appendDailyLog(
        dateStr: String,
        heading: String,
        bodyMarkdown: String,
    ): MemoryFileEntry {
        seedIfMissing()
        val safeDate = validateDailyDate(dateStr)
        val relPath = "daily/$safeDate.md"
        val cleanHeading = heading.replace('\n', ' ').replace('\r', ' ').trim().ifEmpty { "Project Session" }
        val cleanBody = SecretRedactor.redact(bodyMarkdown).trim()
        if (cleanBody.isEmpty()) {
            throw IllegalArgumentException("Daily log entry body cannot be empty.")
        }

        val target = resolveSafeFile(relPath)
        val existing = if (target.isFile) runCatching { readFile(relPath) }.getOrDefault("") else ""
        val section = "## $cleanHeading\n\n$cleanBody\n"
        val updated = if (existing.isBlank()) {
            "# Daily Log — $safeDate\n\n$section"
        } else {
            val base = existing.trimEnd()
            "$base\n\n$section"
        }
        writeRawWorkspaceFile(relPath, updated)
        val written = resolveSafeFile(relPath)
        return MemoryFileEntry(
            relativePath = relPath,
            displayName = written.name,
            category = "daily",
            isCore = false,
            sizeBytes = written.length(),
            lastModifiedMs = written.lastModified(),
        )
    }

    /**
     * Appends a single user-approved durable fact to `projects/<projectSlug>/MEMORY.md`
     * (when [projectSlug] is provided and valid) or global `MEMORY.md` without overwriting
     * existing content.
     */
    fun appendFactToMemory(factLine: String, projectSlug: String? = null) {
        seedIfMissing()
        val cleanFact = SecretRedactor.redact(factLine)
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .removePrefix("- ")
            .removePrefix("* ")
            .trim()
        if (cleanFact.isEmpty()) return

        val validSlug = projectSlug?.let { normalizeProjectSlug(it) }
        val targetPath = if (validSlug != null) projectMemoryPath(validSlug) else "MEMORY.md"
        val defaultHeader = if (validSlug != null) {
            "# Project Memory — $validSlug\n"
        } else {
            DEFAULT_MEMORY
        }
        val existing = runCatching { readFile(targetPath) }.getOrDefault(defaultHeader)
        val base = existing.trimEnd()
        val updated = if (base.isEmpty()) {
            val heading = if (validSlug != null) "# Project Memory — $validSlug" else "# Memory"
            "$heading\n\n- $cleanFact\n"
        } else {
            "$base\n- $cleanFact\n"
        }
        writeRawWorkspaceFile(targetPath, updated)
    }

    private fun isAllowedBriefPath(normalizedPath: String): Boolean {
        if (normalizedPath == "USER.md" || normalizedPath == "MEMORY.md") return true
        if (isProjectMemoryPath(normalizedPath)) return true
        if (normalizedPath.startsWith("notes/") && normalizedPath.endsWith(".md")) return true
        return DAILY_BRIEF_PATH_REGEX.matches(normalizedPath)
    }

    private fun extractBriefSummaryLine(raw: String, fallback: String): String {
        val redacted = SecretRedactor.redact(raw)
        val meaningful = redacted.lineSequence()
            .map { it.trim() }
            .firstOrNull { line ->
                line.isNotEmpty() &&
                    !line.startsWith("#") &&
                    !line.startsWith("---") &&
                    !line.startsWith("```")
            }
            ?.removePrefix("- ")
            ?.removePrefix("* ")
            ?.trim()
        return meaningful?.take(80)?.ifBlank { fallback } ?: fallback
    }

    private fun validateDailyDate(dateStr: String): String {
        val clean = dateStr.trim()
        if (!DAILY_DATE_REGEX.matches(clean)) {
            throw SecurityException("Invalid daily log date format (expected YYYY-MM-DD): $dateStr")
        }
        return clean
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
        val rootPath = root.toPath().normalize()
        var count = 0
        ZipOutputStream(outputStream.buffered()).use { zos ->
            root.walkTopDown()
                .onEnter { dir ->
                    if (dir == root) return@onEnter true
                    if (Files.isSymbolicLink(dir.toPath())) return@onEnter false
                    if (dir.parentFile == root && (dir.name == "shared" || dir.name == "incoming")) {
                        return@onEnter false
                    }
                    runCatching { dir.canonicalFile.toPath().normalize().startsWith(rootPath) }
                        .getOrDefault(false)
                }
                .forEach { file ->
                    if (file == root || Files.isSymbolicLink(file.toPath())) return@forEach
                    val rel = rootPath.relativize(file.toPath()).toString().replace('\\', '/')
                    if (rel == "shared" ||
                        rel.startsWith("shared/") ||
                        rel == "incoming" ||
                        rel.startsWith("incoming/") ||
                        rel == STAGED_CONSOLIDATION_FILENAME
                    ) {
                        return@forEach
                    }
                    if (file.isFile) {
                        val canonicalPath = runCatching { file.canonicalFile.toPath().normalize() }
                            .getOrNull() ?: return@forEach
                        if (Files.isSymbolicLink(file.toPath()) || !canonicalPath.startsWith(rootPath)) {
                            return@forEach
                        }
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

    /**
     * Read-only inspection of a memory ZIP archive. Validates entry count, path traversal,
     * symlinks, per-file 2 MiB limit, and total 20 MiB limit without writing to disk.
     */
    fun inspectZip(inputStream: InputStream): ZipImportPreview {
        val entriesByPath = linkedMapOf<String, ZipPreviewEntry>()
        var entryCount = 0
        var totalBytes = 0L
        val buffer = ByteArray(16 * 1024)

        ZipInputStream(inputStream.buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                try {
                    entryCount++
                    if (entryCount > MAX_ZIP_ENTRIES) {
                        throw IOException("ZIP archive exceeds maximum entry limit ($MAX_ZIP_ENTRIES).")
                    }
                    if (entry.isDirectory) {
                        val trimmed = entry.name.trimEnd('/')
                        if (trimmed.isNotEmpty()) {
                            resolveSafeFile(trimmed)
                        }
                        continue
                    }
                    val normalizedPath = normalizeRelativePath(entry.name)
                    val safeFile = resolveSafeFile(normalizedPath)
                    var fileBytes = 0L
                    while (true) {
                        val n = zis.read(buffer)
                        if (n <= 0) break
                        totalBytes += n
                        fileBytes += n
                        if (totalBytes > MAX_ZIP_TOTAL_BYTES || fileBytes > MAX_FILE_BYTES) {
                            throw IOException("ZIP archive exceeds safety size limits.")
                        }
                    }
                    entriesByPath[normalizedPath] = ZipPreviewEntry(
                        relativePath = normalizedPath,
                        sizeBytes = fileBytes,
                        willOverwrite = safeFile.isFile,
                        isCore = normalizedPath in CORE_FILES,
                    )
                } finally {
                    zis.closeEntry()
                }
            }
        }
        return ZipImportPreview(
            entries = entriesByPath.values.toList(),
            totalBytes = totalBytes,
        )
    }

    fun importZip(inputStream: InputStream): Int = importZipDetailed(inputStream).fileCount

    fun importZipDetailed(inputStream: InputStream): ZipImportResult {
        seedIfMissing()
        var extracted = 0
        val importedPaths = linkedSetOf<String>()
        var totalBytes = 0L
        var entryCount = 0
        val buffer = ByteArray(16 * 1024)

        ZipInputStream(inputStream.buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw IOException("ZIP archive exceeds safety entry limit ($MAX_ZIP_ENTRIES entries).")
                }
                if (entry.isDirectory) {
                    val safeDir = resolveSafeFile(entry.name.trimEnd('/'))
                    safeDir.mkdirs()
                    zis.closeEntry()
                    continue
                }
                val normalizedPath = normalizeRelativePath(entry.name)
                val safeFile = resolveSafeFile(normalizedPath)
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
                    importedPaths.add(normalizedPath)
                    extracted++
                } catch (t: Throwable) {
                    temp.delete()
                    throw t
                } finally {
                    zis.closeEntry()
                }
            }
        }
        return ZipImportResult(fileCount = extracted, importedPaths = importedPaths)
    }

    fun hasModifiedSoul(): Boolean = hasModifiedCoreFile("SOUL.md")

    fun hasModifiedCoreFile(relativePath: String): Boolean {
        val file = File(workspaceDir, relativePath)
        if (!file.isFile) return false
        val current = runCatching { file.readText(Charsets.UTF_8).trim() }.getOrNull() ?: return false
        if (current.isEmpty()) return false
        val defaultContent = when (relativePath) {
            "SOUL.md" -> DEFAULT_SOUL.trim()
            "USER.md" -> DEFAULT_USER.trim()
            "MEMORY.md" -> DEFAULT_MEMORY.trim()
            else -> return true
        }
        return current != defaultContent
    }

    // ── Portable SKILL.md Manager ────────────────────────────────────────────

    fun listSkills(): List<SkillEntry> {
        seedIfMissing()
        val skillsRoot = File(workspaceDir.canonicalFile, SKILLS_DIR)
        if (!skillsRoot.isDirectory || Files.isSymbolicLink(skillsRoot.toPath())) return emptyList()
        return skillsRoot.listFiles { f ->
            f.isDirectory && !Files.isSymbolicLink(f.toPath()) && isValidSlug(f.name)
        }
            .orEmpty()
            .mapNotNull { dir ->
                val skillFile = File(dir, SKILL_FILENAME)
                if (!skillFile.isFile || Files.isSymbolicLink(skillFile.toPath())) return@mapNotNull null
                if (skillFile.length() > MAX_FILE_BYTES) return@mapNotNull null
                val raw = runCatching { skillFile.readText(Charsets.UTF_8) }.getOrNull() ?: return@mapNotNull null
                val meta = SkillFrontmatterParser.parseLenient(raw, dir.name)
                val bundled = scanSkillBundledFiles(dir)
                SkillEntry(
                    slug = dir.name,
                    name = meta.name,
                    description = meta.description,
                    enabled = meta.enabled,
                    relativePath = "$SKILLS_DIR/${dir.name}/$SKILL_FILENAME",
                    sizeBytes = skillFile.length(),
                    lastModifiedMs = skillFile.lastModified(),
                    bundledFiles = bundled,
                    totalFileCount = 1 + bundled.size,
                )
            }
            .sortedWith(compareByDescending<SkillEntry> { it.enabled }.thenBy { it.slug.lowercase(Locale.US) })
    }

    fun readSkill(slug: String): String {
        val safeSlug = validateSkillSlug(slug)
        return readFile("$SKILLS_DIR/$safeSlug/$SKILL_FILENAME")
    }

    fun readSkillBundleFile(slug: String, bundleRelativePath: String): SkillBundleFileContent {
        seedIfMissing()
        val safeSlug = validateSkillSlug(slug)
        val normalizedRel = normalizeRelativePath(bundleRelativePath)
        val file = resolveSafeFile("$SKILLS_DIR/$safeSlug/$normalizedRel")
        if (!file.isFile) {
            throw IOException("Bundled file not found: $normalizedRel")
        }
        val sizeBytes = file.length()
        if (sizeBytes > MAX_FILE_BYTES) {
            throw IOException("Bundled file exceeds 2 MiB size limit: $normalizedRel")
        }

        val hintText = isTextPreviewableSkillFile(normalizedRel)
        if (!hintText) {
            return SkillBundleFileContent.Binary(
                relativePath = normalizedRel,
                sizeBytes = sizeBytes,
                mimeHint = skillBundleMimeHint(normalizedRel),
            )
        }

        val probeLen = minOf(sizeBytes, 8192L).toInt()
        val probe = ByteArray(probeLen)
        if (probeLen > 0) {
            file.inputStream().use { input ->
                var offset = 0
                while (offset < probeLen) {
                    val n = input.read(probe, offset, probeLen - offset)
                    if (n <= 0) break
                    offset += n
                }
            }
            if (looksLikeBinaryBytes(probe)) {
                return SkillBundleFileContent.Binary(
                    relativePath = normalizedRel,
                    sizeBytes = sizeBytes,
                    mimeHint = skillBundleMimeHint(normalizedRel),
                )
            }
        }

        val maxPreviewBytes = MAX_SKILL_BUNDLE_PREVIEW_BYTES
        val truncated = sizeBytes > maxPreviewBytes
        val bytesToRead = minOf(sizeBytes, maxPreviewBytes.toLong()).toInt()
        val buf = ByteArray(bytesToRead)
        file.inputStream().use { input ->
            var offset = 0
            while (offset < bytesToRead) {
                val n = input.read(buf, offset, bytesToRead - offset)
                if (n <= 0) break
                offset += n
            }
        }
        return SkillBundleFileContent.Text(
            relativePath = normalizedRel,
            sizeBytes = sizeBytes,
            content = String(buf, Charsets.UTF_8),
            truncated = truncated,
        )
    }

    fun createSkill(name: String, description: String, instructions: String = ""): SkillEntry {
        seedIfMissing()
        val cleanName = name.trim().ifEmpty { throw IllegalArgumentException("Skill name is required.") }
        val cleanDesc = description.trim().ifEmpty { throw IllegalArgumentException("Skill description is required.") }
        val baseSlug = SkillFrontmatterParser.toSlug(cleanName)
        val skillsRoot = File(workspaceDir.canonicalFile, SKILLS_DIR)
        skillsRoot.mkdirs()

        var slug = baseSlug
        var suffix = 2
        while (File(skillsRoot, slug).exists()) {
            slug = "$baseSlug-$suffix"
            suffix++
        }
        val markdown = SkillFrontmatterParser.buildTemplate(
            name = cleanName,
            description = cleanDesc,
            instructions = instructions,
        )
        return saveSkill(slug, markdown)
    }

    fun saveSkill(slug: String, markdown: String): SkillEntry {
        seedIfMissing()
        val safeSlug = validateSkillSlug(slug)
        val relPath = "$SKILLS_DIR/$safeSlug/$SKILL_FILENAME"
        writeFile(relPath, markdown)
        val file = resolveSafeFile(relPath)
        val meta = SkillFrontmatterParser.parseLenient(markdown, safeSlug)
        val bundled = scanSkillBundledFiles(resolveSafeFile("$SKILLS_DIR/$safeSlug"))
        return SkillEntry(
            slug = safeSlug,
            name = meta.name,
            description = meta.description,
            enabled = meta.enabled,
            relativePath = relPath,
            sizeBytes = file.length(),
            lastModifiedMs = file.lastModified(),
            bundledFiles = bundled,
            totalFileCount = 1 + bundled.size,
        )
    }

    fun setSkillEnabled(slug: String, enabled: Boolean): SkillEntry {
        val safeSlug = validateSkillSlug(slug)
        val current = readSkill(safeSlug)
        val updated = SkillFrontmatterParser.setEnabled(current, enabled)
        return saveSkill(safeSlug, updated)
    }

    fun deleteSkill(slug: String): Boolean {
        val safeSlug = validateSkillSlug(slug)
        val targetDir = resolveSafeFile("$SKILLS_DIR/$safeSlug")
        if (!targetDir.exists()) return false
        if (!targetDir.isDirectory) {
            return targetDir.delete()
        }
        // Refuse if any descendant is a symlink
        targetDir.walkTopDown().forEach { node ->
            if (Files.isSymbolicLink(node.toPath())) {
                throw SecurityException("Refusing to traverse symlink in skill bundle: $safeSlug")
            }
        }
        return targetDir.deleteRecursively()
    }

    fun importSkillMarkdown(markdown: String, fallbackName: String? = null): SkillEntry {
        seedIfMissing()
        val bytes = markdown.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) {
            throw IOException("SKILL.md exceeds 2 MiB size limit.")
        }
        val meta = SkillFrontmatterParser.parseStrict(markdown)
        val slug = SkillFrontmatterParser.toSlug(meta.name.ifBlank { fallbackName ?: "skill" })
        return saveSkill(slug, markdown)
    }

    fun importSkillZip(inputStream: InputStream): List<SkillEntry> {
        seedIfMissing()
        val archiveFile = File.createTempFile("agynt-skill-zip-", ".zip")
        try {
            val buffer = ByteArray(16 * 1024)
            var compressedBytes = 0L
            archiveFile.outputStream().use { out ->
                while (true) {
                    val n = inputStream.read(buffer)
                    if (n <= 0) break
                    compressedBytes += n
                    if (compressedBytes > MAX_ZIP_TOTAL_BYTES) {
                        throw IOException("Skill ZIP archive exceeds 20 MiB safety size limit.")
                    }
                    out.write(buffer, 0, n)
                }
            }
            return importSkillZipFile(archiveFile)
        } finally {
            archiveFile.delete()
        }
    }

    fun importSkillZipFile(archiveFile: File): List<SkillEntry> {
        seedIfMissing()
        if (!archiveFile.isFile) {
            throw IOException("Skill ZIP archive file not found.")
        }
        if (archiveFile.length() > MAX_ZIP_TOTAL_BYTES) {
            throw IOException("Skill ZIP archive exceeds 20 MiB safety size limit.")
        }
        val stagingRoot = Files.createTempDirectory("agynt-skill-imp-").toFile()
        try {
            val buffer = ByteArray(16 * 1024)
            val stagingCanonical = stagingRoot.canonicalFile.toPath().normalize()
            var totalBytes = 0L
            var entryCount = 0

            ZipFile.builder().setFile(archiveFile).get().use { zipFile ->
                val entries = zipFile.entries
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (++entryCount > MAX_ZIP_ENTRIES) {
                        throw IOException("Skill ZIP archive exceeds entry limit ($MAX_ZIP_ENTRIES entries).")
                    }
                    val rawName = entry.name.replace('\\', '/')
                    if (isIgnoredZipMetadata(rawName)) {
                        continue
                    }
                    if (entry.isUnixSymlink) {
                        throw SecurityException("Symlink entry rejected in skill archive: $rawName")
                    }
                    val trimmedName = rawName.trimEnd('/')
                    if (trimmedName.isEmpty() || trimmedName == "." || trimmedName == "./") {
                        continue
                    }
                    val normalized = normalizeRelativePath(trimmedName)
                    val destPath = stagingCanonical.resolve(normalized).normalize()
                    if (!destPath.startsWith(stagingCanonical)) {
                        throw SecurityException("Path traversal rejected in skill archive: $rawName")
                    }
                    val destFile = destPath.toFile()
                    if (entry.isDirectory) {
                        destFile.mkdirs()
                        continue
                    }
                    destFile.parentFile?.mkdirs()
                    var fileBytes = 0L
                    zipFile.getInputStream(entry).use { zis ->
                        destFile.outputStream().use { out ->
                            while (true) {
                                val n = zis.read(buffer)
                                if (n <= 0) break
                                totalBytes += n
                                fileBytes += n
                                if (totalBytes > MAX_ZIP_TOTAL_BYTES || fileBytes > MAX_FILE_BYTES) {
                                    throw IOException("Skill ZIP archive exceeds safety size limits (2 MiB/file, 20 MiB total).")
                                }
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                }
            }

            // Locate top-level SKILL.md bundles inside stagingRoot (skip nested sub-bundles)
            val allSkillFiles = stagingRoot.walkTopDown()
                .filter { it.isFile && it.name == SKILL_FILENAME }
                .sortedBy { it.toPath().nameCount }
                .toList()
            val skillDirs = mutableListOf<File>()
            val skillFiles = allSkillFiles.filter { skillFile ->
                val parent = skillFile.parentFile ?: stagingRoot
                val isNested = skillDirs.any { existingDir ->
                    parent.toPath().startsWith(existingDir.toPath()) && parent != existingDir
                }
                if (isNested) {
                    false
                } else {
                    skillDirs.add(parent)
                    true
                }
            }
            if (skillFiles.isEmpty()) {
                throw IllegalArgumentException("ZIP archive does not contain a SKILL.md file.")
            }

            // Validate every bundle before writing anything into /root/agynt/skills/
            data class ValidatedBundle(
                val slug: String,
                val sourceDir: File,
                val markdown: String,
                val meta: SkillFrontmatter,
            )

            val seenSlugs = mutableSetOf<String>()
            val bundles = skillFiles.map { skillFile ->
                if (skillFile.length() > MAX_FILE_BYTES) {
                    throw IOException("SKILL.md exceeds 2 MiB size limit.")
                }
                val markdown = skillFile.readText(Charsets.UTF_8)
                val meta = SkillFrontmatterParser.parseStrict(markdown)
                val bundleDir = skillFile.parentFile ?: stagingRoot
                val fallbackSlug = if (bundleDir == stagingRoot) meta.name else bundleDir.name
                val slug = SkillFrontmatterParser.toSlug(meta.name.ifBlank { fallbackSlug })
                if (!seenSlugs.add(slug)) {
                    throw IllegalArgumentException("ZIP archive contains duplicate skill slug: $slug")
                }
                ValidatedBundle(
                    slug = slug,
                    sourceDir = bundleDir,
                    markdown = markdown,
                    meta = meta,
                )
            }

            val imported = mutableListOf<SkillEntry>()
            for (bundle in bundles) {
                val targetDir = resolveSafeFile("$SKILLS_DIR/${bundle.slug}")
                targetDir.mkdirs()
                val bundleRootPath = bundle.sourceDir.canonicalFile.toPath().normalize()
                bundle.sourceDir.walkTopDown().forEach { src ->
                    if (src == bundle.sourceDir) return@forEach
                    if (Files.isSymbolicLink(src.toPath())) {
                        throw SecurityException("Symlink rejected in skill bundle: ${bundle.slug}")
                    }
                    val rel = bundleRootPath.relativize(src.toPath()).toString().replace('\\', '/')
                    if (rel.isEmpty() || isIgnoredZipMetadata(rel)) return@forEach
                    val dest = resolveSafeFile("$SKILLS_DIR/${bundle.slug}/$rel")
                    if (src.isDirectory) {
                        dest.mkdirs()
                    } else if (src.isFile) {
                        dest.parentFile?.mkdirs()
                        val temp = File.createTempFile(".agynt_sk_", ".tmp", dest.parentFile)
                        try {
                            src.copyTo(temp, overwrite = true)
                            if (!temp.renameTo(dest)) {
                                temp.copyTo(dest, overwrite = true)
                                temp.delete()
                            }
                        } catch (t: Throwable) {
                            temp.delete()
                            throw t
                        }
                    }
                }
                val installedSkillFile = resolveSafeFile("$SKILLS_DIR/${bundle.slug}/$SKILL_FILENAME")
                val bundled = scanSkillBundledFiles(targetDir)
                imported.add(
                    SkillEntry(
                        slug = bundle.slug,
                        name = bundle.meta.name,
                        description = bundle.meta.description,
                        enabled = bundle.meta.enabled,
                        relativePath = "$SKILLS_DIR/${bundle.slug}/$SKILL_FILENAME",
                        sizeBytes = installedSkillFile.length(),
                        lastModifiedMs = installedSkillFile.lastModified(),
                        bundledFiles = bundled,
                        totalFileCount = 1 + bundled.size,
                    ),
                )
            }
            return imported
        } finally {
            stagingRoot.deleteRecursively()
        }
    }

    /**
     * Validates a staged skill bundle directory (frontmatter, normalized paths, symlink checks,
     * per-file/total size caps, and entry count limit) and atomically installs it into `skills/<slug>/`.
     */
    fun importSkillBundleDirectory(sourceDir: File, fallbackName: String? = null): SkillEntry {
        seedIfMissing()
        if (!sourceDir.isDirectory || Files.isSymbolicLink(sourceDir.toPath())) {
            throw SecurityException("Invalid skill bundle staging directory.")
        }

        val sourceCanonical = sourceDir.canonicalFile.toPath().normalize()
        var entryCount = 0
        var totalBytes = 0L
        val regularFiles = mutableListOf<Pair<String, File>>()

        sourceDir.walkTopDown().forEach { node ->
            if (node == sourceDir) return@forEach
            if (Files.isSymbolicLink(node.toPath())) {
                throw SecurityException("Symlink rejected in skill bundle: ${node.name}")
            }
            val nodeCanonical = node.canonicalFile.toPath().normalize()
            if (!nodeCanonical.startsWith(sourceCanonical)) {
                throw SecurityException("Path traversal rejected in skill bundle: ${node.name}")
            }
            val rel = sourceCanonical.relativize(nodeCanonical).toString().replace('\\', '/')
            if (rel.isEmpty() || isIgnoredZipMetadata(rel)) return@forEach
            val normalizedRel = normalizeRelativePath(rel)
            if (++entryCount > MAX_ZIP_ENTRIES) {
                throw IOException("Skill bundle exceeds entry limit ($MAX_ZIP_ENTRIES entries).")
            }
            if (node.isFile) {
                val len = node.length()
                if (len > MAX_FILE_BYTES) {
                    throw IOException("Skill bundle file '$normalizedRel' exceeds 2 MiB size limit.")
                }
                totalBytes += len
                if (totalBytes > MAX_ZIP_TOTAL_BYTES) {
                    throw IOException("Skill bundle exceeds 20 MiB total size limit.")
                }
                regularFiles.add(normalizedRel to node)
            }
        }

        val skillMdFile = regularFiles.firstOrNull { it.first == SKILL_FILENAME }?.second
            ?: throw IllegalArgumentException("Skill bundle does not contain a $SKILL_FILENAME file.")
        val markdown = skillMdFile.readText(Charsets.UTF_8)
        val meta = SkillFrontmatterParser.parseStrict(markdown)
        val slug = validateSkillSlug(
            SkillFrontmatterParser.toSlug(meta.name.ifBlank { fallbackName ?: sourceDir.name }),
        )

        val skillsRoot = File(workspaceDir.canonicalFile, SKILLS_DIR)
        skillsRoot.mkdirs()
        val stagingTarget = Files.createTempDirectory(skillsRoot.toPath(), ".staging-$slug-").toFile()
        var backupDir: File? = null
        try {
            val stagingTargetCanonical = stagingTarget.canonicalFile.toPath().normalize()
            for ((normalizedRel, srcFile) in regularFiles) {
                val destPath = stagingTargetCanonical.resolve(normalizedRel).normalize()
                if (!destPath.startsWith(stagingTargetCanonical)) {
                    throw SecurityException("Path traversal rejected in skill bundle: $normalizedRel")
                }
                val destFile = destPath.toFile()
                destFile.parentFile?.mkdirs()
                srcFile.copyTo(destFile, overwrite = true)
            }

            val finalTarget = resolveSafeFile("$SKILLS_DIR/$slug")
            if (finalTarget.exists()) {
                val candidateBackup = File(skillsRoot, ".backup-$slug-${System.nanoTime()}")
                if (finalTarget.renameTo(candidateBackup)) {
                    backupDir = candidateBackup
                } else {
                    deleteSkill(slug)
                }
            }
            if (!stagingTarget.renameTo(finalTarget)) {
                finalTarget.mkdirs()
                stagingTarget.copyRecursively(finalTarget, overwrite = true)
                stagingTarget.deleteRecursively()
            }
            backupDir?.deleteRecursively()
            backupDir = null

            val installedSkillFile = resolveSafeFile("$SKILLS_DIR/$slug/$SKILL_FILENAME")
            val bundled = scanSkillBundledFiles(finalTarget)
            return SkillEntry(
                slug = slug,
                name = meta.name,
                description = meta.description,
                enabled = meta.enabled,
                relativePath = "$SKILLS_DIR/$slug/$SKILL_FILENAME",
                sizeBytes = installedSkillFile.length(),
                lastModifiedMs = installedSkillFile.lastModified(),
                bundledFiles = bundled,
                totalFileCount = 1 + bundled.size,
            )
        } catch (t: Throwable) {
            stagingTarget.deleteRecursively()
            val backup = backupDir
            if (backup != null && backup.exists()) {
                val finalTarget = File(skillsRoot, slug)
                if (!finalTarget.exists()) {
                    backup.renameTo(finalTarget)
                }
            }
            throw t
        }
    }

    private fun scanSkillBundledFiles(skillDir: File): List<SkillBundleFile> {
        if (!skillDir.isDirectory || Files.isSymbolicLink(skillDir.toPath())) return emptyList()
        val rootCanonical = runCatching { skillDir.canonicalFile.toPath().normalize() }.getOrNull()
            ?: return emptyList()
        val files = mutableListOf<SkillBundleFile>()
        skillDir.walkTopDown()
            .onEnter { dir ->
                if (dir == skillDir) return@onEnter true
                if (Files.isSymbolicLink(dir.toPath())) return@onEnter false
                runCatching { dir.canonicalFile.toPath().normalize().startsWith(rootCanonical) }
                    .getOrDefault(false)
            }
            .forEach { file ->
                if (files.size >= MAX_ZIP_ENTRIES) return@forEach
                if (!file.isFile || Files.isSymbolicLink(file.toPath())) return@forEach
                val canonical = runCatching { file.canonicalFile.toPath().normalize() }.getOrNull()
                    ?: return@forEach
                if (!canonical.startsWith(rootCanonical)) return@forEach
                val rel = rootCanonical.relativize(canonical).toString().replace('\\', '/')
                if (rel.isEmpty() || rel == SKILL_FILENAME || isIgnoredZipMetadata(rel)) return@forEach
                files.add(
                    SkillBundleFile(
                        relativePath = rel,
                        sizeBytes = file.length(),
                        isTextPreviewable = isTextPreviewableSkillFile(rel),
                    ),
                )
            }
        return files.sortedWith(
            compareBy<SkillBundleFile> { skillBundleFolderSortRank(it.folderGroup) }
                .thenBy { it.folderGroup.lowercase(Locale.US) }
                .thenBy { it.relativePath.lowercase(Locale.US) },
        )
    }

    private fun looksLikeBinaryBytes(sample: ByteArray): Boolean {
        if (sample.isEmpty()) return false
        var controlCount = 0
        for (b in sample) {
            val unsigned = b.toInt() and 0xFF
            if (unsigned == 0) return true
            if (unsigned < 0x09 || (unsigned in 0x0E..0x1F)) {
                controlCount++
            }
        }
        return controlCount * 10 > sample.size
    }

    private fun isIgnoredZipMetadata(rawName: String): Boolean {
        val cleaned = rawName.trimStart('/')
        return cleaned.isEmpty() ||
            cleaned.startsWith("__MACOSX/") ||
            cleaned == "__MACOSX" ||
            cleaned.substringAfterLast('/') == ".DS_Store"
    }

    private fun isValidSlug(slug: String): Boolean =
        slug.isNotEmpty() &&
            slug.length <= 64 &&
            slug != "." &&
            slug != ".." &&
            slug.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

    private fun validateSkillSlug(slug: String): String {
        val clean = slug.trim()
        if (!isValidSlug(clean)) {
            throw SecurityException("Invalid skill slug: $slug")
        }
        return clean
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
        val DEFAULT_BRIEF_FILES = listOf("USER.md", "MEMORY.md")
        const val DEFAULT_MEMORY_BRIEF_MAX_CHARS = 4_096
        private const val PROJECT_BRIEF_RESERVED_PERCENT = 40
        const val MAX_RECENT_DAILY_BRIEF_FILES = 3
        const val PROJECTS_DIR = "projects"
        const val PROJECT_MEMORY_FILENAME = "MEMORY.md"
        const val STAGED_CONSOLIDATION_FILENAME = "staged_consolidation_proposal.json"
        private val PROJECT_SLUG_REGEX = Regex("""^[a-z0-9][a-z0-9-]{0,47}$""")
        private val PROJECT_MEMORY_PATH_REGEX = Regex("""^projects/([a-z0-9][a-z0-9-]{0,47})/MEMORY\.md$""")
        private val DAILY_DATE_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")
        private val DAILY_BRIEF_FILENAME_REGEX = Regex("""^\d{4}-\d{2}-\d{2}\.md$""")
        private val DAILY_BRIEF_PATH_REGEX = Regex("""^daily/\d{4}-\d{2}-\d{2}\.md$""")

        fun normalizeProjectSlug(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val slug = trimmed
                .lowercase(Locale.US)
                .removeSuffix(".git")
                .replace(Regex("""[^a-z0-9]+"""), "-")
                .trim('-')
                .take(48)
                .trimEnd('-')
            return slug.takeIf { PROJECT_SLUG_REGEX.matches(it) }
        }

        fun resolveProjectSlug(
            workspacePath: String? = null,
            hostLabel: String? = null,
            cloudProjectName: String? = null,
        ): String? {
            val cloudCandidate = cloudProjectName
                ?.trim()
                ?.removePrefix("cloud://")
                ?.trimEnd('/')
                ?.takeIf { it.isNotEmpty() && !it.equals("default", ignoreCase = true) }
                ?.substringAfterLast('/')
            normalizeProjectSlug(cloudCandidate)?.let { return it }

            val cleanWorkspace = workspacePath
                ?.trim()
                ?.removePrefix("cloud://")
                ?.replace('\\', '/')
                ?.trimEnd('/')
            val workspaceSegment = cleanWorkspace
                ?.takeIf {
                    it.isNotEmpty() &&
                        it != "~" &&
                        it != "." &&
                        it != "/" &&
                        !it.equals("default", ignoreCase = true)
                }
                ?.substringAfterLast('/')
                ?.takeIf { it.isNotEmpty() && it != "~" && it != "." }
            normalizeProjectSlug(workspaceSegment)?.let { return it }

            return normalizeProjectSlug(hostLabel)
        }

        fun projectMemoryPath(projectSlug: String): String {
            val valid = normalizeProjectSlug(projectSlug)
                ?: throw SecurityException("Invalid project memory slug: $projectSlug")
            return "$PROJECTS_DIR/$valid/$PROJECT_MEMORY_FILENAME"
        }

        fun extractProjectSlugFromPath(relativePath: String): String? {
            val cleaned = relativePath.replace('\\', '/').trim()
            return PROJECT_MEMORY_PATH_REGEX.matchEntire(cleaned)?.groupValues?.getOrNull(1)
        }

        fun isProjectMemoryPath(relativePath: String): Boolean =
            extractProjectSlugFromPath(relativePath) != null
        const val SKILLS_DIR = "skills"
        const val MICROAPPS_DIR = "microapps"
        const val SKILL_FILENAME = "SKILL.md"
        const val STARTER_SKILL_SLUG = "skill-creator"
        const val MAX_FILE_BYTES = 2 * 1024 * 1024
        const val MAX_SKILL_BUNDLE_PREVIEW_BYTES = 256 * 1024
        const val MAX_ZIP_TOTAL_BYTES = 20L * 1024 * 1024
        const val MAX_ZIP_ENTRIES = 500
        private const val MAX_SEARCH_HITS = 80
        private const val SKILLS_PROFILE_PARAGRAPH =
            "Portable personal skills live in `/root/agynt/skills/<slug>/SKILL.md`. Use progressive disclosure: inspect skill frontmatter (`name`, `description`, `enabled`) first, and load a full `SKILL.md` body only when the user explicitly invokes it or it is directly required for the task. Ignore skills with `enabled: false` unless explicitly requested."

        fun buildSoulMarkdown(
            assistantName: String,
            tone: AssistantTone,
        ): String {
            val cleanName = assistantName.trim().ifEmpty { "Agynt" }
            return """
                # $cleanName Persona

                You are **$cleanName**, a ${tone.summary} personal assistant running on the user's phone via Google Antigravity.

                - ${tone.guidance}
                - Respect privacy and confirm before external or destructive actions.
                - Remember durable preferences and facts inside `MEMORY.md` and `USER.md`.
            """.trimIndent() + "\n"
        }

        private val DEFAULT_SKILL_CREATOR = """
            ---
            name: skill-creator
            description: Draft and validate a new SKILL.md bundle
            enabled: true
            ---

            # Skill Creator

            ## When to use
            Use this skill when the user wants to turn a repeatable workflow, checklist, or persona instruction into a reusable portable `SKILL.md` bundle in `/root/agynt/skills/<slug>/SKILL.md`.

            ## Instructions
            1. Clarify the workflow goal, trigger conditions, and desired output format in 1-2 short questions if anything is ambiguous.
            2. Propose a concise lowercase slug (e.g. `meeting-notes`, `daily-briefing`).
            3. Draft a valid `SKILL.md` with YAML frontmatter containing `name`, `description`, and `enabled: true`, followed by focused, mobile-friendly instructions.
            4. Keep instructions compact so progressive disclosure stays fast and readable.
            5. Offer to save the bundle to `/root/agynt/skills/<slug>/SKILL.md` or let the user copy/import it in the Mind tab.
        """.trimIndent() + "\n"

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
            $SKILLS_PROFILE_PARAGRAPH
            You have access to the `agynt-android` MCP tools (scoped to the groups enabled for this persona and Mind settings) for phone status, notes, reminders, share inbox, clipboard, calendar, opening links, drafting email/SMS, and posting notifications.
            You can also inspect configured remote workstations via `remote_hosts_list` and hand off coding tasks to Project Mode via `dispatch_remote_task` (requires user approval).
            If Screen Automation (Tier 3) is enabled globally and for this persona, you can use `screen_read_tree`, `screen_tap`, `screen_type`, `screen_scroll`, `app_launch`, `ui_recipe_list`, `ui_recipe_run`, and `screen_execute_batch`; benign batches require one upfront approval and sensitive controls always pause for explicit one-time approval.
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
            Portable personal skills live in `/root/agynt/skills/<slug>/SKILL.md`. Use progressive disclosure: inspect skill frontmatter (`name`, `description`, `enabled`) first, and load a full `SKILL.md` body only when the user explicitly invokes it or it is directly required for the task. Ignore skills with `enabled: false` unless explicitly requested.
            You also have access to the `agynt-android` MCP tools (when enabled by the user) for phone status, notes, reminders, share inbox, clipboard, calendar, opening links, drafting email/SMS, and posting notifications.
            You can also inspect configured remote workstations via `remote_hosts_list` and hand off coding tasks to Project Mode via `dispatch_remote_task` (requires user approval).
            If the user explicitly opts into Screen Automation (Tier 3), you can use `screen_read_tree`, `screen_tap`, `screen_type`, `screen_scroll`, `app_launch`, `ui_recipe_list`, `ui_recipe_run`, and `screen_execute_batch`; benign batches require one upfront approval and sensitive controls always pause for explicit one-time approval.
            Actions that write to external apps, hand off tasks, or notify the user require explicit approval through Agynt's Action Guard card.
            Keep replies concise, warm, and well-suited to a mobile screen.
        """.trimIndent() + "\n"
    }
}
