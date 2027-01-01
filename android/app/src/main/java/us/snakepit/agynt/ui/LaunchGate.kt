package us.snakepit.agynt.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.R
import us.snakepit.agynt.runtime.BootstrapState

enum class LaunchScreen {
    SPLASH,
    ONBOARDING,
    SHELL,
}

/**
 * Pure JVM startup routing logic that keeps the splash screen visible while
 * launch verification runs for returning users, preventing the onboarding
 * screen from flashing before transitioning to the main shell.
 */
object LaunchGate {
    const val SPLASH_KEEP_ON_SCREEN_TIMEOUT_MS = 6_000L

    fun resolveScreen(
        bootstrapState: BootstrapState,
        hasCompletedPersonalization: Boolean,
        returningUserCheckComplete: Boolean,
        hasExitedInitialSplash: Boolean,
        preferencesLoaded: Boolean = true,
    ): LaunchScreen {
        if (!preferencesLoaded && !hasExitedInitialSplash) {
            return LaunchScreen.SPLASH
        }
        return when (bootstrapState) {
            is BootstrapState.Ready -> when {
                hasCompletedPersonalization -> LaunchScreen.SHELL
                !returningUserCheckComplete && !hasExitedInitialSplash -> LaunchScreen.SPLASH
                else -> LaunchScreen.ONBOARDING
            }
            is BootstrapState.NotStarted,
            is BootstrapState.Checking,
            is BootstrapState.SeedingWorkspace,
            -> if (hasExitedInitialSplash) LaunchScreen.ONBOARDING else LaunchScreen.SPLASH
            is BootstrapState.AwaitingConsent,
            is BootstrapState.DownloadingRootfs,
            is BootstrapState.ExtractingRootfs,
            is BootstrapState.InstallingAgy,
            is BootstrapState.AwaitingSignIn,
            is BootstrapState.Failed,
            -> LaunchScreen.ONBOARDING
        }
    }

    fun shouldKeepSystemSplashOnScreen(
        launchScreen: LaunchScreen,
        splashTimedOut: Boolean,
    ): Boolean = launchScreen == LaunchScreen.SPLASH && !splashTimedOut
}

/**
 * Matches Theme.Agynt's windowSplashScreenBackground and icon pixel-for-pixel
 * so the handoff from the system splash screen is seamless regardless of the
 * user's selected light/dark theme preset.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LaunchSplashScreen(
    showSlowStartIndicator: Boolean,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colorResource(R.color.chassis_void)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.ic_splash),
                contentDescription = null,
                modifier = Modifier.size(96.dp),
            )
            if (showSlowStartIndicator) {
                LoadingIndicator(
                    modifier = Modifier.size(28.dp),
                    color = colorResource(R.color.signal_sky),
                )
                Text(
                    text = stringResource(R.string.launch_starting_agynt),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorResource(R.color.widget_ink_secondary),
                )
            }
        }
    }
}
