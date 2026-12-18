package dev.nate.uiagent.cli

import dev.nate.uiagent.agent.LlmStats
import dev.nate.uiagent.agent.llmFromJson
import dev.nate.uiagent.agent.llmJson
import dev.nate.uiagent.arr
import dev.nate.uiagent.bool
import dev.nate.uiagent.int
import dev.nate.uiagent.json
import dev.nate.uiagent.long
import dev.nate.uiagent.obj
import dev.nate.uiagent.prettyJson
import dev.nate.uiagent.str
import dev.nate.uiagent.strList
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

data class RunSummary(
    val label: String,
    val mode: String,
    val startedAt: String,
    val durationMs: Long,
    val agentVersion: String,
    val appVersionName: String?,
    val device: String?,
    val scenarios: List<ScenarioOutcome>,
    val androidCli: String? = null,
    val app: String? = null,
    val endedAt: String? = null,
)

object OutcomeStatus {
    const val PASSED = "PASSED"
    const val FAILED = "FAILED"
    const val SKIPPED = "SKIPPED"
    const val CRASH = "CRASH"
}

data class RestoreOutcome(val status: String, val reason: String?) {
    val failed get() = status == OutcomeStatus.FAILED
}

data class ScenarioOutcome(
    val name: String,
    val path: String,
    val tags: List<String>,
    val status: String,
    val mode: String?,
    val durationMs: Long,
    val reportDir: String?,
    val traceUpdated: Boolean,
    val passedSteps: Int,
    val failedSteps: Int,
    val skippedSteps: Int,
    val failedStep: FailedStep?,
    val reason: String?,
    val llm: LlmStats? = null,
    val video: String? = null,
    val description: String = "",
    val unverifiableSteps: Int = 0,
    val restore: RestoreOutcome? = null,
) {
    val screenDidNotComeBack get() = restore?.failed == true
    val passed get() = status == OutcomeStatus.PASSED
    val failed get() = status == OutcomeStatus.FAILED
    val skipped get() = status == OutcomeStatus.SKIPPED
    val crashed get() = status == OutcomeStatus.CRASH
}

data class FailedStep(
    val index: Int,
    val text: String,
    val reason: String?,
    val screenshot: String?,
    val screen: List<String> = emptyList(),
) {
    val isSetup: Boolean get() = reason?.startsWith("setup failed") == true
}

private const val SCENARIO_SUFFIX = ".md"
private const val RUN_SEPARATOR = "@"

fun scenarioPath(project: SimulProject, md: File, scenario: Scenario): String =
    project.shown(project.relOf(md)) + (scenario.run?.let { "$RUN_SEPARATOR$it" } ?: "")

fun traceRelPath(path: String): String {
    val runMark = SCENARIO_SUFFIX + RUN_SEPARATOR
    val runAt = path.indexOf(runMark)
    return if (runAt >= 0) path.substring(0, runAt) + RUN_SEPARATOR + path.substring(runAt + runMark.length) + SimulProject.TRACE_SUFFIX
    else path.removeSuffix(SCENARIO_SUFFIX) + SimulProject.TRACE_SUFFIX
}

fun outcomeOf(project: SimulProject, md: File, scenario: Scenario, r: ScenarioRunResult): ScenarioOutcome {
    val firstFailedStep = r.steps.firstOrNull { it.status == StepStatus.FAILED }
    val stepCarryingSetupFailure = r.steps.firstOrNull { it.reason != null }.takeIf { r.status == StepStatus.FAILED }
    val reportDir = r.reportDir?.relativeToOrSelf(project.appRoot)?.path
    return ScenarioOutcome(
        name = scenario.name,
        path = scenarioPath(project, md, scenario),
        tags = scenario.tags,
        status = r.status.name,
        mode = r.steps.firstNotNullOfOrNull { it.ranBy },
        durationMs = r.durationMs,
        reportDir = reportDir,
        traceUpdated = r.updatedTrace != null,
        passedSteps = r.steps.count { it.status == StepStatus.PASSED },
        failedSteps = r.steps.count { it.status == StepStatus.FAILED },
        skippedSteps = r.steps.count { it.status == StepStatus.SKIPPED },
        unverifiableSteps = r.steps.count { it.status == StepStatus.UNVERIFIABLE },
        failedStep = (firstFailedStep ?: stepCarryingSetupFailure)?.let { step ->
            FailedStep(
                index = step.index,
                text = step.text,
                reason = step.reason,
                screenshot = step.screenshots.lastOrNull()?.let { shot -> reportDir?.let { "$it/$shot" } ?: shot },
                screen = step.screenWhenFailed,
            )
        },
        reason = null,
        llm = r.llm,
        video = r.video?.file?.relativeToOrSelf(project.appRoot)?.path,
        description = ModeData.plain(fillValues(scenario.description, r.values), scenario.modeValues.keys),
        restore = r.restore?.let { RestoreOutcome(it.writtenStatus, it.reason) },
    )
}

fun outcomeWithout(project: SimulProject, md: File, scenario: Scenario, status: String, reason: String, crashLog: File? = null): ScenarioOutcome =
    ScenarioOutcome(
        name = scenario.name,
        path = scenarioPath(project, md, scenario),
        tags = scenario.tags,
        status = status,
        mode = null,
        durationMs = 0,
        reportDir = crashLog?.relativeToOrSelf(project.appRoot)?.path,
        traceUpdated = false,
        passedSteps = 0, failedSteps = 0, skippedSteps = scenario.steps.size,
        failedStep = null,
        reason = reason,
        description = scenario.description,
    )

object RunSummaryJson {
    private const val ISO_8601_WITH_OFFSET = "yyyy-MM-dd'T'HH:mm:ssXXX"

    fun stamp(atMs: Long = System.currentTimeMillis()): String = SimpleDateFormat(ISO_8601_WITH_OFFSET).format(Date(atMs))

    fun write(s: RunSummary, file: File) {
        file.absoluteFile.parentFile?.mkdirs()
        file.writeText(prettyJson.encodeToString(JsonObject.serializer(), toJson(s)) + "\n")
    }

    fun toJson(s: RunSummary): JsonObject = buildJsonObject {
        put("label", s.label)
        put("mode", s.mode)
        put("startedAt", s.startedAt)
        s.endedAt?.let { put("endedAt", it) }
        put("durationMs", s.durationMs)
        s.app?.let { put("app", it) }
        put("env", buildJsonObject {
            put("agentVersion", s.agentVersion)
            put("appVersionName", s.appVersionName)
            put("device", s.device)
            s.androidCli?.let { put("androidCli", it) }
        })
        put("scenarios", buildJsonArray { s.scenarios.forEach { add(outcomeJson(it)) } })
    }

    private fun outcomeJson(o: ScenarioOutcome): JsonObject = buildJsonObject {
        put("name", o.name)
        put("path", o.path)
        put("tags", buildJsonArray { o.tags.forEach { add(JsonPrimitive(it)) } })
        put("status", o.status)
        put("mode", o.mode)
        put("durationMs", o.durationMs)
        put("reportDir", o.reportDir)
        put("traceUpdated", o.traceUpdated)
        put("steps", buildJsonObject {
            put("passed", o.passedSteps)
            put("failed", o.failedSteps)
            put("skipped", o.skippedSteps)
            if (o.unverifiableSteps > 0) put("unverifiable", o.unverifiableSteps)
        })
        o.failedStep?.let { put("failedStep", failedStepJson(it)) }
        o.reason?.let { put("reason", it) }
        o.llm?.let { put("llm", llmJson(it)) }
        o.video?.let { put("video", it) }
        if (o.description.isNotEmpty()) put("description", o.description)
        o.restore?.let { put("restore", restoreJson(it)) }
    }

    private fun restoreJson(r: RestoreOutcome): JsonObject = buildJsonObject {
        put("status", r.status)
        r.reason?.let { put("reason", it) }
    }

    private fun failedStepJson(f: FailedStep): JsonObject = buildJsonObject {
        put("index", f.index)
        put("text", f.text)
        put("reason", f.reason)
        put("screenshot", f.screenshot)
        if (f.screen.isNotEmpty()) put("screen", buildJsonArray { f.screen.forEach { add(JsonPrimitive(it)) } })
    }

    fun read(file: File): RunSummary = parse(file.readText())

    private fun parse(text: String): RunSummary {
        val o = json.parseToJsonElement(text).jsonObject
        val env = o.obj("env")
        return RunSummary(
            label = o.str("label") ?: "run",
            mode = o.str("mode") ?: "replay",
            startedAt = o.str("startedAt") ?: "",
            durationMs = o.long("durationMs") ?: 0,
            agentVersion = env?.str("agentVersion") ?: "",
            appVersionName = env?.str("appVersionName"),
            device = env?.str("device"),
            androidCli = env?.str("androidCli"),
            app = o.str("app"),
            endedAt = o.str("endedAt"),
            scenarios = o.arr("scenarios")?.map { outcomeFrom(it.jsonObject) } ?: emptyList(),
        )
    }

    private fun outcomeFrom(o: JsonObject): ScenarioOutcome {
        val steps = o.obj("steps")
        return ScenarioOutcome(
            name = o.str("name") ?: "",
            path = o.str("path") ?: (o.str("name") ?: ""),
            tags = o.strList("tags"),
            status = o.str("status") ?: OutcomeStatus.FAILED,
            mode = o.str("mode"),
            durationMs = o.long("durationMs") ?: 0,
            reportDir = o.str("reportDir"),
            traceUpdated = o.bool("traceUpdated") ?: false,
            passedSteps = steps?.int("passed") ?: 0,
            failedSteps = steps?.int("failed") ?: 0,
            skippedSteps = steps?.int("skipped") ?: 0,
            unverifiableSteps = steps?.int("unverifiable") ?: 0,
            failedStep = o.obj("failedStep")?.let(::failedStepFrom),
            reason = o.str("reason"),
            llm = llmFromJson(o.obj("llm")),
            video = o.str("video"),
            description = o.str("description") ?: "",
            restore = o.obj("restore")?.let { RestoreOutcome(it.str("status") ?: OutcomeStatus.FAILED, it.str("reason")) },
        )
    }

    private fun failedStepFrom(o: JsonObject) = FailedStep(
        index = o.int("index") ?: 0,
        text = o.str("text") ?: "",
        reason = o.str("reason"),
        screenshot = o.str("screenshot"),
        screen = o.strList("screen"),
    )
}
