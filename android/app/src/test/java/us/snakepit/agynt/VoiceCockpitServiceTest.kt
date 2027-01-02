package us.snakepit.agynt

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Looper
import android.speech.SpeechRecognizer
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.voice.AndroidVoiceEngine
import us.snakepit.agynt.voice.VoiceAudioFocusController
import us.snakepit.agynt.voice.VoiceAudioFocusMode
import us.snakepit.agynt.voice.VoiceCockpitMediaAction

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class VoiceCockpitServiceTest {

    @Test
    fun computesForegroundServiceTypesRespectingAndroid14MicrophoneGuardrails() {
        val fullCockpit = AgyntSessionService.computeForegroundServiceTypes(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            voiceCockpitActive = true,
            isAppInForeground = true,
            hasRecordAudioPermission = true,
            isCurrentlyVoiceCockpit = false,
        )
        assertTrue(fullCockpit and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC != 0)
        assertTrue(fullCockpit and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK != 0)
        assertTrue(fullCockpit and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0)

        // Starting from background must NOT attach MICROPHONE FGS type on Android 14+
        val startedFromBackground = AgyntSessionService.computeForegroundServiceTypes(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            voiceCockpitActive = true,
            isAppInForeground = false,
            hasRecordAudioPermission = true,
            isCurrentlyVoiceCockpit = false,
        )
        assertTrue(startedFromBackground and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC != 0)
        assertTrue(startedFromBackground and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK != 0)
        assertEquals(0, startedFromBackground and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)

        // Missing RECORD_AUDIO permission must NOT attach MICROPHONE FGS type
        val missingPermission = AgyntSessionService.computeForegroundServiceTypes(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            voiceCockpitActive = true,
            isAppInForeground = true,
            hasRecordAudioPermission = false,
            isCurrentlyVoiceCockpit = false,
        )
        assertEquals(0, missingPermission and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)

        // Updating an already-running Voice Cockpit while in background keeps MICROPHONE type
        val continuingInBackground = AgyntSessionService.computeForegroundServiceTypes(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            voiceCockpitActive = true,
            isAppInForeground = false,
            hasRecordAudioPermission = true,
            isCurrentlyVoiceCockpit = true,
        )
        assertTrue(continuingInBackground and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0)

        // Downgrading when Voice Mode stops reverts to DATA_SYNC only
        val downgraded = AgyntSessionService.computeForegroundServiceTypes(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            voiceCockpitActive = false,
            isAppInForeground = true,
            hasRecordAudioPermission = true,
            isCurrentlyVoiceCockpit = true,
        )
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, downgraded)
    }

    @Test
    fun hostsMediaSessionDispatchesEarbudEventsAndCleansUpOnDowngradeAndTimeout() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val receivedActions = mutableListOf<VoiceCockpitMediaAction>()
        var timeoutCalls = 0
        app.onVoiceCockpitMediaAction = { receivedActions += it }
        app.onVoiceCockpitTimeout = { timeoutCalls++ }

        val controller = Robolectric.buildService(AgyntSessionService::class.java).create()
        val service = controller.get()
        try {
            // Promote to Voice Cockpit mode
            val startCockpit = Intent(app, AgyntSessionService::class.java).apply {
                action = AgyntSessionService.ACTION_START_OR_UPDATE
                putExtra("title", "Voice Cockpit")
                putExtra("subtitle", "Listening · Earbuds")
                putExtra("voice_cockpit_active", true)
                putExtra("voice_mic_muted", false)
                putExtra("voice_scope_label", "Cloud Agent · api-refactor")
            }
            service.onStartCommand(startCockpit, 0, 1)
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(AgyntSessionService.isVoiceCockpitRunning)
            val session = service.mediaSession
            assertNotNull("Expected MediaSession to be active during Voice Cockpit", session)
            assertTrue(session!!.isActive)

            // Verify earbud key mappings
            assertEquals(VoiceCockpitMediaAction.PLAY_PAUSE, AgyntSessionService.mapKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
            assertEquals(VoiceCockpitMediaAction.PLAY_PAUSE, AgyntSessionService.mapKeyCodeToAction(KeyEvent.KEYCODE_HEADSETHOOK))
            assertEquals(VoiceCockpitMediaAction.NEXT, AgyntSessionService.mapKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_NEXT))
            assertEquals(VoiceCockpitMediaAction.PREVIOUS, AgyntSessionService.mapKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
            assertEquals(VoiceCockpitMediaAction.STOP, AgyntSessionService.mapKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_STOP))

            // Dispatch earbud actions through service dispatch hook
            service.dispatchMediaAction(VoiceCockpitMediaAction.PLAY_PAUSE)
            service.dispatchMediaAction(VoiceCockpitMediaAction.NEXT)
            service.dispatchMediaAction(VoiceCockpitMediaAction.PREVIOUS)
            service.dispatchMediaAction(VoiceCockpitMediaAction.STOP)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(
                listOf(
                    VoiceCockpitMediaAction.PLAY_PAUSE,
                    VoiceCockpitMediaAction.NEXT,
                    VoiceCockpitMediaAction.PREVIOUS,
                    VoiceCockpitMediaAction.STOP,
                ),
                receivedActions,
            )

            // Downgrade back to dataSync releases MediaSession
            val downgrade = Intent(app, AgyntSessionService::class.java).apply {
                action = AgyntSessionService.ACTION_START_OR_UPDATE
                putExtra("title", "Agynt")
                putExtra("subtitle", "1 remote session active")
                putExtra("voice_cockpit_active", false)
            }
            service.onStartCommand(downgrade, 0, 2)
            shadowOf(Looper.getMainLooper()).idle()

            assertFalse(AgyntSessionService.isVoiceCockpitRunning)
            assertNull(service.mediaSession)

            // Re-promote and simulate Android 15 onTimeout()
            service.onStartCommand(startCockpit, 0, 3)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(AgyntSessionService.isVoiceCockpitRunning)
            assertNotNull(service.mediaSession)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                service.onTimeout(3, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                service.onTimeout(3)
            }
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, timeoutCalls)
            assertFalse(AgyntSessionService.isVoiceCockpitRunning)
            assertNull(service.mediaSession)

            val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val posted = shadowOf(nm).allNotifications
            assertTrue(
                "Expected timeout notification to be posted",
                posted.any { it.extras.getString(android.app.Notification.EXTRA_TITLE) == "Voice Cockpit paused" },
            )
        } finally {
            app.onVoiceCockpitMediaAction = null
            app.onVoiceCockpitTimeout = null
            controller.destroy()
            runBlocking { app.mcpInitJob.join() }
            app.mcpServer.stop()
        }
    }

    @Test
    fun onAppBackgroundedPreservesVoiceCockpitWhileStoppingStandaloneDictation() {
        val app = ApplicationProvider.getApplicationContext<AgyntApp>()
        val fakeFocus = object : VoiceAudioFocusController {
            var isHeld = false
            override fun requestFocus(mode: VoiceAudioFocusMode, onFocusChange: (Int) -> Unit): Boolean {
                isHeld = true
                return true
            }
            override fun abandonFocus() {
                isHeld = false
            }
        }
        val engine = AndroidVoiceEngine(
            context = app,
            onVoiceModeUtterance = {},
        )
        try {
            engine.audioFocusController = fakeFocus
            engine.speechAvailabilityChecker = { true }
            engine.speechRecognizerFactory = { SpeechRecognizer.createSpeechRecognizer(app) }
            engine.ttsSpeakDelegate = { _, _ -> android.speech.tts.TextToSpeech.SUCCESS }

            // Active Voice Cockpit survives backgrounding when preserveVoiceCockpit = true
            engine.startVoiceMode()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(engine.state.value.isActive)
            assertFalse(fakeFocus.isHeld)

            engine.speak("Cockpit ready")
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(fakeFocus.isHeld)

            engine.onAppBackgrounded(preserveVoiceCockpit = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(engine.state.value.isActive)
            assertTrue(fakeFocus.isHeld)

            // Stop voice mode and start standalone dictation -> must still stop on backgrounding
            engine.stopVoiceMode()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(engine.state.value.isActive)
            assertFalse(fakeFocus.isHeld)

            engine.startDictation()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(engine.state.value.isDictating)
            assertFalse(fakeFocus.isHeld)

            engine.onAppBackgrounded(preserveVoiceCockpit = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(engine.state.value.isDictating)
            assertFalse(fakeFocus.isHeld)
        } finally {
            engine.release()
            runBlocking { app.mcpInitJob.join() }
            app.mcpServer.stop()
        }
    }
}
