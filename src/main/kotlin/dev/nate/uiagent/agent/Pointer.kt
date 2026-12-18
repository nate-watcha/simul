package dev.nate.uiagent.agent

import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import kotlinx.coroutines.runBlocking

val POINTER_PROMPT = """
You are shown one step of an Android UI test that has ALREADY PASSED, and the screen it ended on.
Your only job: say which lines of the screen are the evidence that the step did what it says.

## Input

- STEP: the step as the test wrote it.
- WHY IT PASSED: what the tester said.
- SCREEN: one element per line, numbered. An indented line is inside the nearest less-indented line above it, so a line with lines under it is a GROUP (a dialog, a card, a list, a row).
- `+` marks a line that appeared in this step, `~` one whose state changed in this step.

## Choosing

- Pick the line a person would circle on a screenshot to show "here, this is why it passed".
- The evidence is the RESULT of the step, not the thing that was tapped — unless the tapped thing itself changed (it became checked or selected).
- When the result is a whole group (a screen that opened, a sheet, a list, a card that was added), pick the GROUP's line, not one text inside it.
- One line is usually the whole of it. Give a second or a third only when the step did or says more than one thing ("the tab is selected and the list shows"), never more than $MAX_POINTS.
- When the step says something is gone or not there, nothing on screen shows it: answer 0.

## Answer

Answer with the line numbers only, separated by commas. No words.
""".trimIndent()

const val MAX_POINTS = 3

private const val NOTHING_ON_SCREEN_SHOWS_IT = 0
private val INTEGER = Regex("-?\\d+")

fun pointAt(
    executor: PromptExecutor, model: LLModel, step: String, reason: String, numberedScreen: String, lines: Int,
    thinking: Boolean = SimulLlm.THINKING_BY_DEFAULT,
): List<Int>? {
    val question = prompt("simul-point", params = SimulLlm.params(thinking)) {
        system(POINTER_PROMPT)
        user("STEP: $step\nWHY IT PASSED: $reason\n\nSCREEN:\n$numberedScreen")
    }
    val said = runBlocking { executor.execute(question, model) }.textContent()
    return pointsIn(said, lines)
}

internal fun pointsIn(said: String, lines: Int): List<Int>? {
    val answered = INTEGER.findAll(said).mapNotNull { it.value.toIntOrNull() }.filter { it in NOTHING_ON_SCREEN_SHOWS_IT..lines }.toList()
    if (answered.isEmpty()) return null
    return answered.filter { it != NOTHING_ON_SCREEN_SHOWS_IT }.distinct().take(MAX_POINTS)
}
