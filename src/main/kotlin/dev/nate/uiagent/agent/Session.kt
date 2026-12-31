package dev.nate.uiagent.agent

import dev.nate.uiagent.Defaults
import ai.koog.agents.chatMemory.feature.ChatHistoryProvider
import ai.koog.agents.chatMemory.feature.ChatMemory
import ai.koog.agents.chatMemory.feature.InMemoryChatHistoryProvider
import ai.koog.agents.core.agent.GraphAIAgent
import ai.koog.agents.core.agent.config.AIAgentConfig
import ai.koog.agents.core.agent.exception.AIAgentMaxNumberOfIterationsReachedException
import ai.koog.agents.core.dsl.builder.node
import ai.koog.agents.core.dsl.builder.strategy
import ai.koog.agents.core.dsl.extension.ReceivedToolResults
import ai.koog.agents.core.dsl.extension.nodeExecuteTools
import ai.koog.agents.core.dsl.extension.nodeLLMRequest
import ai.koog.agents.core.dsl.extension.nodeLLMSendToolResults
import ai.koog.agents.core.dsl.extension.onTextMessage
import ai.koog.agents.core.dsl.extension.onToolCalls
import ai.koog.agents.features.eventHandler.feature.EventHandler
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.MessagePart
import dev.nate.uiagent.device.DeviceController
import kotlinx.coroutines.runBlocking
import java.util.UUID

internal const val NO_REPORT =
    "Your last message was text. A step ends only with the report() tool call, and a tool acts only when it is called as a tool. " +
        "Call the tool you meant, or call report() now with your verdict."

private const val PASSED = "PASSED"
private const val QUOTED_REPLY_MAX_CHARS = 120
private const val GRAPH_NODES_PER_TURN = 2
private const val GRAPH_NODES_AROUND_THE_TURNS = 5

class ScenarioSession(
    executor: PromptExecutor,
    private val controller: DeviceController,
    private val maxTurnsPerStep: Int = Defaults.MAX_TURNS_PER_STEP,
    log: (String) -> Unit = {},
    model: LLModel = SimulLlm.model(),
    history: ChatHistoryProvider = InMemoryChatHistoryProvider(),
    appContext: String? = null,
    accountState: String? = null,
    preparation: Boolean = false,
    thinking: Boolean = SimulLlm.THINKING_BY_DEFAULT,
) {
    data class Verdict(val passed: Boolean, val reason: String, val llm: LlmStats? = null, val unverifiable: Boolean = false)

    private val sessionId = "scenario-" + UUID.randomUUID()
    private val gate = StepGate()
    private val turns = TurnLog(log)

    private val agent: GraphAIAgent<String, String> = GraphAIAgent(
        promptExecutor = executor,
        agentConfig = AIAgentConfig(
            prompt = prompt("simul", params = SimulLlm.params(thinking)) { system(systemPrompt(appContext, accountState, preparation, tv = controller.remote != null)) },
            model = model,
            maxAgentIterations = maxTurnsPerStep * GRAPH_NODES_PER_TURN + GRAPH_NODES_AROUND_THE_TURNS,
        ),
        strategy = stepStrategy(),
        toolRegistry = deviceToolRegistry(controller, gate, turns),
    ) {
        install(ChatMemory) { chatHistoryProvider = history }
        install(EventHandler) {
            onLLMCallStarting { turns.llmStarted() }
            onLLMCallCompleted { ctx ->
                turns.llmCompleted(
                    toolCalls = ctx.response?.parts?.count { it is MessagePart.Tool.Call } ?: 0,
                    usage = ctx.response?.metaInfo,
                )
            }
            onToolValidationFailed { ctx -> turns.toolFailed(ctx.toolName) }
            onToolCallFailed { ctx -> turns.toolFailed(ctx.toolName) }
        }
    }

    private fun stepStrategy() = strategy<String, String>("simul-step") {
        val request by nodeLLMRequest("request")
        val execute by nodeExecuteTools("execute")
        val send by nodeLLMSendToolResults("send")
        val recordWithoutAsking by node<ReceivedToolResults, String>("record") { results ->
            llm.writeSession {
                appendPrompt { user { results.toolResults.forEach { toolResult(it.toMessagePart()) } } }
            }
            ""
        }

        edge(nodeStart forwardTo request)
        edge(request forwardTo execute onToolCalls { true })
        edge(request forwardTo nodeFinish onTextMessage { true })
        edge(execute forwardTo recordWithoutAsking onCondition { reported() || outOfTurns() })
        edge(recordWithoutAsking forwardTo nodeFinish)
        edge(execute forwardTo send)
        edge(send forwardTo execute onToolCalls { true })
        edge(send forwardTo nodeFinish onTextMessage { true })
    }

    fun runStep(stepText: String, initialLayout: String?, criterion: String? = null): Verdict {
        controller.resetVerdict()
        gate.pendingCriterion = criterion
        turns.reset()
        return try {
            var said = say(command(stepText, initialLayout))
            val answeredInTextWithTurnsLeft = !reported() && !outOfTurns()
            if (answeredInTextWithTurnsLeft) said = say(NO_REPORT)
            turns.flush()
            verdictAfter(lastTextReply = said)
        } catch (ex: Exception) {
            turns.flush()
            val koogRanOutOfIterations = generateSequence<Throwable>(ex) { it.cause }.any { it is AIAgentMaxNumberOfIterationsReachedException }
            if (koogRanOutOfIterations) noReportWithinTurns()
            else Verdict(false, "agent error: ${ex.message ?: ex.toString()}", turns.stats)
        }
    }

    fun askWhatHoldsTheLastStep(): List<String>? {
        gate.answeringInText = true
        return try {
            namesIn(say(if (controller.remote != null) WHAT_HOLDS_THE_STEP_ON_A_TV else WHAT_HOLDS_THE_STEP)).also { turns.tool("asked what holds the step") }
        } catch (ex: Exception) {
            null
        } finally {
            gate.answeringInText = false
            turns.flush()
        }
    }

    private fun command(stepText: String, initialLayout: String?): String = buildString {
        append("COMMAND: ").append(stepText)
        if (initialLayout != null) append("\n\nINITIAL LAYOUT:\n").append(initialLayout)
    }

    private fun say(message: String): String = runBlocking { agent.run(message, sessionId) }

    private fun reported(): Boolean = controller.verdict != null

    private fun outOfTurns(): Boolean = turns.turns >= maxTurnsPerStep

    private fun verdictAfter(lastTextReply: String): Verdict {
        val reported = controller.verdict
        return when {
            reported != null -> Verdict(
                passed = reported.status == PASSED,
                reason = reported.reason,
                llm = turns.stats,
                unverifiable = reported.status == DeviceController.UNVERIFIABLE,
            )
            outOfTurns() -> noReportWithinTurns()
            else -> Verdict(false, "no report() — agent said: ${lastTextReply.take(QUOTED_REPLY_MAX_CHARS)}", turns.stats)
        }
    }

    private fun noReportWithinTurns() = Verdict(false, "no report() within $maxTurnsPerStep turns", turns.stats)
}
