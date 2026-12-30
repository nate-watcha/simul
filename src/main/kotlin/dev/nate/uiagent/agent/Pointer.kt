package dev.nate.uiagent.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val MAX_POINTS = 3

internal const val NOTHING_ON_SCREEN_SHOWS_IT = "NONE"

val WHAT_HOLDS_THE_STEP = """
The step is recorded as PASSED. One more thing, answered in text, with no tool call: say which elements are the evidence that the step did what it says.
- Pick what a person would circle on a screenshot to show "here, this is why it passed".
- The evidence is the RESULT of the step, not the thing that was tapped — unless the tapped thing itself changed (it became checked or selected).
- Answer ONE element. Give a second or a third only when the step itself does or names two or three things, never more than $MAX_POINTS. Never add a control that was there before the step and did not change (a back button, a title that stayed).
- When the step says something is gone or not there, nothing on screen shows it: answer $NOTHING_ON_SCREEN_SHOWS_IT.
- Never pick a line that has nothing to read of its own and only holds other lines (a `group`, a `list`, an `item` without a `label`): pick the element inside it whose text or state shows what the step says.
- Pick from what this step brought: the lines its actions marked `+` or `~`. A line with no mark read the same before the action, so it shows nothing of the step. When the step only looked, pick the elements the step names.

Answer each element as a JSON line that copies what names it on its line, exactly as it was shown to you: `{"label":"...","resourceId":"..."}`, `{"label":"..."}` when its line has no resourceId, `{"item":"...","nth":2}` when its line is an item. One element a line. No other words.
""".trimIndent()

internal const val ANSWERED_IN_TEXT = "No tool was run: this question is answered in text, one element a line."

private val AROUND_A_NAME = charArrayOf('"', '\'', '`', '-', '*', ' ', '\t', ',')

internal fun namesIn(said: String): List<String>? {
    val lines = said.lines().map { it.trim(*AROUND_A_NAME) }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) return null
    return lines.filterNot(::saysNothingOnScreenShowsIt).distinct()
}

private fun saysNothingOnScreenShowsIt(answerLine: String): Boolean =
    answerLine.isTheWordForNothing() || answerLine.asAJsonLine()?.values?.let { named ->
        named.isNotEmpty() && named.all { it is JsonPrimitive && it.content.isTheWordForNothing() }
    } == true

private fun String.isTheWordForNothing(): Boolean = equals(NOTHING_ON_SCREEN_SHOWS_IT, ignoreCase = true)

private fun String.asAJsonLine(): JsonObject? = runCatching { Json.parseToJsonElement(this) as? JsonObject }.getOrNull()
