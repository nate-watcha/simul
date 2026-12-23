package dev.nate.uiagent.cli

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.cli.SiteFiles.Frame
import dev.nate.uiagent.humanDuration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

private const val SCREEN_LINES_UNDER_FAILED_PREPARATION = 8
private const val SCREEN_LINES_UNDER_FAILED_STEP = 6
private const val LOGCAT_MS_AROUND_FAILURE = 2000
private const val CLIP_MARGIN_MS = 300
private const val STATE_IS = '='
private const val STATE_IS_NOT = '≠'

private val LOGCAT_STAMP_PID_TID = Regex("^\\d+\\.\\d+\\s+\\d+\\s+\\d+\\s+")

internal class Playback(val video: String?, val frameByStep: Map<Int, String>)

internal class ActionFilm(private val failedStep: Int?, private val frames: List<Frame>) {
    fun of(step: Int): List<Frame> = if (step == failedStep) frames else emptyList()

    companion object { val NONE = ActionFilm(null, emptyList()) }
}

internal fun SiteKit.stepRows(sb: StringBuilder, r: ResultJson.Result, steps: List<ResultJson.Step>, cards: StepCards, interactive: Boolean = true, film: ActionFilm = ActionFilm.NONE, isPreparation: Boolean = false) {
    for (s in steps) {
        if (!cards.hasOwnRow(s.n)) continue
        val looksUnderIt = steps.filter { it.n != s.n && cards.rowOf(it.n) == s.n }
        stepRow(sb, r, s, interactive, film.of(s.n), isPreparation, looksUnderIt)
    }
}

private fun playerAttrs(s: ResultJson.Step, interactive: Boolean) =
    if (interactive) " data-step=${s.n}${s.videoMs?.let { " data-video-ms=$it" } ?: ""}" else ""

private fun SiteKit.numberAndSentence(r: ResultJson.Result, s: ResultJson.Step): String {
    val number = if (s.isRestoreCheck) "" else "<span class=n>${numberInSection(r, s)}.</span> "
    return number + stepText(s.text) + (s.criterion?.let { "<br><span class=criterion>:: ${esc(it)}</span>" } ?: "")
}

private fun SiteKit.actionsInOrder(s: ResultJson.Step) = s.actions.joinToString(" → ") { esc(it.target?.let { target -> "${it.tool} $target" } ?: it.tool) }

internal fun SiteKit.screenLines(screen: List<String>, limit: Int) = screen.take(limit).map { "<span class=dim>· ${esc(it)}</span>" }

private fun SiteKit.stepRow(sb: StringBuilder, r: ResultJson.Result, s: ResultJson.Step, interactive: Boolean, film: List<Frame>, isPreparation: Boolean, looksUnderIt: List<ResultJson.Step>) {
    val rowKind = when {
        s.isRestoreCheck -> tx.kindRestore
        isPreparation && s.status != "SKIPPED" -> tx.kindPrep
        s.actions.isNotEmpty() -> tx.kindAction
        s.status == "PASSED" -> tx.kindCheck
        s.status == "UNVERIFIABLE" -> "?"
        s.status == "FAILED" -> "✕"
        else -> "–"
    }
    sb.append("<div class=\"step ${cls(s.status)}${if (interactive) "" else " static"}\"${playerAttrs(s, interactive)}><div class=line><span class=kind>$rowKind</span><div class=text><div class=mono>${numberAndSentence(r, s)}")
    sb.append("</div><div class=meta>").append(stepOutcome(r, s, interactive, isPreparation)).append("</div></div></div>")
    eventsBlock(sb, s.events, s.startedMs)
    if (s.status == "FAILED") failureDetails(sb, r, s, film, isPreparation)
    looksUnderIt.forEach { lookLine(sb, r, it, interactive) }
    sb.append("</div>")
}

private fun SiteKit.stepOutcome(r: ResultJson.Result, s: ResultJson.Step, interactive: Boolean, isPreparation: Boolean): String {
    val took = seconds(s.durationMs)
    if (isPreparation && s.status == "PASSED") {
        val whatTheModelDid = if (s.actions.isEmpty()) tx.nothingDone else actionsInOrder(s)
        return whatTheModelDid + (s.reason?.let { " · ${esc(it)}" } ?: "") + " · " + took
    }
    val lastTarget = if (s.isRestoreCheck) "" else s.actions.lastOrNull()?.let { it.target ?: it.tool }?.let { "→ ${esc(it)} · " } ?: ""
    return when (s.status) {
        "PASSED" -> {
            val evidence = s.found.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "+ ") { esc(it) } ?: tx.noEvidence
            val pointed = elementsModelPointedAt(s)
            val pointedChips = if (pointed.isEmpty()) "" else {
                val boxes = evidenceBoxes(r, s)
                "<br>" + pointed.joinToString("") { p -> pointedElementChip(p, clickable = interactive && boxes.any { p.text in it.evidence }) }
            }
            "$lastTarget$evidence${answerLeftOut(s)} · $took$pointedChips"
        }
        "FAILED" -> lastTarget + "FAILED · ${esc(s.reason ?: "")}"
        "UNVERIFIABLE" -> lastTarget + "${esc(tx.unverifiable)} · ${esc(whyUnverifiable(r, s))}"
        else -> if (s.isRestoreCheck) restoreNotTried(s.reason) else "SKIPPED"
    }
}

private fun SiteKit.answerLeftOut(s: ResultJson.Step): String =
    listOfNotNull(
        s.answerNotOnScreen.takeIf { it.isNotEmpty() }?.let { tx.answerNotOnScreen(it.joinToString(", ")) },
        tx.whyUnanswered.takeIf { s.whyUnanswered },
    ).joinToString("") { " · <span class=miss>${esc(it)}</span>" }

private fun SiteKit.failureDetails(sb: StringBuilder, r: ResultJson.Result, s: ResultJson.Step, film: List<Frame>, isPreparation: Boolean) {
    if (isPreparation) {
        val screen = screenLines(s.screen, SCREEN_LINES_UNDER_FAILED_PREPARATION).joinToString("<br>").ifEmpty { "<span class=dim>-</span>" }
        sb.append("<div class=fail><div><h4>${tx.screenThen}</h4><div class=\"mono screen\">$screen</div></div>")
    } else {
        val missing = s.expected - s.found.toSet()
        val actual = s.found.map { "+ ${esc(it)}" } + missing.map { "<span class=miss>· ${tx.missing(esc(it))}</span>" } + screenLines(s.screen, SCREEN_LINES_UNDER_FAILED_STEP)
        sb.append("<div class=fail><div class=cols2><div><h4>${tx.expected} (${if (s.mode == "llm") tx.scenarioWord else "trace"})</h4><div class=mono>")
        sb.append(if (s.expected.isEmpty()) "<span class=dim>${tx.noEvidence}</span>" else s.expected.joinToString("<br>") { "+ ${esc(it)}" })
        sb.append("</div></div><div><h4>${tx.actual}</h4><div class=\"mono actual\">")
        sb.append(if (actual.isEmpty()) "<span class=dim>-</span>" else actual.joinToString("<br>"))
        sb.append("</div></div></div>")
    }
    val agentActed = !s.isRestoreCheck && (s.actions.isNotEmpty() || film.isNotEmpty())
    if (agentActed) {
        sb.append("<div><h4>${tx.agentDid}</h4>")
        if (s.actions.isNotEmpty()) sb.append("<div class=mono>${actionsInOrder(s)}</div>")
        if (film.isNotEmpty()) sb.append("<div class=film>${film.joinToString("") { "<figure><img src=\"${attr(it.src)}\" alt=\"${attr(it.caption)}\" loading=lazy><figcaption>${esc(it.caption)}</figcaption></figure>" }}</div>")
        sb.append("</div>")
    }
    if (s.crash.isNotEmpty()) sb.append("<div><h4>${tx.appCrash}</h4><pre class=log>${esc(s.crash.joinToString("\n"))}</pre></div>")
    val lastGestureOrStartMs = r.startedAtMs + (s.actions.lastOrNull()?.atMs ?: s.startedMs)
    val logcat = Site.logcatWindow(File(r.dir, "logcat.txt"), lastGestureOrStartMs - LOGCAT_MS_AROUND_FAILURE, lastGestureOrStartMs + LOGCAT_MS_AROUND_FAILURE)
    if (logcat.isNotEmpty()) sb.append("<div><h4>${tx.logcat}</h4><pre class=log>${esc(logcat.joinToString("\n") { it.replaceFirst(LOGCAT_STAMP_PID_TID, "") })}</pre></div>")
    sb.append("</div>")
}

private fun SiteKit.lookLine(sb: StringBuilder, r: ResultJson.Result, s: ResultJson.Step, interactive: Boolean) {
    sb.append("<div class=chk><div class=\"line sub\"${playerAttrs(s, interactive)}><span class=kind>${tx.kindCheck}</span><div class=text><div class=mono>${numberAndSentence(r, s)}")
    val evidenceWithBox = if (interactive) evidenceBoxes(r, s).flatMap { it.evidence }.toSet() else emptySet()
    val pointedBeyondEvidence = elementsModelPointedAt(s).filter { it.text !in s.found }
    val heldBy = when {
        s.found.isEmpty() && pointedBeyondEvidence.isEmpty() -> tx.noEvidence
        !interactive -> pointedBeyondEvidence.joinToString("") { "${esc(tx.because)} ${esc(it.text)} · " } + s.found.joinToString(", ", prefix = "+ ") { esc(it) }
        else -> pointedBeyondEvidence.joinToString("") { pointedElementChip(it, clickable = it.text in evidenceWithBox) } +
            s.found.joinToString("") { if (it in evidenceWithBox) "<button type=button class=ev>${esc(it)}</button>" else "<span class=ev>${esc(it)}</span>" }
    }
    sb.append("</div><div class=meta>$heldBy${answerLeftOut(s)}</div></div></div>")
    eventsBlock(sb, s.events, s.startedMs)
    sb.append("</div>")
}

internal fun SiteKit.launchRow(sb: StringBuilder, r: ResultJson.Result) {
    if (r.setupEvents.isEmpty()) return
    val firstStepStartedMs = r.steps.firstOrNull { it.status != "SKIPPED" }?.startedMs ?: 0
    sb.append("<div class=\"step static setup\"><div class=line><span class=kind>${tx.kindStart}</span><div class=text><div class=mono><span class=n>setup</span> ${tx.appStartRow}</div><div class=meta>${esc(humanDuration(firstStepStartedMs))}</div></div></div>")
    eventsBlock(sb, r.setupEvents, 0)
    cardsOf(r).underLaunch.forEach { n -> lookLine(sb, r, r.steps.first { it.n == n }, interactive = true) }
    sb.append("</div>")
}

private fun SiteKit.eventsBlock(sb: StringBuilder, events: List<ResultJson.Event>, fromMs: Long) {
    if (events.isEmpty()) return
    val names = events.groupingBy { it.name }.eachCount().entries.joinToString(" · ") { (name, count) -> esc(name) + if (count > 1) " ×$count" else "" }
    sb.append("<details class=events><summary><span class=k>firebase ${events.size}</span> $names</summary><div class=evlist>")
    for (e in events) {
        fun isAutomatic(param: String) = param.startsWith("ga_")
        val params = e.params.entries.sortedBy { isAutomatic(it.key) }.joinToString(" · ") { (name, value) ->
            val pair = "${esc(name)}=${esc(value)}"
            if (isAutomatic(name)) "<span class=ga>$pair</span>" else pair
        }
        sb.append("<div class=ev><span class=at>+${seconds((e.atMs - fromMs).coerceAtLeast(0))}</span><b class=\"${if (e.sentByApp) "" else "auto"}\">${esc(e.name)}</b><span class=params>$params</span></div>")
    }
    sb.append("</div></details>")
}

private fun onlyLooked(r: ResultJson.Result, s: ResultJson.Step) = s.status == "PASSED" && s.actions.isEmpty() && r.sectionOf(s.n)?.preparation != true

internal class StepCards(private val rowByStep: Map<Int, Int>, val underLaunch: Set<Int>) {
    fun rowOf(step: Int) = rowByStep[step] ?: step
    fun hasOwnRow(step: Int) = rowOf(step) == step && step !in underLaunch
    fun hasBarSegment(step: Int) = rowOf(step) == step
}

internal fun cardsOf(r: ResultJson.Result, pageDrawsLaunchRow: Boolean = r.setupEvents.isNotEmpty()): StepCards {
    val rowByStep = HashMap<Int, Int>()
    val underLaunch = LinkedHashSet<Int>()
    val looksCanGoUnderLaunch = pageDrawsLaunchRow && r.sections.isEmpty()
    val stepsBySection = if (r.sections.isEmpty()) listOf(r.steps) else r.sections.map { r.stepsOf(it) }
    for (steps in stepsBySection) {
        var rowAbove: Int? = null
        for (s in steps) {
            val above = rowAbove
            when {
                !onlyLooked(r, s) -> { rowByStep[s.n] = s.n; rowAbove = s.n }
                above != null -> rowByStep[s.n] = above
                looksCanGoUnderLaunch -> { rowByStep[s.n] = underLaunch.firstOrNull() ?: s.n; underLaunch += s.n }
                else -> { rowByStep[s.n] = s.n; rowAbove = s.n }
            }
        }
    }
    return StepCards(rowByStep, underLaunch)
}

private class EvidenceBox(val bounds: Bounds, val evidence: MutableList<String>)

private fun SiteKit.evidenceBoxes(r: ResultJson.Result, s: ResultJson.Step): List<EvidenceBox> {
    val nodes = s.layout?.let { LayoutJson.read(File(r.dir, it)) }?.filter { it.bounds != null } ?: return emptyList()
    fun isNamed(node: LayoutJson.Node, name: String) =
        node.label?.equals(name, true) == true || node.label?.split(" / ")?.any { it.equals(name, true) } == true || node.resourceId?.equals(name, true) == true
    val boxByNode = LinkedHashMap<Int, EvidenceBox>()
    fun boxOf(node: LayoutJson.Node) = boxByNode.getOrPut(node.id) { EvidenceBox(node.bounds!!, mutableListOf()) }

    for (evidence in s.found) {
        val stateIsOff = STATE_IS_NOT in evidence
        val separator = if (stateIsOff) STATE_IS_NOT else STATE_IS
        val whatItIs = evidence.substringAfter(InItem.HOLDS)
        val name = whatItIs.substringBefore(separator)
        val state = whatItIs.substringAfter(separator, "").ifEmpty { null }
        val node = nodes.firstOrNull { isNamed(it, name) && (state == null || (state in it.state) != stateIsOff) }
            ?: nodes.firstOrNull { isNamed(it, name) }
            ?: nodes.firstOrNull { it.label?.contains(name, true) == true } ?: continue
        boxOf(node).evidence += evidence
    }
    for (pointed in elementsModelPointedAt(s)) {
        fun squaredDistanceFromWhereRecordingSawIt(node: LayoutJson.Node): Long {
            if (pointed.bounds.size < 4) return 0
            val b = node.bounds!!
            val dx = (b.x0 + b.x1 - pointed.bounds[0] - pointed.bounds[2]).toLong()
            val dy = (b.y0 + b.y1 - pointed.bounds[1] - pointed.bounds[3]).toLong()
            return dx * dx + dy * dy
        }
        val nearest = nodes.filter { isNamed(it, pointed.handle) }.minByOrNull(::squaredDistanceFromWhereRecordingSawIt) ?: continue
        boxByNode.values.forEach { it.evidence -= pointed.text }
        boxOf(nearest).evidence += pointed.text
    }
    boxByNode.values.removeAll { it.evidence.isEmpty() }
    return boxByNode.values.toList()
}

internal fun SiteKit.player(sb: StringBuilder, t: ResultJson.Result, steps: List<ResultJson.Step>, playback: Playback, onlyItsPartOfTheVideo: Boolean = false, footer: String = "") {
    val video = playback.video
    val executed = steps.filter { it.status != "SKIPPED" }
    val clip = if (onlyItsPartOfTheVideo && video != null) clipOf(t, executed) else null
    sb.append("<div class=player${clip?.let { " data-from=${it.first} data-to=${it.second}" } ?: ""}><div class=frame>")
    if (video != null) sb.append("<video src=\"${attr(video)}\" preload=metadata playsinline></video>")
    else {
        val firstFrame = executed.firstOrNull()?.let { playback.frameByStep[it.n] }
        sb.append(if (firstFrame != null) "<img class=still src=\"${attr(firstFrame)}\" alt=\"${tx.stepShot}\">" else "<span class=dim>${tx.noRecording}</span>")
    }
    sb.append("</div><div class=caption>${executed.firstOrNull()?.let { "${numberInSection(t, it)}/${stepsInSection(t, it)} · ${esc(it.text)}" } ?: ""}</div><div class=\"caption held\"></div>")
    sb.append("<div class=controls>")
    if (video != null) sb.append("<button type=button class=play aria-label=\"${tx.play}\">▶</button>")
    val cards = cardsOf(t)
    sb.append("<span class=segments>")
    for (s in steps) if (cards.hasBarSegment(s.n)) sb.append("<i class=\"${cls(s.status)}\" data-step=${s.n} title=\"${numberInSection(t, s)}. ${attr(s.text)}\"></i>")
    sb.append("</span>")
    if (video != null) sb.append("<span class=time>0:00 / ${clock(clip?.let { it.second - it.first } ?: t.video?.durationMs ?: 0)}</span>")
    sb.append("</div>$footer</div>")
}

private fun clipOf(t: ResultJson.Result, executed: List<ResultJson.Step>): Pair<Long, Long>? {
    val startAndEndOfEachStep = executed.mapNotNull { s -> s.videoMs?.let { it to it + s.durationMs } }
    val start = startAndEndOfEachStep.firstOrNull()?.first ?: return null
    val end = startAndEndOfEachStep.last().second + CLIP_MARGIN_MS
    return (start - CLIP_MARGIN_MS).coerceAtLeast(0) to (t.video?.durationMs?.let { minOf(end, it) } ?: end)
}

private fun clock(ms: Long): String = "${ms / 60000}:${"%02d".format((ms / 1000) % 60)}"

private fun stringArray(strings: List<String>): JsonArray = buildJsonArray { strings.forEach { add(JsonPrimitive(it)) } }

private fun boxJson(box: EvidenceBox, evidence: List<String>): JsonObject = buildJsonObject {
    put("x0", box.bounds.x0); put("y0", box.bounds.y0); put("x1", box.bounds.x1); put("y1", box.bounds.y1)
    put("of", stringArray(evidence))
}

internal fun SiteKit.stepsJson(r: ResultJson.Result, frameByStep: Map<Int, String>): String = buildJsonArray {
    val cards = cardsOf(r)
    r.steps.filter { it.status != "SKIPPED" }.forEach { s ->
        add(buildJsonObject {
            put("n", s.n)
            put("no", numberInSection(r, s))
            put("total", stepsInSection(r, s))
            put("text", s.text)
            put("status", s.status)
            s.videoMs?.let { put("videoMs", it) }
            put("durationMs", s.durationMs)
            frameByStep[s.n]?.let { put("thumb", it) }
            put("card", cards.rowOf(s.n))
            if (onlyLooked(r, s)) {
                put("look", true)
                if (s.n in cards.underLaunch) put("rides", 0)
                else if (!cards.hasOwnRow(s.n)) put("rides", numberInSection(r, r.steps.first { it.n == cards.rowOf(s.n) }))
                put("ev", stringArray(s.found))
                put("boxes", buildJsonArray { evidenceBoxes(r, s).forEach { add(boxJson(it, it.evidence)) } })
            } else {
                val pointed = elementsModelPointedAt(s).map { it.text }
                if (pointed.isNotEmpty()) put("boxes", buildJsonArray {
                    for (box in evidenceBoxes(r, s)) {
                        val pointedHere = box.evidence.filter { it in pointed }
                        if (pointedHere.isNotEmpty()) add(boxJson(box, pointedHere))
                    }
                })
            }
        })
    }
}.toString()

internal fun SiteKit.clickHint(playback: Playback) = if (playback.video != null) tx.hintPlay else tx.hintStill

internal fun SiteKit.playerText() = buildJsonObject {
    put("pause", tx.pause); put("through", tx.playThrough); put("open", tx.heldOpen); put("seen", tx.heldSeen); put("none", tx.noEvidence)
    put("after", stringArray(listOf(tx.heldAfter.first, tx.heldAfter.second)))
}.toString()

internal fun SiteKit.playerScriptAndFoot(sb: StringBuilder, t: ResultJson.Result, frameByStep: Map<Int, String>) {
    sb.append("<script>const STEPS=").append(stepsJson(t, frameByStep)).append(";const T=").append(playerText()).append(";").append(SiteAssets.PLAYER_JS).append("</script>")
    foot(sb)
}
