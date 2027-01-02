package us.snakepit.agynt.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import kotlin.math.pow

enum class AgyntThemePreset(
    val storageValue: String,
    val label: String,
    val isLight: Boolean,
) {
    OBSIDIAN("obsidian", "Obsidian", false),
    WARM_DAYLIGHT("warm-daylight", "Warm Daylight", true),
    ;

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
    val InkMuted = Color(0xFF605C56)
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

private val ScrimBlack = Color(0xFF000000)

private object FixedAccentTokens {
    val PrimaryFixed = WarmDaylightPalette.SignalSkyDim
    val PrimaryFixedDim = ObsidianPalette.SignalSky
    val OnPrimaryFixed = Color(0xFF041E49)
    val OnPrimaryFixedVariant = Color(0xFF073A8C)

    val SecondaryFixed = WarmDaylightPalette.SignalAmberDim
    val SecondaryFixedDim = ObsidianPalette.SignalAmber
    val OnSecondaryFixed = ObsidianPalette.SignalAmberDim
    val OnSecondaryFixedVariant = Color(0xFF5E3D00)

    val TertiaryFixed = WarmDaylightPalette.SignalVioletDim
    val TertiaryFixedDim = ObsidianPalette.SignalViolet
    val OnTertiaryFixed = ObsidianPalette.SignalVioletDim
    val OnTertiaryFixedVariant = Color(0xFF4F1582)
}

val ObsidianDarkColorScheme: ColorScheme = darkColorScheme(
    primary = ObsidianPalette.SignalSky,
    onPrimary = ObsidianPalette.InkInverse,
    primaryContainer = ObsidianPalette.SignalSkyDim,
    onPrimaryContainer = ObsidianPalette.SignalSky,
    inversePrimary = WarmDaylightPalette.SignalSky,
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
    inverseSurface = WarmDaylightPalette.Surface,
    inverseOnSurface = ObsidianPalette.StratumBase,
    surfaceDim = ObsidianPalette.ChassisVoid,
    surfaceBright = ObsidianPalette.StratumElevated,
    surfaceContainerLowest = ObsidianPalette.ChassisVoid,
    surfaceContainerLow = ObsidianPalette.StratumWell,
    surfaceContainer = ObsidianPalette.StratumBase,
    surfaceContainerHigh = ObsidianPalette.StratumRaised,
    surfaceContainerHighest = ObsidianPalette.StratumElevated,
    outline = ObsidianPalette.ControlOutline,
    outlineVariant = ObsidianPalette.Hairline,
    scrim = ScrimBlack,
    error = ObsidianPalette.SignalCrimson,
    onError = ObsidianPalette.InkInverse,
    errorContainer = ObsidianPalette.SignalCrimsonDim,
    onErrorContainer = ObsidianPalette.SignalCrimson,
    primaryFixed = FixedAccentTokens.PrimaryFixed,
    primaryFixedDim = FixedAccentTokens.PrimaryFixedDim,
    onPrimaryFixed = FixedAccentTokens.OnPrimaryFixed,
    onPrimaryFixedVariant = FixedAccentTokens.OnPrimaryFixedVariant,
    secondaryFixed = FixedAccentTokens.SecondaryFixed,
    secondaryFixedDim = FixedAccentTokens.SecondaryFixedDim,
    onSecondaryFixed = FixedAccentTokens.OnSecondaryFixed,
    onSecondaryFixedVariant = FixedAccentTokens.OnSecondaryFixedVariant,
    tertiaryFixed = FixedAccentTokens.TertiaryFixed,
    tertiaryFixedDim = FixedAccentTokens.TertiaryFixedDim,
    onTertiaryFixed = FixedAccentTokens.OnTertiaryFixed,
    onTertiaryFixedVariant = FixedAccentTokens.OnTertiaryFixedVariant,
)

val WarmDaylightColorScheme: ColorScheme = lightColorScheme(
    primary = WarmDaylightPalette.SignalSky,
    onPrimary = WarmDaylightPalette.InkInverse,
    primaryContainer = WarmDaylightPalette.SignalSkyDim,
    onPrimaryContainer = WarmDaylightPalette.SignalSky,
    inversePrimary = ObsidianPalette.SignalSky,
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
    inverseSurface = ObsidianPalette.StratumRaised,
    inverseOnSurface = WarmDaylightPalette.Canvas,
    surfaceDim = WarmDaylightPalette.Elevated,
    surfaceBright = WarmDaylightPalette.Canvas,
    surfaceContainerLowest = WarmDaylightPalette.Canvas,
    surfaceContainerLow = WarmDaylightPalette.Well,
    surfaceContainer = WarmDaylightPalette.Surface,
    surfaceContainerHigh = WarmDaylightPalette.Raised,
    surfaceContainerHighest = WarmDaylightPalette.Elevated,
    outline = WarmDaylightPalette.ControlOutline,
    outlineVariant = WarmDaylightPalette.Hairline,
    scrim = ScrimBlack,
    error = WarmDaylightPalette.SignalCrimson,
    onError = WarmDaylightPalette.InkInverse,
    errorContainer = WarmDaylightPalette.SignalCrimsonDim,
    onErrorContainer = WarmDaylightPalette.SignalCrimson,
    primaryFixed = FixedAccentTokens.PrimaryFixed,
    primaryFixedDim = FixedAccentTokens.PrimaryFixedDim,
    onPrimaryFixed = FixedAccentTokens.OnPrimaryFixed,
    onPrimaryFixedVariant = FixedAccentTokens.OnPrimaryFixedVariant,
    secondaryFixed = FixedAccentTokens.SecondaryFixed,
    secondaryFixedDim = FixedAccentTokens.SecondaryFixedDim,
    onSecondaryFixed = FixedAccentTokens.OnSecondaryFixed,
    onSecondaryFixedVariant = FixedAccentTokens.OnSecondaryFixedVariant,
    tertiaryFixed = FixedAccentTokens.TertiaryFixed,
    tertiaryFixedDim = FixedAccentTokens.TertiaryFixedDim,
    onTertiaryFixed = FixedAccentTokens.OnTertiaryFixed,
    onTertiaryFixedVariant = FixedAccentTokens.OnTertiaryFixedVariant,
)

val LocalAgyntColors = staticCompositionLocalOf { ObsidianAgyntColors }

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
