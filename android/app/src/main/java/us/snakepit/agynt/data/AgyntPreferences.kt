package us.snakepit.agynt.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import us.snakepit.agynt.theme.AgyntThemePreset

class AgyntPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _themePreset = MutableStateFlow(readThemePreset())
    val themePreset: StateFlow<AgyntThemePreset> = _themePreset.asStateFlow()

    private val _keepaliveEnabled = MutableStateFlow(prefs.getBoolean(KEY_KEEPALIVE, true))
    val keepaliveEnabled: StateFlow<Boolean> = _keepaliveEnabled.asStateFlow()

    private val _idleTimeoutMinutes = MutableStateFlow(prefs.getInt(KEY_IDLE_MINUTES, DEFAULT_IDLE_MINUTES))
    val idleTimeoutMinutes: StateFlow<Int> = _idleTimeoutMinutes.asStateFlow()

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
        const val DEFAULT_IDLE_MINUTES = 10
    }
}
