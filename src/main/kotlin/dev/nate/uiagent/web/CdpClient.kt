package dev.nate.uiagent.web

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.device.adbCommand
import dev.nate.uiagent.json
import dev.nate.uiagent.runProcess
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

open class CdpClient(private val serial: String? = null) : AutoCloseable {

    private fun adb(vararg args: String): List<String> = adbCommand("adb", serial, *args)

    data class Target(
        val id: String,
        val webSocketUrl: String,
        val rect: Bounds?,
        val visible: Boolean?,
        val attached: Boolean?,
    )

    data class Discovery(val targets: List<Target>, val failure: String? = null)

    sealed interface Eval {
        data class Ok(val value: String) : Eval
        data class Failed(val reason: String) : Eval
    }

    private val forwardedPortBySocket = mutableMapOf<String, Int>()

    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofMillis(HTTP_TIMEOUT_MS))
        .build()

    open fun discover(appId: String?): Discovery {
        val unixSockets = runCatching { runProcess(adb("shell", "cat", "/proc/net/unix")) }
            .getOrElse { return noTargets("adb failed: ${it.message?.lineSequence()?.first()}") }
        val webViewSockets = parseWebViewSockets(unixSockets)
        if (webViewSockets.isEmpty()) return noTargets("no webview_devtools socket on the device")
        val sockets = if (appId == null) webViewSockets else {
            val appPids = pidsOf(appId)
            webViewSockets.filter { socketPid(it) in appPids }.ifEmpty { return noTargets("no webview_devtools socket for $appId") }
        }
        val perSocket = sockets.map(::pagesBehind)
        val targets = perSocket.flatMap { it.targets }
        if (targets.isEmpty()) {
            val lastFailure = perSocket.lastOrNull { it.failure != null }?.failure
            return noTargets(lastFailure ?: "webview socket found but no debuggable page")
        }
        return Discovery(targets)
    }

    private fun noTargets(failure: String) = Discovery(emptyList(), failure)

    private fun pidsOf(appId: String): List<String> =
        runCatching { runProcess(adb("shell", "pidof", appId)) }
            .getOrDefault("").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun pagesBehind(socket: String): Discovery {
        val port = forwardedPort(socket) ?: return noTargets("adb forward failed for $socket")
        listPages(port)?.let { return it }
        val portAfterAdbServerRestart = forwardAgain(socket)
        return portAfterAdbServerRestart?.let(::listPages) ?: noTargets("GET /json failed for $socket")
    }

    private fun listPages(port: Int): Discovery? = httpGet("http://localhost:$port/json")?.let { Discovery(parseTargets(it, port)) }

    private fun forwardedPort(socket: String): Int? {
        forwardedPortBySocket[socket]?.let { return it }
        val assigned = runCatching {
            runProcess(adb("forward", "tcp:0", "localabstract:$socket"))
        }.getOrNull() ?: return null
        val port = assigned.trim().toIntOrNull() ?: return null
        forwardedPortBySocket[socket] = port
        return port
    }

    private fun forwardAgain(socket: String): Int? {
        forwardedPortBySocket.remove(socket)
        return forwardedPort(socket)
    }

    private fun httpGet(url: String): String? = runCatching {
        val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMillis(HTTP_TIMEOUT_MS)).GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() == 200) response.body() else null
    }.getOrNull()

    open fun evaluate(target: Target, js: String, timeoutMs: Long = EVAL_TIMEOUT_MS): Eval {
        val request = buildJsonObject {
            put("id", EVAL_REQUEST_ID)
            put("method", "Runtime.evaluate")
            putJsonObject("params") {
                put("expression", js)
                put("returnByValue", true)
            }
        }.toString()

        val messages = LinkedBlockingQueue<String>()
        val socket = runCatching {
            http.newWebSocketBuilder()
                .connectTimeout(Duration.ofMillis(timeoutMs))
                .buildAsync(URI.create(target.webSocketUrl), WholeMessages(messages))
                .get(timeoutMs, TimeUnit.MILLISECONDS)
        }.getOrElse { return Eval.Failed("websocket connect failed: ${it.message?.lineSequence()?.first()}") }

        try {
            runCatching { socket.sendText(request, true).get(timeoutMs, TimeUnit.MILLISECONDS) }
                .getOrElse { return Eval.Failed("websocket send failed: ${it.message}") }
            return awaitEvalReply(messages, timeoutMs)
        } finally {
            runCatching { socket.abort() }
        }
    }

    private fun awaitEvalReply(messages: LinkedBlockingQueue<String>, timeoutMs: Long): Eval {
        val timedOut = Eval.Failed("evaluate timed out after ${timeoutMs}ms")
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) return timedOut
            val message = messages.poll(remaining, TimeUnit.MILLISECONDS) ?: return timedOut
            val parsed = runCatching { json.parseToJsonElement(message).jsonObject }.getOrNull() ?: continue
            val isReplyToOurRequest = parsed["id"]?.jsonPrimitive?.intOrNull == EVAL_REQUEST_ID
            if (isReplyToOurRequest) return parseEvalReply(parsed)
        }
    }

    open fun readyState(target: Target): String? =
        (evaluate(target, "document.readyState") as? Eval.Ok)?.value

    override fun close() {
        forwardedPortBySocket.values.forEach { port ->
            runCatching { runProcess(adb("forward", "--remove", "tcp:$port")) }
        }
        forwardedPortBySocket.clear()
    }

    private class WholeMessages(private val queue: LinkedBlockingQueue<String>) : WebSocket.Listener {
        private val fragments = StringBuilder()
        override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            fragments.append(data)
            if (last) {
                queue.put(fragments.toString())
                fragments.setLength(0)
            }
            ws.request(1)
            return null
        }

        override fun onError(ws: WebSocket, error: Throwable) {}
        override fun onClose(ws: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? =
            CompletableFuture.completedFuture(null)
    }

    companion object {
        private const val HTTP_TIMEOUT_MS = 3_000L
        private const val EVAL_TIMEOUT_MS = 3_000L
        private const val EVAL_REQUEST_ID = 1

        private const val SOCKET_NAME = "webview_devtools_remote_(\\d+)"
        private val ABSTRACT_SOCKET = Regex("@($SOCKET_NAME)")
        private val SOCKET_WITH_PID = Regex(SOCKET_NAME)

        fun parseWebViewSockets(procNetUnix: String): List<String> =
            ABSTRACT_SOCKET.findAll(procNetUnix).map { it.groupValues[1] }.distinct().toList()

        fun socketPid(socket: String): String? = SOCKET_WITH_PID.find(socket)?.groupValues?.get(1)

        fun parseTargets(jsonBody: String, localPort: Int): List<Target> {
            val entries = runCatching { json.parseToJsonElement(jsonBody) }.getOrNull() as? JsonArray
                ?: return emptyList()
            return entries.mapNotNull { (it as? JsonObject)?.let { entry -> pageTarget(entry, localPort) } }
        }

        private fun pageTarget(entry: JsonObject, localPort: Int): Target? {
            if (entry["type"]?.jsonPrimitive?.contentOrNull != "page") return null
            val id = entry["id"]?.jsonPrimitive?.contentOrNull ?: return null
            val webViewOnScreen = entry["description"]?.jsonPrimitive?.contentOrNull
                ?.let { embeddedJson -> runCatching { json.parseToJsonElement(embeddedJson).jsonObject }.getOrNull() }
            return Target(
                id = id,
                webSocketUrl = "ws://localhost:$localPort/devtools/page/$id",
                rect = webViewOnScreen?.let(::rectOf),
                visible = webViewOnScreen?.get("visible")?.jsonPrimitive?.booleanOrNull,
                attached = webViewOnScreen?.get("attached")?.jsonPrimitive?.booleanOrNull,
            )
        }

        private fun rectOf(webViewOnScreen: JsonObject): Bounds? {
            val x = webViewOnScreen["screenX"]?.jsonPrimitive?.intOrNull
            val y = webViewOnScreen["screenY"]?.jsonPrimitive?.intOrNull
            val width = webViewOnScreen["width"]?.jsonPrimitive?.intOrNull
            val height = webViewOnScreen["height"]?.jsonPrimitive?.intOrNull
            val known = x != null && y != null && width != null && height != null && width > 0 && height > 0
            return if (known) Bounds(x, y, x + width, y + height) else null
        }

        fun parseEvalReply(reply: JsonObject): Eval {
            val result = reply["result"] as? JsonObject
                ?: return Eval.Failed("malformed evaluate reply")
            (result["exceptionDetails"] as? JsonObject)?.let { thrown ->
                val text = thrown["text"]?.jsonPrimitive?.contentOrNull ?: "JS exception"
                return Eval.Failed("evaluate threw: $text")
            }
            val returned = result["result"] as? JsonObject
                ?: return Eval.Failed("malformed evaluate reply")
            val value = returned["value"]?.jsonPrimitive?.contentOrNull
                ?: return Eval.Failed("evaluate returned no value (type=${returned["type"]?.jsonPrimitive?.contentOrNull})")
            return Eval.Ok(value)
        }
    }
}
