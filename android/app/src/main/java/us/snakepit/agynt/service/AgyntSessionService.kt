package us.snakepit.agynt.service

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.voice.VoiceCockpitMediaAction
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service protecting active local proot turns (`dataSync`) and
 * off-screen hands-free Voice Cockpit sessions (`dataSync|microphone|mediaPlayback`)
 * with Bluetooth earbud `MediaSession` controls.
 */
class AgyntSessionService : Service() {

    @Volatile
    private var latestStartId: Int = 0

    internal var mediaSession: MediaSession? = null
        private set

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_STOP) {
            isRunning = false
            isVoiceCockpitRunning = false
            ongoingNotificationActive.set(false)
            releaseMediaSession()
            (applicationContext as? AgyntApp)?.let { app ->
                app.isSessionActive = false
                runCatching { app.remoteOrchestrationCoordinator.onSessionServiceTimeout() }
                runCatching { app.onStopActiveSession?.invoke() }
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            AgyntNotifications.cancel(this, AgyntNotifications.NOTIF_ID_ONGOING)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Agynt"
        val subtitle = intent?.getStringExtra(EXTRA_SUBTITLE) ?: "Working on-device..."
        val needsAttention = intent?.getBooleanExtra(EXTRA_NEEDS_ATTENTION, false) ?: false
        val voiceCockpitActive = intent?.getBooleanExtra(EXTRA_VOICE_COCKPIT_ACTIVE, false) ?: false
        val voiceMicMuted = intent?.getBooleanExtra(EXTRA_VOICE_MIC_MUTED, false) ?: false
        val voiceScopeLabel = intent?.getStringExtra(EXTRA_VOICE_SCOPE_LABEL)
            ?.takeIf { it.isNotBlank() } ?: title
        val inlineGuard = intent?.getStringExtra(EXTRA_GUARD_REQUEST_ID)
            ?.takeIf { it.isNotBlank() }
            ?.let { reqId ->
                InlineActionGuardPrompt(
                    requestId = reqId,
                    headline = intent.getStringExtra(EXTRA_GUARD_HEADLINE).orEmpty().ifBlank { title },
                    summary = intent.getStringExtra(EXTRA_GUARD_SUMMARY).orEmpty().ifBlank { subtitle },
                    isSensitive = intent.getBooleanExtra(EXTRA_GUARD_SENSITIVE, false),
                )
            }
        val inlineAcpPermission = intent?.getStringExtra(EXTRA_ACP_REQUEST_ID)
            ?.takeIf { it.isNotBlank() }
            ?.let { reqId ->
                val alreadyRedacted = intent.getBooleanExtra(EXTRA_ACP_ALREADY_REDACTED, false)
                val rawToolTitle = intent.getStringExtra(EXTRA_ACP_TOOL_TITLE).orEmpty().ifBlank { subtitle }
                val rawCommandPreview = intent.getStringExtra(EXTRA_ACP_COMMAND_PREVIEW).orEmpty()
                InlineAcpPermissionPrompt(
                    conversationId = intent.getStringExtra(EXTRA_ACP_CONVERSATION_ID).orEmpty(),
                    requestId = reqId,
                    sessionLabel = intent.getStringExtra(EXTRA_ACP_SESSION_LABEL).orEmpty().ifBlank { title },
                    toolTitle = if (alreadyRedacted) rawToolTitle else SecretRedactor.redact(rawToolTitle),
                    commandPreview = if (alreadyRedacted) rawCommandPreview else SecretRedactor.redact(rawCommandPreview),
                    isRemoteHandoff = intent.getBooleanExtra(EXTRA_ACP_IS_REMOTE, false),
                    isRedacted = true,
                    allowLease = intent.getBooleanExtra(EXTRA_ACP_ALLOW_LEASE, true),
                )
            }
        val conversationId = intent?.getStringExtra(EXTRA_CONVERSATION_ID)

        val notification = AgyntNotifications.buildOngoingNotification(
            context = this,
            title = title,
            subtitle = subtitle,
            needsAttention = needsAttention,
            inlineGuard = inlineGuard,
            inlineAcpPermission = inlineAcpPermission,
            conversationId = conversationId,
            showStopAction = true,
        )
        val app = applicationContext as? AgyntApp
        val isAppInForeground = app?.foregroundTracker?.isInForeground?.value ?: false
        val hasRecordAudio = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        val fgsType = computeForegroundServiceTypes(
            sdkInt = Build.VERSION.SDK_INT,
            voiceCockpitActive = voiceCockpitActive,
            isAppInForeground = isAppInForeground,
            hasRecordAudioPermission = hasRecordAudio,
            isCurrentlyVoiceCockpit = isVoiceCockpitRunning,
        )
        try {
            ServiceCompat.startForeground(
                this,
                AgyntNotifications.NOTIF_ID_ONGOING,
                notification,
                fgsType,
            )
            isRunning = true
            ongoingNotificationActive.set(true)
            val promotedToVoiceCockpit = voiceCockpitActive && hasMicrophoneOrPlaybackType(Build.VERSION.SDK_INT, fgsType)
            isVoiceCockpitRunning = promotedToVoiceCockpit
            if (promotedToVoiceCockpit) {
                ensureMediaSession(
                    title = voiceScopeLabel,
                    subtitle = subtitle,
                    micMuted = voiceMicMuted,
                )
            } else {
                releaseMediaSession()
            }
        } catch (t: Throwable) {
            runCatching {
                Log.w(TAG, "AgyntSessionService startForeground failed (${t::class.java.simpleName})")
            }
            isRunning = false
            isVoiceCockpitRunning = false
            ongoingNotificationActive.set(false)
            releaseMediaSession()
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun ensureMediaSession(
        title: String,
        subtitle: String,
        micMuted: Boolean,
    ) {
        val session = mediaSession ?: runCatching {
            MediaSession(this, MEDIA_SESSION_TAG).apply {
                setCallback(createMediaSessionCallback())
                isActive = true
            }
        }.getOrNull() ?: return
        mediaSession = session
        if (!session.isActive) {
            runCatching { session.isActive = true }
        }
        val stateCode = if (micMuted) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
        val playbackState = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackState.ACTION_STOP,
            )
            .setState(stateCode, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1.0f)
            .build()
        val metadata = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
            .build()
        runCatching {
            session.setPlaybackState(playbackState)
            session.setMetadata(metadata)
        }
    }

    private fun createMediaSessionCallback(): MediaSession.Callback = object : MediaSession.Callback() {
        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
            @Suppress("DEPRECATION")
            val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            } else {
                mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
            } ?: return super.onMediaButtonEvent(mediaButtonIntent)
            if (event.action != KeyEvent.ACTION_DOWN) return true
            val mapped = mapKeyCodeToAction(event.keyCode) ?: return super.onMediaButtonEvent(mediaButtonIntent)
            dispatchMediaAction(mapped)
            return true
        }

        override fun onPlay() {
            dispatchMediaAction(VoiceCockpitMediaAction.PLAY_PAUSE)
        }

        override fun onPause() {
            dispatchMediaAction(VoiceCockpitMediaAction.PLAY_PAUSE)
        }

        override fun onSkipToNext() {
            dispatchMediaAction(VoiceCockpitMediaAction.NEXT)
        }

        override fun onSkipToPrevious() {
            dispatchMediaAction(VoiceCockpitMediaAction.PREVIOUS)
        }

        override fun onStop() {
            dispatchMediaAction(VoiceCockpitMediaAction.STOP)
        }
    }

    internal fun dispatchMediaAction(action: VoiceCockpitMediaAction) {
        val handler = testMediaActionHook ?: (applicationContext as? AgyntApp)?.onVoiceCockpitMediaAction
        runCatching { handler?.invoke(action) }
    }

    private fun releaseMediaSession() {
        val existing = mediaSession ?: return
        mediaSession = null
        runCatching { existing.isActive = false }
        runCatching { existing.setCallback(null) }
        runCatching { existing.release() }
    }

    override fun onTimeout(startId: Int) {
        handleTimeout(startId, fgsType = null)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId, fgsType = fgsType)
    }

    private fun handleTimeout(startId: Int, fgsType: Int?) {
        runCatching {
            Log.w(TAG, "AgyntSessionService onTimeout startId=$startId fgsType=$fgsType")
        }
        val wasVoiceCockpit = isVoiceCockpitRunning
        isRunning = false
        isVoiceCockpitRunning = false
        ongoingNotificationActive.set(false)
        releaseMediaSession()
        (applicationContext as? AgyntApp)?.let { app ->
            app.isSessionActive = false
            runCatching { app.onVoiceCockpitTimeout?.invoke() }
            runCatching { app.remoteOrchestrationCoordinator.onSessionServiceTimeout() }
            runCatching { app.onStopActiveSession?.invoke() }
        }
        runCatching { testTimeoutHook?.invoke() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        AgyntNotifications.cancel(this, AgyntNotifications.NOTIF_ID_ONGOING)
        val timeoutTitle = if (wasVoiceCockpit) "Voice Cockpit paused" else "Agynt session paused"
        val timeoutBody = if (wasVoiceCockpit) {
            "Background microphone limit reached. Reopen Agynt to resume Voice Cockpit."
        } else {
            "Background session time limit reached. Reopen Agynt to continue."
        }
        AgyntNotifications.safeNotify(
            context = this,
            id = AgyntNotifications.NOTIF_ID_SESSION_STATUS,
            notification = AgyntNotifications.buildAgentNotification(
                context = this,
                title = timeoutTitle,
                body = timeoutBody,
            ),
        )
        stopSelf(startId)
        if (latestStartId > startId) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        isRunning = false
        isVoiceCockpitRunning = false
        ongoingNotificationActive.set(false)
        releaseMediaSession()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AgyntSessionService"
        private const val MEDIA_SESSION_TAG = "AgyntVoiceCockpit"
        const val ACTION_START_OR_UPDATE = "us.snakepit.agynt.action.SESSION_KEEPALIVE"
        const val ACTION_STOP = "us.snakepit.agynt.action.SESSION_STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBTITLE = "subtitle"
        private const val EXTRA_NEEDS_ATTENTION = "needs_attention"
        private const val EXTRA_VOICE_COCKPIT_ACTIVE = "voice_cockpit_active"
        private const val EXTRA_VOICE_MIC_MUTED = "voice_mic_muted"
        private const val EXTRA_VOICE_SCOPE_LABEL = "voice_scope_label"
        private const val EXTRA_GUARD_REQUEST_ID = "guard_request_id"
        private const val EXTRA_GUARD_HEADLINE = "guard_headline"
        private const val EXTRA_GUARD_SUMMARY = "guard_summary"
        private const val EXTRA_GUARD_SENSITIVE = "guard_sensitive"
        private const val EXTRA_ACP_CONVERSATION_ID = "acp_conversation_id"
        private const val EXTRA_ACP_REQUEST_ID = "acp_request_id"
        private const val EXTRA_ACP_SESSION_LABEL = "acp_session_label"
        private const val EXTRA_ACP_TOOL_TITLE = "acp_tool_title"
        private const val EXTRA_ACP_COMMAND_PREVIEW = "acp_command_preview"
        private const val EXTRA_ACP_IS_REMOTE = "acp_is_remote"
        private const val EXTRA_ACP_ALLOW_LEASE = "acp_allow_lease"
        internal const val EXTRA_ACP_ALREADY_REDACTED = "acp_already_redacted"
        private const val EXTRA_CONVERSATION_ID = "conversation_id"

        private val ongoingNotificationActive = AtomicBoolean(false)

        @Volatile
        var isRunning: Boolean = false
            internal set

        @Volatile
        var isVoiceCockpitRunning: Boolean = false
            internal set

        @Volatile
        internal var onStartOrUpdateForTesting: (() -> Unit)? = null

        internal fun markOngoingNotificationActive(active: Boolean) {
            ongoingNotificationActive.set(active)
        }

        internal fun resetForTesting() {
            isRunning = false
            isVoiceCockpitRunning = false
            ongoingNotificationActive.set(false)
            onStartOrUpdateForTesting = null
        }

        @Volatile
        internal var testMediaActionHook: ((VoiceCockpitMediaAction) -> Unit)? = null

        @Volatile
        internal var testTimeoutHook: (() -> Unit)? = null

        internal fun mapKeyCodeToAction(keyCode: Int): VoiceCockpitMediaAction? = when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK -> VoiceCockpitMediaAction.PLAY_PAUSE
            KeyEvent.KEYCODE_MEDIA_NEXT -> VoiceCockpitMediaAction.NEXT
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> VoiceCockpitMediaAction.PREVIOUS
            KeyEvent.KEYCODE_MEDIA_STOP -> VoiceCockpitMediaAction.STOP
            else -> null
        }

        internal fun computeForegroundServiceTypes(
            sdkInt: Int,
            voiceCockpitActive: Boolean,
            isAppInForeground: Boolean,
            hasRecordAudioPermission: Boolean,
            isCurrentlyVoiceCockpit: Boolean,
        ): Int {
            if (sdkInt < Build.VERSION_CODES.Q) return 0
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            if (!voiceCockpitActive) return types
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            val canUseMicrophone = sdkInt >= Build.VERSION_CODES.R &&
                hasRecordAudioPermission &&
                (isAppInForeground || isCurrentlyVoiceCockpit)
            if (canUseMicrophone) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            return types
        }

        private fun hasMicrophoneOrPlaybackType(sdkInt: Int, fgsType: Int): Boolean {
            if (sdkInt < Build.VERSION_CODES.Q) return true
            val playbackMask = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            val micMask = if (sdkInt >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            return (fgsType and (playbackMask or micMask)) != 0
        }

        fun startOrUpdate(
            context: Context,
            title: String,
            subtitle: String,
            needsAttention: Boolean = false,
            inlineGuard: InlineActionGuardPrompt? = null,
            inlineAcpPermission: InlineAcpPermissionPrompt? = null,
            conversationId: String? = null,
            voiceCockpitActive: Boolean = false,
            voiceMicMuted: Boolean = false,
            voiceScopeLabel: String? = null,
        ) {
            onStartOrUpdateForTesting?.invoke()
            val intent = Intent(context, AgyntSessionService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SUBTITLE, subtitle)
                putExtra(EXTRA_NEEDS_ATTENTION, needsAttention)
                putExtra(EXTRA_VOICE_COCKPIT_ACTIVE, voiceCockpitActive)
                putExtra(EXTRA_VOICE_MIC_MUTED, voiceMicMuted)
                if (!voiceScopeLabel.isNullOrBlank()) {
                    putExtra(EXTRA_VOICE_SCOPE_LABEL, voiceScopeLabel)
                }
                if (inlineGuard != null) {
                    putExtra(EXTRA_GUARD_REQUEST_ID, inlineGuard.requestId)
                    putExtra(EXTRA_GUARD_HEADLINE, inlineGuard.headline)
                    putExtra(EXTRA_GUARD_SUMMARY, inlineGuard.summary)
                    putExtra(EXTRA_GUARD_SENSITIVE, inlineGuard.isSensitive)
                }
                if (inlineAcpPermission != null) {
                    val safeToolTitle = if (inlineAcpPermission.isRedacted) {
                        inlineAcpPermission.toolTitle
                    } else {
                        SecretRedactor.redact(inlineAcpPermission.toolTitle)
                    }
                    val safeCommandPreview = if (inlineAcpPermission.isRedacted) {
                        inlineAcpPermission.commandPreview
                    } else {
                        SecretRedactor.redact(inlineAcpPermission.commandPreview)
                    }
                    putExtra(EXTRA_ACP_CONVERSATION_ID, inlineAcpPermission.conversationId)
                    putExtra(EXTRA_ACP_REQUEST_ID, inlineAcpPermission.requestId)
                    putExtra(EXTRA_ACP_SESSION_LABEL, inlineAcpPermission.sessionLabel)
                    putExtra(EXTRA_ACP_TOOL_TITLE, safeToolTitle)
                    putExtra(EXTRA_ACP_COMMAND_PREVIEW, safeCommandPreview)
                    putExtra(EXTRA_ACP_IS_REMOTE, inlineAcpPermission.isRemoteHandoff)
                    putExtra(EXTRA_ACP_ALLOW_LEASE, inlineAcpPermission.allowLease)
                    putExtra(EXTRA_ACP_ALREADY_REDACTED, true)
                }
                if (!conversationId.isNullOrBlank()) {
                    putExtra(EXTRA_CONVERSATION_ID, conversationId)
                }
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Throwable) {
                // On strict background launch restrictions, skip silently.
            }
        }

        fun stop(
            context: Context,
            forceCancelNotification: Boolean = false,
        ) {
            val wasRunning = isRunning
            val hadOngoingNotification = ongoingNotificationActive.getAndSet(false)
            isRunning = false
            isVoiceCockpitRunning = false
            if (wasRunning) {
                val intent = Intent(context, AgyntSessionService::class.java).apply {
                    action = ACTION_STOP
                }
                runCatching {
                    context.stopService(intent)
                }
            }
            if (wasRunning || hadOngoingNotification || forceCancelNotification) {
                AgyntNotifications.cancel(context, AgyntNotifications.NOTIF_ID_ONGOING)
            }
        }
    }
}
