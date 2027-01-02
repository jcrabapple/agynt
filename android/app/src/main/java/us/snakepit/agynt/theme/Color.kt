package us.snakepit.agynt.theme

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import kotlin.math.pow

enum class AgyntThemeMode(
    val storageValue: String,
    val label: String,
) {
    SYSTEM("system", "System"),
    DARK("dark", "Dark"),
    LIGHT("light", "Light"),
    ;

    fun resolveIsLight(systemInDarkTheme: Boolean): Boolean = when (this) {
        SYSTEM -> !systemInDarkTheme
        DARK -> false
        LIGHT -> true
    }

    fun toLegacyPreset(): AgyntThemePreset = when (this) {
        LIGHT -> AgyntThemePreset.WARM_DAYLIGHT
        DARK, SYSTEM -> AgyntThemePreset.OBSIDIAN
    }

    companion object {
        fun fromStorage(raw: String?, fallback: AgyntThemeMode = SYSTEM): AgyntThemeMode {
            return when (raw?.trim()?.lowercase()) {
                "system" -> SYSTEM
                "dark", "obsidian" -> DARK
                "light", "warm-daylight" -> LIGHT
                else -> fallback
            }
        }
    }
}

enum class AgyntThemePreset(
    val storageValue: String,
    val label: String,
    val isLight: Boolean,
) {
    OBSIDIAN("obsidian", "Obsidian", false),
    WARM_DAYLIGHT("warm-daylight", "Warm Daylight", true),
    ;

    fun toThemeMode(): AgyntThemeMode = when (this) {
        OBSIDIAN -> AgyntThemeMode.DARK
        WARM_DAYLIGHT -> AgyntThemeMode.LIGHT
    }

    fun colors(): AgyntColors = when (this) {
        OBSIDIAN -> ObsidianAgyntColors
        WARM_DAYLIGHT -> WarmDaylightAgyntColors
    }

    fun materialColorScheme(): ColorScheme = when (this) {
        OBSIDIAN -> ObsidianDarkColorScheme
        WARM_DAYLIGHT -> WarmDaylightColorScheme
    }
}

/**
 * Pure-black AMOLED surface overrides applied in dark mode when enabled.
 * Literal Color(0x...) declarations live exclusively in this file.
 */
object AmoledPalette {
    val PureBlack = Color(0xFF000000)
    val SurfaceLow = Color(0xFF0C0D12)
    val SurfaceContainer = Color(0xFF14161D)
}

/**
 * Primary Material 3 Expressive Obsidian palette (DESIGN.md).
 * Literal Color(0x...) declarations live exclusively in this file.
 */
object ObsidianPalette {
    val ChassisVoid = Color(0xFF050608)
    val StratumWell = Color(0xFF0B0D12)
    val StratumBase = Color(0xFF111217)
    val StratumRaised = Color(0xFF1C1E26)
    val StratumElevated = Color(0xFF262833)
    val StratumUser = Color(0xFF1C1E26)
    val InlineCodeBg = Color(0xFF141925)
    val InlineCodeInk = Color(0xFF93B4E8)
    val Hairline = Color(0xFF232631)
    val ControlOutline = Color(0xFF757B91)
    val HairlineStrong = ControlOutline

    val InkPrimary = Color(0xFFF3F4F8)
    val InkSecondary = Color(0xFFA6ADBE)
    val InkMuted = Color(0xFF8890A4)
    val InkInverse = Color(0xFF050608)

    val SignalSky = Color(0xFF8AB4F8)
    val SignalSkyDim = Color(0xFF192840)
    val SignalAmber = Color(0xFFF6C358)
    val SignalAmberDim = Color(0xFF2B2416)
    val SignalEmerald = Color(0xFF6DD58C)
    val SignalEmeraldDim = Color(0xFF0F261A)
    val SignalViolet = Color(0xFFC58AF9)
    val SignalVioletDim = Color(0xFF261B38)
    val SignalCrimson = Color(0xFFF28B82)
    val SignalCrimsonDim = Color(0xFF2A1617)
}

/**
 * Secondary Warm Daylight palette (DESIGN.md).
 */
object WarmDaylightPalette {
    val Canvas = Color(0xFFFCFBFA)
    val Well = Color(0xFFECEAE5)
    val Surface = Color(0xFFF4F2EE)
    val Raised = Color(0xFFEAE6DF)
    val Elevated = Color(0xFFDFDAD1)
    val UserBubble = Color(0xFFEAE6DF)
    val InlineCodeBg = Color(0xFFE5E2DA)
    val InlineCodeInk = Color(0xFF0B57D0)
    val Hairline = Color(0xFFD9D4CA)
    val ControlOutline = Color(0xFF757067)
    val HairlineStrong = ControlOutline

    val InkPrimary = Color(0xFF1C1B19)
    val InkSecondary = Color(0xFF524F4A)
    val InkMuted = Color(0xFF66625C)
    val InkInverse = Color(0xFFFCFBFA)

    val SignalSky = Color(0xFF0B57D0)
    val SignalSkyDim = Color(0xFFD3E3FD)
    val SignalAmber = Color(0xFF8A5A00)
    val SignalAmberDim = Color(0xFFFAE8C3)
    val SignalEmerald = Color(0xFF137333)
    val SignalEmeraldDim = Color(0xFFD6F0DC)
    val SignalViolet = Color(0xFF681DA8)
    val SignalVioletDim = Color(0xFFEDE0FA)
    val SignalCrimson = Color(0xFFB3261E)
    val SignalCrimsonDim = Color(0xFFF9DEDC)
}

@Immutable
data class AgyntColors(
    val chassisVoid: Color,
    val stratumWell: Color,
    val stratumBase: Color,
    val stratumRaised: Color,
    val stratumElevated: Color,
    val stratumUser: Color,
    val inlineCodeBg: Color,
    val inlineCodeInk: Color,
    val hairline: Color,
    val hairlineStrong: Color,
    val controlOutline: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkMuted: Color,
    val inkInverse: Color,
    val signalSky: Color,
    val signalSkyDim: Color,
    val signalAmber: Color,
    val signalAmberDim: Color,
    val signalEmerald: Color,
    val signalEmeraldDim: Color,
    val signalViolet: Color,
    val signalVioletDim: Color,
    val signalCrimson: Color,
    val signalCrimsonDim: Color,
    val isLight: Boolean,
)

val ObsidianAgyntColors = AgyntColors(
    chassisVoid = ObsidianPalette.ChassisVoid,
    stratumWell = ObsidianPalette.StratumWell,
    stratumBase = ObsidianPalette.StratumBase,
    stratumRaised = ObsidianPalette.StratumRaised,
    stratumElevated = ObsidianPalette.StratumElevated,
    stratumUser = ObsidianPalette.StratumUser,
    inlineCodeBg = ObsidianPalette.InlineCodeBg,
    inlineCodeInk = ObsidianPalette.InlineCodeInk,
    hairline = ObsidianPalette.Hairline,
    hairlineStrong = ObsidianPalette.HairlineStrong,
    controlOutline = ObsidianPalette.ControlOutline,
    inkPrimary = ObsidianPalette.InkPrimary,
    inkSecondary = ObsidianPalette.InkSecondary,
    inkMuted = ObsidianPalette.InkMuted,
    inkInverse = ObsidianPalette.InkInverse,
    signalSky = ObsidianPalette.SignalSky,
    signalSkyDim = ObsidianPalette.SignalSkyDim,
    signalAmber = ObsidianPalette.SignalAmber,
    signalAmberDim = ObsidianPalette.SignalAmberDim,
    signalEmerald = ObsidianPalette.SignalEmerald,
    signalEmeraldDim = ObsidianPalette.SignalEmeraldDim,
    signalViolet = ObsidianPalette.SignalViolet,
    signalVioletDim = ObsidianPalette.SignalVioletDim,
    signalCrimson = ObsidianPalette.SignalCrimson,
    signalCrimsonDim = ObsidianPalette.SignalCrimsonDim,
    isLight = false,
)

val WarmDaylightAgyntColors = AgyntColors(
    chassisVoid = WarmDaylightPalette.Canvas,
    stratumWell = WarmDaylightPalette.Well,
    stratumBase = WarmDaylightPalette.Surface,
    stratumRaised = WarmDaylightPalette.Raised,
    stratumElevated = WarmDaylightPalette.Elevated,
    stratumUser = WarmDaylightPalette.UserBubble,
    inlineCodeBg = WarmDaylightPalette.InlineCodeBg,
    inlineCodeInk = WarmDaylightPalette.InlineCodeInk,
    hairline = WarmDaylightPalette.Hairline,
    hairlineStrong = WarmDaylightPalette.HairlineStrong,
    controlOutline = WarmDaylightPalette.ControlOutline,
    inkPrimary = WarmDaylightPalette.InkPrimary,
    inkSecondary = WarmDaylightPalette.InkSecondary,
    inkMuted = WarmDaylightPalette.InkMuted,
    inkInverse = WarmDaylightPalette.InkInverse,
    signalSky = WarmDaylightPalette.SignalSky,
    signalSkyDim = WarmDaylightPalette.SignalSkyDim,
    signalAmber = WarmDaylightPalette.SignalAmber,
    signalAmberDim = WarmDaylightPalette.SignalAmberDim,
    signalEmerald = WarmDaylightPalette.SignalEmerald,
    signalEmeraldDim = WarmDaylightPalette.SignalEmeraldDim,
    signalViolet = WarmDaylightPalette.SignalViolet,
    signalVioletDim = WarmDaylightPalette.SignalVioletDim,
    signalCrimson = WarmDaylightPalette.SignalCrimson,
    signalCrimsonDim = WarmDaylightPalette.SignalCrimsonDim,
    isLight = true,
)

val ObsidianDarkColorScheme: ColorScheme = darkColorScheme(
    primary = ObsidianPalette.SignalSky,
    onPrimary = ObsidianPalette.InkInverse,
    primaryContainer = ObsidianPalette.SignalSkyDim,
    onPrimaryContainer = ObsidianPalette.SignalSky,
    secondary = ObsidianPalette.SignalAmber,
    onSecondary = ObsidianPalette.InkInverse,
    secondaryContainer = ObsidianPalette.SignalSkyDim,
    onSecondaryContainer = ObsidianPalette.SignalSky,
    tertiary = ObsidianPalette.SignalViolet,
    onTertiary = ObsidianPalette.InkInverse,
    tertiaryContainer = ObsidianPalette.SignalVioletDim,
    onTertiaryContainer = ObsidianPalette.SignalViolet,
    background = ObsidianPalette.ChassisVoid,
    onBackground = ObsidianPalette.InkPrimary,
    surface = ObsidianPalette.StratumBase,
    onSurface = ObsidianPalette.InkPrimary,
    surfaceVariant = ObsidianPalette.StratumRaised,
    onSurfaceVariant = ObsidianPalette.InkSecondary,
    surfaceContainerLowest = ObsidianPalette.ChassisVoid,
    surfaceContainerLow = ObsidianPalette.StratumBase,
    surfaceContainer = ObsidianPalette.StratumBase,
    surfaceContainerHigh = ObsidianPalette.StratumRaised,
    surfaceContainerHighest = ObsidianPalette.StratumElevated,
    outline = ObsidianPalette.ControlOutline,
    outlineVariant = ObsidianPalette.Hairline,
    error = ObsidianPalette.SignalCrimson,
    onError = ObsidianPalette.InkInverse,
    errorContainer = ObsidianPalette.SignalCrimsonDim,
    onErrorContainer = ObsidianPalette.SignalCrimson,
)

val WarmDaylightColorScheme: ColorScheme = lightColorScheme(
    primary = WarmDaylightPalette.SignalSky,
    onPrimary = WarmDaylightPalette.InkInverse,
    primaryContainer = WarmDaylightPalette.SignalSkyDim,
    onPrimaryContainer = WarmDaylightPalette.SignalSky,
    secondary = WarmDaylightPalette.SignalAmber,
    onSecondary = WarmDaylightPalette.InkInverse,
    secondaryContainer = WarmDaylightPalette.SignalSkyDim,
    onSecondaryContainer = WarmDaylightPalette.SignalSky,
    tertiary = WarmDaylightPalette.SignalViolet,
    onTertiary = WarmDaylightPalette.InkInverse,
    tertiaryContainer = WarmDaylightPalette.SignalVioletDim,
    onTertiaryContainer = WarmDaylightPalette.SignalViolet,
    background = WarmDaylightPalette.Canvas,
    onBackground = WarmDaylightPalette.InkPrimary,
    surface = WarmDaylightPalette.Surface,
    onSurface = WarmDaylightPalette.InkPrimary,
    surfaceVariant = WarmDaylightPalette.Raised,
    onSurfaceVariant = WarmDaylightPalette.InkSecondary,
    surfaceContainerLowest = WarmDaylightPalette.Canvas,
    surfaceContainerLow = WarmDaylightPalette.Surface,
    surfaceContainer = WarmDaylightPalette.Surface,
    surfaceContainerHigh = WarmDaylightPalette.Raised,
    surfaceContainerHighest = WarmDaylightPalette.Elevated,
    outline = WarmDaylightPalette.ControlOutline,
    outlineVariant = WarmDaylightPalette.Hairline,
    error = WarmDaylightPalette.SignalCrimson,
    onError = WarmDaylightPalette.InkInverse,
    errorContainer = WarmDaylightPalette.SignalCrimsonDim,
    onErrorContainer = WarmDaylightPalette.SignalCrimson,
)

val LocalAgyntColors = staticCompositionLocalOf { ObsidianAgyntColors }

fun isSystemInDarkMode(context: Context): Boolean =
    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

fun applyAmoledDark(colors: AgyntColors): AgyntColors {
    if (colors.isLight) return colors
    return colors.copy(
        chassisVoid = AmoledPalette.PureBlack,
        stratumWell = AmoledPalette.PureBlack,
        stratumBase = AmoledPalette.PureBlack,
    )
}

fun applyAmoledDark(scheme: ColorScheme, isLight: Boolean): ColorScheme {
    if (isLight) return scheme
    return scheme.copy(
        background = AmoledPalette.PureBlack,
        surface = AmoledPalette.PureBlack,
        surfaceContainerLowest = AmoledPalette.PureBlack,
        surfaceContainerLow = AmoledPalette.SurfaceLow,
        surfaceContainer = AmoledPalette.SurfaceContainer,
    )
}

private fun ensureContrast(
    candidate: Color,
    backgrounds: List<Color>,
    minRatio: Double,
    fallback: Color,
): Color = if (backgrounds.all { wcagContrastRatio(candidate, it) >= minRatio }) candidate else fallback

fun agyntColorsFromDynamicScheme(
    scheme: ColorScheme,
    isLight: Boolean,
    amoledDark: Boolean = false,
): AgyntColors {
    val fallback = if (isLight) WarmDaylightAgyntColors else ObsidianAgyntColors
    val chassisVoid = if (!isLight && amoledDark) AmoledPalette.PureBlack else scheme.background
    val stratumWell = if (!isLight && amoledDark) AmoledPalette.PureBlack else scheme.surfaceContainerLowest
    val stratumBase = if (!isLight && amoledDark) AmoledPalette.PureBlack else scheme.surfaceContainerLow
    val stratumRaised = scheme.surfaceContainer
    val stratumElevated = scheme.surfaceContainerHighest
    val stratumUser = scheme.surfaceContainerHigh
    val inlineCodeBg = scheme.surfaceContainerHigh

    val textSurfaces = listOf(chassisVoid, stratumWell, stratumBase, stratumRaised, stratumUser)
    val outlineSurfaces = listOf(chassisVoid, stratumWell, stratumBase, stratumRaised, stratumElevated)

    val inkPrimary = ensureContrast(
        candidate = scheme.onSurface,
        backgrounds = textSurfaces,
        minRatio = 4.5,
        fallback = fallback.inkPrimary,
    )
    val inkSecondary = ensureContrast(
        candidate = scheme.onSurfaceVariant,
        backgrounds = listOf(chassisVoid, stratumBase),
        minRatio = 4.5,
        fallback = fallback.inkSecondary,
    )
    val inkMuted = ensureContrast(
        candidate = scheme.onSurfaceVariant,
        backgrounds = listOf(chassisVoid, stratumBase),
        minRatio = 3.0,
        fallback = fallback.inkMuted,
    )
    val signalSky = ensureContrast(
        candidate = scheme.primary,
        backgrounds = listOf(chassisVoid, stratumBase),
        minRatio = 4.5,
        fallback = fallback.signalSky,
    )
    val signalSkyDim = if (wcagContrastRatio(signalSky, scheme.primaryContainer) >= 4.5) {
        scheme.primaryContainer
    } else if (wcagContrastRatio(signalSky, scheme.surfaceContainerHigh) >= 4.5) {
        scheme.surfaceContainerHigh
    } else {
        fallback.signalSkyDim
    }
    val inkInverse = ensureContrast(
        candidate = scheme.onPrimary,
        backgrounds = listOf(signalSky),
        minRatio = 4.5,
        fallback = fallback.inkInverse,
    )
    val inlineCodeInk = ensureContrast(
        candidate = scheme.primary,
        backgrounds = listOf(inlineCodeBg),
        minRatio = 4.5,
        fallback = fallback.inlineCodeInk,
    )
    val controlOutline = ensureContrast(
        candidate = scheme.outline,
        backgrounds = outlineSurfaces,
        minRatio = 3.0,
        fallback = fallback.controlOutline,
    )

    return AgyntColors(
        chassisVoid = chassisVoid,
        stratumWell = stratumWell,
        stratumBase = stratumBase,
        stratumRaised = stratumRaised,
        stratumElevated = stratumElevated,
        stratumUser = stratumUser,
        inlineCodeBg = inlineCodeBg,
        inlineCodeInk = inlineCodeInk,
        hairline = scheme.outlineVariant,
        hairlineStrong = controlOutline,
        controlOutline = controlOutline,
        inkPrimary = inkPrimary,
        inkSecondary = inkSecondary,
        inkMuted = inkMuted,
        inkInverse = inkInverse,
        signalSky = signalSky,
        signalSkyDim = signalSkyDim,
        // Preserve semantic signal hues for status, warnings, errors, and syntax accents.
        signalAmber = fallback.signalAmber,
        signalAmberDim = fallback.signalAmberDim,
        signalEmerald = fallback.signalEmerald,
        signalEmeraldDim = fallback.signalEmeraldDim,
        signalViolet = fallback.signalViolet,
        signalVioletDim = fallback.signalVioletDim,
        signalCrimson = fallback.signalCrimson,
        signalCrimsonDim = fallback.signalCrimsonDim,
        isLight = isLight,
    )
}

fun resolveAgyntThemePalette(
    context: Context?,
    isLight: Boolean,
    amoledDark: Boolean,
    dynamicColor: Boolean,
): Pair<AgyntColors, ColorScheme> {
    val useDynamic = dynamicColor && context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    if (useDynamic) {
        val dynamicScheme = if (isLight) {
            dynamicLightColorScheme(context)
        } else {
            dynamicDarkColorScheme(context)
        }
        val effectiveScheme = if (!isLight && amoledDark) {
            applyAmoledDark(dynamicScheme, isLight = false)
        } else {
            dynamicScheme
        }
        val agyntColors = agyntColorsFromDynamicScheme(
            scheme = effectiveScheme,
            isLight = isLight,
            amoledDark = amoledDark,
        )
        return agyntColors to effectiveScheme
    }

    val basePreset = if (isLight) AgyntThemePreset.WARM_DAYLIGHT else AgyntThemePreset.OBSIDIAN
    val baseColors = basePreset.colors()
    val baseScheme = basePreset.materialColorScheme()
    val colors = if (!isLight && amoledDark) applyAmoledDark(baseColors) else baseColors
    val scheme = if (!isLight && amoledDark) applyAmoledDark(baseScheme, isLight = false) else baseScheme
    return colors to scheme
}

fun resolveAgyntColors(
    context: Context,
    themeMode: AgyntThemeMode,
    amoledDark: Boolean,
    dynamicColor: Boolean,
): AgyntColors {
    val isLight = themeMode.resolveIsLight(isSystemInDarkMode(context))
    return resolveAgyntThemePalette(
        context = context,
        isLight = isLight,
        amoledDark = amoledDark,
        dynamicColor = dynamicColor,
    ).first
}

private fun srgbChannelToLinear(channel: Float): Double {
    val c = channel.toDouble()
    return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
}

internal fun relativeLuminance(color: Color): Double =
    0.2126 * srgbChannelToLinear(color.red) +
        0.7152 * srgbChannelToLinear(color.green) +
        0.0722 * srgbChannelToLinear(color.blue)

internal fun wcagContrastRatio(foreground: Color, background: Color): Double {
    val l1 = relativeLuminance(foreground)
    val l2 = relativeLuminance(background)
    val lighter = maxOf(l1, l2)
    val darker = minOf(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
}
