package dev.nate.uiagent.cli

import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.Point
import dev.nate.uiagent.ProcessError
import dev.nate.uiagent.agent.LlmStats
import dev.nate.uiagent.depthsOf
import dev.nate.uiagent.device.AdbOps
import dev.nate.uiagent.device.AppCrash
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.DeviceCost
import dev.nate.uiagent.device.DeviceNetwork
import dev.nate.uiagent.device.DeviceOps
import dev.nate.uiagent.device.DevicePins
import dev.nate.uiagent.device.DeviceSettings
import dev.nate.uiagent.device.SettingChange
import dev.nate.uiagent.device.WayBack
import dev.nate.uiagent.device.WhatWasTapped
import dev.nate.uiagent.device.computeDiff
import dev.nate.uiagent.device.elementJson
import dev.nate.uiagent.secs
import java.io.File

private const val MAX_ENSURE_ROUNDS = 5
private const val EXTRA_EVIDENCE_WAITS_FOR_A_RESTORED_PROCESS = 1
private const val CRASH_STACK_LINES_IN_LOG = 8
private const val SETUP_FAILED = "setup failed"

private const val STAMPED_WHEN_THE_STEP_ENDS = 0L

private const val BY_MODEL = "llm"
private const val BY_REPLAY = "replay"

const val UNVERIFIABLE_IN_RECORDING = "the recording could not tell this from the screen"

enum class RunMode { LLM, REPLAY, AUTO }

enum class StepStatus { PASSED, FAILED, SKIPPED, UNVERIFIABLE }

data class StepReport(
    val index: Int,
    val text: String,
    val status: StepStatus,
    val ranBy: String?,
    val actions: List<TraceAction>,
    val evidence: List<String>,
    val reason: String?,
    val durationMs: Long,
    val screenshots: List<String>,
    val stateEvidence: List<StateEvidence> = emptyList(),
    val llm: LlmStats? = null,
    val screenWhenFailed: List<String> = emptyList(),
    val startedMs: Long = 0,
    val actionMarks: List<ActionMark> = emptyList(),
    val expectedEvidence: List<String> = emptyList(),
    val layout: String? = null,
    val pointedLines: List<Int>? = null,
    val pointedAt: List<PointedElement> = emptyList(),
    val pointedAtWhatWasThereBefore: List<String> = emptyList(),
    val appCrash: AppCrash? = null,
)

data class SectionReport(
    val title: String,
    val description: String,
    val status: StepStatus,
    val steps: IntRange,
    val preparation: Boolean = false,
    val open: Scenario.Open? = null,
    val mentions: List<String> = emptyList(),
    val given: Map<String, String> = emptyMap(),
    val checkFile: String? = null,
)

data class RestoreReport(
    val status: StepStatus,
    val reason: String?,
    val startedMs: Long,
    val durationMs: Long,
    val expected: List<String> = emptyList(),
    val missing: List<String> = emptyList(),
    val screenshot: String? = null,
    val screenInstead: List<String> = emptyList(),
    val video: VideoInfo? = null,
    val back: WayBack = WayBack.RECENT_APPS,
)

data class VideoInfo(val file: File, val startedAtMs: Long, val durationMs: Long?)

data class ScenarioRunResult(
    val scenario: String,
    val status: StepStatus,
    val steps: List<StepReport>,
    val updatedTrace: TraceFile?,
    val durationMs: Long,
    val startedAtMs: Long = 0,
    val setupFailed: Boolean = false,
    val reportDir: File? = null,
    val video: VideoInfo? = null,
    val setupMs: Long = 0,
    val deviceCost: DeviceCost = DeviceCost(),
    val values: Map<String, String> = emptyMap(),
    val wallMs: Long = 0,
    val sections: List<SectionReport> = emptyList(),
    val restore: RestoreReport? = null,
) {
    val passed get() = status == StepStatus.PASSED

    val llm: LlmStats? get() = LlmStats.sum(steps.map { it.llm })
}

class ScenarioRunner(
    private val controller: DeviceController,
    private val listener: SwitchableListener,
    private val ops: DeviceOps,
    private val llm: StepExecutor,
    private val reportDir: File,
    private val app: String?,
    private val locale: String? = null,
    private val network: Boolean? = null,
    private val stepFrames: Boolean = true,
    private val log: (String) -> Unit = {},
    private val onSetupDone: () -> Unit = {},
    private val onStepsDone: () -> Unit = {},
    private val onRestoreCheckStarts: () -> Unit = {},
    private val entries: (String) -> ScreenEntry? = { null },
    private val checksRestoreAfterKill: Boolean = false,
) {
    private val replayer = Replayer(controller, log = log)

    fun run(scenario: Scenario, trace: TraceFile?, mode: RunMode): ScenarioRunResult {
        require(mode != RunMode.AUTO) { "AUTO must be resolved to LLM/REPLAY (or skip) by the caller" }
        val deviceChanges = ScenarioDeviceChanges()
        runCatching { ops.logcatClear() }
        try {
            return ScenarioRun(scenario, trace, mode, deviceChanges, AppCrashes()).execute()
        } finally {
            runCatching { ops.logcatDump(File(reportDir, "logcat.txt")) }
            deviceChanges.undo()
        }
    }

    private inner class ScenarioDeviceChanges {
        private val changedSettings = mutableListOf<SettingChange>()
        private var networkTakenAway = false
        private var replacedAppLocale: ReplacedAppLocale? = null

        fun applyBeforeLaunch(pins: DevicePins): String? {
            DeviceSettings.apply(ops, pins.settings, ::logDevice, changedSettings)
            val wantsNetwork = pins.network ?: network
            if (wantsNetwork == false) {
                networkTakenAway = true
                DeviceNetwork.turnOff(ops, ::logDevice)
            }
            val wantedLocale = pins.locale ?: locale
            if (app == null || wantedLocale == null) return null
            val localeBefore = ops.appLocales(app)
            if (localeBefore != wantedLocale) replacedAppLocale = ReplacedAppLocale(app, localeBefore?.ifEmpty { null })
            logDevice("app locale $wantedLocale (was ${localeBefore ?: "system"})")
            return wantedLocale
        }

        fun undo() {
            if (networkTakenAway) DeviceNetwork.backOn(ops, ::logDevice)
            if (changedSettings.isNotEmpty()) DeviceSettings.restore(ops, changedSettings, ::logDevice)
            replacedAppLocale?.let { replaced ->
                runCatching { ops.setAppLocales(replaced.app, replaced.locale) }
                    .onSuccess { logDevice("app locale restored to ${replaced.name}") }
                    .onFailure { e -> logDevice("warning: could not restore app locale to ${replaced.name}: ${e.message?.lineSequence()?.firstOrNull()}") }
            }
        }
    }

    private inner class AppCrashes {
        private val alreadyTold = mutableSetOf<AppCrash>()

        fun notYetTold(): AppCrash? {
            val app = app ?: return null
            val sinceScenarioStarted = runCatching { AppCrash.inLog(ops.crashLog(), app) }.getOrDefault(emptyList())
            return sinceScenarioStarted.firstOrNull { it !in alreadyTold }.also { alreadyTold += sinceScenarioStarted }
        }

        fun logStack(crash: AppCrash) = crash.stack.take(CRASH_STACK_LINES_IN_LOG).forEach { log("    crash: $it") }
    }

    private class ReplacedAppLocale(val app: String, val locale: String?) {
        val name: String get() = locale ?: "system"
    }

    private class SectionStart(val setup: Scenario.Setup?, val wayInOfScreen: String?)

    private class LeftByAction(val newIds: List<String> = emptyList(), val turnedOff: List<StateEvidence> = emptyList())

    private class WhyQuestion(
        val step: String,
        val reason: String,
        val numberedScreen: String,
        val screen: List<LogicalElement>,
        val screenBefore: List<LogicalElement>,
        val diffEvidence: Evidence,
        val scrolled: Boolean,
        val acted: Boolean,
        val markedAsNewOrChanged: Set<Int>,
        val tapped: WhatWasTapped?,
    )

    private class AskedAfterLastStep(val question: WhyQuestion, val reportIndex: Int, val traceStepIndex: Int)

    private data class StepOutcome(val report: StepReport, val why: WhyQuestion? = null, val coordsRefreshed: Boolean = false)

    private inner class ScenarioRun(
        private val scenario: Scenario,
        private val trace: TraceFile?,
        private val mode: RunMode,
        private val deviceChanges: ScenarioDeviceChanges,
        private val appCrashes: AppCrashes,
    ) {
        private val startedAtMs = System.currentTimeMillis()
        private val deviceCostAtStart = controller.meter.cost
        private var setupMs = 0L
        private val picks = ValuePicks(scenario.values, log)
        private var appLocale: String? = null

        private val sectioned = scenario.sections.isNotEmpty()
        private val sections = scenario.sections.ifEmpty { listOf(Scenario.Section(title = "", description = "", first = 0, size = scenario.steps.size)) }
        private val recordedBySection = trace?.steps?.groupBy { it.section }
        private val stepsRunBy = if (mode == RunMode.LLM) BY_MODEL else BY_REPLAY

        private val reports = mutableListOf<StepReport>()
        private val sectionReports = mutableListOf<SectionReport>()
        private val traceSteps = mutableListOf<TraceStep>()
        private val whyQuestions = mutableListOf<AskedAfterLastStep>()
        private var anyStepFailed = false
        private var coordsRefreshed = false
        private var laterSectionsSkipped = false
        private var appStillOnEntryScreen = false
        private var appAccount = scenario.precondition
        private var leftByLastAction = LeftByAction()

        fun execute(): ScenarioRunResult {
            try {
                bringAppToEntry()
            } catch (ex: Exception) {
                return setupFailed(ex)
            }
            if (mode == RunMode.REPLAY && trace != null) warnWhereDeviceDiffersFromRecording(trace)
            for ((index, section) in sections.withIndex()) runSection(index, section)
            onStepsDone()
            askWhyStepsPassed()
            return result()
        }

        private fun bringAppToEntry() {
            controller.forgetWhatWasTapped()
            scenario.setup?.let {
                appLocale = deviceChanges.applyBeforeLaunch(it.device)
                enter(it, appLocale, alreadyInAccount = false)
            }
            scenario.entryKey?.let { walkIn(it, scenario.precondition) }
            setupMs = System.currentTimeMillis() - startedAtMs
            controller.forget()
            onSetupDone()
        }

        private fun setupFailed(ex: Exception): ScenarioRunResult {
            val crash = appCrashes.notYetTold()
            val why = withCrash(crash, "$SETUP_FAILED: ${ex.firstLine()}")
            log("  $why")
            crash?.let(appCrashes::logStack)
            return ScenarioRunResult(
                scenario.name, StepStatus.FAILED,
                steps = scenario.steps.mapIndexed { i, text ->
                    skippedStep(i + 1, text, reason = why.takeIf { i == 0 }).copy(appCrash = crash.takeIf { i == 0 })
                },
                updatedTrace = null,
                durationMs = System.currentTimeMillis() - startedAtMs, startedAtMs = startedAtMs, setupFailed = true,
                sections = scenario.sections.map { sectionReport(it, StepStatus.SKIPPED) },
            )
        }

        private fun runSection(index: Int, section: Scenario.Section) {
            if (laterSectionsSkipped) {
                section.steps.forEach(::skip)
                close(section, StepStatus.SKIPPED)
                return
            }
            if (sectioned) log("  section ${index + 1}/${sections.size}: ${section.title}" + if (section.preparation) " (by the model)" else "")

            val account = section.open?.appState ?: scenario.precondition
            val appNotStarted = startAppFor(index, section, account)
            if (!section.preparation) llm.newSession(account = section.open?.appState)
            val cannotStart = appNotStarted
                ?: if (section.preparation) llm.unavailable()?.let { "the preparation needs the model — $it" } else null

            val passed = runSteps(section, account, cannotStart)
            close(section, if (passed) StepStatus.PASSED else StepStatus.FAILED)
            if (passed) return
            if (!section.looksElsewhere) laterSectionsSkipped = true
            else if (index < sections.lastIndex) log("  section '${section.title}' looked at another screen and failed — the sections after it run")
        }

        private fun startAppFor(index: Int, section: Scenario.Section, account: String?): String? {
            val startsWhereScenarioSetupLeftIt = index == 0 && section.open == null
            if (startsWhereScenarioSetupLeftIt) return null
            controller.forget()
            if (appStillOnEntryScreen && section.open == null && account == appAccount) {
                log("  setup: kept — the app is on its entry screen, as the preparation left it")
                return null
            }
            return try {
                openApp(section, account, alreadyInAccount = account == appAccount)
                null
            } catch (ex: Exception) {
                "$SETUP_FAILED: ${ex.firstLine()}"
            }
        }

        private fun openApp(section: Scenario.Section, account: String?, alreadyInAccount: Boolean) {
            val startedAt = System.currentTimeMillis()
            try {
                val start = startOf(scenario, section)
                start.setup?.let { enter(it, appLocale, alreadyInAccount) }
                appAccount = account
                start.wayInOfScreen?.let { walkIn(it, account) }
            } finally {
                setupMs += System.currentTimeMillis() - startedAt
            }
        }

        private fun runSteps(section: Scenario.Section, account: String?, cannotStart: String?): Boolean {
            val recorded = (if (sectioned) recordedBySection?.get(section.title) else trace?.steps) ?: emptyList()
            val runBy = if (section.preparation) BY_MODEL else stepsRunBy
            var gesturesWhenOnEntryScreen = controller.meter.cost.gestures
            val startOverOnEntryScreen = {
                controller.forget()
                openApp(section, account, alreadyInAccount = true)
                gesturesWhenOnEntryScreen = controller.meter.cost.gestures
            }
            var broke = false
            for (i in section.steps) {
                if (broke) {
                    skip(i)
                    continue
                }
                val n = i + 1
                val written = scenario.steps[i]
                val outcome = runAndReport(n, written, runBy) {
                    when {
                        cannotStart != null -> StepOutcome(failedStep(n, picks.fill(written), runBy, cannotStart))
                        section.preparation -> StepOutcome(ensureState(n, scenario.ensure!!, startOverOnEntryScreen))
                        mode == RunMode.LLM -> recordStep(n, written)
                        else -> replayStep(n, written, recorded.getOrNull(i - section.first))
                    }
                }
                if (outcome.report.status == StepStatus.FAILED) {
                    broke = true
                    anyStepFailed = true
                } else if (!section.preparation) {
                    keepForTrace(written, section, outcome)
                }
            }
            appStillOnEntryScreen = section.preparation && controller.meter.cost.gestures <= gesturesWhenOnEntryScreen
            return !broke
        }

        private fun runAndReport(n: Int, written: String, runBy: String, runStep: () -> StepOutcome): StepOutcome {
            log("  step $n/${scenario.steps.size}: $written")
            val startedAt = System.currentTimeMillis()
            val deviceCostBefore = controller.meter.cost
            val outcome = try {
                runStep()
            } catch (ex: ProcessError) {
                StepOutcome(failedStep(n, picks.fill(written), runBy, "device command failed: ${ex.brief}"))
            } finally {
                listener.delegate = null
            }
            val failed = outcome.report.status == StepStatus.FAILED
            val crash = if (failed) appCrashes.notYetTold() else null
            val frameWhenEnded = if (stepFrames || failed) shoot("steps/${nn(n)}") else null
            val layoutWhenEnded = saveLayout(n)
            val report = outcome.report.copy(
                reason = withCrash(crash, outcome.report.reason),
                appCrash = crash,
                durationMs = System.currentTimeMillis() - startedAt,
                startedMs = startedAt - startedAtMs,
                screenshots = outcome.report.screenshots + listOfNotNull(frameWhenEnded),
                layout = layoutWhenEnded,
                screenWhenFailed = if (failed) screenLabels(controller.currentElements) else outcome.report.screenWhenFailed,
            )
            reports += report
            log("  step $n: ${renderResult(report, controller.meter.cost - deviceCostBefore)}")
            crash?.let(appCrashes::logStack)
            return outcome.copy(report = report)
        }

        private fun keepForTrace(written: String, section: Scenario.Section, outcome: StepOutcome) {
            val report = outcome.report
            if (outcome.coordsRefreshed) coordsRefreshed = true
            traceSteps += picks.template(TraceStep(
                written, report.actions, report.evidence, report.stateEvidence,
                section = section.title.takeIf { sectioned },
                unverifiable = report.status == StepStatus.UNVERIFIABLE,
                pointedAt = report.pointedAt,
            ))
            outcome.why?.let { whyQuestions += AskedAfterLastStep(it, reports.lastIndex, traceSteps.lastIndex) }
        }

        private fun skip(stepIndex: Int) {
            val n = stepIndex + 1
            reports += skippedStep(n, picks.fill(scenario.steps[stepIndex]))
            log("  step $n: SKIPPED")
        }

        private fun close(section: Scenario.Section, status: StepStatus) {
            if (sectioned) sectionReports += sectionReport(section, status)
        }

        private fun sectionReport(section: Scenario.Section, status: StepStatus): SectionReport {
            val stepNumbers = section.first + 1..section.first + section.size
            return SectionReport(
                section.title, picks.fill(section.description), status, stepNumbers,
                section.preparation, section.open, section.mentions, section.given.mapValues { picks.fill(it.value) }, section.checkFile,
            )
        }

        private fun recordStep(n: Int, written: String): StepOutcome {
            val firstLook = if (controller.currentElements.isEmpty()) firstObservation() else null
            if (firstLook != null) leftByLastAction = LeftByAction()
            val before = controller.currentElements
            val text = picks.fillStep(written, before)
            val spec = StepSpec.parse(text)
            val recorder = StepRecorder(n, ::shoot, stepQuotes = quotedLabels(spec.command))
            listener.delegate = recorder
            val verdict = llm.runStep(spec.command, firstLook, spec.criterion)
            listener.delegate = null
            val after = controller.currentElements

            val acted = recorder.actions.isNotEmpty()
            val scrolled = recorder.actions.any { it.scrolls }
            val onlyLookedAndPassed = !acted && verdict.passed
            val diffEvidence = extractEvidence(text, before, after, controller.volatileKeys, scrolled,
                turnedOffByLastAction = if (onlyLookedAndPassed) leftByLastAction.turnedOff else emptyList())
            val evidence =
                if (onlyLookedAndPassed) diffEvidence.orLeftBy(leftByLastAction.newIds, after, leftByLastAction.turnedOff)
                else diffEvidence
            if (acted) leftByLastAction = LeftByAction(evidence.newIds, evidence.states.filterNot { it.on })

            val criterionAnchors = spec.criterion?.takeUnless { isNegated(it) }?.let(::quotedLabels) ?: emptyList()
            val anchorsNotOnScreen = if (verdict.passed) criterionAnchors.filterNot { labelPresent(after, it) } else emptyList()
            val status = when {
                anchorsNotOnScreen.isNotEmpty() -> StepStatus.FAILED
                verdict.passed -> StepStatus.PASSED
                verdict.unverifiable -> StepStatus.UNVERIFIABLE
                else -> StepStatus.FAILED
            }
            val reason =
                if (anchorsNotOnScreen.isEmpty()) verdict.reason
                else "criterion anchor not on screen: " +
                    anchorsNotOnScreen.joinToString(", ") { "\"$it\"" } + " — replay could not gate this"

            val sawNothingAReplayCouldHoldItBy = status == StepStatus.UNVERIFIABLE && !acted
            val turnedOffAndStillSo =
                if (onlyLookedAndPassed) leftByLastAction.turnedOff.filter { statePresent(after, it) } else evidence.turnedOff
            val why =
                if (status == StepStatus.PASSED && after.isNotEmpty())
                    WhyQuestion(
                        text, reason, numberedScreen(before, after), after, before, evidence.copy(turnedOff = turnedOffAndStillSo), scrolled,
                        acted, newOrChanged(before, after), controller.whatWasLastTapped,
                    )
                else null
            val report = StepReport(
                n, text, status, BY_MODEL, recorder.actions.toList(),
                if (sawNothingAReplayCouldHoldItBy) emptyList() else evidence.appeared,
                reason, STAMPED_WHEN_THE_STEP_ENDS, recorder.screenshots.toList(),
                stateEvidence = if (sawNothingAReplayCouldHoldItBy) emptyList() else evidence.states,
                llm = verdict.llm, actionMarks = recorder.marks.toList(), expectedEvidence = criterionAnchors,
            )
            return StepOutcome(report, why)
        }

        private fun ensureState(n: Int, ensure: Scenario.Ensure, startOverOnEntryScreen: () -> Unit): StepReport {
            val recorder = if (mode == RunMode.LLM) StepRecorder(n, ::shoot) else StepRecorder(n)
            listener.delegate = recorder
            val modelUse = mutableListOf<LlmStats?>()
            fun ask(step: String, layout: String?) = llm.runStep(step, layout).also { modelUse += it.llm }
            var state = ensure.state
            fun report(status: StepStatus, reason: String) = StepReport(
                n, state, status, BY_MODEL, recorder.actions.toList(), emptyList(),
                reason, STAMPED_WHEN_THE_STEP_ENDS, recorder.screenshots.toList(), llm = LlmStats.sum(modelUse), actionMarks = recorder.marks.toList(),
            )

            fun doByThenStartOver(): String? {
                llm.newSession()
                ensure.by.forEachIndexed { k, written ->
                    val step = picks.fillStep(written, controller.currentElements)
                    log("    by ${k + 1}/${ensure.by.size}: $step")
                    val did = ask(step, if (k == 0) controller.fullLayout() else null)
                    if (!did.passed) return "by ${k + 1} ($step): ${did.reason}"
                }
                return try {
                    startOverOnEntryScreen()
                    null
                } catch (ex: Exception) {
                    "the app did not start over after `by`: ${ex.firstLine()}"
                }
            }

            try {
                var rounds = 0
                while (true) {
                    llm.newSession(preparation = true)
                    val layout = firstObservation()
                    state = picks.fillStep(ensure.state, controller.currentElements)
                    val holds = ask(state, layout)
                    if (holds.passed) {
                        return report(StepStatus.PASSED, if (rounds == 0) holds.reason else "${holds.reason} — after `by` ×$rounds")
                    }
                    if (rounds == MAX_ENSURE_ROUNDS) {
                        return report(StepStatus.FAILED, "still not so after `by` ×$rounds: ${holds.reason}")
                    }
                    rounds++
                    log("    ensure: not so (${holds.reason}) — by${if (rounds > 1) ", round $rounds" else ""}")
                    val whyByFailed = doByThenStartOver()
                    if (whyByFailed != null) return report(StepStatus.FAILED, whyByFailed)
                }
            } finally {
                listener.delegate = null
            }
        }

        private fun replayStep(n: Int, written: String, traceStep: TraceStep?): StepOutcome {
            val recorded = traceStep?.takeIf { it.text == written }
                ?: return StepOutcome(failedStep(n, picks.fill(written), BY_REPLAY, "trace missing/stale for this step — record with --mode llm"))

            val marker = StepRecorder(n)
            listener.delegate = marker
            val (text, step, replay) = observingFast {
                if (controller.currentElements.isEmpty()) firstObservation()
                val filledText = picks.fillStep(written, controller.currentElements)
                val filledStep = picks.fill(recorded)
                Triple(filledText, filledStep, replayer.replayStep(filledStep))
            }
            listener.delegate = null

            val expected = heldBy(step.evidence, step.stateEvidence, step.pointedAt)
            if (replay.broken != null) {
                return StepOutcome(StepReport(
                    n, text, StepStatus.FAILED, BY_REPLAY, emptyList(), expected - replay.missing.toSet(),
                    "replay broken: ${replay.broken.why}", STAMPED_WHEN_THE_STEP_ENDS, emptyList(),
                    actionMarks = marker.marks.toList(), expectedEvidence = expected,
                ))
            }
            val report = StepReport(
                n, text, if (step.unverifiable) StepStatus.UNVERIFIABLE else StepStatus.PASSED, BY_REPLAY,
                withRefreshedCoords(step.actions, replay.coordUpdates), step.evidence,
                if (step.unverifiable) UNVERIFIABLE_IN_RECORDING else null, STAMPED_WHEN_THE_STEP_ENDS, emptyList(),
                stateEvidence = step.stateEvidence, actionMarks = marker.marks.toList(), expectedEvidence = expected,
                pointedAt = step.pointedAt,
            )
            return StepOutcome(report, coordsRefreshed = replay.coordUpdates.isNotEmpty())
        }

        // Asked after the last step: a separate prompt between steps evicts the conversation's prefix cache on a one-slot llama-server.
        private fun askWhyStepsPassed() {
            if (whyQuestions.isEmpty()) return
            val startedAt = System.currentTimeMillis()
            for (asked in whyQuestions) {
                val answered = answered(reports[asked.reportIndex], asked.question)
                reports[asked.reportIndex] = answered
                if (answered.pointedLines == null) continue
                traceSteps[asked.traceStepIndex] = traceSteps[asked.traceStepIndex].copy(
                    evidence = answered.evidence.map(picks::template),
                    stateEvidence = answered.stateEvidence.map { it.copy(ref = picks.template(it.ref)) },
                    pointedAt = answered.pointedAt.map { it.copy(ref = picks.template(it.ref)) },
                )
            }
            val askedCount = whyQuestions.size
            val pointedCount = reports.count { it.pointedAt.isNotEmpty() }
            log("  why: $askedCount passed step${if (askedCount == 1) "" else "s"} asked, $pointedCount pointed at the screen (${secs(System.currentTimeMillis() - startedAt)})")
            for (asked in whyQuestions) {
                val report = reports[asked.reportIndex]
                val heldBy = heldBy(report.evidence, report.stateEvidence, report.pointedAt)
                log("    step ${report.index} held by: ${heldBy.joinToString(", ").ifEmpty { "nothing" }}")
                report.stateEvidence.mapNotNull { whyItDoesNotSayWhich(it, asked.question.screen) }.forEach { log("      $it") }
                if (report.pointedAtWhatWasThereBefore.isNotEmpty()) log("      ${notOfTheStep(report.pointedAtWhatWasThereBefore)}")
            }
        }

        private fun result(): ScenarioRunResult {
            val status = if (anyStepFailed) StepStatus.FAILED else StepStatus.PASSED
            val passed = status == StepStatus.PASSED
            val restore =
                if (checksRestoreAfterKill && mode == RunMode.REPLAY && passed)
                    trace?.steps?.lastOrNull()?.let { restoreAfterProcessDeath(picks.fill(it), startedAtMs, appCrashes) }
                else null
            val evidenceRerecorded = mode == RunMode.LLM
            val updatedTrace =
                if (passed && (evidenceRerecorded || coordsRefreshed)) TraceFile(
                    scenario.name, AGENT_VERSION, ops.appVersionName(app) ?: trace?.appVersionName, traceSteps,
                    display = ops.displayProfile() ?: trace?.display,
                    androidCli = ops.androidCliVersion() ?: trace?.androidCli,
                    os = if (evidenceRerecorded) ops.osVersion() ?: trace?.os else trace?.os,
                )
                else null
            return ScenarioRunResult(
                scenario.name, status, reports, updatedTrace,
                System.currentTimeMillis() - startedAtMs, startedAtMs = startedAtMs,
                setupMs = setupMs, deviceCost = controller.meter.cost - deviceCostAtStart, values = picks.picked.toMap(),
                sections = sectionReports, restore = restore,
            )
        }
    }

    private fun withCrash(crash: AppCrash?, reason: String?): String? = when {
        crash == null -> reason
        reason != null && reason.startsWith(SETUP_FAILED) -> crash.after(reason)
        else -> crash.before(reason)
    }

    private fun skippedStep(n: Int, text: String, reason: String? = null) =
        StepReport(n, text, StepStatus.SKIPPED, null, emptyList(), emptyList(), reason, 0, emptyList())

    private fun failedStep(n: Int, text: String, runBy: String, reason: String) =
        StepReport(n, text, StepStatus.FAILED, runBy, emptyList(), emptyList(), reason, STAMPED_WHEN_THE_STEP_ENDS, emptyList())

    private fun withRefreshedCoords(actions: List<TraceAction>, refreshed: Map<Int, Point>): List<TraceAction> =
        actions.mapIndexed { i, action ->
            refreshed[i]?.let { coords -> action.copy(target = action.target?.copy(lastCoords = coords)) } ?: action
        }

    private fun warnWhereDeviceDiffersFromRecording(recording: TraceFile) {
        warnIfDiffers(recording.display, ops::displayProfile) { recorded, current ->
            "  warning: trace recorded at $recorded but device is $current — set display: in .simul/config.yaml"
        }
        warnIfDiffers(recording.androidCli, ops::androidCliVersion) { recorded, current ->
            "  warning: trace recorded with android CLI $recorded but this machine has $current — if grounding breaks, suspect the layout output format first"
        }
        warnIfDiffers(recording.os, ops::osVersion) { recorded, current ->
            "  warning: trace recorded on $recorded but this device is $current — screens that are not the app's (share sheet, browser) may differ"
        }
    }

    private fun warnIfDiffers(recorded: String?, current: () -> String?, warning: (recorded: String, current: String) -> String) {
        if (recorded == null) return
        val now = current() ?: return
        if (now != recorded) log(warning(recorded, now))
    }

    private fun enter(setup: Scenario.Setup, appLocale: String?, alreadyInAccount: Boolean) {
        val opensApp = setup.launch || setup.deeplink != null
        val restartOnly = alreadyInAccount && opensApp
        log("  setup: ${describe(setup, restartOnly)}")
        val startedAt = System.currentTimeMillis()
        val fullyDrawn =
            if (restartOnly) ops.reopen(app, launch = setup.launch, deeplink = setup.deeplink)
            else ops.setup(app, appState = setup.appState, clearData = setup.clearData, launch = setup.launch, deeplink = setup.deeplink, locale = appLocale)
        val phases = ops.setupPhases.takeIf { it.isNotEmpty() }?.joinToString(" · ", " = ") { (name, ms) -> "$name ${secs(ms)}" } ?: ""
        log("  setup: done (${secs(System.currentTimeMillis() - startedAt)}$phases${fullyDrawn?.let { ", app fully drawn $it" } ?: ""})")
        if (fullyDrawn == null && app != null && opensApp) {
            log("  setup: app did not report fully drawn within ${AdbOps.FULLY_DRAWN_TIMEOUT_MS / 1000}s — " +
                "the destination activity should call reportFullyDrawn() on its first frame (only the first call per launch counts)")
        }
    }

    private fun describe(setup: Scenario.Setup, restartOnly: Boolean): String = listOfNotNull(
        if (restartOnly) "restart the app (force-stop, its data kept)" else null,
        setup.appState?.takeUnless { restartOnly }?.let { "restore app state '$it' (pm clear + snapshot)" },
        if (setup.clearData && setup.appState == null && !restartOnly) "clear app data (guest)" else null,
        if (setup.launch) (if (restartOnly) "launch" else "cold start (force-stop + launch)") else null,
        setup.deeplink?.let { "deeplink $it" },
    ).joinToString(" + ").ifEmpty { "none" }

    private fun startOf(scenario: Scenario, section: Scenario.Section): SectionStart {
        val own = section.open ?: return SectionStart(scenario.setup, scenario.entryKey)
        val scenarioSetup = scenario.setup ?: Scenario.Setup(deeplink = null, launch = false)
        val setup = own.appState?.let { scenarioSetup.copy(appState = it) } ?: scenarioSetup
        own.deeplink?.let { return SectionStart(setup.copy(deeplink = it, launch = false), wayInOfScreen = null) }
        val screen = own.entry ?: return SectionStart(setup, scenario.entryKey)
        val entry = entries(screen)
            ?: error("section '${section.title}' starts at screen '$screen', which has no ${SimulProject.ENTRY_FILE}")
        return SectionStart(setup.copy(deeplink = entry.setup.deeplink, launch = entry.setup.launch), wayInOfScreen = screen)
    }

    private fun walkIn(screen: String, account: String?) {
        val entry = entries(screen) ?: error("screen '$screen' has no ${SimulProject.ENTRY_FILE}")
        val trace = entry.trace ?: error("the way in to '$screen' is not recorded — run ${entry.file} with --mode llm")
        val recordedInAnotherAccount = account != entry.precondition
        log("  setup: the way in to '$screen' — ${entry.steps.size} step(s) from ${entry.file}" +
            if (recordedInAnotherAccount) " (recorded as ${entry.precondition ?: "no account"}: its labels are not asked for)" else "")
        controller.forget()
        try {
            observingFast {
                firstObservation()
                entry.steps.forEachIndexed { i, text ->
                    val recorded = trace.steps.getOrNull(i)?.takeIf { it.text == text }
                        ?: error("the way in to '$screen' changed since it was recorded — run ${entry.file} with --mode llm")
                    val played = replayer.replayStep(if (recordedInAnotherAccount) recorded.copy(evidence = emptyList()) else recorded)
                    played.broken?.let { error("the way in to '$screen' broke at its step ${i + 1} \"$text\": ${it.why}") }
                }
            }
        } finally {
            forgetFramesSeenMidTransition()
        }
    }

    private fun forgetFramesSeenMidTransition() = controller.forget()

    private fun restoreAfterProcessDeath(lastStepOfWayIn: TraceStep, scenarioStartedAtMs: Long, appCrashes: AppCrashes): RestoreReport {
        var startedAt = System.currentTimeMillis()
        val expected = heldBy(lastStepOfWayIn.evidence, lastStepOfWayIn.stateEvidence, lastStepOfWayIn.pointedAt)
        val aTvHasNoRecentApps = controller.remote != null
        val back = if (aTvHasNoRecentApps) WayBack.TASK else WayBack.RECENT_APPS
        fun report(status: StepStatus, reason: String?, missing: List<String> = emptyList(), screenshot: String? = null, screen: List<String> = emptyList()) =
            RestoreReport(status, reason, startedAt - scenarioStartedAtMs, System.currentTimeMillis() - startedAt, expected, missing, screenshot, screen, back = back).also {
                log("  restore: ${if (status == StepStatus.UNVERIFIABLE) "NOT TRIED" else status.name} (${secs(it.durationMs)})${reason?.let { why -> " — $why" } ?: ""}")
            }

        if (app == null) return report(StepStatus.UNVERIFIABLE, "no `app` in config.yaml to kill")
        if (expected.isEmpty()) return report(StepStatus.UNVERIFIABLE, "the way in's last step is held by nothing on screen — there is nothing to know the screen by")
        onRestoreCheckStarts()
        startedAt = System.currentTimeMillis()
        val broughtBack = when (back) {
            WayBack.RECENT_APPS -> "back from the recent apps"
            WayBack.TASK -> "its task brought back to the front"
        }
        log("  restore: home → killed in the background → $broughtBack; then ${expected.joinToString(", ")}")
        try {
            ops.evictAndReturn(app, back)?.let { whyNotTried -> return report(StepStatus.UNVERIFIABLE, whyNotTried) }
            controller.forget()
            return observingFast {
                val evidenceOnly = lastStepOfWayIn.copy(actions = emptyList())
                var seen = replayer.replayStep(evidenceOnly)
                repeat(EXTRA_EVIDENCE_WAITS_FOR_A_RESTORED_PROCESS) {
                    if (seen.broken != null) seen = replayer.replayStep(evidenceOnly)
                }
                val cameBack = seen.broken == null
                val screenshot = if (stepFrames || !cameBack) shoot("steps/restore") else null
                if (cameBack) return@observingFast report(StepStatus.PASSED, null, screenshot = screenshot)
                val didNotComeBack = "the screen did not come back: ${seen.missing.joinToString(", ")} not on screen"
                val crash = appCrashes.notYetTold()
                report(StepStatus.FAILED, crash?.before(didNotComeBack) ?: didNotComeBack, seen.missing, screenshot, screenLabels(controller.currentElements))
                    .also { crash?.let(appCrashes::logStack) }
            }
        } catch (ex: ProcessError) {
            return report(StepStatus.UNVERIFIABLE, "device command failed: ${ex.brief}")
        }
    }

    private fun answered(report: StepReport, question: WhyQuestion): StepReport {
        val lines = llm.point(question.step, question.reason, question.numberedScreen, question.screen.size) ?: return report
        val volatileRefs = volatileRefsOn(question.screenBefore + question.screen, controller.volatileKeys)
        val pointedAndWhatItIsWrittenAs =
            if (question.scrolled) emptyList()
            else lines.map { question.screen[it - 1] }.flatMap { pointed ->
                replayEvidenceOf(pointed, question.screen, question.screenBefore, question.diffEvidence.turnedOff, question.tapped)
                    .map { pointed to if (question.acted) it else it.copy(changedByTheStep = false) }
            }
                .filterNot { (_, writtenAs) -> writtenAs.ref in volatileRefs }
                .distinctBy { (_, writtenAs) -> Triple(writtenAs.ref, writtenAs.state, writtenAs.item) }
        val nothingPointedAtIsOfTheStep = question.acted && pointedAndWhatItIsWrittenAs.none { (pointed, writtenAs) ->
            pointed.id in question.markedAsNewOrChanged || !writtenAs.wasThereBefore(question.screenBefore)
        }
        val writtenAs = pointedAndWhatItIsWrittenAs.map { it.second }
        val points = if (nothingPointedAtIsOfTheStep) emptyList() else writtenAs
        return report.copy(
            pointedLines = lines,
            pointedAt = points,
            pointedAtWhatWasThereBefore = if (nothingPointedAtIsOfTheStep) writtenAs.map { it.heldAs } else emptyList(),
            evidence = (question.diffEvidence.quoted + points.filter { it.state == null }.map { it.ref }).distinct(),
            stateEvidence = (question.diffEvidence.quotedStates + points.mapNotNull { it.asStateEvidence() }).distinct(),
        )
    }

    private fun newOrChanged(before: List<LogicalElement>, after: List<LogicalElement>): Set<Int> =
        computeDiff(before, after, controller.volatileKeys).let { diff -> (diff.added + diff.changed).map { it.id }.toSet() }

    private fun numberedScreen(before: List<LogicalElement>, after: List<LogicalElement>): String {
        val diff = computeDiff(before, after, controller.volatileKeys)
        val added = diff.added.map { it.id }.toSet()
        val changed = diff.changed.map { it.id }.toSet()
        val depths = depthsOf(after)
        return after.mapIndexed { i, element ->
            val mark = when (element.id) {
                in added -> "+"
                in changed -> "~"
                else -> " "
            }
            "%3d %s %s%s".format(i + 1, mark, "  ".repeat(depths[i]), elementJson(element))
        }.joinToString("\n")
    }

    private fun renderResult(step: StepReport, cost: DeviceCost): String {
        val device = cost.brief().joinToString("") { ", $it" }
        val how = step.ranBy?.let { " ($it, ${secs(step.durationMs)}${llmShare(step)}$device)" } ?: ""
        val why = step.reason?.let { " — $it" } ?: ""
        return "${step.status}$how$why"
    }

    private fun llmShare(step: StepReport): String =
        step.llm?.takeIf { it.calls > 0 }?.let { ", llm ${secs(it.durationMs)}/${it.calls} call${if (it.calls == 1) "" else "s"}" } ?: ""

    private fun firstObservation(): String {
        val costBefore = controller.meter.cost
        val startedAt = System.currentTimeMillis()
        return controller.fullLayout().also {
            val cost = controller.meter.cost - costBefore
            log("    first observation ${secs(System.currentTimeMillis() - startedAt)}${cost.observed()?.let { observed -> " — $observed" } ?: ""}")
        }
    }

    private inline fun <T> observingFast(observe: () -> T): T {
        controller.replaying = true
        try {
            return observe()
        } finally {
            controller.replaying = false
        }
    }

    private fun nn(n: Int) = n.toString().padStart(2, '0')

    private fun shoot(name: String): String? {
        val file = if (name.startsWith("steps/")) "$name.png" else "screenshots/$name.png"
        return controller.meter.timed(controller.meter::shot) { if (ops.screenshot(File(reportDir, file))) file else null }
    }

    private fun saveLayout(n: Int): String? {
        val elements = controller.currentElements
        if (elements.isEmpty()) return null
        val file = "layout/${nn(n)}.json"
        return runCatching { LayoutJson.write(elements, File(reportDir, file)); file }.getOrNull()
    }

    private fun logDevice(message: String) = log("  device: $message")
}

private fun Exception.firstLine(): String = message?.lineSequence()?.firstOrNull() ?: toString()
