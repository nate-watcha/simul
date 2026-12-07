package dev.nate.uiagent.cli

// What a screen's modes ([Modes]) add to its page: the mark on what is of one mode, the switch between them at the
// page's head, and the folded table of what differs between them.

/** Where a mode stands among its screen's: what its chip and the page's switch go by. */
private fun modeAt(modes: List<String>, mode: String?): Int? = mode?.let { modes.indexOf(it) }?.takeIf { it >= 0 }
/** ` data-m=1` on what is of one mode: the page's switch hides it in the others. */
internal fun SiteKit.modeAttr(modes: List<String>, mode: String?) = modeAt(modes, mode)?.let { " data-m=$it" } ?: ""
internal fun SiteKit.modeChip(modes: List<String>, mode: String?, text: String? = null) =
    modeAt(modes, mode)?.let { "<i class=\"mc m${it % 4}\">${esc(text ?: mode!!)}</i>" } ?: ""
internal fun SiteKit.modesOf(row: Site.Row): List<String> = tree[Mentions.norm(row.result.feature)]?.modes.orEmpty()

/** One line of a screen's table of what differs between its modes: its place, what it is called, where on the page it is, and by mode what that mode has there. */
private class Diff(val place: String, val name: String, val href: String, val cells: Map<String, String>)

/**
 * What differs between the modes of [page], top to bottom as the page is drawn: a check written per mode (the
 * files of one name, `헤더@본인` and `헤더@타인`, are one line — each mode's cell its sentence), a check only one
 * mode has, and a place only one mode has (a tab, a part, a screen that opens) as one line for all that is in
 * it. What no line names is common to the modes. Nothing here is written by hand: it is read off the modes the
 * scenarios are of.
 */
private fun SiteKit.diffs(page: Site.Screen, u: String): List<Diff> {
    val out = mutableListOf<Diff>()
    fun cell(rows: List<Site.Row>, text: String): String {
        val n = rows.sumOf { it.own.size }
        return "<span class=dl>${icon(statusOf(rows))}<span>$text${if (n > 1) " <span class=dk>${tx.checks} $n</span>" else ""}</span></span>"
    }
    fun whole(s: Site.Screen, kind: String, path: String, href: String) {
        val rows = Site.rowsOf(s.subtree).filterNot { it.isEntry }
        val what = (s.children.map { it.label } + s.scenarios.map { it.title }).distinct().joinToString(" · ") { esc(it) }
        out += Diff(listOf(kind, path).filter { it.isNotEmpty() }.joinToString(" · "), s.label, href, mapOf(s.only!! to cell(rows, what)))
    }
    fun own(s: Site.Screen, path: String) {
        // in the order the place lists them below ([Site.byMode]): what each mode does its own way, then what one alone has
        Site.byMode(s.scenarios.filter { it.mode != null }.map(::listOf), s.modes).groupBy { it[0].base }.values.map { it.flatten() }.forEach { g ->
            out += Diff(path, g.first().title, "#" + anchorOf(g.first().result),
                g.filter { it.mode != null }.groupBy { it.mode!! }
                    .mapValues { (_, rs) -> rs.joinToString("") { r -> cell(listOf(r), esc(plain(r.timeline.description).ifEmpty { r.title })) } })
        }
    }
    fun walk(s: Site.Screen, path: String) {
        fun child(c: Site.Screen, kind: String) {
            if (c.only != null) whole(c, kind, path, "#" + sid(c))
            else walk(c, listOf(path, c.label).filter { it.isNotEmpty() }.joinToString(" › "))
        }
        val tabsAt = s.slots.indexOfFirst { it.tabs.isNotEmpty() }
        s.slots.forEachIndexed { i, slot ->
            if (i == tabsAt) own(s, path)
            slot.part?.let { child(it, "") }
            slot.tabs.forEach { child(it, tx.tab) }
        }
        if (tabsAt < 0) own(s, path)
        s.opens.filter { it.only != null }.forEach { whole(it, tx.opensHere, path, u + screenPageOf(it.feature)) }
    }
    walk(page, "")
    return out
}

/** The head of a screen with modes: the switch between them, how many checks are common and how many each mode alone has, and what an unmarked line means. */
internal fun SiteKit.modeHead(sb: StringBuilder, screen: Site.Screen) {
    val modes = screen.modes
    val all = Site.rowsOf(screen.onPage).filterNot { it.isEntry }
    val rows = Site.specs(all)
    val common = rows.filter { it.mode == null }
    // what other screens' scenarios came here to see is this screen's, in the mode it was seen in
    val seen = screen.onPage.flatMap { it.seen }.groupingBy { l -> l.mode?.takeIf { it in modes } }.eachCount()
    sb.append("<div class=modeline><span>${tx.modesLine(modes.size)}</span><span class=seg role=group aria-label=\"${tx.mode}\"><button type=button data-set=all aria-pressed=true>${tx.all}</button>")
    modes.forEachIndexed { i, m -> sb.append("<button type=button data-set=$i aria-pressed=false>${esc(m)}</button>") }
    sb.append("</span></div><div class=sums><span class=sum>${tx.commonToModes} <b>${common.sumOf { it.own.size } + (seen[null] ?: 0)}</b></span>")
    modes.forEachIndexed { i, m -> sb.append("<span class=\"sum m${i % 4}\">${tx.onlyIn(esc(m))} <b>${rows.filter { it.mode == m }.sumOf { it.own.size } + (seen[m] ?: 0)}</b></span>") }
    // a line without a mark is the same rule in every mode: nothing of modes is said on it, here or on the line
    sb.append("</div><span class=legend>${tx.legendUnmarked}")
    sb.append(modes.joinToString("") { modeChip(modes, it) } + tx.legendMarked)
    // the same behaviour on each mode's data is one line too: what it was run on is said under it, quietly
    if (all.any { it.ranIn != null }) sb.append(tx.legendData)
    sb.append("</span>")
}

/**
 * The table of what differs between the modes of [screen] ([diffs]), ahead of everything else on its page — folded:
 * one line that says how many places differ, opened on a click. It is a look-up, not what the page is read for,
 * and opened it is a plain list under a rule so that it does not read as one of the screen's parts (a panel).
 */
internal fun SiteKit.diffTable(sb: StringBuilder, screen: Site.Screen, u: String) {
    val modes = screen.modes
    val lines = diffs(screen, u)
    val common = Site.specs(Site.rowsOf(screen.onPage).filter { !it.isEntry && it.mode == null }).sumOf { it.own.size } +
        screen.onPage.sumOf { s -> s.seen.count { it.mode == null || it.mode !in modes } }
    if (lines.isEmpty()) { sb.append("<section class=blk><h3>${tx.modeDiff}</h3><p class=dnote>${tx.noModeDiff}</p></section>"); return }
    sb.append("<details class=mdf><summary><h3>${tx.modeDiff}</h3><span class=hn>${tx.nPlaces(lines.size)}</span></summary>")
    sb.append("<div class=dw><table class=diff><thead><tr><th>${tx.place}</th>${modes.joinToString("") { "<th>${modeChip(modes, it)}</th>" }}</tr></thead><tbody>")
    for (d in lines) {
        sb.append("<tr><td>${if (d.place.isNotEmpty()) "<span class=pl>${esc(d.place)}</span>" else ""}<a class=dn href=\"${attr(d.href)}\">${esc(d.name)}</a></td>")
        modes.forEachIndexed { i, m -> sb.append("<td class=\"dc dc$i\">${d.cells[m] ?: "<span class=no0>—</span>"}</td>") }
        sb.append("</tr>")
    }
    sb.append("</tbody></table></div><p class=dnote>${tx.sameInModes(common)}</p></details>")
}
