package us.snakepit.agynt.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.apache.commons.compress.archivers.zip.ZipFile
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpServerStore
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.data.PersonaStore
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.mcp.McpJsonImporter
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.SkillFrontmatterParser
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.security.McpSecretVault
import us.snakepit.agynt.security.StoredMcpSecret
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * Strictly on-device multi-format importer supporting Chatbox, Cherry Studio,
 * ChatGPT, Claude, OpenClaw, and Claude Code exports alongside native Agynt archives.
 *
 * - [inspect] is 100% read-only: zero database or workspace mutations.
 * - [commit] creates a pre-import rollback snapshot via [WorkspaceBackupManager] before
 *   writing any selected categories.
 */
class ExternalAppImporter(
    private val conversationStore: ConversationStore,
    private val workspaceManager: AssistantWorkspaceManager,
    private val personaStore: PersonaStore? = null,
    private val mcpServerStore: McpServerStore? = null,
    private val mcpSecretVault: McpSecretVault? = null,
    private val backupManager: WorkspaceBackupManager? = null,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun readBoundedImportBytes(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > WorkspaceBackupManager.MAX_ARCHIVE_COMPRESSED_BYTES) {
                throw ExternalImportValidationException(
                    "Selected file exceeds maximum safety size limit (${WorkspaceBackupManager.MAX_ARCHIVE_COMPRESSED_BYTES / (1024 * 1024)} MiB).",
                )
            }
            out.write(buf, 0, n)
        }
        if (out.size() == 0) {
            throw ExternalImportValidationException("Selected file is empty.")
        }
        return out.toByteArray()
    }

    /**
     * Read-only dry-run format detection and parsing. Makes zero database or filesystem writes.
     */
    fun inspect(
        rawBytes: ByteArray,
        fileName: String,
    ): ExternalImportPlan {
        if (rawBytes.isEmpty()) {
            throw ExternalImportValidationException("Selected file is empty.")
        }
        if (rawBytes.size.toLong() > WorkspaceBackupManager.MAX_ARCHIVE_COMPRESSED_BYTES) {
            throw ExternalImportValidationException(
                "Selected file exceeds maximum safety size limit (${WorkspaceBackupManager.MAX_ARCHIVE_COMPRESSED_BYTES / (1024 * 1024)} MiB).",
            )
        }

        // 1. Native encrypted .agyntbak
        if (BackupCrypto.isEncryptedBackup(rawBytes)) {
            return ExternalImportPlan(
                fileName = fileName,
                fileSizeBytes = rawBytes.size.toLong(),
                detectedSources = listOf(ExternalAppSource.AGYNT_ENCRYPTED),
                requiresNativeEncryptedRestore = true,
            )
        }

        val acc = ParseAccumulator()

        if (BackupCrypto.isZipArchive(rawBytes)) {
            val entries = readSafeZipEntries(rawBytes)
            // Native Agynt full workspace backup ZIP
            if (entries.containsKey(BackupManifest.ENTRY_MANIFEST) && entries.containsKey(BackupManifest.ENTRY_DATABASE)) {
                return ExternalImportPlan(
                    fileName = fileName,
                    fileSizeBytes = rawBytes.size.toLong(),
                    detectedSources = listOf(ExternalAppSource.AGYNT_WORKSPACE_ZIP),
                    requiresNativeWorkspaceRestore = true,
                )
            }
            inspectZipEntries(entries, acc)
        } else {
            val text = decodeUtf8Text(rawBytes)
                ?: throw ExternalImportValidationException(UNSUPPORTED_FORMAT_MESSAGE)
            inspectSingleTextDocument(fileName, text, acc)
        }

        if (acc.detectedSources.isEmpty()) {
            throw ExternalImportValidationException(UNSUPPORTED_FORMAT_MESSAGE)
        }

        val existingConversations = runCatching { conversationStore.listConversations() }.getOrDefault(emptyList())
        val existingFingerprints = existingConversations.map { existingConversationFingerprint(it) }.toSet()
        val existingTitlesLower = existingConversations.map { it.title.trim().lowercase(Locale.US) }.toSet()

        val annotatedConversations = acc.conversations.map { convo ->
            val fp = importedConversationFingerprint(convo)
            val isDup = fp in existingFingerprints ||
                (convo.createdAtIso.isNotBlank() && "${convo.title.trim().lowercase(Locale.US)}|${convo.createdAtIso.take(19)}" in existingFingerprints) ||
                (convo.messages.isEmpty() && convo.title.trim().lowercase(Locale.US) in existingTitlesLower)
            convo.copy(isDuplicate = isDup)
        }

        val annotatedWorkspaceFiles = acc.workspaceFiles.values.map { wf ->
            val conflicts = hasExistingWorkspaceConflict(wf.relativePath, wf.content)
            wf.copy(conflictsWithExisting = conflicts)
        }

        val existingSkillSlugs = runCatching { workspaceManager.listSkills().map { it.slug }.toSet() }
            .getOrDefault(emptySet())
        val annotatedSkills = acc.skills.values.map { skill ->
            skill.copy(conflictsWithExisting = skill.slug in existingSkillSlugs)
        }

        val existingMcpNamesLower = runCatching {
            mcpServerStore?.listServers()?.map { it.name.trim().lowercase(Locale.US) }?.toSet().orEmpty()
        }.getOrDefault(emptySet())
        val duplicateMcpNames = acc.mcpServers.values
            .filter { it.name.trim().lowercase(Locale.US) in existingMcpNamesLower }
            .map { it.name }
            .toSet()

        return ExternalImportPlan(
            fileName = fileName,
            fileSizeBytes = rawBytes.size.toLong(),
            detectedSources = acc.detectedSources.toList(),
            conversations = annotatedConversations,
            workspaceFiles = annotatedWorkspaceFiles,
            skills = annotatedSkills,
            mcpServers = acc.mcpServers.values.toList(),
            duplicateMcpServerNames = duplicateMcpNames,
            skippedNotices = acc.skippedNotices.distinct(),
            unsupportedEntries = acc.unsupportedEntries.distinct(),
        )
    }

    /**
     * Commits the selected categories from a previously inspected [ExternalImportPlan].
     * Always creates a pre-import rollback snapshot first when [backupManager] is provided.
     */
    fun commit(
        plan: ExternalImportPlan,
        selection: ExternalImportSelection,
    ): ExternalImportResult {
        if (plan.requiresNativeEncryptedRestore || plan.requiresNativeWorkspaceRestore) {
            throw ExternalImportValidationException(
                "Native Agynt backups must be restored through the Restore backup flow.",
            )
        }
        val selectedCategoryCount = selection.selectedCount(plan.availableCategories)
        if (selectedCategoryCount == 0) {
            return ExternalImportResult(
                detectedSourceLabel = plan.sourceBadgeLabel,
                skippedItems = plan.skippedNotices,
                unsupportedEntries = plan.unsupportedEntries,
            )
        }

        // Create pre-import rollback snapshot BEFORE any database or filesystem write
        val snapshot = backupManager?.createPreRestoreSnapshot("import-other-apps")

        val skippedItems = plan.skippedNotices.toMutableList()
        var importedConversations = 0
        var importedMessages = 0
        var skippedDuplicateConversations = 0
        var importedWorkspaceFiles = 0
        val mergedCoreFiles = mutableListOf<String>()
        var importedSoul = false
        var importedSkills = 0
        var importedMcpServers = 0
        var storedMcpSecretsCount = 0

        // 1. Conversations & Messages
        if (selection.importConversations && plan.conversations.isNotEmpty()) {
            val defaultWorkspace = workspaceManager.workspaceDir.absolutePath
            for (convo in plan.conversations) {
                if (convo.isDuplicate && selection.conflictPolicy == ImportConflictPolicy.SKIP_DUPLICATES) {
                    skippedDuplicateConversations++
                    continue
                }
                val convId = "imp_${UUID.randomUUID().toString().replace("-", "").take(16)}"
                val title = if (convo.isDuplicate && selection.conflictPolicy == ImportConflictPolicy.IMPORT_AS_COPIES) {
                    "${convo.title} (Copy)"
                } else {
                    convo.title
                }
                val timelineItems = convo.messages.mapIndexed { idx, msg ->
                    val itemId = "${convId}_m_${idx + 1}"
                    when (msg.role) {
                        "user" -> TimelineItem.UserMessage(id = itemId, text = msg.text)
                        "system" -> TimelineItem.SystemNotice(id = itemId, message = msg.text)
                        else -> TimelineItem.AssistantMessage(id = itemId, text = msg.text)
                    }
                }
                val preview = convo.messages.lastOrNull { it.text.isNotBlank() }?.text
                    ?.replace('\n', ' ')
                    ?.trim()
                    ?.take(140)
                    .orEmpty()
                val record = ConversationRecord(
                    conversationId = convId,
                    mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                    workspacePath = defaultWorkspace,
                    title = title.ifBlank { "Imported Chat" },
                    preview = preview,
                    status = "idle",
                    updatedAt = convo.updatedAtIso.ifBlank { convo.createdAtIso.ifBlank { ConversationStore.nowIso() } },
                    createdAt = convo.createdAtIso.ifBlank { ConversationStore.nowIso() },
                )
                conversationStore.upsertConversation(record)
                if (timelineItems.isNotEmpty()) {
                    conversationStore.replaceMessages(convId, timelineItems)
                }
                importedConversations++
                importedMessages += timelineItems.size
            }
            if (skippedDuplicateConversations > 0) {
                skippedItems.add("Skipped $skippedDuplicateConversations duplicate conversation(s).")
            }
        }

        // 2. Personas & Memory workspace files
        if (selection.importPersonasAndMemory && plan.workspaceFiles.isNotEmpty()) {
            workspaceManager.seedIfMissing()
            for (wf in plan.workspaceFiles) {
                val redactedContent = SecretRedactor.redact(wf.content).trim()
                if (redactedContent.isEmpty()) continue
                if (wf.isCore) {
                    val existsAndModified = hasExistingWorkspaceConflict(wf.relativePath, redactedContent)
                    if (existsAndModified) {
                        when (selection.conflictPolicy) {
                            ImportConflictPolicy.SKIP_DUPLICATES -> {
                                // Non-destructive merge into existing core file
                                val existing = runCatching { workspaceManager.readFile(wf.relativePath) }.getOrDefault("").trimEnd()
                                val merged = buildString {
                                    append(existing)
                                    append("\n\n## Imported from ${wf.source.displayName}\n\n")
                                    append(redactedContent)
                                    append('\n')
                                }
                                workspaceManager.writeFile(wf.relativePath, merged)
                                mergedCoreFiles.add(wf.relativePath)
                            }
                            ImportConflictPolicy.IMPORT_AS_COPIES -> {
                                val baseName = wf.relativePath.removeSuffix(".md").lowercase(Locale.US)
                                val copyPath = resolveUniqueNotePath("notes/imported-${baseName}-${wf.source.name.lowercase(Locale.US)}.md")
                                workspaceManager.writeFile(copyPath, redactedContent + "\n")
                                mergedCoreFiles.add("$copyPath (copy of ${wf.relativePath})")
                            }
                        }
                    } else {
                        workspaceManager.writeFile(wf.relativePath, redactedContent + "\n")
                    }
                    if (wf.relativePath.equals("SOUL.md", ignoreCase = true) &&
                        selection.conflictPolicy != ImportConflictPolicy.IMPORT_AS_COPIES
                    ) {
                        importedSoul = true
                    } else if (wf.relativePath.equals("SOUL.md", ignoreCase = true) && !existsAndModified) {
                        importedSoul = true
                    }
                    importedWorkspaceFiles++
                } else {
                    val targetPath = if (wf.conflictsWithExisting) {
                        when (selection.conflictPolicy) {
                            ImportConflictPolicy.SKIP_DUPLICATES -> {
                                skippedItems.add("Skipped existing workspace file '${wf.relativePath}'.")
                                continue
                            }
                            ImportConflictPolicy.IMPORT_AS_COPIES -> resolveUniqueNotePath(wf.relativePath)
                        }
                    } else {
                        wf.relativePath
                    }
                    workspaceManager.writeFile(targetPath, redactedContent + "\n")
                    importedWorkspaceFiles++
                }
            }
            if (importedSoul && personaStore != null) {
                val soulContent = runCatching { workspaceManager.readFile("SOUL.md") }.getOrNull()
                if (!soulContent.isNullOrBlank()) {
                    val agyntPersona = personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT)
                        ?: BuiltinPersonas.defaults().first()
                    runCatching { workspaceManager.writePersonaAndSyncAgent(agyntPersona, soulContent) }
                }
            }
        }

        // 3. Skills
        if (selection.importSkills && plan.skills.isNotEmpty()) {
            workspaceManager.seedIfMissing()
            val existingSlugs = runCatching { workspaceManager.listSkills().map { it.slug }.toMutableSet() }
                .getOrDefault(mutableSetOf())
            for (skill in plan.skills) {
                var targetSlug = skill.slug
                if (targetSlug in existingSlugs) {
                    when (selection.conflictPolicy) {
                        ImportConflictPolicy.SKIP_DUPLICATES -> {
                            skippedItems.add("Skipped duplicate skill '${skill.name}' (${skill.slug}).")
                            continue
                        }
                        ImportConflictPolicy.IMPORT_AS_COPIES -> {
                            var suffix = 2
                            while ("${skill.slug}-$suffix" in existingSlugs) suffix++
                            targetSlug = "${skill.slug}-$suffix"
                        }
                    }
                }
                workspaceManager.saveSkill(targetSlug, skill.markdown)
                existingSlugs.add(targetSlug)
                importedSkills++
            }
        }

        // 4. MCP Servers (with Keystore secret separation & reserved loopback guard)
        if (selection.importMcpServers && plan.mcpServers.isNotEmpty() && mcpServerStore != null) {
            val now = ConversationStore.nowIso()
            val existingNamesLower = mcpServerStore.listServers()
                .map { it.name.trim().lowercase(Locale.US) }
                .toMutableSet()
            for (parsed in plan.mcpServers) {
                val baseName = parsed.name.trim()
                if (baseName.isEmpty() || McpConfigRegistrar.isReservedServerName(baseName)) {
                    skippedItems.add("Blocked reserved loopback MCP server '$baseName'.")
                    continue
                }
                var finalName = baseName
                if (finalName.lowercase(Locale.US) in existingNamesLower) {
                    when (selection.conflictPolicy) {
                        ImportConflictPolicy.SKIP_DUPLICATES -> {
                            skippedItems.add("Skipped duplicate MCP server '$baseName'.")
                            continue
                        }
                        ImportConflictPolicy.IMPORT_AS_COPIES -> {
                            var suffix = 2
                            while ("${baseName}_$suffix".lowercase(Locale.US) in existingNamesLower) suffix++
                            finalName = "${baseName}_$suffix"
                        }
                    }
                }
                val serverId = "mcp_${UUID.randomUUID().toString().take(8)}"
                val vaultKeyRef = "mcp_vault_$serverId"
                val secret = StoredMcpSecret(
                    bearerToken = if (parsed.transport == McpTransport.STDIO) null else parsed.bearerToken,
                    headers = if (parsed.transport == McpTransport.STDIO) emptyMap() else parsed.headers,
                    env = if (parsed.transport == McpTransport.STDIO) parsed.env else emptyMap(),
                )
                val storedVaultRef = if (secret.isEmpty() || mcpSecretVault == null) {
                    null
                } else {
                    mcpSecretVault.storeSecret(vaultKeyRef, secret)
                    storedMcpSecretsCount += parsed.secretCount
                    vaultKeyRef
                }
                val record = McpServerRecord(
                    serverId = serverId,
                    name = finalName,
                    transport = parsed.transport,
                    endpointUrl = parsed.endpointUrl,
                    command = parsed.command,
                    args = parsed.args,
                    headerKeys = parsed.headers.keys.toList(),
                    envKeys = parsed.env.keys.toList(),
                    vaultKeyRef = storedVaultRef,
                    enabled = true,
                    createdAt = now,
                    updatedAt = now,
                )
                mcpServerStore.upsertServer(record)
                existingNamesLower.add(finalName.lowercase(Locale.US))
                importedMcpServers++
            }
        }

        return ExternalImportResult(
            detectedSourceLabel = plan.sourceBadgeLabel,
            importedConversations = importedConversations,
            importedMessages = importedMessages,
            skippedDuplicateConversations = skippedDuplicateConversations,
            importedWorkspaceFiles = importedWorkspaceFiles,
            mergedCoreFiles = mergedCoreFiles,
            importedSoul = importedSoul,
            importedSkills = importedSkills,
            importedMcpServers = importedMcpServers,
            storedMcpSecretsCount = storedMcpSecretsCount,
            skippedItems = skippedItems.distinct(),
            unsupportedEntries = plan.unsupportedEntries,
            snapshot = snapshot,
        )
    }

    // ── Safe ZIP reading ────────────────────────────────────────────────────

    private fun readSafeZipEntries(rawBytes: ByteArray): Map<String, ByteArray> {
        val tempZip = File.createTempFile("agynt_ext_imp_", ".zip")
        try {
            tempZip.writeBytes(rawBytes)
            val entriesMap = linkedMapOf<String, ByteArray>()
            var entryCount = 0
            var totalBytes = 0L
            val buffer = ByteArray(16 * 1024)

            ZipFile.builder().setFile(tempZip).get().use { zipFile ->
                val entries = zipFile.entries
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    entryCount++
                    if (entryCount > WorkspaceBackupManager.MAX_ZIP_ENTRIES) {
                        throw ExternalImportValidationException(
                            "ZIP archive exceeds maximum entry limit (${WorkspaceBackupManager.MAX_ZIP_ENTRIES} entries).",
                        )
                    }
                    val rawName = entry.name.replace('\\', '/')
                    if (isIgnoredZipMetadata(rawName)) continue
                    if (entry.isUnixSymlink) {
                        throw ExternalImportValidationException("ZIP archive contains a disallowed symlink entry: $rawName")
                    }
                    val normalized = normalizeSafeZipPath(rawName)
                    if (entry.isDirectory || normalized.isEmpty()) continue

                    val isMarkdownOrSkill = normalized.endsWith(".md", ignoreCase = true)
                    val perFileLimit = if (isMarkdownOrSkill) {
                        AssistantWorkspaceManager.MAX_FILE_BYTES.toLong()
                    } else {
                        WorkspaceBackupManager.MAX_ARCHIVE_UNCOMPRESSED_BYTES
                    }

                    val out = ByteArrayOutputStream()
                    var fileBytes = 0L
                    zipFile.getInputStream(entry).use { zis ->
                        while (true) {
                            val n = zis.read(buffer)
                            if (n <= 0) break
                            totalBytes += n
                            fileBytes += n
                            if (totalBytes > WorkspaceBackupManager.MAX_ARCHIVE_UNCOMPRESSED_BYTES) {
                                throw ExternalImportValidationException("ZIP archive exceeds maximum uncompressed size limit.")
                            }
                            if (fileBytes > perFileLimit) {
                                throw ExternalImportValidationException("File '$normalized' exceeds per-file safety size limit.")
                            }
                            out.write(buffer, 0, n)
                        }
                    }
                    entriesMap[normalized] = out.toByteArray()
                }
            }
            return entriesMap
        } catch (e: ExternalImportValidationException) {
            throw e
        } catch (e: Throwable) {
            throw ExternalImportValidationException("Unable to read ZIP archive. The file may be corrupted.", e)
        } finally {
            tempZip.delete()
        }
    }

    private fun normalizeSafeZipPath(rawName: String): String {
        val cleaned = rawName.replace('\\', '/').trim()
        if (cleaned.startsWith("/") || cleaned.contains('\u0000')) {
            throw ExternalImportValidationException("Unsafe absolute path in ZIP archive: $rawName")
        }
        val segments = cleaned.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.any { it == ".." }) {
            throw ExternalImportValidationException("Path traversal rejected in ZIP archive: $rawName")
        }
        return segments.joinToString("/")
    }

    private fun isIgnoredZipMetadata(rawName: String): Boolean {
        val cleaned = rawName.trimStart('/')
        return cleaned.isEmpty() ||
            cleaned.startsWith("__MACOSX/") ||
            cleaned == "__MACOSX" ||
            cleaned.substringAfterLast('/') == ".DS_Store"
    }

    // ── ZIP & JSON format detection ─────────────────────────────────────────

    private class ParseAccumulator {
        val detectedSources = linkedSetOf<ExternalAppSource>()
        val conversations = mutableListOf<ParsedExternalConversation>()
        val workspaceFiles = linkedMapOf<String, ParsedWorkspaceFile>()
        val skills = linkedMapOf<String, ParsedExternalSkill>()
        val mcpServers = linkedMapOf<String, ParsedMcpServer>()
        val skippedNotices = mutableListOf<String>()
        val unsupportedEntries = mutableListOf<String>()
    }

    private fun inspectZipEntries(
        rawEntries: Map<String, ByteArray>,
        acc: ParseAccumulator,
    ) {
        // Strip a single common wrapper directory if every entry shares it (e.g. "export-2026/...")
        val entries = stripCommonRootPrefix(rawEntries)

        var hasOpenClawMarkers = false
        var hasClaudeCodeMarkers = false
        var hasCoreMarkdownFiles = false

        // Pre-scan markers so we can attribute SOUL.md/USER.md/MEMORY.md accurately
        for (path in entries.keys) {
            val lower = path.lowercase(Locale.US)
            val base = lower.substringAfterLast('/')
            if (base == "openclaw.json" || base == "agents.md" || base == "identity.md" ||
                lower.startsWith("openclaw/") || lower.startsWith("sessions/") && lower.endsWith(".jsonl")
            ) {
                hasOpenClawMarkers = true
            }
            if (base == ".mcp.json" || base == "claude.md" || base == "claude.json" ||
                lower.startsWith(".claude/") || lower.contains("/.claude/")
            ) {
                hasClaudeCodeMarkers = true
            }
            if (base in CORE_MEMORY_FILENAMES_LOWER) {
                hasCoreMarkdownFiles = true
            }
        }

        // 1. Parse JSON / JSONL files
        for ((path, bytes) in entries) {
            val lower = path.lowercase(Locale.US)
            val base = lower.substringAfterLast('/')
            when {
                lower.endsWith(".json") -> {
                    val text = decodeUtf8Text(bytes) ?: continue
                    val parsed = runCatching { json.parseToJsonElement(text) }.getOrNull()
                    if (parsed == null) {
                        acc.unsupportedEntries.add("Skipped invalid JSON file: $path")
                        continue
                    }
                    when {
                        base == ".mcp.json" || base == "claude.json" ||
                            (lower.startsWith(".claude/") && base == "settings.json") -> {
                            if (parseMcpConfigJson(text, ExternalAppSource.CLAUDE_CODE, acc)) {
                                hasClaudeCodeMarkers = true
                            }
                        }
                        base == "openclaw.json" || base == "mcp.json" -> {
                            val src = if (hasClaudeCodeMarkers && !hasOpenClawMarkers && base == "mcp.json") {
                                ExternalAppSource.CLAUDE_CODE
                            } else {
                                hasOpenClawMarkers = true
                                ExternalAppSource.OPENCLAW
                            }
                            parseMcpConfigJson(text, src, acc)
                        }
                        base == "projects.json" -> {
                            parseClaudeProjectsJson(parsed, acc)
                        }
                        base == "memories.json" -> {
                            parseClaudeMemoriesJson(parsed, acc)
                        }
                        else -> {
                            val handled = dispatchJsonElement(path, text, parsed, acc)
                            if (!handled && base !in IGNORED_AUX_JSON_NAMES) {
                                acc.unsupportedEntries.add("Ignored unrecognized JSON: $path")
                            }
                        }
                    }
                }
                lower.endsWith(".jsonl") -> {
                    val text = decodeUtf8Text(bytes) ?: continue
                    val src = if (lower.contains(".claude/")) {
                        hasClaudeCodeMarkers = true
                        ExternalAppSource.CLAUDE_CODE
                    } else {
                        hasOpenClawMarkers = true
                        ExternalAppSource.OPENCLAW
                    }
                    parseJsonlTranscript(path, text, src, acc)
                }
            }
        }

        // 2. Parse Markdown workspace files, personas, and skills
        val markdownSource = when {
            hasOpenClawMarkers -> ExternalAppSource.OPENCLAW
            hasClaudeCodeMarkers -> ExternalAppSource.CLAUDE_CODE
            acc.detectedSources.isNotEmpty() && hasCoreMarkdownFiles -> ExternalAppSource.OPENCLAW
            else -> ExternalAppSource.AGYNT_MEMORY_ZIP
        }

        for ((path, bytes) in entries) {
            val lower = path.lowercase(Locale.US)
            if (!lower.endsWith(".md")) {
                if (!lower.endsWith(".json") && !lower.endsWith(".jsonl") && !lower.endsWith(".txt")) {
                    acc.unsupportedEntries.add("Skipped non-text file: $path")
                }
                continue
            }
            val content = decodeUtf8Text(bytes)?.trim().orEmpty()
            if (content.isEmpty()) continue
            val base = lower.substringAfterLast('/')

            when {
                // Skills: skills/<slug>/SKILL.md, .claude/skills/<slug>/SKILL.md, .claude/commands/*.md
                base == "skill.md" && (lower.contains("skills/") || lower.startsWith("skills/")) -> {
                    val parentDir = path.substringBeforeLast('/', "").substringAfterLast('/').ifBlank { "imported-skill" }
                    val skillSource = if (lower.contains(".claude/")) ExternalAppSource.CLAUDE_CODE else markdownSource
                    addParsedSkill(parentDir, content, skillSource, acc)
                    acc.detectedSources.add(skillSource)
                }
                lower.startsWith(".claude/commands/") || lower.contains("/.claude/commands/") -> {
                    val slugSeed = path.substringAfterLast('/').removeSuffix(".md")
                    addParsedSkill(slugSeed, content, ExternalAppSource.CLAUDE_CODE, acc)
                    acc.detectedSources.add(ExternalAppSource.CLAUDE_CODE)
                }
                lower.startsWith("skills/") && path.count { it == '/' } == 1 -> {
                    val slugSeed = path.substringAfterLast('/').removeSuffix(".md")
                    addParsedSkill(slugSeed, content, markdownSource, acc)
                    acc.detectedSources.add(markdownSource)
                }
                // Core persona/memory files
                base == "soul.md" -> {
                    addWorkspaceFile("SOUL.md", "SOUL.md", content, isCore = true, source = markdownSource, acc = acc)
                    acc.detectedSources.add(markdownSource)
                }
                base == "user.md" -> {
                    addWorkspaceFile("USER.md", "USER.md", content, isCore = true, source = markdownSource, acc = acc)
                    acc.detectedSources.add(markdownSource)
                }
                base == "memory.md" -> {
                    addWorkspaceFile("MEMORY.md", "MEMORY.md", content, isCore = true, source = markdownSource, acc = acc)
                    acc.detectedSources.add(markdownSource)
                }
                base == "claude.md" -> {
                    acc.detectedSources.add(ExternalAppSource.CLAUDE_CODE)
                    val target = if (!acc.workspaceFiles.containsKey("SOUL.md")) "SOUL.md" else "notes/claude-code-instructions.md"
                    addWorkspaceFile(
                        relativePath = target,
                        displayName = if (target == "SOUL.md") "SOUL.md (from CLAUDE.md)" else "claude-code-instructions.md",
                        content = content,
                        isCore = target == "SOUL.md",
                        source = ExternalAppSource.CLAUDE_CODE,
                        acc = acc,
                    )
                }
                base == "agents.md" || base == "identity.md" -> {
                    acc.detectedSources.add(ExternalAppSource.OPENCLAW)
                    val noteName = "notes/openclaw-${base}"
                    addWorkspaceFile(noteName, base.uppercase(Locale.US), content, isCore = false, source = ExternalAppSource.OPENCLAW, acc = acc)
                }
                lower.startsWith(".claude/agents/") || lower.contains("/.claude/agents/") -> {
                    acc.detectedSources.add(ExternalAppSource.CLAUDE_CODE)
                    val safeName = sanitizeNoteFilename(path.substringAfterLast('/'))
                    addWorkspaceFile("notes/claude-agent-$safeName", safeName, content, isCore = false, source = ExternalAppSource.CLAUDE_CODE, acc = acc)
                }
                lower.startsWith("notes/") || lower.startsWith("daily/") -> {
                    val safeRel = sanitizeWorkspaceRelativeMd(path)
                    if (safeRel != null) {
                        addWorkspaceFile(safeRel, safeRel.substringAfterLast('/'), content, isCore = false, source = markdownSource, acc = acc)
                        acc.detectedSources.add(markdownSource)
                    }
                }
            }
        }
    }

    private fun inspectSingleTextDocument(
        fileName: String,
        text: String,
        acc: ParseAccumulator,
    ) {
        val lowerName = fileName.lowercase(Locale.US)
        if (lowerName.endsWith(".jsonl")) {
            parseJsonlTranscript(fileName, text, ExternalAppSource.OPENCLAW, acc)
            return
        }
        val parsed = runCatching { json.parseToJsonElement(text) }.getOrNull()
            ?: throw ExternalImportValidationException(UNSUPPORTED_FORMAT_MESSAGE)
        dispatchJsonElement(fileName, text, parsed, acc)
    }

    private fun dispatchJsonElement(
        path: String,
        rawText: String,
        element: JsonElement,
        acc: ParseAccumulator,
    ): Boolean {
        return when (element) {
            is JsonArray -> {
                when {
                    looksLikeChatGptArray(element) -> {
                        parseChatGptConversations(element, acc)
                        true
                    }
                    looksLikeClaudeArray(element) -> {
                        parseClaudeConversations(element, acc)
                        true
                    }
                    looksLikeChatboxSessionsArray(element) -> {
                        parseChatboxSessions(element, acc)
                        true
                    }
                    else -> false
                }
            }
            is JsonObject -> {
                var matched = false
                if (looksLikeCherryStudioRoot(element)) {
                    parseCherryStudioRoot(element, acc)
                    matched = true
                }
                if (looksLikeChatboxRoot(element)) {
                    parseChatboxRoot(element, acc)
                    matched = true
                }
                // Standalone OpenClaw or Claude Code JSON config with mcpServers
                if (!matched && (element.containsKey("mcpServers") || element.containsKey("servers"))) {
                    val lowerPath = path.lowercase(Locale.US)
                    val src = when {
                        lowerPath.contains("openclaw") -> ExternalAppSource.OPENCLAW
                        lowerPath.contains("claude") || lowerPath.endsWith(".mcp.json") -> ExternalAppSource.CLAUDE_CODE
                        else -> ExternalAppSource.CLAUDE_CODE
                    }
                    matched = parseMcpConfigJson(rawText, src, acc)
                }
                // Single ChatGPT conversation object
                if (!matched && element["mapping"] is JsonObject) {
                    parseChatGptConversations(JsonArray(listOf(element)), acc)
                    matched = true
                }
                // Single Claude conversation object
                if (!matched && element["chat_messages"] is JsonArray) {
                    parseClaudeConversations(JsonArray(listOf(element)), acc)
                    matched = true
                }
                matched
            }
            else -> false
        }
    }

    // ── ChatGPT parser ──────────────────────────────────────────────────────

    private fun looksLikeChatGptArray(array: JsonArray): Boolean {
        val sample = array.firstOrNull() as? JsonObject ?: return false
        return sample["mapping"] is JsonObject
    }

    private fun parseChatGptConversations(array: JsonArray, acc: ParseAccumulator) {
        var found = false
        for (elem in array) {
            val obj = elem as? JsonObject ?: continue
            val mapping = obj["mapping"] as? JsonObject ?: continue
            found = true
            val title = obj.stringOrNull("title")?.takeIf { it.isNotBlank() } ?: "ChatGPT Conversation"
            val createdIso = epochSecondsToIso(obj.doubleOrNull("create_time")) ?: ConversationStore.nowIso()
            val updatedIso = epochSecondsToIso(obj.doubleOrNull("update_time")) ?: createdIso
            val currentNode = obj.stringOrNull("current_node")

            val orderedNodes = mutableListOf<JsonObject>()
            if (!currentNode.isNullOrBlank() && mapping[currentNode] is JsonObject) {
                val visited = mutableSetOf<String>()
                var cursor: String? = currentNode
                while (cursor != null && visited.add(cursor)) {
                    val node = mapping[cursor] as? JsonObject ?: break
                    orderedNodes.add(node)
                    cursor = node.stringOrNull("parent")
                }
                orderedNodes.reverse()
            } else {
                // Fallback: collect nodes sorted by message.create_time
                orderedNodes.addAll(
                    mapping.values.mapNotNull { it as? JsonObject }
                        .sortedBy { (it["message"] as? JsonObject)?.doubleOrNull("create_time") ?: 0.0 },
                )
            }

            val messages = mutableListOf<ParsedExternalMessage>()
            for (node in orderedNodes) {
                val msg = node["message"] as? JsonObject ?: continue
                val authorRole = (msg["author"] as? JsonObject)?.stringOrNull("role")?.lowercase(Locale.US) ?: continue
                if (authorRole != "user" && authorRole != "assistant") continue
                val contentObj = msg["content"] as? JsonObject ?: continue
                val parts = contentObj["parts"] as? JsonArray
                val text = if (parts != null) {
                    parts.mapNotNull { part ->
                        when (part) {
                            is JsonPrimitive -> part.contentOrNull
                            is JsonObject -> part.stringOrNull("text")
                            else -> null
                        }
                    }.joinToString("\n").trim()
                } else {
                    contentObj.stringOrNull("text")?.trim().orEmpty()
                }
                if (text.isEmpty()) continue
                messages.add(
                    ParsedExternalMessage(
                        role = authorRole,
                        text = text,
                        createdAtIso = epochSecondsToIso(msg.doubleOrNull("create_time")),
                    ),
                )
            }

            if (messages.isNotEmpty()) {
                acc.conversations.add(
                    ParsedExternalConversation(
                        externalId = obj.stringOrNull("id") ?: obj.stringOrNull("conversation_id"),
                        title = title,
                        createdAtIso = createdIso,
                        updatedAtIso = updatedIso,
                        messages = messages,
                        source = ExternalAppSource.CHATGPT,
                    ),
                )
            }
        }
        if (found) {
            acc.detectedSources.add(ExternalAppSource.CHATGPT)
        }
    }

    // ── Claude parser ───────────────────────────────────────────────────────

    private fun looksLikeClaudeArray(array: JsonArray): Boolean {
        val sample = array.firstOrNull() as? JsonObject ?: return false
        return sample["chat_messages"] is JsonArray
    }

    private fun parseClaudeConversations(array: JsonArray, acc: ParseAccumulator) {
        var found = false
        for (elem in array) {
            val obj = elem as? JsonObject ?: continue
            val chatMessages = obj["chat_messages"] as? JsonArray ?: continue
            found = true
            val title = obj.stringOrNull("name")?.takeIf { it.isNotBlank() }
                ?: obj.stringOrNull("title")?.takeIf { it.isNotBlank() }
                ?: "Claude Conversation"
            val createdIso = normalizeIsoTimestamp(obj.stringOrNull("created_at")) ?: ConversationStore.nowIso()
            val updatedIso = normalizeIsoTimestamp(obj.stringOrNull("updated_at")) ?: createdIso

            val messages = mutableListOf<ParsedExternalMessage>()
            for (msgElem in chatMessages) {
                val msg = msgElem as? JsonObject ?: continue
                val sender = msg.stringOrNull("sender")?.lowercase(Locale.US) ?: continue
                val role = when (sender) {
                    "human", "user" -> "user"
                    "assistant" -> "assistant"
                    else -> continue
                }
                val text = msg.stringOrNull("text")?.trim().takeIf { !it.isNullOrEmpty() }
                    ?: (msg["content"] as? JsonArray)?.mapNotNull { part ->
                        (part as? JsonObject)?.takeIf { it.stringOrNull("type") == "text" || it.containsKey("text") }
                            ?.stringOrNull("text")
                    }?.joinToString("\n")?.trim().orEmpty()
                if (text.isEmpty()) continue
                messages.add(
                    ParsedExternalMessage(
                        role = role,
                        text = text,
                        createdAtIso = normalizeIsoTimestamp(msg.stringOrNull("created_at")),
                    ),
                )
            }
            if (messages.isNotEmpty()) {
                acc.conversations.add(
                    ParsedExternalConversation(
                        externalId = obj.stringOrNull("uuid"),
                        title = title,
                        createdAtIso = createdIso,
                        updatedAtIso = updatedIso,
                        messages = messages,
                        source = ExternalAppSource.CLAUDE,
                    ),
                )
            }
        }
        if (found) {
            acc.detectedSources.add(ExternalAppSource.CLAUDE)
        }
    }

    private fun parseClaudeProjectsJson(element: JsonElement, acc: ParseAccumulator) {
        val arr = element as? JsonArray ?: return
        for (item in arr) {
            val obj = item as? JsonObject ?: continue
            val name = obj.stringOrNull("name")?.trim().orEmpty()
            val prompt = obj.stringOrNull("prompt_template")?.trim().orEmpty()
            if (name.isNotEmpty() && prompt.isNotEmpty()) {
                val slug = SkillFrontmatterParser.toSlug(name)
                addWorkspaceFile(
                    relativePath = "notes/claude-project-$slug.md",
                    displayName = "$name.md",
                    content = "# $name\n\n$prompt",
                    isCore = false,
                    source = ExternalAppSource.CLAUDE,
                    acc = acc,
                )
                acc.detectedSources.add(ExternalAppSource.CLAUDE)
            }
        }
    }

    private fun parseClaudeMemoriesJson(element: JsonElement, acc: ParseAccumulator) {
        val memoriesText = buildString {
            when (element) {
                is JsonArray -> {
                    for (item in element) {
                        val obj = item as? JsonObject ?: continue
                        obj.stringOrNull("conversations_memory")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                            append(it).append("\n\n")
                        }
                    }
                }
                is JsonObject -> {
                    element.stringOrNull("conversations_memory")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        append(it).append("\n\n")
                    }
                }
                else -> {}
            }
        }.trim()
        if (memoriesText.isNotEmpty()) {
            addWorkspaceFile("MEMORY.md", "MEMORY.md", memoriesText, isCore = true, source = ExternalAppSource.CLAUDE, acc = acc)
            acc.detectedSources.add(ExternalAppSource.CLAUDE)
        }
    }

    // ── Chatbox parser ──────────────────────────────────────────────────────

    private fun looksLikeChatboxRoot(obj: JsonObject): Boolean {
        return obj["chat-sessions"] is JsonArray ||
            obj["chat-sessions-list"] is JsonArray ||
            obj["myCopilots"] is JsonArray ||
            (obj["sessions"] is JsonArray && (obj.containsKey("settings") || obj.containsKey("chatbox")))
    }

    private fun looksLikeChatboxSessionsArray(array: JsonArray): Boolean {
        val sample = array.firstOrNull() as? JsonObject ?: return false
        return sample["messages"] is JsonArray && (sample.containsKey("name") || sample.containsKey("picUrl"))
    }

    private fun parseChatboxRoot(obj: JsonObject, acc: ParseAccumulator) {
        acc.detectedSources.add(ExternalAppSource.CHATBOX)
        val sessions = (obj["chat-sessions"] as? JsonArray)
            ?: (obj["sessions"] as? JsonArray)
            ?: (obj["chat-sessions-list"] as? JsonArray)
        if (sessions != null) {
            parseChatboxSessions(sessions, acc)
        }

        // Custom copilots / personas
        val copilots = obj["myCopilots"] as? JsonArray
        if (copilots != null) {
            for (item in copilots) {
                val copilot = item as? JsonObject ?: continue
                val name = copilot.stringOrNull("name")?.trim().orEmpty()
                val prompt = copilot.stringOrNull("prompt")?.trim().orEmpty()
                if (name.isNotEmpty() && prompt.isNotEmpty()) {
                    val slug = SkillFrontmatterParser.toSlug(name)
                    addWorkspaceFile(
                        relativePath = "notes/chatbox-persona-$slug.md",
                        displayName = "$name.md",
                        content = "# $name\n\n$prompt",
                        isCore = false,
                        source = ExternalAppSource.CHATBOX,
                        acc = acc,
                    )
                }
            }
        }

        // Optional MCP servers inside settings.mcp.servers or root mcpServers
        val settingsMcp = ((obj["settings"] as? JsonObject)?.get("mcp") as? JsonObject)?.get("servers")
        if (settingsMcp is JsonArray) {
            parseMcpServerArray(settingsMcp, ExternalAppSource.CHATBOX, acc)
        } else if (obj["mcpServers"] is JsonObject) {
            parseMcpConfigJson(obj.toString(), ExternalAppSource.CHATBOX, acc)
        }
    }

    private fun parseChatboxSessions(sessions: JsonArray, acc: ParseAccumulator) {
        var found = false
        for (elem in sessions) {
            val session = elem as? JsonObject ?: continue
            val rawMsgs = session["messages"] as? JsonArray ?: continue
            found = true
            val title = session.stringOrNull("name")?.takeIf { it.isNotBlank() }
                ?: session.stringOrNull("title")?.takeIf { it.isNotBlank() }
                ?: "Chatbox Chat"
            var firstTs: Long? = null
            var lastTs: Long? = null
            val messages = mutableListOf<ParsedExternalMessage>()
            for (msgElem in rawMsgs) {
                val msg = msgElem as? JsonObject ?: continue
                val role = msg.stringOrNull("role")?.lowercase(Locale.US) ?: continue
                if (role != "user" && role != "assistant") continue
                val content = msg.stringOrNull("content")?.trim().takeIf { !it.isNullOrEmpty() }
                    ?: (msg["contentParts"] as? JsonArray)?.mapNotNull { part ->
                        (part as? JsonObject)?.stringOrNull("text")
                    }?.joinToString("\n")?.trim().orEmpty()
                if (content.isEmpty()) continue
                val ts = msg.longOrNull("timestamp")
                if (ts != null) {
                    if (firstTs == null || ts < firstTs) firstTs = ts
                    if (lastTs == null || ts > lastTs) lastTs = ts
                }
                messages.add(
                    ParsedExternalMessage(
                        role = role,
                        text = content,
                        createdAtIso = ts?.let { epochMillisOrSecondsToIso(it) },
                    ),
                )
            }
            if (messages.isNotEmpty()) {
                val createdIso = firstTs?.let { epochMillisOrSecondsToIso(it) } ?: ConversationStore.nowIso()
                val updatedIso = lastTs?.let { epochMillisOrSecondsToIso(it) } ?: createdIso
                acc.conversations.add(
                    ParsedExternalConversation(
                        externalId = session.stringOrNull("id"),
                        title = title,
                        createdAtIso = createdIso,
                        updatedAtIso = updatedIso,
                        messages = messages,
                        source = ExternalAppSource.CHATBOX,
                    ),
                )
            }
        }
        if (found) {
            acc.detectedSources.add(ExternalAppSource.CHATBOX)
        }
    }

    // ── Cherry Studio parser ────────────────────────────────────────────────

    private fun looksLikeCherryStudioRoot(obj: JsonObject): Boolean {
        val indexedDb = obj["indexedDB"] as? JsonObject
        val localStorage = obj["localStorage"] as? JsonObject
        val hasIndexedDbMarkers = indexedDb != null &&
            (indexedDb.containsKey("topics") || indexedDb.containsKey("message_blocks"))
        val hasLocalStorageMarkers = localStorage != null && localStorage.containsKey("persist:cherry-studio")
        return hasIndexedDbMarkers || hasLocalStorageMarkers
    }

    private fun parseCherryStudioRoot(obj: JsonObject, acc: ParseAccumulator) {
        acc.detectedSources.add(ExternalAppSource.CHERRY_STUDIO)

        // 1. Parse localStorage["persist:cherry-studio"] for topic names, assistants, and MCP servers
        val topicNamesById = mutableMapOf<String, String>()
        val localStorage = obj["localStorage"] as? JsonObject
        val persistRaw = localStorage?.get("persist:cherry-studio")
        val persistObj: JsonObject? = when (persistRaw) {
            is JsonObject -> persistRaw
            is JsonPrimitive -> persistRaw.contentOrNull?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
            else -> null
        }

        if (persistObj != null) {
            // Assistants (personas & topic titles)
            val assistantsSlice = decodeNestedJsonObject(persistObj["assistants"])
            val assistantsArr = assistantsSlice?.get("assistants") as? JsonArray
            assistantsArr?.forEach { aElem ->
                val assistant = aElem as? JsonObject ?: return@forEach
                val aName = assistant.stringOrNull("name")?.trim().orEmpty()
                val prompt = assistant.stringOrNull("prompt")?.trim().orEmpty()
                if (aName.isNotEmpty() && prompt.isNotEmpty()) {
                    val slug = SkillFrontmatterParser.toSlug(aName)
                    addWorkspaceFile(
                        relativePath = "notes/cherry-persona-$slug.md",
                        displayName = "$aName.md",
                        content = "# $aName\n\n$prompt",
                        isCore = false,
                        source = ExternalAppSource.CHERRY_STUDIO,
                        acc = acc,
                    )
                }
                (assistant["topics"] as? JsonArray)?.forEach { tElem ->
                    val tObj = tElem as? JsonObject ?: return@forEach
                    val tid = tObj.stringOrNull("id")
                    val tName = tObj.stringOrNull("name")
                    if (!tid.isNullOrBlank() && !tName.isNullOrBlank()) {
                        topicNamesById[tid] = tName
                    }
                }
            }

            // MCP servers
            val mcpSlice = decodeNestedJsonObject(persistObj["mcp"])
            val serversArr = mcpSlice?.get("servers") as? JsonArray
            if (serversArr != null) {
                parseMcpServerArray(serversArr, ExternalAppSource.CHERRY_STUDIO, acc)
            }
        }

        // 2. Parse indexedDB.message_blocks + indexedDB.topics
        val indexedDb = obj["indexedDB"] as? JsonObject ?: return
        val blocksById = mutableMapOf<String, String>()
        (indexedDb["message_blocks"] as? JsonArray)?.forEach { bElem ->
            val block = bElem as? JsonObject ?: return@forEach
            val id = block.stringOrNull("id") ?: return@forEach
            val content = block.stringOrNull("content")?.trim().orEmpty()
            if (content.isNotEmpty()) {
                blocksById[id] = content
            }
        }

        val topics = indexedDb["topics"] as? JsonArray ?: return
        for (tElem in topics) {
            val topic = tElem as? JsonObject ?: continue
            val topicId = topic.stringOrNull("id")
            val rawMsgs = topic["messages"] as? JsonArray ?: continue
            val title = topic.stringOrNull("name")?.takeIf { it.isNotBlank() }
                ?: topicId?.let { topicNamesById[it] }
                ?: "Cherry Studio Chat"

            val messages = mutableListOf<ParsedExternalMessage>()
            var createdIso: String? = null
            var updatedIso: String? = null

            for (mElem in rawMsgs) {
                val msg = mElem as? JsonObject ?: continue
                val role = msg.stringOrNull("role")?.lowercase(Locale.US) ?: continue
                if (role != "user" && role != "assistant") continue
                val inlineContent = msg.stringOrNull("content")?.trim().orEmpty()
                val text = if (inlineContent.isNotEmpty()) {
                    inlineContent
                } else {
                    (msg["blocks"] as? JsonArray)?.mapNotNull { bRef ->
                        when (bRef) {
                            is JsonPrimitive -> bRef.contentOrNull?.let { blocksById[it] }
                            is JsonObject -> bRef.stringOrNull("content") ?: bRef.stringOrNull("id")?.let { blocksById[it] }
                            else -> null
                        }
                    }?.joinToString("\n")?.trim().orEmpty()
                }
                if (text.isEmpty()) continue
                val tsIso = normalizeIsoTimestamp(msg.stringOrNull("createdAt"))
                    ?: msg.longOrNull("createdAt")?.let { epochMillisOrSecondsToIso(it) }
                if (createdIso == null && tsIso != null) createdIso = tsIso
                if (tsIso != null) updatedIso = tsIso
                messages.add(ParsedExternalMessage(role = role, text = text, createdAtIso = tsIso))
            }

            if (messages.isNotEmpty()) {
                val fallbackNow = ConversationStore.nowIso()
                acc.conversations.add(
                    ParsedExternalConversation(
                        externalId = topicId,
                        title = title,
                        createdAtIso = createdIso ?: fallbackNow,
                        updatedAtIso = updatedIso ?: createdIso ?: fallbackNow,
                        messages = messages,
                        source = ExternalAppSource.CHERRY_STUDIO,
                    ),
                )
            }
        }
    }

    // ── JSONL transcript parser (OpenClaw / Claude Code sessions) ───────────

    private fun parseJsonlTranscript(
        path: String,
        text: String,
        source: ExternalAppSource,
        acc: ParseAccumulator,
    ) {
        val messages = mutableListOf<ParsedExternalMessage>()
        var createdIso: String? = null
        var updatedIso: String? = null
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: continue
            val role = (obj.stringOrNull("role")
                ?: obj.stringOrNull("type")
                ?: (obj["message"] as? JsonObject)?.stringOrNull("role"))
                ?.lowercase(Locale.US)
                ?: continue
            val normalizedRole = when (role) {
                "user", "human" -> "user"
                "assistant" -> "assistant"
                else -> continue
            }
            val msgObj = obj["message"] as? JsonObject ?: obj
            val contentText = extractFlexibleContent(msgObj["content"])
                ?: msgObj.stringOrNull("text")?.trim().orEmpty()
            if (contentText.isEmpty()) continue
            val ts = normalizeIsoTimestamp(obj.stringOrNull("timestamp") ?: obj.stringOrNull("created_at"))
            if (createdIso == null && ts != null) createdIso = ts
            if (ts != null) updatedIso = ts
            messages.add(ParsedExternalMessage(role = normalizedRole, text = contentText, createdAtIso = ts))
        }
        if (messages.isNotEmpty()) {
            val title = messages.firstOrNull { it.role == "user" }?.text?.lineSequence()?.firstOrNull()?.trim()?.take(60)
                ?: path.substringAfterLast('/').removeSuffix(".jsonl")
            val now = ConversationStore.nowIso()
            acc.conversations.add(
                ParsedExternalConversation(
                    externalId = path,
                    title = title.ifBlank { "${source.displayName} Session" },
                    createdAtIso = createdIso ?: now,
                    updatedAtIso = updatedIso ?: createdIso ?: now,
                    messages = messages,
                    source = source,
                ),
            )
            acc.detectedSources.add(source)
        }
    }

    // ── MCP JSON routing through McpJsonImporter ────────────────────────────

    private fun parseMcpConfigJson(
        rawJson: String,
        source: ExternalAppSource,
        acc: ParseAccumulator,
    ): Boolean {
        val result = McpJsonImporter.parse(rawJson)
        acc.skippedNotices.addAll(result.skippedReasons)
        if (result.servers.isNotEmpty() || result.skippedReasons.isNotEmpty()) {
            for (server in result.servers) {
                acc.mcpServers[server.name.lowercase(Locale.US)] = server
            }
            acc.detectedSources.add(source)
            return true
        }
        return false
    }

    private fun parseMcpServerArray(
        serversArray: JsonArray,
        source: ExternalAppSource,
        acc: ParseAccumulator,
    ) {
        val mcpMap = buildJsonObject {
            put(
                "mcpServers",
                buildJsonObject {
                    for (elem in serversArray) {
                        val obj = elem as? JsonObject ?: continue
                        val name = obj.stringOrNull("name")?.trim()?.ifEmpty { null } ?: continue
                        val normalizedEntry = buildJsonObject {
                            obj.stringOrNull("command")?.let { put("command", it) }
                            (obj["args"] as? JsonArray)?.let { put("args", it) }
                            (obj["env"] as? JsonObject)?.let { put("env", it) }
                            (obj.stringOrNull("baseUrl") ?: obj.stringOrNull("url") ?: obj.stringOrNull("serverUrl"))
                                ?.let { put("url", it) }
                            obj.stringOrNull("type")?.let { put("type", it) }
                            (obj["headers"] as? JsonObject)?.let { put("headers", it) }
                        }
                        put(name, normalizedEntry)
                    }
                },
            )
        }
        parseMcpConfigJson(mcpMap.toString(), source, acc)
    }

    // ── Workspace, Skill, & Conflict Helpers ────────────────────────────────

    private fun addWorkspaceFile(
        relativePath: String,
        displayName: String,
        content: String,
        isCore: Boolean,
        source: ExternalAppSource,
        acc: ParseAccumulator,
    ) {
        acc.workspaceFiles[relativePath] = ParsedWorkspaceFile(
            relativePath = relativePath,
            displayName = displayName,
            content = content,
            isCore = isCore,
            source = source,
        )
    }

    private fun addParsedSkill(
        fallbackName: String,
        rawMarkdown: String,
        source: ExternalAppSource,
        acc: ParseAccumulator,
    ) {
        val meta = SkillFrontmatterParser.parseLenient(rawMarkdown, fallbackName)
        val slug = SkillFrontmatterParser.toSlug(meta.name.ifBlank { fallbackName })
        val normalizedMarkdown = runCatching {
            SkillFrontmatterParser.parseStrict(rawMarkdown)
            rawMarkdown
        }.getOrElse {
            SkillFrontmatterParser.buildTemplate(
                name = meta.name.ifBlank { fallbackName },
                description = meta.description.ifBlank { "Imported from ${source.displayName}" },
                instructions = SkillFrontmatterParser.stripFrontmatter(rawMarkdown),
            )
        }
        acc.skills[slug] = ParsedExternalSkill(
            slug = slug,
            name = meta.name.ifBlank { fallbackName },
            description = meta.description,
            markdown = normalizedMarkdown,
            source = source,
        )
    }

    private fun hasExistingWorkspaceConflict(relativePath: String, incomingContent: String): Boolean {
        val file = File(workspaceManager.workspaceDir, relativePath)
        if (!file.isFile) return false
        val existing = runCatching { file.readText(Charsets.UTF_8).trim() }.getOrNull().orEmpty()
        if (existing.isEmpty()) return false
        if (existing == incomingContent.trim()) return false
        return when (relativePath) {
            "SOUL.md", "USER.md", "MEMORY.md" -> workspaceManager.hasModifiedCoreFile(relativePath)
            else -> true
        }
    }

    private fun resolveUniqueNotePath(basePath: String): String {
        val normalized = if (basePath.startsWith("notes/") || basePath.startsWith("daily/")) {
            basePath
        } else {
            "notes/${sanitizeNoteFilename(basePath)}"
        }
        if (!File(workspaceManager.workspaceDir, normalized).exists()) return normalized
        val stem = normalized.removeSuffix(".md")
        var idx = 2
        while (File(workspaceManager.workspaceDir, "${stem}-$idx.md").exists()) idx++
        return "${stem}-$idx.md"
    }

    private fun sanitizeNoteFilename(name: String): String {
        val base = name.substringAfterLast('/').removeSuffix(".md")
        val clean = base.lowercase(Locale.US).replace(Regex("[^a-z0-9._-]+"), "-").trim('-').ifEmpty { "imported" }
        return "$clean.md"
    }

    private fun sanitizeWorkspaceRelativeMd(path: String): String? {
        val segments = path.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
        if (segments.size < 2) return null
        val dir = segments.first().lowercase(Locale.US)
        if (dir != "notes" && dir != "daily") return null
        val file = sanitizeNoteFilename(segments.last())
        return "$dir/$file"
    }

    private fun stripCommonRootPrefix(entries: Map<String, ByteArray>): Map<String, ByteArray> {
        if (entries.isEmpty()) return entries
        val firstSegments = entries.keys.map { it.substringBefore('/', "") }.toSet()
        if (firstSegments.size == 1 && firstSegments.first().isNotEmpty()) {
            val prefix = "${firstSegments.first()}/"
            if (entries.keys.all { it.startsWith(prefix) }) {
                val rootSegmentLower = firstSegments.first().lowercase(Locale.US)
                // Do not strip known structural top-level directories
                if (rootSegmentLower !in STRUCTURAL_TOP_DIRS) {
                    return entries.mapKeys { (k, _) -> k.removePrefix(prefix) }
                }
            }
        }
        return entries
    }

    private fun existingConversationFingerprint(record: ConversationRecord): String =
        "${record.title.trim().lowercase(Locale.US)}|${record.createdAt.take(19)}"

    private fun importedConversationFingerprint(convo: ParsedExternalConversation): String =
        "${convo.title.trim().lowercase(Locale.US)}|${convo.createdAtIso.take(19)}"

    private fun decodeUtf8Text(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        // Quick binary check (NUL byte in first 512 bytes)
        val checkLen = minOf(bytes.size, 512)
        for (i in 0 until checkLen) {
            if (bytes[i] == 0.toByte()) return null
        }
        return bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
    }

    private fun decodeNestedJsonObject(element: JsonElement?): JsonObject? = when (element) {
        is JsonObject -> element
        is JsonPrimitive -> element.contentOrNull?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
        else -> null
    }

    private fun extractFlexibleContent(element: JsonElement?): String? = when (element) {
        is JsonPrimitive -> element.contentOrNull?.trim()
        is JsonArray -> element.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull
                is JsonObject -> item.stringOrNull("text")
                else -> null
            }
        }.joinToString("\n").trim()
        else -> null
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.doubleOrNull(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun epochSecondsToIso(seconds: Double?): String? {
        if (seconds == null || seconds <= 0.0 || !seconds.isFinite()) return null
        val millis = (seconds * 1000.0).toLong()
        return runCatching { Instant.ofEpochMilli(millis).toString() }.getOrNull()
    }

    private fun epochMillisOrSecondsToIso(value: Long): String? {
        if (value <= 0L) return null
        val millis = if (value < 10_000_000_000L) value * 1000L else value
        return runCatching { Instant.ofEpochMilli(millis).toString() }.getOrNull()
    }

    private fun normalizeIsoTimestamp(raw: String?): String? {
        val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Instant.parse(clean).toString() }.getOrElse { clean }
    }

    companion object {
        private val CORE_MEMORY_FILENAMES_LOWER = setOf("soul.md", "user.md", "memory.md")
        private val STRUCTURAL_TOP_DIRS = setOf("skills", "notes", "daily", ".claude", "sessions", "personas")
        private val IGNORED_AUX_JSON_NAMES = setOf(
            "user.json",
            "users.json",
            "model_comparisons.json",
            "message_feedback.json",
            "shared_conversations.json",
            "export_metadata.json",
        )
        const val UNSUPPORTED_FORMAT_MESSAGE =
            "Unsupported or malformed file. Supported formats: Chatbox, Cherry Studio, ChatGPT, Claude, OpenClaw, Claude Code, and Agynt backups (.zip or .json)."
    }
}
