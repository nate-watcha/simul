package dev.nate.uiagent.cli

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.cli.SiteFiles.Frame
import dev.nate.uiagent.humanDuration
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

// The steps of a run as rows, and the player that plays them — what a scenario's page and a check's are made of
// (SiteDetail.kt): a row a step, a step that only looked under the row whose screen it read ([StepCards]), the
// player's bar and the `STEPS` its script reads.

/** The rows of [steps]: one for each step that stands by itself ([cards]), with the steps that only looked after it under it. */
internal fun SiteKit.stepRows(sb: StringBuilder, r: ResultJson.Result, steps: List<ResultJson.Step>, cards: StepCards, interactive: Boolean = true, filmAt: Int? = null, film: List<Frame> = emptyList(), prep: Boolean = false) {
    for (s in steps) if (cards.row(s.n)) stepRow(sb, r, s, interactive, if (s.n == filmAt) film else emptyList(), prep, under = steps.filter { it.n != s.n && cards.hostOf(it.n) == s.n })
}

/**
 * One step. A failed one is expanded: expected vs actual evidence, what the agent did there (a recording: the
 * actions in order and the frame after each, [film]) and logcat around the failing moment. [interactive] rows
 * drive the player; the folded replay under a failed recording is static.
 */
private fun SiteKit.stepRow(sb: StringBuilder, r: ResultJson.Result, s: ResultJson.Step, interactive: Boolean = true, film: List<Frame> = emptyList(), prep: Boolean = false, under: List<ResultJson.Step> = emptyList()) {
    // what the row is, as the run has it: something was done (행동), or the screen was only read (확인) — a step
    // that failed or was skipped without doing anything says neither
    val restore = s.mode == ResultJson.Restore.STEP_MODE
    val kind = when {
        restore -> tx.kindRestore
        prep && s.status != "SKIPPED" -> tx.kindPrep
        s.actions.isNotEmpty() -> tx.kindAction
        s.status == "PASSED" -> tx.kindCheck
        s.status == "UNVERIFIABLE" -> "?"
        s.status == "FAILED" -> "✕"
        else -> "–"
    }
    val target = if (restore) "" else s.actions.lastOrNull()?.let { it.target ?: it.tool }?.let { "→ ${esc(it)} · " } ?: ""
    val attrs = if (interactive) " data-step=${s.n}${s.videoMs?.let { " data-video-ms=$it" } ?: ""}" else ""
    // the restore check is the runner's, not a step of the scenario: no number, and a place a link can go to
    sb.append("<div class=\"step ${cls(s.status)}${if (interactive) "" else " static"}\"$attrs><div class=line><span class=kind>$kind</span><div class=text><div class=mono>${if (restore) "" else "<span class=n>${noOf(r, s)}.</span> "}${stepText(s.text)}")
    s.criterion?.let { sb.append("<br><span class=criterion>:: ${esc(it)}</span>") }
    sb.append("</div><div class=meta>")
    sb.append(when {
        // a preparation step has no evidence to show: what the model did, and what it said of the state
        prep && s.status == "PASSED" -> (s.actions.takeIf { it.isNotEmpty() }?.joinToString(" → ") { esc(it.target?.let { t -> "${it.tool} $t" } ?: it.tool) } ?: tx.nothingDone) +
            (s.reason?.let { " · ${esc(it)}" } ?: "") + " · " + "%.1fs".format(s.durationMs / 1000.0)
        else -> when (s.status) {
        "PASSED" -> target + (s.found.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "+ ") ?: tx.noEvidence) + " · " + "%.1fs".format(s.durationMs / 1000.0) +
            // why it passed, as the recording's model pointed at it: a click stops the video on the step's last frame with that element outlined
            (pointsOf(s).takeIf { it.isNotEmpty() }?.let { ps -> "<br>" + boxesOf(r, s).let { bs -> ps.joinToString("") { p -> whyChip(p, interactive && bs.any { p.text in it.of }) } } } ?: "")
        "FAILED" -> target + "FAILED · ${esc(s.reason ?: "")}"
        // neither: the screen does not say what the step asks — the reason is what it lacks
        "UNVERIFIABLE" -> target + "${esc(tx.unverifiable)} · ${esc(whyUnsure(r, s))}"
        else -> if (restore) "${tx.restoreNotTried}${s.reason?.let { " — ${esc(it)}" } ?: ""}" else "SKIPPED"
        }
    })
    sb.append("</div></div></div>")
    eventsBlock(sb, s.events, s.startedMs)
    if (s.status == "FAILED") {
        val missing = s.expected - s.found.toSet()
        if (prep) sb.append("<div class=fail><div><h4>${tx.screenThen}</h4><div class=\"mono screen\">${s.screen.take(8).joinToString("<br>") { "<span class=dim>· ${esc(it)}</span>" }.ifEmpty { "<span class=dim>-</span>" }}</div></div>")
        else {
        sb.append("<div class=fail><div class=cols2><div><h4>${tx.expected} (${if (s.mode == "llm") tx.scenarioWord else "trace"})</h4><div class=mono>")
        sb.append(if (s.expected.isEmpty()) "<span class=dim>${tx.noEvidence}</span>" else s.expected.joinToString("<br>") { "+ ${esc(it)}" })
        sb.append("</div></div><div><h4>${tx.actual}</h4><div class=\"mono actual\">")
        val actual = s.found.map { "+ ${esc(it)}" } + missing.map { "<span class=miss>· ${tx.missing(esc(it))}</span>" } +
            s.screen.take(6).map { "<span class=dim>· ${esc(it)}</span>" }
        sb.append(if (actual.isEmpty()) "<span class=dim>-</span>" else actual.joinToString("<br>"))
        sb.append("</div></div></div>")
        }
        // a recording: the gestures the agent tried on this step, in order, and what each left on screen
        // (the restore check's one "action" is the runner's and is already on its line)
        if (!restore && (s.actions.isNotEmpty() || film.isNotEmpty())) {
            sb.append("<div><h4>${tx.agentDid}</h4>")
            if (s.actions.isNotEmpty()) sb.append("<div class=mono>${s.actions.joinToString(" → ") { esc(it.target?.let { t -> "${it.tool} ${t}" } ?: it.tool) }}</div>")
            if (film.isNotEmpty()) sb.append("<div class=film>${film.joinToString("") { "<figure><img src=\"${attr(it.src)}\" alt=\"${attr(it.caption)}\" loading=lazy><figcaption>${esc(it.caption)}</figcaption></figure>" }}</div>")
            sb.append("</div>")
        }
        // logcat around the failing moment: the last gesture of the step, else its start
        val at = r.startedAtMs + (s.actions.lastOrNull()?.atMs ?: s.startedMs)
        val lines = Site.logcatWindow(File(r.dir, "logcat.txt"), at - 2000, at + 2000)
        if (lines.isNotEmpty()) sb.append("<div><h4>${tx.logcat}</h4><pre class=log>${esc(lines.joinToString("\n") { it.replaceFirst(Regex("^\\d+\\.\\d+\\s+\\d+\\s+\\d+\\s+"), "") })}</pre></div>")
        sb.append("</div>")
    }
    under.forEach { lookLine(sb, r, it, interactive) }
    sb.append("</div>")
}

/**
 * A step that only looked ([looked]), in the card of the row whose screen it read: a band across the card under
 * what was done, marked 확인 where the row above is marked 행동 and set at the same edge — the scenario's author wrote
 * them as two steps of one rank, one that does and one that checks, and it reads so. Its number and sentence as
 * the scenario has them and what it was held by. No time — it took none — and a click stops the video on what it saw.
 * Where the line can be clicked each piece of evidence is a chip, one of them picked at a time: the frame shows where
 * that one is (a piece with no place on the screen is a chip that cannot be picked).
 */
private fun SiteKit.lookLine(sb: StringBuilder, r: ResultJson.Result, s: ResultJson.Step, interactive: Boolean) {
    val attrs = if (interactive) " data-step=${s.n}${s.videoMs?.let { " data-video-ms=$it" } ?: ""}" else ""
    sb.append("<div class=chk><div class=\"line sub\"$attrs><span class=kind>${tx.kindCheck}</span><div class=text><div class=mono><span class=n>${noOf(r, s)}.</span> ${stepText(s.text)}")
    s.criterion?.let { sb.append("<br><span class=criterion>:: ${esc(it)}</span>") }
    val boxed = if (interactive) boxesOf(r, s).flatMap { it.of }.toSet() else emptySet()
    // what the model pointed at comes first — it is what the line shows when it is opened — unless the runner's evidence already names it
    val why = pointsOf(s).filter { it.text !in s.found }
    val held = when {
        s.found.isEmpty() && why.isEmpty() -> tx.noEvidence
        !interactive -> why.joinToString("") { "${esc(tx.because)} ${esc(it.text)} · " } + s.found.joinToString(", ", prefix = "+ ") { esc(it) }
        else -> why.joinToString("") { whyChip(it, it.text in boxed) } +
            s.found.joinToString("") { if (it in boxed) "<button type=button class=ev>${esc(it)}</button>" else "<span class=ev>${esc(it)}</span>" }
    }
    sb.append("</div><div class=meta>$held</div></div></div>")
    eventsBlock(sb, s.events, s.startedMs)
    sb.append("</div>")
}

/** The app's launch events — what Firebase saw between setup and the first step — as a static row ahead of the steps. */
internal fun SiteKit.launchRow(sb: StringBuilder, r: ResultJson.Result) {
    if (r.setupEvents.isEmpty()) return
    sb.append("<div class=\"step static setup\"><div class=line><span class=kind>${tx.kindStart}</span><div class=text><div class=mono><span class=n>setup</span> ${tx.appStartRow}</div><div class=meta>${esc(humanDuration(r.steps.firstOrNull { it.status != "SKIPPED" }?.startedMs ?: 0))}</div></div></div>")
    eventsBlock(sb, r.setupEvents, 0)
    // what only looked at the screen the app opened on, ahead of any step that did something
    cardsOf(r).underLaunch.forEach { n -> lookLine(sb, r, r.steps.first { it.n == n }, interactive = true) }
    sb.append("</div>")
}

/**
 * The Firebase Analytics events of one step, folded: the summary names them (`w_view · w_exposed_cells ×2`), open
 * shows each with its offset from [fromMs] and parameters — the app's own first, the automatic `ga_*` dim; `auto`
 * events (screen_view, user_engagement) dim as a whole.
 */
private fun SiteKit.eventsBlock(sb: StringBuilder, events: List<ResultJson.Event>, fromMs: Long) {
    if (events.isEmpty()) return
    val names = events.groupingBy { it.name }.eachCount().entries.joinToString(" · ") { (name, n) -> esc(name) + if (n > 1) " ×$n" else "" }
    sb.append("<details class=events><summary><span class=k>firebase ${events.size}</span> $names</summary><div class=evlist>")
    for (e in events) {
        val params = e.params.entries.sortedBy { it.key.startsWith("ga_") }.joinToString(" · ") { (k, v) ->
            val kv = "${esc(k)}=${esc(v)}"
            if (k.startsWith("ga_")) "<span class=ga>$kv</span>" else kv
        }
        sb.append("<div class=ev><span class=at>+${"%.1f".format((e.atMs - fromMs).coerceAtLeast(0) / 1000.0)}s</span><b class=\"${if (e.origin == "app") "" else "auto"}\">${esc(e.name)}</b><span class=params>$params</span></div>")
    }
    sb.append("</div></details>")
}

/**
 * A step that only looked: it passed without a gesture, so no stretch of the recording is its own — what it read
 * is the screen the step before it left. The timeline draws it under that step ([cardsOf]) and the player stops
 * on the frame it read, where it used to play straight on into the next step (a step of one millisecond). It is
 * what the run did, not how the sentence ends: a `…확인한다` step the agent had to scroll for has a stretch of
 * its own and stays a row. A preparation's steps (`setup: ensure`) are the model's and are rows as they were.
 */
private fun looked(r: ResultJson.Result, s: ResultJson.Step) = s.status == "PASSED" && s.actions.isEmpty() && r.sectionOf(s.n)?.preparation != true

/** The row of the timeline each step is drawn in — its own number when it is a row — and the steps under the launch's row. */
internal class StepCards(private val host: Map<Int, Int>, val underLaunch: Set<Int>) {
    fun hostOf(n: Int) = host[n] ?: n
    /** Is step [n] a row of its own? */
    fun row(n: Int) = hostOf(n) == n && n !in underLaunch
    /** Does step [n] have a part of the player's bar? A row has; so has the first step under the launch's row, for them all. */
    fun bar(n: Int) = hostOf(n) == n
}

/**
 * Rows and what stands under each, section by section: a step that only looked ([looked]) goes under the row
 * before it. Ahead of any row it goes under the launch's ([launchRow]: the page draws one, and only a scenario
 * without sections starts there), else it is a row itself and the ones after it go under it.
 */
internal fun SiteKit.cardsOf(r: ResultJson.Result, launchRow: Boolean = r.setupEvents.isNotEmpty()): StepCards {
    val host = HashMap<Int, Int>()
    val under = LinkedHashSet<Int>()
    val scopes = if (r.sections.isEmpty()) listOf(r.steps) else r.sections.map { sec -> r.steps.filter { it.n in sec.from..sec.to } }
    for (steps in scopes) {
        var lead: Int? = null
        for (s in steps) {
            val row = lead
            when {
                !looked(r, s) -> { host[s.n] = s.n; lead = s.n }
                row != null -> host[s.n] = row
                launchRow && r.sections.isEmpty() -> { host[s.n] = under.firstOrNull() ?: s.n; under += s.n }
                else -> { host[s.n] = s.n; lead = s.n }
            }
        }
    }
    return StepCards(host, under)
}

/** Where on the screen a piece of evidence is: the bounds of the element it names, in the device's pixels. */
private class Box(val at: Bounds, val of: MutableList<String>)

/**
 * What a step that only looked was held by, as places on the screen it read: the element each piece of its
 * evidence names (`필터`, `tab_wish`, `보고싶어요=selected`, `textLike≠selected`) in the step's layout — one box an element, with
 * every piece that is said of it. The player lays one over the frame it stops on, named: the one whose piece of
 * evidence is picked on the step's line.
 */
private fun SiteKit.boxesOf(r: ResultJson.Result, s: ResultJson.Step): List<Box> {
    val nodes = s.layout?.let { LayoutJson.read(File(r.dir, it)) }?.filter { it.bounds != null } ?: return emptyList()
    fun named(n: LayoutJson.Node, t: String) =
        n.label?.equals(t, true) == true || n.label?.split(" / ")?.any { it.equals(t, true) } == true || n.resourceId?.equals(t, true) == true
    val at = LinkedHashMap<Int, Box>()
    for (e in s.found) {
        val off = '≠' in e // a state turned off: the element that is there without it
        val ref = e.substringBefore(if (off) '≠' else '=')
        val state = e.substringAfter(if (off) '≠' else '=', "").ifEmpty { null }
        val node = nodes.firstOrNull { named(it, ref) && (state == null || (state in it.state) != off) }
            ?: nodes.firstOrNull { named(it, ref) }
            ?: nodes.firstOrNull { it.label?.contains(ref, true) == true } ?: continue
        at.getOrPut(node.id) { Box(node.bounds!!, mutableListOf()) }.of += e
    }
    // what the model pointed at: the element of that name nearest to where the recording saw it (a list has many of one id)
    for (p in pointsOf(s)) {
        fun far(n: LayoutJson.Node): Long = if (p.bounds.size < 4) 0 else n.bounds!!.let { b ->
            val dx = (b.x0 + b.x1 - p.bounds[0] - p.bounds[2]).toLong(); val dy = (b.y0 + b.y1 - p.bounds[1] - p.bounds[3]).toLong(); dx * dx + dy * dy
        }
        nodes.filter { named(it, p.handle) }.minByOrNull(::far)?.let { node ->
            // the evidence of the same words may have been put on another element of that name: the pointed one is where the recording saw it
            at.values.forEach { it.of -= p.text }
            at.getOrPut(node.id) { Box(node.bounds!!, mutableListOf()) }.of += p.text
        }
    }
    at.values.removeAll { it.of.isEmpty() }
    return at.values.toList()
}

/**
 * A player for [steps]: the recording with a bar of the steps under it (a click on a step or its part of the bar
 * seeks there), or without a recording the frame each step ended on. [clip] makes it one section's: it plays only
 * the part of the run's one mp4 its steps span ([clipOf]) and counts its time from there.
 */
internal fun SiteKit.player(sb: StringBuilder, t: ResultJson.Result, steps: List<ResultJson.Step>, video: String?, thumbs: Map<Int, String>, clip: Boolean = false, footer: String = "") {
    val executed = steps.filter { it.status != "SKIPPED" }
    val window = if (clip && video != null) clipOf(t, executed) else null
    sb.append("<div class=player${window?.let { " data-from=${it.first} data-to=${it.second}" } ?: ""}><div class=frame>")
    if (video != null) sb.append("<video src=\"${attr(video)}\" preload=metadata playsinline></video>")
    else {
        val first = executed.firstOrNull()?.let { thumbs[it.n] }
        sb.append(if (first != null) "<img class=still src=\"${attr(first)}\" alt=\"${tx.stepShot}\">" else "<span class=dim>${tx.noRecording}</span>")
    }
    // the current step's line sits under the frame, not over it: laid over the video it hid the app's bottom bar
    sb.append("</div><div class=caption>${executed.firstOrNull()?.let { "${noOf(t, it)}/${outOf(t, it)} · ${esc(it.text)}" } ?: ""}</div><div class=\"caption held\"></div>")
    sb.append("<div class=controls>")
    if (video != null) sb.append("<button type=button class=play aria-label=\"${tx.play}\">▶</button>")
    // one part per row, all the same width: sized by duration, a one-second step was a sliver next to a long one.
    // A step that only looked has no stretch of the recording, so none of the bar: it is on its row's part
    val cards = cardsOf(t)
    sb.append("<span class=segments>")
    for (s in steps) if (cards.bar(s.n)) sb.append("<i class=\"${cls(s.status)}\" data-step=${s.n} title=\"${noOf(t, s)}. ${attr(s.text)}\"></i>")
    sb.append("</span>")
    if (video != null) sb.append("<span class=time>0:00 / ${clock(window?.let { it.second - it.first } ?: t.video?.durationMs ?: 0)}</span>")
    sb.append("</div>$footer</div>")
}

/**
 * Where a section's steps lie in the run's one recording, in ms: from just ahead of its first step to a moment
 * past the end of its last — short of the next section's entry, which stops the app.
 */
private fun clipOf(t: ResultJson.Result, executed: List<ResultJson.Step>): Pair<Long, Long>? {
    val first = executed.firstOrNull { it.videoMs != null } ?: return null
    val last = executed.last { it.videoMs != null }
    val end = last.videoMs!! + last.durationMs + 300
    return (first.videoMs!! - 300).coerceAtLeast(0) to (t.video?.durationMs?.let { minOf(end, it) } ?: end)
}

private fun clock(ms: Long): String = "${ms / 60000}:${"%02d".format((ms / 1000) % 60)}"

internal fun SiteKit.stepsJson(r: ResultJson.Result, thumbs: Map<Int, String>): String = buildJsonArray {
    val cards = cardsOf(r)
    r.steps.filter { it.status != "SKIPPED" }.forEach { s ->
        add(buildJsonObject {
            put("n", s.n)
            // what the caption counts: the step's number in its section (the scenario, without sections)
            put("no", noOf(r, s))
            put("total", outOf(r, s))
            put("text", s.text)
            put("status", s.status)
            s.videoMs?.let { put("videoMs", it) }
            put("durationMs", s.durationMs)
            thumbs[s.n]?.let { put("thumb", it) }
            // the part of the bar it is on, and — a step that only looked — the frame to stop on: under which
            // step it stands (0: the launch), what it was held by and where that is on the screen
            put("card", cards.hostOf(s.n))
            if (looked(r, s)) {
                put("look", true)
                if (s.n in cards.underLaunch) put("rides", 0)
                else if (!cards.row(s.n)) put("rides", noOf(r, r.steps.first { it.n == cards.hostOf(s.n) }))
                put("ev", buildJsonArray { s.found.forEach { add(JsonPrimitive(it)) } })
                put("boxes", buildJsonArray {
                    boxesOf(r, s).forEach { b -> add(buildJsonObject { put("x0", b.at.x0); put("y0", b.at.y0); put("x1", b.at.x1); put("y1", b.at.y1); put("of", buildJsonArray { b.of.forEach { add(JsonPrimitive(it)) } }) }) }
                })
            } else pointsOf(s).map { it.text }.takeIf { it.isNotEmpty() }?.let { ps ->
                // a step that acted plays; a chip of it stops it on its last frame, and there only what the model pointed at is drawn
                put("boxes", buildJsonArray {
                    boxesOf(r, s).forEach { b ->
                        val of = b.of.filter { it in ps }
                        if (of.isNotEmpty()) add(buildJsonObject { put("x0", b.at.x0); put("y0", b.at.y0); put("x1", b.at.x1); put("y1", b.at.y1); put("of", buildJsonArray { of.forEach { add(JsonPrimitive(it)) } }) })
                    }
                })
            }
        })
    }
}.toString()

/** What the player says, for the script of a scenario's page (`T`). */
internal fun SiteKit.playerText() = buildJsonObject {
    put("pause", tx.pause); put("through", tx.playThrough); put("open", tx.heldOpen); put("seen", tx.heldSeen); put("none", tx.noEvidence)
    put("after", buildJsonArray { add(JsonPrimitive(tx.heldAfter.first)); add(JsonPrimitive(tx.heldAfter.second)) })
}.toString()
