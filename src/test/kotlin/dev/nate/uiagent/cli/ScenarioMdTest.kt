package dev.nate.uiagent.cli

import dev.nate.uiagent.device.DevicePins
import dev.nate.uiagent.device.DeviceSetting
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScenarioMdTest {

    @Test
    fun `parses frontmatter, steps, and ignores prose`() {
        val s = ScenarioMd.parse(
            """
            ---
            name: browse-greenbook
            tags: [smoke, subscription]
            setup:
              deeplink: myapp://tab/subscription
            ---

            이 시나리오는 구독 탭의 콘텐츠 상세 진입을 검증한다.

            1. 구독 탭에서 "그린북" 콘텐츠를 찾아 클릭해
            2. Verify 콘텐츠 상세 화면에 "재생하기" 버튼이 보이는지 확인
            3. "재생하기"를 눌러

            추가 설명 문단은 무시된다.
            """.trimIndent()
        )
        assertEquals("browse-greenbook", s.name)
        assertEquals(listOf("smoke", "subscription"), s.tags)
        assertEquals("myapp://tab/subscription", s.setup?.deeplink)
        assertEquals(false, s.setup?.launch)
        assertEquals(3, s.steps.size)
        assertEquals("구독 탭에서 \"그린북\" 콘텐츠를 찾아 클릭해", s.steps[0])
        assertEquals("\"재생하기\"를 눌러", s.steps[2])
    }

    @Test
    fun `title and owner come from the frontmatter and survive state expansion`() {
        val s = ScenarioMd.parse("---\nname: coupon\ntitle: 쿠폰을 등록한다\nowner: nate\nstates: [member, guest]\n---\n1. Tap the \"a\" button\n")
        assertEquals("쿠폰을 등록한다", s.title)
        assertEquals("nate", s.owner)
        assertEquals(listOf("쿠폰을 등록한다"), s.variants().map { it.title }.distinct())
        assertEquals(null, ScenarioMd.parse("---\nname: x\n---\n1. a\n").title)
    }

    @Test
    fun `no frontmatter still yields steps`() {
        val s = ScenarioMd.parse("1. first\n2. second\n")
        assertEquals(listOf("first", "second"), s.steps)
        assertNull(s.setup)
        assertTrue(s.tags.isEmpty())
    }

    @Test
    fun `setup device settings parse and are inherited by every state variant`() {
        val s = ScenarioMd.parse(
            """
            ---
            name: saved-password-sheet
            states: [guest, member]
            setup:
              launch: true
              device:
                locale: en-US
                settings:
                  secure.credential_service: com.google.android.gms/.PasswordAndPasskeyService
                  secure.autofill_service: null
            ---
            1. Verify the "saved_password_sheet" sheet is shown
            """.trimIndent()
        )
        val expected = DevicePins(locale = "en-US", settings = listOf(
            DeviceSetting("secure", "credential_service", "com.google.android.gms/.PasswordAndPasskeyService"),
            DeviceSetting("secure", "autofill_service", null),
        ))
        assertEquals(expected, s.setup!!.device)
        assertEquals(listOf(expected, expected), s.variants().map { it.setup!!.device })
        assertEquals(DevicePins.NONE, ScenarioMd.parse("---\nname: plain\nsetup:\n  launch: true\n---\n1. x \"y\"").setup!!.device)
        assertFailsWith<IllegalArgumentException> {
            ScenarioMd.parse("---\nname: bad\nsetup:\n  device:\n    settings:\n      credential_service: x\n---\n1. x \"y\"")
        }
    }

    @Test
    fun `precondition derives from appState or clearData`() {
        assertEquals("member-basic", ScenarioMd.parse("---\nname: a\nsetup:\n  appState: member-basic\n---\n1. x \"y\"").precondition)
        assertEquals("guest", ScenarioMd.parse("---\nname: b\nsetup:\n  clearData: true\n---\n1. x \"y\"").precondition)
        assertNull(ScenarioMd.parse("---\nname: c\nsetup:\n  launch: true\n---\n1. x \"y\"").precondition)
    }

    // ------------------------------------------------------------------ states

    private val stateful = """
        ---
        name: play-from-detail
        tags: [player, billing]
        states: [member, nosub, guest]     # 상태마다 trace 하나
        setup:
          launch: true
        ---

        작품 상세에서 재생을 누른다. 구독 여부에 따라 갈린다.

        1. Tap the "왓챠 인기작" row
        2. Tap the "content_cell" item
        3. Tap the "btn_play" button
           :: member → the "screen:player" screen should be shown
           :: nosub  -> the "screen:subscribe" screen should be shown
           :: guest  → the "btn_login" button should be shown
    """.trimIndent()

    @Test
    fun `states expand to one variant per state with its own criterion and setup`() {
        val s = ScenarioMd.parse(stateful)
        assertEquals(listOf("member", "nosub", "guest"), s.states)
        assertNull(s.state)
        assertEquals("작품 상세에서 재생을 누른다. 구독 여부에 따라 갈린다.", s.description)
        assertEquals("Tap the \"btn_play\" button", s.steps[2], "the template carries only unbound criteria")

        val v = s.variants()
        assertEquals(listOf("play-from-detail@member", "play-from-detail@nosub", "play-from-detail@guest"), v.map { it.name })
        assertEquals(listOf("member", "nosub", "guest"), v.map { it.state })
        assertEquals(listOf("player", "billing"), v[0].tags)
        assertEquals("Tap the \"왓챠 인기작\" row", v[0].steps[0], "steps without criteria are shared verbatim")
        assertEquals("Tap the \"btn_play\" button :: the \"screen:player\" screen should be shown", v[0].steps[2])
        assertEquals("Tap the \"btn_play\" button :: the \"screen:subscribe\" screen should be shown", v[1].steps[2], "-> is accepted too")
        assertEquals("Tap the \"btn_play\" button :: the \"btn_login\" button should be shown", v[2].steps[2])

        // the state is the precondition: each variant restores its own snapshot
        assertEquals("member", v[0].setup?.appState)
        assertEquals("member", v[0].precondition)
        assertTrue(v[0].setup!!.launch, "the shared setup is kept")
        assertEquals("guest", v[2].setup?.appState, "guest restores guest.tar when it exists, else just pm clear (AdbOps)")
        assertEquals("guest", v[2].precondition)

        assertEquals(v[1], s.variant("nosub"))
    }

    @Test
    fun `unbound criterion applies to every state unless a state overrides it`() {
        val s = ScenarioMd.parse(
            """
            ---
            name: tab
            states: [member, guest]
            ---
            1. Tap the "tab_library" tab
               :: the "screen:library" screen should be shown
               :: guest → the "btn_login" button should be shown
            2. Tap the "btn_back" button :: the "tab_home" tab should be selected
            """.trimIndent()
        )
        val (member, guest) = s.variants()
        assertEquals("Tap the \"tab_library\" tab :: the \"screen:library\" screen should be shown", member.steps[0])
        assertEquals("Tap the \"tab_library\" tab :: the \"btn_login\" button should be shown", guest.steps[0], "bound overrides unbound")
        assertEquals("Tap the \"btn_back\" button :: the \"tab_home\" tab should be selected", guest.steps[1], "inline :: is unbound")
    }

    @Test
    fun `stateless scenario accepts continuation criteria and stays itself`() {
        val s = ScenarioMd.parse("---\nname: plain\n---\n1. Tap \"a\"\n   :: \"b\" is shown\n   :: \"c\" is selected\n2. Go back\n")
        assertEquals(listOf(s), s.variants())
        assertEquals("Tap \"a\" :: \"b\" is shown; \"c\" is selected", s.steps[0])
        assertEquals("Go back", s.steps[1])
    }

    @Test
    fun `authoring mistakes are rejected at parse time`() {
        val unknown = assertFailsWith<IllegalArgumentException> {
            ScenarioMd.parse("---\nname: x\nstates: [member]\n---\n1. Tap \"a\"\n   :: guset → \"b\" is shown\n")
        }
        assertTrue("guset" in unknown.message!!, unknown.message)

        val noStates = assertFailsWith<IllegalArgumentException> {
            ScenarioMd.parse("---\nname: x\n---\n1. Tap \"a\"\n   :: member → \"b\" is shown\n")
        }
        assertTrue("states:" in noStates.message!!, noStates.message)

        assertFailsWith<IllegalArgumentException>("criterion before any step") {
            ScenarioMd.parse("---\nname: x\n---\n:: \"b\" is shown\n1. Tap \"a\"\n")
        }
        assertFailsWith<IllegalArgumentException>("states and setup.appState contradict") {
            ScenarioMd.parse("---\nname: x\nstates: [member]\nsetup:\n  appState: member-basic\n---\n1. Tap \"a\"\n")
        }
        assertFailsWith<IllegalArgumentException>("duplicate state") {
            ScenarioMd.parse("---\nname: x\nstates: [member, member]\n---\n1. Tap \"a\"\n")
        }
    }

    @Test
    fun `values are named candidates the prose and steps refer to as $name`() {
        val md = """
            ---
            name: rename
            values:
              name: [노을, 바다, 구름]
            ---
            이름을 "${'$'}name"으로 바꾼다.

            1. "이름" 필드에 "${'$'}name"을 입력한다
            2. "완료"를 누른다 :: 프로필에 "${'$'}name"이 보인다
        """.trimIndent()
        val s = ScenarioMd.parse(md)
        assertEquals(mapOf("name" to listOf("노을", "바다", "구름")), s.values)
        assertEquals("\"이름\" 필드에 \"\$name\"을 입력한다", s.steps.first(), "a Korean particle right after the name is not part of it")

        // a `$word` that names nothing is a typo once the scenario declares values, and one candidate is no choice
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(md.replace("\"\$name\"이 보인다", "\"\$nmae\"이 보인다")) }
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(md.replace("[노을, 바다, 구름]", "[노을]")) }
        // without `values:` a dollar sign is just text
        assertEquals(listOf("Verify the price \"\$price\" is shown"), ScenarioMd.parse("1. Verify the price \"\$price\" is shown").steps)
    }

    @Test
    fun `description is prose between frontmatter and first step, headings dropped`() {
        val s = ScenarioMd.parse(
            """
            ---
            name: x
            setup:
              launch: true
            ---

            # 제목은 무시

            이 시나리오는 탭 전환을 검증한다.
            두 번째 줄도 포함된다.

            1. Tap the "구독" tab
            2. Verify the "장르" chip is shown
            """.trimIndent()
        )
        assertEquals("이 시나리오는 탭 전환을 검증한다. 두 번째 줄도 포함된다.", s.description)
        assertEquals(2, s.steps.size)
    }

    @Test
    fun `sections split the steps by their headings, and a setup block ahead of them is the state they start from`() {
        val md = """
            ---
            name: 팔로우
            setup:
              deeplink: app://users/1
            ---

            팔로우 버튼은 누를 때마다 바뀐다.

            setup:
              ensure: 이 유저를 팔로우하고 있다
              by: "팔로우"를 누른다

            ## 팔로우 취소

            팔로우 중인 유저의 팔로우를 취소할 수 있다.

            1. "팔로우 취소"를 누른다
            2. "팔로우"가 보이는지 확인한다

            ## 팔로우 추가

            1. "팔로우"를 누른다
            2. "팔로우 취소"가 보이는지 확인한다
        """.trimIndent()
        val s = ScenarioMd.parse(md)

        assertEquals("팔로우 버튼은 누를 때마다 바뀐다.", s.description, "a section's prose is its own, not the scenario's")
        assertEquals(5, s.steps.size, "steps stay one list, numbered through the scenario")
        assertEquals(Scenario.Ensure("이 유저를 팔로우하고 있다", listOf("\"팔로우\"를 누른다")), s.ensure)
        assertEquals("이 유저를 팔로우하고 있다", s.steps[0], "the state is the run's first step: what the model is asked")
        assertEquals(listOf(ScenarioMd.PREPARATION to 0..0, "팔로우 취소" to 1..2, "팔로우 추가" to 3..4), s.sections.map { it.title to it.steps })
        assertEquals(listOf(true, false, false), s.sections.map { it.preparation })
        assertEquals("팔로우 버튼은 누를 때마다 바뀐다.", s.description, "the block is no prose")

        // several steps go one to a line under `by:`
        val several = ScenarioMd.parse(md.replace("  by: \"팔로우\"를 누른다", "  by:\n    - \"더보기\"를 누른다\n    - \"팔로우\"를 누른다"))
        assertEquals(listOf("\"더보기\"를 누른다", "\"팔로우\"를 누른다"), several.ensure!!.by)
        assertEquals(s.sections, several.sections)
        assertEquals("팔로우 중인 유저의 팔로우를 취소할 수 있다.", s.sections[1].description)

        // it says both what has to hold and what to do when it does not, once, for sections; a file's keys stay in the frontmatter
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(md.replace("  by: \"팔로우\"를 누른다\n", "")) }
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(md.replace("  ensure: 이 유저를 팔로우하고 있다\n", "")) }
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(md.replace("  ensure:", "  appState: member\n  ensure:")) }
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse("setup:\n  ensure: 팔로우하고 있다\n  by: \"팔로우\"를 누른다\n\n1. \"팔로우 취소\"를 누른다") }
        // how it was written before — a `## 준비` section whose one sentence the model had to carry out — is said, not run as a test
        val old = assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(md.replace("setup:\n  ensure: 이 유저를 팔로우하고 있다\n  by: \"팔로우\"를 누른다", "## 준비\n\n1. 팔로우하고 있지 않으면 \"팔로우\"를 눌러 팔로우한다")) }
        assertTrue("`ensure:`" in old.message!! && "`by:`" in old.message!!, old.message)
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(md.replace("팔로우 버튼은 누를 때마다 바뀐다.", "1. 앞에 놓인 스텝")) }
        assertTrue(ScenarioMd.parse("# 제목\n\n1. 스텝").sections.isEmpty(), "only `##` makes a section")

        // what is written under the steps is the author's memo: no step, and in no description (the report shows neither)
        val memo = ScenarioMd.parse(md.replace("2. \"팔로우\"가 보이는지 확인한다", "2. \"팔로우\"가 보이는지 확인한다\n\n메모: 이 계정은 42번 유저를 팔로우한 채로 저장돼 있다.") + "\n\n메모: 차단은 block.md가 본다.")
        assertEquals(s.steps, memo.steps)
        assertEquals(s.sections.map { it.description }, memo.sections.map { it.description })
        assertEquals("스펙 한 줄.", ScenarioMd.parse("스펙 한 줄.\n\n1. 스텝\n\n메모: 왜 이 경우만 쓰는지.").description)
    }

    @Test
    fun `a section may have a setup of its own, and a sentence may mention another screen`() {
        val s = ScenarioMd.parse("""
            작품 상세에서 코멘트를 쓰고 지우기.

            ## 추가
            코멘트를 써서 등록하면 작품 상세에 보인다.
            1. "등록"을 누른다

            ## 추가 뒤 활동 탭

            setup:
              entry: 나의왓챠-활동

            @나의왓챠-활동 코멘트 영역 맨 앞에 나온다.
            1. "방금 쓴 코멘트"가 보이는지 확인한다

            ## 추가 뒤 코멘트 목록
            setup:
              deeplink: app://users/1/comments
              appState: member-empty
            @활동상세 코멘트 목록 맨 위에 나온다.
            1. "방금 쓴 코멘트"가 보이는지 확인한다

            ## 남이 보면
            setup:
              appState: guest
            로그인하지 않으면 코멘트 쓰기가 없다.
            1. "코멘트 쓰기"가 없는지 확인한다

            ## 헤더
            헤더를 누르면 @활동상세로 간다.
            1. "전체 보기"를 누른다
        """.trimIndent())

        assertEquals(
            listOf(null, Scenario.Open(screen = "나의왓챠-활동"), Scenario.Open(deeplink = "app://users/1/comments", appState = "member-empty"), Scenario.Open(appState = "guest"), null),
            s.sections.map { it.open },
        )
        assertEquals("@나의왓챠-활동 코멘트 영역 맨 앞에 나온다.", s.sections[1].description, "the setup block is no part of its sentence")
        assertEquals(listOf(false, true, true, true, true), s.sections.map { it.looksElsewhere }, "a setup of its own or a mention makes it a look from somewhere else")
        assertEquals(listOf(true, true, false), s.sections.subList(1, 4).map { it.open!!.elsewhere }, "another account alone is the scenario's own place")

        // the block is the first thing under the heading, its keys are the three a section may change, each once and with a value
        assertEquals(null, ScenarioMd.parse("## 가\n설명.\nsetup:\n  deeplink: app://x\n1. 스텝").sections[0].open, "after the sentence it is prose")
        for (bad in listOf(
            "## 가\nsetup:\n  launch: true\n1. 스텝",               // the file's
            "## 가\nsetup:\n1. 스텝",                                 // empty
            "## 가\nsetup:\n  entry: 화면\n  deeplink: app://x\n1. 스텝", // one place
            "## 가\nsetup:\n  entry:\n1. 스텝",                      // no value
            "## 가\nsetup:\n  appState: 회원 계정\n1. 스텝",          // not a state name
            "## 준비\nsetup:\n  entry: 다른화면\n1. 지운다\n\n## 가\n1. 스텝", // the preparation is the scenario's own entry's
        )) assertFailsWith<IllegalArgumentException>(bad) { ScenarioMd.parse(bad) }

        // how a section's start and a mention were written before: said, not read as prose
        assertContains(assertFailsWith<IllegalArgumentException> { ScenarioMd.parse("## 가\nentry: 화면\n설명.\n1. 스텝") }.message!!, "`setup:` block")
        assertContains(assertFailsWith<IllegalArgumentException> { ScenarioMd.parse("[[화면]]에서도 보인다.\n\n1. 스텝") }.message!!, "`@화면`")
    }

    @Test
    fun `the file's setup may name a screen to start from, in place of an address`() {
        val s = ScenarioMd.parse("---\nsetup:\n  appState: member\n  entry: 나의왓챠-활동\n---\n1. 스텝")
        assertEquals("나의왓챠-활동", s.setup?.entry)
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse("---\nsetup:\n  entry: 화면\n  deeplink: app://x\n---\n1. 스텝") }
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse("---\nsetup:\n  entry: 화면\n  launch: true\n---\n1. 스텝") }
    }

    @Test
    fun `a mention ends where the longest known screen name does`() {
        val screens = listOf("나의왓챠-활동", "활동상세", "프로필 수정", "프로필")
        assertEquals(listOf("나의왓챠-활동", "활동상세"), Mentions.of("@나의왓챠-활동과 @활동상세, 다시 @활동상세", screens))
        assertEquals(listOf("헤더를 누르면 " to null, "활동상세" to "활동상세", "로 간다." to null), Mentions.parts("헤더를 누르면 @활동상세로 간다.", screens))
        assertEquals(listOf("프로필 수정"), Mentions.of("@프로필 수정의 링크가 바뀐다.", screens), "a name with a space, a particle right after it: the longest name wins")
        assertEquals(Mentions.norm("활동상세"), Mentions.norm(java.text.Normalizer.normalize("활동상세", java.text.Normalizer.Form.NFD)), "a directory name as macOS hands it out is the same screen")
        assertEquals(listOf("활동상세"), Mentions.of("@" + java.text.Normalizer.normalize("활동상세", java.text.Normalizer.Form.NFD) + "에 나온다", screens))

        // an address is no mention; an `@` that names no screen is left as text and reported as unknown
        assertFalse(Mentions.has("simul201@watcha.com으로 로그인한 계정"))
        assertTrue(Mentions.has("(@활동상세)"))
        assertEquals(listOf("없는화면에도" to null).map { it.first }, Mentions.unknown("@없는화면에도 @활동상세에도 보인다", screens))
        assertEquals(listOf("@없는화면 그대로" to null), Mentions.parts("@없는화면 그대로", screens))
    }

    @Test
    fun `a screen's parts line reads top to bottom - a name is a part, a bracketed row the tabs`() {
        fun slots(text: String) = ScreenMd.parse(text, "나의 왓챠/_screen.md")?.slots?.map { it.part ?: it.tabs }
        val expected = listOf("상단 바", "프로필 헤더", listOf("홈", "활동", "좋아요", "캘린더"), "하단 바")
        assertEquals(expected, slots("---\nparts: [상단 바, 프로필 헤더, [홈, 활동, 좋아요, 캘린더], 하단 바]\n---\n\n내 프로필.\n"))
        assertEquals(expected, slots("---\nparts:\n  - 상단 바\n  - 프로필 헤더\n  - [홈, 활동, 좋아요, 캘린더]\n  - 하단 바\n---\n"), "one a line reads the same")
        assertEquals(null, ScreenMd.parse("---\n---\n화면 설명만.\n", "x"), "a file without the line says nothing of the order")
        val layout = ScreenMd.parse("---\nparts: [상단 바, [홈, 활동]]\n---", "x")!!
        assertEquals(listOf("상단 바") to listOf("홈", "활동"), layout.parts to layout.tabs)

        for (bad in listOf(
            "---\nparts: 상단 바\n---",                         // not a list
            "---\nparts: [상단 바, [홈, 활동], [a, b]]\n---",     // one row of tabs
            "---\nparts: [상단 바, 상단 바]\n---",               // twice
            "---\nparts: [상단 바, [홈, [활동]]]\n---",          // a row inside a row
            "---\nparts: [상단 바, [홈, 활동]\n---",             // unclosed
        )) assertFailsWith<IllegalArgumentException>(bad) { ScreenMd.parse(bad, "x") }
    }
}
