package us.snakepit.agynt.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.accessibility.AmbientCaptureDisposition
import us.snakepit.agynt.accessibility.AmbientScreenSnapshotPolicy
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.runtime.SecretRedactor
import java.util.ArrayDeque
import java.util.Locale

/**
 * Redacted, strictly in-memory representation of a received Android notification.
 *
 * Security invariants:
 * - Never persisted to SQLite, SharedPreferences, or disk.
 * - Never holds [StatusBarNotification], [Notification], or [android.app.PendingIntent].
 * - [title], [text], and [subText] are always scrubbed through [SecretRedactor.redact]
 *   before entering [NotificationRingBuffer] or routine dispatch.
 */
@Immutable
data class BufferedNotification(
    val id: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val subText: String = "",
    val postedAtMs: Long,
)

/**
 * Lightweight value snapshot extracted synchronously from [StatusBarNotification]
 * so the binder callback never retains Android notification objects across threads.
 */
internal data class RawNotificationInput(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val subText: String = "",
    val postedAtMs: Long,
    val isOngoing: Boolean = false,
    val flags: Int = 0,
    val category: String? = null,
)

internal enum class NotificationIngestDisposition {
    ACCEPT,
    IGNORE,
    DENY_AND_PURGE_PACKAGE,
}

internal data class NotificationIngestDecision(
    val disposition: NotificationIngestDisposition,
    val buffered: BufferedNotification? = null,
)

/**
 * Pure filtering & redaction policy for incoming Android notifications.
 * Reuses [AmbientScreenSnapshotPolicy.evaluate] and [SecretRedactor.redact].
 */
object NotificationIngestPolicy {
    private const val MAX_TITLE_CHARS = 200
    private const val MAX_TEXT_CHARS = 1_500
    private const val MAX_SUBTEXT_CHARS = 200

    private val ignoredCategories = setOf(
        Notification.CATEGORY_PROGRESS,
        Notification.CATEGORY_SERVICE,
        Notification.CATEGORY_TRANSPORT,
    )

    internal fun evaluate(
        input: RawNotificationInput,
        notificationAccessEnabled: Boolean,
        selfPackage: String,
        launcherPackages: Set<String> = emptySet(),
        userExcludedPackages: Set<String> = emptySet(),
    ): NotificationIngestDecision {
        if (!notificationAccessEnabled) {
            return NotificationIngestDecision(NotificationIngestDisposition.IGNORE)
        }

        val ambientDisposition = AmbientScreenSnapshotPolicy.evaluate(
            packageName = input.packageName,
            selfPackage = selfPackage,
            launcherPackages = launcherPackages,
            userExcludedPackages = userExcludedPackages,
        )
        when (ambientDisposition) {
            AmbientCaptureDisposition.DENY_AND_CLEAR -> {
                return NotificationIngestDecision(NotificationIngestDisposition.DENY_AND_PURGE_PACKAGE)
            }
            AmbientCaptureDisposition.IGNORE_TRANSIENT -> {
                return NotificationIngestDecision(NotificationIngestDisposition.IGNORE)
            }
            AmbientCaptureDisposition.CAPTURE -> Unit
        }

        if (isOngoingOrSystemNoise(input.isOngoing, input.flags, input.category)) {
            return NotificationIngestDecision(NotificationIngestDisposition.IGNORE)
        }

        val redactedTitle = SecretRedactor.redact(input.title.trim()).take(MAX_TITLE_CHARS).trim()
        val redactedText = SecretRedactor.redact(input.text.trim()).take(MAX_TEXT_CHARS).trim()
        val redactedSubText = SecretRedactor.redact(input.subText.trim()).take(MAX_SUBTEXT_CHARS).trim()
        if (redactedTitle.isEmpty() && redactedText.isEmpty()) {
            return NotificationIngestDecision(NotificationIngestDisposition.IGNORE)
        }

        val cleanPkg = input.packageName.trim()
        val cleanLabel = input.appLabel.trim().ifEmpty {
            AmbientScreenSnapshotPolicy.fallbackAppLabel(cleanPkg)
        }
        val safeId = input.key.trim().ifEmpty { "$cleanPkg:${input.postedAtMs}" }
        return NotificationIngestDecision(
            disposition = NotificationIngestDisposition.ACCEPT,
            buffered = BufferedNotification(
                id = safeId,
                packageName = cleanPkg,
                appLabel = cleanLabel,
                title = redactedTitle,
                text = redactedText,
                subText = redactedSubText,
                postedAtMs = input.postedAtMs,
            ),
        )
    }

    internal fun isOngoingOrSystemNoise(
        isOngoing: Boolean,
        flags: Int,
        category: String?,
    ): Boolean {
        if (isOngoing) return true
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return true
        if ((flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return true
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return true
        if (category != null && category in ignoredCategories) return true
        return false
    }
}

/**
 * Bounded, strictly in-memory ring buffer for recent redacted notifications.
 * Enforces a hard cap of [maxItems] (default 100) and [ttlMs] (default 24 hours).
 */
class NotificationRingBuffer(
    private val maxItems: Int = MAX_ITEMS,
    private val ttlMs: Long = TTL_MS,
    internal var clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val entries = ArrayDeque<BufferedNotification>(maxItems)

    fun add(item: BufferedNotification, nowMs: Long = clockMs()) {
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            if (nowMs - item.postedAtMs > ttlMs) return
            entries.addLast(item)
            while (entries.size > maxItems) {
                entries.removeFirst()
            }
        }
    }

    fun recent(
        packageFilter: String? = null,
        sinceMinutes: Int? = null,
        limit: Int = DEFAULT_LIMIT,
        nowMs: Long = clockMs(),
    ): List<BufferedNotification> {
        val cleanPkg = packageFilter?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
        val cutoffMs = sinceMinutes?.let { mins ->
            val clamped = mins.coerceIn(1, MAX_WINDOW_MINUTES)
            nowMs - clamped * 60_000L
        }
        val clampedLimit = limit.coerceIn(1, maxItems)
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            val result = ArrayList<BufferedNotification>(minOf(entries.size, clampedLimit))
            val iter = entries.descendingIterator()
            while (iter.hasNext() && result.size < clampedLimit) {
                val item = iter.next()
                if (cutoffMs != null && item.postedAtMs < cutoffMs) continue
                if (cleanPkg != null && !matchesPackageFilter(item, cleanPkg)) continue
                result.add(item)
            }
            return result
        }
    }

    fun removeByPackage(packageName: String) {
        val clean = packageName.trim().lowercase(Locale.US)
        if (clean.isEmpty()) return
        synchronized(lock) {
            val iter = entries.iterator()
            while (iter.hasNext()) {
                if (iter.next().packageName.lowercase(Locale.US) == clean) {
                    iter.remove()
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    fun size(nowMs: Long = clockMs()): Int {
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            return entries.size
        }
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val iter = entries.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            if (nowMs - item.postedAtMs > ttlMs) {
                iter.remove()
            }
        }
    }

    private fun matchesPackageFilter(item: BufferedNotification, normalizedFilter: String): Boolean {
        val pkgLower = item.packageName.lowercase(Locale.US)
        val labelLower = item.appLabel.lowercase(Locale.US)
        return pkgLower == normalizedFilter || labelLower == normalizedFilter
    }

    companion object {
        const val MAX_ITEMS = 100
        const val TTL_MS = 24L * 60L * 60L * 1000L
        const val DEFAULT_LIMIT = 25
        const val MAX_WINDOW_MINUTES = 24 * 60
    }
}

/**
 * Strictly opt-in Android [NotificationListenerService] (disabled by default).
 *
 * Keeps incoming notifications strictly in RAM via [buffer], filters every notification
 * through [AmbientScreenSnapshotPolicy.evaluate], scrubs secrets with [SecretRedactor],
 * and dispatches matching alerts into [RoutineTriggerDispatcher.dispatchNotification].
 */
class AgyntNotificationListenerService : NotificationListenerService() {

    private var serviceScope: CoroutineScope? = null

    override fun onCreate() {
        super.onCreate()
        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        _isConnected.value = true
    }

    override fun onListenerDisconnected() {
        _isConnected.value = false
        buffer.clear()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        _isConnected.value = false
        buffer.clear()
        serviceScope?.cancel()
        serviceScope = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return

        val notification = sbn.notification ?: return
        val extras = notification.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val shortText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val text = bigText.ifBlank { shortText }
        val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        val postedAtMs = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        val appLabel = resolveAppLabel(pkg)

        val rawInput = RawNotificationInput(
            key = sbn.key.orEmpty(),
            packageName = pkg,
            appLabel = appLabel,
            title = title,
            text = text,
            subText = subText,
            postedAtMs = postedAtMs,
            isOngoing = sbn.isOngoing,
            flags = notification.flags,
            category = notification.category,
        )

        val scope = serviceScope ?: return
        scope.launch {
            processNotification(rawInput)
        }
    }

    private fun processNotification(rawInput: RawNotificationInput) {
        val app = applicationContext as? AgyntApp ?: return
        val enabled = PhoneToolGroup.NOTIFICATIONS in app.preferences.enabledToolGroups.value
        if (!enabled) {
            buffer.clear()
            return
        }
        val excludedPackages = app.preferences.ambientExcludedPackages.value
        val decision = NotificationIngestPolicy.evaluate(
            input = rawInput,
            notificationAccessEnabled = true,
            selfPackage = packageName,
            launcherPackages = resolveLauncherPackages(),
            userExcludedPackages = excludedPackages,
        )
        when (decision.disposition) {
            NotificationIngestDisposition.DENY_AND_PURGE_PACKAGE -> {
                buffer.removeByPackage(rawInput.packageName)
            }
            NotificationIngestDisposition.IGNORE -> Unit
            NotificationIngestDisposition.ACCEPT -> {
                val buffered = decision.buffered ?: return
                buffer.add(buffered)
                runCatching {
                    RoutineTriggerDispatcher.dispatchNotification(
                        context = app,
                        routineStore = app.routineStore,
                        packageName = buffered.packageName,
                        appLabel = buffered.appLabel,
                        title = buffered.title,
                        text = buffered.text,
                    )
                }
            }
        }
    }

    private fun resolveAppLabel(pkg: String): String = runCatching {
        val ai = packageManager.getApplicationInfo(pkg, 0)
        packageManager.getApplicationLabel(ai).toString().trim().takeIf { it.isNotEmpty() }
    }.getOrNull() ?: AmbientScreenSnapshotPolicy.fallbackAppLabel(pkg)

    private fun resolveLauncherPackages(): Set<String> = runCatching {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo?.packageName?.trim()?.lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()
    }.getOrDefault(emptySet())

    companion object {
        private const val SETTING_ENABLED_NOTIFICATION_LISTENERS = "enabled_notification_listeners"

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        val buffer: NotificationRingBuffer = NotificationRingBuffer()

        fun clearBuffer() {
            buffer.clear()
        }

        fun removePackageFromBuffer(packageName: String) {
            buffer.removeByPackage(packageName)
        }

        fun isEnabledInSettings(context: Context): Boolean {
            if (_isConnected.value) return true
            val enabledRaw = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    SETTING_ENABLED_NOTIFICATION_LISTENERS,
                )
            }.getOrNull().orEmpty()
            if (enabledRaw.isBlank()) return false
            val component = ComponentName(context, AgyntNotificationListenerService::class.java)
            val expected = component.flattenToString()
            val expectedShort = component.flattenToShortString()
            return enabledRaw.split(':').any { entry ->
                entry.equals(expected, ignoreCase = true) || entry.equals(expectedShort, ignoreCase = true)
            }
        }

        internal fun setConnectedForTesting(connected: Boolean) {
            _isConnected.value = connected
        }
    }
}
