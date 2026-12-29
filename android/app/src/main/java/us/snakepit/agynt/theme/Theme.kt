package us.snakepit.agynt.theme

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable

object AgyntTheme {
    val colors: AgyntColors
        @Composable
        @ReadOnlyComposable
        get() = LocalAgyntColors.current
}

/**
 * Enforces dynamicColor = false strictly so wallpaper tinting never leaks into
 * Obsidian or Warm Daylight presets, paired with MotionScheme.expressive().
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AgyntTheme(
    preset: AgyntThemePreset = AgyntThemePreset.OBSIDIAN,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalAgyntColors provides preset.colors(),
    ) {
        MaterialExpressiveTheme(
            colorScheme = preset.materialColorScheme(),
            motionScheme = MotionScheme.expressive(),
            shapes = AgyntShapes.materialShapes,
            typography = AgyntTypography,
            content = content,
        )
    }
}
