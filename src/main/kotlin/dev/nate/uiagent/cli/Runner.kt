package dev.nate.uiagent.cli

import dev.nate.uiagent.device.SettingChange
import dev.nate.uiagent.device.DeviceNetwork
import dev.nate.uiagent.device.DeviceSettings
import dev.nate.uiagent.device.AdbOps
import dev.nate.uiagent.device.DeviceOps
import dev.nate.uiagent.Point
import dev.nate.uiagent.Bounds
import dev.nate.uiagent.depthsOf
import dev.nate.uiagent.device.computeDiff
import dev.nate.uiagent.device.elementJson
import dev.nate.uiagent.device.handleOf
import dev.nate.uiagent.ProcessError
import dev.nate.uiagent.agent.LlmStats
import dev.nate.uiagent.agent.ScenarioSession
import dev.nate.uiagent.secs
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.DeviceCost
import java.io.File

/** How many times the `by` steps of a scenario's [Scenario.Ensure] are done before the state is given up on: one round removes one of what is there. */
private const val ENSURE_ROUNDS = 5

/** The reason of a replayed step whose recording was [StepStatus.UNVERIFIABLE]. */
const val UNVERIFIABLE_IN_RECORDING = "the recording could not tell this from the screen"

enum class RunMode { LLM, REPLAY, AUTO }

/**
 * [UNVERIFIABLE]: the model answered that the screen cannot say what the step asks. The scenario goes on and is not
 * failed by it — the app did nothing wrong — but the step checked nothing, and says so wherever it is shown.
 */
enum class StepStatus { PASSED, FAILED, SKIPPED, UNVERIFIABLE }

data class StepReport(
    val index: Int,
    val text: String,
    val status: StepStatus,
    /** "llm" or "replay"; null for skipped steps. */
    val mode: String?,
    val actions: List<TraceAction>,
    /** Evidence present when the step ended (replay: what the gate found; record: what it extracted). */
    val evidence: List<String>,
    val reason: String?,
    val durationMs: Long,
    val screenshots: List<String>,
    val stateEvidence: List<StateEvidence> = emptyList(),
    /** Model calls/time/tokens of an llm step; null when the model was not consulted. */
    val llm: LlmStats? = null,
    /**
     * What the screen exposed when the step FAILED — the labels/ids the harness could see —
     * so a report answers "then what WAS there?" without the device (a replay that cannot
     * ground its target has taken no action and therefore has no screenshot of its own).
     */
    val screen: List<String> = emptyList(),
    /** Wall-clock start of the step, millis since the scenario started. */
    val startedMs: Long = 0,
    /** The gestures of the step with the moment each went to the device (see [ActionMark]). */
    val marks: List<ActionMark> = emptyList(),
    /** What the step had to show to pass: the trace's evidence (replay) or the criterion's quoted anchors (record). */
    val expectedEvidence: List<String> = emptyList(),
    /** `layout/NN.json` of the screen when the step ended, relative to the report dir; null when not captured. */
    val layout: String? = null,
    /**
     * The lines of the screen a question of its own picked as why the step passed — none for "nothing on screen",
     * null when it was not asked or not answered — and what a replay looks for because of them ([points]): they are
     * in [evidence] and [stateEvidence]. A replay asks nothing: it has them from the trace ([TraceStep.because]).
     */
    val pointLines: List<Int>? = null,
    val points: List<Because> = emptyList(),
)

/**
 * How one `## title` section of a scenario went: PASSED/FAILED by its steps, SKIPPED when an earlier
 * section had already failed. [steps] are the step numbers it owns; [preparation] marks the scenario's `setup: ensure`
 * section, whose steps the model performed whatever the run's mode.
 */
data class SectionReport(
    val title: String,
    val description: String,
    val status: StepStatus,
    val steps: IntRange,
    val preparation: Boolean = false,
    /** How the section started when that was not as the scenario does (its own `setup:`). */
    val open: Scenario.Open? = null,
    /** The screens its sentence mentions (`@화면`). */
    val mentions: List<String> = emptyList(),
    /** What the section was handed, when it is a check of another screen the section before it handed over to ([Scenario.Section.given]) — by name, as the run filled it. */
    val given: Map<String, String> = emptyMap(),
    /** The file that check is written in ([Scenario.Section.from]); null for a section of the scenario's own file. */
    val from: String? = null,
)

/**
 * Whether a screen came back after the system killed the app in the background ([ScenarioRunner.comeBack]): asked
 * once per way in, on the screen its replay ended on. PASSED — in a new process, what the way in's last step was held
 * by is on screen again. FAILED — it is not: [missing] of [expected] never showed, and [screen] is what was there
 * instead. UNVERIFIABLE — it could not be tried ([reason]: the process was not killed, the app could not be brought
 * back, the last step is held by nothing), which says nothing about the app.
 */
data class RestoreReport(
    val status: StepStatus,
    val reason: String?,
    /** Wall-clock start, millis since the scenario started, and how long it took (the kill, the way back, the wait). */
    val startedMs: Long,
    val durationMs: Long,
    val expected: List<String> = emptyList(),
    val missing: List<String> = emptyList(),
    /** `steps/restore.png`: the screen the app showed once it was back; null when not captured. */
    val screenshot: String? = null,
    val screen: List<String> = emptyList(),
)

/** The screen recording of a run: where its t=0 lies on the wall clock, so steps can be seeked to. */
data class VideoInfo(val file: File, val startedAtMs: Long, val durationMs: Long?)

data class ScenarioRunResult(
    val scenario: String,
    val status: StepStatus,
    val steps: List<StepReport>,
    /** Trace to persist — full re-record (llm) or coord-corrected replay. Null if nothing to write. */
    val updatedTrace: TraceFile?,
    val durationMs: Long,
    /** Wall-clock start of the scenario (epoch millis) — the zero of every step's `startedMs`. */
    val startedAtMs: Long = 0,
    /** The scenario never reached its steps: setup (state restore, launch, deeplink) broke. */
    val setupFailed: Boolean = false,
    /** Where this run's result.json / steps / layout / logcat were written (set by the CLI). */
    val reportDir: File? = null,
    /** Screen recording of the run (`replay.mp4`), set by the CLI when `--video` was given. */
    val video: VideoInfo? = null,
    /** How much of [durationMs] was setup (state restore, launch, the wait for the app's fully-drawn signal). */
    val setupMs: Long = 0,
    /** What the steps cost on the device: observations, pauses, gestures, screenshots ([timeLine]). */
    val device: DeviceCost = DeviceCost(),
    /** The scenario's `values:` as this run picked them (`name` → value) — the report shows the prose and steps with them. */
    val values: Map<String, String> = emptyMap(),
    /** The scenario's whole wall time, [durationMs] plus what the CLI did around it (stopping the recording, logcat, result.json, the trace). */
    val wallMs: Long = 0,
    /** The scenario's `## title` sections in file order — the order they ran in; empty for a scenario without them. */
    val sections: List<SectionReport> = emptyList(),
    /** A way in's replay: whether its screen came back after the app was killed in the background; null where that was not asked. */
    val restore: RestoreReport? = null,
) {
    val passed get() = status == StepStatus.PASSED

    /** Model usage summed over the steps; null when no step consulted the model (replay). */
    val llm: LlmStats? get() = LlmStats.sum(steps.map { it.llm })
}

/**
 * The scenario execution contract, deterministically: run setup, execute steps in order
 * with per-step isolation, propagate the first FAILED as SKIPPED for the rest, and return the
 * result. Mode decides how a step runs: llm (record) or replay (pure trace playback — the LLM
 * is never consulted; a broken step is a FAILED result).
 *
 * A scenario with `## title` sections runs them in file order, each from the app started over at the
 * scenario's entry (stopped and opened again, its data kept; the model's conversation is new too). Its preparation (`setup: ensure`) section, when it has one, goes first and
 * to the model in every mode: a replay cannot tell what state the last run left on the server, so
 * bringing the app to the state the other sections start from is the one thing a replay asks the
 * model for. Its steps are never traced; everything after it replays without a model as before.
 *
 * A scenario that starts from its screen's way in ([Scenario.via]) gets there before its first step and
 * before each section: the app is opened as that screen's `_entry.md` says and the entry's steps are played
 * from the entry's trace ([walkIn]) — no model in any mode, and none of it among the scenario's steps. A
 * section may start somewhere else ([Scenario.Open]): at an address, or at another screen by its way in.
 * Such a section, or one whose sentence mentions another screen, is a look at that screen: when it fails the
 * sections after it still run — they do not start from what it did — and the scenario has failed all the same.
 *
 * A way in that is replayed as the scenario it is ([wayIn] — and the config has not turned the check off,
 * [SimulConfig.processDeath]) is asked one thing more once its steps have passed:
 * does the screen it ends on come back when the system kills the app in the background ([comeBack])? The answer is
 * the screen's, beside the scenario's result ([ScenarioRunResult.restore]) and never a part of it — a way in works
 * or does not by its steps, and the scenarios that start from it run either way.
 *
 * Every executed step leaves what the report needs in [reportDir]: `steps/NN.png` (the screen
 * when the step ended) and `layout/NN.json` (its layout tree); the scenario leaves `logcat.txt`
 * for its whole span. The CLI adds the recording and writes `result.json` (see ResultJson).
 */
class ScenarioRunner(
    private val controller: DeviceController,
    private val listener: SwitchableListener,
    private val ops: DeviceOps,
    private val llm: StepExecutor,
    private val reportDir: File,
    private val app: String?,
    /** config.yaml `device.locale`: the app language every scenario runs in unless its setup says otherwise. */
    private val locale: String? = null,
    /** config.yaml `device.network`: whether scenarios have a network unless their setup says otherwise (null = they do). */
    private val network: Boolean? = null,
    private val takeScreenshots: Boolean = true,
    /**
     * A `steps/NN.png` for every step, or only for the failed one. The CLI turns it off for a replay
     * that is being screen-recorded: the mp4 has every frame and the report's pages only need the
     * failed step's, while a `screencap -p` costs ~3s per step on a software-rendered emulator.
     */
    private val stepFrames: Boolean = true,
    /** Live progress sink: step start/result lines as they happen (a scenario can run for minutes). */
    private val log: (String) -> Unit = {},
    /** Runs once setup (state restore, cold start, deeplink) is done and the first step is about to run — the CLI starts the screen recording here. */
    private val onSetupDone: () -> Unit = {},
    /** How a run picks among the candidates of a scenario's `values:` entry that are not on screen. */
    private val chooseValue: (List<String>) -> String = { it.random() },
    /** A screen's way in by the screen's name ([SimulProject.entryOf]) — read when it is needed, so one recorded earlier in this run is found. */
    private val entries: (String) -> ScreenEntry? = { null },
    /** The scenario is a screen's way in (`_entry.md`): its replay ends with [comeBack]. */
    private val wayIn: Boolean = false,
) {
    private val replayer by lazy { Replayer(controller, log = log) }

    /** This scenario run's picks for its `values:` ([run] starts each scenario with none). */
    private var picks = ValuePicks(emptyMap())

    fun run(scenario: Scenario, trace: TraceFile?, mode: RunMode): ScenarioRunResult {
        require(mode != RunMode.AUTO) { "AUTO must be resolved to LLM/REPLAY (or skip) by the caller" }
        // A scenario's own device settings last exactly as long as the scenario: whatever
        // happens inside (setup failure, step FAILED, harness exception), the next scenario
        // starts from the baseline the run began with.
        val pinned = mutableListOf<SettingChange>()
        // The app locale the scenario replaced, to put back (`""` = it followed the system); null = untouched.
        var localeBefore: String? = null
        // Did the scenario take the network away (`device.network: off`)? Then it gives it back.
        var networkTaken = false
        // logcat for exactly this scenario's span: cleared before setup, dumped after the last step
        runCatching { ops.logcatClear() }
        try {
            return runPinned(scenario, trace, mode, pinned, { networkTaken = true }) { localeBefore = it }
        } finally {
            runCatching { ops.logcatDump(File(reportDir, "logcat.txt")) }
            if (networkTaken) DeviceNetwork.backOn(ops, { log("  device: $it") })
            if (pinned.isNotEmpty()) DeviceSettings.restore(ops, pinned) { log("  device: $it") }
            localeBefore?.let { was ->
                runCatching { ops.setAppLocales(app!!, was.ifEmpty { null }) }
                    .onSuccess { log("  device: app locale restored to ${was.ifEmpty { "system" }}") }
                    .onFailure { e -> log("  device: warning: could not restore app locale to ${was.ifEmpty { "system" }}: ${e.message?.lineSequence()?.firstOrNull()}") }
            }
        }
    }

    private fun runPinned(
        scenario: Scenario, trace: TraceFile?, mode: RunMode,
        pinned: MutableList<SettingChange>, networkTaken: () -> Unit, localeReplaced: (String) -> Unit,
    ): ScenarioRunResult {
        val t0 = System.currentTimeMillis()
        val cost0 = controller.meter.cost
        var setupMs = 0L
        picks = ValuePicks(scenario.values, log, chooseValue)

        // A broken setup (bad deeplink, adb hiccup) fails THIS scenario — it must never kill
        // the process and take the rest of a --all batch with it.
        var wantLocale: String? = null
        try {
            scenario.setup?.let {
                // before the cold start, so the app reads the pinned values
                DeviceSettings.apply(ops, it.device.settings, { msg -> log("  device: $msg") }, pinned)
                // also before the cold start: the app opens into the state it is to be seen in
                if ((it.device.network ?: network) == false) {
                    networkTaken()
                    DeviceNetwork.turnOff(ops, { msg -> log("  device: $msg") })
                }
                // The app locale is set inside ops.setup (after the pm clear that would wipe it);
                // read what it was first so the scenario can leave the app as it found it.
                wantLocale = (it.device.locale ?: locale)?.takeIf { app != null }
                if (wantLocale != null) {
                    val was = ops.appLocales(app!!)
                    if (was != wantLocale) localeReplaced(was ?: "")
                    log("  device: app locale $wantLocale (was ${was ?: "system"})")
                }
                enter(it, wantLocale)
            }
            scenario.via?.let { walkIn(it, scenario.precondition) }
            setupMs = System.currentTimeMillis() - t0
            // whatever this controller saw before, the app has just been brought to the scenario's entry
            controller.forget()
            onSetupDone()
        } catch (ex: Exception) {
            val why = "setup failed: ${ex.message?.lineSequence()?.firstOrNull() ?: ex.toString()}"
            log("  $why")
            val steps = scenario.steps.mapIndexed { i, text ->
                StepReport(i + 1, text, StepStatus.SKIPPED, null, emptyList(), emptyList(),
                    if (i == 0) why else null, 0, emptyList())
            }
            return ScenarioRunResult(scenario.name, StepStatus.FAILED, steps, null,
                System.currentTimeMillis() - t0, startedAtMs = t0, setupFailed = true,
                sections = scenario.sections.map { SectionReport(it.title, it.description, StepStatus.SKIPPED, it.first + 1..it.first + it.size, it.preparation, it.open, it.mentions, it.given, it.from) })
        }

        // A trace replays coordinates and layouts of the display it was recorded on — if the
        // current display differs, warn before anything breaks (fix: `display:` in config.yaml).
        if (mode == RunMode.REPLAY && trace?.display != null) {
            val current = ops.displayProfile()
            if (current != null && current != trace.display) {
                log("  warning: trace recorded at ${trace.display} but device is $current — set display: in .simul/config.yaml")
            }
        }
        // The observation channel itself has a version: `android layout` output changed shape
        // between CLI releases and silently starved a replay of half the screen once.
        if (mode == RunMode.REPLAY && trace?.androidCli != null) {
            val current = ops.androidCliVersion()
            if (current != null && current != trace.androidCli) {
                log("  warning: trace recorded with android CLI ${trace.androidCli} but this machine has $current — if grounding breaks, suspect the layout output format first")
            }
        }
        // Screens of the OS and of other apps (share sheet, browser tab) differ between OS versions, and the
        // evidence a step recorded on them with it.
        if (mode == RunMode.REPLAY && trace?.os != null) {
            val current = ops.osVersion()
            if (current != null && current != trace.os) {
                log("  warning: trace recorded on ${trace.os} but this device is $current — screens that are not the app's (share sheet, browser) may differ")
            }
        }

        val reports = mutableListOf<StepReport>()
        var coordDirty = false
        var failedAt: Int? = null
        /** A section failed that the ones after it build on: they are skipped. A failed look at another screen does not set it. */
        var stop = false
        val modeName = if (mode == RunMode.LLM) "llm" else "replay"

        // A scenario without `##` headings is one unnamed part, run from the setup above.
        val sectioned = scenario.sections.isNotEmpty()
        val parts = scenario.sections.ifEmpty { listOf(Scenario.Section("", "", 0, scenario.steps.size)) }
        val sectionReports = mutableListOf<SectionReport>()
        // A trace step is found by its section and its place in it (by its place alone without sections).
        val oldBySection = trace?.steps?.groupBy { it.section }
        val newSteps = mutableListOf<TraceStep>()
        /** The questions the passed steps left ([WhyAsk]), each with where its answer goes: the step's report, and its trace step if it has one. */
        val asks = mutableListOf<Triple<Int, Int?, WhyAsk>>()
        toAsk = null
        /** Did the part before this one touch the device? A preparation that found nothing to do leaves the entry screen as it was. */
        var touched = true
        /** The gesture count when the preparation last started the app over: nothing after it means the entry screen is as a section needs it. */
        var freshAt: Int? = null
        /** The account the app is in: the scenario's, until a section with an `appState` of its own restores another. */
        var account = scenario.precondition

        for ((pi, part) in parts.withIndex()) {
            fun close(status: StepStatus) {
                if (sectioned) sectionReports += SectionReport(part.title, picks.fill(part.description), status, part.first + 1..part.first + part.size, part.preparation, part.open, part.mentions, part.given.mapValues { picks.fill(it.value) }, part.from)
            }
            if (stop) {
                part.steps.forEach { i ->
                    reports += StepReport(i + 1, picks.fill(scenario.steps[i]), StepStatus.SKIPPED, null, emptyList(), emptyList(), null, 0, emptyList())
                    log("  step ${i + 1}: SKIPPED")
                }
                close(StepStatus.SKIPPED)
                continue
            }
            if (sectioned) log("  section ${pi + 1}/${parts.size}: ${part.title}" + if (part.preparation) " (by the model)" else "")

            // Every section after the first starts the app over — stopped and opened again at the scenario's
            // entry, its data kept ([enter]): what the one before it changed has to be there in a new process
            // (it was saved, not just drawn), and no section depends on where another ended. The exception is
            // a preparation that had nothing to do — the app still shows its entry. A section with a `setup:` of
            // its own ([Scenario.Open]) starts as that says, the first one too: at its place, and as its account —
            // which is restored, as the scenario's is again for the first section after it that runs as the scenario does.
            var entryFailure: String? = null
            val runsAs = part.open?.appState ?: scenario.precondition
            if (pi > 0 || part.open != null) {
                controller.forget()
                if (touched || part.open != null || runsAs != account) {
                    val s = System.currentTimeMillis()
                    try {
                        val (setup, via) = startOf(scenario, part)
                        setup?.let { enter(it, wantLocale, again = runsAs == account) }
                        account = runsAs
                        via?.let { walkIn(it, runsAs) }
                    } catch (ex: Exception) {
                        entryFailure = "setup failed: ${ex.message?.lineSequence()?.firstOrNull() ?: ex.toString()}"
                    }
                    setupMs += System.currentTimeMillis() - s
                } else log("  setup: kept — the app is on its entry screen, as the preparation left it")
            }
            // the preparation opens its own conversations: one to ask about the state, one for each round of `by`
            if (!part.preparation) llm.newSession(account = part.open?.appState)
            // the one part of a replay that needs the model — say so instead of crashing on the missing key
            if (entryFailure == null && part.preparation) llm.unavailable()?.let { entryFailure = "the preparation needs the model — $it" }

            val old = (if (sectioned) oldBySection?.get(part.title) else trace?.steps) ?: emptyList()
            val gestures0 = controller.meter.cost.gestures
            var broke = false
            for (i in part.steps) {
                val text = scenario.steps[i]
                val n = i + 1
                if (broke) {
                    reports += StepReport(n, picks.fill(text), StepStatus.SKIPPED, null, emptyList(), emptyList(), null, 0, emptyList())
                    log("  step $n: SKIPPED")
                    continue
                }
                log("  step $n/${scenario.steps.size}: $text")
                val s0 = System.currentTimeMillis()
                val stepCost0 = controller.meter.cost
                val report = try {
                    when {
                        // the section never got to its steps: the app did not come up again, or there is no model to prepare it
                        entryFailure != null -> StepReport(n, picks.fill(text), StepStatus.FAILED, if (part.preparation) "llm" else modeName, emptyList(), emptyList(), entryFailure, 0, emptyList())
                        part.preparation -> runEnsure(n, scenario.ensure!!, mode) {
                            // as a section starts: stopped and opened again at the entry, its data kept
                            controller.forget()
                            val s = System.currentTimeMillis()
                            try {
                                val (setup, via) = startOf(scenario, part)
                                setup?.let { enter(it, wantLocale, again = true) }
                                via?.let { walkIn(it, runsAs) }
                            } finally {
                                setupMs += System.currentTimeMillis() - s
                            }
                            freshAt = controller.meter.cost.gestures
                        }
                        mode == RunMode.LLM -> runLlmStep(n, text)
                        else -> runReplayStep(n, text, old.getOrNull(i - part.first))
                    }
                } catch (ex: ProcessError) {
                    // The device did not do what the step needed (a dump that fails after its retries, a
                    // command past its time limit). That ends the step, not the scenario's record: the
                    // steps before it, this screen, the logcat and the recording still make a result.
                    StepReport(n, picks.fill(text), StepStatus.FAILED, if (part.preparation) "llm" else modeName, emptyList(), emptyList(),
                        "device command failed: ${ex.brief}", 0, emptyList())
                } finally {
                    listener.delegate = null
                }
                // what the screen looked like when the step ended — the report's frame for this step
                val stepShot = if (stepFrames || report.status == StepStatus.FAILED) shoot("steps/${nn(n)}") else null
                val layoutRel = saveLayout(n)
                var done = report.copy(
                    durationMs = System.currentTimeMillis() - s0,
                    startedMs = s0 - t0,
                    screenshots = report.screenshots + listOfNotNull(stepShot),
                    layout = layoutRel,
                )
                if (done.status == StepStatus.FAILED) {
                    // keep the failing screen in the report: the labels the harness could see
                    done = done.copy(screen = screenLabels(controller.currentElements))
                }
                reports += done
                log("  step $n: ${renderResult(done, controller.meter.cost - stepCost0)}")
                val ask = toAsk.also { toAsk = null }
                var kept: Int? = null
                if (done.status == StepStatus.FAILED) { broke = true; if (failedAt == null) failedAt = n }
                else if (!part.preparation) {
                    if (done.mode == "replay" && n in coordDirtySteps) coordDirty = true
                    // the trace keeps the step as the scenario wrote it — `$name`, not the value this run picked
                    newSteps += picks.template(TraceStep(text, done.actions, done.evidence, done.stateEvidence, section = part.title.takeIf { sectioned },
                        unverifiable = done.status == StepStatus.UNVERIFIABLE,
                        because = done.points))
                    kept = newSteps.lastIndex
                }
                if (ask != null) asks += Triple(reports.lastIndex, kept, ask)
            }
            touched = !part.preparation || controller.meter.cost.gestures > (freshAt ?: gestures0)
            close(if (broke) StepStatus.FAILED else StepStatus.PASSED)
            if (broke) {
                if (!part.looksElsewhere) stop = true
                else if (pi < parts.lastIndex) log("  section '${part.title}' looked at another screen and failed — the sections after it run")
            }
        }

        // the steps are done and so is their conversation: now the passed ones are asked what showed it
        if (asks.isNotEmpty()) {
            val asked0 = System.currentTimeMillis()
            for ((at, kept, ask) in asks) {
                val told = pointed(reports[at], ask)
                reports[at] = told
                // answered: what it pointed at is what a replay holds the step by — the trace's step is still as the scenario wrote it
                if (kept != null && told.pointLines != null) newSteps[kept] = newSteps[kept].copy(
                    evidence = told.evidence.map(picks::template),
                    stateEvidence = told.stateEvidence.map { it.copy(ref = picks.template(it.ref)) },
                    because = told.points.map { it.copy(ref = picks.template(it.ref)) })
            }
            log("  why: ${asks.size} passed step${if (asks.size == 1) "" else "s"} asked, ${reports.count { it.points.isNotEmpty() }} pointed at the screen (${secs(System.currentTimeMillis() - asked0)})")
            // what a replay will hold each step by, for whoever is writing the scenario to read: evidence that is content
            // or nothing is the app's to fix, with a testTag
            for ((at, _, _) in asks) reports[at].let { r ->
                log("    step ${r.index} held by: ${(r.evidence + r.stateEvidence.map { it.toString() }).distinct().joinToString(", ").ifEmpty { "nothing" }}")
            }
        }

        val status = if (failedAt != null) StepStatus.FAILED else StepStatus.PASSED
        // the way in played to its screen: the one place where "this screen" is known without a model — what its
        // last step was held by — so here it is asked whether the screen survives the app being killed behind it
        val restore = if (wayIn && mode == RunMode.REPLAY && status == StepStatus.PASSED)
            trace?.steps?.lastOrNull()?.let { comeBack(picks.fill(it), t0) } else null
        val updatedTrace = when {
            status != StepStatus.PASSED -> null
            mode == RunMode.LLM || coordDirty ->
                TraceFile(scenario.name, AGENT_VERSION, ops.appVersionName(app) ?: trace?.appVersionName,
                    newSteps, display = ops.displayProfile() ?: trace?.display,
                    androidCli = ops.androidCliVersion() ?: trace?.androidCli,
                    // a replay that only refreshed coordinates did not re-record the evidence: it stays the recording's
                    os = if (mode == RunMode.LLM) ops.osVersion() ?: trace?.os else trace?.os)
            else -> null
        }
        return ScenarioRunResult(
            scenario.name, status, reports, updatedTrace,
            System.currentTimeMillis() - t0, startedAtMs = t0,
            setupMs = setupMs, device = controller.meter.cost - cost0, values = picks.picked.toMap(),
            sections = sectionReports, restore = restore,
        )
    }

    /**
     * Does the screen the way in ended on come back? The app is sent to the background, its process is killed there
     * as the system kills one for memory, and it is brought back from the recent apps ([DeviceOps.evictAndReturn]) —
     * the task and what the app saved of its state are all a new process has. Then [arrived], the way in's last
     * step, is asked for again without its actions: what it was held by has to be on screen, as after a replay of
     * it. A screen that needs something only the old process had — an argument kept in memory, a singleton — is the
     * one that crashes here, comes back empty, or is the app's first screen instead.
     *
     * Nothing is waited for but that evidence: the app's fully-drawn report is not there to wait for — an activity
     * the system brings back does not always log one (nowinandroid logged `Displayed` alone) — and a new process
     * that loads its content again takes as long as a launch, so the evidence gets two rounds of the replay's wait.
     * No model in it, and nothing of it in the trace.
     */
    private fun comeBack(arrived: TraceStep, t0: Long): RestoreReport {
        val s0 = System.currentTimeMillis()
        val expected = arrived.evidence + arrived.stateEvidence.map { it.toString() }
        fun report(status: StepStatus, reason: String?, missing: List<String> = emptyList(), shot: String? = null, screen: List<String> = emptyList()) =
            RestoreReport(status, reason, s0 - t0, System.currentTimeMillis() - s0, expected, missing, shot, screen).also {
                log("  restore: ${if (status == StepStatus.UNVERIFIABLE) "NOT TRIED" else status.name} (${secs(it.durationMs)})${reason?.let { why -> " — $why" } ?: ""}")
            }
        val pkg = app ?: return report(StepStatus.UNVERIFIABLE, "no `app` in config.yaml to kill")
        if (expected.isEmpty()) return report(StepStatus.UNVERIFIABLE, "the way in's last step is held by nothing on screen — there is nothing to know the screen by")
        log("  restore: home → killed in the background → back from the recent apps; then ${expected.joinToString(", ")}")
        try {
            ops.evictAndReturn(pkg)?.let { return report(StepStatus.UNVERIFIABLE, it) }
            // whatever was seen before is the old process's
            controller.forget()
            controller.fastObserve = true
            var seen = replayer.replayStep(arrived.copy(actions = emptyList()))
            if (seen.broken != null) seen = replayer.replayStep(arrived.copy(actions = emptyList()))
            // as a step's frame: every time where steps have theirs, else only of a screen that did not come back
            val shot = if (stepFrames || seen.broken != null) shoot("steps/restore") else null
            return if (seen.broken == null) report(StepStatus.PASSED, null, shot = shot)
            else report(StepStatus.FAILED, "the screen did not come back: ${seen.missing.joinToString(", ")} not on screen", seen.missing, shot, screenLabels(controller.currentElements))
        } catch (ex: ProcessError) {
            // the device did not do what was asked of it: nothing was learned about the app
            return report(StepStatus.UNVERIFIABLE, "device command failed: ${ex.brief}")
        } finally {
            controller.fastObserve = false
        }
    }

    /**
     * Bring the app to the scenario's entry: state restore, cold start, deeplink — and the wait for its
     * fully-drawn signal. [again] is a section's entry after the first: the account state the scenario
     * restored is not restored a second time, the app is only stopped and opened again
     * ([DeviceOps.reopen]) — a restore is what a reinstall does, and what a section follows is a user
     * who closed the app and came back. (A setup that opens nothing has nothing to reopen and runs as before.)
     */
    private fun enter(setup: Scenario.Setup, wantLocale: String?, again: Boolean = false) {
        val reopen = again && (setup.launch || setup.deeplink != null)
        val what = listOfNotNull(
            if (reopen) "restart the app (force-stop, its data kept)" else null,
            setup.appState?.takeUnless { reopen }?.let { s -> "restore app state '$s' (pm clear + snapshot)" },
            if (setup.clearData && setup.appState == null && !reopen) "clear app data (guest)" else null,
            if (setup.launch) (if (reopen) "launch" else "cold start (force-stop + launch)") else null,
            setup.deeplink?.let { d -> "deeplink $d" },
        ).joinToString(" + ").ifEmpty { "none" }
        log("  setup: $what")
        val s = System.currentTimeMillis()
        val drawn = if (reopen) ops.reopen(app, launch = setup.launch, deeplink = setup.deeplink)
                    else ops.setup(app, appState = setup.appState, clearData = setup.clearData, launch = setup.launch, deeplink = setup.deeplink, locale = wantLocale)
        val phases = ops.setupPhases.takeIf { p -> p.isNotEmpty() }?.joinToString(" · ", " = ") { (name, ms) -> "$name ${secs(ms)}" } ?: ""
        log("  setup: done (${secs(System.currentTimeMillis() - s)}$phases${drawn?.let { d -> ", app fully drawn $d" } ?: ""})")
        if (drawn == null && app != null && (setup.launch || setup.deeplink != null)) {
            // The first observation may then catch a splash (an ad interstitial was
            // grounded as the scroll container, 실측) — the fix is in the app's entry screen.
            log("  setup: app did not report fully drawn within ${AdbOps.FULLY_DRAWN_TIMEOUT_MS / 1000}s — " +
                "the destination activity should call reportFullyDrawn() on its first frame (only the first call per launch counts)")
        }
    }

    /**
     * How [part] starts: the account, the address to open the app at and, when the way from there is a
     * screen's, that screen. The scenario's own, with what the section's `setup:` says in its place.
     */
    private fun startOf(scenario: Scenario, part: Scenario.Section): Pair<Scenario.Setup?, String?> {
        val open = part.open ?: return scenario.setup to scenario.via
        val base = (scenario.setup ?: Scenario.Setup(deeplink = null, launch = false)).let { s -> open.appState?.let { s.copy(appState = it) } ?: s }
        open.deeplink?.let { return base.copy(deeplink = it, launch = false) to null }
        val screen = open.screen ?: return base to scenario.via
        val entry = entries(screen) ?: throw IllegalStateException("section '${part.title}' starts at screen '$screen', which has no ${SimulProject.ENTRY_FILE}")
        return base.copy(deeplink = entry.setup.deeplink, launch = entry.setup.launch) to screen
    }

    /**
     * The rest of the way in to [screen] once the app is open at its entry's address: the steps of the screen's
     * `_entry.md`, played from that file's trace. The model is not asked in any mode — the entry is recorded
     * and judged as a scenario of its own, here it is only how one gets to where the scenario starts — and
     * nothing of it is among the scenario's steps or in its recording. In another account than the entry was
     * recorded in ([account]) the labels a step saw appear are that account's data: its actions and the states
     * it left (a tab selected) are still held to, the labels are not. Anything that does not play is a failed setup.
     */
    private fun walkIn(screen: String, account: String?) {
        val entry = entries(screen) ?: throw IllegalStateException("screen '$screen' has no ${SimulProject.ENTRY_FILE}")
        val trace = entry.trace ?: throw IllegalStateException("the way in to '$screen' is not recorded — run ${entry.file} with --mode llm")
        val otherAccount = account != entry.precondition
        log("  setup: the way in to '$screen' — ${entry.steps.size} step(s) from ${entry.file}" +
            if (otherAccount) " (recorded as ${entry.precondition ?: "no account"}: its labels are not asked for)" else "")
        controller.forget()
        controller.fastObserve = true
        try {
            firstObservation()
            entry.steps.forEachIndexed { i, text ->
                val recorded = trace.steps.getOrNull(i)?.takeIf { it.text == text }
                    ?: throw IllegalStateException("the way in to '$screen' changed since it was recorded — run ${entry.file} with --mode llm")
                val played = replayer.replayStep(if (otherAccount) recorded.copy(evidence = emptyList()) else recorded)
                played.broken?.let { throw IllegalStateException("the way in to '$screen' broke at its step ${i + 1} \"$text\": ${it.why}") }
            }
        } finally {
            controller.fastObserve = false
            // What the walk saw were single fast frames, the last of them possibly mid-transition. Whoever comes next
            // looks again: the model is handed the screen it starts from, and a step's evidence is what appeared since then.
            controller.forget()
        }
    }

    /**
     * One step's result line with where its time went, e.g. `PASSED (replay, 7.2s, observe 5.9s/4 dumps)`
     * or `FAILED (llm, 41s, llm 5.4s/2 calls, observe 33.1s/10 dumps (idle wait refused 8× 24.3s, 1 settle ran out), screenshots 1.9s/3) — reason`.
     */
    private fun renderResult(s: StepReport, cost: DeviceCost): String {
        val device = cost.brief().joinToString("") { ", $it" }
        return "${s.status}${s.mode?.let { " ($it, ${secs(s.durationMs)}${llmShare(s)}$device)" } ?: ""}${s.reason?.let { " — $it" } ?: ""}"
    }

    /** `, llm 12.3s/3 calls` — how much of an llm step was the model (the rest is device time). */
    private fun llmShare(s: StepReport): String =
        s.llm?.takeIf { it.calls > 0 }?.let { ", llm ${secs(it.durationMs)}/${it.calls} call${if (it.calls == 1) "" else "s"}" } ?: ""

    // ------------------------------------------------------------------ step modes

    /** Steps whose replay used a coordinate fallback — their lastCoords rewrite must be persisted. */
    private val coordDirtySteps = mutableSetOf<Int>()

    /**
     * The resourceIds the last step that acted made appear ([Evidence.newIds]) — the screen a step that only
     * looks reads ([Evidence.orLeftBy]). Nothing once the app was started over: that screen is gone.
     */
    private var leftByAction: List<String> = emptyList()
    /** The states that step turned off ([StateEvidence.on] false) — what a step that only looks at them is held by. */
    private var turnedOff: List<StateEvidence> = emptyList()

    private fun runLlmStep(n: Int, written: String): StepReport {
        // The session carries the screen state across steps via each action's diff, so a fresh
        // full observation (and its ~1k prompt tokens) is only needed at conversation start.
        val initial = if (controller.currentElements.isEmpty()) firstObservation() else null
        if (initial != null) { leftByAction = emptyList(); turnedOff = emptyList() }
        val before = controller.currentElements
        val text = filled(written, before)
        val spec = StepSpec.parse(text)
        // record mode keeps the per-action before/after shots: they are what a reviewer of a
        // fresh trace looks at
        val recorder = StepRecorder(n, ::shoot, anchors = quotedLabels(spec.command))
        listener.delegate = recorder
        val verdict = llm.runStep(spec.command, initial, spec.criterion)
        listener.delegate = null
        val after = controller.currentElements
        val acted = recorder.actions.isNotEmpty()
        val ev = extractEvidence(text, before, after, controller.volatileKeys,
            scrolled = recorder.actions.any { it.tool == "scroll" || it.tool == "scrollToFind" },
            turnedOff = if (!acted && verdict.passed) turnedOff else emptyList())
            // a step that only looked has no diff of its own: it read the screen the action before it left
            .let { if (!acted && verdict.passed) it.orLeftBy(leftByAction, after, turnedOff) else it }
        if (acted) { leftByAction = ev.newIds; turnedOff = ev.states.filterNot { it.on } }
        var status = when {
            verdict.passed -> StepStatus.PASSED
            verdict.unverifiable -> StepStatus.UNVERIFIABLE
            else -> StepStatus.FAILED
        }
        var reason = verdict.reason
        val anchors = spec.criterion?.takeUnless { isNegated(it) }?.let(::quotedLabels) ?: emptyList()
        // A criterion's quoted anchors must be machine-present, or the assertion the model just
        // passed would silently drop out of the evidence and CI would never re-check it —
        // record-time pass and replay gate must mean the same thing. (Absence criteria are
        // exempt: absence is not replay-gateable either way.)
        if (status == StepStatus.PASSED && anchors.isNotEmpty()) {
            val missing = anchors.filterNot { labelPresent(after, it) }
            if (missing.isNotEmpty()) {
                status = StepStatus.FAILED
                reason = "criterion anchor not on screen: " +
                    missing.joinToString(", ") { "\"$it\"" } + " — replay could not gate this"
            }
        }
        // a step that only looked and could not tell saw nothing a replay could hold it by: the quoted labels being on
        // screen is not what it asked
        val told = status != StepStatus.UNVERIFIABLE || acted
        // a passed step is asked which line of the screen shows it ([pointAt]) — when the scenario is over, see [WhyAsk]
        if (status == StepStatus.PASSED && after.isNotEmpty()) {
            val diff = computeDiff(before, after, controller.volatileKeys)
            val added = diff.added.map { it.id }.toSet()
            val changed = diff.changed.map { it.id }.toSet()
            val depths = depthsOf(after)
            val screen = after.mapIndexed { i, e ->
                "%3d %s %s%s".format(i + 1, if (e.id in added) "+" else if (e.id in changed) "~" else " ", "  ".repeat(depths[i]), elementJson(e))
            }.joinToString("\n")
            toAsk = WhyAsk(text, reason ?: "", screen, after, before, ev, scrolled = recorder.actions.any { it.tool == "scroll" || it.tool == "scrollToFind" })
        }
        return StepReport(n, text, status, "llm", recorder.actions.toList(), if (told) ev.appeared else emptyList(),
            reason, 0, recorder.screenshots.toList(), stateEvidence = if (told) ev.states else emptyList(), llm = verdict.llm,
            marks = recorder.marks.toList(), expectedEvidence = anchors)
    }

    /**
     * What a passed step leaves to be asked: which line of [screen] — the numbered screen it ended on — shows it.
     * It is a prompt of its own, with none of the scenario's conversation in it, so it is not sent between two steps:
     * a server that keeps one conversation's prefix warm (a llama-server with one slot) would drop the scenario's for
     * it, and the next step would read the whole conversation again. The questions wait until the last step is done.
     */
    private class WhyAsk(
        val step: String, val reason: String, val screen: String, val elements: List<dev.nate.uiagent.LogicalElement>,
        /** The screen the step started on: what is not on it, the step brought. */
        val before: List<dev.nate.uiagent.LogicalElement>,
        /** What the runner took for the step by itself: its quoted part stays, the rest stands only when the question is not answered. */
        val own: Evidence,
        val scrolled: Boolean,
    )

    /** The question the step that just ran left ([runLlmStep]); taken by the step loop. */
    private var toAsk: WhyAsk? = null

    /**
     * [ask] answered: the step is held by what the model pointed at. Its evidence becomes the labels its sentence
     * quotes — the author's — and the pointed elements ([becauseOf]); what the runner had taken from the diff by
     * itself (every id that appeared, every state gained) is dropped: it said what happened to show up, not what the
     * step was for (stone 필터 초기화: `"개 보기"를 누른다` was held by `activity_cell, home, search`, the list being back,
     * and the model pointed at "필터 1개 적용"). Not answered — no model, a failed call, no number in the answer — the
     * step keeps the diff's evidence. A step that scrolled keeps to its quoted target: where a scroll stops differs
     * by run, and so does what is on screen beside the target.
     */
    private fun pointed(report: StepReport, ask: WhyAsk): StepReport {
        val lines = llm.point(ask.step, ask.reason, ask.screen, ask.elements.size) ?: return report
        val points = if (ask.scrolled) emptyList() else lines.flatMap { becauseOf(ask.elements[it - 1], ask) }
            .filterNot { it.ref in controller.volatileKeys }.distinctBy { it.ref to it.state }
        return report.copy(
            pointLines = lines, points = points,
            evidence = (ask.own.quoted + points.filter { it.state == null }.map { it.ref }).distinct(),
            stateEvidence = (ask.own.quotedStates + points.mapNotNull { b ->
                b.state?.let { StateEvidence(b.ref, it.removePrefix("≠"), on = !it.startsWith("≠")) }
            }).distinct())
    }

    /**
     * What a replay looks for because the model pointed at [p].
     *  - [p] carries a stable state, or the step took one from it: that state of it — a chip that is checked, a like
     *    that no longer is. That the element is there says nothing: it was there before the tap.
     *  - else an id the step brought — on [p] or around it, the outermost such: the view that opened. A text inside a
     *    component is content — a rating, a title, a count — and a replay on another day's data would not find it,
     *    while the component's id names the view whatever it shows; and of the ids around it the outermost says the
     *    most (stone 활동상세: a cell is `activity_cell` in the grid and in the list, the one around it is
     *    `activity_grid` or `activity_list`).
     *  - else, when [p] has an id that was there before and words that were not, its words: a button keeps its id
     *    while what it reads changes (stone 프로필: `my_follow_button` reads "팔로우 취소", then "팔로우").
     *  - else the outermost id on it or around it — nothing of it is new: a step that only looked, a list whose
     *    content changed — and, with no id there, its label.
     */
    private fun becauseOf(p: dev.nate.uiagent.LogicalElement, ask: WhyAsk): List<Because> {
        fun inside(e: dev.nate.uiagent.LogicalElement) =
            generateSequence(listOf(e.id)) { ids -> ask.elements.filter { it.parentId in ids }.map { it.id }.ifEmpty { null } }.drop(1).sumOf { it.size }
        val ref = p.resourceId ?: p.label
        val states = stableStatesOf(p).map { it.state } + ask.own.lost.filter { it.ref == ref }.map { "≠${it.state}" }
        if (ref != null && states.isNotEmpty()) return states.map { Because(ref, p.bounds, inside(p), it) }
        val around = generateSequence(p) { e -> e.parentId?.let { id -> ask.elements.firstOrNull { it.id == id } } }.filter { it.resourceId != null }.toList()
        val idsBefore = ask.before.mapNotNull { it.resourceId }.toSet()
        around.lastOrNull { it.resourceId !in idsBefore }?.let { return listOf(Because(it.resourceId!!, it.bounds, inside(it))) }
        val words = p.label
        if (p.resourceId != null && words != null && ask.before.none { it.label == words }) return listOf(Because(words, p.bounds, inside(p)))
        val component = around.lastOrNull() ?: p
        return listOfNotNull((component.resourceId ?: component.label)?.let { Because(it, component.bounds, inside(component)) })
    }

    /**
     * The state the scenario starts from ([Scenario.Ensure]), whatever the run's mode: the model is asked whether the
     * sentence holds on the screen — nothing more, it touches nothing — and when it does the app is left as it is.
     * When it does not, the `by` steps are done as a section's are, one action each, the app is started over at the
     * scenario's entry ([startOver]) and the question is asked again there — what the steps changed has to be saved, not
     * just drawn, and a screen left behind by them may not have caught up (stone 캘린더 2026-11-28: the day's cell still read
     * "기록 1개" after its record was deleted and the list closed). A round deletes one of what is there, so it takes as
     * many as there are, up to [ENSURE_ROUNDS]. Nothing of it
     * goes to the trace: what there is to do depends on what the last run left behind, which is exactly what a trace
     * cannot know. One step in the result — the sentence, and in its reason whether the app was left or changed.
     */
    private fun runEnsure(n: Int, ensure: Scenario.Ensure, mode: RunMode, startOver: () -> Unit): StepReport {
        val recorder = if (mode == RunMode.LLM) StepRecorder(n, ::shoot) else StepRecorder(n)
        listener.delegate = recorder
        var spent: LlmStats? = null
        fun asked(v: ScenarioSession.Verdict) = v.also { spent = listOfNotNull(spent, it.llm).reduceOrNull(LlmStats::plus) }
        var state = ensure.state
        fun report(status: StepStatus, reason: String) = StepReport(n, state, status, "llm", recorder.actions.toList(), emptyList(),
            reason, 0, recorder.screenshots.toList(), llm = spent, marks = recorder.marks.toList())
        try {
            var rounds = 0
            while (true) {
                // each question is a conversation of its own, on the screen as it is now
                llm.newSession(preparation = true)
                val layout = firstObservation()
                state = filled(ensure.state, controller.currentElements)
                val holds = asked(llm.runStep(state, layout))
                if (holds.passed) return report(StepStatus.PASSED, if (rounds == 0) holds.reason else "${holds.reason} — after `by` ×$rounds")
                if (rounds == ENSURE_ROUNDS) return report(StepStatus.FAILED, "still not so after `by` ×$rounds: ${holds.reason}")
                rounds++
                log("    ensure: not so (${holds.reason}) — by${if (rounds > 1) ", round $rounds" else ""}")
                llm.newSession()
                ensure.by.forEachIndexed { k, written ->
                    val step = filled(written, controller.currentElements)
                    log("    by ${k + 1}/${ensure.by.size}: $step")
                    val did = asked(llm.runStep(step, if (k == 0) controller.fullLayout() else null))
                    if (!did.passed) return report(StepStatus.FAILED, "by ${k + 1} ($step): ${did.reason}")
                }
                try { startOver() } catch (ex: Exception) {
                    return report(StepStatus.FAILED, "the app did not start over after `by`: ${ex.message?.lineSequence()?.firstOrNull() ?: ex.toString()}")
                }
            }
        } finally {
            listener.delegate = null
        }
    }

    /**
     * Pure deterministic replay: a step the trace cannot ground or verify FAILS, full stop —
     * no LLM fallback. A broken replay means the screen genuinely diverged from the committed
     * trace; that divergence is the test result. The fix is a human decision: re-record with
     * --mode llm (screen legitimately changed) or fix the app (regression).
     */
    private fun runReplayStep(n: Int, written: String, traceStep: TraceStep?): StepReport {
        val recorded = traceStep?.takeIf { it.text == written }
            ?: return StepReport(n, picks.fill(written), StepStatus.FAILED, "replay", emptyList(), emptyList(),
                "trace missing/stale for this step — record with --mode llm", 0, emptyList())

        // replay takes no per-action screenshots: the step-end frame (steps/NN.png) is the
        // report's picture of the step, and the recording has the motion
        val marker = StepRecorder(n)
        listener.delegate = marker
        var text = written
        var ts = recorded
        // Single-dump observations for the whole replay attempt: the Replayer retries every
        // failure after a stabilized re-observation, so the verdict stays deterministic while
        // the happy path halves its `android layout` calls.
        controller.fastObserve = true
        val replay = try {
            // Re-observe only when there is no grounding yet (scenario start). Between steps
            // the previous action already observed — an observation costs seconds on-device.
            if (controller.currentElements.isEmpty()) firstObservation()
            text = filled(written, controller.currentElements)
            ts = picks.fill(recorded)
            replayer.replayStep(ts)
        } finally {
            controller.fastObserve = false
        }
        listener.delegate = null

        val expected = ts.evidence + ts.stateEvidence.map { it.toString() }
        if (replay.broken == null) {
            if (replay.coordUpdates.isNotEmpty()) coordDirtySteps += n
            val updated = applyCoordUpdates(ts, replay.coordUpdates)
            // what the recording could not tell, a replay — which only repeats it — cannot either: the step stays what it was
            return StepReport(n, text, if (ts.unverifiable) StepStatus.UNVERIFIABLE else StepStatus.PASSED, "replay", updated.actions, updated.evidence,
                if (ts.unverifiable) UNVERIFIABLE_IN_RECORDING else null, 0, emptyList(), stateEvidence = updated.stateEvidence,
                marks = marker.marks.toList(), expectedEvidence = expected,
                // why the recording passed it, carried as it is: the report shows it, nothing here checks it
                points = ts.because)
        }
        return StepReport(n, text, StepStatus.FAILED, "replay", emptyList(), expected - replay.missing.toSet(),
            "replay broken: ${replay.broken.why}", 0, emptyList(),
            marks = marker.marks.toList(), expectedEvidence = expected)
    }

    /**
     * The step as this run performs it: a `$name` of the scenario's `values:` becomes the value picked
     * for it — picked here, against [screen], when this is the first step to use it ([ValuePicks]).
     */
    private fun filled(written: String, screen: List<dev.nate.uiagent.LogicalElement>): String {
        picks.settle(written, screen)
        picks.learnQuotes(written)
        return picks.fill(written)
    }

    private fun applyCoordUpdates(ts: TraceStep, updates: Map<Int, Point>): TraceStep {
        if (updates.isEmpty()) return ts
        val actions = ts.actions.mapIndexed { i, a ->
            val c = updates[i] ?: return@mapIndexed a
            a.copy(target = a.target?.copy(lastCoords = c))
        }
        return ts.copy(actions = actions)
    }

    /**
     * The scenario's (a section's) first look at the screen, with its own log line: nothing else runs before the
     * first model call, so a landing screen that will not settle shows here and nowhere else — 33s
     * of a 45s step, visible only as a gap between two timestamps (stone run 41992964956).
     */
    private fun firstObservation(): String {
        val before = controller.meter.cost
        val t0 = System.currentTimeMillis()
        return controller.fullLayout().also {
            val cost = controller.meter.cost - before
            log("    first observation ${secs(System.currentTimeMillis() - t0)}${cost.observed()?.let { o -> " — $o" } ?: ""}")
        }
    }

    /** `01`, `02`, … — step numbers as file names sort. */
    private fun nn(n: Int) = n.toString().padStart(2, '0')

    private fun shoot(name: String): String? {
        if (!takeScreenshots) return null
        val rel = if (name.startsWith("steps/")) "$name.png" else "screenshots/$name.png"
        return controller.meter.timed(controller.meter::shot) { if (ops.screenshot(File(reportDir, rel))) rel else null }
    }

    private fun saveLayout(n: Int): String? {
        val els = controller.currentElements
        if (els.isEmpty()) return null
        val rel = "layout/${nn(n)}.json"
        return runCatching { LayoutJson.write(els, File(reportDir, rel)); rel }.getOrNull()
    }
}
