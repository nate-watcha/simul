package dev.nate.uiagent.device

import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.Point
import dev.nate.uiagent.depthsOf
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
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

private const val LABEL = "label"
private const val RESOURCE_ID = "resourceId"
private const val GROUP = "group"
private const val LIST = "list"
private const val ITEM = "item"
private const val NTH = "nth"

private const val APPEARED = "+"
private const val DISAPPEARED = "-"
private const val CHANGED = "~"

internal fun elementJson(e: LogicalElement): String = buildJsonObject {
    put(LABEL, handleOf(e))
    e.resourceId?.let { put(RESOURCE_ID, it) }
    whatItDoesAndHowItIs(e)
}.toString()

private fun JsonObjectBuilder.whatItDoesAndHowItIs(e: LogicalElement) {
    if (e.interactions.isNotEmpty()) putJsonArray("interactions") { e.interactions.forEach { add(JsonPrimitive(it)) } }
    if (e.state.isNotEmpty()) putJsonArray("state") { e.state.forEach { add(JsonPrimitive(it)) } }
    e.kind?.let { put("kind", it) }
}

class ScreenAsATree(private val elements: List<LogicalElement>) {
    private val holdingOthers = elements.mapNotNullTo(HashSet()) { it.parentId }
    private val byId = elements.associateBy { it.id }
    private val itemsByName: Map<String, List<LogicalElement>> = elements
        .filter { it.id in holdingOthers && it.resourceId != null }
        .groupBy { it.resourceId!! }
        .filterValues { severalOfAKind -> severalOfAKind.size > 1 }

    private fun holdsOthersWithNothingToRead(e: LogicalElement) = e.label == null && e.id in holdingOthers

    private fun nthOfItsKind(e: LogicalElement): Int? =
        e.resourceId?.let { itemsByName[it] }?.indexOfFirst { it.id == e.id }?.takeIf { it >= 0 }?.plus(1)

    fun line(e: LogicalElement): String {
        val nth = nthOfItsKind(e)
        return buildJsonObject {
            when {
                nth != null -> { put(ITEM, e.resourceId); put(NTH, nth); e.label?.let { put(LABEL, it) } }
                holdsOthersWithNothingToRead(e) -> put(if ("scrollable" in e.interactions) LIST else GROUP, handleOf(e))
                else -> { put(LABEL, handleOf(e)); e.resourceId?.let { put(RESOURCE_ID, it) } }
            }
            whatItDoesAndHowItIs(e)
        }.toString()
    }

    fun named(line: JsonObject): List<LogicalElement> {
        fun text(key: String) = (line[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        text(ITEM)?.let { name ->
            val nth = (line[NTH] as? JsonPrimitive)?.intOrNull
            return listOfNotNull(nth?.let { itemsByName[name]?.getOrNull(it - 1) })
        }
        (text(LIST) ?: text(GROUP))?.let { name ->
            val holders = elements.filter { holdsOthersWithNothingToRead(it) && handleOf(it) == name }
            val idItWasAnsweredWith = text(RESOURCE_ID) ?: name
            return holders.ifEmpty { elements.filter { it.resourceId == idItWasAnsweredWith } }
        }
        val label = text(LABEL)
        val id = text(RESOURCE_ID)
        if (label == null && id == null) return emptyList()
        return elements.filter { (label == null || handleOf(it) == label) && (id == null || it.resourceId == id) }
    }

    fun whole(): String = lines(marks = null, onlyMarkedAndWhatTheyAreInside = false)

    fun wholeWithMarks(marks: Map<Int, String>): String = lines(marks, onlyMarkedAndWhatTheyAreInside = false)

    fun cutTo(marks: Map<Int, String>): String = lines(marks, onlyMarkedAndWhatTheyAreInside = true)

    private fun lines(marks: Map<Int, String>?, onlyMarkedAndWhatTheyAreInside: Boolean): String {
        val shown = if (onlyMarkedAndWhatTheyAreInside) marks.orEmpty().keys.flatMapTo(HashSet()) { withWhatItIsInside(it) } else null
        val depths = depthsOf(elements)
        val markColumn = if (marks == null) 0 else 2
        return elements.withIndex()
            .filter { (_, e) -> shown == null || e.id in shown }
            .joinToString("\n") { (i, e) -> (marks?.get(e.id) ?: "").padEnd(markColumn) + "  ".repeat(depths[i]) + line(e) }
    }

    private fun withWhatItIsInside(id: Int): List<Int> =
        generateSequence(byId[id]) { e -> e.parentId?.let(byId::get) }.map { it.id }.toList()
}

fun renderFullLayout(elements: List<LogicalElement>): String =
    if (elements.isEmpty()) "(no elements)" else ScreenAsATree(elements).whole()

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

fun renderScreenAfter(diff: LayoutDiff, before: List<LogicalElement>, after: List<LogicalElement>): String {
    if (diff.isEmpty) {
        val suffix = if (diff.volatileSuppressed > 0) " (only auto-rotating content changed)" else ""
        return "NO CHANGE — the action had no visible effect.$suffix"
    }
    val changedByTheAction = diff.added.associate { it.id to APPEARED } + diff.changed.associate { it.id to CHANGED }
    val gone = diff.removed.associate { it.id to DISAPPEARED }
    val partOfTheScreenStayed = diff.added.size * 2 < after.size
    return listOfNotNull(
        "SCREEN NOW:",
        if (after.isEmpty()) "(no elements)" else ScreenAsATree(after).wholeWithMarks(changedByTheAction),
        "GONE:\n${ScreenAsATree(before).cutTo(gone)}".takeIf { gone.isNotEmpty() && partOfTheScreenStayed },
        "(${diff.volatileSuppressed} auto-rotating elements changed by themselves and are not marked)".takeIf { diff.volatileSuppressed > 0 },
    ).joinToString("\n")
}

fun signature(elements: List<LogicalElement>): Set<String> =
    elements.map { "${diffKey(it)}@${it.center.x},${it.center.y}|${it.state.sorted().joinToString(",")}" }.toSet()
