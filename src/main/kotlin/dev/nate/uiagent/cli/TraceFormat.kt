package dev.nate.uiagent.cli

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.Point
import dev.nate.uiagent.arr
import dev.nate.uiagent.bool
import dev.nate.uiagent.device.TappedPart
import dev.nate.uiagent.json
import dev.nate.uiagent.obj
import dev.nate.uiagent.prettyJson
import dev.nate.uiagent.str
import dev.nate.uiagent.strList
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

data class TraceFile(
    val scenario: String,
    val agentVersion: String,
    val appVersionName: String?,
    val steps: List<TraceStep>,
    val display: String? = null,
    val androidCli: String? = null,
    val os: String? = null,
)

data class TraceStep(
    val text: String,
    val actions: List<TraceAction>,
    val evidence: List<String>,
    val stateEvidence: List<StateEvidence> = emptyList(),
    val section: String? = null,
    val unverifiable: Boolean = false,
    val pointedAt: List<PointedElement> = emptyList(),
    val gone: List<String> = emptyList(),
)

data class InItem(val id: String, val nth: Int) {
    fun holding(what: String) = "$id #${nth + 1}$HOLDS$what"

    companion object {
        const val HOLDS = " › "
    }
}

internal fun heldBy(evidence: List<String>, states: List<StateEvidence>, pointedAt: List<PointedElement>, gone: List<String> = emptyList()): List<String> {
    val whereThePointedAre = pointedAt.filter { it.state == null }.groupBy({ it.ref }, { it.heldAs })
    return (evidence.flatMap { whereThePointedAre[it] ?: listOf(it) } + states.map { it.whereItIs } + gone.map(::asGone)).distinct()
}

internal fun asGone(ref: String) = "$ref gone"

data class PointedElement(
    val ref: String,
    val bounds: Bounds? = null,
    val inside: Int = 0,
    val state: String? = null,
    val item: InItem? = null,
    val changedByTheStep: Boolean = false,
    val readsOfTheTapped: TappedPart? = null,
    val reads: String? = null,
    val partOfItsLabel: Boolean = false,
) {
    fun isNamedBy(element: LogicalElement): Boolean = element.matchesExact(ref) || (partOfItsLabel && element.matchesLoose(ref))
    fun readsWordsOf(stepText: String): Boolean = reads != null || stepText.contains(ref, ignoreCase = true)

    val whereItIs: String get() = item?.holding(ref) ?: ref
    val heldAs: String get() = heldAs(whereItIs, changedByTheStep, readsOfTheTapped, reads)

    companion object {
        const val CHANGE_OF = "a change of"

        fun heldAs(whereItIs: String, changedByTheStep: Boolean, readsOfTheTapped: TappedPart?, reads: String? = null): String = when {
            reads != null -> "$whereItIs reading \"$reads\""
            readsOfTheTapped != null -> "$whereItIs reading ${readsOfTheTapped.id?.let { "$it of " }.orEmpty()}what was tapped"
            changedByTheStep -> "$CHANGE_OF $whereItIs"
            else -> whereItIs
        }
    }
}

data class StateEvidence(val ref: String, val state: String, val on: Boolean = true, val item: InItem? = null) {
    override fun toString() = if (on) "$ref=$state" else "$ref≠$state"
    val whereItIs: String get() = item?.holding(toString()) ?: toString()
}

data class TraceAction(
    val tool: String,
    val args: Map<String, String> = emptyMap(),
    val target: TraceTarget? = null,
    val text: String? = null,
)

data class TraceTarget(
    val resourceId: String?,
    val label: String?,
    val lastCoords: Point?,
    val origin: String? = null,
    val nth: Int? = null,
    val labelIsWhole: Boolean = false,
)

internal fun TraceFile.stepsOf(scenario: Scenario, section: Scenario.Section): List<TraceStep> =
    if (scenario.sections.isEmpty()) steps else steps.filter { it.section == section.title }

internal fun Scenario.sectionsOrTheWhole(): List<Scenario.Section> =
    sections.ifEmpty { listOf(Scenario.Section(title = "", description = "", first = 0, size = steps.size)) }

internal fun TraceFile.holdsTheStepsOf(scenario: Scenario): Boolean =
    scenario.sectionsOrTheWhole().filterNot { it.preparation }.all { section ->
        val recorded = stepsOf(scenario, section)
        section.steps.all { i -> recorded.getOrNull(i - section.first)?.text == scenario.steps[i] }
    }

internal fun JsonObject.objectsOrSingleObject(listKey: String, singleObjectKey: String = listKey): List<JsonObject> =
    arr(listKey)?.mapNotNull { it as? JsonObject } ?: listOfNotNull(obj(singleObjectKey))

object TraceJson {

    private val STATE_EVIDENCE_KEYS = listOf("states" to true, "off" to false)
    private const val IN_ITEM = "in"
    private const val CHANGED_BY_THE_STEP = "changed"
    private const val READS_OF_THE_TAPPED = "tapped"
    private const val PART_OF_THE_TAPPED = "part"
    private const val READS = "reads"
    private const val PART_OF_ITS_LABEL = "partOfItsLabel"
    private const val WHOLE_LABEL = "wholeLabel"
    private const val GONE = "gone"
    private val TOOLS_RECORDED_WITH_THE_ELEMENTS_LABEL = setOf(TraceTool.TAP, TraceTool.TYPE)

    fun render(t: TraceFile): String = prettyJson.encodeToString(JsonObject.serializer(), toJson(t)) + "\n"

    fun write(t: TraceFile, file: File) {
        file.parentFile?.mkdirs()
        file.writeText(render(t))
    }

    fun toJson(t: TraceFile): JsonObject = buildJsonObject {
        put("scenario", t.scenario)
        put("recordedWith", buildJsonObject {
            put("agentVersion", t.agentVersion)
            put("appVersionName", t.appVersionName)
            t.display?.let { put("display", it) }
            t.androidCli?.let { put("androidCli", it) }
            t.os?.let { put("os", it) }
        })
        put("steps", buildJsonArray { t.steps.forEach { add(stepJson(it)) } })
    }

    private fun stepJson(s: TraceStep): JsonObject = buildJsonObject {
        s.section?.let { put("section", it) }
        if (s.unverifiable) put("unverifiable", true)
        put("text", s.text)
        if (s.pointedAt.isNotEmpty()) put("because", buildJsonArray { s.pointedAt.forEach { add(becauseJson(it)) } })
        val quotedByTheStep = quotedLabels(s.text)
        put("actions", buildJsonArray { s.actions.forEach { add(actionJson(it, quotedByTheStep)) } })
        put("evidence", buildJsonObject {
            put("appeared", jsonStrings(s.evidence))
            if (s.gone.isNotEmpty()) put(GONE, jsonStrings(s.gone))
            for ((key, on) in STATE_EVIDENCE_KEYS) {
                val states = s.stateEvidence.filter { it.on == on }
                if (states.isNotEmpty()) put(key, buildJsonArray { states.forEach { add(stateEvidenceJson(it)) } })
            }
        })
    }

    private fun becauseJson(b: PointedElement): JsonObject = buildJsonObject {
        put("ref", b.ref)
        b.state?.let { put("state", it) }
        b.item?.let { put(IN_ITEM, itemJson(it)) }
        b.bounds?.let { put("bounds", it.cornersJson()) }
        if (b.inside > 0) put("inside", b.inside)
        if (b.changedByTheStep) put(CHANGED_BY_THE_STEP, true)
        b.readsOfTheTapped?.let { part -> put(READS_OF_THE_TAPPED, buildJsonObject { part.id?.let { put(PART_OF_THE_TAPPED, it) } }) }
        b.reads?.let { put(READS, it) }
        if (b.partOfItsLabel) put(PART_OF_ITS_LABEL, true)
    }

    private fun stateEvidenceJson(e: StateEvidence): JsonObject = buildJsonObject {
        put("ref", e.ref)
        put("state", e.state)
        e.item?.let { put(IN_ITEM, itemJson(it)) }
    }

    private fun itemJson(item: InItem): JsonObject = buildJsonObject {
        put("id", item.id)
        put("nth", item.nth)
    }

    private fun parseItem(o: JsonObject): InItem? {
        val item = o.obj(IN_ITEM) ?: return null
        return InItem(item.str("id") ?: return null, item.str("nth")?.toIntOrNull() ?: return null)
    }

    fun actionJson(a: TraceAction, quotedByTheStep: List<String> = emptyList()): JsonObject = buildJsonObject {
        put("tool", a.tool)
        a.target?.let { put("target", targetJson(it, wholeLabelGoesWithoutSaying = a.keptTheElementsOwnLabel(quotedByTheStep))) }
        a.text?.let { put("text", it) }
        if (a.args.isNotEmpty()) {
            put("args", buildJsonObject { a.args.forEach { (k, v) -> put(k, v) } })
        }
    }

    private fun targetJson(t: TraceTarget, wholeLabelGoesWithoutSaying: Boolean): JsonObject = buildJsonObject {
        put("resourceId", t.resourceId)
        t.nth?.let { put("nth", it) }
        put("label", t.label)
        if (t.labelIsWhole && !wholeLabelGoesWithoutSaying) put(WHOLE_LABEL, true)
        put("lastCoords", t.lastCoords?.let { jsonInts(it.x, it.y) } ?: JsonNull)
        t.origin?.let { put("origin", it) }
    }

    fun read(file: File): TraceFile = parse(file.readText())

    fun parse(text: String): TraceFile {
        val o = json.parseToJsonElement(text).jsonObject
        val recordedWith = o.obj("recordedWith")
        return TraceFile(
            scenario = o.str("scenario") ?: "",
            agentVersion = recordedWith?.str("agentVersion") ?: "",
            appVersionName = recordedWith?.str("appVersionName"),
            steps = o.arr("steps")?.map { parseStep(it.jsonObject) } ?: emptyList(),
            display = recordedWith?.str("display"),
            androidCli = recordedWith?.str("androidCli"),
            os = recordedWith?.str("os"),
        )
    }

    private fun parseStep(o: JsonObject): TraceStep {
        val evidence = o.obj("evidence")
        val text = o.str("text") ?: ""
        val quotedByTheStep = quotedLabels(text)
        return TraceStep(
            text = text,
            actions = o.arr("actions")?.map { parseAction(it.jsonObject).withTheLabelWholeUnlessQuoted(quotedByTheStep) } ?: emptyList(),
            evidence = evidence?.strList("appeared") ?: emptyList(),
            stateEvidence = STATE_EVIDENCE_KEYS.flatMap { (key, on) ->
                evidence?.arr(key)?.mapNotNull { (it as? JsonObject)?.let { e -> parseStateEvidence(e, on) } } ?: emptyList()
            },
            section = o.str("section"),
            unverifiable = o.str("unverifiable") == "true",
            pointedAt = o.objectsOrSingleObject("because").mapNotNull(::parseBecause),
            gone = evidence?.strList(GONE) ?: emptyList(),
        )
    }

    private fun parseStateEvidence(o: JsonObject, on: Boolean): StateEvidence? {
        val ref = o.str("ref") ?: return null
        val state = o.str("state") ?: return null
        return StateEvidence(ref, state, on, parseItem(o))
    }

    private fun parseBecause(o: JsonObject): PointedElement? {
        val ref = o.str("ref") ?: return null
        return PointedElement(ref, o.bounds("bounds"), o.str("inside")?.toIntOrNull() ?: 0, o.str("state"), parseItem(o), o.bool(CHANGED_BY_THE_STEP) == true, o.obj(READS_OF_THE_TAPPED)?.let { TappedPart(it.str(PART_OF_THE_TAPPED)) }).copy(reads = o.str(READS), partOfItsLabel = o.bool(PART_OF_ITS_LABEL) == true)
    }

    private fun parseAction(o: JsonObject): TraceAction = TraceAction(
        tool = o.str("tool") ?: "",
        args = o.obj("args")?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }
            ?.toMap(LinkedHashMap()) ?: emptyMap(),
        target = o.obj("target")?.let(::parseTarget),
        text = o.str("text"),
    )

    private fun TraceAction.keptTheElementsOwnLabel(quotedByTheStep: List<String>): Boolean =
        tool in TOOLS_RECORDED_WITH_THE_ELEMENTS_LABEL && target?.label != null && target.label !in quotedByTheStep

    private fun TraceAction.withTheLabelWholeUnlessQuoted(quotedByTheStep: List<String>): TraceAction =
        if (keptTheElementsOwnLabel(quotedByTheStep)) copy(target = target?.copy(labelIsWhole = true)) else this

    private fun parseTarget(o: JsonObject): TraceTarget = TraceTarget(
        resourceId = o.str("resourceId"),
        label = o.str("label"),
        lastCoords = o.arr("lastCoords")?.takeIf { it.size >= 2 }
            ?.let { Point(it[0].jsonPrimitive.int, it[1].jsonPrimitive.int) },
        origin = o.str("origin"),
        nth = (o["nth"] as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull?.toIntOrNull(),
        labelIsWhole = o.str(WHOLE_LABEL) == "true",
    )
}
