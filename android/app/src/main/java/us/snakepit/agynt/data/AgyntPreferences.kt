package us.snakepit.agynt.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import us.snakepit.agynt.theme.AgyntThemePreset

enum class PhoneToolGroup(
    val storageKey: String,
    val label: String,
    val description: String,
) {
    DEVICE_AND_NOTES("device_notes", "Device, Notes & Reminders", "Battery/network status, memory search, notes, reminders, and share inbox"),
    CLIPBOARD("clipboard", "Clipboard", "Read clipboard (Tier 1) and write with approval (Tier 2)"),
    CALENDAR("calendar", "Calendar", "Read events (Tier 1) and create events with approval (Tier 2)"),
    ANDROID_INTENTS("intents", "Actions & Notifications", "Open links, draft emails/SMS, and post notifications with approval"),
}

class AgyntPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _themePreset = MutableStateFlow(readThemePreset())
    val themePreset: StateFlow<AgyntThemePreset> = _themePreset.asStateFlow()

    private val _keepaliveEnabled = MutableStateFlow(prefs.getBoolean(KEY_KEEPALIVE, true))
    val keepaliveEnabled: StateFlow<Boolean> = _keepaliveEnabled.asStateFlow()

    private val _idleTimeoutMinutes = MutableStateFlow(prefs.getInt(KEY_IDLE_MINUTES, DEFAULT_IDLE_MINUTES))
    val idleTimeoutMinutes: StateFlow<Int> = _idleTimeoutMinutes.asStateFlow()

    private val _enabledToolGroups = MutableStateFlow(readEnabledToolGroups())
    val enabledToolGroups: StateFlow<Set<PhoneToolGroup>> = _enabledToolGroups.asStateFlow()

    fun setThemePreset(preset: AgyntThemePreset) {
        prefs.edit().putString(KEY_THEME, preset.storageValue).apply()
        _themePreset.value = preset
    }

    fun setKeepaliveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEPALIVE, enabled).apply()
        _keepaliveEnabled.value = enabled
    }

    fun setIdleTimeoutMinutes(minutes: Int) {
        val clamped = minutes.coerceAtLeast(0)
        prefs.edit().putInt(KEY_IDLE_MINUTES, clamped).apply()
        _idleTimeoutMinutes.value = clamped
    }

    fun setToolGroupEnabled(group: PhoneToolGroup, enabled: Boolean) {
        val updated = _enabledToolGroups.value.toMutableSet()
        if (enabled) updated.add(group) else updated.remove(group)
        prefs.edit().putStringSet(KEY_TOOL_GROUPS, updated.map { it.storageKey }.toSet()).apply()
        _enabledToolGroups.value = updated
    }

    var hasPromptedNotifications: Boolean
        get() = prefs.getBoolean(KEY_PROMPTED_NOTIFICATIONS, false)
        private set(value) {
            prefs.edit().putBoolean(KEY_PROMPTED_NOTIFICATIONS, value).apply()
        }

    fun markNotificationsPrompted() {
        hasPromptedNotifications = true
    }

    private fun readEnabledToolGroups(): Set<PhoneToolGroup> {
        val raw = prefs.getStringSet(KEY_TOOL_GROUPS, null) ?: return DEFAULT_TOOL_GROUPS
        return raw.mapNotNull { key -> PhoneToolGroup.entries.firstOrNull { it.storageKey == key } }.toSet()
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
        private const val KEY_PROMPTED_NOTIFICATIONS = "has_prompted_notifications"
        const val DEFAULT_IDLE_MINUTES = 10
        val DEFAULT_TOOL_GROUPS: Set<PhoneToolGroup> = setOf(
            PhoneToolGroup.DEVICE_AND_NOTES,
            PhoneToolGroup.CLIPBOARD,
            PhoneToolGroup.ANDROID_INTENTS,
        )
    }
}
