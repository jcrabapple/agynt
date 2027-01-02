package us.snakepit.agynt

import android.content.ComponentName
import android.content.IntentFilter
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.mcp.McpConnectionTester
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.ExternalMcpEndpoint
import us.snakepit.agynt.runtime.ExternalProbeOutcome
import us.snakepit.agynt.runtime.InstallProbeResult
import us.snakepit.agynt.runtime.McpServerSnapshot
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.runtime.SystemDoctor
import us.snakepit.agynt.runtime.SystemDoctorProbe
import us.snakepit.agynt.ui.buildBatteryOptimizationFixIntents
import us.snakepit.agynt.ui.buildExactAlarmFixIntents
import us.snakepit.agynt.ui.buildNotificationFixIntents
import us.snakepit.agynt.ui.controllers.McpAndDiagnosticsCoordinator
import us.snakepit.agynt.ui.launchFirstResolvableIntent
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class SystemDoctorIntentsAndProbeTest {

    @Test
    fun batteryOptimizationIntentsIncludeDirectAndSafeFallbacksInOrder() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val intents = buildBatteryOptimizationFixIntents(app)

        assertEquals(3, intents.size)
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, intents[0].action)
        assertEquals("package:${app.packageName}", intents[0].dataString)
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, intents[1].action)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intents[2].action)
        assertEquals("package:${app.packageName}", intents[2].dataString)
    }

    @Test
    fun launchFirstResolvableIntentFallsBackWhenDirectBatteryIntentIsUnavailable() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val shadowPm = shadowOf(app.packageManager)
        val fallbackComponent = ComponentName("com.android.settings", "com.android.settings.BatteryOptimizationSettings")
        shadowPm.addActivityIfNotPresent(fallbackComponent)
        shadowPm.addIntentFilterForActivity(
            fallbackComponent,
            IntentFilter(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addCategory(android.content.Intent.CATEGORY_DEFAULT)
            },
        )

        val launched = launchFirstResolvableIntent(app, buildBatteryOptimizationFixIntents(app))
        assertTrue(launched)

        val nextIntent = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, nextIntent.action)
    }

    @Test
    fun launchFirstResolvableIntentReturnsFalseWhenNoIntentResolves() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val launched = launchFirstResolvableIntent(app, buildBatteryOptimizationFixIntents(app))
        assertFalse(launched)
    }

    @Test
    fun exactAlarmAndNotificationIntentsIncludeSafeAppDetailsFallback() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val alarmIntents = buildExactAlarmFixIntents(app)
        assertEquals(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, alarmIntents.first().action)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, alarmIntents.last().action)

        val notifIntents = buildNotificationFixIntents(app)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, notifIntents.first().action)
        assertEquals(app.packageName, notifIntents.first().getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, notifIntents.last().action)
    }

    @Test
    fun coordinatorLiveProbesDefaultOffAndCancelCleanly() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val coordScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val liveCalls = AtomicInteger(0)
        var slowProbe = false

        val fakeProbe = object : SystemDoctorProbe {
            override fun probeInstallState() = InstallProbeResult.READY_TO_RESUME
            override fun missingNativeLibs() = emptyList<String>()
            override fun missingNativeSymlinks() = emptyList<String>()
            override fun hasAgyBinary() = true
            override suspend fun readAgyVersion() = "1.6.5"
            override suspend fun checkAuthStatus() = true
            override fun mcpServerSnapshot() = McpServerSnapshot(true, 8787, "http://127.0.0.1:8787/mcp", "tok")
            override suspend fun pingMcpServer(snapshot: McpServerSnapshot, timeoutMs: Int) = true
            override fun measureStorageUsage() = StorageMetrics(100L, 100L, 0L, 100L, 100L)
            override fun usableStorageBytes() = 10L * 1024 * 1024 * 1024
            override fun listWorkspaceFiles() = emptyList<MemoryFileEntry>()
            override suspend fun listExternalMcpServers() = listOf(
                ExternalMcpEndpoint("mcp_1", "GitHub", McpTransport.STREAMABLE_HTTP),
            )
            override suspend fun probeExternalMcpServer(endpoint: ExternalMcpEndpoint, timeoutMs: Long): ExternalProbeOutcome {
                liveCalls.incrementAndGet()
                if (slowProbe) delay(4_000)
                return ExternalProbeOutcome(success = true, summary = "Connected · 3 tools")
            }
        }

        val coordinator = McpAndDiagnosticsCoordinator(
            scope = coordScope,
            ioDispatcher = Dispatchers.IO,
            mcpServerStore = app.mcpServerStore,
            mcpSecretVault = app.mcpSecretVault,
            permissionRuleStore = app.permissionRuleStore,
            mcpConnectionTester = McpConnectionTester(
                clientVersion = "test",
                prootExecutableChecker = { ProcessResult(0, "", "") },
            ),
            runtimeManager = app.runtimeManager,
            systemDoctor = SystemDoctor(fakeProbe),
            awaitMcpInit = {},
            syncMcpConfig = {},
            isRuntimeAwake = { false },
            disconnectLocalRuntime = {},
            sessionStateProvider = { SessionUiState() },
            bootstrapStateProvider = { BootstrapState.Ready("1.6.5", bootstrapElapsedMs = 1L) },
            bootstrapLogsProvider = { emptyList() },
            emitNotice = { _, _, _ -> },
        )

        try {
            // Default live probes toggle must be OFF
            assertFalse(coordinator.doctorLiveProbesEnabled.value)

            coordinator.runSystemDoctor()
            waitUntil { !coordinator.doctorRunning.value && coordinator.doctorReport.value != null }
            assertEquals(0, liveCalls.get())
            assertEquals(0, coordinator.doctorReport.value?.liveCheckCount)

            // Opt-in live probes enabled -> runs external probe
            coordinator.setDoctorLiveProbesEnabled(true)
            assertTrue(coordinator.doctorLiveProbesEnabled.value)
            coordinator.runSystemDoctor()
            waitUntil { !coordinator.doctorRunning.value && coordinator.doctorReport.value?.liveProbesIncluded == true }
            assertEquals(1, liveCalls.get())
            assertEquals(1, coordinator.doctorReport.value?.liveCheckCount)

            // Cancellation while slow probe is running
            slowProbe = true
            coordinator.runSystemDoctor()
            waitUntil { coordinator.doctorRunning.value }
            coordinator.cancelSystemDoctor()
            assertFalse(coordinator.doctorRunning.value)
            assertNotNull(coordinator.doctorReport.value)
        } finally {
            coordScope.cancel()
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(20)
        }
    }
}
