package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.AcpRpcException
import us.snakepit.agynt.acp.ChatErrorMapper
import us.snakepit.agynt.acp.ChatRecoveryAction
import us.snakepit.agynt.acp.ChatRecoveryCategory
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.data.ConversationRecord
import java.io.IOException
import java.net.SocketTimeoutException

class ChatErrorMapperTest {

    @Test
    fun mapsJschAuthFailureToPlainLanguageAndOpenProjects() {
        val state = ChatErrorMapper.mapRecoveryError(
            throwable = IOException("SSH ACP connect failed: com.jcraft.jsch.JSchException: Auth fail"),
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hasDraft = true,
        )

        assertEquals(ChatRecoveryCategory.SSH_CONFIG, state.category)
        assertEquals("SSH authentication failed", state.title)
        assertEquals(ChatRecoveryAction.OPEN_PROJECTS, state.primaryAction)
        assertFalse(state.summary.contains("JSchException"))
        assertTrue(state.summary.contains("Your draft is safe below."))
        assertTrue(state.technicalDetail.orEmpty().contains("Auth fail"))
    }

    @Test
    fun mapsSshReconnectExhaustedWithDraftAndBackgroundSwitch() {
        val state = ChatErrorMapper.forSshReconnectExhausted(
            lastError = IOException("Remote agy acp disconnected (exit 255): Broken pipe"),
            hasDraft = true,
            canSwitchToBackground = true,
        )

        assertEquals(ChatRecoveryCategory.SSH_DISCONNECTED, state.category)
        assertEquals("SSH connection lost", state.title)
        assertEquals("Auto-reconnect stopped after 3 tries. Your draft is safe below.", state.summary)
        assertEquals(ChatRecoveryAction.RECONNECT, state.primaryAction)
        assertEquals(ChatRecoveryAction.RETRY_SEND, state.secondaryAction)
        assertEquals(ChatRecoveryAction.SWITCH_TO_BACKGROUND, state.tertiaryAction)
        assertTrue(state.technicalDetail.orEmpty().contains("exit 255"))
    }

    @Test
    fun mapsSshReconnectExhaustedWithoutDraftOffersSwitchToBackgroundAsSecondary() {
        val state = ChatErrorMapper.forSshReconnectExhausted(
            lastError = SocketTimeoutException("connect timed out"),
            hasDraft = false,
            canSwitchToBackground = true,
        )

        assertEquals(ChatRecoveryAction.RECONNECT, state.primaryAction)
        assertEquals(ChatRecoveryAction.SWITCH_TO_BACKGROUND, state.secondaryAction)
        assertNull(state.tertiaryAction)
        assertFalse(state.summary.contains("SocketTimeoutException"))
    }

    @Test
    fun mapsExit127ToMissingAgyCliGuidance() {
        val state = ChatErrorMapper.mapRecoveryError(
            rawMessage = "Remote agy acp disconnected (exit 127): agy: command not found",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hasDraft = true,
        )

        assertEquals(ChatRecoveryCategory.SSH_CONFIG, state.category)
        assertEquals("agy CLI not found on host", state.title)
        assertEquals(ChatRecoveryAction.OPEN_PROJECTS, state.primaryAction)
        assertFalse(state.summary.contains("exit 127"))
    }

    @Test
    fun mapsLocalAndCloudFailuresWithRetryActionAndSecretRedaction() {
        val local = ChatErrorMapper.mapRecoveryError(
            throwable = IOException("proot exited with token Bearer sk-secret-1234567890"),
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            hasDraft = true,
        )
        assertEquals(ChatRecoveryCategory.LOCAL_RUNTIME, local.category)
        assertEquals(ChatRecoveryAction.RETRY_SEND, local.primaryAction)
        assertFalse(local.technicalDetail.orEmpty().contains("sk-secret-1234567890"))

        val cloud = ChatErrorMapper.mapRecoveryError(
            throwable = SocketTimeoutException("Read timed out"),
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            hasDraft = true,
        )
        assertEquals(ChatRecoveryCategory.CLOUD_ERROR, cloud.category)
        assertEquals(ChatRecoveryAction.RETRY_SEND, cloud.primaryAction)
        assertTrue(cloud.summary.contains("Your draft is safe below."))
    }

    @Test
    fun mapsMidTurnDisconnectAndRpcErrorsToPlainLanguageNotice() {
        val sshDisconnect = ChatErrorMapper.mapMidTurnError(
            throwable = IOException("Remote agy acp disconnected (exit 137)"),
            target = ExecutionTarget.RemoteSsh("host1", "/repo"),
        )
        assertEquals("Connection lost mid-reply.", sshDisconnect.summary)
        assertEquals("reconnect", sshDisconnect.recoveryAction)
        assertNotNull(sshDisconnect.technicalDetail)

        val rpcFailure = ChatErrorMapper.mapMidTurnError(
            throwable = AcpRpcException(-32603, "Internal server error"),
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
        )
        assertEquals("The assistant returned an error before finishing.", rpcFailure.summary)
        assertEquals("resend", rpcFailure.recoveryAction)
        assertFalse(rpcFailure.summary.contains("-32603"))
    }

    @Test
    fun mapsRemoteFilesErrorsWithoutRawExceptions() {
        val authErr = ChatErrorMapper.mapRemoteFilesError(IOException("JSchException: Auth fail"))
        assertTrue(authErr.contains("authentication failed", ignoreCase = true))
        assertFalse(authErr.contains("JSchException"))

        val timeoutErr = ChatErrorMapper.mapRemoteFilesError(SocketTimeoutException("timed out"))
        assertTrue(timeoutErr.contains("Timed out"))
    }
}
