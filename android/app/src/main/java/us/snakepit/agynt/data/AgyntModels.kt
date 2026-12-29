package us.snakepit.agynt.data

data class ConversationRecord(
    val conversationId: String,
    val mode: String = MODE_ASSISTANT_LOCAL,
    val hostId: String? = null,
    val projectId: String? = null,
    val acpSessionId: String? = null,
    val workspacePath: String,
    val title: String,
    val preview: String = "",
    val status: String = "idle",
    val modelId: String? = null,
    val thoughtLevel: String? = null,
    val agentId: String? = null,
    val parentConversationId: String? = null,
    val isPinned: Boolean = false,
    val updatedAt: String,
    val createdAt: String,
) {
    companion object {
        const val MODE_ASSISTANT_LOCAL = "assistant_local"
        const val MODE_PROJECT_SSH = "project_ssh"
        const val MODE_PROJECT_CLOUD = "project_cloud"
    }
}

data class MessageRecord(
    val id: Long = 0L,
    val conversationId: String,
    val seq: Int,
    val role: String,
    val contentMarkdown: String,
    val metadataJson: String = "{}",
    val createdAt: String,
)

enum class ChatModeFilter(val label: String) {
    ALL("All"),
    ASSISTANT("Assistant"),
    PROJECTS("Projects"),
    ;

    fun matchesMode(mode: String): Boolean = when (this) {
        ALL -> true
        ASSISTANT -> mode == ConversationRecord.MODE_ASSISTANT_LOCAL
        PROJECTS -> mode == ConversationRecord.MODE_PROJECT_SSH || mode == ConversationRecord.MODE_PROJECT_CLOUD
    }

    fun allowedModes(): Set<String>? = when (this) {
        ALL -> null
        ASSISTANT -> setOf(ConversationRecord.MODE_ASSISTANT_LOCAL)
        PROJECTS -> setOf(ConversationRecord.MODE_PROJECT_SSH, ConversationRecord.MODE_PROJECT_CLOUD)
    }
}

data class ConversationSearchHit(
    val conversation: ConversationRecord,
    val matchCount: Int,
    val matchedMessageSeq: Int?,
    val snippet: String,
    val matchedTerms: List<String>,
)

