package dev.nate.uiagent.cli

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.Point
import dev.nate.uiagent.arr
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

/**
 * The committed replay trace (`<module>/src/simulTest/traces/<screen>/<scenario>.trace.json`). Serialization discipline for PR-diff
 * readability: 2-space pretty print, fixed key order (insertion order of buildJsonObject),
 * and NO volatile values — no timestamps, durations, or raw responses. lastCoords is the one
 * coordinate exception (replay hint) and is only rewritten when grounding actually fell back
 * to coordinates.
 */
data class TraceFile(
    val scenario: String,
    val agentVersion: String,
    val appVersionName: String?,
    val steps: List<TraceStep>,
    /** Display the recording ran under ("720x1280@320") — replay warns on mismatch. */
    val display: String? = null,
    /** `android` CLI version the recording observed with — replay warns on mismatch. */
    val androidCli: String? = null,
    /** OS of the device the recording ran on ("API 37") — replay on another one warns, and the report says so. */
    val os: String? = null,
)

data class TraceStep(
    val text: String,
    val actions: List<TraceAction>,
    /** Labels that newly appeared when this step succeeded — the deterministic pass gate. */
    val evidence: List<String>,
    /**
     * Structural evidence: elements that gained a stable state (selected/checked) during the
     * step, e.g. the bottom-nav tab that became selected — or lost one and gained none, e.g. a
     * like pressed again ([StateEvidence.on] false). Immune to dynamic content churn, so it is
     * the strongest replay proof for navigation/toggle steps.
     */
    val stateEvidence: List<StateEvidence> = emptyList(),
    /**
     * The `## title` section of the scenario this step belongs to; null — and omitted from JSON — for a
     * scenario without sections. Steps are found by section and position in it, so a section that a
     * recording skipped (its condition did not hold) keeps the steps an earlier recording left.
     */
    val section: String? = null,
    /**
     * The recording could not judge this step from the screen ([StepStatus.UNVERIFIABLE]); omitted from JSON when
     * false. A replay does what the step did and reports it as the recording did — it has no evidence to hold it by.
     */
    val unverifiable: Boolean = false,
    /**
     * The elements the recording's model pointed at as why the step passed ([dev.nate.uiagent.agent.pointAt]) — what
     * [evidence] and [stateEvidence] were made of, kept with where each was so the report can draw it. Empty, and
     * omitted from JSON, when it named nothing on screen. A replay holds the step by [evidence] and [stateEvidence]
     * and carries these into its result; a trace from before them replays by the evidence it has.
     */
    val because: List<Because> = emptyList(),
)

/**
 * [ref] is what a replay looks for: the resourceId of the element or of the component it is in, else its label;
 * [bounds] where the recording saw it; [inside] how many elements it groups (0 for one); [state] the state the step
 * gave it ("checked") or took from it ("≠selected") when that is what the replay holds — null for "it is there".
 */
data class Because(val ref: String, val bounds: Bounds? = null, val inside: Int = 0, val state: String? = null)

/**
 * [ref] is the element's resourceId when it has one, else its label. [on] false says the element is on screen
 * and does not carry [state] — what turning something off leaves (`textLike≠selected`). A layout writes a state
 * only while it is on, so "off" is never read off one screen: it is a state the screen before had on this element.
 */
data class StateEvidence(val ref: String, val state: String, val on: Boolean = true) {
    override fun toString() = if (on) "$ref=$state" else "$ref≠$state"
}

/**
 * One recorded tool execution. tap/type carry a grounding [target]; scroll/scrollToFind carry
 * their verbatim [args]; back/waitForChange carry nothing.
 */
data class TraceAction(
    val tool: String,
    val args: Map<String, String> = emptyMap(),
    val target: TraceTarget? = null,
    val text: String? = null,
)

/**
 * [origin] is "web" for elements grounded inside a WebView (resourceId then holds the DOM id
 * attribute); null — and omitted from JSON — for native elements, keeping old traces compatible.
 *
 * [nth] is which of the elements carrying [resourceId] this was, in screen order (0 = the first): the
 * cells of a list share one id and differ only in what they show, so "the first card" is the id and
 * its place, never the title it happened to hold when recorded. Written when the step did not name
 * the element by a quoted label — then [label] is content, kept for the report and as the way back
 * for a screen that no longer has the id. Null, and omitted from JSON, when the step named it.
 */
data class TraceTarget(
    val resourceId: String?,
    val label: String?,
    val lastCoords: Point?,
    val origin: String? = null,
    val nth: Int? = null,
)

object TraceJson {

    // ------------------------------------------------------------------ write

    fun render(t: TraceFile): String = prettyJson.encodeToString(JsonObject.serializer(), toJson(t)) + "\n"

    fun write(t: TraceFile, file: File) {
        file.parentFile?.mkdirs()
        file.writeText(render(t))
    }

    fun toJson(t: TraceFile): JsonObject = buildJsonObject {
        put("scenario", t.scenario)
        put("recordedWith", buildJsonObject {
            put("agentVersion", t.agentVersion)
            put("appVersionName", t.appVersionName?.let(::JsonPrimitive) ?: JsonNull)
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
        if (s.because.isNotEmpty()) put("because", buildJsonArray {
            s.because.forEach { b ->
                add(buildJsonObject {
                    put("ref", b.ref)
                    b.state?.let { put("state", it) }
                    b.bounds?.let { r -> put("bounds", buildJsonArray { listOf(r.x0, r.y0, r.x1, r.y1).forEach { add(JsonPrimitive(it)) } }) }
                    if (b.inside > 0) put("inside", b.inside)
                })
            }
        })
        put("actions", buildJsonArray { s.actions.forEach { add(actionJson(it)) } })
        put("evidence", buildJsonObject {
            put("appeared", buildJsonArray { s.evidence.forEach { add(JsonPrimitive(it)) } })
            // states turned off are a list of their own: a runner from before them reads `states` as states
            // that are on, and one that does not know `off` replays the step as it did before
            for ((key, on) in listOf("states" to true, "off" to false)) {
                val of = s.stateEvidence.filter { it.on == on }
                if (of.isNotEmpty()) put(key, buildJsonArray { of.forEach { se -> add(buildJsonObject { put("ref", se.ref); put("state", se.state) }) } })
            }
        })
    }

    fun actionJson(a: TraceAction): JsonObject = buildJsonObject {
        put("tool", a.tool)
        a.target?.let { t ->
            put("target", buildJsonObject {
                put("resourceId", t.resourceId?.let(::JsonPrimitive) ?: JsonNull)
                t.nth?.let { put("nth", it) }
                put("label", t.label?.let(::JsonPrimitive) ?: JsonNull)
                put("lastCoords", t.lastCoords?.let { c ->
                    buildJsonArray { add(JsonPrimitive(c.x)); add(JsonPrimitive(c.y)) }
                } ?: JsonNull)
                t.origin?.let { put("origin", it) }
            })
        }
        a.text?.let { put("text", it) }
        if (a.args.isNotEmpty()) {
            put("args", buildJsonObject { a.args.forEach { (k, v) -> put(k, v) } })
        }
    }

    // ------------------------------------------------------------------ read

    fun read(file: File): TraceFile = parse(file.readText())

    fun parse(text: String): TraceFile {
        val o = json.parseToJsonElement(text).jsonObject
        val recorded = o.obj("recordedWith")
        return TraceFile(
            scenario = o.str("scenario") ?: "",
            agentVersion = recorded?.str("agentVersion") ?: "",
            appVersionName = recorded?.str("appVersionName"),
            steps = o.arr("steps")?.map { parseStep(it.jsonObject) } ?: emptyList(),
            display = recorded?.str("display"),
            androidCli = recorded?.str("androidCli"),
            os = recorded?.str("os"),
        )
    }

    private fun parseStep(o: JsonObject): TraceStep {
        val evidence = o.obj("evidence")
        return TraceStep(
            text = o.str("text") ?: "",
            actions = o.arr("actions")?.map { parseAction(it.jsonObject) } ?: emptyList(),
            evidence = evidence?.strList("appeared") ?: emptyList(),
            stateEvidence = listOf("states" to true, "off" to false).flatMap { (key, on) ->
                evidence?.arr(key)?.mapNotNull { el ->
                    val se = el as? JsonObject ?: return@mapNotNull null
                    StateEvidence(se.str("ref") ?: return@mapNotNull null, se.str("state") ?: return@mapNotNull null, on)
                } ?: emptyList()
            },
            section = o.str("section"),
            unverifiable = o.str("unverifiable") == "true",
            // one object in a trace from when a step had one
            because = (o.arr("because")?.mapNotNull { it as? JsonObject } ?: listOfNotNull(o.obj("because"))).mapNotNull { b ->
                val at = b.arr("bounds")?.mapNotNull { (it as? JsonPrimitive)?.content?.toIntOrNull() }?.takeIf { it.size == 4 }
                Because(b.str("ref") ?: return@mapNotNull null, at?.let { Bounds(it[0], it[1], it[2], it[3]) }, b.str("inside")?.toIntOrNull() ?: 0, b.str("state"))
            },
        )
    }

    private fun parseAction(o: JsonObject): TraceAction {
        val target = o.obj("target")?.let { t ->
            TraceTarget(
                resourceId = t.str("resourceId"),
                label = t.str("label"),
                lastCoords = t.arr("lastCoords")?.takeIf { it.size >= 2 }
                    ?.let { Point(it[0].jsonPrimitive.int, it[1].jsonPrimitive.int) },
                origin = t.str("origin"),
                nth = (t["nth"] as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull?.toIntOrNull(),
            )
        }
        return TraceAction(
            tool = o.str("tool") ?: "",
            args = o.obj("args")?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }
                ?.toMap(LinkedHashMap()) ?: emptyMap(),
            target = target,
            text = o.str("text"),
        )
    }
}
