package dev.nate.uiagent.cli

import dev.nate.uiagent.Point
import dev.nate.uiagent.StaticDevice
import dev.nate.uiagent.agent.ScenarioSession
import dev.nate.uiagent.device.Device
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.DeviceOps
import dev.nate.uiagent.el
import dev.nate.uiagent.layout
import dev.nate.uiagent.tempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HandOverTest {

    private class Files(val root: File) {
        fun file(path: String, text: String) = File(root, "app/src/simulTest/$path").apply { parentFile.mkdirs(); writeText(text.trimIndent() + "\n") }
        fun project() = checkNotNull(SimulProject.find(root))
    }

    private fun files(rating: String = RATING, check: String = CHECK, poster: String = POSTER): Files {
        val f = Files(tempDir())
        File(f.root, ".simul/config.yaml").apply { parentFile.mkdirs() }.writeText("app: com.example.app\nllm:\n  url: http://localhost:8080\n")
        f.file("프로필/활동/_entry.md", """
            ---
            setup:
              appState: member
              deeplink: app://my
            ---
            1. "활동" 탭을 누른다
        """)
        f.file(RATING_PATH, rating)
        f.file(CHECK_PATH, check)
        f.file("프로필/활동/평가/포스터.md", poster)
        f.file("프로필/활동/평가/헤더.md", """
            누르면 평가함으로 간다.
            1. "평가 전체 보기"를 누른다
        """)
        return f
    }

    private fun project(rating: String = RATING, check: String = CHECK, poster: String = POSTER) = files(rating, check, poster).project()

    private fun SimulProject.md(path: String) = File(scenariosDir, path)

    private fun SimulProject.loadRating(): Scenario = load(md(RATING_PATH))

    private fun refusalToLoadRating(rating: String = RATING, check: String = CHECK): String {
        val p = project(rating, check)
        return assertFailsWith<IllegalArgumentException> { p.loadRating() }.message.orEmpty()
    }

    @Test
    fun `the check a section hands over to is the section after it - its sentence and steps, with what it was handed, opened at its own place`() {
        val rating = project().loadRating()

        assertEquals(listOf("평가", "프로필/활동/평가/새 평가", "삭제"), rating.sections.map { it.title })
        assertEquals(listOf("\"4점\"을 누른다", "아래로 스크롤해 \"치이카와\"를 찾는다", "\"치이카와\"가 보이는지 확인한다", "\"4점\"을 누른다"), rating.steps)
        val (handingOver, check, afterCheck) = rating.sections
        assertEquals("영역 맨 앞에 나온다.", check.description)
        assertEquals(1..2, check.steps)
        assertEquals(Scenario.Open(entry = "프로필/활동"), check.open, "the way in of the check's own place")
        assertEquals(listOf("프로필/활동/평가"), check.mentions, "it is that place's check")
        assertEquals(mapOf("작품" to "치이카와"), check.given)
        assertEquals(CHECK_PATH, check.checkFile)
        assertTrue(check.looksElsewhere, "a look at another screen: when it fails the sections after it still run")
        assertEquals(3..3, afterCheck.steps, "the section after it follows the check's steps")
        assertTrue(handingOver.given.isEmpty() && handingOver.checkFile == null)
    }

    @Test
    fun `it runs as a look written in the scenario itself would - the same steps, the same start`() {
        val handed = project().loadRating()
        val written = project(rating = """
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

            ## 평가 뒤 활동 탭

            setup:
              entry: 프로필/활동

            @프로필/활동/평가 영역 맨 앞에 나온다.
            1. 아래로 스크롤해 "치이카와"를 찾는다
            2. "치이카와"가 보이는지 확인한다

            ## 삭제
            1. "4점"을 누른다
        """, check = "혼자 도는 확인.\n1. \"평가\"가 보이는지 확인한다").loadRating()

        assertEquals(written.steps, handed.steps, "so a trace recorded of the one plays the other, section names apart")
        assertEquals(written.sections.map { it.open }, handed.sections.map { it.open })
        assertEquals(written.sections.map { it.steps }, handed.sections.map { it.steps })
        assertEquals(written.sections[1].mentions, handed.sections[1].mentions)
    }

    @Test
    fun `a check that needs nothing said is handed over to by its name alone, and one section may hand over to several`() {
        val f = files(rating = RATING.replace(SHOWN, "$SHOWN\n  프로필/활동/캘린더/새 기록"))
        f.file("프로필/활동/캘린더/새 기록.md", """
            오늘 칸에 기록이 생긴다.
            1. "오늘, 기록"이 보이는지 확인한다
        """)
        val p = f.project()

        val rating = p.loadRating()

        assertEquals(listOf("평가", "프로필/활동/평가/새 평가", "프로필/활동/캘린더/새 기록", "삭제"), rating.sections.map { it.title })
        assertEquals(emptyMap(), rating.sections[2].given)
        assertEquals(listOf("\"오늘, 기록\"이 보이는지 확인한다"), rating.sections[2].steps.map { rating.steps[it] })
        assertEquals(listOf(RATING_PATH), p.load(p.md("프로필/활동/캘린더/새 기록.md")).handedBy)
    }

    @Test
    fun `what is handed may be a value the scenario picks when it runs - the check's step keeps the scenario's name for it`() {
        val p = project(rating = """
            ---
            name: 링크 고치기
            values:
              link: [a.example.com, b.example.com]
            setup:
              appState: member
              deeplink: app://contents/1
            ---
            프로필의 링크.

            ## 저장
            1. 링크 필드에 "${'$'}link"를 입력한다

            shows:
              프로필/활동/평가/새 평가: https://${'$'}link

            ## 되돌리기
            1. "취소"를 누른다
        """)

        val edit = p.loadRating()

        assertEquals("\"https://\$link\"이 보이는지 확인한다", edit.steps[2], "filled by the run's pick, as the scenario's own steps are — and `\$link` in the trace; what it ends in is not known, so the particle stays as written")
        assertEquals(mapOf("작품" to "https://\$link"), edit.sections[1].given)
    }

    @Test
    fun `the particle after what is handed is the one that value takes, where it is a word's end`() {
        fun into(text: String, value: String) = Handed.into(text, mapOf("작품" to value))
        assertEquals("아래로 스크롤해 \"치이카와\"를 찾는다", into("아래로 스크롤해 \"\$작품\"을 찾는다", "치이카와"))
        assertEquals("\"치이카와\"가 보이는지 확인한다", into("\"\$작품\"이 보이는지 확인한다", "치이카와"))
        assertEquals("\"애프터 썬셋\"을 누른다", into("\"\$작품\"를 누른다", "애프터 썬셋"), "either way")
        assertEquals("치이카와는 \"치이카와\"와 같다", into("\$작품은 \"\$작품\"과 같다", "치이카와"))
        assertEquals("\"서울\"로 간다, \"부산\"으로 간다, \"제주\"로 간다", listOf("서울", "부산", "제주").joinToString(", ") { into("\"\$작품\"으로 간다", it) })
        val particleLookalikeInsideWord = "\"\$작품\"이라는 제목"
        assertEquals("\"치이카와\"이라는 제목", into(particleLookalikeInsideWord, "치이카와"))
        val valueNotEndingInHangul = "google.com"
        assertEquals("\"google.com\"이 보이는지 확인한다", into("\"\$작품\"이 보이는지 확인한다", valueNotEndingInHangul))
        assertEquals("\"치이카와\"의 상세", into("\"\$작품\"의 상세", "치이카와"))
    }

    @Test
    fun `the check is not a run of its own - it is run with each scenario that hands over to it`() {
        val p = project()

        assertEquals(listOf(RATING_PATH), p.load(p.md(CHECK_PATH)).handedBy)
        val listed = p.scenarioVariants().map { it.first.name }
        assertTrue("새 평가.md" !in listed, listed.toString())
        assertEquals(setOf("_entry.md", "rating.md", "포스터.md", "헤더.md"), listed.toSet())
        assertEquals(listOf("rating.md" to "평가"), p.givers().getValue(CHECK_PATH).map { it.host.name to it.section })
    }

    @Test
    fun `a file beside the check is a scenario of its own - it starts as every scenario of the place does, on what the account holds`() {
        val p = project()

        val poster = p.load(p.md("프로필/활동/평가/포스터.md"))

        assertEquals("프로필/활동", poster.entryKey)
        assertTrue(poster.handedBy.isEmpty())
        assertEquals(listOf("첫 번째 작품을 누른다", "작품 상세에 \"재감상 기록하기\"가 보이는지 확인한다"), poster.steps)
        assertEquals("프로필/활동", p.load(p.md("프로필/활동/평가/헤더.md")).entryKey)
    }

    @Test
    fun `a hand-over that cannot be followed is refused with the scenario, saying what is wrong`() {
        fun said(expected: String, message: String) = assertTrue(expected in message, message)
        fun ratingShowing(block: String) = RATING.replace(SHOWN, block)
        val stepsOutsideSections = "---\nsetup:\n  deeplink: app://contents/1\n---\n별점 바.\n1. \"4점\"을 누른다\n\n$SHOWN"
        val blockAboveSectionSteps = RATING.replace("별을 누르면 저장된다.", "별을 누르면 저장된다.\n$SHOWN")
        said("there is no scenario '프로필/활동/평가/없는 확인.md'", refusalToLoadRating(ratingShowing("shows:\n  프로필/활동/평가/없는 확인: 치이카와")))
        said("is handed nothing", refusalToLoadRating(ratingShowing("shows:\n  프로필/활동/평가/새 평가")))
        said("hands nothing after the `:`", refusalToLoadRating(ratingShowing("shows:\n  프로필/활동/평가/새 평가:")))
        said("names nothing", refusalToLoadRating(check = "영역 맨 앞에 나온다.\n1. \"평가\"가 보이는지 확인한다"))
        said("a check is handed one thing", refusalToLoadRating(check = "영역 맨 앞에 나온다.\n1. \"\$작품\"과 \"\$점수\"가 보이는지 확인한다"))
        said("no `@`, no parentheses", refusalToLoadRating(ratingShowing("shows:\n  @프로필/활동/평가/새 평가 (작품: 치이카와)")))
        said("written without quotes", refusalToLoadRating(ratingShowing("shows:\n  프로필/활동/평가/새 평가: \"치이카와\"")))
        said("`shows:` is empty", refusalToLoadRating(ratingShowing("shows:")))
        said("it takes no `##` sections", refusalToLoadRating(check = "영역 맨 앞에 나온다.\n\n## 찾기\n1. \"\$작품\"을 찾는다"))
        said("it takes no `states:` or `values:` of its own", refusalToLoadRating(check = "---\nvalues:\n  n: [a, b]\n---\n영역 맨 앞에 나온다.\n1. \"\$작품\"과 \"\$n\"이 보이는지 확인한다"))
        said("goes under the steps of a `##` section", refusalToLoadRating(stepsOutsideSections))
        said("goes under the steps of a `##` section", refusalToLoadRating(blockAboveSectionSteps))

        val notesAfterBlock = "$SHOWN\n메모: 별 하나는 반씩 지목한다 (예: 0.5점).\n\n  프로필/활동/평가/없는 확인: 치이카와"
        assertEquals(3, project(ratingShowing(notesAfterBlock)).loadRating().sections.size)
    }

    @Test
    fun `the line it was written as before the block is still read - it says what it hands by name`() {
        val line = "@프로필/활동/평가/새 평가 (작품: 치이카와)"
        val ratingWithLine = RATING.replace(SHOWN, line)
        val lineOutsideSections = "---\nsetup:\n  deeplink: app://contents/1\n---\n별점 바.\n1. \"4점\"을 누른다\n\n$line"

        val withBlock = project().loadRating()
        val withLine = project(ratingWithLine).loadRating()

        assertEquals(withBlock.steps, withLine.steps)
        assertEquals(withBlock.sections.map { Triple(it.title, it.given, it.open) }, withLine.sections.map { Triple(it.title, it.given, it.open) })
        assertTrue("names no \$점수" in refusalToLoadRating(ratingWithLine.replace(line, "@프로필/활동/평가/새 평가 (작품: 치이카와, 점수: 4점)")))
        assertTrue("written `name: value`" in refusalToLoadRating(ratingWithLine.replace(line, "@프로필/활동/평가/새 평가 (치이카와)")))
        assertTrue("goes under the steps of a `##` section" in refusalToLoadRating(lineOutsideSections))
    }

    private class RatingApp {
        var rated = false
            set(value) { field = value; show() }
        var at = DETAIL
            set(value) { field = value; show() }
        private fun screen() = when (at) {
            DETAIL -> layout(el("4점", interactions = listOf("clickable"), center = Point(360, 300)))
            RATINGS_ROW -> layout(*listOfNotNull(
                el("평가 전체 보기", interactions = listOf("clickable"), center = Point(360, 200)),
                el("치이카와", interactions = listOf("clickable"), center = Point(100, RATED_TITLE_Y)).takeIf { rated },
            ).toTypedArray())
            else -> layout(el("재감상 기록하기", center = Point(360, 500)))
        }
        private val shown = StaticDevice(screen())
        private fun show() { shown.layout = screen() }
        val device = object : Device by shown {
            override fun tap(x: Int, y: Int) {
                when {
                    at == DETAIL -> rated = !rated
                    at == RATINGS_ROW && rated && y == RATED_TITLE_Y -> at = OPENED_TITLE
                }
            }
        }

        companion object {
            const val DETAIL = "detail"
            const val RATINGS_ROW = "row"
            const val OPENED_TITLE = "opened"
            const val RATED_TITLE_Y = 400
        }
    }

    private inner class Run(val app: RatingApp) {
        val listener = SwitchableListener()
        val controller = DeviceController(app.device, settleIntervalMs = 0, listener = listener)
        val ops = AppOpenedByAddress(app)
        val executor = ScriptedExecutor { command ->
            val label = quotedLabels(command).first()
            val onScreen = controller.currentElements.any { it.matchesExact(label) }
            if (onScreen && "누른다" in command) controller.tap(label)
            ScenarioSession.Verdict(onScreen, if (onScreen) "ok" else "\"$label\" is not on screen")
        }
        val runner = ScenarioRunner(controller, listener, ops, executor, tempDir(), app = "com.example")
    }

    private class AppOpenedByAddress(private val app: RatingApp, private val fake: FakeOps = FakeOps()) : DeviceOps by fake {
        val opened = mutableListOf<String>()
        private fun open(deeplink: String?) {
            opened += deeplink ?: "-"
            app.at = if (deeplink == RATINGS_ROW_ADDRESS) RatingApp.RATINGS_ROW else RatingApp.DETAIL
        }
        override fun setup(app: String?, appState: String?, clearData: Boolean, launch: Boolean, deeplink: String?, locale: String?): String? { open(deeplink); return null }
        override fun reopen(app: String?, launch: Boolean, deeplink: String?): String? { open(deeplink); return null }
    }

    @Test
    fun `run, the check is looked at where the change shows, and the scenario puts back what it wrote`() {
        val p = project(check = CHECK_OPENED_BY_ADDRESS)
        val rating = p.loadRating()
        assertEquals(Scenario.Open(deeplink = RATINGS_ROW_ADDRESS), rating.sections[1].open)
        val app = RatingApp()
        val host = Run(app)

        val recorded = host.runner.run(rating, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, recorded.status, recorded.steps.firstOrNull { it.status == StepStatus.FAILED }?.reason)
        assertEquals(listOf("평가" to StepStatus.PASSED, "프로필/활동/평가/새 평가" to StepStatus.PASSED, "삭제" to StepStatus.PASSED), recorded.sections.map { it.title to it.status })
        assertEquals(listOf("app://contents/1", RATINGS_ROW_ADDRESS, "app://contents/1"), host.ops.opened)
        assertEquals(false, app.rated, "and put back what it wrote")
        val trace = checkNotNull(recorded.updatedTrace)
        assertEquals(listOf("평가", "프로필/활동/평가/새 평가", "삭제"), trace.steps.map { it.section })
        assertEquals("\"치이카와\"가 보이는지 확인한다", trace.steps[1].text)
        assertEquals(mapOf("작품" to "치이카와"), recorded.sections[1].given)
        assertEquals(CHECK_PATH, recorded.sections[1].checkFile)
        assertEquals(listOf(emptyMap(), emptyMap()), listOf(recorded.sections[0].given, recorded.sections[2].given))

        val replay = Run(app)
        assertEquals(StepStatus.PASSED, replay.runner.run(rating, trace = trace, mode = RunMode.REPLAY).status)
        assertEquals(0, replay.executor.calls)
    }

    @Test
    fun `a check that does not find what it was handed fails the scenario, and what the scenario wrote is still put back`() {
        val p = project(check = CHECK_OPENED_BY_ADDRESS, rating = RATING.replace("새 평가: 치이카와", "새 평가: 없는 작품"))
        val app = RatingApp()

        val run = Run(app).runner.run(p.loadRating(), trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.FAILED, run.status)
        assertEquals(listOf(StepStatus.PASSED, StepStatus.FAILED, StepStatus.PASSED), run.sections.map { it.status })
        assertEquals(false, app.rated)
    }

    @Test
    fun `the report reads the check on the place it is of, with what it was handed - and the scenario that hands over as one line`() {
        val day = File(tempDir(), "2026-12-03")
        fun passedStep(n: Int, text: String) = StepReport(n, text, StepStatus.PASSED, "replay", emptyList(), emptyList(), null, 500, emptyList(), startedMs = n * 1000L)
        fun write(feature: String, name: String, title: String, prose: String, steps: List<StepReport>, sections: List<SectionReport> = emptyList()) {
            val dir = File(day, "$feature/$name").apply { mkdirs() }
            ResultJson.write(ScenarioRunResult(title, StepStatus.PASSED, steps, null, 5000, startedAtMs = 1_794_000_000_000L, reportDir = dir, sections = sections), "replay",
                ResultJson.Meta(feature, name, null, "$feature/$name.md", title, null, prose, "2026-12-03", ResultJson.Env("6.4.0", "sdk", "1.1"),
                    setup = ResultJson.Setup(null, false, "member")), dir)
        }
        write("작품상세", "rating", "평가하고 지우기", "상단의 별점 바.", listOf(passedStep(1, "\"4점\"을 누른다"), passedStep(2, "\"치이카와\"를 찾는다"), passedStep(3, "\"4점\"을 누른다")), listOf(
            SectionReport("평가", "별을 누르면 저장된다.", StepStatus.PASSED, 1..1),
            SectionReport("활동/평가/새 평가", "영역 맨 앞에 나온다.", StepStatus.PASSED, 2..2, open = Scenario.Open(entry = "활동"), mentions = listOf("활동/평가"), given = mapOf("작품" to "치이카와"), checkFile = "활동/평가/새 평가.md"),
            SectionReport("삭제", "다시 누르면 지워진다.", StepStatus.PASSED, 3..3)))
        write("활동/평가", "포스터", "포스터", "누르면 그 작품의 상세로 간다.", listOf(passedStep(1, "첫 번째 작품을 누른다")))

        val checkSection = Site.load(day).results.single { it.name == "rating" }.sections[1]
        assertEquals(mapOf("작품" to "치이카와"), checkSection.given, "result.json carries it")
        assertEquals("활동 › 평가 › 새 평가", checkSection.name, "and that the section is a check of that file: it is called as a place is")
        SitePages.build(day, day, KO)
        fun pageWithoutScript(path: String) = File(day, path).readText().substringBefore("<script>")

        val pageOfCheckedPlace = day.walkTopDown().filter { it.name == "_screen.html" }.map { it.readText() }.first { "<b class=fn>포스터</b>" in it }
        assertTrue("<span class=cgt>변경 확인</span><span class=hn>1</span></h3><div class=ways><div class=\"in passed\"><i class=\"ic passed\">✓</i>" +
            "<a class=ip href=\"../작품상세/rating.check1.html\" title=\"이 확인의 스텝과 영상\">작품상세 › <b>평가</b></a>" +
            "<span class=it>영역 맨 앞에 나온다.<span class=cgv>작품 치이카와</span></span></div>" in pageOfCheckedPlace, pageOfCheckedPlace.substringAfter("변경 확인").take(700))
        assertTrue("다른 화면의 변경 반영" !in pageOfCheckedPlace && "이 화면 집계에서 제외" !in pageOfCheckedPlace, "it is this place's check, counted here")
        assertTrue("누르면 그 작품의 상세로 간다.</span>" in pageOfCheckedPlace && "에서 넣음" !in pageOfCheckedPlace && "이어짐" !in pageOfCheckedPlace, pageOfCheckedPlace.substringAfter("<b class=fn>포스터</b>").take(300))

        val index = File(day, "index.html").readText()
        assertTrue(">작품상세 › 평가하고 지우기 › 평가</a>" in index && "평가하고 지우기 › 활동 › 평가 › 새 평가" !in index, index.substringAfter("평가하고 지우기").take(400))

        val pageOfChangingScreen = File(day, "작품상세/_screen.html").readText()
        assertTrue("변경 확인 <b>1</b>" in pageOfChangingScreen && "영역 맨 앞에" !in pageOfChangingScreen.substringBefore("<script>").substringAfter("</nav>"), "the check is read on its place, not here")

        val scenarioPage = pageWithoutScript("작품상세/rating.html")
        assertTrue("<span class=stitle>활동 › 평가 › 새 평가</span>" !in scenarioPage && "\"치이카와\"" !in scenarioPage, "the check's steps are not read here")
        assertTrue("<span class=\"chip passed\">PASSED · 구간 2/2</span><span class=\"chip chgc\">변경 확인 1/1</span>" in scenarioPage, scenarioPage.substringAfter("<h1>").take(300))
        assertTrue("<a class=\"passed\" href=\"#sec-0\"><b>1</b>평가<span>0.5s</span></a><i>→</i><a class=\"chg\" href=\"#chk-1\">변경 확인 <b>1</b></a><i>→</i><a class=\"passed\" href=\"#sec-2\"><b>2</b>삭제" in scenarioPage, scenarioPage.substringAfter("<nav class=flow").take(500))
        val checkBlockAfterChange = "<div class=\"conn\" aria-hidden=false><span>바꾼 것이 다른 화면에 나오는지</span></div><section class=\"blk chg ckb\" id=chk-1><h3><span class=cgt>변경 확인</span><span class=hn>1</span>"
        assertTrue(checkBlockAfterChange in scenarioPage, scenarioPage.substringAfter("secgrid").take(200))
        assertTrue("<a class=\"ckw passed\" href=\"../작품상세/rating.check1.html\"><i class=\"ic passed\">✓</i><span class=ckm><span class=ckp>활동 › 평가 › <b>새 평가</b></span>" +
            "<span class=cks>영역 맨 앞에 나온다.<span class=cgv>작품 치이카와</span></span></span><span class=cgo>0.5s →</span></a>" in scenarioPage, scenarioPage.substringAfter("ckr").take(500))
        assertTrue("<div class=\"conn\" aria-hidden=false><span>확인이 끝난 뒤 이어서</span></div><details class=\"sec passed\" id=sec-2" in scenarioPage, "then the section that puts it back")

        val checkPage = pageWithoutScript("작품상세/rating.check1.html")
        assertTrue("<nav class=crumbs><a href=\"../index.html\">app</a><span>/</span><a href=\"../활동/_screen.html#s:평가\">활동 › 평가</a><span>/</span><b>새 평가</b></nav>" in checkPage, checkPage.substringAfter("crumbs").take(300))
        assertTrue("<h1>새 평가</h1><span class=\"chip passed\">PASSED · 1/1</span>" in checkPage && "<span class=dim>.simul/scenarios/활동/평가/새 평가.md</span>" in checkPage, checkPage.substringAfter("<h1>").take(300))
        assertTrue("<div class=linked><a class=\"csrc passed\" href=\"../작품상세/rating.html#sec-0\"><span class=cgt>변경</span><span class=csm><span class=csp><i class=\"ic passed\">✓</i>작품상세 › 평가하고 지우기 › <b>평가</b></span>" +
            "<span class=css>별을 누르면 저장된다.<span class=cgv>작품 치이카와</span></span></span><span class=cgo>이 변경을 하는 시나리오 →</span></a>" +
            "<div class=\"conn\" aria-hidden=false><span>앱을 다시 열어 활동의 진입에서 시작 · 앞 구간이 바꾼 것은 그대로</span></div><div class=cols data-scope><section class=steps><h2>STEPS</h2>" in checkPage, checkPage.substringAfter("<div class=chain>").take(900))
        assertTrue("<span class=q>&quot;치이카와&quot;</span>를 찾는다" in checkPage && "&quot;4점&quot;" !in checkPage.substringAfter("<h2>STEPS</h2>"), "its steps only")

        val elementOtherThanButtonWithChainClass = Regex("<(?!button\\b)[a-z0-9]+\\b[^>]*\\bclass=(?:\"[^\"]*\\bchain\\b|chain\\b)")
        val checkPageWithScript = File(day, "작품상세/rating.check1.html").readText()
        assertTrue("chainBtn=document.querySelector('button.chain')" in checkPageWithScript && elementOtherThanButtonWithChainClass.find(checkPageWithScript) == null,
            "the check's page has no 이어 재생: " + elementOtherThanButtonWithChainClass.find(checkPageWithScript)?.value)
        assertTrue("<div class=\"secgrid linked\">" in scenarioPage && elementOtherThanButtonWithChainClass.find(scenarioPage) == null,
            "on the scenario's page it is the button alone: " + elementOtherThanButtonWithChainClass.find(scenarioPage)?.value)
    }

    private companion object {
        const val RATING_PATH = "작품상세/rating.md"
        const val CHECK_PATH = "프로필/활동/평가/새 평가.md"
        const val RATINGS_ROW_ADDRESS = "app://my"

        val RATING = """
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
        """.trimIndent()
        const val SHOWN = "shows:\n  프로필/활동/평가/새 평가: 치이카와"
        val CHECK = """
            영역 맨 앞에 나온다.

            1. 아래로 스크롤해 "${'$'}작품"을 찾는다
            2. "${'$'}작품"이 보이는지 확인한다
        """.trimIndent()
        const val CHECK_OPENED_BY_ADDRESS = "---\nsetup:\n  deeplink: $RATINGS_ROW_ADDRESS\n---\n영역 맨 앞에 나온다.\n1. \"\$작품\"이 보이는지 확인한다"
        val POSTER = """
            누르면 그 작품의 상세로 간다.

            1. 첫 번째 작품을 누른다
            2. 작품 상세에 "재감상 기록하기"가 보이는지 확인한다
        """.trimIndent()
    }
}
