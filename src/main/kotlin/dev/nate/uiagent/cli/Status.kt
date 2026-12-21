package dev.nate.uiagent.cli

import dev.nate.uiagent.ago
import java.io.File

data class StatusReport(
    val scenarios: List<ScenarioStatus>,
    val states: List<StateFile>,
    val strayTraces: List<String> = emptyList(),
)

enum class TraceState {
    NONE, OK, STALE;

    companion object {
        fun of(scenario: Scenario, traceFile: File): TraceState {
            if (!traceFile.isFile) return NONE
            val trace = runCatching { TraceJson.read(traceFile) }.getOrNull() ?: return STALE
            return if (trace.holdsTheStepsOf(scenario)) OK else STALE
        }
    }
}

data class ScenarioStatus(
    val relPath: String,
    val name: String,
    val steps: Int,
    val tags: List<String>,
    val trace: TraceState,
    val precondition: String?,
    val lastRun: LastRun?,
    val state: String? = null,
)

data class LastRun(
    val passed: Boolean,
    val mode: String,
    val at: Long,
    val durationMs: Long?,
)

data class StateFile(val name: String, val sizeBytes: Long, val modifiedAt: Long)

fun collectStatus(project: SimulProject): StatusReport {
    val scenarios = project.scenarioVariants().map { (md, scenario) ->
        ScenarioStatus(
            relPath = project.relOf(md),
            name = scenario.name,
            steps = scenario.steps.size,
            tags = scenario.tags,
            trace = project.traceState(md, scenario),
            precondition = scenario.precondition,
            lastRun = latestRun(project.runsDir, scenario.name),
            state = scenario.run,
        )
    }
    val states = (project.statesDir.listFiles { f -> f.isFile && f.extension == "tar" } ?: emptyArray())
        .map { StateFile(it.nameWithoutExtension, it.length(), it.lastModified()) }
        .sortedBy { it.name }
    return StatusReport(scenarios, states, project.strayTraces().map(project::traceShown))
}

private fun latestRun(runsDir: File, scenarioName: String): LastRun? =
    ReportDirs.latest(runsDir, scenarioName)?.let { File(it, ResultJson.FILE) }?.takeIf { it.isFile }?.let(ResultJson::readLastRun)

private const val NO_PRECONDITION = "-"

fun renderStatus(r: StatusReport, now: Long = System.currentTimeMillis(), color: Boolean = true): String {
    fun styled(style: (String) -> String, s: String) = if (color) style(s) else s
    val sb = StringBuilder()
    if (r.scenarios.isEmpty()) {
        sb.appendLine(NO_SCENARIOS)
    } else {
        val pathWidth = maxOf(8, r.scenarios.maxOf { TuiText.width(it.relPath) })
        val preconditionWidth = maxOf(5, r.scenarios.maxOf { TuiText.width(it.precondition ?: NO_PRECONDITION) })
        sb.appendLine(TuiText.pad("SCENARIO", pathWidth) + "  STEPS  TRACE   LAST RUN            " + TuiText.pad("STATE", preconditionWidth) + "  TAGS")
        for (s in r.scenarios) {
            val trace = when (s.trace) {
                TraceState.OK -> styled(TuiText::green, "ok    ")
                TraceState.STALE -> styled(TuiText::yellow, "stale!")
                TraceState.NONE -> styled(TuiText::dim, "none  ")
            }
            val lastRun = s.lastRun?.let {
                val mark = if (it.passed) styled(TuiText::green, "✓ PASSED") else styled(TuiText::red, "✗ FAILED")
                "$mark ${TuiText.pad(ago(now - it.at), 8)}"
            } ?: styled(TuiText::dim, TuiText.pad("never", 17))
            sb.appendLine(
                TuiText.pad(s.relPath, pathWidth) + "  " + TuiText.pad(s.steps.toString(), 5) + "  " + trace + "  " +
                    lastRun + "  " + TuiText.pad(s.precondition ?: NO_PRECONDITION, preconditionWidth) + "  " + s.tags.joinToString(",")
            )
        }
    }
    sb.appendLine()
    sb.append("states: ")
    if (r.states.isEmpty()) sb.append(styled(TuiText::dim, "(none — create with `simul state save <name>`)"))
    else sb.append(r.states.joinToString("  ") { "${it.name} (${it.sizeBytes / 1024}KB, ${ago(now - it.modifiedAt)})" })
    if (r.strayTraces.isNotEmpty()) {
        sb.appendLine().appendLine()
        sb.append(styled(TuiText::yellow, "traces with no scenario at their path") + " — move each with its scenario, or delete it:")
        r.strayTraces.forEach { sb.appendLine().append("  $it") }
    }
    return sb.toString()
}

fun areaOf(relPath: String): String = relPath.substringBeforeLast('/', "")
