package us.snakepit.agynt.backup

import us.snakepit.agynt.mcp.ParsedMcpServer

enum class ExternalAppSource(val displayName: String) {
    CHATBOX("Chatbox"),
    CHERRY_STUDIO("Cherry Studio"),
    CHATGPT("ChatGPT"),
    CLAUDE("Claude"),
    OPENCLAW("OpenClaw"),
    CLAUDE_CODE("Claude Code"),
    AGYNT_ENCRYPTED("Agynt Encrypted Backup"),
    AGYNT_WORKSPACE_ZIP("Agynt Workspace Backup"),
    AGYNT_MEMORY_ZIP("Agynt Memory Archive"),
}

enum class ImportCategory {
    CONVERSATIONS,
    PERSONAS_AND_MEMORY,
    SKILLS,
    MCP_SERVERS,
}

enum class ImportConflictPolicy(val label: String) {
    SKIP_DUPLICATES("Skip duplicates"),
    IMPORT_AS_COPIES("Import as copies"),
}

data class ParsedExternalMessage(
    val role: String, // "user" | "assistant" | "system"
    val text: String,
    val createdAtIso: String? = null,
)

data class ParsedExternalConversation(
    val externalId: String?,
    val title: String,
    val createdAtIso: String,
    val updatedAtIso: String,
    val messages: List<ParsedExternalMessage>,
    val source: ExternalAppSource,
    val isDuplicate: Boolean = false,
)

data class ParsedWorkspaceFile(
    val relativePath: String,
    val displayName: String,
    val content: String,
    val isCore: Boolean,
    val conflictsWithExisting: Boolean = false,
    val source: ExternalAppSource,
)

data class ParsedExternalSkill(
    val slug: String,
    val name: String,
    val description: String,
    val markdown: String,
    val conflictsWithExisting: Boolean = false,
    val source: ExternalAppSource,
)

data class ExternalImportPlan(
    val fileName: String,
    val fileSizeBytes: Long,
    val detectedSources: List<ExternalAppSource>,
    val conversations: List<ParsedExternalConversation> = emptyList(),
    val workspaceFiles: List<ParsedWorkspaceFile> = emptyList(),
    val skills: List<ParsedExternalSkill> = emptyList(),
    val mcpServers: List<ParsedMcpServer> = emptyList(),
    val duplicateMcpServerNames: Set<String> = emptySet(),
    val skippedNotices: List<String> = emptyList(),
    val unsupportedEntries: List<String> = emptyList(),
    val requiresNativeEncryptedRestore: Boolean = false,
    val requiresNativeWorkspaceRestore: Boolean = false,
) {
    val totalMessageCount: Int
        get() = conversations.sumOf { it.messages.size }

    val duplicateConversationCount: Int
        get() = conversations.count { it.isDuplicate }

    val conflictingCoreFiles: List<String>
        get() = workspaceFiles.filter { it.isCore && it.conflictsWithExisting }.map { it.relativePath }

    val mcpSecretCount: Int
        get() = mcpServers.sumOf { it.secretCount }

    val sourceBadgeLabel: String
        get() {
            val distinct = detectedSources.distinct()
            return when {
                distinct.isEmpty() -> "Unknown Format"
                distinct.size == 1 -> {
                    val only = distinct.first()
                    when (only) {
                        ExternalAppSource.OPENCLAW,
                        ExternalAppSource.CLAUDE_CODE,
                        -> "${only.displayName} Bundle"
                        ExternalAppSource.AGYNT_ENCRYPTED,
                        ExternalAppSource.AGYNT_WORKSPACE_ZIP,
                        ExternalAppSource.AGYNT_MEMORY_ZIP,
                        -> only.displayName
                        else -> "${only.displayName} Export"
                    }
                }
                else -> "${distinct.joinToString(" & ") { it.displayName }} Bundle"
            }
        }

    val availableCategories: Set<ImportCategory>
        get() = buildSet {
            if (conversations.isNotEmpty()) add(ImportCategory.CONVERSATIONS)
            if (workspaceFiles.isNotEmpty()) add(ImportCategory.PERSONAS_AND_MEMORY)
            if (skills.isNotEmpty()) add(ImportCategory.SKILLS)
            if (mcpServers.isNotEmpty()) add(ImportCategory.MCP_SERVERS)
        }

    fun defaultSelection(): ExternalImportSelection = ExternalImportSelection(
        importConversations = conversations.isNotEmpty(),
        importPersonasAndMemory = workspaceFiles.isNotEmpty(),
        importSkills = skills.isNotEmpty(),
        importMcpServers = mcpServers.isNotEmpty(),
        conflictPolicy = ImportConflictPolicy.SKIP_DUPLICATES,
    )
}

data class ExternalImportSelection(
    val importConversations: Boolean = true,
    val importPersonasAndMemory: Boolean = true,
    val importSkills: Boolean = true,
    val importMcpServers: Boolean = true,
    val conflictPolicy: ImportConflictPolicy = ImportConflictPolicy.SKIP_DUPLICATES,
) {
    fun isCategoryEnabled(category: ImportCategory): Boolean = when (category) {
        ImportCategory.CONVERSATIONS -> importConversations
        ImportCategory.PERSONAS_AND_MEMORY -> importPersonasAndMemory
        ImportCategory.SKILLS -> importSkills
        ImportCategory.MCP_SERVERS -> importMcpServers
    }

    fun selectedCount(available: Set<ImportCategory>): Int =
        available.count { isCategoryEnabled(it) }
}

data class ExternalImportResult(
    val detectedSourceLabel: String,
    val importedConversations: Int = 0,
    val importedMessages: Int = 0,
    val skippedDuplicateConversations: Int = 0,
    val importedWorkspaceFiles: Int = 0,
    val mergedCoreFiles: List<String> = emptyList(),
    val importedSoul: Boolean = false,
    val importedSkills: Int = 0,
    val importedMcpServers: Int = 0,
    val storedMcpSecretsCount: Int = 0,
    val skippedItems: List<String> = emptyList(),
    val unsupportedEntries: List<String> = emptyList(),
    val snapshot: SnapshotMetadata? = null,
) {
    val totalImportedCount: Int
        get() = importedConversations + importedWorkspaceFiles + importedSkills + importedMcpServers
}

class ExternalImportValidationException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)
