package dev.nate.uiagent.junit

import dev.nate.uiagent.cli.Devices
import dev.nate.uiagent.cli.RunMode
import dev.nate.uiagent.cli.Scenario
import dev.nate.uiagent.cli.TraceScripts
import dev.nate.uiagent.cli.ScenarioOutcome
import dev.nate.uiagent.cli.Form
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
import org.junit.platform.engine.EngineExecutionListener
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
import java.util.Properties

class SimulTestEngine internal constructor(
    private val agpInputs: () -> Map<String, String>,
    private val runner: Runner,
) : TestEngine {
    constructor() : this(::readAgpInputsFile, OnDevices)

    override fun getId(): String = ID

    override fun discover(request: EngineDiscoveryRequest, uniqueId: UniqueId): TestDescriptor {
        val pointedAt = placesPointedAt(request)
        if (pointedAt.isEmpty()) return EngineDescriptor(uniqueId, ID)

        val project = pointedAt.firstNotNullOfOrNull { SimulProject.find(it) }
            ?: throw IllegalStateException("simul: no .simul/ directory at or above ${pointedAt.first()} — the scenarios of a module belong to the project whose .simul/config.yaml says which app they run")
        val root = Root(uniqueId, project)
        fun isPointedAt(md: File) = pointedAt.any { md.absoluteFile.startsWith(it) }

        for (tree in project.ofEveryForm) {
            val unreadable = mutableListOf<Pair<File, String>>()
            val readable = tree.scenarioVariants { md, why -> unreadable += md to why }.filter { isPointedAt(it.first) }
            for ((md, why) in unreadable) if (isPointedAt(md)) {
                val path = tree.shown(tree.relOf(md))
                root.addChild(UnreadableScenario(uniqueId.append(SEGMENT, path), path, md, why))
            }
            for ((md, scenario) in withEntries(tree, readable, RunMode.REPLAY)) {
                val path = scenarioPath(tree, md, scenario)
                root.addChild(ScenarioTest(uniqueId.append(SEGMENT, path), path, md, scenario, tree))
            }
        }
        return root
    }

    private fun placesPointedAt(request: EngineDiscoveryRequest): List<File> = buildList {
        agpInputs()[AGP_SOURCE_FOLDERS_KEY]?.split(File.pathSeparatorChar, ',')?.forEach { add(File(it.trim())) }
        request.getSelectorsByType(DirectorySelector::class.java).forEach { add(it.directory) }
        request.getSelectorsByType(FileSelector::class.java).forEach { add(it.file) }
        request.configurationParameters.get(SCENARIOS).ifPresent { add(File(it)) }
    }.map { it.absoluteFile }.filter { it.exists() }

    override fun execute(request: ExecutionRequest) {
        val root = request.rootTestDescriptor
        val listener = request.engineExecutionListener
        listener.executionStarted(root)
        for (file in root.children.filterIsInstance<UnreadableScenario>()) {
            listener.executionStarted(file)
            listener.executionFinished(file, TestExecutionResult.failed(IllegalArgumentException("${file.displayName}: ${file.why}")))
        }
        val tests = root.children.filterIsInstance<ScenarioTest>()
        if (root !is Root || tests.isEmpty()) return listener.executionFinished(root, TestExecutionResult.successful())
        val progress = OncePerTest(listener, tests, root.project.appRoot)
        val testsOfEachTree = tests.groupBy { it.tree }
        val reportDirOfTheSuite = suiteReportDir(agpInputs())
        try {
            for ((tree, itsTests) in testsOfEachTree) {
                val reportDir = reportDirOfTheSuite?.let { if (testsOfEachTree.size > 1) File(it, tree.form.reportName) else it }
                val outcomes = runner.run(tree, itsTests.map { it.md to it.scenario }, reportDir, progress::started, progress::ended)
                itsTests.forEachIndexed { i, test ->
                    if (!progress.hasEnded(test)) {
                        progress.ended(test.md, test.scenario, outcomes.getOrNull(i) ?: outcomeWithout(tree, test.md, test.scenario, "CRASH", "not run"))
                    }
                }
            }
            listener.executionFinished(root, TestExecutionResult.successful())
        } catch (stoppedTheWholeRun: Throwable) {
            listener.executionFinished(root, TestExecutionResult.failed(stoppedTheWholeRun))
        }
    }

    private class OncePerTest(private val listener: EngineExecutionListener, tests: List<ScenarioTest>, private val appRoot: File) {
        private val byRun = tests.associateBy { it.md.absoluteFile to it.scenario.name }
        private val started = HashSet<ScenarioTest>()
        private val ended = HashSet<ScenarioTest>()

        fun started(md: File, scenario: Scenario) {
            synchronized(listener) {
                val test = byRun[md.absoluteFile to scenario.name] ?: return
                if (started.add(test)) listener.executionStarted(test)
            }
        }

        fun ended(md: File, scenario: Scenario, outcome: ScenarioOutcome) {
            synchronized(listener) {
                val test = byRun[md.absoluteFile to scenario.name]?.takeIf(ended::add) ?: return
                if (started.add(test)) listener.executionStarted(test)
                listener.executionFinished(test, resultOf(outcome, appRoot))
            }
        }

        fun hasEnded(test: ScenarioTest): Boolean = test in ended
    }

    internal fun interface Runner {
        fun run(
            project: SimulProject,
            runs: List<Pair<File, Scenario>>,
            suiteReportDir: File?,
            start: (File, Scenario) -> Unit,
            end: (File, Scenario, ScenarioOutcome) -> Unit,
        ): List<ScenarioOutcome>
    }

    internal class Root(id: UniqueId, val project: SimulProject) : EngineDescriptor(id, ID)

    internal class ScenarioTest(id: UniqueId, path: String, val md: File, val scenario: Scenario, val tree: SimulProject) :
        AbstractTestDescriptor(id, path, FileSource.from(md)) {
        override fun getType(): TestDescriptor.Type = TestDescriptor.Type.TEST
    }

    internal class UnreadableScenario(id: UniqueId, path: String, md: File, val why: String) :
        AbstractTestDescriptor(id, path, FileSource.from(md)) {
        override fun getType(): TestDescriptor.Type = TestDescriptor.Type.TEST
    }

    companion object {
        const val ID = "simul"
        const val SCENARIOS = "simul.scenarios"

        const val AGP_INPUTS_FILE_ENV = "com.android.junit.engine.input.parameters"
        const val AGP_SOURCE_FOLDERS_KEY = "com.android.junit.engine.source.folders"
        const val AGP_RESULTS_DIR_KEY = "com.android.junit.engine.results.dir"

        private const val SEGMENT = "scenario"

        internal fun suiteReportDir(agpInputs: Map<String, String>): File? {
            // The Android Gradle plugin keeps a suite task's results in <build>/intermediates/<variant>/<task>/results.
            val taskResults = agpInputs[AGP_RESULTS_DIR_KEY]?.takeIf { it.isNotBlank() }?.let(::File)?.absoluteFile ?: return null
            val buildDir = generateSequence(taskResults) { it.parentFile }.firstOrNull { it.name == "intermediates" }?.parentFile ?: return null
            val taskName = taskResults.parentFile.name
            return File(buildDir, "reports/simul/$taskName")
        }

        private fun readAgpInputsFile(): Map<String, String> {
            val file = System.getenv(AGP_INPUTS_FILE_ENV)?.let(::File)?.takeIf { it.isFile } ?: return emptyMap()
            val props = Properties().apply { file.reader().use(::load) }
            return props.stringPropertyNames().associateWith(props::getProperty)
        }

        internal fun resultOf(outcome: ScenarioOutcome, appRoot: File): TestExecutionResult = when (outcome.status) {
            "PASSED" -> if (outcome.screenDidNotComeBack) TestExecutionResult.failed(AssertionError(notRestored(outcome) + reportLine(outcome, appRoot)).withoutStackTrace())
                        else TestExecutionResult.successful()
            "SKIPPED" -> TestExecutionResult.aborted(TestAbortedException(outcome.reason ?: "not run").withoutStackTrace())
            "FAILED" -> TestExecutionResult.failed(AssertionError(whereItFailed(outcome) + reportLine(outcome, appRoot)).withoutStackTrace())
            else -> TestExecutionResult.failed(IllegalStateException((outcome.reason ?: outcome.status) + reportLine(outcome, appRoot)).withoutStackTrace())
        }

        private fun notRestored(outcome: ScenarioOutcome): String =
            "killed in the background and reopened, the app was not back on this screen" + (outcome.restore?.reason?.let { " — $it" } ?: "")

        private fun whereItFailed(outcome: ScenarioOutcome): String {
            val step = outcome.failedStep ?: return outcome.reason ?: "failed"
            val where = if (step.isSetup) "setup" else "step ${step.index} `${step.text}`"
            return "$where — ${step.reason ?: "failed"}"
        }

        private fun reportLine(outcome: ScenarioOutcome, appRoot: File): String {
            val reportDir = outcome.reportDir ?: return ""
            val writtenOutsideTheApp = File(reportDir).isAbsolute
            return "\nreport: ${if (writtenOutsideTheApp) reportDir else File(appRoot, reportDir).path}"
        }

        private fun <T : Throwable> T.withoutStackTrace(): T = apply { stackTrace = emptyArray() }
    }

    internal object OnDevices : Runner {
        override fun run(
            project: SimulProject,
            runs: List<Pair<File, Scenario>>,
            suiteReportDir: File?,
            start: (File, Scenario) -> Unit,
            end: (File, Scenario, ScenarioOutcome) -> Unit,
        ): List<ScenarioOutcome> {
            project.versionWarning()?.let(::println)
            TraceScripts.beforeARun(project, ::println)
            project.strayTracesNote()?.let { println("note: $it") }
            val noneHasATrace = runs.none { (md, scenario) -> project.traceFileFor(md, scenario).isFile }
            if (noneHasATrace) return runs.map { (md, scenario) ->
                outcomeWithout(project, md, scenario, "SKIPPED", "no trace").also {
                    start(md, scenario)
                    end(md, scenario, it)
                }
            }

            DeviceTools.missing()?.let { error(it) }
            val serials = Devices.forRun(project.config.app)
            val devices = serials.map { AdbOps(statesDir = project.statesDir, serial = it) }.filter { it.isTv() == (project.form == Form.TV) }
            if (devices.isEmpty()) return runs.map { (md, scenario) ->
                outcomeWithout(project, md, scenario, "SKIPPED", "not run — no ${project.form.device} is attached").also {
                    start(md, scenario)
                    end(md, scenario, it)
                }
            }
            devices.singleOrNull()?.let { onlyDevice -> failIfItCannotRun(onlyDevice, project.config.app) }
            if (devices.size > 1) println("devices: ${devices.size} — ${devices.mapNotNull { it.serial }.joinToString(", ")}")

            val reportDir = (suiteReportDir ?: project.reportDir).emptied().apply { mkdirs() }
            val mode = RunMode.REPLAY
            val llm = project.config.llm
            val began = System.currentTimeMillis()
            val results = runOverDevices(project, runs, devices, mode, llm, video = true, runsDir = reportDir,
                runOne = { session, md, scenario, m, log ->
                    start(md, scenario)
                    val result = session.run(md, scenario, m, llm, video = true, scenarioLog = log)
                    val anotherDeviceTakesIt = result.deviceGone
                    if (!anotherDeviceTakesIt) end(md, scenario, result.outcome)
                    result
                })
            val outcomes = results.map { it.outcome }
            writeRuns(project, reportDir, summaryOf(project, "replay", mode, began, outcomes, devices), mode)
            return outcomes
        }

        private fun failIfItCannotRun(onlyDevice: AdbOps, app: String?) {
            onlyDevice.unresponsive()?.let { error("no device to run on — $it") }
            app?.let { onlyDevice.notInstalled(it)?.let { why -> error(why) } }
        }

        private fun File.emptied(): File = also { deleteRecursively() }
    }
}
