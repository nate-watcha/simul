package dev.nate.uiagent.cli

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.Point
import dev.nate.uiagent.el
import dev.nate.uiagent.tempDir
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The HTML report pages from a runs directory: result.json in, index + scenario pages out. The fixtures
 * are what `simul run --runs` leaves (ResultJson.write over a ScenarioRunResult), so the writer
 * and the reader are exercised together.
 */
class SiteTest {

    private val root = tempDir()
    private val runs = File(root, "runs/app")

    private fun step(n: Int, status: StepStatus, reason: String? = null, startedMs: Long = (n - 1) * 1000L, marks: List<ActionMark> = emptyList()) =
        StepReport(n, "Tap the \"btn$n\" button" + if (n == 2) " :: the \"list\" item should be shown" else "", status, if (status == StepStatus.SKIPPED) null else "replay",
            emptyList(), if (status == StepStatus.PASSED) listOf("list") else emptyList(), reason, 800, listOf("steps/0$n.png"),
            startedMs = startedMs, marks = marks, expectedEvidence = listOf("list", "toast"), layout = "layout/0$n.json")

    /** One scenario directory under [date] with two steps, their layouts and screenshots. */
    private fun scenario(date: String, feature: String, name: String, state: String?, status: StepStatus, layouts: List<List<dev.nate.uiagent.LogicalElement>>, video: Boolean = false, traceAt: String? = "2026-10-14", setupFailed: Boolean = false, os: String? = null, traceOs: String? = null, each: (StepReport) -> StepReport = { it }) {
        val dir = File(runs, "$date/$feature/$name${state?.let { ".$it" } ?: ""}").apply { mkdirs() }
        val t0 = 1_792_000_000_000L
        layouts.forEachIndexed { i, els ->
            LayoutJson.write(els, File(dir, "layout/0${i + 1}.json"))
            ImageIO.write(BufferedImage(72, 128, BufferedImage.TYPE_INT_RGB), "png", File(dir, "steps/0${i + 1}.png").also { it.parentFile.mkdirs() })
        }
        val steps = if (setupFailed) listOf(StepReport(1, "Tap the \"btn1\" button", StepStatus.SKIPPED, null, emptyList(), emptyList(), "setup failed: deeplink not handled", 0, emptyList()))
        else listOf(
            step(1, StepStatus.PASSED, marks = listOf(ActionMark("tap", "btn1", t0 + 300))),
            step(2, if (status == StepStatus.FAILED) StepStatus.FAILED else StepStatus.PASSED, if (status == StepStatus.FAILED) "replay broken: evidence not on screen: toast" else null, marks = listOf(ActionMark("tap", "btn2", t0 + 1200))),
        ).map(each)
        val vid = if (video) { File(dir, "replay.mp4").writeText("mp4"); VideoInfo(File(dir, "replay.mp4"), t0 - 2500, 9000) } else null
        if (status == StepStatus.FAILED) File(dir, "logcat.txt").writeText(
            "--------- beginning of main\n" +
            "         ${(t0 + 1000) / 1000}.100   672   833 I CouponVM: apply(code=X)\n" +
            "         ${(t0 + 1500) / 1000}.900   672   833 E CouponRepo: HTTP 422\n" +
            "         ${(t0 + 1600) / 1000}.600  1566  1600 V FA-SVC  : Logging event: origin=app,name=w_coupon_apply,params=Bundle[{w_code=X, ga_screen_class(_sc)=MainNavActivity}]\n" +
            "         ${(t0 + 9000) / 1000}.000   672   833 I Later: unrelated\n" +
            "         ${(t0 + 9000) / 1000}.500  1566  1600 V FA-SVC  : Logging event: origin=auto,name=user_engagement,params=Bundle[{engagement_time_msec=8000}]\n")
        val r = ScenarioRunResult(name, status, steps, null, 2000, startedAtMs = t0, setupFailed = setupFailed, reportDir = dir, video = vid)
        ResultJson.write(r, "replay", ResultJson.Meta(feature, name, state, "$feature/$name.md", "쿠폰을 등록한다", "nate", "설정에서 쿠폰 메뉴로 들어간다.", traceAt,
            ResultJson.Env("4.21.0", "sdk_gphone64", "1.0.1", os), traceOs = traceOs, setup = ResultJson.Setup("app://$feature", false, state)), dir)
    }

    private val screenA = listOf(el("설정", resourceId = "tab_settings", bounds = Bounds(0, 0, 100, 50), center = Point(50, 25)), el(resourceId = "btn_apply", bounds = Bounds(0, 100, 100, 150), center = Point(50, 125), id = 1))
    private val screenB = listOf(el("목록", resourceId = "coupon_list_item", bounds = Bounds(0, 0, 100, 50), center = Point(50, 25)))
    private val screenBNew = screenB + el(resourceId = "price_badge", bounds = Bounds(0, 60, 100, 80), center = Point(50, 70), id = 1)

    @Test
    fun `the pages speak English unless the config says otherwise - what the scenario says stays as written`() {
        scenario("2026-12-07", "coupon", "apply", "member", StepStatus.FAILED, listOf(screenA, screenB), video = true)
        scenario("2026-12-07", "coupon", "list", null, StepStatus.PASSED, listOf(screenA, screenB))
        scenario("2026-12-07", "share", "sheet", null, StepStatus.PASSED, listOf(screenA, screenB), setupFailed = true)
        val day = File(runs, "2026-12-07")

        val built = SitePages.build(day, day)

        assertEquals("failed 1 · not run 1 · passed 1", built.counts())
        val home = File(day, "index.html").readText()
        assertTrue("<html lang=\"en\">" in home)
        assertTrue("<h2>Needs attention</h2>" in home && "<h2>All screens</h2>" in home)
        assertTrue("what the recording saw is not on screen: toast" in home, "a replay's reason is put in the report's language")
        // the scenario's own words — its title, its prose, the labels on its screen — are the author's and stay
        val authored = listOf("쿠폰을 등록한다", "설정에서 쿠폰 메뉴로 들어간다.", "설정", "목록")
        assertTrue(authored.take(2).all { it in File(day, "coupon/apply.member.html").readText() })
        val hangul = Regex("[\uAC00-\uD7A3]+")
        for (page in day.walkTopDown().filter { it.extension == "html" }) {
            val own = authored.fold(page.readText()) { text, said -> text.replace(said, "") }
            assertEquals(emptyList(), hangul.findAll(own).map { it.value }.distinct().toList(), "${page.relativeTo(day)}: the page's own words are English")
        }

        assertEquals("실패 1 · 안 돌림 1 · 통과 1", SitePages.build(day, day, KO).counts())
        assertTrue("<html lang=\"ko\">" in File(day, "index.html").readText() && "<h2>봐야 할 것</h2>" in File(day, "index.html").readText())
    }

    @Test
    fun `a step the model could not judge is shown as neither passed nor failed, and its scenario is gathered on the first page to be rewritten`() {
        val dir = File(runs, "2026-12-08/search/kind").apply { mkdirs() }
        listOf(screenA, screenB).forEachIndexed { i, els ->
            LayoutJson.write(els, File(dir, "layout/0${i + 1}.json"))
            ImageIO.write(BufferedImage(72, 128, BufferedImage.TYPE_INT_RGB), "png", File(dir, "steps/0${i + 1}.png").also { it.parentFile.mkdirs() })
        }
        // the replay only knows that the recording could not tell; the recording beside it (record/) has the model's words
        val meta = ResultJson.Meta("search", "kind", null, "search/kind.md", "종류 칩", "nate", "칩을 누르면 그 종류만 남는다.", "2026-10-14",
            ResultJson.Env("4.21.0", "sdk_gphone64", "1.0.1", null), setup = ResultJson.Setup("app://search", false, null))
        val steps = listOf(step(1, StepStatus.PASSED), step(2, StepStatus.UNVERIFIABLE, UNVERIFIABLE_IN_RECORDING))
        val r = ScenarioRunResult("kind", StepStatus.PASSED, steps, null, 2000, startedAtMs = 1_792_000_000_000L, reportDir = dir)
        ResultJson.write(r, "replay", meta, dir)
        val recDir = File(runs, "2026-12-08/record/search/kind").apply { mkdirs() }
        val said = listOf(step(1, StepStatus.PASSED), step(2, StepStatus.UNVERIFIABLE, "the screen does not say what kind a title is"))
        ResultJson.write(ScenarioRunResult("kind", StepStatus.PASSED, said, null, 2000, startedAtMs = 1_792_000_000_000L, reportDir = recDir), "llm", meta, recDir)
        val read = assertNotNull(ResultJson.read(File(dir, "result.json")))
        assertEquals("PASSED", read.status, "the app did nothing wrong")
        assertEquals(listOf("PASSED", "UNVERIFIABLE"), read.steps.map { it.status })
        val day = File(runs, "2026-12-08")

        assertEquals("passed 1", SitePages.build(day, day).counts())
        val home = File(day, "index.html").readText()
        assertTrue("<span class=\"chip big unsure\">unverifiable 1</span>" in home, "beside the verdict, not inside the passed count's silence")
        assertTrue("<h2>Scenarios to rewrite</h2>" in home && "the screen does not say what kind a title is" in home && "href=\"search/kind.html\"" in home)
        val page = File(day, "search/kind.html").readText()
        assertTrue("<div class=\"step unsure" in page && "unverifiable · the screen does not say what kind a title is" in page, "the step says why, in its own colour")

        SitePages.build(day, day, KO)
        val ko = File(day, "index.html").readText()
        assertTrue("판단 불가 1</span>" in ko && "<h2>고칠 시나리오</h2>" in ko)
    }

    @Test
    fun `what the recording's model pointed at as why a step passed is a chip on the replayed step, and a box the player can draw`() {
        // a replay has it from its trace, with no line of a screen: the list item for step 2, nothing for step 1
        scenario("2026-12-09", "coupon", "list", null, StepStatus.PASSED, listOf(screenA, screenB), video = true) {
            if (it.index == 2) it.copy(points = listOf(Because("coupon_list_item", Bounds(0, 0, 100, 50), 3))) else it
        }
        val day = File(runs, "2026-12-09")
        val read = assertNotNull(ResultJson.read(File(day, "coupon/list/result.json")))
        assertEquals(listOf(emptyList(), listOf(ResultJson.Point("coupon_list_item", listOf(0, 0, 100, 50), 3))), read.steps.map { it.points })

        SitePages.build(day, day)

        val page = File(day, "coupon/list.html").readText()
        assertTrue("<button type=button class=\"ev why\" data-k=\"why\" title=\"a group of 3\">coupon_list_item</button>" in page, "a chip under the step, labelled, saying it is a group")
        assertEquals(1, Regex("class=\"ev why\"").findAll(page).count(), "only where the model pointed at something on screen")
        assertTrue(Regex("\"of\":\\[[^\\]]*\"coupon_list_item\"").containsMatchIn(page), "and a box of that name for the player")
    }

    @Test
    fun `a trace replayed on another OS version than it was recorded on says so on its page, small`() {
        scenario("2026-11-27", "share", "other", null, StepStatus.FAILED, listOf(screenA, screenB), os = "API 35", traceOs = "API 37")
        scenario("2026-11-27", "share", "same", null, StepStatus.PASSED, listOf(screenA, screenB), os = "API 35", traceOs = "API 35")
        scenario("2026-11-27", "share", "unknown", null, StepStatus.PASSED, listOf(screenA, screenB), os = "API 35")
        val day = File(runs, "2026-11-27")

        SitePages.build(day, day, KO)

        val note = "<div class=osnote>녹화한 기기는 API 37, 재생한 기기는 API 35 — "
        assertTrue(note in File(day, "share/other.html").readText())
        assertTrue("class=osnote>" !in File(day, "share/same.html").readText(), "the same OS version is nothing to say")
        assertTrue("class=osnote>" !in File(day, "share/unknown.html").readText(), "nor is a trace that does not say where it was recorded")
        assertTrue("osnote>" !in File(day, "index.html").readText().substringAfter("</style>"), "and the index stays as it was")
    }

    @Test
    fun `result json round-trips, with the recording's timeline on every step and action`() {
        scenario("2026-10-19", "billing", "coupon", "member", StepStatus.FAILED, listOf(screenA, screenB), video = true)
        val r = assertNotNull(ResultJson.read(File(runs, "2026-10-19/billing/coupon.member/result.json")))
        assertEquals("billing/coupon.member", r.id)
        assertEquals("쿠폰을 등록한다", r.title)
        assertEquals("FAILED", r.status)
        assertEquals(2, r.failedStep)
        assertEquals("replay.mp4", r.video?.file)
        val s2 = r.steps[1]
        assertEquals("Tap the \"btn2\" button", s2.text)
        assertEquals("the \"list\" item should be shown", s2.criterion)
        assertEquals(listOf("list", "toast"), s2.expected)
        assertEquals(emptyList(), s2.found)
        // the mp4 started 2.5s before the scenario: step 2 began at +1000ms → 3500ms into the video; its tap at +1200 → 3700
        assertEquals(3500L, s2.videoMs)
        assertEquals(3700L, s2.actions.single().videoMs)
        assertEquals(ResultJson.Setup("app://billing", false, "member"), r.setup, "how the scenario is entered")
        assertEquals("steps/02.png", s2.screenshot)
        assertEquals("layout/02.json", s2.layout)
        // the Firebase events of the scenario, on the step they fell in: step 2 began at +1000 and nothing came after it
        assertEquals(emptyList(), r.steps[0].events)
        assertEquals(listOf("w_coupon_apply", "user_engagement"), s2.events.map { it.name })
        assertEquals(ResultJson.Event(1600, 4100, "app", "w_coupon_apply", mapOf("w_code" to "X", "ga_screen_class(_sc)" to "MainNavActivity")), s2.events[0])
        assertTrue(r.layoutHash.length == 12)
        assertEquals(true, ResultJson.readLastRun(File(r.dir, "result.json"))?.passed?.not())
    }

    @Test
    fun `setup failure is SKIPPED_SETUP, not a failed scenario`() {
        scenario("2026-10-19", "auth", "login", null, StepStatus.FAILED, emptyList(), setupFailed = true)
        val r = assertNotNull(ResultJson.read(File(runs, "2026-10-19/auth/login/result.json")))
        assertEquals("SKIPPED_SETUP", r.status)
        assertEquals("setup failed: deeplink not handled", r.reason)
        assertEquals("auth/login", r.id)
        val rows = Site.classify(Site.load(File(runs, "2026-10-19")), ReportText.Ko.entry)
        assertEquals(Site.Kind.SETUP, rows.single().kind)
    }

    @Test
    fun `pages - home as a checklist by screen, a spec page per screen, scenario page with the step timeline, in place or copied`() {
        scenario("2026-10-19", "billing", "coupon", "member", StepStatus.FAILED, listOf(screenA, screenB), video = true)
        scenario("2026-10-19", "billing", "subscribe", "nosub", StepStatus.PASSED, listOf(screenA, screenBNew))
        scenario("2026-10-19", "auth", "login", null, StepStatus.FAILED, emptyList(), setupFailed = true)
        File(runs, "2026-10-19/run.json").writeText(RunSummaryJson.toJson(RunSummary("verify", "replay", "2026-10-19T02:10:00+09:00", 38 * 60_000L, "0.2.0", "4.21.0", "sdk", emptyList(), app = "WatchaPlay")).toString())
        val site = File(root, "site/2026-10-19")

        val built = SitePages.build(File(runs, "2026-10-19"), site, KO)
        assertEquals("실패 1 · 안 돌림 1 · 통과 1", built.counts())

        val home = File(site, "index.html").readText()
        assertTrue("<h1>실패 1</h1>" in home && "안 돌림 1" in home && "통과 1" in home, home.substringAfter("<header"))
        // counted by what the scenarios confirm, and by screen
        assertTrue("확인 3개 중 1개 통과 · 시나리오 3 · 화면 2 · 총 소요 38m00s" in home && "WatchaPlay 4.21.0" in home, home.substringAfter("<header").substringBefore("</header>"))
        // what has to be looked at: where the failure is, the step it stopped on, why — in words — and its frame
        val failure = home.split("<article").first { "쿠폰을 등록한다</a>" in it }.substringBefore("</article>")
        assertTrue("<a href=\"billing/_screen.html#coupon.member\">billing</a>" in failure && "2. Tap the <span class=q>&quot;btn2&quot;</span> button" in failure, failure)
        assertTrue("녹화 때 있던 것이 화면에 없음: toast" in failure && "replay broken" !in failure, failure)
        assertTrue("billing/coupon.member/steps/02.jpg" in failure, "the failure row shows the failed step's frame")
        assertTrue("<code class=e>app://billing</code>" in failure && "member · " in failure, "and how the scenario is entered")
        assertTrue("setup failed: deeplink not handled — 앱 판정이 아니라 환경 문제입니다." in home)
        // the whole run: a row a screen (failures first), its scenarios under it with what each confirms
        val table = home.substringAfter("<table class=scr>")
        assertTrue(table.indexOf("billing/_screen.html") < table.indexOf("auth/_screen.html"), "the screen with a failure first")
        val billing = table.split("<tbody").first { "billing/_screen.html" in it }
        assertTrue("class=\"g failed open\"" in billing && "<td class=r>2</td><td class=r><b class=\"bad\">1/2</b></td>" in billing, billing)
        assertTrue("<i class=\"failed\"></i>" in billing && "<i class=\"passed\"></i>" in billing, "a cell per check")
        assertTrue("<tr class=\"sub failed\" " in billing && "<tr class=\"sub passed\" " in billing && "설정에서 쿠폰 메뉴로 들어간다." in billing, "a scenario without sections is its own check, its prose the sentence")
        assertTrue("id=onlyfail" in home && "id=q" in home)
        assertTrue("어제" !in home && "7일" !in home && "acknowledged" !in home, "no history, no site machinery")

        // a screen's page: where its scenarios start, then each scenario as a line that opens — a failed one open on its steps
        val screen = File(site, "billing/_screen.html")
        assertTrue(screen in built.screens && built.screens.size == 2)
        val spec = screen.readText()
        assertTrue("<h1>billing</h1>" in spec && "<code class=e>app://billing</code><span>member 1</span><span>nosub 1</span>" in spec, spec.substringAfter("<header"))
        assertTrue("시나리오 2 · 확인 2 · <b class=bad>실패 1</b>" in spec)
        assertTrue("<details class=\"ft failed\" id=\"coupon.member\" open><summary>" in spec && "<b class=fn>쿠폰을 등록한다</b>" in spec &&
            "<a class=more href=\"../billing/coupon.member.html\">스텝·영상 ›</a>" in spec, spec.substringAfter("<section"))
        assertTrue("<h3>이 화면에서</h3>" in spec && "<h3>다른 계정으로 보면 <code class=e>nosub</code></h3>" in spec, "the scenarios of another account under that account")
        assertTrue("들어오는 길" !in spec, "no way in of its own and no other screen that walks here: where its scenarios start is in the header")
        assertTrue("<li class=\"failed\">Tap the <span class=q>&quot;btn2&quot;</span> button<br><span class=why>녹화 때 있던 것이 화면에 없음: toast</span>" in spec, spec.substringAfter("<section"))
        assertTrue("<a class=on href=\"../billing/_screen.html\"" in spec && "href=\"../auth/_screen.html\"" in spec, "the other screens beside it")
        assertTrue("_screen.jpg" !in spec, "no recording ffmpeg can read: no entry frame")
        assertTrue("setup failed: deeplink not handled" in File(site, "auth/_screen.html").readText())

        val page = File(site, "billing/coupon.member.html")
        assertTrue(page in built.pages)
        val detail = page.readText()
        assertTrue("<h1>쿠폰을 등록한다</h1>" in detail && "FAILED · 2/2" in detail)
        assertTrue("<video src=\"coupon.member/replay.mp4\"" in detail && File(site, "billing/coupon.member/replay.mp4").isFile)
        assertTrue("data-step=1 data-video-ms=2500" in detail && "data-step=2 data-video-ms=3500" in detail, "each step knows where it is in the mp4")
        assertTrue("\"videoMs\":3500" in detail, "the player script gets the same timeline")
        assertTrue("<span class=segments><i class=\"passed\" data-step=1" in detail && "<i class=\"failed\" data-step=2" in detail)
        assertTrue(":: the &quot;list&quot; item should be shown" in detail, "criterion on its own line")
        assertTrue("+ list<br>+ toast" in detail && "· toast 없음" in detail, "expected vs found")
        assertTrue("CouponRepo: HTTP 422" in detail && "Later: unrelated" !in detail, "logcat ±2s around the failing tap")
        assertTrue("firebase 2</span> w_coupon_apply · user_engagement" in detail && "w_code=X" in detail, "the step's Firebase events, folded under it")
        assertTrue("href=\"../index.html\"" in detail && "href=\"../billing/_screen.html#coupon.member\"" in detail, "back to the run and to its screen")
        assertTrue(File(site, "billing/coupon.member/steps/02.jpg").isFile)
        // a page without a recording shows the step frame instead
        assertTrue("<img class=still src=\"subscribe.nosub/steps/01.jpg\"" in File(site, "billing/subscribe.nosub.html").readText())

        // the LLM re-recording that preceded the replay: a failed recording is a failure even though the committed trace replays
        val rec = RunSummary("record", "llm", "2026-10-19T01:00:00+09:00", 20 * 60_000L, "0.2.0", "4.21.0", "sdk", listOf(
            ScenarioOutcome("coupon@member", "billing/coupon.md", emptyList(), "PASSED", "llm", 60_000, "r1", true, 2, 0, 0, null, null),
            ScenarioOutcome("subscribe@nosub", "billing/subscribe.md", emptyList(), "FAILED", "llm", 5_000, "r2", false, 1, 1, 0,
                FailedStep(2, "Tap the \"구독\" button", "agent error: Error from client: OpenAILLMClient Status code: 500", null), null),
        ), app = "WatchaPlay")
        File(runs, "2026-10-19/record.json").writeText(RunSummaryJson.toJson(rec).toString())
        val withRecord = SitePages.build(File(runs, "2026-10-19"), File(root, "site2"), KO)
        assertEquals("실패 2 (녹화 실패 1) · 안 돌림 1 · 통과 0", withRecord.counts())
        val home2 = File(root, "site2/index.html").readText()
        assertTrue("<h1>실패 2</h1>" in home2 && "녹화 실패 1</span>" in home2 && "LLM 녹화: step 2 `Tap the &quot;구독&quot; button` — agent error: Error from client: OpenAILLMClient Status code: 500" in home2, home2.substringAfter("<header"))
        assertTrue("1/2 녹화됨" in home2)
        val sub2 = File(root, "site2/billing/subscribe.nosub.html").readText()
        assertTrue("녹화 실패</span>" in sub2 && "trace는 커밋본 그대로, 아래는 그 재생" in sub2)
        assertTrue("LLM 녹화: PASSED" in File(root, "site2/billing/coupon.member.html").readText())

        // built inside the run directory (what `simul run --runs` does): the scenario directory is the asset directory, the mp4 is not copied onto itself
        val inPlace = SitePages.build(File(runs, "2026-10-19"), File(runs, "2026-10-19"), KO)
        assertTrue(File(runs, "2026-10-19/index.html").isFile && File(runs, "2026-10-19/billing/coupon.member.html").isFile && File(runs, "2026-10-19/billing/coupon.member/steps/02.jpg").isFile)
        assertEquals(3, inPlace.pages.size)
    }

    /**
     * What `simul report` leaves of the LLM recording of one scenario under `<stamp>/record/`: steps up to [failedAt] passed,
     * that one failed after a tap (its before/after frames in screenshots/), the rest skipped.
     */
    @Test
    fun `a step that only looked stands under the step whose screen it read - no bar of its own, the video stops on what it saw`() {
        val t0 = 1_792_000_000_000L
        fun write(name: String, steps: List<StepReport>, layouts: Map<Int, List<dev.nate.uiagent.LogicalElement>>) {
            val dir = File(runs, "2026-12-05/list/$name").apply { mkdirs() }
            layouts.forEach { (n, els) -> LayoutJson.write(els, File(dir, "layout/0$n.json")) }
            File(dir, "replay.mp4").writeText("mp4")
            val r = ScenarioRunResult(name, StepStatus.PASSED, steps, null, 7000, startedAtMs = t0, reportDir = dir, video = VideoInfo(File(dir, "replay.mp4"), t0, 7000))
            ResultJson.write(r, "replay", ResultJson.Meta("list", name, null, "list/$name.md", name, null, "누르면 리스트로 보인다.", "2026-12-01", ResultJson.Env("5.14.1", "sdk_gphone64", "1.1.0", null), setup = ResultJson.Setup("app://list", false, null)), dir)
        }
        fun tap(n: Int, label: String, at: Long) = StepReport(n, "\"$label\"를 누른다", StepStatus.PASSED, "replay", emptyList(), emptyList(), null, 3000, emptyList(), startedMs = at, marks = listOf(ActionMark("tap", label, t0 + at + 1800)), layout = "layout/0$n.json")
        fun look(n: Int, label: String, at: Long, found: List<String> = listOf(label)) = StepReport(n, "\"$label\"가 보이는지 확인한다", StepStatus.PASSED, "replay", emptyList(), found, null, 1, emptyList(), startedMs = at, layout = "layout/0$n.json")
        val toList = el("리스트로 보기", bounds = Bounds(600, 300, 700, 400), center = Point(650, 350))
        val toGrid = el("그리드로 보기", bounds = Bounds(600, 300, 700, 400), center = Point(650, 350))
        write("toggle", listOf(tap(1, "리스트로 보기", 0), look(2, "그리드로 보기", 3000), tap(3, "그리드로 보기", 3001), look(4, "리스트로 보기", 6001)), mapOf(1 to listOf(toGrid), 2 to listOf(toGrid), 3 to listOf(toList), 4 to listOf(toList)))
        // nothing was done before it looked, and the page has no row for the launch (no events): it is a row, the next one under it
        val tab = el("보고싶어요", resourceId = "tab_wish", bounds = Bounds(240, 150, 480, 250), center = Point(360, 200)).copy(state = listOf("selected"))
        write("deeplink", listOf(look(1, "보고싶어요", 100, listOf("보고싶어요", "보고싶어요=selected")), look(2, "보고싶어요", 1200, listOf("tab_wish≠checked"))), mapOf(1 to listOf(tab), 2 to listOf(tab)))
        val site = File(root, "site/2026-12-05")
        SitePages.build(File(runs, "2026-12-05"), site, KO)

        val page = File(site, "list/toggle.html").readText()
        val first = page.substringAfter("<div class=\"step passed\" data-step=1 data-video-ms=0>").substringBefore("<div class=\"step passed\" data-step=3")
        assertTrue("→ 리스트로 보기 · evidence 없음 · 3.0s" in first, "the step that did something is the row, as it was")
        assertTrue("<div class=\"line sub\" data-step=2 data-video-ms=3000>" in first && "<div class=meta><button type=button class=ev>그리드로 보기</button></div>" in first, "what only looked is a line under it, with what it was held by — a chip to pick — and no time: $first")
        assertTrue("<div class=\"step passed\" data-step=2" !in page && "<div class=\"step passed\" data-step=4" !in page, "and not a row")
        val bar = page.substringAfter("<span class=segments>").substringBefore("</span>")
        assertTrue("data-step=1" in bar && "data-step=3" in bar && "data-step=2" !in bar && "data-step=4" !in bar, "the bar has a part a row: $bar")
        assertTrue("\"card\":1,\"look\":true,\"rides\":1,\"ev\":[\"그리드로 보기\"],\"boxes\":[{\"x0\":600,\"y0\":300,\"x1\":700,\"y1\":400,\"of\":[\"그리드로 보기\"]}]" in page,
            "the player is told where to stop and where the evidence is on that screen: " + page.substringAfter("const STEPS=").substringBefore(";(function"))
        assertTrue("\"n\":3" in page && "\"card\":3}" in page, "a step that did something plays as before")
        assertTrue("<div class=\"caption held\"></div>" in page && "스텝을 누르면 재생 · 화면만 본 스텝은 그 장면에서 멈춤" in page)

        val alone = File(site, "list/deeplink.html").readText()
        assertTrue("<div class=\"step passed\" data-step=1 data-video-ms=100>" in alone && "<div class=\"line sub\" data-step=2 data-video-ms=1200>" in alone, "with no step ahead of it, it is the row")
        assertTrue("\"card\":1,\"look\":true,\"ev\":[\"보고싶어요\",\"보고싶어요=selected\"],\"boxes\":[{\"x0\":240,\"y0\":150,\"x1\":480,\"y1\":250,\"of\":[\"보고싶어요\",\"보고싶어요=selected\"]}]" in alone,
            "one box an element, named by the most that is said of it: " + alone.substringAfter("const STEPS=").substringBefore(";(function"))
        assertTrue("\"ev\":[\"tab_wish≠checked\"],\"boxes\":[{\"x0\":240,\"y0\":150,\"x1\":480,\"y1\":250,\"of\":[\"tab_wish≠checked\"]}]" in alone,
            "a state turned off is at the element that is there without it: " + alone.substringAfter("const STEPS=").substringBefore(";(function"))
    }

    private fun recording(date: String, feature: String, name: String, failedAt: Int, total: Int, reason: String) {
        val dir = File(runs, "$date/record/$feature/$name").apply { mkdirs() }
        val t0 = 1_792_000_100_000L
        fun png(rel: String) = ImageIO.write(BufferedImage(72, 128, BufferedImage.TYPE_INT_RGB), "png", File(dir, rel).also { it.parentFile.mkdirs() })
        val steps = (1..total).map { n ->
            when {
                n < failedAt -> { png("steps/0$n.png"); StepReport(n, "Tap the \"btn$n\" button", StepStatus.PASSED, "llm", emptyList(), listOf("screen$n"), null, 3000, listOf("steps/0$n.png"), startedMs = (n - 1) * 3000L, marks = listOf(ActionMark("tap", "btn$n", t0 + (n - 1) * 3000L + 500))) }
                n == failedAt -> {
                    png("screenshots/step$n-1-tap-before.png"); png("screenshots/step$n-1-tap-after.png"); png("screenshots/step$n-2-scroll-after.png"); png("steps/0$n.png")
                    StepReport(n, "Tap the \"보고싶어요\" button :: \"다른 방법으로 계속하기\" is shown", StepStatus.FAILED, "llm", emptyList(), emptyList(), reason, 9000,
                        listOf("screenshots/step$n-1-tap-before.png", "screenshots/step$n-1-tap-after.png", "screenshots/step$n-2-scroll-after.png", "steps/0$n.png"),
                        screen = listOf("호프", "보고싶어요"), startedMs = (n - 1) * 3000L, expectedEvidence = listOf("다른 방법으로 계속하기"),
                        marks = listOf(ActionMark("tap", "보고싶어요", t0 + (n - 1) * 3000L + 700), ActionMark("scroll", "scroll@0", t0 + (n - 1) * 3000L + 4000)))
                }
                else -> StepReport(n, "Tap the \"btn$n\" button", StepStatus.SKIPPED, null, emptyList(), emptyList(), null, 0, emptyList())
            }
        }
        // within 2s of the step's last gesture (the scroll at +4000)
        File(dir, "logcat.txt").writeText("         ${(t0 + (failedAt - 1) * 3000L + 4500) / 1000}.000   672   833 E LoginSheet: not shown\n")
        // the recording is screen-recorded too; its mp4 started 1.5s before the scenario
        File(dir, "replay.mp4").writeText("mp4")
        val r = ScenarioRunResult(name, StepStatus.FAILED, steps, null, 12000, startedAtMs = t0, reportDir = dir, video = VideoInfo(File(dir, "replay.mp4"), t0 - 1500, 13500))
        ResultJson.write(r, "llm", ResultJson.Meta(feature, name, null, "$feature/$name.md", name, "nate", "", null, ResultJson.Env("4.21.0", "sdk", "1.0.1")), dir)
    }

    @Test
    fun `a failed recording is told by its own timeline - the replay of yesterday's trace, if any, folds under it`() {
        // run 39395891887: the LLM failed 7 recordings, nothing was committed, the replay skipped them (no trace) and
        // wrote no directory — and the index showed 7 passes and nothing else. And when a trace *was* committed, the page
        // showed yesterday's replay as if it were tonight's failure, with one frame of the recording.
        scenario("2026-10-20", "auth", "login", null, StepStatus.PASSED, listOf(screenA, screenBNew))
        val run = RunSummary("verify", "replay", "2026-10-20T02:10:00+09:00", 60_000L, "0.2.0", "4.21.0", "sdk", listOf(
            ScenarioOutcome("auth-login", "auth/login.md", emptyList(), "PASSED", "replay", 20_000, "auth/login", false, 2, 0, 0, null, null),
            ScenarioOutcome("auth-wish-wall", "auth/wish-wall.md", emptyList(), "SKIPPED", null, 0, null, false, 0, 0, 3, null, "no trace", description = "게스트가 보고싶어요를 누르면 로그인 시트가 뜬다."),
        ), app = "WatchaPlay")
        File(runs, "2026-10-20/run.json").writeText(RunSummaryJson.toJson(run).toString())
        recording("2026-10-20", "auth", "wish-wall", failedAt = 2, total = 3, reason = "criterion anchor not on screen: \"다른 방법으로 계속하기\"")
        recording("2026-10-20", "auth", "login", failedAt = 1, total = 2, reason = "agent error: Error from client: OpenAILLMClient Status code: 500")
        val rec = RunSummary("record", "llm", "2026-10-20T01:00:00+09:00", 20 * 60_000L, "0.2.0", "4.21.0", "sdk", listOf(
            ScenarioOutcome("auth-login", "auth/login.md", emptyList(), "FAILED", "llm", 4_000, "r1", false, 0, 1, 1, FailedStep(1, "Tap the \"btn1\" button", "agent error: Error from client: OpenAILLMClient Status code: 500", null), null),
            ScenarioOutcome("auth-wish-wall", "auth/wish-wall.md", emptyList(), "FAILED", "llm", 23_889, "r2", false, 1, 1, 1,
                FailedStep(2, "Tap the \"보고싶어요\" button", "criterion anchor not on screen: \"다른 방법으로 계속하기\"", ".simul/reports/20261020-0100/record/auth/wish-wall/steps/02.png", listOf("호프", "보고싶어요")), null),
        ), app = "WatchaPlay")
        File(runs, "2026-10-20/record.json").writeText(RunSummaryJson.toJson(rec).toString())

        val loaded = Site.load(File(runs, "2026-10-20"))
        assertEquals(listOf("auth/login", "auth/wish-wall"), loaded.results.map { it.id }, "the recordings under record/ are not replay rows")
        assertEquals(setOf("auth/login", "auth/wish-wall"), loaded.recordings.keys)
        val rows = Site.classify(loaded, ReportText.Ko.entry)
        assertEquals(listOf("auth/login" to Site.Kind.FAILED, "auth/wish-wall" to Site.Kind.FAILED), rows.map { it.id to it.kind })
        assertTrue(rows[1].recordFailed && !rows[1].replayed && rows[1].recordTimeline != null)
        assertEquals("step 2 `Tap the \"보고싶어요\" button` — criterion anchor not on screen: \"다른 방법으로 계속하기\"", rows[1].recordFailure)

        val built = SitePages.build(File(runs, "2026-10-20"), File(runs, "2026-10-20"), KO)
        assertEquals("실패 2 (녹화 실패 2) · 통과 0", built.counts())
        val home = File(runs, "2026-10-20/index.html").readText()
        val card = home.split("<article").first { "auth-wish-wall</a>" in it }.substringBefore("</article>")
        // the card is the recording: how far the agent got, the step it stopped on, the frame it stopped on; the replay is one dim line
        assertTrue("3스텝 중 2에서 멈춤" in card && "<i class=\"passed\" title=\"1." in card && "<i class=\"failed\" title=\"2." in card && "<i class=\"skipped\" title=\"3." in card, card)
        assertTrue("2. Tap the &quot;보고싶어요&quot; button" in card && "criterion anchor not on screen" in card && "재생 없음 · no trace" in card, card)
        assertTrue("src=\"auth/wish-wall/record/02.jpg\"" in card && File(runs, "2026-10-20/auth/wish-wall/record/02.jpg").isFile, card)
        assertTrue("2스텝 중 1에서 멈춤" in home && "커밋 trace 재생 · PASSED" in home, "login: recorded nothing, yesterday's trace still replays")

        val detail = File(runs, "2026-10-20/auth/wish-wall.html").readText()
        assertTrue("녹화 실패 · 2/3</span>" in detail && "오늘 녹화 (LLM)" in detail && "3스텝 중 2에서 멈춤" in detail, detail.substringAfter("<header"))
        // the timeline is the recording's: the passed step, the failed one expanded with what the agent did there, the rest skipped
        assertTrue("<div class=\"step passed\" data-step=1" in detail && "→ btn1 · + screen1 · 3.0s" in detail)
        assertTrue("<div class=\"step failed\" data-step=2" in detail && "→ scroll@0 · FAILED · criterion anchor not on screen" in detail)
        assertTrue("기대 (시나리오)" in detail && "+ 다른 방법으로 계속하기" in detail && "· 다른 방법으로 계속하기 없음" in detail && "· 호프" in detail)
        assertTrue("에이전트가 한 일" in detail && "tap 보고싶어요 → scroll scroll@0" in detail)
        assertTrue("src=\"wish-wall/record/02-1.jpg\"" in detail && "<figcaption>1 tap</figcaption>" in detail && "src=\"wish-wall/record/02-2.jpg\"" in detail && "<figcaption>2 scroll</figcaption>" in detail, "the frame after each action of the failed step")
        assertTrue(File(runs, "2026-10-20/auth/wish-wall/record/02-1.jpg").isFile)
        assertTrue("LoginSheet: not shown" in detail, "logcat from the recording's directory")
        assertTrue("<div class=\"step skipped\" data-step=3" in detail && "<i class=\"skipped\" data-step=3" in detail, "the skipped tail is on the timeline and the bar")
        assertTrue("<video src=\"../record/auth/wish-wall/replay.mp4\"" in detail && "0:00 / 0:13" in detail, "the player is the recording's own mp4, linked where it lies")
        assertTrue("data-step=2 data-video-ms=4500" in detail && "\"thumb\":\"wish-wall/record/02.jpg\"" in detail, "steps seek into it")
        assertTrue(!File(runs, "2026-10-20/auth/wish-wall/record/replay.mp4").exists(), "built in place: not copied")
        // built elsewhere, the mp4 is copied beside the page
        SitePages.build(File(runs, "2026-10-20"), File(root, "elsewhere"), KO)
        assertTrue(File(root, "elsewhere/auth/wish-wall/record/replay.mp4").isFile && "<video src=\"wish-wall/record/replay.mp4\"" in File(root, "elsewhere/auth/wish-wall.html").readText())
        assertTrue("커밋된 trace가 없어 재생하지 않음" in detail && "<details class=replaysec" !in detail)

        // a committed trace that still replays folds under the failed recording — static rows, not the player's
        val login = File(runs, "2026-10-20/auth/login.html").readText()
        assertTrue("녹화 실패 · 1/2</span>" in login && "<details class=replaysec><summary>커밋된 trace의 재생 · PASSED · 2/2" in login, login.substringAfter("<header"))
        assertTrue("<div class=\"step passed static\"><div class=line>" in login && "step passed\" data-step=1" !in login, "the replay's steps do not drive the player")
    }

    @Test
    fun `a scenario with sections counts as its sections - each a check with its sentence, the preparation none`() {
        val dir = File(runs, "2026-11-10/my-other/follow").apply { mkdirs() }
        fun st(n: Int, text: String, status: StepStatus, reason: String? = null) =
            StepReport(n, text, status, if (status == StepStatus.SKIPPED) null else "replay", emptyList(), emptyList(), reason, 500, emptyList(), startedMs = n * 1000L)
        val steps = listOf(
            st(1, "팔로우하고 있지 않으면 \"팔로우\"를 눌러 팔로우한다", StepStatus.PASSED),
            st(2, "\"팔로우 취소\"를 누른다", StepStatus.PASSED), st(3, "\"팔로우\"가 보이는지 확인한다", StepStatus.PASSED),
            st(4, "\"팔로우\"를 누른다", StepStatus.PASSED), st(5, "\"팔로우 취소\"가 보이는지 확인한다", StepStatus.FAILED, "replay broken: evidence not on screen: 팔로우 취소"),
            st(6, "\"팔로우 취소\"를 누른다", StepStatus.SKIPPED),
        )
        val sections = listOf(
            SectionReport("준비", "", StepStatus.PASSED, 1..1, preparation = true),
            SectionReport("팔로우 취소", "\"팔로우 취소\"를 누르면 \"팔로우\"로 바뀐다.", StepStatus.PASSED, 2..3),
            SectionReport("팔로우 추가", "팔로우하지 않은 유저를 팔로우할 수 있다.", StepStatus.FAILED, 4..5),
            SectionReport("다시 취소", "한 번 더 취소할 수 있다.", StepStatus.SKIPPED, 6..6),
        )
        val vid = VideoInfo(File(dir, "replay.mp4").apply { writeText("mp4") }, 1_794_000_000_000L - 2500, 9000)
        ResultJson.write(ScenarioRunResult("팔로우", StepStatus.FAILED, steps, null, 9000, startedAtMs = 1_794_000_000_000L, reportDir = dir, sections = sections, video = vid), "replay",
            ResultJson.Meta("my-other", "follow", null, "my-other/follow.md", "팔로우", null, "타인 프로필의 팔로우 버튼은 누를 때마다 바뀐다.", "2026-11-09",
                ResultJson.Env("6.4.0", "sdk", "1.1"), setup = ResultJson.Setup("app://users/42", false, "member")), dir)

        val row = Site.classify(Site.load(File(runs, "2026-11-10")), ReportText.Ko.entry).single()
        assertEquals(listOf("팔로우 취소" to "PASSED", "팔로우 추가" to "FAILED", "다시 취소" to "SKIPPED"), row.checks.map { it.title to it.status })
        assertEquals(listOf(2, 3), row.checks[0].steps.map { it.n })
        val screen = Site.screens(listOf(row)).single()
        assertEquals("app://users/42" to mapOf("member" to 1), screen.entries.single().let { it.entry to it.states })

        SitePages.build(File(runs, "2026-11-10"), File(runs, "2026-11-10"), KO)
        val home = File(runs, "2026-11-10/index.html").readText()
        assertTrue("확인 3개 중 1개 통과 · 시나리오 1 · 화면 1" in home, home.substringAfter("<header").substringBefore("</header>"))
        assertTrue("<span>›</span><span>팔로우 추가</span>" in home && "<div class=mono>2. <span class=q>&quot;팔로우 취소&quot;</span>가 보이는지 확인한다</div>" in home, "the failure names its section, the step by its number there")
        assertTrue("<b>팔로우 추가</b> 팔로우하지 않은 유저를 팔로우할 수 있다.<br><span class=reason>녹화 때 있던 것이 화면에 없음: 팔로우 취소</span>" in home)
        val spec = File(runs, "2026-11-10/my-other/_screen.html").readText()
        assertTrue("<p class=spd>타인 프로필의 팔로우 버튼은 누를 때마다 바뀐다.</p>" in spec && "<p class=prep>준비 · 팔로우하고 있지 않으면" in spec, spec.substringAfter("<section"))
        assertTrue("<li class=\"passed v\"><span class=q>&quot;팔로우&quot;</span>가 보이는지 확인한다</li>" in spec, "a passed check step is set apart from the steps that get there")
        assertTrue("<b class=fn><span class=no>1</span>팔로우 취소</b><span class=fs>&quot;팔로우 취소&quot;를 누르면 &quot;팔로우&quot;로 바뀐다." in spec, "a step's quotes are set apart, a sentence's are not")
        assertTrue("<details class=\"ft skipped\"><summary><i class=\"ic skipped\">–</i><b class=fn><span class=no>3</span>다시 취소</b>" in spec, "a section that was not reached is listed, not open")
        // a scenario of several checks is a group: its name and how its checks stand, then every check a line of its own
        val group = spec.substringAfter("<div class=\"grp failed\" id=\"").substringBefore("</div></details></div><span class=fm>")
        assertTrue("<span class=gt>확인 3 · <b class=bad>실패 1</b></span></div><p class=spd>" in group, group.take(500))
        assertEquals(listOf("1" to "팔로우 취소", "2" to "팔로우 추가", "3" to "다시 취소"),
            Regex("<summary><i class=\"ic [a-z]+\">.</i><b class=fn><span class=no>(\\d)</span>([^<]+)</b>").findAll(group).map { it.groupValues[1] to it.groupValues[2] }.toList(),
            "its checks, each to be read without opening the scenario, numbered in the order they run — the preparation is not one of them")
        assertTrue("fs titles" !in spec && "<span class=ckn>확인 " !in spec, "it is not folded into one line of titles")

        // the scenario's own page: its sections are one flow — a strip of them in the order they ran, each linking to
        // its block, and each block that ran saying where it started
        val page = File(runs, "2026-11-10/my-other/follow.html").readText()
        assertTrue("<nav class=flow aria-label=\"구간 흐름\"><a class=\"passed prep\" href=\"#sec-0\">준비<span>0.5s</span></a><i>→</i><a class=\"passed\" href=\"#sec-1\"><b>1</b>팔로우 취소<span>1.0s</span></a>" +
            "<i>→</i><a class=\"failed\" href=\"#sec-2\"><b>2</b>팔로우 추가<span>1.0s</span></a><i>→</i><a class=\"skipped\" href=\"#sec-3\"><b>3</b>다시 취소</a>" +
            "<button type=button class=\"btn chain\">▶ 이어 재생</button></nav>" in page, page.substringAfter("<nav class=flow").take(700))
        assertTrue("chainBtn=document.querySelector('button.chain')" in page, "with a recording the sections play through, one after the other")
        assertTrue("<details class=\"sec failed\" id=sec-2 data-scope open>" in page, "the strip's links land on the blocks")
        assertTrue("<div class=sfrom><code class=e>app://users/42</code>에서 시작</div>" in page, "the first section starts at the scenario's way in")
        assertTrue("<div class=sfrom>앱을 다시 열어 <code class=e>app://users/42</code>에서 시작 · 앞 구간이 바꾼 것은 그대로</div>" in page, "one after it opens the app again, on what the one before it left")
        assertEquals(2, Regex("<div class=sfrom>").findAll(page).count(), "the preparation and a section that did not run say nothing of a start")
    }

    @Test
    fun `report command writes the pages from --runs, in place by default, and --check fails on a failure`() {
        scenario("2026-10-19", "billing", "coupon", null, StepStatus.FAILED, listOf(screenA, screenB))
        assertEquals(1, reportCommand(listOf("--runs", "runs/app/2026-10-19", "--check"), root))
        assertTrue(File(root, "runs/app/2026-10-19/index.html").isFile && File(root, "runs/app/2026-10-19/billing/coupon.html").isFile)
        assertEquals(0, reportCommand(listOf("--runs", "runs/app/2026-10-19", "--out", "site/x"), root))
        assertTrue(File(root, "site/x/billing/coupon.html").isFile)
        assertEquals(2, reportCommand(listOf("--runs", "runs/app/2026-10-19", "--format", "slack", "--out", "x.json"), root), "no slack from a runs directory")
        assertEquals(2, reportCommand(listOf("--format", "html", "x.json"), root), "html needs --runs")
    }

    @Test
    fun `runs layout - one directory per scenario and state, replaced on rerun`() {
        val p = SimulProject(root.also { File(it, "app/src/simulTest/billing").mkdirs(); File(it, ".simul/config.yaml").apply { parentFile.mkdirs() }.writeText("app: com.x\n") })
        val md = File(p.scenariosDir, "billing/coupon.md").apply { writeText("---\nname: coupon\nstates: [member]\n---\n1. a\n") }
        val sc = ScenarioMd.parse(md).variants().single()
        val dir = ReportDirs.inRuns(File(root, "runs/x"), p, md, sc)
        assertEquals(File(root, "runs/x/billing/coupon.member"), dir)
        File(dir, "stale.txt").writeText("x")
        assertTrue(!File(ReportDirs.inRuns(File(root, "runs/x"), p, md, sc), "stale.txt").exists())
        val rootMd = File(p.scenariosDir, "smoke.md").apply { writeText("---\nname: smoke\n---\n1. a\n") }
        assertEquals(File(root, "runs/x/smoke"), ReportDirs.inRuns(File(root, "runs/x"), p, rootMd, ScenarioMd.parse(rootMd)))
    }

    @Test
    fun `whether a screen came back after a kill in the background is a line under its way in, and one that did not is on the first page`() {
        val day = File(runs, "2026-12-09")
        fun write(feature: String, restore: RestoreReport?, recorded: Boolean = false) {
            val dir = File(day, "$feature/_entry").apply { mkdirs() }
            val steps = listOf(StepReport(1, "작품 제목이 보이는지 확인한다", StepStatus.PASSED, "replay", emptyList(), listOf("content_title"), null, 500, emptyList(), startedMs = 1000))
            val video = if (recorded) VideoInfo(File(dir, "replay.mp4").apply { writeText("mp4") }, 1_796_000_000_500L, 8000) else null
            ResultJson.write(ScenarioRunResult("_entry", StepStatus.PASSED, steps, null, 9000, startedAtMs = 1_796_000_000_000L, reportDir = dir, restore = restore, video = video), "replay",
                ResultJson.Meta(feature, "_entry", null, "$feature/_entry.md", "_entry", null, "", "2026-12-09", ResultJson.Env("6.4.0", "sdk", "1.1"), setup = ResultJson.Setup("app://$feature", false, "member")), dir)
        }
        write("작품상세", RestoreReport(StepStatus.PASSED, null, 2000, 6500, listOf("content_title")), recorded = true)
        write("인물상세", RestoreReport(StepStatus.FAILED, "the screen did not come back: person_name not on screen", 2000, 14000, listOf("person_name"), listOf("person_name"), screen = listOf("홈", "검색")))
        write("검색", RestoreReport(StepStatus.UNVERIFIABLE, "its process was still running after `am kill` in the background (pid 4448)", 2000, 6000, listOf("search_field")))
        write("캘린더", null)

        val back = ResultJson.read(File(day, "인물상세/_entry/result.json"))!!.restore!!
        assertEquals("FAILED" to listOf("person_name"), back.status to back.missing)
        assertEquals(listOf("홈", "검색"), back.screen)
        assertEquals("NOT_TRIED", ResultJson.read(File(day, "검색/_entry/result.json"))!!.restore!!.status)
        assertNull(ResultJson.read(File(day, "캘린더/_entry/result.json"))!!.restore, "a result from before the check, or a recording")

        SitePages.build(day, day, KO)
        fun waysIn(screen: String) = File(day, "$screen/_screen.html").readText().substringAfter("<h3>들어오는 길").substringBefore("</section>")
        // a line under the way in, passed or failed, with a link to the check's own page
        assertTrue("<div class=\"in passed\"><i class=\"ic passed\">✓</i><span class=ip>종료 뒤 복구</span><span class=it>백그라운드에서 종료된 뒤 다시 열어도 이 화면으로 돌아온다 <a class=more href=\"../작품상세/_entry.restore.html\">스텝·영상 ›</a></span></div>" in waysIn("작품상세"), waysIn("작품상세"))
        waysIn("인물상세").let { failed ->
            assertTrue("<div class=\"in failed\">" in failed && "이 화면으로 돌아오지 않았다 — 화면에 없는 것: person_name" in failed && "_entry.restore.html" in failed, failed)
            assertTrue("<span class=ip>딥링크</span>" in failed && "<div class=\"in passed\">" in failed, "the way in itself passed: $failed")
        }
        waysIn("검색").let { notTried ->
            assertTrue("<div class=\"in skipped\">" in notTried && "해 보지 못함 — its process was still running" in notTried, notTried)
        }
        assertTrue("종료 뒤 복구" !in waysIn("캘린더"))

        // it is a check of its screen: counted with the screen's own, and a screen that did not come back is a failed screen
        fun tally(screen: String) = File(day, "$screen/_screen.html").readText().substringAfter("<h1>").substringAfter("<span class=dim>").substringBefore("</span>")
        assertTrue(tally("작품상세").startsWith("시나리오 0 · 확인 2 · 전부 통과"), tally("작품상세"))
        assertTrue(tally("인물상세").startsWith("시나리오 0 · 확인 2 · <b class=bad>실패 1</b>"), tally("인물상세"))
        assertTrue(tally("검색").startsWith("시나리오 0 · 확인 2 · 통과 1"), "not tried is a check that did not run: ${tally("검색")}")
        assertTrue(tally("캘린더").startsWith("시나리오 0 · 확인 1 · 전부 통과"), tally("캘린더"))
        val rows = Site.classify(Site.load(day), ReportText.Ko.entry)
        val screens = Site.screens(rows)
        assertEquals(Site.Kind.FAILED, screens.single { it.name == "인물상세" }.kind)
        assertEquals(Site.Kind.PASSED, screens.single { it.name == "검색" }.kind)
        assertEquals(Site.Kind.PASSED, rows.single { it.result.feature == "인물상세" }.kind, "the way in itself passed, and the scenarios that start from it are not held back")

        val home = File(day, "index.html").readText()
        assertTrue("<h1>복구 실패 1</h1>" in home, "every scenario passed and a screen did not come back: that is the run's verdict")
        assertTrue("확인 7개 중 5개 통과" in home, home.substringAfter("class=gsum>").take(120))
        val todo = home.substringAfter("봐야 할 것").substringBefore("</section>")
        assertTrue("복구 실패</span><a href=\"인물상세/_screen.html" in todo && "화면에 없는 것: person_name" in todo && "인물상세/_entry.restore.html" in todo, todo)
        assertTrue("작품상세" !in todo && "검색" !in todo, "a screen that came back, and one where it was not tried, are not there to look at")

        // the check's own page: the way in it follows, the kill, then whether the screen is back — in that order, with
        // an arrow between them; the way in's page keeps to the way in and links here
        val entryPage = File(day, "작품상세/_entry.html").readText()
        assertTrue("복구</span>" !in entryPage && "<a class=\"ckw passed\" href=\"../작품상세/_entry.restore.html\">" in entryPage, "the way in's page is the way in's")
        assertTrue("_entry.restore.html" !in File(day, "캘린더/_entry.html").readText() && !File(day, "캘린더/_entry.restore.html").exists())
        val page = File(day, "작품상세/_entry.restore.html").readText()
        assertTrue("<h1>종료 뒤 복구</h1><span class=\"chip passed\">PASSED</span>" in page, "named for what it is, not for the way in: ${page.substringAfter("<header>").take(200)}")
        assertTrue("<a href=\"../작품상세/_screen.html#_entry\">작품상세</a><span>/</span><b>종료 뒤 복구</b>" in page)
        val blocks = listOf("<a class=\"csrc plain\" href=\"../작품상세/_entry.html\"><span class=cgt>진입</span>", "<span class=cgt>프로세스 종료</span>", "<code>adb shell am kill</code>", "<div class=\"conn\" aria-hidden=false><span>최근 앱에서 다시 연다</span></div>", "<h2>복구</h2>", "<span class=kind>복구</span><div class=text><div class=mono>백그라운드에서 종료된 뒤 다시 열어도 이 화면으로 돌아온다</div><div class=meta>+ content_title · 6.5s")
        assertEquals(blocks.map { page.indexOf(it) }.sorted(), blocks.map { page.indexOf(it) }, "in order")
        assertTrue(blocks.all { it in page }, blocks.filterNot { it in page }.toString())
        assertTrue("\"n\":2,\"no\":1,\"total\":1" in page.substringAfter("const STEPS="), "the player counts it by itself")
        // the recording is played whole — the way in from its first step, then the kill and the return: the bar has the
        // way in's step ahead of the check's, nothing is cut out, and the check's row seeks to where it began
        page.substringAfter("<div class=player").substringBefore("</aside>").let { player ->
            assertTrue(player.startsWith("><div class=frame><video src="), "not a part of it: ${player.take(80)}")
            assertTrue(player.indexOf("data-step=1 ") in 0 until player.indexOf("data-step=2 "), player.substringAfter("<span class=segments>").take(300))
        }
        assertTrue("data-step=2 data-video-ms=1500>" in page, "the check's row goes to its own moment of the recording")
        // and it is where a scenario's recording is: the right column of the page, beside all three blocks
        assertTrue(page.indexOf("<div class=cols data-scope><section class=\"steps linked\"><a class=\"csrc plain\"") in 0 until page.indexOf("<aside class=replay>"), "the columns open above the way in's block")
        assertTrue(page.indexOf("<h2>복구</h2>") < page.indexOf("</section><aside class=replay>"), "the check is in the left column, under the kill")
        // without a recording there is one frame to show: the one the app came back on
        assertTrue("data-step=1 " !in File(day, "인물상세/_entry.restore.html").readText().substringAfter("<div class=player").substringBefore("</aside>"))
        File(day, "인물상세/_entry.restore.html").readText().let { failed ->
            assertTrue("<span class=\"chip failed\">복구 실패</span>" in failed)
            assertTrue("FAILED · 이 화면으로 돌아오지 않았다 — 화면에 없는 것: person_name" in failed)
            assertTrue("+ person_name" in failed && "· 홈" in failed, "expected, and what the app showed instead")
        }
        File(day, "검색/_entry.restore.html").readText().let { notTried ->
            assertTrue("<span class=\"chip setup\">해 보지 못함</span>" in notTried)
            assertTrue("<span class=reason>해 보지 못함 — its process was still running" in notTried, "why, at the kill")
            assertTrue("<aside class=replay>" !in notTried, "nothing to play")
        }
    }

    @Test
    fun `a check that mentions another screen shows on that screen's page too, and a screen's way in heads its page`() {
        val day = File(runs, "2026-11-12")
        fun st(n: Int, text: String, status: StepStatus, reason: String? = null) =
            StepReport(n, text, status, if (status == StepStatus.SKIPPED) null else "replay", emptyList(), emptyList(), reason, 500, emptyList(), startedMs = n * 1000L)
        fun write(feature: String, name: String, title: String, prose: String, setup: ResultJson.Setup, steps: List<StepReport>, sections: List<SectionReport> = emptyList(), mentions: List<String> = emptyList()) {
            val dir = File(day, "$feature/$name").apply { mkdirs() }
            val status = if (steps.any { it.status == StepStatus.FAILED }) StepStatus.FAILED else StepStatus.PASSED
            ResultJson.write(ScenarioRunResult(title, status, steps, null, 5000, startedAtMs = 1_794_000_000_000L, reportDir = dir, sections = sections), "replay",
                ResultJson.Meta(feature, name, null, "$feature/$name.md", title, null, prose, "2026-11-12", ResultJson.Env("6.4.0", "sdk", "1.1"), setup = setup, mentions = mentions), dir)
        }
        // 나의왓챠-활동: a way in with a step that moves; a scenario that starts from it and walks to 작품 상세
        write("나의왓챠-활동", "_entry", "_entry", "나의 왓챠에서 \"활동\" 탭을 누르면 열린다.", ResultJson.Setup("app://my", false, "member"),
            listOf(st(1, "\"활동\" 탭을 누른다", StepStatus.PASSED), st(2, "\"활동\" 탭이 selected 상태인지 확인한다", StepStatus.PASSED)))
        write("나의왓챠-활동", "posters", "포스터", "포스터를 누르면 그 작품의 @작품 상세로 간다.", ResultJson.Setup("app://my", false, "member", via = "나의왓챠-활동"),
            listOf(st(1, "\"재혼 황후\" 포스터를 누른다", StepStatus.PASSED)), mentions = listOf("작품 상세"))
        // 작품 상세: its address opens it. A comment is added, looked for on the activity tab — not there — and removed all the same.
        write("작품 상세", "_entry", "_entry", "", ResultJson.Setup("app://contents/1", false, "member"), listOf(st(1, "작품 제목이 보이는지 확인한다", StepStatus.PASSED)))
        write("작품 상세", "comment", "코멘트 추가와 삭제", "작품 상세에서 코멘트를 쓰고 지우기.", ResultJson.Setup("app://contents/1", false, "member", via = "작품 상세"),
            listOf(st(1, "\"등록\"을 누른다", StepStatus.PASSED), st(2, "\"방금 쓴 코멘트\"가 보이는지 확인한다", StepStatus.FAILED, "replay broken: evidence not on screen: 방금 쓴 코멘트"),
                st(3, "\"삭제\"를 누른다", StepStatus.PASSED)),
            listOf(SectionReport("추가", "코멘트를 써서 등록하면 보인다.", StepStatus.PASSED, 1..1),
                SectionReport("추가 뒤 활동 탭", "@나의왓챠-활동 코멘트 영역 맨 앞에 나온다.", StepStatus.FAILED, 2..2,
                    open = Scenario.Open(screen = "나의왓챠-활동", appState = "member-empty"), mentions = listOf("나의왓챠-활동")),
                SectionReport("삭제", "코멘트를 지우면 사라진다.", StepStatus.PASSED, 3..3)))
        // 검색: its way in failed, so its scenario was not run — one failure, not two
        write("검색", "_entry", "_entry", "", ResultJson.Setup("app://search", false, "member"), listOf(st(1, "\"검색\" 탭을 누른다", StepStatus.FAILED, "replay broken: evidence not on screen: 최근 검색어")))
        File(day, "run.json").writeText(RunSummaryJson.toJson(RunSummary("verify", "replay", "2026-11-12T02:10:00+09:00", 60_000L, "0.2.0", "6.4.0", "sdk", listOf(
            ScenarioOutcome("검색어 입력", "검색/query.md", emptyList(), "SKIPPED", null, 0, null, false, 0, 0, 2, null, "${Site.WAY_IN_FAILED} '검색' failed: step 1 — replay broken"),
        ), app = "Pedia")).toString())

        val rows = Site.classify(Site.load(day), ReportText.Ko.entry)
        val screens = Site.screens(rows)
        assertEquals(listOf("나의왓챠-활동" to "작품 상세" to false, "작품 상세" to "나의왓챠-활동" to true),
            Site.links(screens).map { it.from.name to it.to to it.look }.sortedBy { it.first.first }, "on foot it is a way there; opened at a place of its own, a look")
        assertTrue(rows.single { it.result.name == "query" }.waitsForEntry)

        SitePages.build(day, day, KO)
        val activity = File(day, "나의왓챠-활동/_screen.html").readText()
        assertTrue("<h3>들어오는 길</h3>" in activity && "<span class=ip>딥링크</span><span class=it>없음</span>" in activity, "a way in with a step that moves: the screen has no address of its own")
        assertTrue("<span class=ip>진입</span><span class=it><code class=e>app://my</code> 를 열고 <span class=q>&quot;활동&quot;</span> 탭을 누른다<span class=st2>이 화면의 시나리오 1개가 여기서 시작한다</span>" in activity,
            activity.substringAfter("들어오는 길").take(900))
        // the section that opened this screen to see the comment is this screen's check, counted here: a line of its
        // 변경 확인 — ahead of its own scenarios, by the screen and what was done there
        val seen = activity.substringAfter("<section class=\"blk chg\">").substringBefore("</section>")
        assertTrue("다른 화면의 변경 반영" !in activity && activity.indexOf("<section class=\"blk chg\">") in 0 until activity.indexOf("<h3>이 화면에서</h3>"), "ahead of the screen's own")
        assertTrue("<h3><span class=cgt>변경 확인</span><span class=hn>1 · <b class=bad>실패 1</b></span></h3>" in seen &&
            "<div class=\"in failed\"><i class=\"ic failed\">✕</i><a class=ip href=\"../작품 상세/comment.check1.html\" title=\"이 확인의 스텝과 영상\">작품 상세 › <b>추가</b></a>" +
            "<span class=it><b class=\"mn here\">나의왓챠-활동</b> 코멘트 영역 맨 앞에 나온다. <span class=to>member-empty 계정으로</span>" +
            "<br><span class=reason>녹화 때 있던 것이 화면에 없음: 방금 쓴 코멘트</span>" in seen, seen)
        val own = activity.substringAfter("<h3>이 화면에서</h3>")
        assertTrue("class=\"in failed\"" !in own && "코멘트 영역 맨 앞에" !in own, "and not among its own lines")
        assertTrue("시나리오 1 · 확인 3 · <b class=bad>실패 1</b>" in activity, "the failure is this screen's: what was changed did not show here")
        assertTrue("<b class=fn>포스터</b><span class=fs>포스터를 누르면 그 작품의 <a class=mn href=\"../작품 상세/_screen.html\">작품 상세</a>로 간다.</span><span class=ckn>1스텝</span>" in own, own.take(600))
        assertTrue("진입" !in own.substringBefore("<script>"), "the way in is not among the screen's scenarios")

        val content = File(day, "작품 상세/_screen.html").readText()
        assertTrue("<span class=ip>딥링크</span><span class=it><code class=e>app://contents/1</code><span class=st2>이 주소가 바로 연다</span><span class=st2>이 화면의 시나리오 1개가 여기서 시작한다</span>" in content,
            content.substringAfter("들어오는 길").take(600))
        assertTrue(">나의왓챠-활동 › 포스터</a>" in content && "다른 화면의 변경 반영" !in content, "a check that walked here is a way in")
        // where the scenario is written it is one line: what happens on that screen, in order, with the looks elsewhere as a
        // count between them — open, since a look failed
        assertTrue("<details class=\"ft chg passed\" id=\"comment\" open><summary><i class=\"ic passed\">✓</i><b class=fn>코멘트 추가와 삭제</b><span class=fs><span class=flw>" +
            "<span class=\"fla passed\">추가</span><i class=flr aria-hidden=true>→</i><span class=\"flm failed\">변경 확인 <b>1</b> · 실패 1</span><i class=flr aria-hidden=true>→</i><span class=\"fla passed\">삭제</span></span></span>" +
            "<span class=ckn>확인 2</span></summary>" in content, content.substringAfter("이 화면에서").take(700))
        assertTrue("추가 뒤 활동 탭" !in content && "<span class=no>1</span>추가</b>" in content && "<span class=no>2</span>삭제</b>" in content, "the look is read on the screen it looked at, and nowhere here")
        assertTrue("</details><div class=\"awy\"><span class=\"flm failed\">변경 확인 <b>1</b> · 실패 1</span><span class=awl><span class=\"failed\"><i class=\"ic failed\">✕</i><span><a href=\"../나의왓챠-활동/_screen.html\">나의왓챠-활동</a></span></span></span></div><details class=\"ft passed\">" in content,
            "opened: between its own two checks, where the look went — the failure is read there")
        assertTrue("시나리오 1 · 확인 3 · 전부 통과" in content, "its own checks: the way in and the two sections")

        val search = File(day, "검색/_screen.html").readText()
        assertTrue("시나리오 1개를 돌리지 못했다" in search && "<span class=ip>진입</span>" in search, search.substringAfter("들어오는 길").take(600))

        val home = File(day, "index.html").readText()
        assertTrue("<h1>실패 2</h1>" in home && "이 화면의 진입이 실패해 시나리오 1개를 돌리지 못했다." in home, "the way in and the look: the scenario that waited for the way in is not a third")
        assertTrue("안 돌림</span><a href=\"검색/_screen.html#query\"" !in home, "nor a line of its own")
        assertTrue("<span>추가 뒤 활동 탭</span><span class=to>→ 나의왓챠-활동</span>" in home)
        val line = home.split("<tbody").first { "나의왓챠-활동/_screen.html" in it }
        assertTrue("<code class=e>app://my</code> <span class=dim>→ 진입</span>" in line && "<td class=r>1 <b class=bad>· 실패 1</b></td><td class=r>1</td>" in line, line.take(900))
        assertTrue(line.startsWith(" class=\"g failed") && "<b class=\"bad\">2/3</b>" in line && "<tr class=\"sub failed\"" in line &&
            "<a href=\"작품 상세/comment.check1.html\">작품 상세 › 코멘트 추가와 삭제 › 추가 뒤 활동 탭</a>" in line, "the first page counts and lists the look under the screen it looked at: " + line.take(300))
        val steps = File(day, "작품 상세/comment.html").readText()
        assertTrue("@나의왓챠-활동" !in home && "@나의왓챠-활동" !in content && "@나의왓챠-활동" !in steps, "a mention reads as the screen's name wherever it is not a link")
        assertTrue("나의왓챠-활동 코멘트 영역 맨 앞에 나온다." in steps)
    }

    @Test
    fun `nested screens are read as they are laid out - parts down the page, tabs as tabs, opened screens on pages of their own`() {
        val day = File(runs, "2026-11-13")
        fun st(n: Int, text: String, status: StepStatus = StepStatus.PASSED, reason: String? = null) =
            StepReport(n, text, status, "replay", emptyList(), emptyList(), reason, 500, emptyList(), startedMs = n * 1000L)
        fun write(feature: String, name: String, title: String, prose: String, via: String?, steps: List<StepReport>, sections: List<SectionReport> = emptyList(),
                  mentions: List<String> = emptyList(), state: String = "member") {
            // what `나의 왓챠/_screen.md` says: a part, the row of tabs, a part under it — every result under the screen carries it
            val my = ScreenLayout(listOf(ScreenLayout.Slot(part = "프로필 헤더"), ScreenLayout.Slot(tabs = listOf("홈", "활동")), ScreenLayout.Slot(part = "하단 바")))
            val dir = File(day, "$feature/$name").apply { mkdirs() }
            val status = if (steps.any { it.status == StepStatus.FAILED }) StepStatus.FAILED else StepStatus.PASSED
            ResultJson.write(ScenarioRunResult(title, status, steps, null, 5000, startedAtMs = 1_794_000_000_000L, reportDir = dir, sections = sections), "replay",
                ResultJson.Meta(feature, name, null, "$feature/$name.md", title, null, prose, "2026-11-13", ResultJson.Env("6.4.0", "sdk", "1.1"),
                    setup = ResultJson.Setup("app://my", false, state, via = via), mentions = mentions,
                    screens = if (feature.startsWith("나의 왓챠")) mapOf("나의 왓챠" to my) else emptyMap()), dir)
        }
        // 나의 왓챠: its `_screen.md` says what it is made of, top to bottom
        write("나의 왓챠", "_entry", "_entry", "나의 왓챠 주소로 바로 열린다.", null, listOf(st(1, "\"프로필 수정\"이 보이는지 확인한다")))
        write("나의 왓챠", "tabs", "탭 이동", "누르면 그 탭(@나의 왓챠/활동)으로 바뀐다.", "나의 왓챠", listOf(st(1, "\"활동\" 탭을 누른다")), mentions = listOf("나의 왓챠/활동"))
        // a part: no way in of its own, it starts from the screen's
        write("나의 왓챠/프로필 헤더", "link", "링크 열기", "누르면 브라우저로 열린다.", "나의 왓챠", listOf(st(1, "링크를 누른다")))
        // two tabs, each with a scenario from a file of the same name; the second failed
        write("나의 왓챠/홈", "empty", "빈 계정", "안내 하나만 나온다.", "나의 왓챠", listOf(st(1, "안내가 보이는지 확인한다")), state = "member-empty")
        write("나의 왓챠/활동", "_entry", "_entry", "\"활동\" 탭을 누르면 열린다.", null, listOf(st(1, "\"활동\" 탭을 누른다")))
        write("나의 왓챠/활동", "empty", "빈 계정", "영역마다 안내가 나온다.", "나의 왓챠/활동",
            listOf(st(1, "안내가 보이는지 확인한다", StepStatus.FAILED, "replay broken: evidence not on screen: 안내")), state = "member-empty")
        // a screen that opens from it, and looks back at the part
        write("나의 왓챠/프로필 수정", "_entry", "_entry", "프로필 헤더의 \"프로필 수정\"을 누르면 열린다.", null, listOf(st(1, "\"프로필 수정\"을 누른다")))
        write("나의 왓챠/프로필 수정", "link", "링크", "맨 아래의 링크 입력칸.", "나의 왓챠/프로필 수정",
            listOf(st(1, "\"완료\"를 누른다"), st(2, "링크가 보이는지 확인한다")),
            listOf(SectionReport("저장", "완료하면 저장된다.", StepStatus.PASSED, 1..1),
                SectionReport("다시 들어와도 유지", "@나의 왓챠/프로필 헤더의 링크가 바뀌어 있다.", StepStatus.PASSED, 2..2,
                    open = Scenario.Open(screen = "나의 왓챠/프로필 헤더"), mentions = listOf("나의 왓챠/프로필 헤더"))))
        // a part drawn under the tabs; and a directory the line does not name, though it has no way in of its own
        write("나의 왓챠/하단 바", "nav", "하단 내비", "다른 탭으로 간다.", "나의 왓챠", listOf(st(1, "\"홈\"을 누른다")))
        write("나의 왓챠/설정", "open", "설정", "설정이 열린다.", "나의 왓챠", listOf(st(1, "\"설정\"을 누른다")))
        // a screen by itself, as before
        write("작품상세", "rating", "평가", "별을 누르면 저장된다.", null, listOf(st(1, "\"4점\"을 누른다")))

        val screens = Site.screens(Site.classify(Site.load(day), ReportText.Ko.entry))
        val by = screens.associateBy { it.feature }
        assertEquals(
            mapOf("나의 왓챠" to Site.Place.ROOT, "나의 왓챠/프로필 헤더" to Site.Place.PART, "나의 왓챠/홈" to Site.Place.TAB, "나의 왓챠/활동" to Site.Place.TAB,
                "나의 왓챠/하단 바" to Site.Place.PART, "나의 왓챠/프로필 수정" to Site.Place.OPENS, "나의 왓챠/설정" to Site.Place.OPENS, "작품상세" to Site.Place.ROOT),
            screens.associate { it.feature to it.place }, "named in the line, a part; in its bracketed row, a tab; not named, a screen that opens from it")
        assertEquals(listOf("프로필 헤더", listOf("홈", "활동"), "하단 바"), by.getValue("나의 왓챠").slots.map { it.part?.label ?: it.tabs.map { t -> t.label } }, "top to bottom as the line says")
        assertEquals(listOf("나의 왓챠", "나의 왓챠/설정", "나의 왓챠/프로필 수정", "작품상세"), Site.pages(screens).map { it.feature }, "the root with a failure in it first, then what opens from it")

        SitePages.build(day, day, KO)
        assertTrue(File(day, "나의 왓챠/프로필 수정/_screen.html").isFile && !File(day, "나의 왓챠/활동/_screen.html").exists() && !File(day, "나의 왓챠/프로필 헤더/_screen.html").exists(),
            "a part and a tab are read on the screen's page")
        val my = File(day, "나의 왓챠/_screen.html").readText()
        assertTrue("시나리오 5 · 확인 8 · <b class=bad>실패 1</b>" in my && " · 부분 2 · 탭 2 · 여기서 열리는 화면 2</span>" in my, my.substringAfter("<h1>").take(400))
        assertTrue("이 화면의 시나리오 5개가 여기서 시작한다" in my, "the parts', the first tab's and the unnamed screen's scenarios start from the screen's way in too")
        // drawn in the order the line gives: the part, the screen's own scenarios right above the tabs, the tabs, the part under them
        val order = listOf("id=\"s:프로필_헤더\"", "<h3>이 화면에서</h3>", "<section class=\"part tabpart\">", "id=\"s:하단_바\"", "<h3>여기서 열리는 화면</h3>").map { my.indexOf(it) }
        assertTrue(order.all { it > 0 } && order == order.sorted(), "$order")
        // the part, read as a screen is — with what another screen changed that shows on it
        val part = my.substringAfter("<section class=part id=\"s:프로필_헤더\">").substringBefore("<section class=\"part tabpart\">")
        assertTrue(part.startsWith("<div class=ph><h2>프로필 헤더</h2><span class=dim>시나리오 1 · 확인 2 · 전부 통과</span>") && "다른 화면의 변경 반영" !in part, part.take(600))
        assertTrue("class=pk>부분" !in my, "a part's band is its name alone: the panel says it is one")
        assertTrue("이 부분에서" !in my, "a part's own checks carry no heading: the band of its panel names the part")
        assertTrue("</div><section class=\"blk chg\"><h3><span class=cgt>변경 확인</span><span class=hn>1</span></h3><div class=ways><div class=\"in passed\"><i class=\"ic passed\">✓</i>" +
            "<a class=ip href=\"../나의 왓챠/프로필 수정/link.check1.html\" title=\"이 확인의 스텝과 영상\">프로필 수정 › <b>저장</b></a>" +
            "<span class=it><b class=\"mn here\">프로필 헤더</b>의 링크가 바뀌어 있다.</span></div></div></section><section class=blk><div class=fl><details" in part, "at the head of the part, ahead of its own: " + part.take(900))
        // the screen's own scenarios sit between its parts and its tabs; a mention of a tab goes to the tab
        val own = my.substringAfter("<h3>이 화면에서</h3>").substringBefore("<section class=\"part tabpart\">")
        assertTrue("<b class=fn>탭 이동</b><span class=fs>누르면 그 탭(<a class=mn href=\"../나의 왓챠/_screen.html#s:활동\">활동</a>)으로 바뀐다.</span>" in own, own.take(600))
        // the tabs: a row to click, the failed one open, a panel each
        val tabs = my.substringAfter("<section class=\"part tabpart\">")
        assertTrue("<span class=pk>탭</span><h2>홈 / 활동</h2>" in tabs)
        assertTrue("<button type=button role=tab class=\"passed\" id=\"tab-s:홈\" aria-controls=\"s:홈\" aria-selected=false><span class=tn>홈</span><span class=tc>1/1</span></button>" in tabs, tabs.take(700))
        assertTrue("<button type=button role=tab class=\"failed\" id=\"tab-s:활동\" aria-controls=\"s:활동\" aria-selected=true><span class=tn>활동</span><span class=tc>1/2</span></button>" in tabs)
        assertTrue("<div role=tabpanel id=\"s:홈\" aria-labelledby=\"tab-s:홈\" hidden>" in tabs && "<div role=tabpanel id=\"s:활동\" aria-labelledby=\"tab-s:활동\">" in tabs)
        assertTrue("id=\"홈/empty\"" in tabs && "id=\"활동/empty\"" in tabs && "<h3>이 탭에서</h3>" in tabs, "two scenarios from files of one name are two places on the page")
        assertTrue("나의 왓챠 › 탭 이동</a><span class=it>누르면 그 탭(<b class=\"mn here\">활동</b>)으로 바뀐다." in tabs.substringAfter("id=\"s:활동\""), "the walk to a tab is one of the tab's ways in")
        // the screen that opens from it: a card here, a page there
        assertTrue("<a class=\"oc passed\" href=\"../나의 왓챠/프로필 수정/_screen.html\"><i class=\"ic passed\">✓</i><b>프로필 수정</b><span class=\"c\">2/2</span>" +
            "<span class=oh>프로필 헤더의 &quot;프로필 수정&quot;을 누르면 열린다.</span><span class=on>링크</span></a>" in my.substringAfter("<h3>여기서 열리는 화면</h3>"), my.substringAfter("여기서 열리는 화면").take(700))
        // the list of screens: the roots, and under this one what is nested in it
        val nav = my.substringAfter("<nav class=snav").substringBefore("</nav>")
        assertTrue("<span class=nm>나의 왓챠</span><span class=\"c bad\">10/11</span></a><div class=kids><a class=\"k\" href=\"../나의 왓챠/_screen.html#s:프로필_헤더\"" in nav, nav.take(900))
        assertTrue("<div class=tg><span class=tgl>탭</span><a class=\"k tab\" href=\"../나의 왓챠/_screen.html#s:홈\"" in nav && "<a class=\"k open\" href=\"../나의 왓챠/프로필 수정/_screen.html\"" in nav)
        assertTrue(nav.indexOf("#s:프로필_헤더") < nav.indexOf("<div class=tg>") && nav.indexOf("<div class=tg>") < nav.indexOf("#s:하단_바"), "the list follows the same order")
        assertTrue("<span class=nm>작품상세</span><span class=\"c\">1/1</span></a></nav>" in my.substringAfter("<nav class=snav").substringBefore("<div class=doc>"), "another root's line is closed")

        val edit = File(day, "나의 왓챠/프로필 수정/_screen.html").readText()
        assertTrue("<a href=\"../../나의 왓챠/_screen.html\">나의 왓챠</a><span>/</span><b>프로필 수정</b></nav>" in edit, "the screens above it lead back")
        assertTrue("<a class=\"k open cur\" href=\"../../나의 왓챠/프로필 수정/_screen.html\"" in edit && "<h1>프로필 수정</h1>" in edit)
        assertTrue("다시 들어와도 유지" !in edit && "<span class=\"fla passed\">저장</span><i class=flr aria-hidden=true>→</i><span class=\"flm\">변경 확인 <b>1</b></span></span></span><span class=ckn>확인 1</span>" in edit, "the look at the part is read on the part")

        val home = File(day, "index.html").readText()
        assertTrue("화면 4 · 총 소요" in home, "a page is a screen: the root with its parts and tabs, and the one that opens from it")
        assertTrue("<a href=\"나의 왓챠/_screen.html#활동/empty\">나의 왓챠 › 활동</a><span>›</span><a class=title href=\"나의 왓챠/활동/empty.html\">빈 계정</a>" in home, home.substringAfter("봐야 할 것").take(900))
        val line = home.split("<tbody").first { "\"나의 왓챠/_screen.html\"" in it }
        assertTrue("<td class=r>5</td><td class=r><b class=\"bad\">7/8</b></td>" in line && "<span class=dim>활동 › </span><a href=\"나의 왓챠/활동/empty.html\">빈 계정</a>" in line, line.take(900))
        assertTrue("<td class=r>1</td><td class=r><span class=dim>–</span></td>" in line, "the look from the screen it opens is another page's; the walk between its own tabs is not counted as leaving")
        assertTrue("<span class=sub2>↳</span><a href=\"나의 왓챠/프로필 수정/_screen.html\">나의 왓챠 › 프로필 수정</a>" in home)
        val steps = File(day, "나의 왓챠/활동/empty.html").readText()
        assertTrue("<a href=\"../../나의 왓챠/_screen.html#활동/empty\">나의 왓챠 › 활동</a><span>/</span><b>empty</b>" in steps, "a scenario of a tab leads back to its line in the tab")
    }

    @Test
    fun `a screen's parts are drawn in the order its file gives, at any depth - and a mention of a part shows under that part`() {
        val day = File(runs, "2026-11-16")
        fun st(n: Int, text: String, status: StepStatus = StepStatus.PASSED, reason: String? = null) =
            StepReport(n, text, status, "replay", emptyList(), emptyList(), reason, 500, emptyList(), startedMs = n * 1000L)
        // what `활동/_screen.md` says: its components top to bottom — not in the order of their names; `코멘트` did not run tonight
        val layout = mapOf("활동" to ScreenLayout(listOf(ScreenLayout.Slot(part = "평가"), ScreenLayout.Slot(part = "재감상"), ScreenLayout.Slot(part = "코멘트"))))
        fun write(feature: String, name: String, title: String, prose: String, steps: List<StepReport>, sections: List<SectionReport> = emptyList(), mentions: List<String> = emptyList()) {
            val dir = File(day, "$feature/$name").apply { mkdirs() }
            val status = if (steps.any { it.status == StepStatus.FAILED }) StepStatus.FAILED else StepStatus.PASSED
            ResultJson.write(ScenarioRunResult(title, status, steps, null, 5000, startedAtMs = 1_794_000_000_000L, reportDir = dir, sections = sections), "replay",
                ResultJson.Meta(feature, name, null, "$feature/$name.md", title, null, prose, "2026-11-16", ResultJson.Env("6.4.0", "sdk", "1.1"),
                    setup = ResultJson.Setup("app://my", false, "member"), mentions = mentions, screens = if (feature.startsWith("활동")) layout else emptyMap()), dir)
        }
        // a component is a directory; what one does with it are scenarios of their own, each independent of the other
        write("활동/재감상", "포스터", "포스터", "누르면 그 작품의 상세로 간다.", listOf(st(1, "첫 번째 작품을 누른다")))
        write("활동/재감상", "헤더", "헤더", "누르면 여러 번 본 작품 목록으로 간다.", listOf(st(1, "\"재감상 전체 보기\"를 누른다", StepStatus.FAILED, "replay broken: evidence not on screen: 여러 번 본 작품")))
        write("활동/평가", "포스터", "포스터", "누르면 그 작품의 상세로 간다.", listOf(st(1, "첫 번째 작품을 누른다")))
        write("활동/평가", "헤더", "헤더", "누르면 평가함으로 간다.", listOf(st(1, "\"평가 전체 보기\"를 누른다")))
        // one that is about the whole screen, not a component of it
        write("활동", "back", "돌아오면 탭 유지", "뒤로 오면 이 탭이 그대로 열려 있다.", listOf(st(1, "뒤로 간다")))
        // another screen rates a title and opens this one to look: a flow, so one scenario of sections — its check names the component it shows in
        write("작품상세", "rating", "평가하고 지우기", "상단의 별점 바.", listOf(st(1, "\"4점\"을 누른다"), st(2, "\"치이카와\"가 보이는지 확인한다")),
            listOf(SectionReport("평가", "별을 누르면 저장된다.", StepStatus.PASSED, 1..1),
                SectionReport("평가 뒤 활동 탭", "@활동/평가 맨 앞에 나온다.", StepStatus.PASSED, 2..2, open = Scenario.Open(screen = "활동"), mentions = listOf("활동/평가"))))

        val screen = Site.screens(Site.classify(Site.load(day), ReportText.Ko.entry)).single { it.feature == "활동" }
        assertEquals(listOf("평가", "재감상"), screen.slots.map { it.part!!.label }, "as the line says, and only what ran")
        assertEquals(listOf(Site.Place.PART, Site.Place.PART), screen.children.map { it.place })

        SitePages.build(day, day, KO)
        assertTrue(!File(day, "활동/평가/_screen.html").exists(), "a part is read on its screen's page")
        val page = File(day, "활동/_screen.html").readText()
        assertTrue("시나리오 5 · 확인 6 · <b class=bad>실패 1</b>" in page && " · 부분 2</span>" in page, page.substringAfter("<h1>").take(300))
        val order = listOf("<section class=part id=\"s:평가\">", "<section class=part id=\"s:재감상\">", "<h3>이 화면에서</h3>").map { page.indexOf(it) }
        assertTrue(order.all { it > 0 } && order == order.sorted(), "the components in the line's order, then the screen's own scenarios: $order")
        val rated = page.substringAfter("<section class=part id=\"s:평가\">").substringBefore("<section class=part id=\"s:재감상\">")
        assertTrue(rated.startsWith("<div class=ph><h2>평가</h2><span class=dim>시나리오 2 · 확인 3 · 전부 통과</span>"), rated.take(300))
        // each thing one does with the component is a line of its own, by the name of its file
        assertTrue("id=\"평가/포스터\"><summary><i class=\"ic passed\">✓</i><b class=fn>포스터</b><span class=fs>누르면 그 작품의 상세로 간다.</span>" in rated &&
            "id=\"평가/헤더\"><summary><i class=\"ic passed\">✓</i><b class=fn>헤더</b>" in rated, rated.take(1200))
        // the look from the other screen is the component's check: a line of 변경 확인 at the head of the component it names
        assertTrue("<span class=cgt>변경 확인</span><span class=hn>1</span></h3><div class=ways><div class=\"in passed\"><i class=\"ic passed\">✓</i><a class=ip href=\"../작품상세/rating.check1.html\" title=\"이 확인의 스텝과 영상\">작품상세 › <b>평가</b></a>" +
            "<span class=it><b class=\"mn here\">평가</b> 맨 앞에 나온다.</span></div></div></section><section class=blk><div class=fl><details class=\"ft passed\" id=\"평가/포스터\">" in rated, rated.take(1500))
        assertTrue("blk chg" !in page.substringBefore("<section class=part id=\"s:평가\">").substringAfter("</nav>") && "blk chg" !in page.substringAfter("<section class=part id=\"s:재감상\">") && "평가 뒤 활동 탭" !in page.substringAfter("</nav>"),
            "nowhere else on the page, and by what was done rather than the name of the section that looked")
        val failed = page.substringAfter("<section class=part id=\"s:재감상\">")
        assertTrue("<details class=\"ft failed\" id=\"재감상/헤더\" open>" in failed && "녹화 때 있던 것이 화면에 없음: 여러 번 본 작품" in failed)
        assertTrue("<b class=fn>돌아오면 탭 유지</b>" in page.substringAfter("<h3>이 화면에서</h3>"))
        val content = File(day, "작품상세/_screen.html").readText()
        assertTrue("맨 앞에 나온다." !in content && "<details class=\"ft chg passed\" id=\"rating\"><summary>" in content && "<span class=\"fla passed\">평가</span><i class=flr aria-hidden=true>→</i><span class=\"flm\">변경 확인 <b>1</b></span></span>" in content, "where it is written, only the rating")
        val nav = page.substringAfter("<nav class=snav").substringBefore("<div class=doc>")
        assertTrue("<div class=kids><a class=\"k\" href=\"../활동/_screen.html#s:평가\"" in nav && nav.indexOf("#s:평가\"") < nav.indexOf("#s:재감상\""), nav.take(900))
        val home = File(day, "index.html").readText()
        assertTrue("<a href=\"활동/_screen.html#재감상/헤더\">활동 › 재감상</a><span>›</span><a class=title href=\"활동/재감상/헤더.html\">헤더</a>" in home, "a failure in a component leads to its line there")
        val line = home.split("<tbody").first { "\"활동/_screen.html\"" in it }
        assertTrue("</span></td><td class=r>1</td><td class=r><span class=dim>–</span></td>" in line, "a line about a component of the screen is a line about the screen: " + line.take(700))
    }

    @Test
    fun `the Firebase events a scenario sends stand beside it by the app's id for them, and the search finds the scenario by one`() {
        val day = File(runs, "2026-11-18")
        val t0 = 1_795_000_000_000L
        fun st(n: Int, text: String) = StepReport(n, text, StepStatus.PASSED, "replay", emptyList(), emptyList(), null, 500, emptyList(), startedMs = n * 1000L)
        fun fa(atMs: Long, origin: String, name: String, params: String) =
            "         ${(t0 + atMs) / 1000}.${(t0 + atMs) % 1000}  1566  1600 V FA-SVC  : Logging event: origin=$origin,name=$name,params=Bundle[{$params}]\n"
        fun write(feature: String, name: String, title: String, steps: List<StepReport>, logcat: String, sections: List<SectionReport> = emptyList()) {
            val dir = File(day, "$feature/$name").apply { mkdirs() }
            File(dir, "logcat.txt").writeText(logcat)
            ResultJson.write(ScenarioRunResult(title, StepStatus.PASSED, steps, null, 5000, startedAtMs = t0, reportDir = dir, sections = sections), "replay",
                ResultJson.Meta(feature, name, null, "$feature/$name.md", title, null, "설명.", "2026-11-18", ResultJson.Env("6.4.0", "sdk", "1.1"), setup = ResultJson.Setup("app://x", false, "member")), dir)
        }
        // the app's launch sends its screen's view (before the first step); the same id twice is one event; Firebase's own is not the app's
        write("알림", "읽기", "알림을 읽는다", listOf(st(1, "첫 번째 알림을 누른다"), st(2, "\"읽음\"이 보이는지 확인한다")),
            fa(200, "app", "w_view", "w_event_id=530, w_path=/notification, ga_screen_class(_sc)=MainNavActivity") +
                fa(1300, "app", "w_click", "w_path=/notification, w_event_id=5301") +
                fa(1400, "auto", "screen_view", "ga_event_id(_eid)=77, ga_screen_class(_sc)=MainNavActivity") +
                fa(2300, "app", "w_view", "w_event_id=530, w_path=/notification"))
        // an app that sends no id of its own: the event is known by its name
        write("알림", "설정", "알림을 끈다", listOf(st(1, "\"알림 받기\"를 누른다")), fa(1200, "app", "w_toggle", "w_on=false"))
        write("홈", "배너", "배너", listOf(st(1, "배너를 누른다"), st(2, "뒤로 간다")),
            fa(1100, "app", "w_exposed_cell", "w_event_id=115, w_cells={\"1\":3}") + fa(2100, "app", "w_view", "w_event_id=530, w_path=/notification"),
            listOf(SectionReport("누르기", "누르면 열린다.", StepStatus.PASSED, 1..1), SectionReport("돌아오기", "돌아온다.", StepStatus.PASSED, 2..2)))
        write("홈", "빈", "빈 홈", listOf(st(1, "아래로 내린다")), "")

        val rows = Site.classify(Site.load(day), ReportText.Ko.entry)
        fun fired(id: String) = rows.single { it.id == id }.events.map { Triple(it.key, it.name, it.count) }
        assertEquals(listOf(Triple("530", "w_view", 2), Triple("5301", "w_click", 1)), fired("알림/읽기"), "one per id, in the order first sent, the launch's among them")
        assertEquals(listOf(Triple("w_toggle", "w_toggle", 1)), fired("알림/설정"))
        assertEquals(emptyList(), fired("홈/빈"))

        SitePages.build(day, day, KO)
        val home = File(day, "index.html").readText()
        val read = home.split("<tr class=\"sub").first { "알림을 읽는다</a>" in it }
        // a row of the first page does not open, and says nothing of its events until the search finds it by one — the ids are there for that, each a link to the search for it; on the row, what the search finds it by
        assertTrue("<span class=\"evs fnd\" hidden><span class=evk>firebase</span>" +
            "<a class=evid href=\"index.html#q=530\" data-ev=\"530\" data-name=\"w_view\" title=\"w_view ×2\">530</a>" +
            "<a class=evid href=\"index.html#q=5301\" data-ev=\"5301\" data-name=\"w_click\" title=\"w_click\">5301</a></span>" in read, read)
        assertTrue("function evFind(s)" in home && "evFind(s);" in home && ".fnd .evid:not(.on){display:none}" in home, "the search shows the id it found, and that one alone")
        assertTrue("firebase <b>" !in home && "class=evt" !in home, "no count to click on a row")
        assertTrue("data-ev=\" 530 5301 \"" in read && "w_view w_click\"" in read.substringBefore("data-ev"), "an id is found whole — 530 is not 5301 — a name by a part of it: " + read.take(300))
        assertTrue("screen_view" !in read && ">77<" !in read, "Firebase's own events are not the app's")
        assertTrue("data-ev=\"w_toggle\" data-name=\"w_toggle\" title=\"w_toggle\">w_toggle</a>" in home, "without an id, the name")
        assertTrue("class=evs" !in home.split("<tr class=\"sub").first { "빈 홈</a>" in it }, "nothing sent, nothing beside it")
        assertTrue("placeholder=\"화면·시나리오·이벤트 id 찾기\"" in home && "location.hash" in home, "the search says so, and opens from the address the other pages link to")

        // the screen's page: a scenario's line is its sentence alone — what it sent is read where its steps are, under them once the line is opened, leading to the first page's search; its list of screens is found by the events too
        val alarm = File(day, "알림/_screen.html").readText()
        val line = alarm.substringAfter("id=\"읽기\"").substringBefore("</details>")
        assertTrue("<span class=fs>설명.</span>" in line && "class=evs" !in line.substringBefore("</summary>"), "the line: ${line.take(400)}")
        assertTrue("</ol><span class=evs><span class=evk>firebase</span><a class=evid href=\"../index.html#q=530\" data-ev=\"530\" data-name=\"w_view\" title=\"w_view ×2\">530</a>" +
            "<a class=evid href=\"../index.html#q=5301\"" in line, "opened, under its steps — the launch's among them: $line")
        assertTrue("function evFind(s)" in alarm && "d.open=true" in alarm, "and the search opens the line an id it finds is under")
        // a scenario of several checks: nothing under its heading — each check's steps with what they sent
        val banner = File(day, "홈/_screen.html").readText().substringAfter("id=\"배너\">").substringBefore("<span class=fm>")
        assertTrue("class=evs" !in banner.substringBefore("<div class=fl>"), "nothing under the heading: $banner")
        val (pressed, back) = banner.substringAfter("<div class=fl>").split("</details>").let { it[0] to it[1] }
        assertTrue("</ol><span class=evs><span class=evk>firebase</span><a class=evid href=\"../index.html#q=115\" data-ev=\"115\" data-name=\"w_exposed_cell\" title=\"w_exposed_cell\">115</a></span></div>" in pressed &&
            "q=530" !in pressed, "누르기 sent 115: $pressed")
        assertTrue("</ol><span class=evs><span class=evk>firebase</span><a class=evid href=\"../index.html#q=530\"" in back && "q=115" !in back, "돌아오기 sent 530: $back")
        val nav = alarm.substringAfter("<nav class=snav").substringBefore("<div class=doc>")
        assertTrue("data-ev=\" w_toggle 530 5301 \"" in nav && "data-ev=\" 115 530 \"" in nav, nav)
    }

    @Test
    fun `a screen in several modes - what differs between them heads its page as a table, and the page can be read in one mode`() {
        val day = File(runs, "2026-11-20")
        val layout = ScreenLayout(listOf(ScreenLayout.Slot(part = "상단 바"), ScreenLayout.Slot(part = "프로필 헤더"), ScreenLayout.Slot(tabs = listOf("취향 매칭", "홈", "좋아요"))), modes = listOf("본인", "타인"))
        fun write(feature: String, name: String, title: String, prose: String, mode: String?, ranIn: String?, failed: Boolean = false, checks: Int = 1) {
            val dir = File(day, "$feature/$name").apply { mkdirs() }
            val steps = (1..checks).map { n -> StepReport(n, if (SimulProject.isEntryStem(name)) "화면이 보이는지 확인한다" else "스텝 $n", if (failed) StepStatus.FAILED else StepStatus.PASSED, "replay", emptyList(), emptyList(), if (failed) "replay broken" else null, 500, emptyList(), startedMs = n * 1000L) }
            val sections = if (checks > 1) (1..checks).map { n -> SectionReport("확인 $n", "문장 $n.", StepStatus.PASSED, n..n) } else emptyList()
            ResultJson.write(ScenarioRunResult(title, if (failed) StepStatus.FAILED else StepStatus.PASSED, steps, null, 5000, startedAtMs = 1_795_000_000_000L, reportDir = dir, sections = sections), "replay",
                ResultJson.Meta(feature, name, null, "$feature/$name.md", title, null, prose, "2026-11-20", ResultJson.Env("6.5.0", "sdk", "1.1"),
                    setup = ResultJson.Setup(if (ranIn == "타인") "app://users/1" else "app://my", false, "member", via = if (SimulProject.isEntryStem(name)) null else "프로필", mode = ranIn),
                    screens = mapOf("프로필" to layout), screenMode = mode), dir)
        }
        // each mode's way in
        write("프로필", "_entry@본인", "프로필 본인 진입", "나의 왓챠 주소로 바로 열린다.", "본인", null)
        write("프로필", "_entry@타인", "프로필 타인 진입", "유저 주소로 바로 열린다.", "타인", null)
        // a part both modes have: what each alone has there
        write("프로필/상단 바", "알림@본인", "알림", "누르면 알림 화면으로 간다.", "본인", "본인")
        write("프로필/상단 바", "차단@타인", "차단", "더보기에서 차단한다.", "타인", "타인", checks = 3)
        // a part of common checks: run once, in the first mode
        write("프로필/프로필 헤더", "link", "링크 열기", "누르면 브라우저로 열린다.", null, "본인")
        write("프로필/프로필 헤더", "stats", "숫자", "세 숫자.", null, "본인", checks = 2)
        // a tab both modes have: one check written per mode, one common
        write("프로필/홈", "헤더@본인", "헤더", "하단 내비게이션의 캘린더로 간다.", "본인", "본인")
        write("프로필/홈", "헤더@타인", "헤더", "이 유저의 캘린더 탭으로 간다.", "타인", "타인", failed = true)
        write("프로필/홈", "card", "카드", "누르면 상세로 간다.", null, "본인")
        // a tab only one mode has: its way in is that mode's, and its scenarios say no mode of their own
        write("프로필/좋아요", "_entry@본인", "프로필 좋아요 본인 진입", "\"좋아요\" 탭을 누르면 열린다.", "본인", null)
        write("프로필/좋아요", "row", "행", "누르면 인물로 간다.", "본인", "본인")
        write("프로필/취향 매칭", "_entry@타인", "프로필 취향 매칭 타인 진입", "\"취향 매칭\" 탭을 누르면 열린다.", "타인", null)
        write("프로필/취향 매칭", "empty", "평가 부족", "안내로 바뀐다.", "타인", "타인")

        // another screen's check that opens this one to look: by the first mode unless its entry names another
        File(day, "작품상세/rating").apply { mkdirs() }.let { dir ->
            val steps = (1..5).map { n -> StepReport(n, "스텝 $n", StepStatus.PASSED, "replay", emptyList(), emptyList(), null, 500, emptyList(), startedMs = n * 1000L) }
            ResultJson.write(ScenarioRunResult("평가", StepStatus.PASSED, steps, null, 5000, startedAtMs = 1_795_000_000_000L, reportDir = dir, sections = listOf(
                SectionReport("평가", "별을 누르면 저장된다.", StepStatus.PASSED, 1..1),
                SectionReport("평가 뒤 홈", "@프로필/홈 맨 앞에 나온다.", StepStatus.PASSED, 2..2, open = Scenario.Open(screen = "프로필/홈"), mentions = listOf("프로필/홈")),
                SectionReport("남이 보면", "@프로필/홈 에도 나온다.", StepStatus.PASSED, 3..3, open = Scenario.Open(screen = "프로필/홈@타인"), mentions = listOf("프로필/홈")),
                SectionReport("평가 뒤 알림", "@프로필/상단 바 알림에 점이 붙는다.", StepStatus.PASSED, 4..4, open = Scenario.Open(screen = "프로필"), mentions = listOf("프로필/상단 바")),
                SectionReport("평가 뒤 숫자", "@프로필/프로필 헤더 숫자가 는다.", StepStatus.PASSED, 5..5, open = Scenario.Open(deeplink = "app://users/1"), mentions = listOf("프로필/프로필 헤더")))), "replay",
                ResultJson.Meta("작품상세", "rating", null, "작품상세/rating.md", "평가", null, "작품의 별점.", "2026-11-20", ResultJson.Env("6.5.0", "sdk", "1.1"),
                    setup = ResultJson.Setup("app://contents/1", false, "member")), dir)
        }

        val read = ResultJson.read(File(day, "프로필/홈/헤더@타인/result.json"))!!
        assertEquals(listOf("타인", "타인", listOf("본인", "타인")), listOf(read.screenMode, read.setup?.mode, read.screens.getValue("프로필").modes), "a result says the mode it is of, the one it ran in, and its screen's")

        val screens = Site.screens(Site.classify(Site.load(day), ReportText.Ko.entry))
        val by = screens.associateBy { it.feature }
        assertEquals(listOf("본인", "타인"), by.getValue("프로필/홈").modes, "a tab of a screen with modes is in those modes")
        assertEquals(listOf("_entry@본인", "_entry@타인"), by.getValue("프로필").ways.map { it.result.name }, "a way in per mode, in the modes' order")
        assertEquals(mapOf("프로필" to null, "프로필/상단 바" to null, "프로필/프로필 헤더" to null, "프로필/홈" to null, "프로필/좋아요" to "본인", "프로필/취향 매칭" to "타인"),
            screens.filter { it.feature.startsWith("프로필") }.associate { it.feature to it.only }, "a place is one mode's by its way in, not by the files that happen to be in it")
        // a scenario that was not run left no result to say its mode: the place it is in is still that one mode's
        File(day, "run.json").let { summary ->
            summary.writeText(RunSummaryJson.toJson(RunSummary("verify", "replay", "2026-11-20T02:10:00+09:00", 60_000L, "0.2.0", "6.5.0", "sdk", listOf(
                ScenarioOutcome("카드", "프로필/좋아요/card.md", emptyList(), "SKIPPED", null, 0, null, false, 0, 0, 2, null, "not run — it starts after '좋아요 누르고 취소', which did not pass"),
            ), app = "app")).toString())
            val its = Site.screens(Site.classify(Site.load(day), ReportText.Ko.entry)).single { it.feature == "프로필/좋아요" }
            assertEquals(listOf("_entry@본인", "card", "row") to "본인", its.rows.map { it.result.name } to its.only)
            summary.delete()
        }

        SitePages.build(day, day, KO)
        val page = File(day, "프로필/_screen.html").readText()
        // the head: the switch, the counts, what an unmarked line is
        assertTrue("<div class=doc data-mode=all>" in page)
        assertTrue("<button type=button data-set=all aria-pressed=true>전체</button><button type=button data-set=0 aria-pressed=false>본인</button><button type=button data-set=1 aria-pressed=false>타인</button>" in page)
        assertTrue("<span class=sum>모드 공통 <b>5</b></span><span class=\"sum m0\">본인에서만 <b>5</b></span><span class=\"sum m1\">타인에서만 <b>6</b></span>" in page, page.substringAfter("class=sums").take(400))
        assertTrue("표시가 없는 줄은 모드와 상관없이 같은 동작입니다." in page && "에서 돌린 결과" !in page, "a common line says nothing of modes")

        // the table, ahead of the page and in its order: a check of one mode, a check written per mode, a place of one mode
        val table = page.substringAfter("<h3>모드별 차이</h3>").substringBefore("</table>")
        assertTrue(page.indexOf("<h3>모드별 차이</h3>") < page.indexOf("<h3>들어오는 길</h3>"), "it heads the page")
        assertTrue("<details class=mdf><summary><h3>모드별 차이</h3><span class=hn>5곳</span></summary><div class=dw><table class=diff>" in page, "folded until asked for: one line that says how many places differ")
        val lines = table.substringAfter("<tbody>").split("<tr>").drop(1)
        assertEquals(listOf("상단 바|알림", "상단 바|차단", "탭|취향 매칭", "홈|헤더", "탭|좋아요"),
            lines.map { it.substringAfter("<span class=pl>").substringBefore("</span>") + "|" + it.substringAfter("class=dn").substringAfter(">").substringBefore("</a>") })
        assertTrue("<td class=\"dc dc0\"><span class=dl><i class=\"ic passed\">✓</i><span>누르면 알림 화면으로 간다.</span></span></td><td class=\"dc dc1\"><span class=no0>—</span></td>" in lines[0], lines[0])
        assertTrue("<span>더보기에서 차단한다. <span class=dk>확인 3</span></span>" in lines[1], "a scenario of several checks says how many")
        assertTrue("<a class=dn href=\"#홈/헤더@본인\">헤더</a>" in lines[3] && "<i class=\"ic passed\">✓</i><span>하단 내비게이션의 캘린더로 간다.</span>" in lines[3] &&
            "<td class=\"dc dc1\"><span class=dl><i class=\"ic failed\">✕</i><span>이 유저의 캘린더 탭으로 간다.</span></span></td>" in lines[3], "the files of one name are one line, each mode's cell its sentence and how it went: ${lines[3]}")
        assertTrue("<a class=dn href=\"#s:좋아요\">좋아요</a>" in lines[4] && "<td class=\"dc dc0\"><span class=dl><i class=\"ic passed\">✓</i><span>행</span></span></td><td class=\"dc dc1\"><span class=no0>—</span></td>" in lines[4], lines[4])
        assertTrue("이 표에 없는 확인 5개는 모드마다 같습니다." in page)

        // the page itself: each way in, and every line of one mode marked and hidden in the other
        assertTrue("<div class=\"in passed\" data-m=0><i class=\"ic passed\">✓</i><span class=ip><i class=\"mc m0\">본인</i>딥링크</span><span class=it><code class=e>app://my</code>" in page, page.substringAfter("<h3>들어오는 길</h3>").take(600))
        assertTrue("<div class=\"in passed\" data-m=1><i class=\"ic passed\">✓</i><span class=ip><i class=\"mc m1\">타인</i>딥링크</span>" in page)
        // what one mode alone has is under a heading that names the mode, hidden with its lines — which do not name it again; the heading counts the place's own
        assertTrue("<div class=gb data-m=0><div class=gl><i class=\"mc m0\">본인만</i><span class=gn>1</span></div><details class=\"ft passed\" id=\"상단_바/알림@본인\" data-m=0><summary><i class=\"ic passed\">✓</i><b class=fn>알림</b><span class=fs>누르면 알림 화면으로 간다." in page, page.substringAfter("id=\"s:상단_바\"").take(700))
        assertTrue("<div class=gb data-m=1><div class=gl><i class=\"mc m1\">타인만</i><span class=gn>1</span></div><div class=\"grp passed\" id=\"상단_바/차단@타인\" data-m=1><div class=gh><i class=\"ic passed\">✓</i><b class=fn>차단</b><span class=gt>" in page)
        // a place of common checks only has no heading; one with more has one over each kind
        assertTrue("class=gl" !in page.substringAfter("id=\"s:프로필_헤더\"").substringBefore("</section></section>"), "nothing is said of modes where nothing differs")
        assertTrue("<div class=gb><div class=gl>공통<span class=gn>1</span></div><details class=\"ft passed\" id=\"홈/card\">" in page && "<div class=gb><div class=gl>모드마다 다르게<span class=gn>1</span></div><details class=\"ft passed lead\" id=\"홈/헤더@본인\" data-m=0>" in page, page.substringAfter("id=\"s:홈\"").take(900))
        assertTrue("id=\"프로필_헤더/link\"><summary>" in page, "a common line carries no mark")
        // a tab only one mode has: marked on the tab, hidden with it, and its lines say nothing more
        assertTrue("aria-controls=\"s:좋아요\" aria-selected=false data-m=0><span class=tn>좋아요</span><i class=\"mc m0\">본인만</i><span class=tc>2/2</span></button>" in page, page.substringAfter("role=tablist").take(900))
        assertTrue("<div role=tabpanel id=\"s:취향_매칭\" aria-labelledby=\"tab-s:취향_매칭\" data-m=1 hidden>" in page || "<div role=tabpanel id=\"s:취향_매칭\" aria-labelledby=\"tab-s:취향_매칭\" data-m=1>" in page)
        assertTrue("id=\"좋아요/row\" data-m=0><summary><i class=\"ic passed\">✓</i><b class=fn>행</b><span class=fs>누르면 인물로 간다." in page)
        assertTrue("id=\"상단_바\" data-m" !in page, "a part both modes have is not one mode's")
        // what another screen changed that shows here is this place's check: a line of 변경 확인 at the head of the place,
        // by the screen and what was done there. One seen in one mode says the mode and goes when the page shows
        // another — the block with it, where every line is that mode's
        fun after(section: Int) = "<a class=ip href=\"../작품상세/rating.check$section.html\" title=\"이 확인의 스텝과 영상\">작품상세 › <b>평가</b></a><span class=it>"
        val home = page.substringAfter("id=\"s:홈\"").substringBefore("role=tabpanel")
        assertTrue("<section class=\"blk chg\"><h3><span class=cgt>변경 확인</span><span class=hn>2</span></h3><div class=ways>" +
            "<div class=\"in passed\" data-m=0><i class=\"ic passed\">✓</i>${after(1)}<i class=\"mc m0\">본인</i><b class=\"mn here\">홈</b> 맨 앞에 나온다.</span></div>" +
            "<div class=\"in passed\" data-m=1><i class=\"ic passed\">✓</i>${after(2)}<i class=\"mc m1\">타인</i><b class=\"mn here\">홈</b> 에도 나온다.</span></div></div></section>" in home, "its entry names the other mode: $home")
        assertTrue(home.indexOf("blk chg") in 0 until home.indexOf("<div class=fl>") && "평가 뒤 홈" !in home && "남이 보면" !in home, "ahead of the place's own, and not by the name of the section that looked")
        val bar = page.substringAfter("id=\"s:상단_바\"").substringBefore("<section class=part")
        assertTrue("<section class=\"blk chg\" data-m=0><h3><span class=cgt>변경 확인</span><span class=hn>1</span></h3><div class=ways><div class=\"in passed\" data-m=0><i class=\"ic passed\">✓</i>${after(3)}<i class=\"mc m0\">본인</i><b class=\"mn here\">상단 바</b> 알림에 점이 붙는다.</span></div></div></section>" in bar, bar)
        // seen in no one mode: the line says none and stays in every mode
        val header = page.substringAfter("id=\"s:프로필_헤더\"").substringBefore("</section></section>")
        assertTrue("다른 화면의 변경 반영" !in page && "<section class=\"blk chg\"><h3><span class=cgt>변경 확인</span><span class=hn>1</span></h3><div class=ways><div class=\"in passed\"><i class=\"ic passed\">✓</i>${after(4)}<b class=\"mn here\">프로필 헤더</b> 숫자가 는다.</span></div></div></section>" in header, header.take(900))
        // where it is written, the scenario is what happens on that screen
        val rating = File(day, "작품상세/_screen.html").readText()
        assertTrue("<span class=\"fla passed\">평가</span><i class=flr aria-hidden=true>→</i><span class=\"flm\">변경 확인 <b>4</b></span></span></span><span class=ckn>확인 1</span>" in rating && "평가 뒤 홈" !in rating && "남이 보면" !in rating, rating.substringAfter("이 화면에서").take(600))

        // a screen without modes is as it was
        write("인물상세", "like", "좋아요", "누르면 좋아요가 된다.", null, null)
        File(day, "인물상세/like/result.json").let { f -> f.writeText(f.readText().replace(Regex("\"modes\"[^}]*\\},\\s*"), "").replace(Regex("\"screens\"[^}]*\\},\\s*"), "")) }
        SitePages.build(day, day, KO)
        val plain = File(day, "인물상세/_screen.html").readText()
        assertTrue("<div class=doc>" in plain && "모드별 차이" !in plain && "class=seg" !in plain.substringAfter("</style>"))
    }

    @Test
    fun `a place of a screen with modes lists what the modes share, then what each does its own way, then what one alone has`() {
        val day = File(runs, "2026-11-28")
        val layout = ScreenLayout(listOf(ScreenLayout.Slot(part = "상단 바")), modes = listOf("본인", "타인"))
        fun write(feature: String, name: String, mode: String?, state: String = "member") {
            val dir = File(day, "$feature/$name").apply { mkdirs() }
            val steps = listOf(StepReport(1, "스텝", StepStatus.PASSED, "replay", emptyList(), emptyList(), null, 500, emptyList(), startedMs = 1000L))
            ResultJson.write(ScenarioRunResult(Modes.base(name), StepStatus.PASSED, steps, null, 5000, startedAtMs = 1_795_000_000_000L, reportDir = dir), "replay",
                ResultJson.Meta(feature, name, null, "$feature/$name.md", Modes.base(name), null, "$name 의 문장.", "2026-11-28", ResultJson.Env("6.5.0", "sdk", "1.1"),
                    setup = ResultJson.Setup("app://my", false, state, via = if (SimulProject.isEntryStem(name)) null else "프로필", mode = mode ?: "본인"),
                    screens = mapOf("프로필" to layout), screenMode = mode), dir)
        }
        write("프로필", "_entry@본인", "본인")
        write("프로필", "_entry@타인", "타인")
        // by file name these come 공유, 뒤로가기@타인, 설정@본인, 알림@본인, 제목@본인, 제목@타인, 차단@타인, 홈으로
        listOf("뒤로가기@타인", "설정@본인", "알림@본인", "제목@본인", "제목@타인", "차단@타인").forEach { write("프로필/상단 바", it, it.substringAfter('@')) }
        listOf("공유", "홈으로").forEach { write("프로필/상단 바", it, null) }
        // another account's block is ordered by itself, and a name both modes have is one both have wherever its files run
        write("프로필/상단 바", "빈 계정@타인", "타인", state = "member-empty")
        write("프로필/상단 바", "빈 계정@본인", "본인", state = "member-empty")
        write("프로필/상단 바", "가입 전@타인", "타인", state = "member-empty")

        val bar = Site.screens(Site.classify(Site.load(day), ReportText.Ko.entry)).single { it.feature == "프로필/상단 바" }
        val main = bar.scenarios.filter { it.result.setup?.appState == "member" }
        assertEquals(listOf("공유", "홈으로", "제목@본인", "제목@타인", "설정@본인", "알림@본인", "뒤로가기@타인", "차단@타인"),
            Site.byMode(Site.lines(main), bar.modes, bar.scenarios).map { it[0].result.name })
        assertEquals(main.map { it.result.name }, Site.byMode(Site.lines(main), emptyList()).map { it[0].result.name }, "a screen without modes is as it was")

        SitePages.build(day, day, KO)
        val page = File(day, "프로필/_screen.html").readText()
        val part = page.substringAfter("id=\"s:상단_바\"")
        assertEquals(listOf("공유", "홈으로", "제목@본인", "제목@타인", "설정@본인", "알림@본인", "뒤로가기@타인", "차단@타인", "빈 계정@본인", "빈 계정@타인", "가입 전@타인"),
            Regex("<details class=\"ft [^\"]*\" id=\"상단_바/([^\"]+)\"").findAll(part).map { it.groupValues[1] }.toList())
        assertTrue("<details class=\"ft passed lead\" id=\"상단_바/제목@본인\" data-m=0>" in part && "<details class=\"ft passed cont\" id=\"상단_바/제목@타인\" data-m=1>" in part, "the files of one name still read as one")
        // each kind under its heading, in that order: the files of one name count once, and another account's block has its own
        assertEquals(listOf("공통 2", "모드마다 다르게 1", "본인만 2", "타인만 2", "모드마다 다르게 1", "타인만 1"),
            Regex("<div class=gl>(.*?)<span class=gn>(\\d+)</span>").findAll(part).map { it.groupValues[1].replace(Regex("<[^>]+>"), "") + " " + it.groupValues[2] }.toList())
        assertEquals(listOf(null to false, null to true, "본인" to false, "타인" to false),
            Site.bunches(Site.lines(main), bar.modes, bar.scenarios).map { it.mode to it.differs })
        // the table of what differs follows the same order — over the place's accounts together, which it does not tell apart
        val table = page.substringAfter("<h3>모드별 차이</h3>").substringBefore("</table>")
        assertEquals(listOf("빈 계정", "제목", "설정", "알림", "가입 전", "뒤로가기", "차단"),
            table.substringAfter("<tbody>").split("<tr>").drop(1).map { it.substringAfter("class=dn").substringAfter(">").substringBefore("</a>") })
    }

    @Test
    fun `the same behaviour on each mode's data is one line with what it was run on, and a check written per mode reads under one name`() {
        val day = File(runs, "2026-11-24")
        val layout = ScreenLayout(listOf(ScreenLayout.Slot(part = "프로필 헤더"), ScreenLayout.Slot(tabs = listOf("홈"))), modes = listOf("본인", "타인"))
        val owner = mapOf("본인" to "구름", "타인" to "WATCHA")
        // [each]: one of the runs of a file that runs in each mode, the one in that mode
        fun write(feature: String, name: String, title: String, prose: String, mode: String?, ranIn: String, each: Boolean = false, failed: Boolean = false) {
            val dir = File(day, "$feature/$name" + if (each) ".$ranIn" else "").apply { mkdirs() }
            val text = if (SimulProject.isEntryStem(name)) "화면이 보이는지 확인한다" else if (each) "\"${owner[ranIn]}님의 팔로워\"가 보이는지 확인한다" else "스텝"
            val steps = listOf(StepReport(1, text, if (failed) StepStatus.FAILED else StepStatus.PASSED, "replay", emptyList(), emptyList(), if (failed) "replay broken" else null, 500, emptyList(), startedMs = 1000L))
            ResultJson.write(ScenarioRunResult(title, if (failed) StepStatus.FAILED else StepStatus.PASSED, steps, null, 5000, startedAtMs = 1_795_000_000_000L, reportDir = dir), "replay",
                ResultJson.Meta(feature, name, if (each) ranIn else null, "$feature/$name.md", title, null, prose, "2026-11-24", ResultJson.Env("6.5.0", "sdk", "1.1"),
                    setup = ResultJson.Setup(if (ranIn == "타인") "app://users/1" else "app://my", false, "member", via = if (SimulProject.isEntryStem(name)) null else "프로필", mode = ranIn),
                    screens = mapOf("프로필" to layout), screenMode = if (each) ranIn else mode,
                    modeData = if (each) mapOf("주인" to owner.getValue(ranIn)) else emptyMap(), perMode = each), dir)
        }
        write("프로필", "_entry@본인", "프로필 본인 진입", "나의 왓챠 주소로 바로 열린다.", "본인", "본인")
        write("프로필", "_entry@타인", "프로필 타인 진입", "유저 주소로 바로 열린다.", "타인", "타인")
        write("프로필/프로필 헤더", "소개", "소개", "소개 글은 \"더보기\"로 펼친다.", null, "본인")
        write("프로필/프로필 헤더", "팔로워 목록", "팔로워 목록", "누르면 주인의 팔로워 목록으로 간다.", null, "본인", each = true)
        write("프로필/프로필 헤더", "팔로워 목록", "팔로워 목록", "누르면 주인의 팔로워 목록으로 간다.", null, "타인", each = true, failed = true)
        write("프로필/프로필 헤더", "팔로우@타인", "팔로우", "프로필의 팔로우 버튼.", "타인", "타인")
        write("프로필/홈", "헤더@본인", "헤더", "하단 내비게이션의 캘린더로 간다.", "본인", "본인")
        write("프로필/홈", "헤더@타인", "헤더", "이 프로필의 캘린더 탭으로 간다.", "타인", "타인")

        val read = ResultJson.read(File(day, "프로필/프로필 헤더/팔로워 목록.타인/result.json"))!!
        assertEquals(listOf("프로필/프로필 헤더/팔로워 목록.타인", "타인", mapOf("주인" to "WATCHA"), true), listOf(read.id, read.screenMode, read.modeData, read.perMode))

        val rows = Site.classify(Site.load(day), ReportText.Ko.entry)
        val runs = rows.filter { it.result.name == "팔로워 목록" }
        assertEquals(listOf(null to "본인", null to "타인"), runs.map { it.mode to it.ranIn }, "it is common to the modes: the mode is where a run was, not what the scenario is of")
        assertEquals(listOf("구름", "WATCHA"), runs.map { it.runLabel })
        assertEquals(rows.size - 1, Site.lines(rows).size, "its two runs are one line")
        assertEquals(Site.Kind.FAILED, Site.specs(runs).single().kind, "told by the worst of them")
        // a summary line names its run in its path, as a run names itself: the line and the directory are one scenario
        assertEquals("프로필/프로필 헤더/팔로워 목록.타인", Site.idOf(ScenarioOutcome("팔로워·팔로잉@타인", "프로필/프로필 헤더/팔로워 목록.md@타인", emptyList(), "PASSED", "replay", 1_000, null, false, 1, 0, 0, null, null)))
        assertEquals("billing/coupon.member", Site.idOf(ScenarioOutcome("coupon@member", "billing/coupon.md", emptyList(), "PASSED", "replay", 1_000, null, false, 1, 0, 0, null, null)))

        SitePages.build(day, day, KO)
        val page = File(day, "프로필/_screen.html").readText()
        assertTrue("<span class=sum>모드 공통 <b>2</b></span><span class=\"sum m0\">본인에서만 <b>1</b></span><span class=\"sum m1\">타인에서만 <b>2</b></span>" in page, page.substringAfter("class=sums").take(400))
        assertTrue("줄 아래 회색 글은 같은 동작을 모드마다 어떤 데이터로 돌려 봤는지입니다." in page)
        // one line, with no mark of a mode on it: the data under its sentence, the run that failed saying so
        val line = page.substringAfter("id=\"프로필_헤더/팔로워 목록.본인\"").substringBefore("</details>")
        assertTrue(line.startsWith(" open><summary><i class=\"ic failed\">✕</i><b class=fn>팔로워 목록</b><span class=fs><a id=\"프로필_헤더/팔로워 목록.타인\"></a>누르면 주인의 팔로워 목록으로 간다."), line.take(300))
        assertTrue("<span class=ran>주인: <span data-m=0>구름</span><span class=sep> · </span><span class=bad data-m=1>WATCHA 실패</span></span>" in line, line)
        assertTrue("class=\"mc " !in line, "nothing of modes on it")
        assertEquals(1, Regex("<b class=fn>팔로워 목록</b>").findAll(page).count())
        // opened: each run's steps, which is where the data shows
        assertTrue("<div class=run data-m=0><span class=rv>구름</span>" in line && "구름님의 팔로워" in line && "<div class=run data-m=1><span class=rv>WATCHA</span>" in line && "WATCHA님의 팔로워" in line, line)
        // the table is what differs: the data-only line is not on it
        val table = page.substringAfter("<h3>모드별 차이</h3>").substringBefore("</table>")
        assertEquals(listOf("팔로우", "헤더"), table.substringAfter("<tbody>").split("<tr>").drop(1).map { it.substringAfter("class=dn").substringAfter(">").substringBefore("</a>") })
        assertTrue("이 표에 없는 확인 2개는 모드마다 같습니다." in page)
        // a check written per mode: two lines that read as one — the name on the first, a mode's sentence on each
        assertTrue("<details class=\"ft passed lead\" id=\"홈/헤더@본인\" data-m=0>" in page && "<details class=\"ft passed cont\" id=\"홈/헤더@타인\" data-m=1>" in page, page.substringAfter("id=\"s:홈\"").take(900))
        assertTrue("<details class=\"ft passed\" id=\"프로필_헤더/팔로우@타인\" data-m=1>" in page, "a check one mode has stands alone")

        // each run has its page, and the way between them is by what it ran on
        val detail = File(day, "프로필/프로필 헤더/팔로워 목록.타인.html").readText()
        assertTrue("<i class=\"dot passed\"></i>구름</a>" in detail && "aria-selected=\"true\"" in detail.substringAfter("role=tablist").substringBefore("WATCHA</a>").substringAfterLast("<a ") && "<i class=\"dot failed\"></i>WATCHA</a>" in detail, detail.substringAfter("role=tablist").take(500))
        // where rows are listed one by one, a run says what it ran on
        assertTrue("팔로워 목록 <span class=rl>WATCHA</span>" in File(day, "index.html").readText())
    }
}
