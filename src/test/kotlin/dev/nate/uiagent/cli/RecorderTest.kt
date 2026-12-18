package dev.nate.uiagent.cli

import dev.nate.uiagent.el
import dev.nate.uiagent.Point
import dev.nate.uiagent.device.Among
import kotlin.test.Test
import kotlin.test.assertEquals

class RecorderTest {

    @Test
    fun `records tap with grounding target and skips guard errors`() {
        val recorder = StepRecorder(1)
        val target = el("그린북", interactions = listOf("clickable"), center = Point(360, 815))

        recorder.after("tap", listOf("target" to "없는거"), null, "ERROR: no element matching '없는거'")
        recorder.after("tap", listOf("target" to "그린북"), target, "Tapped '그린북'.\nLAYOUT DIFF: ...")
        recorder.after("report", listOf("status" to "PASSED", "reason" to "ok"), null, "Verdict recorded")

        assertEquals(1, recorder.actions.size)
        val action = recorder.actions[0]
        assertEquals("tap", action.tool)
        assertEquals(TraceTarget(null, "그린북", Point(360, 815), labelIsWhole = true), action.target)
    }

    @Test
    fun `a quoted anchor the element carries is recorded as the target instead of its full label`() {
        val paymentRow = el("Test card, always declines. Change payment method", interactions = listOf("clickable"), center = Point(360, 636))
        val quotingPartOfTheRow = StepRecorder(1, stepQuotes = listOf("Change payment method"))
        quotingPartOfTheRow.after("tap", listOf("target" to "Test card, always declines. Change payment method"), paymentRow, "Tapped")
        assertEquals(TraceTarget(null, "Change payment method", Point(360, 636)), quotingPartOfTheRow.actions.single().target)

        val quotingTheWholeRow = StepRecorder(1, stepQuotes = listOf("Test card, always declines. Change payment method"))
        quotingTheWholeRow.after("tap", listOf("target" to "x"), paymentRow, "Tapped")
        assertEquals(true, quotingTheWholeRow.actions.single().target?.labelIsWhole, "a quote that is all the element reads is kept as its whole label")

        val quotingSomethingElse = StepRecorder(1, stepQuotes = listOf("Subscribe"))
        quotingSomethingElse.after("tap", listOf("target" to "x"), paymentRow, "Tapped")
        assertEquals(TraceTarget(null, "Test card, always declines. Change payment method", Point(360, 636), labelIsWhole = true), quotingSomethingElse.actions.single().target)
    }

    @Test
    fun `an element the step did not name is recorded by the id its tap answers to and its place among those sharing it`() {
        val cardId = "liked_collection_card"
        val card = el("문화다양성 주간", resourceId = cardId, interactions = listOf("clickable"), center = Point(360, 486))
        val tappedTheCard = StepRecorder(1)
        tappedTheCard.after("tap", listOf("target" to "@x360y486"), card, "Tapped", Among(cardId, 0))
        assertEquals(TraceTarget(cardId, "문화다양성 주간", Point(360, 486), nth = 0, labelIsWhole = true), tappedTheCard.actions.single().target)

        val titleInSecondCard = el("노동 테마 챌린지", kind = "label", center = Point(339, 1172))
        val tappedTheTitle = StepRecorder(1)
        tappedTheTitle.after("tap", listOf("target" to "노동 테마 챌린지"), titleInSecondCard, "Tapped", Among(cardId, 1))
        assertEquals(TraceTarget(cardId, "노동 테마 챌린지", Point(339, 1172), nth = 1, labelIsWhole = true), tappedTheTitle.actions.single().target)
    }

    @Test
    fun `an element the step named keeps the name — its place is not written, and a card's id is not lent to it`() {
        val posterId = "activity_poster"
        val poster = el("치이카와", resourceId = posterId, interactions = listOf("clickable"), center = Point(120, 640))
        val tappedThePoster = StepRecorder(1, stepQuotes = listOf("치이카와"))
        tappedThePoster.after("tap", listOf("target" to "치이카와"), poster, "Tapped", Among(posterId, 2))
        assertEquals(TraceTarget(posterId, "치이카와", Point(120, 640), labelIsWhole = true), tappedThePoster.actions.single().target)

        val titleInThePoster = el("치이카와", kind = "label", center = Point(120, 700))
        val tappedTheTitle = StepRecorder(1, stepQuotes = listOf("치이카와"))
        tappedTheTitle.after("tap", listOf("target" to "치이카와"), titleInThePoster, "Tapped", Among(posterId, 2))
        assertEquals(TraceTarget(null, "치이카와", Point(120, 700), labelIsWhole = true), tappedTheTitle.actions.single().target)
    }

    @Test
    fun `records scrollToFind args in call order, even NOT_FOUND explorations`() {
        val recorder = StepRecorder(1)
        recorder.after(
            "scrollToFind",
            listOf("scrollable" to "recycler_view", "target" to "그린북", "direction" to "down"),
            null,
            "NOT_FOUND: '그린북' did not appear...",
        )
        assertEquals(listOf("scrollable", "target", "direction"), recorder.actions[0].args.keys.toList())
        assertEquals("그린북", recorder.actions[0].args["target"])
    }

    @Test
    fun `quoted labels present on screen are the whole evidence`() {
        val before = listOf(el("구독", id = 0))
        val after = listOf(
            el("구독", id = 0),
            el("그린북", id = 1, center = Point(1, 1)),
            el("재생하기", id = 2, center = Point(2, 2)),
            el("공유", id = 3, center = Point(3, 3)),
        )
        val evidence = extractEvidence("Verify \"재생하기\" 버튼이 보이는지 확인", before, after, emptySet())
        assertEquals(listOf("재생하기"), evidence.appeared)
    }

    @Test
    fun `free-text labels are never harvested — only resourceIds of new nodes`() {
        val before = listOf(el("탭", id = 0))
        val after = listOf(
            el("탭", id = 0),
            el("5", id = 1, center = Point(1, 1)),
            el("오늘만 무료! 이달의 웹툰", id = 2, center = Point(2, 2)),
            el("쿠폰 등록", resourceId = "couponRegister", id = 3, center = Point(3, 3)),
            el(null, resourceId = "couponList", id = 4, center = Point(4, 4)),
        )
        val evidence = extractEvidence("Go back", before, after, emptySet())
        assertEquals(listOf("couponRegister", "couponList"), evidence.appeared)
    }

    @Test
    fun `volatile keys are excluded from the id harvest`() {
        val before = listOf(el("탭", id = 0))
        val after = listOf(
            el("탭", id = 0),
            el("배너A", resourceId = "banner", id = 1, center = Point(1, 1)),
            el("상세", resourceId = "detailHeader", id = 2, center = Point(2, 2)),
        )
        val evidence = extractEvidence("Tap \"없는라벨\"", before, after, volatileKeys = setOf("배너A|banner"))
        assertEquals(listOf("detailHeader"), evidence.appeared)
    }

    @Test
    fun `a state of a volatile element is no evidence, whether it is named by a label, an id or both`() {
        val before = listOf(el("탭", id = 0))
        val after = listOf(
            el("탭", id = 0),
            el("배너A", resourceId = "banner", state = listOf("selected"), id = 1, center = Point(1, 1)),
            el("자막", state = listOf("checked"), id = 2, center = Point(2, 2)),
            el("구독", resourceId = "subscribe", state = listOf("selected"), id = 3, center = Point(3, 3)),
        )
        val evidence = extractEvidence("Go on", before, after, volatileKeys = setOf("배너A|banner", "자막"))
        assertEquals(listOf(StateEvidence("subscribe", "selected")), evidence.states)
    }

    @Test
    fun `a scroll step harvests no resourceIds — what scrolled into view depends on where the fling stopped`() {
        val before = listOf(el("탭", id = 0))
        val after = listOf(
            el("탭", id = 0),
            el("취향분석", resourceId = "taste_analysis_header", id = 1, center = Point(360, 27)),
            el("컬렉션", resourceId = "collections_header", id = 2, center = Point(360, 670)),
        )
        val evidence = extractEvidence("아래로 스크롤해 \"collections_header\"를 찾는다", before, after, emptySet(), scrolled = true)
        assertEquals(listOf("collections_header"), evidence.appeared)
    }

    @Test
    fun `a tab gaining selected during the step becomes state evidence`() {
        val before = listOf(
            el("구독", id = 0, interactions = listOf("clickable")),
            el("웹툰", id = 1, state = listOf("selected"), center = Point(1, 1)),
        )
        val after = listOf(
            el("구독", id = 0, interactions = listOf("clickable"), state = listOf("selected")),
            el("웹툰", id = 1, center = Point(1, 1)),
        )
        val evidence = extractEvidence("Tap the \"구독\" tab", before, after, emptySet())
        assertEquals(listOf("구독"), evidence.appeared)
        assertEquals(listOf(StateEvidence("구독", "selected")), evidence.states)
    }

    @Test
    fun `transient focused state is not asserted`() {
        val before = listOf(el("검색", id = 0, interactions = listOf("focusable")))
        val after = listOf(el("검색", id = 0, interactions = listOf("focusable"), state = listOf("focused")))
        val evidence = extractEvidence("Tap \"검색\"", before, after, emptySet())
        assertEquals(emptyList(), evidence.states)
    }

    @Test
    fun `a quoted element's current stable state is asserted even without a change`() {
        val alreadySelected = listOf(el("구독", id = 0, state = listOf("selected")))
        val evidence = extractEvidence("Tap the \"구독\" tab", alreadySelected, alreadySelected, emptySet())
        assertEquals(listOf(StateEvidence("구독", "selected")), evidence.states)
    }

    @Test
    fun `state evidence is keyed by resourceId when the element has one`() {
        val before = listOf(el("보관함", resourceId = "tab_library", id = 0))
        val after = listOf(el("보관함", resourceId = "tab_library", id = 0, state = listOf("selected")))
        val evidence = extractEvidence("Tap the \"보관함\" tab", before, after, emptySet())
        assertEquals(listOf(StateEvidence("tab_library", "selected")), evidence.states)
    }

    @Test
    fun `a state turned off is evidence — the element is there without it`() {
        val liked = listOf(
            el("좋아요", resourceId = "textLike", id = 0, state = listOf("selected")),
            el(resourceId = "imgLike", id = 1, state = listOf("checked"), center = Point(1, 1)),
        )
        val notLiked = listOf(el("좋아요", resourceId = "textLike", id = 0), el(resourceId = "imgLike", id = 1, center = Point(1, 1)))
        val turnedOff = listOf(StateEvidence("textLike", "selected", on = false), StateEvidence("imgLike", "checked", on = false))

        val cancel = extractEvidence("\"좋아요\"를 누른다", liked, notLiked, emptySet())
        assertEquals(turnedOff.toSet(), cancel.states.toSet())
        assertEquals(setOf("textLike≠selected", "imgLike≠checked"), cancel.states.map { it.toString() }.toSet())

        val lookQuotingIt = "\"좋아요\"가 selected 상태가 아닌지 확인한다"
        val look = extractEvidence(lookQuotingIt, notLiked, notLiked, emptySet(), turnedOffByLastAction = turnedOff)
        assertEquals(listOf(StateEvidence("textLike", "selected", on = false)), look.states, "the quoted element only")
        assertEquals(emptyList(), extractEvidence(lookQuotingIt, notLiked, notLiked, emptySet()).states)
        assertEquals(emptyList(), extractEvidence("\"좋아요\"를 본다", liked, liked, emptySet(), turnedOffByLastAction = turnedOff).states.filterNot { it.on },
            "on again: not off")
        val lookQuotingNothing = Evidence(emptyList(), emptyList())
        assertEquals(turnedOff, lookQuotingNothing.orLeftBy(emptyList(), notLiked, turnedOff).states)
        assertEquals(emptyList(), lookQuotingNothing.orLeftBy(emptyList(), liked, turnedOff).states)
    }

    @Test
    fun `a state that left is not evidence when it moved, went with its screen, or the step scrolled`() {
        val liked = listOf(el("좋아요", resourceId = "textLike", id = 0, state = listOf("selected")))
        val notLiked = listOf(el("좋아요", resourceId = "textLike", id = 0))

        val homeTabSelected = listOf(el("홈", resourceId = "tab_home", id = 0, state = listOf("selected")), el("활동", resourceId = "tab_activity", id = 1, center = Point(1, 1)))
        val activityTabSelected = listOf(el("홈", resourceId = "tab_home", id = 0), el("활동", resourceId = "tab_activity", id = 1, state = listOf("selected"), center = Point(1, 1)))
        assertEquals(listOf(StateEvidence("tab_activity", "selected")), extractEvidence("\"활동\"을 누른다", homeTabSelected, activityTabSelected, emptySet()).states)

        val cellChecked = listOf(el("좋아요", id = 0, state = listOf("checked")), el("활동", resourceId = "tab_activity", id = 1, center = Point(1, 1)))
        val cellUncheckedAndTabSelected = listOf(el("좋아요", id = 0), el("활동", resourceId = "tab_activity", id = 1, state = listOf("selected"), center = Point(1, 1)))
        assertEquals(setOf("tab_activity=selected", "좋아요≠checked"),
            extractEvidence("누른다", cellChecked, cellUncheckedAndTabSelected, emptySet()).states.map { it.toString() }.toSet())

        val anotherScreen = listOf(el("검색", id = 0))
        assertEquals(emptyList(), extractEvidence("뒤로 간다", liked, anotherScreen, emptySet()).states)

        val bothCellsChecked = listOf(el("a", resourceId = "like", id = 0, state = listOf("checked")), el("b", resourceId = "like", id = 1, state = listOf("checked"), center = Point(1, 1)))
        val oneCellStillChecked = listOf(el("a", resourceId = "like", id = 0), el("b", resourceId = "like", id = 1, state = listOf("checked"), center = Point(1, 1)))
        assertEquals(emptyList(), extractEvidence("첫 번째 좋아요를 누른다", bothCellsChecked, oneCellStillChecked, emptySet()).states)

        assertEquals(emptyList(), extractEvidence("아래로 스크롤한다", liked, notLiked, emptySet(), scrolled = true).states)
    }
}
