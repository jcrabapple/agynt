package us.snakepit.agynt.ssh

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.OrchestrationBatchRecord
import us.snakepit.agynt.data.OrchestrationBatchStore
import us.snakepit.agynt.data.OrchestrationBatchTaskRecord
import us.snakepit.agynt.data.RemoteGitCheckpoint
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.data.RollbackItemOutcome
import us.snakepit.agynt.data.RollbackItemStatus
import us.snakepit.agynt.data.RollbackRemoteGitAdapter
import us.snakepit.agynt.data.TurnActionLedgerStore
import us.snakepit.agynt.data.TurnRollbackExecutor

data class BatchTaskRollbackOutcome(
    val childConversationId: String,
    val hostLabel: String,
    val workspacePath: String,
    val rollbackStatus: String,
    val detail: String,
)

data class BatchRollbackReport(
    val batchId: String,
    val taskOutcomes: List<BatchTaskRollbackOutcome>,
) {
    val revertedTasks: Int get() = taskOutcomes.count { it.rollbackStatus == OrchestrationBatchTaskRecord.ROLLBACK_REVERTED }
    val hasIssues: Boolean
        get() = taskOutcomes.any {
            it.rollbackStatus == OrchestrationBatchTaskRecord.ROLLBACK_PARTIAL ||
                it.rollbackStatus == OrchestrationBatchTaskRecord.ROLLBACK_SKIPPED ||
                it.rollbackStatus == OrchestrationBatchTaskRecord.ROLLBACK_FAILED
        }

    fun formatUserNotice(): String {
        if (taskOutcomes.isEmpty()) return "No SSH tasks with Git checkpoints to revert in this batch."
        val summary = taskOutcomes.joinToString("; ") { "${it.hostLabel}: ${it.detail}" }
        return if (!hasIssues) {
            "Reverted $revertedTasks SSH host${if (revertedTasks == 1) "" else "s"}: $summary."
        } else {
            "Batch rollback completed with warnings: $summary."
        }
    }
}

/**
 * Coordinates non-destructive shadow Git tree checkpoints over pooled SSH connections,
 * live conflict previews for the rewind dialog, ref pruning, and multi-host batch rollback.
 */
class RemoteGitCheckpointManager(
    private val sshClient: SshClientManager,
    private val ledgerStore: TurnActionLedgerStore,
    private val remoteHostStore: RemoteHostStore,
    private val batchStore: OrchestrationBatchStore,
    private val authLoader: (RemoteHostRecord) -> SshAuthConfig?,
    private val onLedgerUpdated: ((String) -> Unit)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * Captures a pre-turn shadow Git snapshot over SSH. Never throws so a Git or transient SSH
     * error does not block sending a prompt.
     */
    suspend fun capturePreTurnSnapshot(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        conversationId: String,
        turnKey: String,
    ): RemoteGitSnapshotResult? = withContext(ioDispatcher) {
        try {
            sshClient.captureShadowSnapshot(
                host = host,
                auth = auth,
                workspacePath = workspacePath,
                conversationId = conversationId,
                turnId = turnKey,
                phase = "pre",
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.w(TAG, "Pre-turn shadow Git snapshot failed for $conversationId: ${t.message}")
            null
        }
    }

    /**
     * Persists a pre-turn snapshot linked to the created [turnMessageId] and prunes any
     * checkpoints exceeding the configured per-conversation turn budget.
     */
    suspend fun persistPreTurnCheckpoint(
        conversationId: String,
        turnMessageId: String,
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        snapshot: RemoteGitSnapshotResult,
    ): RemoteGitCheckpoint = withContext(ioDispatcher) {
        val cp = ledgerStore.recordRemoteGitPreCheckpoint(
            conversationId = conversationId,
            turnMessageId = turnMessageId,
            hostId = host.hostId,
            hostLabel = host.label,
            workspacePath = workspacePath,
            isGitRepo = snapshot.isGitRepo,
            preTreeOid = snapshot.treeOid,
            preRefName = snapshot.refName,
        )
        val pruned = ledgerStore.pruneRemoteGitCheckpointsForConversation(conversationId)
        if (pruned.isNotEmpty()) {
            val refsToDelete = pruned.flatMap { listOfNotNull(it.preRefName, it.postRefName) }
            if (refsToDelete.isNotEmpty()) {
                runCatching {
                    sshClient.pruneGitCheckpointRefs(host, auth, workspacePath, refsToDelete)
                }
            }
        }
        onLedgerUpdated?.invoke(conversationId)
        cp
    }

    /**
     * Captures the post-turn shadow Git snapshot and diff against [preTreeOid] in one SSH command
     * and persists it on the turn's checkpoint row.
     */
    suspend fun captureAndPersistPostTurnCheckpoint(
        conversationId: String,
        turnMessageId: String,
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        preTreeOid: String?,
        turnKey: String = turnMessageId,
    ): RemoteGitCheckpoint? = withContext(ioDispatcher) {
        if (preTreeOid.isNullOrBlank()) return@withContext null
        try {
            val postSnapshot = sshClient.captureShadowSnapshot(
                host = host,
                auth = auth,
                workspacePath = workspacePath,
                conversationId = conversationId,
                turnId = turnKey,
                phase = "post",
                preTreeOid = preTreeOid,
            )
            if (!postSnapshot.isGitRepo) return@withContext null
            val updated = ledgerStore.recordRemoteGitPostCheckpoint(
                conversationId = conversationId,
                turnMessageId = turnMessageId,
                postTreeOid = postSnapshot.treeOid,
                postRefName = postSnapshot.refName,
                changedFiles = postSnapshot.changedFiles,
            )
            onLedgerUpdated?.invoke(conversationId)
            updated
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.w(TAG, "Post-turn shadow Git snapshot failed for $conversationId: ${t.message}")
            null
        }
    }

    /**
     * Checks live remote working trees for external edits across [checkpoints], comparing each
     * changed path against the latest discarded turn's `postTreeOid` that touched that path.
     * Returns the set of relative file paths currently conflicted on the remote host.
     */
    suspend fun inspectConflictsForCheckpoints(
        checkpoints: List<RemoteGitCheckpoint>,
    ): Set<String> = withContext(ioDispatcher) {
        val eligible = checkpoints.filter { it.isGitRepo && !it.postTreeOid.isNullOrBlank() && it.changedFiles.isNotEmpty() }
        if (eligible.isEmpty()) return@withContext emptySet()

        // Group by (hostId, workspacePath) and map each path to the most recent checkpoint's postTreeOid
        val conflictedAll = linkedSetOf<String>()
        val byRepo = eligible.groupBy { it.hostId to it.workspacePath }
        for ((repoKey, repoCheckpoints) in byRepo) {
            val (hostId, workspacePath) = repoKey
            val host = remoteHostStore.getHost(hostId) ?: continue
            val auth = authLoader(host) ?: continue

            // Sort newest-first so each path gets its latest postTreeOid
            val sortedNewestFirst = repoCheckpoints.sortedByDescending { it.createdAtMs }
            val pathsByLatestPostOid = linkedMapOf<String, MutableList<String>>()
            val seenPaths = mutableSetOf<String>()
            for (cp in sortedNewestFirst) {
                val postOid = cp.postTreeOid ?: continue
                for (entry in cp.changedFiles) {
                    if (seenPaths.add(entry.path)) {
                        pathsByLatestPostOid.getOrPut(postOid) { mutableListOf() }.add(entry.path)
                    }
                }
            }
            for ((postOid, paths) in pathsByLatestPostOid) {
                runCatching {
                    val result = sshClient.checkGitCheckpointConflicts(
                        host = host,
                        auth = auth,
                        workspacePath = workspacePath,
                        postTreeOid = postOid,
                        relativePaths = paths,
                    )
                    conflictedAll.addAll(result.conflictedPaths)
                }.onFailure { t ->
                    if (t is CancellationException) throw t
                    Log.w(TAG, "Conflict inspection failed for $hostId:$workspacePath: ${t.message}")
                }
            }
        }
        conflictedAll
    }

    fun asRollbackAdapter(): RollbackRemoteGitAdapter = object : RollbackRemoteGitAdapter {
        override fun restoreCheckpoint(
            checkpoint: RemoteGitCheckpoint,
            changedFiles: List<RemoteGitFileEntry>,
        ): RemoteGitRollbackResult {
            val preOid = checkpoint.preTreeOid
                ?: throw IllegalStateException("Missing pre-turn Git tree OID")
            val host = remoteHostStore.getHost(checkpoint.hostId)
                ?: throw IllegalStateException("Remote host '${checkpoint.hostLabel.ifBlank { checkpoint.hostId }}' not found")
            val auth = authLoader(host)
                ?: throw IllegalStateException("SSH key not found in vault for ${host.label}")
            val pathsToRestore = changedFiles
                .filter { it.changeType != RemoteGitChangeType.ADDED }
                .map { it.path }
            val pathsToDelete = changedFiles
                .filter { it.changeType == RemoteGitChangeType.ADDED }
                .map { it.path }
            return runBlocking {
                sshClient.restoreGitCheckpoint(
                    host = host,
                    auth = auth,
                    workspacePath = checkpoint.workspacePath,
                    preTreeOid = preOid,
                    postTreeOid = checkpoint.postTreeOid,
                    pathsToRestore = pathsToRestore,
                    pathsToDelete = pathsToDelete,
                )
            }
        }
    }

    /**
     * Reverts all SSH child workspaces in [batchId] in reverse chronological order, updating
     * each task row in [OrchestrationBatchStore] with its rollback status and detail.
     */
    suspend fun rollbackBatch(
        batchId: String,
        rollbackExecutor: TurnRollbackExecutor,
        onBatchUpdated: ((OrchestrationBatchRecord) -> Unit)? = null,
    ): BatchRollbackReport = withContext(ioDispatcher) {
        val batch = batchStore.getBatch(batchId)
            ?: return@withContext BatchRollbackReport(batchId, emptyList())

        val sshTasksReversed = batch.tasks
            .filter { it.targetType == TimelineItem.HandoffCard.TARGET_REMOTE_SSH }
            .reversed()

        val taskOutcomes = mutableListOf<BatchTaskRollbackOutcome>()
        for (task in sshTasksReversed) {
            val childConvId = task.childConversationId
            batchStore.updateTaskRollbackStatus(
                childConversationId = childConvId,
                rollbackStatus = OrchestrationBatchTaskRecord.ROLLBACK_REVERTING,
                rollbackDetail = "Reverting…",
            )?.let { onBatchUpdated?.invoke(it) }

            val checkpoints = ledgerStore.listRemoteGitCheckpointsForConversation(childConvId)
                .filter { it.isGitRepo && !it.preTreeOid.isNullOrBlank() }
                .sortedByDescending { it.createdAtMs }

            if (checkpoints.isEmpty()) {
                val detail = if (task.preTreeOid.isNullOrBlank()) {
                    "No Git checkpoint recorded"
                } else {
                    "No recorded file changes"
                }
                batchStore.updateTaskRollbackStatus(
                    childConversationId = childConvId,
                    rollbackStatus = OrchestrationBatchTaskRecord.ROLLBACK_SKIPPED,
                    rollbackDetail = detail,
                )?.let { onBatchUpdated?.invoke(it) }
                taskOutcomes.add(
                    BatchTaskRollbackOutcome(
                        childConversationId = childConvId,
                        hostLabel = task.hostLabel,
                        workspacePath = task.workspacePath,
                        rollbackStatus = OrchestrationBatchTaskRecord.ROLLBACK_SKIPPED,
                        detail = detail,
                    ),
                )
                continue
            }

            val allOutcomes = mutableListOf<RollbackItemOutcome>()
            for (cp in checkpoints) {
                allOutcomes.addAll(rollbackExecutor.rollbackRemoteGitCheckpoint(cp))
            }

            val reverted = allOutcomes.count { it.status == RollbackItemStatus.REVERTED }
            val skipped = allOutcomes.filter { it.status == RollbackItemStatus.SKIPPED }
            val failed = allOutcomes.filter { it.status == RollbackItemStatus.FAILED }

            val (status, detail) = when {
                allOutcomes.isEmpty() -> {
                    OrchestrationBatchTaskRecord.ROLLBACK_REVERTED to "Workspace unchanged"
                }
                failed.isNotEmpty() && reverted == 0 -> {
                    OrchestrationBatchTaskRecord.ROLLBACK_FAILED to failed.joinToString(", ") { it.detail }
                }
                (skipped.isNotEmpty() || failed.isNotEmpty()) && reverted > 0 -> {
                    val skippedNames = skipped.joinToString(", ") { it.title }
                    val detailMsg = buildString {
                        append("Reverted $reverted file${if (reverted == 1) "" else "s"}")
                        if (skippedNames.isNotEmpty()) append(", skipped conflicts: $skippedNames")
                        if (failed.isNotEmpty()) append(", ${failed.size} failed")
                    }
                    OrchestrationBatchTaskRecord.ROLLBACK_PARTIAL to detailMsg
                }
                skipped.isNotEmpty() -> {
                    OrchestrationBatchTaskRecord.ROLLBACK_SKIPPED to skipped.joinToString(", ") { it.detail }
                }
                else -> {
                    OrchestrationBatchTaskRecord.ROLLBACK_REVERTED to
                        "Reverted $reverted file${if (reverted == 1) "" else "s"}"
                }
            }

            batchStore.updateTaskRollbackStatus(
                childConversationId = childConvId,
                rollbackStatus = status,
                rollbackDetail = detail,
            )?.let { onBatchUpdated?.invoke(it) }

            taskOutcomes.add(
                BatchTaskRollbackOutcome(
                    childConversationId = childConvId,
                    hostLabel = task.hostLabel,
                    workspacePath = task.workspacePath,
                    rollbackStatus = status,
                    detail = detail,
                ),
            )
            onLedgerUpdated?.invoke(childConvId)
        }
        BatchRollbackReport(batchId = batchId, taskOutcomes = taskOutcomes)
    }

    companion object {
        private const val TAG = "RemoteGitCheckpointMgr"
    }
}
