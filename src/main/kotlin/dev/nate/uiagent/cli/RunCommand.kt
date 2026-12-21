package dev.nate.uiagent.cli

import dev.nate.uiagent.Trace
import dev.nate.uiagent.device.AdbOps
import dev.nate.uiagent.device.DeviceCost
import dev.nate.uiagent.device.DeviceOps
import dev.nate.uiagent.device.DeviceTools
import dev.nate.uiagent.humanDuration
import dev.nate.uiagent.runProcess
import dev.nate.uiagent.secs
import dev.nate.uiagent.web.DeviceStack
import java.io.File
import java.text.SimpleDateFormat
import java.time.ZonedDateTime
import java.util.Date

internal class RunOptions {
    var mode = RunMode.AUTO
    var replayAfterRecording = false
    var dryRun = false
    var all = false
    var urlOverride: String? = null
    var stateFilter: String? = null
    var summaryPath: String? = null
    var runsPath: String? = null
    var label: String? = null
    var video = false
    val tags = mutableListOf<String>()
    val paths = mutableListOf<String>()

    val writesSummary get() = summaryPath != null || runsPath != null

    fun parse(args: List<String>) {
        val arguments = Arguments(args)
        while (true) {
            when (val arg = arguments.next() ?: break) {
                "--mode" -> {
                    val named = arguments.next()
                    mode = when (named) {
                        "replay" -> RunMode.REPLAY
                        "llm", "both" -> RunMode.LLM
                        "auto" -> RunMode.AUTO
                        else -> fail("invalid --mode (use replay|llm|both|auto)")
                    }
                    replayAfterRecording = named == "both"
                }
                "--dry-run" -> dryRun = true
                "--all" -> all = true
                "--tag" -> tags += arguments.valueOf(arg)
                "--state" -> stateFilter = arguments.valueOf(arg)
                "--url" -> urlOverride = arguments.valueOf(arg)
                "--summary" -> summaryPath = arguments.valueOf(arg, needs = "a file path")
                "--runs" -> runsPath = arguments.valueOf(arg, needs = "a directory")
                "--label" -> label = arguments.valueOf(arg)
                "--video" -> video = true
                else -> if (arg.startsWith("--")) fail("unknown option $arg") else paths += arg
            }
        }
        if (replayAfterRecording && writesSummary) fail("--mode both takes no --summary/--runs")
    }
}

private class BatchTally {
    val outcomes = mutableListOf<ScenarioOutcome>()
    val results = mutableListOf<ScenarioRunResult>()
    var anyRan = false
        private set
    var anyFailed = false
        private set

    fun add(batchResult: BatchResult) {
        keep(batchResult)
        val outcome = batchResult.outcome
        if (!outcome.skipped) anyRan = true
        if (batchResult.failsTheBatch) anyFailed = true
    }

    private fun keep(batchResult: BatchResult) {
        outcomes += batchResult.outcome
        batchResult.result?.let { results += it }
    }
}

internal fun runCommand(args: List<String>, cwd: File, only: Form? = null): Int = exitCodeOf {
    val options = RunOptions().apply { parse(args) }
    val mode = options.mode

    val project = SimulProject.find(cwd)
        ?: fail("no .simul/ directory found from $cwd upwards — run inside an app repo with the .simul convention")
    project.versionWarning()?.let { println(it) }
    TraceScripts.beforeARun(project, ::println)
    val trees = project.ofEveryForm.filter { only == null || it.form == only }
    trees.forEach { tree -> tree.strayTracesNote()?.let { println("note: $it") } }

    val targetsOfEachTree: List<Pair<SimulProject, List<Pair<File, Scenario>>>> = when {
        options.paths.isNotEmpty() -> options.paths.flatMap { path -> filesAt(trees, cwd, path).map { (tree, file) -> tree to scenariosAt(tree, cwd, path, file, options.stateFilter) } }
            .groupBy({ it.first }, { it.second })
            .map { (tree, found) -> tree to found.flatten().distinctBy { (md, scenario) -> md.absolutePath to scenario.name } }
        options.all || options.tags.isNotEmpty() || options.stateFilter != null ->
            trees.map { tree -> tree to (scenariosSelectedBy(options, tree) ?: return EXIT_ERROR) }
        else -> fail("nothing to run: give a scenario path, --tag <tag>, or --all")
    }
    val runsOfEachTree = targetsOfEachTree.filter { (_, targets) -> targets.isNotEmpty() }.map { (tree, targets) -> tree to withEntries(tree, targets, mode) }
    if (runsOfEachTree.isEmpty()) fail("no scenarios matched")
    if (options.dryRun) {
        for ((tree, runs) in runsOfEachTree) runs.forEach { (md, scenario) -> printPlan(tree, md, scenario, mode) }
        return EXIT_OK
    }

    val llm = options.urlOverride?.let { project.config.llm.copy(url = it) } ?: project.config.llm
    if (mode != RunMode.REPLAY) llm.keyProblem()?.let { fail(it) }
    val atTheTerminal = !options.writesSummary
    if (mode == RunMode.LLM && atTheTerminal) llm.unreachable()?.let { fail(it) }
    val touchesDevice = mode == RunMode.LLM ||
        runsOfEachTree.any { (tree, runs) -> runs.any { (md, scenario) -> tree.traceFileFor(md, scenario).isFile } }
    if (touchesDevice) DeviceTools.missing()?.let { fail(it) }
    val runsDir = options.runsPath?.let { resolvePath(cwd, it).absoluteFile }
    val batchStart = System.currentTimeMillis()

    val serials = try {
        Devices.forRun(project.config.app)
    } catch (e: IllegalStateException) {
        fail(e.message ?: "no device")
    }
    val devices = serials.map { AdbOps(statesDir = project.statesDir, serial = it) }
    val devicesOfEachForm = if (touchesDevice) devices.groupBy(::formOf) else emptyMap()
    fun devicesOf(form: Form): List<AdbOps> = if (touchesDevice) devicesOfEachForm[form].orEmpty() else devices
    if (devices.size > 1) println("devices: ${devices.size} — ${serials.joinToString(", ")}")
    val aReportHoldsOneForm = runsOfEachTree.size > 1
    fun runsDirOf(tree: SimulProject): File? = runsDir?.let { if (aReportHoldsOneForm) File(it, tree.form.reportName) else it }

    val tally = BatchTally()
    val outcomesOfEachTree = mutableListOf<Pair<SimulProject, List<ScenarioOutcome>>>()
    for ((tree, runs) in runsOfEachTree) {
        val itsDevices = devicesOf(tree.form)
        val onlyDevice = itsDevices.singleOrNull()
        val outcomesBefore = tally.outcomes.size
        when {
            itsDevices.isEmpty() -> for ((md, scenario) in runs) {
                val why = "not run — no ${tree.form.device} is attached"
                println("SKIPPED ${scenario.name}: $why")
                tally.add(BatchResult(outcomeWithout(tree, md, scenario, OutcomeStatus.SKIPPED, why), null))
            }
            onlyDevice == null ->
                runOverDevices(tree, runs, itsDevices, mode, llm, options.video, runsDirOf(tree), thenReplay = options.replayAfterRecording)
                    .forEach(tally::add)
            else -> {
                if (touchesDevice) tree.config.app?.let { app -> onlyDevice.notInstalled(app)?.let { fail(it) } }
                BatchSession(tree, onlyDevice, ::println, runsDirOf(tree)).use { batch ->
                    batch.pin()
                    for ((md, scenario) in runs) {
                        val result = batch.run(md, scenario, mode, llm, options.video)
                        tally.add(result)
                        if (options.replayAfterRecording && result.outcome.passed) {
                            tally.add(batch.run(md, scenario, RunMode.REPLAY, llm, options.video).asVerificationOfRecording())
                        }
                    }
                }
            }
        }
        outcomesOfEachTree += tree to tally.outcomes.drop(outcomesBefore)
    }

    if (mode == RunMode.LLM) TraceScripts.afterRecording(project, ::println)
    if (!tally.anyRan) println("warning: no scenario was executed (all skipped)")
    if (tally.outcomes.size > 1) recap(tally.outcomes).forEach(::println)
    if (tally.results.size > 1) println(batchTimeLine(System.currentTimeMillis() - batchStart, tally.results, devices.size))
    val label = options.label ?: mode.name.lowercase()
    fun shown(file: File) = file.relativeToOrSelf(cwd).path.let { if (it.startsWith("..")) file.absolutePath else it }
    options.summaryPath?.let { path ->
        val ofOneForm = trees.singleOrNull()?.takeIf { only != null }
        val whole = summaryOf(ofOneForm ?: project, label, mode, batchStart, tally.outcomes, ofOneForm?.let { devicesOf(it.form) }.orEmpty().ifEmpty { devices })
        val file = resolvePath(cwd, path)
        RunSummaryJson.write(ofOneForm?.let(whole::asWrittenIn) ?: whole, file)
        println("summary: ${shown(file)} ${passedLine(tally.outcomes)}")
    }
    if (runsDir != null) for ((tree, outcomes) in outcomesOfEachTree) {
        val dir = checkNotNull(runsDirOf(tree))
        println("runs: ${shown(dir)} ${passedLine(outcomes)}")
        writeRuns(tree, dir, summaryOf(tree, label, mode, batchStart, outcomes, devicesOf(tree.form).ifEmpty { devices }), mode, ::shown)
    }
    if (tally.anyFailed) EXIT_FAILED else EXIT_OK
}

internal fun formOf(device: AdbOps): Form = if (device.isTv()) Form.TV else Form.TOUCH

internal fun pathsOfEachTree(project: SimulProject, cwd: File, paths: List<String>): Map<SimulProject, List<String>> =
    if (paths.isEmpty()) project.ofEveryForm.filter { it.scenarios().isNotEmpty() }.associateWith { emptyList() }
    else paths.flatMap { path -> filesAt(project.ofEveryForm, cwd, path).map { (tree, _) -> tree to path } }.groupBy({ it.first }, { it.second })

private fun filesAt(trees: List<SimulProject>, cwd: File, path: String): List<Pair<SimulProject, File>> {
    resolvePath(cwd, path).takeIf { it.isFile }?.let { file -> return listOf((trees.firstOrNull { it.owns(file) } ?: trees.first()) to file) }
    return trees.mapNotNull { tree ->
        val inTree = tree.inThisTree(path)
        val file = tree.fileAt(inTree).takeIf { it.isFile } ?: inTree.takeIf { it.endsWith(SimulProject.TRACE_SUFFIX) }?.let(tree::traceAt)
        file?.let { tree to it }
    }.ifEmpty { fail("scenario not found: $path") }
}

private fun scenariosAt(project: SimulProject, cwd: File, path: String, file: File, stateFilter: String?): List<Pair<File, Scenario>> {
    val runOfTrace = file.takeIf { it.name.endsWith(SimulProject.TRACE_SUFFIX) }?.let(project::scenarioOfTrace)
    val md = runOfTrace?.first ?: file
    if (!md.isFile) fail("$path: no scenario beside this trace (${md.name})")
    val scenario = readingScenario(md, cwd) { project.load(md) }
    if (scenario.handedBy.isNotEmpty()) {
        return scenario.handedBy.map(project::fileAt).flatMap { host ->
            readingScenario(host, cwd) { project.load(host).variants().map { host to it } }
        }
    }
    val variants = scenario.variants()
    val asked = if (runOfTrace == null) variants else variants.filter { it.run == runOfTrace.second }.ifEmpty {
        fail("$path: ${md.name} has no such run (its traces: ${variants.joinToString { project.traceFileFor(md, it).name }})")
    }
    return asked.filter { stateFilter == null || it.precondition == stateFilter }.map { md to it }
}

private inline fun <T> readingScenario(md: File, cwd: File, read: () -> T): T = try {
    read()
} catch (e: IllegalArgumentException) {
    fail("${md.relativeToOrSelf(cwd)}: ${e.message}")
}

private fun scenariosSelectedBy(options: RunOptions, project: SimulProject): List<Pair<File, Scenario>>? {
    var someScenarioIsBroken = false
    val all = project.scenarioVariants { md, why ->
        System.err.println("error: ${project.shown(project.relOf(md))}: $why")
        someScenarioIsBroken = true
    }
    if (someScenarioIsBroken) return null
    return all.filter { (_, scenario) ->
        (options.tags.isEmpty() || scenario.tags.any { it in options.tags }) &&
            (options.stateFilter == null || scenario.precondition == options.stateFilter)
    }
}

private fun printPlan(project: SimulProject, md: File, scenario: Scenario, mode: RunMode) {
    val trace = project.traceFileFor(md, scenario)
    val planned = if (mode == RunMode.AUTO) (if (trace.isFile) "replay" else "skip (no trace)") else mode.name.lowercase()
    println("${scenario.name} (${scenarioPath(project, md, scenario)})")
    println("  mode: $planned  trace: ${project.traceState(md, scenario).name.lowercase()}  tags: ${scenario.tags}" +
        (scenario.state?.let { "  state: $it" } ?: "") +
        (if (scenario.modeValues.isEmpty()) "" else "  with: " + scenario.modeValues.entries.joinToString(", ") { (name, value) -> "$name=$value" }))
    scenario.entryKey?.let { println("  starts from the way in to '$it' (${project.entryOf(it)?.file ?: SimulProject.ENTRY_FILE})") }
    scenario.steps.forEachIndexed { index, step ->
        scenario.sections.firstOrNull { it.first == index }?.let { println(sectionHeading(it) + sectionStart(it.open)) }
        if (scenario.ensure != null && index == 0) {
            println("  1. ensure: $step")
            scenario.ensure.by.forEach { println("     by: $it") }
        } else {
            println("  ${index + 1}. $step")
        }
    }
}

private fun sectionHeading(section: Scenario.Section): String = when {
    section.preparation -> "  setup — asked of the model in every mode; `by` is done only when the state does not hold"
    section.checkFile != null -> "  then the check ${section.checkFile.removeSuffix(".md")}" +
        if (section.given.isEmpty()) "" else section.given.entries.joinToString(", ", " (", ")") { (name, value) -> "$name: $value" }
    else -> "  ## ${section.title}"
}

private fun sectionStart(open: Scenario.Open?): String {
    if (open == null) return ""
    val account = open.appState?.let { " as '$it'" } ?: ""
    val place = if (open.elsewhere) " at ${open.deeplink ?: "the way in to '${open.entry}'"}" else ""
    return " — starts$account$place"
}

private fun batchTimeLine(wallMs: Long, results: List<ScenarioRunResult>, deviceCount: Int): String {
    if (deviceCount == 1) return timeLine(wallMs, results, ::humanDuration)
    val timeOnDevicesMs = results.sumOf { it.wallMs }
    return "wall ${humanDuration(wallMs)} on $deviceCount devices — device " + timeLine(timeOnDevicesMs, results, ::humanDuration)
}

private fun passedLine(outcomes: List<ScenarioOutcome>): String {
    val unverifiable = outcomes.sumOf { it.unverifiableSteps }
    return "(${outcomes.count { it.passed }}/${outcomes.size} passed" +
        (if (unverifiable > 0) ", $unverifiable step${if (unverifiable == 1) "" else "s"} unverifiable" else "") +
        notRestored(outcomes) + ")"
}

private fun notRestored(outcomes: List<ScenarioOutcome>): String {
    val screens = outcomes.count { it.screenDidNotComeBack }
    return if (screens == 0) "" else ", $screens screen${if (screens == 1) "" else "s"} not restored after a kill"
}

private fun RunSummary.asWrittenIn(tree: SimulProject): RunSummary = copy(scenarios = scenarios.map { it.copy(path = tree.inThisTree(it.path)) })

internal fun summaryOf(project: SimulProject, label: String, mode: RunMode, batchStart: Long, outcomes: List<ScenarioOutcome>, devices: List<DeviceOps>): RunSummary {
    val ended = System.currentTimeMillis()
    val ops = devices.first()
    return RunSummary(
        label = label,
        mode = mode.name.lowercase(),
        startedAt = RunSummaryJson.stamp(batchStart),
        durationMs = ended - batchStart,
        agentVersion = AGENT_VERSION,
        appVersionName = ops.appVersionName(project.config.app),
        device = devices.mapNotNull { it.deviceName() }.distinct().joinToString(", ").ifEmpty { null },
        scenarios = outcomes,
        androidCli = ops.androidCliVersion(),
        app = project.config.app,
        endedAt = RunSummaryJson.stamp(ended),
    )
}

internal fun writeRuns(project: SimulProject, dir: File, summary: RunSummary, mode: RunMode, shown: (File) -> String = { it.path }): File? {
    RunSummaryJson.write(summary.asWrittenIn(project), File(dir, "run.json"))
    val recordingIsHalfOfAReport = mode == RunMode.LLM
    if (recordingIsHalfOfAReport) return null
    return runCatching { SitePages.build(dir, dir, SitePages.Options(text = project.config.reportText)) }
        .onSuccess { println("report: ${shown(it.index)} — ${it.counts()}") }
        .onFailure { println("warning: report not written: ${it.message}") }
        .getOrNull()?.index
}

internal fun withEntries(project: SimulProject, targets: List<Pair<File, Scenario>>, mode: RunMode): List<Pair<File, Scenario>> {
    val asked = targets.map { it.first.absoluteFile }.toSet()
    val screensEntered = targets.flatMap { (_, scenario) -> listOfNotNull(scenario.entryKey) + scenario.sections.mapNotNull { it.open?.entry } }.distinct()
    val entriesToRecordFirst = if (mode != RunMode.LLM) emptyList() else screensEntered.mapNotNull { screen ->
        val entry = project.fileAt(project.entryOf(screen)?.file ?: return@mapNotNull null)
        val itsScenario = project.load(entry)
        val needsRecording = entry.absoluteFile !in asked && project.traceState(entry, itsScenario) != TraceState.OK
        if (needsRecording) entry to itsScenario else null
    }
    return (entriesToRecordFirst + targets).sortedBy { (md, _) -> !SimulProject.isEntry(md) }
}

internal fun recap(outcomes: List<ScenarioOutcome>): List<String> = buildList {
    add("")
    add("── ${outcomes.count { it.passed }}/${outcomes.size} passed${notRestored(outcomes)} ──")
    for (o in outcomes.filterNot { it.passed }) {
        val where = o.failedStep?.let { " step ${it.index}: ${it.text}" } ?: ""
        val why = (o.failedStep?.reason ?: o.reason)?.let { " — $it" } ?: ""
        add("${o.status} ${o.path}${o.mode?.let { " [$it]" } ?: ""}$where$why")
        o.reportDir?.let { add("  $it") }
    }
    for (o in outcomes.filter { it.screenDidNotComeBack }) {
        add("NOT RESTORED ${o.path}${o.restore?.reason?.let { " — $it" } ?: ""}")
        o.reportDir?.let { add("  $it") }
    }
}

internal fun timeLine(wallMs: Long, runs: List<ScenarioRunResult>, time: (Long) -> String = ::secs): String {
    val share = { ms: Long -> if (wallMs > 0) "${ms * 100 / wallMs}% " else "" }
    fun part(name: String, ms: Long) = if (ms > 0) "$name ${share(ms)}${time(ms)}" else null
    val setup = runs.sumOf { it.setupMs }
    val llm = runs.sumOf { it.llm?.durationMs ?: 0 }
    val device = runs.fold(DeviceCost()) { sum, run -> sum + run.deviceCost }
    val wrapUp = runs.sumOf { (it.wallMs - it.durationMs).coerceAtLeast(0) }
    val unaccounted = wallMs - setup - llm - device.totalMs - wrapUp
    val parts = listOfNotNull(part("setup", setup), part("llm", llm)) + device.parts(time, share) +
        listOfNotNull(part("wrap-up", wrapUp), part("other", unaccounted))
    return "time ${time(wallMs)} = ${parts.joinToString(" · ")}"
}

private const val REPLAY_VIDEO = "replay.mp4"
private const val RESTORE_VIDEO = "restore.mp4"

private fun ScreenRecorder.Recording.playable(): VideoInfo? = file?.let { VideoInfo(it, startedAtMs, durationMs) }

internal fun executeScenario(
    project: SimulProject,
    md: File,
    scenario: Scenario,
    trace: TraceFile?,
    mode: RunMode,
    llm: LlmConfig,
    traceFile: File,
    ops: DeviceOps,
    log: (String) -> Unit,
    video: Boolean,
    runsDir: File?,
): ScenarioRunResult {
    val startedAt = System.currentTimeMillis()
    val config = project.config
    val reportDir = if (runsDir != null) ReportDirs.inRuns(runsDir, project, md, scenario)
                    else ReportDirs.create(project.runsDir, scenario.name)

    val listener = SwitchableListener()
    var recording: ScreenRecorder.Recording? = null
    var restoreRecording: ScreenRecorder.Recording? = null
    val recorderProblems = mutableListOf<String>()
    val result = DeviceStack(config.app, Trace(File(reportDir, "agent.jsonl")), config.scrollLimit, listener, serial = ops.serial).use { stack ->
        val executor = SessionStepExecutor(stack.controller, { llm.client(onThrottled = { log("    llm: 429 from the endpoint") }) }, llm.llmModel(), config.maxTurns,
            log = { log("    $it") }, appContext = config.context, accountState = config.accountState(scenario), accountLine = config::accountLine,
            problem = { llm.keyProblem() }, thinking = llm.thinking)
        val recorder = if (video) ScreenRecorder(serial = ops.serial) else null
        val videoStandsInForStepFrames = video && mode == RunMode.REPLAY
        val isTheWayInOfAScreen = SimulProject.isEntry(md) && !project.isATabOfItsScreen(md)
        val checksRestoreAfterProcessDeath = isTheWayInOfAScreen && config.processDeath
        var restoreRecorder: ScreenRecorder? = null
        fun stopRecordingTheSteps() {
            if (recorder == null || recording != null) return
            recording = recorder.stop(File(reportDir, REPLAY_VIDEO))
            recorder.problem?.let(recorderProblems::add)
        }
        fun recordRestoreCheckInItsOwnFile() {
            if (recorder == null) return
            stopRecordingTheSteps()
            restoreRecorder = ScreenRecorder(serial = ops.serial).also { it.start() }
        }
        val runner = ScenarioRunner(stack.controller, listener, ops, executor, reportDir, config.app,
            locale = config.device.locale, network = config.device.network, stepFrames = !videoStandsInForStepFrames, log = log, onSetupDone = { recorder?.start() },
            onStepsDone = { stopRecordingTheSteps() },
            onRestoreCheckStarts = { recordRestoreCheckInItsOwnFile() },
            entries = project::entryOf, checksRestoreAfterKill = checksRestoreAfterProcessDeath)

        log("── ${scenario.name} [${mode.name.lowercase()}]${ops.serial?.let { " on $it" } ?: ""} ${"─".repeat(30)}")
        try {
            runner.run(scenario, trace, mode)
        } finally {
            stopRecordingTheSteps()
            restoreRecorder?.let {
                restoreRecording = it.stop(File(reportDir, RESTORE_VIDEO))
                it.problem?.let(recorderProblems::add)
            }
        }
    }

    val notRestored = if (result.restore?.status == StepStatus.FAILED) ", not restored after a kill" else ""
    log("${result.status}$notRestored: ${scenario.name}  (${result.durationMs}ms, report: ${reportDir.path})")
    result.llm?.let { log("  ${it.summary(totalMs = result.durationMs)}") }

    if (video) {
        recorderProblems.forEach { log("  video: $it") }
        listOfNotNull(recording, restoreRecording).flatMap { it.files }.forEach { log("  video: ${it.relativeToOrSelf(project.appRoot).path}") }
    }

    val reported = result.copy(
        reportDir = reportDir, video = recording?.playable(),
        restore = result.restore?.copy(video = restoreRecording?.playable()),
    )
    ResultJson.write(reported, mode.name.lowercase(), resultMeta(project, md, scenario, reported, traceFile, ops), reportDir)

    result.updatedTrace?.let { updated ->
        val kept = project.keepTrace(md, scenario, updated)
        if (mode == RunMode.REPLAY) {
            TraceJson.write(updated, File(reportDir, "trace.updated.json"))
            log("  trace updated (lastCoords) — review the diff of ${kept.path}")
        } else {
            TraceScripts.recorded(project, kept)
            log("  trace recorded: ${kept.path}")
        }
    }
    val timed = reported.copy(wallMs = System.currentTimeMillis() - startedAt)
    log("  ${timeLine(timed.wallMs, listOf(timed))}")
    return timed
}

private fun resultMeta(project: SimulProject, md: File, scenario: Scenario, result: ScenarioRunResult, traceFile: File, ops: DeviceOps): ResultJson.Meta {
    val relPath = project.relOf(md)
    val nameWithoutItsMode = if (scenario.perMode) scenario.name.removeSuffix("@${scenario.mode}") else scenario.name
    val app = project.config.app
    return ResultJson.Meta(
        feature = areaOf(relPath),
        name = md.nameWithoutExtension,
        state = scenario.run,
        file = relPath,
        source = project.sourceOf(md),
        sources = scenario.sections.mapNotNull { it.checkFile }.distinct().associateWith { project.sourceOf(project.fileAt(it)) },
        title = scenario.title ?: nameWithoutItsMode,
        owner = scenario.owner,
        description = ModeData.plain(fillValues(scenario.description, result.values), scenario.modeValues.keys),
        mentions = scenario.mentions,
        screens = project.layoutsFor(project.screenOf(md)),
        traceRecordedAt = traceRecordedAt(traceFile),
        env = ResultJson.Env(ops.appVersionName(app), ops.deviceName(), ops.androidCliVersion(), ops.osVersion()),
        traceOs = traceOs(traceFile),
        setup = scenario.setup?.let { ResultJson.Setup(it.deeplink, it.launch, scenario.precondition, scenario.entryKey?.let(Modes::screenOf), scenario.entryKey?.let(Modes::modeOf)) },
        screenMode = scenario.mode,
        modeData = scenario.modeValues,
        perMode = scenario.perMode,
    )
}

private fun traceOs(traceFile: File): String? =
    if (traceFile.isFile) runCatching { TraceJson.read(traceFile).os }.getOrNull() else null

private fun traceRecordedAt(traceFile: File): String? {
    if (!traceFile.isFile) return null
    val modifiedOn = SimpleDateFormat("yyyy-MM-dd").format(Date(traceFile.lastModified()))
    val lastCommittedOn = runCatching {
        val checkoutOfTheTrace = traceFile.absoluteFile.parentFile.path
        val hasUncommittedChanges = runProcess(listOf("git", "-C", checkoutOfTheTrace, "status", "--porcelain", "--", traceFile.absolutePath)).isNotBlank()
        if (hasUncommittedChanges) null
        else runProcess(listOf("git", "-C", checkoutOfTheTrace, "log", "-1", "--format=%cs", "--", traceFile.absolutePath)).trim().ifEmpty { null }
    }.getOrNull()
    return lastCommittedOn ?: modifiedOn
}

object ReportDirs {
    private const val STAMP = "yyyyMMdd-HHmmss"

    fun create(runsDir: File, scenario: String): File =
        File(runsDir, "$scenario-${SimpleDateFormat(STAMP).format(Date())}").also { it.mkdirs() }

    fun inRuns(runsDir: File, project: SimulProject, md: File, scenario: Scenario): File {
        val relPath = project.relOf(md)
        val runName = md.nameWithoutExtension + (scenario.run?.let { ".$it" } ?: "")
        val dir = File(runsDir, listOf(areaOf(relPath), runName).filter { it.isNotEmpty() }.joinToString("/"))
        if (dir.isDirectory) dir.deleteRecursively()
        dir.mkdirs()
        return dir
    }

    fun latest(runsDir: File, scenario: String): File? {
        val stampedDirOfScenario = Regex("^${Regex.escape(scenario)}-\\d{8}-\\d{6}$")
        return runsDir.listFiles { f -> f.isDirectory && stampedDirOfScenario.matches(f.name) }?.maxByOrNull { it.name }
    }
}

fun writeCrashLog(runsDir: File, name: String, t: Throwable): File {
    runsDir.mkdirs()
    val file = File(runsDir, "$name-crash-${System.currentTimeMillis()}.log")
    file.writeText(buildString {
        appendLine("crash while running '$name' at ${ZonedDateTime.now()}")
        appendLine(t.stackTraceToString())
    })
    return file
}
