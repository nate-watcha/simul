package dev.nate.uiagent

import dev.nate.uiagent.device.Device
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

internal fun el(
    label: String? = null,
    resourceId: String? = null,
    interactions: List<String> = emptyList(),
    state: List<String> = emptyList(),
    center: Point = Point(100, 100),
    bounds: Bounds? = null,
    id: Int = 0,
    kind: String? = null,
    origin: Origin = Origin.NATIVE,
    parentId: Int? = null,
) = LogicalElement(id, label, resourceId, interactions, state, kind, center, bounds, origin, parentId)

internal fun layout(vararg elements: LogicalElement) =
    LogicalLayout(elements.mapIndexed { i, e -> if (e.id == i) e else e.copy(id = i) })

internal class FakeDevice(vararg initial: LogicalLayout) : Device {
    private val upcoming = ArrayDeque(initial.toList())
    private var current: LogicalLayout = upcoming.first()
    val gestures = mutableListOf<String>()
    val swipes = mutableListOf<String>()
    var observeCount = 0

    override fun observe(): LogicalLayout {
        observeCount++
        if (upcoming.isNotEmpty()) current = upcoming.removeFirst()
        return current
    }

    override fun tap(x: Int, y: Int) { gestures += "tap $x $y" }
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) {
        gestures += "swipe"
        swipes += "$x1,$y1 -> $x2,$y2 in ${durationMs}ms"
    }
    override fun inputText(text: String, resourceId: String?) { gestures += "text $text" + (resourceId?.let { " into $it" } ?: "") }
    override fun keyBack() { gestures += "back" }
    override fun sleep(ms: Long) {}
    override fun releaseAutomation() { gestures += "release" }

    var framesAtEachAsk: ArrayDeque<Long>? = null
    private var framesLastTold = 0L

    override fun framesDrawnByTheApp(): Long? {
        val upcomingCounts = framesAtEachAsk ?: return null
        if (upcomingCounts.isNotEmpty()) framesLastTold = upcomingCounts.removeFirst()
        return framesLastTold
    }
}

internal class StaticDevice(var layout: LogicalLayout) : Device {
    val gestures = mutableListOf<String>()
    override fun observe(): LogicalLayout = layout
    override fun tap(x: Int, y: Int) { gestures += "tap $x $y" }
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) { gestures += "swipe" }
    override fun inputText(text: String, resourceId: String?) { gestures += "text $text" + (resourceId?.let { " into $it" } ?: "") }
    override fun keyBack() { gestures += "back" }
    override fun sleep(ms: Long) {}
}

internal fun tempDir(prefix: String = "simul-test"): File =
    File.createTempFile(prefix, "").let { it.delete(); it.mkdirs(); it }

internal fun captureStdout(block: () -> Unit): String {
    val out = ByteArrayOutputStream()
    val old = System.out
    System.setOut(PrintStream(out, true))
    try { block() } finally { System.setOut(old) }
    return out.toString()
}
