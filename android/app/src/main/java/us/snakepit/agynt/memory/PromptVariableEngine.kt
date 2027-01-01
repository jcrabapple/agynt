package us.snakepit.agynt.memory

import android.os.Build
import us.snakepit.agynt.data.PersonaRecord
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Metadata for a built-in dynamic persona prompt placeholder.
 */
data class PromptVariableSpec(
    val key: String,
    val label: String,
    val description: String,
) {
    val token: String
        get() = "{{$key}}"
}

/**
 * Evaluation context for [PromptVariableEngine]. All fields can be injected
 * deterministically in unit tests or populated from live Android runtime state.
 */
data class PromptVariableContext(
    val now: Instant = Instant.now(),
    val zoneId: ZoneId = ZoneId.systemDefault(),
    val locale: Locale = Locale.getDefault(),
    val modelId: String? = null,
    val modelName: String? = null,
    val personaName: String = "Agynt",
    val deviceInfo: String = defaultDeviceInfo(),
    val systemVersion: String = defaultSystemVersion(),
) {
    companion object {
        fun forPersona(
            persona: PersonaRecord,
            activeModelId: String? = persona.defaultModelId,
            activeModelName: String? = null,
            now: Instant = Instant.now(),
            zoneId: ZoneId = ZoneId.systemDefault(),
            locale: Locale = Locale.getDefault(),
            deviceInfo: String = defaultDeviceInfo(),
            systemVersion: String = defaultSystemVersion(),
        ): PromptVariableContext = PromptVariableContext(
            now = now,
            zoneId = zoneId,
            locale = locale,
            modelId = activeModelId?.trim()?.takeIf { it.isNotEmpty() },
            modelName = activeModelName?.trim()?.takeIf { it.isNotEmpty() },
            personaName = persona.displayName.trim().ifEmpty { persona.slug },
            deviceInfo = deviceInfo,
            systemVersion = systemVersion,
        )

        fun defaultDeviceInfo(): String {
            val manufacturer = runCatching { Build.MANUFACTURER }.getOrNull().orEmpty().trim()
            val model = runCatching { Build.MODEL }.getOrNull().orEmpty().trim()
            val combined = when {
                manufacturer.isEmpty() && model.isEmpty() -> "Android device"
                manufacturer.isEmpty() -> model
                model.isEmpty() -> manufacturer
                model.startsWith(manufacturer, ignoreCase = true) -> model
                else -> "$manufacturer $model"
            }
            return combined
        }

        fun defaultSystemVersion(): String {
            val release = runCatching { Build.VERSION.RELEASE }.getOrNull().orEmpty().trim()
            val sdk = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0)
            return when {
                release.isNotEmpty() && sdk > 0 -> "Android $release (API $sdk)"
                release.isNotEmpty() -> "Android $release"
                sdk > 0 -> "Android API $sdk"
                else -> "Android"
            }
        }
    }
}

/**
 * Pure-JVM dynamic `{{variable}}` interpolation engine for persona prompts.
 *
 * Raw templates remain intact in `personas/<slug>.md` and `SOUL.md`; this engine
 * resolves built-in placeholders when generating `.gemini/config/agents/<slug>.md`
 * or rendering the live preview in the persona editor. Unknown `{{tokens}}` are
 * preserved verbatim so literal Markdown, mustache templates, or code snippets
 * inside prompts never break.
 */
object PromptVariableEngine {
    const val KEY_CUR_DATE = "cur_date"
    const val KEY_CUR_TIME = "cur_time"
    const val KEY_CUR_DATETIME = "cur_datetime"
    const val KEY_TIMEZONE = "timezone"
    const val KEY_LOCALE = "locale"
    const val KEY_MODEL_ID = "model_id"
    const val KEY_MODEL_NAME = "model_name"
    const val KEY_PERSONA_NAME = "persona_name"
    const val KEY_DEVICE_INFO = "device_info"
    const val KEY_SYSTEM_VERSION = "system_version"

    val BUILTIN_VARIABLES: List<PromptVariableSpec> = listOf(
        PromptVariableSpec(KEY_CUR_DATE, "Current date", "Local ISO date (YYYY-MM-DD)"),
        PromptVariableSpec(KEY_TIMEZONE, "Timezone", "IANA timezone ID (e.g. UTC)"),
        PromptVariableSpec(KEY_MODEL_NAME, "Model name", "Display label of the active model"),
        PromptVariableSpec(KEY_PERSONA_NAME, "Persona name", "Display name of the active persona"),
        PromptVariableSpec(KEY_LOCALE, "Locale", "Device language tag (e.g. en-US)"),
        PromptVariableSpec(KEY_CUR_TIME, "Current time", "Local 24-hour time (HH:mm)"),
        PromptVariableSpec(KEY_CUR_DATETIME, "Date & time", "Local date and time (YYYY-MM-DD HH:mm)"),
        PromptVariableSpec(KEY_MODEL_ID, "Model ID", "Raw ACP model identifier"),
        PromptVariableSpec(KEY_DEVICE_INFO, "Device info", "Device manufacturer and model"),
        PromptVariableSpec(KEY_SYSTEM_VERSION, "System version", "Android OS release and API level"),
    )

    val KNOWN_KEYS: Set<String> = BUILTIN_VARIABLES.mapTo(LinkedHashSet()) { it.key }

    private val PLACEHOLDER_REGEX = Regex("""\{\{([a-zA-Z0-9_]+)\}\}""")
    private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val DATETIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    /**
     * Resolves the map of all 10 built-in variable keys to their concrete string values.
     */
    fun resolveValues(context: PromptVariableContext): Map<String, String> {
        val zoned = context.now.atZone(context.zoneId)
        val resolvedModelId = context.modelId?.trim()?.takeIf { it.isNotEmpty() } ?: "default"
        val resolvedModelName = context.modelName?.trim()?.takeIf { it.isNotEmpty() }
            ?: context.modelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: "CLI default"
        val resolvedPersona = context.personaName.trim().ifEmpty { "Agynt" }
        val resolvedLocale = context.locale.toLanguageTag().ifBlank { "en-US" }
        val resolvedDevice = context.deviceInfo.trim().ifEmpty { "Android device" }
        val resolvedSystem = context.systemVersion.trim().ifEmpty { "Android" }

        return mapOf(
            KEY_CUR_DATE to zoned.format(DATE_FORMATTER),
            KEY_CUR_TIME to zoned.format(TIME_FORMATTER),
            KEY_CUR_DATETIME to zoned.format(DATETIME_FORMATTER),
            KEY_TIMEZONE to context.zoneId.id,
            KEY_LOCALE to resolvedLocale,
            KEY_MODEL_ID to resolvedModelId,
            KEY_MODEL_NAME to resolvedModelName,
            KEY_PERSONA_NAME to resolvedPersona,
            KEY_DEVICE_INFO to resolvedDevice,
            KEY_SYSTEM_VERSION to resolvedSystem,
        )
    }

    /**
     * Interpolates known built-in `{{variable}}` placeholders in [template] using [context].
     * Any unknown `{{placeholder}}` is preserved verbatim.
     */
    fun interpolate(template: String, context: PromptVariableContext): String {
        if (!template.contains("{{")) return template
        val values = resolveValues(context)
        return PLACEHOLDER_REGEX.replace(template) { match ->
            val key = match.groupValues[1]
            values[key] ?: match.value
        }
    }

    /**
     * Returns character index ranges (inclusive) for all known built-in `{{variable}}`
     * tokens in [text], suitable for inline syntax highlighting in the prompt editor.
     */
    fun findKnownTokenRanges(text: String): List<IntRange> {
        if (!text.contains("{{")) return emptyList()
        return PLACEHOLDER_REGEX.findAll(text)
            .filter { it.groupValues[1] in KNOWN_KEYS }
            .map { it.range }
            .toList()
    }
}
