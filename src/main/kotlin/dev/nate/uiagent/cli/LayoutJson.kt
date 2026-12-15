package dev.nate.uiagent.cli

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.Origin
import dev.nate.uiagent.Point
import dev.nate.uiagent.arr
import dev.nate.uiagent.int
import dev.nate.uiagent.json
import dev.nate.uiagent.str
import dev.nate.uiagent.strList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest

internal fun jsonStrings(values: Collection<String>): JsonArray = JsonArray(values.map(::JsonPrimitive))

internal fun jsonInts(vararg values: Int): JsonArray = JsonArray(values.map(::JsonPrimitive))

internal fun Bounds.cornersJson(): JsonArray = jsonInts(x0, y0, x1, y1)

internal fun JsonObject.ints(key: String): List<Int>? =
    arr(key)?.mapNotNull { (it as? JsonPrimitive)?.content?.toIntOrNull() }

internal fun JsonObject.bounds(key: String): Bounds? =
    ints(key)?.takeIf { it.size == 4 }?.let { (x0, y0, x1, y1) -> Bounds(x0, y0, x1, y1) }

object LayoutJson {

    data class Node(
        val id: Int,
        val parentId: Int?,
        val resourceId: String?,
        val label: String?,
        val bounds: Bounds?,
        val center: Point,
        val state: List<String>,
        val interactions: List<String>,
        val kind: String?,
    )

    fun write(elements: List<LogicalElement>, file: File) {
        file.parentFile?.mkdirs()
        file.writeText(elements.joinToString(",\n", prefix = "[\n", postfix = "\n]\n") { "  " + elementLine(it) })
    }

    private fun elementLine(e: LogicalElement): String = buildJsonObject {
        put("id", e.id)
        e.parentId?.let { put("parentId", it) }
        e.resourceId?.let { put("resourceId", it) }
        e.label?.let { put("label", it) }
        e.bounds?.let { put("bounds", it.cornersJson()) }
        put("center", jsonInts(e.center.x, e.center.y))
        if (e.state.isNotEmpty()) put("state", jsonStrings(e.state))
        if (e.interactions.isNotEmpty()) put("interactions", jsonStrings(e.interactions))
        e.kind?.let { put("kind", it) }
        if (e.origin == Origin.WEB) put("origin", "web")
    }.toString()

    fun read(file: File): List<Node>? = runCatching {
        json.parseToJsonElement(file.readText()).jsonArray.map { readNode(it.jsonObject) }
    }.getOrNull()

    private fun readNode(o: JsonObject): Node {
        val center = o.ints("center")?.takeIf { it.size == 2 } ?: listOf(0, 0)
        return Node(
            id = o.int("id") ?: 0,
            parentId = o.int("parentId"),
            resourceId = o.str("resourceId"),
            label = o.str("label"),
            bounds = o.bounds("bounds"),
            center = Point(center[0], center[1]),
            state = o.strList("state"),
            interactions = o.strList("interactions"),
            kind = o.str("kind"),
        )
    }

    fun hash(stepLayouts: List<List<Node>>): String {
        val digest = MessageDigest.getInstance("SHA-1")
        for (nodes in stepLayouts) {
            for (node in nodes) digest.update(structureLine(node).toByteArray())
            digest.update("--\n".toByteArray())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(12)
    }

    private fun structureLine(node: Node): String {
        val b = node.bounds
        return "${node.resourceId ?: ""}@${b?.x0 ?: node.center.x},${b?.y0 ?: node.center.y},${b?.x1 ?: ""},${b?.y1 ?: ""}\n"
    }
}
