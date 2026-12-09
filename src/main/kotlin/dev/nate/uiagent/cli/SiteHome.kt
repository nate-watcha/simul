package dev.nate.uiagent.cli

import dev.nate.uiagent.cli.SiteFiles.RecordFrames
import dev.nate.uiagent.humanDuration

// The report's first page, `index.html` ([SitePages]): [renderHome], then the rows it is made of.

/**
 * The first page is a checklist: the verdict with every check as a cell, what has to be looked at (each failure with
 * the step it stopped on and why, each scenario that never ran), then the whole run as a table of screens — a row a
 * screen, opening to its scenarios and what each confirms. However many scenarios, it is as long as there are screens.
 */
internal fun SiteKit.renderHome(run: Site.Run, rows: List<Site.Row>, opts: SitePages.Options, frames: Map<String, RecordFrames> = emptyMap()): String {
    val app = opts.appName ?: run.app ?: "app"
    val build = run.results.firstNotNullOfOrNull { it.appVersion } ?: run.summary?.appVersionName
    val failed = rows.filter { it.kind == Site.Kind.FAILED }
    val setup = rows.filter { it.kind == Site.Kind.SETUP }
    val passed = rows.filter { it.kind == Site.Kind.PASSED }
    // the ways in whose screen did not come back after the app was killed in the background: the way in passed, the screen has this to look at
    val unrestored = rows.filter { it.result.restore?.failed == true }
    val all = this.screens
    // a row of the table is a page: a root screen with its parts and tabs, or a screen opened from another
    val screens = Site.pages(all)
    val (ok, total) = passedOn(all)
    val wall = run.summary?.durationMs ?: rows.sumOf { it.result.durationMs }
    val sb = StringBuilder()
    head(sb, "$app ${run.date}", "")
    sb.append("<div class=topbar><div class=inner><span class=brand>simul</span><nav class=apps><a class=on href=\"index.html\">${esc(app)}</a></nav></div></div><main>")

    // ---- the verdict
    val (tone, verdict) = when {
        failed.isNotEmpty() -> "failed" to cap("${tx.failed} ${failed.size}")
        // every scenario passed and a screen did not come back after a kill: that is the verdict
        unrestored.isNotEmpty() -> "failed" to cap("${tx.restoreFailed} ${unrestored.size}")
        setup.isNotEmpty() -> "setup" to cap("${tx.notRun} ${setup.size}")
        else -> "passed" to cap(tx.allPassed)
    }
    sb.append("<header class=\"gate $tone\"><div class=kicker>${esc(app)}${build?.let { " ${esc(it)}" } ?: ""} · ${esc(run.date)} ${esc(hm(run.summary?.startedAt ?: run.results.firstOrNull()?.startedAt))}</div>")
    sb.append("<div class=grow><h1>$verdict</h1><div class=chips>")
    if (failed.isNotEmpty() && setup.isNotEmpty()) sb.append("<span class=\"chip big setup\">${tx.notRun} ${setup.size}</span>")
    sb.append("<span class=\"chip big passed\">${tx.passed} ${passed.size}</span>")
    val recFailed = rows.count { it.recordFailed }
    if (recFailed > 0) sb.append("<span class=\"chip big failed\">${tx.recordFailed} $recFailed</span>")
    if (unrestored.isNotEmpty() && failed.isNotEmpty()) sb.append("<span class=\"chip big failed\">${tx.restoreFailed} ${unrestored.size}</span>")
    // steps that ask what the screen does not say: they fail no scenario, and are not left to be counted as passed
    val unsure = rows.mapNotNull { row -> row.result.steps.filter { it.status == "UNVERIFIABLE" }.takeIf { it.isNotEmpty() }?.let { row to it } }
    if (unsure.isNotEmpty()) sb.append("<span class=\"chip big unsure\">${tx.unverifiable} ${unsure.sumOf { it.second.size }}</span>")
    sb.append("</div></div>")
    sb.append("<div class=gsum>${tx.summaryLine(total, ok, rows.count { !it.isEntry }, screens.size, esc(humanDuration(wall)))}</div>")
    sb.append("<div class=gcells>${screens.joinToString("") { cells(it.onPage) }}</div></header>")
    run.record?.let { rec ->
        val l = dev.nate.uiagent.agent.LlmStats.sum(rec.scenarios.map { it.llm })
        sb.append("<p class=dim>${tx.llmRecording} ${esc(hm(rec.startedAt))} · ${esc(humanDuration(rec.durationMs))} · ${rec.scenarios.count { it.status == "PASSED" }}/${rec.scenarios.size} ${tx.recorded}" +
            (l?.let { " · ${tx.model} ${it.calls} calls ${esc(humanDuration(it.durationMs))}" } ?: "") + "${tx.replayBelow}</p>")
    }

    // ---- what has to be looked at
    // a scenario that was not run because its screen's way in failed is told by that failure, not as a line of its own
    val todo = failed + setup.filterNot { it.waitsForEntry }
    sb.append("<section><div class=sh><h2>${tx.needsAttention}</h2><span class=dim>${tx.nItems(todo.size + unrestored.size)}${if (failed.isNotEmpty()) " · ${tx.stoppedStepAndWhy}" else ""}</span></div>")
    if (todo.isEmpty() && unrestored.isEmpty()) sb.append("<p class=dim>${tx.allPassedLine(passed.size, run.record != null)}</p>")
    else {
        sb.append("<div class=todo>")
        for (row in failed) failureRow(sb, row, frames[row.id] ?: RecordFrames.NONE, if (row.isEntry) rows.count { Site.waitsFor(it, row.result.feature) } else 0)
        for (row in unrestored) unrestoredRow(sb, row)
        for (row in setup.filterNot { it.waitsForEntry }) setupRow(sb, row)
        sb.append("</div>")
    }
    sb.append("</section>")

    // ---- what has to be rewritten: not the app's failures, the scenarios'
    if (unsure.isNotEmpty()) {
        sb.append("<section><div class=sh><h2>${tx.toRewrite}</h2><span class=dim>${tx.nItems(unsure.size)} · ${tx.toRewriteNote}</span></div><div class=fix>")
        for ((row, steps) in unsure) {
            val r = row.result
            sb.append("<div class=fx>${icon("UNVERIFIABLE")}<div><a href=\"${attr(pageOf(r))}\"><b>${esc(pathName(r.feature))} › ${titleOf(row)}</b></a>")
            for (s in steps) sb.append("<div class=mono>${noOf(r, s)}. ${stepText(s.text)}</div><div class=fxw>${esc(whyUnsure(r, s))}</div>")
            sb.append("</div></div>")
        }
        sb.append("</div></section>")
    }

    // ---- the whole run, by screen
    sb.append("<section><div class=sh><h2>${tx.allScreens}</h2><span class=dim>${tx.screens} ${screens.size} · ${tx.scenarios} ${rows.count { !it.isEntry }} · ${tx.clickScreenHint}</span>")
    sb.append("<span class=tools><input type=search id=q placeholder=\"${tx.find}\" aria-label=\"${tx.find}\">")
    if (failed.isNotEmpty()) sb.append("<button type=button id=onlyfail class=tog aria-pressed=false>${tx.failedOnly}</button>")
    sb.append("</span></div><div class=tw><table class=scr><thead><tr><th>${tx.screen}</th><th>${cap(tx.entry)}</th><th class=r>${cap(tx.scenarios)}</th><th class=r>${cap(tx.checks)}</th><th>${tx.status}</th><th class=r title=\"${tx.fromOtherScreensHint}\">${tx.fromOtherScreens}</th><th class=r title=\"${tx.toOtherScreensHint}\">${tx.toOtherScreens}</th><th class=r>${tx.time}</th></tr></thead>")
    for (s in screens) {
        val on = Site.rowsOf(s.onPage)
        val kind = Site.kindOn(s.onPage)
        val (p, n) = passedOn(s.onPage)
        // the search finds a screen by its name — then all of it shows — or a scenario by its own line (scenarioRow)
        val q = (s.name + " " + s.onPage.joinToString(" ") { it.label }).lowercase()
        // a run of a few screens (one scenario, a feature branch) is read open
        sb.append("<tbody class=\"g ${kind.cls}${if (screens.size <= 3) " open" else ""}\" data-q=\"${attr(q)}\"><tr class=srow><td>${if (s.parent != null) "<span class=sub2>↳</span>" else ""}<a href=\"${attr(screenPageOf(s.feature))}\">${esc(pathName(s.feature))}</a></td>")
        // the screen's own way in when it has one — the address, and that there are steps after it — else where its scenarios start
        val way = s.entry?.let { e -> e.result.setup?.entry?.let { a -> "<code class=e>${addr(a)}</code>" + if (e.timeline.steps.any { st -> !verifies(st.text) }) " <span class=dim>→ ${tx.entry}</span>" else "" } }
            ?: s.entries.firstOrNull()?.let { e -> "<code class=e>${addr(e.entry)}</code>" + if (s.entries.size > 1) " <span class=dim>${tx.andMore(s.entries.size - 1)}</span>" else "" }
        sb.append("<td>${way ?: "<span class=dim>–</span>"}</td>")
        sb.append("<td class=r>${on.count { !it.isEntry }}</td><td class=r>${if (p < n) "<b class=\"${if (kind == Site.Kind.FAILED) "bad" else "dim"}\">$p/$n</b>" else "$n"}</td>")
        val here = s.onPage.map { Mentions.norm(it.feature) }.toSet()
        val from = links.filter { it.to in here && it.from.page !== s }
        val to = links.count { it.from.page === s && it.to !in here }
        val fromFailed = from.count { it.status == "FAILED" }
        sb.append("<td>${cells(s.onPage)}</td><td class=r>${if (from.isEmpty()) "<span class=dim>–</span>" else "${from.size}" + if (fromFailed > 0) " <b class=bad>· ${tx.failed} $fromFailed</b>" else ""}</td>")
        sb.append("<td class=r>${if (to == 0) "<span class=dim>–</span>" else "$to"}</td><td class=\"r dim\">${esc(humanDuration(on.sumOf { it.timeline.durationMs }))}</td></tr>")
        // a scenario of a part or a tab is told with it: `활동 › 포스터`
        for (within in s.onPage) {
            val at = if (within === s) "" else pathName(within.feature.removePrefix(s.feature).trimStart('/')) + " › "
            for (row in within.rows.sortedBy { it.here.ordinal }) scenarioRow(sb, row, at)
            // what other screens' scenarios came here to see is told here, not under their own screen
            for (l in within.seen) seenRow(sb, l, at)
        }
        sb.append("</tbody>")
    }
    sb.append("</table></div></section>")
    sb.append("<script>").append(SiteAssets.HOME_JS).append("</script>")
    sb.append("</main><footer class=dim>generated by simul $AGENT_VERSION</footer></body></html>\n")
    return sb.toString()
}

/**
 * A failed scenario, as a row: the frame it stopped on, where it is (screen › scenario › section), the step and why.
 * When tonight's recording failed the row is about that — how far the agent got, the step it gave up on — and the
 * replay (of yesterday's trace, if any) is one dim line.
 */
private fun SiteKit.failureRow(sb: StringBuilder, row: Site.Row, frames: RecordFrames, waiting: Int = 0) {
    val r = row.result
    val rec = row.recordTimeline
    val t = row.timeline
    val step = t.failedStepOf
    val prefix = r.feature.let { f -> if (f.isEmpty()) "" else "$f/" }
    val thumb = rec?.failedStep?.let { frames.steps[it] }?.let { prefix + it }
        ?: step?.n?.takeIf { rec == null }?.let { "${r.id}/steps/${SiteFiles.nn(it)}.jpg" }?.takeIf { step.screenshot != null }
    sb.append("<article class=frow>")
    if (thumb != null) sb.append("<a class=shot href=\"${attr(pageOf(r))}\"><img src=\"${attr(thumb)}\" alt=\"${tx.failureShot}\" loading=lazy></a>")
    else sb.append("<div class=\"shot empty\"></div>")
    sb.append("<div class=body><div class=path>${chip(Site.Kind.FAILED, if (row.recordFailed) tx.recordFailed else "FAILED")}<a href=\"${attr(scenarioHref(r))}\">${esc(pathName(r.feature))}</a><span>›</span><a class=title href=\"${attr(pageOf(r))}\">${titleOf(row)}</a>")
    step?.let { t.sectionOf(it.n) }?.let { sec ->
        sb.append("<span>›</span><span>${esc(sec.name)}</span>")
        // the screens the failed check is about: the failure shows on their pages too
        sec.mentions.forEach { sb.append("<span class=to>→ ${esc(leaf(it))}</span>") }
    }
    sb.append("</div>")
    if (waiting > 0) sb.append("<div class=reason>${tx.entryFailedNotRun(waiting)}</div>")
    val replayLine = if (row.replayed) "${tx.committedReplay} · ${esc(if (r.failed) verdict(r).replace(" · ", " ") else r.status)}" else "${tx.noReplay} · ${esc(r.reason ?: "no trace")}"
    when {
        rec != null -> {
            sb.append("<div class=progress>${strip(rec.steps)}<span class=dim>${esc(stoppedAt(rec))}</span></div>")
            if (step != null) sb.append("<div class=mono>${noOf(rec, step)}. ${stepText(step.text)}</div><div class=reason>${esc(humanReason(step.reason))}</div>")
            sb.append("<div class=dim>$replayLine</div>")
        }
        row.recordFailed -> sb.append("<div class=reason>${tx.llmRecording}: ${esc(row.recordFailure ?: "failed")}</div><div class=dim>$replayLine</div>")
        step != null -> sb.append("<div class=mono>${noOf(r, step)}. ${stepText(step.text)}</div><div class=reason>${esc(humanReason(step.reason))}</div>")
    }
    val when_ = if (rec != null) "${tx.rec} ${esc(hm(t.startedAt))} · ${esc(humanDuration(t.durationMs))}"
                else if (row.replayed || row.record == null) "${esc(hm(r.startedAt))} · ${esc(humanDuration(r.durationMs))}"
                else "${tx.rec} ${esc(humanDuration(row.record.durationMs))}"
    sb.append("</div><div class=side>${r.setup?.entry?.let { "<code class=e>${addr(it)}</code>" } ?: ""}<span>${esc(listOf(stateOf(r), when_).filter { it.isNotEmpty() }.joinToString(" · "))}</span>${avatar(r.owner)}<a class=more href=\"${attr(pageOf(r))}\">${tx.stepsVideo}</a></div></article>")
}

/**
 * A screen that did not come back after the app was killed in the background and reopened ([ResultJson.Restore]):
 * the screen, what never showed again, and the frame of what the app showed instead. Its way in passed — this is
 * the screen's failure, not the way in's, and the scenarios that start from it ran.
 */
private fun SiteKit.unrestoredRow(sb: StringBuilder, row: Site.Row) {
    val r = row.result
    val rs = r.restore ?: return
    sb.append("<article class=frow>")
    SiteFiles.restoreFrame(r)?.let { sb.append("<a class=shot href=\"${attr(restorePageOf(r))}\"><img src=\"${attr(it)}\" alt=\"${tx.failureShot}\" loading=lazy></a>") }
        ?: sb.append("<div class=\"shot empty\"></div>")
    sb.append("<div class=body><div class=path>${chip(Site.Kind.FAILED, tx.restoreFailed)}<a href=\"${attr(scenarioHref(r))}\">${esc(pathName(r.feature))}</a>${row.mode?.let { "<span>›</span><span>${esc(it)}</span>" } ?: ""}</div>")
    sb.append("<div class=mono>${cap(tx.comesBack)}</div><div class=reason>${esc(tx.didNotComeBack(rs.missing))}</div>")
    sb.append("</div><div class=side>${r.setup?.entry?.let { "<code class=e>${addr(it)}</code>" } ?: ""}<span>${esc(hm(r.startedAt))}</span><a class=more href=\"${attr(restorePageOf(r))}\">${tx.stepsVideo}</a></div></article>")
}

/** A scenario that never ran (its setup failed, or it has no trace): not a verdict on the app. */
private fun SiteKit.setupRow(sb: StringBuilder, row: Site.Row) {
    val r = row.result
    sb.append("<article class=frow><div class=\"shot none\"></div><div class=body><div class=path>${chip(Site.Kind.SETUP)}<a href=\"${attr(scenarioHref(r))}\">${esc(pathName(r.feature))}</a><span>›</span><a class=title href=\"${attr(pageOf(r))}\">${titleOf(row)}</a></div>")
    sb.append("<div class=note>${esc(r.reason ?: "setup failed")}${tx.environmentProblem}</div></div><div class=side><span>${esc(stateOf(r))}</span></div></article>")
}

/** One scenario under its screen's row: its name, the state it starts from, what it confirms — each check with its sentence. */
private fun SiteKit.scenarioRow(sb: StringBuilder, row: Site.Row, within: String = "") {
    val r = row.result
    // what the search finds it by: its name and the names of the events it sends — and an event's id, typed whole
    val q = listOf(row.title, r.title, r.name, evNames(listOf(row))).joinToString(" ").lowercase()
    sb.append("<tr class=\"sub ${row.here.cls}\" data-q=\"${attr(q)}\" data-ev=\"${attr(evIds(listOf(row)))}\"><td><i class=\"dot ${row.here.cls}\"></i>${if (within.isEmpty()) "" else "<span class=dim>${esc(within)}</span>"}<a href=\"${attr(pageOf(r))}\">${titleOf(row)}</a>")
    if (row.recordFailed) sb.append(" ${chip(Site.Kind.FAILED, tx.recordFailed)}") else if (row.kind == Site.Kind.SETUP) sb.append(" ${chip(Site.Kind.SETUP)}")
    sb.append("</td><td class=dim>${esc(stateOf(r))}</td><td colspan=3><span class=cl>")
    orphanFailure(row)?.let { sb.append("<span class=failed>${icon("FAILED")}<span class=reason>${esc(it)}</span></span>") }
    for (c in row.own) {
        sb.append("<span class=\"${cls(c.status)}\">${icon(c.status)}<span>${checkText(row, c)}")
        whyNot(row, c)?.let { sb.append("<br><span class=reason>${esc(it)}</span>") }
        sb.append("</span></span>")
    }
    row.failedAway?.let { sb.append("<span class=skipped>${icon("NONE")}<span class=dim>${stoppedElsewhere(row, it, "")}</span></span>") }
    sb.append("</span>${foundEvents(row)}</td><td class=\"r dim\">${esc(humanDuration(row.timeline.durationMs))}</td></tr>")
}

/** What a scenario whose failure is a check read on another screen ([Site.Row.failedAway]) says on its own: where — and that what came after did not run, when it did not. */
private fun SiteKit.stoppedElsewhere(row: Site.Row, c: Site.Check, u: String) =
    tx.checkOfFailed(placeOf(row, c, u) ?: esc(c.name ?: "")) + if (row.own.any { it.status != "PASSED" }) tx.restNotRun else ""

/**
 * A check another screen's scenario came to this screen to see ([Site.Screen.seen]), under this screen's row:
 * the scenario it is a section of — a link to its steps — and what it says.
 */
private fun SiteKit.seenRow(sb: StringBuilder, l: Site.Link, within: String) {
    val r = l.row.result
    val k = when (l.status) { "PASSED" -> Site.Kind.PASSED; "FAILED" -> Site.Kind.FAILED; else -> Site.Kind.SETUP }.cls
    val q = listOf(l.row.title, r.title, r.name, l.check?.title ?: "").joinToString(" ").lowercase()
    sb.append("<tr class=\"sub $k\" data-q=\"${attr(q)}\" data-ev=\"  \"><td><i class=\"dot $k\"></i>${if (within.isEmpty()) "" else "<span class=dim>${esc(within)}</span>"}<a href=\"${attr(checkHref(l))}\">${esc(fromPath(l))}</a></td>")
    sb.append("<td class=dim>${esc(l.check?.appState ?: stateOf(r))}</td><td colspan=3><span class=cl><span class=\"${cls(l.status)}\">${icon(l.status)}<span>${esc(plain(l.text))}")
    if (l.status == "FAILED") l.check?.let { whyNot(l.row, it) }?.let { sb.append("<br><span class=reason>${esc(it)}</span>") }
    sb.append("</span></span></span></td><td class=\"r dim\"></td></tr>")
}

private fun cap(s: String) = s.replaceFirstChar { it.titlecase() }

/** One cell per step, coloured by its status — the scenario's shape at a glance. */
private fun SiteKit.strip(steps: List<ResultJson.Step>) =
    "<span class=\"strip wide\">" + steps.joinToString("") { "<i class=\"${cls(it.status)}\" title=\"${it.n}. ${attr(it.text)}\"></i>" } + "</span>"

/** One cell per check read on [screens], a scenario's together — the shape of a screen (or of the run) at a glance. */
private fun SiteKit.cells(screens: List<Site.Screen>) = "<span class=cells>" + Site.rowsOf(screens).joinToString("") { row ->
    "<span title=\"${attr(row.result.title)}\">" + (row.own + listOfNotNull(row.restoreCheck)).joinToString("") { "<i class=\"${cls(it.status)}\"></i>" } + "</span>"
} + screens.flatMap { it.seen }.joinToString("") { "<span title=\"${attr(fromPath(it))}\"><i class=\"${cls(it.status)}\"></i></span>" } + "</span>"

/**
 * Where a check another screen's scenario left here comes from, on the first page: the scenario and its section
 * that looked (`작품상세 › 평가하고 지우기 › 평가 뒤 활동 탭`). A check the scenario handed over to is a file of this
 * place, which the line is already under — it says the section that made the change (`… › 평가`), as the place's
 * 변경 확인 does.
 */
private fun SiteKit.fromPath(l: Site.Link) =
    listOfNotNull(pathName(l.from.feature), l.row.title, l.check?.let { c -> if (c.handed) changeOf(l.row, c) else c.name }).joinToString(" › ")

/** A row's name where rows are listed one by one: one of a file's runs in each mode says what it ran on. */
private fun SiteKit.titleOf(row: Site.Row) = esc(row.title) + (row.runLabel?.let { " <span class=rl>${esc(it)}</span>" } ?: "")

/** What a check says: its title and sentence — a scenario without sections is its own prose (its name without any). */
private fun SiteKit.checkText(row: Site.Row, c: Site.Check) = (c.name?.let { "<b>${esc(it)}</b> " } ?: "") + esc(plain(c.description).ifEmpty { if (c.title == null) row.title else "" })

/**
 * The first page's rows do not open — a scenario's steps, and what each sent, are a click away on its own page —
 * so a row says nothing of its events until the search finds it by one: then that one, lit.
 */
private fun SiteKit.foundEvents(row: Site.Row) =
    if (row.events.isEmpty()) "" else "<span class=\"evs fnd\" hidden><span class=evk>firebase</span>${eventIds(row.events, "")}</span>"
