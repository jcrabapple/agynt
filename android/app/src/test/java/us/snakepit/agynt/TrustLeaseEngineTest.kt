package us.snakepit.agynt

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.AcpPrecheckOutcome
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.PermissionRuleMatcher
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PermissionRuleStore
import us.snakepit.agynt.data.RuleEvaluationOutcome
import us.snakepit.agynt.data.TrustLeaseChoice
import us.snakepit.agynt.data.TrustLeaseEngine
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.InlineAcpPermissionPrompt
import us.snakepit.agynt.service.InlineActionGuardPrompt
import us.snakepit.agynt.voice.VoiceApprovalQueueItem
import us.snakepit.agynt.voice.VoiceApprovalSource
import us.snakepit.agynt.voice.VoiceSupervisionQueue

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class TrustLeaseEngineTest {

    private class FakeAcpTransport : AcpTransport {
        val incoming = MutableSharedFlow<JsonObject>(extraBufferCapacity = 32)
        val sent = mutableListOf<JsonObject>()
        private val _state = MutableStateFlow<TransportState>(TransportState.Connected)
        private val _stderr = MutableStateFlow<List<String>>(emptyList())

        override val state: StateFlow<TransportState> = _state
        override val incomingFrames: SharedFlow<JsonObject> = incoming
        override val stderrTail: StateFlow<List<String>> = _stderr

        override suspend fun connect() {
            _state.value = TransportState.Connected
        }

        override suspend fun send(frame: JsonObject) {
            sent.add(frame)
        }

        override suspend fun disconnect(graceful: Boolean) {
            _state.value = TransportState.Disconnected
        }
    }

    private fun buildPermissionRequestFrame(
        rpcId: Int,
        commandLine: String,
        title: String = "Run Gradle unit tests",
        kind: String = "execute",
    ): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", rpcId)
        put("method", "session/request_permission")
        put(
            "params",
            buildJsonObject {
                put(
                    "toolCall",
                    buildJsonObject {
                        put("toolCallId", "tc_$rpcId")
                        put("title", title)
                        put("kind", kind)
                        put(
                            "rawInput",
                            buildJsonObject {
                                put("CommandLine", commandLine)
                            },
                        )
                    },
                )
                put(
                    "options",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("optionId", "allow_once")
                                put("name", "Allow once")
                                put("kind", "allow_once")
                            },
                        )
                        add(
                            buildJsonObject {
                                put("optionId", "deny")
                                put("name", "Deny")
                                put("kind", "reject_once")
                            },
                        )
                    },
                )
            },
        )
    }

    @Test
    fun rulePrecedenceExpirationHitCountAndRevocationWorkCorrectly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = AgyntDbHelper(context, "test_trust_precedence.db")
        var nowMs = 1_000_000L
        val store = PermissionRuleStore(helper, clockMs = { nowMs })
        try {
            val scope = "acp:host:h1:/srv/agynt"
            val matcher = """{"command_prefix":"./gradlew :app:testDebugUnitTest","workspace_path":"/srv/agynt"}"""
            val args = """{"CommandLine":"./gradlew :app:testDebugUnitTest","workspace_path":"/srv/agynt"}"""

            val allowRule = store.upsertLeaseRule(
                scope = scope,
                toolName = PermissionRuleMatcher.ACP_SHELL_TOOL,
                matcherJson = matcher,
                decision = PermissionRuleRecord.DECISION_ALLOW,
                expiresAt = nowMs + 60_000L,
                scopeKind = PermissionRuleRecord.SCOPE_KIND_PROJECT,
                scopeRef = "agynt",
            )
            assertEquals(0, allowRule.hitCount)

            val hit1 = store.evaluateRule(scope, PermissionRuleMatcher.ACP_SHELL_TOOL, args)
            assertEquals(RuleEvaluationOutcome.ALLOW, hit1.outcome)
            assertEquals(1, hit1.matchedRule?.hitCount)
            assertNotNull(hit1.matchedRule?.lastHitAt)

            val hit2 = store.evaluateRule(scope, PermissionRuleMatcher.ACP_SHELL_TOOL, args)
            assertEquals(RuleEvaluationOutcome.ALLOW, hit2.outcome)
            assertEquals(2, hit2.matchedRule?.hitCount)

            // Add an always_ask rule with broader workspace matcher -> must beat allow!
            val askRule = store.upsertLeaseRule(
                scope = scope,
                toolName = PermissionRuleMatcher.ACP_SHELL_TOOL,
                matcherJson = """{"workspace_path":"/srv/agynt"}""",
                decision = PermissionRuleRecord.DECISION_ALWAYS_ASK,
                expiresAt = null,
                scopeKind = PermissionRuleRecord.SCOPE_KIND_PROJECT,
                scopeRef = "agynt",
            )
            assertEquals(
                RuleEvaluationOutcome.ALWAYS_ASK,
                store.evaluateRule(scope, PermissionRuleMatcher.ACP_SHELL_TOOL, args).outcome,
            )

            // Add a deny guardrail -> must beat both always_ask and allow!
            val denyRule = store.upsertLeaseRule(
                scope = scope,
                toolName = PermissionRuleMatcher.ACP_SHELL_TOOL,
                matcherJson = """{"command_prefix":"./gradlew :app:testDebugUnitTest"}""",
                decision = PermissionRuleRecord.DECISION_DENY,
                expiresAt = null,
                scopeKind = PermissionRuleRecord.SCOPE_KIND_PROJECT,
                scopeRef = "agynt",
            )
            assertEquals(
                RuleEvaluationOutcome.DENY,
                store.evaluateRule(scope, PermissionRuleMatcher.ACP_SHELL_TOOL, args).outcome,
            )

            // Revoke deny & always_ask -> back to allow
            assertTrue(store.deleteRule(denyRule.ruleId))
            assertTrue(store.deleteRule(askRule.ruleId))
            assertEquals(
                RuleEvaluationOutcome.ALLOW,
                store.evaluateRule(scope, PermissionRuleMatcher.ACP_SHELL_TOOL, args).outcome,
            )

            // Advance clock past expiration -> stops matching and prunes automatically
            nowMs += 60_001L
            assertEquals(
                RuleEvaluationOutcome.NONE,
                store.evaluateRule(scope, PermissionRuleMatcher.ACP_SHELL_TOOL, args).outcome,
            )
            assertTrue(store.listActiveRules().isEmpty())
        } finally {
            helper.close()
        }
    }

    @Test
    fun matcherFailsClosedOnMalformedJsonShellChainingAndDestructiveCommands() {
        // Malformed JSON
        assertNull(
            PermissionRuleMatcher.extractAcpMatcherJson(
                kind = "execute",
                title = "Run tests",
                summary = "./gradlew test",
                rawInputJson = "{not valid json",
                workspacePath = "/srv/agynt",
            ),
        )
        assertFalse(
            PermissionRuleMatcher.matches(
                PermissionRuleMatcher.ACP_SHELL_TOOL,
                "{bad",
                """{"CommandLine":"./gradlew test"}""",
            ),
        )
        assertFalse(
            PermissionRuleMatcher.matches(
                PermissionRuleMatcher.ACP_SHELL_TOOL,
                "",
                """{"CommandLine":"./gradlew test"}""",
            ),
        )

        // Shell chaining operators must fail closed both during extraction and matching
        val chainedCommands = listOf(
            "./gradlew test && rm -rf /tmp/x",
            "./gradlew test; echo pwned",
            "./gradlew test | tee out.log",
            "./gradlew $(whoami)",
            "./gradlew test > /tmp/out",
        )
        val safeMatcher = """{"command_prefix":"./gradlew","workspace_path":"/srv/agynt"}"""
        for (cmd in chainedCommands) {
            assertTrue("Should detect shell chaining in: $cmd", PermissionRuleMatcher.containsShellChaining(cmd))
            assertNull(
                PermissionRuleMatcher.extractAcpMatcherJson(
                    kind = "execute",
                    title = "Run",
                    summary = cmd,
                    rawInputJson = """{"CommandLine":"$cmd"}""",
                    workspacePath = "/srv/agynt",
                ),
            )
            assertFalse(
                "Chained command must fail closed against safe prefix lease: $cmd",
                PermissionRuleMatcher.matches(
                    PermissionRuleMatcher.ACP_SHELL_TOOL,
                    safeMatcher,
                    """{"CommandLine":"$cmd","workspace_path":"/srv/agynt"}""",
                ),
            )
        }

        // Destructive commands must fail closed
        val destructiveCommands = listOf(
            "rm -rf build/",
            "git reset --hard HEAD~1",
            "git push --force origin main",
            "sudo apt remove foo",
            "chmod 777 /srv/app",
        )
        for (cmd in destructiveCommands) {
            assertTrue("Should detect destructive command: $cmd", PermissionRuleMatcher.isDestructiveAcpCommand(cmd))
            assertNull(
                PermissionRuleMatcher.extractAcpMatcherJson(
                    kind = "execute",
                    title = "Shell",
                    summary = cmd,
                    rawInputJson = """{"CommandLine":"$cmd"}""",
                    workspacePath = "/srv/agynt",
                ),
            )
        }
    }

    @Test
    fun acpProject24hLeaseAutoApprovesAcrossReconnectsAndChildSessionsAndDenyRejectsImmediately() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = AgyntDbHelper(context, "test_acp_leases.db")
        var nowMs = 5_000_000L
        val store = PermissionRuleStore(helper, clockMs = { nowMs })
        val engine = TrustLeaseEngine(store, clockMs = { nowMs })
        try {
            val cmd = "./gradlew :app:testDebugUnitTest"
            val rawInput = """{"CommandLine":"$cmd"}"""

            // 1. First two Allow once approvals build streak; 3rd prompt suggests 24h lease without auto-creating rule
            val p1 = engine.evaluateAcpPermission(
                sessionKey = "conv_1",
                kind = "execute",
                title = "Run Gradle unit tests",
                summary = cmd,
                rawInputJson = rawInput,
                projectId = "proj_agynt",
                hostId = "host_ws",
                workspacePath = "/srv/agynt",
                projectLabel = "agynt",
            )
            assertEquals(AcpPrecheckOutcome.PROMPT, p1.outcome)
            assertTrue(p1.canGrantLease)
            assertEquals(0, p1.approvalStreakCount)
            assertNull(p1.suggestedLeaseLabel)

            engine.recordAcpDecision(
                sessionKey = "conv_1",
                canonicalToolName = p1.canonicalToolName,
                canonicalMatcherJson = p1.canonicalMatcherJson,
                trustScope = p1.trustScope,
                scopeKind = p1.scopeKind,
                scopeRef = p1.scopeRef,
                canGrantLease = p1.canGrantLease,
                choice = TrustLeaseChoice.ONCE,
            )
            engine.recordAcpDecision(
                sessionKey = "conv_1",
                canonicalToolName = p1.canonicalToolName,
                canonicalMatcherJson = p1.canonicalMatcherJson,
                trustScope = p1.trustScope,
                scopeKind = p1.scopeKind,
                scopeRef = p1.scopeRef,
                canGrantLease = p1.canGrantLease,
                choice = TrustLeaseChoice.ONCE,
            )

            // 3rd prompt must show adaptive graduation suggestion AND must NOT have auto-created any rule
            val p3 = engine.evaluateAcpPermission(
                sessionKey = "conv_1",
                kind = "execute",
                title = "Run Gradle unit tests",
                summary = cmd,
                rawInputJson = rawInput,
                projectId = "proj_agynt",
                hostId = "host_ws",
                workspacePath = "/srv/agynt",
                projectLabel = "agynt",
            )
            assertEquals(AcpPrecheckOutcome.PROMPT, p3.outcome)
            assertEquals(2, p3.approvalStreakCount)
            assertNotNull(p3.suggestedLeaseLabel)
            assertTrue(p3.suggestedLeaseLabel!!.contains("24h lease"))
            assertTrue("Adaptive graduation must never auto-create a rule", store.listActiveRules().isEmpty())

            // 2. User explicitly grants Project · 24h lease
            val changed = engine.recordAcpDecision(
                sessionKey = "conv_1",
                canonicalToolName = p3.canonicalToolName,
                canonicalMatcherJson = p3.canonicalMatcherJson,
                trustScope = p3.trustScope,
                scopeKind = p3.scopeKind,
                scopeRef = p3.scopeRef,
                canGrantLease = p3.canGrantLease,
                choice = TrustLeaseChoice.LEASE_24H,
            )
            assertTrue(changed)

            // 3. Reconnected session / orchestration child session with a NEW AcpSessionController auto-approves without queuing!
            val childTransport = FakeAcpTransport()
            val childCtrl = AcpSessionController(
                transport = childTransport,
                target = ExecutionTarget.RemoteSsh("host_ws", "/srv/agynt"),
                scope = this,
                permissionEvaluator = { perm ->
                    engine.evaluateAcpPermission(
                        sessionKey = "conv_child_99",
                        kind = perm.kind,
                        title = perm.title,
                        summary = perm.summary,
                        rawInputJson = perm.rawInputJson,
                        hostId = "host_ws",
                        workspacePath = "/srv/agynt",
                        projectLabel = "agynt",
                    )
                },
            )
            // Start collectors via initialize handshake response
            val initJob = async { childCtrl.initialize(timeoutMs = 2_000L) }
            delay(50)
            val initReqId = childTransport.sent.first()["id"]!!.jsonPrimitive.content
            childTransport.incoming.emit(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", initReqId)
                    put("result", buildJsonObject { put("protocolVersion", 1) })
                },
            )
            initJob.await()

            // Emit matching permission request on child session -> should auto-approve without ever setting pendingPermission
            childTransport.incoming.emit(buildPermissionRequestFrame(rpcId = 42, commandLine = cmd))
            delay(100)
            assertNull("Leased ACP command must auto-approve without queuing pendingPermission", childCtrl.state.value.pendingPermission)
            val permResp = childTransport.sent.lastOrNull { it["id"] == JsonPrimitive(42) }
            assertNotNull("Expected automatic JSON-RPC permission response", permResp)
            val selectedOpt = permResp!!["result"]!!.jsonObject["outcome"]!!.jsonObject["optionId"]!!.jsonPrimitive.content
            assertEquals("allow_once", selectedOpt)

            // 4. Hard deny guardrail immediately rejects without queuing!
            engine.recordAcpDecision(
                sessionKey = "conv_child_99",
                canonicalToolName = p3.canonicalToolName,
                canonicalMatcherJson = p3.canonicalMatcherJson,
                trustScope = p3.trustScope,
                scopeKind = p3.scopeKind,
                scopeRef = p3.scopeRef,
                canGrantLease = false,
                choice = TrustLeaseChoice.NEVER_ALLOW,
            )
            childTransport.incoming.emit(buildPermissionRequestFrame(rpcId = 43, commandLine = cmd))
            delay(100)
            assertNull("Denied ACP command must auto-reject without queuing pendingPermission", childCtrl.state.value.pendingPermission)
            val denyResp = childTransport.sent.lastOrNull { it["id"] == JsonPrimitive(43) }
            assertNotNull(denyResp)
            val denyOpt = denyResp!!["result"]!!.jsonObject["outcome"]!!.jsonObject["optionId"]!!.jsonPrimitive.content
            assertEquals("deny", denyOpt)

            childCtrl.closeSession()
        } finally {
            helper.close()
        }
    }

    @Test
    fun mcpActionGuardSavesTargetScoped24hLeaseTracksStreakEnforcesDenyAndBlocksMandatoryOneTimeTools() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = AgyntDbHelper(context, "test_mcp_leases.db")
        var nowMs = 9_000_000L
        val store = PermissionRuleStore(helper, clockMs = { nowMs })
        val engine = TrustLeaseEngine(store, clockMs = { nowMs })
        val scope = AgyntApp.MCP_RULE_SCOPE
        val broker = ActionGuardBroker(
            hasAllowRuleForCall = { t, a -> engine.hasMcpAllowRule(scope, t, a) },
            saveAllowRuleForCall = { t, a -> engine.saveMcpScopedLease24h(scope, t, a) },
            isInteractiveUiAvailable = { true },
            hasDenyRuleForCall = { t, a -> engine.hasMcpDenyRule(scope, t, a) },
            saveDenyRuleForCall = { t, a -> engine.saveMcpDenyGuardrail(scope, t, a) },
            hasSessionAllowForCall = { t, a -> engine.hasMcpSessionAllow(scope, t, a) },
            saveSessionAllowForCall = { t, a -> engine.saveMcpSessionAllow(scope, t, a) },
            getApprovalStreakForCall = { t, a -> engine.getMcpApprovalStreak(scope, t, a) },
            recordAllowOnceForCall = { t, a -> engine.recordMcpAllowOnce(scope, t, a) },
        )
        try {
            val urlArgs = """{"url":"https://docs.example.com/guide"}"""
            val otherUrlArgs = """{"url":"https://other.example.org/page"}"""

            // Two Allow once approvals -> third prompt shows adaptive graduation banner
            repeat(2) {
                val job = async {
                    broker.requestApproval("intent_open_url", "Open link", "Open docs.example.com", urlArgs)
                }
                delay(30)
                val pending = broker.pendingGuard.value!!
                assertEquals(it, pending.approvalStreakCount)
                assertNull(pending.suggestedLeaseLabel)
                broker.resolve(pending.requestId, ActionGuardDecision.ALLOW_ONCE)
                assertEquals(ActionGuardDecision.ALLOW_ONCE, job.await())
            }

            // 3rd prompt surfaces graduation suggestion and grants 24h target-scoped lease on ALLOW_ALWAYS
            val job3 = async {
                broker.requestApproval("intent_open_url", "Open link", "Open docs.example.com", urlArgs)
            }
            delay(30)
            val pending3 = broker.pendingGuard.value!!
            assertEquals(2, pending3.approvalStreakCount)
            assertNotNull(pending3.suggestedLeaseLabel)
            broker.resolve(pending3.requestId, ActionGuardDecision.ALLOW_ALWAYS)
            assertEquals(ActionGuardDecision.ALLOW_ALWAYS, job3.await())

            // Verify stored rule is target-scoped (NOT `{}`) and expires in 24h
            val rules = store.listActiveRules(scope)
            assertEquals(1, rules.size)
            assertEquals("""{"domain":"docs.example.com"}""", rules[0].matcherJson)
            assertEquals(nowMs + TrustLeaseEngine.LEASE_DURATION_24H_MS, rules[0].expiresAt)

            // Same domain auto-approves without prompting; different domain still prompts!
            assertEquals(
                ActionGuardDecision.ALLOW_ALWAYS,
                broker.requestApproval("intent_open_url", "Open link", "Open docs.example.com/other", """{"url":"https://docs.example.com/other"}"""),
            )
            assertNull(broker.pendingGuard.value)

            val otherJob = async {
                broker.requestApproval("intent_open_url", "Open link", "Open other.example.org", otherUrlArgs)
            }
            delay(30)
            val otherPending = broker.pendingGuard.value
            assertNotNull("Different domain must still prompt", otherPending)
            // User chooses Never allow -> creates deny guardrail
            broker.resolve(otherPending!!.requestId, ActionGuardDecision.DENY_NEVER)
            assertEquals(ActionGuardDecision.DENY, otherJob.await())

            // Subsequent call to denied domain rejects immediately without queuing!
            assertEquals(
                ActionGuardDecision.DENY,
                broker.requestApproval("intent_open_url", "Open link", "Open other.example.org", otherUrlArgs),
            )
            assertNull(broker.pendingGuard.value)

            // Mandatory one-time tools must NEVER save leases or show graduation
            val mandatoryTools = listOf(
                "screen_tap", "screen_type", "screen_scroll",
                "app_launch", "ui_recipe_run", "screen_execute_batch",
            )
            for (tool in mandatoryTools) {
                val mJob = async {
                    broker.requestApproval(tool, "Tap UI", "Tap button", """{"text":"OK"}""")
                }
                delay(20)
                val mPending = broker.pendingGuard.value!!
                assertFalse("Mandatory tool $tool must hide lease options", mPending.canGrantLease)
                assertFalse("Mandatory tool $tool must disable allowAlways", mPending.allowAlways)
                assertNull(mPending.suggestedLeaseLabel)
                broker.resolve(mPending.requestId, ActionGuardDecision.ALLOW_ALWAYS)
                assertEquals(ActionGuardDecision.ALLOW_ONCE, mJob.await())
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun voiceSupervisionQueueSkipsAutoApprovedLeasedItemsAndNotificationsOfferTrust24hOnlyWhenEligible() {
        val queue = VoiceSupervisionQueue()
        val leasedSafe = VoiceApprovalQueueItem(
            key = "acp:c1:r1",
            source = VoiceApprovalSource.FOREGROUND_ACP,
            conversationId = "c1",
            requestId = "r1",
            sessionLabel = "agynt",
            toolTitle = "Run Gradle tests",
            commandPreview = "./gradlew test",
            isDestructive = false,
            isMandatoryOneTime = false,
            isRemoteHandoff = false,
            isAutoApprovedByLease = true,
        )
        val unleasedSafe = VoiceSupervisionQueue.createAcpPermissionItem(
            conversationId = "c1",
            requestId = "r2",
            sessionLabel = "agynt",
            toolTitle = "Run lint",
            commandPreview = "./gradlew lint",
            isRemoteHandoff = false,
        )
        val destructiveEvenIfFlagged = leasedSafe.copy(
            key = "acp:c1:r3",
            requestId = "r3",
            commandPreview = "rm -rf build",
            isDestructive = true,
            isAutoApprovedByLease = true,
        )
        val snapshot = queue.sync(listOf(leasedSafe, unleasedSafe, destructiveEvenIfFlagged))
        assertEquals(listOf("acp:c1:r2", "acp:c1:r3"), snapshot.map { it.key })

        // Notifications: eligible shows Deny / Trust 24h / Allow once; ineligible hides Trust 24h
        val context = ApplicationProvider.getApplicationContext<Context>()
        val eligibleNotif = AgyntNotifications.buildAcpApprovalNotification(
            context = context,
            prompt = InlineAcpPermissionPrompt(
                conversationId = "c1",
                requestId = "r2",
                sessionLabel = "agynt",
                toolTitle = "Run Gradle tests",
                commandPreview = "./gradlew test",
                allowLease = true,
            ),
        )
        assertEquals(listOf("Deny", "Trust 24h", "Allow once"), eligibleNotif.actions.map { it.title.toString() })

        val destructiveNotif = AgyntNotifications.buildAcpApprovalNotification(
            context = context,
            prompt = InlineAcpPermissionPrompt(
                conversationId = "c1",
                requestId = "r3",
                sessionLabel = "agynt",
                toolTitle = "Delete directory",
                commandPreview = "rm -rf build",
                allowLease = false,
            ),
        )
        assertEquals(listOf("Deny", "Allow once"), destructiveNotif.actions.map { it.title.toString() })

        val sensitiveGuardNotif = AgyntNotifications.buildOngoingNotification(
            context = context,
            title = "Agynt",
            subtitle = "Approval needed",
            needsAttention = true,
            inlineGuard = InlineActionGuardPrompt(
                requestId = "g1",
                headline = "Tap button",
                summary = "Tap OK",
                isSensitive = true,
            ),
        )
        assertEquals(listOf("Deny", "Allow once"), sensitiveGuardNotif.actions.map { it.title.toString() })

        val safeGuardNotif = AgyntNotifications.buildOngoingNotification(
            context = context,
            title = "Agynt",
            subtitle = "Approval needed",
            needsAttention = true,
            inlineGuard = InlineActionGuardPrompt(
                requestId = "g2",
                headline = "Open URL",
                summary = "Open docs.example.com",
                isSensitive = false,
            ),
        )
        assertEquals(listOf("Deny", "Trust 24h", "Allow once"), safeGuardNotif.actions.map { it.title.toString() })
    }
}
