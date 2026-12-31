package dev.nate.uiagent.device

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.Point
import kotlin.math.abs

data class Stroke(val x1: Int, val y1: Int, val x2: Int, val y2: Int)

object SwipeGeometry {
    const val SWIPE_DURATION_MS = 500
    const val DRAG_MIN_MS = 400

    private const val SWIPE_START_PCT = 68
    private const val SIDEWAYS_SWIPE_START_PCT = 80
    private const val SWIPE_END_PCT = 10

    // `input swipe` lifts the finger at its constant speed, and that speed carries on as a fling.
    private const val DRAG_PX_PER_SEC = 400

    private const val ASSUMED_HALF_WIDTH = 300
    private const val ASSUMED_HALF_HEIGHT = 500

    private val focusableThenTallest =
        compareBy<Pair<LogicalElement, Bounds>>({ (scrollable, _) -> "focusable" in scrollable.interactions }, { (_, bounds) -> bounds.height })

    fun isVertical(direction: String): Boolean = direction == "up" || direction == "down"

    fun fingerTravelsTowardOrigin(direction: String): Boolean = direction == "down" || direction == "left"

    fun region(target: LogicalElement, vertical: Boolean, all: List<LogicalElement>): Bounds {
        val own = target.bounds ?: assumedBoundsAround(target.center)
        return if (vertical) verticalListUnder(target.center, all) ?: own else own
    }

    private fun verticalListUnder(point: Point, all: List<LogicalElement>): Bounds? =
        all.filter { "scrollable" in it.interactions }
            .mapNotNull { scrollable -> scrollable.bounds?.takeIf { point in it }?.let { scrollable to it } }
            .maxWithOrNull(focusableThenTallest)
            ?.second

    fun scrollStroke(target: LogicalElement, direction: String, all: List<LogicalElement>): Stroke {
        val vertical = isVertical(direction)
        val region = region(target, vertical, all)
        val (origin, length) = axisOf(region, vertical)
        val far = origin + length * (if (vertical) SWIPE_START_PCT else SIDEWAYS_SWIPE_START_PCT) / 100
        val near = origin + length * SWIPE_END_PCT / 100
        return if (fingerTravelsTowardOrigin(direction)) strokeAlongAxis(region, vertical, from = far, to = near)
        else strokeAlongAxis(region, vertical, from = near, to = far)
    }

    fun dragStroke(region: Bounds, vertical: Boolean, towardOriginPx: Int): Stroke {
        val (origin, length) = axisOf(region, vertical)
        val scrollStartLine = origin + length * SWIPE_START_PCT / 100
        val middle = origin + length / 2
        val from = if (towardOriginPx > 0) scrollStartLine else middle
        return strokeAlongAxis(region, vertical, from, to = from - towardOriginPx)
    }

    fun dragDurationMs(distancePx: Int): Int = maxOf(DRAG_MIN_MS, abs(distancePx) * 1000 / DRAG_PX_PER_SEC)

    private fun axisOf(region: Bounds, vertical: Boolean): Pair<Int, Int> =
        if (vertical) region.y0 to region.height else region.x0 to region.width

    private fun strokeAlongAxis(region: Bounds, vertical: Boolean, from: Int, to: Int): Stroke =
        if (vertical) Stroke(region.centerX, from, region.centerX, to) else Stroke(from, region.centerY, to, region.centerY)

    private fun assumedBoundsAround(center: Point) = Bounds(
        maxOf(0, center.x - ASSUMED_HALF_WIDTH), maxOf(0, center.y - ASSUMED_HALF_HEIGHT),
        center.x + ASSUMED_HALF_WIDTH, center.y + ASSUMED_HALF_HEIGHT,
    )
}
