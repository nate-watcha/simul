package dev.nate.uiagent.cli

import dev.nate.uiagent.captureStdout
import dev.nate.uiagent.tempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ModuleTreesTest {

    private val appTree = "app/src/simulTest"
    private val myTree = "feature/my/src/simulTest"
    private val headerPath = "프로필/활동/평가/헤더.md"
    private val allScenarios = listOf("작품상세/rating.md", "프로필/활동/_entry.md", "프로필/활동/평가/새 평가.md", headerPath)
    private val anyTrace = TraceFile("t", AGENT_VERSION, null, emptyList())

    private fun File.write(path: String, text: String): File = File(this, path).apply { parentFile.mkdirs(); writeText(text) }

    private fun appWithRatingHandedToMyModule(): File {
        val root = tempDir()
        fun file(path: String, text: String) = root.write(path, text.trimIndent() + "\n")
        file(".simul/config.yaml", "app: com.example.app\nllm:\n  url: http://localhost:8080\n")
        file("$appTree/작품상세/rating.md", """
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
        file("$myTree/프로필/활동/_entry.md", """
            ---
            setup:
              appState: member
              deeplink: app://my
            ---
            1. "활동" 탭을 누른다
        """)
        file("$myTree/프로필/활동/평가/새 평가.md", """
            영역 맨 앞에 나온다.

            1. 아래로 스크롤해 "${'$'}작품"을 찾는다
            2. "${'$'}작품"이 보이는지 확인한다
        """)
        file("$myTree/$headerPath", """
            누르면 평가함으로 간다.
            1. "평가 전체 보기"를 누른다
        """)
        val notModuleTrees = listOf("feature/my/build/src/simulTest/빌드/x.md", ".idea/src/simulTest/숨김/x.md", "feature/my/src/main/src/simulTest/소스/x.md")
        notModuleTrees.forEach { file(it, "1. x") }
        return root
    }

    private fun project(root: File): SimulProject = checkNotNull(SimulProject.find(root))

    private fun header(root: File) = File(root, "$myTree/$headerPath")

    private fun dryRun(root: File, vararg args: String): String =
        captureStdout { assertEquals(0, cliMain(arrayOf("run", *args, "--dry-run"), root)) }

    private fun assertListAndRunRefused(root: File) {
        assertEquals(2, cliMain(arrayOf("list"), root))
        assertEquals(2, cliMain(arrayOf("run", "--all", "--dry-run"), root))
    }

    @Test
    fun `the modules' trees are found by themselves and read as one, a screen named by its path in its tree`() {
        val root = appWithRatingHandedToMyModule()
        val p = project(root)

        assertEquals(listOf(appTree, myTree), p.roots.map { it.relativeTo(root).path })
        assertEquals(allScenarios, p.scenarios().map(p::relOf))
        assertEquals(listOf("작품상세", "프로필", "프로필/활동", "프로필/활동/평가"), p.screens())

        val header = header(root)
        assertEquals("프로필/활동/평가", p.screenOf(header))
        assertEquals("프로필/활동", p.load(header).entryKey, "a part starts from the way in above it, in its own tree")
        assertEquals(header.absoluteFile, p.fileAt(headerPath).absoluteFile)
        assertEquals("$myTree/$headerPath", p.sourceOf(header), "where to open it")
        assertEquals(headerPath, scenarioPath(p, header, p.load(header)), "what a summary and a result call it")
    }

    @Test
    fun `a scenario hands over to a check in another tree`() {
        val root = appWithRatingHandedToMyModule()
        val p = project(root)

        val rating = p.load(File(root, "$appTree/작품상세/rating.md"))
        assertEquals(listOf("평가", "프로필/활동/평가/새 평가", "삭제"), rating.sections.map { it.title })
        assertEquals("프로필/활동/평가/새 평가.md" to Scenario.Open(entry = "프로필/활동"), rating.sections[1].let { it.checkFile to it.open })
        assertEquals(listOf("작품상세/rating.md"), p.load(File(root, "$myTree/프로필/활동/평가/새 평가.md")).handedBy)
        assertEquals(
            listOf("프로필/활동/_entry.md", "작품상세/rating.md", headerPath),
            withEntries(p, p.scenarioVariants(), RunMode.AUTO).map { p.relOf(it.first) },
            "the check is run inside the scenario that hands over to it",
        )
    }

    @Test
    fun `the trace of a module's scenario is in the module, under the traces of its tree at the same path`() {
        val root = appWithRatingHandedToMyModule()
        val p = project(root)
        val header = header(root)

        val kept = p.keepTrace(header, p.load(header), anyTrace)
        assertEquals(File(root, "$myTree/traces/프로필/활동/평가/헤더.trace.json"), kept)
        assertEquals(listOf("새 평가.md", "헤더.md"), header.parentFile.list().orEmpty().sorted(), "beside the scenario is what people wrote")
        assertEquals(kept, p.traceFileFor(header))
        assertEquals(header.absoluteFile to null, p.scenarioOfTrace(kept))
        assertEquals(emptyList(), p.strayTraces())

        val rating = File(root, "$appTree/작품상세/rating.md")
        assertEquals(File(p.tracesDir, "작품상세/rating.trace.json"), p.keepTrace(rating, p.load(rating), anyTrace))
        assertEquals(emptyList(), p.strayTraces())
    }

    @Test
    fun `a module's traces directory is no screen, and what is under it is no scenario`() {
        val root = appWithRatingHandedToMyModule()
        root.write("$myTree/traces/프로필/활동/평가/헤더.trace.json", "{}")
        root.write("$myTree/traces/프로필/notes.md", "left by hand\n")
        val p = project(root)

        assertEquals(allScenarios, p.scenarios().map(p::relOf).sorted())
        assertTrue("traces" !in p.screens() && "프로필" in p.screens(), p.screens().toString())
    }

    @Test
    fun `scenarios left under the project's own directory are refused, with where they go`() {
        val root = appWithRatingHandedToMyModule()
        val leftBehind = root.write(".simul/scenarios/이슈/draft.md", "1. \"홈\"을 누른다\n")

        val why = assertFailsWith<SimulProject.ScenariosInProjectDir> { project(root).scenarios() }.message.orEmpty()
        assertTrue(".simul/scenarios/ still holds scenarios" in why && "<module>/src/simulTest/<screen>/" in why, why)
        assertListAndRunRefused(root)

        leftBehind.delete()
        root.write(".simul/scenarios/.gitkeep", "")
        assertEquals(4, project(root).scenarios().size)
    }

    @Test
    fun `a trace is read from its module's traces and nowhere else`() {
        val root = appWithRatingHandedToMyModule()
        val p = project(root)
        val header = header(root)
        root.write(".simul/traces/프로필/활동/평가/헤더.trace.json", "{}")
        File(header.parentFile, "헤더.trace.json").writeText("{}")

        assertEquals(File(root, "$myTree/traces/프로필/활동/평가/헤더.trace.json"), p.traceFileFor(header))
        assertTrue(!p.traceFileFor(header).exists(), "neither of the old places is the scenario's trace")
    }

    @Test
    fun `a trace in a module whose scenario is not in that module is stray - named from the app's root, and run by its path`() {
        val root = appWithRatingHandedToMyModule()
        val p = project(root)
        val header = header(root)
        p.keepTrace(header, p.load(header), TraceFile("헤더", AGENT_VERSION, null, emptyList()))
        val traceOfScenarioInAppModule = root.write("$myTree/traces/작품상세/rating.trace.json", "{}")

        assertEquals(listOf(traceOfScenarioInAppModule), p.strayTraces())
        val note = p.strayTracesNote().orEmpty()
        assertTrue("  $myTree/traces/작품상세/rating.trace.json" in note, note)

        for (path in listOf("$myTree/traces/프로필/활동/평가/헤더.trace.json", "프로필/활동/평가/헤더.trace.json")) {
            val text = dryRun(root, path)
            assertTrue(headerPath in text, "$path\n$text")
        }
    }

    @Test
    fun `a run names a module's scenario by its path in the tree or as the file is found`() {
        val root = appWithRatingHandedToMyModule()
        val listed = captureStdout { assertEquals(0, cliMain(arrayOf("list"), root)) }
        assertTrue("$headerPath  steps=1  trace=none" in listed && "작품상세/rating.md  steps=4" in listed, listed)
        assertTrue("빌드" !in listed && "숨김" !in listed && "소스" !in listed, listed)

        for (path in listOf(headerPath, "$myTree/$headerPath")) {
            val text = dryRun(root, path)
            assertTrue("($headerPath)" in text && "starts from the way in to '프로필/활동' (프로필/활동/_entry.md)" in text, text)
        }
        val insideMyModule = File(root, "feature/my")
        assertEquals(0, cliMain(arrayOf("run", "src/simulTest/$headerPath", "--dry-run"), insideMyModule))
        assertEquals(listOf("작품상세/rating.md", "프로필/활동/_entry.md", headerPath), collectStatus(project(root)).scenarios.map { it.relPath })

        val p = project(root)
        val header = header(root)
        val runs = tempDir()
        assertEquals(File(runs, "프로필/활동/평가/헤더"), ReportDirs.inRuns(runs, p, header, p.load(header)))
    }

    @Test
    fun `a screen is in one tree - the same name at the top of two is refused`() {
        val root = appWithRatingHandedToMyModule()
        root.write("$appTree/프로필/탭.md", "1. \"홈\"을 누른다\n")

        val why = assertFailsWith<SimulProject.Misplaced> { project(root).scenarios() }.message.orEmpty()
        assertTrue("'프로필' is in two places: $appTree/ and $myTree/" in why, why)
        assertListAndRunRefused(root)
    }

    @Test
    fun `the directories a moved screen left behind are no screen`() {
        val root = appWithRatingHandedToMyModule()
        File(root, "$appTree/프로필/활동/평가").mkdirs()
        root.write("$appTree/프로필/.DS_Store", "")
        val p = project(root)

        assertEquals(4, p.scenarios().size)
        assertEquals("프로필/활동", p.load(header(root)).entryKey, "the screen is found where its scenarios are")
        assertEquals("프로필/활동/_entry.md", p.entryOf("프로필/활동/평가")?.file)
    }

    @Test
    fun `the report shows a scenario's file where it is, and a result from before by the project's own tree`() {
        fun scenarioPageOf(result: String): String {
            val day = tempDir()
            day.write("프로필/헤더/${ResultJson.FILE}", result)
            SitePages.build(day, day)
            return File(day, "프로필/헤더.html").readText()
        }
        fun result(source: String) = """{"scenario":"헤더","title":"헤더","feature":"프로필","name":"헤더","file":"프로필/헤더.md",$source"status":"PASSED","mode":"replay","duration_ms":10,"steps":[]}"""

        assertTrue("$myTree/프로필/헤더.md" in scenarioPageOf(result("\"source\":\"$myTree/프로필/헤더.md\",")))
        assertTrue(".simul/scenarios/프로필/헤더.md" in scenarioPageOf(result("")), "a result with no source was written when the file was there")
    }
}
