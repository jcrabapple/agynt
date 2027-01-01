package us.snakepit.agynt

import java.security.SecureRandom

internal data class PendingReminderHandoff(
    val reminderId: String?,
    val title: String?,
    val notes: String?,
    val conversationId: String?,
)

/**
 * Process-local single-use handoff registry for reminder notification launches passed
 * from [ReminderNotificationTrampolineActivity] to [MainActivity].
 *
 * External callers cannot forge or replay entries because tokens are 256-bit
 * cryptographically random values kept strictly in memory, bounded in count,
 * expired after [ttlMs], and atomically removed on first consumption.
 */
internal class ReminderHandoffStore(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(ttlMs > 0L) { "ttlMs must be positive" }
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private val lock = Any()
    private val secureRandom = SecureRandom()
    private val entries = LinkedHashMap<String, Entry>()

    fun register(payload: PendingReminderHandoff): String {
        val now = clockMs()
        synchronized(lock) {
            pruneExpiredLocked(now)
            while (entries.size >= maxEntries) {
                val oldestKey = entries.entries.firstOrNull()?.key ?: break
                entries.remove(oldestKey)
            }
            var token = generateTokenLocked()
            while (entries.containsKey(token)) {
                token = generateTokenLocked()
            }
            entries[token] = Entry(payload = payload, createdAtMs = now)
            return token
        }
    }

    fun consume(token: String?): PendingReminderHandoff? {
        if (token.isNullOrBlank()) return null
        val now = clockMs()
        synchronized(lock) {
            pruneExpiredLocked(now)
            return entries.remove(token)?.payload
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val ageMs = nowMs - iterator.next().value.createdAtMs
            if (ageMs < 0L || ageMs >= ttlMs) {
                iterator.remove()
            }
        }
    }

    private fun generateTokenLocked(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        val hex = StringBuilder(TOKEN_BYTES * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            hex.append(HEX_CHARS[v ushr 4])
            hex.append(HEX_CHARS[v and 0x0F])
        }
        return hex.toString()
    }

    private data class Entry(
        val payload: PendingReminderHandoff,
        val createdAtMs: Long,
    )

    companion object {
        const val DEFAULT_TTL_MS = 60_000L
        const val DEFAULT_MAX_ENTRIES = 16
        private const val TOKEN_BYTES = 32
        private const val HEX_CHARS = "0123456789abcdef"

        private val processStore = ReminderHandoffStore()

        fun register(payload: PendingReminderHandoff): String = processStore.register(payload)

        fun consume(token: String?): PendingReminderHandoff? = processStore.consume(token)

        fun clear() = processStore.clear()
    }
}
