package dev.nate.uiagent.cli

data class ScreenLayout(
    val slots: List<Slot>, val modes: List<String> = emptyList(),
    val data: Map<String, Map<String, String>> = emptyMap(),
) {
    data class Slot(val part: String? = null, val tabs: List<String> = emptyList())

    val parts: List<String> get() = slots.mapNotNull { it.part }
    val tabs: List<String> get() = slots.flatMap { it.tabs }
    val names: List<String> get() = slots.flatMap { listOfNotNull(it.part) + it.tabs }
}

object ScreenMd {
    const val FILE = "_screen.md"

    private const val PARTS_KEY = "parts:"
    private const val MODES_KEY = "modes:"

    fun parse(text: String, where: String): ScreenLayout? {
        val front = frontmatterLines(text)
        val data = modeData(front, where)
        val modes = data?.keys?.toList() ?: modeNames(front, where)
        val partsLine = front.indexOfFirst { it.startsWith(PARTS_KEY) }
        if (partsLine < 0) return if (modes.isEmpty()) null else ScreenLayout(emptyList(), modes, data.orEmpty())

        val slots = partItems(front, partsLine, where).map { slotOf(it, where) }
        val layout = ScreenLayout(slots, modes, data.orEmpty())
        require(layout.names.none { it.isEmpty() || '[' in it || ']' in it }) { "$where: `parts:` has an empty name or a row inside a row" }
        require(slots.count { it.tabs.isNotEmpty() } <= 1) { "$where: `parts:` has two bracketed rows — a screen has one row of tabs" }
        val namedTwice = layout.names.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        require(namedTwice.isEmpty()) { "$where: `parts:` names ${namedTwice.joinToString(", ")} twice" }
        return layout
    }

    private fun frontmatterLines(text: String): List<String> {
        val lines = text.lines()
        return if (lines.firstOrNull()?.trim() == "---") lines.drop(1).takeWhile { it.trim() != "---" } else lines
    }

    private fun partItems(front: List<String>, partsLine: Int, where: String): List<String> {
        val inline = front[partsLine].removePrefix(PARTS_KEY).trim()
        if (inline.isNotEmpty()) {
            require(inline.startsWith("[") && inline.endsWith("]")) { "$where: `parts:` is a list — `parts: [Top bar, Profile header, [Home, Activity]]`" }
            return splitOutsideBrackets(inline.substring(1, inline.length - 1), where)
        }
        return front.drop(partsLine + 1)
            .takeWhile { it.isBlank() || it.startsWith(" ") || it.startsWith("-") }
            .filter { it.isNotBlank() }
            .map { line ->
                require(line.trim().startsWith("-")) { "$where: under `parts:` each line is `- name` or `- [tab, tab]` (got `${line.trim()}`)" }
                line.trim().removePrefix("-").trim()
            }
    }

    private fun slotOf(item: String, where: String): ScreenLayout.Slot {
        if (!item.startsWith("[")) return ScreenLayout.Slot(part = name(item))
        require(item.endsWith("]")) { "$where: `parts:` has an unclosed `[`" }
        return ScreenLayout.Slot(tabs = splitOutsideBrackets(item.substring(1, item.length - 1), where).map(::name))
    }

    private fun modeNames(front: List<String>, where: String): List<String> {
        val line = front.firstOrNull { it.startsWith(MODES_KEY) } ?: return emptyList()
        val inline = line.removePrefix(MODES_KEY).trim()
        require(inline.startsWith("[") && inline.endsWith("]")) { "$where: `modes:` is a list on its line — `modes: [owner, visitor]`" }
        val names = inline.substring(1, inline.length - 1).split(',').map(::name)
        require(names.size >= 2 && names.all(::isPlainModeName)) {
            "$where: `modes:` names two or more modes, plain names — `modes: [owner, visitor]`"
        }
        require(names.distinct().size == names.size) { "$where: `modes:` names a mode twice" }
        return names
    }

    private fun isPlainModeName(name: String): Boolean = name.isNotEmpty() && Modes.SEP !in name && '/' !in name && '[' !in name

    private fun modeData(front: List<String>, where: String): Map<String, Map<String, String>>? {
        val modesLine = front.indexOfFirst { it.startsWith(MODES_KEY) }
        if (modesLine < 0) return null
        val namesModesInline = front[modesLine].removePrefix(MODES_KEY).trim().isNotEmpty()
        if (namesModesInline) return null

        val shape = "$where: under `modes:` each mode is a line and its values the lines indented under it — `  visitor:` then `    owner: Robin`"
        val block = front.drop(modesLine + 1).takeWhile { it.isBlank() || it.startsWith(" ") }
        val parsed = try { MiniYaml.parse((listOf(MODES_KEY) + block).joinToString("\n"))["modes"] } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("$shape (${e.message})")
        }
        val byMode = (parsed as? Map<*, *>)?.entries?.associate { (mode, values) ->
            val valuesOfMode = (values as? Map<*, *>)?.entries?.associate { (valueName, value) ->
                require(value is String && value.isNotBlank()) { shape }
                require(value.none { it in QUOTE_CHARS + "$" }) { "$where: `modes:` $mode.$valueName — a value cannot contain quotes or \$" }
                Mentions.norm(valueName as String) to value.trim()
            }
            Mentions.norm(mode as String) to (valuesOfMode ?: throw IllegalArgumentException(shape))
        } ?: throw IllegalArgumentException(shape)
        require(byMode.size >= 2 && byMode.keys.all(::isPlainModeName)) {
            "$where: `modes:` names two or more modes, plain names"
        }
        val valueNames = byMode.values.first().keys
        require(valueNames.none { n -> n.isEmpty() || n.any { it.isWhitespace() || it in "$@\"'" } }) { "$where: `modes:` — a value's name is one word (it is written `\$name` in a scenario)" }
        byMode.forEach { (mode, valuesOfMode) ->
            require(valuesOfMode.keys == valueNames) { "$where: `modes:` — every mode has the same values (${valueNames.joinToString(", ")}); $mode has ${valuesOfMode.keys.joinToString(", ")}" }
        }
        return byMode
    }

    private fun name(raw: String) = Mentions.norm(raw.trim().removeSurrounding("\"").removeSurrounding("'"))

    private fun splitOutsideBrackets(inner: String, where: String): List<String> {
        val items = mutableListOf<String>()
        var depth = 0
        val item = StringBuilder()
        for (c in inner) {
            when {
                c == '[' -> { depth++; item.append(c) }
                c == ']' -> { depth--; require(depth >= 0) { "$where: `parts:` has a `]` too many" }; item.append(c) }
                c == ',' && depth == 0 -> { items += item.toString().trim(); item.clear() }
                else -> item.append(c)
            }
        }
        require(depth == 0) { "$where: `parts:` has an unclosed `[`" }
        if (item.isNotBlank()) items += item.toString().trim()
        return items
    }
}

object Modes {
    const val SEP = '@'

    fun of(stem: String): String? = stem.substringAfterLast(SEP, "").ifEmpty { null }

    fun base(stem: String): String = if (SEP in stem) stem.substringBeforeLast(SEP) else stem

    fun key(screen: String, mode: String?): String = if (mode == null) screen else "$screen$SEP$mode"
    fun screenOf(key: String): String = base(key)
    fun modeOf(key: String): String? = of(key)
}

object ModeData {
    private fun isAsciiWordChar(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '_'

    fun parts(text: String, names: Collection<String>): List<Pair<String, String?>> = buildList {
        if (names.isEmpty() || '$' !in text) { if (text.isNotEmpty()) add(text to null); return@buildList }
        val t = Mentions.norm(text)
        val longestFirst = names.sortedByDescending { it.length }
        var plainStart = 0
        var dollar = t.indexOf('$')
        while (dollar >= 0) {
            val name = longestFirst.firstOrNull { isNameAt(t, dollar + 1, it) }
            if (name == null) { dollar = t.indexOf('$', dollar + 1); continue }
            if (dollar > plainStart) add(t.substring(plainStart, dollar) to null)
            add(name to name)
            plainStart = dollar + 1 + name.length
            dollar = t.indexOf('$', plainStart)
        }
        if (plainStart < t.length) add(t.substring(plainStart) to null)
    }

    private fun isNameAt(text: String, at: Int, name: String): Boolean {
        if (!text.startsWith(name, at)) return false
        val isPrefixOfLongerAsciiWord = isAsciiWordChar(name.last()) && text.getOrNull(at + name.length)?.let(::isAsciiWordChar) == true
        return !isPrefixOfLongerAsciiWord
    }

    fun used(text: String, names: Collection<String>): List<String> = parts(text, names).mapNotNull { it.second }.distinct()

    fun fill(text: String, data: Map<String, String>): String =
        if (data.isEmpty() || '$' !in text) text else parts(text, data.keys).joinToString("") { (plain, name) -> name?.let(data::getValue) ?: plain }

    fun plain(text: String, names: Collection<String>): String =
        if (names.isEmpty() || '$' !in text) text else parts(text, names).joinToString("") { it.first }
}
