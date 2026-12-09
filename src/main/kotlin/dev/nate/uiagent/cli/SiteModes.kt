package dev.nate.uiagent.cli

private const val MODE_COLOURS = 4

private fun modeIndex(modes: List<String>, mode: String): Int? = modes.indexOf(mode).takeIf { it >= 0 }

internal fun modeColourCls(index: Int) = "m${index % MODE_COLOURS}"

internal fun modeAttr(modes: List<String>, mode: String?) = mode?.let { modeIndex(modes, it) }?.let { " data-m=$it" } ?: ""

internal fun SiteKit.modeChip(modes: List<String>, mode: String?, text: String? = null): String {
    if (mode == null) return ""
    val index = modeIndex(modes, mode) ?: return ""
    return "<i class=\"mc ${modeColourCls(index)}\">${esc(text ?: mode)}</i>"
}

internal fun SiteKit.modesOf(row: Site.Row): List<String> = screenOf(row.result)?.modes.orEmpty()

private class ModeDifference(val place: String, val name: String, val href: String, val cellByMode: Map<String?, String>)

private fun SiteKit.modeDifferences(page: Site.Screen, toRoot: String): List<ModeDifference> {
    val found = mutableListOf<ModeDifference>()

    fun cell(rows: List<Site.Row>, text: String): String {
        val checks = rows.sumOf { it.own.size }
        return "<span class=dl>${icon(statusOf(rows))}<span>$text${if (checks > 1) " <span class=dk>${tx.checks} $checks</span>" else ""}</span></span>"
    }

    fun placeOnlyOneModeHas(place: Site.Screen, mode: String, kind: String, path: String, href: String) {
        val rows = Site.rowsOf(place.subtree).filterNot { it.isEntry }
        val contents = (place.children.map { it.label } + place.scenarios.map { it.title }).distinct().joinToString(" · ") { esc(it) }
        found += ModeDifference(listOf(kind, path).filter { it.isNotEmpty() }.joinToString(" · "), place.label, href, mapOf(mode to cell(rows, contents)))
    }

    fun checksOfOneMode(s: Site.Screen, path: String) {
        val linesOfOneMode = s.scenarios.filter { it.mode != null }.map(::listOf)
        val filesOfOneName = Site.byMode(linesOfOneMode, s.modes).groupBy { it[0].base }.values.map { it.flatten() }
        for (files in filesOfOneName) {
            val cellByMode = files.groupBy { it.mode }.mapValues { (_, ofMode) ->
                ofMode.joinToString("") { r -> cell(listOf(r), esc(withoutMentionMarks(r.timeline.description).ifEmpty { r.title })) }
            }
            found += ModeDifference(path, files.first().title, "#" + anchorOf(files.first().result), cellByMode)
        }
    }

    fun walk(s: Site.Screen, path: String) {
        fun nested(child: Site.Screen, kind: String) {
            val onlyMode = child.onlyMode
            if (onlyMode != null) placeOnlyOneModeHas(child, onlyMode, kind, path, "#" + placeId(child))
            else walk(child, listOf(path, child.label).filter { it.isNotEmpty() }.joinToString(" › "))
        }
        val tabRowAt = s.slots.indexOfFirst { it.tabs.isNotEmpty() }
        s.slots.forEachIndexed { i, slot ->
            if (i == tabRowAt) checksOfOneMode(s, path)
            slot.part?.let { nested(it, "") }
            slot.tabs.forEach { nested(it, tx.tab) }
        }
        if (tabRowAt < 0) checksOfOneMode(s, path)
        for (opened in s.opens) opened.onlyMode?.let { placeOnlyOneModeHas(opened, it, tx.opensHere, path, toRoot + screenPageOf(opened.feature)) }
    }

    walk(page, "")
    return found
}

internal fun SiteKit.modeHead(sb: StringBuilder, screen: Site.Screen) {
    val modes = screen.modes
    val scenarioRuns = Site.rowsOf(screen.onPage).filterNot { it.isEntry }
    val scenarios = Site.specs(scenarioRuns)
    val seenByMode = screen.onPage.flatMap { it.seen }.groupingBy { l -> l.mode?.takeIf { it in modes } }.eachCount()
    fun checksOf(mode: String?) = scenarios.filter { it.mode == mode }.sumOf { it.own.size } + (seenByMode[mode] ?: 0)

    sb.append("<div class=modeline><span>${tx.modesLine(modes.size)}</span><span class=seg role=group aria-label=\"${tx.mode}\"><button type=button data-set=all aria-pressed=true>${tx.all}</button>")
    modes.forEachIndexed { i, mode -> sb.append("<button type=button data-set=$i aria-pressed=false>${esc(mode)}</button>") }
    sb.append("</span></div><div class=sums><span class=sum>${tx.commonToModes} <b>${checksOf(null)}</b></span>")
    modes.forEachIndexed { i, mode -> sb.append("<span class=\"sum ${modeColourCls(i)}\">${tx.onlyIn(esc(mode))} <b>${checksOf(mode)}</b></span>") }
    sb.append("</div><span class=legend>${tx.legendUnmarked}")
    sb.append(modes.joinToString("") { modeChip(modes, it) } + tx.legendMarked)
    val aFileRanInEachMode = scenarioRuns.any { it.ranIn != null }
    if (aFileRanInEachMode) sb.append(tx.legendData)
    sb.append("</span>")
}

internal fun SiteKit.modeDifferenceTable(sb: StringBuilder, screen: Site.Screen, toRoot: String) {
    val modes = screen.modes
    val differences = modeDifferences(screen, toRoot)
    if (differences.isEmpty()) {
        sb.append("<section class=blk><h3>${tx.modeDiff}</h3><p class=dnote>${tx.noModeDiff}</p></section>")
        return
    }
    val checksSameInEveryMode = Site.specs(Site.rowsOf(screen.onPage).filter { !it.isEntry && it.mode == null }).sumOf { it.own.size } +
        screen.onPage.sumOf { s -> s.seen.count { it.mode == null || it.mode !in modes } }
    sb.append("<details class=mdf><summary><h3>${tx.modeDiff}</h3><span class=hn>${tx.nPlaces(differences.size)}</span></summary>")
    sb.append("<div class=dw><table class=diff><thead><tr><th>${tx.place}</th>${modes.joinToString("") { "<th>${modeChip(modes, it)}</th>" }}</tr></thead><tbody>")
    for (d in differences) {
        sb.append("<tr><td>${if (d.place.isNotEmpty()) "<span class=pl>${esc(d.place)}</span>" else ""}<a class=dn href=\"${attr(d.href)}\">${esc(d.name)}</a></td>")
        modes.forEachIndexed { i, mode -> sb.append("<td class=\"dc dc$i\">${d.cellByMode[mode] ?: "<span class=no0>—</span>"}</td>") }
        sb.append("</tr>")
    }
    sb.append("</tbody></table></div><p class=dnote>${tx.sameInModes(checksSameInEveryMode)}</p></details>")
}
