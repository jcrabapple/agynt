package us.snakepit.agynt

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.AvailableCommand
import us.snakepit.agynt.ui.applySlashCommand
import us.snakepit.agynt.ui.filterSlashCommands
import us.snakepit.agynt.voice.VoiceCommandParser
import us.snakepit.agynt.voice.VoiceDescriptor
import us.snakepit.agynt.voice.VoiceErrorMapper
import us.snakepit.agynt.voice.VoiceIntent
import us.snakepit.agynt.voice.VoiceLabelFormatter
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryMode
import us.snakepit.agynt.voice.VoiceRetryPolicy
import us.snakepit.agynt.voice.VoiceSpeechFormatter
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
}
