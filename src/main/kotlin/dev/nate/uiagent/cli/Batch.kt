package dev.nate.uiagent.cli

import dev.nate.uiagent.device.DeviceNetwork
import dev.nate.uiagent.device.DeviceOps
import dev.nate.uiagent.device.DeviceSettings
import dev.nate.uiagent.device.DisplayProfile
import dev.nate.uiagent.device.SettingChange
import java.io.File

class BatchResult(
    val outcome: ScenarioOutcome,
    val result: ScenarioRunResult?,
    val deviceGone: Boolean = false,
    val verifiesRecording: Boolean = false,
) {
    val failsTheBatch: Boolean
        get() = outcome.failed || outcome.crashed || outcome.screenDidNotComeBack || (verifiesRecording && !outcome.passed)

    fun asVerificationOfRecording() = BatchResult(outcome, result, deviceGone, verifiesRecording = true)
}

internal fun needsNetwork(scenario: Scenario, config: SimulConfig): Boolean =
    (scenario.setup?.device?.network ?: config.device.network) != false

class BatchSession(
    private val project: SimulProject,
    private val ops: DeviceOps,
    private val log: (String) -> Unit,
    private val runsDir: File? = null,
    private val pause: (Long) -> Unit = Thread::sleep,
    private val failedWaysIn: MutableMap<String, String> = mutableMapOf(),
) : AutoCloseable {
    private var displayBeforePin: String? = null
    private val pinnedSettings = mutableListOf<SettingChange>()

    var deviceDown: String? = null
        private set

    private fun checkDevice(lookAgainAfterPause: Boolean) {
        if (deviceDown != null) return
        var why = ops.unresponsive() ?: return
        if (lookAgainAfterPause) {
            log("device: $why — looking again in ${RECHECK_MS / 1000}s")
            pause(RECHECK_MS)
            why = ops.unresponsive() ?: return log("device: answering again")
        }
        deviceDown = "device not responding: $why"
        log("device: not responding — $why. The scenarios that follow are not run.")
    }

    fun pin() {
        checkDevice(lookAgainAfterPause = false)
        if (deviceDown != null) return
        ops.wake()
        pinDisplay()
        DeviceSettings.apply(ops, project.config.device.settings, { log("device: $it — restored on exit") }, pinnedSettings)
    }

    private fun pinDisplay() {
        val wanted = project.config.display ?: return
        val current = ops.displayProfile()
        when {
            !ops.isDedicatedToSimul() -> log("warning: display profile $wanted ignored — ${DeviceSettings.NOT_DEDICATED}")
            current == wanted.toString() -> {}
            else -> {
                ops.setDisplay(wanted)
                displayBeforePin = current ?: UNKNOWN_DISPLAY
                log("display: forced to $wanted (${wanted.dpWidth}dp wide) — restored on exit")
            }
        }
    }

    fun run(
        md: File,
        scenario: Scenario,
        mode: RunMode,
        llm: LlmConfig,
        video: Boolean = false,
        scenarioLog: (String) -> Unit = log,
    ): BatchResult {
        val traceFile = project.traceFileFor(md, scenario)
        val trace = traceFile.takeIf { it.isFile }?.let { runCatching { TraceJson.read(it) }.getOrNull() }
        if (trace == null && mode != RunMode.LLM) return skippedForWantOfTrace(md, scenario, mode)
        val effectiveMode = if (mode == RunMode.AUTO) RunMode.REPLAY else mode

        deviceDown?.let { return notRunOnGoneDevice(md, scenario, it) }
        scenario.entryKey?.let { screen ->
            failedWaysIn[screen]?.let { why -> return skippedBehindFailedWayIn(md, scenario, screen, why) }
        }
        if (needsNetwork(scenario, project.config)) networkProblem()?.let { why ->
            val down = "device has $why"
            deviceDown = down
            log("device: $why. The scenarios that follow are not run on it.")
            return notRunOnGoneDevice(md, scenario, down)
        }
        if (scenario.precondition == null) {
            log("note: ${scenario.name} declares no appState/clearData — runs against the device's current state")
        }
        val result = try {
            executeScenario(project, md, scenario, trace, effectiveMode, llm, traceFile, ops, scenarioLog, video, runsDir)
        } catch (t: Throwable) {
            return crashed(md, scenario, t)
        }
        if (!result.passed) checkDevice(lookAgainAfterPause = true)
        val wayInWasJudged = SimulProject.isEntry(md) && deviceDown == null
        if (wayInWasJudged) rememberWayIn(project.entryKeyOf(md), result)
        return BatchResult(outcomeOf(project, md, scenario, result), result)
    }

    private fun skippedForWantOfTrace(md: File, scenario: Scenario, mode: RunMode): BatchResult {
        val why = if (mode == RunMode.AUTO) "no trace — authoring incomplete (record with --mode llm)"
                  else "no trace to replay (record with --mode llm)"
        log("SKIPPED ${scenario.name}: $why")
        return BatchResult(outcomeWithout(project, md, scenario, OutcomeStatus.SKIPPED, "no trace"), null)
    }

    private fun notRunOnGoneDevice(md: File, scenario: Scenario, why: String): BatchResult {
        log("CRASH ${scenario.name}: not run — $why")
        return BatchResult(outcomeWithout(project, md, scenario, OutcomeStatus.CRASH, "not run — $why"), null, deviceGone = true)
    }

    private fun skippedBehindFailedWayIn(md: File, scenario: Scenario, screen: String, why: String): BatchResult {
        log("SKIPPED ${scenario.name}: not run — the way in to '$screen' failed")
        return BatchResult(outcomeWithout(project, md, scenario, OutcomeStatus.SKIPPED, "${Site.WAY_IN_FAILED} '$screen' failed: $why"), null)
    }

    private fun networkProblem(): String? = try {
        DeviceNetwork.ensureOn(ops, { log("device: $it") }, pause)
    } catch (e: Exception) {
        "no network: ${e.message?.lineSequence()?.firstOrNull() ?: e}"
    }

    private fun crashed(md: File, scenario: Scenario, t: Throwable): BatchResult {
        val crashLog = writeCrashLog(project.runsDir, scenario.name, t)
        val what = "${t.javaClass.simpleName}: ${t.message ?: ""}".trim()
        log("CRASH ${scenario.name}: $what")
        log("  stack trace → ${crashLog.relativeTo(project.appRoot)}")
        checkDevice(lookAgainAfterPause = true)
        return BatchResult(outcomeWithout(project, md, scenario, OutcomeStatus.CRASH, what, crashLog = crashLog), null)
    }

    private fun rememberWayIn(screen: String, result: ScenarioRunResult) {
        if (result.passed) {
            failedWaysIn -= screen
        } else {
            failedWaysIn[screen] = result.steps.firstOrNull { it.status == StepStatus.FAILED }
                ?.let { "step ${it.index} — ${it.reason ?: "failed"}" } ?: "failed"
        }
    }

    override fun close() {
        if (pinnedSettings.isNotEmpty()) DeviceSettings.restore(ops, pinnedSettings) { log("device: $it") }
        displayBeforePin?.let(::restoreDisplay)
    }

    private fun restoreDisplay(before: String) {
        val profileBefore = DisplayProfile.parse(before)
        val restoredTo = if (profileBefore != null) before else "device default"
        runCatching { if (profileBefore != null) ops.setDisplay(profileBefore) else ops.resetDisplay() }
            .onSuccess { log("display: restored to $restoredTo") }
            .onFailure { e -> log("warning: could not restore the display to $restoredTo: ${e.message?.lineSequence()?.firstOrNull()}") }
    }

    private companion object {
        const val RECHECK_MS = 10_000L
        const val UNKNOWN_DISPLAY = "unknown"
    }
}
