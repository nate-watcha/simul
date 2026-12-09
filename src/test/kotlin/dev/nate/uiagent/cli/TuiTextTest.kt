package dev.nate.uiagent.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TuiTextTest {
    private val esc = "\u001B"

    @Test
    fun `width ignores escapes and counts CJK as two columns`() {
        assertEquals(5, TuiText.width("hello"))
        assertEquals(5, TuiText.width(TuiText.green("hello")))
        assertEquals(6, TuiText.width("보관함"))
        assertEquals(9, TuiText.width(TuiText.bold("보관함") + " ok"))
    }

    @Test
    fun `clip keeps escapes balanced, never splits a wide char, and ends with an ellipsis`() {
        val clipped = TuiText.clip(TuiText.red("보관함 탭을 눌러"), 6)
        assertEquals(6, TuiText.width(clipped))
        assertTrue(clipped.endsWith("$esc[0m…") || clipped.endsWith("$esc[0m… "), clipped)
        assertTrue(clipped.startsWith("$esc[31m"))
        assertEquals(5, TuiText.width(TuiText.clip("가나다라", 5)), "the column a wide char leaves over is padded, not overflowed")
        assertEquals("abc", TuiText.clip("abc", 3))
    }

    @Test
    fun `frame is exactly height rows, clipped to width, with no EL after a full-width row`() {
        val fullWidthRow = "1234567890"
        val frame = TuiText.Frame(width = 10, height = 3)
        frame.line(fullWidthRow)
        frame.line("short")
        frame.line("this is far too long for ten columns")
        frame.line("beyond the height")
        val painted = frame.render()
        val rows = painted.removePrefix("$esc[?2026h$esc[H").removeSuffix("$esc[?2026l").split("\r\n")
        assertEquals(3, rows.size)
        assertEquals(fullWidthRow, rows[0], "no ESC[K after a full-width row")
        assertEquals("short$esc[K", rows[1])
        assertEquals(10, TuiText.width(rows[2].removeSuffix("$esc[K")))
        assertTrue(rows[2].contains("…"))
        assertTrue(!painted.endsWith("\r\n"), "the last row must not scroll the screen")
    }

    @Test
    fun `wrap ends on a column too narrow for a wide char - the char takes a row of its own`() {
        assertEquals(listOf("가", "나", "a"), TuiText.wrap("가나a", cols = 1))
        assertEquals(listOf("ab", "  가", "  나"), TuiText.wrap("ab가나", cols = 3, indent = 2))
    }
}
