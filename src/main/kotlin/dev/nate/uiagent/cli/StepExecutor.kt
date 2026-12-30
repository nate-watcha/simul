package dev.nate.uiagent.cli

import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import dev.nate.uiagent.Defaults
import dev.nate.uiagent.agent.ScenarioSession
import dev.nate.uiagent.agent.MAX_POINTS
import dev.nate.uiagent.agent.SimulLlm
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.ScreenAsATree
import dev.nate.uiagent.device.handleOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

private const val ID_BEFORE_LABEL = ":"

interface StepExecutor {
    fun runStep(stepText: String, initialLayout: String?, criterion: String? = null): ScenarioSession.Verdict

    fun newSession(preparation: Boolean = false, account: String? = null) {}

    fun unavailable(): String? = null

    fun whatHoldsTheLastStep(stepText: String, screen: List<LogicalElement>, ofTheStep: Set<Int>, screenBefore: List<LogicalElement> = emptyList()): WhatHoldsTheStep? = null
}

class WhatHoldsTheStep(val lines: List<Int>, val namedButNotOnScreen: List<String> = emptyList(), val gone: List<LogicalElement> = emptyList())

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

    override fun whatHoldsTheLastStep(stepText: String, screen: List<LogicalElement>, ofTheStep: Set<Int>, screenBefore: List<LogicalElement>): WhatHoldsTheStep? {
        val names = session?.askWhatHoldsTheLastStep() ?: return null
        val lineOfEachName = names.map { name ->
            val named = named(name, screen)
            name to (named.firstOrNull { it.id in ofTheStep } ?: named.firstOrNull())?.let { screen.indexOf(it) + 1 }
        }
        val notOnScreen = lineOfEachName.filter { (_, line) -> line == null }.map { (name, _) -> name }
        val goneByName = notOnScreen.mapNotNull { name -> named(name, screenBefore).firstOrNull()?.let { name to it } }.toMap()
        return WhatHoldsTheStep(
            lines = lineOfEachName.mapNotNull { (_, line) -> line }.distinct().take(MAX_POINTS),
            namedButNotOnScreen = notOnScreen - goneByName.keys,
            gone = goneByName.values.toList(),
        )
    }

    private fun named(answer: String, screen: List<LogicalElement>): List<LogicalElement> =
        lineAsShown(answer)?.let(ScreenAsATree(screen)::named) ?: namedInWords(answer, screen)

    private fun lineAsShown(answer: String): JsonObject? =
        runCatching { Json.parseToJsonElement(answer) as? JsonObject }.getOrNull()

    private fun namedInWords(name: String, screen: List<LogicalElement>): List<LogicalElement> {
        val idThenLabel = name.split(ID_BEFORE_LABEL, limit = 2).takeIf { it.size == 2 }
        return screen.filter { element ->
            handleOf(element) == name || element.resourceId == name ||
                (idThenLabel != null && element.resourceId == idThenLabel[0].trim() && element.label == idThenLabel[1].trim())
        }
    }

    private fun openSession(): ScenarioSession {
        val accountStateOfSection = sectionAccount?.let { accountLine(it) ?: it } ?: accountState
        return ScenarioSession(client, controller, maxIterations, log, model,
            appContext = appContext, accountState = accountStateOfSection, preparation = sessionIsPreparation, thinking = thinking)
    }
}
