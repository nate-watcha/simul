package dev.nate.uiagent.device

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.LogicalLayout
import dev.nate.uiagent.Point
import dev.nate.uiagent.agent.SYSTEM_PROMPT
import dev.nate.uiagent.agent.TV_SYSTEM_PROMPT
import dev.nate.uiagent.agent.systemPrompt
import dev.nate.uiagent.cli.Replayer
import dev.nate.uiagent.cli.StepRecorder
import dev.nate.uiagent.cli.TraceStep
import dev.nate.uiagent.el
import dev.nate.uiagent.layout
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val CELL = 200

private class Place(val label: String?, val area: String?, val column: Int, val row: Int)

private class FakeTv(
    private val places: List<Place>,
    startAt: String,
    private val areaScrolls: Set<String> = emptySet(),
    private val focusedIsDumpedLast: Boolean = false,
    private val rowsHoldTheirNameInAChild: Boolean = false,
) : Device {
    val keys = mutableListOf<String>()
    var opened: String? = null
    private var focus: Place = places.first { it.label == startAt }
    private val scrolledRows = mutableMapOf<String, Int>()

    override val isTv = true

    override fun observe(): LogicalLayout {
        val areas = places.mapNotNull { it.area }.distinct()
        val elements = mutableListOf<LogicalElement>()
        val idOfArea = mutableMapOf<String, Int>()
        for (area in areas) {
            val inArea = places.filter { it.area == area }
            val box = Bounds(inArea.minOf { it.column } * CELL, 0, (inArea.maxOf { it.column } + 1) * CELL, 3 * CELL)
            idOfArea[area] = elements.size
            elements += el(interactions = listOf("scrollable"), bounds = box, center = Point(box.centerX, box.centerY), id = elements.size)
            elements += cells(inArea, parentId = idOfArea.getValue(area), firstId = elements.size)
        }
        elements += cells(places.filter { it.area == null }, parentId = null, firstId = elements.size)
        opened?.let { elements += el("opened $it", kind = "label", center = Point(0, 0), id = elements.size) }
        return LogicalLayout(elements.mapIndexed { index, e -> e.copy(id = index) })
    }

    private fun cells(placesHere: List<Place>, parentId: Int?, firstId: Int): List<LogicalElement> {
        val visible = placesHere.filter { rowOnScreen(it) in 0..2 }
        val inDumpOrder = if (focusedIsDumpedLast) visible.sortedBy { it === focus } else visible
        val elementsPerCell = if (rowsHoldTheirNameInAChild) 2 else 1
        return inDumpOrder.flatMapIndexed { index, place ->
            val x = place.column * CELL
            val y = rowOnScreen(place) * CELL
            val id = firstId + index * elementsPerCell
            val cell = el(
                place.label.takeUnless { rowsHoldTheirNameInAChild },
                interactions = listOf("clickable", "focusable"),
                state = if (place === focus) listOf("focused") else emptyList(),
                bounds = Bounds(x, y, x + CELL, y + CELL),
                center = Point(x + CELL / 2, y + CELL / 2),
                id = id,
                parentId = parentId,
            )
            val name = el(place.label, resourceId = "row_title", kind = "label", center = cell.center, id = id + 1, parentId = id)
            if (rowsHoldTheirNameInAChild) listOf(cell, name) else listOf(cell)
        }
    }

    private fun rowOnScreen(place: Place): Int = place.row - (place.area?.let { scrolledRows[it] } ?: 0)

    override fun pressKeys(keycodes: List<String>) = keycodes.forEach { keycode ->
        keys += keycode.removePrefix("KEYCODE_DPAD_").lowercase()
        when (keycode) {
            Arrow.UP.keycode -> moveTo(focus.column, focus.row - 1)
            Arrow.DOWN.keycode -> moveTo(focus.column, focus.row + 1)
            Arrow.LEFT.keycode -> moveTo(focus.column - 1, focus.row)
            Arrow.RIGHT.keycode -> moveTo(focus.column + 1, focus.row)
            OK_KEYCODE -> opened = focus.label
        }
    }

    private fun moveTo(column: Int, row: Int) {
        val next = places.firstOrNull { it.column == column && it.row == row }
            ?: places.filter { it.column == column && it.area != focus.area }.minByOrNull { it.row }
            ?: return
        focus = next
        val area = next.area?.takeIf { it in areaScrolls } ?: return
        scrolledRows[area] = (next.row - 1).coerceAtLeast(0)
    }

    override fun tap(x: Int, y: Int) = error("a TV has no touch")
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) = error("a TV has no touch")
    override fun inputText(text: String, resourceId: String?) {}
    override fun keyBack() {}
    override fun sleep(ms: Long) {}
}

private fun grid(columns: Int, rows: Int, area: String? = null, firstColumn: Int = 0, name: (Int, Int) -> String = { c, r -> "c${c}r$r" }) =
    (0 until rows).flatMap { row -> (0 until columns).map { column -> Place(name(column, row), area, firstColumn + column, row) } }

private fun watching(tv: Device, listener: ActionListener? = null) =
    DeviceController(tv, settleIntervalMs = 0, listener = listener).also { it.fullLayout() }

private fun remoteOf(tv: Device, listener: ActionListener? = null): RemoteController =
    assertNotNull(watching(tv, listener).remote)

class RemoteTest {

    @Test
    fun `focus walks the focus to the element and does not press OK`() {
        val tv = FakeTv(grid(columns = 3, rows = 3), startAt = "c0r0")
        val result = remoteOf(tv).focus("c2r1")

        assertEquals(listOf("down", "right", "right"), tv.keys)
        assertNull(tv.opened)
        assertContains(result, "Focused 'c2r1'")
    }

    @Test
    fun `OK is its own press and only what OK did is marked`() {
        val tv = FakeTv(grid(columns = 3, rows = 3), startAt = "c0r0")
        val remote = remoteOf(tv)
        val focused = remote.focus("c2r1")
        val pressed = remote.press("ok")

        assertFalse("opened" in focused)
        assertContains(pressed, "Pressed ok")
        assertContains(pressed, "opened c2r1")
        assertTrue(pressed.lines().none { it.first() in "+~-" && "c0r0" in it }, pressed)
    }

    @Test
    fun `focus on the element that already has it presses nothing and says so`() {
        val tv = FakeTv(grid(columns = 2, rows = 1), startAt = "c0r0")
        val result = remoteOf(tv).focus("c0r0")

        assertEquals(emptyList(), tv.keys)
        assertContains(result, "already has the focus")
    }

    @Test
    fun `the focus leaves the list it is in before it moves along it`() {
        val seasons = grid(columns = 1, rows = 3, area = "seasons") { _, r -> "season $r" }
        val episodes = grid(columns = 1, rows = 9, area = "episodes", firstColumn = 1) { _, r -> "episode $r" }
        val tv = FakeTv(seasons + episodes, startAt = "episode 0", areaScrolls = setOf("episodes"))

        remoteOf(tv).focus("season 2")

        assertEquals(listOf("left", "down", "down"), tv.keys)
    }

    @Test
    fun `the focus enters the list of the target before it moves along it`() {
        val seasons = grid(columns = 1, rows = 3, area = "seasons") { _, r -> "season $r" }
        val episodes = grid(columns = 1, rows = 9, area = "episodes", firstColumn = 1) { _, r -> "episode $r" }
        val tv = FakeTv(seasons + episodes, startAt = "season 0", areaScrolls = setOf("episodes"))

        remoteOf(tv).focus("episode 2")

        assertEquals(listOf("right", "down", "down"), tv.keys)
    }

    @Test
    fun `a target is followed while the list scrolls under a focus that stays in place`() {
        val tv = FakeTv(grid(columns = 1, rows = 3, area = "list") { _, r -> "row $r" }, startAt = "row 0", areaScrolls = setOf("list"))
        val remote = remoteOf(tv)

        remote.focus("row 2")
        remote.press("ok")

        assertEquals("row 2", tv.opened)
    }

    @Test
    fun `a row named only by the text inside it is followed by that text while the list scrolls`() {
        val rows = grid(columns = 1, rows = 9, area = "list") { _, r -> "row $r" }
        val tv = FakeTv(rows, startAt = "row 0", areaScrolls = setOf("list"), rowsHoldTheirNameInAChild = true)
        val remote = remoteOf(tv)

        assertContains(remote.focus("row 2"), "Focused")
        remote.press("ok")

        assertEquals("row 2", tv.opened)
    }

    @Test
    fun `an arrow that does nothing is not pressed again from the same place`() {
        val lShape = listOf(Place("start", null, 0, 0), Place("corner", null, 1, 0), Place("goal", null, 1, 1))
        val tv = FakeTv(lShape, startAt = "start")

        remoteOf(tv).focus("goal")

        assertEquals(listOf("down", "right", "down"), tv.keys)
    }

    @Test
    fun `text that is in nothing focusable is refused without a key press`() {
        val tv = FakeTv(grid(columns = 2, rows = 1), startAt = "c0r0")
        val c = watching(tv)
        tv.opened = "c0r0"
        c.fullLayout()

        val result = assertNotNull(c.remote).focus("opened c0r0")

        assertContains(result, "ERROR")
        assertEquals(emptyList(), tv.keys)
    }

    @Test
    fun `press sends the key as many times as asked and reports what changed`() {
        val tv = FakeTv(grid(columns = 1, rows = 3), startAt = "c0r0")
        val result = remoteOf(tv).press("down", "2")

        assertEquals(listOf("down", "down"), tv.keys)
        assertContains(result, "Pressed down 2 times")
        assertContains(result, "c0r2")
    }

    @Test
    fun `press refuses a key or a count it does not know`() {
        val tv = FakeTv(grid(columns = 1, rows = 3), startAt = "c0r0")
        val remote = remoteOf(tv)

        assertContains(remote.press("down", "many"), "ERROR")
        assertContains(remote.press("sideways"), "ERROR")
        assertEquals(emptyList(), tv.keys)
    }

    @Test
    fun `focus with a direction moves that way until a target that was off screen shows`() {
        val tv = FakeTv(grid(columns = 1, rows = 9, area = "list") { _, r -> "row $r" }, startAt = "row 0", areaScrolls = setOf("list"))
        val remote = remoteOf(tv)

        assertContains(remote.focus("row 6"), "ERROR")
        assertEquals(emptyList(), tv.keys)

        assertContains(remote.focus("row 6", "down"), "Focused 'row 6'")
        assertEquals(List(6) { "down" }, tv.keys)
    }

    @Test
    fun `focus with a direction says so when the list ends before the target shows`() {
        val tv = FakeTv(grid(columns = 1, rows = 4, area = "list") { _, r -> "row $r" }, startAt = "row 0", areaScrolls = setOf("list"))

        val result = remoteOf(tv).focus("row 9", "down")

        assertContains(result, "NOT_FOUND")
    }

    @Test
    fun `the focused element is read in its place on the screen, not last as the TV dumps it`() {
        val tv = FakeTv(grid(columns = 3, rows = 1), startAt = "c1r0", focusedIsDumpedLast = true)

        val labels = watching(tv).currentElements.map { it.label }

        assertEquals(listOf("c0r0", "c1r0", "c2r0"), labels)
    }

    @Test
    fun `a device that is not a TV has no remote and its controller reads the screen as dumped`() {
        val phone = dev.nate.uiagent.FakeDevice(layout(el("a", interactions = listOf("clickable"))))

        assertNull(watching(phone).remote)
    }

    @Test
    fun `recorded focus and presses replay through the same keys`() {
        val places = grid(columns = 3, rows = 3)
        val recorder = StepRecorder(stepIndex = 1)
        val recordingTv = FakeTv(places, startAt = "c0r0")
        val recording = remoteOf(recordingTv, recorder)
        recording.press("right")
        recording.focus("c2r2")
        recording.press("ok")

        assertEquals(listOf("press", "focus", "press"), recorder.actions.map { it.tool })

        val replayingTv = FakeTv(places, startAt = "c0r0")
        val replaying = watching(replayingTv).also { it.replaying = true }
        val replay = Replayer(replaying).replayStep(TraceStep(text = "", actions = recorder.actions, evidence = emptyList()))

        assertNull(replay.broken)
        assertEquals(recordingTv.keys, replayingTv.keys)
        assertEquals("c2r2", replayingTv.opened)
    }

    @Test
    fun `a focus recorded with a direction looks that way again in the replay`() {
        val rows = grid(columns = 1, rows = 9, area = "list") { _, r -> "row $r" }
        val recorder = StepRecorder(stepIndex = 1)
        remoteOf(FakeTv(rows, startAt = "row 0", areaScrolls = setOf("list")), recorder).focus("row 6", "down")

        val replayingTv = FakeTv(rows, startAt = "row 0", areaScrolls = setOf("list"))
        val replaying = watching(replayingTv).also { it.replaying = true }
        val replay = Replayer(replaying).replayStep(TraceStep(text = "", actions = recorder.actions, evidence = emptyList()))

        assertNull(replay.broken)
        assertEquals(List(6) { "down" }, replayingTv.keys)
    }

    @Test
    fun `a focus that gave up after pressing keys is recorded, since the screen is no longer where it was`() {
        val rows = grid(columns = 1, rows = 9, area = "list") { _, r -> "row $r" }
        val recorder = StepRecorder(stepIndex = 1)
        val tv = FakeTv(rows, startAt = "row 0", areaScrolls = setOf("list"), rowsHoldTheirNameInAChild = true)
        val c = watching(tv, recorder)
        val unnamedRowThatScrollsAway = c.currentElements.last { it.takesFocus }

        val result = assertNotNull(c.remote).focus(syntheticHandle(unnamedRowThatScrollsAway))

        assertTrue(tv.keys.isNotEmpty())
        assertTrue(result.startsWith("NOT_REACHED"), result)
        assertEquals(listOf("focus"), recorder.actions.map { it.tool })
    }

    @Test
    fun `a trace recorded with a remote breaks on a device without one`() {
        val recorder = StepRecorder(stepIndex = 1)
        remoteOf(FakeTv(grid(columns = 2, rows = 1), startAt = "c0r0"), recorder).press("right")

        val phone = watching(dev.nate.uiagent.FakeDevice(layout(el("c0r0", interactions = listOf("clickable"))))).also { it.replaying = true }
        val replay = Replayer(phone).replayStep(TraceStep(text = "", actions = recorder.actions, evidence = emptyList()))

        assertContains(assertNotNull(replay.broken).toString(), "recorded on a TV")
    }

    @Test
    fun `a TV gets its own system prompt, with no touch in it`() {
        assertEquals(SYSTEM_PROMPT, systemPrompt())
        assertEquals(TV_SYSTEM_PROMPT, systemPrompt(tv = true))
        listOf("tap", "Tap", "swipe", "scrollToFind").forEach { touchWord -> assertFalse(touchWord in TV_SYSTEM_PROMPT, touchWord) }
        listOf("focus(", "press(").forEach { remoteTool -> assertFalse(remoteTool in SYSTEM_PROMPT, remoteTool) }
    }
}
