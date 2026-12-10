package dev.nate.uiagent.cli

import dev.nate.uiagent.agent.LlmStats
import dev.nate.uiagent.cli.SiteFiles.RecordFrames
import dev.nate.uiagent.humanDuration

private const val SCREENS_FEW_ENOUGH_TO_READ_OPEN = 3
private const val NOTHING = "<span class=dim>–</span>"

private class HomeRows(val all: List<Site.Row>) {
    val failed = all.filter { it.kind == Site.Kind.FAILED }
    val notRun = all.filter { it.kind == Site.Kind.NOT_RUN }
    val passed = all.filter { it.kind == Site.Kind.PASSED }
    val notRunForReasonsOfTheirOwn = notRun.filterNot { it.waitsForEntry }
    val screenDidNotComeBack = all.filter { it.result.restore?.failed == true }
    val withUnverifiableSteps: List<Pair<Site.Row, List<ResultJson.Step>>> =
        all.mapNotNull { row -> row.result.steps.filter { it.status == "UNVERIFIABLE" }.takeIf { it.isNotEmpty() }?.let { row to it } }
    val recordFailedCount = all.count { it.recordFailed }
    val scenarioCount = all.count { !it.isEntry }
    val needAttention = failed.size + notRunForReasonsOfTheirOwn.size + screenDidNotComeBack.size
}

internal fun SiteKit.renderHome(run: Site.Run, rows: List<Site.Row>, opts: SitePages.Options, frames: Map<String, RecordFrames> = emptyMap()): String {
    val app = opts.appName ?: run.app ?: "app"
    val home = HomeRows(rows)
    val pages = Site.pages(screens)
    val sb = StringBuilder()
    head(sb, "$app ${run.date}")
    sb.append("<div class=topbar><div class=inner><span class=brand>simul</span><nav class=apps><a class=on href=\"index.html\">${esc(app)}</a></nav></div></div><main>")
    verdictHeader(sb, run, app, home, pages)
    run.record?.let { recordingLine(sb, it) }
    attentionSection(sb, run, home, frames)
    if (home.withUnverifiableSteps.isNotEmpty()) scenariosToRewriteSection(sb, home.withUnverifiableSteps)
    allScreensSection(sb, home, pages)
    sb.append("<script>").append(SiteAssets.HOME_JS).append("</script>")
    foot(sb)
    return sb.toString()
}

private fun SiteKit.verdictHeader(sb: StringBuilder, run: Site.Run, app: String, home: HomeRows, pages: List<Site.Screen>) {
    val failed = home.failed.size
    val notRun = home.notRun.size
    val notRestored = home.screenDidNotComeBack.size
    val (tone, verdict) = when {
        failed > 0 -> Site.Kind.FAILED to "${tx.failed} $failed"
        notRestored > 0 -> Site.Kind.FAILED to "${tx.restoreFailed} $notRestored"
        notRun > 0 -> Site.Kind.NOT_RUN to "${tx.notRun} $notRun"
        else -> Site.Kind.PASSED to tx.allPassed
    }
    fun bigChip(cls: String, text: String) = "<span class=\"chip big $cls\">$text</span>"
    val build = run.results.firstNotNullOfOrNull { it.appVersion } ?: run.summary?.appVersionName
    val startedAt = run.summary?.startedAt ?: run.results.firstOrNull()?.startedAt
    val (checksPassed, checks) = passedOn(screens)
    val wallMs = run.summary?.durationMs ?: home.all.sumOf { it.result.durationMs }

    sb.append("<header class=\"gate ${tone.cls}\"><div class=kicker>${esc(app)}${build?.let { " ${esc(it)}" } ?: ""} · ${esc(run.date)} ${esc(hourMinute(startedAt))}</div>")
    sb.append("<div class=grow><h1>${capitalized(verdict)}</h1><div class=chips>")
    val notRunIsNotTheHeadline = failed > 0 || notRestored > 0
    if (notRun > 0 && notRunIsNotTheHeadline) sb.append(bigChip("setup", "${tx.notRun} $notRun"))
    sb.append(bigChip("passed", "${tx.passed} ${home.passed.size}"))
    if (home.recordFailedCount > 0) sb.append(bigChip("failed", "${tx.recordFailed} ${home.recordFailedCount}"))
    if (notRestored > 0 && failed > 0) sb.append(bigChip("failed", "${tx.restoreFailed} $notRestored"))
    if (home.withUnverifiableSteps.isNotEmpty()) sb.append(bigChip("unsure", "${tx.unverifiable} ${home.withUnverifiableSteps.sumOf { it.second.size }}"))
    sb.append("</div></div>")
    sb.append("<div class=gsum>${tx.summaryLine(checks, checksPassed, home.scenarioCount, pages.size, esc(humanDuration(wallMs)))}</div>")
    sb.append("<div class=gcells>${pages.joinToString("") { checkCells(it.onPage) }}</div></header>")
}

private fun SiteKit.recordingLine(sb: StringBuilder, record: RunSummary) {
    val model = LlmStats.sum(record.scenarios.map { it.llm })
    sb.append("<p class=dim>${tx.llmRecording} ${esc(hourMinute(record.startedAt))} · ${esc(humanDuration(record.durationMs))} · ${record.scenarios.count { it.status == "PASSED" }}/${record.scenarios.size} ${tx.recorded}" +
        (model?.let { " · ${tx.model} ${it.calls} calls ${esc(humanDuration(it.durationMs))}" } ?: "") + "${tx.replayBelow}</p>")
}

private fun SiteKit.attentionSection(sb: StringBuilder, run: Site.Run, home: HomeRows, frames: Map<String, RecordFrames>) {
    sb.append("<section><div class=sh><h2>${tx.needsAttention}</h2><span class=dim>${tx.nItems(home.needAttention)}${if (home.failed.isNotEmpty()) " · ${tx.stoppedStepAndWhy}" else ""}</span></div>")
    if (home.needAttention == 0) sb.append("<p class=dim>${tx.allPassedLine(home.passed.size, run.record != null)}</p>")
    else {
        sb.append("<div class=todo>")
        for (row in home.failed) {
            val scenariosWaitingForThisEntry = if (row.isEntry) home.all.count { Site.waitsFor(it, row.result.feature) } else 0
            failureRow(sb, row, frames[row.id] ?: RecordFrames.NONE, scenariosWaitingForThisEntry)
        }
        for (row in home.screenDidNotComeBack) notRestoredRow(sb, row)
        for (row in home.notRunForReasonsOfTheirOwn) notRunRow(sb, row)
        sb.append("</div>")
    }
    sb.append("</section>")
}

private fun SiteKit.scenariosToRewriteSection(sb: StringBuilder, withUnverifiableSteps: List<Pair<Site.Row, List<ResultJson.Step>>>) {
    sb.append("<section><div class=sh><h2>${tx.toRewrite}</h2><span class=dim>${tx.nItems(withUnverifiableSteps.size)} · ${tx.toRewriteNote}</span></div><div class=fix>")
    for ((row, steps) in withUnverifiableSteps) {
        val r = row.result
        sb.append("<div class=fx>${icon("UNVERIFIABLE")}<div><a href=\"${attr(pageOf(r))}\"><b>${esc(pathName(r.feature))} › ${titleWithRun(row)}</b></a>")
        for (s in steps) sb.append("<div class=mono>${numberInSection(r, s)}. ${stepText(s.text)}</div><div class=fxw>${esc(whyUnverifiable(r, s))}</div>")
        sb.append("</div></div>")
    }
    sb.append("</div></section>")
}

private fun SiteKit.allScreensSection(sb: StringBuilder, home: HomeRows, pages: List<Site.Screen>) {
    sb.append("<section><div class=sh><h2>${tx.allScreens}</h2><span class=dim>${tx.screens} ${pages.size} · ${tx.scenarios} ${home.scenarioCount} · ${tx.clickScreenHint}</span>")
    sb.append("<span class=tools><input type=search id=q placeholder=\"${tx.find}\" aria-label=\"${tx.find}\">")
    if (home.failed.isNotEmpty()) sb.append("<button type=button id=onlyfail class=tog aria-pressed=false>${tx.failedOnly}</button>")
    sb.append("</span></div><div class=tw><table class=scr><thead><tr><th>${tx.screen}</th><th>${capitalized(tx.entry)}</th><th class=r>${capitalized(tx.scenarios)}</th><th class=r>${capitalized(tx.checks)}</th><th>${tx.status}</th><th class=r title=\"${tx.fromOtherScreensHint}\">${tx.fromOtherScreens}</th><th class=r title=\"${tx.toOtherScreensHint}\">${tx.toOtherScreens}</th><th class=r>${tx.time}</th></tr></thead>")
    for (page in pages) screenWithItsScenarios(sb, page, open = pages.size <= SCREENS_FEW_ENOUGH_TO_READ_OPEN)
    sb.append("</table></div></section>")
}

private fun SiteKit.screenWithItsScenarios(sb: StringBuilder, page: Site.Screen, open: Boolean) {
    val onPage = page.onPage
    val rows = Site.rowsOf(onPage)
    val kind = Site.worstOn(onPage)
    val (passed, checks) = passedOn(onPage)
    val foundByName = (page.name + " " + onPage.joinToString(" ") { it.label }).lowercase()
    val keysOnPage = onPage.map { it.key }.toSet()
    val fromOtherPages = links.filter { it.to in keysOnPage && it.from.page !== page }
    val fromOtherPagesFailed = fromOtherPages.count { it.status == "FAILED" }
    val toOtherPages = links.count { it.from.page === page && it.to !in keysOnPage }

    sb.append("<tbody class=\"g ${kind.cls}${if (open) " open" else ""}\" data-q=\"${attr(foundByName)}\"><tr class=srow><td>${if (page.parent != null) "<span class=sub2>↳</span>" else ""}<a href=\"${attr(screenPageOf(page.feature))}\">${esc(pathName(page.feature))}</a></td>")
    sb.append("<td>${wayInCell(page) ?: NOTHING}</td>")
    sb.append("<td class=r>${rows.count { !it.isEntry }}</td><td class=r>${if (passed < checks) "<b class=\"${if (kind == Site.Kind.FAILED) "bad" else "dim"}\">$passed/$checks</b>" else "$checks"}</td>")
    sb.append("<td>${checkCells(onPage)}</td><td class=r>${if (fromOtherPages.isEmpty()) NOTHING else "${fromOtherPages.size}" + if (fromOtherPagesFailed > 0) " <b class=bad>· ${tx.failed} $fromOtherPagesFailed</b>" else ""}</td>")
    sb.append("<td class=r>${if (toOtherPages == 0) NOTHING else "$toOtherPages"}</td><td class=\"r dim\">${esc(humanDuration(rows.sumOf { it.timeline.durationMs }))}</td></tr>")
    for (place in onPage) {
        val placePath = if (place === page) "" else pathName(place.feature.removePrefix(page.feature).trimStart('/')) + " › "
        for (row in place.rows.sortedBy { it.here.ordinal }) scenarioRow(sb, row, placePath)
        for (link in place.seen) checkSeenHereRow(sb, link, placePath)
    }
    sb.append("</tbody>")
}

private fun SiteKit.wayInCell(screen: Site.Screen): String? {
    val ownWayIn = screen.entry?.let { entry ->
        entry.result.setup?.entry?.let { opensAt ->
            val hasStepsThatMove = entry.timeline.steps.any { !verifies(it.text) }
            "<code class=e>${address(opensAt)}</code>" + if (hasStepsThatMove) " <span class=dim>→ ${tx.entry}</span>" else ""
        }
    }
    val entries = screen.entries
    return ownWayIn ?: entries.firstOrNull()?.let { mostUsed ->
        "<code class=e>${address(mostUsed.entry)}</code>" + if (entries.size > 1) " <span class=dim>${tx.andMore(entries.size - 1)}</span>" else ""
    }
}

private fun SiteKit.shot(href: String, frame: String?) =
    if (frame != null) "<a class=shot href=\"${attr(href)}\"><img src=\"${attr(frame)}\" alt=\"${tx.failureShot}\" loading=lazy></a>"
    else "<div class=\"shot empty\"></div>"

private fun SiteKit.failureRow(sb: StringBuilder, row: Site.Row, frames: RecordFrames, scenariosWaitingForThisEntry: Int) {
    val r = row.result
    val rec = row.recordTimeline
    val t = row.timeline
    val step = t.failedStepOf
    val featureDir = if (r.feature.isEmpty()) "" else "${r.feature}/"
    val frameItStoppedOn =
        if (rec != null) rec.failedStep?.let { frames.steps[it] }?.let { featureDir + it }
        else step?.takeIf { it.screenshot != null }?.let { SiteFiles.stepFrame(r, it.n) }
    sb.append("<article class=frow>").append(shot(pageOf(r), frameItStoppedOn))
    sb.append("<div class=body><div class=path>${chip(Site.Kind.FAILED, if (row.recordFailed) tx.recordFailed else "FAILED")}<a href=\"${attr(scenarioHref(r))}\">${esc(pathName(r.feature))}</a><span>›</span><a class=title href=\"${attr(pageOf(r))}\">${titleWithRun(row)}</a>")
    step?.let { t.sectionOf(it.n) }?.let { failedSection ->
        sb.append("<span>›</span><span>${esc(failedSection.name)}</span>")
        failedSection.mentions.forEach { sb.append("<span class=to>→ ${esc(leaf(it))}</span>") }
    }
    sb.append("</div>")
    if (scenariosWaitingForThisEntry > 0) sb.append("<div class=reason>${tx.entryFailedNotRun(scenariosWaitingForThisEntry)}</div>")
    val stoppedStep = step?.let { "<div class=mono>${numberInSection(t, it)}. ${stepText(it.text)}</div><div class=reason>${esc(humanReason(it.reason))}</div>" } ?: ""
    val replayLine =
        if (row.replayed) "${tx.committedReplay} · ${esc(if (r.failed) verdict(r).replace(" · ", " ") else r.status)}"
        else "${tx.noReplay} · ${esc(r.reason ?: "no trace")}"
    when {
        rec != null -> sb.append("<div class=progress>${stepStrip(rec.steps)}<span class=dim>${esc(stoppedAt(rec))}</span></div>$stoppedStep<div class=dim>$replayLine</div>")
        row.recordFailed -> sb.append("<div class=reason>${tx.llmRecording}: ${esc(row.recordFailure ?: "failed")}</div><div class=dim>$replayLine</div>")
        else -> sb.append(stoppedStep)
    }
    val ranAt = when {
        rec != null -> "${tx.rec} ${hourMinute(t.startedAt)} · ${humanDuration(t.durationMs)}"
        row.replayed || row.record == null -> "${hourMinute(r.startedAt)} · ${humanDuration(r.durationMs)}"
        else -> "${tx.rec} ${humanDuration(row.record.durationMs)}"
    }
    sb.append("</div><div class=side>${entryAddressCode(r)}<span>${esc(listOf(stateOf(r), ranAt).filter { it.isNotEmpty() }.joinToString(" · "))}</span>${avatar(r.owner)}<a class=more href=\"${attr(pageOf(r))}\">${tx.stepsVideo}</a></div></article>")
}

private fun SiteKit.notRestoredRow(sb: StringBuilder, row: Site.Row) {
    val r = row.result
    val restore = r.restore ?: return
    sb.append("<article class=frow>").append(shot(restorePageOf(r), SiteFiles.restoreFrame(r)))
    sb.append("<div class=body><div class=path>${chip(Site.Kind.FAILED, tx.restoreFailed)}<a href=\"${attr(scenarioHref(r))}\">${esc(pathName(r.feature))}</a>${row.mode?.let { "<span>›</span><span>${esc(it)}</span>" } ?: ""}</div>")
    sb.append("<div class=mono>${capitalized(tx.comesBack)}</div><div class=reason>${esc(tx.didNotComeBack(restore.missing))}</div>")
    sb.append("</div><div class=side>${entryAddressCode(r)}<span>${esc(hourMinute(r.startedAt))}</span><a class=more href=\"${attr(restorePageOf(r))}\">${tx.stepsVideo}</a></div></article>")
}

private fun SiteKit.notRunRow(sb: StringBuilder, row: Site.Row) {
    val r = row.result
    sb.append("<article class=frow><div class=\"shot none\"></div><div class=body><div class=path>${chip(Site.Kind.NOT_RUN)}<a href=\"${attr(scenarioHref(r))}\">${esc(pathName(r.feature))}</a><span>›</span><a class=title href=\"${attr(pageOf(r))}\">${titleWithRun(row)}</a></div>")
    val appCrashed = r.steps.any { it.crash.isNotEmpty() }
    sb.append("<div class=note>${esc(r.reason ?: "setup failed")}${if (appCrashed) "" else tx.environmentProblem}</div></div><div class=side><span>${esc(stateOf(r))}</span></div></article>")
}

private fun SiteKit.placePathPrefix(placePath: String) = if (placePath.isEmpty()) "" else "<span class=dim>${esc(placePath)}</span>"

private fun SiteKit.scenarioRow(sb: StringBuilder, row: Site.Row, placePath: String) {
    val r = row.result
    val foundBy = listOf(row.title, r.title, r.name, eventNamesToSearch(listOf(row))).joinToString(" ").lowercase()
    sb.append("<tr class=\"sub ${row.here.cls}\" data-q=\"${attr(foundBy)}\" data-ev=\"${attr(eventIdsToSearchWhole(listOf(row)))}\"><td><i class=\"dot ${row.here.cls}\"></i>${placePathPrefix(placePath)}<a href=\"${attr(pageOf(r))}\">${titleWithRun(row)}</a>")
    if (row.recordFailed) sb.append(" ${chip(Site.Kind.FAILED, tx.recordFailed)}") else if (row.kind == Site.Kind.NOT_RUN) sb.append(" ${chip(Site.Kind.NOT_RUN)}")
    sb.append("</td><td class=dim>${esc(stateOf(r))}</td><td colspan=3><span class=cl>")
    failureOutsideChecks(row)?.let { sb.append("<span class=failed>${icon("FAILED")}<span class=reason>${esc(it)}</span></span>") }
    for (c in row.own) {
        sb.append("<span class=\"${cls(c.status)}\">${icon(c.status)}<span>${checkText(row, c)}")
        whyNotPassed(row, c)?.let { sb.append("<br><span class=reason>${esc(it)}</span>") }
        sb.append("</span></span>")
    }
    row.failedAway?.let { sb.append("<span class=skipped>${icon(Site.NEVER_RAN)}<span class=dim>${failedOnAnotherScreen(row, it)}</span></span>") }
    sb.append("</span>${eventsShownWhenSearched(row)}</td><td class=\"r dim\">${esc(humanDuration(row.timeline.durationMs))}</td></tr>")
}

private fun SiteKit.failedOnAnotherScreen(row: Site.Row, failedAway: Site.Check): String {
    val restDidNotRun = row.own.any { it.status != "PASSED" }
    return tx.checkOfFailed(placeLink(row, failedAway, toRoot = "") ?: esc(failedAway.name ?: "")) + if (restDidNotRun) tx.restNotRun else ""
}

private fun SiteKit.checkSeenHereRow(sb: StringBuilder, link: Site.Link, placePath: String) {
    val r = link.row.result
    val kindCls = when (link.status) { "PASSED" -> Site.Kind.PASSED; "FAILED" -> Site.Kind.FAILED; else -> Site.Kind.NOT_RUN }.cls
    val foundBy = listOf(link.row.title, r.title, r.name, link.check?.title ?: "").joinToString(" ").lowercase()
    sb.append("<tr class=\"sub $kindCls\" data-q=\"${attr(foundBy)}\" data-ev=\"  \"><td><i class=\"dot $kindCls\"></i>${placePathPrefix(placePath)}<a href=\"${attr(checkHref(link))}\">${esc(whereSeenFrom(link))}</a></td>")
    sb.append("<td class=dim>${esc(link.check?.appState ?: stateOf(r))}</td><td colspan=3><span class=cl><span class=\"${cls(link.status)}\">${icon(link.status)}<span>${esc(withoutMentionMarks(link.text))}")
    if (link.status == "FAILED") link.check?.let { whyNotPassed(link.row, it) }?.let { sb.append("<br><span class=reason>${esc(it)}</span>") }
    sb.append("</span></span></span></td><td class=\"r dim\"></td></tr>")
}

private fun capitalized(s: String) = s.replaceFirstChar { it.titlecase() }

private fun SiteKit.stepStrip(steps: List<ResultJson.Step>) =
    "<span class=\"strip wide\">" + steps.joinToString("") { "<i class=\"${cls(it.status)}\" title=\"${it.n}. ${attr(it.text)}\"></i>" } + "</span>"

private fun SiteKit.checkCells(screens: List<Site.Screen>): String {
    val ofScenarios = Site.rowsOf(screens).joinToString("") { row ->
        "<span title=\"${attr(row.result.title)}\">" + (row.own + listOfNotNull(row.restoreCheck)).joinToString("") { "<i class=\"${cls(it.status)}\"></i>" } + "</span>"
    }
    val seenFromOtherScreens = screens.flatMap { it.seen }.joinToString("") { "<span title=\"${attr(whereSeenFrom(it))}\"><i class=\"${cls(it.status)}\"></i></span>" }
    return "<span class=cells>$ofScenarios$seenFromOtherScreens</span>"
}

private fun SiteKit.whereSeenFrom(link: Site.Link): String {
    val sectionThatLooked = link.check?.let { c -> if (c.handed) changeSeenBy(link.row, c) else c.name }
    return listOfNotNull(pathName(link.from.feature), link.row.title, sectionThatLooked).joinToString(" › ")
}

private fun SiteKit.titleWithRun(row: Site.Row) = esc(row.title) + (row.runLabel?.let { " <span class=rl>${esc(it)}</span>" } ?: "")

private fun SiteKit.checkText(row: Site.Row, c: Site.Check): String {
    val sentence = withoutMentionMarks(c.description).ifEmpty { if (c.title == null) row.title else "" }
    return (c.name?.let { "<b>${esc(it)}</b> " } ?: "") + esc(sentence)
}

private fun SiteKit.eventsShownWhenSearched(row: Site.Row) =
    if (row.events.isEmpty()) "" else "<span class=\"evs fnd\" hidden><span class=evk>firebase</span>${eventIds(row.events, toRoot = "")}</span>"
