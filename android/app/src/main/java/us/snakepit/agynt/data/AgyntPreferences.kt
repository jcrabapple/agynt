package us.snakepit.agynt.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import us.snakepit.agynt.backup.PortablePreferences
import us.snakepit.agynt.theme.AgyntThemePreset
import java.util.UUID

enum class PhoneToolGroup(
    val storageKey: String,
    val label: String,
    val description: String,
) {
    DEVICE_AND_NOTES("device_notes", "Device, Notes & Reminders", "Battery and network status, memory search, notes, reminders, and shared items"),
    WEB_RESEARCH("web_research", "Web Search & Fetch", "Search the web and read public web pages without leaving chat"),
    CLIPBOARD("clipboard", "Clipboard", "Read clipboard and copy text with your approval"),
    CALENDAR("calendar", "Calendar", "Read upcoming events and create new events with your approval"),
    ANDROID_INTENTS("intents", "Actions & Notifications", "Open links, draft emails or texts, and post notifications with your approval"),
    ACCESSIBILITY("accessibility", "Screen Automation", "Optional Accessibility Service to read the screen, open apps, and tap, type, or scroll with your approval"),
}

enum class WebSearchProvider(
    val storageKey: String,
    val label: String,
    val requiresApiKey: Boolean,
    val requiresBaseUrl: Boolean,
    val description: String,
) {
    DEFAULT_KEYLESS("default", "Default (Keyless)", false, false, "Works out of the box with no API key"),
    BRAVE("brave", "Brave", true, false, "Fast web index via Brave Search API"),
    TAVILY("tavily", "Tavily", true, false, "AI-optimized search via Tavily API"),
    EXA("exa", "Exa", true, false, "Neural & semantic search via Exa API"),
    SEARXNG("searxng", "SearXNG", false, true, "Self-hosted SearXNG endpoint"),
    ;

    companion object {
        fun fromStorage(raw: String?): WebSearchProvider =
            entries.firstOrNull { it.storageKey.equals(raw?.trim(), ignoreCase = true) }
                ?: DEFAULT_KEYLESS
    }
}

interface ThemePreferences {
    val themePreset: StateFlow<AgyntThemePreset>
    fun setThemePreset(preset: AgyntThemePreset)
}

interface RuntimePreferences {
    val keepaliveEnabled: StateFlow<Boolean>
    val idleTimeoutMinutes: StateFlow<Int>
    val hasCompletedPersonalization: StateFlow<Boolean>
    val cloudShareMemoryByDefault: StateFlow<Boolean>
    val autoDistillProjectSessions: StateFlow<Boolean>
    val cachedQuotaJson: StateFlow<String?>
    val cachedQuotaFetchedAt: StateFlow<String?>
    val hasPromptedNotifications: Boolean
    fun setKeepaliveEnabled(enabled: Boolean)
    fun setIdleTimeoutMinutes(minutes: Int)
    fun setPersonalizationCompleted(completed: Boolean)
    fun setCloudShareMemoryByDefault(enabled: Boolean)
    fun setAutoDistillProjectSessions(enabled: Boolean)
    fun saveQuotaSnapshot(rawJson: String, fetchedAtIso: String)
    fun markNotificationsPrompted()
}

interface ToolGroupPreferences {
    val enabledToolGroups: StateFlow<Set<PhoneToolGroup>>
    val ambientScreenCaptureEnabled: StateFlow<Boolean>
    val ambientExcludedPackages: StateFlow<Set<String>>
    fun setToolGroupEnabled(group: PhoneToolGroup, enabled: Boolean)
    fun setAmbientScreenCaptureEnabled(enabled: Boolean)
    fun addAmbientExcludedPackage(packageName: String): Boolean
    fun removeAmbientExcludedPackage(packageName: String)
}

interface PushPreferences {
    val ntfyEnabled: StateFlow<Boolean>
    val ntfyServerUrl: StateFlow<String>
    val ntfyTopic: StateFlow<String>
    val upEndpoint: StateFlow<String?>
    val upRegistrationError: StateFlow<String?>
    fun setNtfyConfig(enabled: Boolean, serverUrl: String, topic: String)
}

interface BackupPreferences {
    val webdavServerUrl: StateFlow<String>
    val webdavRemotePath: StateFlow<String>
    val webdavAutoSyncEnabled: StateFlow<Boolean>
    val webdavSyncIntervalHours: StateFlow<Int>
    val lastBackupSyncedAtMs: StateFlow<Long>
    fun setWebDavConfig(serverUrl: String, remotePath: String, autoSyncEnabled: Boolean, syncIntervalHours: Int)
    fun clearWebDavConfig()
    fun markBackupSynced(timestampMs: Long)
}

interface VoicePreferences {
    val voiceSpeed: StateFlow<Float>
    val voiceId: StateFlow<String?>
    fun setVoiceSpeed(speed: Float)
    fun setVoiceId(id: String?)
}

interface WebSearchPreferences {
    val webSearchProvider: StateFlow<WebSearchProvider>
    val webSearchSearxngUrl: StateFlow<String>
    fun setWebSearchConfig(provider: WebSearchProvider, searxngUrl: String)
}

class AgyntPreferences internal constructor(
    private val prefs: SharedPreferences,
) : ThemePreferences,
    RuntimePreferences,
    ToolGroupPreferences,
    PushPreferences,
    BackupPreferences,
    VoicePreferences,
    WebSearchPreferences {
    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    private val _themePreset = MutableStateFlow(readThemePreset())
    override val themePreset: StateFlow<AgyntThemePreset> = _themePreset.asStateFlow()

    private val _keepaliveEnabled = MutableStateFlow(prefs.getBoolean(KEY_KEEPALIVE, true))
    override val keepaliveEnabled: StateFlow<Boolean> = _keepaliveEnabled.asStateFlow()

    private val _idleTimeoutMinutes = MutableStateFlow(prefs.getInt(KEY_IDLE_MINUTES, DEFAULT_IDLE_MINUTES))
    override val idleTimeoutMinutes: StateFlow<Int> = _idleTimeoutMinutes.asStateFlow()

    private val _enabledToolGroups = MutableStateFlow(readEnabledToolGroups())
    override val enabledToolGroups: StateFlow<Set<PhoneToolGroup>> = _enabledToolGroups.asStateFlow()

    private val _ambientScreenCaptureEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_AMBIENT_SCREEN_CAPTURE_ENABLED, true),
    )
    override val ambientScreenCaptureEnabled: StateFlow<Boolean> = _ambientScreenCaptureEnabled.asStateFlow()

    private val _ambientExcludedPackages = MutableStateFlow(readAmbientExcludedPackages())
    override val ambientExcludedPackages: StateFlow<Set<String>> = _ambientExcludedPackages.asStateFlow()

    private val _ntfyEnabled = MutableStateFlow(prefs.getBoolean(KEY_NTFY_ENABLED, false))
    override val ntfyEnabled: StateFlow<Boolean> = _ntfyEnabled.asStateFlow()

    private val _ntfyServerUrl = MutableStateFlow(
        prefs.getString(KEY_NTFY_SERVER_URL, DEFAULT_NTFY_SERVER_URL) ?: DEFAULT_NTFY_SERVER_URL,
    )
    override val ntfyServerUrl: StateFlow<String> = _ntfyServerUrl.asStateFlow()

    private val _ntfyTopic = MutableStateFlow(prefs.getString(KEY_NTFY_TOPIC, "").orEmpty())
    override val ntfyTopic: StateFlow<String> = _ntfyTopic.asStateFlow()

    private val _upDistributorPackage = MutableStateFlow(prefs.getString(KEY_UP_DISTRIBUTOR, null))
    val upDistributorPackage: StateFlow<String?> = _upDistributorPackage.asStateFlow()

    private val _upEndpoint = MutableStateFlow(prefs.getString(KEY_UP_ENDPOINT, null))
    override val upEndpoint: StateFlow<String?> = _upEndpoint.asStateFlow()

    private val _upRegistrationError = MutableStateFlow(prefs.getString(KEY_UP_ERROR, null))
    override val upRegistrationError: StateFlow<String?> = _upRegistrationError.asStateFlow()

    val upAutoConfigDismissed: Boolean
        get() = prefs.getBoolean(KEY_UP_DISMISSED, false)

    private val _cachedQuotaJson = MutableStateFlow(prefs.getString(KEY_QUOTA_JSON, null))
    override val cachedQuotaJson: StateFlow<String?> = _cachedQuotaJson.asStateFlow()

    private val _cachedQuotaFetchedAt = MutableStateFlow(prefs.getString(KEY_QUOTA_FETCHED_AT, null))
    override val cachedQuotaFetchedAt: StateFlow<String?> = _cachedQuotaFetchedAt.asStateFlow()

    private val _quotaAutoSyncEnabled = MutableStateFlow(prefs.getBoolean(KEY_QUOTA_AUTO_SYNC, true))
    val quotaAutoSyncEnabled: StateFlow<Boolean> = _quotaAutoSyncEnabled.asStateFlow()

    private val _nextQuotaResetWakeupMs = MutableStateFlow(
        prefs.getLong(KEY_QUOTA_NEXT_WAKEUP_MS, 0L).takeIf { it > 0L },
    )
    val nextQuotaResetWakeupMs: StateFlow<Long?> = _nextQuotaResetWakeupMs.asStateFlow()

    private val _voiceSpeed = MutableStateFlow(prefs.getFloat(KEY_VOICE_SPEED, 1.0f).coerceIn(0.75f, 2.0f))
    override val voiceSpeed: StateFlow<Float> = _voiceSpeed.asStateFlow()

    private val _voiceId = MutableStateFlow(prefs.getString(KEY_VOICE_ID, null))
    override val voiceId: StateFlow<String?> = _voiceId.asStateFlow()

    private val _hasCompletedPersonalization = MutableStateFlow(
        prefs.getBoolean(KEY_PERSONALIZATION_COMPLETED, false),
    )
    override val hasCompletedPersonalization: StateFlow<Boolean> = _hasCompletedPersonalization.asStateFlow()

    private val _webdavServerUrl = MutableStateFlow(prefs.getString(KEY_WEBDAV_SERVER_URL, "").orEmpty())
    override val webdavServerUrl: StateFlow<String> = _webdavServerUrl.asStateFlow()

    private val _webdavRemotePath = MutableStateFlow(
        prefs.getString(KEY_WEBDAV_REMOTE_PATH, PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH)
            ?: PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH,
    )
    override val webdavRemotePath: StateFlow<String> = _webdavRemotePath.asStateFlow()

    private val _webdavAutoSyncEnabled = MutableStateFlow(prefs.getBoolean(KEY_WEBDAV_AUTO_SYNC, false))
    override val webdavAutoSyncEnabled: StateFlow<Boolean> = _webdavAutoSyncEnabled.asStateFlow()

    private val _webdavSyncIntervalHours = MutableStateFlow(
        prefs.getInt(KEY_WEBDAV_SYNC_INTERVAL_HOURS, PortablePreferences.DEFAULT_SYNC_INTERVAL_HOURS)
            .coerceAtLeast(1),
    )
    override val webdavSyncIntervalHours: StateFlow<Int> = _webdavSyncIntervalHours.asStateFlow()

    private val _lastBackupSyncedAtMs = MutableStateFlow(prefs.getLong(KEY_LAST_BACKUP_SYNCED_MS, 0L))
    override val lastBackupSyncedAtMs: StateFlow<Long> = _lastBackupSyncedAtMs.asStateFlow()

    private val _pendingDeferredBackup = MutableStateFlow(prefs.getBoolean(KEY_PENDING_DEFERRED_BACKUP, false))
    val pendingDeferredBackup: StateFlow<Boolean> = _pendingDeferredBackup.asStateFlow()

    private val _cloudShareMemoryByDefault = MutableStateFlow(
        prefs.getBoolean(KEY_CLOUD_SHARE_MEMORY, true),
    )
    override val cloudShareMemoryByDefault: StateFlow<Boolean> = _cloudShareMemoryByDefault.asStateFlow()

    private val _autoDistillProjectSessions = MutableStateFlow(
        prefs.getBoolean(KEY_AUTO_DISTILL_PROJECT_SESSIONS, false),
    )
    override val autoDistillProjectSessions: StateFlow<Boolean> = _autoDistillProjectSessions.asStateFlow()

    private val _webSearchProvider = MutableStateFlow(
        WebSearchProvider.fromStorage(prefs.getString(KEY_WEB_SEARCH_PROVIDER, null)),
    )
    override val webSearchProvider: StateFlow<WebSearchProvider> = _webSearchProvider.asStateFlow()

    private val _webSearchSearxngUrl = MutableStateFlow(
        prefs.getString(KEY_WEB_SEARCH_SEARXNG_URL, "").orEmpty(),
    )
    override val webSearchSearxngUrl: StateFlow<String> = _webSearchSearxngUrl.asStateFlow()

    override fun setThemePreset(preset: AgyntThemePreset) {
        prefs.edit().putString(KEY_THEME, preset.storageValue).apply()
        _themePreset.value = preset
    }

    override fun setKeepaliveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEPALIVE, enabled).apply()
        _keepaliveEnabled.value = enabled
    }

    override fun setIdleTimeoutMinutes(minutes: Int) {
        val clamped = minutes.coerceAtLeast(0)
        prefs.edit().putInt(KEY_IDLE_MINUTES, clamped).apply()
        _idleTimeoutMinutes.value = clamped
    }

    override fun setToolGroupEnabled(group: PhoneToolGroup, enabled: Boolean) {
        val updated = _enabledToolGroups.value.toMutableSet()
        if (enabled) updated.add(group) else updated.remove(group)
        prefs.edit().putStringSet(KEY_TOOL_GROUPS, updated.map { it.storageKey }.toSet()).apply()
        _enabledToolGroups.value = updated
    }

    override fun setAmbientScreenCaptureEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AMBIENT_SCREEN_CAPTURE_ENABLED, enabled).apply()
        _ambientScreenCaptureEnabled.value = enabled
    }

    override fun addAmbientExcludedPackage(packageName: String): Boolean {
        val clean = packageName.trim().lowercase(java.util.Locale.US)
        if (!us.snakepit.agynt.accessibility.AndroidPackageNameValidator.isValid(clean)) {
            return false
        }
        val updated = _ambientExcludedPackages.value + clean
        prefs.edit().putStringSet(KEY_AMBIENT_EXCLUDED_PACKAGES, updated).apply()
        _ambientExcludedPackages.value = updated
        return true
    }

    override fun removeAmbientExcludedPackage(packageName: String) {
        val clean = packageName.trim().lowercase(java.util.Locale.US)
        val updated = _ambientExcludedPackages.value - clean
        prefs.edit().putStringSet(KEY_AMBIENT_EXCLUDED_PACKAGES, updated).apply()
        _ambientExcludedPackages.value = updated
    }

    override fun setNtfyConfig(enabled: Boolean, serverUrl: String, topic: String) {
        val cleanUrl = serverUrl.trim().trimEnd('/').ifEmpty { DEFAULT_NTFY_SERVER_URL }
        val cleanTopic = topic.trim().trim('/')
        prefs.edit()
            .putBoolean(KEY_NTFY_ENABLED, enabled)
            .putString(KEY_NTFY_SERVER_URL, cleanUrl)
            .putString(KEY_NTFY_TOPIC, cleanTopic)
            .apply()
        _ntfyEnabled.value = enabled
        _ntfyServerUrl.value = cleanUrl
        _ntfyTopic.value = cleanTopic
    }

    fun getUpToken(): String? = prefs.getString(KEY_UP_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun getOrCreateUpToken(): String {
        getUpToken()?.let { return it }
        val created = "agynt_${UUID.randomUUID()}"
        prefs.edit().putString(KEY_UP_TOKEN, created).apply()
        return created
    }

    fun setUpPendingRegistration(distributorPackage: String) {
        prefs.edit()
            .putString(KEY_UP_DISTRIBUTOR, distributorPackage)
            .remove(KEY_UP_ERROR)
            .putBoolean(KEY_UP_DISMISSED, false)
            .apply()
        _upDistributorPackage.value = distributorPackage
        _upRegistrationError.value = null
    }

    fun saveUpEndpoint(endpoint: String, serverUrl: String, topic: String) {
        val cleanEndpoint = endpoint.trim()
        val cleanUrl = serverUrl.trim().trimEnd('/').ifEmpty { DEFAULT_NTFY_SERVER_URL }
        val cleanTopic = topic.trim().trim('/')
        prefs.edit()
            .putString(KEY_UP_ENDPOINT, cleanEndpoint)
            .putString(KEY_NTFY_SERVER_URL, cleanUrl)
            .putString(KEY_NTFY_TOPIC, cleanTopic)
            .putBoolean(KEY_NTFY_ENABLED, true)
            .remove(KEY_UP_ERROR)
            .apply()
        _upEndpoint.value = cleanEndpoint
        _ntfyServerUrl.value = cleanUrl
        _ntfyTopic.value = cleanTopic
        _ntfyEnabled.value = true
        _upRegistrationError.value = null
    }

    fun setUpRegistrationError(error: String) {
        val clean = error.trim().ifEmpty { "UnifiedPush registration failed." }
        prefs.edit().putString(KEY_UP_ERROR, clean).apply()
        _upRegistrationError.value = clean
    }

    fun clearUpRegistration(dismissAutoConfig: Boolean) {
        val editor = prefs.edit()
            .remove(KEY_UP_ENDPOINT)
            .remove(KEY_UP_DISTRIBUTOR)
            .remove(KEY_UP_ERROR)
            .putBoolean(KEY_NTFY_ENABLED, false)
            .putBoolean(KEY_UP_DISMISSED, dismissAutoConfig)
        if (dismissAutoConfig) {
            editor.remove(KEY_UP_TOKEN)
        }
        editor.apply()
        _upEndpoint.value = null
        _upDistributorPackage.value = null
        _upRegistrationError.value = null
        _ntfyEnabled.value = false
    }

    override fun saveQuotaSnapshot(rawJson: String, fetchedAtIso: String) {
        prefs.edit()
            .putString(KEY_QUOTA_JSON, rawJson)
            .putString(KEY_QUOTA_FETCHED_AT, fetchedAtIso)
            .apply()
        _cachedQuotaJson.value = rawJson
        _cachedQuotaFetchedAt.value = fetchedAtIso
    }

    fun setQuotaAutoSyncEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QUOTA_AUTO_SYNC, enabled).apply()
        _quotaAutoSyncEnabled.value = enabled
    }

    fun setNextQuotaResetWakeupMs(wakeupMs: Long?) {
        val clean = wakeupMs?.takeIf { it > 0L }
        val editor = prefs.edit()
        if (clean != null) {
            editor.putLong(KEY_QUOTA_NEXT_WAKEUP_MS, clean)
        } else {
            editor.remove(KEY_QUOTA_NEXT_WAKEUP_MS)
        }
        editor.apply()
        _nextQuotaResetWakeupMs.value = clean
    }

    override fun setVoiceSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 2.0f)
        prefs.edit().putFloat(KEY_VOICE_SPEED, clamped).apply()
        _voiceSpeed.value = clamped
    }

    override fun setVoiceId(id: String?) {
        prefs.edit().putString(KEY_VOICE_ID, id).apply()
        _voiceId.value = id
    }

    override var hasPromptedNotifications: Boolean
        get() = prefs.getBoolean(KEY_PROMPTED_NOTIFICATIONS, false)
        private set(value) {
            prefs.edit().putBoolean(KEY_PROMPTED_NOTIFICATIONS, value).apply()
        }

    override fun markNotificationsPrompted() {
        hasPromptedNotifications = true
    }

    override fun setPersonalizationCompleted(completed: Boolean) {
        prefs.edit().putBoolean(KEY_PERSONALIZATION_COMPLETED, completed).apply()
        _hasCompletedPersonalization.value = completed
    }

    override fun setWebDavConfig(
        serverUrl: String,
        remotePath: String,
        autoSyncEnabled: Boolean,
        syncIntervalHours: Int,
    ) {
        val cleanUrl = serverUrl.trim().trimEnd('/')
        val cleanPath = remotePath.trim().trim('/').ifEmpty { PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH }
        val cleanInterval = syncIntervalHours.coerceAtLeast(1)
        prefs.edit()
            .putString(KEY_WEBDAV_SERVER_URL, cleanUrl)
            .putString(KEY_WEBDAV_REMOTE_PATH, cleanPath)
            .putBoolean(KEY_WEBDAV_AUTO_SYNC, autoSyncEnabled)
            .putInt(KEY_WEBDAV_SYNC_INTERVAL_HOURS, cleanInterval)
            .apply()
        _webdavServerUrl.value = cleanUrl
        _webdavRemotePath.value = cleanPath
        _webdavAutoSyncEnabled.value = autoSyncEnabled
        _webdavSyncIntervalHours.value = cleanInterval
    }

    override fun clearWebDavConfig() {
        val defaultPath = PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH
        val defaultInterval = PortablePreferences.DEFAULT_SYNC_INTERVAL_HOURS
        prefs.edit()
            .remove(KEY_WEBDAV_SERVER_URL)
            .remove(KEY_WEBDAV_REMOTE_PATH)
            .putBoolean(KEY_WEBDAV_AUTO_SYNC, false)
            .putInt(KEY_WEBDAV_SYNC_INTERVAL_HOURS, defaultInterval)
            .remove(KEY_LAST_BACKUP_SYNCED_MS)
            .remove(KEY_PENDING_DEFERRED_BACKUP)
            .apply()
        _webdavServerUrl.value = ""
        _webdavRemotePath.value = defaultPath
        _webdavAutoSyncEnabled.value = false
        _webdavSyncIntervalHours.value = defaultInterval
        _lastBackupSyncedAtMs.value = 0L
        _pendingDeferredBackup.value = false
    }

    override fun markBackupSynced(timestampMs: Long) {
        prefs.edit()
            .putLong(KEY_LAST_BACKUP_SYNCED_MS, timestampMs)
            .putBoolean(KEY_PENDING_DEFERRED_BACKUP, false)
            .apply()
        _lastBackupSyncedAtMs.value = timestampMs
        _pendingDeferredBackup.value = false
    }

    fun setPendingDeferredBackup(pending: Boolean) {
        prefs.edit().putBoolean(KEY_PENDING_DEFERRED_BACKUP, pending).apply()
        _pendingDeferredBackup.value = pending
    }

    override fun setCloudShareMemoryByDefault(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CLOUD_SHARE_MEMORY, enabled).apply()
        _cloudShareMemoryByDefault.value = enabled
    }

    override fun setAutoDistillProjectSessions(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_DISTILL_PROJECT_SESSIONS, enabled).apply()
        _autoDistillProjectSessions.value = enabled
    }

    override fun setWebSearchConfig(provider: WebSearchProvider, searxngUrl: String) {
        val cleanUrl = searxngUrl.trim().trimEnd('/')
        prefs.edit()
            .putString(KEY_WEB_SEARCH_PROVIDER, provider.storageKey)
            .putString(KEY_WEB_SEARCH_SEARXNG_URL, cleanUrl)
            .apply()
        _webSearchProvider.value = provider
        _webSearchSearxngUrl.value = cleanUrl
    }

    /**
     * Exports only portable user settings. Excludes device-specific UnifiedPush
     * registration tokens/endpoints/errors, transient quota caches, and one-time prompt flags.
     */
    fun exportPortablePreferences(): PortablePreferences = PortablePreferences(
        themePreset = _themePreset.value.storageValue,
        keepaliveEnabled = _keepaliveEnabled.value,
        idleTimeoutMinutes = _idleTimeoutMinutes.value,
        enabledToolGroups = _enabledToolGroups.value.map { it.storageKey }.sorted(),
        ntfyEnabled = _ntfyEnabled.value,
        ntfyServerUrl = _ntfyServerUrl.value,
        ntfyTopic = _ntfyTopic.value,
        voiceSpeed = _voiceSpeed.value,
        voiceId = _voiceId.value,
        webdavServerUrl = _webdavServerUrl.value,
        webdavRemotePath = _webdavRemotePath.value,
        webdavAutoSyncEnabled = _webdavAutoSyncEnabled.value,
        webdavSyncIntervalHours = _webdavSyncIntervalHours.value,
    )

    /**
     * Applies portable settings from a backup without touching device-bound
     * UnifiedPush registration tokens/endpoints or local quota caches.
     */
    fun applyPortablePreferences(portable: PortablePreferences) {
        val preset = AgyntThemePreset.entries.firstOrNull { it.storageValue == portable.themePreset }
            ?: AgyntThemePreset.OBSIDIAN
        val clampedIdle = portable.idleTimeoutMinutes.coerceAtLeast(0)
        val restoredGroups = portable.enabledToolGroups
            .mapNotNull { key -> PhoneToolGroup.entries.firstOrNull { it.storageKey == key } }
            .toSet()
        val cleanNtfyUrl = portable.ntfyServerUrl.trim().trimEnd('/').ifEmpty { DEFAULT_NTFY_SERVER_URL }
        val cleanNtfyTopic = portable.ntfyTopic.trim().trim('/')
        val clampedVoiceSpeed = portable.voiceSpeed.coerceIn(0.75f, 2.0f)
        val cleanWebdavUrl = portable.webdavServerUrl.trim().trimEnd('/')
        val cleanWebdavPath = portable.webdavRemotePath.trim().trim('/').ifEmpty { PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH }
        val clampedSyncInterval = portable.webdavSyncIntervalHours.coerceAtLeast(1)

        prefs.edit()
            .putString(KEY_THEME, preset.storageValue)
            .putBoolean(KEY_KEEPALIVE, portable.keepaliveEnabled)
            .putInt(KEY_IDLE_MINUTES, clampedIdle)
            .putStringSet(KEY_TOOL_GROUPS, restoredGroups.map { it.storageKey }.toSet())
            .putBoolean(KEY_NTFY_ENABLED, portable.ntfyEnabled)
            .putString(KEY_NTFY_SERVER_URL, cleanNtfyUrl)
            .putString(KEY_NTFY_TOPIC, cleanNtfyTopic)
            .putFloat(KEY_VOICE_SPEED, clampedVoiceSpeed)
            .putString(KEY_VOICE_ID, portable.voiceId)
            .putString(KEY_WEBDAV_SERVER_URL, cleanWebdavUrl)
            .putString(KEY_WEBDAV_REMOTE_PATH, cleanWebdavPath)
            .putBoolean(KEY_WEBDAV_AUTO_SYNC, portable.webdavAutoSyncEnabled)
            .putInt(KEY_WEBDAV_SYNC_INTERVAL_HOURS, clampedSyncInterval)
            .apply()

        _themePreset.value = preset
        _keepaliveEnabled.value = portable.keepaliveEnabled
        _idleTimeoutMinutes.value = clampedIdle
        _enabledToolGroups.value = restoredGroups
        _ntfyEnabled.value = portable.ntfyEnabled
        _ntfyServerUrl.value = cleanNtfyUrl
        _ntfyTopic.value = cleanNtfyTopic
        _voiceSpeed.value = clampedVoiceSpeed
        _voiceId.value = portable.voiceId
        _webdavServerUrl.value = cleanWebdavUrl
        _webdavRemotePath.value = cleanWebdavPath
        _webdavAutoSyncEnabled.value = portable.webdavAutoSyncEnabled
        _webdavSyncIntervalHours.value = clampedSyncInterval
    }

    private fun readEnabledToolGroups(): Set<PhoneToolGroup> {
        val raw = prefs.getStringSet(KEY_TOOL_GROUPS, null) ?: return DEFAULT_TOOL_GROUPS
        return raw.mapNotNull { key -> PhoneToolGroup.entries.firstOrNull { it.storageKey == key } }.toSet()
    }

    private fun readAmbientExcludedPackages(): Set<String> {
        val raw = prefs.getStringSet(KEY_AMBIENT_EXCLUDED_PACKAGES, null) ?: return emptySet()
        return raw.mapNotNull { pkg ->
            val clean = pkg.trim().lowercase(java.util.Locale.US)
            clean.takeIf { us.snakepit.agynt.accessibility.AndroidPackageNameValidator.isValid(it) }
        }.toSet()
    }

    private fun readThemePreset(): AgyntThemePreset {
        val raw = prefs.getString(KEY_THEME, AgyntThemePreset.OBSIDIAN.storageValue)
        return AgyntThemePreset.entries.firstOrNull { it.storageValue == raw }
            ?: AgyntThemePreset.OBSIDIAN
    }

    companion object {
        private const val PREFS_NAME = "agynt_prefs"
        private const val KEY_THEME = "theme_preset"
        private const val KEY_KEEPALIVE = "keepalive_enabled"
        private const val KEY_IDLE_MINUTES = "idle_timeout_minutes"
        private const val KEY_TOOL_GROUPS = "enabled_phone_tool_groups"
        private const val KEY_AMBIENT_SCREEN_CAPTURE_ENABLED = "ambient_screen_capture_enabled"
        private const val KEY_AMBIENT_EXCLUDED_PACKAGES = "ambient_excluded_packages"
        private const val KEY_PROMPTED_NOTIFICATIONS = "has_prompted_notifications"
        private const val KEY_PERSONALIZATION_COMPLETED = "has_completed_personalization"
        private const val KEY_NTFY_ENABLED = "ntfy_enabled"
        private const val KEY_NTFY_SERVER_URL = "ntfy_server_url"
        private const val KEY_NTFY_TOPIC = "ntfy_topic"
        private const val KEY_UP_DISTRIBUTOR = "up_distributor_package"
        private const val KEY_UP_ENDPOINT = "up_endpoint"
        private const val KEY_UP_TOKEN = "up_token"
        private const val KEY_UP_ERROR = "up_registration_error"
        private const val KEY_UP_DISMISSED = "up_auto_config_dismissed"
        private const val KEY_QUOTA_JSON = "cached_quota_json"
        private const val KEY_QUOTA_FETCHED_AT = "cached_quota_fetched_at"
        private const val KEY_QUOTA_AUTO_SYNC = "quota_auto_sync_enabled"
        private const val KEY_QUOTA_NEXT_WAKEUP_MS = "quota_next_reset_wakeup_ms"
        private const val KEY_VOICE_SPEED = "voice_speed"
        private const val KEY_VOICE_ID = "voice_id"
        private const val KEY_WEBDAV_SERVER_URL = "webdav_server_url"
        private const val KEY_WEBDAV_REMOTE_PATH = "webdav_remote_path"
        private const val KEY_WEBDAV_AUTO_SYNC = "webdav_auto_sync_enabled"
        private const val KEY_WEBDAV_SYNC_INTERVAL_HOURS = "webdav_sync_interval_hours"
        private const val KEY_LAST_BACKUP_SYNCED_MS = "last_backup_synced_ms"
        private const val KEY_PENDING_DEFERRED_BACKUP = "webdav_pending_deferred_backup"
        private const val KEY_CLOUD_SHARE_MEMORY = "cloud_share_memory_by_default"
        private const val KEY_AUTO_DISTILL_PROJECT_SESSIONS = "auto_distill_project_sessions"
        private const val KEY_WEB_SEARCH_PROVIDER = "web_search_provider"
        private const val KEY_WEB_SEARCH_SEARXNG_URL = "web_search_searxng_url"
        const val DEFAULT_IDLE_MINUTES = 10
        const val DEFAULT_NTFY_SERVER_URL = "https://ntfy.sh"
        const val NTFY_VAULT_KEY_REF = "ntfy_bearer_token"
        const val WEBDAV_VAULT_KEY_REF = "webdav_credentials"
        const val BACKUP_PASSPHRASE_VAULT_KEY_REF = "backup_passphrase"
        const val WEB_SEARCH_VAULT_KEY_REF_PREFIX = "web_search_api_key_"

        fun webSearchVaultKeyRef(provider: WebSearchProvider): String =
            "$WEB_SEARCH_VAULT_KEY_REF_PREFIX${provider.storageKey}"

        val DEFAULT_TOOL_GROUPS: Set<PhoneToolGroup> = setOf(
            PhoneToolGroup.DEVICE_AND_NOTES,
            PhoneToolGroup.WEB_RESEARCH,
            PhoneToolGroup.CLIPBOARD,
            PhoneToolGroup.ANDROID_INTENTS,
        )
    }
}
