package dev.nate.uiagent.cli

import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import dev.nate.uiagent.Defaults
import dev.nate.uiagent.agent.SimulLlm
import dev.nate.uiagent.device.DevicePins
import dev.nate.uiagent.device.DisplayProfile
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

data class LlmConfig(
    val url: String = DEFAULT_URL,
    val model: String = SimulLlm.DEFAULT_MODEL,
    val apiKey: String? = null,
    val missingKeyEnv: String? = null,
    val thinking: Boolean = SimulLlm.THINKING_BY_DEFAULT,
) {
    fun keyProblem(): String? = missingKeyEnv?.let {
        "llm.apiKey references \$$it but it is not set in the environment"
    }

    fun client(onThrottled: () -> Unit = {}): PromptExecutor {
        keyProblem()?.let { throw IllegalStateException(it) }
        return SimulLlm.executor(url, apiKey, onThrottled)
    }

    fun llmModel(): LLModel = SimulLlm.model(model)

    fun unreachable(timeoutMs: Long = 3000): String? {
        val why = connectionProblem(timeoutMs) ?: return null
        return """
            no model answers at $url ($why)
              recording needs an OpenAI-compatible endpoint with tool calling:
                - start one on this machine, e.g.  llama-server -hf <repo>/<model>-GGUF --jinja --port 8080
                - or point `llm.url` (and `llm.model`, `llm.apiKey`) in .simul/config.yaml at one
              replaying a recorded trace needs no model:  simul run <scenario> --mode replay
        """.trimIndent()
    }

    private fun connectionProblem(timeoutMs: Long): String? = try {
        val timeout = Duration.ofMillis(timeoutMs)
        val http = HttpClient.newBuilder().connectTimeout(timeout).build()
        val listModels = HttpRequest.newBuilder(URI.create(url.trimEnd('/') + "/v1/models")).timeout(timeout).GET().build()
        http.send(listModels, HttpResponse.BodyHandlers.discarding())
        null
    } catch (e: Exception) {
        generateSequence<Throwable>(e) { it.cause }.mapNotNull { it.message }.firstOrNull() ?: e.javaClass.simpleName
    }

    companion object {
        const val DEFAULT_URL = "http://localhost:8080"
        const val DEFAULT_KEY_ENV = "SIMUL_LLM_API_KEY"
        const val URL_ENV = "SIMUL_LLM_URL"
        const val MODEL_ENV = "SIMUL_LLM_MODEL"
        private val ENV_REF = Regex("""\$\{([A-Za-z_][A-Za-z0-9_]*)}""")

        fun fromYaml(y: Map<String, Any>, env: (String) -> String? = System::getenv): LlmConfig {
            val rawKey = MiniYaml.string(y, "llm", "apiKey")?.trim()?.ifEmpty { null }
            val ref = rawKey?.let { ENV_REF.matchEntire(it)?.groupValues?.get(1) }
            val key = when {
                rawKey == null -> env(DEFAULT_KEY_ENV)?.ifEmpty { null }
                ref != null -> env(ref)?.ifEmpty { null }
                else -> rawKey
            }
            return LlmConfig(
                url = MiniYaml.string(y, "llm", "url") ?: env(URL_ENV)?.ifEmpty { null } ?: DEFAULT_URL,
                model = MiniYaml.string(y, "llm", "model") ?: env(MODEL_ENV)?.ifEmpty { null } ?: SimulLlm.DEFAULT_MODEL,
                apiKey = key,
                missingKeyEnv = ref.takeIf { it != null && key == null },
                thinking = when (val value = MiniYaml.string(y, "llm", "thinking")?.trim()?.lowercase()) {
                    null -> SimulLlm.THINKING_BY_DEFAULT
                    "true" -> true
                    "false" -> false
                    else -> throw IllegalArgumentException("llm.thinking '$value' — `true` or `false`")
                },
            )
        }
    }
}

data class SimulConfig(
    val agentVersion: String?,
    val app: String?,
    val llm: LlmConfig,
    val maxTurns: Int,
    val scrollLimit: Int,
    val display: DisplayProfile? = null,
    val device: DevicePins = DevicePins.NONE,
    val context: String? = null,
    val states: Map<String, String> = emptyMap(),
    val reportText: ReportText = ReportText.En,
    val processDeath: Boolean = true,
    val tv: OnTv = OnTv(),
    val traces: TraceCommands = TraceCommands(),
) {
    data class OnTv(val display: DisplayProfile? = null, val device: DevicePins = DevicePins.NONE, val context: String? = null)

    fun on(form: Form): SimulConfig = when (form) {
        Form.TOUCH -> this
        Form.TV -> copy(
            display = tv.display,
            device = tv.device,
            context = listOfNotNull(context, tv.context).joinToString("\n\n").ifEmpty { null },
        )
    }

    fun accountState(scenario: Scenario): String? = scenario.precondition?.let(::accountLine)

    fun accountLine(state: String): String? = states[state]?.let { "$state — $it" }

    companion object {
        fun load(file: File): SimulConfig {
            val y = if (file.isFile) MiniYaml.parse(file.readText()) else emptyMap()
            return SimulConfig(
                agentVersion = MiniYaml.string(y, "agentVersion"),
                app = MiniYaml.string(y, "app"),
                llm = LlmConfig.fromYaml(y),
                maxTurns = MiniYaml.string(y, "defaults", "maxTurns")?.toIntOrNull() ?: Defaults.MAX_TURNS_PER_STEP,
                scrollLimit = MiniYaml.string(y, "defaults", "scrollLimit")?.toIntOrNull() ?: Defaults.MAX_SCROLL_ROUNDS,
                display = DisplayProfile.fromConfig(
                    MiniYaml.string(y, "display", "sizeClass"),
                    MiniYaml.string(y, "display", "size"),
                    MiniYaml.string(y, "display", "density"),
                ),
                device = DevicePins.parse(y["device"], "config.yaml"),
                context = MiniYaml.string(y, "context")?.trim()?.ifEmpty { null },
                states = (y["states"] as? Map<*, *>)?.entries
                    ?.mapNotNull { (state, description) -> (description as? String)?.let { (state as String) to it.trim() } }
                    ?.toMap() ?: emptyMap(),
                reportText = ReportText.of(MiniYaml.string(y, "report", "lang"), file.name),
                processDeath = when (val value = MiniYaml.string(y, "processDeath")?.trim()?.lowercase()) {
                    null, "true" -> true
                    "false" -> false
                    else -> throw IllegalArgumentException("${file.name}: processDeath '$value' — `true` or `false`")
                },
                tv = OnTv(
                    display = DisplayProfile.fromConfig(
                        MiniYaml.string(y, "tv", "display", "sizeClass"),
                        MiniYaml.string(y, "tv", "display", "size"),
                        MiniYaml.string(y, "tv", "display", "density"),
                    ),
                    device = DevicePins.parse((y["tv"] as? Map<*, *>)?.get("device"), "${file.name} tv"),
                    context = MiniYaml.string(y, "tv", "context")?.trim()?.ifEmpty { null },
                ),
                traces = TraceCommands.fromYaml(y),
            )
        }
    }
}
