package dev.nate.uiagent.cli

import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import dev.nate.uiagent.Defaults
import dev.nate.uiagent.agent.ScenarioSession
import dev.nate.uiagent.agent.MAX_POINTS
import dev.nate.uiagent.agent.SimulLlm
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.handleOf

private const val ID_BEFORE_LABEL = ":"

interface StepExecutor {
    fun runStep(stepText: String, initialLayout: String?, criterion: String? = null): ScenarioSession.Verdict

    fun newSession(preparation: Boolean = false, account: String? = null) {}

    fun unavailable(): String? = null

    fun whatHoldsTheLastStep(stepText: String, screen: List<LogicalElement>, ofTheStep: Set<Int>): WhatHoldsTheStep? = null
}

class WhatHoldsTheStep(val lines: List<Int>, val namedButNotOnScreen: List<String> = emptyList())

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

    override fun whatHoldsTheLastStep(stepText: String, screen: List<LogicalElement>, ofTheStep: Set<Int>): WhatHoldsTheStep? {
        val names = session?.askWhatHoldsTheLastStep() ?: return null
        val lineOfEachName = names.map { it to lineNamed(it, screen, ofTheStep) }
        return WhatHoldsTheStep(
            lines = lineOfEachName.mapNotNull { (_, line) -> line }.distinct().take(MAX_POINTS),
            namedButNotOnScreen = lineOfEachName.filter { (_, line) -> line == null }.map { (name, _) -> name },
        )
    }

    private fun lineNamed(name: String, screen: List<LogicalElement>, ofTheStep: Set<Int>): Int? {
        val idThenLabel = name.split(ID_BEFORE_LABEL, limit = 2).takeIf { it.size == 2 }
        val named = screen.withIndex().filter { (_, element) ->
            handleOf(element) == name || element.resourceId == name ||
                (idThenLabel != null && element.resourceId == idThenLabel[0].trim() && element.label == idThenLabel[1].trim())
        }
        return (named.firstOrNull { (_, element) -> element.id in ofTheStep } ?: named.firstOrNull())?.let { it.index + 1 }
    }

    private fun openSession(): ScenarioSession {
        val accountStateOfSection = sectionAccount?.let { accountLine(it) ?: it } ?: accountState
        return ScenarioSession(client, controller, maxIterations, log, model,
            appContext = appContext, accountState = accountStateOfSection, preparation = sessionIsPreparation, thinking = thinking)
    }
}
