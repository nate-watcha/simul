package dev.nate.uiagent.cli

object MiniYaml {

    fun parse(text: String): Map<String, Any> {
        val lines = text.lines()
            .filter { it.isNotBlank() && !isCommentLine(it) }
            .map { it.trimEnd() }
        val firstLine = lines.firstOrNull() ?: return emptyMap()
        val (map, consumed) = parseBlock(lines, 0, indentOf(firstLine))
        require(consumed == lines.size) { "yaml: unexpected outdent/content at '${lines[consumed]}'" }
        return map
    }

    private fun isCommentLine(line: String): Boolean = line.trimStart().startsWith("#")

    private fun indentOf(line: String): Int = line.indexOfFirst { it != ' ' }

    private fun parseBlock(lines: List<String>, start: Int, indent: Int): Pair<Map<String, Any>, Int> {
        val map = linkedMapOf<String, Any>()
        var next = start
        while (next < lines.size) {
            val line = lines[next]
            val lineIndent = indentOf(line)
            if (lineIndent < indent) break
            require(lineIndent == indent) { "yaml: unexpected indent at '$line'" }
            val content = line.trim()
            val colon = content.indexOf(':')
            require(colon > 0) { "yaml: expected 'key: value' at '$line'" }
            val key = content.substring(0, colon).trim()
            val value = withoutTrailingComment(content.substring(colon + 1)).trim()
            when {
                value.isEmpty() -> {
                    val childIndent = lines.getOrNull(next + 1)?.let(::indentOf) ?: -1
                    require(childIndent > indent) { "yaml: '$key:' has no nested block" }
                    val (child, afterChild) = parseBlock(lines, next + 1, childIndent)
                    map[key] = child
                    next = afterChild
                }
                value == "|" || value == "|-" -> {
                    val afterText = endOfDeeperIndentedLines(lines, next + 1, indent)
                    val textLines = lines.subList(next + 1, afterText)
                    require(textLines.isNotEmpty()) { "yaml: '$key: |' has no text block" }
                    val commonIndent = textLines.minOf(::indentOf)
                    map[key] = textLines.joinToString("\n") { it.substring(commonIndent) }
                    next = afterText
                }
                else -> {
                    map[key] = scalarOrInlineList(value)
                    next++
                }
            }
        }
        return map to next
    }

    private fun endOfDeeperIndentedLines(lines: List<String>, start: Int, indent: Int): Int {
        var end = start
        while (end < lines.size && indentOf(lines[end]) > indent) end++
        return end
    }

    private fun withoutTrailingComment(value: String): String {
        val firstHashAfterSpace = value.indexOf(" #")
        if (firstHashAfterSpace < 0) return value
        var openQuote: Char? = null
        var atTokenStart = true
        for ((i, c) in value.withIndex()) {
            when {
                openQuote != null -> if (c == openQuote) openQuote = null
                (c == '"' || c == '\'') && atTokenStart -> openQuote = c
                c == '#' && i > 0 && value[i - 1] == ' ' -> return value.substring(0, i - 1)
            }
            if (c != ' ') atTokenStart = c == '[' || c == ','
        }
        val quoteNeverClosed = openQuote != null
        return if (quoteNeverClosed) value.substring(0, firstHashAfterSpace) else value
    }

    private fun scalarOrInlineList(raw: String): Any =
        if (raw.startsWith("[") && raw.endsWith("]")) {
            raw.substring(1, raw.length - 1).split(',').map { unquote(it.trim()) }.filter { it.isNotEmpty() }
        } else {
            unquote(raw)
        }

    private fun unquote(s: String): String {
        val quoted = s.length >= 2 && (s.first() == '"' && s.last() == '"' || s.first() == '\'' && s.last() == '\'')
        return if (quoted) s.substring(1, s.length - 1) else s
    }

    fun string(map: Map<String, Any>, vararg path: String): String? = valueAt(map, path) as? String

    fun list(map: Map<String, Any>, vararg path: String): List<String> =
        when (val value = valueAt(map, path)) {
            is List<*> -> value.filterIsInstance<String>()
            is String -> listOf(value)
            else -> emptyList()
        }

    private fun valueAt(map: Map<String, Any>, path: Array<out String>): Any? =
        path.fold(map as Any?) { at, key -> (at as? Map<*, *>)?.get(key) }
}
