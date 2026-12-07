package dev.nate.uiagent.cli

import dev.nate.uiagent.FakeDevice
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

    private fun controller(device: Device) = DeviceController(device, settleIntervalMs = 0)

    @Test
    fun `replays a tap by label and passes on evidence`() {
        val tab = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176), id = 0)
        val before = layout(tab, el("구독", id = 1, center = Point(500, 1176)))
        val after = layout(tab, el("구독", id = 1, center = Point(500, 1176)), el("웹툰 홈", id = 2, center = Point(360, 300)))
        val dev = FakeDevice(before, before, after, after)
        val c = controller(dev)
        c.fullLayout()

        val step = TraceStep(
            "Tap the \"웹툰\" tab",
            listOf(TraceAction("tap", target = TraceTarget(null, "웹툰", Point(360, 1176)))),
            evidence = listOf("웹툰 홈"),
        )
        val r = Replayer(c).replayStep(step)

        assertNull(r.broken)
        assertEquals(listOf("tap 360 1176"), dev.gestures)
        assertTrue(r.coordUpdates.isEmpty(), "label grounding must not rewrite lastCoords")
    }

    @Test
    fun `resourceId wins over a changed label`() {
        val btn = el("새 라벨", resourceId = "play_button", interactions = listOf("clickable"), center = Point(200, 400), id = 0)
        val l = layout(btn)
        val dev = FakeDevice(l, l, l, l)
        val c = controller(dev)
        c.fullLayout()

        val step = TraceStep(
            "Tap play",
            listOf(TraceAction("tap", target = TraceTarget("play_button", "옛 라벨", Point(999, 999)))),
            evidence = emptyList(),
        )
        val r = Replayer(c).replayStep(step)

        assertNull(r.broken)
        assertEquals(listOf("tap 200 400"), dev.gestures)
    }

    // ---------------------------------------------------------------- list cells

    private val tag = "liked_collection_card"

    /** A list as the adapter hands it: cards sharing one id, each holding its title as text. */
    private fun cards(vararg titles: String, top: Int = 486, tagged: Boolean = true): LogicalLayout = layout(
        el(interactions = listOf("scrollable"), center = Point(360, 700)),
        *titles.flatMapIndexed { i, t ->
            listOf(
                el(resourceId = tag.takeIf { tagged }, interactions = listOf("clickable"), center = Point(360, top + i * 540), parentId = 0),
                el(t, kind = "label", center = Point(360, top + 77 + i * 540), parentId = 1 + i * 2),
            )
        }.toTypedArray(),
    )

    private fun tapOf(target: TraceTarget) = TraceStep("첫 번째 컬렉션 카드를 누른다", listOf(TraceAction("tap", target = target)), evidence = emptyList())

    @Test
    fun `the first card recorded on one day's list is the first card of another day's, whatever it shows`() {
        // recorded: the model tapped the first card's title, and the step names nothing
        val then = cards("문화다양성 주간", "노동 테마 챌린지")
        val recorder = StepRecorder(1, anchors = quotedLabels("첫 번째 컬렉션 카드를 누른다"))
        val rec = DeviceController(FakeDevice(then), settleIntervalMs = 0, listener = recorder)
        rec.fullLayout()
        rec.tap("문화다양성 주간")
        val target = recorder.actions.single().target!!
        assertEquals(TraceTarget(tag, "문화다양성 주간", Point(360, 563), nth = 0), target)

        // replayed: another collection was liked since, the old first one is second now and the list sits lower
        val now = cards("새로 좋아한 컬렉션", "문화다양성 주간", "노동 테마 챌린지", top = 520)
        val dev = FakeDevice(now)
        val c = controller(dev)
        c.fullLayout()
        val r = Replayer(c).replayStep(tapOf(target))

        assertNull(r.broken)
        assertEquals(listOf("tap 360 520"), dev.gestures, "the first card, not the one holding the recorded title")
        assertTrue(r.coordUpdates.isEmpty())
    }

    @Test
    fun `a cell's place counts the cells, and fewer cells than that is broken with their number`() {
        val l = cards("가", "나")
        val dev = FakeDevice(l)
        val c = controller(dev)
        c.fullLayout()

        assertNull(Replayer(c).replayStep(tapOf(TraceTarget(tag, "옛 제목", Point(360, 1026), nth = 1))).broken)
        assertEquals(listOf("tap 360 1026"), dev.gestures)

        val r = Replayer(c).replayStep(tapOf(TraceTarget(tag, "나", Point(360, 1566), nth = 2)))
        assertEquals("cannot re-ground target (resourceId=$tag: no 3rd one on screen, 2 there)", r.broken?.why)
        assertEquals(1, dev.gestures.size, "the card that still holds the recorded title is not taken in its place")
    }

    @Test
    fun `a cell recorded with its place on an app that no longer has the id is found by its label, as before`() {
        val l = cards("문화다양성 주간", "노동 테마 챌린지", tagged = false)
        val dev = FakeDevice(l)
        val c = controller(dev)
        c.fullLayout()

        val r = Replayer(c).replayStep(tapOf(TraceTarget(tag, "노동 테마 챌린지", Point(360, 1103), nth = 1)))

        assertNull(r.broken)
        assertEquals(listOf("tap 360 1103"), dev.gestures)
    }

    @Test
    fun `a cell the step named is found by the name among the cells sharing its id`() {
        fun poster(title: String, x: Int) = el(title, resourceId = "activity_poster", interactions = listOf("clickable"), center = Point(x, 640))
        val l = layout(poster("재혼 황후", 120), poster("치이카와", 360), poster("애프터 썬셋", 600))
        val dev = FakeDevice(l)
        val c = controller(dev)
        c.fullLayout()

        // recorded when 치이카와 was the first poster: no place was written, so the name decides
        val r = Replayer(c).replayStep(tapOf(TraceTarget("activity_poster", "치이카와", Point(120, 640))))

        assertNull(r.broken)
        assertEquals(listOf("tap 360 640"), dev.gestures)
    }

    @Test
    fun `ambiguous label is disambiguated by lastCoords and rewrites them`() {
        val a = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1180), id = 0)
        val b = el("웹툰", interactions = listOf("clickable"), center = Point(100, 200), id = 1)
        val l = layout(a, b)
        val dev = FakeDevice(l, l, l, l)
        val c = controller(dev)
        c.fullLayout()

        val step = TraceStep(
            "Tap",
            listOf(TraceAction("tap", target = TraceTarget(null, "웹툰", Point(360, 1176)))),
            evidence = emptyList(),
        )
        val r = Replayer(c).replayStep(step)

        assertNull(r.broken)
        assertEquals(listOf("tap 360 1180"), dev.gestures)
        assertEquals(Point(360, 1180), r.coordUpdates[0])
    }

    @Test
    fun `vanished labeled target is broken, not blind-tapped`() {
        val l = layout(el("다른거", interactions = listOf("clickable"), id = 0))
        val dev = FakeDevice(l, l)
        val c = controller(dev)
        c.fullLayout()

        val step = TraceStep(
            "Tap",
            listOf(TraceAction("tap", target = TraceTarget(null, "사라진 라벨", Point(100, 100)))),
            evidence = emptyList(),
        )
        val r = Replayer(c).replayStep(step)

        assertNotNull(r.broken)
        assertEquals(0, r.broken!!.atAction)
        assertTrue(dev.gestures.isEmpty())
    }

    @Test
    fun `unlabeled target grounds by coordinates within tolerance`() {
        val moved = el(null, interactions = listOf("clickable"), center = Point(610, 110), id = 0)
        val l = layout(moved)
        val dev = FakeDevice(l, l, l, l)
        val c = controller(dev)
        c.fullLayout()

        val step = TraceStep(
            "Tap",
            listOf(TraceAction("tap", target = TraceTarget(null, null, Point(606, 104)))),
            evidence = emptyList(),
        )
        val r = Replayer(c).replayStep(step)

        assertNull(r.broken)
        assertEquals(listOf("tap 610 110"), dev.gestures)
        assertEquals(Point(610, 110), r.coordUpdates[0], "coordinate fallback must rewrite lastCoords")
    }

    @Test
    fun `state evidence gates replay — selected tab passes, unselected breaks`() {
        val selected = el("구독", interactions = listOf("clickable"), state = listOf("selected"),
            center = Point(72, 1176), id = 0)
        val dev = FakeDevice(layout(selected))
        val c = controller(dev)
        c.fullLayout()

        val pass = Replayer(c).replayStep(TraceStep("Tap the \"구독\" tab", emptyList(), listOf("구독"),
            stateEvidence = listOf(StateEvidence("구독", "selected"))))
        assertNull(pass.broken)

        val broken = Replayer(c).replayStep(TraceStep("Tap the \"웹툰\" tab", emptyList(), listOf("구독"),
            stateEvidence = listOf(StateEvidence("구독", "checked")))).broken
        assertNotNull(broken)
        assertTrue("구독=checked" in broken.why, broken.why)
    }

    @Test
    fun `a state turned off gates replay — there without it passes, still on or gone breaks`() {
        val off = listOf(StateEvidence("textLike", "selected", on = false))
        fun replay(vararg screen: dev.nate.uiagent.LogicalElement) = controller(FakeDevice(layout(*screen))).also { it.fullLayout() }
            .let { Replayer(it).replayStep(TraceStep("\"좋아요\"가 selected 상태가 아닌지 확인한다", emptyList(), emptyList(), stateEvidence = off)) }

        assertNull(replay(el("좋아요", resourceId = "textLike", id = 0)).broken)
        val on = replay(el("좋아요", resourceId = "textLike", state = listOf("selected"), id = 0))
        assertTrue("textLike≠selected" in assertNotNull(on.broken).why, on.broken?.why)
        assertEquals(listOf("textLike≠selected"), on.missing)
        assertNotNull(replay(el("검색", id = 0)).broken, "an element that is not there is not one that is off")
    }

    @Test
    fun `scroll handle landing on a non-scrollable overlay keeps waiting for the scrollable`() {
        // An ad splash is one full-screen image centred 1px from where the list's synthetic
        // handle points, so the nearest-element fallback grounds the handle on it (2026-10-20).
        val splash = layout(el("[운영] 프로모_스플래시", center = Point(360, 640), id = 0))
        val list = el(interactions = listOf("scrollable"), center = Point(360, 639), id = 0)
        val detail = layout(list, el("삽입곡", resourceId = "tv_row_title", center = Point(360, 900), id = 1))
        // the splash outlives the settle observation and the first poll; the detail arrives on the second
        val dev = FakeDevice(splash, splash, splash, detail, detail)
        val c = controller(dev)
        c.fullLayout()

        val step = TraceStep(
            "Scroll down to find the \"삽입곡\" row",
            listOf(TraceAction("scrollToFind", args = mapOf("scrollable" to "@x360y639", "target" to "삽입곡", "direction" to "down"))),
            evidence = listOf("삽입곡"),
        )
        val r = Replayer(c).replayStep(step)

        assertNull(r.broken)
        assertTrue(dev.gestures.isEmpty(), "the row is on the arrived screen — no swipe needed")
    }

    @Test
    fun `missing evidence after actions is broken`() {
        val tab = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176), id = 0)
        val l = layout(tab)
        val dev = FakeDevice(l, l, l, l)
        val c = controller(dev)
        c.fullLayout()

        val step = TraceStep(
            "Tap the \"웹툰\" tab",
            listOf(TraceAction("tap", target = TraceTarget(null, "웹툰", Point(360, 1176)))),
            evidence = listOf("웹툰 홈"),
        )
        val r = Replayer(c).replayStep(step)

        assertNotNull(r.broken)
        assertNull(r.broken!!.atAction)
        assertTrue("evidence" in r.broken!!.why)
    }
}
