package us.snakepit.agynt.ssh

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Caches remote workspace file listings per `(hostId, workspacePath)` and filters
 * queries locally in memory so typing in the `@file` picker triggers at most one
 * remote SSH command without out-of-order overwrites.
 */
class RemoteWorkspaceFileCache(
    private val scope: CoroutineScope,
    private val fetchAllFiles: suspend (hostId: String, workspacePath: String) -> List<String>,
    private val onState: (files: List<String>, loading: Boolean, error: Throwable?) -> Unit,
    private val isActiveTarget: (hostId: String, workspacePath: String) -> Boolean = { _, _ -> true },
) {
    private val cache = ConcurrentHashMap<Pair<String, String>, List<String>>()
    private var fetchJob: Job? = null

    @Volatile
    private var inFlightKey: Pair<String, String>? = null

    @Volatile
    private var latestQuery: String = ""

    fun query(
        hostId: String,
        workspacePath: String,
        query: String,
        forceRefresh: Boolean = false,
    ) {
        val key = hostId to workspacePath
        latestQuery = query

        if (!forceRefresh) {
            val cached = cache[key]
            if (cached != null) {
                onState(filterFiles(cached, query), false, null)
                return
            }
            if (fetchJob?.isActive == true && inFlightKey == key) {
                return
            }
        } else {
            cache.remove(key)
        }

        fetchJob?.cancel()
        inFlightKey = key
        onState(emptyList(), true, null)
        fetchJob = scope.launch {
            try {
                val allFiles = fetchAllFiles(hostId, workspacePath)
                cache[key] = allFiles
                if (isActiveTarget(hostId, workspacePath)) {
                    onState(filterFiles(allFiles, latestQuery), false, null)
                } else {
                    onState(emptyList(), false, null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                onState(emptyList(), false, t)
            } finally {
                if (inFlightKey == key) {
                    inFlightKey = null
                }
            }
        }
    }

    fun invalidateHost(hostId: String) {
        cache.keys.removeAll { it.first == hostId }
        if (inFlightKey?.first == hostId) {
            fetchJob?.cancel()
            fetchJob = null
            inFlightKey = null
        }
    }

    fun cancel() {
        fetchJob?.cancel()
        fetchJob = null
        inFlightKey = null
    }

    companion object {
        fun filterFiles(
            files: List<String>,
            query: String,
            limit: Int = 100,
        ): List<String> {
            val q = query.trim().lowercase()
            if (q.isEmpty()) return files.take(limit)
            return files.asSequence()
                .filter { it.lowercase().contains(q) }
                .take(limit)
                .toList()
        }
    }
}
