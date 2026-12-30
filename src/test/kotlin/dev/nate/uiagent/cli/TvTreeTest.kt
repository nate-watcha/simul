package dev.nate.uiagent.cli

import dev.nate.uiagent.captureStdout
import dev.nate.uiagent.junit.SimulTestEngine
import dev.nate.uiagent.tempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.platform.testkit.engine.EngineTestKit

class TvTreeTest {

    private fun File.write(path: String, text: String): File = File(this, path).apply { parentFile.mkdirs(); writeText(text) }

    private fun scenario(name: String, step: String) = "---\nname: $name\nsetup:\n  launch: true\n---\n1. $step\n"

    private fun projectWithBothTrees(config: String = "app: com.example.app\n"): File {
        val root = tempDir()
        root.write(".simul/config.yaml", config)
        root.write("app/src/simulTest/Settings/terms.md", scenario("terms on a phone", "Tap Terms"))
        root.write("app/src/simulTestTv/Settings/terms.md", scenario("terms on a TV", "Select Terms"))
        root.write("feature-tv/episode/src/simulTestTv/Episodes/season.md", scenario("pick a season", "Select Season 2"))
        return root
    }

    private fun trees(root: File): Pair<SimulProject, SimulProject> = checkNotNull(SimulProject.find(root)).let { it to it.onTv }

    private fun dryRun(root: File, vararg args: String): String =
        captureStdout { assertEquals(0, cliMain(arrayOf("run", *args, "--dry-run"), root)) }

    @Test
    fun `scenarios under simulTestTv are a tree of their own, with screens named as the phone's are`() {
        val (touch, tv) = trees(projectWithBothTrees())

        assertEquals(listOf("Settings/terms.md"), touch.scenarios().map(touch::relOf))
        assertEquals(listOf("Episodes/season.md", "Settings/terms.md"), tv.scenarios().map(tv::relOf))
        assertEquals("terms on a TV", tv.load(tv.fileAt("Settings/terms.md")).name)
        assertEquals("terms on a phone", touch.load(touch.fileAt("Settings/terms.md")).name)
    }

    @Test
    fun `a TV scenario keeps its trace beside its own tree`() {
        val root = projectWithBothTrees()
        val (touch, tv) = trees(root)
        val md = tv.fileAt("Settings/terms.md")

        assertEquals(File(root, "app/src/simulTestTv/traces/Settings/terms.trace.json").canonicalFile, tv.traceFileFor(md).canonicalFile)
        assertFalse(touch.owns(md))
    }

    @Test
    fun `a TV scenario is shown under TV, so its path never meets the phone's`() {
        val listed = captureStdout { assertEquals(0, cliMain(arrayOf("list"), projectWithBothTrees())) }

        assertContains(listed, "Settings/terms.md  steps=1")
        assertContains(listed, "TV/Settings/terms.md  steps=1")
        assertContains(listed, "TV/Episodes/season.md  steps=1")
    }

    @Test
    fun `run takes a path in both trees, the TV one alone by its shown path, and a file by where it lies`() {
        val root = projectWithBothTrees()

        val inBoth = dryRun(root, "Settings/terms.md")
        assertContains(inBoth, "terms on a phone (Settings/terms.md)")
        assertContains(inBoth, "terms on a TV (TV/Settings/terms.md)")

        val tvOnly = dryRun(root, "TV/Settings/terms.md")
        assertContains(tvOnly, "terms on a TV")
        assertFalse("terms on a phone" in tvOnly)

        val byFile = dryRun(root, "feature-tv/episode/src/simulTestTv/Episodes/season.md")
        assertContains(byFile, "pick a season (TV/Episodes/season.md)")

        val everything = dryRun(root, "--all")
        listOf("terms on a phone", "terms on a TV", "pick a season").forEach { assertContains(everything, it) }
    }

    @Test
    fun `the display and device settings of the config are the phone's, and a TV takes only what the tv block says`() {
        val root = projectWithBothTrees(
            """
            app: com.example.app
            context: |
              A video app.
            display:
              size: 720x1280
              density: 320
            device:
              locale: en-US
            tv:
              context: |
                Used with a remote.
            """.trimIndent() + "\n"
        )
        val (touch, tv) = trees(root)

        assertNotNull(touch.config.display)
        assertEquals("en-US", touch.config.device.locale)
        assertEquals("A video app.", touch.config.context)

        assertNull(tv.config.display)
        assertNull(tv.config.device.locale)
        assertEquals("A video app.\n\nUsed with a remote.", tv.config.context)
    }

    @Test
    fun `a suite pointed at a module's simulTestTv runs its scenarios as the TV tree`() {
        val root = projectWithBothTrees()
        val ranOn = mutableListOf<Pair<Form, String>>()
        val runner = SimulTestEngine.Runner { tree, runs, _, start, end ->
            runs.map { (md, scenario) ->
                ranOn += tree.form to tree.relOf(md)
                start(md, scenario)
                outcomeWithout(tree, md, scenario, "PASSED", "").also { end(md, scenario, it) }
            }
        }
        val pointedAt = mapOf(SimulTestEngine.AGP_SOURCE_FOLDERS_KEY to File(root, "app/src/simulTestTv").path)

        EngineTestKit.engine(SimulTestEngine({ pointedAt }, runner)).execute()

        assertEquals(listOf(Form.TV to "Settings/terms.md"), ranOn)
    }

    @Test
    fun `the phone and the TV have a report each under the build's reports, and the runs of single scenarios beside them`() {
        val root = projectWithBothTrees()
        val (touch, tv) = trees(root)

        assertEquals(File(root, "build/reports/simul/mobile").canonicalFile, touch.reportDir.canonicalFile)
        assertEquals(File(root, "build/reports/simul/tv").canonicalFile, tv.reportDir.canonicalFile)
        assertEquals(File(root, "build/reports/simul/runs/mobile").canonicalFile, touch.runsDir.canonicalFile)
        assertEquals(File(root, "build/reports/simul/runs/tv").canonicalFile, tv.runsDir.canonicalFile)
    }

    @Test
    fun `a report holds one tree, so what is written in it names a scenario as its tree does`() {
        val (_, tv) = trees(projectWithBothTrees())
        val md = tv.fileAt("Settings/terms.md")
        val scenario = tv.load(md)
        val saidAmongBothTrees = outcomeWithout(tv, md, scenario, "PASSED", "")
        assertEquals("TV/Settings/terms.md", saidAmongBothTrees.path)

        assertEquals(File(tv.reportDir, "Settings/terms"), ReportDirs.inRuns(tv.reportDir, tv, md, scenario))
        val summary = RunSummary("record", "llm", "2026-12-14T02:00:00+09:00", 1000, "0.5.0", null, null, listOf(saidAmongBothTrees))
        writeRuns(tv, tv.reportDir, summary, RunMode.LLM)

        assertEquals(listOf("Settings/terms.md"), RunSummaryJson.read(File(tv.reportDir, "run.json")).scenarios.map { it.path })
    }

    @Test
    fun `report takes each tree's part of what it was asked for`() {
        val root = projectWithBothTrees()
        val (touch, tv) = trees(root)
        val project = checkNotNull(SimulProject.find(root))
        fun asked(vararg paths: String) = pathsOfEachTree(project, root, paths.toList()).mapKeys { (tree, _) -> tree.form }

        assertEquals(mapOf(Form.TOUCH to emptyList(), Form.TV to emptyList<String>()), asked())
        assertEquals(mapOf(Form.TOUCH to listOf("Settings/terms.md"), Form.TV to listOf("Settings/terms.md")), asked("Settings/terms.md"))
        assertEquals(mapOf(Form.TV to listOf("TV/Settings/terms.md", "TV/Episodes/season.md")), asked("TV/Settings/terms.md", "TV/Episodes/season.md"))
        assertEquals(mapOf(Form.TOUCH to listOf(touch.fileAt("Settings/terms.md").path)), asked(touch.fileAt("Settings/terms.md").path))
        assertEquals(listOf(Form.TOUCH, Form.TV), listOf(touch.form, tv.form))
    }

    @Test
    fun `a suite of both trees writes a report for each`() {
        val root = projectWithBothTrees()
        val reportOf = mutableMapOf<Form, File?>()
        val runner = SimulTestEngine.Runner { tree, runs, suiteReportDir, start, end ->
            reportOf[tree.form] = suiteReportDir
            runs.map { (md, scenario) ->
                start(md, scenario)
                outcomeWithout(tree, md, scenario, "PASSED", "").also { end(md, scenario, it) }
            }
        }
        val task = "testDebugSimulTestDefaultTestSuite"
        val pointedAt = mapOf(
            SimulTestEngine.AGP_SOURCE_FOLDERS_KEY to listOf("app/src/simulTest", "app/src/simulTestTv").joinToString(File.pathSeparator) { File(root, it).path },
            SimulTestEngine.AGP_RESULTS_DIR_KEY to File(root, "app/build/intermediates/debug/$task/results").path,
        )

        EngineTestKit.engine(SimulTestEngine({ pointedAt }, runner)).execute()

        val reports = File(root, "app/build/reports/simul/$task").absoluteFile
        assertEquals(mapOf(Form.TOUCH to File(reports, "mobile"), Form.TV to File(reports, "tv")), reportOf.toMap())
    }

    @Test
    fun `a project with no TV scenarios has an empty TV tree and runs as before`() {
        val root = tempDir()
        root.write(".simul/config.yaml", "app: com.example.app\n")
        root.write("app/src/simulTest/Settings/terms.md", scenario("terms on a phone", "Tap Terms"))

        assertEquals(emptyList(), checkNotNull(SimulProject.find(root)).onTv.scenarios())
        assertContains(dryRun(root, "--all"), "terms on a phone")
    }
}
