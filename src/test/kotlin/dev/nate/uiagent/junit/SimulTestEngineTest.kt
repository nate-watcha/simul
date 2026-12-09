package dev.nate.uiagent.junit

import dev.nate.uiagent.cli.FailedStep
import dev.nate.uiagent.cli.Scenario
import dev.nate.uiagent.cli.ScenarioOutcome
import dev.nate.uiagent.cli.SimulProject
import dev.nate.uiagent.cli.outcomeWithout
import dev.nate.uiagent.tempDir
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.engine.discovery.DiscoverySelectors.selectDirectory
import org.junit.platform.engine.discovery.DiscoverySelectors.selectFile
import org.junit.platform.testkit.engine.EngineExecutionResults
import org.junit.platform.testkit.engine.EngineTestKit
import org.junit.platform.testkit.engine.Event
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * simul as a JUnit Platform engine: pointed at a directory — by the Android Gradle plugin for a module's test suite,
 * or by a launcher — every scenario under it is a test, and what the runner says of it is what JUnit is told.
 */
class SimulTestEngineTest {

    private val my = "feature/my/src/simulTest"

    /** A project with one screen in a module and one under `app/src/simulTest/`. */
    private fun app(): File {
        val root = tempDir()
        fun file(path: String, text: String) = File(root, path).apply { parentFile.mkdirs(); writeText(text.trimIndent() + "\n") }
        file(".simul/config.yaml", "app: com.example.app\nllm:\n  url: http://localhost:8080\n")
        file("app/src/simulTest/Settings/dark mode.md", """
            ---
            setup:
              launch: true
            ---
            1. Tap "Dark"
        """)
        file("$my/Profile/_entry.md", """
            ---
            setup:
              deeplink: app://my
            ---
            1. Tap "Profile"
        """)
        file("$my/Profile/Header/followers.md", "1. Tap \"Followers\"")
        file("$my/Profile/Header/share.md", "1. Tap \"Share\"")
        file("$my/Profile/Home/week.md", "1. Tap \"This week\"")
        return root
    }

    /** Stands in for the devices: every scenario ends as [say] has it, in the order it was given. */
    private class Stub(val say: (SimulProject, File, Scenario) -> ScenarioOutcome) : SimulTestEngine.Runner {
        val ran = mutableListOf<String>()
        var reports: File? = null
        override fun run(project: SimulProject, runs: List<Pair<File, Scenario>>, reports: File?, start: (File, Scenario) -> Unit, end: (File, Scenario, ScenarioOutcome) -> Unit): List<ScenarioOutcome> =
            runs.map { (md, sc) ->
                this.reports = reports
                ran += project.relOf(md)
                start(md, sc)
                say(project, md, sc).also { end(md, sc, it) }
            }
    }

    private fun passing() = Stub { p, md, sc -> outcomeWithout(p, md, sc, "PASSED", "") }

    private fun EngineExecutionResults.byName(): Map<String, TestExecutionResult.Status> =
        testEvents().finished().map { e: Event -> e.testDescriptor.displayName to e.getRequiredPayload(TestExecutionResult::class.java).status }.toList().toMap()

    private fun EngineExecutionResults.why(name: String): String =
        testEvents().finished().filter { it.testDescriptor.displayName == name }.toList().single()
            .getRequiredPayload(TestExecutionResult::class.java).throwable.get().message!!

    @Test
    fun `under the Android Gradle plugin the tests are the scenarios of the module's suite directory, its way in first`() {
        val root = app()
        val stub = passing()
        val results = EngineTestKit.engine(SimulTestEngine({ mapOf(SimulTestEngine.AGP_SOURCES to File(root, my).path) }, stub)).execute()

        assertEquals(listOf("Profile/_entry.md", "Profile/Header/followers.md", "Profile/Header/share.md", "Profile/Home/week.md"), stub.ran)
        assertEquals(stub.ran, results.testEvents().started().map { it.testDescriptor.displayName }.toList(), "a test is called as the scenario is everywhere else")
        results.testEvents().assertStatistics { it.started(4).succeeded(4).failed(0).aborted(0) }
        assertEquals(1, results.containerEvents().succeeded().count())
    }

    @Test
    fun `what came of a scenario is what JUnit is told - the step it stopped at, a scenario not run as aborted, a crash as a failure`() {
        val root = app()
        val stub = Stub { p, md, sc ->
            when (md.name) {
                "followers.md" -> outcomeWithout(p, md, sc, "FAILED", "").copy(reportDir = ".simul/reports/x/Profile/Header/followers",
                    failedStep = FailedStep(1, "Tap \"Followers\"", "replay: \"Followers\" is not on the screen", null))
                "share.md" -> outcomeWithout(p, md, sc, "SKIPPED", "no trace")
                "week.md" -> outcomeWithout(p, md, sc, "CRASH", "not run — device: not responding")
                else -> outcomeWithout(p, md, sc, "PASSED", "")
            }
        }
        val results = EngineTestKit.engine(SimulTestEngine({ mapOf(SimulTestEngine.AGP_SOURCES to File(root, my).path) }, stub)).execute()

        assertEquals(mapOf(
            "Profile/_entry.md" to TestExecutionResult.Status.SUCCESSFUL,
            "Profile/Header/followers.md" to TestExecutionResult.Status.FAILED,
            "Profile/Header/share.md" to TestExecutionResult.Status.ABORTED,
            "Profile/Home/week.md" to TestExecutionResult.Status.FAILED,
        ), results.byName())
        val failed = results.why("Profile/Header/followers.md")
        assertTrue("step 1 `Tap \"Followers\"` — replay: \"Followers\" is not on the screen" in failed, failed)
        assertTrue("report: ${File(SimulProject.find(root)!!.appRoot, ".simul/reports/x/Profile/Header/followers").path}" in failed, failed)
        assertEquals("no trace", results.why("Profile/Header/share.md"))
        assertEquals("not run — device: not responding", results.why("Profile/Home/week.md"))
    }

    @Test
    fun `a launcher points it at a directory, a file, or by the configuration parameter`() {
        val root = app()
        fun ran(configure: (EngineTestKit.Builder) -> EngineTestKit.Builder): List<String> {
            val stub = passing()
            configure(EngineTestKit.engine(SimulTestEngine({ emptyMap() }, stub))).execute()
            return stub.ran
        }
        val all = listOf("Profile/_entry.md", "Profile/Header/followers.md", "Profile/Header/share.md", "Profile/Home/week.md", "Settings/dark mode.md")

        assertEquals(all, ran { it.selectors(selectDirectory(root)) }, "the app's root: every tree")
        assertEquals(listOf("Settings/dark mode.md"), ran { it.selectors(selectDirectory(File(root, "app/src/simulTest"))) })
        assertEquals(listOf("Profile/Header/followers.md", "Profile/Header/share.md"), ran { it.selectors(selectDirectory(File(root, "$my/Profile/Header"))) }, "a part of a screen")
        assertEquals(listOf("Profile/Home/week.md"), ran { it.selectors(selectFile(File(root, "$my/Profile/Home/week.md"))) })
        assertEquals(listOf("Settings/dark mode.md"), ran { it.configurationParameter(SimulTestEngine.SCENARIOS, File(root, "app/src/simulTest").path) })
    }

    @Test
    fun `pointed at nothing it has no tests - it is on the class path of runs that are not its own`() {
        val stub = passing()
        val results = EngineTestKit.engine(SimulTestEngine({ emptyMap() }, stub)).selectors(selectClass(SimulTestEngineTest::class.java)).execute()

        results.testEvents().assertStatistics { it.started(0) }
        assertEquals(emptyList(), stub.ran)
    }

    @Test
    fun `a scenario file that cannot be read is a test that fails with why, and the others run`() {
        val root = app()
        File(root, "$my/Profile/Header/broken.md").writeText("---\nsetup:\n  entry: Nowhere\n---\n1. Tap \"x\"\n")
        val stub = passing()
        val results = EngineTestKit.engine(SimulTestEngine({ mapOf(SimulTestEngine.AGP_SOURCES to File(root, my).path) }, stub)).execute()

        assertEquals(TestExecutionResult.Status.FAILED, results.byName()["Profile/Header/broken.md"])
        assertTrue("Nowhere" in results.why("Profile/Header/broken.md"), results.why("Profile/Header/broken.md"))
        results.testEvents().assertStatistics { it.started(5).succeeded(4).failed(1) }
    }

    @Test
    fun `a test suite's report is an output of its build - beside what Gradle reports of the task`() {
        val root = app()
        val task = "testDebugSimulTestDefaultTestSuite"
        val given = mapOf(
            SimulTestEngine.AGP_SOURCES to File(root, my).path,
            SimulTestEngine.AGP_RESULTS to File(root, "feature/my/build/intermediates/debug/$task/results").path,
        )
        val stub = Stub { p, md, sc ->
            outcomeWithout(p, md, sc, "FAILED", "").copy(reportDir = "feature/my/build/reports/simul/$task/Profile/${md.nameWithoutExtension}")
        }
        val results = EngineTestKit.engine(SimulTestEngine({ given }, stub)).execute()

        assertEquals(File(root, "feature/my/build/reports/simul/$task").absoluteFile, stub.reports)
        val failed = results.why("Profile/Header/followers.md")
        assertTrue("report: ${File(SimulProject.find(root)!!.appRoot, "feature/my/build/reports/simul/$task/Profile/followers").path}" in failed, failed)
    }

    @Test
    fun `a run that is not a suite's keeps its report under the project - and a report outside the app is said as it is`() {
        val root = app()
        val stub = Stub { p, md, sc -> outcomeWithout(p, md, sc, "FAILED", "").copy(reportDir = "/elsewhere/build/reports/simul/t/Profile") }
        val results = EngineTestKit.engine(SimulTestEngine({ mapOf(SimulTestEngine.AGP_SOURCES to File(root, my).path) }, stub)).execute()

        assertEquals(null, stub.reports)
        assertTrue(results.why("Profile/Header/followers.md").endsWith("report: /elsewhere/build/reports/simul/t/Profile"))
        // a results directory that is not under a build's `intermediates/` names no build
        assertEquals(null, SimulTestEngine.suiteReportDir(mapOf(SimulTestEngine.AGP_RESULTS to "/somewhere/results")))
        assertEquals(null, SimulTestEngine.suiteReportDir(mapOf(SimulTestEngine.AGP_RESULTS to "")))
    }

    @Test
    fun `what stops the whole run is said once, of the engine`() {
        val root = app()
        val runner = SimulTestEngine.Runner { _, _, _, _, _ -> error("`adb` could not be started") }
        val results = EngineTestKit.engine(SimulTestEngine({ mapOf(SimulTestEngine.AGP_SOURCES to File(root, my).path) }, runner)).execute()

        results.testEvents().assertStatistics { it.started(0) }
        val failed = results.containerEvents().failed().list().single().getRequiredPayload(TestExecutionResult::class.java)
        assertEquals("`adb` could not be started", failed.throwable.get().message)
    }

    @Test
    fun `scenarios with no trace need no device - each says so`() {
        val root = app()
        val results = EngineTestKit.engine(SimulTestEngine({ mapOf(SimulTestEngine.AGP_SOURCES to File(root, my).path) }, SimulTestEngine.OnDevices)).execute()

        results.testEvents().assertStatistics { it.started(4).aborted(4) }
        assertEquals("no trace", results.why("Profile/Header/share.md"))
    }
}
