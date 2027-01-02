package us.snakepit.agynt.acp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import us.snakepit.agynt.ssh.RemoteAttachMode

@Serializable
data class ComposerAttachment(
    val id: String,
    val displayName: String,
    val storedName: String,
    val guestPath: String,
    val localPath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val isImage: Boolean,
)

sealed interface ExecutionTarget {
    data class LocalAssistant(val workspacePath: String) : ExecutionTarget
    data class RemoteSsh(
        val hostId: String,
        val workspacePath: String,
        val attachMode: RemoteAttachMode = RemoteAttachMode.ACP_DIRECT,
    ) : ExecutionTarget
    data class CloudRemoteAgent(val projectName: String?) : ExecutionTarget
}

sealed interface TransportState {
    data object Disconnected : TransportState
    data object Connecting : TransportState
    data object Connected : TransportState
    data object Closing : TransportState
    data class Error(val message: String) : TransportState
}

data class ConfigChoice(
    val value: String,
    val name: String,
)

data class ConfigOption(
    val id: String,
    val name: String,
    val category: String,
    val currentValue: String,
    val options: List<ConfigChoice>,
)

data class AvailableCommand(
    val name: String,
    val description: String,
)

data class PermissionOption(
    val optionId: String,
    val name: String,
    val kind: String,
)

data class PendingPermission(
    val requestId: String,
    val toolCallId: String?,
    val title: String,
    val kind: String,
    val summary: String,
    val rawInputJson: String?,
    val options: List<PermissionOption>,
    val isDestructive: Boolean = false,
    val canGrantLease: Boolean = false,
    val approvalStreakCount: Int = 0,
    val suggestedLeaseLabel: String? = null,
    val projectScopeLabel: String? = null,
    val canonicalToolName: String = "acp_tool",
    val canonicalMatcherJson: String? = null,
    val trustScope: String? = null,
    val scopeKind: String = "project",
    val scopeRef: String = "",
)

data class QuestionField(
    val key: String,
    val title: String,
    val isArray: Boolean,
    val choices: List<Pair<String, String>>,
    val required: Boolean,
)

data class PendingQuestion(
    val requestId: String,
    val message: String,
    val fields: List<QuestionField>,
    val requestedSchema: JsonObject,
)

data class TokenUsage(
    val used: Long = 0L,
    val size: Long = 0L,
)

data class AssistantVersionMeta(
    val groupId: String,
    val versionIndex: Int,
    val versionCount: Int,
)

sealed interface TimelineItem {
    val id: String

    data class UserMessage(
        override val id: String,
        val text: String,
        val attachments: List<ComposerAttachment> = emptyList(),
    ) : TimelineItem

    data class AssistantMessage(
        override val id: String,
        val text: String,
        val synthesizedFromHostsCount: Int? = null,
        val synthesisBatchId: String? = null,
        val versionGroupId: String? = null,
        val versionIndex: Int = 1,
        val versionCount: Int = 1,
    ) : TimelineItem

    data class ThoughtBlock(
        override val id: String,
        val text: String,
    ) : TimelineItem

    data class ToolCallBlock(
        override val id: String,
        val toolCallId: String,
        val title: String,
        val kind: String,
        val status: String,
        val detail: String = "",
    ) : TimelineItem

    data class SystemNotice(
        override val id: String,
        val message: String,
        val isError: Boolean = false,
        val recoveryAction: String? = null,
        val failedPrompt: String? = null,
        val technicalDetail: String? = null,
    ) : TimelineItem

    data class HandoffCard(
        override val id: String,
        val targetConversationId: String,
        val hostLabel: String,
        val workspacePath: String,
        val promptPreview: String,
        val status: String = "started",
        val targetType: String = TARGET_REMOTE_SSH,
        val outcomeSummary: String? = null,
        val errorMessage: String? = null,
        val changedFilesCount: Int = 0,
        val pendingApprovalId: String? = null,
        val pendingApprovalTitle: String? = null,
        val batchId: String? = null,
    ) : TimelineItem {
        companion object {
            const val TARGET_REMOTE_SSH = "remote_ssh"
            const val TARGET_CLOUD_REMOTE_AGENT = "cloud_remote_agent"
        }
    }
}

enum class PermissionDecision {
    ALLOW_ONCE,
    ALLOW_ALWAYS,
    DENY,
}

data class SessionUiState(
    val sessionId: String? = null,
    val target: ExecutionTarget? = null,
    val transportState: TransportState = TransportState.Disconnected,
    val status: String = "idle", // idle | connecting | streaming | awaiting_approval | error
    val title: String = "New Chat",
    val agyServerVersion: String? = null,
    val items: List<TimelineItem> = emptyList(),
    val configOptions: List<ConfigOption> = emptyList(),
    val availableCommands: List<AvailableCommand> = emptyList(),
    val usage: TokenUsage = TokenUsage(),
    val pendingPermission: PendingPermission? = null,
    val pendingQuestion: PendingQuestion? = null,
    val errorMessage: String? = null,
    val stderrTail: List<String> = emptyList(),
)
