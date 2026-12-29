package us.snakepit.agynt

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.AvailableCommand
import us.snakepit.agynt.ui.applySlashCommand
import us.snakepit.agynt.ui.filterSlashCommands
import us.snakepit.agynt.voice.VoiceCommandParser
import us.snakepit.agynt.voice.VoiceErrorMapper
import us.snakepit.agynt.voice.VoiceIntent
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryMode
import us.snakepit.agynt.voice.VoiceSpeechFormatter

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
