package dev.nate.uiagent.device

import dev.nate.uiagent.Point
import dev.nate.uiagent.el
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LayoutDiffTest {
    private fun chip(y: Int, vararg state: String) = el("영화", resourceId = "chip", center = Point(100, y), state = state.toList())

    @Test
    fun `a second element of the same name is added, not also changed`() {
        val diff = computeDiff(listOf(chip(100)), listOf(chip(100), chip(200)))

        assertEquals(1, diff.added.size)
        assertTrue(diff.changed.isEmpty(), "the one that was there kept its state: ${diff.changed}")
    }

    @Test
    fun `one of two elements of the same name leaving is removed, not also changed`() {
        val diff = computeDiff(listOf(chip(100), chip(200, "selected")), listOf(chip(200, "selected")))

        assertEquals(1, diff.removed.size)
        assertTrue(diff.changed.isEmpty(), "the one that stayed kept its state: ${diff.changed}")
    }

    @Test
    fun `a state that changes while another of the same name arrives is both`() {
        val diff = computeDiff(listOf(chip(100)), listOf(chip(100, "selected"), chip(200, "selected")))

        assertEquals(1, diff.added.size)
        assertEquals(1, diff.changed.size, "the unselected one is gone: a state changed")
    }

    @Test
    fun `the same elements in the same states are no change, whatever their order`() {
        val diff = computeDiff(listOf(chip(100, "selected"), chip(200)), listOf(chip(200), chip(100, "selected")))

        assertTrue(diff.isEmpty)
    }

    @Test
    fun `a screen that changes whole is rendered whole`() {
        val old = (1..40).map { el("old $it", resourceId = "old_$it", center = Point(100, it * 10)) }
        val new = (1..40).map { el("new $it", resourceId = "new_$it", center = Point(100, it * 10)) }

        val lines = renderDiff(computeDiff(old, new)).lines()

        assertEquals(40, lines.count { it.startsWith("+ ") })
        assertEquals(40, lines.count { it.startsWith("- ") })
    }
}
