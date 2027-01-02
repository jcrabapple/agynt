package us.snakepit.agynt.ssh

import kotlinx.serialization.Serializable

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

    // ── Shadow Git Tree Checkpoints ─────────────────────────────────────────

    const val NOT_A_GIT_REPO_MARKER = "===AGYNT_NOT_A_GIT_REPO==="
    const val TREE_OID_PREFIX = "===AGYNT_GIT_TREE_OID==="
    const val COMMIT_OID_PREFIX = "===AGYNT_GIT_COMMIT_OID==="
    const val CHANGED_FILES_MARKER = "===AGYNT_GIT_CHANGED_FILES==="
    const val CONFLICTS_MARKER = "===AGYNT_GIT_CONFLICTS==="
    const val RESTORED_PREFIX = "===AGYNT_GIT_RESTORED==="
    const val DELETED_PREFIX = "===AGYNT_GIT_DELETED==="
    const val CONFLICT_PREFIX = "===AGYNT_GIT_CONFLICT==="
    const val FAILED_PREFIX = "===AGYNT_GIT_FAILED==="

    private val OID_REGEX = Regex("^[0-9a-fA-F]{40,64}$")
    private val SAFE_REF_SEGMENT_REGEX = Regex("[^A-Za-z0-9._-]")

    fun validateGitOid(oid: String): String {
        val trimmed = oid.trim()
        require(OID_REGEX.matches(trimmed)) { "Invalid Git OID: $oid" }
        return trimmed
    }

    fun sanitizeRefSegment(raw: String): String {
        val cleaned = raw.trim().replace(SAFE_REF_SEGMENT_REGEX, "_").trim('.')
        return cleaned.ifEmpty { "unknown" }.take(80)
    }

    fun buildCheckpointRefName(conversationId: String, turnId: String, phase: String): String {
        val convSeg = sanitizeRefSegment(conversationId)
        val turnSeg = sanitizeRefSegment(turnId)
        val phaseSeg = sanitizeRefSegment(phase)
        return "refs/agynt/checkpoints/$convSeg/${turnSeg}_$phaseSeg"
    }

    /**
     * Captures a non-destructive shadow Git tree snapshot (tracked modifications, staged changes,
     * and non-ignored untracked files) in a single POSIX shell command without touching `HEAD`,
     * branches, `.git/index`, or `git stash`.
     *
     * If [preTreeOid] is provided (for post-turn capture), also emits the name-status diff
     * between [preTreeOid] and the newly captured tree OID in the same round trip.
     */
    fun buildCaptureShadowSnapshotCommand(
        workspacePath: String,
        conversationId: String,
        turnId: String,
        phase: String,
        preTreeOid: String? = null,
    ): String {
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        val refName = buildCheckpointRefName(conversationId, turnId, phase)
        val refQuoted = SshShellEscaper.quote(refName)
        val msgQuoted = SshShellEscaper.quote("agynt checkpoint ${sanitizeRefSegment(conversationId)} ${sanitizeRefSegment(turnId)} $phase")
        val preOidValidated = preTreeOid?.takeIf { it.isNotBlank() }?.let { validateGitOid(it) }

        return buildString {
            append("cd $cwdQuoted && (")
            append("git rev-parse --is-inside-work-tree >/dev/null 2>&1 || { printf '%s\\n' ${SshShellEscaper.quote(NOT_A_GIT_REPO_MARKER)}; exit 0; }; ")
            append("repo_root=\"\$(git rev-parse --show-toplevel)\" && cd \"\$repo_root\" || exit 1; ")
            append("git_dir=\"\$(git rev-parse --git-dir)\"; ")
            append("tmp_idx=\"\$(mktemp \"\${TMPDIR:-/tmp}/agynt-idx.XXXXXX\")\" || exit 1; ")
            append("trap 'rm -f \"\$tmp_idx\"' EXIT; ")
            append("if [ -f \"\$git_dir/index\" ]; then cp \"\$git_dir/index\" \"\$tmp_idx\"; else rm -f \"\$tmp_idx\"; fi; ")
            append("GIT_INDEX_FILE=\"\$tmp_idx\" git add -A >/dev/null 2>&1 || exit 1; ")
            append("tree_oid=\"\$(GIT_INDEX_FILE=\"\$tmp_idx\" git write-tree)\" || exit 1; ")
            append("commit_oid=\"\$(printf '%s\\n' $msgQuoted | GIT_AUTHOR_NAME=Agynt GIT_AUTHOR_EMAIL=agynt@local GIT_COMMITTER_NAME=Agynt GIT_COMMITTER_EMAIL=agynt@local git commit-tree \"\$tree_oid\")\" || exit 1; ")
            append("git update-ref $refQuoted \"\$commit_oid\" || exit 1; ")
            append("printf '%s%s\\n' ${SshShellEscaper.quote(TREE_OID_PREFIX)} \"\$tree_oid\"; ")
            append("printf '%s%s\\n' ${SshShellEscaper.quote(COMMIT_OID_PREFIX)} \"\$commit_oid\"; ")
            if (preOidValidated != null) {
                append("printf '%s\\n' ${SshShellEscaper.quote(CHANGED_FILES_MARKER)}; ")
                append("git -c core.quotepath=false diff-tree -r --no-renames --no-commit-id --name-status $preOidValidated \"\$tree_oid\"; ")
            }
            append(")")
        }
    }

    /**
     * Compares the live remote working tree against [postTreeOid] for [relativePaths] using a
     * temporary `GIT_INDEX_FILE`, emitting any path modified externally since [postTreeOid].
     */
    fun buildCheckConflictsCommand(
        workspacePath: String,
        postTreeOid: String,
        relativePaths: List<String>,
    ): String {
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        val postOid = validateGitOid(postTreeOid)
        val validatedPaths = relativePaths.map { SshShellEscaper.validateRelativeRepoPath(it) }.distinct()
        val pathsArgs = validatedPaths.joinToString(" ") { SshShellEscaper.quote(it) }

        return buildString {
            append("cd $cwdQuoted && (")
            append("git rev-parse --is-inside-work-tree >/dev/null 2>&1 || { printf '%s\\n' ${SshShellEscaper.quote(NOT_A_GIT_REPO_MARKER)}; exit 0; }; ")
            append("repo_root=\"\$(git rev-parse --show-toplevel)\" && cd \"\$repo_root\" || exit 1; ")
            append("git_dir=\"\$(git rev-parse --git-dir)\"; ")
            append("tmp_idx=\"\$(mktemp \"\${TMPDIR:-/tmp}/agynt-idx.XXXXXX\")\" || exit 1; ")
            append("trap 'rm -f \"\$tmp_idx\"' EXIT; ")
            append("if [ -f \"\$git_dir/index\" ]; then cp \"\$git_dir/index\" \"\$tmp_idx\"; else rm -f \"\$tmp_idx\"; fi; ")
            append("GIT_INDEX_FILE=\"\$tmp_idx\" git add -A >/dev/null 2>&1 || exit 1; ")
            append("live_oid=\"\$(GIT_INDEX_FILE=\"\$tmp_idx\" git write-tree)\" || exit 1; ")
            append("printf '%s\\n' ${SshShellEscaper.quote(CONFLICTS_MARKER)}; ")
            if (validatedPaths.isNotEmpty()) {
                append("git -c core.quotepath=false diff-tree -r --no-renames --no-commit-id --name-only $postOid \"\$live_oid\" -- $pathsArgs; ")
            }
            append(")")
        }
    }

    /**
     * Atomically checks each path against [postTreeOid], skips externally modified paths,
     * restores unmodified [pathsToRestore] from [preTreeOid], and removes unmodified
     * [pathsToDelete] created during the discarded turn. Never modifies `HEAD` or `git stash`.
     */
    fun buildRestoreCheckpointCommand(
        workspacePath: String,
        preTreeOid: String,
        postTreeOid: String?,
        pathsToRestore: List<String>,
        pathsToDelete: List<String>,
    ): String {
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        val preOid = validateGitOid(preTreeOid)
        val postOid = postTreeOid?.takeIf { it.isNotBlank() }?.let { validateGitOid(it) }
        val restoreValidated = pathsToRestore.map { SshShellEscaper.validateRelativeRepoPath(it) }.distinct()
        val deleteValidated = pathsToDelete.map { SshShellEscaper.validateRelativeRepoPath(it) }.distinct()

        return buildString {
            append("cd $cwdQuoted && (")
            append("git rev-parse --is-inside-work-tree >/dev/null 2>&1 || { printf '%s\\n' ${SshShellEscaper.quote(NOT_A_GIT_REPO_MARKER)}; exit 0; }; ")
            append("repo_root=\"\$(git rev-parse --show-toplevel)\" && cd \"\$repo_root\" || exit 1; ")
            if (postOid != null) {
                append("git_dir=\"\$(git rev-parse --git-dir)\"; ")
                append("tmp_idx=\"\$(mktemp \"\${TMPDIR:-/tmp}/agynt-idx.XXXXXX\")\" || exit 1; ")
                append("trap 'rm -f \"\$tmp_idx\"' EXIT; ")
                append("if [ -f \"\$git_dir/index\" ]; then cp \"\$git_dir/index\" \"\$tmp_idx\"; else rm -f \"\$tmp_idx\"; fi; ")
                append("GIT_INDEX_FILE=\"\$tmp_idx\" git add -A >/dev/null 2>&1 || exit 1; ")
                append("live_oid=\"\$(GIT_INDEX_FILE=\"\$tmp_idx\" git write-tree)\" || exit 1; ")
            }
            for (p in restoreValidated) {
                val pq = SshShellEscaper.quote(p)
                if (postOid != null) {
                    append("if [ -n \"\$(git -c core.quotepath=false diff-tree -r --no-renames --no-commit-id --name-only $postOid \"\$live_oid\" -- $pq)\" ]; then ")
                    append("printf '%s%s\\n' ${SshShellEscaper.quote(CONFLICT_PREFIX)} $pq; ")
                    append("else ")
                }
                append("if git checkout $preOid -- $pq 2>/dev/null; then ")
                append("if git cat-file -e HEAD:$pq 2>/dev/null; then git reset -q HEAD -- $pq 2>/dev/null || true; else git rm --cached -q -- $pq 2>/dev/null || true; fi; ")
                append("printf '%s%s\\n' ${SshShellEscaper.quote(RESTORED_PREFIX)} $pq; ")
                append("else ")
                append("printf '%s%s\\n' ${SshShellEscaper.quote(FAILED_PREFIX)} $pq; ")
                append("fi; ")
                if (postOid != null) {
                    append("fi; ")
                }
            }
            for (p in deleteValidated) {
                val pq = SshShellEscaper.quote(p)
                if (postOid != null) {
                    append("if [ -n \"\$(git -c core.quotepath=false diff-tree -r --no-renames --no-commit-id --name-only $postOid \"\$live_oid\" -- $pq)\" ]; then ")
                    append("printf '%s%s\\n' ${SshShellEscaper.quote(CONFLICT_PREFIX)} $pq; ")
                    append("else ")
                }
                append("git rm --cached -q -f -- $pq 2>/dev/null || true; ")
                append("if rm -f -- $pq 2>/dev/null; then ")
                append("printf '%s%s\\n' ${SshShellEscaper.quote(DELETED_PREFIX)} $pq; ")
                append("else ")
                append("printf '%s%s\\n' ${SshShellEscaper.quote(FAILED_PREFIX)} $pq; ")
                append("fi; ")
                if (postOid != null) {
                    append("fi; ")
                }
            }
            append(")")
        }
    }

    /**
     * Deletes pruned `refs/agynt/checkpoints/...` refs on the remote host so the Git object database
     * stays compact during GC.
     */
    fun buildPruneCheckpointRefsCommand(workspacePath: String, refNames: List<String>): String {
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        val safeRefs = refNames
            .map { it.trim() }
            .filter { it.startsWith("refs/agynt/checkpoints/") && '\u0000' !in it && '\n' !in it }
            .distinct()
        if (safeRefs.isEmpty()) return "true"
        return buildString {
            append("cd $cwdQuoted && (")
            append("git rev-parse --is-inside-work-tree >/dev/null 2>&1 || exit 0; ")
            for (ref in safeRefs) {
                append("git update-ref -d ${SshShellEscaper.quote(ref)} 2>/dev/null || true; ")
            }
            append(")")
        }
    }

    fun parseCaptureShadowSnapshotOutput(stdout: String, refName: String?): RemoteGitSnapshotResult {
        var isGitRepo = true
        var treeOid: String? = null
        var commitOid: String? = null
        var inChangedFiles = false
        val changedFiles = mutableListOf<RemoteGitFileEntry>()

        for (rawLine in stdout.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            when {
                line == NOT_A_GIT_REPO_MARKER -> {
                    isGitRepo = false
                }
                line.startsWith(TREE_OID_PREFIX) -> {
                    treeOid = line.removePrefix(TREE_OID_PREFIX).trim().takeIf { it.isNotEmpty() }
                }
                line.startsWith(COMMIT_OID_PREFIX) -> {
                    commitOid = line.removePrefix(COMMIT_OID_PREFIX).trim().takeIf { it.isNotEmpty() }
                }
                line == CHANGED_FILES_MARKER -> {
                    inChangedFiles = true
                }
                inChangedFiles && line.isNotBlank() -> {
                    val tabIdx = line.indexOf('\t')
                    if (tabIdx > 0 && tabIdx < line.length - 1) {
                        val statusCode = line.substring(0, tabIdx).trim()
                        val path = line.substring(tabIdx + 1).trim()
                        if (path.isNotEmpty()) {
                            val changeType = when {
                                statusCode.startsWith("A") -> RemoteGitChangeType.ADDED
                                statusCode.startsWith("D") -> RemoteGitChangeType.DELETED
                                else -> RemoteGitChangeType.MODIFIED
                            }
                            changedFiles.add(RemoteGitFileEntry(path = path, changeType = changeType))
                        }
                    }
                }
            }
        }
        return RemoteGitSnapshotResult(
            isGitRepo = isGitRepo,
            treeOid = if (isGitRepo) treeOid else null,
            commitOid = if (isGitRepo) commitOid else null,
            refName = if (isGitRepo && treeOid != null) refName else null,
            changedFiles = if (isGitRepo) changedFiles else emptyList(),
        )
    }

    fun parseCheckConflictsOutput(stdout: String, checkedPaths: List<String>): RemoteGitConflictCheckResult {
        var isGitRepo = true
        var inConflicts = false
        val conflicted = linkedSetOf<String>()
        for (rawLine in stdout.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            when {
                line == NOT_A_GIT_REPO_MARKER -> isGitRepo = false
                line == CONFLICTS_MARKER -> inConflicts = true
                inConflicts && line.isNotBlank() -> conflicted.add(line.trim())
            }
        }
        val clean = checkedPaths.filterNot { it in conflicted }.toSet()
        return RemoteGitConflictCheckResult(
            isGitRepo = isGitRepo,
            conflictedPaths = conflicted,
            cleanPaths = clean,
        )
    }

    fun parseRestoreCheckpointOutput(stdout: String): RemoteGitRollbackResult {
        var isGitRepo = true
        val restored = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val conflicts = mutableListOf<String>()
        val failed = linkedMapOf<String, String>()
        for (rawLine in stdout.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            when {
                line == NOT_A_GIT_REPO_MARKER -> isGitRepo = false
                line.startsWith(RESTORED_PREFIX) -> restored.add(line.removePrefix(RESTORED_PREFIX))
                line.startsWith(DELETED_PREFIX) -> deleted.add(line.removePrefix(DELETED_PREFIX))
                line.startsWith(CONFLICT_PREFIX) -> conflicts.add(line.removePrefix(CONFLICT_PREFIX))
                line.startsWith(FAILED_PREFIX) -> {
                    val path = line.removePrefix(FAILED_PREFIX)
                    failed[path] = "Failed to restore $path"
                }
            }
        }
        return RemoteGitRollbackResult(
            isGitRepo = isGitRepo,
            restoredPaths = restored,
            deletedPaths = deleted,
            skippedConflicts = conflicts,
            failedPaths = failed,
        )
    }
}

@Serializable
enum class RemoteGitChangeType {
    MODIFIED,
    ADDED,
    DELETED,
}

@Serializable
data class RemoteGitFileEntry(
    val path: String,
    val changeType: RemoteGitChangeType,
)

data class RemoteGitSnapshotResult(
    val isGitRepo: Boolean,
    val treeOid: String?,
    val commitOid: String?,
    val refName: String?,
    val changedFiles: List<RemoteGitFileEntry> = emptyList(),
)

data class RemoteGitConflictCheckResult(
    val isGitRepo: Boolean,
    val conflictedPaths: Set<String>,
    val cleanPaths: Set<String>,
)

data class RemoteGitRollbackResult(
    val isGitRepo: Boolean = true,
    val restoredPaths: List<String> = emptyList(),
    val deletedPaths: List<String> = emptyList(),
    val skippedConflicts: List<String> = emptyList(),
    val failedPaths: Map<String, String> = emptyMap(),
)

