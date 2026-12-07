package dev.nate.uiagent.cli

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.humanDuration
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Renders a loaded run (see [Site]) as pages — the HTML report of docs/ci.md:
 *
 *  1. Home: `index.html` — a checklist: the verdict with every check as a cell, the failures as rows (where it
 *     is, the step it stopped on, why, its frame), then the run as a table of screens that opens to each screen's
 *     scenarios and what they confirm. A screen is a group directory; a check is a `## title` section, or the
 *     scenario itself without sections ([Site.Check]).
 *  2. Screen: `<feature>/_screen.html` — the screen's spec: the frame it is entered on (`_screen.jpg`, cut from a
 *     recording) and its ways in (`setup`), then each scenario's prose and its checks as sentences with a verdict,
 *     opening to their steps.
 *  3. Scenario detail: `<feature>/<name>.<state>.html` — the md prose, the states, the steps (the failed
 *     one expanded with expected/found evidence and logcat) beside the replay: a `<video>` of replay.mp4
 *     with a step-coloured progress bar; clicking a step or a segment seeks the video to that step's
 *     `video_ms`. Without a recording the frame shows the step's screenshot instead. When tonight's LLM
 *     recording failed, the page is about *that* timeline (the agent's steps, the failed one with its
 *     actions and their frames, `record/NN.jpg`) with the recording's own mp4, and the replay of the committed
 *     trace is folded under it. A scenario with `## title` sections shows its steps under them — one foldable,
 *     numbered block per section in the order they ran, with its prose and status, the preparation (`setup: ensure`) ahead
 *     of them with what the model found or did; each block has a player of its own, playing that section's part
 *     of the run's one recording.
 *
 * Pages are self-contained apart from their assets beside them: `<name>.<state>/replay.mp4`,
 * `steps/NN.jpg` and `record/NN.jpg` (downscaled screenshots). Built inside the run directory itself
 * (`simul run --runs` does this; the page's asset directory *is* the scenario's directory) nothing is copied but the JPEGs.
 */
object SitePages {

    class Options(
        /** What the pages call the app (`--title`); default the package name from run.json. */
        val appName: String? = null,
        val thumbWidth: Int = 360,
        /** The language the pages speak of their own (config.yaml `report.lang`). */
        val text: ReportText = ReportText.En,
        /** Cuts a screen's entry frame out of a recording; the pages do without when it is not installed. */
        val ffmpeg: String = "ffmpeg",
    )

    /** [pages] are the scenarios' own pages, one per row; [screens] the page of each screen. */
    class Built(val index: File, val pages: List<File>, val rows: List<Site.Row>, val screens: List<File> = emptyList(), val text: ReportText = ReportText.En) {
        val failed get() = rows.count { it.kind == Site.Kind.FAILED }
        val recordFailed get() = rows.count { it.recordFailed }
        /** `실패 2 (녹화 실패 1) · 안 돌림 1 · 통과 7` */
        fun counts(): String = Site.Kind.entries.mapNotNull { k ->
            rows.count { it.kind == k }.let { n ->
                if (n == 0 && k != Site.Kind.PASSED) null
                else "${text.kind(k)} $n" + (if (k == Site.Kind.FAILED && recordFailed > 0) " (${text.recordFailed} $recordFailed)" else "")
            }
        }.joinToString(" · ")
    }

    /** One picture of a recording beside its page, with what to call it. */
    class Frame(val caption: String, val src: String)

    /**
     * A failed recording's pictures, copied as `<id>/record/…jpg`: the frame each step ended on (by step number) and,
     * for the step it stopped on, the frame after each action the agent took there.
     */
    class RecordFrames(val steps: Map<Int, String>, val actions: List<Frame>) {
        companion object { val NONE = RecordFrames(emptyMap(), emptyList()) }
    }

    /** The screens a mention in this run's prose can name: the run's own and those its results say they mention (where a mention ends is not in the text, see [Mentions]). */
    private var known: Set<String> = emptySet()

    /** The run's screens by name, each knowing where it is nested ([Site.screens]) — what a link to a screen or to a scenario is made from. */
    private var tree: Map<String, Site.Screen> = emptyMap()

    /** The screens of [rows], remembered for the links the pages draw. */
    private fun plant(rows: List<Site.Row>): List<Site.Screen> {
        known = rows.flatMap { r -> listOf(Mentions.norm(r.result.feature)) + r.timeline.mentions + r.timeline.tests.flatMap { it.mentions } }.toSet()
        return Site.screens(rows).also { all -> tree = all.associateBy { Mentions.norm(it.feature) }; known = known + tree.keys }
    }

    fun build(runDir: File, out: File, opts: Options = Options()): Built {
        tx = opts.text
        val run = Site.load(runDir)
        val rows = Site.classify(run, tx.entry)
        // a replay only repeats that the recording could not tell; why it could not is what the model said then
        unsureWhy = rows.flatMap { row -> row.recording?.steps.orEmpty().filter { it.status == "UNVERIFIABLE" && it.reason != null }.map { (row.id to it.n) to it.reason!! } }.toMap()
        val screens = plant(rows)
        out.mkdirs()
        val frames = rows.associate { it.id to (it.recordTimeline?.let { rec -> copyRecordFrames(rec, out, opts) } ?: RecordFrames.NONE) }
        val pages = rows.map { row -> renderDetail(run, row, rows, out, opts, frames.getValue(row.id)) }
        val links = Site.links(screens)
        // a part and a tab are read on the page of the screen they belong to: only a root and a screen opened from another have one
        val screenPages = Site.pages(screens).map { s -> renderScreen(run, s, screens, links, out, opts, entryFrame(s, out, opts)) }
        val index = File(out, "index.html").apply { writeText(renderHome(run, rows, opts, frames)) }
        return Built(index, pages, rows, screenPages, tx)
    }

    // ------------------------------------------------------------------ helpers

    /** Why a step was UNVERIFIABLE as the recording's model said it, by scenario id and step — set by [build]. */
    private var unsureWhy: Map<Pair<String, Int>, String> = emptyMap()
    private fun whyUnsure(r: ResultJson.Result, s: ResultJson.Step) = unsureWhy[r.id to s.n] ?: s.reason ?: ""

    /** What the recording's model pointed at as why a step passed — a replayed step has it from its trace. */
    private fun pointsOf(s: ResultJson.Step): List<ResultJson.Point> = if (s.status == "PASSED") s.points else emptyList()
    /** The chip of one of [pointsOf]: a button where the frame can show it ([boxed]), told apart from the rest of the evidence by its label. */
    private fun whyChip(p: ResultJson.Point, boxed: Boolean): String {
        val a = " data-k=\"${attr(tx.because)}\"" + if (p.inside > 0) " title=\"${attr(tx.groupOf(p.inside))}\"" else ""
        return if (boxed) "<button type=button class=\"ev why\"$a>${esc(p.text)}</button>" else "<span class=\"ev why\"$a>${esc(p.text)}</span>"
    }

    /** The words of the pages being built ([Options.text]) — set by [build], like [known] and [tree]. */
    private var tx: ReportText = ReportText.En

    private fun esc(s: String) = escapeHtml(s)
    /** A section by its name — the preparation by the pages' word for it (the runner calls it [ScenarioMd.PREPARATION]). */
    private fun secName(sec: ResultJson.Section) = if (sec.preparation) tx.preparation else sec.name
    private fun cap(s: String) = s.replaceFirstChar { it.titlecase() }
    /** A way in's address as the pages show it: the deeplink, or the pages' word for a plain launch. */
    private fun addr(entry: String) = esc(if (entry == ResultJson.Setup.LAUNCH) tx.appLaunch else entry)
    /** What the player says, for the script of a scenario's page (`T`). */
    private fun playerText() = buildJsonObject {
        put("pause", tx.pause); put("through", tx.playThrough); put("open", tx.heldOpen); put("seen", tx.heldSeen); put("none", tx.noEvidence)
        put("after", buildJsonArray { add(JsonPrimitive(tx.heldAfter.first)); add(JsonPrimitive(tx.heldAfter.second)) })
    }.toString()
    private fun attr(s: String) = esc(s).replace("'", "&#39;")

    /**
     * A step's sentence with what it quotes set apart: `"작품" 탭을 누른다` — the quotes are the words on the screen the step
     * taps, types or looks for, and read on their own they are the path the scenario takes. Steps only: a description's
     * quote is a sentence's quote, and the spec reads as prose.
     */
    private fun stepText(text: String): String {
        val sb = StringBuilder()
        var at = 0
        for (m in QUOTED.findAll(text)) {
            sb.append(esc(text.substring(at, m.range.first))).append("<span class=q>").append(esc(m.value)).append("</span>")
            at = m.range.last + 1
        }
        return sb.append(esc(text.substring(at))).toString()
    }
    private val QUOTED = Regex("\"[^\"]+\"")

    /** `02:14` from an ISO stamp. */
    private fun hm(iso: String?): String = iso?.takeIf { it.length >= 16 }?.substring(11, 16) ?: ""
    private fun clock(ms: Long): String = "${ms / 60000}:${"%02d".format((ms / 1000) % 60)}"
    private fun up(feature: String) = if (feature.isEmpty()) "" else "../".repeat(feature.count { it == '/' } + 1)
    private fun pageOf(r: ResultJson.Result) = r.id + ".html"
    /**
     * The page of a check that is read apart from its scenario ([apart]) — the [section]th of the run's sections —
     * next to the scenario's own, whose frames and video it plays: `<feature>/<name>.<state>.check2.html`.
     */
    private fun checkPageOf(r: ResultJson.Result, section: Int) = "${r.id}.check$section.html"
    /**
     * A check of [row] that has a page of its own: one that is another screen's — it opened that screen to see what
     * the scenario changed ([Site.Row.away]), or is a file of that screen the scenario handed over to. The scenario
     * runs it between its own sections; it is read by itself, after the change it came to see.
     */
    private fun apart(row: Site.Row, c: Site.Check) = c in row.away || c.handed
    /** The check of [row] that [sec] of its timeline [t] is; null for the preparation, or a run that is not the one the row is told by. */
    private fun checkAt(row: Site.Row, t: ResultJson.Result, sec: ResultJson.Section): Site.Check? =
        if (t === row.timeline) t.tests.indexOf(sec).takeIf { it >= 0 }?.let(row.checks::getOrNull) else null
    /** [sectionOf] the other way: the section of [row]'s timeline that its check [c] is. */
    private fun sectionAt(row: Site.Row, c: Site.Check): Int? {
        val t = row.timeline
        return row.checks.indexOf(c).takeIf { it >= 0 }?.let(t.tests::getOrNull)?.let(t.sections::indexOf)?.takeIf { it >= 0 }
    }
    /** Where a check another screen's scenario left on a place ([Site.Link]) is read with its steps: its own page — the scenario's, for one without. */
    private fun checkHref(l: Site.Link): String =
        l.check?.takeIf { apart(l.row, it) }?.let { sectionAt(l.row, it) }?.let { checkPageOf(l.row.result, it) } ?: pageOf(l.row.result)
    /** The scenario's own page under [out]: `<feature>/<name>.<state>.html`. */
    fun pageFile(out: File, r: ResultJson.Result) = File(out, pageOf(r))
    private fun chip(kind: Site.Kind, text: String = tx.kind(kind)) = "<span class=\"chip ${kind.cls}\">${esc(text)}</span>"
    private fun avatar(owner: String?) = owner?.let { "<span class=owner><span class=avatar>${esc(it.take(1).uppercase())}</span>${esc(it)}</span>" } ?: ""
    private fun nn(n: Int) = n.toString().padStart(2, '0')
    private fun cls(status: String) = when (status) { "PASSED" -> "passed"; "FAILED" -> "failed"; "UNVERIFIABLE" -> "unsure"; else -> "skipped" }
    /** One cell per step, coloured by its status — the scenario's shape at a glance. */
    private fun strip(steps: List<ResultJson.Step>) =
        "<span class=\"strip wide\">" + steps.joinToString("") { "<i class=\"${cls(it.status)}\" title=\"${it.n}. ${attr(it.text)}\"></i>" } + "</span>"
    /** A step's number as the scenario writes it: counted within its section, through the whole scenario without sections. */
    private fun noOf(r: ResultJson.Result, s: ResultJson.Step) = r.sectionOf(s.n)?.let { s.n - it.from + 1 } ?: s.n
    /** How many steps [s] is counted among: its section's, or the scenario's. */
    private fun outOf(r: ResultJson.Result, s: ResultJson.Step) = r.sectionOf(s.n)?.let { it.to - it.from + 1 } ?: r.steps.size
    /**
     * A step that only looked: it passed without a gesture, so no stretch of the recording is its own — what it read
     * is the screen the step before it left. The timeline draws it under that step ([cardsOf]) and the player stops
     * on the frame it read, where it used to play straight on into the next step (a step of one millisecond). It is
     * what the run did, not how the sentence ends: a `…확인한다` step the agent had to scroll for has a stretch of
     * its own and stays a row. A preparation's steps (`setup: ensure`) are the model's and are rows as they were.
     */
    private fun looked(r: ResultJson.Result, s: ResultJson.Step) = s.status == "PASSED" && s.actions.isEmpty() && r.sectionOf(s.n)?.preparation != true

    /** The row of the timeline each step is drawn in — its own number when it is a row — and the steps under the launch's row. */
    private class Cards(private val host: Map<Int, Int>, val underLaunch: Set<Int>) {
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
    private fun cardsOf(r: ResultJson.Result, launchRow: Boolean = r.setupEvents.isNotEmpty()): Cards {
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
        return Cards(host, under)
    }

    /** Where on the screen a piece of evidence is: the bounds of the element it names, in the device's pixels. */
    private class Box(val at: Bounds, val of: MutableList<String>)

    /**
     * What a step that only looked was held by, as places on the screen it read: the element each piece of its
     * evidence names (`필터`, `tab_wish`, `보고싶어요=selected`, `textLike≠selected`) in the step's layout — one box an element, with
     * every piece that is said of it. The player lays one over the frame it stops on, named: the one whose piece of
     * evidence is picked on the step's line.
     */
    private fun boxesOf(r: ResultJson.Result, s: ResultJson.Step): List<Box> {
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

    /** `3/7`, or `팔로우 추가 1/2` in a scenario with sections — where a step stands. */
    private fun at(r: ResultJson.Result, s: ResultJson.Step) = (r.sectionOf(s.n)?.let { "${secName(it)} " } ?: "") + "${noOf(r, s)}/${outOf(r, s)}"
    /** `7스텝 중 3에서 멈춤` / `팔로우 추가 1/2에서 멈춤` */
    private fun stoppedAt(r: ResultJson.Result) = r.failedStepOf?.takeIf { r.sections.isNotEmpty() }?.let { tx.stoppedAt(at(r, it)) }
        ?: tx.stoppedAtStep(r.failedStep ?: r.steps.size, r.steps.size)
    /** `PASSED · 4/4`, `FAILED · 3/7` — by sections when the scenario has them: `PASSED · 구간 1/2`, `FAILED · 팔로우 추가 1/2`. */
    private fun verdict(r: ResultJson.Result): String = when (r.status) {
        "PASSED" -> if (r.sections.isEmpty()) "PASSED · ${r.steps.count { it.status == "PASSED" }}/${r.steps.size}"
                    else "PASSED · ${tx.sections} ${r.tests.count { it.status == "PASSED" }}/${r.tests.size}"
        "FAILED" -> "FAILED · ${r.failedStepOf?.let { at(r, it) } ?: "${r.failedStep}/${r.steps.size}"}"
        "SKIPPED_SETUP" -> "SETUP · ${tx.notRun}"
        else -> "${tx.notRun} · ${r.reason ?: r.status}"
    }
    /** Downscale a PNG screenshot to a JPEG of [width] px; false when unreadable. */
    fun writeJpeg(png: File, dest: File, width: Int): Boolean = runCatching {
        val src = ImageIO.read(png) ?: return false
        val h = (src.height.toLong() * width / src.width).toInt().coerceAtLeast(1)
        val dst = BufferedImage(width, h, BufferedImage.TYPE_INT_RGB)
        dst.createGraphics().apply {
            setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(src, 0, 0, width, h, null)
            dispose()
        }
        dest.parentFile?.mkdirs()
        ImageIO.write(dst, "jpg", dest)
    }.getOrDefault(false)

    /** Copy a result's step frames next to its page as `<out>/<id>/<sub>/NN.jpg`; returns the relative thumbnail per step n. */
    private fun copyAssets(r: ResultJson.Result, out: File, opts: Options, sub: String = "steps"): Map<Int, String> {
        val dir = File(out, r.id)
        val thumbs = LinkedHashMap<Int, String>()
        for (s in r.steps) {
            val png = s.screenshot?.let { File(r.dir, it) }?.takeIf { it.isFile } ?: continue
            val rel = "${r.key}/$sub/${nn(s.n)}.jpg"
            if (writeJpeg(png, File(dir, "$sub/${nn(s.n)}.jpg"), opts.thumbWidth)) thumbs[s.n] = rel
        }
        return thumbs
    }

    private fun copyVideo(r: ResultJson.Result, out: File): String? {
        val src = r.video?.let { File(r.dir, it.file) }?.takeIf { it.isFile } ?: return null
        val dest = File(out, "${r.id}/replay.mp4")
        if (dest.absoluteFile != src.absoluteFile) {   // built inside the run directory: already there
            dest.parentFile?.mkdirs()
            src.copyTo(dest, overwrite = true)
        }
        return "${r.key}/replay.mp4"
    }

    /**
     * A failed recording's mp4 for its page: left where it lies and linked relatively when the pages are built inside the
     * run directory (`../record/<id>/replay.mp4` — minutes of LLM run are not copied twice into the artifact), copied to
     * `<id>/record/replay.mp4` otherwise.
     */
    private fun recordVideo(rec: ResultJson.Result, out: File): String? {
        val src = rec.video?.let { File(rec.dir, it.file) }?.takeIf { it.isFile } ?: return null
        val pageDir = File(out, rec.feature).absoluteFile
        if (src.absoluteFile.startsWith(out.absoluteFile)) return pageDir.toPath().relativize(src.absoluteFile.toPath()).toString().replace(File.separatorChar, '/')
        val dest = File(out, "${rec.id}/record/replay.mp4")
        dest.parentFile?.mkdirs()
        src.copyTo(dest, overwrite = true)
        return "${rec.key}/record/replay.mp4"
    }

    private val ACTION_FRAME = Regex("step\\d+-(\\d+)-(\\w+)-after\\.png$")

    /** The frames of a failed recording (see [RecordFrames]): `record/NN.jpg` per step, `record/NN-k.jpg` per action of the failed step. */
    private fun copyRecordFrames(rec: ResultJson.Result, out: File, opts: Options): RecordFrames {
        val steps = copyAssets(rec, out, opts, sub = "record")
        val failed = rec.failedStepOf ?: return RecordFrames(steps, emptyList())
        val actions = failed.screenshots.mapNotNull { shot ->
            val m = ACTION_FRAME.find(shot) ?: return@mapNotNull null
            val png = File(rec.dir, shot).takeIf { it.isFile } ?: return@mapNotNull null
            val name = "record/${nn(failed.n)}-${m.groupValues[1]}.jpg"
            if (writeJpeg(png, File(out, "${rec.id}/$name"), opts.thumbWidth)) Frame("${m.groupValues[1]} ${m.groupValues[2]}", "${rec.key}/$name") else null
        }
        return RecordFrames(steps, actions)
    }

    // ------------------------------------------------------------------ what the home and the screen pages share

    /** A replay's `replay broken: evidence not on screen: toast` in words; any other reason as it is. */
    private fun humanReason(reason: String?): String = reason?.let {
        Regex("^replay broken: evidence not on screen: (.+)$").find(it)?.let { m -> tx.evidenceGone(m.groupValues[1]) } ?: it
    } ?: "failed"
    private fun icon(status: String) = "<i class=\"ic ${cls(status)}\">${when (status) { "PASSED" -> "✓"; "FAILED" -> "✕"; "UNVERIFIABLE" -> "?"; else -> "–" }}</i>"
    /** One cell per check read on [screens], a scenario's together — the shape of a screen (or of the run) at a glance. */
    private fun cells(screens: List<Site.Screen>) = "<span class=cells>" + Site.rowsOf(screens).joinToString("") { row ->
        "<span title=\"${attr(row.result.title)}\">" + row.own.joinToString("") { "<i class=\"${cls(it.status)}\"></i>" } + "</span>"
    } + screens.flatMap { it.seen }.joinToString("") { "<span title=\"${attr(fromPath(it))}\"><i class=\"${cls(it.status)}\"></i></span>" } + "</span>"
    /**
     * Where a check another screen's scenario left here comes from, on the first page: the scenario and its section
     * that looked (`작품상세 › 평가하고 지우기 › 평가 뒤 활동 탭`). A check the scenario handed over to is a file of this
     * place, which the line is already under — it says the section that made the change (`… › 평가`), as the place's
     * 변경 확인 does.
     */
    private fun fromPath(l: Site.Link) =
        listOfNotNull(pathName(l.from.feature), l.row.title, l.check?.let { c -> if (c.handed) changeOf(l.row, c) else c.name }).joinToString(" › ")
    /**
     * What a scenario did that [c], one of its looks at another screen, came to see: the nearest of its own checks
     * ahead of the look — `평가` for `평가 뒤 활동 탭`. Null when the look is its first section.
     */
    private fun changeOf(row: Site.Row, c: Site.Check): String? =
        row.checks.take(row.checks.indexOf(c).coerceAtLeast(0)).lastOrNull { it !in row.away && it.title != null }?.title
    /**
     * Where a change is made, as the place [on] it shows on names it: `작품상세 › 평가` — the screen and what was done
     * there (the scenario's name where no section ahead of the look says it).
     */
    private fun changePath(l: Site.Link, on: Site.Screen?) = changeAt(l, on).let { "${it.first} › ${it.second}" }
    private fun changeAt(l: Site.Link, on: Site.Screen?): Pair<String, String> = nameOn(on, l.from.feature) to (l.check?.let { changeOf(l.row, it) } ?: l.row.title)
    /** A screen's name where [on]'s page reads it: one under that page goes without the page's own name ahead of it — `프로필 수정` on 프로필's. */
    private fun nameOn(on: Site.Screen?, feature: String) = pathName(on?.page?.feature?.let { feature.removePrefix("$it/") } ?: feature)
    /**
     * Where a check of [row] that is another screen's ([Site.Row.away]) is read: `프로필 › 활동 › 평가`, a link to
     * that place on its page.
     */
    private fun placeOf(row: Site.Row, c: Site.Check, u: String): String? {
        val own = tree[Mentions.norm(row.result.feature)]
        val to = c.mentions.firstNotNullOfOrNull { m -> tree[m]?.takeIf { it !== own } } ?: return null
        return "<a href=\"${attr(u + screenHref(to.feature))}\">${esc(pathName(to.feature))}</a>"
    }
    private fun screenPageOf(feature: String) = (if (feature.isEmpty()) "" else "$feature/") + "_screen.html"
    /** A screen's place on the page it shares with the screen it is a part or a tab of: `s:프로필_헤더`, `s:활동`. */
    private fun sid(s: Site.Screen) = "s:" + s.feature.removePrefix(s.page.feature).trimStart('/').replace(' ', '_')
    /** Where a screen is read, from the run's root: its page — and on a page it shares, its place there. */
    private fun screenHref(feature: String): String {
        val s = tree[Mentions.norm(feature)] ?: return screenPageOf(feature)
        return screenPageOf(s.page.feature) + if (s.page === s) "" else "#" + sid(s)
    }
    /** A scenario's line on its screen's page: its key, under its part or tab when the page is another screen's (two tabs may each hold an `empty`). */
    private fun anchorOf(r: ResultJson.Result): String {
        val s = tree[Mentions.norm(r.feature)]
        return if (s == null || s.page === s) r.key else sid(s).removePrefix("s:") + "/" + r.key
    }
    private fun scenarioHref(r: ResultJson.Result) = screenPageOf(tree[Mentions.norm(r.feature)]?.page?.feature ?: r.feature) + "#" + anchorOf(r)
    /** A screen's name as a path is read: `나의 왓챠 › 활동`. */
    private fun pathName(feature: String) = feature.ifEmpty { "(root)" }.replace("/", " › ")
    /** A screen's own name, without the screens above it. */
    private fun leaf(feature: String) = feature.substringAfterLast('/')

    // ---- a screen's modes ([Modes]): where a mode stands among its screen's is what its chip and the page's switch go by
    private fun modeAt(modes: List<String>, mode: String?): Int? = mode?.let { modes.indexOf(it) }?.takeIf { it >= 0 }
    /** ` data-m=1` on what is of one mode: the page's switch hides it in the others. */
    private fun modeAttr(modes: List<String>, mode: String?) = modeAt(modes, mode)?.let { " data-m=$it" } ?: ""
    private fun modeChip(modes: List<String>, mode: String?, text: String? = null) =
        modeAt(modes, mode)?.let { "<i class=\"mc m${it % 4}\">${esc(text ?: mode!!)}</i>" } ?: ""
    private fun modesOf(row: Site.Row): List<String> = tree[Mentions.norm(row.result.feature)]?.modes.orEmpty()
    /** A row's name where rows are listed one by one: one of a file's runs in each mode says what it ran on. */
    private fun titleOf(row: Site.Row) = esc(row.title) + (row.runLabel?.let { " <span class=rl>${esc(it)}</span>" } ?: "")
    private fun statusOf(rows: List<Site.Row>) = when (Site.kindOf(rows)) { Site.Kind.FAILED -> "FAILED"; Site.Kind.PASSED -> "PASSED"; Site.Kind.SETUP -> "NONE" }

    /** One line of a screen's table of what differs between its modes: its place, what it is called, where on the page it is, and by mode what that mode has there. */
    private class Diff(val place: String, val name: String, val href: String, val cells: Map<String, String>)

    /**
     * What differs between the modes of [page], top to bottom as the page is drawn: a check written per mode (the
     * files of one name, `헤더@본인` and `헤더@타인`, are one line — each mode's cell its sentence), a check only one
     * mode has, and a place only one mode has (a tab, a part, a screen that opens) as one line for all that is in
     * it. What no line names is common to the modes. Nothing here is written by hand: it is read off the modes the
     * scenarios are of.
     */
    private fun diffs(page: Site.Screen, u: String): List<Diff> {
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
    private fun modeHead(sb: StringBuilder, screen: Site.Screen) {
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
    private fun diffTable(sb: StringBuilder, screen: Site.Screen, u: String) {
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
    /** `시나리오 3 · 확인 8 · 전부 통과` of what is read on [screens]: a failure is a scenario's there, or a check another screen's scenario came there to see. */
    private fun tally(screens: List<Site.Screen>): String {
        val rows = Site.specs(Site.rowsOf(screens))
        val (p, n) = passedOn(screens)
        val failed = rows.count { it.here == Site.Kind.FAILED } + screens.sumOf { s -> s.seen.count { it.status == "FAILED" } }
        return "${tx.scenarios} ${rows.count { !it.isEntry }} · ${tx.checks} $n · ${if (failed > 0) "<b class=bad>${tx.failed} $failed</b>" else if (p == n) tx.allPassed else "${tx.passed} $p"}"
    }
    /** A screen's own page under [out]: `<feature>/_screen.html`. */
    fun screenFile(out: File, feature: String) = File(out, screenPageOf(feature))
    /** The account state a scenario starts from: its `setup`'s, else its `states:` variant. */
    private fun stateOf(r: ResultJson.Result) = r.setup?.appState ?: r.state ?: ""
    private fun entryLine(e: Site.Entry) = "<span class=entry><code class=e>${addr(e.entry)}</code>" +
        e.states.entries.joinToString("") { (state, n) -> "<span>${esc(state)} $n</span>" } + "</span>"
    /** `통과 24/25`: the checks read on [screens] that passed, of all. */
    private fun passedOn(screens: List<Site.Screen>) = Site.checksOn(screens).let { c -> c.count { it.status == "PASSED" } to c.size }
    /** Why a failed scenario none of whose checks failed did: its preparation, or a recording that left no steps. */
    private fun orphanFailure(row: Site.Row): String? {
        if (row.kind != Site.Kind.FAILED || row.checks.any { it.status == "FAILED" }) return null
        val t = row.timeline
        return t.failedStepOf?.let { f -> "${t.sectionOf(f.n)?.let(::secName) ?: tx.failed} — ${noOf(t, f)}. ${f.text} · ${humanReason(f.reason)}" } ?: row.recordFailure ?: t.reason ?: "failed"
    }
    /** Why a check is not a pass: its failed step's reason (a scenario may have more than one failed check), or why the scenario never ran. */
    private fun whyNot(row: Site.Row, c: Site.Check): String? = when (c.status) {
        "FAILED" -> c.steps.firstOrNull { it.status == "FAILED" }?.let { humanReason(it.reason) } ?: row.recordFailure ?: row.timeline.reason
        "NONE" -> row.result.reason
        else -> null
    }
    /** What a check says: its title and sentence — a scenario without sections is its own prose (its name without any). */
    private fun checkText(row: Site.Row, c: Site.Check) = (c.name?.let { "<b>${esc(it)}</b> " } ?: "") + esc(plain(c.description).ifEmpty { if (c.title == null) row.title else "" })
    /** A step that checks is what the scenario is there to confirm; the others get there. */
    private fun verifies(text: String) = text.endsWith("확인한다") || text.startsWith("Verify", ignoreCase = true)
    /** Prose with each `@화면` mention as the screen's name alone, where it is not drawn as a link. */
    private fun plain(text: String): String = Mentions.parts(text, known).joinToString("") { (t, screen) -> if (screen == null) t else leaf(t) }
    /** Prose with its `@화면` mentions drawn: a link to that screen's page when the run has it ([pages]: screen → its feature), the name alone otherwise. */
    private fun mentions(text: String, u: String, pages: Map<String, String>, here: String? = null): String =
        Mentions.parts(text, known).joinToString("") { (t, screen) ->
            when {
                screen == null -> esc(t)
                screen == here -> "<b class=\"mn here\">${esc(leaf(t))}</b>"
                pages[screen] != null -> "<a class=mn href=\"${attr(u + screenHref(pages.getValue(screen)))}\">${esc(leaf(t))}</a>"
                else -> "<span class=mn>${esc(leaf(t))}</span>"
            }
        }

    /**
     * Firebase events, each by the app's id for it (its name where the app sends none, [Site.Fired]), the name and
     * how many times on hover. An id is a link to the first page's search for it — every scenario that sends that
     * event.
     */
    private fun eventIds(events: List<Site.Fired>, u: String) = events.joinToString("") { e ->
        val find = java.net.URLEncoder.encode(e.key, "UTF-8").replace("+", "%20")
        "<a class=evid href=\"${attr("${u}index.html#q=$find")}\" data-ev=\"${attr(e.key.lowercase())}\" data-name=\"${attr(e.name.lowercase())}\" " +
            "title=\"${attr(e.name + if (e.count > 1) " ×${e.count}" else "")}\">${esc(e.key)}</a>"
    }

    /**
     * What the steps a line opens to sent, under them: the events are read where the steps are. On the line itself
     * they made every line taller than its sentence. The page's search opens the line an id it finds is in.
     */
    private fun eventLine(events: List<Site.Fired>, u: String) =
        if (events.isEmpty()) "" else "<span class=evs><span class=evk>firebase</span>${eventIds(events, u)}</span>"

    /**
     * The first page's rows do not open — a scenario's steps, and what each sent, are a click away on its own page —
     * so a row says nothing of its events until the search finds it by one: then that one, lit.
     */
    private fun foundEvents(row: Site.Row) =
        if (row.events.isEmpty()) "" else "<span class=\"evs fnd\" hidden><span class=evk>firebase</span>${eventIds(row.events, "")}</span>"

    /**
     * What a page's search does with the events, for both pages' scripts: `evFind(s)` lights the ids that match, shows
     * them on the first page's rows ([foundEvents]) and opens the lines they are under ([eventLine]) — closing again
     * what only the search had opened.
     */
    private val EV_JS = """
          document.addEventListener('click',function(e){var m=e.target.closest&&e.target.closest('details.ft>summary');if(m)m.parentNode.removeAttribute('data-by')});
          function evFind(s){
            [].slice.call(document.querySelectorAll('.evs')).forEach(function(g){var hit=false;
              [].slice.call(g.querySelectorAll('.evid')).forEach(function(a){var on=!!s&&(a.dataset.ev===s||a.dataset.name.indexOf(s)>=0);a.classList.toggle('on',on);hit=hit||on});
              if(g.classList.contains('fnd'))g.hidden=!hit});
            [].slice.call(document.querySelectorAll('details.ft')).forEach(function(d){var hit=!!d.querySelector('.evid.on');
              if(hit&&!d.open){d.open=true;d.setAttribute('data-by','q')}
              else if(!hit&&d.getAttribute('data-by')==='q'){d.open=false;d.removeAttribute('data-by')}})}
    """.trimEnd()
    /** What the search boxes say they find. */
    /** What a search finds [rows] by among their events: an id typed whole (` 530 115 `, so `53` is not `530`). */
    private fun evIds(rows: List<Site.Row>) = rows.flatMap { it.events }.map { it.key.lowercase() }.distinct().joinToString(" ", " ", " ")
    /** The names of the events [rows] sent, for a search by a part of one (`view`). */
    private fun evNames(rows: List<Site.Row>) = rows.flatMap { it.events }.map { it.name.lowercase() }.distinct().joinToString(" ")

    // ------------------------------------------------------------------ home

    /**
     * The first page is a checklist: the verdict with every check as a cell, what has to be looked at (each failure with
     * the step it stopped on and why, each scenario that never ran), then the whole run as a table of screens — a row a
     * screen, opening to its scenarios and what each confirms. However many scenarios, it is as long as there are screens.
     */
    fun renderHome(run: Site.Run, rows: List<Site.Row>, opts: Options, frames: Map<String, RecordFrames> = emptyMap()): String {
        val app = opts.appName ?: run.app ?: "app"
        val build = run.results.firstNotNullOfOrNull { it.appVersion } ?: run.summary?.appVersionName
        val failed = rows.filter { it.kind == Site.Kind.FAILED }
        val setup = rows.filter { it.kind == Site.Kind.SETUP }
        val passed = rows.filter { it.kind == Site.Kind.PASSED }
        val all = plant(rows)
        val links = Site.links(all)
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
            setup.isNotEmpty() -> "setup" to cap("${tx.notRun} ${setup.size}")
            else -> "passed" to cap(tx.allPassed)
        }
        sb.append("<header class=\"gate $tone\"><div class=kicker>${esc(app)}${build?.let { " ${esc(it)}" } ?: ""} · ${esc(run.date)} ${esc(hm(run.summary?.startedAt ?: run.results.firstOrNull()?.startedAt))}</div>")
        sb.append("<div class=grow><h1>$verdict</h1><div class=chips>")
        if (failed.isNotEmpty() && setup.isNotEmpty()) sb.append("<span class=\"chip big setup\">${tx.notRun} ${setup.size}</span>")
        sb.append("<span class=\"chip big passed\">${tx.passed} ${passed.size}</span>")
        val recFailed = rows.count { it.recordFailed }
        if (recFailed > 0) sb.append("<span class=\"chip big failed\">${tx.recordFailed} $recFailed</span>")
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
        sb.append("<section><div class=sh><h2>${tx.needsAttention}</h2><span class=dim>${tx.nItems(todo.size)}${if (failed.isNotEmpty()) " · ${tx.stoppedStepAndWhy}" else ""}</span></div>")
        if (todo.isEmpty()) sb.append("<p class=dim>${tx.allPassedLine(passed.size, run.record != null)}</p>")
        else {
            sb.append("<div class=todo>")
            for (row in failed) failureRow(sb, row, frames[row.id] ?: RecordFrames.NONE, if (row.isEntry) rows.count { Site.waitsFor(it, row.result.feature) } else 0)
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
        sb.append("<script>").append(HOME_JS).append("</script>")
        sb.append("</main><footer class=dim>generated by simul $AGENT_VERSION</footer></body></html>\n")
        return sb.toString()
    }

    /**
     * A failed scenario, as a row: the frame it stopped on, where it is (screen › scenario › section), the step and why.
     * When tonight's recording failed the row is about that — how far the agent got, the step it gave up on — and the
     * replay (of yesterday's trace, if any) is one dim line.
     */
    private fun failureRow(sb: StringBuilder, row: Site.Row, frames: RecordFrames, waiting: Int = 0) {
        val r = row.result
        val rec = row.recordTimeline
        val t = row.timeline
        val step = t.failedStepOf
        val prefix = r.feature.let { f -> if (f.isEmpty()) "" else "$f/" }
        val thumb = rec?.failedStep?.let { frames.steps[it] }?.let { prefix + it }
            ?: step?.n?.takeIf { rec == null }?.let { "${r.id}/steps/${nn(it)}.jpg" }?.takeIf { step.screenshot != null }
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

    /** A scenario that never ran (its setup failed, or it has no trace): not a verdict on the app. */
    private fun setupRow(sb: StringBuilder, row: Site.Row) {
        val r = row.result
        sb.append("<article class=frow><div class=\"shot none\"></div><div class=body><div class=path>${chip(Site.Kind.SETUP)}<a href=\"${attr(scenarioHref(r))}\">${esc(pathName(r.feature))}</a><span>›</span><a class=title href=\"${attr(pageOf(r))}\">${titleOf(row)}</a></div>")
        sb.append("<div class=note>${esc(r.reason ?: "setup failed")}${tx.environmentProblem}</div></div><div class=side><span>${esc(stateOf(r))}</span></div></article>")
    }

    /** One scenario under its screen's row: its name, the state it starts from, what it confirms — each check with its sentence. */
    private fun scenarioRow(sb: StringBuilder, row: Site.Row, within: String = "") {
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
    private fun stoppedElsewhere(row: Site.Row, c: Site.Check, u: String) =
        tx.checkOfFailed(placeOf(row, c, u) ?: esc(c.name ?: "")) + if (row.own.any { it.status != "PASSED" }) tx.restNotRun else ""

    /**
     * A check another screen's scenario came to this screen to see ([Site.Screen.seen]), under this screen's row:
     * the scenario it is a section of — a link to its steps — and what it says.
     */
    private fun seenRow(sb: StringBuilder, l: Site.Link, within: String) {
        val r = l.row.result
        val k = when (l.status) { "PASSED" -> Site.Kind.PASSED; "FAILED" -> Site.Kind.FAILED; else -> Site.Kind.SETUP }.cls
        val q = listOf(l.row.title, r.title, r.name, l.check?.title ?: "").joinToString(" ").lowercase()
        sb.append("<tr class=\"sub $k\" data-q=\"${attr(q)}\" data-ev=\"  \"><td><i class=\"dot $k\"></i>${if (within.isEmpty()) "" else "<span class=dim>${esc(within)}</span>"}<a href=\"${attr(checkHref(l))}\">${esc(fromPath(l))}</a></td>")
        sb.append("<td class=dim>${esc(l.check?.appState ?: stateOf(r))}</td><td colspan=3><span class=cl><span class=\"${cls(l.status)}\">${icon(l.status)}<span>${esc(plain(l.text))}")
        if (l.status == "FAILED") l.check?.let { whyNot(l.row, it) }?.let { sb.append("<br><span class=reason>${esc(it)}</span>") }
        sb.append("</span></span></span></td><td class=\"r dim\"></td></tr>")
    }

    // ------------------------------------------------------------------ screen

    /**
     * A screen's page reads as its spec, in the order it is read every day: how one gets here — its way in
     * (`_entry.md`) and the checks of other screens that walk here — then what other screens change that shows
     * here, then the screen's own scenarios, a line each, those of another account under that account. The lines
     * from other screens are shown here and counted where they are written. A scenario opens to its prose and
     * checks, a check to its steps (the `…확인한다` ones set apart); steps and video are a click away, on the
     * scenario's own page.
     *
     * A screen with screens nested in it reads as it is laid out: its parts one under another, each the same way,
     * its tabs as tabs — a row to click, a panel each — and the screens that open from it as cards to their own pages.
     */
    private fun renderScreen(run: Site.Run, screen: Site.Screen, screens: List<Site.Screen>, links: List<Site.Link>, out: File, opts: Options, frame: String?): File {
        val app = opts.appName ?: run.app ?: "app"
        val u = up(screen.feature)
        val on = Site.rowsOf(screen.onPage)
        val pages = screens.associate { Mentions.norm(it.feature) to it.feature }
        val sb = StringBuilder()
        head(sb, "${screen.name} · $app", u)
        // the screens above it, each a link to where it is read
        val above = generateSequence(screen.parent) { it.parent }.toList().reversed()
            .joinToString("") { "<a href=\"${attr(u + screenHref(it.feature))}\">${esc(it.label)}</a><span>/</span>" }
        sb.append("<div class=topbar><div class=inner><span class=brand>simul</span><nav class=crumbs><a href=\"${u}index.html\">${esc(app)}</a><span>/</span>$above<b>${esc(if (screen.parent == null) screen.name else screen.label)}</b></nav><span class=right>${esc(run.date)}</span></div></div><main class=screen>")

        // ---- the screens of the run: the roots, and under the one this page is in, what is nested in it
        sb.append("<nav class=snav aria-label=\"${tx.screen}\"><input type=search id=q placeholder=\"${tx.find}\" aria-label=\"${tx.find}\">")
        for (s in Site.pages(screens).filter { it.parent == null }) {
            val its = Site.rowsOf(s.subtree)
            val kind = Site.kindOn(s.subtree)
            val (sp, sn) = passedOn(s.subtree)
            val q = (s.name + " " + s.subtree.joinToString(" ") { it.label } + " " + its.joinToString(" ") { it.title } + " " + evNames(its)).lowercase()
            sb.append("<a${if (s === screen) " class=on" else ""} href=\"${attr(u + screenPageOf(s.feature))}\" data-q=\"${attr(q)}\" data-ev=\"${attr(evIds(its))}\"><i class=\"dot ${kind.cls}\"></i><span class=nm>${esc(s.name)}</span><span class=\"c${if (kind == Site.Kind.FAILED) " bad" else ""}\">$sp/$sn</span></a>")
            if (s === screen.root && (s.children.isNotEmpty() || s.slots.isNotEmpty())) navKids(sb, s, screen, u)
        }
        sb.append("</nav><div class=doc${if (screen.modes.isNotEmpty()) " data-mode=all" else ""}>")

        // ---- the screen: what it looks like when entered
        sb.append("<header class=shead>")
        if (frame != null) sb.append("<img src=\"${attr(frame)}\" alt=\"${tx.entryShot}\">")
        sb.append("<div class=b><span class=eyebrow>${tx.screen}</span><h1>${esc(if (screen.parent == null) screen.name else screen.label)}</h1>")
        // without a way in of its own, where its scenarios start is all there is to say about getting here
        if (screen.entry == null && screen.entries.isNotEmpty()) sb.append("<div class=ents>${screen.entries.joinToString("") { entryLine(it) }}</div>")
        val nested = listOfNotNull(
            screen.parts.size.takeIf { it > 0 }?.let { "${tx.parts} $it" }, screen.tabs.size.takeIf { it > 0 }?.let { "${tx.tabCount} $it" },
            screen.opens.size.takeIf { it > 0 }?.let { "${tx.opensHere} $it" },
        ).joinToString("") { " · $it" }
        sb.append("<span class=dim>${tally(screen.onPage)} · ${esc(humanDuration(on.sumOf { it.timeline.durationMs }))}$nested</span>")
        if (screen.modes.isNotEmpty()) modeHead(sb, screen)
        sb.append("</div></header>")

        if (screen.modes.isNotEmpty()) diffTable(sb, screen, u)
        screenBody(sb, screen, u, pages, links)

        sb.append("</div><script>").append(SCREEN_JS).append("</script>")
        sb.append("</main><footer class=dim>generated by simul $AGENT_VERSION</footer></body></html>\n")
        val file = screenFile(out, screen.feature)
        file.parentFile?.mkdirs()
        file.writeText(sb.toString())
        return file
    }

    /** What is nested in [s], under its line in the list of screens: its parts, its tabs set apart, the screens that open from it — and theirs, where this page is. */
    private fun navKids(sb: StringBuilder, s: Site.Screen, current: Site.Screen, u: String) {
        fun line(c: Site.Screen, cls: String) {
            val its = Site.rowsOf(c.subtree)
            val kind = Site.kindOn(c.subtree)
            val (p, n) = passedOn(c.subtree)
            val q = (c.label + " " + its.joinToString(" ") { it.title } + " " + evNames(its)).lowercase()
            sb.append("<a class=\"k$cls${if (c === current) " cur" else ""}\" href=\"${attr(u + screenHref(c.feature))}\" data-q=\"${attr(q)}\" data-ev=\"${attr(evIds(its))}\"><i class=\"dot ${kind.cls}\"></i><span class=nm>${esc(c.label)}</span><span class=\"c${if (kind == Site.Kind.FAILED) " bad" else ""}\">$p/$n</span></a>")
            // a part's own parts; what is under a screen that opens from here only on that screen's pages
            if ((c.children.isNotEmpty() || c.slots.isNotEmpty()) && (c.place != Site.Place.OPENS || c.subtree.contains(current))) navKids(sb, c, current, u)
        }
        sb.append("<div class=kids>")
        for (slot in s.slots) {
            if (slot.part != null) { line(slot.part, ""); continue }
            sb.append("<div class=tg><span class=tgl>${tx.tabs}</span>")
            for (c in slot.tabs) line(c, " tab")
            sb.append("</div>")
        }
        for (c in s.opens) line(c, " open")
        sb.append("</div>")
    }

    /**
     * A screen as it is read, wherever it is drawn — on its own page, or as a part or a tab on another's: how one
     * gets here and what other screens change that shows here, its parts, its own scenarios, its tabs, and the
     * screens that open from it.
     */
    private fun screenBody(sb: StringBuilder, screen: Site.Screen, u: String, pages: Map<String, String>, links: List<Site.Link>) {
        val here = Mentions.norm(screen.feature)

        val byState = screen.scenarios.groupBy { stateOf(it.result) }
        val main = screen.entry?.let { stateOf(it.result) }?.takeIf { it in byState } ?: byState.maxByOrNull { it.value.size }?.key

        // ---- how one gets here: the place's own way in, and the checks of other screens that walk here
        incomingBlocks(sb, links.filter { it.to == here && it.from !== screen && !it.look }, here, u, pages) { screen.ways.forEach { entryRows(sb, screen, it, u) } }
        // ---- how what it shows changes: what other screens do, and what was seen here after
        changeBlock(sb, screen, u, pages)

        // ---- the screen's own scenarios: those of the account most of them run in, then each other account's
        fun ownScenarios() {
            // a part is a panel with its name on the band: its own checks need no heading under it
            val own = when (screen.place) { Site.Place.TAB -> tx.inThisTab; Site.Place.PART -> null; else -> tx.onThisScreen }
            for ((state, rows) in byState.entries.sortedBy { it.key != main }) {
                val title = if (state == main) own else "${tx.asOtherAccount} <code class=e>${esc(state.ifEmpty { tx.noAccount })}</code>"
                sb.append("<section class=blk>${title?.let { "<h3>$it</h3>" } ?: ""}<div class=fl>")
                // what the modes share first, then what each does its own way, then what one alone has — not by file name,
                // which scatters them. Where a place has more than what its modes share, each of the three is under a
                // small heading; a place of common checks only reads as it always did. In a place only one mode has,
                // the place says the mode: neither a heading nor its lines say it again
                val bunches = Site.bunches(Site.lines(rows), screen.modes, screen.scenarios)
                val headed = screen.only == null && bunches.any { it.differs || it.mode != null }
                // a check written per mode (`헤더@본인`, `헤더@타인`) reads as one: its name once, a sentence a mode under it
                fun pairs(a: List<Site.Row>?, b: List<Site.Row>?) = a != null && b != null && a.size == 1 && b.size == 1 &&
                    a[0].mode != null && b[0].mode != null && a[0].base == b[0].base && single(a[0]) && single(b[0])
                for (bunch in bunches) {
                    if (headed) {
                        val what = when { bunch.mode != null -> modeChip(screen.modes, bunch.mode, tx.only(bunch.mode)); bunch.differs -> tx.differsByMode; else -> tx.common }
                        sb.append("<div class=gb${modeAttr(screen.modes, bunch.mode)}><div class=gl>$what<span class=gn>${bunch.names}</span></div>")
                    }
                    val lines = bunch.lines
                    lines.forEachIndexed { i, g ->
                        if (g[0].ranIn != null) sameLine(sb, g, u, pages)
                        // under a heading that names the one mode, a line does not name it again
                        else scenarioLine(sb, g[0], u, pages, chip = screen.only == null && !(headed && bunch.mode != null),
                            pair = (if (pairs(lines.getOrNull(i - 1), g)) " cont" else "") + (if (pairs(g, lines.getOrNull(i + 1))) " lead" else ""))
                    }
                    if (headed) sb.append("</div>")
                }
                sb.append("</div></section>")
            }
        }

        // ---- what it is made of, top to bottom as it is drawn: a part is read as a screen is, the tabs as tabs — the
        // one with a failure open. The screen's own scenarios (moving between its tabs, …) sit right above the row of
        // tabs, and after its parts when it has none.
        val tabsAt = screen.slots.indexOfFirst { it.tabs.isNotEmpty() }
        for ((i, slot) in screen.slots.withIndex()) {
            if (i == tabsAt) ownScenarios()
            val part = slot.part
            if (part != null) {
                val mark = part.only?.takeIf { screen.only == null }?.let { modeChip(part.modes, it, tx.only(it)) } ?: ""
                sb.append("<section class=part id=\"${attr(sid(part))}\"${modeAttr(part.modes, part.only)}><div class=ph><h2>${esc(part.label)}</h2>$mark<span class=dim>${tally(part.onPage)}</span></div>")
                screenBody(sb, part, u, pages, links)
                sb.append("</section>")
                continue
            }
            val tabs = slot.tabs
            val open = tabs.firstOrNull { Site.kindOn(it.onPage) == Site.Kind.FAILED } ?: tabs.first()
            sb.append("<section class=\"part tabpart\"><div class=ph><span class=pk>${tx.tabs}</span><h2>${tabs.joinToString(" / ") { esc(it.label) }}</h2><span class=dim>${tally(tabs.flatMap { it.onPage })}</span></div>")
            sb.append("<div class=tabrow role=tablist aria-label=\"${attr(tx.tabsOf(screen.label))}\">")
            for (t in tabs) {
                val (p, n) = passedOn(t.onPage)
                sb.append("<button type=button role=tab class=\"${Site.kindOn(t.onPage).cls}\" id=\"${attr("tab-" + sid(t))}\" aria-controls=\"${attr(sid(t))}\" aria-selected=${t === open}${modeAttr(t.modes, t.only)}><span class=tn>${esc(t.label)}</span>${t.only?.let { modeChip(t.modes, it, tx.only(it)) } ?: ""}<span class=tc>$p/$n</span></button>")
            }
            sb.append("</div>")
            for (t in tabs) {
                sb.append("<div role=tabpanel id=\"${attr(sid(t))}\" aria-labelledby=\"${attr("tab-" + sid(t))}\"${modeAttr(t.modes, t.only)}${if (t === open) "" else " hidden"}><div class=tphead><b>${esc(t.label)}</b>${t.only?.let { modeChip(t.modes, it, tx.tabOnlyInMode(it)) } ?: ""}<span class=dim>${tally(t.onPage)}</span></div>")
                screenBody(sb, t, u, pages, links)
                sb.append("</div>")
            }
            sb.append("</section>")
        }
        if (tabsAt < 0) ownScenarios()

        // ---- the screens that open from it: each has a page of its own
        val opens = screen.opens
        if (opens.isNotEmpty()) {
            sb.append("<section class=blk><h3>${tx.opensHere}</h3><div class=opens>")
            for (o in opens) {
                val kind = Site.kindOn(o.subtree)
                val (p, n) = passedOn(o.subtree)
                val status = when (kind) { Site.Kind.FAILED -> "FAILED"; Site.Kind.PASSED -> "PASSED"; Site.Kind.SETUP -> "NONE" }
                // how it opens is what its way in says of itself
                val how = o.entry?.timeline?.description?.takeIf { it.isNotEmpty() }?.let { "<span class=oh>${esc(plain(it))}</span>" } ?: ""
                val what = Site.rowsOf(o.onPage).filterNot { it.isEntry }.joinToString(" · ") { esc(it.title) }
                val mark = o.only?.let { "<span class=oh>${modeChip(o.modes, it, tx.only(it))}</span>" } ?: ""
                sb.append("<a class=\"oc ${kind.cls}\" href=\"${attr(u + screenPageOf(o.feature))}\"${modeAttr(o.modes, o.only)}>${icon(status)}<b>${esc(o.label)}</b><span class=\"c${if (kind == Site.Kind.FAILED) " bad" else ""}\">$p/$n</span>$mark$how<span class=on>$what</span></a>")
            }
            sb.append("</div></section>")
        }
    }

    /**
     * 들어오는 길 of the screen [here] — a part of another is one: its own way in ([entry] draws it, when it has
     * one), then the checks of other screens that walked here ([ways]) — theirs, shown here too.
     */
    private fun incomingBlocks(sb: StringBuilder, ways: List<Site.Link>, here: String, u: String, pages: Map<String, String>, entry: () -> Unit) {
        val own = StringBuilder().also { mark -> val at = sb.length; entry(); mark.append(sb.substring(at)); sb.setLength(at) }
        if (own.isNotEmpty() || ways.isNotEmpty()) {
            sb.append("<section class=blk>${blockHead(tx.waysIn, ways)}<div class=ways>").append(own)
            for (l in ways) linkRow(sb, l, u, pages, here)
            sb.append("</div></section>")
        }
    }

    /** A block's heading on a screen's page: how many of the lines from other screens failed, and a note. */
    private fun blockHead(title: String, links: List<Site.Link>, note: String? = null): String {
        val failed = links.count { it.status == "FAILED" }
        val hn = listOfNotNull(if (failed > 0) "<b class=bad>${tx.failed} $failed</b>" else null, note).joinToString(" · ")
        return "<h3>$title${if (hn.isNotEmpty()) " <span class=hn>$hn</span>" else ""}</h3>"
    }

    /**
     * The screen's way in, as the first lines of its page. When its steps only check — the address opens the screen —
     * it is the screen's deeplink; with steps that move, the screen has no deeplink of its own and the way in is the
     * address and those steps. Either way it says how many of the screen's scenarios start from it, and when it failed,
     * that they were not run.
     */
    private fun entryRows(sb: StringBuilder, screen: Site.Screen, row: Site.Row, u: String) {
        val r = row.result
        val t = row.timeline
        val addr = r.setup?.entry?.let { "<code class=e>${addr(it)}</code>" } ?: ""
        val more = " <a class=more href=\"${attr(u + pageOf(r))}\">${tx.stepsVideo}</a>"
        // a way in that is one mode's: marked with it, and gone when the page shows another mode
        val dm = modeAttr(screen.modes, row.mode)
        val mc = modeChip(screen.modes, row.mode)
        if (t.steps.isEmpty()) {
            sb.append("<div class=\"in skipped\"$dm>${icon("NONE")}<span class=ip>${mc}${tx.entry}</span><span class=it>$addr <span class=st2>${esc(r.reason ?: tx.didNotRun)}</span></span></div>")
            return
        }
        val status = if (row.kind == Site.Kind.PASSED) "PASSED" else "FAILED"
        // a part has no way in of its own: its scenarios start from this one too
        val here = Mentions.norm(screen.feature)
        val under = screen.subtree.flatMap { it.scenarios }
        val waiting = under.count { Site.waitsFor(it, here, row.mode) }
        val from = under.count { it.result.setup?.via?.let(Mentions::norm) == here && (row.mode == null || it.result.setup?.mode == row.mode) } + waiting
        val note = if (from > 0) "<span class=st2>${tx.startHere(from)}</span>" else ""
        val why = if (status != "FAILED") "" else
            "<br><span class=reason>${esc(t.failedStepOf?.let { f -> "${noOf(t, f)}. ${f.text} · ${humanReason(f.reason)}" } ?: row.recordFailure ?: t.reason ?: "failed")}" +
                (if (waiting > 0) tx.couldNotRun(waiting) else "") + "</span>"
        val moves = t.steps.filterNot { verifies(it.text) }
        if (moves.isEmpty()) {
            sb.append("<div class=\"in ${cls(status)}\"$dm>${icon(status)}<span class=ip>${mc}${tx.deeplink}</span><span class=it>$addr<span class=st2>${tx.opensDirectly}</span>$note$more$why</span></div>")
        } else {
            sb.append("<div class=\"in skipped\"$dm><i class=\"ic none\">–</i><span class=ip>${mc}${tx.deeplink}</span><span class=it>${tx.none}</span></div>")
            sb.append("<div class=\"in ${cls(status)}\"$dm>${icon(status)}<span class=ip>${mc}${tx.entry}</span><span class=it>${tx.openThen(addr, moves.joinToString(" / ") { stepText(it.text) })}$note$more$why</span></div>")
        }
    }

    /** A check of another screen that mentions this one, as a line here: where it is written (a link to it), and what it says. */
    private fun linkRow(sb: StringBuilder, l: Site.Link, u: String, pages: Map<String, String>, here: String) {
        val path = listOfNotNull(pathName(l.from.feature), l.row.title, l.check?.name).joinToString(" › ") { esc(it) }
        // seen in one mode of this screen: marked with it, and gone when the page shows another. In a place only one
        // mode has, the place says the mode and the line does not say it again
        val modes = tree[here]?.modes.orEmpty()
        val mark = if (generateSequence(tree[here]) { it.parent }.any { it.only != null }) "" else modeChip(modes, l.mode)
        sb.append("<div class=\"in ${cls(l.status)}\"${modeAttr(modes, l.mode)}>${icon(l.status)}<a class=ip href=\"${attr(u + scenarioHref(l.row.result))}\">$path</a><span class=it>$mark${mentions(l.text, u, pages, here)}")
        if (l.status == "FAILED") (l.check?.let { whyNot(l.row, it) } ?: orphanFailure(l.row))?.let { sb.append("<br><span class=reason>${esc(it)}</span>") }
        sb.append("</span></div>")
    }

    /**
     * 변경 확인 of a place: how what it shows changes from elsewhere, a line a change — where it is made (`작품상세 ›
     * 평가`, a link to that scenario) and what was seen here after it. The lines are this place's checks
     * ([Site.Screen.seen]): counted with its own and read nowhere else. They sit ahead of the place's own scenarios,
     * as its ways in do. One seen in one mode of the place is marked with that mode and gone when the page shows
     * another — the whole block with it where every line was seen in that mode — unless the place is one only that
     * mode has, which says the mode itself.
     */
    private fun changeBlock(sb: StringBuilder, screen: Site.Screen, u: String, pages: Map<String, String>) {
        val seen = screen.seen
        if (seen.isEmpty()) return
        val here = Mentions.norm(screen.feature)
        val failed = seen.count { it.status == "FAILED" }
        val marks = generateSequence(screen) { it.parent }.none { it.only != null }
        fun modeOf(l: Site.Link) = l.mode?.takeIf { marks && it in screen.modes }
        val one = seen.map { modeOf(it) }.distinct().singleOrNull()
        sb.append("<section class=\"blk chg\"${modeAttr(screen.modes, one)}><h3><span class=cgt>${tx.changes}</span><span class=hn>${seen.size}${if (failed > 0) " · <b class=bad>${tx.failed} $failed</b>" else ""}</span></h3><div class=ways>")
        for (l in seen) {
            val mode = modeOf(l)
            sb.append("<div class=\"in ${cls(l.status)}\"${modeAttr(screen.modes, mode)}>${icon(l.status)}<a class=ip href=\"${attr(u + checkHref(l))}\" title=\"${tx.checkStepsVideo}\">${changeAt(l, screen).let { (at, what) -> "${esc(at)} › <b>${esc(what)}</b>" }}</a>")
            // what the check was handed to look for, after its sentence: `작품 치이카와`
            val given = l.check?.given.orEmpty().entries.joinToString("") { (k, v) -> "<span class=cgv>${esc(k)} ${esc(v)}</span>" }
            sb.append("<span class=it>${modeChip(screen.modes, mode)}${mentions(l.text, u, pages, here)}$given${l.check?.appState?.let { " <span class=to>${tx.asAccount(esc(it))}</span>" } ?: ""}")
            if (l.status == "FAILED") (l.check?.let { whyNot(l.row, it) } ?: orphanFailure(l.row))?.let { sb.append("<br><span class=reason>${esc(it)}</span>") }
            sb.append("</span></div>")
        }
        sb.append("</div></section>")
    }
    /** What the pages call the checks of a change made on another screen: on the place they show (its block) and on the scenario that makes the change (its count). */

    /** What a scenario of several checks says ahead of them: its prose, its preparation, and why it did not run or failed outside a check. */
    private fun scenarioNotes(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>) {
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
    private fun checkLines(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>) {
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
    private fun awayChip(cs: List<Site.Check>): String {
        val failed = cs.count { it.status == "FAILED" }
        return "<span class=\"flm${if (failed > 0) " failed" else ""}\">${tx.changes} <b>${cs.size}</b>${if (failed > 0) " · ${tx.failed} $failed" else ""}</span>"
    }

    /**
     * A scenario that changes what other screens show ([Site.Row.away]) on its own screen's page: one line — what it
     * does here, in order, with its looks at other screens as a count between them: `평가 → 변경 확인 4 → 삭제`.
     * What the looks saw is read on the screens they looked at. Opened, each of its own checks with its sentence and
     * steps, and where the looks went. It is open when it did not pass here or a look failed.
     */
    private fun flowLine(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>, chip: Boolean = true) {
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
    private fun scenarioMeta(row: Site.Row, u: String): String =
        "<span class=fm>${esc(listOf(stateOf(row.result), humanDuration(row.timeline.durationMs)).filter { it.isNotEmpty() }.joinToString(" · "))} · <a class=more href=\"${attr(u + pageOf(row.result))}\">${tx.stepsVideo}</a></span>"

    /** `확인 3 · 실패 1` of one scenario. */
    private fun checkTally(row: Site.Row): String {
        val (p, n) = row.own.let { c -> c.count { it.status == "PASSED" } to c.size }
        val failed = row.own.count { it.status == "FAILED" }
        return "${tx.checks} $n · ${if (failed > 0) "<b class=bad>${tx.failed} $failed</b>" else if (p == n) tx.allPassed else "${tx.passed} $p"}"
    }

    /**
     * A scenario of several checks (`##` sections) on its screen's page: a block of its own — its name and how its
     * checks stand, its prose, then every check as a line, read without opening anything. A check opens to its steps.
     */
    private fun scenarioGroup(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>, chip: Boolean = true) {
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
    private fun scenarioLine(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>, chip: Boolean = true, pair: String = "") {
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
    private fun single(row: Site.Row) = row.checks.let { it.size == 1 && it[0].title == null }

    /**
     * What the runs [g] of one file were run on, under its sentence: `주인: 구름 · WATCHA` — a name of the mode's
     * values the file names and each mode's value for it, the run that did not pass saying so. It says the data
     * and nothing of modes: the line is one behaviour.
     */
    private fun ranLine(g: List<Site.Row>): String {
        val modes = modesOf(g[0])
        return "<span class=ran>" + g[0].data.keys.withIndex().joinToString(", ") { (i, name) ->
            esc(name) + ": " + g.joinToString("<span class=sep> · </span>") { r ->
                val not = if (i > 0) null else when (r.kind) { Site.Kind.FAILED -> "bad" to " ${tx.failed}"; Site.Kind.SETUP -> "off" to " ${tx.notRun}"; Site.Kind.PASSED -> null }
                "<span${not?.let { " class=${it.first}" } ?: ""}${modeAttr(modes, r.ranIn)}>${esc(r.data[name] ?: r.ranIn ?: "")}${not?.second ?: ""}</span>"
            }
        } + "</span>"
    }

    /** The other runs' anchors on the line the runs [g] of one file share, so a link to any of them lands on it. */
    private fun anchors(g: List<Site.Row>) = g.drop(1).joinToString("") { "<a id=\"${attr(anchorOf(it.result))}\"></a>" }

    /**
     * A file that runs in each mode on that mode's data ([Site.Row.ranIn]) on its screen's page: one line, as any
     * scenario common to the modes is — the same behaviour — with what it was run on under its sentence
     * ([ranLine]). Opened, each run's steps, which are where the data shows.
     */
    private fun sameLine(sb: StringBuilder, g: List<Site.Row>, u: String, pages: Map<String, String>) {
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
    private fun sameGroup(sb: StringBuilder, g: List<Site.Row>, u: String, pages: Map<String, String>) {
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
    private fun stepList(sb: StringBuilder, steps: List<ResultJson.Step>) {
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
     * The frame a screen is entered on — cut from a recording of one of its scenarios at the moment its first step
     * began (the recording starts when setup is done) — as `<feature>/_screen.jpg`; null without a recording or ffmpeg.
     */
    private fun entryFrame(screen: Site.Screen, out: File, opts: Options): String? {
        // a scenario's recording starts on the screen; the way in's starts where the app was opened, before it got there
        // a screen that only holds its parts is seen through the first of them that was recorded
        val its = Site.rowsOf(screen.onPage)
        for (row in its.filterNot { it.isEntry } + its.filter { it.isEntry }) {
            val t = row.timeline
            val mp4 = t.video?.let { File(t.dir, it.file) }?.takeIf { it.isFile } ?: continue
            val at = t.steps.firstOrNull { it.videoMs != null }?.videoMs ?: continue
            val dest = File(out, (if (screen.feature.isEmpty()) "" else "${screen.feature}/") + "_screen.jpg")
            dest.parentFile?.mkdirs()
            // one try: without ffmpeg, or with a file it cannot read, the other scenarios would fail the same way
            return runCatching {
                dev.nate.uiagent.runProcess(listOf(opts.ffmpeg, "-y", "-loglevel", "error", "-ss", "%.3f".format(at / 1000.0), "-i", mp4.path,
                    "-frames:v", "1", "-vf", "scale=${opts.thumbWidth}:-2", "-q:v", "4", dest.path), 30_000)
                "_screen.jpg".takeIf { dest.isFile && dest.length() > 0 }
            }.getOrNull()
        }
        return null
    }

    // ------------------------------------------------------------------ detail

    /**
     * The scenario's page is about one timeline: the recording's when it failed tonight (every step the agent did,
     * the one it stopped on expanded with its actions and their frames), else the replay's with its mp4. A failed
     * recording's page keeps the replay of the committed trace folded under it — it says whether yesterday's path still
     * works, nothing about tonight's failure.
     */
    private fun renderDetail(run: Site.Run, row: Site.Row, all: List<Site.Row>, out: File, opts: Options, frames: RecordFrames): File {
        val r = row.result
        val rec = row.recordTimeline
        val t = rec ?: r
        val app = opts.appName ?: run.app ?: "app"
        val replayVideo = copyVideo(r, out)
        val thumbs = if (rec != null) frames.steps else copyAssets(r, out, opts)
        val video = if (rec != null) recordVideo(rec, out) else replayVideo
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
        sb.append("<span class=right><span class=dim>${esc(".simul/scenarios/${r.file}")}</span></span></div></header>")

        // ---- the timeline and what plays it: one player beside the steps, or — a scenario with sections — one in every
        // section's block, so each of its scenarios is read with its own video
        val heading = if (rec != null) tx.todaysRecording else "STEPS"
        val hint = if (video != null) tx.hintPlay else tx.hintStill
        val download = if (video != null) "<div class=btns><a class=btn href=\"${attr(video)}\" download>${tx.downloadMp4}</a></div>" else ""
        if (t.sections.isEmpty()) {
            sb.append("<div class=cols data-scope><section class=steps><h2>$heading</h2>")
            if (t.steps.isEmpty()) sb.append("<p class=dim>${tx.noReplay} — ${esc(t.reason ?: t.status)}</p>")
            setupRow(sb, t)
            timeline(sb, t, filmAt = rec?.failedStep, film = frames.actions)
            sb.append("</section><aside class=replay><h2>${if (rec != null) tx.recHeading else "REPLAY"} · ${esc(hm(t.startedAt))}</h2>")
            player(sb, t, t.steps, video, thumbs, footer = "<div class=dim>$hint</div>$download")
            sb.append("</aside></div>")
        } else {
            sb.append("<section class=\"steps grouped\"><h2>$heading<span class=hint>${tx.perSectionVideo} · $hint</span></h2>")
            flowStrip(sb, t, playable = video != null, row = row)
            setupRow(sb, t)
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
        sb.append("<script>const STEPS=").append(stepsJson(t, thumbs)).append(";const T=").append(playerText()).append(";").append(JS).append("</script>")
        sb.append("</main><footer class=dim>generated by simul $AGENT_VERSION</footer></body></html>\n")
        val file = pageFile(out, r)
        file.parentFile?.mkdirs()
        file.writeText(sb.toString())
        // the checks it left on other screens, each on a page of its own
        t.sections.forEachIndexed { i, sec ->
            val c = checkAt(row, t, sec)?.takeIf { apart(row, it) } ?: return@forEachIndexed
            File(out, checkPageOf(r, i)).writeText(renderCheck(row, t, i, c, app, run.date, video, thumbs, filmAt = rec?.failedStep, film = frames.actions))
        }
        return file
    }

    /**
     * `PASSED · 구간 2/2` and, beside it, `변경 확인 1/1`: a scenario whose checks on other screens are read apart
     * ([apart]) says how it went on its own screen and how many of those places showed the change — a failure that
     * is only theirs is said on their chip. Any other scenario says [whole], as it always did.
     */
    private fun verdictChips(row: Site.Row, r: ResultJson.Result, whole: String): String {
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
    private fun checkName(row: Site.Row, c: Site.Check): Pair<String?, String> {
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
    private fun checkRows(sb: StringBuilder, row: Site.Row, r: ResultJson.Result, block: List<ResultJson.Section>) {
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
    private fun renderCheck(row: Site.Row, t: ResultJson.Result, section: Int, c: Site.Check, app: String, date: String, video: String?, thumbs: Map<Int, String>, filmAt: Int?, film: List<Frame>): String {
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
        sb.append("<div class=row><span class=right><span class=dim>${esc(".simul/scenarios/${sec.file ?: r.file}")}</span></span></div></header>")

        // ---- the change, then the check
        sb.append("<div class=chain>")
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
        sb.append("<script>const STEPS=").append(stepsJson(t, thumbs)).append(";const T=").append(playerText()).append(";").append(JS).append("</script>")
        sb.append("</main><footer class=dim>generated by simul $AGENT_VERSION</footer></body></html>\n")
        return sb.toString()
    }

    /** What the players of a page play: the run's mp4 (null without a recording — then each step's frame, [thumbs]). */
    private class Players(val video: String?, val thumbs: Map<Int, String>)

    /**
     * A player for [steps]: the recording with a bar of the steps under it (a click on a step or its part of the bar
     * seeks there), or without a recording the frame each step ended on. [clip] makes it one section's: it plays only
     * the part of the run's one mp4 its steps span ([clipOf]) and counts its time from there.
     */
    private fun player(sb: StringBuilder, t: ResultJson.Result, steps: List<ResultJson.Step>, video: String?, thumbs: Map<Int, String>, clip: Boolean = false, footer: String = "") {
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

    /**
     * The sections of a run as one line, in the order they ran — a scenario's sections are one flow, each building
     * on what the one before it changed, so where it stopped and what did not run after that is read here before
     * any block is: `준비 → 1 평가 2.4s → 2 평가 뒤 활동 탭 → …`. Each links to its block below. With a recording
     * ([playable]) a button plays them through — each section's part of the video in its own block, one after the
     * other, the page following — as the one flow they are.
     */
    private fun flowStrip(sb: StringBuilder, r: ResultJson.Result, playable: Boolean, row: Site.Row? = null) {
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
    private fun startOf(r: ResultJson.Result, sec: ResultJson.Section): String {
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
    private fun timeline(sb: StringBuilder, r: ResultJson.Result, interactive: Boolean = true, filmAt: Int? = null, film: List<Frame> = emptyList(), players: Players? = null, row: Site.Row? = null) {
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
        if (players != null) sb.append("<div class=\"secgrid${if (away.isNotEmpty()) " chain" else ""}\">")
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

    /** The rows of [steps]: one for each step that stands by itself ([cards]), with the steps that only looked after it under it. */
    private fun stepRows(sb: StringBuilder, r: ResultJson.Result, steps: List<ResultJson.Step>, cards: Cards, interactive: Boolean = true, filmAt: Int? = null, film: List<Frame> = emptyList(), prep: Boolean = false) {
        for (s in steps) if (cards.row(s.n)) stepRow(sb, r, s, interactive, if (s.n == filmAt) film else emptyList(), prep, under = steps.filter { it.n != s.n && cards.hostOf(it.n) == s.n })
    }

    /**
     * One step. A failed one is expanded: expected vs actual evidence, what the agent did there (a recording: the
     * actions in order and the frame after each, [film]) and logcat around the failing moment. [interactive] rows
     * drive the player; the folded replay under a failed recording is static.
     */
    private fun stepRow(sb: StringBuilder, r: ResultJson.Result, s: ResultJson.Step, interactive: Boolean = true, film: List<Frame> = emptyList(), prep: Boolean = false, under: List<ResultJson.Step> = emptyList()) {
        // what the row is, as the run has it: something was done (행동), or the screen was only read (확인) — a step
        // that failed or was skipped without doing anything says neither
        val kind = when {
            prep && s.status != "SKIPPED" -> tx.kindPrep
            s.actions.isNotEmpty() -> tx.kindAction
            s.status == "PASSED" -> tx.kindCheck
            s.status == "UNVERIFIABLE" -> "?"
            s.status == "FAILED" -> "✕"
            else -> "–"
        }
        val target = s.actions.lastOrNull()?.let { it.target ?: it.tool }?.let { "→ ${esc(it)} · " } ?: ""
        val attrs = if (interactive) " data-step=${s.n}${s.videoMs?.let { " data-video-ms=$it" } ?: ""}" else ""
        sb.append("<div class=\"step ${cls(s.status)}${if (interactive) "" else " static"}\"$attrs><div class=line><span class=kind>$kind</span><div class=text><div class=mono><span class=n>${noOf(r, s)}.</span> ${stepText(s.text)}")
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
            else -> "SKIPPED"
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
            if (s.actions.isNotEmpty() || film.isNotEmpty()) {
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
    private fun lookLine(sb: StringBuilder, r: ResultJson.Result, s: ResultJson.Step, interactive: Boolean) {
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
    private fun setupRow(sb: StringBuilder, r: ResultJson.Result) {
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
    private fun eventsBlock(sb: StringBuilder, events: List<ResultJson.Event>, fromMs: Long) {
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

    private fun stepsJson(r: ResultJson.Result, thumbs: Map<Int, String>): String = buildJsonArray {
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

    // ------------------------------------------------------------------ page chrome

    private fun head(sb: StringBuilder, title: String, up: String) {
        sb.append("<!doctype html><html lang=\"${tx.code}\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>").append(esc(title)).append("</title>")
        sb.append("<link rel=\"stylesheet\" href=\"https://fonts.googleapis.com/css2?family=IBM+Plex+Sans+KR:wght@400;500;600&family=IBM+Plex+Mono:wght@400;500&display=swap\">")
        sb.append("<style>").append(CSS).append("</style></head><body>")
    }

    /**
     * One player per `[data-scope]` — the page, or each section of a scenario that has them: the scope's step rows and
     * its player's bar seek its video, which plays only its own window of the mp4 (`data-from`/`data-to`, ms) and
     * shows its time from there (the metadata may be in before this runs — a local file's usually is — so the window
     * is applied either way). Starting one pauses the others. `.chain` plays the scopes through: from the first, each
     * to the end of its window and on to the next one that is open, the page scrolling to it; anything the reader
     * does to a player or a step ends that. The strip marks the section that is playing. A step that only looked
     * (`look`) does not play: its click stops the video on the frame it read — the end of the step, where its layout was
     * taken — with its evidence boxed where it is on that screen and the rest of the screen dimmed ([boxesOf]; the boxes are in the device's pixels, which
     * are the recording's), until something plays again. While it plays, the row that is marked is the one whose
     * stretch it is in; the lines under a row have none.
     */
    private val JS = """
        (function(){
          function byN(n){for(var i=0;i<STEPS.length;i++)if(STEPS[i].n==n)return STEPS[i];return null}
          function fmt(ms){ms=Math.max(0,ms|0);return Math.floor(ms/60000)+':'+('0'+Math.floor(ms/1000)%60).slice(-2)}
          var videos=[],clips=[],chain=false,chainBtn=document.querySelector('.chain');
          function chained(on){chain=on;if(chainBtn)chainBtn.textContent=on?T.pause:T.through}
          function next(c){var i=clips.indexOf(c)+1;while(i<clips.length&&clips[i].sc.open===false)i++;if(i<clips.length)clips[i].start();else chained(false)}
          function strip(sc,on){var a=sc.id?document.querySelector('.flow a[href="#'+sc.id+'"]'):null;if(a)a.classList.toggle('on',on)}
          [].slice.call(document.querySelectorAll('[data-scope]')).forEach(function(sc){
            var pl=sc.querySelector('.player');if(!pl)return;
            var v=pl.querySelector('video'),frame=pl.querySelector('.frame'),cap=pl.querySelector('.caption'),heldCap=pl.querySelector('.caption.held'),still=pl.querySelector('img.still'),time=pl.querySelector('.time'),play=pl.querySelector('.play');
            var rows=[].slice.call(sc.querySelectorAll('.step[data-step],.sub[data-step]')),cards=[].slice.call(sc.querySelectorAll('.step')),segs=[].slice.call(pl.querySelectorAll('.segments i[data-step]'));
            var mine=rows.map(function(r){return byN(+r.dataset.step)}).filter(Boolean);
            var from=pl.dataset.from?+pl.dataset.from:0,to=pl.dataset.to?+pl.dataset.to:null,held=null,pick=null;
            function end(){return to!=null?to:((v&&v.duration*1000)||0)}
            function mark(n){var s=byN(n),el=null;rows.forEach(function(r){if(r.dataset.step==n)el=r});var card=el&&(el.classList.contains('step')?el:el.closest('.step'));
              cards.forEach(function(c){c.classList.toggle('on',c===card)});rows.forEach(function(r){if(r.classList.contains('sub'))r.classList.toggle('on',r===el)});
              segs.forEach(function(g){g.classList.toggle('on',!!s&&g.dataset.step==s.card)});if(s&&cap)cap.textContent=s.no+'/'+s.total+' · '+s.text;if(s&&still&&s.thumb)still.src=s.thumb}
            // a step that only looked: the frame it read, with what it was held by drawn where it is on that screen
            function boxes(s){[].slice.call(frame.querySelectorAll('.evbox')).forEach(function(b){b.remove()});if(!s||!v||!v.videoWidth||!s.boxes||pick==null)return;
              var k=Math.min(frame.clientWidth/v.videoWidth,frame.clientHeight/v.videoHeight),ox=(frame.clientWidth-v.videoWidth*k)/2,oy=(frame.clientHeight-v.videoHeight*k)/2;
              s.boxes.forEach(function(b){if(b.of.indexOf(pick)<0)return;var d=document.createElement('div'),l=document.createElement('b');d.className='evbox'+((b.x0+b.x1)/2>v.videoWidth/2?' r':'')+(b.y0*k<18?' low':'');
                d.style.left=(ox+b.x0*k)+'px';d.style.top=(oy+b.y0*k)+'px';d.style.width=((b.x1-b.x0)*k)+'px';d.style.height=((b.y1-b.y0)*k)+'px';l.textContent=pick;d.appendChild(l);frame.appendChild(d)})}
            // one piece of evidence at a time (a list and its first cell start on one corner, and two names there cover each other): the chip that is
            // picked on the step's line — the first that has a place on the screen, until another is clicked
            function chips(s){return s?[].slice.call(sc.querySelectorAll('.sub[data-step="'+s.n+'"] button.ev,.step[data-step="'+s.n+'"]>.line button.ev')):[]}
            function hold(s,e){[].slice.call(sc.querySelectorAll('button.ev.on')).forEach(function(c){c.classList.remove('on')});held=s;var cs=chips(s);pick=s?(e!=null?e:cs.length?cs[0].textContent:null):null;
              cs.forEach(function(c){c.classList.toggle('on',c.textContent===pick)});if(frame)boxes(s);
              if(heldCap)heldCap.textContent=s?(s.rides>0?T.after[0]+s.rides+T.after[1]:s.rides===0?T.open:T.seen)+' · '+(pick!=null?pick:s.ev&&s.ev.length?'+ '+s.ev.join(', '):T.none):''}
            function seek(ms){v.currentTime=ms/1000;v.play().catch(function(){})}
            function show(s,e){if(s.look||e!=null){v.pause();v.currentTime=Math.max(from,Math.min(s.videoMs+s.durationMs,end()-80))/1000;hold(s,e)}else{hold(null);seek(s.videoMs)}}
            function go(n,e){var s=byN(n);if(!s)return;mark(n);if(!v||s.videoMs==null)return;if(v.readyState>=1)show(s,e);else v.addEventListener('loadedmetadata',function(){show(s,e)},{once:true})}
            rows.forEach(function(r){r.addEventListener('click',function(e){var x=e.target.closest('a,details,code,pre');if(x&&r.contains(x))return;var sub=e.target.closest('.sub[data-step]');if(sub&&sub!==r)return;var chip=e.target.closest('button.ev');chained(false);go(+r.dataset.step,chip&&r.contains(chip)?chip.textContent:null)})});
            segs.forEach(function(s){s.addEventListener('click',function(){chained(false);go(+s.dataset.step)})});
            if(mine.length)mark(mine[0].n);
            if(!v)return;
            videos.push(v);
            var clip={sc:sc,start:function(){sc.scrollIntoView({behavior:'smooth',block:'start'});if(v.readyState>=1)seek(from);else v.addEventListener('loadedmetadata',function(){seek(from)},{once:true})}};
            clips.push(clip);
            function shown(){if(time)time.textContent=fmt(v.currentTime*1000-from)+' / '+fmt(end()-from)}
            function ready(){if(v.currentTime*1000<from)v.currentTime=from/1000;shown()}
            if(v.readyState>=1)ready();else v.addEventListener('loadedmetadata',ready,{once:true});
            v.addEventListener('timeupdate',function(){var t=v.currentTime*1000,cur=null;if(to!=null&&t>=to&&!v.paused){var on=chain;v.pause();if(on)next(clip)}if(held){shown();return}for(var i=0;i<mine.length;i++){if(mine[i].card==mine[i].n&&mine[i].videoMs!=null&&mine[i].videoMs<=t+50)cur=mine[i]}if(cur)mark(cur.n);shown()});
            window.addEventListener('resize',function(){if(held)boxes(held)});
            v.addEventListener('play',function(){hold(null);play.textContent='❚❚';strip(sc,true);videos.forEach(function(o){if(o!==v)o.pause()})});
            v.addEventListener('pause',function(){play.textContent='▶';strip(sc,false)});
            v.addEventListener('ended',function(){if(chain)next(clip)});
            function toggle(){chained(false);if(!v.paused){v.pause();return}var t=v.currentTime*1000;if(t<from-50||t>=end()-100)v.currentTime=from/1000;v.play().catch(function(){})}
            play.addEventListener('click',toggle);v.addEventListener('click',toggle);
          });
          if(chainBtn)chainBtn.addEventListener('click',function(){
            if(chain){chained(false);videos.forEach(function(o){o.pause()});return}
            for(var i=0;i<clips.length;i++)if(clips[i].sc.open!==false){chained(true);clips[i].start();return}
          });
        })();
    """.trimIndent()

    /**
     * The home's table: a screen's row opens its scenarios, `실패만` keeps the failures, and the search narrows it — to
     * the screens whose name it is in, whole, and to the scenarios it finds by name or by a Firebase event they send:
     * the event's id typed whole, or a part of its name. The event found shows beside the scenario, lit (a click on it
     * clears the search). The address keeps what is searched (`#q=530`), so the other pages' ids — and a link passed on — open it.
     */
    private val HOME_JS = """
        (function(){
          var q=document.getElementById('q'),of=document.getElementById('onlyfail'),gs=[].slice.call(document.querySelectorAll('tbody.g'));
$EV_JS
          gs.forEach(function(g){g.querySelector('tr.srow').addEventListener('click',function(e){if(e.target.closest('a'))return;g.classList.toggle('open')})});
          function run(){
            var s=q.value.trim().toLowerCase();
            gs.forEach(function(g){
              var whole=!!s&&g.dataset.q.indexOf(s)>=0,some=false;
              [].slice.call(g.querySelectorAll('tr.sub')).forEach(function(r){
                var m=!!s&&(r.dataset.q.indexOf(s)>=0||r.dataset.ev.indexOf(' '+s+' ')>=0);
                r.classList.toggle('m',m);some=some||m;
              });
              g.hidden=!!s&&!whole&&!some;g.classList.toggle('hit',whole);g.classList.toggle('some',!whole&&some);
            });
            evFind(s);
            try{history.replaceState(null,'',s?'#q='+encodeURIComponent(s):location.pathname+location.search)}catch(e){}
          }
          function fromHash(){var m=/^#q=(.*)${'$'}/.exec(location.hash);if(!m||!q)return;q.value=decodeURIComponent(m[1]);run();q.closest('section').scrollIntoView()}
          if(q){
            q.addEventListener('input',run);
            document.addEventListener('click',function(e){var a=e.target.closest('a.evid');if(!a)return;e.preventDefault();q.value=q.value.trim().toLowerCase()===a.dataset.ev?'':a.textContent;run()});
            window.addEventListener('hashchange',fromHash);fromHash();
          }
          if(of)of.addEventListener('click',function(){of.setAttribute('aria-pressed',document.body.classList.toggle('onlyfail'))});
        })();
    """.trimIndent()

    /**
     * A screen page's list of screens, narrowed by the search — by name, or to the screens a scenario of which sends
     * the Firebase event searched for (its id typed whole, a part of its name), whose ids on this page light up, the lines they are under opened — and its tabs: a click opens a tab's panel, the arrow
     * keys move along the row, and a link to something inside a panel (`#s:활동`, a scenario's line) opens the panel
     * it is in before the page goes there.
     */
    private val SCREEN_JS = """
        (function(){
          var q=document.getElementById('q'),as=[].slice.call(document.querySelectorAll('.snav a'));
$EV_JS
          if(q)q.addEventListener('input',function(){var s=q.value.trim().toLowerCase();
            as.forEach(function(a){a.hidden=!!s&&a.dataset.q.indexOf(s)<0&&a.dataset.ev.indexOf(' '+s+' ')<0});
            evFind(s)});
          function pick(tab){
            [].slice.call(tab.parentNode.querySelectorAll('[role=tab]')).forEach(function(b){
              var on=b===tab;b.setAttribute('aria-selected',on);document.getElementById(b.getAttribute('aria-controls')).hidden=!on;
            });
          }
          var doc=document.querySelector('.doc[data-mode]'),seg=[].slice.call(document.querySelectorAll('.seg button'));
          function shown(el){var m=el.getAttribute('data-m'),cur=doc.getAttribute('data-mode');return cur==='all'||m===null||m===cur}
          function mode(to){
            doc.setAttribute('data-mode',to);seg.forEach(function(o){o.setAttribute('aria-pressed',o.dataset.set===to)});
            [].slice.call(document.querySelectorAll('[role=tablist]')).forEach(function(l){
              var ts=[].slice.call(l.querySelectorAll('[role=tab]')),on=ts.filter(function(t){return t.getAttribute('aria-selected')==='true'})[0];
              if(on&&!shown(on)){var n=ts.filter(shown)[0];if(n)pick(n)}
            });
          }
          seg.forEach(function(b){b.addEventListener('click',function(){mode(b.dataset.set)})});
          function reveal(){
            var id=decodeURIComponent(location.hash.slice(1)),el=id&&document.getElementById(id);
            if(!el)return;
            if(doc)for(var h=el;h;h=h.parentElement)if(h.getAttribute&&h.hasAttribute('data-m')&&!shown(h)){mode('all');break}
            for(var p=el;p;p=p.parentElement){
              if(p.getAttribute&&p.getAttribute('role')==='tabpanel')pick(document.getElementById(p.getAttribute('aria-labelledby')));
              if(p.tagName==='DETAILS')p.open=true;
            }
            el.scrollIntoView();
            as.forEach(function(a){if(a.classList.contains('k'))a.classList.toggle('cur',a.getAttribute('href').split('#')[1]===location.hash.slice(1)||decodeURIComponent(a.getAttribute('href').split('#')[1]||'')===id)});
          }
          document.addEventListener('click',function(e){var t=e.target.closest('[role=tab]');if(t)pick(t)});
          document.addEventListener('keydown',function(e){
            var t=e.target.closest&&e.target.closest('[role=tab]');
            if(!t||(e.key!=='ArrowRight'&&e.key!=='ArrowLeft'))return;
            var ts=[].slice.call(t.parentNode.querySelectorAll('[role=tab]')),n=ts[(ts.indexOf(t)+(e.key==='ArrowRight'?1:ts.length-1))%ts.length];
            n.focus();pick(n);
          });
          window.addEventListener('hashchange',reveal);reveal();
        })();
    """.trimIndent()

    /**
     * The pages' one stylesheet. Every colour is a token: the palette is the dark one, and the light one where the
     * reader's system asks for light — a rule sets no colour of its own (the video's letterbox aside).
     */
    private val CSS = """
        :root{color-scheme:dark;--bg:#161614;--card:#1F1F1D;--fg:#ECECE8;--ink2:#D2D2CC;--dim:#A6A6A0;--faint:#7E7E78;--line:#2C2C29;--line2:#3B3B37;--code:#252523;--panel:#252523;--chipbg:#2C2C29;--hover:#252523;--onfg:#161614;--chg:#E3A552;--chgbg:#2B2416;--onchg:#1E1505;
          --fail:#E0645B;--failfg:#F2A39C;--failbg:#3B1E1B;--onfail:#1B0C0A;--warn:#D9A040;--warnfg:#F0C678;--warnbg:#3A2C12;--info:#7FB0E8;--infobg:#1B2A3D;--ok:#5DB88F;--okfg:#9AD8BA;--okbg:#1C3328;--logbg:#0E0E0D;--logfg:#E6E6E2;--m0:#C3A8F5;--m0bg:#2B2342;--m1:#7FB0E8;--m1bg:#1B2A3D;--m2:#6CC5C9;--m2bg:#17333A}
        @media(prefers-color-scheme:light){:root{color-scheme:light;--bg:#F4F4F1;--card:#FFFFFF;--fg:#1B1B1A;--ink2:#3A3A37;--dim:#5A5A56;--faint:#8A8A84;--line:#E2E2DD;--line2:#D6D6D0;--code:#F4F4F1;--panel:#ECECE7;--chipbg:#E8E8E3;--hover:#FAFAF8;--onfg:#FFFFFF;--chg:#B5650A;--chgbg:#FBF2E4;--onchg:#FFFFFF;
          --fail:#B3261E;--failfg:#8A1C14;--failbg:#FBE9E7;--onfail:#FFFFFF;--warn:#D08A1A;--warnfg:#7A4A00;--warnbg:#FCEFD6;--info:#1F4E8C;--infobg:#E4EEF9;--ok:#2E7D5B;--okfg:#1F5A3C;--okbg:#E3EFE8;--logbg:#1B1B1A;--logfg:#E6E6E2;--m0:#5A3DA6;--m0bg:#EEE9FA;--m1:#1F4E8C;--m1bg:#E4EEF9;--m2:#136A70;--m2bg:#E0F1F2}}
        *{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--fg);font:14px/1.5 'IBM Plex Sans KR',system-ui,-apple-system,'Apple SD Gothic Neo',sans-serif}
        a{color:inherit}main{max-width:1200px;margin:0 auto;padding:28px 24px 48px;display:flex;flex-direction:column;gap:32px}main.detail{gap:24px}
        .topbar{background:var(--card);border-bottom:1px solid var(--line)}.topbar .inner{max-width:1200px;margin:0 auto;padding:0 24px;display:flex;flex-wrap:wrap;align-items:center;gap:24px;min-height:56px}
        .brand{font-weight:600;font-size:16px}.apps a{padding:6px 12px;border-radius:6px;color:var(--dim);text-decoration:none}.apps a.on{background:var(--fg);color:var(--onfg);font-weight:500}
        .crumbs{display:flex;gap:8px;color:var(--dim);font-size:13px}.crumbs b{color:var(--fg);font-weight:500}.right{margin-left:auto;display:flex;gap:12px;align-items:center;color:var(--dim);font-size:13px}
        h1{margin:0;font-size:26px;font-weight:600;letter-spacing:-.01em}h2{margin:0;font-size:17px;font-weight:600}h3{margin:14px 0 4px;font-size:14px}h4{margin:0 0 4px;font-size:11px;color:var(--faint);font-weight:600;letter-spacing:.04em}
        .kicker,.dim{color:var(--dim);font-size:13px}.mono,.code,code,pre{font-family:'IBM Plex Mono',ui-monospace,Menlo,monospace;font-size:12.5px}
        .chip{display:inline-block;font-size:11px;font-weight:600;letter-spacing:.04em;padding:2px 8px;border-radius:4px;white-space:nowrap}.chip.big{font-size:13px;padding:6px 12px;border-radius:6px}
        .chip.failed{color:var(--failfg);background:var(--failbg)}.chip.changed{color:var(--warnfg);background:var(--warnbg)}.chip.rerecord{color:var(--info);background:var(--infobg)}.chip.passed{color:var(--okfg);background:var(--okbg)}.chip.setup{color:var(--dim);background:var(--chipbg)}
        .sh{display:flex;align-items:baseline;gap:12px;flex-wrap:wrap;margin-bottom:12px}
        .strip i{display:inline-block;width:10px;height:10px;border-radius:2px;background:var(--line2)}.strip{display:inline-flex;gap:3px;vertical-align:middle}.strip.wide i{width:16px;height:14px}.strip i.passed{background:var(--ok)}.strip i.changed{background:var(--warn)}.strip i.failed{background:var(--fail)}.strip i.none,.strip i.skipped{background:var(--line2)}
        .reason{color:var(--failfg)}
.osnote{color:var(--faint);font-size:12.5px}.q{font-weight:600}ol.st li .q{color:var(--fg)}ol.st li.failed .q,ol.st li.skipped .q{color:inherit}
        .owner{display:inline-flex;align-items:center;gap:6px}.avatar{width:20px;height:20px;border-radius:50%;background:var(--dim);color:var(--onfg);font-size:10px;display:inline-flex;align-items:center;justify-content:center;font-weight:600}
        .btns{display:flex;gap:8px;flex-wrap:wrap}.btn{flex:1;text-align:center;padding:7px 10px;border-radius:6px;border:1px solid var(--line2);background:var(--card);color:var(--fg);font-size:13px;text-decoration:none;cursor:pointer;white-space:nowrap}.btn.primary{border-color:var(--fg);background:var(--fg);color:var(--onfg);font-weight:500}
        .dot{display:inline-block;width:8px;height:8px;border-radius:50%;background:var(--line2);flex-shrink:0}.dot.failed{background:var(--fail)}.dot.passed{background:var(--ok)}
        main.detail header{display:flex;flex-direction:column;gap:14px}main.detail header .row{display:flex;align-items:center;gap:12px;flex-wrap:wrap}.desc{margin:0;max-width:760px;color:var(--ink2);line-height:1.7}
        .tabs{display:flex;gap:4px;background:var(--chipbg);padding:3px;border-radius:8px}.tabs a{padding:6px 14px;border-radius:6px;color:var(--dim);font-size:13px;display:flex;align-items:center;gap:6px;text-decoration:none}.tabs a[aria-selected=true]{background:var(--card);color:var(--fg);font-weight:500}
        .cols{display:flex;flex-wrap:wrap;gap:20px;align-items:flex-start}section.steps{flex:1 1 560px;min-width:0;display:flex;flex-direction:column;gap:10px}aside.replay{flex:0 1 380px;min-width:300px;display:flex;flex-direction:column;gap:10px;position:sticky;top:12px}
        section.steps h2,aside.replay h2{font-size:13px;color:var(--dim);letter-spacing:.04em;margin-bottom:4px}section.steps h2 .hint{margin-left:12px;font-weight:400;font-size:12px;letter-spacing:0}
        .flow{display:flex;flex-wrap:wrap;align-items:center;gap:6px;font-size:12.5px}.flow>i{font-style:normal;color:var(--faint)}.flow a{display:inline-flex;align-items:baseline;gap:6px;padding:4px 10px;border-radius:6px;border:1px solid var(--line2);background:var(--card);color:var(--dim);text-decoration:none}.flow a b{font-weight:600}.flow a span{font-size:11.5px;opacity:.75}
        .flow a.passed{background:var(--okbg);border-color:transparent;color:var(--okfg)}.flow a.failed{background:var(--failbg);border-color:var(--fail);color:var(--failfg)}.flow a.skipped{background:transparent;border-style:dashed}.flow a.prep.passed{background:var(--chipbg);color:var(--dim)}.flow a.on{outline:2px solid var(--fg);outline-offset:1px}.flow .chain{flex:0 0 auto;margin-left:auto;padding:4px 12px;font-size:12.5px}
        .chip.chgc{color:var(--chg);background:var(--chgbg)}.flow a.chg{background:var(--chgbg);border-color:color-mix(in srgb,var(--chg) 45%,var(--line));color:var(--chg)}.flow a.chg.failed{background:var(--failbg);border-color:var(--fail);color:var(--failfg)}
        .chain{display:flex;flex-direction:column;gap:0}.secgrid.chain{padding-left:0;gap:0}.secgrid.chain::before{display:none}.secgrid.chain .sec>summary .ord{position:static}
        .conn{position:relative;min-height:34px;margin:0 0 6px 23px;border-left:2px solid var(--line2);display:flex;align-items:center}.conn::after{content:'';position:absolute;left:-6px;bottom:-1px;border:5px solid transparent;border-top:7px solid var(--line2);border-bottom:0}
        .conn span{margin-left:14px;padding:6px 0;font-size:12px;color:var(--faint)}.conn span code{font-size:11.5px}.conn.dashed{border-left-style:dashed}
        .csrc{display:grid;grid-template-columns:auto minmax(0,1fr) auto;align-items:center;gap:6px 12px;padding:12px 14px;border-radius:10px;text-decoration:none;color:var(--ink2);background:var(--chgbg);border:1px solid color-mix(in srgb,var(--chg) 35%,var(--line));box-shadow:inset 3px 0 0 var(--chg)}
        .csrc:hover{border-color:var(--chg)}.csrc .cgt{align-self:start;margin-top:1px}.csm{display:flex;flex-direction:column;gap:3px;min-width:0}.csp{display:flex;align-items:center;gap:7px;flex-wrap:wrap;font-size:13.5px}.csp b{color:var(--fg);font-weight:600}
        .csp .ic.passed{background:none;color:var(--ok)}.css{font-size:13px;color:var(--dim)}.csrc.failed{background:var(--failbg);border-color:var(--fail);box-shadow:inset 3px 0 0 var(--fail)}.csrc.failed .csp,.csrc.failed .csp b{color:var(--failfg)}
        .cgo{font-size:12px;color:var(--faint);white-space:nowrap}.csrc:hover .cgo,.ckw:hover .cgo{color:var(--fg)}.csrc:focus-visible,.ckw:focus-visible{outline:2px solid var(--fg);outline-offset:2px}
        .ckb{gap:6px;scroll-margin-top:12px}.ckb>h3{display:flex;align-items:center;flex-wrap:wrap;gap:4px 0}.ckh{margin-left:12px;font-weight:400;letter-spacing:0;color:var(--faint)}.ckr{overflow:hidden}
        .ckw{display:grid;grid-template-columns:18px minmax(0,1fr) auto;gap:10px;align-items:start;padding:10px 12px;text-decoration:none;color:var(--ink2)}.ckw+.ckw{border-top:1px solid color-mix(in srgb,var(--chg) 22%,var(--line))}.ckw:hover{background:color-mix(in srgb,var(--chg) 9%,transparent)}
        .ckm{display:flex;flex-wrap:wrap;gap:2px 12px;min-width:0;font-size:13px}.ckp b{color:var(--fg);font-weight:600}.cks{color:var(--dim)}.ckw .reason{flex-basis:100%;font-size:12.5px;color:var(--failfg)}.ckw.failed .ckp,.ckw.failed .ckp b{color:var(--failfg)}
        @media(max-width:560px){.csrc{grid-template-columns:auto minmax(0,1fr)}.csrc .cgo{grid-column:2}.ckw{grid-template-columns:18px minmax(0,1fr)}.ckw .cgo{grid-column:2}}
        .secgrid{position:relative;display:flex;flex-direction:column;gap:12px;padding-left:36px}.secgrid::before{content:'';position:absolute;left:11px;top:18px;bottom:18px;width:2px;background:var(--line2)}
        .secgrid details.sec{position:relative;min-width:0;container:sec/inline-size;scroll-margin-top:12px}.secgrid details.sec+details.sec{margin:0}.secgrid .sec>summary .ord{position:absolute;left:-36px;top:11px}
        .scols{display:flex;gap:16px;align-items:flex-start}.ssteps{flex:1 1 0;min-width:0;display:flex;flex-direction:column;gap:10px}.scols .player{flex:0 0 240px;padding:10px;gap:8px;position:sticky;top:12px}.scols .caption{font-size:10.5px}.scols .play{width:28px;height:28px}
        .sfrom{margin:0 2px;font-size:12.5px;line-height:1.6;color:var(--dim)}
        @container sec (max-width:519.98px){.secgrid .scols{flex-direction:column;align-items:stretch;gap:10px}.secgrid .ssteps{display:contents}.secgrid .scols .sdesc,.secgrid .scols .sfrom,.secgrid .scols .snote{order:-2}.secgrid .scols .player{order:-1;flex:none;position:static}.secgrid .scols .frame{width:min(100%,240px);align-self:center}
          .secgrid .sec .sinfo{margin-left:0;flex-basis:100%;text-align:left;order:9}}
        .whole{display:flex;align-items:center;gap:12px;flex-wrap:wrap;margin-top:4px}.whole .btn{flex:0 0 auto}
        .step{background:var(--card);border:1px solid var(--line);border-radius:8px;padding:12px 14px;cursor:pointer}.step.on{border-color:var(--fg);box-shadow:0 0 0 1px var(--fg)}.step.skipped{opacity:.55;cursor:default;border-style:dashed;border-color:var(--line2)}.step.failed{border-color:var(--fail);box-shadow:0 0 0 3px var(--failbg)}.step.static{cursor:default}
        .step .line{display:flex;gap:12px}.step .icon{flex-shrink:0;width:22px;height:22px;border-radius:50%;display:inline-flex;align-items:center;justify-content:center;font-size:12px;font-weight:700;background:var(--okbg);color:var(--okfg)}.step.failed .icon{background:var(--fail);color:var(--onfail)}.step.skipped .icon{background:var(--chipbg);color:var(--faint)}
        .step .text{flex:1;min-width:0;display:flex;flex-direction:column;gap:3px}.step .n{color:var(--faint)}.criterion{color:var(--dim)}.step .meta{font-size:12px;color:var(--dim)}.step.failed .meta{color:var(--failfg);font-weight:500}
        .fail{margin-top:12px;padding-left:34px;display:flex;flex-direction:column;gap:12px;cursor:auto}.cols2{display:grid;grid-template-columns:1fr 1fr;gap:12px}.cols2>div{display:flex;flex-direction:column;gap:6px}.cols2 .mono{background:var(--code);border-radius:6px;padding:8px 10px;line-height:1.6}.cols2 .mono.actual{background:var(--failbg)}.miss{color:var(--failfg)}.fail .mono.screen{background:var(--code);border-radius:6px;padding:8px 10px;line-height:1.6}
        .film{display:flex;gap:8px;overflow-x:auto;padding:4px 0}.film figure{margin:0;flex:0 0 72px;display:flex;flex-direction:column;gap:3px;font-size:10px;color:var(--dim);text-align:center}.film img{display:block;width:100%;border-radius:6px;border:1px solid var(--line2)}
        .progress{display:flex;align-items:center;gap:10px;flex-wrap:wrap;font-size:12px}
        details.replaysec{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:12px 16px}details.replaysec summary{cursor:pointer;font-weight:500;font-size:13px}details.replaysec .steps{display:flex;flex-direction:column;gap:10px;margin-top:12px}
        .step.setup{cursor:default;border-style:dashed;border-color:var(--line2)}.step.setup .icon{background:var(--chipbg);color:var(--dim)}
        .step .kind{flex-shrink:0;align-self:flex-start;box-sizing:border-box;min-width:40px;padding:0 6px;height:22px;border-radius:5px;display:inline-flex;align-items:center;justify-content:center;font-size:11.5px;font-weight:600;letter-spacing:.02em;border:1px solid var(--line2);color:var(--ink2)}.step.failed>.line .kind{background:var(--fail);border-color:var(--fail);color:var(--onfail)}.step.skipped .kind{color:var(--faint)}.step.unsure>.line .kind{background:var(--warnbg);border-color:var(--warn);color:var(--warnfg)}.step.unsure .meta{color:var(--warnfg)}.step.setup>.line .kind{border-style:dashed;color:var(--dim)}
        .step{overflow:hidden}.step .chk{margin:12px -14px 0;padding:11px 14px 11px 11px;border-top:1px solid var(--line);border-left:3px solid transparent;background:color-mix(in srgb,var(--okbg) 55%,var(--card))}.step .chk+.chk{margin-top:0}.step .chk:last-child{margin-bottom:-12px}.step .chk .kind{background:var(--ok);border-color:var(--ok);color:var(--onfg)}
        .step .sub[data-step]{cursor:pointer}.step .chk:has(.sub.on){background:var(--okbg);border-left-color:var(--ok)}.step>.line:has(.kind)+details.events,.step .chk details.events{margin-left:52px}
        .evbox{position:absolute;box-sizing:border-box;border:3px solid #12C27A;border-radius:4px;pointer-events:none;box-shadow:0 0 0 9999px rgba(0,0,0,.5)}.evbox b{position:absolute;left:-3px;bottom:100%;white-space:nowrap;background:#12C27A;color:#04130C;font:600 11.5px/1.6 'IBM Plex Mono',ui-monospace,Menlo,monospace;padding:0 7px;border-radius:4px 4px 0 0}.evbox.r b{left:auto;right:-3px}.evbox.low b{bottom:auto;top:100%;border-radius:0 0 4px 4px}
        .caption.held{margin-top:-8px;color:var(--okfg)}.caption.held:empty{display:none}
        .sub .meta .ev{display:inline-block;font:inherit;line-height:1.5;color:var(--dim);background:none;border:1px solid var(--line2);border-radius:10px;padding:0 8px;margin:2px 6px 0 0;white-space:nowrap}.sub .meta button.ev{cursor:pointer}.sub .meta button.ev:hover{color:var(--fg)}.sub .meta button.ev.on{border-color:var(--ok);color:var(--okfg);background:var(--okbg)}.sub .meta span.ev{border-style:dashed}
        .step>.line .meta .ev{display:inline-block;font:inherit;line-height:1.5;color:var(--dim);background:none;border:1px solid var(--line2);border-radius:10px;padding:0 8px;margin:4px 6px 0 0;white-space:nowrap}.step>.line .meta button.ev{cursor:pointer}.step>.line .meta button.ev:hover{color:var(--fg)}.step>.line .meta button.ev.on{border-color:var(--ok);color:var(--okfg);background:var(--okbg)}.step>.line .meta span.ev{border-style:dashed}
        .ev.why::before{content:attr(data-k) ' ';color:var(--faint);font-size:11px;margin-right:2px}
        details.events{margin:8px 0 0 34px;cursor:auto}details.events summary{cursor:pointer;overflow-wrap:anywhere;font-size:12px;color:var(--dim);list-style:none;display:flex;gap:8px;align-items:baseline;font-family:'IBM Plex Mono',ui-monospace,Menlo,monospace}details.events summary::-webkit-details-marker{display:none}details.events summary .k{color:var(--faint);flex-shrink:0}details.events summary .k::before{content:'▸ '}details.events[open] summary .k::before{content:'▾ '}
        .evlist{margin-top:6px;background:var(--code);border-radius:6px;padding:8px 10px;display:flex;flex-direction:column;gap:3px}.ev{display:flex;gap:10px;align-items:baseline;font-family:'IBM Plex Mono',ui-monospace,Menlo,monospace;font-size:11.5px;line-height:1.5}.ev .at{color:var(--faint);min-width:44px;text-align:right;flex-shrink:0}.ev b{font-weight:500;flex-shrink:0}.ev b.auto{color:var(--faint);font-weight:400}.ev .params{color:var(--dim);overflow-wrap:anywhere}.ev .params .ga{color:var(--faint)}
        pre.log{margin:0;background:var(--logbg);color:var(--logfg);padding:10px 12px;border-radius:6px;font-size:11.5px;line-height:1.5;overflow:auto;max-height:260px;white-space:pre-wrap}
        .actions{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.actions code{background:var(--code);padding:6px 10px;border-radius:6px}.actions .btn{flex:0 0 auto}
        .player{background:var(--card);border:1px solid var(--line);border-radius:12px;padding:14px;display:flex;flex-direction:column;gap:12px}.frame{position:relative;width:100%;aspect-ratio:9/16;max-height:560px;border-radius:10px;background:var(--chipbg);border:1px solid var(--line2);overflow:hidden;display:flex;align-items:center;justify-content:center}
        .frame video,.frame img{width:100%;height:100%;object-fit:contain;background:#000}.caption{margin-top:-4px;color:var(--dim);font-family:'IBM Plex Mono',monospace;font-size:11px;line-height:1.5;overflow-wrap:anywhere}
        .controls{display:flex;align-items:center;gap:10px}.play{width:32px;height:32px;border-radius:50%;border:0;background:var(--fg);color:var(--onfg);cursor:pointer;font-size:11px;flex-shrink:0}
        .segments{flex:1;display:flex;gap:3px}.segments i{flex:1;height:8px;border-radius:4px;background:var(--line2);cursor:pointer;min-width:6px}.segments i.passed{background:var(--ok)}.segments i.failed{background:var(--fail)}.segments i.skipped{cursor:default}.segments i.on{outline:2px solid var(--fg);outline-offset:1px}
        .time{font-family:'IBM Plex Mono',monospace;font-size:12px;color:var(--dim)}
        details.sec{background:var(--panel);border:1px solid var(--line2);border-radius:12px;padding:2px 12px}details.sec+details.sec{margin-top:4px}details.sec.failed{border-color:var(--fail)}details.sec.prep{background:transparent;border-style:dashed}
        details.sec>summary{cursor:pointer;list-style:none;display:flex;align-items:center;gap:10px;flex-wrap:wrap;padding:10px 0}details.sec>summary::-webkit-details-marker{display:none}
        details.sec>summary::after{content:'▸';color:var(--dim);font-size:13px;width:12px;flex-shrink:0}details.sec[open]>summary::after{content:'▾'}
        .sec .ord{flex-shrink:0;width:24px;height:24px;border-radius:50%;background:var(--fg);color:var(--onfg);font-size:12px;font-weight:600;display:inline-flex;align-items:center;justify-content:center}.sec.prep .ord{background:var(--line2);color:var(--dim)}.sec.skipped .ord{background:var(--line2);color:var(--dim)}.sec.failed:not(.prep) .ord{background:var(--fail)}
        .sec .stitle{font-weight:600;font-size:15px}.sec.skipped .stitle,.sec.prep .stitle{color:var(--dim)}.sec .sinfo{margin-left:auto;font-size:12px;color:var(--dim);text-align:right}
        .sec .sbody{display:flex;flex-direction:column;gap:10px;padding:0 0 10px}.sec .sdesc{margin:0 2px;color:var(--ink2);font-size:13.5px;line-height:1.6}
        .sec .snote{font-size:12.5px;line-height:1.6;color:var(--dim);margin:0 2px}
        footer{max-width:1200px;margin:0 auto;padding:0 24px 24px;font-size:12px}
        .gate{display:flex;flex-direction:column;gap:10px;background:var(--card);border:1px solid var(--line);border-radius:12px;padding:18px 20px}.gate .grow{display:flex;align-items:center;gap:14px;flex-wrap:wrap}.gate h1{font-size:30px}.gate.failed h1{color:var(--fail)}.gate.passed h1{color:var(--ok)}.gate .chips{display:flex;gap:8px;flex-wrap:wrap}
        .gsum{color:var(--dim);font-size:13px}.gcells{display:flex;flex-wrap:wrap;gap:4px 9px}.gcells i{height:16px}
        .cells{display:inline-flex;flex-wrap:wrap;gap:3px 5px;vertical-align:middle}.cells span{display:inline-flex;gap:1px}.cells i{display:block;width:8px;height:13px;border-radius:2px;background:var(--line2)}.cells i.passed{background:var(--ok)}.cells i.failed{background:var(--fail)}
        .ic{flex-shrink:0;width:18px;height:18px;border-radius:50%;display:inline-flex;align-items:center;justify-content:center;font-size:11px;font-weight:700;font-style:normal;background:var(--okbg);color:var(--okfg)}.ic.failed{background:var(--fail);color:var(--onfail)}.ic.skipped{background:var(--chipbg);color:var(--faint)}.ic.unsure{background:var(--warnbg);color:var(--warnfg)}.chip.unsure{color:var(--warnfg);background:var(--warnbg)}
        .fix{display:flex;flex-direction:column;gap:10px}.fx{display:grid;grid-template-columns:18px minmax(0,1fr);gap:10px;background:var(--card);border:1px solid var(--line);border-radius:8px;padding:10px 14px}.fx a{color:inherit;text-decoration:none}.fx a:hover{text-decoration:underline}.fx .mono{margin-top:4px}.fxw{font-size:12.5px;color:var(--warnfg)}.strip i.unsure,.segments i.unsure{background:var(--warn)}
        code.e{background:var(--code);padding:1px 6px;border-radius:4px;font-size:12px;overflow-wrap:anywhere}.bad{color:var(--failfg);font-weight:600}.note{font-size:13px}
        .todo{background:var(--card);border:1px solid var(--line);border-radius:10px;overflow:hidden}.frow{display:grid;grid-template-columns:52px minmax(0,1fr) auto;gap:14px;padding:12px 16px;border-top:1px solid var(--line);align-items:start}.frow:first-child{border-top:0}
        .frow .shot{display:block;width:52px;border-radius:6px;overflow:hidden;border:1px solid var(--line2);background:var(--chipbg)}.frow .shot img{display:block;width:100%}.frow .shot.empty{aspect-ratio:9/19}.frow .shot.none{border:0;background:none}
        .frow .body{display:flex;flex-direction:column;gap:4px;min-width:0}.frow .mono{overflow-wrap:anywhere}.path{display:flex;align-items:center;gap:6px;flex-wrap:wrap;color:var(--dim);font-size:13px}.path a{text-decoration:none}.path a:hover{text-decoration:underline}.path .title{color:var(--fg);font-weight:600;font-size:14.5px}
        .frow .side{display:flex;flex-direction:column;align-items:flex-end;gap:3px;font-size:12.5px;color:var(--dim);text-align:right}
        .tools{margin-left:auto;display:flex;gap:8px;align-items:center}.tools input,.snav input{font:inherit;font-size:13px;padding:6px 10px;border:1px solid var(--line2);border-radius:6px;background:var(--card);color:var(--fg);width:220px;max-width:100%}
        .tog{font:inherit;font-size:13px;padding:5px 12px;border-radius:14px;border:1px solid var(--line2);background:var(--card);color:var(--dim);cursor:pointer}.tog[aria-pressed=true]{background:var(--fg);border-color:var(--fg);color:var(--onfg)}
        .tw{overflow-x:auto;background:var(--card);border:1px solid var(--line);border-radius:10px}table.scr{border-collapse:collapse;width:100%;font-size:13px}table.scr th{font-size:11px;font-weight:600;letter-spacing:.04em;color:var(--faint);text-align:left;padding:8px 14px;white-space:nowrap}table.scr td{padding:9px 14px;border-top:1px solid var(--line);vertical-align:top}
        table.scr .r{text-align:right;white-space:nowrap;font-variant-numeric:tabular-nums}tbody.g[hidden]{display:none}tr.srow{cursor:pointer}tr.srow:hover td{background:var(--hover)}tr.srow td:first-child{white-space:nowrap;font-weight:600}tr.srow a{text-decoration:none}tr.srow a:hover{text-decoration:underline}
        tr.srow td:first-child::before{content:'▸';color:var(--faint);font-size:11px;display:inline-block;width:16px}tbody.g.open tr.srow td:first-child::before,tbody.g.hit tr.srow td:first-child::before{content:'▾'}
        tr.sub{display:none}tbody.g.open tr.sub,tbody.g.hit tr.sub{display:table-row}tr.sub td{background:var(--bg)}tr.sub td:first-child{padding-left:30px}tr.sub td:first-child .dot{margin-right:8px}tr.sub a{text-decoration:none}tr.sub a:hover{text-decoration:underline}
        tbody.g.some tr.sub.m{display:table-row}tbody.g.some tr.sub:not(.m){display:none}tbody.g.some tr.srow td:first-child::before{content:'▾'}
        .onlyfail tbody.g:not(.failed){display:none}.onlyfail tbody.g.failed tr.sub{display:none}.onlyfail tbody.g.failed tr.sub.failed{display:table-row}.onlyfail tbody.g.some tr.sub:not(.m){display:none}
        .evs{display:flex;flex-wrap:wrap;align-items:baseline;gap:4px 6px;min-width:0}.evs[hidden]{display:none}.cl+.evs{margin-top:7px;padding-left:26px}.fb .evs{margin-top:4px}.fnd .evid:not(.on){display:none}
        .evk{font-size:11.5px;line-height:17px;color:var(--faint);white-space:nowrap}
        .evid{font-family:'IBM Plex Mono',ui-monospace,Menlo,monospace;font-size:11.5px;line-height:17px;padding:0 6px;border-radius:4px;background:var(--chipbg);color:var(--ink2);text-decoration:none;white-space:nowrap;font-variant-numeric:tabular-nums}
        .evid:hover{box-shadow:inset 0 0 0 1px var(--dim);color:var(--fg)}.evid.on{background:var(--infobg);color:var(--info);box-shadow:inset 0 0 0 1px var(--info);font-weight:500}
        .cl{display:flex;flex-direction:column;gap:5px}.cl>span{display:grid;grid-template-columns:18px minmax(0,1fr);gap:8px}.cl b{font-weight:600}.cl .failed b{color:var(--failfg)}.cl .skipped{color:var(--dim)}
        main.screen{display:grid;grid-template-columns:220px minmax(0,1fr);gap:28px;align-items:start}.snav{position:sticky;top:12px;max-height:calc(100vh - 24px);overflow:auto;display:flex;flex-direction:column;gap:2px}.snav input{width:100%;margin-bottom:8px}
        .snav a{display:flex;align-items:center;gap:8px;padding:5px 8px;border-radius:6px;text-decoration:none;font-size:13.5px}.snav a[hidden]{display:none}.snav a.on{background:var(--card);box-shadow:inset 0 0 0 1px var(--line2);font-weight:500}.snav .nm{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.snav .c{font-size:12px;color:var(--faint);font-variant-numeric:tabular-nums}
        .doc{min-width:0;max-width:860px;display:flex;flex-direction:column;gap:22px}.shead{display:flex;gap:18px;align-items:flex-start;padding-bottom:18px;border-bottom:1px solid var(--line2)}.shead img{width:96px;border-radius:10px;border:1px solid var(--line2);flex-shrink:0}.shead .b{display:flex;flex-direction:column;gap:6px;min-width:0}
        .eyebrow{font-size:11px;font-weight:600;letter-spacing:.06em;color:var(--faint)}.ents{display:flex;flex-direction:column;gap:3px}.entry{display:inline-flex;flex-wrap:wrap;align-items:center;gap:4px 10px;font-size:12.5px;color:var(--dim)}
        .blk{display:flex;flex-direction:column;gap:8px;min-width:0}.blk>h3{margin:0;font-size:12px;font-weight:600;letter-spacing:.05em;color:var(--faint)}.blk>h3 .hn{font-weight:400;letter-spacing:0;margin-left:8px}.blk>h3 code{letter-spacing:0;font-weight:400}
        .ways{border:1px solid var(--line);border-radius:10px;font-size:13px;color:var(--dim)}.in{display:grid;grid-template-columns:18px minmax(0,280px) minmax(0,1fr);gap:4px 10px;align-items:start;padding:8px 14px;border-top:1px solid var(--line)}.in:first-child{border-top:0}
        .in .ip{color:var(--faint);min-width:0;text-decoration:none}.in a.ip:hover{text-decoration:underline}.in .it{min-width:0}.in.failed{color:var(--fg)}.in.failed .ip{color:var(--failfg);font-weight:600}.in .more{margin-left:8px;font-size:12px;color:var(--faint)}
        .ways .ic.passed{background:none;color:var(--ok)}.ic.none{background:none;color:var(--faint)}.st2{color:var(--faint);margin-left:8px}
        .mn{font-weight:500;text-decoration:underline;text-decoration-color:var(--line2);text-underline-offset:3px;white-space:nowrap}a.mn:hover{text-decoration-color:var(--fg)}.mn.here{text-decoration:none;font-weight:600}
        .to{display:inline-block;margin-left:8px;font-size:12px;font-weight:400;color:var(--dim);background:var(--chipbg);border-radius:4px;padding:1px 7px;white-space:nowrap}code.dl{margin-left:6px;color:var(--dim)}
        .fl{border-top:1px solid var(--line2);border-bottom:1px solid var(--line2)}details.ft{border-top:1px solid var(--line);scroll-margin-top:12px}details.ft:first-child{border-top:0}
        details.ft>summary{cursor:pointer;list-style:none}details.ft>summary::-webkit-details-marker{display:none}
        details.ft>summary{display:grid;grid-template-columns:18px 160px minmax(0,1fr) auto;gap:6px 12px;align-items:start;padding:10px 0}.fn{font-size:14.5px;font-weight:600;min-width:0}.ft.failed .fn{color:var(--failfg)}
        .fs{color:var(--ink2);max-width:64ch;min-width:0}.fs.titles{color:var(--dim)}.fs.titles .failed{color:var(--failfg);font-weight:600}.fs.titles .skipped{color:var(--faint)}.fs .chip{margin-left:8px}
        .fb{padding:0 0 12px 30px;display:flex;flex-direction:column;gap:2px}.fb>ol.st{margin-left:0}.fb p.reason,.fb p.dim{margin:0 0 4px}.fm{font-size:12px;color:var(--faint);margin-top:4px}
        .spd{margin:0 0 4px;color:var(--ink2);max-width:70ch;line-height:1.65}.prep{margin:0 0 4px;font-size:12.5px;color:var(--faint);border-left:2px dashed var(--line2);padding-left:10px}
        .ft.skipped .fn,.ft.skipped .fs{color:var(--dim)}.ckn{font-size:12px;color:var(--faint);white-space:nowrap}.ckn::after{content:' ▸'}details[open]>summary>.ckn::after{content:' ▾'}
        ol.st{margin:4px 0 10px 28px;padding:10px 12px 10px 34px;background:var(--panel);border-radius:8px;font-size:13px;color:var(--dim);display:flex;flex-direction:column;gap:3px}ol.st li.v{color:var(--fg);font-weight:500}ol.st li.failed{color:var(--failfg)}ol.st li.skipped{color:var(--faint)}ol.st li.unsure{color:var(--warnfg)}ol.st .why.unsure{background:var(--warnbg)}
        ol.st .why{display:inline-block;font-weight:400;font-size:12.5px;background:var(--failbg);border-radius:4px;padding:2px 8px;margin-top:2px}
        .grp{border-top:1px solid var(--line);padding:10px 0 12px;display:flex;flex-direction:column;gap:6px;min-width:0;scroll-margin-top:12px}.grp:first-child{border-top:0}
        .gh{display:flex;flex-wrap:wrap;align-items:baseline;gap:4px 12px}.gh .ic{align-self:center}.gh .gt{font-size:13px;color:var(--dim)}.grp.failed>.gh .fn{color:var(--failfg)}
        .no{display:inline-block;min-width:19px;height:19px;line-height:19px;margin-right:8px;padding:0 5px;border-radius:10px;background:var(--chipbg);color:var(--ink2);font-size:11.5px;font-weight:600;text-align:center;font-variant-numeric:tabular-nums;vertical-align:1px}
        .ft.failed .no{background:var(--failbg);color:var(--failfg)}.ft.skipped .no{color:var(--faint)}
        .grp>.spd,.grp>.prep,.grp>p,.grp>.fl,.grp>.fm{margin-left:30px}.grp>.fl{border-top-color:var(--line);border-bottom:0}.grp>.fm{margin-top:0}
        .snav .kids{display:flex;flex-direction:column;gap:1px;margin:0 0 6px 11px;padding-left:10px;border-left:1px solid var(--line2)}
        .snav a.k{font-size:13px;color:var(--ink2);padding:4px 8px}.snav a.k .dot{width:6px;height:6px;margin-right:6px}.snav a.k.open .nm::before{content:'↳ ';color:var(--faint)}
        .snav a.k.cur{background:var(--card);box-shadow:inset 0 0 0 1px var(--line2);color:var(--fg)}
        .snav .tg{display:flex;flex-direction:column;gap:1px;margin:3px 0;padding:3px 0;border-top:1px dashed var(--line2);border-bottom:1px dashed var(--line2)}
        .snav .tgl{font-size:10.5px;font-weight:600;letter-spacing:.06em;color:var(--faint);padding:2px 8px 0}
        .part{display:flex;flex-direction:column;gap:14px;min-width:0;scroll-margin-top:12px;background:var(--card);border:1px solid var(--line2);border-radius:12px;padding:0 16px 14px}
        .part .part{background:var(--bg)}.part .ways{background:var(--bg)}.part .part .ways{background:var(--card)}
        .part .fl{border-top:0;border-bottom:0}.part>.blk:last-child>.fl{margin-bottom:-8px}.part>.blk>h3+.fl{margin-top:-6px}.part>.ph+.blk>.fl:first-child{margin-top:-10px}
        .ph{display:flex;flex-wrap:wrap;align-items:center;gap:6px 12px;margin:0 -16px;padding:11px 16px;background:var(--panel);border-bottom:1px solid var(--line2);border-radius:11px 11px 0 0}
        .ph h2{margin:0;font-size:17px;font-weight:600;letter-spacing:-.005em}.ph .dim{margin-left:auto;font-size:13px}
        .pk{font-size:10.5px;font-weight:600;letter-spacing:.06em;color:var(--onfg);background:var(--dim);border-radius:4px;padding:0 6px;line-height:18px}
        .tabrow{display:flex;gap:2px;border-bottom:1px solid var(--line2);overflow-x:auto}.tabpart>.tabrow{margin:-14px -16px 0;padding:0 6px}
        .tabrow button{font:inherit;font-size:14.5px;background:none;border:0;border-bottom:2px solid transparent;margin-bottom:-1px;color:var(--dim);padding:10px 16px 9px;cursor:pointer;display:flex;align-items:baseline;gap:8px;white-space:nowrap}
        .tabrow button:hover{color:var(--fg)}.tabrow button[aria-selected=true]{color:var(--fg);font-weight:600;border-bottom-color:var(--fg)}
        .tabrow .tc{font-size:12px;font-weight:400;color:var(--faint);font-variant-numeric:tabular-nums}.tabrow button.failed .tc{color:var(--failfg);font-weight:600}
        .tabrow button:focus-visible,.oc:focus-visible{outline:2px solid var(--info);outline-offset:2px}
        [role=tabpanel]{display:flex;flex-direction:column;gap:18px;padding-top:4px;min-width:0;scroll-margin-top:12px}[role=tabpanel][hidden]{display:none}
        .tphead{display:flex;flex-wrap:wrap;align-items:baseline;gap:6px 12px;font-size:13px}.tphead b{font-size:15px}
        .opens{display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:10px}
        .oc{display:grid;grid-template-columns:18px minmax(0,1fr) auto;gap:2px 8px;align-items:baseline;padding:12px 14px;border:1px solid var(--line);border-radius:10px;text-decoration:none;background:var(--card)}
        .oc:hover{border-color:var(--line2)}.oc b{font-size:14.5px;font-weight:600}.oc .ic{align-self:center}.oc .c{font-size:12px;color:var(--faint);font-variant-numeric:tabular-nums}
        .oc .oh,.oc .on{grid-column:2/-1;font-size:12.5px;color:var(--dim)}.oc .on{color:var(--faint)}
        .sub2{color:var(--faint);margin-right:6px}
        .modeline{display:flex;flex-wrap:wrap;align-items:center;gap:8px 14px;font-size:13.5px;color:var(--ink2);margin-top:4px}
        .seg{display:inline-flex;gap:3px;background:var(--chipbg);padding:3px;border-radius:8px}.seg button{font:inherit;font-size:13px;border:0;background:none;color:var(--dim);padding:5px 14px;border-radius:6px;cursor:pointer}
        .seg button[aria-pressed=true]{background:var(--card);color:var(--fg);font-weight:600;box-shadow:0 0 0 1px var(--line2)}.seg button:focus-visible{outline:2px solid var(--info);outline-offset:2px}
        .mc{display:inline-block;font-style:normal;font-size:11px;font-weight:600;line-height:17px;padding:0 7px;border-radius:4px;white-space:nowrap;margin-right:8px;vertical-align:1px}
        .mc.m0,.sum.m0{color:var(--m0);background:var(--m0bg)}.mc.m1,.sum.m1{color:var(--m1);background:var(--m1bg)}.mc.m2,.sum.m2{color:var(--m2);background:var(--m2bg)}.mc.m3,.sum.m3{color:var(--warnfg);background:var(--warnbg)}
        .sums{display:flex;flex-wrap:wrap;gap:6px}.sum{font-size:12.5px;padding:3px 10px;border-radius:6px;background:var(--chipbg);color:var(--ink2);white-space:nowrap}.sum b{font-weight:600;font-variant-numeric:tabular-nums}
        .ran{display:block;margin-top:2px;font-size:12.5px;color:var(--faint)}.ran .bad{font-weight:500}.ran .off{color:var(--dim)}.grp>.ran{margin-left:30px}
        .doc:not([data-mode=all]) .ran .sep{display:none}.rl{font-weight:400;color:var(--faint)}
        .run{display:flex;flex-direction:column;gap:2px;min-width:0}.run+.run{margin-top:10px}.rv{font-size:12px;color:var(--faint)}
        .doc[data-mode=all] details.ft.cont{border-top:0}.doc[data-mode=all] details.ft.cont>summary{padding-top:0}.doc[data-mode=all] details.ft.cont .fn{visibility:hidden}
        .doc[data-mode=all] details.ft.lead>summary{padding-bottom:5px}
        .gb+.gb{border-top:1px solid var(--line2)}.doc:not([data-mode=all]) .gb[data-m]:first-child+.gb{border-top:0}
        .gl{display:flex;align-items:center;gap:8px;padding-top:12px;font-size:11.5px;font-weight:600;letter-spacing:.04em;color:var(--faint)}.gl .mc{margin-right:0}.gl .gn{font-weight:400;letter-spacing:0}
        .gl+details.ft,.gl+.grp{border-top:0}
        .flw{display:inline-flex;flex-wrap:wrap;align-items:center;gap:4px 8px;vertical-align:middle}.fla{font-weight:600;color:var(--fg)}.fla.skipped{font-weight:400;color:var(--faint)}.fla.failed{color:var(--failfg)}
        .flr{font-style:normal;color:var(--faint)}.flm{display:inline-flex;align-items:center;gap:5px;font-size:12.5px;line-height:21px;padding:0 9px;border-radius:999px;background:var(--chipbg);color:var(--dim);white-space:nowrap}.flm b{font-weight:600;color:var(--fg)}
        .flm.failed{background:var(--fail);color:var(--onfail)}.flm.failed b{color:inherit}
        .awy{display:grid;grid-template-columns:18px 160px minmax(0,1fr);gap:6px 12px;align-items:start;padding:10px 0;border-top:1px solid var(--line)}.awy:first-child{border-top:0}.awy>.flm{grid-column:2;justify-self:start}
        .awl{grid-column:3;display:flex;flex-direction:column;gap:5px;font-size:13.5px;color:var(--ink2);min-width:0}.awl>span{display:flex;align-items:center;gap:8px}.awl a{color:inherit;text-underline-offset:3px}.awl .failed,.awl .failed a{color:var(--failfg)}
        .cgt{display:inline-block;font-size:11px;font-weight:700;letter-spacing:.03em;line-height:19px;padding:0 8px;border-radius:4px;background:var(--chg);color:var(--onchg)}
        .blk.chg>.ways,.part .blk.chg>.ways,.part .part .blk.chg>.ways{background:var(--chgbg);border-color:color-mix(in srgb,var(--chg) 35%,var(--line));box-shadow:inset 3px 0 0 var(--chg)}
        .blk.chg .in{grid-template-columns:18px 149px minmax(0,1fr);color:var(--ink2);border-top-color:color-mix(in srgb,var(--chg) 22%,var(--line))}.blk.chg .it .mn.here{font-weight:inherit;color:inherit}.cgv{display:inline-block;margin-left:8px;font-size:12px;color:var(--faint)}.blk.chg .in .ip{color:var(--ink2)}.blk.chg .in .ip b{color:var(--fg);font-weight:600}.blk.chg .in.failed .ip,.blk.chg .in.failed .ip b{color:var(--failfg)}
        .legend{font-size:12.5px;color:var(--faint);max-width:72ch}.legend .mc{margin:0 4px 0 0}
        .ph .mc,.tabrow .mc,.tphead .mc,.gh .mc{margin-right:0}.in .ip .mc{margin-right:6px}
        .doc[data-mode="0"] [data-m]:not([data-m="0"]),.doc[data-mode="1"] [data-m]:not([data-m="1"]),.doc[data-mode="2"] [data-m]:not([data-m="2"]),.doc[data-mode="3"] [data-m]:not([data-m="3"]){display:none!important}
        .dw{overflow-x:auto;border:1px solid var(--line2);border-radius:10px;background:var(--card)}table.diff{border-collapse:collapse;width:100%;min-width:560px;font-size:13px}
        .diff th{text-align:left;padding:8px 14px;background:var(--panel);border-bottom:1px solid var(--line2);font-size:11.5px;font-weight:600;color:var(--dim);white-space:nowrap}.diff th .mc{margin:0}
        .diff td{padding:9px 14px;border-top:1px solid var(--line);vertical-align:top;color:var(--ink2)}.diff tr:first-child td{border-top:0}.diff td:first-child{width:26%}
        .diff .pl{display:block;font-size:11.5px;color:var(--faint)}.diff .dn{font-weight:600;color:var(--fg);text-decoration:none}.diff .dn:hover{text-decoration:underline}
        .diff .dl{display:grid;grid-template-columns:18px minmax(0,1fr);gap:8px;align-items:start}.diff .dl+.dl{margin-top:6px}.diff .dk{font-size:12px;color:var(--faint);white-space:nowrap}.diff .no0{color:var(--faint)}
        .doc[data-mode="0"] .diff td.dc:not(.dc0),.doc[data-mode="1"] .diff td.dc:not(.dc1),.doc[data-mode="2"] .diff td.dc:not(.dc2),.doc[data-mode="3"] .diff td.dc:not(.dc3){opacity:.4}
        .dnote{margin:0;font-size:13px;color:var(--dim)}
        .mdf{min-width:0}.mdf>summary{display:inline-flex;align-items:baseline;gap:8px;cursor:pointer;list-style:none;padding:2px 0}.mdf>summary::-webkit-details-marker{display:none}
        .mdf>summary h3{margin:0;font-size:12px;font-weight:600;letter-spacing:.05em;color:var(--faint)}.mdf>summary .hn{font-size:12px;color:var(--faint)}.mdf>summary:hover h3,.mdf>summary:hover .hn{color:var(--ink2)}
        .mdf>summary::after{content:"›";color:var(--faint);transition:transform .12s}.mdf[open]>summary::after{transform:rotate(90deg)}.mdf>summary:focus-visible{outline:2px solid var(--info);outline-offset:3px;border-radius:3px}
        .mdf>.dw{margin-top:8px;border:0;border-left:2px solid var(--line2);border-radius:0;background:none}.mdf .diff th{background:none;padding:4px 14px 6px}.mdf .diff td{padding:7px 14px}.mdf>.dnote{margin:8px 0 0 16px;font-size:12.5px}
        @media(max-width:900px){aside.replay{position:static}main.screen{grid-template-columns:minmax(0,1fr)}.snav{position:static;max-height:none}.frow{grid-template-columns:52px minmax(0,1fr)}.frow .side{grid-column:2;align-items:flex-start;text-align:left}.tools{margin-left:0}}
        @media(max-width:640px){main{padding:20px 16px 40px}.secgrid{padding-left:0}.secgrid::before{display:none}.secgrid .sec>summary .ord{position:static}.cols2{grid-template-columns:1fr}.in,.blk.chg .in{grid-template-columns:18px minmax(0,1fr)}.in .it{grid-column:2}
          details.ft>summary{grid-template-columns:18px minmax(0,1fr) auto}details.ft>summary>.fs{grid-column:2/-1;grid-row:2}.awy{grid-template-columns:18px minmax(0,1fr)}.awl{grid-column:2}.fb{padding-left:0}ol.st{margin-left:0}.grp>.spd,.grp>.prep,.grp>p,.grp>.fl,.grp>.fm{margin-left:0}
          .part{padding:0 12px 12px}.ph{margin:0 -12px;padding:10px 12px}.tabpart>.tabrow{margin:-14px -12px 0;padding:0 2px}}
    """.trimIndent()
}
