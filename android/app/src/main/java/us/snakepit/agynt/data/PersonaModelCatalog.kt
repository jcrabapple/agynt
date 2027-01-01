package us.snakepit.agynt.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import us.snakepit.agynt.acp.ConfigChoice
import us.snakepit.agynt.acp.ConfigOption

/**
 * Pure-JVM validator for custom ACP model IDs entered via the persona model picker fallback.
 */
object ModelIdValidator {
    private const val MAX_LENGTH = 128
    private val VALID_MODEL_ID_REGEX = Regex("""^[a-zA-Z0-9][a-zA-Z0-9._:/-]{0,127}$""")

    fun isValid(modelId: String): Boolean {
        val trimmed = modelId.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) return false
        return VALID_MODEL_ID_REGEX.matches(trimmed)
    }

    fun validationError(modelId: String): String? {
        val trimmed = modelId.trim()
        return when {
            trimmed.isEmpty() -> "Enter a model ID or choose an option above."
            trimmed.length > MAX_LENGTH -> "Model ID must be at most $MAX_LENGTH characters."
            trimmed.any { it.isWhitespace() } -> "Model ID cannot contain spaces."
            !VALID_MODEL_ID_REGEX.matches(trimmed) ->
                "Use letters, digits, hyphens, dots, underscores, slashes, or colons."
            else -> null
        }
    }
}

@Serializable
data class CachedModelChoice(
    val value: String,
    val name: String,
)

/**
 * Combined live + locally cached ACP model options for the persona model picker.
 */
data class PersonaModelCatalogState(
    val liveChoices: List<ConfigChoice> = emptyList(),
    val cachedChoices: List<ConfigChoice> = emptyList(),
) {
    val isLive: Boolean
        get() = liveChoices.isNotEmpty()

    val effectiveChoices: List<ConfigChoice>
        get() = if (liveChoices.isNotEmpty()) liveChoices else cachedChoices

    fun isKnownModelId(modelId: String): Boolean {
        val clean = modelId.trim()
        if (clean.isEmpty()) return false
        return effectiveChoices.any { it.value == clean }
    }

    fun resolveDisplayName(modelId: String?): String {
        val clean = modelId?.trim().orEmpty()
        if (clean.isEmpty()) return "CLI default"
        return effectiveChoices.firstOrNull { it.value == clean }?.name
            ?: cachedChoices.firstOrNull { it.value == clean }?.name
            ?: clean
    }

    fun sourceSubtitle(modelId: String?, effortLabel: String? = null): String {
        val clean = modelId?.trim().orEmpty()
        val base = when {
            clean.isEmpty() -> "Inherits active CLI default"
            liveChoices.any { it.value == clean } -> "Live ACP option"
            cachedChoices.any { it.value == clean } -> "Cached ACP option"
            else -> "Custom model ID"
        }
        val cleanEffort = effortLabel?.trim()?.takeIf { it.isNotEmpty() }
        return if (cleanEffort != null) "$base · Effort: $cleanEffort" else base
    }

    companion object {
        fun extractModelChoices(configOptions: List<ConfigOption>): List<ConfigChoice> {
            val modelOpt = configOptions.firstOrNull { opt ->
                opt.id.equals("model", ignoreCase = true) ||
                    opt.category.equals("model", ignoreCase = true)
            } ?: return emptyList()
            return modelOpt.options
                .filter { it.value.isNotBlank() }
                .distinctBy { it.value }
        }

        fun encodeChoices(choices: List<ConfigChoice>, json: Json = SharedClients.json): String {
            val serializable = choices
                .filter { it.value.isNotBlank() }
                .distinctBy { it.value }
                .map { CachedModelChoice(value = it.value.trim(), name = it.name.trim().ifEmpty { it.value.trim() }) }
            return json.encodeToString(ListSerializer(CachedModelChoice.serializer()), serializable)
        }

        fun decodeChoices(rawJson: String?, json: Json = SharedClients.json): List<ConfigChoice> {
            if (rawJson.isNullOrBlank()) return emptyList()
            val decoded = runCatching {
                json.decodeFromString(ListSerializer(CachedModelChoice.serializer()), rawJson)
            }.getOrNull() ?: return emptyList()
            return decoded
                .filter { it.value.isNotBlank() }
                .distinctBy { it.value }
                .map { ConfigChoice(value = it.value, name = it.name.ifBlank { it.value }) }
        }
    }
}

/**
 * Non-blocking warning surfaced in chat when a persona's configured defaultModelId
 * could not be applied on session start.
 */
data class PersonaModelWarning(
    val personaName: String,
    val modelId: String,
    val detail: String,
)
