package dev.nate.uiagent.device

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.FakeDevice
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.LogicalLayout
import dev.nate.uiagent.Point
import dev.nate.uiagent.el
import dev.nate.uiagent.layout
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun settledOn(vararg screens: LogicalLayout) = FakeDevice(*screens.flatMap { listOf(it, it) }.toTypedArray())

private fun observing(device: Device, listener: ActionListener? = null, app: String? = null) =
    DeviceController(device, settleIntervalMs = 0, listener = listener, app = app).also { it.fullLayout() }

private fun afterEachTool(record: (resolved: LogicalElement?, among: Among?) -> Unit) = object : ActionListener {
    override fun after(tool: String, args: List<Pair<String, String>>, resolved: LogicalElement?, result: String, among: Among?) =
        record(resolved, among)
}

class DeviceControllerTest {

    @Test
    fun `a tap is reported with the id it answers to and its place among the elements sharing that id`() {
        val tag = "liked_collection_card"
        fun card(y: Int) = el(resourceId = tag, interactions = listOf("clickable"), center = Point(360, y), parentId = 0)
        val screen = layout(
            el(interactions = listOf("scrollable"), center = Point(360, 700)),
            card(486), el("문화다양성 주간", kind = "label", center = Point(360, 563), parentId = 1),
            card(1025), el("노동 테마 챌린지", kind = "label", center = Point(339, 1172), parentId = 3),
            el("컬렉션 추가하기", interactions = listOf("clickable"), center = Point(360, 1230)),
        )
        val seen = mutableListOf<Among?>()
        val c = observing(FakeDevice(screen), afterEachTool { _, among -> seen += among })

        val secondCard = "@x360y1025"
        val secondCardTitle = "노동 테마 챌린지"
        val firstCardTitle = "문화다양성 주간"
        val buttonWithNoIdOnOrAroundIt = "컬렉션 추가하기"
        listOf(secondCard, secondCardTitle, firstCardTitle, buttonWithNoIdOnOrAroundIt).forEach { c.tap(it) }

        assertEquals(listOf(Among(tag, 1), Among(tag, 1), Among(tag, 0), null), seen)
    }

    @Test
    fun `tap resolves label to coordinates and reports the diff`() {
        val tab = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176))
        val before = layout(tab, el("구독"))
        val after = layout(tab.copy(state = listOf("selected")), el("구독"), el("웹툰 홈 배너", interactions = listOf("clickable")))
        val dev = settledOn(before, after)
        val c = observing(dev)

        val result = c.tap("웹툰")

        assertEquals(listOf("tap 360 1176"), dev.gestures)
        assertContains(result, "Tapped '웹툰'")
        assertContains(result, "+ {\"label\":\"웹툰 홈 배너\"")
        assertContains(result, "~ {\"label\":\"웹툰\"")
    }

    @Test
    fun `a settle that never finds two equal frames is counted - every poll's dump and the loop that ran out`() {
        val changingOnEveryPoll = FakeDevice(*(1..9).map { layout(el("배너 $it")) }.toTypedArray())
        val restless = observing(changingOnEveryPoll)
        assertEquals(8, restless.meter.cost.dumps)
        assertEquals(1, restless.meter.cost.unsettled)

        val still = observing(FakeDevice(layout(el("홈"))))
        assertEquals(2, still.meter.cost.dumps)
        assertEquals(0, still.meter.cost.unsettled)
    }

    @Test
    fun `a settle that ran out names what was still changing between its last two frames`() {
        val nav = el("홈", resourceId = "home")
        val counterTickingOnEveryPoll = FakeDevice(*(1..9).map { layout(nav, el("770,381,11$it")) }.toTypedArray())
        val c = observing(counterTickingOnEveryPoll)

        assertEquals(listOf("770,381,118"), c.meter.cost.stillChanging)
        assertEquals("observe 0.0s/8 dumps (1 settle ran out with \"770,381,118\" still changing)", c.meter.cost.copy(dumpMs = 0).observed())
    }

    @Test
    fun `what was still changing stays with the step whose settle ran out`() {
        val before = DeviceCost(unsettled = 1, stillChanging = listOf("배너 8"))
        val after = before + DeviceCost(unsettled = 1, stillChanging = listOf("770,381,118"))

        assertEquals(listOf("770,381,118"), (after - before).stillChanging)
    }

    private val homeTab = el("홈", resourceId = "home", center = Point(72, 1176), bounds = Bounds(0, 1120, 144, 1232))
    private val ratingsSoFar = el("지금까지", kind = "label", center = Point(180, 1201), bounds = Bounds(135, 1187, 225, 1216))

    private fun ratingsCounter(count: String) =
        el(count, kind = "label", center = Point(317, 1201), bounds = Bounds(253, 1187, 381, 1216))

    private fun row(title: String, top: Int) =
        el(title, resourceId = "title", kind = "label", center = Point(360, top + 50), bounds = Bounds(0, top, 720, top + 100))

    @Test
    fun `a text that changes in its place twice in one settle is left out of the comparison - the settle ends on the next pair`() {
        val counterTickingOnEveryPoll = FakeDevice(*(1..9).map { layout(homeTab, ratingsSoFar, ratingsCounter("770,381,11$it")) }.toTypedArray())
        val c = observing(counterTickingOnEveryPoll)

        assertEquals(3, c.meter.cost.dumps)
        assertEquals(0, c.meter.cost.unsettled)
    }

    @Test
    fun `a text left out of the settle is still in the diff the model reads`() {
        val tab = el("검색", resourceId = "search", interactions = listOf("clickable"), center = Point(216, 1176), bounds = Bounds(144, 1120, 288, 1232))
        val frames = (1..9).map { layout(homeTab, tab, ratingsSoFar, ratingsCounter("770,381,11$it")) }
        val c = observing(FakeDevice(*frames.toTypedArray()))

        val result = c.tap("검색")

        assertContains(result, "+ {\"label\":\"770,381,115\"")
    }

    @Test
    fun `a text that changes once in a settle is compared as before`() {
        val likedOnce = FakeDevice(
            layout(homeTab, ratingsCounter("좋아요 12")),
            layout(homeTab, ratingsCounter("좋아요 13")),
            layout(homeTab, ratingsCounter("좋아요 13")),
            layout(homeTab, ratingsCounter("좋아요 14")),
            layout(homeTab, ratingsCounter("좋아요 15")),
            layout(homeTab, ratingsCounter("좋아요 15")),
        )
        val c = observing(likedOnce)
        assertEquals(3, c.meter.cost.dumps)

        c.forget()
        c.fullLayout()

        assertEquals(6, c.meter.cost.dumps)
    }

    @Test
    fun `rows of a list still moving are not texts changing in place - what takes a row's place was on the screen before`() {
        val titles = (1..12).map { "작품 $it" }
        val listMovingARowOnEveryPoll = FakeDevice(*(0..8).map { moved ->
            layout(homeTab, row(titles[moved], 200), row(titles[moved + 1], 300), row(titles[moved + 2], 400))
        }.toTypedArray())
        val c = observing(listMovingARowOnEveryPoll)

        assertEquals(8, c.meter.cost.dumps)
        assertEquals(1, c.meter.cost.unsettled)
    }

    @Test
    fun `a screenful of new rows on every poll is not texts changing in place either - more change at once than a ticker's`() {
        val listFlungAScreenfulOnEveryPoll = FakeDevice(*(0..8).map { page ->
            layout(homeTab, row("작품 ${page}a", 200), row("작품 ${page}b", 300), row("작품 ${page}c", 400), row("작품 ${page}d", 500))
        }.toTypedArray())
        val c = observing(listFlungAScreenfulOnEveryPoll)

        assertEquals(8, c.meter.cost.dumps)
        assertEquals(1, c.meter.cost.unsettled)
    }

    @Test
    fun `a tap on another package's window releases the automation client first - in-app taps do not`() {
        val subscribe = el("Subscribe", interactions = listOf("clickable"), center = Point(360, 1168))
        fun tapOn(packages: Set<String>): List<String> {
            val dev = FakeDevice(LogicalLayout(layout(subscribe).elements, packages = packages))
            observing(dev, app = "com.frograms.wplay").tap("Subscribe")
            return dev.gestures
        }
        assertEquals(listOf("release", "tap 360 1168"), tapOn(setOf("com.android.vending")))
        assertEquals(listOf("tap 360 1168"), tapOn(setOf("com.frograms.wplay")))
        assertEquals(listOf("tap 360 1168"), tapOn(emptySet()), "legacy dump without full ids")
    }

    @Test
    fun `tap with unknown label acts as guard - no gesture, error message`() {
        val dev = settledOn(layout(el("보관함", interactions = listOf("clickable"))))
        val c = observing(dev)

        val result = c.tap("없는거")

        assertTrue(dev.gestures.isEmpty())
        assertContains(result, "ERROR: no element matching '없는거'")
    }

    @Test
    fun `ambiguous label returns candidates with synthetic handles, no gesture`() {
        val dev = settledOn(
            layout(
                el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176)),
                el("웹툰", interactions = listOf("clickable"), center = Point(100, 200)),
            )
        )
        val c = observing(dev)

        val result = c.tap("웹툰")

        assertTrue(dev.gestures.isEmpty())
        assertContains(result, "AMBIGUOUS")
        assertContains(result, "@x360y1176")
        assertContains(result, "@x100y200")
    }

    @Test
    fun `duplicate labels but single clickable auto-picks the clickable`() {
        val clickable = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176))
        val orphanText = el("웹툰", center = Point(100, 200))
        val dev = settledOn(layout(clickable, orphanText))
        val c = observing(dev)

        c.tap("웹툰")

        assertEquals(listOf("tap 360 1176"), dev.gestures)
    }

    @Test
    fun `synthetic handle taps the element at those coordinates`() {
        val dev = settledOn(layout(el(null, interactions = listOf("clickable"), center = Point(606, 104))))
        val c = observing(dev)

        c.tap("@x606y104")

        assertEquals(listOf("tap 606 104"), dev.gestures)
    }

    @Test
    fun `no-op tap returns NO CHANGE sentinel`() {
        val dev = settledOn(layout(el("배너", interactions = listOf("clickable"), center = Point(50, 50))))
        val c = observing(dev)

        val result = c.tap("배너")

        assertContains(result, "NO CHANGE")
    }

    @Test
    fun `type taps the field then sets Unicode text against its resourceId`() {
        val dev = settledOn(layout(el("검색", resourceId = "app:id/search_input", interactions = listOf("clickable", "focusable"))))
        val c = observing(dev)

        val result = c.type("검색", "타짜")

        assertEquals(listOf("tap 100 100", "text 타짜 into app:id/search_input"), dev.gestures)
        assertContains(result, "Typed \"타짜\"")
    }

    @Test
    fun `type puts the keyboard down when typing left it up, so the screen after is the same on every device`() {
        val dev = settledOn(layout(el("검색", resourceId = "app:id/search_input", interactions = listOf("clickable", "focusable"))))
        dev.keyboardUp = true
        val c = observing(dev)

        c.type("검색", "타짜")

        assertEquals(listOf("tap 100 100", "text 타짜 into app:id/search_input", "back"), dev.gestures)
    }

    @Test
    fun `type into non-focusable is rejected`() {
        val dev = settledOn(layout(el("버튼", interactions = listOf("clickable"))))
        val c = observing(dev)

        val result = c.type("버튼", "abc")

        assertTrue(dev.gestures.isEmpty())
        assertContains(result, "not focusable")
    }

    private fun linkField(value: String = "https://www.example.com/sky"): Array<LogicalElement> {
        val heading = el("링크", kind = "label", center = Point(54, 978), bounds = Bounds(30, 961, 78, 995))
        val fieldLabelledByItsValue = el(
            value, resourceId = "profile_edit_link",
            interactions = listOf("clickable", "long_clickable", "focusable", "editable"),
            center = Point(360, 1063), bounds = Bounds(30, 1011, 690, 1115),
        )
        val nameInsideTheField = el("링크", kind = "label", center = Point(360, 1063), bounds = Bounds(62, 1043, 658, 1083), parentId = 1)
        return arrayOf(heading, fieldLabelledByItsValue, nameInsideTheField)
    }

    @Test
    fun `type by a field's name reaches the field when the name is on text inside it and on its heading`() {
        val dev = settledOn(layout(*linkField()))
        var grounded: String? = null
        val c = observing(dev, afterEachTool { resolved, _ -> grounded = resolved?.resourceId })

        val result = c.type("링크", "www.example.com/sea")

        assertEquals(listOf("tap 360 1063", "text www.example.com/sea into profile_edit_link"), dev.gestures)
        assertContains(result, "Typed \"www.example.com/sea\"")
        assertEquals("profile_edit_link", grounded, "the trace records the field, not the text")
    }

    @Test
    fun `type by a field's name reaches the field when only the text inside it carries the name`() {
        val headingScrolledOutOfView = linkField().drop(1).map { it.copy(parentId = it.parentId?.minus(1)) }
        val dev = settledOn(layout(*headingScrolledOutOfView.toTypedArray()))
        val c = observing(dev)

        val result = c.type("링크", "x")

        assertEquals(listOf("tap 360 1063", "text x into profile_edit_link"), dev.gestures)
        assertContains(result, "Typed \"x\"")
    }

    @Test
    fun `type by a name whose field is not on screen says so and does nothing`() {
        val headingAloneAtTheBottomEdge = el("링크", kind = "label", center = Point(54, 1224), bounds = Bounds(30, 1217, 78, 1232))
        val dev = settledOn(layout(headingAloneAtTheBottomEdge))
        val c = observing(dev)

        val result = c.type("링크", "x")

        assertTrue(dev.gestures.isEmpty())
        assertContains(result, "is text, not an input field")
        assertContains(result, "no input field with that name is on the current screen")
    }

    @Test
    fun `type stays ambiguous when two fields carry the name`() {
        val first = linkField()
        val second = linkField().map { it.copy(center = Point(it.center.x, it.center.y + 200), parentId = it.parentId?.plus(3)) }
        val dev = settledOn(layout(*first, *second.toTypedArray()))
        val c = observing(dev)

        val result = c.type("링크", "x")

        assertTrue(dev.gestures.isEmpty())
        assertContains(result, "AMBIGUOUS")
    }

    @Test
    fun `scrollToFind finds target after one scroll`() {
        val list = el("목록", resourceId = "recycler_view", interactions = listOf("focusable", "scrollable"),
            center = Point(360, 639), bounds = Bounds(0, 160, 720, 1118))
        val page1 = layout(list, el("항목A", interactions = listOf("clickable")))
        val page2 = layout(list, el("그린북", interactions = listOf("clickable"), center = Point(360, 500)))
        val dev = settledOn(page1, page2)
        val c = observing(dev)

        val result = c.scrollToFind("목록", "그린북", "down")

        assertEquals(listOf("swipe"), dev.gestures)
        assertContains(result, "FOUND after 1 scroll(s)")
        assertContains(result, "그린북")
    }

    @Test
    fun `scrollToFind refuses a direction it does not know before it looks or drags, even with the target in view`() {
        val list = el("목록", resourceId = "recycler_view", interactions = listOf("focusable", "scrollable"),
            center = Point(360, 639), bounds = Bounds(0, 160, 720, 1118))
        val dev = settledOn(layout(list, el("그린북", interactions = listOf("clickable"), center = Point(360, 1000), parentId = 0)))
        val c = observing(dev)

        val result = c.scrollToFind("목록", "그린북", "Down")

        assertEquals("ERROR: invalid direction 'Down' (use up|down|left|right).", result)
        assertTrue(dev.gestures.isEmpty(), "nothing is dragged sideways: ${dev.gestures}")
    }

    private val form = el(interactions = listOf("scrollable"), center = Point(360, 696), bounds = Bounds(0, 160, 720, 1232))
    private val headingCutByFormBottom = el("링크", kind = "label", center = Point(54, 1224), bounds = Bounds(30, 1217, 78, 1232), parentId = 0)

    @Test
    fun `scrollToFind scrolls on when the target is cut by the edge the scroll brings content in from`() {
        val page1 = layout(form, headingCutByFormBottom)
        val page2 = layout(form,
            el("링크", kind = "label", center = Point(54, 978), bounds = Bounds(30, 961, 78, 995), parentId = 0),
            el("https://a.b", resourceId = "profile_edit_link", interactions = listOf("clickable", "focusable", "editable"),
                center = Point(360, 1063), bounds = Bounds(30, 1011, 690, 1115), parentId = 0))
        val dev = settledOn(page1, page2)
        val c = observing(dev)

        val result = c.scrollToFind("@x360y696", "링크", "down")

        assertEquals(listOf("swipe", "swipe"), dev.gestures, "the scroll, then the drag to the middle")
        assertContains(result, "FOUND after 1 scroll(s) down")
    }

    @Test
    fun `scrollToFind takes a cut target as found when the container cannot scroll further`() {
        val dev = settledOn(layout(form, headingCutByFormBottom))
        val c = observing(dev)

        val result = c.scrollToFind("@x360y696", "링크", "down")

        assertEquals(listOf("swipe"), dev.gestures)
        assertContains(result, "FOUND without scrolling")
    }

    @Test
    fun `scrollToFind does not take the far edge, a container, or an element outside the scrollable for cut`() {
        val headingAtTheBottomEdgeWhileSearchingUp = layout(form, headingCutByFormBottom)
        val cardFillingTheScrollAreaDownToItsEdge = layout(form,
            el("카드", interactions = listOf("clickable"), center = Point(360, 900), bounds = Bounds(0, 600, 720, 1232), parentId = 0),
            el("제목", kind = "label", center = Point(360, 700), bounds = Bounds(30, 680, 300, 720), parentId = 1))
        val buttonPinnedOverTheEdgeOutsideTheScrollArea =
            layout(form, el("완료", interactions = listOf("clickable"), center = Point(360, 1180), bounds = Bounds(0, 1130, 720, 1232)))

        for ((screen, target, direction) in listOf(
            Triple(headingAtTheBottomEdgeWhileSearchingUp, "링크", "up"),
            Triple(cardFillingTheScrollAreaDownToItsEdge, "카드", "down"),
            Triple(buttonPinnedOverTheEdgeOutsideTheScrollArea, "완료", "down"),
        )) {
            val dev = settledOn(screen)
            val c = observing(dev)

            val result = c.scrollToFind("@x360y696", target, direction)

            assertContains(result, "FOUND without scrolling", message = "$target $direction")
            val scrollRounds = dev.swipes.filter { it.endsWith("in ${SwipeGeometry.SWIPE_DURATION_MS}ms") }
            assertTrue(scrollRounds.isEmpty(), "$target $direction: ${dev.swipes}")
        }
    }

    private val tabList = el(interactions = listOf("scrollable"), center = Point(360, 684), bounds = Bounds(0, 248, 720, 1120))
    private fun heading(y: Int) = el("평가 전체 보기", interactions = listOf("clickable"),
        center = Point(360, y), bounds = Bounds(30, y - 50, 690, y + 49), parentId = 0)

    @Test
    fun `scrollToFind brings a target found at the bottom to the middle of the scroll area`() {
        val page1 = layout(tabList, el("보는중 전체 보기", parentId = 0))
        val page2 = layout(tabList, heading(1040))
        val page3 = layout(tabList, heading(690), el("재혼 황후", interactions = listOf("clickable"), center = Point(81, 900), parentId = 0))
        val dev = settledOn(page1, page2, page3)
        val c = observing(dev)

        val result = c.scrollToFind("@x360y684", "평가 전체 보기", "down")

        assertEquals(
            listOf("360,840 -> 360,335 in 500ms", "360,840 -> 360,484 in 890ms"), dev.swipes,
            "the scroll, then 356px at 400px/s from the heading at 1040 to the middle (684) of [248,1120]",
        )
        assertContains(result, "FOUND after 1 scroll(s) down")
        assertTrue(c.currentElements.any { it.label == "재혼 황후" }, "the row under the heading is on screen for the next step")
    }

    @Test
    fun `scrollToFind does not pull back a target that is already past the middle`() {
        val dev = settledOn(layout(tabList, heading(300)))
        val c = observing(dev)

        val result = c.scrollToFind("@x360y684", "평가 전체 보기", "down")

        assertTrue(dev.gestures.isEmpty())
        assertContains(result, "FOUND without scrolling")
    }

    @Test
    fun `scrollToFind searching up brings a target found at the top down to the middle`() {
        val page1 = layout(tabList, el("코멘트 전체 보기", parentId = 0))
        val page2 = layout(tabList, heading(300))
        val page3 = layout(tabList, heading(684))
        val dev = settledOn(page1, page2, page3)
        val c = observing(dev)

        c.scrollToFind("@x360y684", "평가 전체 보기", "up")

        assertEquals("360,684 -> 360,1068 in 960ms", dev.swipes.last(), "the finger goes down in the middle of the area, not at its top")
        assertEquals(2, dev.swipes.size)
    }

    @Test
    fun `scrollToFind leaves a target near the middle where it is`() {
        val within76pxOfTheMiddle = heading(760)
        val dev = settledOn(layout(tabList, within76pxOfTheMiddle))
        val c = observing(dev)

        c.scrollToFind("@x360y684", "평가 전체 보기", "down")

        assertTrue(dev.gestures.isEmpty())
    }

    @Test
    fun `scrollToFind stops dragging when the list ends before the target reaches the middle`() {
        val listThatDoesNotMove = settledOn(layout(tabList, heading(1000)))
        val c = observing(listThatDoesNotMove)

        val result = c.scrollToFind("@x360y684", "평가 전체 보기", "down")

        assertEquals(1, listThatDoesNotMove.swipes.size)
        assertContains(result, "FOUND without scrolling")
    }

    @Test
    fun `scrollToFind brings the match inside the list to the middle, not a chip of the same name pinned above it`() {
        val selectedChipThatIsNotClickable = el("장르", interactions = listOf("focusable"), state = listOf("selected"),
            center = Point(656, 211), bounds = Bounds(608, 165, 704, 257))
        fun section(y: Int) = el("장르", kind = "label", center = Point(54, y), bounds = Bounds(30, y - 19, 78, y + 19), parentId = 0)
        val page1 = layout(tabList, section(1050), selectedChipThatIsNotClickable)
        val page2 = layout(tabList, section(684), selectedChipThatIsNotClickable)
        val dev = settledOn(page1, page2)
        val c = observing(dev)

        c.scrollToFind("@x360y684", "장르", "down")

        assertEquals(listOf("360,840 -> 360,474 in 915ms"), dev.swipes)
    }

    @Test
    fun `scrollToFind reports the target where the drag left it`() {
        val a = el("오늘", interactions = listOf("clickable"), center = Point(100, 1000), bounds = Bounds(60, 980, 140, 1020), parentId = 0)
        val b = el("오늘", interactions = listOf("clickable"), center = Point(500, 1060), bounds = Bounds(460, 1040, 540, 1080), parentId = 0)
        val page1 = layout(tabList, a, b)
        val page2 = layout(tabList, a.copy(center = Point(100, 684)), b.copy(center = Point(500, 744)))
        val dev = settledOn(page1, page2)
        val c = observing(dev)

        val result = c.scrollToFind("@x360y684", "오늘", "down")

        assertContains(result, "- @x100y684 ", message = "the first match is the one brought to the middle")
        assertContains(result, "- @x500y744 ")
        assertFalse(result.contains("y1000"))
    }

    @Test
    fun `scrollToFind with several matches is FOUND in screen order, not AMBIGUOUS`() {
        val list = el("목록", resourceId = "recycler_view", interactions = listOf("focusable", "scrollable"),
            center = Point(360, 639), bounds = Bounds(0, 160, 720, 1118))
        val page1 = layout(list, el("항목A", interactions = listOf("clickable")))
        val page2 = layout(
            list,
            el("패키지 : 쿵푸팬더", interactions = listOf("clickable"), center = Point(330, 1005)),
            el("패키지 : 러브레터", interactions = listOf("clickable"), center = Point(686, 1005)),
        )
        val dev = settledOn(page1, page2)
        val c = observing(dev)

        val result = c.scrollToFind("목록", "패키지", "down")

        assertTrue(result.startsWith("FOUND after 1 scroll(s) down: 2 elements match '패키지', in screen order:"))
        assertContains(result, "- @x330y1005 ")
        assertContains(result, "- @x686y1005 ")
        assertTrue(result.indexOf("쿵푸팬더") < result.indexOf("러브레터"))
        assertFalse(result.contains("AMBIGUOUS"))
        assertFalse(result.contains("Repeat the action"))
    }

    @Test
    fun `scrollToFind returns FOUND without scrolling when target already visible`() {
        val list = el("목록", interactions = listOf("scrollable"), bounds = Bounds(0, 0, 720, 1000))
        val dev = settledOn(layout(list, el("그린북", interactions = listOf("clickable"))))
        val c = observing(dev)

        val result = c.scrollToFind("목록", "그린북", "down")

        assertTrue(dev.gestures.isEmpty())
        assertContains(result, "FOUND without scrolling")
    }

    private val tabContent = el(interactions = listOf("scrollable"), center = Point(360, 821), bounds = Bounds(0, 523, 720, 1120))
    private val tasteHeader = el("취향분석 전체 보기", resourceId = "my_taste_analysis_header", interactions = listOf("clickable", "focusable"),
        center = Point(360, 828), bounds = Bounds(30, 779, 690, 878), parentId = 0)

    @Test
    fun `a scroll area handed over by its centre is the nearest scrollable, not a nearer element that does not scroll`() {
        val before = layout(tabContent, tasteHeader)
        val after = layout(tabContent, el("이번 주 전체 보기", interactions = listOf("clickable"), center = Point(360, 800), bounds = Bounds(30, 751, 690, 850), parentId = 0))
        val dev = settledOn(before, after)
        val c = observing(dev)

        val result = c.scrollToFind("@x360y831", "이번 주 전체 보기", "down")

        assertEquals(listOf("swipe"), dev.gestures, result)
        assertContains(result, "FOUND after 1 scroll(s)")
    }

    @Test
    fun `an element exactly at the handed-over point is the one meant, and is told when it does not scroll`() {
        val dev = settledOn(layout(tabContent, tasteHeader))
        val c = observing(dev)

        val result = c.scrollToFind("@x360y828", "이번 주 전체 보기", "down")

        assertTrue(dev.gestures.isEmpty())
        assertContains(result, "'취향분석 전체 보기' is not scrollable")
    }

    @Test
    fun `of two elements exactly at the point, the one that scrolls is the scroll area`() {
        val label = el("목록 제목", kind = "label", center = Point(360, 821), bounds = Bounds(300, 800, 420, 842))
        val before = layout(label, tabContent.copy(id = 1), tasteHeader.copy(id = 2, parentId = 1))
        val after = layout(label, tabContent.copy(id = 1), el("이번 주 전체 보기", id = 2, parentId = 1, interactions = listOf("clickable"), center = Point(360, 800), bounds = Bounds(30, 751, 690, 850)))
        val dev = settledOn(before, after)
        val c = observing(dev)

        val result = c.scrollToFind("@x360y821", "이번 주 전체 보기", "down")

        assertEquals(listOf("swipe"), dev.gestures, result)
    }

    @Test
    fun `scrollToFind stops when layout stops changing`() {
        val list = el("목록", interactions = listOf("scrollable"), bounds = Bounds(0, 0, 720, 1000))
        val listThatDoesNotMove = settledOn(layout(list, el("항목A")))
        val c = observing(listThatDoesNotMove)

        val result = c.scrollToFind("목록", "그린북", "down")

        assertEquals(listOf("swipe"), listThatDoesNotMove.gestures, "exactly one attempt, then the stall is detected")
        assertContains(result, "NOT_FOUND")
        assertContains(result, "stopped changing")
    }

    @Test
    fun `carousel content that churned twice is not marked as what the action changed`() {
        val stable = el("고정", interactions = listOf("clickable"), center = Point(100, 100))
        val bannerA = el("배너A", interactions = listOf("clickable"), center = Point(360, 400))
        val bannerB = el("배너B", interactions = listOf("clickable"), center = Point(360, 400))
        val tab = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176))
        val showingA = layout(stable, bannerA, tab)
        val showingB = layout(stable, bannerB, tab)
        val settledOnceEachBannerChurnedTwice = arrayOf(showingA, showingB, showingA)
        fun withNewScreen(banner: LogicalElement) = layout(stable, banner, tab, el("새 화면", center = Point(360, 600)))
        val dev = FakeDevice(*settledOnceEachBannerChurnedTwice, withNewScreen(bannerA), withNewScreen(bannerB))
        val c = observing(dev)
        assertEquals(3, c.meter.cost.dumps)

        val result = c.tap("웹툰")

        assertEquals(5, c.meter.cost.dumps)
        assertContains(result, "+ {\"label\":\"새 화면\"")
        assertTrue(result.lines().none { it.startsWith("+") && "배너" in it }, "carousel banners must carry no mark, got: $result")
        assertContains(result, "auto-rotating")
    }

    @Test
    fun `cells of one testTag that read nothing and come up together have changed once, and are not left out as volatile`() {
        val row = el("왓챠 최고 인기작", resourceId = "award_item", interactions = listOf("clickable"), center = Point(360, 236))
        val title = el("왓챠 최고 인기작", resourceId = "toolbarTitle", kind = "label", center = Point(237, 104))
        val grid = el(resourceId = "list", interactions = listOf("scrollable"), center = Point(360, 641))
        fun cell(x: Int) = el(resourceId = "grid_content_item", interactions = listOf("clickable"), center = Point(x, 400), parentId = 1)
        val listOfCollections = layout(row)
        val openedBeforeItsCellsAreDrawn = layout(title, grid)
        val opened = layout(title, grid, cell(120), cell(360), cell(600))
        val c = observing(FakeDevice(listOfCollections, listOfCollections, openedBeforeItsCellsAreDrawn, opened, opened))

        val result = c.tap("왓챠 최고 인기작")

        assertContains(result, "grid_content_item")
        assertEquals(emptySet(), c.volatileKeys)
    }

    private val list = el("목록", interactions = listOf("scrollable"), center = Point(360, 645), bounds = Bounds(0, 170, 720, 1120))
    private val pager = el(interactions = listOf("scrollable"), center = Point(360, 664), bounds = Bounds(0, 358, 720, 970), parentId = 0)

    private fun homeShowing(title: String, vararg below: LogicalElement) = layout(
        list,
        pager,
        el(title, kind = "label", center = Point(286, 848), bounds = Bounds(62, 822, 510, 874), parentId = 1),
        el("$title 예고편", interactions = listOf("focusable"), center = Point(360, 636), bounds = Bounds(30, 450, 690, 822), parentId = 1),
        el("상세보기", interactions = listOf("clickable"), center = Point(584, 876), bounds = Bounds(510, 828, 658, 924), parentId = 1),
        el("평가", interactions = listOf("clickable"), center = Point(360, 1070), bounds = Bounds(294, 994, 426, 1147), parentId = 0),
        *below,
    )

    private fun pagerTurningOnEveryPoll(polls: Int = 9) = FakeDevice(*(1..polls).map { homeShowing("작품 $it") }.toTypedArray())

    @Test
    fun `a scroll area that turns its own page twice within a settle stops holding the settle up`() {
        val c = observing(pagerTurningOnEveryPoll())

        assertEquals(3, c.meter.cost.dumps)
        assertEquals(0, c.meter.cost.unsettled)
    }

    @Test
    fun `a page the rolling area has never shown before carries no mark, and the settle after an action takes two dumps`() {
        val opened = el("평가하기", center = Point(360, 1180), bounds = Bounds(300, 1160, 420, 1200))
        val dev = FakeDevice(homeShowing("작품 1"), homeShowing("작품 2"), homeShowing("작품 3"), homeShowing("작품 4", opened), homeShowing("작품 5", opened))
        val c = observing(dev)

        val result = c.tap("평가")

        assertEquals(5, c.meter.cost.dumps)
        assertContains(result, "+ {\"label\":\"평가하기\"")
        assertTrue(result.lines().none { it.startsWith("+") && "작품" in it }, "the pager's pages must carry no mark, got: $result")
        assertContains(result, "auto-rotating elements changed by themselves")
    }

    @Test
    fun `a tap that changes nothing but the rolling area says NO CHANGE`() {
        val c = observing(pagerTurningOnEveryPoll(polls = 5))

        assertContains(c.tap("평가"), "NO CHANGE")
    }

    @Test
    fun `scrollToFind sees the list end though a pager in it keeps turning`() {
        val dev = pagerTurningOnEveryPoll()
        val c = observing(dev)

        val result = c.scrollToFind("목록", "그린북", "down")

        assertEquals(listOf("swipe"), dev.gestures)
        assertContains(result, "stopped changing")
    }

    @Test
    fun `a list that reloads once after an action is not taken for a rolling area`() {
        fun listOf3(vararg labels: String) = layout(
            list,
            *labels.mapIndexed { i, label ->
                el(label, interactions = listOf("clickable"), center = Point(360, 320 + i * 300), bounds = Bounds(0, 170 + i * 300, 720, 470 + i * 300), parentId = 0)
            }.toTypedArray(),
            el("최신순", interactions = listOf("clickable"), center = Point(600, 100), bounds = Bounds(520, 60, 700, 140)),
        )
        val before = listOf3("가", "나", "다")
        val reloaded = listOf3("라", "마", "바")
        val reloadSeenBetweenPolls = FakeDevice(before, before, before, reloaded, reloaded)
        val c = observing(reloadSeenBetweenPolls)

        val result = c.tap("최신순")

        assertContains(result, "+   {\"label\":\"라\"")
        assertTrue("auto-rotating" !in result, result)
    }

    private val ratingClosed = layout(el("홈"), el("평가", interactions = listOf("clickable"), center = Point(360, 1070)))
    private val ratingOpen = layout(el("홈"), el("평가", interactions = listOf("clickable"), center = Point(360, 1070)), el("평가하기"))

    @Test
    fun `looking again at a settled screen nothing was done to takes one dump - the settled frame is the first of the two alike`() {
        val c = observing(FakeDevice(ratingClosed))
        assertEquals(2, c.meter.cost.dumps)

        c.layoutTool()

        assertEquals(3, c.meter.cost.dumps)
    }

    @Test
    fun `looking again at a screen that changed by itself settles on the new screen`() {
        val c = observing(FakeDevice(ratingClosed, ratingClosed, ratingOpen, ratingOpen))

        val seen = c.layoutTool()

        assertContains(seen, "평가하기")
        assertEquals(4, c.meter.cost.dumps)
    }

    @Test
    fun `after a gesture the settle starts from a fresh dump`() {
        val c = observing(FakeDevice(ratingClosed, ratingClosed, ratingOpen, ratingOpen))

        val result = c.tap("평가")

        assertContains(result, "+ {\"label\":\"평가하기\"")
        assertEquals(4, c.meter.cost.dumps)
    }

    @Test
    fun `a screen the runner started over is not the settled one any more`() {
        val c = observing(FakeDevice(ratingClosed))

        c.forget()
        c.fullLayout()

        assertEquals(4, c.meter.cost.dumps)
    }

    @Test
    fun `a settle that ran out leaves no settled frame to start the next from`() {
        val c = observing(FakeDevice(*(1..8).map { layout(el("배너 $it")) }.toTypedArray()))
        assertEquals(1, c.meter.cost.unsettled)

        c.layoutTool()

        assertEquals(10, c.meter.cost.dumps)
    }

    @Test
    fun `the pause before looking again is only what is left of the settle interval`() {
        val dev = FakeDevice(ratingClosed)
        val c = DeviceController(dev, settleIntervalMs = 400).also { it.fullLayout() }
        assertEquals(listOf(400L), dev.sleeps)

        c.layoutTool()

        assertEquals(2, dev.sleeps.size)
        assertTrue(dev.sleeps.last() in 0L..400L, "slept ${dev.sleeps.last()}ms")
    }

    @Test
    fun `replay does not settle, and leaves no settled frame behind`() {
        val dev = FakeDevice(ratingClosed)
        val c = observing(dev)

        c.replaying = true
        c.fullLayout()
        c.replaying = false
        c.layoutTool()

        assertEquals(2 + 1 + 2, c.meter.cost.dumps)
    }

    @Test
    fun `a frame read while the list still moves after a scroll does not send another scroll past the target`() {
        val list = el("목록", resourceId = "recycler_view", interactions = listOf("focusable", "scrollable"), center = Point(360, 639), bounds = Bounds(0, 160, 720, 1118))
        fun showing(label: String) = layout(list, el(label, interactions = listOf("clickable"), center = Point(360, 639), bounds = Bounds(0, 599, 720, 679), parentId = 0))
        val stillMoving = showing("항목A 지나는 중")
        val dev = FakeDevice(showing("항목A"), showing("항목A"), stillMoving, showing("그린북"), showing("그린북"))
        val c = observing(dev)

        val result = c.scrollToFind("목록", "그린북", "down")

        assertContains(result, "FOUND after 1 scroll(s)")
        assertEquals(1, dev.gestures.count { it.startsWith("swipe") })
    }
}
