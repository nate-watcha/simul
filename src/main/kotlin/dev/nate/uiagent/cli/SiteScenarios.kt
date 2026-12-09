package dev.nate.uiagent.cli

import dev.nate.uiagent.humanDuration

internal fun confirmsOneThing(row: Site.Row) = row.checks.let { it.size == 1 && it[0].title == null }

internal fun SiteKit.scenarioLine(sb: StringBuilder, row: Site.Row, toRoot: String, showModeChip: Boolean, pairCls: String) {
    if (!confirmsOneThing(row)) {
        if (row.away.isNotEmpty()) scenarioWithLooksElsewhere(sb, row, toRoot, showModeChip) else scenarioGroup(sb, row, toRoot, showModeChip)
        return
    }
    val r = row.result
    val modes = modesOf(row)
    val check = row.checks[0]
    val isOpen = row.kind != Site.Kind.PASSED
    sb.append("<details class=\"ft ${row.kind.cls}$pairCls\" id=\"${attr(anchorOf(r))}\"${modeAttr(modes, row.mode)}${if (isOpen) " open" else ""}><summary>${icon(row.kind.status)}<b class=fn>${esc(row.title)}</b>")
    sb.append("<span class=fs>${if (showModeChip) modeChip(modes, row.mode) else ""}${mentions(check.description, toRoot)}${notPassedChip(row.recordFailed, row.kind)}</span><span class=ckn>${stepCount(check.steps.size)}</span></summary><div class=fb>")
    scenarioNotes(sb, row, toRoot)
    if (check.steps.isNotEmpty()) stepList(sb, check.steps)
    sb.append(eventsUnderSteps(row.events, toRoot))
    sb.append("${accountDurationAndStepsLink(row, toRoot)}</div></details>")
}

private fun SiteKit.scenarioGroup(sb: StringBuilder, row: Site.Row, toRoot: String, showModeChip: Boolean) {
    val modes = modesOf(row)
    val notPassed = notPassedChip(row.recordFailed && row.failedAway == null, row.kind).prefixedWithSpace()
    sb.append("<div class=\"grp ${row.here.cls}\" id=\"${attr(anchorOf(row.result))}\"${modeAttr(modes, row.mode)}><div class=gh>${icon(row.here.status)}<b class=fn>${esc(row.title)}</b>${if (showModeChip) modeChip(modes, row.mode) else ""}<span class=gt>${checkTally(row)}</span>$notPassed</div>")
    scenarioNotes(sb, row, toRoot)
    checkLines(sb, row, toRoot)
    sb.append("${accountDurationAndStepsLink(row, toRoot)}</div>")
}

private fun SiteKit.scenarioWithLooksElsewhere(sb: StringBuilder, row: Site.Row, toRoot: String, showModeChip: Boolean) {
    val modes = modesOf(row)
    val notPassed = notPassedChip(row.recordFailed && row.failedAway == null, row.kind)
    val flow = checkRuns(row).joinToString("<i class=flr aria-hidden=true>→</i>") { run ->
        if (run.onOtherScreens) changeChecksChip(run.checks) else "<span class=\"fla ${cls(run.checks[0].status)}\">${esc(run.checks[0].title ?: row.title)}</span>"
    }
    val isOpen = row.here != Site.Kind.PASSED || row.away.any { it.status == "FAILED" }
    sb.append("<details class=\"ft chg ${row.here.cls}\" id=\"${attr(anchorOf(row.result))}\"${modeAttr(modes, row.mode)}${if (isOpen) " open" else ""}><summary>${icon(row.here.status)}<b class=fn>${esc(row.title)}</b>")
    sb.append("<span class=fs>${if (showModeChip) modeChip(modes, row.mode) else ""}<span class=flw>$flow</span>$notPassed</span><span class=ckn>${tx.checks} ${row.own.size}</span></summary><div class=fb>")
    scenarioNotes(sb, row, toRoot)
    checkLines(sb, row, toRoot)
    sb.append("${accountDurationAndStepsLink(row, toRoot)}</div></details>")
}

internal fun SiteKit.lineOfFileRunInEachMode(sb: StringBuilder, runs: List<Site.Row>, toRoot: String) {
    val first = runs[0]
    if (!confirmsOneThing(first)) {
        groupOfFileRunInEachMode(sb, runs, toRoot)
        return
    }
    val modes = modesOf(first)
    val kind = Site.worstOf(runs)
    val mostSteps = runs.maxOf { it.checks[0].steps.size }
    sb.append("<details class=\"ft ${kind.cls}\" id=\"${attr(anchorOf(first.result))}\"${if (kind != Site.Kind.PASSED) " open" else ""}><summary>${icon(kind.status)}<b class=fn>${esc(first.title)}</b>")
    sb.append("<span class=fs>${anchorsOfOtherRuns(runs)}${mentions(first.checks[0].description, toRoot)}${notPassedChip(runs.any { it.recordFailed }, kind)}${dataEachRunUsed(runs)}</span><span class=ckn>${stepCount(mostSteps)}</span></summary><div class=fb>")
    for (run in runs) {
        sb.append("<div class=run${modeAttr(modes, run.ranIn)}><span class=rv>${esc(run.runLabel ?: "")}</span>")
        scenarioNotes(sb, run, toRoot)
        run.checks[0].steps.takeIf { it.isNotEmpty() }?.let { stepList(sb, it) }
        sb.append("${eventsUnderSteps(run.events, toRoot)}${accountDurationAndStepsLink(run, toRoot)}</div>")
    }
    sb.append("</div></details>")
}

private fun SiteKit.groupOfFileRunInEachMode(sb: StringBuilder, runs: List<Site.Row>, toRoot: String) {
    val modes = modesOf(runs[0])
    val worst = runs.minBy { it.kind }
    val notPassed = notPassedChip(runs.any { it.recordFailed && it.failedAway == null }, worst.kind).prefixedWithSpace()
    sb.append("<div class=\"grp ${worst.here.cls}\" id=\"${attr(anchorOf(runs[0].result))}\">${anchorsOfOtherRuns(runs)}<div class=gh>${icon(worst.here.status)}<b class=fn>${esc(worst.title)}</b><span class=gt>${checkTally(worst)}</span>$notPassed</div>${dataEachRunUsed(runs)}")
    scenarioNotes(sb, worst, toRoot)
    checkLines(sb, worst, toRoot)
    val stepsLinkOfEachRun = runs.joinToString(" · ") { run ->
        "<span${modeAttr(modes, run.ranIn)}>${esc(run.runLabel ?: "")} <a class=more href=\"${attr(toRoot + pageOf(run.result))}\">${tx.stepsVideo}</a></span>"
    }
    sb.append("<span class=fm>$stepsLinkOfEachRun</span></div>")
}

private fun SiteKit.notPassedChip(recordFailed: Boolean, kind: Site.Kind) =
    if (recordFailed) chip(Site.Kind.FAILED, tx.recordFailed) else if (kind == Site.Kind.NOT_RUN) chip(Site.Kind.NOT_RUN) else ""

private fun String.prefixedWithSpace() = if (isEmpty()) "" else " $this"

private fun SiteKit.stepCount(steps: Int) = if (steps == 0) "" else tx.nSteps(steps)

private fun SiteKit.scenarioNotes(sb: StringBuilder, row: Site.Row, toRoot: String) {
    val t = row.timeline
    val hasSections = row.checks.any { it.title != null }
    if (hasSections && t.description.isNotEmpty()) sb.append("<p class=spd>${mentions(t.description, toRoot)}</p>")
    t.sections.firstOrNull { it.preparation }?.let { preparation ->
        sb.append("<p class=prep>${tx.preparation} · ${t.stepsOf(preparation).joinToString(" / ") { stepText(it.text) }}</p>")
    }
    if (row.kind == Site.Kind.NOT_RUN) sb.append("<p class=dim>${esc(row.result.reason ?: tx.didNotRun)}</p>")
    failureOutsideChecks(row)?.let { sb.append("<p class=reason>${esc(it)}</p>") }
}

private class CheckRun(val onOtherScreens: Boolean, val checks: MutableList<Site.Check>)

private fun checkRuns(row: Site.Row): List<CheckRun> {
    val runs = mutableListOf<CheckRun>()
    for (check in row.checks) {
        val onOtherScreen = check in row.away
        val previous = runs.lastOrNull()
        if (onOtherScreen && previous?.onOtherScreens == true) previous.checks += check else runs += CheckRun(onOtherScreen, mutableListOf(check))
    }
    return runs
}

private fun SiteKit.checkLines(sb: StringBuilder, row: Site.Row, toRoot: String) {
    sb.append("<div class=fl>")
    var number = 0
    for (run in checkRuns(row)) {
        if (run.onOtherScreens) {
            sb.append("<div class=\"awy\">${changeChecksChip(run.checks)}<span class=awl>")
            for (c in run.checks) sb.append("<span class=\"${cls(c.status)}\">${icon(c.status)}<span>${placeLink(row, c, toRoot) ?: esc(c.name ?: "")}</span></span>")
            sb.append("</span></div>")
            continue
        }
        val c = run.checks[0]
        number++
        val failed = c.status == "FAILED"
        val startedAt = c.deeplink?.let { " <code class=\"e dl\">${esc(it)}</code>" } ?: c.entry?.let { " <span class=to>${tx.opensByEntryOf(esc(leaf(it)))}</span>" } ?: ""
        val failedOutsideItsSteps = failed && c.steps.none { it.status == "FAILED" }
        val why = whyNotPassed(row, c)?.takeIf { failedOutsideItsSteps }?.let { "<br><span class=reason>${esc(it)}</span>" } ?: ""
        sb.append("<details class=\"ft ${cls(c.status)}\"${if (failed) " open" else ""}><summary>${icon(c.status)}<b class=fn><span class=no>$number</span>${esc(c.name ?: row.title)}</b>")
        sb.append("<span class=fs>${mentions(c.description, toRoot)}$startedAt${asAccountNote(c.appState)}$why</span><span class=ckn>${stepCount(c.steps.size)}</span></summary><div class=fb>")
        if (c.steps.isNotEmpty()) stepList(sb, c.steps)
        sb.append("${eventsUnderSteps(row.eventsOf(c), toRoot)}</div></details>")
    }
    sb.append("</div>")
}

private fun SiteKit.changeChecksChip(checks: List<Site.Check>): String {
    val failed = checks.count { it.status == "FAILED" }
    return "<span class=\"flm${if (failed > 0) " failed" else ""}\">${tx.changes} <b>${checks.size}</b>${if (failed > 0) " · ${tx.failed} $failed" else ""}</span>"
}

private fun SiteKit.accountDurationAndStepsLink(row: Site.Row, toRoot: String): String {
    val accountAndDuration = listOf(stateOf(row.result), humanDuration(row.timeline.durationMs)).filter { it.isNotEmpty() }.joinToString(" · ")
    return "<span class=fm>${esc(accountAndDuration)} · <a class=more href=\"${attr(toRoot + pageOf(row.result))}\">${tx.stepsVideo}</a></span>"
}

private fun SiteKit.checkTally(row: Site.Row): String {
    val checks = row.own
    return "${tx.checks} ${checks.size} · ${howChecksWent(checks.count { it.status == "FAILED" }, checks.count { it.status == "PASSED" }, checks.size)}"
}

private fun SiteKit.dataEachRunUsed(runs: List<Site.Row>): String {
    val modes = modesOf(runs[0])
    val valueNames = runs[0].data.keys
    return "<span class=ran>" + valueNames.withIndex().joinToString(", ") { (i, name) ->
        val saysHowTheRunWent = i == 0
        esc(name) + ": " + runs.joinToString("<span class=sep> · </span>") { run ->
            val (clsAttr, howItWent) = when {
                !saysHowTheRunWent || run.kind == Site.Kind.PASSED -> "" to ""
                run.kind == Site.Kind.FAILED -> " class=bad" to " ${tx.failed}"
                else -> " class=off" to " ${tx.notRun}"
            }
            "<span$clsAttr${modeAttr(modes, run.ranIn)}>${esc(run.data[name] ?: run.ranIn ?: "")}$howItWent</span>"
        }
    } + "</span>"
}

private fun SiteKit.anchorsOfOtherRuns(runs: List<Site.Row>) = runs.drop(1).joinToString("") { "<a id=\"${attr(anchorOf(it.result))}\"></a>" }

private fun SiteKit.stepList(sb: StringBuilder, steps: List<ResultJson.Step>) {
    sb.append("<ol class=st>")
    for (s in steps) {
        val passedCheckStep = s.status == "PASSED" && verifies(s.text)
        sb.append("<li class=\"${cls(s.status)}${if (passedCheckStep) " v" else ""}\">${stepText(s.text)}")
        if (s.status == "FAILED") sb.append("<br><span class=why>${esc(humanReason(s.reason))}</span>")
        if (s.status == "UNVERIFIABLE") sb.append("<br><span class=\"why unsure\">${esc(tx.unverifiable)}</span>")
        sb.append("</li>")
    }
    sb.append("</ol>")
}

private fun SiteKit.eventsUnderSteps(events: List<Site.Fired>, toRoot: String) =
    if (events.isEmpty()) "" else "<span class=evs><span class=evk>firebase</span>${eventIds(events, toRoot)}</span>"
