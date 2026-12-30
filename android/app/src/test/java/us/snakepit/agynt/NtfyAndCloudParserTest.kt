package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.CloudCommandBuilder
import us.snakepit.agynt.acp.CloudStreamJsonParser
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.QuotaTier
import us.snakepit.agynt.service.NtfyHookSnippetGenerator
import us.snakepit.agynt.service.NtfyPushParser
import us.snakepit.agynt.service.UnifiedPushEndpointParser
import us.snakepit.agynt.service.UnifiedPushPayloadParser

class NtfyAndCloudParserTest {

    @Test
    fun parsesNtfyMessageEventsAndGeneratesHookSnippet() {
        assertNull(NtfyPushParser.parseLine("""{"id":"1","event":"keepalive","time":123}"""))
        val msg = NtfyPushParser.parseLine(
            """{"id":"abc","time":1700000000,"event":"message","title":"Workstation","message":"Tests green"}""",
        )
        assertNotNull(msg)
        assertEquals("abc", msg!!.id)
        assertEquals("Workstation", msg.title)
        assertEquals("Tests green", msg.message)

        val snippet = NtfyHookSnippetGenerator.generateCurlSnippet("https://ntfy.sh/", "/my-topic/", hasAuthToken = true)
        assertTrue(snippet.contains("Authorization: Bearer"))
        assertTrue(snippet.contains("https://ntfy.sh/my-topic"))
    }

    @Test
    fun parsesCloudStreamJsonEvents() {
        val ev = CloudStreamJsonParser.parseLine(
            """{"conversation_id":"c_99","delta":"Working...","tool_call":{"title":"git status","status":"running"}}""",
        )
        assertNotNull(ev)
        assertEquals("c_99", ev!!.conversationId)
        assertEquals("Working...", ev.textDelta)
        assertEquals("git status", ev.toolTitle)
        assertEquals("running", ev.toolStatus)

        val done = CloudStreamJsonParser.parseLine("""{"conversation_id":"c_99","response":"Done!"}""")
        assertEquals("Done!", done!!.finalResponse)
        assertNull(CloudStreamJsonParser.parseLine("non-json log line"))
    }

    @Test
    fun buildsCloudCommandAndParsesRealAgy165StreamJsonEnvelopes() {
        val cmd = CloudCommandBuilder.buildCommand(
            promptText = "- check CI status",
            projectName = "agynt",
            conversationId = "conv_123",
        )
        assertEquals(
            listOf(
                "/root/.local/bin/agy",
                "--remote-agent",
                "--project",
                "agynt",
                "--conversation",
                "conv_123",
                "--output-format",
                "stream-json",
                "-p=- check CI status",
            ),
            cmd,
        )
        assertTrue(cmd.none { it == "-p" })

        val initEv = CloudStreamJsonParser.parseLine(
            """{"event":"init","conversation_id":"3c765cde-39c0-4294-a567-6b012a10f0e5","init":{"cwd":"/home/dev"}}""",
        )
        assertEquals("3c765cde-39c0-4294-a567-6b012a10f0e5", initEv!!.conversationId)

        val deltaEv = CloudStreamJsonParser.parseLine(
            """{"event":"step_update","step_update":{"conversation_id":"3c765cde","step_index":1,"state":"ACTIVE","step_type":"agent_response","text_delta":"OK"}}""",
        )
        assertEquals("3c765cde", deltaEv!!.conversationId)
        assertEquals("OK", deltaEv.textDelta)
        assertEquals(1, deltaEv.stepIndex)

        val toolActive = CloudStreamJsonParser.parseLine(
            """{"event":"step_update","step_update":{"conversation_id":"3c765cde","step_index":2,"state":"ACTIVE","step_type":"tool","tool_name":"run_command","tool_info":{"name":"run_command"}}}""",
        )
        assertEquals("run_command", toolActive!!.toolTitle)
        assertEquals("running", toolActive.toolStatus)
        assertEquals(2, toolActive.stepIndex)
        assertEquals("step_2", toolActive.toolCallId)

        val toolDone = CloudStreamJsonParser.parseLine(
            """{"event":"step_update","step_update":{"conversation_id":"3c765cde","step_index":2,"state":"DONE","step_type":"tool","tool_name":"run_command"}}""",
        )
        assertEquals("run_command", toolDone!!.toolTitle)
        assertEquals("completed", toolDone.toolStatus)
        assertEquals(2, toolDone.stepIndex)
        assertEquals("step_2", toolDone.toolCallId)

        val resultEv = CloudStreamJsonParser.parseLine(
            """{"event":"result","result":{"conversation_id":"3c765cde","status":"SUCCESS","response":"PLAN.md\nSPEC.md\n"}}""",
        )
        assertEquals("3c765cde", resultEv!!.conversationId)
        assertEquals("PLAN.md\nSPEC.md\n", resultEv.finalResponse)
    }

    @Test
    fun parsesRealAgy165UsageJsonFixture() {
        val fixture = """
            {"conversation_id":"","status":"SUCCESS","response":"Gemini Models\tWeekly Limit Remaining\t84%","command":{"name":"usage","data":{"groups":[{"name":"Gemini Models","buckets":[{"id":"gemini-weekly","name":"Weekly Limit Remaining","window":"weekly","remaining_fraction":0.84101063,"reset_time":"2027-01-03T14:00:10Z"},{"id":"gemini-5h","name":"Five Hour Limit Remaining","window":"5h","remaining_fraction":0.83244359,"reset_time":"2026-12-29T15:00:12Z"}]},{"name":"Claude and GPT models","buckets":[{"id":"3p-weekly","name":"Weekly Limit Remaining","window":"weekly","remaining_fraction":1},{"id":"3p-5h","name":"Five Hour Limit Remaining","window":"5h","remaining_fraction":0.12}]}]}}}
        """.trimIndent()
        val snap = AgyQuotaParser.parse(fixture, fetchedAtIso = "2026-12-29T14:45:00Z")
        assertNotNull(snap)
        assertEquals("83%", AgyQuotaParser.formatPercent(snap!!.geminiFiveHour!!.remainingPercent))
        assertEquals(QuotaTier.HEALTHY, snap.geminiFiveHour.tier)
        assertEquals("84%", AgyQuotaParser.formatPercent(snap.geminiWeekly!!.remainingPercent))
        assertEquals("100%", AgyQuotaParser.formatPercent(snap.thirdPartyWeekly!!.remainingPercent))
        assertEquals(QuotaTier.CRITICAL, snap.thirdPartyFiveHour!!.tier)
    }

    @Test
    fun parsesMultilineQuotaJsonAndNeverFabricatesZeroPercentOnMissingFields() {
        val multilineWithPrefix = """
            [agy-cli] checking quota... {ignored brace}
            {
              "command": {
                "name": "usage",
                "data": {
                  "groups": [
                    {
                      "name": "Gemini Models",
                      "buckets": [
                        {
                          "id": "gemini-5h",
                          "name": "Five Hour",
                          "window": "five_hour",
                          "remaining_fraction": 0.72
                        },
                        {
                          "id": "gemini-weekly",
                          "name": "Weekly",
                          "window": "weekly",
                          "remaining_percent": 0.0
                        }
                      ]
                    },
                    {
                      "name": "Claude and GPT models",
                      "buckets": [
                        {
                          "id": "3p-5h",
                          "name": "Five Hour",
                          "window": "5h"
                        }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val snap = AgyQuotaParser.parse(multilineWithPrefix, fetchedAtIso = "2026-12-29T15:00:00Z")
        assertNotNull(snap)
        assertEquals("72%", AgyQuotaParser.formatPercent(snap!!.geminiFiveHour!!.remainingPercent))
        // Explicit 0.0 is still CRITICAL
        assertEquals(QuotaTier.CRITICAL, snap.geminiWeekly!!.tier)
        // Missing remaining_fraction / remaining_percent must NOT fabricate 0.0% CRITICAL
        assertNull(snap.thirdPartyFiveHour)

        // When all buckets lack remaining values, return null (unavailable)
        val allMissing = """
            {
              "groups": [
                {
                  "name": "Gemini Models",
                  "buckets": [
                    { "id": "gemini-5h", "window": "5h", "remaining_fraction": null },
                    { "id": "gemini-weekly", "window": "weekly", "remaining": "n/a" }
                  ]
                }
              ]
            }
        """.trimIndent()
        assertNull(AgyQuotaParser.parse(allMissing))
    }

    @Test
    fun parsesUnifiedPushEndpointsAndPayloadsAndGeneratesSnippet() {
        val publicEp = UnifiedPushEndpointParser.parse("https://ntfy.sh/upAbCd123?up=1")
        assertNotNull(publicEp)
        assertEquals("https://ntfy.sh", publicEp!!.serverUrl)
        assertEquals("upAbCd123", publicEp.topic)
        assertEquals("https://ntfy.sh/upAbCd123?up=1", publicEp.fullEndpoint)

        val selfHosted = UnifiedPushEndpointParser.parse("https://ntfy.home.lan:8443/upXYZ?up=1")
        assertNotNull(selfHosted)
        assertEquals("https://ntfy.home.lan:8443", selfHosted!!.serverUrl)
        assertEquals("upXYZ", selfHosted.topic)
        assertEquals("https://ntfy.home.lan:8443/upXYZ?up=1", selfHosted.fullEndpoint)

        val subpath = UnifiedPushEndpointParser.parse("https://example.com/ntfy/upSub99?up=1")
        assertNotNull(subpath)
        assertEquals("https://example.com/ntfy", subpath!!.serverUrl)
        assertEquals("upSub99", subpath.topic)

        assertNull(UnifiedPushEndpointParser.parse(""))
        assertNull(UnifiedPushEndpointParser.parse("not a url"))
        assertNull(UnifiedPushEndpointParser.parse("https://ntfy.sh/"))
        assertNull(UnifiedPushEndpointParser.parse("ftp://ntfy.sh/up123"))
        assertNull(UnifiedPushEndpointParser.parse("http://ntfy.sh/up123"))
        assertNull(UnifiedPushEndpointParser.parse("http://127.0.0.1:18080/agynt-inert-marker"))
        assertNull(UnifiedPushEndpointParser.parse("https://localhost/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://sub.localhost/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://localhost./up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://127.0.0.1/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://127.0.0.2:8443/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://[::1]/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://[::ffff:127.0.0.1]/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://0.0.0.0/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://[::]/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://169.254.169.254/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://[fe80::1]/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://10.0.0.1/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://172.16.0.1/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://192.168.1.50/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://[fc00::1]/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://[fd12:3456::1]/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://2130706433/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://0x7f000001/up123"))
        assertNull(UnifiedPushEndpointParser.parse("https://ntfy.sh@127.0.0.1/up123"))

        val publicIpv4 = UnifiedPushEndpointParser.parse("https://1.1.1.1/up123?up=1")
        assertNotNull(publicIpv4)
        assertEquals("https://1.1.1.1", publicIpv4!!.serverUrl)
        assertEquals("up123", publicIpv4.topic)

        val optedInPrivate = UnifiedPushEndpointParser.parse(
            "https://192.168.1.50:8443/upLan?up=1",
            allowPrivateHosts = true,
        )
        assertNotNull(optedInPrivate)
        assertEquals("https://192.168.1.50:8443", optedInPrivate!!.serverUrl)
        assertEquals("upLan", optedInPrivate.topic)
        assertNull(UnifiedPushEndpointParser.parse("https://127.0.0.1/up123", allowPrivateHosts = true))
        assertNull(UnifiedPushEndpointParser.parse("http://192.168.1.50/upLan", allowPrivateHosts = true))

        val ntfyEnvelope = UnifiedPushPayloadParser.parse(
            """{"id":"z1","time":1700000000,"event":"message","title":"Build","message":"APK ready"}""",
        )
        assertEquals("Build", ntfyEnvelope!!.title)
        assertEquals("APK ready", ntfyEnvelope.message)

        val plainJson = UnifiedPushPayloadParser.parse("""{"title":"Workstation","message":"Tests passed"}""")
        assertEquals("Workstation", plainJson!!.title)
        assertEquals("Tests passed", plainJson.message)

        val plainJsonNoTitle = UnifiedPushPayloadParser.parse("""{"message":"Done"}""")
        assertEquals("Remote Push Alert", plainJsonNoTitle!!.title)
        assertEquals("Done", plainJsonNoTitle.message)

        val rawText = UnifiedPushPayloadParser.parse("Job finished cleanly")
        assertEquals("Remote Push Alert", rawText!!.title)
        assertEquals("Job finished cleanly", rawText.message)
        assertNull(UnifiedPushPayloadParser.parse("   "))

        val snippet = NtfyHookSnippetGenerator.generateUnifiedPushCurlSnippet("https://ntfy.sh/upAbCd123?up=1")
        assertTrue(snippet.contains("Content-Type: application/json"))
        assertTrue(snippet.contains("https://ntfy.sh/upAbCd123?up=1"))
    }
}
