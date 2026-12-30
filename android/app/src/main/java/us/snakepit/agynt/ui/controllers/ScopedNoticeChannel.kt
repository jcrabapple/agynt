package us.snakepit.agynt.ui.controllers

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class NoticeScope {
    CHAT,
    PROJECTS,
    MIND,
    BACKUP,
    GLOBAL,
}

enum class NoticeSeverity {
    INFO,
    SUCCESS,
    WARNING,
    ERROR,
}

data class ScopedUiNotice(
    val id: Long,
    val scope: NoticeScope,
    val severity: NoticeSeverity,
    val message: String,
)

/**
 * Separates UI status vs error notices by feature scope so concurrent operations across
 * Chat, Projects, Mind, and Backup do not silently clobber each other, and prevents
 * low-severity info messages from overwriting active error banners within a scope.
 */
class ScopedNoticeChannel {
    private val seq = AtomicLong(0L)

    private val _chatNotice = MutableStateFlow<ScopedUiNotice?>(null)
    val chatNotice: StateFlow<ScopedUiNotice?> = _chatNotice.asStateFlow()

    private val _projectsNotice = MutableStateFlow<ScopedUiNotice?>(null)
    val projectsNotice: StateFlow<ScopedUiNotice?> = _projectsNotice.asStateFlow()

    private val _mindNotice = MutableStateFlow<ScopedUiNotice?>(null)
    val mindNotice: StateFlow<ScopedUiNotice?> = _mindNotice.asStateFlow()

    private val _backupNotice = MutableStateFlow<ScopedUiNotice?>(null)
    val backupNotice: StateFlow<ScopedUiNotice?> = _backupNotice.asStateFlow()

    private val _legacyStatusMessage = MutableStateFlow<String?>(null)
    val legacyStatusMessage: StateFlow<String?> = _legacyStatusMessage.asStateFlow()
    private var legacyStatusSeverity: NoticeSeverity = NoticeSeverity.INFO
    private var legacyStatusScope: NoticeScope? = null

    private val _events = MutableSharedFlow<ScopedUiNotice>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<ScopedUiNotice> = _events.asSharedFlow()

    fun emit(
        scope: NoticeScope,
        message: String?,
        severity: NoticeSeverity? = null,
    ) {
        val clean = message?.trim()?.takeIf { it.isNotEmpty() }
        if (clean == null) {
            clear(scope)
            return
        }
        val resolvedSeverity = severity ?: inferSeverity(clean)
        val notice = ScopedUiNotice(
            id = seq.incrementAndGet(),
            scope = scope,
            severity = resolvedSeverity,
            message = clean,
        )
        _events.tryEmit(notice)

        val targetFlow = flowFor(scope)
        val current = targetFlow.value
        val shouldReplaceScoped = current == null ||
            current.severity != NoticeSeverity.ERROR ||
            resolvedSeverity == NoticeSeverity.ERROR
        if (shouldReplaceScoped) {
            targetFlow.value = notice
        }
        if (scope == NoticeScope.BACKUP) {
            val mindCurrent = _mindNotice.value
            if (mindCurrent == null || mindCurrent.severity != NoticeSeverity.ERROR || resolvedSeverity == NoticeSeverity.ERROR) {
                _mindNotice.value = notice
            }
        }

        val currentLegacy = _legacyStatusMessage.value
        val shouldReplaceLegacy = currentLegacy == null ||
            legacyStatusSeverity != NoticeSeverity.ERROR ||
            resolvedSeverity == NoticeSeverity.ERROR
        if (shouldReplaceLegacy) {
            _legacyStatusMessage.value = clean
            legacyStatusSeverity = resolvedSeverity
            legacyStatusScope = scope
        }
    }

    fun clear(scope: NoticeScope) {
        val prev = flowFor(scope).value
        flowFor(scope).value = null
        if (scope == NoticeScope.BACKUP && _mindNotice.value?.scope == NoticeScope.BACKUP) {
            _mindNotice.value = null
        }
        if (legacyStatusScope == scope || (prev != null && _legacyStatusMessage.value == prev.message)) {
            _legacyStatusMessage.value = null
            legacyStatusSeverity = NoticeSeverity.INFO
            legacyStatusScope = null
        }
    }

    fun clearLegacyStatus(activeScope: NoticeScope? = null) {
        _legacyStatusMessage.value = null
        legacyStatusSeverity = NoticeSeverity.INFO
        legacyStatusScope = null
        if (activeScope != null) {
            flowFor(activeScope).value = null
        }
    }

    fun clearAll() {
        _chatNotice.value = null
        _projectsNotice.value = null
        _mindNotice.value = null
        _backupNotice.value = null
        _legacyStatusMessage.value = null
        legacyStatusSeverity = NoticeSeverity.INFO
        legacyStatusScope = null
    }

    private fun flowFor(scope: NoticeScope): MutableStateFlow<ScopedUiNotice?> = when (scope) {
        NoticeScope.CHAT -> _chatNotice
        NoticeScope.PROJECTS -> _projectsNotice
        NoticeScope.MIND -> _mindNotice
        NoticeScope.BACKUP -> _backupNotice
        NoticeScope.GLOBAL -> _mindNotice
    }

    companion object {
        fun inferSeverity(message: String): NoticeSeverity {
            val lower = message.trim().lowercase(Locale.US)
            val isError = lower.contains("failed") ||
                lower.contains("error") ||
                lower.contains("could not") ||
                lower.contains("couldn't") ||
                lower.contains("unable") ||
                lower.contains("missing") ||
                lower.contains("not found") ||
                lower.contains("denied") ||
                lower.contains("no longer exists") ||
                lower.contains("incorrect") ||
                lower.contains("invalid") ||
                lower.contains("reserved") ||
                lower.contains("already exists") ||
                lower.contains("finish or stop") ||
                lower.contains("exited ") ||
                lower.startsWith("enter ") ||
                lower.startsWith("select ")
            if (isError) return NoticeSeverity.ERROR

            val isWarning = lower.contains("cancelled") ||
                lower.contains("canceled") ||
                lower.contains("skipped") ||
                lower.contains("no ntfy") ||
                lower.contains("not detected") ||
                lower.contains("no preceding")
            if (isWarning) return NoticeSeverity.WARNING

            val isSuccess = lower.startsWith("saved") ||
                lower.startsWith("added") ||
                lower.startsWith("created") ||
                lower.startsWith("updated") ||
                lower.startsWith("verified") ||
                lower.startsWith("imported") ||
                lower.startsWith("exported") ||
                lower.startsWith("pruned") ||
                lower.startsWith("merged") ||
                lower.startsWith("restored") ||
                lower.startsWith("rolled back") ||
                lower.startsWith("forked") ||
                lower.startsWith("deleted") ||
                lower.startsWith("removed") ||
                lower.startsWith("pinned") ||
                lower.startsWith("duplicated") ||
                lower.startsWith("enabled") ||
                lower.startsWith("disabled") ||
                lower.startsWith("forgot") ||
                lower.startsWith("disconnected") ||
                lower.endsWith("ready.") ||
                lower.contains("succeeded") ||
                lower.contains("compacted") ||
                lower.contains("refreshed") ||
                lower.contains("revoked") ||
                lower.contains("reloaded") ||
                lower.contains("put to sleep")
            return if (isSuccess) NoticeSeverity.SUCCESS else NoticeSeverity.INFO
        }
    }
}
