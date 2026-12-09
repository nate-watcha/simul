package dev.nate.uiagent.cli

import dev.nate.uiagent.captureStdout
import dev.nate.uiagent.tempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A screen's scenarios beside the code of the screen: under `src/simulTest/` of a Gradle module
 * ([SimulProject.roots]). The trees are read as one — a screen is named by its path from the tree it is in.
 */
class ModuleTreesTest {

    private val my = "feature/my/src/simulTest"

    /** stone: the profile is the `my` module's, the title's page is the app module's and hands a rating over to the profile. */
    private fun app(): File {
        val root = tempDir()
        fun file(path: String, text: String) = File(root, path).apply { parentFile.mkdirs(); writeText(text.trimIndent() + "\n") }
        file(".simul/config.yaml", "app: com.example.app\nllm:\n  url: http://localhost:8080\n")
        file("app/src/simulTest/작품상세/rating.md", """
            ---
            name: 평가하고 지우기
            setup:
              appState: member
              deeplink: app://contents/1
            ---
            상단의 별점 바.

            ## 평가
            별을 누르면 저장된다.
            1. "4점"을 누른다

            shows:
              프로필/활동/평가/새 평가: 치이카와

            ## 삭제
            1. "4점"을 누른다
        """)
        file("$my/프로필/활동/_entry.md", """
            ---
            setup:
              appState: member
              deeplink: app://my
            ---
            1. "활동" 탭을 누른다
        """)
        file("$my/프로필/활동/평가/새 평가.md", """
            영역 맨 앞에 나온다.

            1. 아래로 스크롤해 "${'$'}작품"을 찾는다
            2. "${'$'}작품"이 보이는지 확인한다
        """)
        file("$my/프로필/활동/평가/헤더.md", """
            누르면 평가함으로 간다.
            1. "평가 전체 보기"를 누른다
        """)
        // not a module's tree: what a build left, a hidden directory, and anything past a `src`
        file("feature/my/build/src/simulTest/빌드/x.md", "1. x")
        file(".idea/src/simulTest/숨김/x.md", "1. x")
        file("feature/my/src/main/src/simulTest/소스/x.md", "1. x")
        return root
    }

    @Test
    fun `the modules' trees are found by themselves and read as one, a screen named by its path in its tree`() {
        val root = app()
        val p = SimulProject.find(root)!!

        assertEquals(listOf("app/src/simulTest", my), p.roots.map { it.relativeTo(root).path })
        assertEquals(
            listOf("작품상세/rating.md", "프로필/활동/_entry.md", "프로필/활동/평가/새 평가.md", "프로필/활동/평가/헤더.md"),
            p.scenarios().map(p::relOf),
        )
        assertEquals(listOf("작품상세", "프로필", "프로필/활동", "프로필/활동/평가"), p.screens())

        val header = File(root, "$my/프로필/활동/평가/헤더.md")
        assertEquals("프로필/활동/평가", p.screenOf(header))
        assertEquals("프로필/활동", p.load(header).via, "a part starts from the way in above it, in its own tree")
        assertEquals(header.absoluteFile, p.fileAt("프로필/활동/평가/헤더.md").absoluteFile)
        assertEquals("$my/프로필/활동/평가/헤더.md", p.sourceOf(header), "where to open it")
        assertEquals("프로필/활동/평가/헤더.md", scenarioPath(p, header, p.load(header)), "what a summary and a result call it")
    }

    @Test
    fun `a scenario hands over to a check in another tree`() {
        val root = app()
        val p = SimulProject.find(root)!!

        val rating = p.load(File(root, "app/src/simulTest/작품상세/rating.md"))
        assertEquals(listOf("평가", "프로필/활동/평가/새 평가", "삭제"), rating.sections.map { it.title })
        assertEquals("프로필/활동/평가/새 평가.md" to Scenario.Open(screen = "프로필/활동"), rating.sections[1].let { it.from to it.open })
        assertEquals(listOf("작품상세/rating.md"), p.load(File(root, "$my/프로필/활동/평가/새 평가.md")).handedBy)
        assertEquals(
            listOf("프로필/활동/_entry.md", "작품상세/rating.md", "프로필/활동/평가/헤더.md"),
            withEntries(p, p.scenarioVariants(), RunMode.AUTO).map { p.relOf(it.first) },
            "the check is run inside the scenario that hands over to it",
        )
    }

    @Test
    fun `the trace of a module's scenario is in the module, under the traces of its tree at the same path`() {
        val root = app()
        val p = SimulProject.find(root)!!
        val header = File(root, "$my/프로필/활동/평가/헤더.md")

        val kept = p.keepTrace(header, p.load(header), TraceFile("t", AGENT_VERSION, null, emptyList()))
        assertEquals(File(root, "$my/traces/프로필/활동/평가/헤더.trace.json"), kept)
        assertEquals(listOf("새 평가.md", "헤더.md"), header.parentFile.list()!!.sorted(), "beside the scenario is what people wrote")
        assertEquals(kept, p.traceFileFor(header))
        assertEquals(header.absoluteFile to null, p.scenarioOfTrace(kept))
        assertEquals(emptyList(), p.strayTraces())

        // the scenarios under app/src/simulTest/ keep theirs under app/src/simulTest/traces/
        val rating = File(root, "app/src/simulTest/작품상세/rating.md")
        assertEquals(File(p.tracesDir, "작품상세/rating.trace.json"), p.keepTrace(rating, p.load(rating), TraceFile("t", AGENT_VERSION, null, emptyList())))
        assertEquals(emptyList(), p.strayTraces())
    }

    @Test
    fun `a module's traces directory is no screen, and what is under it is no scenario`() {
        val root = app()
        File(root, "$my/traces/프로필/활동/평가/헤더.trace.json").apply { parentFile.mkdirs(); writeText("{}") }
        File(root, "$my/traces/프로필/notes.md").writeText("left by hand\n")
        val p = SimulProject.find(root)!!

        assertEquals(listOf("작품상세/rating.md", "프로필/활동/_entry.md", "프로필/활동/평가/새 평가.md", "프로필/활동/평가/헤더.md"),
            p.scenarios().map(p::relOf).sorted())
        assertTrue("traces" !in p.screens() && "프로필" in p.screens(), p.screens().toString())
    }

    @Test
    fun `scenarios left under the project's own directory are refused, with where they go`() {
        val root = app()
        val left = File(root, ".simul/scenarios/이슈/draft.md").apply { parentFile.mkdirs(); writeText("1. \"홈\"을 누른다\n") }

        val why = assertFailsWith<SimulProject.OldPlace> { SimulProject.find(root)!!.scenarios() }.message!!
        assertTrue(".simul/scenarios/ still holds scenarios" in why && "<module>/src/simulTest/<screen>/" in why, why)
        assertEquals(2, cliMain(arrayOf("list"), root))
        assertEquals(2, cliMain(arrayOf("run", "--all", "--dry-run"), root))

        // what a move leaves behind is nothing to refuse: a directory, a file that is no scenario
        left.delete()
        File(root, ".simul/scenarios/.gitkeep").writeText("")
        assertEquals(4, SimulProject.find(root)!!.scenarios().size)
    }

    @Test
    fun `a trace is read from its module's traces and nowhere else`() {
        val root = app()
        val p = SimulProject.find(root)!!
        val header = File(root, "$my/프로필/활동/평가/헤더.md")
        // where traces were before: under the project's own directory, and next to the scenario
        listOf(File(root, ".simul/traces/프로필/활동/평가/헤더.trace.json"), File(header.parentFile, "헤더.trace.json"))
            .forEach { it.parentFile.mkdirs(); it.writeText("{}") }

        assertEquals(File(root, "$my/traces/프로필/활동/평가/헤더.trace.json"), p.traceFileFor(header))
        assertTrue(!p.traceFileFor(header).exists(), "neither of the old places is the scenario's trace")
    }

    @Test
    fun `a trace in a module whose scenario is not in that module is stray - named from the app's root, and run by its path`() {
        val root = app()
        val p = SimulProject.find(root)!!
        val header = File(root, "$my/프로필/활동/평가/헤더.md")
        p.keepTrace(header, p.load(header), TraceFile("헤더", AGENT_VERSION, null, emptyList()))
        // 작품상세 is under app/src/simulTest/: a trace of it in the my module is nobody's
        val gone = File(root, "$my/traces/작품상세/rating.trace.json").apply { parentFile.mkdirs(); writeText("{}") }

        assertEquals(listOf(gone), p.strayTraces())
        assertTrue("  $my/traces/작품상세/rating.trace.json" in p.strayTracesNote()!!, p.strayTracesNote())

        // a trace is named as git lists it, or by its path under the traces
        for (path in listOf("$my/traces/프로필/활동/평가/헤더.trace.json", "프로필/활동/평가/헤더.trace.json")) {
            val text = captureStdout { assertEquals(0, cliMain(arrayOf("run", path, "--dry-run"), root)) }
            assertTrue("프로필/활동/평가/헤더.md" in text, "$path\n$text")
        }
    }

    @Test
    fun `a run names a module's scenario by its path in the tree or as the file is found`() {
        val root = app()
        val listed = captureStdout { assertEquals(0, cliMain(arrayOf("list"), root)) }
        assertTrue("프로필/활동/평가/헤더.md  steps=1  trace=none" in listed && "작품상세/rating.md  steps=4" in listed, listed)
        assertTrue("빌드" !in listed && "숨김" !in listed && "소스" !in listed, listed)

        for (path in listOf("프로필/활동/평가/헤더.md", "$my/프로필/활동/평가/헤더.md")) {
            val text = captureStdout { assertEquals(0, cliMain(arrayOf("run", path, "--dry-run"), root)) }
            assertTrue("(프로필/활동/평가/헤더.md)" in text && "starts from the way in to '프로필/활동' (프로필/활동/_entry.md)" in text, text)
        }
        // from inside the module too: the project is the one above it
        assertEquals(0, cliMain(arrayOf("run", "src/simulTest/프로필/활동/평가/헤더.md", "--dry-run"), File(root, "feature/my")))
        assertEquals(listOf("작품상세/rating.md", "프로필/활동/_entry.md", "프로필/활동/평가/헤더.md"), collectStatus(SimulProject.find(root)!!).scenarios.map { it.relPath })

        // a report's directory for the run is by the screen, wherever the file is
        val p = SimulProject.find(root)!!
        val header = File(root, "$my/프로필/활동/평가/헤더.md")
        val runs = tempDir()
        assertEquals(File(runs, "프로필/활동/평가/헤더"), ReportDirs.inRuns(runs, p, header, p.load(header)))
    }

    @Test
    fun `a screen is in one tree - the same name at the top of two is refused`() {
        val root = app()
        File(root, "app/src/simulTest/프로필/탭.md").apply { parentFile.mkdirs() }.writeText("1. \"홈\"을 누른다\n")

        val why = assertFailsWith<SimulProject.Misplaced> { SimulProject.find(root)!!.scenarios() }.message!!
        assertTrue("'프로필' is in two places: app/src/simulTest/ and $my/" in why, why)
        assertEquals(2, cliMain(arrayOf("list"), root))
        assertEquals(2, cliMain(arrayOf("run", "--all", "--dry-run"), root))
    }

    @Test
    fun `the directories a moved screen left behind are no screen`() {
        val root = app()
        // what `git mv` of the files leaves under `app/src/simulTest/`: the directories, and a file that is not a scenario
        File(root, "app/src/simulTest/프로필/활동/평가").mkdirs()
        File(root, "app/src/simulTest/프로필/.DS_Store").writeText("")
        val p = SimulProject.find(root)!!

        assertEquals(4, p.scenarios().size)
        val header = File(root, "$my/프로필/활동/평가/헤더.md")
        assertEquals("프로필/활동", p.load(header).via, "the screen is found where its scenarios are")
        assertEquals("프로필/활동/_entry.md", p.entryOf("프로필/활동/평가")?.file)
    }

    @Test
    fun `the report shows a scenario's file where it is, and a result from before by the project's own tree`() {
        fun header(result: String): String {
            val day = tempDir()
            File(day, "프로필/헤더").apply { mkdirs() }.let { File(it, ResultJson.FILE).writeText(result) }
            SitePages.build(day, day)
            return File(day, "프로필/헤더.html").readText()
        }
        fun result(source: String) = """{"scenario":"헤더","title":"헤더","feature":"프로필","name":"헤더","file":"프로필/헤더.md",$source"status":"PASSED","mode":"replay","duration_ms":10,"steps":[]}"""

        assertTrue("$my/프로필/헤더.md" in header(result("\"source\":\"$my/프로필/헤더.md\",")))
        assertTrue(".simul/scenarios/프로필/헤더.md" in header(result("")), "a result with no source was written when the file was there")
    }
}
