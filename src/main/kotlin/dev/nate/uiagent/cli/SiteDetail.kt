package dev.nate.uiagent.cli

import dev.nate.uiagent.cli.SiteFiles.Frame
import dev.nate.uiagent.cli.SiteFiles.RecordFrames
import dev.nate.uiagent.humanDuration
import java.io.File

// A scenario's page, `<feature>/<name>.<state>.html`, and the page of each check it left on another screen
// (`….checkN.html`) — [SitePages]: [renderDetail] and [renderCheck], and the run laid out by section ([timeline]).
// The step rows and the player are SiteSteps.kt.

/**
 * The scenario's page is about one timeline: the recording's when it failed tonight (every step the agent did,
 * the one it stopped on expanded with its actions and their frames), else the replay's with its mp4. A failed
 * recording's page keeps the replay of the committed trace folded under it — it says whether yesterday's path still
 * works, nothing about tonight's failure.
 */
internal fun SiteKit.renderDetail(run: Site.Run, row: Site.Row, all: List<Site.Row>, out: File, opts: SitePages.Options, frames: RecordFrames): File {
    val r = row.result
    val rec = row.recordTimeline
    val t = rec ?: r
    val app = opts.appName ?: run.app ?: "app"
    val replayVideo = SiteFiles.copyVideo(r, out)
    val thumbs = if (rec != null) frames.steps else SiteFiles.copyAssets(r, out, opts)
    val video = if (rec != null) SiteFiles.recordVideo(rec, out) else replayVideo
    val u = up(r.feature)
    val sb = StringBuilder()
    head(sb, r.title, u)
    sb.append("<div class=topbar><div class=inner><span class=brand>simul</span><nav class=crumbs><a href=\"${u}index.html\">${esc(app)}</a><span>/</span><a href=\"${attr(u + scenarioHref(r))}\">${esc(pathName(r.feature))}</a><span>/</span><b>${esc(r.name)}</b></nav><span class=right>${esc(run.date)}</span></div></div><main class=detail>")

    // ---- header
    val replayStatus = verdict(r)
    sb.append("<header><div class=row><h1>${esc(r.title)}</h1>")
    if (rec != null) sb.append(chip(Site.Kind.FAILED, "${tx.recordFailed} · ${rec.failedStepOf?.let { at(rec, it) } ?: "${rec.failedStep ?: rec.steps.size}/${rec.steps.size}"}"))
    else {
        sb.append(verdictChips(row, r, replayStatus))
        if (row.recordFailed) sb.append(chip(Site.Kind.FAILED, tx.recordFailed))
    }

    sb.append("<span class=right>${avatar(r.owner)}${if (r.owner != null) " · " else ""}${esc(hm(t.startedAt))} · ${esc(humanDuration(t.durationMs))}</span></div>")
    if (r.description.isNotEmpty()) sb.append("<p class=desc>${esc(plain(r.description))}</p>")
    // a trace replayed on another OS version than it was recorded on: said once, small — screens that are not the app's differ
    if (rec == null) r.recordedOnOtherOs?.let { sb.append("<div class=osnote>${tx.osNote(esc(it), esc(r.os ?: ""))}</div>") }
    if (rec != null) {
        val f = rec.failedStepOf
        sb.append("<div class=reason>${tx.llmRecording} ${esc(hm(rec.startedAt))} · ${esc(humanDuration(rec.durationMs))} — ${esc(stoppedAt(rec))}${f?.reason?.let { " · ${esc(it)}" } ?: ""}${tx.timelineBelow}</div>")
    } else row.record?.let { recSummary ->
        val then = when {
            !row.recordFailed -> tx.replayOfThatBelow
            row.replayed -> tx.committedReplayBelow
            else -> " — ${tx.notReplayedNoTrace}"
        }
        sb.append("<div class=\"${if (row.recordFailed) "reason" else "dim"}\">${tx.llmRecording}: ${esc(row.recordFailure ?: "${recSummary.status} · ${humanDuration(recSummary.durationMs)}")}$then</div>")
        // the recording left no directory: what record.json kept of the step the agent gave up on
        recSummary.failedStep?.takeIf { row.recordFailed }?.let { f ->
            sb.append("<div class=\"step failed static\"><div class=line><span class=icon>✕</span><div class=text><div class=mono><span class=n>${tx.rec} ${f.index}.</span> ${stepText(f.text)}</div><div class=meta>${esc(f.reason ?: "failed")}</div></div></div>")
            if (f.screen.isNotEmpty()) sb.append("<div class=fail><div><h4>${tx.screenThen}</h4><div class=mono>${f.screen.take(12).joinToString("<br>") { "<span class=dim>· ${esc(it)}</span>" }}</div></div></div>")
            sb.append("</div>")
        }
    }
    sb.append("<div class=row>")
    val siblings = all.filter { it.result.feature == r.feature && it.result.name == r.name }
    if (siblings.size > 1 || r.state != null) {
        sb.append("<span class=tabs role=tablist>")
        for (s in siblings) sb.append("<a role=tab aria-selected=\"${s.id == r.id}\" href=\"${attr(u + pageOf(s.result))}\"><i class=\"dot ${s.kind.cls}\"></i>${esc(s.runLabel ?: s.result.state ?: "default")}</a>")
        sb.append("</span>")
    }
    sb.append("<span class=right><span class=dim>${esc(r.source ?: ".simul/scenarios/${r.file}")}</span></span></div></header>")

    // ---- the timeline and what plays it: one player beside the steps, or — a scenario with sections — one in every
    // section's block, so each of its scenarios is read with its own video
    val heading = if (rec != null) tx.todaysRecording else "STEPS"
    val hint = if (video != null) tx.hintPlay else tx.hintStill
    val download = if (video != null) "<div class=btns><a class=btn href=\"${attr(video)}\" download>${tx.downloadMp4}</a></div>" else ""
    if (t.sections.isEmpty()) {
        sb.append("<div class=cols data-scope><section class=steps><h2>$heading</h2>")
        if (t.steps.isEmpty()) sb.append("<p class=dim>${tx.noReplay} — ${esc(t.reason ?: t.status)}</p>")
        launchRow(sb, t)
        timeline(sb, t, filmAt = rec?.failedStep, film = frames.actions)
        sb.append("</section><aside class=replay><h2>${if (rec != null) tx.recHeading else "REPLAY"} · ${esc(hm(t.startedAt))}</h2>")
        player(sb, t, t.steps, video, thumbs, footer = "<div class=dim>$hint</div>$download")
        sb.append("</aside></div>")
        // a way in's replay went on to the restore check of its screen: read on a page of its own, linked here
        if (rec == null) r.restore?.let { rs ->
            val status = when (rs.status) { "PASSED", "FAILED" -> rs.status; else -> "NONE" }
            sb.append("<section class=\"blk ckb\"><h3>${tx.restore}</h3><div class=\"ways ckr\"><a class=\"ckw ${cls(status)}\" href=\"${attr(u + restorePageOf(r))}\">${icon(status)}<span class=ckm><span class=cks>${tx.comesBack.replaceFirstChar { it.uppercase() }}</span>")
            if (rs.failed) sb.append("<span class=reason>${esc(tx.didNotComeBack(rs.missing))}</span>")
            else if (status == "NONE") sb.append("<span class=cks>${tx.restoreNotTried}${rs.reason?.let { " — ${esc(it)}" } ?: ""}</span>")
            sb.append("</span><span class=cgo>${if (status == "NONE") "" else "%.1fs ".format(rs.durationMs / 1000.0)}→</span></a></div></section>")
        }
    } else {
        sb.append("<section class=\"steps grouped\"><h2>$heading<span class=hint>${tx.perSectionVideo} · $hint</span></h2>")
        flowStrip(sb, t, playable = video != null, row = row)
        launchRow(sb, t)
        timeline(sb, t, filmAt = rec?.failedStep, film = frames.actions, players = Players(video, thumbs), row = row)
        if (video != null) sb.append("<div class=whole><span class=dim>${tx.oneVideoFile}</span><a class=btn href=\"${attr(video)}\" download>${tx.downloadWholeMp4}</a></div>")
        sb.append("</section>")
    }

    // ---- under a failed recording: what the replay of the committed trace did, folded
    if (rec != null) {
        if (!row.replayed) sb.append("<p class=dim>${tx.notReplayedNoTrace} — ${esc(r.reason ?: "no trace")}</p>")
        else {
            sb.append("<details class=replaysec><summary>${tx.replayOfCommitted} · ${esc(replayStatus)}<span class=dim>${tx.apartFromToday}</span></summary><div class=steps>")
            timeline(sb, r, interactive = false)
            if (replayVideo != null) sb.append("<div class=btns><a class=btn href=\"${attr(replayVideo)}\" download>${tx.downloadReplayMp4}</a></div>")
            sb.append("</div></details>")
        }
    }

    // ---- the step timeline for the player
    sb.append("<script>const STEPS=").append(stepsJson(t, thumbs)).append(";const T=").append(playerText()).append(";").append(SiteAssets.PLAYER_JS).append("</script>")
    sb.append("</main><footer class=dim>generated by simul $AGENT_VERSION</footer></body></html>\n")
    val file = SitePages.pageFile(out, r)
    file.parentFile?.mkdirs()
    file.writeText(sb.toString())
    // the checks it left on other screens, each on a page of its own
    t.sections.forEachIndexed { i, sec ->
        val c = checkAt(row, t, sec)?.takeIf { apart(row, it) } ?: return@forEachIndexed
        File(out, checkPageOf(r, i)).writeText(renderCheck(row, t, i, c, app, run.date, video, thumbs, filmAt = rec?.failedStep, film = frames.actions))
    }
    // and the restore check its replay ended with, on a page of its own
    if (rec == null && r.restore != null) File(out, restorePageOf(r)).writeText(renderRestore(row, app, run.date, replayVideo, thumbs))
    return file
}

/**
 * The page of a way in's restore check ([ResultJson.Restore]): what it follows, what was done to the app, and
 * whether the screen came back — three blocks down the page with an arrow between them, as a check of a change is
 * read after the change it came to see ([renderCheck]). The way in, a line with a link to its own page — its steps
 * are not read again here; the kill, which no one wrote and the runner did; then the check as the one row it is,
 * and beside all three — where a scenario's page has its recording — the way in's, from its first step to the screen
 * it came back on (without a recording, the frame the app came back on).
 * A check that was not tried says why at the kill, and has nothing to play.
 */
private fun SiteKit.renderRestore(row: Site.Row, app: String, date: String, video: String?, thumbs: Map<Int, String>): String {
    val r = row.result
    val rs = r.restore!!
    val t = withRestore(r)
    val step = t.steps.last()
    val tried = rs.status != ResultJson.Restore.NOT_TRIED
    val u = up(r.feature)
    val frames = SiteFiles.restoreFrame(r)?.removePrefix(r.feature.let { f -> if (f.isEmpty()) "" else "$f/" })?.let { thumbs + (step.n to it) } ?: thumbs
    val sb = StringBuilder()
    head(sb, tx.restore, u)
    sb.append("<div class=topbar><div class=inner><span class=brand>simul</span><nav class=crumbs><a href=\"${u}index.html\">${esc(app)}</a><span>/</span><a href=\"${attr(u + scenarioHref(r))}\">${esc(pathName(r.feature))}</a><span>/</span><b>${tx.restore}</b></nav><span class=right>${esc(date)}</span></div></div><main class=detail>")
    val verdict = when (rs.status) {
        "PASSED" -> chip(Site.Kind.PASSED, "PASSED")
        "FAILED" -> chip(Site.Kind.FAILED, tx.restoreFailed)
        else -> chip(Site.Kind.SETUP, tx.restoreNotTried)
    }
    sb.append("<header><div class=row><h1>${tx.restore.replaceFirstChar { it.uppercase() }}</h1>$verdict<span class=right>${esc(hm(r.startedAt))}${if (tried) " · ${"%.1fs".format(rs.durationMs / 1000.0)}" else ""}</span></div>")
    sb.append("<p class=desc>${tx.comesBack.replaceFirstChar { it.uppercase() }}.</p>")
    sb.append("<div class=row><span class=right><span class=dim>${esc(r.source ?: ".simul/scenarios/${r.file}")}</span></span></div></header>")

    // Two columns, as a scenario's page has: what happened down the left — the way in, the kill, the check — and the
    // recording on the right from the top, since it plays all three.
    sb.append("<div class=cols${if (tried) " data-scope" else ""}><section class=\"steps linked\">")
    // ---- the way in: where the app was when it was killed
    val address = r.setup?.entry?.let { "<code class=e>${addr(it)}</code>" } ?: ""
    val moves = r.steps.filterNot { verifies(it.text) }
    val how = if (moves.isEmpty()) "$address ${tx.opensDirectly}" else tx.openThen(address, moves.joinToString(" / ") { stepText(it.text) })
    sb.append("<a class=\"csrc plain\" href=\"${attr(u + pageOf(r))}\"><span class=cgt>${tx.entry}</span><span class=csm><span class=csp>${icon("PASSED")}<b>${esc(pathName(r.feature))}</b>${row.mode?.let { " · ${esc(it)}" } ?: ""}</span>")
    sb.append("<span class=css>$how</span></span><span class=cgo>${tx.entrySteps} →</span></a>")
    connector(sb, "")
    // ---- the kill: the runner's, not a step of any scenario
    sb.append("<div class=\"csrc plain\"><span class=cgt>${tx.processKill}</span><span class=csm><span class=csp>${if (tried) "" else icon("NONE")}${tx.processKillLine}</span>")
    sb.append("<span class=css><code>adb shell am kill</code> · ${tx.processKillNote}</span>")
    if (!tried) sb.append("<span class=reason>${tx.restoreNotTried}${rs.reason?.let { " — ${esc(it)}" } ?: ""}</span>")
    sb.append("</span></div>")
    connector(sb, tx.reopenFromRecents, dashed = !tried)
    // ---- the check: is this screen back
    sb.append("<h2>${tx.kindRestore}</h2>")
    stepRows(sb, t, listOf(step), cardsOf(t), interactive = tried)
    sb.append("</section>")
    if (tried) {
        sb.append("<aside class=replay><h2>REPLAY · ${esc(hm(r.startedAt))}</h2>")
        // The recording is the way in's whole run and is played whole: the way in, the app sent home and killed, the
        // screen it came back on — the bar has the way in's steps ahead of the check's, and the check's row seeks to
        // its own. Without a recording there is one frame to show here, the one the app came back on.
        player(sb, t, if (video != null) t.steps else listOf(step), video, frames, footer = "<div class=dim>${if (video != null) tx.hintPlay else tx.hintStill}</div>")
        sb.append("</aside>")
    }
    sb.append("</div>")
    sb.append("<script>const STEPS=").append(stepsJson(t, frames)).append(";const T=").append(playerText()).append(";").append(SiteAssets.PLAYER_JS).append("</script>")
    sb.append("</main><footer class=dim>generated by simul $AGENT_VERSION</footer></body></html>\n")
    return sb.toString()
}

/**
 * [r] with its restore check ([ResultJson.Restore]) as one more step after its own, so the check's page ([renderRestore])
 * draws it with what draws a step: a row that plays its stretch of the recording — the app sent home, killed,
 * brought back — and, failed, opens on what was expected and what was there. It is marked ([ResultJson.Restore.STEP_MODE])
 * and the row has no number: the scenario's author did not write it. Not tried, it is a row that did not run.
 */
internal fun SiteKit.withRestore(r: ResultJson.Result): ResultJson.Result {
    val rs = r.restore ?: return r
    val did = ResultJson.Action(tx.restoreDid, null, rs.startedMs, rs.videoMs)
    return r.copy(steps = r.steps + ResultJson.Step(
        n = (r.steps.maxOfOrNull { it.n } ?: 0) + 1,
        text = tx.comesBack.replaceFirstChar { it.uppercase() },
        criterion = null,
        status = when (rs.status) { "PASSED", "FAILED" -> rs.status; else -> "SKIPPED" },
        mode = ResultJson.Restore.STEP_MODE,
        reason = if (rs.failed) tx.didNotComeBack(rs.missing) else rs.reason,
        startedMs = rs.startedMs, durationMs = rs.durationMs, videoMs = rs.videoMs,
        expected = rs.expected, found = rs.expected - rs.missing.toSet(),
        screenshot = rs.screenshot, layout = null,
        actions = if (rs.status == ResultJson.Restore.NOT_TRIED) emptyList() else listOf(did),
        screen = rs.screen,
    ))
}

/**
 * `PASSED · 구간 2/2` and, beside it, `변경 확인 1/1`: a scenario whose checks on other screens are read apart
 * ([apart]) says how it went on its own screen and how many of those places showed the change — a failure that
 * is only theirs is said on their chip. Any other scenario says [whole], as it always did.
 */
private fun SiteKit.verdictChips(row: Site.Row, r: ResultJson.Result, whole: String): String {
    val away = row.checks.filter { apart(row, it) }
    if (away.isEmpty() || r !== row.timeline) return chip(row.kind, whole)
    val own = row.checks - away.toSet()
    val failedAway = away.count { it.status == "FAILED" }
    val seen = "${tx.changes} ${away.count { it.status == "PASSED" }}/${away.size}"
    val ownFailed = own.any { it.status == "FAILED" }
    val here = when {
        ownFailed || r.status !in setOf("PASSED", "FAILED") -> chip(row.kind, whole)
        else -> chip(Site.Kind.PASSED, "${if (failedAway == 0) "PASSED · " else ""}${tx.sections} ${own.count { it.status == "PASSED" }}/${own.size}")
    }
    return here + when {
        failedAway > 0 -> chip(Site.Kind.FAILED, (if (ownFailed) "" else "FAILED · ") + seen)
        away.all { it.status == "PASSED" } -> "<span class=\"chip chgc\">${esc(seen)}</span>"
        else -> chip(Site.Kind.SETUP, seen)
    }
}

/** The arrow between two blocks of a page that reads a change and its checks apart: what comes next, and why ([label]). */
private fun connector(sb: StringBuilder, label: String, dashed: Boolean = false) {
    sb.append("<div class=\"conn${if (dashed) " dashed" else ""}\" aria-hidden=${if (label.isEmpty()) "true" else "false"}><span>$label</span></div>")
}

/** A check's name as its line and its page read it: the place and, set apart, what is looked at there — `프로필 › 좋아요 › 좋아한 인물 › <b>새 좋아요</b>`. */
private fun SiteKit.checkName(row: Site.Row, c: Site.Check): Pair<String?, String> {
    val name = c.name ?: row.title
    if (c.handed) return name.substringBeforeLast(" › ", "").ifEmpty { null } to name.substringAfterLast(" › ")
    val own = tree[Mentions.norm(row.result.feature)]
    return c.mentions.firstNotNullOfOrNull { m -> tree[m]?.takeIf { it !== own } }?.let { pathName(it.feature) } to name
}

/**
 * 변경 확인 on the page of the scenario that makes the change: the checks it left on other screens at this point
 * of its flow, a line each — the place, what was seen there and what it was handed, whether it passed — and a
 * link to that check's own page, where its steps and its part of the video are. Their steps are not read here.
 */
private fun SiteKit.checkRows(sb: StringBuilder, row: Site.Row, r: ResultJson.Result, block: List<ResultJson.Section>) {
    val failed = block.count { it.status == "FAILED" }
    sb.append("<section class=\"blk chg ckb\" id=chk-${r.sections.indexOf(block[0])}><h3><span class=cgt>${tx.changes}</span><span class=hn>${block.size}${if (failed > 0) " · <b class=bad>${tx.failed} $failed</b>" else ""}</span><span class=ckh>${tx.seenElsewhere}</span></h3><div class=\"ways ckr\">")
    for (sec in block) {
        val c = checkAt(row, r, sec) ?: continue
        val (place, what) = checkName(row, c)
        val steps = r.steps.filter { it.n in sec.from..sec.to }
        val took = if (sec.status == "SKIPPED") tx.notRun else "%.1fs".format(steps.sumOf { it.durationMs } / 1000.0)
        val given = c.given.entries.joinToString("") { (k, v) -> "<span class=cgv>${esc(k)} ${esc(v)}</span>" }
        sb.append("<a class=\"ckw ${cls(sec.status)}\" href=\"${attr(up(r.feature) + checkPageOf(r, r.sections.indexOf(sec)))}\">${icon(sec.status)}<span class=ckm><span class=ckp>${place?.let { "${esc(it)} › " } ?: ""}<b>${esc(what)}</b></span>")
        sb.append("<span class=cks>${esc(plain(c.description))}$given</span>")
        if (sec.status == "FAILED") whyNot(row, c)?.let { sb.append("<span class=reason>${esc(it)}</span>") }
        sb.append("</span><span class=cgo>${esc(took)} →</span></a>")
    }
    sb.append("</div></section>")
}

/**
 * The page of a check read apart from its scenario ([apart]): the change it came to see first — the section of
 * the scenario that made it, what that section says and what it handed over, a link to the scenario — then, after
 * it, the check as a scenario of its own place: how it started, its steps, and its part of the run's recording.
 * A check the change's failure kept from running says so, with the steps it would have done.
 */
private fun SiteKit.renderCheck(row: Site.Row, t: ResultJson.Result, section: Int, c: Site.Check, app: String, date: String, video: String?, thumbs: Map<Int, String>, filmAt: Int?, film: List<Frame>): String {
    val r = row.result
    val sec = t.sections[section]
    val u = up(r.feature)
    val steps = t.steps.filter { it.n in sec.from..sec.to }
    val ran = sec.status != "SKIPPED"
    val (place, what) = checkName(row, c)
    val placeFeature = if (c.handed) sec.file?.substringBeforeLast('/', "")?.takeIf { it.isNotEmpty() } else c.mentions.firstOrNull { tree[it] != null && tree[it] !== tree[Mentions.norm(r.feature)] }
    val placeLink = placeFeature?.let { f -> tree[Mentions.norm(f)]?.let { "<a href=\"${attr(u + screenHref(it.feature))}\">${esc(place ?: pathName(it.feature))}</a>" } } ?: place?.let { "<span>${esc(it)}</span>" }
    val sb = StringBuilder()
    head(sb, what, u)
    sb.append("<div class=topbar><div class=inner><span class=brand>simul</span><nav class=crumbs><a href=\"${u}index.html\">${esc(app)}</a><span>/</span>${placeLink?.let { "$it<span>/</span>" } ?: ""}<b>${esc(what)}</b></nav><span class=right>${esc(date)}</span></div></div><main class=detail>")
    val verdict = when (sec.status) {
        "PASSED" -> chip(Site.Kind.PASSED, "PASSED · ${steps.count { it.status == "PASSED" }}/${steps.size}")
        "FAILED" -> chip(Site.Kind.FAILED, "FAILED · ${steps.firstOrNull { it.status == "FAILED" }?.let { "${noOf(t, it)}/${steps.size}" } ?: "${steps.size}"}")
        else -> chip(Site.Kind.SETUP, tx.notRun)
    }
    sb.append("<header><div class=row><h1>${esc(what)}</h1>$verdict<span class=right>${esc(hm(t.startedAt))}${if (ran) " · ${"%.1fs".format(steps.sumOf { it.durationMs } / 1000.0)}" else ""}</span></div>")
    if (c.description.isNotEmpty()) sb.append("<p class=desc>${esc(plain(c.description))}</p>")
    sb.append("<div class=row><span class=right><span class=dim>${esc(if (sec.file != null) sec.source ?: ".simul/scenarios/${sec.file}" else r.source ?: ".simul/scenarios/${r.file}")}</span></span></div></header>")

    // ---- the change, then the check
    sb.append("<div class=linked>")
    val change = row.checks.take(row.checks.indexOf(c).coerceAtLeast(0)).lastOrNull { !apart(row, it) && it.title != null }
    val changeStatus = change?.status ?: if (ran) "PASSED" else "FAILED"
    val at = change?.let { sectionAt(row, it) }?.let { "#sec-$it" } ?: ""
    val given = c.given.entries.joinToString("") { (k, v) -> "<span class=cgv>${esc(k)} ${esc(v)}</span>" }
    sb.append("<a class=\"csrc ${cls(changeStatus)}\" href=\"${attr(u + pageOf(r) + at)}\"><span class=cgt>${tx.change}</span><span class=csm><span class=csp>${icon(changeStatus)}${esc(pathName(r.feature))} › ${change?.title?.let { "${esc(row.title)} › <b>${esc(it)}</b>" } ?: "<b>${esc(row.title)}</b>"}</span>")
    sb.append("<span class=css>${esc(plain(change?.description?.takeIf { it.isNotEmpty() } ?: t.description))}$given</span></span><span class=cgo>${tx.changeScenario} →</span></a>")
    connector(sb, if (ran) startOf(t, sec) else tx.notRunAfterFailure, dashed = !ran)
    sb.append("<div class=cols${if (ran) " data-scope" else ""}><section class=steps><h2>STEPS</h2>")
    stepRows(sb, t, steps, cardsOf(t), interactive = ran, filmAt = filmAt, film = film)
    sb.append("</section>")
    if (ran) {
        sb.append("<aside class=replay><h2>REPLAY · ${esc(hm(t.startedAt))}</h2>")
        player(sb, t, steps, video, thumbs, clip = true, footer = "<div class=dim>${if (video != null) tx.hintPlay else tx.hintStill}</div>")
        sb.append("</aside>")
    }
    sb.append("</div></div>")
    sb.append("<script>const STEPS=").append(stepsJson(t, thumbs)).append(";const T=").append(playerText()).append(";").append(SiteAssets.PLAYER_JS).append("</script>")
    sb.append("</main><footer class=dim>generated by simul $AGENT_VERSION</footer></body></html>\n")
    return sb.toString()
}

/** What the players of a page play: the run's mp4 (null without a recording — then each step's frame, [thumbs]). */
private class Players(val video: String?, val thumbs: Map<Int, String>)

/**
 * The sections of a run as one line, in the order they ran — a scenario's sections are one flow, each building
 * on what the one before it changed, so where it stopped and what did not run after that is read here before
 * any block is: `준비 → 1 평가 2.4s → 2 평가 뒤 활동 탭 → …`. Each links to its block below. With a recording
 * ([playable]) a button plays them through — each section's part of the video in its own block, one after the
 * other, the page following — as the one flow they are.
 */
private fun SiteKit.flowStrip(sb: StringBuilder, r: ResultJson.Result, playable: Boolean, row: Site.Row? = null) {
    if (r.sections.size < 2) return
    var order = 0
    sb.append("<nav class=flow aria-label=\"${tx.sectionFlow}\">")
    // the checks it left on other screens, one after the other, are one chip: they are read on pages of their own
    val away = if (row == null) emptySet() else r.sections.filter { sec -> checkAt(row, r, sec)?.let { apart(row, it) } == true }.toSet()
    r.sections.forEachIndexed { i, sec ->
        if (sec in away) {
            if (r.sections.getOrNull(i - 1) in away) return@forEachIndexed
            val block = r.sections.drop(i).takeWhile { it in away }
            val failed = block.count { it.status == "FAILED" }
            if (i > 0) sb.append("<i>→</i>")
            sb.append("<a class=\"chg${if (failed > 0) " failed" else ""}\" href=\"#chk-$i\">${tx.changes} <b>${block.size}</b>${if (failed > 0) " · ${tx.failed} $failed" else ""}</a>")
            return@forEachIndexed
        }
        if (i > 0) sb.append("<i>→</i>")
        val took = if (sec.status == "SKIPPED") "" else "<span>${"%.1fs".format(r.steps.filter { it.n in sec.from..sec.to }.sumOf { it.durationMs } / 1000.0)}</span>"
        sb.append("<a class=\"${cls(sec.status)}${if (sec.preparation) " prep" else ""}\" href=\"#sec-$i\">${if (sec.preparation) "" else "<b>${++order}</b>"}${esc(sec.name)}$took</a>")
    }
    if (playable) sb.append("<button type=button class=\"btn chain\">${tx.playThrough}</button>")
    sb.append("</nav>")
}

/**
 * Where a section started, as the runner does it: the first at the scenario's way in; every one after it with
 * the app stopped and opened again there — what the sections before it changed is kept, the screen they ended
 * on is not; one with a `setup:` of its own at its place and as its account.
 */
private fun SiteKit.startOf(r: ResultJson.Result, sec: ResultJson.Section): String {
    val where = sec.deeplink?.let { "<code class=e>${esc(it)}</code>" } ?: sec.entry?.let { tx.entryOf(esc(leaf(it))) }
        ?: r.setup?.via?.let { tx.entryOf(esc(leaf(it))) } ?: r.setup?.deeplink?.let { "<code class=e>${esc(it)}</code>" } ?: tx.firstScreen
    val account = sec.appState?.let { " · ${tx.asAccount(esc(it))}" } ?: ""
    return if (sec === r.tests.firstOrNull()) tx.startsFrom(where) + account
    else tx.reopensFrom(where) + account + if (sec.appState == null) tx.keepsChanges else ""
}

/**
 * The steps of a run. A scenario with sections gets one block per section, in the order they ran: its number
 * in that order, title, status, how long, its prose, then its steps numbered as the scenario numbers them.
 * The preparation (`setup: ensure`) stands ahead of them unnumbered — it tests nothing — with what the model found or
 * did, folded when there was nothing to do. A section an earlier failure kept from running is folded too.
 */
private fun SiteKit.timeline(sb: StringBuilder, r: ResultJson.Result, interactive: Boolean = true, filmAt: Int? = null, film: List<Frame> = emptyList(), players: Players? = null, row: Site.Row? = null) {
    // the folded replay under a failed recording has no row for the launch: what only looked ahead of its first step is a row there
    val cards = if (interactive) cardsOf(r) else cardsOf(r, launchRow = false)
    fun rows(steps: List<ResultJson.Step>, prep: Boolean = false) = stepRows(sb, r, steps, cards, interactive, filmAt, film, prep)
    if (r.sections.isEmpty()) { rows(r.steps); return }
    var order = 0
    // With players every section is a block of the page's full width, one under the other: its steps with the
    // room to read them — the Firebase events under a step are long lines — and its video beside them. Side by
    // side, three or four to a row, the events could not be read (nate, 2026-11-18).
    // The checks the scenario left on other screens ([apart]) are not blocks of its page: where they ran there is
    // a line each, with a link to the check's own page (nate, 2026-12-07) — the change is read here, what it left
    // elsewhere there. The blocks are then joined by arrows that say what comes next, in the order they ran.
    val away = if (row == null || players == null) emptySet() else r.sections.filter { sec -> checkAt(row, r, sec)?.let { apart(row, it) } == true }.toSet()
    val blocks = buildList<List<ResultJson.Section>> {
        for (sec in r.sections) if (sec in away && lastOrNull()?.first() in away) set(lastIndex, last() + sec) else add(listOf(sec))
    }
    if (players != null) sb.append("<div class=\"secgrid${if (away.isNotEmpty()) " linked" else ""}\">")
    blocks.forEachIndexed { b, block ->
        val sec = block[0]
        if (away.isNotEmpty() && b > 0) {
            val before = blocks[b - 1]
            connector(sb, when {
                sec in away -> tx.showsElsewhere
                before[0] in away && sec.status != "SKIPPED" -> if (before.any { it.status == "FAILED" }) tx.afterFailedCheck else tx.afterChecks
                else -> ""
            })
        }
        if (sec in away) { checkRows(sb, row!!, r, block); return@forEachIndexed }
        val steps = r.steps.filter { it.n in sec.from..sec.to }
        val ran = sec.status != "SKIPPED"
        val did = steps.sumOf { it.actions.size }
        val (kind, label) = when {
            sec.status == "FAILED" -> Site.Kind.FAILED to if (sec.preparation) tx.preparationFailed else tx.failed
            !ran -> Site.Kind.SETUP to tx.notRun
            sec.preparation -> Site.Kind.SETUP to tx.prepared
            else -> Site.Kind.PASSED to tx.passed
        }
        val took = "%.1fs".format(steps.sumOf { it.durationMs } / 1000.0)
        val open = ran && !(sec.preparation && sec.status == "PASSED" && did == 0)
        sb.append("<details class=\"sec ${cls(sec.status)}${if (sec.preparation) " prep" else ""}\"${if (players != null) " id=sec-${r.sections.indexOf(sec)} data-scope" else ""}${if (open) " open" else ""}><summary>")
        sb.append("<span class=ord>${if (sec.preparation) "⚙" else (++order).toString()}</span><span class=stitle>${esc(secName(sec))}</span>${chip(kind, label)}")
        sb.append("<span class=sinfo>" + when {
            !ran -> tx.notRunAfterFailure
            sec.preparation -> "${tx.modelPrepared} · ${if (did == 0) tx.nothingDone else tx.nActions(did)} · $took"
            else -> "${tx.nSteps(steps.size)} · $took"
        } + "</span></summary><div class=sbody>")
        // the section's own player with its steps; a section that did not run has nothing to play. Its sentence
        // heads the steps, not the block: beside the player it does not push the video down
        val playing = players?.takeIf { ran }
        if (playing != null) sb.append("<div class=scols><div class=ssteps>")
        if (sec.description.isNotEmpty()) sb.append("<p class=sdesc>${esc(plain(sec.description))}</p>")
        if (ran && !sec.preparation) sb.append("<div class=sfrom>${startOf(r, sec)}</div>")
        if (sec.preparation) sb.append("<div class=snote>${tx.preparationNote}</div>")
        rows(steps, prep = sec.preparation)
        if (playing != null) {
            sb.append("</div>")
            player(sb, r, steps, playing.video, playing.thumbs, clip = true)
            sb.append("</div>")
        }
        sb.append("</div></details>")
    }
    if (players != null) sb.append("</div>")
}
