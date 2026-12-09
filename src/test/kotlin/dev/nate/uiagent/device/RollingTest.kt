package dev.nate.uiagent.device

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.Point
import dev.nate.uiagent.el
import dev.nate.uiagent.layout
import kotlin.test.Test
import kotlin.test.assertEquals

class RollingTest {
    private val list = el("목록", interactions = listOf("scrollable"), center = Point(360, 645), bounds = Bounds(0, 170, 720, 1120))
    private val pager = el(interactions = listOf("scrollable"), center = Point(360, 664), bounds = Bounds(0, 358, 720, 970), parentId = 0)

    private fun screen(title: String, count: String = "769,923,646", titleAt: Int = 62): List<LogicalElement> = layout(
        list,
        pager,
        el(title, kind = "label", center = Point(titleAt + 224, 848), bounds = Bounds(titleAt, 822, titleAt + 448, 874), parentId = 1),
        el("$title 예고편", interactions = listOf("focusable"), center = Point(360, 636), bounds = Bounds(30, 450, 690, 822), parentId = 1),
        el("상세보기", interactions = listOf("clickable"), center = Point(584, 876), bounds = Bounds(510, 828, 658, 924), parentId = 1),
        el(count, kind = "label", center = Point(317, 1100), bounds = Bounds(246, 1085, 388, 1114), parentId = 0),
    ).elements

    private fun areas(a: List<LogicalElement>, b: List<LogicalElement>) = Rolling.areasTurnedOver(a, b).map { it.key }

    @Test
    fun `a pager whose page was replaced turned over - the list it sits in did not`() {
        assertEquals(listOf("@x360y664"), areas(screen("작품 1"), screen("작품 2")))
    }

    @Test
    fun `a page caught sliding counts - the same labels somewhere else`() {
        assertEquals(listOf("@x360y664"), areas(screen("작품 1"), screen("작품 1", titleAt = -200).map {
            if (it.label == "작품 1 예고편") it.copy(center = Point(100, 636), bounds = Bounds(-230, 450, 430, 822)) else it
        }))
    }

    @Test
    fun `a line of text ticking in a list does not make the list a rolling area`() {
        assertEquals(emptyList(), areas(screen("작품 1"), screen("작품 1", count = "769,923,651")))
    }

    @Test
    fun `nothing turned over between two equal frames`() {
        assertEquals(emptyList(), areas(screen("작품 1"), screen("작품 1")))
    }

    @Test
    fun `what is under a known area is left out of the comparison, the area itself is not`() {
        val rolling = Rolling()
        rolling.keepsTurning(Rolling.scrollAreaOf(pager.copy(id = 1))!!)

        assertEquals(true, rolling.alikeApartFromWhatRolls(screen("작품 1"), screen("작품 2")))
        assertEquals(false, rolling.alikeApartFromWhatRolls(screen("작품 1"), screen("작품 2", count = "1")))
        assertEquals(listOf("목록", "@x360y664", "769,923,646"), rolling.apartFromWhatRolls(screen("작품 1")).map(::handleOf))
    }

    @Test
    fun `an area of the same name somewhere else on screen is another area`() {
        val rolling = Rolling()
        rolling.keepsTurning(Rolling.scrollAreaOf(pager)!!)
        val moved = screen("작품 1").map { if (it.id == 1) it.copy(center = Point(360, 500), bounds = Bounds(0, 194, 720, 806)) else it }

        assertEquals(emptySet(), rolling.idsUnderATurningArea(moved))
    }
}
