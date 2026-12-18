package dev.nate.uiagent.cli

import dev.nate.uiagent.tempDir
import dev.nate.uiagent.agent.LlmStats
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunSummaryTest {

    private fun project(): SimulProject {
        val root = tempDir()
        File(root, "app/src/simulTest/nav").mkdirs()
        File(root, ".simul/config.yaml").apply { parentFile.mkdirs() }.writeText("app: com.x\n")
        return SimulProject(root)
    }

    private fun scenarioFile(p: SimulProject, rel: String, text: String): File = File(p.scenariosDir, rel).apply { writeText(text) }

    private fun step(i: Int, status: StepStatus, mode: String?, reason: String? = null, shots: List<String> = emptyList(), screen: List<String> = emptyList()) =
        StepReport(i, "step $i \"x\"", status, mode, emptyList(), emptyList(), reason, 1000, shots, screenWhenFailed = screen)

    @Test
    fun `outcome maps a failed run to its first failed step and screenshot under the report dir`() {
        val p = project()
        val md = scenarioFile(p, "nav/basic.md", "---\nname: nav-basic\ntags: [smoke]\n---\n1. a\n2. b\n3. c\n")
        val scenario = ScenarioMd.parse(md)
        val reportDir = File(p.runsDir, "nav-basic-20260919-020000")
        val result = ScenarioRunResult(
            "nav-basic", StepStatus.FAILED,
            listOf(
                step(1, StepStatus.PASSED, "replay"),
                step(2, StepStatus.FAILED, "replay", "replay broken: evidence not on screen: \"b\"", listOf("screenshots/step2-1-tap-before.png", "screenshots/step2-1-tap-after.png"), screen = listOf("로그인", "닫기")),
                step(3, StepStatus.SKIPPED, null),
            ),
            updatedTrace = null, durationMs = 9000, reportDir = reportDir,
        )

        val o = outcomeOf(p, md, scenario, result)
        assertEquals("nav/basic.md", o.path)
        assertEquals("FAILED", o.status)
        assertEquals("replay", o.mode)
        assertEquals("build/reports/simul/runs/mobile/nav-basic-20260919-020000", o.reportDir)
        assertEquals(Triple(1, 1, 1), Triple(o.passedSteps, o.failedSteps, o.skippedSteps))
        val f = assertNotNull(o.failedStep)
        assertEquals(2, f.index)
        assertEquals("build/reports/simul/runs/mobile/nav-basic-20260919-020000/screenshots/step2-1-tap-after.png", f.screenshot)
        assertEquals(listOf("로그인", "닫기"), f.screen)
        assertTrue(!o.traceUpdated)
        assertEquals(null, o.video, "no recording → no video field")
    }

    @Test
    fun `whether the screen came back after a kill goes with what came of its way in`() {
        val p = project()
        val md = scenarioFile(p, "nav/_entry.md", "---\nname: nav\n---\n1. a\n")
        fun wayIn(restore: RestoreReport?) = outcomeOf(p, md, ScenarioMd.parse(md),
            ScenarioRunResult("nav", StepStatus.PASSED, listOf(step(1, StepStatus.PASSED, "replay")), updatedTrace = null, durationMs = 100, restore = restore))

        val didNot = wayIn(RestoreReport(StepStatus.FAILED, "the screen did not come back: list not on screen", 2000, 9000))
        assertEquals("PASSED", didNot.status)
        assertEquals(RestoreOutcome("FAILED", "the screen did not come back: list not on screen"), didNot.restore)
        assertTrue(didNot.screenDidNotComeBack)
        assertTrue(!wayIn(RestoreReport(StepStatus.PASSED, null, 2000, 4000)).screenDidNotComeBack)
        assertEquals("NOT_TRIED", wayIn(RestoreReport(StepStatus.UNVERIFIABLE, "the app could not be killed", 2000, 100)).restore?.status)
        assertEquals(null, wayIn(null).restore)
    }

    @Test
    fun `setup failure surfaces as the failed step even though every step is SKIPPED`() {
        val p = project()
        val md = scenarioFile(p, "nav/basic.md", "---\nname: nav-basic\n---\n1. a\n")
        val result = ScenarioRunResult(
            "nav-basic", StepStatus.FAILED,
            listOf(step(1, StepStatus.SKIPPED, null, "setup failed: deeplink not handled by app")),
            updatedTrace = null, durationMs = 100,
        )
        val o = outcomeOf(p, md, ScenarioMd.parse(md), result)
        assertEquals("setup failed: deeplink not handled by app", o.failedStep?.reason)
        assertEquals("❌ setup", cell(o))
    }

    @Test
    fun `llm record reports mode llm and the trace update`() {
        val p = project()
        val md = scenarioFile(p, "nav/basic.md", "---\nname: nav-basic\n---\n1. a\n2. b\n")
        val trace = TraceFile("nav-basic", AGENT_VERSION, "5.4.0", emptyList())
        val result = ScenarioRunResult(
            "nav-basic", StepStatus.PASSED,
            listOf(step(1, StepStatus.PASSED, "llm"), step(2, StepStatus.PASSED, "llm")),
            updatedTrace = trace, durationMs = 100,
        )
        val o = outcomeOf(p, md, ScenarioMd.parse(md), result)
        assertEquals("llm", o.mode)
        assertTrue(o.traceUpdated)
        assertNull(o.failedStep)
    }

    @Test
    fun `summary json round-trips and omits absent fields`() {
        val p = project()
        val md = scenarioFile(p, "nav/basic.md", "---\nname: nav-basic\n---\n\n탭 바로 화면을 오간다.\n\n1. a\n")
        val bare = scenarioFile(p, "nav/bare.md", "---\nname: nav-bare\n---\n1. a\n")
        val skipped = outcomeWithout(p, md, ScenarioMd.parse(md), "SKIPPED", "no trace")
        val crashed = outcomeWithout(p, bare, ScenarioMd.parse(bare), "CRASH", "OutOfMemoryError: boom", crashLog = File(p.runsDir, "nav-basic-crash-1.log"))
        val s = RunSummary("record", "llm", "2026-09-19T02:00:00+09:00", 5000, AGENT_VERSION, null, "emu", listOf(skipped, crashed), androidCli = "1.0.16261425")

        val file = File(p.runsDir, "nightly/record.json")
        RunSummaryJson.write(s, file)
        val text = file.readText()
        assertTrue("\"failedStep\"" !in text, "absent failedStep must be omitted\n$text")
        assertTrue("\"appVersionName\": null" in text)
        assertEquals(1, Regex("\"description\"").findAll(text).count(), "description travels, and is omitted when the scenario has none\n$text")

        val back = RunSummaryJson.read(file)
        assertEquals(s, back)
        assertEquals("탭 바로 화면을 오간다.", back.scenarios[0].description)
        assertEquals("build/reports/simul/runs/mobile/nav-basic-crash-1.log", back.scenarios[1].reportDir)
    }

    @Test
    fun `llm stats of a recording round-trip through the summary and are absent for replay`() {
        val p = project()
        val md = scenarioFile(p, "nav/basic.md", "---\nname: nav-basic\n---\n1. a\n2. b\n")
        val cost = LlmStats(5, 30_000, 120_000, 900, 14_000)
        val recorded = ScenarioRunResult("nav-basic", StepStatus.PASSED,
            listOf(step(1, StepStatus.PASSED, "llm").copy(llm = cost), step(2, StepStatus.PASSED, "llm")),
            updatedTrace = null, durationMs = 50_000)
        val replayed = ScenarioRunResult("nav-basic", StepStatus.PASSED,
            listOf(step(1, StepStatus.PASSED, "replay"), step(2, StepStatus.PASSED, "replay")),
            updatedTrace = null, durationMs = 9_000)
        val s = RunSummary("record", "llm", "2026-09-19T02:00:00+09:00", 5000, AGENT_VERSION, null, "emu",
            listOf(outcomeOf(p, md, ScenarioMd.parse(md), recorded), outcomeOf(p, md, ScenarioMd.parse(md), replayed)))
        assertEquals(cost, s.scenarios[0].llm)
        assertNull(s.scenarios[1].llm)

        val file = File(p.runsDir, "nightly/record.json")
        RunSummaryJson.write(s, file)
        val text = file.readText()
        assertEquals(1, Regex("\"llm\": \\{").findAll(text).count(), text)
        assertEquals(s, RunSummaryJson.read(file))
    }
}
