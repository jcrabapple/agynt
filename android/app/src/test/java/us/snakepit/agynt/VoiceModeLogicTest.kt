package us.snakepit.agynt

import android.media.AudioDeviceInfo
import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.AvailableCommand
import us.snakepit.agynt.ui.applySlashCommand
import us.snakepit.agynt.ui.filterSlashCommands
import us.snakepit.agynt.ui.resolveVoiceStatusLabel
import us.snakepit.agynt.voice.VoiceAudioRouteResolver
import us.snakepit.agynt.voice.VoiceBriefingItem
import us.snakepit.agynt.voice.VoiceBriefingQueue
import us.snakepit.agynt.voice.VoiceCockpitMediaAction
import us.snakepit.agynt.voice.VoiceCockpitResolvedMediaAction
import us.snakepit.agynt.voice.VoiceCommandParser
import us.snakepit.agynt.voice.VoiceDescriptor
import us.snakepit.agynt.voice.VoiceErrorMapper
import us.snakepit.agynt.voice.VoiceIntent
import us.snakepit.agynt.voice.VoiceLabelFormatter
import us.snakepit.agynt.voice.VoiceMediaButtonMapper
import us.snakepit.agynt.voice.VoiceModePhase
import us.snakepit.agynt.voice.VoiceModeUiState
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryMode
import us.snakepit.agynt.voice.VoiceRetryPolicy
import us.snakepit.agynt.voice.VoiceSpeechFormatter
import us.snakepit.agynt.voice.VoiceSupervisionQueue
import us.snakepit.agynt.voice.VoiceTurnAction
import us.snakepit.agynt.voice.VoiceTurnCoordinator
import java.util.Locale

class VoiceModeLogicTest {

    @Test
    fun formatsMarkdownIntoCleanSpokenText() {
        val md = "## Summary\nHere is **bold** `code` and [a link](https://example.com).\n```bash\nls -la\n```"
        val spoken = VoiceSpeechFormatter.toSpokenText(md)
        assertFalse(spoken.contains("##"))
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("```"))
        assertTrue(spoken.contains("bold"))
        assertTrue(spoken.contains("a link"))
        assertTrue(spoken.contains("Code details are in the chat."))

        assertEquals(
            "I've added the code in the chat.",
            VoiceSpeechFormatter.toSpokenText("```kt\nprintln(1)\n```"),
        )
    }

    @Test
    fun parsesVoiceIntentsAndNegatedApprovalsSafely() {
        assertEquals(
            VoiceIntent.EndCall,
            VoiceCommandParser.parseUtterance("Goodbye!", hasPendingPermission = false, isTurnActive = false),
        )
        assertEquals(
            VoiceIntent.StopTurn,
            VoiceCommandParser.parseUtterance("stop", hasPendingPermission = false, isTurnActive = true),
        )
        assertEquals(
            VoiceIntent.PermissionDecision("deny"),
            VoiceCommandParser.parseUtterance("don't allow that", hasPendingPermission = true, isTurnActive = true),
        )
        assertEquals(
            VoiceIntent.PermissionDecision("allow_rule"),
            VoiceCommandParser.parseUtterance("always allow", hasPendingPermission = true, isTurnActive = true),
        )
        assertEquals(
            VoiceIntent.PermissionDecision("allow_once"),
            VoiceCommandParser.parseUtterance("go ahead", hasPendingPermission = true, isTurnActive = true),
        )
        assertEquals(
            VoiceIntent.PromptText("Check my notes"),
            VoiceCommandParser.parseUtterance("Check my notes", hasPendingPermission = false, isTurnActive = false),
        )
        assertTrue(VoiceCommandParser.isDestructiveCommand("sudo rm -rf /tmp/foo"))
        assertFalse(VoiceCommandParser.isDestructiveCommand("git status"))
    }

    @Test
    fun mapsPermissionErrorToOpenSettingsAction() {
        val permBanner = VoiceErrorMapper.toRecoveryBanner(
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
            VoiceRecoveryMode.VOICE,
        )
        assertEquals(VoiceRecoveryAction.OPEN_SETTINGS, permBanner.action)

        val retryBanner = VoiceErrorMapper.toRecoveryBanner(
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            VoiceRecoveryMode.DICTATE,
        )
        assertEquals(VoiceRecoveryAction.RETRY, retryBanner.action)
    }

    @Test
    fun buildsPermissionDeniedBannerForRationaleAndPermanentDenial() {
        val retryBanner = VoiceErrorMapper.toPermissionDeniedBanner(permanentlyDenied = false)
        assertEquals(VoiceRecoveryAction.RETRY, retryBanner.action)
        assertEquals("Retry", retryBanner.actionLabel)

        val settingsBanner = VoiceErrorMapper.toPermissionDeniedBanner(permanentlyDenied = true)
        assertEquals(VoiceRecoveryAction.OPEN_SETTINGS, settingsBanner.action)
        assertEquals("Open Settings", settingsBanner.actionLabel)
    }

    @Test
    fun computesExponentialBackoffCappedAtThreeRetries() {
        assertEquals(1_000L, VoiceRetryPolicy.nextBackoffDelayMs(1))
        assertEquals(2_000L, VoiceRetryPolicy.nextBackoffDelayMs(2))
        assertEquals(4_000L, VoiceRetryPolicy.nextBackoffDelayMs(3))
        assertNull(VoiceRetryPolicy.nextBackoffDelayMs(4))
        assertNull(VoiceRetryPolicy.nextBackoffDelayMs(0))
    }

    @Test
    fun formatsDistinctVoiceLabelsWithCountryTierAndDeduplication() {
        val options = VoiceLabelFormatter.formatOptions(
            voices = listOf(
                VoiceDescriptor("en-us-x-sfg-local", Locale.US, isNetwork = false),
                VoiceDescriptor("en-us-x-tpf-local", Locale.US, isNetwork = false),
                VoiceDescriptor("en-us-x-sfg-network", Locale.US, isNetwork = true),
                VoiceDescriptor("en-gb-x-rjs-local", Locale.UK, isNetwork = false),
                VoiceDescriptor("en-US-language", Locale.US, isNetwork = false),
                VoiceDescriptor("en_US_default", Locale.US, isNetwork = false),
            ),
            displayLocale = Locale.US,
        )

        assertEquals(6, options.size)
        assertEquals(6, options.map { it.displayName }.toSet().size)
        assertEquals("English (United States) · SFG · Local", options[0].displayName)
        assertEquals("English (United States) · TPF · Local", options[1].displayName)
        assertEquals("English (United States) · SFG · Network", options[2].displayName)
        assertEquals("English (United Kingdom) · RJS · Local", options[3].displayName)
        assertEquals("English (United States) · Local #1", options[4].displayName)
        assertEquals("English (United States) · Local #2", options[5].displayName)
    }

    @Test
    fun resolvesTurnTransitionsWithoutStrandingInProcessing() {
        // Approval takes precedence even if session status is still streaming
        assertEquals(
            VoiceTurnAction.KeepWorking("Waiting for your approval..."),
            VoiceTurnCoordinator.resolve(
                status = "streaming",
                needsApproval = true,
                wasStreamingForVoice = true,
                isEngineProcessing = true,
                lastAssistantId = null,
                lastAssistantText = null,
                lastSpokenMessageId = null,
            ),
        )

        // Error resumes listening
        assertEquals(
            VoiceTurnAction.ResumeListening,
            VoiceTurnCoordinator.resolve(
                status = "error",
                needsApproval = false,
                wasStreamingForVoice = true,
                isEngineProcessing = true,
                lastAssistantId = null,
                lastAssistantText = null,
                lastSpokenMessageId = null,
            ),
        )

        // Cancelled turn (idle with no new assistant message) resumes listening
        assertEquals(
            VoiceTurnAction.ResumeListening,
            VoiceTurnCoordinator.resolve(
                status = "idle",
                needsApproval = false,
                wasStreamingForVoice = true,
                isEngineProcessing = true,
                lastAssistantId = "m1",
                lastAssistantText = "Previous reply",
                lastSpokenMessageId = "m1",
            ),
        )

        // Empty assistant reply resumes listening
        assertEquals(
            VoiceTurnAction.ResumeListening,
            VoiceTurnCoordinator.resolve(
                status = "idle",
                needsApproval = false,
                wasStreamingForVoice = true,
                isEngineProcessing = true,
                lastAssistantId = "m2",
                lastAssistantText = "   ",
                lastSpokenMessageId = "m1",
            ),
        )

        // Normal new assistant reply speaks
        assertEquals(
            VoiceTurnAction.Speak("m3", "You have two meetings."),
            VoiceTurnCoordinator.resolve(
                status = "idle",
                needsApproval = false,
                wasStreamingForVoice = true,
                isEngineProcessing = true,
                lastAssistantId = "m3",
                lastAssistantText = "You have two meetings.",
                lastSpokenMessageId = "m1",
            ),
        )
    }

    @Test
    fun mergesDictationTextCleanly() {
        assertEquals("check my calendar", VoiceSpeechFormatter.mergeDictationText("", "check my calendar"))
        assertEquals("Draft: check my calendar", VoiceSpeechFormatter.mergeDictationText("Draft:", "check my calendar"))
        assertEquals("Line 1\ncheck my calendar", VoiceSpeechFormatter.mergeDictationText("Line 1\n", "check my calendar"))
        assertEquals("Keep me", VoiceSpeechFormatter.mergeDictationText("Keep me", "   "))
    }

    @Test
    fun filtersAndAppliesSlashCommands() {
        val commands = listOf(
            AvailableCommand("plan", "Create a step-by-step plan"),
            AvailableCommand("review", "Review current changes"),
            AvailableCommand("memory", "Inspect workspace memory"),
        )
        assertEquals(3, filterSlashCommands("/", commands).size)
        assertEquals(listOf("plan"), filterSlashCommands("/pl", commands).map { it.name })
        assertEquals(listOf("memory"), filterSlashCommands("/workspace", commands).map { it.name })
        assertTrue(filterSlashCommands("/plan already has args", commands).isEmpty())
        assertTrue(filterSlashCommands("hello /plan", commands).isEmpty())

        assertEquals("/plan ", applySlashCommand(commands[0]))
        assertEquals("/review ", applySlashCommand(AvailableCommand("/review", "Review")))
    }

    @Test
    fun parsesBriefingVoiceIntentsWithoutHijackingNormalChatOrPermissions() {
        // ReadBriefings works even when not currently in briefing mode
        assertEquals(
            VoiceIntent.ReadBriefings,
            VoiceCommandParser.parseUtterance("Read my inbox", hasPendingPermission = false, isTurnActive = false),
        )
        assertEquals(
            VoiceIntent.ReadBriefings,
            VoiceCommandParser.parseUtterance("play briefings", hasPendingPermission = false, isTurnActive = false),
        )

        // Triage commands trigger when briefing queue is active
        assertEquals(
            VoiceIntent.NextBriefing,
            VoiceCommandParser.parseUtterance("next", hasPendingPermission = false, isTurnActive = false, isBriefingActive = true),
        )
        assertEquals(
            VoiceIntent.SkipBriefing,
            VoiceCommandParser.parseUtterance("skip", hasPendingPermission = false, isTurnActive = false, isBriefingActive = true),
        )
        assertEquals(
            VoiceIntent.MarkBriefingRead,
            VoiceCommandParser.parseUtterance("mark read", hasPendingPermission = false, isTurnActive = false, isBriefingActive = true),
        )
        assertEquals(
            VoiceIntent.FollowUpBriefing,
            VoiceCommandParser.parseUtterance("follow up", hasPendingPermission = false, isTurnActive = false, isBriefingActive = true),
        )

        // Outside briefing mode, triage words stay regular prompts
        assertEquals(
            VoiceIntent.PromptText("next"),
            VoiceCommandParser.parseUtterance("next", hasPendingPermission = false, isTurnActive = false, isBriefingActive = false),
        )
        assertEquals(
            VoiceIntent.PromptText("skip"),
            VoiceCommandParser.parseUtterance("skip", hasPendingPermission = false, isTurnActive = false, isBriefingActive = false),
        )
        assertEquals(
            VoiceIntent.PromptText("mark read"),
            VoiceCommandParser.parseUtterance("mark read", hasPendingPermission = false, isTurnActive = false, isBriefingActive = false),
        )
        assertEquals(
            VoiceIntent.PromptText("follow up"),
            VoiceCommandParser.parseUtterance("follow up", hasPendingPermission = false, isTurnActive = false, isBriefingActive = false),
        )

        // EndCall and pending permission approvals still take precedence during briefings
        assertEquals(
            VoiceIntent.EndCall,
            VoiceCommandParser.parseUtterance("goodbye", hasPendingPermission = false, isTurnActive = false, isBriefingActive = true),
        )
        assertEquals(
            VoiceIntent.PermissionDecision("deny"),
            VoiceCommandParser.parseUtterance("no", hasPendingPermission = true, isTurnActive = false, isBriefingActive = true),
        )
    }

    @Test
    fun transitionsBriefingQueueAcrossStartSkipMarkReadAndFollowUp() {
        val items = listOf(
            VoiceBriefingItem(
                itemId = "b1",
                title = "Morning Repo Digest",
                summaryMarkdown = "**Three PRs** merged overnight in `agynt-core`.",
                spokenSummary = VoiceSpeechFormatter.toSpokenText("**Three PRs** merged overnight in `agynt-core`."),
            ),
            VoiceBriefingItem(
                itemId = "b2",
                title = "CI Alert",
                summaryMarkdown = "Build #42 passed.",
                spokenSummary = VoiceSpeechFormatter.toSpokenText("Build #42 passed."),
                conversationId = "conv_ci_42",
            ),
            VoiceBriefingItem(
                itemId = "b3",
                title = "Calendar Check",
                summaryMarkdown = "Standup at 10 AM.",
                spokenSummary = VoiceSpeechFormatter.toSpokenText("Standup at 10 AM."),
            ),
        )

        assertNull(VoiceBriefingQueue.start(emptyList()))

        val started = VoiceBriefingQueue.start(items)
        assertTrue(started != null && started.isActive)
        assertEquals(1, started!!.displayPosition)
        assertEquals(3, started.totalCount)
        assertEquals("b1", started.currentItem?.itemId)

        val spoken = VoiceBriefingQueue.formatSpokenBriefing(started.currentItem!!, started.displayPosition, started.totalCount)
        assertTrue(spoken.startsWith("Briefing 1 of 3: Morning Repo Digest."))
        assertTrue(spoken.contains("Three PRs merged overnight in agynt-core."))
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("`"))

        // Starting from a specific item moves it to the front without dropping unread items
        val reordered = VoiceBriefingQueue.start(items, startItemId = "b2")
        assertEquals(listOf("b2", "b1", "b3"), reordered?.items?.map { it.itemId })

        // Mark read returns item ID and advances
        val (markedId, afterMark) = VoiceBriefingQueue.markCurrentReadAndAdvance(started)
        assertEquals("b1", markedId)
        assertEquals("b2", afterMark?.currentItem?.itemId)
        assertEquals(2, afterMark?.displayPosition)

        // Skip advances to item 3
        val afterSkip = VoiceBriefingQueue.skipCurrent(afterMark)
        assertEquals("b3", afterSkip?.currentItem?.itemId)
        assertEquals(3, afterSkip?.displayPosition)
        assertFalse(afterSkip!!.hasNext)

        // Next past last item ends queue
        assertNull(VoiceBriefingQueue.advanceNext(afterSkip))

        // Follow up returns current item and clears queue
        val (followUpItem, afterFollowUp) = VoiceBriefingQueue.followUpCurrent(afterMark)
        assertEquals("b2", followUpItem?.itemId)
        assertEquals("conv_ci_42", followUpItem?.conversationId)
        assertNull(afterFollowUp)
    }

    @Test
    fun resolvesPlaybackOnlyStatusLabelWithoutMutedAlert() {
        val playbackSpeaking = VoiceModeUiState(
            isActive = true,
            isPlaybackOnly = true,
            micMuted = true,
            phase = VoiceModePhase.SPEAKING,
        )
        assertEquals("Speaking", resolveVoiceStatusLabel(playbackSpeaking))

        val playbackBetweenItems = playbackSpeaking.copy(phase = VoiceModePhase.LISTENING)
        assertEquals("Ready", resolveVoiceStatusLabel(playbackBetweenItems))

        val playbackIdle = playbackSpeaking.copy(phase = VoiceModePhase.IDLE)
        assertEquals("Ready", resolveVoiceStatusLabel(playbackIdle))

        val playbackError = playbackSpeaking.copy(errorMessage = VoiceErrorMapper.TTS_SPEAK_FAILED_MESSAGE)
        assertEquals("Error", resolveVoiceStatusLabel(playbackError))

        // Interactive voice mode with manual mute still reports Muted
        val interactiveMuted = VoiceModeUiState(
            isActive = true,
            isPlaybackOnly = false,
            micMuted = true,
            phase = VoiceModePhase.LISTENING,
        )
        assertEquals("Muted", resolveVoiceStatusLabel(interactiveMuted))

        val interactiveListening = interactiveMuted.copy(micMuted = false)
        assertEquals("Listening", resolveVoiceStatusLabel(interactiveListening))
    }

    @Test
    fun parsesCrossSessionVoiceCockpitIntents() {
        assertEquals(
            VoiceIntent.ListActiveSessions,
            VoiceCommandParser.parseUtterance("What is running?", hasPendingPermission = false, isTurnActive = false),
        )
        assertEquals(
            VoiceIntent.ListActiveSessions,
            VoiceCommandParser.parseUtterance("list active sessions", hasPendingPermission = false, isTurnActive = false),
        )
        assertEquals(
            VoiceIntent.SwitchSessionFocus("cloud agent"),
            VoiceCommandParser.parseUtterance("switch to Cloud Agent", hasPendingPermission = false, isTurnActive = false),
        )
        assertEquals(
            VoiceIntent.SwitchSessionFocus("prod ssh"),
            VoiceCommandParser.parseUtterance("focus on prod-ssh", hasPendingPermission = false, isTurnActive = false),
        )
        assertEquals(
            VoiceIntent.NextQueuedApproval,
            VoiceCommandParser.parseUtterance("next approval", hasPendingPermission = true, isTurnActive = false),
        )
        assertEquals(
            VoiceIntent.NextQueuedApproval,
            VoiceCommandParser.parseUtterance("skip", hasPendingPermission = true, isTurnActive = false),
        )
        // Without a pending approval, "skip" remains a regular prompt
        assertEquals(
            VoiceIntent.PromptText("skip"),
            VoiceCommandParser.parseUtterance("skip", hasPendingPermission = false, isTurnActive = false),
        )
    }

    @Test
    fun emitsSpeakApprovalOncePerQueuedApprovalInTurnCoordinator() {
        val prompt = "Cloud Agent asks to run pytest tests/auth. Say allow once or deny."
        assertEquals(
            VoiceTurnAction.SpeakApproval("bg_acp:conv_1:req_1", prompt),
            VoiceTurnCoordinator.resolve(
                status = "idle",
                needsApproval = true,
                wasStreamingForVoice = false,
                isEngineProcessing = false,
                lastAssistantId = null,
                lastAssistantText = null,
                lastSpokenMessageId = null,
                activeApprovalKey = "bg_acp:conv_1:req_1",
                activeApprovalPrompt = prompt,
                lastSpokenApprovalKey = null,
            ),
        )
        // Same approval key should not repeat the spoken prompt
        assertEquals(
            VoiceTurnAction.KeepWorking("Waiting for your approval..."),
            VoiceTurnCoordinator.resolve(
                status = "idle",
                needsApproval = true,
                wasStreamingForVoice = false,
                isEngineProcessing = false,
                lastAssistantId = null,
                lastAssistantText = null,
                lastSpokenMessageId = null,
                activeApprovalKey = "bg_acp:conv_1:req_1",
                activeApprovalPrompt = prompt,
                lastSpokenApprovalKey = "bg_acp:conv_1:req_1",
            ),
        )
    }

    @Test
    fun queuesCrossSessionApprovalsRedactsSecretsAndFlagsHighRiskItems() {
        val queue = VoiceSupervisionQueue()

        val safeRemote = VoiceSupervisionQueue.createAcpPermissionItem(
            conversationId = "conv_cloud_1",
            requestId = "req_1",
            sessionLabel = "Cloud Agent · api-refactor",
            toolTitle = "Run pytest",
            commandPreview = "pytest tests/auth/ --token ghp_1234567890abcdefghijklmnopqrstuv",
            isRemoteHandoff = true,
        )
        val destructiveRemote = VoiceSupervisionQueue.createAcpPermissionItem(
            conversationId = "conv_ssh_1",
            requestId = "req_2",
            sessionLabel = "Remote · prod-ssh",
            toolTitle = "Shell command",
            commandPreview = "sudo rm -rf /var/tmp/build",
            isRemoteHandoff = true,
        )
        val mandatoryGuard = VoiceSupervisionQueue.createActionGuardItem(
            conversationId = "conv_local_1",
            requestId = "guard_1",
            sessionLabel = "Phone · Local",
            toolName = "screen_tap",
            headline = "Tap checkout button",
            summary = "Tap Confirm payment on screen",
            isSensitive = true,
        )

        // Secret redaction
        assertFalse(safeRemote.commandPreview.contains("ghp_1234567890"))
        assertFalse(safeRemote.requiresOnScreenConfirmation)
        // High-risk guardrails
        assertTrue(destructiveRemote.requiresOnScreenConfirmation)
        assertTrue(mandatoryGuard.requiresOnScreenConfirmation)

        // Spoken prompts redact secrets and reflect on-screen confirmation requirement
        val safePrompt = VoiceSupervisionQueue.formatSpokenApprovalPrompt(safeRemote)
        assertTrue(safePrompt.contains("Say allow once or deny"))
        assertFalse(safePrompt.contains("ghp_1234567890"))
        val guardPrompt = VoiceSupervisionQueue.formatSpokenApprovalPrompt(mandatoryGuard)
        assertTrue(guardPrompt.contains("On-screen confirmation is required"))

        // FIFO ordering and skipToNext rotation
        queue.sync(listOf(safeRemote, destructiveRemote, mandatoryGuard))
        assertEquals(safeRemote.key, queue.activeItem()?.key)
        assertEquals(destructiveRemote.key, queue.skipToNext()?.key)
        assertEquals(mandatoryGuard.key, queue.skipToNext()?.key)
        assertEquals(safeRemote.key, queue.skipToNext()?.key)

        // Removing an item preserves remaining FIFO order
        queue.sync(listOf(destructiveRemote, mandatoryGuard))
        assertEquals(listOf(destructiveRemote.key, mandatoryGuard.key), queue.snapshot().map { it.key })
    }

    @Test
    fun mapsEarbudMediaButtonsAndAudioRoutesAccurately() {
        // PLAY_PAUSE interrupts TTS while speaking, otherwise toggles mic mute
        assertEquals(
            VoiceCockpitResolvedMediaAction.INTERRUPT_TTS,
            VoiceMediaButtonMapper.resolve(
                action = VoiceCockpitMediaAction.PLAY_PAUSE,
                isSpeaking = true,
                hasPendingApproval = false,
                hasQueuedBriefing = false,
            ),
        )
        assertEquals(
            VoiceCockpitResolvedMediaAction.TOGGLE_MIC_MUTE,
            VoiceMediaButtonMapper.resolve(
                action = VoiceCockpitMediaAction.PLAY_PAUSE,
                isSpeaking = false,
                hasPendingApproval = false,
                hasQueuedBriefing = false,
            ),
        )

        // NEXT approves active pending item, or advances to next queued event / briefing
        assertEquals(
            VoiceCockpitResolvedMediaAction.APPROVE_ACTIVE,
            VoiceMediaButtonMapper.resolve(
                action = VoiceCockpitMediaAction.NEXT,
                isSpeaking = false,
                hasPendingApproval = true,
                hasQueuedBriefing = false,
            ),
        )
        assertEquals(
            VoiceCockpitResolvedMediaAction.NEXT_QUEUED_EVENT,
            VoiceMediaButtonMapper.resolve(
                action = VoiceCockpitMediaAction.NEXT,
                isSpeaking = false,
                hasPendingApproval = false,
                hasQueuedBriefing = true,
            ),
        )

        // PREVIOUS denies pending approval
        assertEquals(
            VoiceCockpitResolvedMediaAction.DENY_ACTIVE,
            VoiceMediaButtonMapper.resolve(
                action = VoiceCockpitMediaAction.PREVIOUS,
                isSpeaking = false,
                hasPendingApproval = true,
                hasQueuedBriefing = false,
            ),
        )

        // STOP interrupts TTS if speaking, otherwise ends voice mode
        assertEquals(
            VoiceCockpitResolvedMediaAction.INTERRUPT_TTS,
            VoiceMediaButtonMapper.resolve(
                action = VoiceCockpitMediaAction.STOP,
                isSpeaking = true,
                hasPendingApproval = false,
                hasQueuedBriefing = false,
            ),
        )
        assertEquals(
            VoiceCockpitResolvedMediaAction.END_VOICE_MODE,
            VoiceMediaButtonMapper.resolve(
                action = VoiceCockpitMediaAction.STOP,
                isSpeaking = false,
                hasPendingApproval = false,
                hasQueuedBriefing = false,
            ),
        )

        // Audio route resolution
        assertEquals("Earbuds" to true, VoiceAudioRouteResolver.resolve(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)))
        assertEquals("Earbuds" to true, VoiceAudioRouteResolver.resolve(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)))
        assertEquals("Headphones" to false, VoiceAudioRouteResolver.resolve(listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET)))
        assertEquals("Phone" to false, VoiceAudioRouteResolver.resolve(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
    }
}
