package dev.nate.uiagent.cli

import dev.nate.uiagent.tempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StatusTest {

    private fun project(): SimulProject {
        val root = tempDir()
        File(root, "app/src/simulTest/guest").mkdirs()
        File(root, ".simul/config.yaml").apply { parentFile.mkdirs() }.writeText("app: com.x\n")
        return SimulProject(root)
    }

    private fun scenario(p: SimulProject, rel: String, name: String, setup: String = "  launch: true"): File {
        val md = File(p.scenariosDir, rel)
        md.parentFile.mkdirs()
        md.writeText("---\nname: $name\ntags: [t1]\nsetup:\n$setup\n---\n1. Tap the \"a\" button\n2. Verify \"b\" is shown\n")
        return md
    }

    private val stepsAsWritten = listOf("Tap the \"a\" button", "Verify \"b\" is shown")

    private fun trace(p: SimulProject, md: File, steps: List<String> = stepsAsWritten) {
        p.keepTrace(md, p.load(md), TraceFile("t", AGENT_VERSION, null, steps.map { TraceStep(it, emptyList(), emptyList()) }))
    }

    private fun report(p: SimulProject, name: String, stamp: String, status: String, mode: String = "replay") {
        val dir = File(p.runsDir, "$name-$stamp")
        dir.mkdirs()
        File(dir, "result.json").writeText("""{"scenario":"$name","status":"$status","mode":"$mode","duration_ms":1234,"steps":[]}""")
    }

    @Test
    fun `joins scenario, trace freshness, precondition and latest run`() {
        val p = project()
        val guest = scenario(p, "guest/a.md", "guest-a")
        scenario(p, "member/b.md", "member-b", setup = "  appState: member-basic\n  launch: true")
        trace(p, guest)
        report(p, "guest-a", "20260101-010101", "FAILED")
        report(p, "guest-a", "20260102-010101", "PASSED")
        File(p.statesDir, "member-basic.tar").apply { parentFile.mkdirs(); writeText("x") }

        val r = collectStatus(p)
        val a = r.scenarios.first { it.name == "guest-a" }
        assertEquals(TraceState.OK, a.trace)
        assertEquals(2, a.steps)
        assertNull(a.precondition)
        assertEquals(true, a.lastRun?.passed, "newest report must win")

        val b = r.scenarios.first { it.name == "member-b" }
        assertEquals(TraceState.NONE, b.trace)
        assertEquals("member-basic", b.precondition)
        assertNull(b.lastRun)

        assertEquals(listOf("member-basic"), r.states.map { it.name })
    }

    @Test
    fun `a trace is stale by what its steps say, whenever either file was written`() {
        val p = project()
        val md = scenario(p, "guest/a.md", "guest-a")
        trace(p, md)
        p.traceFileFor(md).setLastModified(md.lastModified() - 100_000)
        assertEquals(TraceState.OK, p.traceState(md, p.load(md)))

        md.writeText(md.readText().replace("Verify \"b\" is shown", "Verify \"c\" is shown"))
        p.traceFileFor(md).setLastModified(md.lastModified() + 100_000)
        assertEquals(TraceState.STALE, p.traceState(md, p.load(md)))
    }

    @Test
    fun `stale trace and prefix-named scenarios do not cross-match reports`() {
        val p = project()
        val coupon = scenario(p, "guest/a.md", "coupon")
        scenario(p, "guest/b.md", "coupon-extra")
        trace(p, coupon, steps = listOf("Tap the \"a\" button", "Verify \"c\" is shown"))
        report(p, "coupon-extra", "20260101-010101", "PASSED")

        val r = collectStatus(p)
        assertEquals(TraceState.STALE, r.scenarios.first { it.name == "coupon" }.trace)
        assertNull(r.scenarios.first { it.name == "coupon" }.lastRun, "coupon must not match coupon-extra reports")
        assertEquals(true, r.scenarios.first { it.name == "coupon-extra" }.lastRun?.passed)
    }

    @Test
    fun `a trace whose scenario moved without it is named, and the scenario shows none`() {
        val p = project()
        val md = scenario(p, "guest/a.md", "guest-a")
        trace(p, md)
        assertEquals(emptyList(), collectStatus(p).strayTraces)

        md.renameTo(File(p.scenariosDir, "guest/renamed.md"))
        val r = collectStatus(p)
        assertEquals(TraceState.NONE, r.scenarios.single().trace)
        assertEquals(listOf("app/src/simulTest/traces/guest/a.trace.json"), r.strayTraces)
        val text = renderStatus(r, color = false)
        assertEquals(true, "traces with no scenario at their path" in text && "  app/src/simulTest/traces/guest/a.trace.json" in text, text)
    }
}
