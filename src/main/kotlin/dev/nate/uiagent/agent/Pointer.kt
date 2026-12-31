package dev.nate.uiagent.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val MAX_POINTS = 5
private const val MAX_POINTS_OF_A_STEP_THAT_ACTED = 3

internal const val NOTHING_ON_SCREEN_SHOWS_IT = "NONE"

val WHAT_HOLDS_THE_STEP = """
The step is recorded as PASSED. One more thing, answered in text, with no tool call: say which element is the evidence that the step did what it says.
- Pick what a person would circle on a screenshot to show "here, this is why it passed".
- First look at what was tapped. When its own line is marked `~` because it became checked or selected, or stopped being so (a tab, a chip, a toggle), answer that line and nothing else: its state is the evidence.
- Otherwise the evidence is the RESULT of the step, not the thing that was tapped.
- When the step tapped a row and the screen of that row opened, pick the line there that reads what the row read (its title), not a list that any screen would have.
- Otherwise look at the content the step changed, below or beside what was tapped, and pick a line that appeared there (marked `+`). A bar, a tab or a field that stayed in its place and is marked `~` only because it took the focus shows nothing a replay can check: `focused` is not kept.
- When the step only took something away (it folded, closed or deleted something) and nothing appeared, answer the line that is gone (marked `-` under GONE).
- Answer ONE element. Give a second only when the step itself does or names two things, or put something in the place of something else: the line that appeared and the line that is gone. Never more than $MAX_POINTS_OF_A_STEP_THAT_ACTED. Never add a control that was there before the step and did not change (a back button, a title that stayed).
- Of the lines that would do, prefer one that carries a resourceId, or words the app itself wrote (a heading, a button), over content that differs from day to day (a title of a work, a name, a count, a date).
- A line that only holds other lines (a `group`, a `list`) may be answered when it is named by an id of its own. Never one named by `@x…y…`, nor an `item` without a `label`: pick the element inside it whose text or state shows what the step says.
- When the step only looked, the rule of ONE element does not hold: answer every element the step names, one line for each, up to $MAX_POINTS. Where the step says words the screen shows, answer the line that reads those words, not a value beside it.
- When the step scrolled to find something, answer the line it found.
- When nothing on screen and nothing that is gone shows it, answer $NOTHING_ON_SCREEN_SHOWS_IT.

Answer each element as a JSON line that copies what names it on its line, exactly as it was shown to you, without its mark: `{"label":"...","resourceId":"..."}`, `{"label":"..."}` when its line has no resourceId, `{"list":"..."}` or `{"group":"..."}` when its line is one, `{"item":"...","nth":2}` when its line is an item. One element a line. No other words.
""".trimIndent()

val WHAT_HOLDS_THE_STEP_ON_A_TV = """
The step is recorded as PASSED. One more thing, answered in text, with no tool call: say which elements are the evidence that the step did what it says.
- Pick what a person would circle on a screenshot to show "here, this is why it passed".
- The evidence is the RESULT of the step, not the thing that was tapped — unless the tapped thing itself changed (it became checked or selected).
- Answer ONE element. Give a second or a third only when the step itself does or names two or three things, never more than $MAX_POINTS_OF_A_STEP_THAT_ACTED. Never add a control that was there before the step and did not change (a back button, a title that stayed).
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
