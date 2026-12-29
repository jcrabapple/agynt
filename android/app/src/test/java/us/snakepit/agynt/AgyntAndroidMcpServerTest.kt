package us.snakepit.agynt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.AgyntAndroidMcpServer
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry

class AgyntAndroidMcpServerTest {

    private class FakeBackend : PhoneToolBackend {
        val calls = mutableListOf<String>()
        override fun deviceStatus(): String { calls.add("device_status"); return "battery=95%" }
        override fun notesSearch(query: String): String { calls.add("notes_search:$query"); return "MEMORY.md:1: coffee" }
        override fun notesAppend(relativePath: String, content: String): String { calls.add("notes_append:$relativePath"); return "appended" }
        override fun remindersList(includeFired: Boolean): String = "none"
        override fun remindersCreate(title: String, notes: String, triggerAtMs: Long): String { calls.add("reminders_create:$title"); return "created" }
        override fun shareInboxList(limit: Int): String { calls.add("share_inbox_list:$limit"); return "item1" }
        override fun clipboardRead(): String = "clip"
        override fun clipboardWrite(text: String): String { calls.add("clipboard_write:$text"); return "copied" }
        override fun calendarListEvents(daysAhead: Int): String = "event1"
        override fun calendarCreateEvent(title: String, startMs: Long, endMs: Long, description: String): String { calls.add("calendar_create:$title"); return "event-created" }
        override fun openUrl(url: String): String { calls.add("open_url:$url"); return "opened" }
        override fun composeEmail(to: String, subject: String, body: String): String = "draft-email"
        override fun composeSms(to: String, body: String): String = "draft-sms"
        override fun postNotification(title: String, body: String): String = "notified"
        override fun remoteHostsList(): String = "workstation"
        override fun dispatchRemoteTask(hostId: String, workspacePath: String, prompt: String, background: Boolean): String = "dispatched:$hostId:$workspacePath"
        var nodes: Map<String, UiNodeSummary> = emptyMap()
        override fun screenReadTree(maxNodes: Int): String { calls.add("screen_read_tree:$maxNodes"); return "window_package: com.example.app" }
        override fun screenDescribeNode(nodeId: String): UiNodeSummary? = nodes[nodeId]
        override fun screenTap(nodeId: String): String { calls.add("screen_tap:$nodeId"); return "tapped:$nodeId" }
        override fun screenType(nodeId: String, text: String): String { calls.add("screen_type:$nodeId"); return "typed:$nodeId" }
        override fun screenScroll(direction: ScrollDirection): String { calls.add("screen_scroll:${direction.name}"); return "scrolled:${direction.name}" }
        override fun appLaunch(packageName: String): String { calls.add("app_launch:$packageName"); return "launched:$packageName" }
    }

    @Test
    fun enforcesAuthFiltersGroupsRunsTier1AndGatesTier2Actions() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val allowRules = mutableSetOf<String>()
        val backend = FakeBackend()
        var enabledGroups = setOf(
            PhoneToolGroup.DEVICE_AND_NOTES,
            PhoneToolGroup.CALENDAR,
            PhoneToolGroup.ANDROID_INTENTS,
        )
        val broker = ActionGuardBroker(
            hasAllowRule = { it in allowRules },
            saveAllowRule = { allowRules.add(it) },
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { enabledGroups },
            actionGuardBroker = broker,
        )
        val server = AgyntAndroidMcpServer(registry, serverVersion = "0.1.0", scope = scope)
        val client = OkHttpClient()
        val json = Json { ignoreUnknownKeys = true }
        val mediaType = "application/json; charset=utf-8".toMediaType()

        server.start()
        try {
            // 401 on missing / wrong token
            client.newCall(
                Request.Builder()
                    .url(server.serverUrl)
                    .post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""".toRequestBody(mediaType))
                    .build(),
            ).execute().use { assertEquals(401, it.code) }

            client.newCall(
                Request.Builder()
                    .url(server.serverUrl)
                    .header("Authorization", "Bearer wrong-token")
                    .post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""".toRequestBody(mediaType))
                    .build(),
            ).execute().use { assertEquals(401, it.code) }

            // 405 on GET /mcp
            client.newCall(
                Request.Builder()
                    .url(server.serverUrl)
                    .header("Authorization", "Bearer ${server.bearerToken}")
                    .get()
                    .build(),
            ).execute().use { assertEquals(405, it.code) }

            fun rpc(id: Int, method: String, params: JsonObject = buildJsonObject {}): JsonObject {
                val payload = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("method", method)
                    put("params", params)
                }.toString()
                return client.newCall(
                    Request.Builder()
                        .url(server.serverUrl)
                        .header("Authorization", "Bearer ${server.bearerToken}")
                        .post(payload.toRequestBody(mediaType))
                        .build(),
                ).execute().use { resp ->
                    assertEquals(200, resp.code)
                    json.parseToJsonElement(resp.body.string()).jsonObject
                }
            }

            // initialize + tools/list filtered by enabled groups
            val initRes = rpc(1, "initialize", buildJsonObject { put("protocolVersion", "2025-03-26") })
            assertEquals("agynt-android", initRes["result"]!!.jsonObject["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

            val listRes = rpc(2, "tools/list")
            val toolNames = listRes["result"]!!.jsonObject["tools"]!!.jsonArray
                .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            assertTrue("device_status" in toolNames)
            assertTrue("calendar_create_event" in toolNames)
            assertFalse("clipboard_read" in toolNames)

            // Tier 1 tools execute directly without approval
            val devRes = rpc(3, "tools/call", buildJsonObject { put("name", "device_status"); put("arguments", buildJsonObject {}) })
            assertFalse(devRes["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            val noteRes = rpc(4, "tools/call", buildJsonObject {
                put("name", "notes_append")
                put("arguments", buildJsonObject { put("relative_path", "MEMORY.md"); put("content", "Likes espresso") })
            })
            assertFalse(noteRes["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            val remRes = rpc(5, "tools/call", buildJsonObject {
                put("name", "reminders_create")
                put("arguments", buildJsonObject { put("title", "Stretch"); put("delay_minutes", 15) })
            })
            assertFalse(remRes["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            val shrRes = rpc(6, "tools/call", buildJsonObject {
                put("name", "share_inbox_list")
                put("arguments", buildJsonObject { put("limit", 5) })
            })
            assertFalse(shrRes["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertTrue("device_status" in backend.calls)
            assertTrue("notes_append:MEMORY.md" in backend.calls)
            assertTrue("reminders_create:Stretch" in backend.calls)
            assertTrue("share_inbox_list:5" in backend.calls)

            // intent_open_url rejects javascript: and file:// schemes
            val jsUrlRes = rpc(7, "tools/call", buildJsonObject {
                put("name", "intent_open_url")
                put("arguments", buildJsonObject { put("url", "javascript:alert(1)") })
            })
            assertTrue(jsUrlRes["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            val fileUrlRes = rpc(8, "tools/call", buildJsonObject {
                put("name", "intent_open_url")
                put("arguments", buildJsonObject { put("url", "file:///etc/passwd") })
            })
            assertTrue(fileUrlRes["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)

            // Tier 2 calendar_create_event: DENY
            val deniedCall = async(Dispatchers.IO) {
                rpc(9, "tools/call", buildJsonObject {
                    put("name", "calendar_create_event")
                    put("arguments", buildJsonObject {
                        put("title", "Dentist")
                        put("start_iso", "2026-12-30T14:00:00Z")
                    })
                })
            }
            val g1 = waitForPending(broker)
            broker.resolve(g1.requestId, ActionGuardDecision.DENY)
            assertTrue(deniedCall.await()["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertTrue(backend.calls.none { it.startsWith("calendar_create:") })

            // Tier 2 calendar_create_event: ALLOW_ONCE (no rule saved)
            val onceCall = async(Dispatchers.IO) {
                rpc(10, "tools/call", buildJsonObject {
                    put("name", "calendar_create_event")
                    put("arguments", buildJsonObject {
                        put("title", "Coffee")
                        put("start_iso", "2026-12-30T15:00:00Z")
                    })
                })
            }
            val g2 = waitForPending(broker)
            broker.resolve(g2.requestId, ActionGuardDecision.ALLOW_ONCE)
            assertFalse(onceCall.await()["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertFalse("calendar_create_event" in allowRules)

            // Tier 2 calendar_create_event: ALLOW_ALWAYS (persists rule, second call auto-allows)
            val alwaysCall = async(Dispatchers.IO) {
                rpc(11, "tools/call", buildJsonObject {
                    put("name", "calendar_create_event")
                    put("arguments", buildJsonObject {
                        put("title", "Sync")
                        put("start_iso", "2026-12-30T16:00:00Z")
                    })
                })
            }
            val g3 = waitForPending(broker)
            broker.resolve(g3.requestId, ActionGuardDecision.ALLOW_ALWAYS)
            assertFalse(alwaysCall.await()["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertTrue("calendar_create_event" in allowRules)

            val autoCall = rpc(12, "tools/call", buildJsonObject {
                put("name", "calendar_create_event")
                put("arguments", buildJsonObject {
                    put("title", "Walk")
                    put("start_iso", "2026-12-30T17:00:00Z")
                })
            })
            assertFalse(autoCall["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertEquals(3, backend.calls.count { it.startsWith("calendar_create:") })
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun deniesWithoutBlockingWhenInteractiveUiUnavailableUnlessSavedRuleExists() = runBlocking {
        val allowRules = mutableSetOf("calendar_create_event")
        val broker = ActionGuardBroker(
            hasAllowRule = { it in allowRules },
            saveAllowRule = { allowRules.add(it) },
            isInteractiveUiAvailable = { false },
        )

        val denied = broker.requestApproval(
            toolName = "notification_post",
            headline = "Post notification",
            summary = "Background test",
            rawArgsJson = "{}",
        )
        assertEquals(ActionGuardDecision.DENY, denied)

        val allowed = broker.requestApproval(
            toolName = "calendar_create_event",
            headline = "Create event",
            summary = "Saved rule test",
            rawArgsJson = "{}",
        )
        assertEquals(ActionGuardDecision.ALLOW_ALWAYS, allowed)
    }

    @Test
    fun enforcesTier3OptInSensitivityAndPasswordMasking() = runBlocking {
        val allowRules = mutableSetOf("screen_tap", "screen_type")
        val backend = FakeBackend().apply {
            nodes = mapOf(
                "n1" to UiNodeSummary("n1", "android.widget.Button", "Next", "", "com.example.reader", true, false, false, false, "[0,0][100,100]"),
                "n2" to UiNodeSummary("n2", "android.widget.Button", "Confirm Payment", "", "com.example.shop", true, false, false, false, "[0,100][100,200]"),
                "n3" to UiNodeSummary("n3", "android.widget.EditText", "", "Password", "com.example.login", true, true, false, true, "[0,200][300,300]"),
            )
        }
        val broker = ActionGuardBroker(
            hasAllowRule = { it in allowRules },
            saveAllowRule = { allowRules.add(it) },
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = broker,
        )

        // Read tree executes directly when opt-in group is enabled
        val tree = registry.callTool("screen_read_tree", buildJsonObject { put("max_nodes", 40) })
        assertFalse(tree.isError)
        assertTrue("screen_read_tree:40" in backend.calls)

        // Benign tap may reuse saved rule
        val benignTap = registry.callTool("screen_tap", buildJsonObject { put("node_id", "n1") })
        assertFalse(benignTap.isError)
        assertTrue("screen_tap:n1" in backend.calls)

        // Sensitive payment tap ignores saved allow rule and marks pending guard sensitive
        val paymentJob = async(Dispatchers.IO) {
            registry.callTool("screen_tap", buildJsonObject { put("node_id", "n2") })
        }
        val payGuard = waitForPending(broker)
        assertTrue(payGuard.isSensitive)
        assertTrue(payGuard.summary.contains("Payment"))
        broker.resolve(payGuard.requestId, ActionGuardDecision.ALLOW_ALWAYS)
        assertFalse(paymentJob.await().isError)
        assertTrue("screen_tap:n2" in backend.calls)

        // Password field masks typed secret in summary and rawArgsJson and ignores saved rule
        val pwJob = async(Dispatchers.IO) {
            registry.callTool(
                "screen_type",
                buildJsonObject {
                    put("node_id", "n3")
                    put("text", "SuperSecret123!")
                },
            )
        }
        val pwGuard = waitForPending(broker)
        assertTrue(pwGuard.isSensitive)
        assertFalse(pwGuard.summary.contains("SuperSecret123!"))
        assertFalse(pwGuard.rawArgsJson.contains("SuperSecret123!"))
        assertTrue(pwGuard.summary.contains("[PASSWORD]"))
        broker.resolve(pwGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
        assertFalse(pwJob.await().isError)

        // Invalid scroll direction & invalid package name are rejected before approval
        val badScroll = registry.callTool("screen_scroll", buildJsonObject { put("direction", "diagonal") })
        assertTrue(badScroll.isError)
        val badPkg = registry.callTool("app_launch", buildJsonObject { put("package_name", "com.evil;rm -rf /") })
        assertTrue(badPkg.isError)
        val validScroll = async(Dispatchers.IO) {
            registry.callTool("screen_scroll", buildJsonObject { put("direction", "down") })
        }
        val scrollGuard = waitForPending(broker)
        broker.resolve(scrollGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
        assertFalse(validScroll.await().isError)
        assertTrue("screen_scroll:DOWN" in backend.calls)
    }

    @Test
    fun formatsActionGuardsAndSavedAllowRuleNamesInPlainLanguage() = runBlocking {
        val backend = FakeBackend().apply {
            nodes = mapOf(
                "n_confirm" to UiNodeSummary("n_confirm", "android.widget.Button", "Confirm Payment", "", "com.example.shop", true, false, false, false, "[0,0][100,100]"),
            )
        }
        val broker = ActionGuardBroker(hasAllowRule = { false }, saveAllowRule = {})
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { PhoneToolGroup.entries.toSet() },
            actionGuardBroker = broker,
            zoneIdProvider = { java.time.ZoneId.of("America/New_York") },
        )

        // Calendar event formats UTC ISO timestamp in local timezone (America/New_York EDT = UTC-4 -> 3:30 PM)
        val startIso = "2026-05-14T19:30:00Z"
        val calJob = async(Dispatchers.IO) {
            registry.callTool(
                "calendar_create_event",
                buildJsonObject {
                    put("title", "Design Sync")
                    put("start_iso", startIso)
                },
            )
        }
        val calGuard = waitForPending(broker)
        assertTrue("Expected local time in summary: ${calGuard.summary}", calGuard.summary.contains("3:30 PM"))
        assertFalse("Should not expose raw ISO UTC string: ${calGuard.summary}", calGuard.summary.contains(startIso))
        broker.resolve(calGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
        assertFalse(calJob.await().isError)

        // Remote dispatch uses plain mode label without ACP or agy server jargon
        val dispatchJob = async(Dispatchers.IO) {
            registry.callTool(
                "dispatch_remote_task",
                buildJsonObject {
                    put("host_id", "devbox")
                    put("workspace_path", "~/repo")
                    put("prompt", "Run tests")
                    put("background", false)
                },
            )
        }
        val dispatchGuard = waitForPending(broker)
        assertTrue(dispatchGuard.summary.contains("Live interactive"))
        assertFalse(dispatchGuard.summary.contains("ACP"))
        assertFalse(dispatchGuard.summary.contains("agy server"))
        broker.resolve(dispatchGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
        assertFalse(dispatchJob.await().isError)

        // Screen tap hides raw node ID and package name
        val tapJob = async(Dispatchers.IO) {
            registry.callTool("screen_tap", buildJsonObject { put("node_id", "n_confirm") })
        }
        val tapGuard = waitForPending(broker)
        assertTrue(tapGuard.summary.contains("Confirm Payment"))
        assertFalse(tapGuard.summary.contains("n_confirm"))
        assertFalse(tapGuard.summary.contains("com.example.shop"))
        broker.resolve(tapGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
        assertFalse(tapJob.await().isError)

        // Human-readable display names for Saved Allow Rules
        assertEquals("Create calendar event", PhoneToolRegistry.displayNameForTool("calendar_create_event"))
        assertEquals("Tap on screen", PhoneToolRegistry.displayNameForTool("screen_tap"))
        assertEquals("Start remote project task", PhoneToolRegistry.displayNameForTool("dispatch_remote_task"))
    }

    private suspend fun waitForPending(broker: ActionGuardBroker): us.snakepit.agynt.mcp.PendingActionGuard {
        repeat(50) {
            broker.pendingGuard.value?.let { return it }
            delay(20)
        }
        error("Timed out waiting for pending Action Guard")
    }
}
