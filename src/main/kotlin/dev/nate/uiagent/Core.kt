package dev.nate.uiagent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

internal val json = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

internal val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
internal fun JsonObject.strList(key: String): List<String> = arr(key)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

object Defaults {
    const val MAX_TURNS_PER_STEP = 12
    const val MAX_SCROLL_ROUNDS = 3
}

data class Point(val x: Int, val y: Int) {
    fun squaredDistanceTo(o: Point): Int {
        val dx = x - o.x
        val dy = y - o.y
        return dx * dx + dy * dy
    }
}

data class Bounds(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    val width get() = x1 - x0
    val height get() = y1 - y0
    val centerX get() = (x0 + x1) / 2
    val centerY get() = (y0 + y1) / 2

    operator fun contains(p: Point): Boolean = p.x in x0..x1 && p.y in y0..y1
}

data class RawNode(
    val interactions: List<String>,
    val state: List<String>,
    val text: String?,
    val contentDesc: String?,
    val resourceId: String?,
    val center: Point,
    val bounds: Bounds?,
    val children: List<RawNode> = emptyList(),
    val hasTestTag: Boolean = false,
) {
    val isInteractive get() = interactions.isNotEmpty()
    val ownLabel get() = combineLabel(text, contentDesc)
}

enum class Origin { NATIVE, WEB }

data class LogicalElement(
    val id: Int,
    val label: String?,
    val resourceId: String?,
    val interactions: List<String>,
    val state: List<String>,
    val kind: String?,
    val center: Point,
    val bounds: Bounds?,
    val origin: Origin = Origin.NATIVE,
    val parentId: Int? = null,
) {
    val words: List<String> get() = label?.split(LABEL_PART_SEPARATOR).orEmpty()

    fun matchesExact(t: String): Boolean =
        label.equals(t, ignoreCase = true) ||
            words.any { it.equals(t, ignoreCase = true) } ||
            resourceId.equals(t, ignoreCase = true)

    fun matchesLoose(t: String): Boolean = label?.contains(t, ignoreCase = true) == true

    companion object {
        const val KIND_LABEL = "label"
    }
}

class LogicalLayout(
    val elements: List<LogicalElement>,
    val webNote: String? = null,
    val packages: Set<String> = emptySet(),
) {
    val hasWeb: Boolean by lazy { elements.any { it.origin == Origin.WEB } }
}

fun depthsOf(elements: List<LogicalElement>): IntArray {
    val depthById = HashMap<Int, Int>()
    return IntArray(elements.size) { i ->
        val element = elements[i]
        val depth = element.parentId?.let { depthById[it] }?.plus(1) ?: 0
        depthById[element.id] = depth
        depth
    }
}

fun pruneReparent(elements: List<LogicalElement>, keep: (LogicalElement) -> Boolean): List<LogicalElement> {
    val byId = elements.associateBy { it.id }
    val keptIds = HashSet<Int>()
    val kept = ArrayList<LogicalElement>()
    for (element in elements) {
        if (!keep(element)) continue
        var nearestKeptAncestor = element.parentId
        while (nearestKeptAncestor != null && nearestKeptAncestor !in keptIds) nearestKeptAncestor = byId[nearestKeptAncestor]?.parentId
        keptIds += element.id
        kept += if (nearestKeptAncestor == element.parentId) element else element.copy(parentId = nearestKeptAncestor)
    }
    return kept
}

private const val LABEL_PART_SEPARATOR = " / "
private val WHITESPACE_RUN = Regex("\\s+")

private fun collapseWhitespace(s: String?): String? = s?.replace(WHITESPACE_RUN, " ")?.trim()?.ifEmpty { null }

private fun combineLabel(text: String?, contentDesc: String?): String? =
    listOfNotNull(collapseWhitespace(text), collapseWhitespace(contentDesc)).distinct()
        .takeIf { it.isNotEmpty() }?.joinToString(LABEL_PART_SEPARATOR)
