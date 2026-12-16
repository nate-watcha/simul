package dev.nate.uiagent.agent

import com.sun.net.httpserver.HttpServer
import dev.nate.uiagent.Point
import dev.nate.uiagent.StaticDevice
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.el
import dev.nate.uiagent.layout
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LlmWiringTest {

    private class Seen(var auth: String? = null, val bodies: MutableList<String> = mutableListOf(), var requests: Int = 0)

    private fun withServerAnsweringTapThenReport(refusalStatusOfRequest: (Int) -> Int? = { null }, body: (url: String, seen: Seen) -> Unit) {
        val seen = Seen()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { ex ->
            seen.auth = ex.requestHeaders.getFirst("Authorization")
            val asked = ex.requestBody.readBytes().decodeToString()
            val refusal = refusalStatusOfRequest(++seen.requests)
            if (refusal != null) {
                val why = """{"error":{"message":"Rate limit exceeded for api_key: 0000. Limit type: max_parallel_requests. Current limit: 4, Remaining: 0.","type":"throttling_error","param":null,"code":"$refusal"}}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(refusal, why.size.toLong())
                ex.responseBody.use { it.write(why) }
                return@createContext
            }
            seen.bodies += asked
            val call = if (seen.bodies.size == 1) """{"id":"c1","type":"function","function":{"name":"tap","arguments":"{\"target\":\"웹툰\"}"}}"""
                       else """{"id":"c2","type":"function","function":{"name":"report","arguments":"{\"status\":\"PASSED\",\"reason\":\"ok\"}"}}"""
            val reply = """{"id":"r","object":"chat.completion","created":1,"model":"qwen",
                "choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[$call]}}],
                "usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, reply.size.toLong())
            ex.responseBody.use { it.write(reply) }
        }
        server.start()
        try { body("http://127.0.0.1:${server.address.port}", seen) } finally { server.stop(0) }
    }

    private fun run(url: String, apiKey: String?, thinking: Boolean = SimulLlm.THINKING_BY_DEFAULT, onThrottled: () -> Unit = {}): ScenarioSession.Verdict {
        val controller = DeviceController(StaticDevice(layout(el("웹툰", interactions = listOf("clickable"), center = Point(1, 1)))), settleIntervalMs = 0)
        val session = ScenarioSession(SimulLlm.executor(url, apiKey, onThrottled), controller, model = SimulLlm.model("qwen"), thinking = thinking)
        return session.runStep("Tap \"웹툰\"", controller.fullLayout())
    }

    @Test
    fun `requests carry simul's pinned params, the eval-validated tools and the full conversation`() = withServerAnsweringTapThenReport { url, seen ->
        val v = run(url, apiKey = "sk-123")
        assertTrue(v.passed, v.reason)
        assertEquals("Bearer sk-123", seen.auth)
        assertEquals(2, seen.bodies.size)

        val first = seen.bodies[0]
        assertTrue(""""model":"qwen"""" in first, first.take(300))
        assertTrue(""""temperature":0.0""" in first, first.take(300))
        assertTrue(""""chat_template_kwargs":{"enable_thinking":true}""" in first,
            "thinking is on unless the config turns it off — with it off the model taps on steps that ask for something else: ${first.take(300)}")
        assertTrue(""""name":"report"""" in first && """"name":"scrollToFind"""" in first, "tool schemas must be included")
        assertTrue(""""role":"system"""" in first && SYSTEM_PROMPT.lineSequence().first() in first)
        assertTrue("COMMAND: Tap" in first)

        val second = seen.bodies[1]
        assertTrue(""""tool_calls":[{"id":"c1"""" in second, second.take(600))
        assertTrue(""""role":"tool"""" in second && """"tool_call_id":"c1"""" in second, second.take(600))
        assertTrue("LAYOUT DIFF" in second || "NO CHANGE" in second, "tool result text must reach the model verbatim")
        assertTrue(second.startsWith(first.substringBefore("\"messages\"")), "request prefix must stay byte-stable")
    }

    @Test
    fun `thinking the config turns off is off in every request`() = withServerAnsweringTapThenReport { url, seen ->
        run(url, apiKey = null, thinking = false)
        assertEquals(2, seen.bodies.size)
        seen.bodies.forEach { assertTrue(""""chat_template_kwargs":{"enable_thinking":false}""" in it, it.take(300)) }
    }

    @Test
    fun `no api key - nothing secret goes out (local llama-server)`() = withServerAnsweringTapThenReport { url, seen ->
        run(url, apiKey = null)
        assertTrue(seen.auth == null || seen.auth == "Bearer " || seen.auth == "Bearer", "got ${seen.auth}")
    }

    @Test
    fun `a 429 is asked again and the step goes on`() = withServerAnsweringTapThenReport(refusalStatusOfRequest = { if (it == 2) 429 else null }) { url, seen ->
        var throttled = 0
        val v = run(url, apiKey = "sk-123") { throttled++ }
        assertTrue(v.passed, v.reason)
        assertEquals(1, throttled)
        assertEquals(3, seen.requests)
        assertEquals(2, seen.bodies.size)
    }

    @Test
    fun `any other refusal fails the step at once`() = withServerAnsweringTapThenReport(refusalStatusOfRequest = { 500 }) { url, seen ->
        var throttled = 0
        val v = run(url, apiKey = "sk-123") { throttled++ }
        assertTrue(!v.passed && "500" in v.reason, v.reason)
        assertEquals(0, throttled)
        assertEquals(1, seen.requests)
    }
}
