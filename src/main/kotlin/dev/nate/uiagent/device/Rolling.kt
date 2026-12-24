package dev.nate.uiagent.device

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.Point

class Rolling {
    data class ScrollArea(val key: String, val center: Point, val bounds: Bounds, val interactions: List<String>)

    data class TextPlace(val resourceId: String?, val kind: String?, val interactions: List<String>, val bounds: Bounds) {
        fun holds(e: LogicalElement): Boolean =
            e.label != null && e.resourceId == resourceId && e.kind == kind && e.interactions == interactions &&
                e.bounds?.let { mostlyOver(it, bounds) } == true

        fun isWhere(other: TextPlace): Boolean =
            resourceId == other.resourceId && kind == other.kind && interactions == other.interactions && mostlyOver(bounds, other.bounds)
    }

    data class TextChangedInPlace(val place: TextPlace, val nowReads: String)

    private val timesChangedByItself = mutableMapOf<String, Int>()
    private val areasThatKeepTurning = mutableSetOf<ScrollArea>()
    private val placesWhereTextKeepsChanging = mutableListOf<TextPlace>()

    val volatileKeys: Set<String> get() = timesChangedByItself.filterValues { it >= CHANGES_UNTIL_VOLATILE }.keys

    fun changedByItself(key: String) {
        timesChangedByItself.merge(key, 1, Int::plus)
    }

    fun keepsTurning(area: ScrollArea): Boolean = areasThatKeepTurning.add(area)

    fun textKeepsChangingAt(place: TextPlace): Boolean {
        if (placesWhereTextKeepsChanging.any { it.isWhere(place) }) return false
        return placesWhereTextKeepsChanging.add(place)
    }

    fun idsUnderATurningArea(elements: List<LogicalElement>): Set<Int> {
        if (areasThatKeepTurning.isEmpty()) return emptySet()
        val under = HashSet<Int>()
        val turningAreas = HashSet<Int>()
        for (e in elements) {
            val parent = e.parentId
            if (parent != null && (parent in turningAreas || parent in under)) under += e.id
            if (scrollAreaOf(e)?.let { it in areasThatKeepTurning } == true) turningAreas += e.id
        }
        return under
    }

    fun apartFromWhatRolls(elements: List<LogicalElement>): List<LogicalElement> {
        val under = idsUnderATurningArea(elements)
        val volatile = volatileKeys
        return elements.filterNot { e -> e.id in under || diffKey(e) in volatile || placesWhereTextKeepsChanging.any { it.holds(e) } }
    }

    fun textsChangedInPlaceOutsideTurningAreas(from: List<LogicalElement>, to: List<LogicalElement>): List<TextChangedInPlace> {
        val wasUnder = idsUnderATurningArea(from)
        val isUnder = idsUnderATurningArea(to)
        return textsChangedInPlace(from.filterNot { it.id in wasUnder }, to.filterNot { it.id in isUnder })
    }

    fun alikeApartFromWhatRolls(a: List<LogicalElement>, b: List<LogicalElement>): Boolean =
        signature(apartFromWhatRolls(a)) == signature(apartFromWhatRolls(b))

    fun changedApartFromWhatRolls(from: List<LogicalElement>, to: List<LogicalElement>): List<LogicalElement> {
        val before = apartFromWhatRolls(from)
        val after = apartFromWhatRolls(to)
        val arrived = after.filterNot { signature(listOf(it)).single() in signature(before) }
        return arrived.ifEmpty { before.filterNot { signature(listOf(it)).single() in signature(after) } }
    }

    fun withoutWhatRolls(diff: LayoutDiff, old: List<LogicalElement>, new: List<LogicalElement>): LayoutDiff {
        val wasUnder = idsUnderATurningArea(old)
        val isUnder = idsUnderATurningArea(new)
        val added = diff.added.filterNot { it.id in isUnder }
        val removed = diff.removed.filterNot { it.id in wasUnder }
        val changed = diff.changed.filterNot { it.id in isUnder }
        val leftOut = diff.added.size + diff.removed.size + diff.changed.size - added.size - removed.size - changed.size
        return LayoutDiff(added, removed, changed, diff.volatileSuppressed + leftOut)
    }

    companion object {
        private const val CHANGES_UNTIL_VOLATILE = 2
        private const val AREA_FRACTION_THAT_IS_A_TURN = 2
        private const val AREA_FRACTION_THAT_IS_THE_SAME_PLACE = 2
        private const val MOST_TEXTS_CHANGING_IN_PLACE_AT_ONCE = 3

        fun textsChangedInPlace(a: List<LogicalElement>, b: List<LogicalElement>): List<TextChangedInPlace> {
            val keysInA = a.map(::diffKey).toSet()
            val keysInB = b.map(::diffKey).toSet()
            val leftTheScreen = a.filter { it.label != null && it.bounds != null && diffKey(it) !in keysInB }
            val newOnTheScreen = b.filter { it.label != null && it.bounds != null && diffKey(it) !in keysInA }.toMutableList()
            val replaced = leftTheScreen.mapNotNull { old ->
                val inItsPlace = newOnTheScreen.firstOrNull { new ->
                    new.resourceId == old.resourceId && new.kind == old.kind && new.interactions == old.interactions &&
                        mostlyOver(old.bounds!!, new.bounds!!)
                } ?: return@mapNotNull null
                newOnTheScreen.remove(inItsPlace)
                old to inItsPlace
            }
            if (replaced.isEmpty() || replaced.size > MOST_TEXTS_CHANGING_IN_PLACE_AT_ONCE) return emptyList()
            val restOfA = keysInA - replaced.map { (old, _) -> diffKey(old) }.toSet()
            val restOfB = keysInB - replaced.map { (_, new) -> diffKey(new) }.toSet()
            val nothingElseCameOrLeft = restOfA == restOfB
            if (!nothingElseCameOrLeft) return emptyList()
            return replaced.map { (old, new) ->
                TextChangedInPlace(TextPlace(new.resourceId, new.kind, new.interactions, union(old.bounds!!, new.bounds!!)), new.label!!)
            }
        }

        private fun mostlyOver(a: Bounds, b: Bounds): Boolean {
            val shared = clip(a, b) ?: return false
            return pixels(shared) * AREA_FRACTION_THAT_IS_THE_SAME_PLACE >= maxOf(pixels(a), pixels(b))
        }

        fun scrollAreaOf(e: LogicalElement): ScrollArea? = e.bounds?.let { ScrollArea(diffKey(e), e.center, it, e.interactions) }

        fun areasTurnedOver(a: List<LogicalElement>, b: List<LogicalElement>): Set<ScrollArea> {
            val inA = signature(a)
            val inB = signature(b)
            val spanOfWhatDiffers = HashMap<ScrollArea, Bounds>()
            spanWhatDiffersPerNearestStayingScrollArea(a, inB, spanOfWhatDiffers)
            spanWhatDiffersPerNearestStayingScrollArea(b, inA, spanOfWhatDiffers)
            return spanOfWhatDiffers.filter { (area, span) -> pixels(span) * AREA_FRACTION_THAT_IS_A_TURN >= pixels(area.bounds) }.keys
        }

        private fun spanWhatDiffersPerNearestStayingScrollArea(
            frame: List<LogicalElement>,
            otherFrame: Set<String>,
            spanOfWhatDiffers: MutableMap<ScrollArea, Bounds>,
        ) {
            val byId = frame.associateBy { it.id }
            fun stayed(e: LogicalElement) = signature(listOf(e)).single() in otherFrame
            for (e in frame) {
                if (stayed(e)) continue
                val box = e.bounds ?: continue
                val nearestStayingScrollArea = generateSequence(e.parentId?.let(byId::get)) { it.parentId?.let(byId::get) }
                    .firstOrNull { "scrollable" in it.interactions && it.bounds != null && stayed(it) }
                val area = nearestStayingScrollArea?.let(::scrollAreaOf) ?: continue
                val shownPart = clip(box, area.bounds) ?: continue
                spanOfWhatDiffers.merge(area, shownPart, ::union)
            }
        }

        private fun clip(b: Bounds, to: Bounds): Bounds? =
            Bounds(maxOf(b.x0, to.x0), maxOf(b.y0, to.y0), minOf(b.x1, to.x1), minOf(b.y1, to.y1)).takeIf { it.width > 0 && it.height > 0 }

        private fun union(a: Bounds, b: Bounds) = Bounds(minOf(a.x0, b.x0), minOf(a.y0, b.y0), maxOf(a.x1, b.x1), maxOf(a.y1, b.y1))

        private fun pixels(b: Bounds): Long = b.width.toLong() * b.height
    }
}
