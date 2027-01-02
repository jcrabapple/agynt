package us.snakepit.agynt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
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
import us.snakepit.agynt.accessibility.SemanticNodeLocator
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.accessibility.UiRecipeActionType
import us.snakepit.agynt.accessibility.UiRecipeStep
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.AgyntAndroidMcpServer
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.Socket

class AgyntAndroidMcpServerTest {

    private class FakeBackend : PhoneToolBackend {
        val calls = mutableListOf<String>()
        override fun deviceStatus(): String { calls.add("device_status"); return "battery=95%" }
        override fun notesSearch(query: String): String { calls.add("notes_search:$query"); return "MEMORY.md:1: coffee" }
        override fun notesAppend(relativePath: String, content: String): String { calls.add("notes_append:$relativePath"); return "appended" }
        override fun remindersList(includeFired: Boolean): String = "none"
        override fun remindersCreate(title: String, notes: String, triggerAtMs: Long): String { calls.add("reminders_create:$title"); return "created" }
        override fun shareInboxList(limit: Int): String { calls.add("share_inbox_list:$limit"); return "item1" }
        override fun shareInboxList(limit: Int, unconsumedOnly: Boolean): String {
            calls.add(if (unconsumedOnly) "share_inbox_list:$limit:unconsumed" else "share_inbox_list:$limit")
            return "item1"
        }
        override fun clipboardRead(): String { calls.add("clipboard_read"); return "clip" }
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
        var recipes: Map<String, UiRecipe> = emptyMap()
        override fun screenReadTree(maxNodes: Int): String { calls.add("screen_read_tree:$maxNodes"); return "window_package: com.example.app" }
        override fun screenDescribeNode(nodeId: String): UiNodeSummary? = nodes[nodeId]
        override fun screenTap(nodeId: String): String { calls.add("screen_tap:$nodeId"); return "tapped:$nodeId" }
        override fun screenType(nodeId: String, text: String): String { calls.add("screen_type:$nodeId"); return "typed:$nodeId" }
        override fun screenScroll(direction: ScrollDirection): String { calls.add("screen_scroll:${direction.name}"); return "scrolled:${direction.name}" }
        override fun appLaunch(packageName: String): String { calls.add("app_launch:$packageName"); return "launched:$packageName" }
        override fun getUiRecipe(idOrName: String): UiRecipe? = recipes[idOrName]
        override fun screenTapSemanticNode(locator: SemanticNodeLocator): String {
            calls.add("screen_tap_semantic:${locator.packageName}:${locator.text}")
            return "tapped_semantic:${locator.text}"
        }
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
            val shrRes = rpc(5, "tools/call", buildJsonObject {
                put("name", "share_inbox_list")
                put("arguments", buildJsonObject { put("limit", 5) })
            })
            assertFalse(shrRes["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            val shrUnconsumedRes = rpc(51, "tools/call", buildJsonObject {
                put("name", "share_inbox_list")
                put("arguments", buildJsonObject { put("limit", 5); put("unconsumed_only", true) })
            })
            assertFalse(shrUnconsumedRes["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertTrue("device_status" in backend.calls)
            assertTrue("notes_append:MEMORY.md" in backend.calls)
            assertTrue("share_inbox_list:5" in backend.calls)
            assertTrue("share_inbox_list:5:unconsumed" in backend.calls)

            // reminders_create requires Action Guard approval (SEC-05)
            val remDeniedJob = async(Dispatchers.IO) {
                rpc(6, "tools/call", buildJsonObject {
                    put("name", "reminders_create")
                    put("arguments", buildJsonObject { put("title", "Blocked"); put("delay_minutes", 15) })
                })
            }
            val remDenyGuard = waitForPending(broker)
            broker.resolve(remDenyGuard.requestId, ActionGuardDecision.DENY)
            assertTrue(remDeniedJob.await()["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertFalse("reminders_create:Blocked" in backend.calls)

            val remAllowJob = async(Dispatchers.IO) {
                rpc(7, "tools/call", buildJsonObject {
                    put("name", "reminders_create")
                    put("arguments", buildJsonObject { put("title", "Stretch"); put("delay_minutes", 15) })
                })
            }
            val remAllowGuard = waitForPending(broker)
            broker.resolve(remAllowGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
            assertFalse(remAllowJob.await()["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertTrue("reminders_create:Stretch" in backend.calls)

            // notes_append targeting SOUL.md or personas/* requires one-time Action Guard approval (SEC-05)
            val soulDeniedJob = async(Dispatchers.IO) {
                rpc(8, "tools/call", buildJsonObject {
                    put("name", "notes_append")
                    put("arguments", buildJsonObject { put("relative_path", "SOUL.md"); put("content", "Injected prompt") })
                })
            }
            val soulGuard = waitForPending(broker)
            assertTrue(soulGuard.isSensitive)
            broker.resolve(soulGuard.requestId, ActionGuardDecision.DENY)
            assertTrue(soulDeniedJob.await()["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertFalse("notes_append:SOUL.md" in backend.calls)

            val traversalNoteRes = rpc(9, "tools/call", buildJsonObject {
                put("name", "notes_append")
                put("arguments", buildJsonObject { put("relative_path", "../escape.md"); put("content", "nope") })
            })
            assertTrue(traversalNoteRes["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)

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
        val allowRules = mutableSetOf("screen_tap", "screen_type", "screen_scroll", "app_launch")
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

        // ARCH-12: Even benign Tier 3 tap MUST ignore saved allow rules and require per-action approval
        val benignTapJob = async(Dispatchers.IO) {
            registry.callTool("screen_tap", buildJsonObject { put("node_id", "n1") })
        }
        val benignGuard = waitForPending(broker)
        assertTrue("Tier 3 tap must enforce one-time approval (isSensitive=true)", benignGuard.isSensitive)
        broker.resolve(benignGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
        assertFalse(benignTapJob.await().isError)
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
        assertTrue("Tier 3 scroll must enforce one-time approval", scrollGuard.isSensitive)
        broker.resolve(scrollGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
        assertFalse(validScroll.await().isError)
        assertTrue("screen_scroll:DOWN" in backend.calls)

        // app_launch must also ignore saved rules and enforce one-time approval
        val launchJob = async(Dispatchers.IO) {
            registry.callTool("app_launch", buildJsonObject { put("package_name", "com.example.reader") })
        }
        val launchGuard = waitForPending(broker)
        assertTrue("Tier 3 app_launch must enforce one-time approval", launchGuard.isSensitive)
        broker.resolve(launchGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
        assertFalse(launchJob.await().isError)
        assertTrue("app_launch:com.example.reader" in backend.calls)
    }

    @Test
    fun rejectsExcessiveHeaderCountAndHeaderBytesWith431() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = newTestServer(scope)
        server.start()
        try {
            // Reproducer: 1,500 distinct headers (~182 KiB) without Authorization
            val reproducer = buildString {
                append("POST /mcp HTTP/1.1\r\n")
                append("Host: 127.0.0.1:${server.port}\r\n")
                for (i in 0 until 1500) {
                    append("X-Test-Header-").append(i).append(": ").append("A".repeat(100)).append("\r\n")
                }
                append("\r\n")
            }
            assertTrue(
                "Expected 431 for 1500 headers",
                sendRawHttpRequest(server.port, reproducer).startsWith("HTTP/1.1 431 Request Header Fields Too Large"),
            )

            // Header count just over MAX_HEADER_COUNT (65 headers)
            val tooManyHeaders = buildString {
                append("POST /mcp HTTP/1.1\r\n")
                for (i in 0..AgyntAndroidMcpServer.MAX_HEADER_COUNT) {
                    append("X-H-").append(i).append(": v\r\n")
                }
                append("\r\n")
            }
            assertTrue(
                "Expected 431 for ${AgyntAndroidMcpServer.MAX_HEADER_COUNT + 1} headers",
                sendRawHttpRequest(server.port, tooManyHeaders).startsWith("HTTP/1.1 431 Request Header Fields Too Large"),
            )

            // Cumulative header bytes over MAX_HEADER_BYTES across a few headers
            val tooManyHeaderBytes = buildString {
                append("POST /mcp HTTP/1.1\r\n")
                for (i in 0 until 4) {
                    append("X-Big-").append(i).append(": ").append("B".repeat(9 * 1024)).append("\r\n")
                }
                append("\r\n")
            }
            assertTrue(
                "Expected 431 for >32 KiB cumulative headers",
                sendRawHttpRequest(server.port, tooManyHeaderBytes).startsWith("HTTP/1.1 431 Request Header Fields Too Large"),
            )

            // Single header line over MAX_HEADER_BYTES
            val singleGiantHeader = buildString {
                append("POST /mcp HTTP/1.1\r\n")
                append("X-Giant: ").append("C".repeat(40 * 1024)).append("\r\n")
                append("\r\n")
            }
            assertTrue(
                "Expected 431 for single >32 KiB header",
                sendRawHttpRequest(server.port, singleGiantHeader).startsWith("HTTP/1.1 431 Request Header Fields Too Large"),
            )

            // Valid authenticated request with mixed-case headers still succeeds
            val pingBody = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
            val validReq = buildString {
                append("POST /mcp HTTP/1.1\r\n")
                append("Host: 127.0.0.1:${server.port}\r\n")
                append("aUtHoRiZaTiOn: Bearer ${server.bearerToken}\r\n")
                append("cOnTeNt-LeNgTh: ${pingBody.toByteArray(Charsets.UTF_8).size}\r\n")
                append("\r\n")
                append(pingBody)
            }
            assertTrue(
                "Expected 200 for valid mixed-case headers",
                sendRawHttpRequest(server.port, validReq).startsWith("HTTP/1.1 200 OK"),
            )
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun rejectsUnauthenticatedAndNotFoundRequestsBeforeReadingBody() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = newTestServer(scope)
        server.start()
        try {
            // Unauthenticated POST advertising 10 MiB body without sending any body bytes:
            // must immediately return 401 without waiting for or allocating the body.
            val unauthHugeBody = buildString {
                append("POST /mcp HTTP/1.1\r\n")
                append("Host: 127.0.0.1:${server.port}\r\n")
                append("Content-Length: ${10 * 1024 * 1024}\r\n")
                append("\r\n")
            }
            assertTrue(
                "Expected immediate 401 before reading oversized body",
                sendRawHttpRequest(server.port, unauthHugeBody).startsWith("HTTP/1.1 401 Unauthorized"),
            )

            // Wrong path advertising 10 MiB body without sending body bytes:
            // must immediately return 404 before reading body or checking auth.
            val wrongPathHugeBody = buildString {
                append("POST /wrong HTTP/1.1\r\n")
                append("Host: 127.0.0.1:${server.port}\r\n")
                append("Content-Length: ${10 * 1024 * 1024}\r\n")
                append("\r\n")
            }
            assertTrue(
                "Expected immediate 404 before reading oversized body",
                sendRawHttpRequest(server.port, wrongPathHugeBody).startsWith("HTTP/1.1 404 Not Found"),
            )

            // Authenticated POST advertising 10 MiB body still gets 413 Payload Too Large.
            val authHugeBody = buildString {
                append("POST /mcp HTTP/1.1\r\n")
                append("Host: 127.0.0.1:${server.port}\r\n")
                append("Authorization: Bearer ${server.bearerToken}\r\n")
                append("Content-Length: ${10 * 1024 * 1024}\r\n")
                append("\r\n")
            }
            assertTrue(
                "Expected 413 for authenticated oversized body",
                sendRawHttpRequest(server.port, authHugeBody).startsWith("HTTP/1.1 413 Payload Too Large"),
            )
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun capsConcurrentConnectionsAndReleasesPermits() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = newTestServer(scope)
        server.start()
        val heldSockets = mutableListOf<Socket>()
        try {
            repeat(AgyntAndroidMcpServer.MAX_CONCURRENT_CONNECTIONS) {
                val s = Socket("127.0.0.1", server.port)
                s.getOutputStream().write("POST /mcp".toByteArray(Charsets.ISO_8859_1))
                s.getOutputStream().flush()
                heldSockets.add(s)
            }

            // Wait until all MAX_CONCURRENT_CONNECTIONS permits are occupied and the next connection gets 503.
            var saw503 = false
            repeat(50) {
                val resp = sendRawHttpRequest(
                    server.port,
                    "GET /mcp HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\n\r\n",
                )
                if (resp.startsWith("HTTP/1.1 503 Service Unavailable")) {
                    saw503 = true
                    return@repeat
                }
                delay(20)
            }
            assertTrue("Expected 503 Service Unavailable when concurrency limit is saturated", saw503)

            // Release all held connections and verify permits are returned cleanly.
            heldSockets.forEach { runCatching { it.close() } }
            heldSockets.clear()

            val pingBody = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
            val validReq = buildString {
                append("POST /mcp HTTP/1.1\r\n")
                append("Host: 127.0.0.1:${server.port}\r\n")
                append("Authorization: Bearer ${server.bearerToken}\r\n")
                append("Content-Length: ${pingBody.toByteArray(Charsets.UTF_8).size}\r\n")
                append("\r\n")
                append(pingBody)
            }
            var recovered = false
            repeat(50) {
                val resp = sendRawHttpRequest(server.port, validReq)
                if (resp.startsWith("HTTP/1.1 200 OK")) {
                    recovered = true
                    return@repeat
                }
                delay(20)
            }
            assertTrue("Expected server to recover with 200 OK after permits are released", recovered)
        } finally {
            heldSockets.forEach { runCatching { it.close() } }
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun timesOutSlowPreAuthConnectionsAndReleasesPermit() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = newTestServer(
            scope = scope,
            maxConcurrentConnections = 1,
            preAuthReadTimeoutMs = 200,
        )
        server.start()
        try {
            // Open an idle connection that never sends a request head; server must time out and close it.
            Socket("127.0.0.1", server.port).use { idle ->
                idle.soTimeout = 3_000
                val firstByte = idle.getInputStream().read()
                assertEquals(-1, firstByte)
            }

            // Permit must be released so the next authenticated request succeeds.
            val pingBody = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
            val validReq = buildString {
                append("POST /mcp HTTP/1.1\r\n")
                append("Host: 127.0.0.1:${server.port}\r\n")
                append("Authorization: Bearer ${server.bearerToken}\r\n")
                append("Content-Length: ${pingBody.toByteArray(Charsets.UTF_8).size}\r\n")
                append("\r\n")
                append(pingBody)
            }
            var recovered = false
            repeat(50) {
                val resp = sendRawHttpRequest(server.port, validReq)
                if (resp.startsWith("HTTP/1.1 200 OK")) {
                    recovered = true
                    return@repeat
                }
                delay(20)
            }
            assertTrue("Expected 200 OK after slow pre-auth connection timed out", recovered)
        } finally {
            server.stop()
            scope.cancel()
        }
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

    private fun newTestServer(
        scope: CoroutineScope,
        maxConcurrentConnections: Int = AgyntAndroidMcpServer.MAX_CONCURRENT_CONNECTIONS,
        preAuthReadTimeoutMs: Int = AgyntAndroidMcpServer.PRE_AUTH_READ_TIMEOUT_MS,
    ): AgyntAndroidMcpServer {
        val backend = FakeBackend()
        val broker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.DEVICE_AND_NOTES) },
            actionGuardBroker = broker,
        )
        return AgyntAndroidMcpServer(
            toolRegistry = registry,
            serverVersion = "0.1.0",
            scope = scope,
            maxConcurrentConnections = maxConcurrentConnections,
            preAuthReadTimeoutMs = preAuthReadTimeoutMs,
        )
    }

    private fun sendRawHttpRequest(port: Int, rawRequest: String): String {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 3_000
            try {
                val out = socket.getOutputStream()
                out.write(rawRequest.toByteArray(Charsets.ISO_8859_1))
                out.flush()
            } catch (_: IOException) {
                // Server may close the socket early after sending 431/503.
            }
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
            return reader.readLine().orEmpty()
        }
    }

    private suspend fun waitForPending(broker: ActionGuardBroker): us.snakepit.agynt.mcp.PendingActionGuard {
        repeat(50) {
            broker.pendingGuard.value?.let { return it }
            delay(20)
        }
        error("Timed out waiting for pending Action Guard")
    }

    @Test
    fun stopCancelsActiveAcceptAndConnectionJobsAndAllowsRestart() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = newTestServer(scope)
        server.start()
        val heldSocket = Socket("127.0.0.1", server.port)
        try {
            heldSocket.getOutputStream().write("POST /mcp".toByteArray(Charsets.ISO_8859_1))
            heldSocket.getOutputStream().flush()

            var observedJobs = false
            repeat(50) {
                if (server.activeJobCountForTesting() >= 2) {
                    observedJobs = true
                    return@repeat
                }
                delay(20)
            }
            assertTrue("Expected accept + connection jobs active while socket is open", observedJobs)

            server.stop()
            assertFalse(server.isRunning)
            assertEquals(0, server.port)

            var allCancelled = false
            repeat(50) {
                if (server.activeJobCountForTesting() == 0) {
                    allCancelled = true
                    return@repeat
                }
                delay(20)
            }
            assertTrue("Expected stop() to cancel accept and active connection jobs", allCancelled)
            assertTrue("Caller scope must remain active after server.stop()", scope.isActive)

            // Verify server can be restarted cleanly after stop().
            server.start()
            assertTrue(server.isRunning)
            assertTrue(server.port > 0)
        } finally {
            runCatching { heldSocket.close() }
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun deniesHeadlessBatchUiRecipesAndAppLaunchWithoutExecutingOrStaging() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val stagedTools = mutableListOf<String>()
        val backend = FakeBackend().apply {
            nodes = mapOf(
                "n1" to UiNodeSummary(
                    nodeId = "n1",
                    className = "android.widget.Button",
                    text = "Continue",
                    contentDescription = "",
                    packageName = "com.example.demo",
                    clickable = true,
                    editable = false,
                    scrollable = false,
                    password = false,
                    bounds = "[0,0][100,100]",
                ),
            )
            recipes = mapOf(
                "demo_recipe" to UiRecipe(
                    recipeId = "demo_recipe",
                    name = "Demo Recipe",
                    targetPackage = "com.example.demo",
                    targetAppLabel = "Demo",
                    steps = listOf(
                        UiRecipeStep(
                            stepId = "s1",
                            action = UiRecipeActionType.APP_LAUNCH,
                            label = "Open Demo",
                            targetPackage = "com.example.demo",
                        ),
                        UiRecipeStep(
                            stepId = "s2",
                            action = UiRecipeActionType.TAP,
                            label = "Continue",
                            targetPackage = "com.example.demo",
                            locator = SemanticNodeLocator(
                                packageName = "com.example.demo",
                                text = "Continue",
                            ),
                        ),
                    ),
                    parameters = emptyList(),
                    createdAt = "2027-01-01T00:00:00Z",
                    updatedAt = "2027-01-01T00:00:00Z",
                ),
            )
        }
        val broker = ActionGuardBroker(
            hasAllowRuleForCall = { _, _ -> false },
            saveAllowRuleForCall = { _, _ -> },
            isInteractiveUiAvailable = { false },
            onStageAction = { proposal ->
                stagedTools.add(proposal.toolName)
                true
            },
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = broker,
            batchStepDelayMs = 0L,
        )
        val server = AgyntAndroidMcpServer(registry, serverVersion = "0.1.0", scope = scope)
        val client = OkHttpClient()
        val json = Json { ignoreUnknownKeys = true }
        val mediaType = "application/json; charset=utf-8".toMediaType()

        server.start()
        try {
            fun callTool(id: Int, name: String, arguments: JsonObject): JsonObject {
                val payload = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("method", "tools/call")
                    put(
                        "params",
                        buildJsonObject {
                            put("name", name)
                            put("arguments", arguments)
                        },
                    )
                }.toString()
                return client.newCall(
                    Request.Builder()
                        .url(server.serverUrl)
                        .header("Authorization", "Bearer ${server.bearerToken}")
                        .post(payload.toRequestBody(mediaType))
                        .build(),
                ).execute().use { resp ->
                    assertEquals(200, resp.code)
                    json.parseToJsonElement(resp.body.string()).jsonObject["result"]!!.jsonObject
                }
            }

            // 1) Normal screen_execute_batch (app_launch + screen_tap)
            val normalBatchRes = callTool(
                1,
                "screen_execute_batch",
                buildJsonObject {
                    put("name", "Open and tap")
                    put("target_package", "com.example.demo")
                    put(
                        "steps",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("action", "app_launch")
                                    put("package_name", "com.example.demo")
                                },
                            )
                            add(
                                buildJsonObject {
                                    put("action", "tap")
                                    put("node_id", "n1")
                                    put("label", "Continue")
                                },
                            )
                        },
                    )
                },
            )
            assertTrue("Expected normal batch to be denied", normalBatchRes["isError"]!!.jsonPrimitive.boolean)

            // 2) Sensitive screen_execute_batch (app_launch com.example.bank)
            val sensitiveBatchRes = callTool(
                2,
                "screen_execute_batch",
                buildJsonObject {
                    put("name", "Open bank")
                    put("target_package", "com.example.bank")
                    put(
                        "steps",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("action", "app_launch")
                                    put("package_name", "com.example.bank")
                                },
                            )
                        },
                    )
                },
            )
            assertTrue("Expected sensitive batch to be denied", sensitiveBatchRes["isError"]!!.jsonPrimitive.boolean)

            // 3) ui_recipe_run
            val recipeRes = callTool(
                3,
                "ui_recipe_run",
                buildJsonObject {
                    put("recipe_id", "demo_recipe")
                },
            )
            assertTrue("Expected ui_recipe_run to be denied", recipeRes["isError"]!!.jsonPrimitive.boolean)

            // 4) Direct app_launch
            val launchRes = callTool(
                4,
                "app_launch",
                buildJsonObject {
                    put("package_name", "com.example.demo")
                },
            )
            assertTrue("Expected app_launch to be denied", launchRes["isError"]!!.jsonPrimitive.boolean)

            assertTrue("Expected zero backend UI calls, got: ${backend.calls}", backend.calls.isEmpty())
            assertTrue("Expected zero staged UI tools, got: $stagedTools", stagedTools.isEmpty())
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun batchExecutionAndCheckpointsFailClosedOnStagedDecision() = runBlocking {
        val backend = FakeBackend()
        val broker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
            isInteractiveUiAvailable = { true },
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.ACCESSIBILITY) },
            actionGuardBroker = broker,
            batchStepDelayMs = 0L,
        )

        // Upfront STAGED decision on screen_execute_batch must return staged without executing any step
        val upfrontStagedJob = async(Dispatchers.IO) {
            registry.callTool(
                "screen_execute_batch",
                buildJsonObject {
                    put("name", "Staged batch test")
                    put("target_package", "com.example.demo")
                    put(
                        "steps",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("action", "app_launch")
                                    put("package_name", "com.example.demo")
                                },
                            )
                        },
                    )
                },
            )
        }
        val upfrontGuard = waitForPending(broker)
        broker.resolve(upfrontGuard.requestId, ActionGuardDecision.STAGED)
        val upfrontResult = upfrontStagedJob.await()
        assertFalse(upfrontResult.isError)
        assertTrue("Expected staged message, got: ${upfrontResult.text}", upfrontResult.text.contains("staged", ignoreCase = true))
        assertTrue("Expected zero backend calls on staged batch, got: ${backend.calls}", backend.calls.isEmpty())

        // Mid-batch sensitive checkpoint receiving STAGED must pause the batch without executing the sensitive step
        val checkpointStagedJob = async(Dispatchers.IO) {
            registry.callTool(
                "screen_execute_batch",
                buildJsonObject {
                    put("name", "Sensitive checkpoint test")
                    put("target_package", "com.example.bank")
                    put(
                        "steps",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("action", "app_launch")
                                    put("package_name", "com.example.bank")
                                },
                            )
                        },
                    )
                },
            )
        }
        val batchGuard = waitForPending(broker)
        broker.resolve(batchGuard.requestId, ActionGuardDecision.ALLOW_ONCE)

        // Wait for the sensitive app_launch checkpoint guard
        var checkpointGuard = broker.pendingGuard.value
        repeat(50) {
            val current = broker.pendingGuard.value
            if (current != null && current.requestId != batchGuard.requestId) {
                checkpointGuard = current
                return@repeat
            }
            delay(20)
        }
        assertNotNull("Expected sensitive checkpoint guard", checkpointGuard)
        broker.resolve(checkpointGuard!!.requestId, ActionGuardDecision.STAGED)

        val checkpointResult = checkpointStagedJob.await()
        assertTrue("Expected paused batch error on STAGED checkpoint", checkpointResult.isError)
        assertTrue("Expected batch paused message, got: ${checkpointResult.text}", checkpointResult.text.contains("Batch paused"))
        assertTrue("Expected zero backend calls on staged checkpoint, got: ${backend.calls}", backend.calls.isEmpty())
    }

    @Test
    fun clipboardReadRequiresMandatoryOneTimeApprovalAndRefusesBackgroundStaging() = runBlocking {
        val backend = FakeBackend()
        val savedRules = mutableSetOf("clipboard_read") // Even with a pre-existing saved allow rule
        val broker = ActionGuardBroker(
            hasAllowRule = { it in savedRules },
            saveAllowRule = { savedRules.add(it) },
            isInteractiveUiAvailable = { true },
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.CLIPBOARD) },
            actionGuardBroker = broker,
        )

        val def = registry.definitions.first { it.name == "clipboard_read" }
        assertTrue("clipboard_read must be Tier 2", def.isTier2)

        // Interactive denial blocks clipboard access even when a saved allow rule exists
        val deniedJob = async(Dispatchers.IO) {
            registry.callTool("clipboard_read", buildJsonObject {})
        }
        val denyGuard = waitForPending(broker)
        assertEquals("clipboard_read", denyGuard.toolName)
        assertFalse("clipboard_read must not allow saved rules", denyGuard.allowAlways)
        assertTrue("clipboard_read must be marked sensitive", denyGuard.isSensitive)
        broker.resolve(denyGuard.requestId, ActionGuardDecision.DENY)
        val deniedResult = deniedJob.await()
        assertTrue(deniedResult.isError)
        assertFalse("clipboard_read" in backend.calls)

        // Interactive one-time approval allows reading clipboard
        val allowedJob = async(Dispatchers.IO) {
            registry.callTool("clipboard_read", buildJsonObject {})
        }
        val allowGuard = waitForPending(broker)
        broker.resolve(allowGuard.requestId, ActionGuardDecision.ALLOW_ONCE)
        val allowedResult = allowedJob.await()
        assertFalse(allowedResult.isError)
        assertEquals("clip", allowedResult.text)
        assertTrue("clipboard_read" in backend.calls)

        // Background non-interactive execution denies clipboard_read instead of staging
        var stagedCount = 0
        val backgroundBroker = ActionGuardBroker(
            hasAllowRuleForCall = { _, _ -> true },
            saveAllowRuleForCall = { _, _ -> },
            isInteractiveUiAvailable = { false },
            onStageAction = {
                stagedCount += 1
                true
            },
        )
        val backgroundRegistry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { setOf(PhoneToolGroup.CLIPBOARD) },
            actionGuardBroker = backgroundBroker,
        )
        val bgResult = backgroundRegistry.callTool("clipboard_read", buildJsonObject {})
        assertTrue("Background clipboard_read must be denied", bgResult.isError)
        assertEquals(0, stagedCount)
    }
}
