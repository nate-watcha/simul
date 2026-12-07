package dev.nate.uiagent.agent

import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import kotlinx.coroutines.runBlocking

/**
 * What a replay holds a recorded step by, and what the report shows for it. A passed step gets a question
 * of its own: which lines of the screen show it? The runner turns the lines into the step's evidence (see
 * `Runner.pointed`). It is asked when the scenario's last step is done, not between
 * two steps — it carries none of the conversation, and a server that keeps one prefix warm would drop the scenario's
 * for it. The judge is not asked — what is appended to its work it reads badly (the `::` clause under a
 * diff was mostly ignored, and a `because` argument of report() came back as a sentence in 43 of 102 steps), while a
 * question that is the whole of a call it answers. The screen is given with line numbers and the answer is a number,
 * so there is nothing to copy wrong, and a line that is a group (a dialog, a card, a list) is a region.
 */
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

/** How many lines one step may be shown by. */
const val MAX_POINTS = 3

/** The lines (1-based) the model picked, none for "nothing on screen" (it answered 0), null when the answer held no number in range. */
fun pointAt(executor: PromptExecutor, model: LLModel, step: String, reason: String, numberedScreen: String, lines: Int): List<Int>? {
    val p = prompt("simul-point", params = SimulLlm.PARAMS) {
        system(POINTER_PROMPT)
        user("STEP: $step\nWHY IT PASSED: $reason\n\nSCREEN:\n$numberedScreen")
    }
    val said = runBlocking { executor.execute(p, model) }.textContent()
    return pointsIn(said, lines)
}

/** The answer of [pointAt] read: its numbers in range, in the order given, each once, at most [MAX_POINTS]. */
internal fun pointsIn(said: String, lines: Int): List<Int>? {
    val told = Regex("-?\\d+").findAll(said).mapNotNull { it.value.toIntOrNull() }.filter { it in 0..lines }.toList()
    return if (told.isEmpty()) null else told.filter { it > 0 }.distinct().take(MAX_POINTS)
}
