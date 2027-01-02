package us.snakepit.agynt.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

object AgyntFontScale {
    const val CHAT_MIN = 0.85f
    const val CHAT_MAX = 1.50f
    const val CHAT_STEP = 0.05f
    const val CHAT_STEPS = 12
    const val DEFAULT_CHAT_SCALE = 1.0f

    const val CODE_MIN = 0.80f
    const val CODE_MAX = 1.40f
    const val CODE_STEP = 0.05f
    const val CODE_STEPS = 11
    const val DEFAULT_CODE_SCALE = 1.0f

    fun snapChatScale(value: Float): Float = snap(value, CHAT_MIN, CHAT_MAX, CHAT_STEP)

    fun snapCodeScale(value: Float): Float = snap(value, CODE_MIN, CODE_MAX, CODE_STEP)

    fun formatPercent(scale: Float): String = "${(scale * 100f).roundToInt()}%"

    private fun snap(value: Float, min: Float, max: Float, step: Float): Float {
        if (!value.isFinite()) return 1.0f
        val clamped = value.coerceIn(min, max)
        val steps = ((clamped - min) / step).roundToInt()
        val snapped = min + steps * step
        return ((snapped * 100f).roundToInt() / 100f).coerceIn(min, max)
    }
}

object AgyntTextStyles {
    val bodyProse = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    )
    val monoCode = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 18.5.sp,
        fontFeatureSettings = "tnum",
    )
    val monoMicro = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum",
    )
}

@Immutable
data class AgyntScaledTextStyles(
    val chatFontScale: Float,
    val codeFontScale: Float,
    val bodyProse: TextStyle,
    val monoCode: TextStyle,
    val monoMicro: TextStyle,
) {
    fun headingForLevel(level: Int): TextStyle = when (level) {
        1 -> TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = (22f * chatFontScale).sp,
            lineHeight = (28f * chatFontScale).sp,
            letterSpacing = (-0.3).sp,
        )
        2 -> TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = (20f * chatFontScale).sp,
            lineHeight = (26f * chatFontScale).sp,
            letterSpacing = (-0.25).sp,
        )
        3 -> TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = (18f * chatFontScale).sp,
            lineHeight = (24f * chatFontScale).sp,
            letterSpacing = (-0.15).sp,
        )
        4 -> TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = (17f * chatFontScale).sp,
            lineHeight = (23f * chatFontScale).sp,
        )
        5 -> TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = (16f * chatFontScale).sp,
            lineHeight = (22f * chatFontScale).sp,
        )
        else -> TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontSize = (16f * chatFontScale).sp,
            lineHeight = (22f * chatFontScale).sp,
        )
    }

    companion object {
        fun fromScales(
            chatFontScale: Float = AgyntFontScale.DEFAULT_CHAT_SCALE,
            codeFontScale: Float = AgyntFontScale.DEFAULT_CODE_SCALE,
        ): AgyntScaledTextStyles {
            val safeChat = AgyntFontScale.snapChatScale(chatFontScale)
            val safeCode = AgyntFontScale.snapCodeScale(codeFontScale)
            return AgyntScaledTextStyles(
                chatFontScale = safeChat,
                codeFontScale = safeCode,
                bodyProse = AgyntTextStyles.bodyProse.copy(
                    fontSize = (16f * safeChat).sp,
                    lineHeight = (24f * safeChat).sp,
                ),
                monoCode = AgyntTextStyles.monoCode.copy(
                    fontSize = (12.5f * safeCode).sp,
                    lineHeight = (18.5f * safeCode).sp,
                ),
                monoMicro = AgyntTextStyles.monoMicro.copy(
                    fontSize = (11f * safeCode).sp,
                    lineHeight = (15f * safeCode).sp,
                ),
            )
        }
    }
}

val LocalAgyntTextStyles = staticCompositionLocalOf {
    AgyntScaledTextStyles.fromScales()
}

val AgyntTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.25).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = AgyntTextStyles.bodyProse,
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 19.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.15.sp,
    ),
)
