package dev.nate.uiagent.cli

import dev.nate.uiagent.tempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TraceScriptsTest {

    private fun project(traces: String): SimulProject {
        val root = tempDir()
        File(root, "app/src/simulTest/Home").mkdirs()
        File(root, ".simul/config.yaml").apply { parentFile.mkdirs() }.writeText("app: com.x\n$traces")
        return SimulProject(root)
    }

    private fun trace(p: SimulProject, name: String): File =
        File(p.tracesDir, "Home/$name.trace.json").apply { parentFile.mkdirs(); writeText("{}") }

    @Test
    fun `a project that names no commands has nothing run`() {
        val p = project("")
        val said = mutableListOf<String>()
        TraceScripts.beforeARun(p, said::add)
        TraceScripts.recorded(p, trace(p, "a"))
        TraceScripts.afterRecording(p, said::add)
        assertEquals(emptyList(), said)
    }

    @Test
    fun `before is run once in the app's root, and what it prints is said`() {
        val p = project("traces:\n  before: pwd >> ran.txt && echo took 3\n")
        val said = mutableListOf<String>()
        TraceScripts.beforeARun(p, said::add)
        TraceScripts.beforeARun(p, said::add)
        assertEquals(listOf(p.appRoot.canonicalPath), File(p.appRoot, "ran.txt").readLines().map { File(it).canonicalPath })
        assertEquals(listOf("traces: took 3"), said)
    }

    @Test
    fun `after is given the traces just recorded, as paths from the app's root, and only once`() {
        val p = project("traces:\n  after: sh -c 'printf \"%s\\n\" \"\$@\" >> given.txt' after\n")
        TraceScripts.recorded(p, trace(p, "a"))
        TraceScripts.recorded(p, trace(p, "b c"))
        TraceScripts.recorded(p, trace(p, "a"))
        TraceScripts.afterRecording(p) {}
        TraceScripts.afterRecording(p) {}
        assertEquals(listOf("app/src/simulTest/traces/Home/a.trace.json", "app/src/simulTest/traces/Home/b c.trace.json"), File(p.appRoot, "given.txt").readLines())
    }

    @Test
    fun `after is not run when nothing was recorded`() {
        val p = project("traces:\n  after: touch ran.txt\n")
        TraceScripts.afterRecording(p) {}
        assertFalse(File(p.appRoot, "ran.txt").exists())
    }

    @Test
    fun `a command that fails is said with its last words, and nothing is thrown`() {
        val p = project("traces:\n  before: echo cannot reach origin >&2; exit 3\n")
        val said = mutableListOf<String>()
        TraceScripts.beforeARun(p, said::add)
        assertTrue(said.single().startsWith("warning: traces.before") && "cannot reach origin" in said.single(), said.toString())
    }
}
