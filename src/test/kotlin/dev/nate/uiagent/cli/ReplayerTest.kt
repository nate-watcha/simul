package dev.nate.uiagent.cli

import dev.nate.uiagent.FakeDevice
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.layout
import dev.nate.uiagent.el
import dev.nate.uiagent.Point
import dev.nate.uiagent.device.Device
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.LogicalLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReplayerTest {

    private fun observing(device: Device) = DeviceController(device, settleIntervalMs = 0).also { it.fullLayout() }

    private fun replay(device: Device, step: TraceStep) = Replayer(observing(device)).replayStep(step)

    private fun tapStep(target: TraceTarget, evidence: List<String> = emptyList()) =
        TraceStep("Tap", listOf(TraceAction("tap", target = target)), evidence = evidence)

    @Test
    fun `replays a tap by label and passes on evidence`() {
        val tab = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176), id = 0)
        val before = layout(tab, el("구독", id = 1, center = Point(500, 1176)))
        val after = layout(tab, el("구독", id = 1, center = Point(500, 1176)), el("웹툰 홈", id = 2, center = Point(360, 300)))
        val dev = FakeDevice(before, before, after, after)

        val replayed = replay(dev, tapStep(TraceTarget(null, "웹툰", Point(360, 1176)), evidence = listOf("웹툰 홈")))

        assertNull(replayed.broken)
        assertEquals(listOf("tap 360 1176"), dev.gestures)
        assertTrue(replayed.coordUpdates.isEmpty(), "label grounding must not rewrite lastCoords")
    }

    @Test
    fun `resourceId wins over a changed label`() {
        val screen = layout(el("새 라벨", resourceId = "play_button", interactions = listOf("clickable"), center = Point(200, 400), id = 0))
        val dev = FakeDevice(screen, screen, screen, screen)

        val replayed = replay(dev, tapStep(TraceTarget("play_button", "옛 라벨", Point(999, 999))))

        assertNull(replayed.broken)
        assertEquals(listOf("tap 200 400"), dev.gestures)
    }

    private val cardId = "liked_collection_card"

    private fun cards(vararg titles: String, top: Int = 486, withId: Boolean = true): LogicalLayout = layout(
        el(interactions = listOf("scrollable"), center = Point(360, 700)),
        *titles.flatMapIndexed { i, title ->
            listOf(
                el(resourceId = cardId.takeIf { withId }, interactions = listOf("clickable"), center = Point(360, top + i * 540), parentId = 0),
                el(title, kind = "label", center = Point(360, top + 77 + i * 540), parentId = 1 + i * 2),
            )
        }.toTypedArray(),
    )

    @Test
    fun `the first card recorded on one day's list is the first card of another day's, whatever it shows`() {
        val listWhenRecorded = cards("문화다양성 주간", "노동 테마 챌린지")
        val recorder = StepRecorder(1, stepQuotes = quotedLabels("첫 번째 컬렉션 카드를 누른다"))
        val recording = DeviceController(FakeDevice(listWhenRecorded), settleIntervalMs = 0, listener = recorder)
        recording.fullLayout()
        recording.tap("문화다양성 주간")
        val target = assertNotNull(recorder.actions.single().target)
        assertEquals(TraceTarget(cardId, "문화다양성 주간", Point(360, 563), nth = 0, labelIsWhole = true), target)

        val listWithANewFirstCardAndSittingLower = cards("새로 좋아한 컬렉션", "문화다양성 주간", "노동 테마 챌린지", top = 520)
        val dev = FakeDevice(listWithANewFirstCardAndSittingLower)
        val replayed = replay(dev, tapStep(target))

        assertNull(replayed.broken)
        assertEquals(listOf("tap 360 520"), dev.gestures, "the first card, not the one holding the recorded title")
        assertTrue(replayed.coordUpdates.isEmpty())
    }

    @Test
    fun `a cell's place counts the cells, and fewer cells than that is broken with their number`() {
        val dev = FakeDevice(cards("가", "나"))
        val replayer = Replayer(observing(dev))

        assertNull(replayer.replayStep(tapStep(TraceTarget(cardId, "옛 제목", Point(360, 1026), nth = 1))).broken)
        assertEquals(listOf("tap 360 1026"), dev.gestures)

        val thirdOfTwo = replayer.replayStep(tapStep(TraceTarget(cardId, "나", Point(360, 1566), nth = 2)))
        assertEquals("cannot re-ground target (resourceId=$cardId: no 3rd one on screen, 2 there)", thirdOfTwo.broken?.why)
        assertEquals(1, dev.gestures.size, "the card that still holds the recorded title is not taken in its place")
    }

    @Test
    fun `a cell recorded with its place on an app that no longer has the id is found by its label, as before`() {
        val dev = FakeDevice(cards("문화다양성 주간", "노동 테마 챌린지", withId = false))

        val replayed = replay(dev, tapStep(TraceTarget(cardId, "노동 테마 챌린지", Point(360, 1103), nth = 1)))

        assertNull(replayed.broken)
        assertEquals(listOf("tap 360 1103"), dev.gestures)
    }

    @Test
    fun `a cell the step named is found by the name among the cells sharing its id`() {
        fun poster(title: String, x: Int) = el(title, resourceId = "activity_poster", interactions = listOf("clickable"), center = Point(x, 640))
        val dev = FakeDevice(layout(poster("재혼 황후", 120), poster("치이카와", 360), poster("애프터 썬셋", 600)))
        val recordedWhenItWasTheFirstPoster = TraceTarget("activity_poster", "치이카와", Point(120, 640))

        val replayed = replay(dev, tapStep(recordedWhenItWasTheFirstPoster))

        assertNull(replayed.broken)
        assertEquals(listOf("tap 360 640"), dev.gestures)
    }

    @Test
    fun `ambiguous label is disambiguated by lastCoords and rewrites them`() {
        val near = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1180), id = 0)
        val far = el("웹툰", interactions = listOf("clickable"), center = Point(100, 200), id = 1)
        val screen = layout(near, far)
        val dev = FakeDevice(screen, screen, screen, screen)

        val replayed = replay(dev, tapStep(TraceTarget(null, "웹툰", Point(360, 1176))))

        assertNull(replayed.broken)
        assertEquals(listOf("tap 360 1180"), dev.gestures)
        assertEquals(Point(360, 1180), replayed.coordUpdates[0])
    }

    @Test
    fun `vanished labeled target is broken, not blind-tapped`() {
        val screen = layout(el("다른거", interactions = listOf("clickable"), id = 0))
        val dev = FakeDevice(screen, screen)

        val replayed = replay(dev, tapStep(TraceTarget(null, "사라진 라벨", Point(100, 100))))

        assertEquals(0, assertNotNull(replayed.broken).atAction)
        assertTrue(dev.gestures.isEmpty())
    }

    private fun sheetOffering(choice: String) = layout(
        el("simul202", resourceId = "title", kind = "label", center = Point(360, 1015), id = 0),
        el(choice, interactions = listOf("clickable"), center = Point(360, 1119), id = 1),
    )

    @Test
    fun `a whole label is not found in an element that reads more — Block is not tapped where the sheet offers Unblock`() {
        val dev = FakeDevice(sheetOffering("차단 해제"))

        val replayed = replay(dev, tapStep(TraceTarget(null, "차단", Point(360, 1119), labelIsWhole = true)))

        assertEquals(
            "cannot re-ground target (resourceId=null, label=차단; the screen has \"차단 해제\", which is another label)",
            assertNotNull(replayed.broken).why,
        )
        assertTrue(dev.gestures.isEmpty(), "the other choice sits where the recorded one did and must not be tapped")
    }

    @Test
    fun `a whole label is found where it is all the element reads, and a part the step quoted wherever it is read`() {
        val blocking = FakeDevice(sheetOffering("차단"))
        assertNull(replay(blocking, tapStep(TraceTarget(null, "차단", Point(360, 1119), labelIsWhole = true))).broken)
        assertEquals(listOf("tap 360 1119"), blocking.gestures)

        val countThatChanges = FakeDevice(layout(el("13개 보기", interactions = listOf("clickable"), center = Point(360, 1180))))
        assertNull(replay(countThatChanges, tapStep(TraceTarget(null, "개 보기", Point(360, 1180)))).broken)
        assertEquals(listOf("tap 360 1180"), countThatChanges.gestures)
    }

    @Test
    fun `an id that is gone is not found in a label that happens to hold its letters`() {
        val dev = FakeDevice(layout(el("Search movies", interactions = listOf("clickable"), center = Point(360, 200))))

        val replayed = replay(dev, tapStep(TraceTarget("search", null, null)))

        assertNotNull(replayed.broken)
        assertTrue(dev.gestures.isEmpty())
    }

    @Test
    fun `unlabeled target grounds by coordinates within tolerance`() {
        val screen = layout(el(null, interactions = listOf("clickable"), center = Point(610, 110), id = 0))
        val dev = FakeDevice(screen, screen, screen, screen)

        val replayed = replay(dev, tapStep(TraceTarget(null, null, Point(606, 104))))

        assertNull(replayed.broken)
        assertEquals(listOf("tap 610 110"), dev.gestures)
        assertEquals(Point(610, 110), replayed.coordUpdates[0], "coordinate fallback must rewrite lastCoords")
    }

    @Test
    fun `state evidence gates replay — selected tab passes, unselected breaks`() {
        val selected = el("구독", interactions = listOf("clickable"), state = listOf("selected"),
            center = Point(72, 1176), id = 0)
        val replayer = Replayer(observing(FakeDevice(layout(selected))))

        val pass = replayer.replayStep(TraceStep("Tap the \"구독\" tab", emptyList(), listOf("구독"),
            stateEvidence = listOf(StateEvidence("구독", "selected"))))
        assertNull(pass.broken)

        val broken = replayer.replayStep(TraceStep("Tap the \"웹툰\" tab", emptyList(), listOf("구독"),
            stateEvidence = listOf(StateEvidence("구독", "checked")))).broken
        assertNotNull(broken)
        assertTrue("구독=checked" in broken.why, broken.why)
    }

    @Test
    fun `a state turned off gates replay — there without it passes, still on or gone breaks`() {
        val turnedOff = listOf(StateEvidence("textLike", "selected", on = false))
        fun replayOn(vararg screen: LogicalElement) = replay(
            FakeDevice(layout(*screen)),
            TraceStep("\"좋아요\"가 selected 상태가 아닌지 확인한다", emptyList(), emptyList(), stateEvidence = turnedOff),
        )

        assertNull(replayOn(el("좋아요", resourceId = "textLike", id = 0)).broken)
        val stillOn = replayOn(el("좋아요", resourceId = "textLike", state = listOf("selected"), id = 0))
        val whyBroken = assertNotNull(stillOn.broken).why
        assertTrue("textLike≠selected" in whyBroken, whyBroken)
        assertEquals(listOf("textLike≠selected"), stillOn.missing)
        assertNotNull(replayOn(el("검색", id = 0)).broken, "an element that is not there is not one that is off")
    }

    @Test
    fun `scroll handle landing on a non-scrollable overlay keeps waiting for the scrollable`() {
        val adSplashCentredWhereTheListWas = layout(el("[운영] 프로모_스플래시", center = Point(360, 640), id = 0))
        val list = el(interactions = listOf("scrollable"), center = Point(360, 639), id = 0)
        val detail = layout(list, el("삽입곡", resourceId = "tv_row_title", center = Point(360, 900), id = 1))
        val dev = FakeDevice(adSplashCentredWhereTheListWas, adSplashCentredWhereTheListWas, adSplashCentredWhereTheListWas, detail, detail)

        val step = TraceStep(
            "Scroll down to find the \"삽입곡\" row",
            listOf(TraceAction("scrollToFind", args = mapOf("scrollable" to "@x360y639", "target" to "삽입곡", "direction" to "down"))),
            evidence = listOf("삽입곡"),
        )
        val replayed = replay(dev, step)

        assertNull(replayed.broken)
        assertTrue(dev.gestures.isEmpty(), "the row is on the arrived screen — no swipe needed")
    }

    @Test
    fun `missing evidence after actions is broken`() {
        val screen = layout(el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176), id = 0))
        val dev = FakeDevice(screen, screen, screen, screen)

        val replayed = replay(dev, tapStep(TraceTarget(null, "웹툰", Point(360, 1176)), evidence = listOf("웹툰 홈")))

        val broken = assertNotNull(replayed.broken)
        assertNull(broken.atAction)
        assertTrue("evidence" in broken.why)
    }
}
