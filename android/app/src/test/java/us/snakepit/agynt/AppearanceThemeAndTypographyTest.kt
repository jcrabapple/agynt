package us.snakepit.agynt

import android.app.Application
import android.content.Context
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.backup.PortablePreferences
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.theme.AgyntFontScale
import us.snakepit.agynt.theme.AgyntScaledTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemeMode
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.theme.AmoledPalette
import us.snakepit.agynt.theme.ObsidianAgyntColors
import us.snakepit.agynt.theme.WarmDaylightAgyntColors
import us.snakepit.agynt.theme.agyntColorsFromDynamicScheme
import us.snakepit.agynt.theme.applyAmoledDark
import us.snakepit.agynt.theme.wcagContrastRatio
import us.snakepit.agynt.ui.MindScreen
import us.snakepit.agynt.ui.MindSection
import us.snakepit.agynt.ui.MindSettingsActions
import us.snakepit.agynt.ui.MindSettingsUiState

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AppearanceThemeAndTypographyTest {

    @Test
    fun themeModeResolvesSystemDarkAndLightCorrectly() {
        assertFalse(AgyntThemeMode.SYSTEM.resolveIsLight(systemInDarkTheme = true))
        assertTrue(AgyntThemeMode.SYSTEM.resolveIsLight(systemInDarkTheme = false))
        assertFalse(AgyntThemeMode.DARK.resolveIsLight(systemInDarkTheme = false))
        assertFalse(AgyntThemeMode.DARK.resolveIsLight(systemInDarkTheme = true))
        assertTrue(AgyntThemeMode.LIGHT.resolveIsLight(systemInDarkTheme = true))
        assertTrue(AgyntThemeMode.LIGHT.resolveIsLight(systemInDarkTheme = false))
    }

    @Test
    fun legacyThemeKeyMigratesObsidianAndWarmDaylightToDarkAndLight() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val spObsidian = context.getSharedPreferences("test_migrate_obsidian", Context.MODE_PRIVATE)
        spObsidian.edit().clear().putString("theme_preset", "obsidian").commit()
        val prefsObsidian = AgyntPreferences(spObsidian)
        assertEquals(AgyntThemeMode.DARK, prefsObsidian.themeMode.value)
        assertEquals(AgyntThemePreset.OBSIDIAN, prefsObsidian.themePreset.value)

        val spLight = context.getSharedPreferences("test_migrate_light", Context.MODE_PRIVATE)
        spLight.edit().clear().putString("theme_preset", "warm-daylight").commit()
        val prefsLight = AgyntPreferences(spLight)
        assertEquals(AgyntThemeMode.LIGHT, prefsLight.themeMode.value)
        assertEquals(AgyntThemePreset.WARM_DAYLIGHT, prefsLight.themePreset.value)

        val spFresh = context.getSharedPreferences("test_migrate_fresh", Context.MODE_PRIVATE)
        spFresh.edit().clear().commit()
        val prefsFresh = AgyntPreferences(spFresh)
        assertEquals(AgyntThemeMode.SYSTEM, prefsFresh.themeMode.value)
    }

    @Test
    fun amoledDarkOverridesDarkBaseAndChassisToPureBlackAndLeavesLightUnaffected() {
        val amoled = applyAmoledDark(ObsidianAgyntColors)
        assertEquals(AmoledPalette.PureBlack, amoled.chassisVoid)
        assertEquals(AmoledPalette.PureBlack, amoled.stratumWell)
        assertEquals(AmoledPalette.PureBlack, amoled.stratumBase)
        assertNotEquals(AmoledPalette.PureBlack, amoled.stratumRaised)
        assertNotEquals(AmoledPalette.PureBlack, amoled.stratumElevated)
        assertNotEquals(AmoledPalette.PureBlack, amoled.hairline)
        assertTrue(wcagContrastRatio(amoled.inkPrimary, amoled.chassisVoid) >= 4.5)
        assertTrue(wcagContrastRatio(amoled.controlOutline, amoled.chassisVoid) >= 3.0)

        val lightUnchanged = applyAmoledDark(WarmDaylightAgyntColors)
        assertEquals(WarmDaylightAgyntColors, lightUnchanged)
    }

    @Test
    fun dynamicColorMappingPreservesSemanticSignalsAndWcagAaContrast() {
        val sampleDark = darkColorScheme(
            primary = Color(0xFFA8C7FA),
            onPrimary = Color(0xFF062E6F),
            primaryContainer = Color(0xFF0842A0),
            background = Color(0xFF121318),
            surfaceContainerLowest = Color(0xFF0D0E13),
            surfaceContainerLow = Color(0xFF1A1B20),
            surfaceContainer = Color(0xFF1E1F25),
            surfaceContainerHigh = Color(0xFF282A2F),
            surfaceContainerHighest = Color(0xFF33353A),
            onSurface = Color(0xFFE3E2E9),
            onSurfaceVariant = Color(0xFFC4C6D0),
            outline = Color(0xFF8E9099),
            outlineVariant = Color(0xFF44474F),
        )
        val mappedDark = agyntColorsFromDynamicScheme(sampleDark, isLight = false, amoledDark = false)
        assertEquals(Color(0xFFA8C7FA), mappedDark.signalSky)
        assertEquals(ObsidianAgyntColors.signalAmber, mappedDark.signalAmber)
        assertEquals(ObsidianAgyntColors.signalEmerald, mappedDark.signalEmerald)
        assertEquals(ObsidianAgyntColors.signalViolet, mappedDark.signalViolet)
        assertEquals(ObsidianAgyntColors.signalCrimson, mappedDark.signalCrimson)
        assertTrue(wcagContrastRatio(mappedDark.inkPrimary, mappedDark.stratumBase) >= 4.5)
        assertTrue(wcagContrastRatio(mappedDark.controlOutline, mappedDark.stratumBase) >= 3.0)

        val mappedDarkAmoled = agyntColorsFromDynamicScheme(sampleDark, isLight = false, amoledDark = true)
        assertEquals(AmoledPalette.PureBlack, mappedDarkAmoled.chassisVoid)
        assertEquals(AmoledPalette.PureBlack, mappedDarkAmoled.stratumBase)
        assertNotEquals(AmoledPalette.PureBlack, mappedDarkAmoled.stratumRaised)

        val sampleLight = lightColorScheme(
            primary = Color(0xFF1D5FA7),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFD6E3FF),
            background = Color(0xFFF9F9FF),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF3F3FA),
            surfaceContainer = Color(0xFFEDEDF4),
            surfaceContainerHigh = Color(0xFFE7E8EE),
            surfaceContainerHighest = Color(0xFFE2E2E9),
            onSurface = Color(0xFF1A1B20),
            onSurfaceVariant = Color(0xFF44474F),
            outline = Color(0xFF74777F),
            outlineVariant = Color(0xFFC4C6D0),
        )
        val mappedLight = agyntColorsFromDynamicScheme(sampleLight, isLight = true, amoledDark = true)
        assertNotEquals(AmoledPalette.PureBlack, mappedLight.chassisVoid)
        assertEquals(WarmDaylightAgyntColors.signalAmber, mappedLight.signalAmber)
        assertEquals(WarmDaylightAgyntColors.signalEmerald, mappedLight.signalEmerald)
        assertTrue(wcagContrastRatio(mappedLight.inkPrimary, mappedLight.stratumBase) >= 4.5)
        assertTrue(wcagContrastRatio(mappedLight.controlOutline, mappedLight.stratumBase) >= 3.0)
    }

    @Test
    fun fontScalesSnapIndependentlyAndScaleProseSeparatelyFromCode() {
        assertEquals(0.85f, AgyntFontScale.snapChatScale(0.50f), 0.001f)
        assertEquals(1.50f, AgyntFontScale.snapChatScale(2.00f), 0.001f)
        assertEquals(1.15f, AgyntFontScale.snapChatScale(1.14f), 0.001f)

        assertEquals(0.80f, AgyntFontScale.snapCodeScale(0.50f), 0.001f)
        assertEquals(1.40f, AgyntFontScale.snapCodeScale(2.00f), 0.001f)
        assertEquals(0.95f, AgyntFontScale.snapCodeScale(0.96f), 0.001f)

        val styles = AgyntScaledTextStyles.fromScales(chatFontScale = 1.15f, codeFontScale = 0.95f)
        assertEquals((16f * 1.15f).sp, styles.bodyProse.fontSize)
        assertEquals((12.5f * 0.95f).sp, styles.monoCode.fontSize)
        assertEquals((22f * 1.15f).sp, styles.headingForLevel(1).fontSize)

        val proseOnlyScaled = AgyntScaledTextStyles.fromScales(chatFontScale = 1.30f, codeFontScale = 1.0f)
        assertEquals((16f * 1.30f).sp, proseOnlyScaled.bodyProse.fontSize)
        assertEquals(12.5f.sp, proseOnlyScaled.monoCode.fontSize)

        val codeOnlyScaled = AgyntScaledTextStyles.fromScales(chatFontScale = 1.0f, codeFontScale = 1.25f)
        assertEquals(16f.sp, codeOnlyScaled.bodyProse.fontSize)
        assertEquals((12.5f * 1.25f).sp, codeOnlyScaled.monoCode.fontSize)
    }

    @Test
    fun appearancePreferencesPersistAndRoundTripThroughBackupModels() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sp = context.getSharedPreferences("test_appearance_roundtrip", Context.MODE_PRIVATE)
        sp.edit().clear().commit()

        val prefs = AgyntPreferences(sp)
        prefs.setThemeMode(AgyntThemeMode.SYSTEM)
        prefs.setAmoledDarkEnabled(true)
        prefs.setDynamicColorEnabled(true)
        prefs.setChatFontScale(1.15f)
        prefs.setCodeFontScale(0.95f)

        // Verify persistence across fresh AgyntPreferences instance
        val reloaded = AgyntPreferences(sp)
        assertEquals(AgyntThemeMode.SYSTEM, reloaded.themeMode.value)
        assertTrue(reloaded.amoledDarkEnabled.value)
        assertTrue(reloaded.dynamicColorEnabled.value)
        assertEquals(1.15f, reloaded.chatFontScale.value, 0.001f)
        assertEquals(0.95f, reloaded.codeFontScale.value, 0.001f)

        // Verify backup JSON round-trip
        val exported = reloaded.exportPortablePreferences()
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val encoded = json.encodeToString(PortablePreferences.serializer(), exported)
        val decoded = json.decodeFromString(PortablePreferences.serializer(), encoded)

        val targetSp = context.getSharedPreferences("test_appearance_restore", Context.MODE_PRIVATE)
        targetSp.edit().clear().commit()
        val restored = AgyntPreferences(targetSp)
        restored.applyPortablePreferences(decoded)

        assertEquals(AgyntThemeMode.SYSTEM, restored.themeMode.value)
        assertTrue(restored.amoledDarkEnabled.value)
        assertTrue(restored.dynamicColorEnabled.value)
        assertEquals(1.15f, restored.chatFontScale.value, 0.001f)
        assertEquals(0.95f, restored.codeFontScale.value, 0.001f)

        // Verify reset to defaults
        restored.resetAppearanceDefaults()
        assertEquals(AgyntThemeMode.SYSTEM, restored.themeMode.value)
        assertFalse(restored.amoledDarkEnabled.value)
        assertFalse(restored.dynamicColorEnabled.value)
        assertEquals(1.0f, restored.chatFontScale.value, 0.001f)
        assertEquals(1.0f, restored.codeFontScale.value, 0.001f)
    }

    @Test
    fun appearanceSettingsCardRendersAllControlsAndHidesDynamicColorWhenUnsupported() {
        val textsSupported = collectMindSettingsTexts(
            MindSettingsUiState(
                themeMode = AgyntThemeMode.SYSTEM,
                amoledDarkEnabled = true,
                dynamicColorEnabled = false,
                isDynamicColorSupported = true,
                chatFontScale = 1.15f,
                codeFontScale = 0.95f,
            ),
        )
        assertTrue(textsSupported.any { it.contains("Theme mode") })
        assertTrue(textsSupported.any { it == "System" })
        assertTrue(textsSupported.any { it == "Dark" })
        assertTrue(textsSupported.any { it == "Light" })
        assertTrue(textsSupported.any { it.contains("Pure black AMOLED") })
        assertTrue(textsSupported.any { it.contains("Dynamic color") })
        assertTrue(textsSupported.any { it.contains("Here is your updated retry helper:") })
        assertTrue(textsSupported.any { it.contains("val delayMs = 250L * attempt") })
        assertTrue(textsSupported.any { it.contains("Chat text size") })
        assertTrue(textsSupported.any { it == "115%" })
        assertTrue(textsSupported.any { it.contains("Code text size") })
        assertTrue(textsSupported.any { it == "95%" })
        assertTrue(textsSupported.any { it == "Reset defaults" })

        val textsUnsupported = collectMindSettingsTexts(
            MindSettingsUiState(
                themeMode = AgyntThemeMode.DARK,
                isDynamicColorSupported = false,
            ),
        )
        assertFalse(textsUnsupported.any { it.contains("Dynamic color") })
    }

    private fun collectMindSettingsTexts(state: MindSettingsUiState): List<String> {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        try {
            activity.setContent {
                AgyntTheme(
                    themeMode = state.themeMode,
                    amoledDark = state.amoledDarkEnabled,
                    dynamicColor = state.dynamicColorEnabled,
                    chatFontScale = state.chatFontScale,
                    codeFontScale = state.codeFontScale,
                ) {
                    MindScreen(
                        selectedSection = MindSection.SETTINGS,
                        onSelectSection = {},
                        settingsState = state,
                        settingsActions = MindSettingsActions(),
                    )
                }
            }
            ShadowLooper.idleMainLooper()
            val roots = mutableListOf<RootForTest>()
            collectComposeRoots(activity.window.decorView, roots)
            val texts = mutableListOf<String>()
            roots.forEach { root ->
                root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).forEach { node ->
                    extractNodeTexts(node, texts)
                }
            }
            return texts
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    private fun collectComposeRoots(view: android.view.View, out: MutableList<RootForTest>) {
        if (view is RootForTest) out += view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectComposeRoots(view.getChildAt(i), out)
            }
        }
    }

    private fun extractNodeTexts(node: SemanticsNode, out: MutableList<String>) {
        val config = node.config
        if (config.contains(SemanticsProperties.Text)) {
            config[SemanticsProperties.Text].forEach { out += it.text }
        }
        if (config.contains(SemanticsProperties.ContentDescription)) {
            out += config[SemanticsProperties.ContentDescription]
        }
    }
}
