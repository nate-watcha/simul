package dev.nate.uiagent.cli

import dev.nate.uiagent.FakeDevice
import dev.nate.uiagent.layout
import dev.nate.uiagent.el
import dev.nate.uiagent.Point
import dev.nate.uiagent.device.DeviceController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FastReplayTest {

    private val tab = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176), id = 0)
    private val home = layout(tab)
    private val webtoonHome = layout(tab, el("웹툰 홈", id = 1, center = Point(360, 300)))

    private fun tapStep(label: String, recordedAt: Point, evidence: List<String> = emptyList()) = TraceStep(
        "Tap the \"$label\" tab",
        listOf(TraceAction("tap", target = TraceTarget(null, label, recordedAt))),
        evidence = evidence,
    )

    private val tapTheTab = tapStep("웹툰", Point(360, 1176), evidence = listOf("웹툰 홈"))
    private val tapALabelThatIsGone = tapStep("사라진 라벨", Point(100, 100))

    private fun replayFast(dev: FakeDevice, step: TraceStep): Replayer.StepReplay {
        val controller = DeviceController(dev, settleIntervalMs = 0).also { it.fastObserve = true }
        controller.fullLayout()
        return Replayer(controller).replayStep(step)
    }

    @Test
    fun `happy path uses one observation per action`() {
        val dev = FakeDevice(home, webtoonHome)

        val replayed = replayFast(dev, tapTheTab)

        assertNull(replayed.broken)
        assertEquals(2, dev.observeCount, "fast replay must not double-observe")
        assertEquals(listOf("tap 360 1176"), dev.gestures)
    }

    @Test
    fun `evidence missing on the fast frame is polled for and taken on the first frame that has it`() {
        val stillLoadingAfterTheTap = layout(tab)
        val dev = FakeDevice(home, stillLoadingAfterTheTap, webtoonHome)

        val replayed = replayFast(dev, tapTheTab)

        assertNull(replayed.broken, "evidence must be polled for: ${replayed.broken}")
        assertEquals(3, dev.observeCount, "initial + post-tap fast + one poll")
    }

    @Test
    fun `a slow load that holds a stable loading screen is not given up on`() {
        val loading = layout(tab, el("로딩중", id = 1, center = Point(1, 1)))
        val dev = FakeDevice(home, loading, loading, loading, webtoonHome)

        val replayed = replayFast(dev, tapTheTab)

        assertNull(replayed.broken, "must wait through a stable loading screen: ${replayed.broken}")
        assertEquals(5, dev.observeCount)
    }

    @Test
    fun `a target caught mid-slide is tapped where it comes to rest, not where the frame had it`() {
        fun editProfileAt(x: Int) = layout(el("프로필 수정", interactions = listOf("clickable"), center = Point(x, 826), id = 0))
        val dev = FakeDevice(editProfileAt(-22), editProfileAt(169), editProfileAt(169))

        val replayed = replayFast(dev, tapStep("프로필 수정", Point(169, 826)))

        assertNull(replayed.broken)
        assertEquals(listOf("tap 169 826"), dev.gestures)
        assertEquals(3, dev.observeCount, "initial + one poll that finds it at its recorded place + post-tap")
    }

    @Test
    fun `grounding failure on the fast frame waits for the target`() {
        val targetNotThereYet = layout(el("로딩중", id = 5, center = Point(1, 1)))
        val dev = FakeDevice(targetNotThereYet, home, webtoonHome)

        val replayed = replayFast(dev, tapTheTab)

        assertNull(replayed.broken, "grounding must poll for the target: ${replayed.broken}")
        assertEquals(listOf("tap 360 1176"), dev.gestures)
        assertEquals(3, dev.observeCount, "fast + poll + post-tap fast")
    }

    @Test
    fun `a genuinely vanished target is still broken, judged on a settled screen`() {
        val dev = FakeDevice(home)

        val replayed = replayFast(dev, tapALabelThatIsGone)

        val broken = assertNotNull(replayed.broken)
        assertEquals(0, broken.atAction)
        assertTrue(dev.observeCount >= 3, "must have polled before giving up (n=${dev.observeCount})")
        assertTrue(dev.gestures.isEmpty())
    }
}
