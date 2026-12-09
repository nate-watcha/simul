package dev.nate.uiagent.cli

import dev.nate.uiagent.LogicalElement

private val valueRef = Regex("""\$([A-Za-z_][A-Za-z0-9_]*)""")

fun valueRefs(text: String): List<String> = valueRef.findAll(text).map { it.groupValues[1] }.distinct().toList()

fun fillValues(text: String, picked: Map<String, String>): String =
    if (picked.isEmpty()) text else valueRef.replace(text) { m -> picked[m.groupValues[1]] ?: m.value }

class ValuePicks(
    private val candidatesByName: Map<String, List<String>>,
    private val log: (String) -> Unit = {},
    private val choose: (List<String>) -> String = { it.random() },
) {
    private val picks = linkedMapOf<String, String>()
    private val templateOfFilled = mutableMapOf<String, String>()

    val picked: Map<String, String> get() = picks

    fun fillStep(written: String, screen: List<LogicalElement>): String {
        pickValuesNotOn(screen, written)
        quotedLabels(written).forEach { fill(it) }
        return fill(written)
    }

    fun fill(text: String): String =
        fillValues(text, picks).also { if (it != text) templateOfFilled.putIfAbsent(it, text) }

    fun template(text: String): String = templateOfFilled[text] ?: text

    fun fill(step: TraceStep): TraceStep =
        if (picks.isEmpty()) step else step.withStrings(rewrite = { fill(it) })

    fun template(step: TraceStep): TraceStep =
        if (picks.isEmpty()) step else step.withStrings(rewrite = { template(it) }, rewriteTyped = ::templateTyped)

    private fun pickValuesNotOn(screen: List<LogicalElement>, text: String) {
        for (name in valueRefs(text)) {
            if (name in picks) continue
            val candidates = candidatesByName[name] ?: continue
            val notOnScreen = candidates.filterNot { labelPresent(screen, it) }
            val value = if (notOnScreen.isEmpty()) candidates.first() else choose(notOnScreen)
            picks[name] = value
            templateOfFilled.putIfAbsent(value, "$$name")
            val onScreen = candidates - notOnScreen.toSet()
            log("    value \$$name = \"$value\"" + when {
                notOnScreen.isEmpty() -> " — every candidate is already on screen, a save of it may change nothing"
                onScreen.isNotEmpty() -> " (on screen now: ${onScreen.joinToString(", ") { "\"$it\"" }})"
                else -> ""
            })
        }
    }

    private fun templateTyped(typed: String): String = templateOfFilled[typed]
        ?: picks.entries.sortedByDescending { it.value.length }.fold(typed) { text, (name, value) -> text.replace(value, "$$name") }
}

private fun TraceStep.withStrings(rewrite: (String) -> String, rewriteTyped: (String) -> String = rewrite): TraceStep = copy(
    actions = actions.map { action ->
        action.copy(
            args = action.args.mapValuesTo(LinkedHashMap()) { rewrite(it.value) },
            target = action.target?.let { target -> target.copy(label = target.label?.let(rewrite)) },
            text = action.text?.let(rewriteTyped),
        )
    },
    evidence = evidence.map(rewrite),
    stateEvidence = stateEvidence.map { it.copy(ref = rewrite(it.ref)) },
    because = because.map { it.copy(ref = rewrite(it.ref)) },
)
