package dev.nate.uiagent.cli

import dev.nate.uiagent.tempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TraceDirTest {

    private fun project(config: String = "traces:\n  dir: build/simul/traces\n"): SimulProject {
        val root = tempDir()
        File(root, ".simul/config.yaml").apply { parentFile.mkdirs() }.writeText("app: com.x\n$config")
        scenario(root, "app/src/simulTest/Home/a.md")
        scenario(root, "feature/auth/src/simulTest/Login/b.md")
        scenario(root, "app/src/simulTestTv/Home/a.md")
        return SimulProject(root)
    }

    private fun scenario(root: File, path: String) =
        File(root, path).apply { parentFile.mkdirs() }.writeText("---\nname: ${File(path).nameWithoutExtension}\nsetup:\n  launch: true\n---\n1. Tap the \"a\" button\n")

    private fun SimulProject.md(path: String) = File(appRoot, path)

    private val anyTrace = TraceFile("t", AGENT_VERSION, null, emptyList())

    @Test
    fun `with traces dir every module's traces are under that one directory, by module and tree`() {
        val p = project()
        val all = File(p.appRoot, "build/simul/traces")
        assertEquals(File(all, "app/simulTest/Home/a.trace.json"), p.traceFileFor(p.md("app/src/simulTest/Home/a.md")))
        assertEquals(File(all, "feature/auth/simulTest/Login/b.trace.json"), p.traceFileFor(p.md("feature/auth/src/simulTest/Login/b.md")))
        assertEquals(File(all, "app/simulTestTv/Home/a.trace.json"), p.onTv.traceFileFor(p.md("app/src/simulTestTv/Home/a.md")))
    }

    @Test
    fun `a trace there is its scenario's, found by its path under the directory, and one with no scenario is named`() {
        val p = project()
        val md = p.md("feature/auth/src/simulTest/Login/b.md")
        val kept = p.keepTrace(md, p.load(md), anyTrace)

        assertEquals(md.absoluteFile to null, p.scenarioOfTrace(kept))
        assertEquals(kept, p.traceAt("feature/auth/simulTest/Login/b.trace.json"))
        assertEquals(kept, p.traceAt("Login/b.trace.json"))
        assertNull(p.onTv.traceAt("feature/auth/simulTest/Login/b.trace.json"), "a phone's trace is not a TV's")
        assertEquals(emptyList(), p.strayTraces())

        val stray = File(p.appRoot, "build/simul/traces/app/simulTest/Home/gone.trace.json").apply { parentFile.mkdirs(); writeText("{}") }
        assertEquals(listOf(stray), p.strayTraces())
    }

    @Test
    fun `without it the traces are in each module, and a screen may be named traces where they are not`() {
        val inModules = project(config = "")
        assertEquals(File(inModules.appRoot, "app/src/simulTest/traces/Home/a.trace.json"), inModules.traceFileFor(inModules.md("app/src/simulTest/Home/a.md")))

        val p = project()
        scenario(p.appRoot, "app/src/simulTest/traces/c.md")
        assertEquals(true, SimulProject(p.appRoot).scenarios().any { it.name == "c.md" })
    }
}
