package us.snakepit.agynt.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.LocalProotAcpTransport
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.AuthUiState
import us.snakepit.agynt.runtime.BootstrapState

class AgyntViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AgyntApp
    private val runtimeManager = app.runtimeManager
    private val authFlow = app.authFlow

    private val transport = LocalProotAcpTransport(
        runtimeManager = runtimeManager,
        agentName = AgyCliContract.GUEST_AGENT_NAME,
        guestCwd = AgyCliContract.GUEST_WORKSPACE,
    )
    private val sessionController = AcpSessionController(
        transport = transport,
        target = ExecutionTarget.LocalAssistant(AgyCliContract.GUEST_WORKSPACE),
        clientName = "agynt-android",
        clientVersion = BuildConfig.VERSION_NAME,
        scope = viewModelScope,
    )

    val bootstrapState: StateFlow<BootstrapState> = runtimeManager.state
    val authState: StateFlow<AuthUiState> = authFlow.state
    val bootstrapLogs: StateFlow<List<String>> = runtimeManager.logLines
    val sessionState: StateFlow<SessionUiState> = sessionController.state

    private val _disableSeccomp = MutableStateFlow(runtimeManager.disableSeccomp)
    val disableSeccomp: StateFlow<Boolean> = _disableSeccomp.asStateFlow()

    private var autoSessionStarted = false

    init {
        viewModelScope.launch {
            bootstrapState.collect { state ->
                if (state is BootstrapState.Ready && !autoSessionStarted) {
                    autoSessionStarted = true
                    startNewSession()
                }
            }
        }
        initializeOnLaunch()
    }

    fun initializeOnLaunch() {
        viewModelScope.launch {
            runtimeManager.initializeOnLaunch()
        }
    }

    fun startBootstrap() {
        viewModelScope.launch {
            runtimeManager.bootstrap()
        }
    }

    fun setDisableSeccomp(enabled: Boolean) {
        runtimeManager.disableSeccomp = enabled
        _disableSeccomp.value = enabled
    }

    fun startSignIn() {
        authFlow.startLogin()
    }

    fun submitAuthCode(code: String) {
        viewModelScope.launch {
            authFlow.submitCode(code)
        }
    }

    fun cancelSignIn() {
        authFlow.cancel()
    }

    fun refreshRuntimeState() {
        viewModelScope.launch {
            runtimeManager.refreshReadyState()
        }
    }

    fun startNewSession() {
        viewModelScope.launch {
            try {
                if (sessionState.value.transportState !is TransportState.Connected) {
                    sessionController.initialize()
                }
                sessionController.newSession(AgyCliContract.GUEST_WORKSPACE)
            } catch (_: Throwable) {
                // Controller records error state and stderr tail for diagnostics sheet.
            }
        }
    }

    fun sendPrompt(text: String) {
        viewModelScope.launch {
            try {
                if (sessionState.value.transportState !is TransportState.Connected) {
                    sessionController.initialize()
                }
                if (sessionState.value.sessionId == null) {
                    sessionController.newSession(AgyCliContract.GUEST_WORKSPACE)
                }
                sessionController.sendPrompt(text)
            } catch (_: Throwable) {
                // Surfaced in SessionUiState.
            }
        }
    }

    fun cancelTurn() {
        viewModelScope.launch {
            sessionController.cancelTurn()
        }
    }

    fun resolvePermission(requestId: String, decision: PermissionDecision, optionId: String? = null) {
        sessionController.resolvePermission(requestId, decision, optionId)
    }

    fun resolveQuestion(requestId: String, action: String, content: Map<String, JsonElement>) {
        sessionController.resolveQuestion(requestId, action, content)
    }

    fun pruneOldBackups() {
        viewModelScope.launch {
            runtimeManager.pruneOldBackups()
        }
    }

    fun signOut() {
        viewModelScope.launch {
            autoSessionStarted = false
            sessionController.closeSession()
            authFlow.cancel()
            runtimeManager.signOut()
        }
    }

    override fun onCleared() {
        authFlow.cancel()
        super.onCleared()
    }
}
