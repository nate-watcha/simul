package dev.nate.uiagent.cli

import dev.nate.uiagent.el
import dev.nate.uiagent.Point
import dev.nate.uiagent.device.Among
import kotlin.test.Test
import kotlin.test.assertEquals

class RecorderTest {

    @Test
    fun `records tap with grounding target and skips guard errors`() {
        val r = StepRecorder(1)
        val target = el("그린북", interactions = listOf("clickable"), center = Point(360, 815))

        r.after("tap", listOf("target" to "없는거"), null, "ERROR: no element matching '없는거'")
        r.after("tap", listOf("target" to "그린북"), target, "Tapped '그린북'.\nLAYOUT DIFF: ...")
        r.after("report", listOf("status" to "PASSED", "reason" to "ok"), null, "Verdict recorded")

        assertEquals(1, r.actions.size)
        val a = r.actions[0]
        assertEquals("tap", a.tool)
        assertEquals(TraceTarget(null, "그린북", Point(360, 815)), a.target)
    }

    @Test
    fun `a quoted anchor the element carries is recorded as the target instead of its full label`() {
        // Google Play's payment row: the card name changes with whatever the account paid with last.
        val row = el("Test card, always declines. Change payment method", interactions = listOf("clickable"), center = Point(360, 636))
        val r = StepRecorder(1, anchors = listOf("Change payment method"))
        r.after("tap", listOf("target" to "Test card, always declines. Change payment method"), row, "Tapped")
        assertEquals(TraceTarget(null, "Change payment method", Point(360, 636)), r.actions.single().target)

        // no quoted anchor on the element: the full label, as before
        val plain = StepRecorder(1, anchors = listOf("Subscribe"))
        plain.after("tap", listOf("target" to "x"), row, "Tapped")
        assertEquals("Test card, always declines. Change payment method", plain.actions.single().target?.label)
    }

    @Test
    fun `an element the step did not name is recorded by the id its tap answers to and its place among those sharing it`() {
        val tag = "liked_collection_card"
        // the card itself, holding whatever title it had that day
        val card = el("문화다양성 주간", resourceId = tag, interactions = listOf("clickable"), center = Point(360, 486))
        val r = StepRecorder(1)
        r.after("tap", listOf("target" to "@x360y486"), card, "Tapped", Among(tag, 0))
        assertEquals(TraceTarget(tag, "문화다양성 주간", Point(360, 486), nth = 0), r.actions.single().target)

        // a title inside the second card: the tap lands on the card, so the card's id and place are the target
        val title = el("노동 테마 챌린지", kind = "label", center = Point(339, 1172))
        val inside = StepRecorder(1)
        inside.after("tap", listOf("target" to "노동 테마 챌린지"), title, "Tapped", Among(tag, 1))
        assertEquals(TraceTarget(tag, "노동 테마 챌린지", Point(339, 1172), nth = 1), inside.actions.single().target)
    }

    @Test
    fun `an element the step named keeps the name — its place is not written, and a card's id is not lent to it`() {
        val tag = "activity_poster"
        val poster = el("치이카와", resourceId = tag, interactions = listOf("clickable"), center = Point(120, 640))
        val r = StepRecorder(1, anchors = listOf("치이카와"))
        r.after("tap", listOf("target" to "치이카와"), poster, "Tapped", Among(tag, 2))
        assertEquals(TraceTarget(tag, "치이카와", Point(120, 640)), r.actions.single().target)

        val title = el("치이카와", kind = "label", center = Point(120, 700))
        val inside = StepRecorder(1, anchors = listOf("치이카와"))
        inside.after("tap", listOf("target" to "치이카와"), title, "Tapped", Among(tag, 2))
        assertEquals(TraceTarget(null, "치이카와", Point(120, 700)), inside.actions.single().target)
    }

    @Test
    fun `records scrollToFind args in call order, even NOT_FOUND explorations`() {
        val r = StepRecorder(1)
        r.after(
            "scrollToFind",
            listOf("scrollable" to "recycler_view", "target" to "그린북", "direction" to "down"),
            null,
            "NOT_FOUND: '그린북' did not appear...",
        )
        assertEquals(listOf("scrollable", "target", "direction"), r.actions[0].args.keys.toList())
        assertEquals("그린북", r.actions[0].args["target"])
    }

    @Test
    fun `quoted labels present on screen are the whole evidence`() {
        val before = listOf(el("구독", id = 0))
        val after = listOf(
            el("구독", id = 0),
            el("그린북", id = 1, center = Point(1, 1)), // dynamic content title — must NOT leak in
            el("재생하기", id = 2, center = Point(2, 2)),
            el("공유", id = 3, center = Point(3, 3)),
        )
        val ev0 = extractEvidence("Verify \"재생하기\" 버튼이 보이는지 확인", before, after, emptySet())
        val ev = ev0.appeared
        assertEquals(listOf("재생하기"), ev)
    }

    @Test
    fun `free-text labels are never harvested — only resourceIds of new nodes`() {
        val before = listOf(el("탭", id = 0))
        val after = listOf(
            el("탭", id = 0),
            el("5", id = 1, center = Point(1, 1)), // banner page indicator — no id, no label harvest
            el("오늘만 무료! 이달의 웹툰", id = 2, center = Point(2, 2)), // dynamic content — ignored
            el("쿠폰 등록", resourceId = "couponRegister", id = 3, center = Point(3, 3)),
            el(null, resourceId = "couponList", id = 4, center = Point(4, 4)),
        )
        val ev = extractEvidence("Go back", before, after, emptySet())
        assertEquals(listOf("couponRegister", "couponList"), ev.appeared)
    }

    @Test
    fun `volatile keys are excluded from the id harvest`() {
        val before = listOf(el("탭", id = 0))
        val after = listOf(
            el("탭", id = 0),
            el("배너A", resourceId = "banner", id = 1, center = Point(1, 1)),
            el("상세", resourceId = "detailHeader", id = 2, center = Point(2, 2)),
        )
        val ev = extractEvidence("Tap \"없는라벨\"", before, after, volatileKeys = setOf("배너A|banner"))
        assertEquals(listOf("detailHeader"), ev.appeared)
    }

    @Test
    fun `a scroll step harvests no resourceIds — what scrolled into view depends on where the fling stopped`() {
        // stone owner-topbar-scroll 2026-11-05: the header clipped at the top edge when recorded
        // was scrolled past on replay, and the step broke on an id nobody had asked for
        val before = listOf(el("탭", id = 0))
        val after = listOf(
            el("탭", id = 0),
            el("취향분석", resourceId = "taste_analysis_header", id = 1, center = Point(360, 27)),
            el("컬렉션", resourceId = "collections_header", id = 2, center = Point(360, 670)),
        )
        val ev = extractEvidence("아래로 스크롤해 \"collections_header\"를 찾는다", before, after, emptySet(), scrolled = true)
        assertEquals(listOf("collections_header"), ev.appeared)
    }

    // ------------------------------------------------------------ state evidence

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
        val ev = extractEvidence("Tap the \"구독\" tab", before, after, emptySet())
        assertEquals(listOf("구독"), ev.appeared)
        assertEquals(listOf(StateEvidence("구독", "selected")), ev.states)
    }

    @Test
    fun `transient focused state is not asserted`() {
        val before = listOf(el("검색", id = 0, interactions = listOf("focusable")))
        val after = listOf(el("검색", id = 0, interactions = listOf("focusable"), state = listOf("focused")))
        val ev = extractEvidence("Tap \"검색\"", before, after, emptySet())
        assertEquals(emptyList(), ev.states)
    }

    @Test
    fun `a quoted element's current stable state is asserted even without a change`() {
        // launch tab: 구독 is already selected before the tap — still worth asserting
        val screen = listOf(el("구독", id = 0, state = listOf("selected")))
        val ev = extractEvidence("Tap the \"구독\" tab", screen, screen, emptySet())
        assertEquals(listOf(StateEvidence("구독", "selected")), ev.states)
    }

    @Test
    fun `state evidence is keyed by resourceId when the element has one`() {
        val before = listOf(el("보관함", resourceId = "tab_library", id = 0))
        val after = listOf(el("보관함", resourceId = "tab_library", id = 0, state = listOf("selected")))
        val ev = extractEvidence("Tap the \"보관함\" tab", before, after, emptySet())
        assertEquals(listOf(StateEvidence("tab_library", "selected")), ev.states)
    }

}
