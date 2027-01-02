package us.snakepit.agynt.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import us.snakepit.agynt.backup.CloudBackupProviderType
import us.snakepit.agynt.backup.PortablePreferences
import us.snakepit.agynt.theme.AgyntFontScale
import us.snakepit.agynt.theme.AgyntThemeMode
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
    val themeMode: StateFlow<AgyntThemeMode>
    val amoledDarkEnabled: StateFlow<Boolean>
    val dynamicColorEnabled: StateFlow<Boolean>
    val chatFontScale: StateFlow<Float>
    val codeFontScale: StateFlow<Float>
    fun setThemePreset(preset: AgyntThemePreset)
    fun setThemeMode(mode: AgyntThemeMode)
    fun setAmoledDarkEnabled(enabled: Boolean)
    fun setDynamicColorEnabled(enabled: Boolean)
    fun setChatFontScale(scale: Float)
    fun setCodeFontScale(scale: Float)
    fun resetAppearanceDefaults()
}

interface RuntimePreferences {
    val keepaliveEnabled: StateFlow<Boolean>
    val idleTimeoutMinutes: StateFlow<Int>
    val hasCompletedPersonalization: StateFlow<Boolean>
    val cloudShareMemoryByDefault: StateFlow<Boolean>
    val autoDistillProjectSessions: StateFlow<Boolean>
    val cachedQuotaJson: StateFlow<String?>
    val cachedQuotaFetchedAt: StateFlow<String?>
    val cachedModelOptionsJson: StateFlow<String?>
    val hasPromptedNotifications: Boolean
    fun setKeepaliveEnabled(enabled: Boolean)
    fun setIdleTimeoutMinutes(minutes: Int)
    fun setPersonalizationCompleted(completed: Boolean)
    fun setCloudShareMemoryByDefault(enabled: Boolean)
    fun setAutoDistillProjectSessions(enabled: Boolean)
    fun saveQuotaSnapshot(rawJson: String, fetchedAtIso: String)
    fun saveCachedModelOptions(rawJson: String)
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
    val backupProvider: StateFlow<CloudBackupProviderType>
    val webdavServerUrl: StateFlow<String>
    val webdavRemotePath: StateFlow<String>
    val webdavAutoSyncEnabled: StateFlow<Boolean>
    val webdavSyncIntervalHours: StateFlow<Int>
    val s3EndpointUrl: StateFlow<String>
    val s3Bucket: StateFlow<String>
    val s3Region: StateFlow<String>
    val s3Prefix: StateFlow<String>
    val lastBackupSyncedAtMs: StateFlow<Long>
    fun setBackupProvider(provider: CloudBackupProviderType)
    fun setWebDavConfig(serverUrl: String, remotePath: String, autoSyncEnabled: Boolean, syncIntervalHours: Int)
    fun clearWebDavConfig()
    fun setS3Config(
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        autoSyncEnabled: Boolean,
        syncIntervalHours: Int,
    )
    fun clearS3Config()
    fun hasConfiguredCloudBackupEndpoint(): Boolean
    fun markBackupSynced(timestampMs: Long)
}

interface VoicePreferences {
    val voiceSpeed: StateFlow<Float>
    val voiceId: StateFlow<String?>
    val voiceScreenOffCockpitEnabled: StateFlow<Boolean>
    fun setVoiceSpeed(speed: Float)
    fun setVoiceId(id: String?)
    fun setVoiceScreenOffCockpitEnabled(enabled: Boolean)
}

interface WebSearchPreferences {
    val webSearchProvider: StateFlow<WebSearchProvider>
    val webSearchSearxngUrl: StateFlow<String>
    fun setWebSearchConfig(provider: WebSearchProvider, searxngUrl: String)
}

class AgyntPreferences private constructor(
    private val prefsProvider: () -> SharedPreferences,
    private val onDiskOpen: ((Thread) -> Unit)? = null,
    hydrateImmediately: Boolean = false,
) : ThemePreferences,
    RuntimePreferences,
    ToolGroupPreferences,
    PushPreferences,
    BackupPreferences,
    VoicePreferences,
    WebSearchPreferences {
    internal constructor(prefs: SharedPreferences) : this(
        prefsProvider = { prefs },
        onDiskOpen = null,
        hydrateImmediately = true,
    )

    constructor(context: Context) : this(
        context = context,
        onDiskOpen = null,
    )

    internal constructor(
        context: Context,
        onDiskOpen: ((Thread) -> Unit)?,
    ) : this(
        prefsProvider = { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) },
        onDiskOpen = onDiskOpen,
        hydrateImmediately = false,
    )

    private val hydrateLock = Any()
    private val stateLock = Any()

    @Volatile
    private var openedPrefs: SharedPreferences? = null

    @Volatile
    private var hydrated: Boolean = false

    private val dirtyKeysBeforeHydrate = mutableSetOf<String>()
    private val pendingWritesBeforeHydrate = mutableListOf<(SharedPreferences.Editor) -> Unit>()

    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    private val _themePreset = MutableStateFlow(AgyntThemePreset.OBSIDIAN)
    private val themePresetFlow: StateFlow<AgyntThemePreset> = _themePreset.asStateFlow()
    override val themePreset: StateFlow<AgyntThemePreset>
        get() {
            ensureHydratedIfBackground()
            return themePresetFlow
        }

    private val _themeMode = MutableStateFlow(AgyntThemeMode.SYSTEM)
    private val themeModeFlow: StateFlow<AgyntThemeMode> = _themeMode.asStateFlow()
    override val themeMode: StateFlow<AgyntThemeMode>
        get() {
            ensureHydratedIfBackground()
            return themeModeFlow
        }

    private val _amoledDarkEnabled = MutableStateFlow(false)
    private val amoledDarkEnabledFlow: StateFlow<Boolean> = _amoledDarkEnabled.asStateFlow()
    override val amoledDarkEnabled: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return amoledDarkEnabledFlow
        }

    private val _dynamicColorEnabled = MutableStateFlow(false)
    private val dynamicColorEnabledFlow: StateFlow<Boolean> = _dynamicColorEnabled.asStateFlow()
    override val dynamicColorEnabled: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return dynamicColorEnabledFlow
        }

    private val _chatFontScale = MutableStateFlow(AgyntFontScale.DEFAULT_CHAT_SCALE)
    private val chatFontScaleFlow: StateFlow<Float> = _chatFontScale.asStateFlow()
    override val chatFontScale: StateFlow<Float>
        get() {
            ensureHydratedIfBackground()
            return chatFontScaleFlow
        }

    private val _codeFontScale = MutableStateFlow(AgyntFontScale.DEFAULT_CODE_SCALE)
    private val codeFontScaleFlow: StateFlow<Float> = _codeFontScale.asStateFlow()
    override val codeFontScale: StateFlow<Float>
        get() {
            ensureHydratedIfBackground()
            return codeFontScaleFlow
        }

    private val _keepaliveEnabled = MutableStateFlow(true)
    private val keepaliveEnabledFlow: StateFlow<Boolean> = _keepaliveEnabled.asStateFlow()
    override val keepaliveEnabled: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return keepaliveEnabledFlow
        }

    private val _idleTimeoutMinutes = MutableStateFlow(DEFAULT_IDLE_MINUTES)
    private val idleTimeoutMinutesFlow: StateFlow<Int> = _idleTimeoutMinutes.asStateFlow()
    override val idleTimeoutMinutes: StateFlow<Int>
        get() {
            ensureHydratedIfBackground()
            return idleTimeoutMinutesFlow
        }

    private val _enabledToolGroups = MutableStateFlow(DEFAULT_TOOL_GROUPS)
    private val enabledToolGroupsFlow: StateFlow<Set<PhoneToolGroup>> = _enabledToolGroups.asStateFlow()
    override val enabledToolGroups: StateFlow<Set<PhoneToolGroup>>
        get() {
            ensureHydratedIfBackground()
            return enabledToolGroupsFlow
        }

    private val _ambientScreenCaptureEnabled = MutableStateFlow(true)
    private val ambientScreenCaptureEnabledFlow: StateFlow<Boolean> = _ambientScreenCaptureEnabled.asStateFlow()
    override val ambientScreenCaptureEnabled: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return ambientScreenCaptureEnabledFlow
        }

    private val _ambientExcludedPackages = MutableStateFlow<Set<String>>(emptySet())
    private val ambientExcludedPackagesFlow: StateFlow<Set<String>> = _ambientExcludedPackages.asStateFlow()
    override val ambientExcludedPackages: StateFlow<Set<String>>
        get() {
            ensureHydratedIfBackground()
            return ambientExcludedPackagesFlow
        }

    private val _ntfyEnabled = MutableStateFlow(false)
    private val ntfyEnabledFlow: StateFlow<Boolean> = _ntfyEnabled.asStateFlow()
    override val ntfyEnabled: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return ntfyEnabledFlow
        }

    private val _ntfyServerUrl = MutableStateFlow(DEFAULT_NTFY_SERVER_URL)
    private val ntfyServerUrlFlow: StateFlow<String> = _ntfyServerUrl.asStateFlow()
    override val ntfyServerUrl: StateFlow<String>
        get() {
            ensureHydratedIfBackground()
            return ntfyServerUrlFlow
        }

    private val _ntfyTopic = MutableStateFlow("")
    private val ntfyTopicFlow: StateFlow<String> = _ntfyTopic.asStateFlow()
    override val ntfyTopic: StateFlow<String>
        get() {
            ensureHydratedIfBackground()
            return ntfyTopicFlow
        }

    private val _upDistributorPackage = MutableStateFlow<String?>(null)
    private val upDistributorPackageFlow: StateFlow<String?> = _upDistributorPackage.asStateFlow()
    val upDistributorPackage: StateFlow<String?>
        get() {
            ensureHydratedIfBackground()
            return upDistributorPackageFlow
        }

    private val _upEndpoint = MutableStateFlow<String?>(null)
    private val upEndpointFlow: StateFlow<String?> = _upEndpoint.asStateFlow()
    override val upEndpoint: StateFlow<String?>
        get() {
            ensureHydratedIfBackground()
            return upEndpointFlow
        }

    private val _upRegistrationError = MutableStateFlow<String?>(null)
    private val upRegistrationErrorFlow: StateFlow<String?> = _upRegistrationError.asStateFlow()
    override val upRegistrationError: StateFlow<String?>
        get() {
            ensureHydratedIfBackground()
            return upRegistrationErrorFlow
        }

    @Volatile
    private var cachedUpAutoConfigDismissed: Boolean = false

    val upAutoConfigDismissed: Boolean
        get() {
            ensureHydratedIfBackground()
            return cachedUpAutoConfigDismissed
        }

    @Volatile
    private var cachedUpToken: String? = null

    @Volatile
    private var cachedHasPromptedNotifications: Boolean = false

    private val _cachedQuotaJson = MutableStateFlow<String?>(null)
    private val cachedQuotaJsonFlow: StateFlow<String?> = _cachedQuotaJson.asStateFlow()
    override val cachedQuotaJson: StateFlow<String?>
        get() {
            ensureHydratedIfBackground()
            return cachedQuotaJsonFlow
        }

    private val _cachedModelOptionsJson = MutableStateFlow<String?>(null)
    private val cachedModelOptionsJsonFlow: StateFlow<String?> = _cachedModelOptionsJson.asStateFlow()
    override val cachedModelOptionsJson: StateFlow<String?>
        get() {
            ensureHydratedIfBackground()
            return cachedModelOptionsJsonFlow
        }

    private val _cachedQuotaFetchedAt = MutableStateFlow<String?>(null)
    private val cachedQuotaFetchedAtFlow: StateFlow<String?> = _cachedQuotaFetchedAt.asStateFlow()
    override val cachedQuotaFetchedAt: StateFlow<String?>
        get() {
            ensureHydratedIfBackground()
            return cachedQuotaFetchedAtFlow
        }

    private val _quotaAutoSyncEnabled = MutableStateFlow(true)
    private val quotaAutoSyncEnabledFlow: StateFlow<Boolean> = _quotaAutoSyncEnabled.asStateFlow()
    val quotaAutoSyncEnabled: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return quotaAutoSyncEnabledFlow
        }

    @Volatile
    private var _quotaRefreshBackoffAttempts: Int = 0

    private val _nextQuotaResetWakeupMs = MutableStateFlow<Long?>(null)
    private val nextQuotaResetWakeupMsFlow: StateFlow<Long?> = _nextQuotaResetWakeupMs.asStateFlow()
    val nextQuotaResetWakeupMs: StateFlow<Long?>
        get() {
            ensureHydratedIfBackground()
            return nextQuotaResetWakeupMsFlow
        }

    private val _voiceSpeed = MutableStateFlow(1.0f)
    private val voiceSpeedFlow: StateFlow<Float> = _voiceSpeed.asStateFlow()
    override val voiceSpeed: StateFlow<Float>
        get() {
            ensureHydratedIfBackground()
            return voiceSpeedFlow
        }

    private val _voiceScreenOffCockpitEnabled = MutableStateFlow(true)
    private val voiceScreenOffCockpitEnabledFlow: StateFlow<Boolean> = _voiceScreenOffCockpitEnabled.asStateFlow()
    override val voiceScreenOffCockpitEnabled: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return voiceScreenOffCockpitEnabledFlow
        }

    private val _voiceId = MutableStateFlow<String?>(null)
    private val voiceIdFlow: StateFlow<String?> = _voiceId.asStateFlow()
    override val voiceId: StateFlow<String?>
        get() {
            ensureHydratedIfBackground()
            return voiceIdFlow
        }

    private val _hasCompletedPersonalization = MutableStateFlow(false)
    private val hasCompletedPersonalizationFlow: StateFlow<Boolean> = _hasCompletedPersonalization.asStateFlow()
    override val hasCompletedPersonalization: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return hasCompletedPersonalizationFlow
        }

    private val _backupProvider = MutableStateFlow(CloudBackupProviderType.WEBDAV)
    private val backupProviderFlow: StateFlow<CloudBackupProviderType> = _backupProvider.asStateFlow()
    override val backupProvider: StateFlow<CloudBackupProviderType>
        get() {
            ensureHydratedIfBackground()
            return backupProviderFlow
        }

    private val _webdavServerUrl = MutableStateFlow("")
    private val webdavServerUrlFlow: StateFlow<String> = _webdavServerUrl.asStateFlow()
    override val webdavServerUrl: StateFlow<String>
        get() {
            ensureHydratedIfBackground()
            return webdavServerUrlFlow
        }

    private val _webdavRemotePath = MutableStateFlow(PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH)
    private val webdavRemotePathFlow: StateFlow<String> = _webdavRemotePath.asStateFlow()
    override val webdavRemotePath: StateFlow<String>
        get() {
            ensureHydratedIfBackground()
            return webdavRemotePathFlow
        }

    private val _webdavAutoSyncEnabled = MutableStateFlow(false)
    private val webdavAutoSyncEnabledFlow: StateFlow<Boolean> = _webdavAutoSyncEnabled.asStateFlow()
    override val webdavAutoSyncEnabled: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return webdavAutoSyncEnabledFlow
        }

    private val _webdavSyncIntervalHours = MutableStateFlow(PortablePreferences.DEFAULT_SYNC_INTERVAL_HOURS)
    private val webdavSyncIntervalHoursFlow: StateFlow<Int> = _webdavSyncIntervalHours.asStateFlow()
    override val webdavSyncIntervalHours: StateFlow<Int>
        get() {
            ensureHydratedIfBackground()
            return webdavSyncIntervalHoursFlow
        }

    private val _s3EndpointUrl = MutableStateFlow("")
    private val s3EndpointUrlFlow: StateFlow<String> = _s3EndpointUrl.asStateFlow()
    override val s3EndpointUrl: StateFlow<String>
        get() {
            ensureHydratedIfBackground()
            return s3EndpointUrlFlow
        }

    private val _s3Bucket = MutableStateFlow("")
    private val s3BucketFlow: StateFlow<String> = _s3Bucket.asStateFlow()
    override val s3Bucket: StateFlow<String>
        get() {
            ensureHydratedIfBackground()
            return s3BucketFlow
        }

    private val _s3Region = MutableStateFlow(PortablePreferences.DEFAULT_S3_REGION)
    private val s3RegionFlow: StateFlow<String> = _s3Region.asStateFlow()
    override val s3Region: StateFlow<String>
        get() {
            ensureHydratedIfBackground()
            return s3RegionFlow
        }

    private val _s3Prefix = MutableStateFlow(PortablePreferences.DEFAULT_S3_PREFIX)
    private val s3PrefixFlow: StateFlow<String> = _s3Prefix.asStateFlow()
    override val s3Prefix: StateFlow<String>
        get() {
            ensureHydratedIfBackground()
            return s3PrefixFlow
        }

    private val _lastBackupSyncedAtMs = MutableStateFlow(0L)
    private val lastBackupSyncedAtMsFlow: StateFlow<Long> = _lastBackupSyncedAtMs.asStateFlow()
    override val lastBackupSyncedAtMs: StateFlow<Long>
        get() {
            ensureHydratedIfBackground()
            return lastBackupSyncedAtMsFlow
        }

    private val _pendingDeferredBackup = MutableStateFlow(false)
    private val pendingDeferredBackupFlow: StateFlow<Boolean> = _pendingDeferredBackup.asStateFlow()
    val pendingDeferredBackup: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return pendingDeferredBackupFlow
        }

    private val _cloudShareMemoryByDefault = MutableStateFlow(true)
    private val cloudShareMemoryByDefaultFlow: StateFlow<Boolean> = _cloudShareMemoryByDefault.asStateFlow()
    override val cloudShareMemoryByDefault: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return cloudShareMemoryByDefaultFlow
        }

    private val _autoDistillProjectSessions = MutableStateFlow(false)
    private val autoDistillProjectSessionsFlow: StateFlow<Boolean> = _autoDistillProjectSessions.asStateFlow()
    override val autoDistillProjectSessions: StateFlow<Boolean>
        get() {
            ensureHydratedIfBackground()
            return autoDistillProjectSessionsFlow
        }

    private val _webSearchProvider = MutableStateFlow(WebSearchProvider.DEFAULT_KEYLESS)
    private val webSearchProviderFlow: StateFlow<WebSearchProvider> = _webSearchProvider.asStateFlow()
    override val webSearchProvider: StateFlow<WebSearchProvider>
        get() {
            ensureHydratedIfBackground()
            return webSearchProviderFlow
        }

    private val _webSearchSearxngUrl = MutableStateFlow("")
    private val webSearchSearxngUrlFlow: StateFlow<String> = _webSearchSearxngUrl.asStateFlow()
    override val webSearchSearxngUrl: StateFlow<String>
        get() {
            ensureHydratedIfBackground()
            return webSearchSearxngUrlFlow
        }

    init {
        if (hydrateImmediately) {
            hydrate()
        }
    }

    /**
     * Opens [SharedPreferences] once and populates all in-memory flows with persisted values.
     * Any keys modified in memory before hydration completes are preserved and flushed to disk.
     * Safe to call multiple times from any thread; subsequent calls are no-ops.
     */
    fun hydrate() {
        if (hydrated) return
        synchronized(hydrateLock) {
            if (hydrated) return
            onDiskOpen?.invoke(Thread.currentThread())
            val sp = prefsProvider()
            synchronized(stateLock) {
                if (KEY_THEME !in dirtyKeysBeforeHydrate) {
                    _themePreset.value = readThemePreset(sp)
                }
                if (KEY_THEME_MODE !in dirtyKeysBeforeHydrate) {
                    _themeMode.value = readThemeMode(sp)
                }
                if (KEY_AMOLED_DARK !in dirtyKeysBeforeHydrate) {
                    _amoledDarkEnabled.value = sp.getBoolean(KEY_AMOLED_DARK, false)
                }
                if (KEY_DYNAMIC_COLOR !in dirtyKeysBeforeHydrate) {
                    _dynamicColorEnabled.value = sp.getBoolean(KEY_DYNAMIC_COLOR, false)
                }
                if (KEY_CHAT_FONT_SCALE !in dirtyKeysBeforeHydrate) {
                    _chatFontScale.value = AgyntFontScale.snapChatScale(
                        sp.getFloat(KEY_CHAT_FONT_SCALE, AgyntFontScale.DEFAULT_CHAT_SCALE),
                    )
                }
                if (KEY_CODE_FONT_SCALE !in dirtyKeysBeforeHydrate) {
                    _codeFontScale.value = AgyntFontScale.snapCodeScale(
                        sp.getFloat(KEY_CODE_FONT_SCALE, AgyntFontScale.DEFAULT_CODE_SCALE),
                    )
                }
                if (KEY_KEEPALIVE !in dirtyKeysBeforeHydrate) {
                    _keepaliveEnabled.value = sp.getBoolean(KEY_KEEPALIVE, true)
                }
                if (KEY_IDLE_MINUTES !in dirtyKeysBeforeHydrate) {
                    _idleTimeoutMinutes.value = sp.getInt(KEY_IDLE_MINUTES, DEFAULT_IDLE_MINUTES)
                }
                if (KEY_TOOL_GROUPS !in dirtyKeysBeforeHydrate) {
                    _enabledToolGroups.value = readEnabledToolGroups(sp)
                }
                if (KEY_AMBIENT_SCREEN_CAPTURE_ENABLED !in dirtyKeysBeforeHydrate) {
                    _ambientScreenCaptureEnabled.value = sp.getBoolean(KEY_AMBIENT_SCREEN_CAPTURE_ENABLED, true)
                }
                if (KEY_AMBIENT_EXCLUDED_PACKAGES !in dirtyKeysBeforeHydrate) {
                    _ambientExcludedPackages.value = readAmbientExcludedPackages(sp)
                }
                if (KEY_NTFY_ENABLED !in dirtyKeysBeforeHydrate) {
                    _ntfyEnabled.value = sp.getBoolean(KEY_NTFY_ENABLED, false)
                }
                if (KEY_NTFY_SERVER_URL !in dirtyKeysBeforeHydrate) {
                    _ntfyServerUrl.value = sp.getString(KEY_NTFY_SERVER_URL, DEFAULT_NTFY_SERVER_URL)
                        ?: DEFAULT_NTFY_SERVER_URL
                }
                if (KEY_NTFY_TOPIC !in dirtyKeysBeforeHydrate) {
                    _ntfyTopic.value = sp.getString(KEY_NTFY_TOPIC, "").orEmpty()
                }
                if (KEY_UP_DISTRIBUTOR !in dirtyKeysBeforeHydrate) {
                    _upDistributorPackage.value = sp.getString(KEY_UP_DISTRIBUTOR, null)
                }
                if (KEY_UP_ENDPOINT !in dirtyKeysBeforeHydrate) {
                    _upEndpoint.value = sp.getString(KEY_UP_ENDPOINT, null)
                }
                if (KEY_UP_ERROR !in dirtyKeysBeforeHydrate) {
                    _upRegistrationError.value = sp.getString(KEY_UP_ERROR, null)
                }
                if (KEY_UP_DISMISSED !in dirtyKeysBeforeHydrate) {
                    cachedUpAutoConfigDismissed = sp.getBoolean(KEY_UP_DISMISSED, false)
                }
                if (KEY_UP_TOKEN !in dirtyKeysBeforeHydrate) {
                    cachedUpToken = sp.getString(KEY_UP_TOKEN, null)?.takeIf { it.isNotBlank() }
                }
                if (KEY_PROMPTED_NOTIFICATIONS !in dirtyKeysBeforeHydrate) {
                    cachedHasPromptedNotifications = sp.getBoolean(KEY_PROMPTED_NOTIFICATIONS, false)
                }
                if (KEY_QUOTA_JSON !in dirtyKeysBeforeHydrate) {
                    _cachedQuotaJson.value = sp.getString(KEY_QUOTA_JSON, null)
                }
                if (KEY_QUOTA_FETCHED_AT !in dirtyKeysBeforeHydrate) {
                    _cachedQuotaFetchedAt.value = sp.getString(KEY_QUOTA_FETCHED_AT, null)
                }
                if (KEY_CACHED_MODEL_OPTIONS_JSON !in dirtyKeysBeforeHydrate) {
                    _cachedModelOptionsJson.value = sp.getString(KEY_CACHED_MODEL_OPTIONS_JSON, null)
                }
                if (KEY_QUOTA_AUTO_SYNC !in dirtyKeysBeforeHydrate) {
                    _quotaAutoSyncEnabled.value = sp.getBoolean(KEY_QUOTA_AUTO_SYNC, true)
                }
                if (KEY_QUOTA_NEXT_WAKEUP_MS !in dirtyKeysBeforeHydrate) {
                    _nextQuotaResetWakeupMs.value = sp.getLong(KEY_QUOTA_NEXT_WAKEUP_MS, 0L).takeIf { it > 0L }
                }
                if (KEY_QUOTA_REFRESH_BACKOFF_ATTEMPTS !in dirtyKeysBeforeHydrate) {
                    _quotaRefreshBackoffAttempts = sp.getInt(KEY_QUOTA_REFRESH_BACKOFF_ATTEMPTS, 0).coerceAtLeast(0)
                }
                if (KEY_VOICE_SPEED !in dirtyKeysBeforeHydrate) {
                    _voiceSpeed.value = sp.getFloat(KEY_VOICE_SPEED, 1.0f).coerceIn(0.75f, 2.0f)
                }
                if (KEY_VOICE_ID !in dirtyKeysBeforeHydrate) {
                    _voiceId.value = sp.getString(KEY_VOICE_ID, null)
                }
                if (KEY_VOICE_SCREEN_OFF_COCKPIT !in dirtyKeysBeforeHydrate) {
                    _voiceScreenOffCockpitEnabled.value = sp.getBoolean(KEY_VOICE_SCREEN_OFF_COCKPIT, true)
                }
                if (KEY_PERSONALIZATION_COMPLETED !in dirtyKeysBeforeHydrate) {
                    _hasCompletedPersonalization.value = sp.getBoolean(KEY_PERSONALIZATION_COMPLETED, false)
                }
                if (KEY_BACKUP_PROVIDER !in dirtyKeysBeforeHydrate) {
                    _backupProvider.value = CloudBackupProviderType.fromStorage(sp.getString(KEY_BACKUP_PROVIDER, null))
                }
                if (KEY_WEBDAV_SERVER_URL !in dirtyKeysBeforeHydrate) {
                    _webdavServerUrl.value = sp.getString(KEY_WEBDAV_SERVER_URL, "").orEmpty()
                }
                if (KEY_WEBDAV_REMOTE_PATH !in dirtyKeysBeforeHydrate) {
                    _webdavRemotePath.value = sp.getString(KEY_WEBDAV_REMOTE_PATH, PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH)
                        ?: PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH
                }
                if (KEY_WEBDAV_AUTO_SYNC !in dirtyKeysBeforeHydrate) {
                    _webdavAutoSyncEnabled.value = sp.getBoolean(KEY_WEBDAV_AUTO_SYNC, false)
                }
                if (KEY_WEBDAV_SYNC_INTERVAL_HOURS !in dirtyKeysBeforeHydrate) {
                    _webdavSyncIntervalHours.value = sp.getInt(KEY_WEBDAV_SYNC_INTERVAL_HOURS, PortablePreferences.DEFAULT_SYNC_INTERVAL_HOURS)
                        .coerceAtLeast(1)
                }
                if (KEY_S3_ENDPOINT_URL !in dirtyKeysBeforeHydrate) {
                    _s3EndpointUrl.value = sp.getString(KEY_S3_ENDPOINT_URL, "").orEmpty()
                }
                if (KEY_S3_BUCKET !in dirtyKeysBeforeHydrate) {
                    _s3Bucket.value = sp.getString(KEY_S3_BUCKET, "").orEmpty()
                }
                if (KEY_S3_REGION !in dirtyKeysBeforeHydrate) {
                    _s3Region.value = sp.getString(KEY_S3_REGION, PortablePreferences.DEFAULT_S3_REGION)
                        ?.ifBlank { PortablePreferences.DEFAULT_S3_REGION }
                        ?: PortablePreferences.DEFAULT_S3_REGION
                }
                if (KEY_S3_PREFIX !in dirtyKeysBeforeHydrate) {
                    _s3Prefix.value = sp.getString(KEY_S3_PREFIX, PortablePreferences.DEFAULT_S3_PREFIX)
                        ?: PortablePreferences.DEFAULT_S3_PREFIX
                }
                if (KEY_LAST_BACKUP_SYNCED_MS !in dirtyKeysBeforeHydrate) {
                    _lastBackupSyncedAtMs.value = sp.getLong(KEY_LAST_BACKUP_SYNCED_MS, 0L)
                }
                if (KEY_PENDING_DEFERRED_BACKUP !in dirtyKeysBeforeHydrate) {
                    _pendingDeferredBackup.value = sp.getBoolean(KEY_PENDING_DEFERRED_BACKUP, false)
                }
                if (KEY_CLOUD_SHARE_MEMORY !in dirtyKeysBeforeHydrate) {
                    _cloudShareMemoryByDefault.value = sp.getBoolean(KEY_CLOUD_SHARE_MEMORY, true)
                }
                if (KEY_AUTO_DISTILL_PROJECT_SESSIONS !in dirtyKeysBeforeHydrate) {
                    _autoDistillProjectSessions.value = sp.getBoolean(KEY_AUTO_DISTILL_PROJECT_SESSIONS, false)
                }
                if (KEY_WEB_SEARCH_PROVIDER !in dirtyKeysBeforeHydrate) {
                    _webSearchProvider.value = WebSearchProvider.fromStorage(sp.getString(KEY_WEB_SEARCH_PROVIDER, null))
                }
                if (KEY_WEB_SEARCH_SEARXNG_URL !in dirtyKeysBeforeHydrate) {
                    _webSearchSearxngUrl.value = sp.getString(KEY_WEB_SEARCH_SEARXNG_URL, "").orEmpty()
                }

                if (pendingWritesBeforeHydrate.isNotEmpty()) {
                    val editor = sp.edit()
                    pendingWritesBeforeHydrate.forEach { write -> write(editor) }
                    editor.apply()
                    pendingWritesBeforeHydrate.clear()
                }
                dirtyKeysBeforeHydrate.clear()
                openedPrefs = sp
                hydrated = true
            }
            _isLoaded.value = true
        }
    }

    private fun isMainThread(): Boolean =
        runCatching { Looper.getMainLooper()?.thread === Thread.currentThread() }.getOrDefault(false)

    private fun ensureHydratedIfBackground() {
        if (!hydrated && !isMainThread()) {
            hydrate()
        }
    }

    private fun editPrefs(
        keys: Collection<String>,
        inMemoryUpdate: () -> Unit,
        diskWrite: (SharedPreferences.Editor) -> Unit,
    ) {
        ensureHydratedIfBackground()
        synchronized(stateLock) {
            inMemoryUpdate()
            val sp = openedPrefs
            if (sp != null) {
                val editor = sp.edit()
                diskWrite(editor)
                editor.apply()
            } else {
                dirtyKeysBeforeHydrate.addAll(keys)
                pendingWritesBeforeHydrate.add(diskWrite)
            }
        }
    }

    override fun setThemePreset(preset: AgyntThemePreset) {
        val mappedMode = preset.toThemeMode()
        editPrefs(
            keys = listOf(KEY_THEME, KEY_THEME_MODE),
            inMemoryUpdate = {
                _themePreset.value = preset
                _themeMode.value = mappedMode
            },
            diskWrite = {
                it.putString(KEY_THEME, preset.storageValue)
                    .putString(KEY_THEME_MODE, mappedMode.storageValue)
            },
        )
    }

    override fun setThemeMode(mode: AgyntThemeMode) {
        val legacyPreset = mode.toLegacyPreset()
        editPrefs(
            keys = listOf(KEY_THEME_MODE, KEY_THEME),
            inMemoryUpdate = {
                _themeMode.value = mode
                _themePreset.value = legacyPreset
            },
            diskWrite = {
                it.putString(KEY_THEME_MODE, mode.storageValue)
                    .putString(KEY_THEME, legacyPreset.storageValue)
            },
        )
    }

    override fun setAmoledDarkEnabled(enabled: Boolean) {
        editPrefs(
            keys = listOf(KEY_AMOLED_DARK),
            inMemoryUpdate = { _amoledDarkEnabled.value = enabled },
            diskWrite = { it.putBoolean(KEY_AMOLED_DARK, enabled) },
        )
    }

    override fun setDynamicColorEnabled(enabled: Boolean) {
        editPrefs(
            keys = listOf(KEY_DYNAMIC_COLOR),
            inMemoryUpdate = { _dynamicColorEnabled.value = enabled },
            diskWrite = { it.putBoolean(KEY_DYNAMIC_COLOR, enabled) },
        )
    }

    override fun setChatFontScale(scale: Float) {
        val snapped = AgyntFontScale.snapChatScale(scale)
        editPrefs(
            keys = listOf(KEY_CHAT_FONT_SCALE),
            inMemoryUpdate = { _chatFontScale.value = snapped },
            diskWrite = { it.putFloat(KEY_CHAT_FONT_SCALE, snapped) },
        )
    }

    override fun setCodeFontScale(scale: Float) {
        val snapped = AgyntFontScale.snapCodeScale(scale)
        editPrefs(
            keys = listOf(KEY_CODE_FONT_SCALE),
            inMemoryUpdate = { _codeFontScale.value = snapped },
            diskWrite = { it.putFloat(KEY_CODE_FONT_SCALE, snapped) },
        )
    }

    override fun resetAppearanceDefaults() {
        val defaultMode = AgyntThemeMode.SYSTEM
        val defaultPreset = defaultMode.toLegacyPreset()
        editPrefs(
            keys = listOf(
                KEY_THEME_MODE,
                KEY_THEME,
                KEY_AMOLED_DARK,
                KEY_DYNAMIC_COLOR,
                KEY_CHAT_FONT_SCALE,
                KEY_CODE_FONT_SCALE,
            ),
            inMemoryUpdate = {
                _themeMode.value = defaultMode
                _themePreset.value = defaultPreset
                _amoledDarkEnabled.value = false
                _dynamicColorEnabled.value = false
                _chatFontScale.value = AgyntFontScale.DEFAULT_CHAT_SCALE
                _codeFontScale.value = AgyntFontScale.DEFAULT_CODE_SCALE
            },
            diskWrite = {
                it.putString(KEY_THEME_MODE, defaultMode.storageValue)
                    .putString(KEY_THEME, defaultPreset.storageValue)
                    .putBoolean(KEY_AMOLED_DARK, false)
                    .putBoolean(KEY_DYNAMIC_COLOR, false)
                    .putFloat(KEY_CHAT_FONT_SCALE, AgyntFontScale.DEFAULT_CHAT_SCALE)
                    .putFloat(KEY_CODE_FONT_SCALE, AgyntFontScale.DEFAULT_CODE_SCALE)
            },
        )
    }

    override fun setKeepaliveEnabled(enabled: Boolean) {
        editPrefs(
            keys = listOf(KEY_KEEPALIVE),
            inMemoryUpdate = { _keepaliveEnabled.value = enabled },
            diskWrite = { it.putBoolean(KEY_KEEPALIVE, enabled) },
        )
    }

    override fun setIdleTimeoutMinutes(minutes: Int) {
        val clamped = minutes.coerceAtLeast(0)
        editPrefs(
            keys = listOf(KEY_IDLE_MINUTES),
            inMemoryUpdate = { _idleTimeoutMinutes.value = clamped },
            diskWrite = { it.putInt(KEY_IDLE_MINUTES, clamped) },
        )
    }

    override fun setToolGroupEnabled(group: PhoneToolGroup, enabled: Boolean) {
        ensureHydratedIfBackground()
        synchronized(stateLock) {
            val updated = _enabledToolGroups.value.toMutableSet()
            if (enabled) updated.add(group) else updated.remove(group)
            val encoded = updated.map { it.storageKey }.toSet()
            _enabledToolGroups.value = updated
            val sp = openedPrefs
            if (sp != null) {
                sp.edit().putStringSet(KEY_TOOL_GROUPS, encoded).apply()
            } else {
                dirtyKeysBeforeHydrate.add(KEY_TOOL_GROUPS)
                pendingWritesBeforeHydrate.add { it.putStringSet(KEY_TOOL_GROUPS, encoded) }
            }
        }
    }

    override fun setAmbientScreenCaptureEnabled(enabled: Boolean) {
        editPrefs(
            keys = listOf(KEY_AMBIENT_SCREEN_CAPTURE_ENABLED),
            inMemoryUpdate = { _ambientScreenCaptureEnabled.value = enabled },
            diskWrite = { it.putBoolean(KEY_AMBIENT_SCREEN_CAPTURE_ENABLED, enabled) },
        )
    }

    override fun addAmbientExcludedPackage(packageName: String): Boolean {
        val clean = packageName.trim().lowercase(java.util.Locale.US)
        if (!us.snakepit.agynt.accessibility.AndroidPackageNameValidator.isValid(clean)) {
            return false
        }
        ensureHydratedIfBackground()
        synchronized(stateLock) {
            val updated = _ambientExcludedPackages.value + clean
            _ambientExcludedPackages.value = updated
            val sp = openedPrefs
            if (sp != null) {
                sp.edit().putStringSet(KEY_AMBIENT_EXCLUDED_PACKAGES, updated).apply()
            } else {
                dirtyKeysBeforeHydrate.add(KEY_AMBIENT_EXCLUDED_PACKAGES)
                pendingWritesBeforeHydrate.add { it.putStringSet(KEY_AMBIENT_EXCLUDED_PACKAGES, updated) }
            }
        }
        return true
    }

    override fun removeAmbientExcludedPackage(packageName: String) {
        val clean = packageName.trim().lowercase(java.util.Locale.US)
        ensureHydratedIfBackground()
        synchronized(stateLock) {
            val updated = _ambientExcludedPackages.value - clean
            _ambientExcludedPackages.value = updated
            val sp = openedPrefs
            if (sp != null) {
                sp.edit().putStringSet(KEY_AMBIENT_EXCLUDED_PACKAGES, updated).apply()
            } else {
                dirtyKeysBeforeHydrate.add(KEY_AMBIENT_EXCLUDED_PACKAGES)
                pendingWritesBeforeHydrate.add { it.putStringSet(KEY_AMBIENT_EXCLUDED_PACKAGES, updated) }
            }
        }
    }

    override fun setNtfyConfig(enabled: Boolean, serverUrl: String, topic: String) {
        val cleanUrl = serverUrl.trim().trimEnd('/').ifEmpty { DEFAULT_NTFY_SERVER_URL }
        val cleanTopic = topic.trim().trim('/')
        editPrefs(
            keys = listOf(KEY_NTFY_ENABLED, KEY_NTFY_SERVER_URL, KEY_NTFY_TOPIC),
            inMemoryUpdate = {
                _ntfyEnabled.value = enabled
                _ntfyServerUrl.value = cleanUrl
                _ntfyTopic.value = cleanTopic
            },
            diskWrite = {
                it.putBoolean(KEY_NTFY_ENABLED, enabled)
                    .putString(KEY_NTFY_SERVER_URL, cleanUrl)
                    .putString(KEY_NTFY_TOPIC, cleanTopic)
            },
        )
    }

    fun getUpToken(): String? {
        ensureHydratedIfBackground()
        return cachedUpToken?.takeIf { it.isNotBlank() }
    }

    fun getOrCreateUpToken(): String {
        ensureHydratedIfBackground()
        synchronized(stateLock) {
            cachedUpToken?.takeIf { it.isNotBlank() }?.let { return it }
            val created = "agynt_${UUID.randomUUID()}"
            cachedUpToken = created
            val sp = openedPrefs
            if (sp != null) {
                sp.edit().putString(KEY_UP_TOKEN, created).apply()
            } else {
                dirtyKeysBeforeHydrate.add(KEY_UP_TOKEN)
                pendingWritesBeforeHydrate.add { it.putString(KEY_UP_TOKEN, created) }
            }
            return created
        }
    }

    fun setUpPendingRegistration(distributorPackage: String) {
        editPrefs(
            keys = listOf(KEY_UP_DISTRIBUTOR, KEY_UP_ERROR, KEY_UP_DISMISSED),
            inMemoryUpdate = {
                _upDistributorPackage.value = distributorPackage
                _upRegistrationError.value = null
                cachedUpAutoConfigDismissed = false
            },
            diskWrite = {
                it.putString(KEY_UP_DISTRIBUTOR, distributorPackage)
                    .remove(KEY_UP_ERROR)
                    .putBoolean(KEY_UP_DISMISSED, false)
            },
        )
    }

    fun saveUpEndpoint(endpoint: String, serverUrl: String, topic: String) {
        val cleanEndpoint = endpoint.trim()
        val cleanUrl = serverUrl.trim().trimEnd('/').ifEmpty { DEFAULT_NTFY_SERVER_URL }
        val cleanTopic = topic.trim().trim('/')
        editPrefs(
            keys = listOf(KEY_UP_ENDPOINT, KEY_NTFY_SERVER_URL, KEY_NTFY_TOPIC, KEY_NTFY_ENABLED, KEY_UP_ERROR),
            inMemoryUpdate = {
                _upEndpoint.value = cleanEndpoint
                _ntfyServerUrl.value = cleanUrl
                _ntfyTopic.value = cleanTopic
                _ntfyEnabled.value = true
                _upRegistrationError.value = null
            },
            diskWrite = {
                it.putString(KEY_UP_ENDPOINT, cleanEndpoint)
                    .putString(KEY_NTFY_SERVER_URL, cleanUrl)
                    .putString(KEY_NTFY_TOPIC, cleanTopic)
                    .putBoolean(KEY_NTFY_ENABLED, true)
                    .remove(KEY_UP_ERROR)
            },
        )
    }

    fun setUpRegistrationError(error: String) {
        val clean = error.trim().ifEmpty { "UnifiedPush registration failed." }
        editPrefs(
            keys = listOf(KEY_UP_ERROR),
            inMemoryUpdate = { _upRegistrationError.value = clean },
            diskWrite = { it.putString(KEY_UP_ERROR, clean) },
        )
    }

    fun clearUpRegistration(dismissAutoConfig: Boolean) {
        val keys = mutableListOf(
            KEY_UP_ENDPOINT,
            KEY_UP_DISTRIBUTOR,
            KEY_UP_ERROR,
            KEY_NTFY_ENABLED,
            KEY_UP_DISMISSED,
        )
        if (dismissAutoConfig) {
            keys.add(KEY_UP_TOKEN)
        }
        editPrefs(
            keys = keys,
            inMemoryUpdate = {
                _upEndpoint.value = null
                _upDistributorPackage.value = null
                _upRegistrationError.value = null
                _ntfyEnabled.value = false
                cachedUpAutoConfigDismissed = dismissAutoConfig
                if (dismissAutoConfig) {
                    cachedUpToken = null
                }
            },
            diskWrite = { editor ->
                editor
                    .remove(KEY_UP_ENDPOINT)
                    .remove(KEY_UP_DISTRIBUTOR)
                    .remove(KEY_UP_ERROR)
                    .putBoolean(KEY_NTFY_ENABLED, false)
                    .putBoolean(KEY_UP_DISMISSED, dismissAutoConfig)
                if (dismissAutoConfig) {
                    editor.remove(KEY_UP_TOKEN)
                }
            },
        )
    }

    override fun saveQuotaSnapshot(rawJson: String, fetchedAtIso: String) {
        editPrefs(
            keys = listOf(KEY_QUOTA_JSON, KEY_QUOTA_FETCHED_AT),
            inMemoryUpdate = {
                _cachedQuotaJson.value = rawJson
                _cachedQuotaFetchedAt.value = fetchedAtIso
            },
            diskWrite = {
                it.putString(KEY_QUOTA_JSON, rawJson)
                    .putString(KEY_QUOTA_FETCHED_AT, fetchedAtIso)
            },
        )
    }

    override fun saveCachedModelOptions(rawJson: String) {
        editPrefs(
            keys = listOf(KEY_CACHED_MODEL_OPTIONS_JSON),
            inMemoryUpdate = { _cachedModelOptionsJson.value = rawJson },
            diskWrite = { it.putString(KEY_CACHED_MODEL_OPTIONS_JSON, rawJson) },
        )
    }

    fun setQuotaAutoSyncEnabled(enabled: Boolean) {
        editPrefs(
            keys = listOf(KEY_QUOTA_AUTO_SYNC),
            inMemoryUpdate = { _quotaAutoSyncEnabled.value = enabled },
            diskWrite = { it.putBoolean(KEY_QUOTA_AUTO_SYNC, enabled) },
        )
    }

    fun setNextQuotaResetWakeupMs(wakeupMs: Long?) {
        val clean = wakeupMs?.takeIf { it > 0L }
        editPrefs(
            keys = listOf(KEY_QUOTA_NEXT_WAKEUP_MS),
            inMemoryUpdate = { _nextQuotaResetWakeupMs.value = clean },
            diskWrite = { editor ->
                if (clean != null) {
                    editor.putLong(KEY_QUOTA_NEXT_WAKEUP_MS, clean)
                } else {
                    editor.remove(KEY_QUOTA_NEXT_WAKEUP_MS)
                }
            },
        )
    }

    val quotaRefreshBackoffAttempts: Int
        get() {
            ensureHydratedIfBackground()
            return _quotaRefreshBackoffAttempts
        }

    fun setQuotaRefreshBackoffAttempts(attempts: Int) {
        val clamped = attempts.coerceAtLeast(0)
        editPrefs(
            keys = listOf(KEY_QUOTA_REFRESH_BACKOFF_ATTEMPTS),
            inMemoryUpdate = { _quotaRefreshBackoffAttempts = clamped },
            diskWrite = { it.putInt(KEY_QUOTA_REFRESH_BACKOFF_ATTEMPTS, clamped) },
        )
    }

    fun resetQuotaRefreshBackoffAttempts() {
        editPrefs(
            keys = listOf(KEY_QUOTA_REFRESH_BACKOFF_ATTEMPTS),
            inMemoryUpdate = { _quotaRefreshBackoffAttempts = 0 },
            diskWrite = { it.remove(KEY_QUOTA_REFRESH_BACKOFF_ATTEMPTS) },
        )
    }

    override fun setVoiceSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 2.0f)
        editPrefs(
            keys = listOf(KEY_VOICE_SPEED),
            inMemoryUpdate = { _voiceSpeed.value = clamped },
            diskWrite = { it.putFloat(KEY_VOICE_SPEED, clamped) },
        )
    }

    override fun setVoiceId(id: String?) {
        editPrefs(
            keys = listOf(KEY_VOICE_ID),
            inMemoryUpdate = { _voiceId.value = id },
            diskWrite = { it.putString(KEY_VOICE_ID, id) },
        )
    }

    override fun setVoiceScreenOffCockpitEnabled(enabled: Boolean) {
        editPrefs(
            keys = listOf(KEY_VOICE_SCREEN_OFF_COCKPIT),
            inMemoryUpdate = { _voiceScreenOffCockpitEnabled.value = enabled },
            diskWrite = { it.putBoolean(KEY_VOICE_SCREEN_OFF_COCKPIT, enabled) },
        )
    }

    override var hasPromptedNotifications: Boolean
        get() {
            ensureHydratedIfBackground()
            return cachedHasPromptedNotifications
        }
        private set(value) {
            editPrefs(
                keys = listOf(KEY_PROMPTED_NOTIFICATIONS),
                inMemoryUpdate = { cachedHasPromptedNotifications = value },
                diskWrite = { it.putBoolean(KEY_PROMPTED_NOTIFICATIONS, value) },
            )
        }

    override fun markNotificationsPrompted() {
        hasPromptedNotifications = true
    }

    override fun setPersonalizationCompleted(completed: Boolean) {
        editPrefs(
            keys = listOf(KEY_PERSONALIZATION_COMPLETED),
            inMemoryUpdate = { _hasCompletedPersonalization.value = completed },
            diskWrite = { it.putBoolean(KEY_PERSONALIZATION_COMPLETED, completed) },
        )
    }

    override fun setBackupProvider(provider: CloudBackupProviderType) {
        editPrefs(
            keys = listOf(KEY_BACKUP_PROVIDER),
            inMemoryUpdate = { _backupProvider.value = provider },
            diskWrite = { it.putString(KEY_BACKUP_PROVIDER, provider.storageKey) },
        )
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
        editPrefs(
            keys = listOf(
                KEY_BACKUP_PROVIDER,
                KEY_WEBDAV_SERVER_URL,
                KEY_WEBDAV_REMOTE_PATH,
                KEY_WEBDAV_AUTO_SYNC,
                KEY_WEBDAV_SYNC_INTERVAL_HOURS,
            ),
            inMemoryUpdate = {
                _backupProvider.value = CloudBackupProviderType.WEBDAV
                _webdavServerUrl.value = cleanUrl
                _webdavRemotePath.value = cleanPath
                _webdavAutoSyncEnabled.value = autoSyncEnabled
                _webdavSyncIntervalHours.value = cleanInterval
            },
            diskWrite = {
                it.putString(KEY_BACKUP_PROVIDER, CloudBackupProviderType.WEBDAV.storageKey)
                    .putString(KEY_WEBDAV_SERVER_URL, cleanUrl)
                    .putString(KEY_WEBDAV_REMOTE_PATH, cleanPath)
                    .putBoolean(KEY_WEBDAV_AUTO_SYNC, autoSyncEnabled)
                    .putInt(KEY_WEBDAV_SYNC_INTERVAL_HOURS, cleanInterval)
            },
        )
    }

    override fun clearWebDavConfig() {
        val defaultPath = PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH
        val defaultInterval = PortablePreferences.DEFAULT_SYNC_INTERVAL_HOURS
        editPrefs(
            keys = listOf(
                KEY_WEBDAV_SERVER_URL,
                KEY_WEBDAV_REMOTE_PATH,
                KEY_WEBDAV_AUTO_SYNC,
                KEY_WEBDAV_SYNC_INTERVAL_HOURS,
                KEY_LAST_BACKUP_SYNCED_MS,
                KEY_PENDING_DEFERRED_BACKUP,
            ),
            inMemoryUpdate = {
                _webdavServerUrl.value = ""
                _webdavRemotePath.value = defaultPath
                _webdavAutoSyncEnabled.value = false
                _webdavSyncIntervalHours.value = defaultInterval
                _lastBackupSyncedAtMs.value = 0L
                _pendingDeferredBackup.value = false
            },
            diskWrite = {
                it.remove(KEY_WEBDAV_SERVER_URL)
                    .remove(KEY_WEBDAV_REMOTE_PATH)
                    .putBoolean(KEY_WEBDAV_AUTO_SYNC, false)
                    .putInt(KEY_WEBDAV_SYNC_INTERVAL_HOURS, defaultInterval)
                    .remove(KEY_LAST_BACKUP_SYNCED_MS)
                    .remove(KEY_PENDING_DEFERRED_BACKUP)
            },
        )
    }

    override fun setS3Config(
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        autoSyncEnabled: Boolean,
        syncIntervalHours: Int,
    ) {
        val cleanUrl = endpointUrl.trim().trimEnd('/')
        val cleanBucket = bucket.trim()
        val cleanRegion = region.trim().ifEmpty { PortablePreferences.DEFAULT_S3_REGION }
        val cleanPrefix = prefix.trim().trim('/')
        val cleanInterval = syncIntervalHours.coerceAtLeast(1)
        editPrefs(
            keys = listOf(
                KEY_BACKUP_PROVIDER,
                KEY_S3_ENDPOINT_URL,
                KEY_S3_BUCKET,
                KEY_S3_REGION,
                KEY_S3_PREFIX,
                KEY_WEBDAV_AUTO_SYNC,
                KEY_WEBDAV_SYNC_INTERVAL_HOURS,
            ),
            inMemoryUpdate = {
                _backupProvider.value = CloudBackupProviderType.S3
                _s3EndpointUrl.value = cleanUrl
                _s3Bucket.value = cleanBucket
                _s3Region.value = cleanRegion
                _s3Prefix.value = cleanPrefix
                _webdavAutoSyncEnabled.value = autoSyncEnabled
                _webdavSyncIntervalHours.value = cleanInterval
            },
            diskWrite = {
                it.putString(KEY_BACKUP_PROVIDER, CloudBackupProviderType.S3.storageKey)
                    .putString(KEY_S3_ENDPOINT_URL, cleanUrl)
                    .putString(KEY_S3_BUCKET, cleanBucket)
                    .putString(KEY_S3_REGION, cleanRegion)
                    .putString(KEY_S3_PREFIX, cleanPrefix)
                    .putBoolean(KEY_WEBDAV_AUTO_SYNC, autoSyncEnabled)
                    .putInt(KEY_WEBDAV_SYNC_INTERVAL_HOURS, cleanInterval)
            },
        )
    }

    override fun clearS3Config() {
        val defaultRegion = PortablePreferences.DEFAULT_S3_REGION
        val defaultPrefix = PortablePreferences.DEFAULT_S3_PREFIX
        val defaultInterval = PortablePreferences.DEFAULT_SYNC_INTERVAL_HOURS
        editPrefs(
            keys = listOf(
                KEY_S3_ENDPOINT_URL,
                KEY_S3_BUCKET,
                KEY_S3_REGION,
                KEY_S3_PREFIX,
                KEY_WEBDAV_AUTO_SYNC,
                KEY_WEBDAV_SYNC_INTERVAL_HOURS,
                KEY_LAST_BACKUP_SYNCED_MS,
                KEY_PENDING_DEFERRED_BACKUP,
            ),
            inMemoryUpdate = {
                _s3EndpointUrl.value = ""
                _s3Bucket.value = ""
                _s3Region.value = defaultRegion
                _s3Prefix.value = defaultPrefix
                _webdavAutoSyncEnabled.value = false
                _webdavSyncIntervalHours.value = defaultInterval
                _lastBackupSyncedAtMs.value = 0L
                _pendingDeferredBackup.value = false
            },
            diskWrite = {
                it.remove(KEY_S3_ENDPOINT_URL)
                    .remove(KEY_S3_BUCKET)
                    .remove(KEY_S3_REGION)
                    .remove(KEY_S3_PREFIX)
                    .putBoolean(KEY_WEBDAV_AUTO_SYNC, false)
                    .putInt(KEY_WEBDAV_SYNC_INTERVAL_HOURS, defaultInterval)
                    .remove(KEY_LAST_BACKUP_SYNCED_MS)
                    .remove(KEY_PENDING_DEFERRED_BACKUP)
            },
        )
    }

    override fun hasConfiguredCloudBackupEndpoint(): Boolean {
        ensureHydratedIfBackground()
        return when (_backupProvider.value) {
            CloudBackupProviderType.WEBDAV -> _webdavServerUrl.value.isNotBlank()
            CloudBackupProviderType.S3 -> _s3EndpointUrl.value.isNotBlank() && _s3Bucket.value.isNotBlank()
        }
    }

    override fun markBackupSynced(timestampMs: Long) {
        editPrefs(
            keys = listOf(KEY_LAST_BACKUP_SYNCED_MS, KEY_PENDING_DEFERRED_BACKUP),
            inMemoryUpdate = {
                _lastBackupSyncedAtMs.value = timestampMs
                _pendingDeferredBackup.value = false
            },
            diskWrite = {
                it.putLong(KEY_LAST_BACKUP_SYNCED_MS, timestampMs)
                    .putBoolean(KEY_PENDING_DEFERRED_BACKUP, false)
            },
        )
    }

    fun setPendingDeferredBackup(pending: Boolean) {
        editPrefs(
            keys = listOf(KEY_PENDING_DEFERRED_BACKUP),
            inMemoryUpdate = { _pendingDeferredBackup.value = pending },
            diskWrite = { it.putBoolean(KEY_PENDING_DEFERRED_BACKUP, pending) },
        )
    }

    override fun setCloudShareMemoryByDefault(enabled: Boolean) {
        editPrefs(
            keys = listOf(KEY_CLOUD_SHARE_MEMORY),
            inMemoryUpdate = { _cloudShareMemoryByDefault.value = enabled },
            diskWrite = { it.putBoolean(KEY_CLOUD_SHARE_MEMORY, enabled) },
        )
    }

    override fun setAutoDistillProjectSessions(enabled: Boolean) {
        editPrefs(
            keys = listOf(KEY_AUTO_DISTILL_PROJECT_SESSIONS),
            inMemoryUpdate = { _autoDistillProjectSessions.value = enabled },
            diskWrite = { it.putBoolean(KEY_AUTO_DISTILL_PROJECT_SESSIONS, enabled) },
        )
    }

    override fun setWebSearchConfig(provider: WebSearchProvider, searxngUrl: String) {
        val cleanUrl = searxngUrl.trim().trimEnd('/')
        editPrefs(
            keys = listOf(KEY_WEB_SEARCH_PROVIDER, KEY_WEB_SEARCH_SEARXNG_URL),
            inMemoryUpdate = {
                _webSearchProvider.value = provider
                _webSearchSearxngUrl.value = cleanUrl
            },
            diskWrite = {
                it.putString(KEY_WEB_SEARCH_PROVIDER, provider.storageKey)
                    .putString(KEY_WEB_SEARCH_SEARXNG_URL, cleanUrl)
            },
        )
    }

    /**
     * Exports only portable user settings. Excludes device-specific UnifiedPush
     * registration tokens/endpoints/errors, transient quota caches, and one-time prompt flags.
     */
    fun exportPortablePreferences(): PortablePreferences {
        ensureHydratedIfBackground()
        return PortablePreferences(
            themePreset = _themePreset.value.storageValue,
            themeMode = _themeMode.value.storageValue,
            amoledDarkEnabled = _amoledDarkEnabled.value,
            dynamicColorEnabled = _dynamicColorEnabled.value,
            chatFontScale = _chatFontScale.value,
            codeFontScale = _codeFontScale.value,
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
            backupProvider = _backupProvider.value.storageKey,
            s3EndpointUrl = _s3EndpointUrl.value,
            s3Bucket = _s3Bucket.value,
            s3Region = _s3Region.value,
            s3Prefix = _s3Prefix.value,
        )
    }

    /**
     * Applies portable settings from a backup without touching device-bound
     * UnifiedPush registration tokens/endpoints or local quota caches.
     */
    fun applyPortablePreferences(portable: PortablePreferences) {
        val restoredMode = if (!portable.themeMode.isNullOrBlank()) {
            AgyntThemeMode.fromStorage(portable.themeMode)
        } else {
            AgyntThemeMode.fromStorage(portable.themePreset, fallback = AgyntThemeMode.DARK)
        }
        val preset = AgyntThemePreset.entries.firstOrNull { it.storageValue == portable.themePreset }
            ?: restoredMode.toLegacyPreset()
        val restoredChatFontScale = AgyntFontScale.snapChatScale(portable.chatFontScale)
        val restoredCodeFontScale = AgyntFontScale.snapCodeScale(portable.codeFontScale)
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
        val restoredProvider = CloudBackupProviderType.fromStorage(portable.backupProvider)
        val cleanS3Endpoint = portable.s3EndpointUrl.trim().trimEnd('/')
        val cleanS3Bucket = portable.s3Bucket.trim()
        val cleanS3Region = portable.s3Region.trim().ifEmpty { PortablePreferences.DEFAULT_S3_REGION }
        val cleanS3Prefix = portable.s3Prefix.trim().trim('/')

        editPrefs(
            keys = listOf(
                KEY_THEME,
                KEY_THEME_MODE,
                KEY_AMOLED_DARK,
                KEY_DYNAMIC_COLOR,
                KEY_CHAT_FONT_SCALE,
                KEY_CODE_FONT_SCALE,
                KEY_KEEPALIVE,
                KEY_IDLE_MINUTES,
                KEY_TOOL_GROUPS,
                KEY_NTFY_ENABLED,
                KEY_NTFY_SERVER_URL,
                KEY_NTFY_TOPIC,
                KEY_VOICE_SPEED,
                KEY_VOICE_ID,
                KEY_BACKUP_PROVIDER,
                KEY_WEBDAV_SERVER_URL,
                KEY_WEBDAV_REMOTE_PATH,
                KEY_WEBDAV_AUTO_SYNC,
                KEY_WEBDAV_SYNC_INTERVAL_HOURS,
                KEY_S3_ENDPOINT_URL,
                KEY_S3_BUCKET,
                KEY_S3_REGION,
                KEY_S3_PREFIX,
            ),
            inMemoryUpdate = {
                _themePreset.value = preset
                _themeMode.value = restoredMode
                _amoledDarkEnabled.value = portable.amoledDarkEnabled
                _dynamicColorEnabled.value = portable.dynamicColorEnabled
                _chatFontScale.value = restoredChatFontScale
                _codeFontScale.value = restoredCodeFontScale
                _keepaliveEnabled.value = portable.keepaliveEnabled
                _idleTimeoutMinutes.value = clampedIdle
                _enabledToolGroups.value = restoredGroups
                _ntfyEnabled.value = portable.ntfyEnabled
                _ntfyServerUrl.value = cleanNtfyUrl
                _ntfyTopic.value = cleanNtfyTopic
                _voiceSpeed.value = clampedVoiceSpeed
                _voiceId.value = portable.voiceId
                _backupProvider.value = restoredProvider
                _webdavServerUrl.value = cleanWebdavUrl
                _webdavRemotePath.value = cleanWebdavPath
                _webdavAutoSyncEnabled.value = portable.webdavAutoSyncEnabled
                _webdavSyncIntervalHours.value = clampedSyncInterval
                _s3EndpointUrl.value = cleanS3Endpoint
                _s3Bucket.value = cleanS3Bucket
                _s3Region.value = cleanS3Region
                _s3Prefix.value = cleanS3Prefix
            },
            diskWrite = {
                it.putString(KEY_THEME, preset.storageValue)
                    .putString(KEY_THEME_MODE, restoredMode.storageValue)
                    .putBoolean(KEY_AMOLED_DARK, portable.amoledDarkEnabled)
                    .putBoolean(KEY_DYNAMIC_COLOR, portable.dynamicColorEnabled)
                    .putFloat(KEY_CHAT_FONT_SCALE, restoredChatFontScale)
                    .putFloat(KEY_CODE_FONT_SCALE, restoredCodeFontScale)
                    .putBoolean(KEY_KEEPALIVE, portable.keepaliveEnabled)
                    .putInt(KEY_IDLE_MINUTES, clampedIdle)
                    .putStringSet(KEY_TOOL_GROUPS, restoredGroups.map { g -> g.storageKey }.toSet())
                    .putBoolean(KEY_NTFY_ENABLED, portable.ntfyEnabled)
                    .putString(KEY_NTFY_SERVER_URL, cleanNtfyUrl)
                    .putString(KEY_NTFY_TOPIC, cleanNtfyTopic)
                    .putFloat(KEY_VOICE_SPEED, clampedVoiceSpeed)
                    .putString(KEY_VOICE_ID, portable.voiceId)
                    .putString(KEY_BACKUP_PROVIDER, restoredProvider.storageKey)
                    .putString(KEY_WEBDAV_SERVER_URL, cleanWebdavUrl)
                    .putString(KEY_WEBDAV_REMOTE_PATH, cleanWebdavPath)
                    .putBoolean(KEY_WEBDAV_AUTO_SYNC, portable.webdavAutoSyncEnabled)
                    .putInt(KEY_WEBDAV_SYNC_INTERVAL_HOURS, clampedSyncInterval)
                    .putString(KEY_S3_ENDPOINT_URL, cleanS3Endpoint)
                    .putString(KEY_S3_BUCKET, cleanS3Bucket)
                    .putString(KEY_S3_REGION, cleanS3Region)
                    .putString(KEY_S3_PREFIX, cleanS3Prefix)
            },
        )
    }

    private fun readEnabledToolGroups(sp: SharedPreferences): Set<PhoneToolGroup> {
        val raw = sp.getStringSet(KEY_TOOL_GROUPS, null) ?: return DEFAULT_TOOL_GROUPS
        return raw.mapNotNull { key -> PhoneToolGroup.entries.firstOrNull { it.storageKey == key } }.toSet()
    }

    private fun readAmbientExcludedPackages(sp: SharedPreferences): Set<String> {
        val raw = sp.getStringSet(KEY_AMBIENT_EXCLUDED_PACKAGES, null) ?: return emptySet()
        return raw.mapNotNull { pkg ->
            val clean = pkg.trim().lowercase(java.util.Locale.US)
            clean.takeIf { us.snakepit.agynt.accessibility.AndroidPackageNameValidator.isValid(it) }
        }.toSet()
    }

    private fun readThemePreset(sp: SharedPreferences): AgyntThemePreset {
        val raw = sp.getString(KEY_THEME, AgyntThemePreset.OBSIDIAN.storageValue)
        return AgyntThemePreset.entries.firstOrNull { it.storageValue == raw }
            ?: AgyntThemePreset.OBSIDIAN
    }

    private fun readThemeMode(sp: SharedPreferences): AgyntThemeMode {
        val rawMode = sp.getString(KEY_THEME_MODE, null)
        if (!rawMode.isNullOrBlank()) {
            return AgyntThemeMode.fromStorage(rawMode)
        }
        val legacyRaw = sp.getString(KEY_THEME, null)
        return if (!legacyRaw.isNullOrBlank()) {
            AgyntThemeMode.fromStorage(legacyRaw, fallback = AgyntThemeMode.DARK)
        } else {
            AgyntThemeMode.SYSTEM
        }
    }

    companion object {
        private const val PREFS_NAME = "agynt_prefs"
        private const val KEY_THEME = "theme_preset"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_AMOLED_DARK = "amoled_dark_enabled"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color_enabled"
        private const val KEY_CHAT_FONT_SCALE = "chat_font_scale"
        private const val KEY_CODE_FONT_SCALE = "code_font_scale"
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
        private const val KEY_CACHED_MODEL_OPTIONS_JSON = "cached_model_options_json"
        private const val KEY_QUOTA_AUTO_SYNC = "quota_auto_sync_enabled"
        private const val KEY_QUOTA_NEXT_WAKEUP_MS = "quota_next_reset_wakeup_ms"
        private const val KEY_QUOTA_REFRESH_BACKOFF_ATTEMPTS = "quota_refresh_backoff_attempts"
        private const val KEY_VOICE_SPEED = "voice_speed"
        private const val KEY_VOICE_ID = "voice_id"
        private const val KEY_VOICE_SCREEN_OFF_COCKPIT = "voice_screen_off_cockpit"
        private const val KEY_BACKUP_PROVIDER = "backup_provider"
        private const val KEY_WEBDAV_SERVER_URL = "webdav_server_url"
        private const val KEY_WEBDAV_REMOTE_PATH = "webdav_remote_path"
        private const val KEY_WEBDAV_AUTO_SYNC = "webdav_auto_sync_enabled"
        private const val KEY_WEBDAV_SYNC_INTERVAL_HOURS = "webdav_sync_interval_hours"
        private const val KEY_S3_ENDPOINT_URL = "s3_endpoint_url"
        private const val KEY_S3_BUCKET = "s3_bucket"
        private const val KEY_S3_REGION = "s3_region"
        private const val KEY_S3_PREFIX = "s3_prefix"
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
        const val S3_VAULT_KEY_REF = "s3_credentials"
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
