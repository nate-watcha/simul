package dev.nate.uiagent.cli

import dev.nate.uiagent.cli.SiteFiles.RecordFrames
import dev.nate.uiagent.humanDuration
import java.io.File

private const val SCREEN_LINES_UNDER_SUMMARY_OF_FAILED_RECORDING = 12

internal fun SiteKit.renderDetail(run: Site.Run, row: Site.Row, all: List<Site.Row>, out: File, opts: SitePages.Options, recordFrames: RecordFrames): File {
    val r = row.result
    val failedRecording = row.recordTimeline
    val t = row.timeline
    val app = opts.appName ?: run.app ?: "app"
    val replayVideo = SiteFiles.copyVideo(r, out)
    val playback =
        if (failedRecording != null) Playback(SiteFiles.recordVideo(failedRecording, out), recordFrames.steps)
        else Playback(replayVideo, SiteFiles.copyStepFrames(r, out, opts))
    val film = ActionFilm(failedRecording?.failedStep, recordFrames.actions)
    val toRoot = pathToRoot(r.feature)
    val sb = StringBuilder()
    head(sb, r.title)
    crumbsBar(sb, toRoot, app, "<a href=\"${attr(toRoot + scenarioHref(r))}\">${esc(pathName(r.feature))}</a><span>/</span><b>${esc(r.name)}</b>", run.date)
    sb.append("<main class=detail>")
    detailHeader(sb, row, all, toRoot)
    if (t.sections.isEmpty()) stepsBesideOnePlayer(sb, row, playback, film, toRoot) else sectionsEachWithItsPlayer(sb, row, playback, film)
    if (failedRecording != null) replayOfCommittedTrace(sb, row, replayVideo)
    playerScriptAndFoot(sb, t, playback.frameByStep)
    val file = SitePages.pageFile(out, r)
    file.parentFile?.mkdirs()
    file.writeText(sb.toString())

    t.sections.forEachIndexed { i, sec ->
        val check = checkOfSection(row, t, sec)?.takeIf { hasOwnPage(row, it) } ?: return@forEachIndexed
        File(out, checkPageOf(r, i)).writeText(renderCheck(row, i, check, app, run.date, playback, film))
    }
    if (failedRecording == null) r.restore?.let { File(out, restorePageOf(r)).writeText(renderRestore(row, it, app, run.date, playback)) }
    return file
}

private fun SiteKit.detailHeader(sb: StringBuilder, row: Site.Row, all: List<Site.Row>, toRoot: String) {
    val r = row.result
    val failedRecording = row.recordTimeline
    val t = row.timeline
    sb.append("<header><div class=row><h1>${esc(r.title)}</h1>")
    if (failedRecording != null) {
        val stoppedAt = failedRecording.failedStepOf?.let { position(failedRecording, it) } ?: "${failedRecording.failedStep ?: failedRecording.steps.size}/${failedRecording.steps.size}"
        sb.append(chip(Site.Kind.FAILED, "${tx.recordFailed} · $stoppedAt"))
    } else {
        sb.append(verdictChips(row, r, verdict(r)))
        if (row.recordFailed) sb.append(chip(Site.Kind.FAILED, tx.recordFailed))
    }
    sb.append("<span class=right>${avatar(r.owner)}${if (r.owner != null) " · " else ""}${esc(hourMinute(t.startedAt))} · ${esc(humanDuration(t.durationMs))}</span></div>")
    if (r.description.isNotEmpty()) sb.append("<p class=desc>${esc(withoutMentionMarks(r.description))}</p>")
    if (failedRecording != null) {
        val why = failedRecording.failedStepOf?.reason?.let { " · ${esc(it)}" } ?: ""
        sb.append("<div class=reason>${tx.llmRecording} ${esc(hourMinute(failedRecording.startedAt))} · ${esc(humanDuration(failedRecording.durationMs))} — ${esc(stoppedAt(failedRecording))}$why${tx.timelineBelow}</div>")
    } else {
        r.recordedOnOtherOs?.let { sb.append("<div class=osnote>${tx.osNote(esc(it), esc(r.os ?: ""))}</div>") }
        row.record?.let { recordingSummary(sb, row, it) }
    }
    sb.append("<div class=row>")
    val runsOfThisFile = all.filter { it.result.feature == r.feature && it.result.name == r.name }
    if (runsOfThisFile.size > 1 || r.state != null) {
        sb.append("<span class=tabs role=tablist>")
        for (run in runsOfThisFile) sb.append("<a role=tab aria-selected=\"${run.id == r.id}\" href=\"${attr(toRoot + pageOf(run.result))}\"><i class=\"dot ${run.kind.cls}\"></i>${esc(run.runLabel ?: run.result.state ?: "default")}</a>")
        sb.append("</span>")
    }
    sb.append("<span class=right><span class=dim>${esc(sourceOf(r))}</span></span></div></header>")
}

private fun SiteKit.recordingSummary(sb: StringBuilder, row: Site.Row, recording: ScenarioOutcome) {
    val whatIsBelow = when {
        !row.recordFailed -> tx.replayOfThatBelow
        row.replayed -> tx.committedReplayBelow
        else -> " — ${tx.notReplayedNoTrace}"
    }
    sb.append("<div class=\"${if (row.recordFailed) "reason" else "dim"}\">${tx.llmRecording}: ${esc(row.recordFailure ?: "${recording.status} · ${humanDuration(recording.durationMs)}")}$whatIsBelow</div>")
    val stepItGaveUpOn = recording.failedStep?.takeIf { row.recordFailed } ?: return
    sb.append("<div class=\"step failed static\"><div class=line><span class=icon>✕</span><div class=text><div class=mono><span class=n>${tx.rec} ${stepItGaveUpOn.index}.</span> ${stepText(stepItGaveUpOn.text)}</div><div class=meta>${esc(stepItGaveUpOn.reason ?: "failed")}</div></div></div>")
    if (stepItGaveUpOn.screen.isNotEmpty()) {
        val screen = screenLines(stepItGaveUpOn.screen, SCREEN_LINES_UNDER_SUMMARY_OF_FAILED_RECORDING).joinToString("<br>")
        sb.append("<div class=fail><div><h4>${tx.screenThen}</h4><div class=mono>$screen</div></div></div>")
    }
    sb.append("</div>")
}

private fun SiteKit.stepsBesideOnePlayer(sb: StringBuilder, row: Site.Row, playback: Playback, film: ActionFilm, toRoot: String) {
    val r = row.result
    val t = row.timeline
    val isFailedRecording = row.recordTimeline != null
    val download = playback.video?.let { "<div class=btns><a class=btn href=\"${attr(it)}\" download>${tx.downloadMp4}</a></div>" } ?: ""
    sb.append("<div class=cols data-scope><section class=steps><h2>${stepsHeading(isFailedRecording)}</h2>")
    if (t.steps.isEmpty()) sb.append("<p class=dim>${tx.noReplay} — ${esc(t.reason ?: t.status)}</p>")
    launchRow(sb, t)
    stepRows(sb, t, t.steps, cardsOf(t), film = film)
    sb.append("</section><aside class=replay><h2>${if (isFailedRecording) tx.recHeading else "REPLAY"} · ${esc(hourMinute(t.startedAt))}</h2>")
    player(sb, t, t.steps, playback, footer = "<div class=dim>${clickHint(playback)}</div>$download")
    sb.append("</aside></div>")
    if (!isFailedRecording) r.restore?.let { restoreCheckLink(sb, r, it, toRoot) }
}

private fun SiteKit.stepsHeading(isFailedRecording: Boolean) = if (isFailedRecording) tx.todaysRecording else "STEPS"

private fun SiteKit.restoreCheckLink(sb: StringBuilder, r: ResultJson.Result, restore: ResultJson.Restore, toRoot: String) {
    val status = restore.checkStatus
    val tried = status != Site.NEVER_RAN
    sb.append("<section class=\"blk ckb\"><h3>${tx.restore}</h3><div class=\"ways ckr\"><a class=\"ckw ${cls(status)}\" href=\"${attr(toRoot + restorePageOf(r))}\">${icon(status)}<span class=ckm><span class=cks>$comesBackSentence</span>")
    if (restore.failed) sb.append("<span class=reason>${esc(tx.didNotComeBack(restore.missing))}</span>")
    else if (!tried) sb.append("<span class=cks>${restoreNotTried(restore.reason)}</span>")
    sb.append("</span><span class=cgo>${if (tried) seconds(restore.durationMs) + " " else ""}→</span></a></div></section>")
}

private fun SiteKit.sectionsEachWithItsPlayer(sb: StringBuilder, row: Site.Row, playback: Playback, film: ActionFilm) {
    val t = row.timeline
    val video = playback.video
    sb.append("<section class=\"steps grouped\"><h2>${stepsHeading(row.recordTimeline != null)}<span class=hint>${tx.perSectionVideo} · ${clickHint(playback)}</span></h2>")
    flowStrip(sb, t, row, playable = video != null)
    launchRow(sb, t)
    sectionBlocks(sb, t, cardsOf(t), interactive = true, film, SectionPlayers(row, playback))
    if (video != null) sb.append("<div class=whole><span class=dim>${tx.oneVideoFile}</span><a class=btn href=\"${attr(video)}\" download>${tx.downloadWholeMp4}</a></div>")
    sb.append("</section>")
}

private fun SiteKit.replayOfCommittedTrace(sb: StringBuilder, row: Site.Row, replayVideo: String?) {
    val r = row.result
    if (!row.replayed) {
        sb.append("<p class=dim>${tx.notReplayedNoTrace} — ${esc(r.reason ?: "no trace")}</p>")
        return
    }
    sb.append("<details class=replaysec><summary>${tx.replayOfCommitted} · ${esc(verdict(r))}<span class=dim>${tx.apartFromToday}</span></summary><div class=steps>")
    val cardsWithoutLaunchRow = cardsOf(r, pageDrawsLaunchRow = false)
    if (r.sections.isEmpty()) stepRows(sb, r, r.steps, cardsWithoutLaunchRow, interactive = false)
    else sectionBlocks(sb, r, cardsWithoutLaunchRow, interactive = false, ActionFilm.NONE, players = null)
    if (replayVideo != null) sb.append("<div class=btns><a class=btn href=\"${attr(replayVideo)}\" download>${tx.downloadReplayMp4}</a></div>")
    sb.append("</div></details>")
}

private fun SiteKit.renderRestore(row: Site.Row, restore: ResultJson.Restore, app: String, date: String, wayInPlayback: Playback): String {
    val r = row.result
    val t = withRestoreCheckAsLastStep(r, restore)
    val checkStep = t.steps.last()
    val tried = restore.status != ResultJson.Restore.NOT_TRIED
    val toRoot = pathToRoot(r.feature)
    val featureDir = if (r.feature.isEmpty()) "" else "${r.feature}/"
    val frameItCameBackOn = SiteFiles.restoreFrame(r)?.removePrefix(featureDir)
    val playback = Playback(wayInPlayback.video, frameItCameBackOn?.let { wayInPlayback.frameByStep + (checkStep.n to it) } ?: wayInPlayback.frameByStep)
    val verdict = when (restore.status) {
        "PASSED" -> chip(Site.Kind.PASSED, "PASSED")
        "FAILED" -> chip(Site.Kind.FAILED, tx.restoreFailed)
        else -> chip(Site.Kind.NOT_RUN, tx.restoreNotTried)
    }
    val sb = StringBuilder()
    head(sb, tx.restore)
    crumbsBar(sb, toRoot, app, "<a href=\"${attr(toRoot + scenarioHref(r))}\">${esc(pathName(r.feature))}</a><span>/</span><b>${tx.restore}</b>", date)
    sb.append("<main class=detail>")
    sb.append("<header><div class=row><h1>${tx.restore.replaceFirstChar { it.uppercase() }}</h1>$verdict<span class=right>${esc(hourMinute(r.startedAt))}${if (tried) " · ${seconds(restore.durationMs)}" else ""}</span></div>")
    sb.append("<p class=desc>$comesBackSentence.</p>")
    sb.append("<div class=row><span class=right><span class=dim>${esc(sourceOf(r))}</span></span></div></header>")

    sb.append("<div class=cols${if (tried) " data-scope" else ""}><section class=\"steps linked\">")
    val stepsThatMove = r.steps.filterNot { verifies(it.text) }
    val howTheWayInOpens =
        if (stepsThatMove.isEmpty()) "${entryAddressCode(r)} ${tx.opensDirectly}"
        else tx.openThen(entryAddressCode(r), stepsThatMove.joinToString(" / ") { stepText(it.text) })
    sb.append("<a class=\"csrc plain\" href=\"${attr(toRoot + pageOf(r))}\"><span class=cgt>${tx.entry}</span><span class=csm><span class=csp>${icon("PASSED")}<b>${esc(pathName(r.feature))}</b>${row.mode?.let { " · ${esc(it)}" } ?: ""}</span>")
    sb.append("<span class=css>$howTheWayInOpens</span></span><span class=cgo>${tx.entrySteps} →</span></a>")
    connector(sb, "")
    sb.append("<div class=\"csrc plain\"><span class=cgt>${tx.processKill}</span><span class=csm><span class=csp>${if (tried) "" else icon(Site.NEVER_RAN)}${tx.processKillLine}</span>")
    sb.append("<span class=css><code>adb shell am kill</code> · ${tx.processKillNote}</span>")
    if (!tried) sb.append("<span class=reason>${restoreNotTried(restore.reason)}</span>")
    sb.append("</span></div>")
    connector(sb, tx.reopenFromRecents, dashed = !tried)
    sb.append("<h2>${tx.kindRestore}</h2>")
    stepRows(sb, t, listOf(checkStep), cardsOf(t), interactive = tried)
    sb.append("</section>")
    if (tried) {
        val wholeRecordingOrTheOneFrame = if (playback.video != null) t.steps else listOf(checkStep)
        sb.append("<aside class=replay><h2>REPLAY · ${esc(hourMinute(r.startedAt))}</h2>")
        player(sb, t, wholeRecordingOrTheOneFrame, playback, footer = "<div class=dim>${clickHint(playback)}</div>")
        sb.append("</aside>")
    }
    sb.append("</div>")
    playerScriptAndFoot(sb, t, playback.frameByStep)
    return sb.toString()
}

private fun SiteKit.withRestoreCheckAsLastStep(r: ResultJson.Result, restore: ResultJson.Restore): ResultJson.Result {
    val tried = restore.status != ResultJson.Restore.NOT_TRIED
    val whatTheRunnerDid = ResultJson.Action(tx.restoreDid, null, restore.startedMs, restore.videoMs)
    return r.copy(steps = r.steps + ResultJson.Step(
        n = (r.steps.maxOfOrNull { it.n } ?: 0) + 1,
        text = comesBackSentence,
        criterion = null,
        status = when (restore.status) { "PASSED", "FAILED" -> restore.status; else -> "SKIPPED" },
        mode = ResultJson.Restore.STEP_MODE,
        reason = if (restore.failed) tx.didNotComeBack(restore.missing) else restore.reason,
        startedMs = restore.startedMs, durationMs = restore.durationMs, videoMs = restore.videoMs,
        expected = restore.expected, found = restore.expected - restore.missing.toSet(),
        screenshot = restore.screenshot, layout = null,
        actions = if (tried) listOf(whatTheRunnerDid) else emptyList(),
        screen = restore.screen,
    ))
}

private fun SiteKit.verdictChips(row: Site.Row, r: ResultJson.Result, wholeVerdict: String): String {
    val onOwnPages = row.checks.filter { hasOwnPage(row, it) }
    if (onOwnPages.isEmpty() || r !== row.timeline) return chip(row.kind, wholeVerdict)
    val onThisPage = row.checks - onOwnPages.toSet()
    val failedOnOwnPages = onOwnPages.count { it.status == "FAILED" }
    val changesSeen = "${tx.changes} ${onOwnPages.count { it.status == "PASSED" }}/${onOwnPages.size}"
    val failedOnThisPage = onThisPage.any { it.status == "FAILED" }
    val onThisPageChip = when {
        failedOnThisPage || r.status !in setOf("PASSED", "FAILED") -> chip(row.kind, wholeVerdict)
        else -> chip(Site.Kind.PASSED, "${if (failedOnOwnPages == 0) "PASSED · " else ""}${tx.sections} ${onThisPage.count { it.status == "PASSED" }}/${onThisPage.size}")
    }
    return onThisPageChip + when {
        failedOnOwnPages > 0 -> chip(Site.Kind.FAILED, (if (failedOnThisPage) "" else "FAILED · ") + changesSeen)
        onOwnPages.all { it.status == "PASSED" } -> "<span class=\"chip chgc\">${esc(changesSeen)}</span>"
        else -> chip(Site.Kind.NOT_RUN, changesSeen)
    }
}

private fun connector(sb: StringBuilder, whatComesNext: String, dashed: Boolean = false) {
    sb.append("<div class=\"conn${if (dashed) " dashed" else ""}\" aria-hidden=${if (whatComesNext.isEmpty()) "true" else "false"}><span>$whatComesNext</span></div>")
}

private fun SiteKit.placeAndNameOf(row: Site.Row, c: Site.Check): Pair<String?, String> {
    val name = c.name ?: row.title
    if (c.handed) return name.substringBeforeLast(" › ", "").ifEmpty { null } to name.substringAfterLast(" › ")
    return otherScreenOf(row, c)?.let { pathName(it.feature) } to name
}

private fun tookSeconds(steps: List<ResultJson.Step>) = seconds(steps.sumOf { it.durationMs })

private fun SiteKit.sectionsReadOnOwnPages(row: Site.Row, r: ResultJson.Result): Set<ResultJson.Section> =
    r.sections.filter { sec -> checkOfSection(row, r, sec)?.let { hasOwnPage(row, it) } == true }.toSet()

private fun sectionIndex(r: ResultJson.Result, section: ResultJson.Section): Int = r.sections.indexOfFirst { it === section }

private fun SiteKit.changeCheckLinks(sb: StringBuilder, row: Site.Row, r: ResultJson.Result, block: List<ResultJson.Section>) {
    sb.append("<section class=\"blk chg ckb\" id=chk-${sectionIndex(r, block[0])}><h3><span class=cgt>${tx.changes}</span><span class=hn>${block.size}${failedCount(block.count { it.status == "FAILED" })}</span><span class=ckh>${tx.seenElsewhere}</span></h3><div class=\"ways ckr\">")
    for (sec in block) {
        val check = checkOfSection(row, r, sec) ?: continue
        val (place, name) = placeAndNameOf(row, check)
        val took = if (sec.status == "SKIPPED") tx.notRun else tookSeconds(r.stepsOf(sec))
        sb.append("<a class=\"ckw ${cls(sec.status)}\" href=\"${attr(pathToRoot(r.feature) + checkPageOf(r, sectionIndex(r, sec)))}\">${icon(sec.status)}<span class=ckm><span class=ckp>${place?.let { "${esc(it)} › " } ?: ""}<b>${esc(name)}</b></span>")
        sb.append("<span class=cks>${esc(withoutMentionMarks(check.description))}${givenChips(check)}</span>")
        if (sec.status == "FAILED") whyNotPassed(row, check)?.let { sb.append("<span class=reason>${esc(it)}</span>") }
        sb.append("</span><span class=cgo>${esc(took)} →</span></a>")
    }
    sb.append("</div></section>")
}

private fun SiteKit.renderCheck(row: Site.Row, sectionIndex: Int, check: Site.Check, app: String, date: String, playback: Playback, film: ActionFilm): String {
    val r = row.result
    val t = row.timeline
    val sec = t.sections[sectionIndex]
    val toRoot = pathToRoot(r.feature)
    val steps = t.stepsOf(sec)
    val ran = sec.status != "SKIPPED"
    val (place, name) = placeAndNameOf(row, check)
    val placeScreen =
        if (check.handed) sec.file?.substringBeforeLast('/', "")?.takeIf { it.isNotEmpty() }?.let { screenByKey[Mentions.norm(it)] }
        else otherScreenOf(row, check)
    val placeCrumb = placeScreen?.let { "<a href=\"${attr(toRoot + screenHref(it))}\">${esc(place ?: pathName(it.feature))}</a>" } ?: place?.let { "<span>${esc(it)}</span>" }
    val verdict = when (sec.status) {
        "PASSED" -> chip(Site.Kind.PASSED, "PASSED · ${steps.count { it.status == "PASSED" }}/${steps.size}")
        "FAILED" -> chip(Site.Kind.FAILED, "FAILED · ${steps.firstOrNull { it.status == "FAILED" }?.let { "${numberInSection(t, it)}/${steps.size}" } ?: "${steps.size}"}")
        else -> chip(Site.Kind.NOT_RUN, tx.notRun)
    }
    val source = if (sec.file != null) sec.source ?: ".simul/scenarios/${sec.file}" else sourceOf(r)
    val sb = StringBuilder()
    head(sb, name)
    crumbsBar(sb, toRoot, app, "${placeCrumb?.let { "$it<span>/</span>" } ?: ""}<b>${esc(name)}</b>", date)
    sb.append("<main class=detail>")
    sb.append("<header><div class=row><h1>${esc(name)}</h1>$verdict<span class=right>${esc(hourMinute(t.startedAt))}${if (ran) " · ${tookSeconds(steps)}" else ""}</span></div>")
    if (check.description.isNotEmpty()) sb.append("<p class=desc>${esc(withoutMentionMarks(check.description))}</p>")
    sb.append("<div class=row><span class=right><span class=dim>${esc(source)}</span></span></div></header>")

    sb.append("<div class=linked>")
    val change = row.checks.take(row.checks.indexOf(check).coerceAtLeast(0)).lastOrNull { !hasOwnPage(row, it) && it.title != null }
    val changeStatus = change?.status ?: if (ran) "PASSED" else "FAILED"
    val changeAnchor = change?.let { sectionIndexOf(row, it) }?.let { "#sec-$it" } ?: ""
    val changeName = change?.title?.let { "${esc(row.title)} › <b>${esc(it)}</b>" } ?: "<b>${esc(row.title)}</b>"
    val changeSentence = change?.description?.takeIf { it.isNotEmpty() } ?: t.description
    sb.append("<a class=\"csrc ${cls(changeStatus)}\" href=\"${attr(toRoot + pageOf(r) + changeAnchor)}\"><span class=cgt>${tx.change}</span><span class=csm><span class=csp>${icon(changeStatus)}${esc(pathName(r.feature))} › $changeName</span>")
    sb.append("<span class=css>${esc(withoutMentionMarks(changeSentence))}${givenChips(check)}</span></span><span class=cgo>${tx.changeScenario} →</span></a>")
    connector(sb, if (ran) whereSectionStarts(t, sec) else tx.notRunAfterFailure, dashed = !ran)
    sb.append("<div class=cols${if (ran) " data-scope" else ""}><section class=steps><h2>STEPS</h2>")
    stepRows(sb, t, steps, cardsOf(t), interactive = ran, film = film)
    sb.append("</section>")
    if (ran) {
        sb.append("<aside class=replay><h2>REPLAY · ${esc(hourMinute(t.startedAt))}</h2>")
        player(sb, t, steps, playback, onlyItsPartOfTheVideo = true, footer = "<div class=dim>${clickHint(playback)}</div>")
        sb.append("</aside>")
    }
    sb.append("</div></div>")
    playerScriptAndFoot(sb, t, playback.frameByStep)
    return sb.toString()
}

private fun SiteKit.flowStrip(sb: StringBuilder, r: ResultJson.Result, row: Site.Row, playable: Boolean) {
    if (r.sections.size < 2) return
    val onOwnPages = sectionsReadOnOwnPages(row, r)
    var number = 0
    sb.append("<nav class=flow aria-label=\"${tx.sectionFlow}\">")
    r.sections.forEachIndexed { i, sec ->
        if (sec in onOwnPages) {
            val continuesBlock = r.sections.getOrNull(i - 1) in onOwnPages
            if (continuesBlock) return@forEachIndexed
            val block = r.sections.drop(i).takeWhile { it in onOwnPages }
            val failed = block.count { it.status == "FAILED" }
            if (i > 0) sb.append("<i>→</i>")
            sb.append("<a class=\"chg${if (failed > 0) " failed" else ""}\" href=\"#chk-$i\">${tx.changes} <b>${block.size}</b>${if (failed > 0) " · ${tx.failed} $failed" else ""}</a>")
            return@forEachIndexed
        }
        if (i > 0) sb.append("<i>→</i>")
        val took = if (sec.status == "SKIPPED") "" else "<span>${tookSeconds(r.stepsOf(sec))}</span>"
        sb.append("<a class=\"${cls(sec.status)}${if (sec.preparation) " prep" else ""}\" href=\"#sec-$i\">${if (sec.preparation) "" else "<b>${++number}</b>"}${esc(sectionName(sec))}$took</a>")
    }
    if (playable) sb.append("<button type=button class=\"btn chain\">${tx.playThrough}</button>")
    sb.append("</nav>")
}

private fun SiteKit.whereSectionStarts(r: ResultJson.Result, sec: ResultJson.Section): String {
    fun code(deeplink: String) = "<code class=e>${esc(deeplink)}</code>"
    fun entryOf(screen: String) = tx.entryOf(esc(leaf(screen)))
    val where = sec.deeplink?.let(::code) ?: sec.entry?.let(::entryOf)
        ?: r.setup?.via?.let(::entryOf) ?: r.setup?.deeplink?.let(::code) ?: tx.firstScreen
    val asAccount = sec.appState?.let { " · ${tx.asAccount(esc(it))}" } ?: ""
    val isFirstSection = sec === r.tests.firstOrNull()
    return if (isFirstSection) tx.startsFrom(where) + asAccount
    else tx.reopensFrom(where) + asAccount + if (sec.appState == null) tx.keepsChanges else ""
}

private class SectionPlayers(val row: Site.Row, val playback: Playback)

private fun SiteKit.sectionBlocks(sb: StringBuilder, r: ResultJson.Result, cards: StepCards, interactive: Boolean, film: ActionFilm, players: SectionPlayers?) {
    val onOwnPages = if (players == null) emptySet() else sectionsReadOnOwnPages(players.row, r)
    val blocks = buildList<List<ResultJson.Section>> {
        for (sec in r.sections) if (sec in onOwnPages && lastOrNull()?.first() in onOwnPages) set(lastIndex, last() + sec) else add(listOf(sec))
    }
    if (players != null) sb.append("<div class=\"secgrid${if (onOwnPages.isNotEmpty()) " linked" else ""}\">")
    var number = 0
    blocks.forEachIndexed { b, block ->
        val sec = block[0]
        if (onOwnPages.isNotEmpty() && b > 0) {
            val before = blocks[b - 1]
            connector(sb, when {
                sec in onOwnPages -> tx.showsElsewhere
                before[0] in onOwnPages && sec.status != "SKIPPED" -> if (before.any { it.status == "FAILED" }) tx.afterFailedCheck else tx.afterChecks
                else -> ""
            })
        }
        if (players != null && sec in onOwnPages) changeCheckLinks(sb, players.row, r, block)
        else sectionBlock(sb, r, sec, ordinal = if (sec.preparation) "⚙" else (++number).toString(), cards, interactive, film, players?.playback)
    }
    if (players != null) sb.append("</div>")
}

private fun SiteKit.sectionBlock(sb: StringBuilder, r: ResultJson.Result, sec: ResultJson.Section, ordinal: String, cards: StepCards, interactive: Boolean, film: ActionFilm, playback: Playback?) {
    val steps = r.stepsOf(sec)
    val ran = sec.status != "SKIPPED"
    val actionCount = steps.sumOf { it.actions.size }
    val (kind, label) = when {
        sec.status == "FAILED" -> Site.Kind.FAILED to if (sec.preparation) tx.preparationFailed else tx.failed
        !ran -> Site.Kind.NOT_RUN to tx.notRun
        sec.preparation -> Site.Kind.NOT_RUN to tx.prepared
        else -> Site.Kind.PASSED to tx.passed
    }
    val took = tookSeconds(steps)
    val summary = when {
        !ran -> tx.notRunAfterFailure
        sec.preparation -> "${tx.modelPrepared} · ${if (actionCount == 0) tx.nothingDone else tx.nActions(actionCount)} · $took"
        else -> "${tx.nSteps(steps.size)} · $took"
    }
    val preparationFoundNothingToDo = sec.preparation && sec.status == "PASSED" && actionCount == 0
    val isOpen = ran && !preparationFoundNothingToDo
    val anchorAndScope = if (playback != null) " id=sec-${sectionIndex(r, sec)} data-scope" else ""
    sb.append("<details class=\"sec ${cls(sec.status)}${if (sec.preparation) " prep" else ""}\"$anchorAndScope${if (isOpen) " open" else ""}><summary>")
    sb.append("<span class=ord>$ordinal</span><span class=stitle>${esc(sectionName(sec))}</span>${chip(kind, label)}")
    sb.append("<span class=sinfo>$summary</span></summary><div class=sbody>")
    val ownPlayback = playback?.takeIf { ran }
    if (ownPlayback != null) sb.append("<div class=scols><div class=ssteps>")
    if (sec.description.isNotEmpty()) sb.append("<p class=sdesc>${esc(withoutMentionMarks(sec.description))}</p>")
    if (ran && !sec.preparation) sb.append("<div class=sfrom>${whereSectionStarts(r, sec)}</div>")
    if (sec.preparation) sb.append("<div class=snote>${tx.preparationNote}</div>")
    stepRows(sb, r, steps, cards, interactive, film, isPreparation = sec.preparation)
    if (ownPlayback != null) {
        sb.append("</div>")
        player(sb, r, steps, ownPlayback, onlyItsPartOfTheVideo = true)
        sb.append("</div>")
    }
    sb.append("</div></details>")
}
