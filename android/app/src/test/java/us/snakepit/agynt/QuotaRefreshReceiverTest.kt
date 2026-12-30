package us.snakepit.agynt

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.widget.AgyntWidgets
import us.snakepit.agynt.widget.QuotaGaugeWidgetProvider
import us.snakepit.agynt.widget.QuotaRefreshReceiver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class QuotaRefreshReceiverTest {

    private lateinit var app: Application
    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        QuotaRefreshReceiver.resetForTesting()
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        QuotaRefreshReceiver.scopeOverride = testScope
        AgyntWidgets.widgetScopeOverride = testScope
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        runBlocking {
            testScope.coroutineContext[Job]?.children?.toList()?.joinAll()
        }
        testScope.cancel()
        AgyntWidgets.widgetScopeOverride = null
        QuotaRefreshReceiver.resetForTesting()
    }

    @Test
    fun noExportedUnguardedReceiverResolvesRefreshQuotaAction() {
        val action = AgyntWidgets.ACTION_REFRESH_QUOTA
        val resolved = app.packageManager.queryBroadcastReceivers(Intent(action), 0)
        val unguardedExported = resolved.filter { info ->
            val ai = info.activityInfo
            ai != null && ai.exported && ai.permission.isNullOrBlank()
        }
        assertTrue(
            "Expected no exported unguarded receiver for $action, found: $unguardedExported",
            unguardedExported.isEmpty(),
        )

        val receiverInfo = app.packageManager.getReceiverInfo(
            ComponentName(app, QuotaRefreshReceiver::class.java),
            0,
        )
        assertFalse("QuotaRefreshReceiver must not be exported", receiverInfo.exported)
    }

    private fun awaitTestScopeIdle() {
        runBlocking {
            testScope.coroutineContext[Job]?.children?.toList()?.joinAll()
        }
    }

    @Test
    fun quotaGaugeWidgetProviderIgnoresRefreshQuotaBroadcast() {
        addQuotaGaugeWidget()
        val invocations = AtomicInteger(0)
        QuotaRefreshReceiver.quotaRunner = {
            invocations.incrementAndGet()
            ProcessResult(0, "{}", "")
        }

        QuotaGaugeWidgetProvider().onReceive(app, Intent(AgyntWidgets.ACTION_REFRESH_QUOTA))
        awaitTestScopeIdle()

        assertEquals(0, invocations.get())
    }

    @Test
    fun skipsRefreshWhenNoQuotaGaugeWidgetIsActive() {
        val invocations = AtomicInteger(0)
        QuotaRefreshReceiver.quotaRunner = {
            invocations.incrementAndGet()
            ProcessResult(0, "{}", "")
        }

        QuotaRefreshReceiver().onReceive(app, Intent(AgyntWidgets.ACTION_REFRESH_QUOTA))
        awaitTestScopeIdle()

        assertEquals(0, invocations.get())
    }

    @Test
    fun rapidBackToBackBroadcastsCoalesceToSingleInvocationAndRespectCooldown() {
        addQuotaGaugeWidget()
        val nowMs = AtomicLong(100L)
        val invocations = AtomicInteger(0)
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val firstFinished = CountDownLatch(1)
        val secondFinished = CountDownLatch(1)

        QuotaRefreshReceiver.clockMs = { nowMs.get() }
        QuotaRefreshReceiver.quotaRunner = {
            val count = invocations.incrementAndGet()
            if (count == 1) {
                firstStarted.countDown()
                releaseFirst.await(5, TimeUnit.SECONDS)
                firstFinished.countDown()
            } else {
                secondFinished.countDown()
            }
            ProcessResult(0, "{}", "")
        }

        val receiver = QuotaRefreshReceiver()
        val intent = Intent(AgyntWidgets.ACTION_REFRESH_QUOTA)

        // Fire 4 rapid broadcasts while the first is still in flight.
        receiver.onReceive(app, intent)
        assertTrue("First refresh should start", firstStarted.await(5, TimeUnit.SECONDS))
        receiver.onReceive(app, intent)
        receiver.onReceive(app, intent)
        receiver.onReceive(app, intent)
        assertEquals(1, invocations.get())

        // Complete the first refresh and verify cooldown still suppresses an immediate retry.
        releaseFirst.countDown()
        assertTrue("First refresh should finish", firstFinished.await(5, TimeUnit.SECONDS))
        awaitTestScopeIdle()

        nowMs.addAndGet(QuotaRefreshReceiver.COOLDOWN_MS - 1L)
        receiver.onReceive(app, intent)
        awaitTestScopeIdle()
        assertEquals(1, invocations.get())

        // Advance past cooldown and verify a subsequent refresh is allowed.
        nowMs.addAndGet(1L)
        receiver.onReceive(app, intent)
        assertTrue("Second refresh should run after cooldown", secondFinished.await(5, TimeUnit.SECONDS))
        awaitTestScopeIdle()
        assertEquals(2, invocations.get())
    }

    @Test
    fun releasesInFlightLockWhenQuotaRunnerThrows() {
        addQuotaGaugeWidget()
        val nowMs = AtomicLong(1_000L)
        val invocations = AtomicInteger(0)
        val firstAttempt = CountDownLatch(1)
        val secondAttempt = CountDownLatch(1)

        QuotaRefreshReceiver.clockMs = { nowMs.get() }
        QuotaRefreshReceiver.quotaRunner = {
            val count = invocations.incrementAndGet()
            if (count == 1) {
                firstAttempt.countDown()
                throw IllegalStateException("simulated proot failure")
            } else {
                secondAttempt.countDown()
                ProcessResult(0, "{}", "")
            }
        }

        val receiver = QuotaRefreshReceiver()
        val intent = Intent(AgyntWidgets.ACTION_REFRESH_QUOTA)

        receiver.onReceive(app, intent)
        assertTrue("First refresh should attempt", firstAttempt.await(5, TimeUnit.SECONDS))
        awaitTestScopeIdle()

        nowMs.addAndGet(QuotaRefreshReceiver.COOLDOWN_MS)
        receiver.onReceive(app, intent)
        assertTrue("Second refresh should run after failure + cooldown", secondAttempt.await(5, TimeUnit.SECONDS))
        assertEquals(2, invocations.get())
    }

    @Test
    fun renderQuotaGaugeTargetsNonExportedQuotaRefreshReceiver() {
        val widgetId = addQuotaGaugeWidget()
        AgyntWidgets.renderQuotaGauge(app)

        val manager = AppWidgetManager.getInstance(app)
        val view = Shadows.shadowOf(manager).getViewFor(widgetId)
        val refreshButton = view.findViewById<View>(R.id.qg_refresh_btn)
        assertNotNull("Expected refresh button in rendered quota gauge widget", refreshButton)

        Shadows.shadowOf(app).clearBroadcastIntents()
        refreshButton.performClick()

        val sent = Shadows.shadowOf(app).broadcastIntents
        val refreshBroadcast = sent.firstOrNull { it.action == AgyntWidgets.ACTION_REFRESH_QUOTA }
        assertNotNull("Expected refresh click to broadcast ACTION_REFRESH_QUOTA", refreshBroadcast)
        assertEquals(
            ComponentName(app, QuotaRefreshReceiver::class.java),
            refreshBroadcast!!.component,
        )
    }

    private fun addQuotaGaugeWidget(): Int {
        val manager = AppWidgetManager.getInstance(app)
        return Shadows.shadowOf(manager).createWidget(
            QuotaGaugeWidgetProvider::class.java,
            R.layout.widget_quota_gauge,
        )
    }
}
