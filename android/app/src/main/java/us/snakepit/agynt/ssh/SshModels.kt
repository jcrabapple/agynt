package us.snakepit.agynt.ssh

enum class RemoteAttachMode(val storageValue: String) {
    ACP_DIRECT("acp_direct"),
    SERVER_DETACHED("server_detached"),
    ;

    companion object {
        fun fromStorage(raw: String?): RemoteAttachMode =
            entries.firstOrNull { it.storageValue == raw } ?: ACP_DIRECT
    }
}

sealed interface SshAuthConfig {
    data class KeyAuth(
        val privateKeyPem: String,
        val passphrase: String? = null,
    ) : SshAuthConfig

    data object TailscaleSsh : SshAuthConfig
}

class HostKeyUnverifiedException(
    val fingerprintSha256: String,
    val keyType: String,
) : SecurityException("Unverified SSH host key ($keyType): $fingerprintSha256")

class HostKeyMismatchException(
    val expectedSha256: String,
    val actualSha256: String,
    val keyType: String,
) : SecurityException("SSH host key MISMATCH ($keyType): expected $expectedSha256, got $actualSha256")

enum class ProbeLegState {
    PENDING,
    RUNNING,
    PASSED,
    FAILED,
}

data class SshProbeProgress(
    val leg1: ProbeLegState = ProbeLegState.PENDING,
    val leg2: ProbeLegState = ProbeLegState.PENDING,
    val leg3: ProbeLegState = ProbeLegState.PENDING,
)

data class SshProbeResult(
    val leg1Ok: Boolean,
    val leg2Ok: Boolean = false,
    val leg3Ok: Boolean = false,
    val hostKeySha256: String? = null,
    val hostKeyType: String? = null,
    val detectedAgyBin: String? = null,
    val agyVersion: String? = null,
    val agySignedIn: Boolean = false,
    val acpServerVersion: String? = null,
    val errorLeg: Int? = null,
    val errorMessage: String? = null,
    val technicalDetails: String? = null,
) {
    val allOk: Boolean
        get() = leg1Ok && leg2Ok && leg3Ok
}

data class RemoteDirEntry(
    val name: String,
    val fullPath: String,
    val isDirectory: Boolean,
)

data class RemoteDirListing(
    val resolvedPath: String,
    val entries: List<RemoteDirEntry>,
) : List<RemoteDirEntry> by entries

data class SshExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
)

object SshShellEscaper {
    fun quote(value: String): String {
        require('\u0000' !in value) { "Shell argument must not contain NUL byte" }
        return "'" + value.replace("'", "'\"'\"'") + "'"
    }

    /**
     * Quotes a workspace path while preserving leading `~` or `~/` expansion on the remote host.
     */
    fun quoteRemotePath(path: String): String {
        val trimmed = path.trim().ifEmpty { "~" }
        return when {
            trimmed == "~" -> "\"\$HOME\""
            trimmed.startsWith("~/") -> "\"\$HOME/\"${quote(trimmed.removePrefix("~/"))}"
            else -> quote(trimmed)
        }
    }

    /**
     * Validates a workspace-relative file path for git actions, rejecting absolute paths,
     * relative parent traversals (`..`), NUL bytes, and control newlines.
     */
    fun validateRelativeRepoPath(path: String): String {
        val trimmed = path.trim()
        require(trimmed.isNotEmpty()) { "File path must not be blank" }
        require('\u0000' !in trimmed && '\n' !in trimmed && '\r' !in trimmed) {
            "File path contains illegal control characters"
        }
        require(!trimmed.startsWith("/") && !trimmed.startsWith("\\") && !trimmed.startsWith("~")) {
            "File path must be relative to the workspace root"
        }
        val normalized = trimmed.removePrefix("./")
        require(normalized.isNotEmpty()) { "File path must not be blank" }
        val segments = normalized.split('/', '\\')
        require(segments.none { it == ".." }) {
            "File path must not contain relative parent traversal (..)"
        }
        return normalized
    }
}

object SshGitCommandBuilder {
    const val STATUS_MARKER = "===AGYNT_GIT_STATUS==="
    const val UNSTAGED_MARKER = "===AGYNT_GIT_DIFF_UNSTAGED==="
    const val STAGED_MARKER = "===AGYNT_GIT_DIFF_STAGED==="
    const val UNTRACKED_MARKER = "===AGYNT_GIT_UNTRACKED==="
    const val UNTRACKED_FILE_PREFIX = "===AGYNT_GIT_UNTRACKED_FILE:"
    const val UNTRACKED_BINARY_PREFIX = "===AGYNT_GIT_UNTRACKED_BINARY:"
    const val UNTRACKED_TRUNCATED_MARKER = "===AGYNT_GIT_UNTRACKED_TRUNCATED==="
    const val UNTRACKED_END_MARKER = "===AGYNT_GIT_UNTRACKED_END==="
    const val MARKER_SUFFIX = "==="

    const val MAX_UNTRACKED_FILES = 20
    const val MAX_UNTRACKED_LINES = 80
    const val MAX_UNTRACKED_BYTES = 8192

    fun buildFetchGitDiffCommand(workspacePath: String): String {
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        return buildString {
            append("cd $cwdQuoted && ")
            append("printf '%s\\n' ${SshShellEscaper.quote(STATUS_MARKER)} && ")
            append("git -c core.quotepath=false status --short && ")
            append("printf '%s\\n' ${SshShellEscaper.quote(UNSTAGED_MARKER)} && ")
            append("git diff --no-color && ")
            append("printf '%s\\n' ${SshShellEscaper.quote(STAGED_MARKER)} && ")
            append("git diff --cached --no-color && ")
            append("printf '%s\\n' ${SshShellEscaper.quote(UNTRACKED_MARKER)} && ")
            append("git -c core.quotepath=false ls-files --others --exclude-standard | head -n $MAX_UNTRACKED_FILES | while IFS= read -r f; do ")
            append("[ -f \"\$f\" ] || continue; ")
            append("if [ -s \"\$f\" ] && ! LC_ALL=C grep -Iq '' \"\$f\" 2>/dev/null; then ")
            append("printf '%s%s%s\\n' ${SshShellEscaper.quote(UNTRACKED_FILE_PREFIX.replace("FILE:", "BINARY:"))} \"\$f\" ${SshShellEscaper.quote(MARKER_SUFFIX)}; ")
            append("else ")
            append("printf '%s%s%s\\n' ${SshShellEscaper.quote(UNTRACKED_FILE_PREFIX)} \"\$f\" ${SshShellEscaper.quote(MARKER_SUFFIX)}; ")
            append("head -c $MAX_UNTRACKED_BYTES \"\$f\" | head -n $MAX_UNTRACKED_LINES; ")
            append("printf '\\n'; ")
            append("sz=\$(wc -c < \"\$f\" 2>/dev/null | tr -d ' '); ")
            append("ln=\$(wc -l < \"\$f\" 2>/dev/null | tr -d ' '); ")
            append("if [ \"\${sz:-0}\" -gt $MAX_UNTRACKED_BYTES ] || [ \"\${ln:-0}\" -gt $MAX_UNTRACKED_LINES ]; then ")
            append("printf '%s\\n' ${SshShellEscaper.quote(UNTRACKED_TRUNCATED_MARKER)}; ")
            append("fi; ")
            append("printf '%s\\n' ${SshShellEscaper.quote(UNTRACKED_END_MARKER)}; ")
            append("fi; ")
            append("done")
        }
    }

    fun buildStageFileCommand(workspacePath: String, relativePath: String): String {
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        val fileQuoted = SshShellEscaper.quote(SshShellEscaper.validateRelativeRepoPath(relativePath))
        return "cd $cwdQuoted && git add -- $fileQuoted"
    }

    fun buildUnstageFileCommand(workspacePath: String, relativePath: String): String {
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        val fileQuoted = SshShellEscaper.quote(SshShellEscaper.validateRelativeRepoPath(relativePath))
        return "cd $cwdQuoted && (git restore --staged -- $fileQuoted 2>/dev/null || git reset HEAD -- $fileQuoted 2>/dev/null || git rm --cached -- $fileQuoted)"
    }

    fun buildRevertFileCommand(workspacePath: String, relativePath: String): String {
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        val fileQuoted = SshShellEscaper.quote(SshShellEscaper.validateRelativeRepoPath(relativePath))
        return "cd $cwdQuoted && (git restore --worktree -- $fileQuoted 2>/dev/null || git checkout -- $fileQuoted)"
    }
}
