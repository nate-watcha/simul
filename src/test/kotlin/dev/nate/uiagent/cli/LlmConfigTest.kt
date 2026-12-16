package dev.nate.uiagent.cli

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LlmConfigTest {

    private fun load(yaml: String, env: Map<String, String> = emptyMap()) =
        LlmConfig.fromYaml(MiniYaml.parse(yaml), env::get)

    @Test
    fun `apiKey env reference reads the environment`() {
        val c = load("llm:\n  url: https://api.example.com\n  model: gpt-x\n  apiKey: \${OPENAI_API_KEY}\n",
            mapOf("OPENAI_API_KEY" to "sk-test"))
        assertEquals("https://api.example.com", c.url)
        assertEquals("gpt-x", c.model)
        assertEquals("sk-test", c.apiKey)
        assertNull(c.keyProblem())
    }

    @Test
    fun `unset env reference is not a load error but refuses to build a client`() {
        val c = load("llm:\n  apiKey: \${OPENAI_API_KEY}\n")
        assertNull(c.apiKey)
        assertNotNull(c.keyProblem())
        assertFailsWith<IllegalStateException> { c.client() }
    }

    @Test
    fun `thinking is on unless the file says false, and any other word is refused`() {
        assertEquals(true, load("llm:\n  model: qwen\n").thinking)
        assertEquals(true, load("llm:\n  thinking: true\n").thinking)
        assertEquals(false, load("llm:\n  thinking: false   # this model thinks at length\n").thinking)
        val refused = assertFailsWith<IllegalArgumentException> { load("llm:\n  thinking: off\n") }
        assertEquals("llm.thinking 'off' — `true` or `false`", refused.message)
    }

    @Test
    fun `no apiKey falls back to SIMUL_LLM_API_KEY`() {
        val c = load("llm:\n  url: http://localhost:8080\n", mapOf(LlmConfig.DEFAULT_KEY_ENV to "k1"))
        assertEquals("k1", c.apiKey)
    }

    @Test
    fun `a url and a model the file leaves out come from the environment, then the local default`() {
        val env = mapOf(LlmConfig.URL_ENV to "http://gpu-box:8080", LlmConfig.MODEL_ENV to "gemma")
        assertEquals("http://gpu-box:8080" to "gemma", load("app: x\n", env).let { it.url to it.model })
        assertEquals("http://localhost:9000" to "qwen-big", load("llm:\n  url: http://localhost:9000\n  model: qwen-big\n", env).let { it.url to it.model }, "what the file says wins")
        assertEquals(LlmConfig.DEFAULT_URL, load("app: x\n").url)
    }

    @Test
    fun `an endpoint nothing listens on is said in one message that names it and what to do - any answer counts as there`() {
        val closedPort = ServerSocket(0).use { it.localPort }
        val said = LlmConfig(url = "http://127.0.0.1:$closedPort").unreachable(timeoutMs = 1000)
        assertNotNull(said)
        assertEquals(true, said.startsWith("no model answers at http://127.0.0.1:$closedPort"), said)
        assertEquals(true, "llama-server" in said && "--mode replay" in said, said)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { it.sendResponseHeaders(404, -1); it.close() }
        server.start()
        try {
            assertNull(LlmConfig(url = "http://127.0.0.1:${server.address.port}").unreachable(), "a 404 is still a server: only the connection is asked about")
        } finally {
            server.stop(0)
        }
    }
}
