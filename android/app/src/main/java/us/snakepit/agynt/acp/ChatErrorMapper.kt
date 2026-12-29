package us.snakepit.agynt.acp

import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.runtime.SecretRedactor

enum class ChatRecoveryCategory {
    SSH_DISCONNECTED,
    SSH_CONFIG,
    SEND_FAILED,
    LOCAL_RUNTIME,
    CLOUD_ERROR,
    GENERAL,
}

enum class ChatRecoveryAction {
    RECONNECT,
    RETRY_SEND,
    SWITCH_TO_BACKGROUND,
    OPEN_PROJECTS,
    OPEN_MIND,
    DISMISS,
}

data class ChatRecoveryState(
    val category: ChatRecoveryCategory,
    val title: String,
    val summary: String,
    val technicalDetail: String? = null,
    val primaryAction: ChatRecoveryAction,
    val primaryLabel: String,
    val secondaryAction: ChatRecoveryAction? = null,
    val secondaryLabel: String? = null,
    val tertiaryAction: ChatRecoveryAction? = null,
    val tertiaryLabel: String? = null,
)

data class MappedNoticeError(
    val summary: String,
    val technicalDetail: String?,
    val recoveryAction: String?, // "reconnect" | "resend" | null
)

/**
 * Translates raw JSch exceptions, SSH exit codes, ACP RPC errors, and IO failures
 * into plain-language guidance while keeping redacted technical diagnostics behind
 * an optional Details toggle.
 */
object ChatErrorMapper {

    fun mapRecoveryError(
        throwable: Throwable? = null,
        rawMessage: String? = null,
        mode: String = ConversationRecord.MODE_ASSISTANT_LOCAL,
        hasDraft: Boolean = false,
        canSwitchToBackground: Boolean = false,
    ): ChatRecoveryState {
        val raw = extractRedactedDetail(throwable, rawMessage)
        val lower = raw.orEmpty().lowercase()
        val isSsh = mode == ConversationRecord.MODE_PROJECT_SSH
        val isCloud = mode == ConversationRecord.MODE_PROJECT_CLOUD

        if (isSsh) {
            return mapSshError(
                lower = lower,
                raw = raw,
                hasDraft = hasDraft,
                canSwitchToBackground = canSwitchToBackground,
            )
        }

        if (isCloud) {
            val summary = when {
                isTimeout(lower) -> "The cloud agent timed out before responding. Your draft is safe below."
                isNetworkUnreachable(lower) -> "Couldn't reach the cloud agent. Check your internet connection and try again."
                isAuthError(lower) -> "Cloud agent authentication failed. Check your sign-in status in Mind."
                else -> "Couldn't reach the cloud agent. Your draft is safe below."
            }
            val primaryAction = if (isAuthError(lower)) ChatRecoveryAction.OPEN_MIND else ChatRecoveryAction.RETRY_SEND
            val primaryLabel = if (isAuthError(lower)) "Open Mind" else "Retry Send"
            return ChatRecoveryState(
                category = ChatRecoveryCategory.CLOUD_ERROR,
                title = "Cloud agent unavailable",
                summary = summary,
                technicalDetail = raw,
                primaryAction = primaryAction,
                primaryLabel = primaryLabel,
                secondaryAction = if (primaryAction == ChatRecoveryAction.OPEN_MIND && hasDraft) {
                    ChatRecoveryAction.RETRY_SEND
                } else null,
                secondaryLabel = if (primaryAction == ChatRecoveryAction.OPEN_MIND && hasDraft) {
                    "Retry Send"
                } else null,
            )
        }

        // Local assistant runtime
        val isSignInIssue = isAuthError(lower) || lower.contains("not signed in") || lower.contains("login")
        val title = if (isSignInIssue) "Sign-in required" else "Couldn't start local runtime"
        val summary = when {
            isSignInIssue -> "Your local assistant session needs you to sign in again. Open Mind to check your account."
            isTimeout(lower) -> "The local assistant took too long to wake up. Your draft is safe below."
            else -> "Couldn't wake the on-device assistant right now. Your draft is safe below."
        }
        return ChatRecoveryState(
            category = ChatRecoveryCategory.LOCAL_RUNTIME,
            title = title,
            summary = summary,
            technicalDetail = raw,
            primaryAction = if (isSignInIssue) ChatRecoveryAction.OPEN_MIND else ChatRecoveryAction.RETRY_SEND,
            primaryLabel = if (isSignInIssue) "Open Mind" else "Retry Send",
            secondaryAction = if (isSignInIssue && hasDraft) ChatRecoveryAction.RETRY_SEND else null,
            secondaryLabel = if (isSignInIssue && hasDraft) "Retry Send" else null,
        )
    }

    fun forSshReconnectExhausted(
        lastError: Throwable? = null,
        rawMessage: String? = null,
        hasDraft: Boolean = false,
        canSwitchToBackground: Boolean = false,
    ): ChatRecoveryState {
        val raw = extractRedactedDetail(lastError, rawMessage)
        val summary = if (hasDraft) {
            "Auto-reconnect stopped after 3 tries. Your draft is safe below."
        } else {
            "Auto-reconnect stopped after 3 tries. Tap Reconnect when your network is steady."
        }
        val secondaryAction = when {
            hasDraft -> ChatRecoveryAction.RETRY_SEND
            canSwitchToBackground -> ChatRecoveryAction.SWITCH_TO_BACKGROUND
            else -> null
        }
        val secondaryLabel = when (secondaryAction) {
            ChatRecoveryAction.RETRY_SEND -> "Retry Send"
            ChatRecoveryAction.SWITCH_TO_BACKGROUND -> "Switch to Background"
            else -> null
        }
        val tertiaryAction = if (hasDraft && canSwitchToBackground) {
            ChatRecoveryAction.SWITCH_TO_BACKGROUND
        } else null
        val tertiaryLabel = if (tertiaryAction != null) "Switch to Background" else null

        return ChatRecoveryState(
            category = ChatRecoveryCategory.SSH_DISCONNECTED,
            title = "SSH connection lost",
            summary = summary,
            technicalDetail = raw,
            primaryAction = ChatRecoveryAction.RECONNECT,
            primaryLabel = "Reconnect",
            secondaryAction = secondaryAction,
            secondaryLabel = secondaryLabel,
            tertiaryAction = tertiaryAction,
            tertiaryLabel = tertiaryLabel,
        )
    }

    fun mapMidTurnError(
        throwable: Throwable,
        target: ExecutionTarget?,
    ): MappedNoticeError {
        val raw = extractRedactedDetail(throwable, null)
        val lower = raw.orEmpty().lowercase()
        val isSsh = target is ExecutionTarget.RemoteSsh
        val isDisconnect = isDisconnectLike(lower) || isTimeout(lower) || isNetworkUnreachable(lower)

        val summary = when {
            isDisconnect && isSsh -> "Connection lost mid-reply."
            isDisconnect -> "Connection interrupted mid-reply."
            isAuthError(lower) -> "Authentication failed before the reply finished."
            throwable is AcpRpcException -> "The assistant returned an error before finishing."
            else -> "Couldn't complete the reply."
        }

        val recoveryAction = when {
            isSsh && isDisconnect -> "reconnect"
            else -> "resend"
        }

        return MappedNoticeError(
            summary = summary,
            technicalDetail = raw,
            recoveryAction = recoveryAction,
        )
    }

    fun mapRemoteFilesError(throwable: Throwable? = null, rawMessage: String? = null): String {
        val raw = extractRedactedDetail(throwable, rawMessage)
        val lower = raw.orEmpty().lowercase()
        return when {
            isSshKeyOrHostMissing(lower) -> "Host or SSH key is unavailable. Check your host settings in Projects."
            isAuthError(lower) -> "SSH authentication failed while listing files. Check your key in Projects."
            isConnectionRefused(lower) -> "The remote host refused the SSH connection."
            isNetworkUnreachable(lower) -> "Couldn't reach the remote host. Check your network or Tailscale connection."
            isTimeout(lower) -> "Timed out while listing remote files."
            else -> "Couldn't load files from the remote host."
        }
    }

    fun mapConfigError(throwable: Throwable? = null, rawMessage: String? = null): String {
        val raw = extractRedactedDetail(throwable, rawMessage)
        val lower = raw.orEmpty().lowercase()
        return when {
            isDisconnectLike(lower) -> "Reconnect first before changing model settings."
            isTimeout(lower) -> "Timed out updating model settings. Try again."
            else -> "Couldn't update model setting. Try again."
        }
    }

    private fun mapSshError(
        lower: String,
        raw: String?,
        hasDraft: Boolean,
        canSwitchToBackground: Boolean,
    ): ChatRecoveryState {
        val draftSuffix = if (hasDraft) " Your draft is safe below." else ""

        if (lower.contains("host no longer exists")) {
            return ChatRecoveryState(
                category = ChatRecoveryCategory.SSH_CONFIG,
                title = "Remote host removed",
                summary = "This host is no longer saved in Projects.$draftSuffix",
                technicalDetail = raw,
                primaryAction = ChatRecoveryAction.OPEN_PROJECTS,
                primaryLabel = "Open Projects",
            )
        }

        if (isSshKeyOrHostMissing(lower) || isAuthError(lower)) {
            return ChatRecoveryState(
                category = ChatRecoveryCategory.SSH_CONFIG,
                title = "SSH authentication failed",
                summary = "Your SSH key wasn't accepted or is missing. Check the host settings in Projects.$draftSuffix",
                technicalDetail = raw,
                primaryAction = ChatRecoveryAction.OPEN_PROJECTS,
                primaryLabel = "Open Projects",
                secondaryAction = ChatRecoveryAction.RECONNECT,
                secondaryLabel = "Reconnect",
            )
        }

        if (lower.contains("exit 127") || lower.contains("command not found")) {
            return ChatRecoveryState(
                category = ChatRecoveryCategory.SSH_CONFIG,
                title = "agy CLI not found on host",
                summary = "Couldn't find 'agy' on the remote machine. Check the agy path in Projects.$draftSuffix",
                technicalDetail = raw,
                primaryAction = ChatRecoveryAction.OPEN_PROJECTS,
                primaryLabel = "Open Projects",
                secondaryAction = ChatRecoveryAction.RECONNECT,
                secondaryLabel = "Reconnect",
            )
        }

        val (title, summary) = when {
            isConnectionRefused(lower) ->
                "SSH connection refused" to "The remote host refused the SSH connection. Make sure SSH is running there.$draftSuffix"
            isNetworkUnreachable(lower) ->
                "Host unreachable" to "Couldn't reach the remote host. Check your network or Tailscale connection.$draftSuffix"
            isTimeout(lower) ->
                "SSH connection timed out" to "The remote host didn't respond in time.$draftSuffix"
            isDisconnectLike(lower) ->
                "SSH connection lost" to "The SSH session disconnected unexpectedly.$draftSuffix"
            else ->
                "SSH connection failed" to "Couldn't complete the SSH request.$draftSuffix"
        }

        val secondaryAction = when {
            hasDraft -> ChatRecoveryAction.RETRY_SEND
            canSwitchToBackground -> ChatRecoveryAction.SWITCH_TO_BACKGROUND
            else -> null
        }
        val secondaryLabel = when (secondaryAction) {
            ChatRecoveryAction.RETRY_SEND -> "Retry Send"
            ChatRecoveryAction.SWITCH_TO_BACKGROUND -> "Switch to Background"
            else -> null
        }
        val tertiaryAction = if (hasDraft && canSwitchToBackground) {
            ChatRecoveryAction.SWITCH_TO_BACKGROUND
        } else null
        val tertiaryLabel = if (tertiaryAction != null) "Switch to Background" else null

        return ChatRecoveryState(
            category = ChatRecoveryCategory.SSH_DISCONNECTED,
            title = title,
            summary = summary,
            technicalDetail = raw,
            primaryAction = ChatRecoveryAction.RECONNECT,
            primaryLabel = "Reconnect",
            secondaryAction = secondaryAction,
            secondaryLabel = secondaryLabel,
            tertiaryAction = tertiaryAction,
            tertiaryLabel = tertiaryLabel,
        )
    }

    private fun extractRedactedDetail(throwable: Throwable?, rawMessage: String?): String? {
        val candidate = rawMessage?.takeIf { it.isNotBlank() }
            ?: throwable?.message?.takeIf { it.isNotBlank() }
            ?: throwable?.cause?.message?.takeIf { it.isNotBlank() }
            ?: throwable?.let { it::class.java.simpleName }
            ?: return null
        return SecretRedactor.redact(candidate.trim()).takeIf { it.isNotBlank() }
    }

    private fun isSshKeyOrHostMissing(lower: String): Boolean =
        lower.contains("ssh key not found") ||
            lower.contains("key unavailable") ||
            lower.contains("host or ssh key")

    private val HTTP_401_REGEX = Regex("""\bhttp\s*401\b|\bstatus\s*401\b|\b401\s+unauthorized\b""")

    private fun isAuthError(lower: String): Boolean =
        lower.contains("auth fail") ||
            lower.contains("userauth") ||
            lower.contains("permission denied (publickey") ||
            lower.contains("authentication failed") ||
            lower.contains("unauthorized") ||
            HTTP_401_REGEX.containsMatchIn(lower)

    private fun isConnectionRefused(lower: String): Boolean =
        lower.contains("connection refused") || lower.contains("econnrefused")

    private fun isNetworkUnreachable(lower: String): Boolean =
        lower.contains("unknownhost") ||
            lower.contains("unknown host") ||
            lower.contains("no route to host") ||
            lower.contains("network is unreachable") ||
            lower.contains("enetunreach") ||
            lower.contains("ehostunreach") ||
            lower.contains("unable to resolve host")

    private fun isTimeout(lower: String): Boolean =
        lower.contains("timed out") ||
            lower.contains("timeout") ||
            lower.contains("sockettimeout")

    private fun isDisconnectLike(lower: String): Boolean =
        lower.contains("disconnected") ||
            lower.contains("not connected") ||
            lower.contains("pipe closed") ||
            lower.contains("broken pipe") ||
            lower.contains("connection reset") ||
            lower.contains("ssh stream error") ||
            lower.contains("eof") ||
            lower.contains("channel is not opened") ||
            lower.contains("session is down")
}
