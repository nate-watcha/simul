package dev.nate.uiagent.device

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.LogicalLayout
import dev.nate.uiagent.Point

enum class Arrow(val keycode: String) {
    UP("KEYCODE_DPAD_UP"),
    DOWN("KEYCODE_DPAD_DOWN"),
    LEFT("KEYCODE_DPAD_LEFT"),
    RIGHT("KEYCODE_DPAD_RIGHT");

    val direction: String get() = name.lowercase()
    val isVertical: Boolean get() = this == UP || this == DOWN

    val opposite: Arrow
        get() = when (this) {
            UP -> DOWN
            DOWN -> UP
            LEFT -> RIGHT
            RIGHT -> LEFT
        }

    companion object {
        fun named(direction: String): Arrow? = entries.firstOrNull { it.direction == direction.trim().lowercase() }
    }
}

internal const val OK_KEYCODE = "KEYCODE_DPAD_CENTER"

private const val FOCUSED = "focused"
private const val FOCUSABLE = "focusable"
private const val SCROLLABLE = "scrollable"
private const val SHARED_EXTENT_TO_BE_IN_ONE_LINE = 0.3

internal val LogicalElement.takesFocus: Boolean get() = FOCUSABLE in interactions && SCROLLABLE !in interactions

internal class FocusMap(private val elements: List<LogicalElement>) {
    private val byId = elements.associateBy { it.id }

    val focus: LogicalElement? = elements.lastOrNull { FOCUSED in it.state }

    fun elementTakingFocusFor(e: LogicalElement): LogicalElement? =
        (sequenceOf(e) + innermostFirstAround(e)).firstOrNull { it.takesFocus }

    fun sameElementAs(earlier: LogicalElement): LogicalElement? {
        val alike = elements.filter { it.label == earlier.label && it.resourceId == earlier.resourceId && it.takesFocus == earlier.takesFocus }
        val named = earlier.label != null || earlier.resourceId != null
        return alike.singleOrNull().takeIf { named } ?: alike.firstOrNull { it.center == earlier.center }
    }

    fun arrowToward(target: LogicalElement): Arrow? {
        val from = focus ?: return null
        val aroundFocus = outermostFirstAround(from)
        val aroundTarget = outermostFirstAround(target)
        val idsAroundTarget = aroundTarget.map { it.id }.toSet() + target.id
        val idsAroundFocus = aroundFocus.map { it.id }.toSet() + from.id
        aroundFocus.filter { it.id !in idsAroundTarget }.forEach { areaToLeave ->
            arrowInto(areaToLeave, from = target.center)?.let { return it.opposite }
        }
        aroundTarget.filter { it.id !in idsAroundFocus }.forEach { areaToEnter ->
            arrowInto(areaToEnter, from = from.center)?.let { return it }
        }
        return arrowBetween(from.extent, target.extent)
    }

    fun arrowInto(area: LogicalElement, from: Point = focus?.center ?: area.center): Arrow? {
        val bounds = area.bounds ?: return null
        return when {
            from.x < bounds.x0 -> Arrow.RIGHT
            from.x > bounds.x1 -> Arrow.LEFT
            from.y < bounds.y0 -> Arrow.DOWN
            from.y > bounds.y1 -> Arrow.UP
            else -> null
        }
    }

    fun arrowOnTheOtherAxis(arrow: Arrow, target: LogicalElement): Arrow? {
        val from = focus ?: return null
        return when {
            arrow.isVertical && target.center.x != from.center.x -> if (target.center.x > from.center.x) Arrow.RIGHT else Arrow.LEFT
            !arrow.isVertical && target.center.y != from.center.y -> if (target.center.y > from.center.y) Arrow.DOWN else Arrow.UP
            else -> null
        }
    }

    private fun arrowBetween(from: Bounds, to: Bounds): Arrow? {
        val inOneRow = shared(from.y0, from.y1, to.y0, to.y1) > minOf(from.height, to.height) * SHARED_EXTENT_TO_BE_IN_ONE_LINE
        val inOneColumn = shared(from.x0, from.x1, to.x0, to.x1) > minOf(from.width, to.width) * SHARED_EXTENT_TO_BE_IN_ONE_LINE
        return when {
            !inOneRow -> if (to.centerY > from.centerY) Arrow.DOWN else Arrow.UP
            !inOneColumn -> if (to.centerX > from.centerX) Arrow.RIGHT else Arrow.LEFT
            else -> null
        }
    }

    private fun shared(a0: Int, a1: Int, b0: Int, b1: Int): Int = minOf(a1, b1) - maxOf(a0, b0)

    private val LogicalElement.extent: Bounds get() = bounds ?: Bounds(center.x, center.y, center.x, center.y)

    private fun innermostFirstAround(e: LogicalElement): Sequence<LogicalElement> =
        generateSequence(e.parentId?.let(byId::get)) { it.parentId?.let(byId::get) }

    private fun outermostFirstAround(e: LogicalElement): List<LogicalElement> = innermostFirstAround(e).toList().asReversed()

}

internal class FocusWalk(
    private val elementsNow: () -> List<LogicalElement>,
    private val pressAndSettle: (Arrow) -> Unit,
    private val alike: (List<LogicalElement>, List<LogicalElement>) -> Boolean,
) {
    sealed interface End {
        data class Arrived(val at: LogicalElement) : End
        data class Lost(val why: String) : End
    }

    fun to(element: LogicalElement): End {
        var asNamed = element
        val arrowsThatDidNothing = mutableSetOf<Pair<String, Arrow>>()
        repeat(MOST_PRESSES) {
            val before = elementsNow()
            val map = FocusMap(before)
            asNamed = map.sameElementAs(asNamed) ?: return End.Lost("it left the screen while the focus moved")
            val target = map.elementTakingFocusFor(asNamed) ?: return End.Lost("it cannot take the focus")
            val focus = map.focus ?: return End.Lost("nothing on the screen has the focus")
            if (focus.id == target.id) return End.Arrived(target)
            val standingAt = placeOf(focus)
            val straight = map.arrowToward(target) ?: return End.Lost("the focus is on '${handleOf(focus)}', which lies over it")
            val arrow = straight.takeIf { standingAt to it !in arrowsThatDidNothing }
                ?: map.arrowOnTheOtherAxis(straight, target)?.takeIf { standingAt to it !in arrowsThatDidNothing }
                ?: return End.Lost("the focus stops at '${handleOf(focus)}'")
            pressAndSettle(arrow)
            val after = elementsNow()
            val focusAfter = FocusMap(after).focus
            val nothingHappened = focusAfter != null && placeOf(focusAfter) == standingAt && alike(before, after)
            if (nothingHappened) arrowsThatDidNothing += standingAt to arrow
        }
        return End.Lost("the focus did not get there in $MOST_PRESSES presses")
    }

    private fun placeOf(e: LogicalElement): String = diffKey(e) + "@" + e.center.x + "," + e.center.y

    private companion object {
        const val MOST_PRESSES = 60
    }
}

internal fun focusedSiblingInScreenOrder(layout: LogicalLayout): LogicalLayout {
    val elements = layout.elements
    val focused = elements.lastOrNull { FOCUSED in it.state } ?: return layout
    val focusedBounds = focused.bounds ?: return layout
    val firstThatFollowsIt = elements.firstOrNull { sibling ->
        sibling.parentId == focused.parentId && sibling.id != focused.id && sibling.bounds?.let { follows(it, focusedBounds) } == true
    } ?: return layout
    if (firstThatFollowsIt.id > focused.id) return layout

    val endOfFocusedSubtree = (focused.id + 1 until elements.size).firstOrNull { isOutsideSubtree(elements, it, focused.id) } ?: elements.size
    val focusedSubtree = elements.subList(focused.id, endOfFocusedSubtree)
    val reordered = elements.subList(0, firstThatFollowsIt.id) + focusedSubtree +
        elements.subList(firstThatFollowsIt.id, focused.id) + elements.subList(endOfFocusedSubtree, elements.size)
    val newIdOf = reordered.withIndex().associate { (index, element) -> element.id to index }
    return LogicalLayout(
        reordered.map { it.copy(id = newIdOf.getValue(it.id), parentId = it.parentId?.let(newIdOf::getValue)) },
        layout.webNote,
        layout.packages,
    )
}

private fun follows(later: Bounds, earlier: Bounds): Boolean {
    val sharedHeight = minOf(later.y1, earlier.y1) - maxOf(later.y0, earlier.y0)
    val inOneRow = sharedHeight > minOf(later.height, earlier.height) / 2
    return if (inOneRow) later.x0 > earlier.x0 else later.centerY > earlier.centerY
}

private fun isOutsideSubtree(elements: List<LogicalElement>, index: Int, rootId: Int): Boolean {
    var ancestor = elements[index].parentId
    while (ancestor != null) {
        if (ancestor == rootId) return false
        ancestor = elements[ancestor].parentId
    }
    return true
}
