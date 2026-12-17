package dev.nate.uiagent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs

object LayoutAdapter {

    private const val LABEL_WINDOW_DX = 60
    private const val LABEL_WINDOW_DY = 45

    private const val SCROLLABLE = "scrollable"
    private const val CLICKABLE = "clickable"

    fun adapt(rawJson: String): LogicalLayout = logicalLayout(parse(rawJson))

    internal fun logicalLayout(parsed: Parsed): LogicalLayout = LogicalLayout(logicalTree(parsed.roots), packages = parsed.packages)

    internal class Parsed(val roots: List<RawNode>, val packages: Set<String>)

    internal fun parse(rawJson: String): Parsed {
        val dump = jsonArrayBetweenCliNotices(rawJson) ?: return Parsed(emptyList(), emptySet())
        val nodeForest = if (dump.isWindowList()) dump.windowsTheUserActsIn().flatMap { it.arr("content").orEmpty() } else dump
        val packages = linkedSetOf<String>()
        return Parsed(nodeForest.flatMap { rawNodes(it, packages) }, packages)
    }

    private fun jsonArrayBetweenCliNotices(stdout: String): JsonArray? {
        val start = stdout.indexOf('[').takeIf { it >= 0 } ?: return null
        val end = stdout.lastIndexOf(']').takeIf { it > start } ?: return null
        return runCatching { json.parseToJsonElement(stdout.substring(start, end + 1)) }.getOrNull() as? JsonArray
    }

    private fun JsonArray.isWindowList(): Boolean =
        isNotEmpty() && all { it is JsonObject && it["content"] is JsonArray && it["center"] == null }

    private fun JsonArray.windowsTheUserActsIn(): List<JsonObject> {
        val applicationWindowsTopmostFirst = filterIsInstance<JsonObject>()
            .filter { it.string("type").equals("APPLICATION", ignoreCase = true) }
            .sortedByDescending { it.string("layer")?.toIntOrNull() ?: 0 }
        return applicationWindowsTopmostFirst.filter { it["active"].isTrue() }.ifEmpty { applicationWindowsTopmostFirst }
    }

    private fun rawNodes(element: JsonElement, packages: MutableSet<String>): List<RawNode> {
        val node = element as? JsonObject ?: return emptyList()
        if (node.isInvisibleInFullDump()) return emptyList()
        val children = node.arr("children").orEmpty().flatMap { rawNodes(it, packages) }
        val center = node.string("center")?.let(::parsePoint) ?: return children
        val fullResourceId = node.string("resource-id")
        fullResourceId?.let(::packageOf)?.let(packages::add)
        return listOf(
            RawNode(
                interactions = node.lowercaseNames("interactions"),
                state = node.lowercaseNames("state"),
                text = node.string("text"),
                contentDesc = node.string("content-desc"),
                resourceId = fullResourceId?.let(::shortResourceId),
                center = center,
                bounds = node.string("bounds")?.let(::parseBounds),
                children = children,
                hasTestTag = fullResourceId?.let(::isTestTag) == true,
            )
        )
    }

    private fun JsonObject.isInvisibleInFullDump(): Boolean = this["hidden"].isTrue() || this["off-screen"].isTrue()

    private fun JsonObject.string(key: String): String? = str(key)

    private fun JsonObject.lowercaseNames(key: String): List<String> =
        strList(key).map { it.lowercase() }

    private fun JsonElement?.isTrue(): Boolean = (this as? JsonPrimitive)?.contentOrNull == "true"

    private val PACKAGE_PREFIX = Regex("^[A-Za-z0-9_.]+:id/")

    internal fun shortResourceId(id: String): String = PACKAGE_PREFIX.replace(id, "")

    internal fun packageOf(id: String): String? = PACKAGE_PREFIX.find(id)?.value?.removeSuffix(":id/")

    internal fun isTestTag(id: String): Boolean = id.isNotBlank() && packageOf(id) == null

    private class Node(val raw: RawNode, var label: String?, val children: MutableList<Node>) {
        val isInteractive get() = raw.isInteractive
        val isText get() = !raw.isInteractive && label != null
        val isScrollable get() = SCROLLABLE in raw.interactions
        val isClickable get() = CLICKABLE in raw.interactions
        val isAddressableById get() = raw.resourceId != null
        val canBeNamedByItsOnlyText get() = isInteractive && label == null && !isScrollable

        fun descendants(): Sequence<Node> = children.asSequence().flatMap { sequenceOf(it) + it.descendants() }

        fun replaceChildren(replacement: List<Node>) {
            children.clear()
            children += replacement
        }

        fun spliceOutDescendants(removed: (Node) -> Boolean) {
            children.forEach { it.spliceOutDescendants(removed) }
            replaceChildren(children.flatMap { if (removed(it)) it.children else listOf(it) })
        }
    }

    private fun logicalTree(roots: List<RawNode>): List<LogicalElement> {
        val forest = Node(FOREST_ROOT, null, roots.map(::toNode).toMutableList())
        forest.spliceOutDescendants { !it.isInteractive && !it.isText && !it.raw.hasTestTag }
        nameByOnlyTextChild(forest)
        val interactives = forest.descendants().filter { it.isInteractive }.toList()
        nameByNearbyText(forest, labelOwners = interactives.filter { !it.isScrollable })
        val shadows = shadowsOfClickables(interactives)
        forest.spliceOutDescendants { it in shadows }
        return preOrderElements(forest)
    }

    private val FOREST_ROOT = RawNode(emptyList(), emptyList(), null, null, null, Point(0, 0), null)

    private fun toNode(raw: RawNode): Node = Node(raw, raw.ownLabel, raw.children.map(::toNode).toMutableList())

    private fun nameByOnlyTextChild(node: Node) {
        node.children.forEach(::nameByOnlyTextChild)
        if (!node.canBeNamedByItsOnlyText) return
        val onlyText = node.children.singleOrNull { it.isText }?.takeIf { it.children.isEmpty() } ?: return
        node.label = onlyText.label
        if (!onlyText.isAddressableById) node.children.remove(onlyText)
    }

    private fun nameByNearbyText(node: Node, labelOwners: List<Node>) {
        val remaining = mutableListOf<Node>()
        for (child in node.children) {
            val owner = if (child.isText) nearestWithinLabelWindow(child, labelOwners) else null
            val saysWhatOwnerSays = when {
                owner == null -> false
                owner.label == null -> {
                    owner.label = child.label
                    true
                }
                else -> owner.label == child.label
            }
            val consumed = saysWhatOwnerSays && !child.isAddressableById
            nameByNearbyText(child, labelOwners)
            if (consumed) remaining += child.children else remaining += child
        }
        node.replaceChildren(remaining)
    }

    private fun nearestWithinLabelWindow(text: Node, labelOwners: List<Node>): Node? =
        labelOwners
            .filter { withinLabelWindow(it.raw.center, text.raw.center) }
            .minByOrNull { it.raw.center.squaredDistanceTo(text.raw.center) }

    private fun shadowsOfClickables(interactives: List<Node>): Set<Node> {
        val shadows = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        interactives.filter { it.label != null }.groupBy { it.label }.values.forEach { sameLabel ->
            val clickables = sameLabel.filter { it.isClickable }
            sameLabel.filter { !it.isClickable }
                .filter { other -> clickables.any { occupySamePlace(it.raw, other.raw) } }
                .forEach { shadows.add(it) }
        }
        return shadows
    }

    private fun occupySamePlace(a: RawNode, b: RawNode): Boolean =
        if (a.bounds != null && b.bounds != null) a.bounds.intersects(b.bounds) else withinLabelWindow(a.center, b.center)

    private fun Bounds.intersects(o: Bounds): Boolean = x0 < o.x1 && o.x0 < x1 && y0 < o.y1 && o.y0 < y1

    private fun withinLabelWindow(a: Point, b: Point): Boolean =
        abs(a.x - b.x) <= LABEL_WINDOW_DX && abs(a.y - b.y) <= LABEL_WINDOW_DY

    private fun preOrderElements(forest: Node): List<LogicalElement> {
        val elements = ArrayList<LogicalElement>()
        fun emitChildrenOf(parent: Node, parentId: Int?) {
            for (node in parent.children) {
                val id = elements.size
                elements += LogicalElement(
                    id = id,
                    label = node.label,
                    resourceId = node.raw.resourceId,
                    interactions = node.raw.interactions,
                    state = node.raw.state,
                    kind = if (node.isText) LogicalElement.KIND_LABEL else null,
                    center = node.raw.center,
                    bounds = node.raw.bounds,
                    parentId = parentId,
                )
                emitChildrenOf(node, id)
            }
        }
        emitChildrenOf(forest, null)
        return elements
    }

    private val INTEGER = Regex("-?\\d+")

    private fun parsePoint(s: String): Point? =
        ints(s).let { if (it.size >= 2) Point(it[0], it[1]) else null }

    private fun parseBounds(s: String): Bounds? =
        ints(s).let { if (it.size >= 4) Bounds(it[0], it[1], it[2], it[3]) else null }

    private fun ints(s: String): List<Int> = INTEGER.findAll(s).map { it.value.toInt() }.toList()
}
