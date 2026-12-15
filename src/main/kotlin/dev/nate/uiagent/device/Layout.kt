package dev.nate.uiagent.device

import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.Point
import dev.nate.uiagent.depthsOf
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

fun handleOf(e: LogicalElement): String =
    e.label ?: e.resourceId ?: syntheticHandle(e)

fun syntheticHandle(e: LogicalElement): String = syntheticHandle(e.center)

fun syntheticHandle(p: Point): String = "@x${p.x}y${p.y}"

private val syntheticHandleRegex = Regex("@x(-?\\d+)y(-?\\d+)")

fun parseSyntheticHandle(s: String): Point? =
    syntheticHandleRegex.matchEntire(s.trim())?.let { m -> Point(m.groupValues[1].toInt(), m.groupValues[2].toInt()) }

fun diffKey(e: LogicalElement): String =
    listOfNotNull(e.label, e.resourceId).joinToString("|").ifEmpty { syntheticHandle(e) }

internal fun elementJson(e: LogicalElement): String = buildJsonObject {
    put("label", handleOf(e))
    e.resourceId?.let { put("resourceId", it) }
    if (e.interactions.isNotEmpty()) putJsonArray("interactions") { e.interactions.forEach { add(JsonPrimitive(it)) } }
    if (e.state.isNotEmpty()) putJsonArray("state") { e.state.forEach { add(JsonPrimitive(it)) } }
    e.kind?.let { put("kind", it) }
}.toString()

fun renderFullLayout(elements: List<LogicalElement>): String {
    if (elements.isEmpty()) return "(no elements)"
    val depths = depthsOf(elements)
    return elements.mapIndexed { i, e -> "  ".repeat(depths[i]) + elementJson(e) }.joinToString("\n")
}

data class LayoutDiff(
    val added: List<LogicalElement>,
    val removed: List<LogicalElement>,
    val changed: List<LogicalElement>,
    val volatileSuppressed: Int,
) {
    val isEmpty get() = added.isEmpty() && removed.isEmpty() && changed.isEmpty()
}

fun computeDiff(
    old: List<LogicalElement>,
    new: List<LogicalElement>,
    volatileKeys: Set<String> = emptySet(),
): LayoutDiff {
    val oldByKey = old.groupBy(::diffKey)
    val newByKey = new.groupBy(::diffKey)

    val added = mutableListOf<LogicalElement>()
    val removed = mutableListOf<LogicalElement>()
    val changed = mutableListOf<LogicalElement>()
    var volatileSuppressed = 0

    for ((key, newElems) in newByKey) {
        val oldElems = oldByKey[key].orEmpty()
        val volatile = key in volatileKeys
        val appeared = newElems.size - oldElems.size
        if (appeared > 0) {
            if (volatile) volatileSuppressed += appeared
            else added += newElems.take(appeared)
        }
        val stateChanged = oldElems.isNotEmpty() && !sameStatesApartFromArrivalsAndDepartures(oldElems, newElems)
        if (stateChanged) {
            if (volatile) volatileSuppressed++
            else changed += newElems.first()
        }
    }
    for ((key, oldElems) in oldByKey) {
        val disappeared = oldElems.size - newByKey[key].orEmpty().size
        if (disappeared > 0) {
            if (key in volatileKeys) volatileSuppressed += disappeared
            else removed += oldElems.take(disappeared)
        }
    }
    return LayoutDiff(added, removed, changed, volatileSuppressed)
}

private fun sameStatesApartFromArrivalsAndDepartures(old: List<LogicalElement>, new: List<LogicalElement>): Boolean {
    val (fewer, more) = if (old.size <= new.size) old to new else new to old
    val unmatched = statesOf(more).toMutableList()
    return statesOf(fewer).all(unmatched::remove)
}

private fun statesOf(sameKey: List<LogicalElement>): List<List<String>> = sameKey.map { it.state.sorted() }

private const val MAX_DIFF_ENTRIES_PER_KIND = 25

fun renderDiff(diff: LayoutDiff): String {
    if (diff.isEmpty) {
        val suffix = if (diff.volatileSuppressed > 0) " (only auto-rotating content changed)" else ""
        return "NO CHANGE — the action had no visible effect.$suffix"
    }
    val sb = StringBuilder("LAYOUT DIFF:\n")
    fun section(sign: String, elems: List<LogicalElement>) {
        elems.take(MAX_DIFF_ENTRIES_PER_KIND).forEach { sb.append(sign).append(' ').append(elementJson(it)).append('\n') }
        if (elems.size > MAX_DIFF_ENTRIES_PER_KIND) sb.append("$sign … and ${elems.size - MAX_DIFF_ENTRIES_PER_KIND} more\n")
    }
    section("+", diff.added)
    section("-", diff.removed)
    diff.changed.take(MAX_DIFF_ENTRIES_PER_KIND).forEach { sb.append("~ ").append(elementJson(it)).append(" (state changed)\n") }
    if (diff.volatileSuppressed > 0) sb.append("(${diff.volatileSuppressed} auto-rotating elements omitted)\n")
    return sb.toString().trimEnd()
}

fun signature(elements: List<LogicalElement>): Set<String> =
    elements.map { "${diffKey(it)}@${it.center.x},${it.center.y}|${it.state.sorted().joinToString(",")}" }.toSet()
