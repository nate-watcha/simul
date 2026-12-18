package dev.nate.uiagent.cli

import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import dev.nate.uiagent.Defaults
import dev.nate.uiagent.agent.ScenarioSession
import dev.nate.uiagent.agent.SimulLlm
import dev.nate.uiagent.agent.pointAt
import dev.nate.uiagent.device.DeviceController

interface StepExecutor {
    fun runStep(stepText: String, initialLayout: String?, criterion: String? = null): ScenarioSession.Verdict

    fun newSession(preparation: Boolean = false, account: String? = null) {}

    fun unavailable(): String? = null

    fun point(stepText: String, reason: String, numberedScreen: String, lines: Int): List<Int>? = null
}

class SessionStepExecutor(
    private val controller: DeviceController,
    private val executor: () -> PromptExecutor,
    private val model: LLModel = SimulLlm.model(),
    private val maxIterations: Int = Defaults.MAX_TURNS_PER_STEP,
    private val log: (String) -> Unit = {},
    private val appContext: String? = null,
    private val accountState: String? = null,
    private val accountLine: (String) -> String? = { null },
    private val problem: () -> String? = { null },
    private val thinking: Boolean = SimulLlm.THINKING_BY_DEFAULT,
) : StepExecutor {

    private val client by lazy(executor)
    private var session: ScenarioSession? = null
    private var sessionIsPreparation = false
    private var sectionAccount: String? = null

    override fun runStep(stepText: String, initialLayout: String?, criterion: String?): ScenarioSession.Verdict {
        val current = session ?: openSession().also { session = it }
        return current.runStep(stepText, initialLayout, criterion)
    }

    override fun newSession(preparation: Boolean, account: String?) {
        session = null
        sessionIsPreparation = preparation
        sectionAccount = account
    }

    override fun unavailable(): String? = problem()

    override fun point(stepText: String, reason: String, numberedScreen: String, lines: Int): List<Int>? =
        runCatching { pointAt(client, model, stepText, reason, numberedScreen, lines, thinking) }.getOrNull()

    private fun openSession(): ScenarioSession {
        val accountStateOfSection = sectionAccount?.let { accountLine(it) ?: it } ?: accountState
        return ScenarioSession(client, controller, maxIterations, log, model,
            appContext = appContext, accountState = accountStateOfSection, preparation = sessionIsPreparation, thinking = thinking)
    }
}
