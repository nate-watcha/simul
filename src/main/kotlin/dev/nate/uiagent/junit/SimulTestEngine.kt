package dev.nate.uiagent.junit

import dev.nate.uiagent.cli.BatchResult
import dev.nate.uiagent.cli.Devices
import dev.nate.uiagent.cli.RunMode
import dev.nate.uiagent.cli.Scenario
import dev.nate.uiagent.cli.ScenarioOutcome
import dev.nate.uiagent.cli.SimulProject
import dev.nate.uiagent.cli.outcomeWithout
import dev.nate.uiagent.cli.runOverDevices
import dev.nate.uiagent.cli.scenarioPath
import dev.nate.uiagent.cli.summaryOf
import dev.nate.uiagent.cli.withEntries
import dev.nate.uiagent.cli.writeRuns
import dev.nate.uiagent.device.AdbOps
import dev.nate.uiagent.device.DeviceTools
import org.junit.platform.engine.EngineDiscoveryRequest
import org.junit.platform.engine.ExecutionRequest
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.TestEngine
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.UniqueId
import org.junit.platform.engine.discovery.DirectorySelector
import org.junit.platform.engine.discovery.FileSelector
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor
import org.junit.platform.engine.support.descriptor.EngineDescriptor
import org.junit.platform.engine.support.descriptor.FileSource
import org.opentest4j.TestAbortedException
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties

/**
 * simul as a JUnit Platform engine (`simul`): each scenario is a test, replayed from its committed trace — no
 * recording, and no model but for a `setup: ensure` — as `simul report <trace>…` replays them, with the same report.
 * A test suite's report is an output of its build, `<module>/build/reports/simul/<task>/` ([suiteReportDir]); any
 * other run's is under `.simul/reports/<stamp>/`.
 *
 * What it runs is what it is pointed at, and without that it finds nothing (it is on the class path of test runs
 * that are not its own):
 * - under the Android Gradle plugin, the directory of the test suite it is the engine of — a module's
 *   `src/simulTest/` ([SimulProject.MODULE_DIR]), declared in `testOptions.customSuites` with `assets {}`. The plugin
 *   names it in a properties file the environment points at ([AGP_INPUTS], [AGP_SOURCES]);
 * - a directory or a file a launcher selects ([DirectorySelector], [FileSelector]);
 * - the configuration parameter [SCENARIOS] — a path, for a launcher that selects classes only (a Gradle `Test` task).
 *
 * The project is the `.simul/` at or above that place, and the scenarios are those of the project under it: a
 * module's own, a screen's, or every one from the app's root. A way in that is elsewhere is played from its trace
 * as in any run; a check another scenario hands over to runs with that scenario, where that one is.
 */
class SimulTestEngine internal constructor(
    private val given: () -> Map<String, String>,
    private val runner: Runner,
) : TestEngine {
    /** As the launcher makes it: pointed by the Android Gradle plugin's inputs, run on the devices attached. */
    constructor() : this(::agpInputs, OnDevices)

    override fun getId(): String = ID

    override fun discover(request: EngineDiscoveryRequest, uniqueId: UniqueId): TestDescriptor {
        val places = buildList {
            given()[AGP_SOURCES]?.split(File.pathSeparatorChar, ',')?.forEach { add(File(it.trim())) }
            request.getSelectorsByType(DirectorySelector::class.java).forEach { add(it.directory) }
            request.getSelectorsByType(FileSelector::class.java).forEach { add(it.file) }
            request.configurationParameters.get(SCENARIOS).ifPresent { add(File(it)) }
        }.map { it.absoluteFile }.filter { it.exists() }
        if (places.isEmpty()) return EngineDescriptor(uniqueId, ID)

        val project = places.firstNotNullOfOrNull { SimulProject.find(it) }
            ?: throw IllegalStateException("simul: no .simul/ directory at or above ${places.first()} — the scenarios of a module belong to the project whose .simul/config.yaml says which app they run")
        val root = Root(uniqueId, project)
        fun asked(md: File) = places.any { md.absoluteFile.startsWith(it) }
        // a file that does not parse is a test that fails with why: it is not left out of the count
        val broken = mutableListOf<Pair<File, String>>()
        val picked = project.scenarioVariants { md, why -> broken += md to why }.filter { asked(it.first) }
        for ((md, why) in broken) if (asked(md)) root.addChild(Test(uniqueId.append(SEGMENT, project.relOf(md)), project.relOf(md), md, null, why))
        for ((md, scenario) in withEntries(project, picked, RunMode.REPLAY)) {
            val path = scenarioPath(project, md, scenario)
            root.addChild(Test(uniqueId.append(SEGMENT, path), path, md, scenario, null))
        }
        return root
    }

    override fun execute(request: ExecutionRequest) {
        val root = request.rootTestDescriptor
        val listener = request.engineExecutionListener
        listener.executionStarted(root)
        val tests = root.children.filterIsInstance<Test>()
        for (t in tests.filter { it.scenario == null }) {
            listener.executionStarted(t)
            listener.executionFinished(t, TestExecutionResult.failed(IllegalArgumentException("${t.displayName}: ${t.broken}")))
        }
        val runs = tests.filter { it.scenario != null }
        if (root !is Root || runs.isEmpty()) return listener.executionFinished(root, TestExecutionResult.successful())
        // several devices report at once, and a scenario a device could not start is handed to another: one start, one end
        val byRun = runs.associateBy { it.md.absoluteFile to it.scenario!!.name }
        val started = HashSet<Test>()
        val ended = HashSet<Test>()
        fun start(md: File, scenario: Scenario) = synchronized(listener) {
            byRun[md.absoluteFile to scenario.name]?.takeIf(started::add)?.let(listener::executionStarted)
        }
        fun end(md: File, scenario: Scenario, outcome: ScenarioOutcome, where: File?) = synchronized(listener) {
            val t = byRun[md.absoluteFile to scenario.name]?.takeIf(ended::add) ?: return@synchronized
            if (started.add(t)) listener.executionStarted(t)
            listener.executionFinished(t, resultOf(outcome, where))
        }
        try {
            val project = root.project
            val outcomes = runner.run(project, runs.map { it.md to it.scenario!! }, suiteReportDir(given()), ::start) { md, scenario, outcome -> end(md, scenario, outcome, project.appRoot) }
            // whatever the runner gave no end for was not run: said as it says of a scenario no device took
            for ((i, t) in runs.withIndex()) if (t !in ended) end(t.md, t.scenario!!, outcomes.getOrNull(i)
                ?: outcomeWithout(project, t.md, t.scenario, "CRASH", "not run"), project.appRoot)
            listener.executionFinished(root, TestExecutionResult.successful())
        } catch (e: Throwable) {
            // what stops the whole run — no adb, no device, the app not installed — is said once, of the engine
            listener.executionFinished(root, TestExecutionResult.failed(e))
        }
    }

    /** How the scenarios get run: on the devices attached ([OnDevices]), unless a test stands in. */
    internal fun interface Runner {
        /**
         * Run [runs], saying [start] as each one begins and [end] with what came of it; the outcomes, in the order of
         * [runs]. The report is written to [reports], in place of the one that was there — or, with none, under
         * `.simul/reports/<stamp>/`. Throws when nothing can run at all.
         */
        fun run(project: SimulProject, runs: List<Pair<File, Scenario>>, reports: File?, start: (File, Scenario) -> Unit, end: (File, Scenario, ScenarioOutcome) -> Unit): List<ScenarioOutcome>
    }

    /** The engine's root when it was pointed at a project. */
    internal class Root(id: UniqueId, val project: SimulProject) : EngineDescriptor(id, ID)

    /** One run of a scenario — or, with [broken], a scenario file that could not be read. */
    internal class Test(id: UniqueId, name: String, val md: File, val scenario: Scenario?, val broken: String?) :
        AbstractTestDescriptor(id, name, FileSource.from(md)) {
        override fun getType(): TestDescriptor.Type = TestDescriptor.Type.TEST
    }

    companion object {
        const val ID = "simul"

        /** Configuration parameter: the directory (or scenario file) to run, for a launcher that cannot select one. */
        const val SCENARIOS = "simul.scenarios"

        /** The environment variable the Android Gradle plugin points at its inputs with: a properties file. */
        const val AGP_INPUTS = "com.android.junit.engine.input.parameters"

        /** In that file, the directories of the test suite — for an `assets {}` suite, `src/<suite>/`. */
        const val AGP_SOURCES = "com.android.junit.engine.source.folders"

        /** In that file, where the plugin keeps what the suite's task leaves: `<build>/intermediates/<variant>/<task>/results`. */
        const val AGP_RESULTS = "com.android.junit.engine.results.dir"

        private const val SEGMENT = "scenario"

        /**
         * Where a test suite's report is written: `<build>/reports/simul/<task>/`, beside what Gradle reports of the
         * same task (`<build>/reports/tests/<task>/`) — an output of the build, replaced by the next run and gone
         * with `clean`. The build directory and the task are read off where the plugin keeps the task's results
         * ([AGP_RESULTS]); null when it names no such place, for a run that is not a suite's.
         */
        internal fun suiteReportDir(given: Map<String, String>): File? {
            val results = given[AGP_RESULTS]?.takeIf { it.isNotBlank() }?.let(::File)?.absoluteFile ?: return null
            val build = generateSequence(results) { it.parentFile }.firstOrNull { it.name == "intermediates" }?.parentFile ?: return null
            return File(build, "reports/simul/${results.parentFile.name}")
        }

        private fun agpInputs(): Map<String, String> {
            val file = System.getenv(AGP_INPUTS)?.let(::File)?.takeIf { it.isFile } ?: return emptyMap()
            val props = Properties().apply { file.reader().use(::load) }
            return props.stringPropertyNames().associateWith(props::getProperty)
        }

        /**
         * A scenario's outcome as JUnit has it: passed; failed with the step it stopped at and why; not run (no
         * trace, a way in that failed) as aborted — which a report shows as skipped; and a crash as the failure it is.
         */
        internal fun resultOf(o: ScenarioOutcome, appRoot: File?): TestExecutionResult {
            // the report is said from the app's root, unless it was written outside it
            val report = o.reportDir?.let { "\nreport: ${appRoot?.takeUnless { _ -> File(it).isAbsolute }?.let { root -> File(root, it).path } ?: it}" }.orEmpty()
            // what is thrown says what happened on the device: where in the engine it was put into words says nothing
            fun <T : Throwable> T.plain(): T = apply { stackTrace = emptyArray() }
            return when (o.status) {
                "PASSED" -> TestExecutionResult.successful()
                "SKIPPED" -> TestExecutionResult.aborted(TestAbortedException(o.reason ?: "not run").plain())
                "FAILED" -> {
                    val at = o.failedStep?.let { f -> (if (f.isSetup) "setup" else "step ${f.index} `${f.text}`") + " — ${f.reason ?: "failed"}" } ?: (o.reason ?: "failed")
                    TestExecutionResult.failed(AssertionError("$at$report").plain())
                }
                else -> TestExecutionResult.failed(IllegalStateException("${o.reason ?: o.status}$report").plain())
            }
        }
    }

    /** On the devices attached, as `simul report <trace>…` runs them: replayed with the screen recorded, and the report written. */
    internal object OnDevices : Runner {
        override fun run(project: SimulProject, runs: List<Pair<File, Scenario>>, reports: File?, start: (File, Scenario) -> Unit, end: (File, Scenario, ScenarioOutcome) -> Unit): List<ScenarioOutcome> {
            project.versionWarning()?.let(::println)
            project.strayTracesNote()?.let { println("note: $it") }
            // nothing to replay needs no device: every scenario says it has no trace
            val mode = RunMode.REPLAY
            if (runs.none { (md, sc) -> project.traceFileFor(md, sc).isFile })
                return runs.map { (md, sc) -> outcomeWithout(project, md, sc, "SKIPPED", "no trace").also { start(md, sc); end(md, sc, it) } }
            DeviceTools.missing()?.let { error(it) }
            val serials = Devices.forRun(project.config.app)
            val devices = serials.map { AdbOps(statesDir = project.statesDir, serial = it) }
            // one device, and it does not answer: said once, not of every scenario (over several, the ones that answer run)
            if (devices.size == 1) devices.first().unresponsive()?.let { error("no device to run on — $it") }
            if (devices.size == 1) project.config.app?.let { app -> devices.first().notInstalled(app)?.let { error(it) } }
            if (devices.size > 1) println("devices: ${devices.size} — ${serials.joinToString(", ")}")

            // a suite's report is the last run's: what an earlier run left there would be read as this one's
            val dir = (reports?.also { it.deleteRecursively() }
                ?: File(project.reportsDir, LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")))).apply { mkdirs() }
            val llm = project.config.llm
            val began = System.currentTimeMillis()
            val results: List<BatchResult> = runOverDevices(project, runs, devices, mode, llm, video = true, runsDir = dir,
                runOne = { session, md, scenario, m, log ->
                    start(md, scenario)
                    // a device that could not start it hands it to another: that one says how it ended
                    session.run(md, scenario, m, llm, video = true, scenarioLog = log).also { if (!it.deviceGone) end(md, scenario, it.outcome) }
                })
            val outcomes = results.map { it.outcome }
            writeRuns(project, dir, summaryOf(project, "replay", mode, began, outcomes, devices), mode)
            return outcomes
        }
    }
}
