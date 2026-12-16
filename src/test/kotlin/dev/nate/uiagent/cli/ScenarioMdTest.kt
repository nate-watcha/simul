package dev.nate.uiagent.cli

import dev.nate.uiagent.device.DevicePins
import dev.nate.uiagent.device.DeviceSetting
import java.text.Normalizer
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScenarioMdTest {

    private fun refusalOf(md: String): String = assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(md) }.message.orEmpty()

    private fun assertRefused(md: String) {
        assertFailsWith<IllegalArgumentException>(md) { ScenarioMd.parse(md) }
    }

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
        assertEquals(expected, s.setup?.device)
        assertEquals(listOf(expected, expected), s.variants().map { it.setup?.device })
        assertEquals(DevicePins.NONE, ScenarioMd.parse("---\nname: plain\nsetup:\n  launch: true\n---\n1. x \"y\"").setup?.device)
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

        val variants = s.variants()
        assertEquals(listOf("play-from-detail@member", "play-from-detail@nosub", "play-from-detail@guest"), variants.map { it.name })
        assertEquals(listOf("member", "nosub", "guest"), variants.map { it.state })
        val (member, nosub, guest) = variants
        assertEquals(listOf("player", "billing"), member.tags)
        assertEquals("Tap the \"왓챠 인기작\" row", member.steps[0], "steps without criteria are shared verbatim")
        assertEquals("Tap the \"btn_play\" button :: the \"screen:player\" screen should be shown", member.steps[2])
        assertEquals("Tap the \"btn_play\" button :: the \"screen:subscribe\" screen should be shown", nosub.steps[2], "-> is accepted too")
        assertEquals("Tap the \"btn_play\" button :: the \"btn_login\" button should be shown", guest.steps[2])

        assertEquals("member", member.setup?.appState)
        assertEquals("member", member.precondition)
        assertEquals(true, member.setup?.launch, "the shared setup is kept")
        assertEquals("guest", guest.setup?.appState, "guest restores guest.tar when it exists, else just pm clear (AdbOps)")
        assertEquals("guest", guest.precondition)

        assertEquals(nosub, s.variant("nosub"))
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
        val unknownState = refusalOf("---\nname: x\nstates: [member]\n---\n1. Tap \"a\"\n   :: guset → \"b\" is shown\n")
        assertTrue("guset" in unknownState, unknownState)

        val boundWithoutStates = refusalOf("---\nname: x\n---\n1. Tap \"a\"\n   :: member → \"b\" is shown\n")
        assertTrue("states:" in boundWithoutStates, boundWithoutStates)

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

        val namingUndeclaredValue = md.replace("\"\$name\"이 보인다", "\"\$nmae\"이 보인다")
        val withOneCandidate = md.replace("[노을, 바다, 구름]", "[노을]")
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(namingUndeclaredValue) }
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(withOneCandidate) }
        val dollarWithoutValuesDeclared = "1. Verify the price \"\$price\" is shown"
        assertEquals(listOf("Verify the price \"\$price\" is shown"), ScenarioMd.parse(dollarWithoutValuesDeclared).steps)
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
        val ensureBlock = "setup:\n  ensure: 이 유저를 팔로우하고 있다\n  by: \"팔로우\"를 누른다"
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

        val withSeveralBySteps = ScenarioMd.parse(md.replace("  by: \"팔로우\"를 누른다", "  by:\n    - \"더보기\"를 누른다\n    - \"팔로우\"를 누른다"))
        assertEquals(listOf("\"더보기\"를 누른다", "\"팔로우\"를 누른다"), withSeveralBySteps.ensure?.by)
        assertEquals(s.sections, withSeveralBySteps.sections)
        assertEquals("팔로우 중인 유저의 팔로우를 취소할 수 있다.", s.sections[1].description)

        val withoutBy = md.replace("  by: \"팔로우\"를 누른다\n", "")
        val withoutEnsure = md.replace("  ensure: 이 유저를 팔로우하고 있다\n", "")
        val withFrontmatterKeyInBlock = md.replace("  ensure:", "  appState: member\n  ensure:")
        val ensureWithoutSections = "setup:\n  ensure: 팔로우하고 있다\n  by: \"팔로우\"를 누른다\n\n1. \"팔로우 취소\"를 누른다"
        for (refused in listOf(withoutBy, withoutEnsure, withFrontmatterKeyInBlock, ensureWithoutSections)) {
            assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(refused) }
        }
        val preparationAsSection = refusalOf(md.replace(ensureBlock, "## 준비\n\n1. 팔로우하고 있지 않으면 \"팔로우\"를 눌러 팔로우한다"))
        assertTrue("`ensure:`" in preparationAsSection && "`by:`" in preparationAsSection, preparationAsSection)
        val withStepAheadOfFirstSection = md.replace("팔로우 버튼은 누를 때마다 바뀐다.", "1. 앞에 놓인 스텝")
        assertFailsWith<IllegalArgumentException> { ScenarioMd.parse(withStepAheadOfFirstSection) }
        assertTrue(ScenarioMd.parse("# 제목\n\n1. 스텝").sections.isEmpty(), "only `##` makes a section")

        val withNotesUnderSteps = ScenarioMd.parse(
            md.replace("2. \"팔로우\"가 보이는지 확인한다", "2. \"팔로우\"가 보이는지 확인한다\n\n메모: 이 계정은 42번 유저를 팔로우한 채로 저장돼 있다.") + "\n\n메모: 차단은 block.md가 본다."
        )
        assertEquals(s.steps, withNotesUnderSteps.steps)
        assertEquals(s.sections.map { it.description }, withNotesUnderSteps.sections.map { it.description })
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
            listOf(null, Scenario.Open(entry = "나의왓챠-활동"), Scenario.Open(deeplink = "app://users/1/comments", appState = "member-empty"), Scenario.Open(appState = "guest"), null),
            s.sections.map { it.open },
        )
        assertEquals("@나의왓챠-활동 코멘트 영역 맨 앞에 나온다.", s.sections[1].description, "the setup block is no part of its sentence")
        assertTrue(s.sections.none { it.looksElsewhere }, "a setup of its own or a mention is still a stage of the flow — only a check handed over is a look from somewhere else")
        assertEquals(listOf(true, true, false), s.sections.subList(1, 4).mapNotNull { it.open?.elsewhere }, "another account alone is the scenario's own place")

        assertEquals(null, ScenarioMd.parse("## 가\n설명.\nsetup:\n  deeplink: app://x\n1. 스텝").sections[0].open, "after the sentence it is prose")
        val withFrontmatterKey = "## 가\nsetup:\n  launch: true\n1. 스텝"
        val withEmptyBlock = "## 가\nsetup:\n1. 스텝"
        val withEntryAndDeeplink = "## 가\nsetup:\n  entry: 화면\n  deeplink: app://x\n1. 스텝"
        val withKeyWithoutValue = "## 가\nsetup:\n  entry:\n1. 스텝"
        val withInvalidStateName = "## 가\nsetup:\n  appState: 회원 계정\n1. 스텝"
        val underPreparationHeading = "## 준비\nsetup:\n  entry: 다른화면\n1. 지운다\n\n## 가\n1. 스텝"
        listOf(withFrontmatterKey, withEmptyBlock, withEntryAndDeeplink, withKeyWithoutValue, withInvalidStateName, underPreparationHeading).forEach(::assertRefused)

        val sectionSetupKeyOutsideBlock = "## 가\nentry: 화면\n설명.\n1. 스텝"
        val bracketedMention = "[[화면]]에서도 보인다.\n\n1. 스텝"
        assertContains(refusalOf(sectionSetupKeyOutsideBlock), "`setup:` block")
        assertContains(refusalOf(bracketedMention), "`@화면`")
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
        val decomposedByMacOs = Normalizer.normalize("활동상세", Normalizer.Form.NFD)
        assertEquals(listOf("나의왓챠-활동", "활동상세"), Mentions.of("@나의왓챠-활동과 @활동상세, 다시 @활동상세", screens))
        assertEquals(listOf("헤더를 누르면 " to null, "활동상세" to "활동상세", "로 간다." to null), Mentions.parts("헤더를 누르면 @활동상세로 간다.", screens))
        assertEquals(listOf("프로필 수정"), Mentions.of("@프로필 수정의 링크가 바뀐다.", screens), "a name with a space, a particle right after it: the longest name wins")
        assertEquals(Mentions.norm("활동상세"), Mentions.norm(decomposedByMacOs), "a directory name as macOS hands it out is the same screen")
        assertEquals(listOf("활동상세"), Mentions.of("@" + decomposedByMacOs + "에 나온다", screens))

        assertFalse(Mentions.has("simul201@watcha.com으로 로그인한 계정"))
        assertTrue(Mentions.has("(@활동상세)"))
        assertEquals(listOf("없는화면에도"), Mentions.unknown("@없는화면에도 @활동상세에도 보인다", screens))
        assertEquals(listOf("@없는화면 그대로" to null), Mentions.parts("@없는화면 그대로", screens))
    }

    @Test
    fun `a screen's parts line reads top to bottom - a name is a part, a bracketed row the tabs`() {
        fun slots(text: String) = ScreenMd.parse(text, "나의 왓챠/_screen.md")?.slots?.map { it.part ?: it.tabs }
        val expected = listOf("상단 바", "프로필 헤더", listOf("홈", "활동", "좋아요", "캘린더"), "하단 바")
        assertEquals(expected, slots("---\nparts: [상단 바, 프로필 헤더, [홈, 활동, 좋아요, 캘린더], 하단 바]\n---\n\n내 프로필.\n"))
        assertEquals(expected, slots("---\nparts:\n  - 상단 바\n  - 프로필 헤더\n  - [홈, 활동, 좋아요, 캘린더]\n  - 하단 바\n---\n"), "one a line reads the same")
        assertEquals(null, ScreenMd.parse("---\n---\n화면 설명만.\n", "x"), "a file without the line says nothing of the order")
        val layout = ScreenMd.parse("---\nparts: [상단 바, [홈, 활동]]\n---", "x")
        assertEquals(listOf("상단 바") to listOf("홈", "활동"), layout?.parts to layout?.tabs)

        val notAList = "---\nparts: 상단 바\n---"
        val withTwoTabRows = "---\nparts: [상단 바, [홈, 활동], [a, b]]\n---"
        val namingAPartTwice = "---\nparts: [상단 바, 상단 바]\n---"
        val withRowInsideRow = "---\nparts: [상단 바, [홈, [활동]]]\n---"
        val unclosed = "---\nparts: [상단 바, [홈, 활동]\n---"
        for (bad in listOf(notAList, withTwoTabRows, namingAPartTwice, withRowInsideRow, unclosed)) {
            assertFailsWith<IllegalArgumentException>(bad) { ScreenMd.parse(bad, "x") }
        }
    }
}
