package us.snakepit.agynt.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

object AgyntTheme {
    val colors: AgyntColors
        @Composable
        @ReadOnlyComposable
        get() = LocalAgyntColors.current

    val textStyles: AgyntScaledTextStyles
        @Composable
        @ReadOnlyComposable
        get() = LocalAgyntTextStyles.current
}

/**
 * Primary Material 3 Expressive theme supporting System/Dark/Light modes,
 * optional pure-black AMOLED dark surfaces, optional API 31+ Material You dynamic color,
 * and independent chat/code typography scaling paired with MotionScheme.expressive().
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AgyntTheme(
    themeMode: AgyntThemeMode = AgyntThemeMode.DARK,
    amoledDark: Boolean = false,
    dynamicColor: Boolean = false,
    chatFontScale: Float = AgyntFontScale.DEFAULT_CHAT_SCALE,
    codeFontScale: Float = AgyntFontScale.DEFAULT_CODE_SCALE,
    content: @Composable () -> Unit,
) {
    val systemInDark = isSystemInDarkTheme()
    val isLight = themeMode.resolveIsLight(systemInDark)
    val context = LocalContext.current
    val (agyntColors, colorScheme) = remember(context, isLight, amoledDark, dynamicColor) {
        resolveAgyntThemePalette(
            context = context,
            isLight = isLight,
            amoledDark = amoledDark,
            dynamicColor = dynamicColor,
        )
    }
    val scaledTextStyles = remember(chatFontScale, codeFontScale) {
        AgyntScaledTextStyles.fromScales(
            chatFontScale = chatFontScale,
            codeFontScale = codeFontScale,
        )
    }

    CompositionLocalProvider(
        LocalAgyntColors provides agyntColors,
        LocalAgyntTextStyles provides scaledTextStyles,
    ) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = MotionScheme.expressive(),
            shapes = AgyntShapes.materialShapes,
            typography = AgyntTypography,
            content = content,
        )
    }
}

/**
 * Backward-compatible overload for callers specifying a static [AgyntThemePreset].
 */
@Composable
fun AgyntTheme(
    preset: AgyntThemePreset,
    amoledDark: Boolean = false,
    dynamicColor: Boolean = false,
    chatFontScale: Float = AgyntFontScale.DEFAULT_CHAT_SCALE,
    codeFontScale: Float = AgyntFontScale.DEFAULT_CODE_SCALE,
    content: @Composable () -> Unit,
) {
    AgyntTheme(
        themeMode = preset.toThemeMode(),
        amoledDark = amoledDark,
        dynamicColor = dynamicColor,
        chatFontScale = chatFontScale,
        codeFontScale = codeFontScale,
        content = content,
    )
}
