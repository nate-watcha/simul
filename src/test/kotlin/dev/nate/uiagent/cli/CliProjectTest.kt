package dev.nate.uiagent.cli

import dev.nate.uiagent.captureStdout
import dev.nate.uiagent.tempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CliProjectTest {

    private val scenarioTree = "app/src/simulTest"

    private fun File.write(path: String, text: String): File = File(this, path).apply { parentFile.mkdirs(); writeText(text) }

    private fun makeProject(): File {
        val root = tempDir()
        root.write(
            ".simul/config.yaml",
            """
            agentVersion: ">=0.2"
            app: com.example.app
            llm:
              url: http://localhost:8080
            defaults:
              maxTurns: 12
              scrollLimit: 3
            """.trimIndent()
        )
        root.write(
            "$scenarioTree/subscription/browse-greenbook.md",
            """
            ---
            name: browse-greenbook
            tags: [smoke, subscription]
            setup:
              deeplink: myapp://tab/subscription
            ---
            1. 구독 탭에서 "그린북" 콘텐츠를 찾아 클릭해
            2. Verify 콘텐츠 상세 화면에 "재생하기" 버튼이 보이는지 확인
            """.trimIndent()
        )
        return root
    }

    private fun project(root: File): SimulProject = checkNotNull(SimulProject.find(root))

    private fun entryMd(deeplink: String, step: String) = "---\nsetup:\n  appState: member\n  deeplink: $deeplink\n---\n1. $step\n"

    private fun dryRun(root: File, vararg args: String): String =
        captureStdout { assertEquals(0, cliMain(arrayOf("run", *args, "--dry-run"), root)) }

    private fun refusalOf(block: () -> Unit): String = assertFailsWith<IllegalArgumentException>(block = block).message.orEmpty()

    private fun SimulProject.refusalToLoad(md: File): String = refusalOf { load(md) }

    private fun SimulProject.recordedFirst(md: File, scenario: Scenario = load(md)): List<String> =
        withEntries(this, listOf(md to scenario), RunMode.LLM).map { it.first.name }

    @Test
    fun `project is discovered from a nested cwd`() {
        val root = makeProject()
        val nested = File(root, "app/src/main").apply { mkdirs() }
        val p = assertNotNull(SimulProject.find(nested))
        assertEquals(root.canonicalFile, p.appRoot.canonicalFile)
        assertEquals("com.example.app", p.config.app)
        assertEquals("http://localhost:8080", p.config.llm.url)
        assertNull(p.versionWarning(), "$AGENT_VERSION satisfies >=0.2")
    }

    @Test
    fun `no project found returns null and cli errors`() {
        val empty = tempDir()
        assertNull(SimulProject.find(empty))
        assertEquals(2, cliMain(arrayOf("run", "--all"), empty))
        assertEquals(2, cliMain(arrayOf("list"), empty))
    }

    @Test
    fun `auto mode with no trace skips with exit 0 - CI invariant`() {
        val root = makeProject()
        assertEquals(0, cliMain(arrayOf("run", "--all"), root))
        val p = project(root)
        assertEquals(false, p.traceFileFor(p.scenarios().single()).exists())
    }

    @Test
    fun `--version prints the version without needing a project or a device`() {
        val empty = tempDir()
        val text = captureStdout { assertEquals(0, cliMain(arrayOf("--version"), empty)) }
        assertEquals(versionLine(), text.trim())
        assertEquals(text, captureStdout { assertEquals(0, cliMain(arrayOf("-v"), empty)) })
    }

    @Test
    fun `the version line names the commit the binary was built from, when there is one`() {
        assertEquals("simul 0.3.0 (abc1234)", versionLine("0.3.0", "abc1234"))
        assertEquals("simul 0.3.0 (abc1234-dirty)", versionLine("0.3.0", "abc1234-dirty"))
        assertEquals("simul 0.3.0", versionLine("0.3.0", ""), "built outside a git checkout")
        assertTrue(Regex("""\d+\.\d+\.\d+""").matches(AGENT_VERSION), "the build's own version is read from gradle.properties: $AGENT_VERSION")
    }

    @Test
    fun `version requirement above the binary warns`() {
        val root = makeProject()
        root.write(".simul/config.yaml", "agentVersion: \">=9.9\"\n")
        assertNotNull(project(root).versionWarning())
    }

    private val statefulScenario = "billing/play-from-detail.md"

    private fun statefulProject(): File {
        val root = makeProject()
        root.write(
            "$scenarioTree/$statefulScenario",
            """
            ---
            name: play-from-detail
            tags: [player]
            states: [member, nosub, guest]
            setup:
              launch: true
            ---
            1. Tap the "btn_play" button
               :: member → the "screen:player" screen should be shown
               :: nosub → the "screen:subscribe" screen should be shown
               :: guest → the "btn_login" button should be shown
            """.trimIndent()
        )
        return root
    }

    @Test
    fun `a states scenario runs once per state, each keyed on its own trace file`() {
        val root = statefulProject()
        val p = project(root)
        val md = File(p.scenariosDir, statefulScenario)
        val variants = p.scenarioVariants().filter { it.first == md }.map { it.second }
        assertEquals(listOf("play-from-detail@member", "play-from-detail@nosub", "play-from-detail@guest"), variants.map { it.name })
        assertEquals(
            File(p.tracesDir, "billing/play-from-detail@member.trace.json"),
            p.traceFileFor(md, variants[0]),
        )
        assertEquals(File(p.tracesDir, "billing/play-from-detail.trace.json"), p.traceFileFor(md), "stateless naming is unchanged")
        assertEquals("billing/play-from-detail.md@member", scenarioPath(p, md, variants[0]))
        assertEquals("billing/play-from-detail@member.trace.json", traceRelPath("billing/play-from-detail.md@member"))
        assertEquals("checkout/coupon.trace.json", traceRelPath("checkout/coupon.md"))

        val text = dryRun(root, statefulScenario)
        assertTrue("play-from-detail@member (billing/play-from-detail.md@member)" in text, text)
        assertTrue("play-from-detail@guest" in text, text)
        assertTrue("the \"screen:subscribe\" screen should be shown" in text, text)
        assertTrue("the \"btn_login\" button should be shown" in text, text)
    }

    @Test
    fun `--state picks one variant of a states scenario`() {
        val root = statefulProject()
        val text = dryRun(root, "--state", "nosub")
        assertTrue("play-from-detail@nosub" in text, text)
        assertTrue("play-from-detail@member" !in text && "play-from-detail@guest" !in text, text)
        assertTrue("browse-greenbook" !in text, "the stateless scenario declares no precondition\n$text")
    }

    @Test
    fun `a trace file names the one run it is the trace of`() {
        val root = statefulProject()
        listOf("billing/play-from-detail@nosub", "billing/play-from-detail", "billing/gone", "subscription/browse-greenbook")
            .forEach { root.write("$scenarioTree/traces/$it.trace.json", "{}") }

        val pathFromRepositoryRoot = "$scenarioTree/traces/billing/play-from-detail@nosub.trace.json"
        val pathUnderTraces = "subscription/browse-greenbook.trace.json"
        val text = dryRun(root, pathFromRepositoryRoot, pathUnderTraces)
        assertTrue("play-from-detail@nosub (billing/play-from-detail.md@nosub)" in text && "browse-greenbook (subscription/browse-greenbook.md)" in text, text)
        assertTrue("play-from-detail@member" !in text && "play-from-detail@guest" !in text, "the other states are not this trace's\n$text")
        assertTrue("mode: replay  trace: stale" in text, "the trace under traces/ is the scenario's, and holds none of its steps\n$text")
        assertContains(text, "note: traces with no scenario at their path")
        assertTrue("  $scenarioTree/traces/billing/gone.trace.json" in text && "  $scenarioTree/traces/billing/play-from-detail" !in text, "the one whose scenario file is not there\n$text")

        assertEquals(2, cliMain(arrayOf("run", "billing/play-from-detail.trace.json", "--dry-run"), root), "a stateless trace beside a `states:` scenario is nobody's")
        assertEquals(2, cliMain(arrayOf("run", "billing/gone.trace.json", "--dry-run"), root), "a trace whose scenario is gone")
        assertEquals(2, reportCommand(listOf("billing/play-from-detail@nosub.trace.json", "billing/play-from-detail.md"), root), "record or replay-only, not both in one report")
    }

    @Test
    fun `a recording puts the trace under traces, at the scenario's path`() {
        val root = makeProject()
        val p = project(root)
        val md = p.scenarios().single()
        val scenario = p.load(md)
        val kept = p.keepTrace(md, scenario, TraceFile("t", AGENT_VERSION, null, scenario.steps.map { TraceStep(it, emptyList(), emptyList()) }))
        assertEquals(File(p.tracesDir, "subscription/browse-greenbook.trace.json"), kept)
        assertEquals(listOf("browse-greenbook.md"), md.parentFile.list().orEmpty().toList(), "the scenario's directory holds what people wrote")
        assertEquals(kept, p.traceFileFor(md))
        assertEquals(md.absoluteFile to null, p.scenarioOfTrace(kept))
        assertEquals(emptyList(), p.strayTraces())
        assertTrue("trace=ok" in captureStdout { assertEquals(0, cliMain(arrayOf("list"), root)) })
    }

    @Test
    fun `a broken scenario file fails the batch with its reason instead of crashing`() {
        val root = statefulProject()
        root.write("$scenarioTree/bad.md", "---\nname: bad\n---\n1. Tap \"a\"\n   :: member → \"b\"\n")
        assertEquals(2, cliMain(arrayOf("run", "--all", "--dry-run"), root))
        assertEquals(2, cliMain(arrayOf("run", "bad.md", "--dry-run"), root))
    }

    @Test
    fun `a scenario beside its screen's way in starts from it, and the way in runs ahead of it`() {
        val root = makeProject()
        val dir = File(root, "$scenarioTree/나의왓챠-활동")
        dir.write("_entry.md", "---\nsetup:\n  appState: member\n  deeplink: app://my\n---\n나의 왓챠에서 \"활동\" 탭을 누르면 열린다.\n1. \"활동\" 탭을 누른다\n")
        val posters = dir.write("posters.md", "---\nname: 포스터\n---\n1. \"재혼 황후\" 포스터를 누른다\n")
        val withOwnAccount = dir.write("empty.md", "---\nname: 빈 계정\nsetup:\n  appState: member-empty\n---\n1. \"아직 평가한 작품이 없어요\"가 보이는지 확인한다\n")
        val withOwnAddress = dir.write("other.md", "---\nname: 타인\nsetup:\n  appState: member\n  deeplink: app://users/1\n---\n1. \"활동\" 탭을 누른다\n")
        dir.write("0-first.md", "1. 스텝\n")
        val p = SimulProject(root)

        val postersLoaded = p.load(posters)
        assertEquals("나의왓챠-활동", postersLoaded.entryKey)
        assertEquals(Scenario.Setup(deeplink = "app://my", launch = false, appState = "member"), postersLoaded.setup, "it opens what the way in opens, as the account the way in names")
        assertEquals("member-empty", p.load(withOwnAccount).setup?.appState, "an account of its own is kept")
        assertEquals("app://my", p.load(withOwnAccount).setup?.deeplink)
        val other = p.load(withOwnAddress)
        assertEquals(null to "app://users/1", other.entryKey to other.setup?.deeplink, "a scenario with its own address opens the app itself")
        assertEquals(null to "나의왓챠-활동 entry", p.load(File(dir, "_entry.md")).let { it.entryKey to it.name }, "unnamed, a way in is called by its screen")
        assertEquals(listOf("_entry.md", "0-first.md"), p.scenarios().filter { it.parentFile == dir }.take(2).map { it.name }, "the way in is first in its directory")

        val entry = assertNotNull(p.entryOf("나의왓챠-활동"))
        assertEquals(listOf("\"활동\" 탭을 누른다"), entry.steps)
        assertEquals("member" to null, entry.precondition to entry.trace, "not recorded yet")
        assertNull(p.entryOf("billing"), "a screen without the file has no way in of its own")

        val target = listOf(posters to postersLoaded)
        assertEquals(listOf("_entry.md", "posters.md"), withEntries(p, target, RunMode.LLM).map { it.first.name })
        assertEquals(listOf("posters.md"), withEntries(p, target, RunMode.REPLAY).map { it.first.name })
        dryRun(root, "나의왓챠-활동/posters.md")

        val entryThatOpensNothing = "1. \"활동\" 탭을 누른다\n"
        dir.write("_entry.md", entryThatOpensNothing)
        assertFailsWith<IllegalArgumentException> { p.load(posters) }
        val entryWithSections = "---\nsetup:\n  deeplink: app://my\n---\n## 가\n1. 스텝\n"
        dir.write("_entry.md", entryWithSections)
        assertFailsWith<IllegalArgumentException> { p.load(File(dir, "_entry.md")) }
    }

    @Test
    fun `mentions are resolved against the project's screens, and a scenario or a section may start from another screen's way in`() {
        val root = makeProject()
        root.write("$scenarioTree/나의왓챠-활동/_entry.md", entryMd("app://my", "\"활동\" 탭을 누른다"))
        val link = root.write("$scenarioTree/프로필 수정/link.md", """
            ---
            name: 링크
            setup:
              appState: member
              deeplink: app://edit
            ---
            링크를 고치면 @나의왓챠-활동에도 보인다.

            ## 저장
            1. "완료"를 누른다

            ## 다시 들어와도 유지

            setup:
              entry: 나의왓챠-활동
              appState: member-empty

            @나의왓챠-활동의 링크가 바뀌어 있고, @프로필 수정의 입력칸에도 그대로다.
            1. "링크"가 보이는지 확인한다
        """.trimIndent())
        val issue = File(root, "$scenarioTree/이슈")
        val startingFromActivity = issue.write("from-activity.md", "---\nname: 활동에서 시작\nsetup:\n  entry: 나의왓챠-활동\n---\n1. 스텝\n")
        val p = SimulProject(root)

        val linkLoaded = p.load(link)
        assertEquals(listOf("나의왓챠-활동"), linkLoaded.mentions)
        assertEquals(listOf(emptyList(), listOf("나의왓챠-활동", "프로필 수정")), linkLoaded.sections.map { it.mentions }, "a name with a space, a particle right after: cut by the screens there are")
        assertEquals(Scenario.Open(entry = "나의왓챠-활동", appState = "member-empty"), linkLoaded.sections[1].open)
        assertEquals(listOf("_entry.md", "link.md"), p.recordedFirst(link, linkLoaded), "the way in a section starts from is recorded first")

        val fromActivity = p.load(startingFromActivity)
        assertEquals("나의왓챠-활동" to "app://my", fromActivity.entryKey to fromActivity.setup?.deeplink)
        assertEquals("member", fromActivity.setup?.appState)
        dryRun(root, "프로필 수정/link.md")

        val mentioningNoScreen = issue.write("typo.md", "@나의왓챠-활돋에도 보인다.\n\n1. 스텝\n")
        assertContains(p.refusalToLoad(mentioningNoScreen), "@나의왓챠-활돋에도 names no screen")
        val enteringScreenWithoutWayIn = issue.write("typo.md", "---\nsetup:\n  entry: 프로필 수정\n---\n1. 스텝\n")
        assertContains(p.refusalToLoad(enteringScreenWithoutWayIn), "has no _entry.md")
    }

    @Test
    fun `a tab is a place in its screen - a way in under a name in the screen's row of tabs is not a screen's, whichever mode it is of`() {
        val root = makeProject()
        val profile = File(root, "$scenarioTree/프로필")
        profile.write("_screen.md", "---\nmodes: [본인, 타인]\nparts: [프로필 헤더, [홈, 활동]]\n---\n")
        val ofTheScreen = profile.write("_entry@본인.md", entryMd("app://my", "\"프로필 수정\"이 보이는지 확인한다"))
        val ofATab = profile.write("활동/_entry@타인.md", entryMd("app://users/1", "\"활동\" 탭을 누른다"))
        profile.write("홈/empty.md", "---\nname: 빈 계정\n---\n1. 안내가 보이는지 확인한다\n")
        val ofAPart = profile.write("프로필 헤더/_entry@본인.md", entryMd("app://my", "\"팔로워\"가 보이는지 확인한다"))
        val ofAScreenOpenedFromIt = profile.write("프로필 수정/_entry@본인.md", entryMd("app://my", "\"프로필 수정\"을 누른다"))
        val ofAScreenWithNoRowOfTabs = File(root, "$scenarioTree/검색").write("활동/_entry.md", entryMd("app://search", "\"활동\"을 누른다"))
        val p = SimulProject(root)

        assertTrue(p.isATabOfItsScreen(ofATab))
        assertEquals(listOf(false, false, false, false), listOf(ofTheScreen, ofAPart, ofAScreenOpenedFromIt, ofAScreenWithNoRowOfTabs).map(p::isATabOfItsScreen))
    }

    @Test
    fun `screens nest as directories do - a part starts from the screen's way in, and the screen's own file says what it is made of`() {
        val root = makeProject()
        val my = File(root, "$scenarioTree/나의 왓챠")
        val layout = "---\nparts: [프로필 헤더, [홈, 활동]]\n---\n"
        my.write("_entry.md", entryMd("app://my", "\"프로필 수정\"이 보이는지 확인한다"))
        my.write("_screen.md", layout)
        val mentioningNestedScreen = my.write("tabs.md", "---\nname: 탭 이동\n---\n누르면 그 탭(@나의 왓챠/활동)으로 바뀐다.\n\n1. \"활동\" 탭을 누른다\n")
        val inPartWithoutWayIn = my.write("프로필 헤더/link.md", "---\nname: 링크 열기\n---\n1. 링크를 누른다\n")
        val inTabOpenAtOnce = my.write("홈/empty.md", "---\nname: 빈 계정\nsetup:\n  appState: member-empty\n---\n1. 안내가 보이는지 확인한다\n")
        my.write("활동/_entry.md", entryMd("app://my", "\"활동\" 탭을 누른다"))
        val inTabWithOwnWayIn = my.write("활동/posters.md", "---\nname: 포스터\n---\n1. 포스터를 누른다\n")
        my.write("프로필 수정/_entry.md", entryMd("app://my", "\"프로필 수정\"을 누른다"))
        val lookingBackAtPart = my.write("프로필 수정/link.md", "---\nname: 링크\n---\n## 저장\n1. \"완료\"를 누른다\n\n## 다시 들어와도 유지\n\nsetup:\n  entry: 나의 왓챠/프로필 헤더\n\n@나의 왓챠/프로필 헤더의 링크가 바뀌어 있다.\n1. 링크가 보이는지 확인한다\n")
        val p = SimulProject(root)

        assertEquals(listOf("나의 왓챠", "나의 왓챠/프로필 수정", "나의 왓챠/프로필 헤더", "나의 왓챠/홈", "나의 왓챠/활동").sorted(), p.screens().filter { it.startsWith("나의 왓챠") }.sorted())
        assertEquals(ScreenLayout(listOf(ScreenLayout.Slot(part = "프로필 헤더"), ScreenLayout.Slot(tabs = listOf("홈", "활동")))), p.layoutOf("나의 왓챠"))
        assertEquals(mapOf("나의 왓챠" to p.layoutOf("나의 왓챠")), p.layoutsFor("나의 왓챠/활동"), "a result carries the layouts of the screens above its own")
        assertTrue(p.scenarios().none { it.name == "_screen.md" }, "it is not a scenario")
        assertNull(p.layoutOf("나의 왓챠/활동"))

        val part = p.load(inPartWithoutWayIn)
        assertEquals("나의 왓챠" to "app://my", part.entryKey to part.setup?.deeplink, "a part has no way in to write: it starts from the screen's")
        val home = p.load(inTabOpenAtOnce)
        assertEquals("나의 왓챠" to "member-empty", home.entryKey to home.setup?.appState, "the way in of the nearest screen above, as its own account")
        assertEquals("나의 왓챠/활동", p.load(inTabWithOwnWayIn).entryKey, "its own way in comes first")
        assertEquals(listOf("나의 왓챠/활동"), p.load(mentioningNestedScreen).mentions, "a nested screen is named by its path")

        val link = p.load(lookingBackAtPart)
        assertEquals(Scenario.Open(entry = "나의 왓챠/프로필 헤더"), link.sections[1].open)
        assertEquals(listOf("나의 왓챠/프로필 헤더"), link.sections[1].mentions)
        assertEquals("app://my", p.entryOf("나의 왓챠/활동")?.setup?.deeplink)
        assertEquals("나의 왓챠" to "나의 왓챠/_entry.md", p.entryOf("나의 왓챠/프로필 헤더")?.let { it.key to it.file }, "the way in to a part is its screen's")
        assertNull(p.entryOf("나의 왓챠/없는 화면"))
        assertEquals(listOf("_entry.md", "_entry.md", "link.md"), p.recordedFirst(lookingBackAtPart, link),
            "its own way in and the one its section starts from are recorded first")
        dryRun(root, "나의 왓챠/홈/empty.md")

        my.write("_screen.md", "---\nparts: [tabs, 프로필 헤더, [홈, 활동]]\n---\n")
        assertContains(refusalOf { p.layoutOf("나의 왓챠") }, "tabs.md is a scenario: a part is a directory, put it in one (tabs/…)")
        assertTrue("나의 왓챠/프로필 헤더" in p.screens() && "나의 왓챠/tabs" !in p.screens())
        my.write("_screen.md", layout)
        val mentioningScenarioFile = my.write("홈/look.md", "---\nname: 둘러보기\n---\n@나의 왓챠/tabs 로도 온다.\n\n1. 스텝\n")
        assertContains(p.refusalToLoad(mentioningScenarioFile), "@나의 왓챠/tabs names no screen")
        mentioningScenarioFile.delete()

        my.write("_screen.md", "---\nparts: [프로필 헤더, [홈, 좋아요]]\n---\n")
        assertContains(p.refusalToLoad(inTabOpenAtOnce), "parts 좋아요")
        my.write("_screen.md", layout)
        assertContains(p.refusalToLoad(File(my, "_screen.md")), "not a scenario")
        val entryNamingTabs = my.write("_entry.md", "---\ntabs: [홈, 활동]\nsetup:\n  deeplink: app://my\n---\n1. 스텝\n")
        assertContains(p.refusalToLoad(entryNamingTabs), "_screen.md")
    }

    @Test
    fun `a way in named with a bare @ is refused with where it is, not a crash`() {
        val root = makeProject()
        val profile = File(root, "$scenarioTree/프로필")
        profile.write("_screen.md", "---\nmodes: [본인, 타인]\n---\n")
        profile.write("_entry@.md", entryMd("app://my", "\"프로필 수정\"이 보이는지 확인한다"))
        val scenario = profile.write("헤더.md", "1. \"프로필 수정\"을 누른다\n")

        assertContains(project(root).refusalToLoad(scenario), "프로필/_entry@.md: `@` in a way in's name is followed by a mode of its screen")
    }

    @Test
    fun `a screen in several modes - a file of one mode says so in its name and starts from that mode's way in, a common one from the first mode's`() {
        val root = makeProject()
        val profile = File(root, "$scenarioTree/프로필")
        profile.write("_screen.md", "---\nmodes: [본인, 타인]\nparts: [상단 바, 프로필 헤더, [취향 매칭, 홈, 좋아요]]\n---\n")
        profile.write("_entry@본인.md", entryMd("app://my", "\"프로필 수정\"이 보이는지 확인한다"))
        val entryOfVisitor = profile.write("_entry@타인.md", entryMd("app://users/1", "\"팔로우\"가 보이는지 확인한다"))
        val ownerOnlyInPart = profile.write("상단 바/알림@본인.md", "---\nname: 알림\n---\n1. \"알림\"을 누른다\n")
        val visitorOnlyInPart = profile.write("상단 바/차단@타인.md", "1. \"더보기\"를 누른다\n")
        val commonInPart = profile.write("프로필 헤더/링크 열기.md", "---\nname: 링크 열기\n---\n1. 링크를 누른다\n")
        profile.write("홈/_entry@본인.md", entryMd("app://my", "\"프로필 홈\" 탭을 누른다"))
        profile.write("홈/_entry@타인.md", entryMd("app://users/1", "\"프로필 홈\" 탭을 누른다"))
        profile.write("홈/이번 주/헤더@본인.md", "---\nname: 헤더\n---\n하단 내비게이션의 캘린더로 간다.\n\n1. \"전체 보기\"를 누른다\n")
        val visitorInTabOfBothModes = profile.write("홈/이번 주/헤더@타인.md", "---\nname: 헤더\n---\n이 유저의 캘린더 탭으로 간다.\n\n1. \"전체 보기\"를 누른다\n")
        val commonInTabOfBothModes = profile.write("홈/이번 주/날짜.md", "---\nname: 날짜\n---\n1. 날짜를 누른다\n")
        profile.write("좋아요/_entry@본인.md", entryMd("app://my", "\"좋아요\" 탭을 누른다"))
        val inOwnerOnlyTab = profile.write("좋아요/좋아한 인물/행.md", "---\nname: 행\n---\n1. 행을 누른다\n")
        profile.write("취향 매칭/_entry@타인.md", entryMd("app://users/1", "\"취향 매칭\" 탭을 누른다"))
        val p = SimulProject(root)

        assertEquals(listOf("본인", "타인"), p.layoutOf("프로필")?.modes)
        assertEquals(listOf("본인", "타인"), p.modesOf("프로필/홈/이번 주"), "a place of a screen with modes is in those modes")
        assertEquals(emptyList(), p.modesOf("billing"))
        assertEquals(listOf("_entry@본인.md", "_entry@타인.md"), p.scenarios().filter { it.parentFile == profile }.map { it.name }, "each mode's way in, ahead of the scenarios")

        val other = p.load(entryOfVisitor)
        assertEquals(listOf("프로필 타인 entry", "타인", null), listOf(other.name, other.mode, other.entryKey))
        val block = p.load(visitorOnlyInPart)
        assertEquals(listOf("차단", "타인", "프로필@타인", "app://users/1"), listOf(block.name, block.mode, block.entryKey, block.setup?.deeplink), "unnamed, it is called by its file without the mode")
        assertEquals("프로필@본인" to "본인", p.load(ownerOnlyInPart).let { it.entryKey to it.mode })
        assertEquals("프로필/홈@타인" to "타인", p.load(visitorInTabOfBothModes).let { it.entryKey to it.mode }, "the nearest way in above, of its mode")
        assertEquals("프로필@본인" to null, p.load(commonInPart).let { it.entryKey to it.mode })
        assertEquals("프로필/홈@본인" to null, p.load(commonInTabOfBothModes).let { it.entryKey to it.mode })
        assertEquals("프로필/좋아요@본인" to "본인", p.load(inOwnerOnlyTab).let { it.entryKey to it.mode })

        assertEquals("프로필/홈@타인" to "프로필/홈/_entry@타인.md", p.entryOf("프로필/홈@타인")?.let { it.key to it.file })
        assertEquals("프로필/홈@본인", p.entryOf("프로필/홈/이번 주")?.key)
        assertEquals("프로필/취향 매칭@타인", p.entryOf("프로필/취향 매칭")?.key, "the only mode it has")
        assertEquals("app://users/1", p.entryOf("프로필/프로필 헤더@타인")?.setup?.deeplink)

        val trace = p.traceFileFor(visitorInTabOfBothModes)
        assertEquals(File(p.tracesDir, "프로필/홈/이번 주/헤더@타인.trace.json").absoluteFile, trace.absoluteFile)
        assertEquals(visitorInTabOfBothModes.absoluteFile to null, p.scenarioOfTrace(trace))
        val traceBesideItsScenario = File(profile, "홈/이번 주/날짜@member.trace.json")
        assertEquals("날짜.md" to "member", p.scenarioOfTrace(traceBesideItsScenario).let { it.first.name to it.second })

        assertEquals(listOf("_entry@타인.md", "헤더@타인.md"), p.recordedFirst(visitorInTabOfBothModes))
        dryRun(root, "--all")

        val ofUnknownMode = profile.write("상단 바/설정@타안.md", "1. 스텝\n")
        assertContains(p.refusalToLoad(ofUnknownMode), "`@타안` is not a mode of its screen (modes: 본인, 타인)")
        ofUnknownMode.delete()
        val visitorInOwnerOnlyTab = profile.write("좋아요/빈 계정@타인.md", "1. 스텝\n")
        assertContains(p.refusalToLoad(visitorInOwnerOnlyTab), "has no way in for the mode '타인'")
        visitorInOwnerOnlyTab.delete()
        val ofModeInScreenWithoutModes = root.write("$scenarioTree/billing/coupon@타인.md", "1. 스텝\n")
        assertContains(p.refusalToLoad(ofModeInScreenWithoutModes), "has a `modes:` line")
        profile.write("_screen.md", "---\nmodes: 본인, 타인\n---\n")
        assertContains(refusalOf { p.layoutOf("프로필") }, "`modes:` is a list on its line")
    }

    @Test
    fun `a mode's values - a common file that names one runs once in each mode on that mode's data, with a trace each`() {
        val root = makeProject()
        val profile = File(root, "$scenarioTree/프로필")
        profile.write("_screen.md", "---\nmodes:\n  본인:\n    주인: 구름\n  타인:\n    주인: WATCHA\nparts: [프로필 헤더, [홈, 좋아요]]\n---\n")
        profile.write("_entry@본인.md", entryMd("app://my", "\"프로필 수정\"이 보이는지 확인한다"))
        val entryNamingValue = profile.write("_entry@타인.md", entryMd("app://users/1", "\"\$주인\"이 보이는지 확인한다"))
        profile.write("홈/_entry@본인.md", entryMd("app://my", "\"프로필 홈\" 탭을 누른다"))
        profile.write("홈/_entry@타인.md", entryMd("app://users/1", "\"프로필 홈\" 탭을 누른다"))
        profile.write("좋아요/_entry@본인.md", entryMd("app://my", "\"좋아요\" 탭을 누른다"))
        val namingNoValue = profile.write("프로필 헤더/소개.md", "소개 글은 \"더보기\"로 펼친다.\n\n1. \"더보기\"를 누른다\n")
        val namingValueInProse = profile.write("프로필 헤더/팔로워 목록.md", "누르면 \$주인의 팔로워 목록으로 간다.\n\n1. \"팔로워\"를 누른다\n")
        val namingValueInStep = profile.write("홈/취향분석/헤더.md", "\"전체 보기\"를 누르면 \$주인의 취향분석 상세로 간다.\n\n1. \"취향분석 전체 보기\"를 누른다\n2. \"\$주인님의 취향분석\"이 보이는지 확인한다\n")
        val ofOneModeByName = profile.write("프로필 헤더/팔로우@타인.md", "\$주인을 팔로우한다.\n\n1. \"\$주인\" 옆의 \"팔로우\"를 누른다\n")
        val ofOneModeByPlace = profile.write("좋아요/행.md", "1. \"\$주인님이 좋아한 인물\"이 보이는지 확인한다\n")
        val p = SimulProject(root)

        assertEquals(listOf("본인", "타인"), p.layoutOf("프로필")?.modes, "the modes are the block's, in its order")
        assertEquals(mapOf("본인" to mapOf("주인" to "구름"), "타인" to mapOf("주인" to "WATCHA")), p.modeDataOf("프로필/홈/취향분석"), "a place of the screen has its values")

        assertEquals(listOf(null), p.load(namingNoValue).variants().map { it.run }, "a file that names no value runs once")
        val followers = p.load(namingValueInProse).variants()
        assertEquals(listOf("팔로워 목록@본인", "팔로워 목록@타인"), followers.map { it.name })
        assertEquals(listOf("프로필@본인" to "app://my", "프로필@타인" to "app://users/1"), followers.map { it.entryKey to it.setup?.deeplink }, "each from its mode's way in")
        assertEquals(listOf("본인", "타인"), followers.map { it.run })
        assertTrue(followers.all { it.perMode && it.description == "누르면 \$주인의 팔로워 목록으로 간다." }, "the prose keeps the name: it is the line of spec")
        assertEquals(listOf(mapOf("주인" to "구름"), mapOf("주인" to "WATCHA")), followers.map { it.modeValues })

        val header = p.load(namingValueInStep).variants()
        val headerOfVisitor = header[1]
        val traceOfVisitor = p.traceFileFor(namingValueInStep, headerOfVisitor)
        assertEquals(listOf("프로필/홈@본인", "프로필/홈@타인"), header.map { it.entryKey })
        assertEquals(listOf("\"구름님의 취향분석\"이 보이는지 확인한다", "\"WATCHA님의 취향분석\"이 보이는지 확인한다"), header.map { it.steps[1] }, "a step is run with the value in place")
        assertEquals(listOf("헤더@본인.trace.json", "헤더@타인.trace.json"), header.map { p.traceFileFor(namingValueInStep, it).name })
        assertEquals(namingValueInStep.absoluteFile to "타인", p.scenarioOfTrace(traceOfVisitor))
        assertEquals(headerOfVisitor, p.load(namingValueInStep).variant("타인"))
        assertEquals("프로필/홈/취향분석/헤더.md@타인", scenarioPath(p, namingValueInStep, headerOfVisitor))

        val follow = p.load(ofOneModeByName)
        assertEquals(listOf("\"WATCHA\" 옆의 \"팔로우\"를 누른다", "타인", null, false), listOf(follow.steps[0], follow.mode, follow.run, follow.perMode), "a file of one mode is filled with that mode's")
        val liked = p.load(ofOneModeByPlace)
        assertEquals(listOf("\"구름님이 좋아한 인물\"이 보이는지 확인한다", "본인", 1), listOf(liked.steps[0], liked.mode, liked.variants().size), "a place one mode has is that mode")
        assertEquals("\"WATCHA\"이 보이는지 확인한다", p.load(entryNamingValue).steps[0], "a mode's way in may name its values too")

        assertEquals(5 + 7, p.scenarioVariants().count { it.first.path.contains("프로필") }, "five ways in, and 1 + 2 + 2 + 1 + 1 runs")
        traceOfVisitor.apply { parentFile.mkdirs() }.writeText("{}")
        dryRun(root, traceOfVisitor.path)
        dryRun(root, "--all")

        assertEquals("구름님의 A, \$ownerName, \$없는값", ModeData.fill("\$주인님의 \$owner, \$ownerName, \$없는값", mapOf("주인" to "구름", "owner" to "A")))
        assertEquals("주인의 목록" to listOf("주인"), ModeData.plain("\$주인의 목록", listOf("주인")) to ModeData.used("\$주인의 목록", listOf("주인", "코드")))

        fun refusalToLoadInHeader(name: String, text: String): String {
            val md = profile.write("프로필 헤더/$name.md", text)
            return p.refusalToLoad(md).also { md.delete() }
        }
        assertContains(refusalToLoadInHeader("own", "---\nsetup:\n  deeplink: app://x\n---\n\$주인의 것.\n\n1. 스텝\n"), "it cannot open the app itself")
        assertContains(refusalToLoadInHeader("states", "---\nstates: [member, guest]\n---\n\$주인의 것.\n\n1. 스텝\n"), "`states:` would run each of those again")
        profile.write("_screen.md", "---\nmodes:\n  본인:\n    owner: 구름\n  타인:\n    owner: WATCHA\n---\n")
        assertContains(refusalToLoadInHeader("values", "---\nvalues:\n  owner: [a, b]\n---\n1. \"\$owner\"를 입력한다\n"), "its `values:` cannot name it too")
        profile.write("_screen.md", "---\nmodes:\n  본인:\n    주인: 구름\n  타인:\n    이름: WATCHA\n---\n")
        assertContains(refusalOf { p.layoutOf("프로필") }, "every mode has the same values (주인); 타인 has 이름")
        profile.write("_screen.md", "---\nmodes:\n  본인:\n  타인:\n    주인: WATCHA\n---\n")
        assertContains(refusalOf { p.layoutOf("프로필") }, "under `modes:` each mode is a line")
    }
}
