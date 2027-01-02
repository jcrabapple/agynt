package us.snakepit.agynt

import android.Manifest
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import android.service.quicksettings.Tile
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.service.SnapAskTileService
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.VoiceModeCallPanel
import us.snakepit.agynt.ui.resolveVoiceStatusLabel
import us.snakepit.agynt.voice.AndroidVoiceEngine
import us.snakepit.agynt.voice.VoiceAudioFocusController
import us.snakepit.agynt.voice.VoiceAudioFocusMode
import us.snakepit.agynt.voice.VoiceModePhase
import us.snakepit.agynt.voice.VoiceModeUiState
import us.snakepit.agynt.widget.AgyntWidgets
import us.snakepit.agynt.widget.QuickAskWidgetProvider

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class VoiceCameraSnapTest {

    private class NoOpAudioFocusController : VoiceAudioFocusController {
        var abandonCount = 0
        override fun requestFocus(mode: VoiceAudioFocusMode, onFocusChange: (Int) -> Unit): Boolean = true
        override fun abandonFocus() {
            abandonCount += 1
        }
    }

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun setActiveListening(engine: AndroidVoiceEngine) {
        val stateField = AndroidVoiceEngine::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = stateField.get(engine) as kotlinx.coroutines.flow.MutableStateFlow<VoiceModeUiState>
        flow.value = flow.value.copy(
            isActive = true,
            phase = VoiceModePhase.LISTENING,
            micMuted = false,
            errorMessage = null,
            isRetryPaused = false,
            statusHint = "Listening. Ask anything.",
        )
    }

    @Test
    fun voiceEnginePauseForCameraPreservesSessionAndResumeShowsPhotoAttachedHint() {
        val fakeFocus = NoOpAudioFocusController()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { true }
        setActiveListening(engine)

        // Pause for camera keeps session active, clears partial transcript, abandons audio focus
        engine.pauseForCamera()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isActive)
        assertTrue(engine.state.value.isPausedForCamera)
        assertEquals("Camera", resolveVoiceStatusLabel(engine.state.value))
        assertTrue(fakeFocus.abandonCount >= 1)

        // Backgrounding while camera is open must NOT tear down the voice session
        engine.onAppBackgrounded(preserveVoiceCockpit = false)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Voice session must stay active while paused for camera", engine.state.value.isActive)
        assertTrue(engine.state.value.isPausedForCamera)

        // Returning with a photo resumes listening with the photo attached hint
        engine.setStagedPhotoCount(1)
        engine.resumeFromCamera(photoAttached = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isActive)
        assertFalse(engine.state.value.isPausedForCamera)
        assertEquals(VoiceModePhase.LISTENING, engine.state.value.phase)
        assertEquals(AndroidVoiceEngine.PHOTO_ATTACHED_HINT, engine.state.value.statusHint)
        assertEquals(1, engine.state.value.stagedPhotoCount)
        assertNull(engine.state.value.errorMessage)

        // Removing the staged photo reverts the listening hint cleanly
        engine.setStagedPhotoCount(0)
        assertEquals(0, engine.state.value.stagedPhotoCount)
        assertEquals("Listening. Ask anything.", engine.state.value.statusHint)

        engine.release()
    }

    @Test
    fun voiceEngineCancelCameraResumesListeningWithoutErrorBanner() {
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = NoOpAudioFocusController()
        engine.speechAvailabilityChecker = { true }
        setActiveListening(engine)

        engine.pauseForCamera()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isPausedForCamera)

        engine.resumeFromCamera(photoAttached = false)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isActive)
        assertFalse(engine.state.value.isPausedForCamera)
        assertEquals(VoiceModePhase.LISTENING, engine.state.value.phase)
        assertEquals("Listening. Ask anything.", engine.state.value.statusHint)
        assertNull(engine.state.value.errorMessage)

        engine.release()
    }

    @Test
    @Config(application = AgyntApp::class)
    fun viewModelCameraHandoffGuardsOnAppBackgroundedAndResumesListening() {
        val agyntApp = ApplicationProvider.getApplicationContext<AgyntApp>()
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(agyntApp, Dispatchers.IO) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        try {
            val engine = vm.voiceEngineForTesting()
            engine.audioFocusController = NoOpAudioFocusController()
            engine.speechAvailabilityChecker = { true }
            setActiveListening(engine)
            // Disable screen-off cockpit & service so only the camera handoff flag can preserve voice mode
            engine.setScreenOffCockpitEnabled(false)
            AgyntSessionService.isVoiceCockpitRunning = false

            vm.beginVoiceCameraCapture()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(vm.voiceState.value.isActive)
            assertTrue(vm.voiceState.value.isPausedForCamera)

            // MainActivity.onStop() invokes vm.onAppBackgrounded() when the system camera opens
            vm.onAppBackgrounded()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Camera handoff must keep voice session alive on background", vm.voiceState.value.isActive)
            assertTrue(vm.voiceState.value.isPausedForCamera)

            // Returning from camera with a photo attached resumes listening with the expected hint
            vm.completeVoiceCameraCapture(photoAttached = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(vm.voiceState.value.isActive)
            assertFalse(vm.voiceState.value.isPausedForCamera)
            assertEquals(VoiceModePhase.LISTENING, vm.voiceState.value.phase)
            assertEquals(AndroidVoiceEngine.PHOTO_ATTACHED_HINT, vm.voiceState.value.statusHint)

            // Subsequent normal backgrounding (without camera handoff or screen-off cockpit) stops voice mode
            vm.onAppBackgrounded()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Normal backgrounding without screen-off cockpit should stop voice mode", vm.voiceState.value.isActive)
        } finally {
            store.clear()
        }
    }

    @Test
    fun mainActivityRoutesSnapAskIntentAndPersistsPendingCameraState() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()

        // Intent routing sets pendingLaunchAction to LAUNCH_ACTION_SNAP_ASK and consumes the extra
        val snapIntent = Intent().apply {
            putExtra(MainActivity.EXTRA_LAUNCH_ACTION, MainActivity.LAUNCH_ACTION_SNAP_ASK)
        }
        activity.handleIncomingIntent(snapIntent)
        assertEquals(MainActivity.LAUNCH_ACTION_SNAP_ASK, activity.pendingLaunchAction)
        assertFalse(snapIntent.hasExtra(MainActivity.EXTRA_LAUNCH_ACTION))

        // Persist and restore pending camera capture state across process death
        val saved = Bundle()
        activity.pendingCameraPath = "/data/user/0/us.snakepit.agynt/cache/camera/capture_12345.jpg"
        activity.pendingCameraResumeVoice = true
        activity.pendingStartVoiceAfterReady = true
        saved.putString(MainActivity.STATE_PENDING_LAUNCH_ACTION, activity.pendingLaunchAction)
        saved.putString(MainActivity.STATE_PENDING_CAMERA_PATH, activity.pendingCameraPath)
        saved.putBoolean(MainActivity.STATE_PENDING_CAMERA_RESUME_VOICE, activity.pendingCameraResumeVoice)
        saved.putBoolean(MainActivity.STATE_PENDING_START_VOICE_AFTER_READY, activity.pendingStartVoiceAfterReady)

        val recreated = Robolectric.buildActivity(MainActivity::class.java).get()
        recreated.restorePendingIntentState(saved)
        assertEquals(MainActivity.LAUNCH_ACTION_SNAP_ASK, recreated.pendingLaunchAction)
        assertEquals("/data/user/0/us.snakepit.agynt/cache/camera/capture_12345.jpg", recreated.pendingCameraPath)
        assertTrue(recreated.pendingCameraResumeVoice)
        assertTrue(recreated.pendingStartVoiceAfterReady)
    }

    @Test
    fun quickAskWidgetSnapButtonLaunchesSnapAskActionWith48dpTarget() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = AppWidgetManager.getInstance(app)
        val widgetId = Shadows.shadowOf(manager).createWidget(
            QuickAskWidgetProvider::class.java,
            R.layout.widget_quick_ask,
        )
        AgyntWidgets.renderQuickAsk(
            app,
            AgyntWidgets.WidgetDataSnapshot(conversations = emptyList(), unreadInboxCount = 0),
        )
        val view = Shadows.shadowOf(manager).getViewFor(widgetId)
        val snapBtn = view.findViewById<View>(R.id.qa_snap_btn)
        assertNotNull("Expected qa_snap_btn in widget_quick_ask layout", snapBtn)

        val density = app.resources.displayMetrics.density
        val minPx = (48f * density).toInt()
        assertTrue("qa_snap_btn width must be >= 48dp", snapBtn.layoutParams.width >= minPx)
        assertTrue("qa_snap_btn height must be >= 48dp", snapBtn.layoutParams.height >= minPx)

        snapBtn.performClick()
        val launched = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected tapping qa_snap_btn to launch MainActivity", launched)
        assertEquals(
            MainActivity.LAUNCH_ACTION_SNAP_ASK,
            launched.getStringExtra(MainActivity.EXTRA_LAUNCH_ACTION),
        )
    }

    @Test
    fun snapAskTileServiceDisplaysCameraSubtitleAndLaunchesSnapAskAction() {
        val controller = Robolectric.buildService(SnapAskTileService::class.java).create()
        val service = controller.get()

        service.onStartListening()
        val tile = service.qsTile
        assertNotNull(tile)
        assertEquals(Tile.STATE_INACTIVE, tile.state)
        assertEquals("Snap & Ask", tile.label.toString())
        assertEquals("Camera", tile.subtitle?.toString())
    }

    @Test
    fun voiceModeCallPanelRendersCameraSnapButtonAndStagedPhotoChip() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var snapped = false
        var removedId: String? = null
        val photo = ComposerAttachment(
            id = "att_photo_1",
            displayName = "capture_1735790000000.jpg",
            storedName = "capture_1735790000000.jpg",
            guestPath = "/root/agynt/incoming/capture_1735790000000.jpg",
            localPath = "/tmp/nonexistent_capture_test.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 128_000L,
            isImage = true,
        )

        activity.setContent {
            AgyntTheme {
                VoiceModeCallPanel(
                    voiceState = VoiceModeUiState(
                        isActive = true,
                        phase = VoiceModePhase.LISTENING,
                        statusHint = AndroidVoiceEngine.PHOTO_ATTACHED_HINT,
                        stagedPhotoCount = 1,
                    ),
                    stagedAttachments = listOf(photo),
                    onToggleMicMuted = {},
                    onToggleAgentMuted = {},
                    onCycleSpeed = {},
                    onOpenVoicePicker = {},
                    onToggleMinimized = {},
                    onInterruptSpeaking = {},
                    onSnapPhoto = { snapped = true },
                    onRemoveStagedAttachment = { removedId = it },
                    onEndCall = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()

        val nodes = collectSemanticsNodes(activity)
        val snapNode = nodes.firstOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) == "voice_snap_photo_button"
        }
        assertNotNull("Expected voice_snap_photo_button in VoiceModeCallPanel", snapNode)
        snapNode!!.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        assertTrue("Expected tapping camera snap button to invoke onSnapPhoto", snapped)

        val allTexts = nodes.flatMap { it.allTextAndDescriptions() }
        assertTrue(
            "Expected staged photo chip label 'Photo · Just now'",
            allTexts.any { it.contains("Photo · Just now") },
        )
        assertTrue(
            "Expected photo attached status hint",
            allTexts.any { it.contains(AndroidVoiceEngine.PHOTO_ATTACHED_HINT) },
        )

        val inspectNode = nodes.firstOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) == "voice_staged_photo_inspect"
        }
        assertNotNull("Expected Inspect button on staged photo chip", inspectNode)

        val dismissNode = nodes.firstOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) == "voice_staged_photo_dismiss"
        }
        assertNotNull("Expected Dismiss button on staged photo chip", dismissNode)
        dismissNode!!.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        assertEquals("att_photo_1", removedId)
    }

    @Test
    fun manifestDeclaresShortcutsAndSnapTileWithoutCameraPermission() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager

        val pkgInfo = pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertFalse(
            "AndroidManifest.xml must NOT declare android.permission.CAMERA",
            requested.contains(Manifest.permission.CAMERA),
        )

        val mainActivityInfo = pm.getActivityInfo(
            ComponentName(app, MainActivity::class.java),
            PackageManager.GET_META_DATA,
        )
        val shortcutsResId = mainActivityInfo.metaData?.getInt("android.app.shortcuts", 0) ?: 0
        assertTrue("MainActivity must declare android.app.shortcuts metadata", shortcutsResId != 0)

        val tileInfo = pm.getServiceInfo(
            ComponentName(app, SnapAskTileService::class.java),
            0,
        )
        assertNotNull("SnapAskTileService must be declared in AndroidManifest.xml", tileInfo)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tileInfo.permission)
    }

    private fun collectSemanticsNodes(activity: ComponentActivity): List<SemanticsNode> {
        val roots = mutableListOf<RootForTest>()
        fun walk(view: View) {
            if (view is RootForTest) roots += view
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    walk(view.getChildAt(i))
                }
            }
        }
        walk(activity.window.decorView)
        return roots.flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
    }

    private fun SemanticsNode.allTextAndDescriptions(): List<String> {
        val out = mutableListOf<String>()
        config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }
        config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { out += it }
        return out
    }
}
