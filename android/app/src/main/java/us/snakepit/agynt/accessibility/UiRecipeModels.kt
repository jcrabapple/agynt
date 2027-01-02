package us.snakepit.agynt.accessibility

import kotlinx.serialization.Serializable
import us.snakepit.agynt.runtime.SecretRedactor
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

@Serializable
data class RelativeBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    companion object {
        fun fromScreenBounds(
            bounds: ScreenBounds?,
            screenWidth: Int,
            screenHeight: Int,
        ): RelativeBounds? {
            if (bounds == null || bounds.isEmpty || screenWidth <= 0 || screenHeight <= 0) return null
            val w = screenWidth.toFloat()
            val h = screenHeight.toFloat()
            return RelativeBounds(
                left = (bounds.left / w).coerceIn(0f, 1f),
                top = (bounds.top / h).coerceIn(0f, 1f),
                right = (bounds.right / w).coerceIn(0f, 1f),
                bottom = (bounds.bottom / h).coerceIn(0f, 1f),
            )
        }
    }
}

@Serializable
data class SemanticNodeLocator(
    val packageName: String,
    val viewIdResourceName: String = "",
    val contentDescription: String = "",
    val text: String = "",
    val className: String = "",
    val relativeBounds: RelativeBounds? = null,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val password: Boolean = false,
) {
    fun toSummary(nodeId: String = "semantic"): UiNodeSummary = UiNodeSummary(
        nodeId = nodeId,
        className = className,
        text = if (password) "" else text,
        contentDescription = contentDescription,
        packageName = packageName,
        clickable = clickable,
        editable = editable,
        scrollable = scrollable,
        password = password,
        bounds = "",
        viewIdResourceName = viewIdResourceName,
    )

    fun primaryMatchHint(): String = when {
        viewIdResourceName.isNotBlank() -> "matched by resource ID"
        contentDescription.isNotBlank() -> "matched by description"
        text.isNotBlank() -> "matched by text"
        relativeBounds != null -> "matched by relative bounds"
        else -> "matched by class"
    }

    companion object {
        fun fromNodeSummary(
            summary: UiNodeSummary,
            screenWidth: Int = 0,
            screenHeight: Int = 0,
        ): SemanticNodeLocator {
            val safeText = if (summary.password) "" else UiRecipeSanitizer.redactLabel(summary.text)
            val safeDesc = UiRecipeSanitizer.redactLabel(summary.contentDescription)
            val parsedBounds = ScreenBounds.parse(summary.bounds)
            return SemanticNodeLocator(
                packageName = summary.packageName.trim(),
                viewIdResourceName = summary.viewIdResourceName.trim(),
                contentDescription = safeDesc,
                text = safeText,
                className = summary.className.trim(),
                relativeBounds = RelativeBounds.fromScreenBounds(parsedBounds, screenWidth, screenHeight),
                clickable = summary.clickable,
                editable = summary.editable,
                scrollable = summary.scrollable,
                password = summary.password,
            )
        }
    }
}

data class SemanticMatchCandidate(
    val index: Int,
    val summary: UiNodeSummary,
    val strategy: String,
    val score: Int,
)

/**
 * Matches a recorded [SemanticNodeLocator] against live [UiNodeSummary] candidates
 * in priority order:
 * 1. Package + resource ID (`viewIdResourceName`)
 * 2. Package + content description (+ class)
 * 3. Package + text (+ class)
 * 4. Package + class + relative bounds fallback
 */
object SemanticNodeMatcher {
    private const val MAX_RELATIVE_CENTER_DISTANCE = 0.22f

    fun findBestMatch(
        locator: SemanticNodeLocator,
        candidates: List<UiNodeSummary>,
        screenWidth: Int = 0,
        screenHeight: Int = 0,
        requireEditable: Boolean = false,
    ): SemanticMatchCandidate? {
        val expectedPkg = locator.packageName.trim()
        if (expectedPkg.isEmpty()) return null

        var best: SemanticMatchCandidate? = null
        candidates.forEachIndexed { idx, candidate ->
            if (candidate.packageName.trim() != expectedPkg) return@forEachIndexed
            if (requireEditable && !candidate.editable) return@forEachIndexed

            val scored = scoreCandidate(locator, candidate, screenWidth, screenHeight) ?: return@forEachIndexed
            val match = SemanticMatchCandidate(
                index = idx,
                summary = candidate,
                strategy = scored.first,
                score = scored.second,
            )
            val currentBest = best
            if (currentBest == null || match.score > currentBest.score) {
                best = match
            }
        }
        return best
    }

    private fun scoreCandidate(
        locator: SemanticNodeLocator,
        live: UiNodeSummary,
        screenWidth: Int,
        screenHeight: Int,
    ): Pair<String, Int>? {
        val classMatches = locator.className.isBlank() ||
            live.className.equals(locator.className, ignoreCase = false) ||
            live.className.substringAfterLast('.') == locator.className.substringAfterLast('.')

        val liveRelative = RelativeBounds.fromScreenBounds(
            ScreenBounds.parse(live.bounds),
            screenWidth,
            screenHeight,
        )
        val boundsBonus = computeRelativeBoundsBonus(locator.relativeBounds, liveRelative)

        // 1. Resource ID match (highest portability across layout shifts & localization)
        if (locator.viewIdResourceName.isNotBlank() &&
            live.viewIdResourceName.isNotBlank() &&
            live.viewIdResourceName == locator.viewIdResourceName
        ) {
            var score = 1000
            if (classMatches) score += 80
            if (locator.contentDescription.isNotBlank() &&
                live.contentDescription.equals(locator.contentDescription, ignoreCase = true)
            ) {
                score += 60
            }
            if (locator.text.isNotBlank() &&
                !live.password &&
                live.text.equals(locator.text, ignoreCase = true)
            ) {
                score += 60
            }
            score += boundsBonus
            return "matched by resource ID" to score
        }

        // 2. Content description match
        if (locator.contentDescription.isNotBlank() &&
            live.contentDescription.equals(locator.contentDescription, ignoreCase = true) &&
            classMatches
        ) {
            var score = 700
            if (locator.text.isNotBlank() && !live.password && live.text.equals(locator.text, ignoreCase = true)) {
                score += 50
            }
            score += boundsBonus
            return "matched by description" to score
        }

        // 3. Text match (never match password text)
        if (!locator.password &&
            !live.password &&
            locator.text.isNotBlank() &&
            live.text.equals(locator.text, ignoreCase = true) &&
            classMatches
        ) {
            return "matched by text" to (500 + boundsBonus)
        }

        // 4. Class + relative bounds fallback
        if (classMatches && locator.relativeBounds != null && liveRelative != null) {
            val dist = hypot(
                (locator.relativeBounds.centerX - liveRelative.centerX).toDouble(),
                (locator.relativeBounds.centerY - liveRelative.centerY).toDouble(),
            ).toFloat()
            if (dist <= MAX_RELATIVE_CENTER_DISTANCE) {
                val iou = computeIoU(locator.relativeBounds, liveRelative)
                val score = 200 + ((1f - dist / MAX_RELATIVE_CENTER_DISTANCE) * 100f).toInt() + (iou * 80f).toInt()
                return "matched by relative bounds" to score
            }
        }

        return null
    }

    private fun computeRelativeBoundsBonus(expected: RelativeBounds?, actual: RelativeBounds?): Int {
        if (expected == null || actual == null) return 0
        val dist = hypot(
            (expected.centerX - actual.centerX).toDouble(),
            (expected.centerY - actual.centerY).toDouble(),
        ).toFloat()
        return ((1f - dist.coerceIn(0f, 1f)) * 40f).toInt()
    }

    private fun computeIoU(a: RelativeBounds, b: RelativeBounds): Float {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)
        val interW = (interRight - interLeft).coerceAtLeast(0f)
        val interH = (interBottom - interTop).coerceAtLeast(0f)
        val interArea = interW * interH
        val unionArea = (a.width * a.height) + (b.width * b.height) - interArea
        return if (unionArea <= 0f) 0f else (interArea / unionArea).coerceIn(0f, 1f)
    }
}

@Serializable
enum class UiRecipeActionType {
    APP_LAUNCH,
    TAP,
    TYPE,
    SCROLL,
    WAIT_FOR_ELEMENT,
    EXTRACT_TEXT,
    ;

    fun toolName(): String = when (this) {
        APP_LAUNCH -> "app_launch"
        TAP -> "screen_tap"
        TYPE -> "screen_type"
        SCROLL -> "screen_scroll"
        WAIT_FOR_ELEMENT -> "screen_wait_for_element"
        EXTRACT_TEXT -> "screen_extract_text"
    }

    fun displayTitle(): String = when (this) {
        APP_LAUNCH -> "Launch app"
        TAP -> "Tap"
        TYPE -> "Type text"
        SCROLL -> "Scroll"
        WAIT_FOR_ELEMENT -> "Wait for element"
        EXTRACT_TEXT -> "Extract text"
    }
}

@Serializable
data class UiRecipeStep(
    val stepId: String = "step_${UUID.randomUUID().toString().take(8)}",
    val action: UiRecipeActionType,
    val label: String,
    val targetPackage: String = "",
    val locator: SemanticNodeLocator? = null,
    val textValue: String = "",
    val parameterName: String? = null,
    val scrollDirection: ScrollDirection? = null,
    val matchHint: String = "",
    val redactedSecret: Boolean = false,
    val outputKey: String? = null,
    val waitTimeoutMs: Long? = null,
) {
    fun effectiveWaitTimeoutMs(): Long =
        UiRecipeSanitizer.clampWaitTimeoutMs(waitTimeoutMs) ?: DEFAULT_WAIT_TIMEOUT_MS

    fun effectiveOutputKey(): String =
        UiRecipeSanitizer.sanitizeOutputKey(outputKey.orEmpty())

    companion object {
        const val IMPLICIT_WAIT_TIMEOUT_MS = 4_000L
        const val DEFAULT_WAIT_TIMEOUT_MS = 4_000L
        const val MIN_WAIT_TIMEOUT_MS = 500L
        const val MAX_EXPLICIT_WAIT_TIMEOUT_MS = 15_000L
    }
    fun sensitivityCheck(): SensitiveActionCheck {
        val effectivePkg = targetPackage.ifBlank { locator?.packageName.orEmpty() }.ifBlank { null }
        val node = locator?.toSummary(stepId)
        val typed = if (action == UiRecipeActionType.TYPE) textValue.ifBlank { null } else null
        return SensitiveUiActionDetector.inspect(
            action = action.toolName(),
            node = node,
            typedText = typed,
            targetPackage = effectivePkg,
        )
    }

    fun autoPauseReason(): String? {
        if (redactedSecret || locator?.password == true) {
            return "password or secret input"
        }
        val check = sensitivityCheck()
        if (!check.isSensitive) return null
        val raw = check.reason.orEmpty()
        return when {
            raw.contains("Password", ignoreCase = true) -> "password or PIN field"
            raw.contains("Payment", ignoreCase = true) -> "payment control"
            raw.contains("Destructive", ignoreCase = true) -> "destructive control"
            raw.contains("Message send", ignoreCase = true) -> "send or submit control"
            raw.contains("secret", ignoreCase = true) -> "secret input"
            raw.isNotBlank() -> raw.lowercase(Locale.US)
            else -> "sensitive control"
        }
    }
}

@Serializable
data class UiRecipeParameter(
    val name: String,
    val defaultValue: String = "",
)

data class UiRecipe(
    val recipeId: String,
    val name: String,
    val targetPackage: String,
    val targetAppLabel: String,
    val steps: List<UiRecipeStep>,
    val parameters: List<UiRecipeParameter>,
    val createdAt: String,
    val updatedAt: String,
) {
    fun syncParametersFromSteps(): UiRecipe {
        val existingDefaults = parameters.associate { it.name to it.defaultValue }
        val seen = LinkedHashSet<String>()
        val synced = mutableListOf<UiRecipeParameter>()
        for (step in steps) {
            val param = step.parameterName?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (seen.add(param)) {
                val safeDefault = UiRecipeSanitizer.sanitizeParameterDefault(
                    raw = existingDefaults[param].orEmpty(),
                    isPassword = step.locator?.password == true || step.redactedSecret,
                )
                synced.add(UiRecipeParameter(name = param, defaultValue = safeDefault))
            }
        }
        return copy(parameters = synced)
    }

    fun outputKeys(): List<String> = steps
        .filter { it.action == UiRecipeActionType.EXTRACT_TEXT }
        .map { it.effectiveOutputKey() }
        .distinct()

    fun missingRequiredParameters(providedParams: Map<String, String> = emptyMap()): List<UiRecipeParameter> {
        val synced = syncParametersFromSteps().parameters
        val placeholderRegex = Regex("""\{\{\s*([a-zA-Z0-9_]+)\s*\}\}""")
        val inlineNames = LinkedHashSet<String>()
        for (step in steps) {
            if (step.action == UiRecipeActionType.TYPE && step.parameterName.isNullOrBlank()) {
                placeholderRegex.findAll(step.textValue).forEach { m ->
                    inlineNames.add(m.groupValues[1])
                }
            }
        }
        val allParams = LinkedHashMap<String, UiRecipeParameter>()
        synced.forEach { allParams[it.name] = it }
        inlineNames.forEach { name ->
            if (name !in allParams) {
                allParams[name] = UiRecipeParameter(name = name, defaultValue = "")
            }
        }
        return allParams.values.filter { param ->
            val supplied = providedParams[param.name]?.takeIf { it.isNotBlank() }
            supplied == null && param.defaultValue.isBlank()
        }
    }
}

/**
 * Guarantees that password inputs, PIN fields, and secret tokens never enter recipe storage.
 */
object UiRecipeSanitizer {
    private val pinOnlyRegex = Regex("""^\d{4,8}$""")

    fun isSecretOrSensitiveText(text: String, isPasswordField: Boolean = false): Boolean {
        if (isPasswordField) return true
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (SecretRedactor.redact(trimmed) != trimmed) return true
        return false
    }

    fun redactLabel(raw: String): String {
        val cleaned = raw.replace('\n', ' ').trim()
        if (cleaned.isEmpty()) return ""
        return SecretRedactor.redact(cleaned).take(120)
    }

    fun sanitizeParameterDefault(raw: String, isPassword: Boolean = false): String {
        if (isPassword || raw.isBlank()) return ""
        if (SecretRedactor.redact(raw) != raw) return ""
        return raw.take(160)
    }

    fun sanitizeParameterName(raw: String): String {
        val normalized = raw.trim()
            .lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9_]+"""), "_")
            .trim('_')
        return normalized.ifBlank { "input" }.take(40)
    }

    fun sanitizeOutputKey(raw: String): String {
        val normalized = raw.trim()
            .lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9_]+"""), "_")
            .trim('_')
        return normalized.ifBlank { "value" }.take(40)
    }

    fun clampWaitTimeoutMs(rawMs: Long?): Long? {
        if (rawMs == null) return null
        return rawMs.coerceIn(
            UiRecipeStep.MIN_WAIT_TIMEOUT_MS,
            UiRecipeStep.MAX_EXPLICIT_WAIT_TIMEOUT_MS,
        )
    }

    fun sanitizeStep(step: UiRecipeStep): UiRecipeStep {
        val sanitizedLocator = step.locator?.let { loc ->
            loc.copy(
                text = if (loc.password) "" else redactLabel(loc.text),
                contentDescription = redactLabel(loc.contentDescription),
            )
        }
        val isPassword = sanitizedLocator?.password == true || step.redactedSecret
        val containsSecret = step.action == UiRecipeActionType.TYPE &&
            (isPassword || isSecretOrSensitiveText(step.textValue, isPasswordField = isPassword) ||
                (isPassword && pinOnlyRegex.matches(step.textValue.trim())))

        val safeText = if (containsSecret) {
            ""
        } else if (step.action == UiRecipeActionType.TYPE) {
            SecretRedactor.redact(step.textValue).take(240)
        } else {
            ""
        }

        val safeParamName = when {
            step.parameterName?.isNotBlank() == true -> sanitizeParameterName(step.parameterName)
            containsSecret && step.action == UiRecipeActionType.TYPE -> "secret_input"
            else -> null
        }

        val safeOutputKey = if (step.action == UiRecipeActionType.EXTRACT_TEXT) {
            sanitizeOutputKey(step.outputKey.orEmpty())
        } else {
            null
        }
        val safeWaitTimeoutMs = if (step.action == UiRecipeActionType.WAIT_FOR_ELEMENT) {
            clampWaitTimeoutMs(step.waitTimeoutMs) ?: UiRecipeStep.DEFAULT_WAIT_TIMEOUT_MS
        } else {
            clampWaitTimeoutMs(step.waitTimeoutMs)
        }

        return step.copy(
            label = redactLabel(step.label).ifBlank { step.action.displayTitle() },
            locator = sanitizedLocator,
            textValue = safeText,
            parameterName = safeParamName,
            redactedSecret = containsSecret || step.redactedSecret,
            outputKey = safeOutputKey,
            waitTimeoutMs = safeWaitTimeoutMs,
        )
    }

    fun sanitize(recipe: UiRecipe): UiRecipe {
        val safeSteps = recipe.steps.map(::sanitizeStep)
        val safeParams = recipe.parameters.map { param ->
            val matchingStep = safeSteps.firstOrNull { it.parameterName == param.name }
            val isSecret = matchingStep?.redactedSecret == true || matchingStep?.locator?.password == true
            param.copy(
                name = sanitizeParameterName(param.name),
                defaultValue = sanitizeParameterDefault(param.defaultValue, isPassword = isSecret),
            )
        }
        return recipe.copy(
            name = redactLabel(recipe.name).ifBlank { "Untitled recipe" },
            targetAppLabel = redactLabel(recipe.targetAppLabel),
            steps = safeSteps,
            parameters = safeParams,
        ).syncParametersFromSteps()
    }
}

object UiRecipeParameterResolver {
    fun resolveText(
        step: UiRecipeStep,
        providedParams: Map<String, String>,
        recipeDefaults: Map<String, String>,
    ): String {
        val paramName = step.parameterName?.trim()?.takeIf { it.isNotEmpty() }
        if (paramName != null) {
            val resolved = providedParams[paramName]
                ?: recipeDefaults[paramName]?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException(
                    "Missing required recipe parameter '$paramName' for step '${step.label}'.",
                )
            return resolved
        }
        // Also support inline {{param_name}} placeholders inside textValue
        val placeholderRegex = Regex("""\{\{\s*([a-zA-Z0-9_]+)\s*\}\}""")
        return placeholderRegex.replace(step.textValue) { match ->
            val key = match.groupValues[1]
            providedParams[key]
                ?: recipeDefaults[key]?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException(
                    "Missing required recipe parameter '$key' for step '${step.label}'.",
                )
        }
    }

    fun formatStepPreviewValue(
        step: UiRecipeStep,
        resolvedText: String?,
    ): String {
        if (step.action != UiRecipeActionType.TYPE) return ""
        val isPassword = step.locator?.password == true || step.redactedSecret
        val value = resolvedText ?: step.textValue
        return when {
            isPassword -> "[PASSWORD]"
            SecretRedactor.redact(value) != value -> "[REDACTED]"
            else -> "\"${value.take(60)}\""
        }
    }
}
