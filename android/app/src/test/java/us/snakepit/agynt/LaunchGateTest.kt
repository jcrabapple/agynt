package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.ui.LaunchGate
import us.snakepit.agynt.ui.LaunchScreen

class LaunchGateTest {

    private fun readyState(version: String = "1.8.0") = BootstrapState.Ready(
        agyVersion = version,
        storage = null,
        bootstrapElapsedMs = 123L,
    )

    @Test
    fun returningUserColdLaunchStaysOnSplashUntilReadyThenEntersShell() {
        val states = listOf(
            BootstrapState.NotStarted,
            BootstrapState.Checking,
            BootstrapState.SeedingWorkspace,
        )
        for (state in states) {
            val screen = LaunchGate.resolveScreen(
                bootstrapState = state,
                hasCompletedPersonalization = true,
                returningUserCheckComplete = false,
                hasExitedInitialSplash = false,
            )
            assertEquals("Expected SPLASH for $state", LaunchScreen.SPLASH, screen)
            assertTrue(LaunchGate.shouldKeepSystemSplashOnScreen(screen, splashTimedOut = false))
        }

        val finalScreen = LaunchGate.resolveScreen(
            bootstrapState = readyState(),
            hasCompletedPersonalization = true,
            returningUserCheckComplete = false,
            hasExitedInitialSplash = false,
        )
        assertEquals(LaunchScreen.SHELL, finalScreen)
        assertFalse(LaunchGate.shouldKeepSystemSplashOnScreen(finalScreen, splashTimedOut = false))
    }

    @Test
    fun freshAndPartialInstallLeaveSplashForOnboardingAndNeverBounceBack() {
        for (isPartial in listOf(false, true)) {
            val consent = LaunchGate.resolveScreen(
                bootstrapState = BootstrapState.AwaitingConsent(isPartialInstall = isPartial),
                hasCompletedPersonalization = false,
                returningUserCheckComplete = false,
                hasExitedInitialSplash = false,
            )
            assertEquals(LaunchScreen.ONBOARDING, consent)
            assertFalse(LaunchGate.shouldKeepSystemSplashOnScreen(consent, splashTimedOut = false))
        }

        val inProgressStates = listOf(
            BootstrapState.Checking,
            BootstrapState.DownloadingRootfs(0.4f, "Debian Bookworm"),
            BootstrapState.ExtractingRootfs(0.5f),
            BootstrapState.InstallingAgy("Installing..."),
            BootstrapState.SeedingWorkspace,
        )
        for (state in inProgressStates) {
            val screen = LaunchGate.resolveScreen(
                bootstrapState = state,
                hasCompletedPersonalization = false,
                returningUserCheckComplete = false,
                hasExitedInitialSplash = true,
            )
            assertEquals("Expected ONBOARDING for $state after exiting splash", LaunchScreen.ONBOARDING, screen)
        }
    }

    @Test
    fun signedOutReturningUserAndStartupErrorTransitionToOnboarding() {
        val awaitingSignIn = LaunchGate.resolveScreen(
            bootstrapState = BootstrapState.AwaitingSignIn,
            hasCompletedPersonalization = true,
            returningUserCheckComplete = true,
            hasExitedInitialSplash = false,
        )
        assertEquals(LaunchScreen.ONBOARDING, awaitingSignIn)

        val failed = LaunchGate.resolveScreen(
            bootstrapState = BootstrapState.Failed(
                step = "auth_status",
                message = "Probe failed",
                redactedLog = "",
            ),
            hasCompletedPersonalization = true,
            returningUserCheckComplete = true,
            hasExitedInitialSplash = false,
        )
        assertEquals(LaunchScreen.ONBOARDING, failed)
    }

    @Test
    fun upgradedReturningUserWaitsOnSplashUntilPersonalizationCheckCompletes() {
        val whileChecking = LaunchGate.resolveScreen(
            bootstrapState = readyState(),
            hasCompletedPersonalization = false,
            returningUserCheckComplete = false,
            hasExitedInitialSplash = false,
        )
        assertEquals(LaunchScreen.SPLASH, whileChecking)

        val afterAutoComplete = LaunchGate.resolveScreen(
            bootstrapState = readyState(),
            hasCompletedPersonalization = true,
            returningUserCheckComplete = true,
            hasExitedInitialSplash = false,
        )
        assertEquals(LaunchScreen.SHELL, afterAutoComplete)
    }

    @Test
    fun brandNewUserAfterSignInTransitionsToPersonalizationOnboarding() {
        val screen = LaunchGate.resolveScreen(
            bootstrapState = readyState(),
            hasCompletedPersonalization = false,
            returningUserCheckComplete = true,
            hasExitedInitialSplash = false,
        )
        assertEquals(LaunchScreen.ONBOARDING, screen)
    }

    @Test
    fun safetyTimeoutReleasesSystemSplashOnlyWhileOnSplash() {
        assertTrue(LaunchGate.shouldKeepSystemSplashOnScreen(LaunchScreen.SPLASH, splashTimedOut = false))
        assertFalse(LaunchGate.shouldKeepSystemSplashOnScreen(LaunchScreen.SPLASH, splashTimedOut = true))
        assertFalse(LaunchGate.shouldKeepSystemSplashOnScreen(LaunchScreen.ONBOARDING, splashTimedOut = false))
        assertFalse(LaunchGate.shouldKeepSystemSplashOnScreen(LaunchScreen.SHELL, splashTimedOut = false))
    }

    @Test
    fun unhydratedPreferencesHoldSplashUntilLoadedThenTransitionDirectlyToShell() {
        val beforeHydrateReady = LaunchGate.resolveScreen(
            bootstrapState = readyState(),
            hasCompletedPersonalization = false,
            returningUserCheckComplete = true,
            hasExitedInitialSplash = false,
            preferencesLoaded = false,
        )
        assertEquals(LaunchScreen.SPLASH, beforeHydrateReady)
        assertTrue(LaunchGate.shouldKeepSystemSplashOnScreen(beforeHydrateReady, splashTimedOut = false))

        val beforeHydrateConsent = LaunchGate.resolveScreen(
            bootstrapState = BootstrapState.AwaitingConsent(isPartialInstall = false),
            hasCompletedPersonalization = false,
            returningUserCheckComplete = false,
            hasExitedInitialSplash = false,
            preferencesLoaded = false,
        )
        assertEquals(LaunchScreen.SPLASH, beforeHydrateConsent)
        assertTrue(LaunchGate.shouldKeepSystemSplashOnScreen(beforeHydrateConsent, splashTimedOut = false))

        val afterHydrateReturning = LaunchGate.resolveScreen(
            bootstrapState = readyState(),
            hasCompletedPersonalization = true,
            returningUserCheckComplete = true,
            hasExitedInitialSplash = false,
            preferencesLoaded = true,
        )
        assertEquals(LaunchScreen.SHELL, afterHydrateReturning)
        assertFalse(LaunchGate.shouldKeepSystemSplashOnScreen(afterHydrateReturning, splashTimedOut = false))
    }
}
