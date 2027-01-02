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

        val daily = listSubdirMarkdown(File(root, "daily"), "daily")
        val notes = listSubdirMarkdown(File(root, "notes"), "notes")
        return core + daily + notes
    }

    // ── Sandbox File Browser Operations (/root/agynt) ────────────────────────

    fun guestPathForRelativeDir(relativeDir: String): String {
        val trimmed = relativeDir.trim()
        if (trimmed.isEmpty()) return "/root/agynt"
        val normalized = normalizeRelativePath(trimmed)
        return "/root/agynt/$normalized"
    }

    fun listSandboxDirectory(relativeDir: String = ""): List<SandboxFileEntry> {
        seedIfMissing()
        val dir = resolveSafeSandboxDir(relativeDir)
        val normDir = if (relativeDir.trim().isEmpty()) "" else normalizeRelativePath(relativeDir)
        val children = dir.listFiles() ?: return emptyList()
        return children
            .filterNot { child ->
                child.name.startsWith(".agynt_tmp_") || child.name.startsWith(".agynt_restore_")
            }
            .map { child ->
                val isSym = Files.isSymbolicLink(child.toPath())
                val isDir = !isSym && child.isDirectory
                val relPath = if (normDir.isEmpty()) child.name else "$normDir/${child.name}"
                val isProtected = !isDir && !isSym && relPath in CORE_FILES
                val itemCount = if (isDir) {
                    child.listFiles()?.count { grand ->
                        !grand.name.startsWith(".agynt_tmp_") && !grand.name.startsWith(".agynt_restore_")
                    } ?: 0
                } else {
                    0
                }
                val fileType = if (isSym) {
                    SandboxFileType.BINARY
                } else {
                    SandboxFileType.classify(child.name, isDir)
                }
                val typeLabel = if (isSym) {
                    "Symlink"
                } else {
                    SandboxFileType.typeLabel(child.name, isDir, isProtected)
                }
                SandboxFileEntry(
                    name = child.name,
                    relativePath = relPath,
                    isDirectory = isDir,
                    sizeBytes = if (isDir || isSym) 0L else child.length(),
                    itemCount = itemCount,
                    fileType = fileType,
                    typeLabel = typeLabel,
                    isProtected = isProtected,
                    lastModifiedMs = if (isSym) 0L else child.lastModified(),
                    isSymlink = isSym,
                )
            }
            .sortedWith(
                compareByDescending<SandboxFileEntry> { it.isDirectory }
                    .thenBy { it.name.lowercase(Locale.US) },
            )
    }

    fun countSandboxEntries(maxCount: Int = 5_000): Int {
        seedIfMissing()
        val root = resolveSafeSandboxDir("")
        val rootCanonical = root.canonicalFile.toPath().normalize()
        var count = 0
        fun walk(dir: File) {
            if (count >= maxCount) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (count >= maxCount) return
                if (child.name.startsWith(".agynt_tmp_") || child.name.startsWith(".agynt_restore_")) continue
                val childPath = child.toPath()
                if (Files.isSymbolicLink(childPath)) continue
                val canonical = runCatching { child.canonicalFile.toPath().normalize() }.getOrNull() ?: continue
                if (!canonical.startsWith(rootCanonical)) continue
                if (child.isDirectory) {
                    walk(child)
                } else if (child.isFile) {
                    count++
                }
            }
        }
        walk(root)
        return count
    }

    fun readSandboxFilePreview(
        relativePath: String,
        maxTextBytes: Int = MAX_FILE_BYTES,
        maxImageBytes: Int = MAX_IMAGE_PREVIEW_BYTES,
    ): SandboxFilePreview {
        onFileRead?.invoke(Thread.currentThread())
        val target = resolveSafeSandboxTarget(relativePath)
        if (!target.isFile) {
            throw IOException("Workspace file not found: $relativePath")
        }
        val normalized = normalizeRelativePath(relativePath)
        val size = target.length()
        val fileType = SandboxFileType.classify(target.name, isDirectory = false)
        val mimeType = SandboxFileType.mimeTypeFor(target.name)

        if (fileType == SandboxFileType.IMAGE) {
            if (size > maxImageBytes) {
                return SandboxFilePreview.TooLarge(
                    relativePath = normalized,
                    sizeBytes = size,
                    maxPreviewBytes = maxImageBytes.toLong(),
                )
            }
            val bytes = target.readBytes()
            return SandboxFilePreview.Image(
                relativePath = normalized,
                bytes = bytes,
                mimeType = mimeType,
                sizeBytes = size,
            )
        }

        if (fileType == SandboxFileType.BINARY) {
            return SandboxFilePreview.Binary(
                relativePath = normalized,
                sizeBytes = size,
                mimeType = mimeType,
            )
        }

        if (size > maxTextBytes) {
            return SandboxFilePreview.TooLarge(
                relativePath = normalized,
                sizeBytes = size,
                maxPreviewBytes = maxTextBytes.toLong(),
            )
        }

        val bytes = target.readBytes()
        val sample = if (bytes.size > 4096) bytes.copyOf(4096) else bytes
        if (looksLikeBinaryBytes(sample)) {
            return SandboxFilePreview.Binary(
                relativePath = normalized,
                sizeBytes = size,
                mimeType = mimeType,
            )
        }

        val text = bytes.toString(Charsets.UTF_8)
        if (fileType == SandboxFileType.CSV) {
            return SandboxCsvParser.parse(
                relativePath = normalized,
                rawContent = text,
                sizeBytes = size,
            )
        }

        return SandboxFilePreview.Text(
            relativePath = normalized,
            content = text,
            fileType = fileType,
            languageHint = SandboxFileType.languageHint(target.name),
            sizeBytes = size,
        )
    }

    fun createSandboxDirectory(parentRelativeDir: String, folderName: String): SandboxFileEntry {
        seedIfMissing()
        val cleanName = validateSandboxEntryName(folderName, "folder")
        val parentDir = resolveSafeSandboxDir(parentRelativeDir)
        val normParent = if (parentRelativeDir.trim().isEmpty()) "" else normalizeRelativePath(parentRelativeDir)
        val relPath = if (normParent.isEmpty()) cleanName else "$normParent/$cleanName"
        val target = resolveSafeSandboxTarget(relPath)
        if (target.exists() || Files.isSymbolicLink(target.toPath())) {
            throw IOException("An entry named '$cleanName' already exists.")
        }
        if (!target.mkdir()) {
            throw IOException("Could not create folder '$cleanName'.")
        }
        return SandboxFileEntry(
            name = target.name,
            relativePath = relPath,
            isDirectory = true,
            sizeBytes = 0L,
            itemCount = 0,
            fileType = SandboxFileType.DIRECTORY,
            typeLabel = "Folder",
            isProtected = false,
            lastModifiedMs = target.lastModified(),
            isSymlink = false,
        )
    }

    fun uploadSandboxFile(
        parentRelativeDir: String,
        displayName: String,
        input: InputStream,
        maxBytes: Long = MAX_UPLOAD_BYTES,
    ): SandboxFileEntry {
        seedIfMissing()
        val parentDir = resolveSafeSandboxDir(parentRelativeDir)
        val normParent = if (parentRelativeDir.trim().isEmpty()) "" else normalizeRelativePath(parentRelativeDir)
        val sanitizedBase = sanitizeUploadFileName(displayName)
        var candidateName = sanitizedBase
        var suffix = 2
        while (File(parentDir, candidateName).exists() || Files.isSymbolicLink(File(parentDir, candidateName).toPath())) {
            val dot = sanitizedBase.lastIndexOf('.')
            candidateName = if (dot > 0 && dot < sanitizedBase.length - 1) {
                "${sanitizedBase.substring(0, dot)}-$suffix${sanitizedBase.substring(dot)}"
            } else {
                "$sanitizedBase-$suffix"
            }
            suffix++
        }
        val relPath = if (normParent.isEmpty()) candidateName else "$normParent/$candidateName"
        val target = resolveSafeSandboxTarget(relPath)
        val targetParent = target.parentFile ?: throw IOException("Invalid upload destination.")
        if (!isContainedHostParent(targetParent)) {
            throw SecurityException("Upload destination escapes workspace root: $relPath")
        }

        val temp = File.createTempFile(".agynt_tmp_", ".bin", targetParent)
        try {
            var total = 0L
            val buffer = ByteArray(16 * 1024)
            temp.outputStream().use { out ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        throw IOException("Uploaded file exceeds ${maxBytes / (1024 * 1024)} MiB limit.")
                    }
                    out.write(buffer, 0, read)
                }
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }

        val fileType = SandboxFileType.classify(target.name, isDirectory = false)
        return SandboxFileEntry(
            name = target.name,
            relativePath = relPath,
            isDirectory = false,
            sizeBytes = target.length(),
            itemCount = 0,
            fileType = fileType,
            typeLabel = SandboxFileType.typeLabel(target.name, isDirectory = false, isProtected = false),
            isProtected = false,
            lastModifiedMs = target.lastModified(),
            isSymlink = false,
        )
    }

    fun exportSandboxFile(relativePath: String, output: OutputStream): Long {
        val target = resolveSafeSandboxTarget(relativePath)
        if (!target.isFile) {
            throw IOException("Workspace file not found: $relativePath")
        }
        var total = 0L
        val buffer = ByteArray(16 * 1024)
        target.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                output.write(buffer, 0, read)
                total += read
            }
        }
        output.flush()
        return total
    }

    fun copySandboxFileToCache(relativePath: String, cacheExportsDir: File): File {
        val target = resolveSafeSandboxTarget(relativePath)
        if (!target.isFile) {
            throw IOException("Workspace file not found: $relativePath")
        }
        val shareDir = File(cacheExportsDir, "sandbox")
        shareDir.mkdirs()
        val safeName = sanitizeUploadFileName(target.name)
        val outFile = File(shareDir, safeName)
        target.inputStream().use { input ->
            outFile.outputStream().use { out ->
                input.copyTo(out)
            }
        }
        return outFile
    }

    fun renameSandboxEntry(relativePath: String, newName: String): SandboxFileEntry {
        val normalized = normalizeRelativePath(relativePath)
        if (normalized in CORE_FILES) {
            throw SecurityException("Core workspace file cannot be renamed: $normalized")
        }
        val cleanNewName = validateSandboxEntryName(newName, "name")
        val source = resolveSafeSandboxTarget(normalized)
        if (!source.exists()) {
            throw IOException("Workspace entry not found: $normalized")
        }
        val parentRel = normalized.substringBeforeLast('/', "")
        val destRel = if (parentRel.isEmpty()) cleanNewName else "$parentRel/$cleanNewName"
        if (destRel in CORE_FILES) {
            throw SecurityException("Cannot overwrite protected core file: $destRel")
        }
        val dest = resolveSafeSandboxTarget(destRel)
        if (dest.exists() || Files.isSymbolicLink(dest.toPath())) {
            throw IOException("An entry named '$cleanNewName' already exists.")
        }
        if (!source.renameTo(dest)) {
            throw IOException("Could not rename '${source.name}' to '$cleanNewName'.")
        }
        val isDir = dest.isDirectory
        val itemCount = if (isDir) dest.listFiles()?.size ?: 0 else 0
        val fileType = SandboxFileType.classify(dest.name, isDir)
        return SandboxFileEntry(
            name = dest.name,
            relativePath = destRel,
            isDirectory = isDir,
            sizeBytes = if (isDir) 0L else dest.length(),
            itemCount = itemCount,
            fileType = fileType,
            typeLabel = SandboxFileType.typeLabel(dest.name, isDir, isProtected = false),
            isProtected = false,
            lastModifiedMs = dest.lastModified(),
            isSymlink = false,
        )
    }

    fun deleteSandboxEntry(relativePath: String): DeletedSandboxBackup? {
        val normalized = normalizeRelativePath(relativePath)
        if (normalized in CORE_FILES) {
            throw SecurityException("Core workspace file cannot be deleted: $normalized")
        }
        val target = resolveSafeSandboxTarget(normalized)
        if (!target.exists()) {
            throw IOException("Workspace entry not found: $normalized")
        }
        if (target.isFile) {
            val backup = if (target.length() <= MAX_FILE_BYTES) {
                runCatching { DeletedSandboxBackup(normalized, target.readBytes()) }.getOrNull()
            } else {
                null
            }
            val recorder = checkpointRecorder
            recorder?.capturePreMutation(normalized, target)
            if (!target.delete()) {
                throw IOException("Could not delete '$normalized'.")
            }
            recorder?.recordPostMutation(normalized, target)
            return backup
        }
        if (target.isDirectory) {
            val rootCanonical = workspaceDir.canonicalFile.toPath().normalize()
            target.walkTopDown().forEach { node ->
                if (Files.isSymbolicLink(node.toPath())) {
                    throw SecurityException("Refusing to delete directory containing symlink: ${node.name}")
                }
                val canonical = node.canonicalFile.toPath().normalize()
                if (!canonical.startsWith(rootCanonical) || !hasNoSymlinkSegmentsUnder(rootCanonical, canonical)) {
                    throw SecurityException("Directory entry escapes workspace root: ${node.name}")
                }
            }
            if (!target.deleteRecursively()) {
                throw IOException("Could not delete folder '$normalized'.")
            }
            return null
        }
        throw IOException("Unsupported workspace entry: $normalized")
    }

    fun restoreDeletedSandboxFile(relativePath: String, bytes: ByteArray) {
        restoreFileFromCheckpoint(relativePath, bytes)
    }

    private fun resolveSafeSandboxDir(relativeDir: String): File {
        val rootCanonical = workspaceDir.canonicalFile.toPath().normalize()
        if (!isContainedHostParent(workspaceDir)) {
            throw SecurityException("Workspace root failed containment check.")
        }
        if (relativeDir.trim().isEmpty()) {
            val rootFile = rootCanonical.toFile()
            if (!rootFile.isDirectory) {
                throw IOException("Workspace directory not found.")
            }
            return rootFile
        }
        val target = resolveSafeSandboxTarget(relativeDir)
        if (!target.isDirectory) {
            throw IOException("Workspace folder not found: $relativeDir")
        }
        return target
    }

    private fun resolveSafeSandboxTarget(relativePath: String): File {
        val target = resolveSafeFile(relativePath)
        val parent = target.parentFile ?: throw SecurityException("Invalid workspace path: $relativePath")
        if (!isContainedHostParent(parent)) {
            throw SecurityException("Workspace path escapes /root/agynt: $relativePath")
        }
        val rootCanonical = workspaceDir.canonicalFile.toPath().normalize()
        val targetAbs = target.toPath().toAbsolutePath().normalize()
        if (!targetAbs.startsWith(rootCanonical) || !hasNoSymlinkSegmentsUnder(rootCanonical, targetAbs)) {
            throw SecurityException("Symlink or path outside /root/agynt cannot be accessed: $relativePath")
        }
        if (target.exists()) {
            val targetCanonical = target.canonicalFile.toPath().normalize()
            if (!targetCanonical.startsWith(rootCanonical) || !hasNoSymlinkSegmentsUnder(rootCanonical, targetCanonical)) {
                throw SecurityException("Symlink target outside /root/agynt cannot be accessed: $relativePath")
            }
        }
        return target
    }

    private fun validateSandboxEntryName(rawName: String, kindLabel: String): String {
        val clean = rawName.trim()
        if (clean.isEmpty() ||
            clean == "." ||
            clean == ".." ||
            clean.contains('/') ||
            clean.contains('\\') ||
            clean.contains('\u0000')
        ) {
            throw IllegalArgumentException("Invalid $kindLabel name: '$rawName'")
        }
        if (clean.length > 180) {
            throw IllegalArgumentException("Invalid $kindLabel name: too long.")
        }
        return clean
    }

    private fun sanitizeUploadFileName(rawName: String): String {
        val base = rawName.replace('\\', '/').substringAfterLast('/').trim()
        val stripped = base.replace(Regex("""[\u0000-\u001F]"""), "").trim()
        if (stripped.isEmpty() || stripped == "." || stripped == "..") {
            return "uploaded-file"
        }
        return stripped.take(180)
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
    fun listSelectableBriefFiles(): List<MemoryBriefFileSummary> {
        seedIfMissing()
        val root = workspaceDir.canonicalFile
        val result = mutableListOf<MemoryBriefFileSummary>()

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
    ): CompiledMemoryBrief {
        seedIfMissing()
        val budget = maxChars.coerceAtLeast(256)
        val allowedSelected = linkedSetOf<String>()
        for (raw in selectedRelativePaths) {
            val normalized = runCatching { normalizeRelativePath(raw) }.getOrNull() ?: continue
            if (isAllowedBriefPath(normalized)) {
                allowedSelected.add(normalized)
            }
        }
        // Preserve USER.md -> MEMORY.md -> notes/*.md -> recent daily/*.md (newest first, capped at 3)
        val coreAndNotes = mutableListOf<String>()
        if ("USER.md" in allowedSelected) coreAndNotes.add("USER.md")
        if ("MEMORY.md" in allowedSelected) coreAndNotes.add("MEMORY.md")
        allowedSelected.filterTo(coreAndNotes) { it.startsWith("notes/") }
        val dailyPaths = allowedSelected
            .filter { DAILY_BRIEF_PATH_REGEX.matches(it) }
            .sortedDescending()
            .take(MAX_RECENT_DAILY_BRIEF_FILES)
        val orderedPaths = coreAndNotes + dailyPaths
        if (orderedPaths.isEmpty()) {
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

        for (relPath in orderedPaths) {
            val file = runCatching { resolveSafeFile(relPath) }.getOrNull() ?: continue
            if (!file.isFile) continue
            val rawContent = runCatching { readFile(relPath) }.getOrNull() ?: continue
            val redacted = SecretRedactor.redact(rawContent).trim()
            if (redacted.isEmpty()) continue

            val header = if (builder.isEmpty()) "### $relPath\n" else "\n\n### $relPath\n"
            val remaining = budget - builder.length
            if (remaining <= header.length + 16) {
                truncated = true
                break
            }
            builder.append(header)
            included.add(relPath)
            val bodySpace = budget - builder.length
            if (redacted.length <= bodySpace) {
                builder.append(redacted)
            } else {
                val keep = (bodySpace - truncSuffix.length).coerceAtLeast(0)
                builder.append(redacted.take(keep).trimEnd())
                if (builder.length + truncSuffix.length <= budget) {
                    builder.append(truncSuffix)
                }
                truncated = true
                break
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
     * Appends a single user-approved durable fact to `MEMORY.md` without overwriting existing content.
     */
    fun appendFactToMemory(factLine: String) {
        seedIfMissing()
        val cleanFact = SecretRedactor.redact(factLine)
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .removePrefix("- ")
            .removePrefix("* ")
            .trim()
        if (cleanFact.isEmpty()) return

        val existing = runCatching { readFile("MEMORY.md") }.getOrDefault(DEFAULT_MEMORY)
        val base = existing.trimEnd()
        val updated = if (base.isEmpty()) {
            "# Memory\n\n- $cleanFact\n"
        } else {
            "$base\n- $cleanFact\n"
        }
        writeRawWorkspaceFile("MEMORY.md", updated)
    }

    private fun isAllowedBriefPath(normalizedPath: String): Boolean {
        if (normalizedPath == "USER.md" || normalizedPath == "MEMORY.md") return true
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
                    if (rel == "shared" || rel.startsWith("shared/") || rel == "incoming" || rel.startsWith("incoming/")) {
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
        const val MAX_RECENT_DAILY_BRIEF_FILES = 3
        private val DAILY_DATE_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")
        private val DAILY_BRIEF_FILENAME_REGEX = Regex("""^\d{4}-\d{2}-\d{2}\.md$""")
        private val DAILY_BRIEF_PATH_REGEX = Regex("""^daily/\d{4}-\d{2}-\d{2}\.md$""")
        const val SKILLS_DIR = "skills"
        const val MICROAPPS_DIR = "microapps"
        const val SKILL_FILENAME = "SKILL.md"
        const val STARTER_SKILL_SLUG = "skill-creator"
        const val MAX_FILE_BYTES = 2 * 1024 * 1024
        const val MAX_IMAGE_PREVIEW_BYTES = 5 * 1024 * 1024
        const val MAX_UPLOAD_BYTES = 50L * 1024 * 1024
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
