package dev.nate.uiagent.cli

import dev.nate.uiagent.humanDuration

// A scenario on its screen's page ([screenBody]): a line that opens to its steps ([scenarioLine]), a group of checks
// when it confirms several, one line for the runs of a file in each mode ([sameLine]).

/** What a scenario of several checks says ahead of them: its prose, its preparation, and why it did not run or failed outside a check. */
private fun SiteKit.scenarioNotes(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>) {
    val r = row.result
    val t = row.timeline
    if (row.checks.any { it.title != null } && t.description.isNotEmpty()) sb.append("<p class=spd>${mentions(t.description, u, pages)}</p>")
    t.sections.firstOrNull { it.preparation }?.let { prep ->
        sb.append("<p class=prep>${tx.preparation} · ${t.steps.filter { it.n in prep.from..prep.to }.joinToString(" / ") { stepText(it.text) }}</p>")
    }
    if (row.kind == Site.Kind.SETUP) sb.append("<p class=dim>${esc(r.reason ?: tx.didNotRun)}</p>")
    orphanFailure(row)?.let { sb.append("<p class=reason>${esc(it)}</p>") }
}

/**
 * A scenario's checks, a line each: the check's title, its sentence, how it started when that was not as the
 * scenario does (its place, its account), and its steps on demand — a failed one open. Each carries its number:
 * sections are the steps of one flow and run in that order, each building on the one before, so the order is
 * part of what the group says.
 */
private fun SiteKit.checkLines(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>) {
    sb.append("<div class=fl>")
    var no = 0
    for ((away, cs) in runs(row)) {
        // what happens on this screen: the sections that went to see another are read there — here, only where
        if (away) {
            sb.append("<div class=\"awy\">${awayChip(cs)}<span class=awl>")
            for (c in cs) sb.append("<span class=\"${cls(c.status)}\">${icon(c.status)}<span>${placeOf(row, c, u) ?: esc(c.name ?: "")}</span></span>")
            sb.append("</span></div>")
            continue
        }
        val c = cs[0]
        val i = no++
        val at = (c.deeplink?.let { " <code class=\"e dl\">${esc(it)}</code>" } ?: c.entry?.let { " <span class=to>${tx.opensByEntryOf(esc(leaf(it)))}</span>" } ?: "") +
            (c.appState?.let { " <span class=to>${tx.asAccount(esc(it))}</span>" } ?: "")
        val why = whyNot(row, c)?.takeIf { c.status == "FAILED" && c.steps.none { st -> st.status == "FAILED" } }?.let { "<br><span class=reason>${esc(it)}</span>" } ?: ""
        sb.append("<details class=\"ft ${cls(c.status)}\"${if (c.status == "FAILED") " open" else ""}><summary>${icon(c.status)}<b class=fn><span class=no>${i + 1}</span>${esc(c.name ?: row.title)}</b>")
        sb.append("<span class=fs>${mentions(c.description, u, pages)}$at$why</span><span class=ckn>${if (c.steps.isEmpty()) "" else tx.nSteps(c.steps.size)}</span></summary><div class=fb>")
        if (c.steps.isNotEmpty()) stepList(sb, c.steps)
        sb.append("${eventLine(row.eventsOf(c), u)}</div></details>")
    }
    sb.append("</div>")
}

/** A scenario's checks in file order, the consecutive ones that are another screen's ([Site.Row.away]) together; each of its own by itself. */
private fun runs(row: Site.Row): List<Pair<Boolean, List<Site.Check>>> {
    val out = mutableListOf<Pair<Boolean, MutableList<Site.Check>>>()
    for (c in row.checks) {
        val away = c in row.away
        if (away && out.lastOrNull()?.first == true) out.last().second += c else out += away to mutableListOf(c)
    }
    return out
}

/** `변경 확인 4`: how many looks at other screens a scenario makes at one point of its flow — and how many of them failed. */
private fun SiteKit.awayChip(cs: List<Site.Check>): String {
    val failed = cs.count { it.status == "FAILED" }
    return "<span class=\"flm${if (failed > 0) " failed" else ""}\">${tx.changes} <b>${cs.size}</b>${if (failed > 0) " · ${tx.failed} $failed" else ""}</span>"
}

/**
 * A scenario that changes what other screens show ([Site.Row.away]) on its own screen's page: one line — what it
 * does here, in order, with its looks at other screens as a count between them: `평가 → 변경 확인 4 → 삭제`.
 * What the looks saw is read on the screens they looked at. Opened, each of its own checks with its sentence and
 * steps, and where the looks went. It is open when it did not pass here or a look failed.
 */
private fun SiteKit.flowLine(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>, chip: Boolean = true) {
    val modes = modesOf(row)
    val status = when (row.here) { Site.Kind.FAILED -> "FAILED"; Site.Kind.PASSED -> "PASSED"; Site.Kind.SETUP -> "NONE" }
    val mark = if (row.recordFailed && row.failedAway == null) chip(Site.Kind.FAILED, tx.recordFailed) else if (row.kind == Site.Kind.SETUP) chip(Site.Kind.SETUP) else ""
    val flow = runs(row).joinToString("<i class=flr aria-hidden=true>→</i>") { (away, cs) ->
        if (away) awayChip(cs) else "<span class=\"fla ${cls(cs[0].status)}\">${esc(cs[0].title ?: row.title)}</span>"
    }
    val open = row.here != Site.Kind.PASSED || row.away.any { it.status == "FAILED" }
    sb.append("<details class=\"ft chg ${row.here.cls}\" id=\"${attr(anchorOf(row.result))}\"${modeAttr(modes, row.mode)}${if (open) " open" else ""}><summary>${icon(status)}<b class=fn>${esc(row.title)}</b>")
    sb.append("<span class=fs>${if (chip) modeChip(modes, row.mode) else ""}<span class=flw>$flow</span>$mark</span><span class=ckn>${tx.checks} ${row.own.size}</span></summary><div class=fb>")
    scenarioNotes(sb, row, u, pages)
    checkLines(sb, row, u, pages)
    sb.append("${scenarioMeta(row, u)}</div></details>")
}

/** The account a scenario ran as, how long it took, and the way to its steps and video. */
private fun SiteKit.scenarioMeta(row: Site.Row, u: String): String =
    "<span class=fm>${esc(listOf(stateOf(row.result), humanDuration(row.timeline.durationMs)).filter { it.isNotEmpty() }.joinToString(" · "))} · <a class=more href=\"${attr(u + pageOf(row.result))}\">${tx.stepsVideo}</a></span>"

/** `확인 3 · 실패 1` of one scenario. */
private fun SiteKit.checkTally(row: Site.Row): String {
    val (p, n) = row.own.let { c -> c.count { it.status == "PASSED" } to c.size }
    val failed = row.own.count { it.status == "FAILED" }
    return "${tx.checks} $n · ${if (failed > 0) "<b class=bad>${tx.failed} $failed</b>" else if (p == n) tx.allPassed else "${tx.passed} $p"}"
}

/**
 * A scenario of several checks (`##` sections) on its screen's page: a block of its own — its name and how its
 * checks stand, its prose, then every check as a line, read without opening anything. A check opens to its steps.
 */
private fun SiteKit.scenarioGroup(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>, chip: Boolean = true) {
    val modes = modesOf(row)
    val status = when (row.here) { Site.Kind.FAILED -> "FAILED"; Site.Kind.PASSED -> "PASSED"; Site.Kind.SETUP -> "NONE" }
    val mark = if (row.recordFailed && row.failedAway == null) " " + chip(Site.Kind.FAILED, tx.recordFailed) else if (row.kind == Site.Kind.SETUP) " " + chip(Site.Kind.SETUP) else ""
    sb.append("<div class=\"grp ${row.here.cls}\" id=\"${attr(anchorOf(row.result))}\"${modeAttr(modes, row.mode)}><div class=gh>${icon(status)}<b class=fn>${esc(row.title)}</b>${if (chip) modeChip(modes, row.mode) else ""}<span class=gt>${checkTally(row)}</span>$mark</div>")
    scenarioNotes(sb, row, u, pages)
    checkLines(sb, row, u, pages)
    sb.append("${scenarioMeta(row, u)}</div>")
}

/**
 * One scenario on its screen's page. One that confirms one thing is a line that opens: its name, its sentence, and
 * opened, its steps. One that confirms several (`##` sections) is a group ([scenarioGroup]). A scenario that did
 * not pass is open.
 */
internal fun SiteKit.scenarioLine(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>, chip: Boolean = true, pair: String = "") {
    val r = row.result
    val checks = row.checks
    if (!single(row)) return if (row.away.isNotEmpty()) flowLine(sb, row, u, pages, chip) else scenarioGroup(sb, row, u, pages, chip)
    val modes = modesOf(row)
    val c = checks[0]
    val status = when (row.kind) { Site.Kind.FAILED -> "FAILED"; Site.Kind.PASSED -> "PASSED"; Site.Kind.SETUP -> "NONE" }
    val mark = if (row.recordFailed) chip(Site.Kind.FAILED, tx.recordFailed) else if (row.kind == Site.Kind.SETUP) chip(Site.Kind.SETUP) else ""
    sb.append("<details class=\"ft ${row.kind.cls}$pair\" id=\"${attr(anchorOf(r))}\"${modeAttr(modes, row.mode)}${if (row.kind != Site.Kind.PASSED) " open" else ""}><summary>${icon(status)}<b class=fn>${esc(row.title)}</b>")
    sb.append("<span class=fs>${if (chip) modeChip(modes, row.mode) else ""}${mentions(c.description, u, pages)}$mark</span><span class=ckn>${if (c.steps.isEmpty()) "" else tx.nSteps(c.steps.size)}</span></summary><div class=fb>")
    scenarioNotes(sb, row, u, pages)
    if (c.steps.isNotEmpty()) stepList(sb, c.steps)
    sb.append(eventLine(row.events, u))
    sb.append("${scenarioMeta(row, u)}</div></details>")
}

/** The scenario confirms one thing: it is a line, not a group of checks. */
internal fun SiteKit.single(row: Site.Row) = row.checks.let { it.size == 1 && it[0].title == null }

/**
 * What the runs [g] of one file were run on, under its sentence: `주인: 구름 · WATCHA` — a name of the mode's
 * values the file names and each mode's value for it, the run that did not pass saying so. It says the data
 * and nothing of modes: the line is one behaviour.
 */
private fun SiteKit.ranLine(g: List<Site.Row>): String {
    val modes = modesOf(g[0])
    return "<span class=ran>" + g[0].data.keys.withIndex().joinToString(", ") { (i, name) ->
        esc(name) + ": " + g.joinToString("<span class=sep> · </span>") { r ->
            val not = if (i > 0) null else when (r.kind) { Site.Kind.FAILED -> "bad" to " ${tx.failed}"; Site.Kind.SETUP -> "off" to " ${tx.notRun}"; Site.Kind.PASSED -> null }
            "<span${not?.let { " class=${it.first}" } ?: ""}${modeAttr(modes, r.ranIn)}>${esc(r.data[name] ?: r.ranIn ?: "")}${not?.second ?: ""}</span>"
        }
    } + "</span>"
}

/** The other runs' anchors on the line the runs [g] of one file share, so a link to any of them lands on it. */
private fun SiteKit.anchors(g: List<Site.Row>) = g.drop(1).joinToString("") { "<a id=\"${attr(anchorOf(it.result))}\"></a>" }

/**
 * A file that runs in each mode on that mode's data ([Site.Row.ranIn]) on its screen's page: one line, as any
 * scenario common to the modes is — the same behaviour — with what it was run on under its sentence
 * ([ranLine]). Opened, each run's steps, which are where the data shows.
 */
internal fun SiteKit.sameLine(sb: StringBuilder, g: List<Site.Row>, u: String, pages: Map<String, String>) {
    val row = g[0]
    if (!single(row)) return sameGroup(sb, g, u, pages)
    val modes = modesOf(row)
    val kind = Site.kindOf(g)
    val c = row.checks[0]
    val mark = if (g.any { it.recordFailed }) chip(Site.Kind.FAILED, tx.recordFailed) else if (kind == Site.Kind.SETUP) chip(Site.Kind.SETUP) else ""
    val steps = g.maxOf { it.checks[0].steps.size }
    sb.append("<details class=\"ft ${kind.cls}\" id=\"${attr(anchorOf(row.result))}\"${if (kind != Site.Kind.PASSED) " open" else ""}><summary>${icon(statusOf(g))}<b class=fn>${esc(row.title)}</b>")
    sb.append("<span class=fs>${anchors(g)}${mentions(c.description, u, pages)}$mark${ranLine(g)}</span><span class=ckn>${if (steps == 0) "" else tx.nSteps(steps)}</span></summary><div class=fb>")
    for (r in g) {
        sb.append("<div class=run${modeAttr(modes, r.ranIn)}><span class=rv>${esc(r.runLabel ?: "")}</span>")
        scenarioNotes(sb, r, u, pages)
        r.checks[0].steps.takeIf { it.isNotEmpty() }?.let { stepList(sb, it) }
        sb.append("${eventLine(r.events, u)}${scenarioMeta(r, u)}</div>")
    }
    sb.append("</div></details>")
}

/** [sameLine] for a file of several checks: one group, told by the run that went worst, with the way to every run's steps. */
private fun SiteKit.sameGroup(sb: StringBuilder, g: List<Site.Row>, u: String, pages: Map<String, String>) {
    val modes = modesOf(g[0])
    val row = g.minBy { it.kind }
    val mark = if (g.any { it.recordFailed && it.failedAway == null }) " " + chip(Site.Kind.FAILED, tx.recordFailed) else if (row.kind == Site.Kind.SETUP) " " + chip(Site.Kind.SETUP) else ""
    val status = when (row.here) { Site.Kind.FAILED -> "FAILED"; Site.Kind.PASSED -> "PASSED"; Site.Kind.SETUP -> "NONE" }
    sb.append("<div class=\"grp ${row.here.cls}\" id=\"${attr(anchorOf(g[0].result))}\">${anchors(g)}<div class=gh>${icon(status)}<b class=fn>${esc(row.title)}</b><span class=gt>${checkTally(row)}</span>$mark</div>${ranLine(g)}")
    scenarioNotes(sb, row, u, pages)
    checkLines(sb, row, u, pages)
    sb.append("<span class=fm>" + g.joinToString(" · ") { r -> "<span${modeAttr(modes, r.ranIn)}>${esc(r.runLabel ?: "")} <a class=more href=\"${attr(u + pageOf(r.result))}\">${tx.stepsVideo}</a></span>" } + "</span></div>")
}

/** A check's steps: the ones that check set apart from the ones that get there, the failed one with why. */
private fun SiteKit.stepList(sb: StringBuilder, steps: List<ResultJson.Step>) {
    sb.append("<ol class=st>")
    for (s in steps) {
        sb.append("<li class=\"${cls(s.status)}${if (s.status == "PASSED" && verifies(s.text)) " v" else ""}\">${stepText(s.text)}")
        if (s.status == "FAILED") sb.append("<br><span class=why>${esc(humanReason(s.reason))}</span>")
        if (s.status == "UNVERIFIABLE") sb.append("<br><span class=\"why unsure\">${esc(tx.unverifiable)}</span>")
        sb.append("</li>")
    }
    sb.append("</ol>")
}

/**
 * What the steps a line opens to sent, under them: the events are read where the steps are. On the line itself
 * they made every line taller than its sentence. The page's search opens the line an id it finds is in.
 */
private fun SiteKit.eventLine(events: List<Site.Fired>, u: String) =
    if (events.isEmpty()) "" else "<span class=evs><span class=evk>firebase</span>${eventIds(events, u)}</span>"
