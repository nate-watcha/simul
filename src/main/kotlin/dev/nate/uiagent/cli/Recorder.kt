package dev.nate.uiagent.cli

import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.Origin
import dev.nate.uiagent.device.ActionListener
import dev.nate.uiagent.device.Among

internal object TraceTool {
    const val TAP = "tap"
    const val TYPE = "type"
    const val SCROLL = "scroll"
    const val SCROLL_TO_FIND = "scrollToFind"
    const val FOCUS = "focus"
    const val PRESS = "press"
    const val BACK = "back"

    val ALL = setOf(TAP, TYPE, SCROLL, SCROLL_TO_FIND, BACK, FOCUS, PRESS)
}

internal val TraceAction.scrolls: Boolean get() = tool == TraceTool.SCROLL || tool == TraceTool.SCROLL_TO_FIND

internal fun rejectedBeforeAnyGesture(toolResult: String): Boolean =
    toolResult.startsWith("ERROR") || toolResult.startsWith("AMBIGUOUS")

private const val WEB_ORIGIN = "web"

data class ActionMark(val tool: String, val target: String?, val atMs: Long)

class StepRecorder(
    private val stepIndex: Int,
    private val screenshot: ((name: String) -> String?)? = null,
    private val stepQuotes: List<String> = emptyList(),
) : ActionListener {

    val actions = mutableListOf<TraceAction>()
    val screenshots = mutableListOf<String>()
    val marks = mutableListOf<ActionMark>()
    private var toolCalls = 0
    private var lastCallStartedAtMs = 0L

    override fun before(tool: String, args: List<Pair<String, String>>) {
        if (tool !in TraceTool.ALL) return
        lastCallStartedAtMs = System.currentTimeMillis()
        shoot("step$stepIndex-${toolCalls + 1}-$tool-before")
    }

    override fun after(tool: String, args: List<Pair<String, String>>, resolved: LogicalElement?, result: String, among: Among?) {
        if (tool !in TraceTool.ALL) return
        toolCalls++
        shoot("step$stepIndex-$toolCalls-$tool-after")
        if (rejectedBeforeAnyGesture(result)) return
        val argsByName = args.toMap()
        marks += ActionMark(tool, markTarget(tool, resolved, argsByName), lastCallStartedAtMs)
        actions += when (tool) {
            TraceTool.TAP -> TraceAction(tool, target = targetOf(resolved, among))
            TraceTool.TYPE -> TraceAction(tool, target = targetOf(resolved, among), text = argsByName["text"])
            TraceTool.FOCUS -> TraceAction(
                tool,
                target = if (resolved != null) targetOf(resolved, among) else TraceTarget(resourceId = null, label = argsByName["target"], lastCoords = null),
                args = argsByName.filterKeys { it == "direction" },
            )
            TraceTool.SCROLL, TraceTool.SCROLL_TO_FIND, TraceTool.PRESS ->
                TraceAction(tool, args = args.associateTo(LinkedHashMap()) { it.first to it.second })
            else -> TraceAction(tool)
        }
    }

    private fun markTarget(tool: String, resolved: LogicalElement?, argsByName: Map<String, String>): String? = when (tool) {
        TraceTool.TAP, TraceTool.TYPE, TraceTool.FOCUS -> resolved?.label ?: resolved?.resourceId ?: argsByName["target"]
        TraceTool.SCROLL, TraceTool.SCROLL_TO_FIND ->
            listOfNotNull(argsByName["scrollable"], argsByName["direction"], argsByName["target"]).joinToString(" ").ifEmpty { null }
        TraceTool.PRESS -> listOfNotNull(argsByName["key"], argsByName["times"]?.takeIf { it != "1" }?.let { "×$it" }).joinToString(" ").ifEmpty { null }
        else -> null
    }

    private fun targetOf(resolved: LogicalElement?, among: Among?): TraceTarget {
        val nameTheStepQuotes = resolved?.label?.let { stepQuotes.firstOrNull { resolved.matchesExact(it) || resolved.matchesLoose(it) } }
        val placeAmongItsKind = among.takeIf { nameTheStepQuotes == null }
        val label = nameTheStepQuotes ?: resolved?.label
        return TraceTarget(
            resolved?.resourceId ?: placeAmongItsKind?.resourceId,
            label,
            resolved?.center,
            origin = if (resolved?.origin == Origin.WEB) WEB_ORIGIN else null,
            nth = placeAmongItsKind?.nth,
            labelIsWhole = label != null && resolved?.matchesExact(label) == true,
        )
    }

    private fun shoot(name: String) {
        val path = screenshot?.invoke(name) ?: return
        screenshots += path
    }
}

class SwitchableListener : ActionListener {
    var delegate: ActionListener? = null

    override fun before(tool: String, args: List<Pair<String, String>>) {
        delegate?.before(tool, args)
    }

    override fun after(tool: String, args: List<Pair<String, String>>, resolved: LogicalElement?, result: String, among: Among?) {
        delegate?.after(tool, args, resolved, result, among)
    }
}
