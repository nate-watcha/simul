package dev.nate.uiagent.cli

import org.jline.utils.WCWidth

internal object TuiText {
    private const val ESC = '\u001B'
    private const val BEGIN_SYNCHRONIZED_UPDATE = "$ESC[?2026h"
    private const val END_SYNCHRONIZED_UPDATE = "$ESC[?2026l"
    private const val CURSOR_HOME = "$ESC[H"
    private const val ERASE_TO_END_OF_LINE = "$ESC[K"
    private const val ERASE_BELOW = "$ESC[J"
    private const val ELLIPSIS = "…"

    fun bold(s: String) = "$ESC[1m$s$ESC[0m"
    fun dim(s: String) = "$ESC[90m$s$ESC[0m"
    fun green(s: String) = "$ESC[32m$s$ESC[0m"
    fun yellow(s: String) = "$ESC[33m$s$ESC[0m"
    fun red(s: String) = "$ESC[31m$s$ESC[0m"
    fun cyan(s: String) = "$ESC[36m$s$ESC[0m"
    fun reverseVideo(s: String) = "$ESC[7m$s$ESC[27m"

    private fun cellWidth(codePoint: Int): Int = WCWidth.wcwidth(codePoint).coerceAtLeast(0)

    fun width(s: String): Int {
        var columns = 0
        walk(s, onEscape = { _, _ -> }, onChar = { codePoint -> columns += cellWidth(codePoint) })
        return columns
    }

    fun plain(s: String): String {
        val withoutEscapes = StringBuilder()
        walk(s, onEscape = { _, _ -> }, onChar = { codePoint -> withoutEscapes.appendCodePoint(codePoint) })
        return withoutEscapes.toString()
    }

    fun clip(s: String, cols: Int): String {
        if (cols <= 0) return ""
        if (width(s) <= cols) return s
        val clipped = StringBuilder()
        val columnsBeforeEllipsis = cols - 1
        var columns = 0
        var full = false
        walk(s, onEscape = { start, end -> clipped.append(s, start, end) }) { codePoint ->
            if (full) return@walk
            val cells = cellWidth(codePoint)
            if (columns + cells > columnsBeforeEllipsis) { full = true; return@walk }
            clipped.appendCodePoint(codePoint)
            columns += cells
        }
        clipped.append(ELLIPSIS)
        val gapLeftByWideChar = cols - columns - 1
        if (gapLeftByWideChar > 0) clipped.append(" ".repeat(gapLeftByWideChar))
        return clipped.toString()
    }

    fun pad(s: String, cols: Int): String {
        val columns = width(s)
        return if (columns > cols) clip(s, cols) else s + " ".repeat(cols - columns)
    }

    fun wrap(text: String, cols: Int, indent: Int = 0): List<String> {
        if (cols <= 0) return listOf(text)
        val rows = mutableListOf<String>()
        var rest = text
        var first = true
        while (true) {
            val available = (if (first) cols else cols - indent).coerceAtLeast(1)
            val margin = if (first) "" else " ".repeat(indent)
            if (width(rest) <= available) {
                rows += margin + rest
                return rows
            }
            val fitting = fittingPrefixLength(rest, available).coerceAtLeast(Character.charCount(rest.codePointAt(0)))
            val lastSpace = rest.lastIndexOf(' ', fitting - 1)
            val breakAtSpace = lastSpace > available / 3
            val cut = if (breakAtSpace) lastSpace else fitting
            rows += margin + rest.substring(0, cut).trimEnd()
            rest = rest.substring(cut).trimStart()
            first = false
            if (rest.isEmpty()) return rows
        }
    }

    private fun fittingPrefixLength(text: String, cols: Int): Int {
        var columns = 0
        var length = 0
        while (length < text.length) {
            val codePoint = text.codePointAt(length)
            val cells = cellWidth(codePoint)
            if (columns + cells > cols) break
            columns += cells
            length += Character.charCount(codePoint)
        }
        return length
    }

    fun scrollbar(total: Int, top: Int, height: Int): List<String> {
        if (height <= 0) return emptyList()
        val nothingScrolls = total <= height
        if (nothingScrolls) return List(height) { " " }
        val thumb = (height.toLong() * height / total).toInt().coerceIn(1, height)
        val maxTop = total - height
        val thumbStart = ((height - thumb).toLong() * top / maxTop).toInt().coerceIn(0, height - thumb)
        return List(height) { row -> if (row in thumbStart until thumbStart + thumb) "┃" else dim("│") }
    }

    class Frame(val width: Int, val height: Int) {
        private class Row(val text: String, val columns: Int)

        private val rows = ArrayList<Row>(height)

        fun line(s: String = "") {
            if (rows.size >= height) return
            val text = clip(s, width)
            rows += Row(text, width(text))
        }

        fun rule() = line(dim("─".repeat(width)))

        fun split(left: String, right: String) {
            val rightColumns = width(right)
            line(pad(clip(left, (width - rightColumns - 1).coerceAtLeast(0)), (width - rightColumns).coerceAtLeast(0)) + right)
        }

        fun remaining(after: Int): Int = (height - rows.size - after).coerceAtLeast(1)

        fun render(): String {
            val painted = StringBuilder(BEGIN_SYNCHRONIZED_UPDATE + CURSOR_HOME)
            rows.forEachIndexed { i, row ->
                painted.append(row.text)
                // after a full-width row the terminal's cursor still sits on the last column: erasing from it would wipe that character
                if (row.columns < width) painted.append(ERASE_TO_END_OF_LINE)
                if (i < height - 1) painted.append("\r\n")
            }
            if (rows.size < height) painted.append(ERASE_BELOW)
            painted.append(END_SYNCHRONIZED_UPDATE)
            return painted.toString()
        }
    }

    private inline fun walk(s: String, onEscape: (start: Int, end: Int) -> Unit, onChar: (codePoint: Int) -> Unit) {
        var i = 0
        while (i < s.length) {
            val startsEscape = s[i] == ESC && i + 1 < s.length && s[i + 1] == '['
            if (startsEscape) {
                var finalByte = i + 2
                while (finalByte < s.length && s[finalByte] !in '@'..'~') finalByte++
                val end = (finalByte + 1).coerceAtMost(s.length)
                onEscape(i, end)
                i = end
                continue
            }
            val codePoint = s.codePointAt(i)
            onChar(codePoint)
            i += Character.charCount(codePoint)
        }
    }
}
