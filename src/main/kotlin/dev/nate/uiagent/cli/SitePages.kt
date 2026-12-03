package dev.nate.uiagent.cli

import dev.nate.uiagent.humanDuration
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Renders a loaded run (see [Site]) as pages — the HTML report of README "나이틀리 운영":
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
        /** Cuts a screen's entry frame out of a recording; the pages do without when it is not installed. */
        val ffmpeg: String = "ffmpeg",
        /** Where a screen page's `+` sends a new scenario; without it the pages have none. */
        val add: Add? = null,
    )

    /**
     * The `+` of a screen's page: every place drawn on it — the screen, a part, a tab — has one, and it opens a form
     * for a scenario of that place. The place says where the file goes and how it starts (the way in it inherits, its
     * account), so what is written is a name, a sentence and the steps. The page makes the file — its path under the
     * scenarios directory and its markdown — and POSTs it to [url] as JSON:
     *
     * ```
     * { "id": "<made by the page>", "app": "<package>", "path": "캘린더/상단 바/이번 달.md", "content": "<the md>",
     *   "owner": "<who wrote it, may be empty>", "page": "<the page it was written on>" }
     * ```
     *
     * A 2xx answer is taken as received — its JSON may carry a `message` to show and a `url` to follow — anything
     * else as not sent (`message` says why), and what was written stays in the form. What happens to the file after
     * that — a run of it, a pull request — is the receiver's; the runner knows neither. [states] are the accounts
     * the form offers (the project's `states:`), the place's own first.
     */
    class Add(val url: String, val states: List<String> = emptyList()) {
        companion object {
            /** The project's `report.add`, when it has one. */
            fun of(config: SimulConfig): Add? = config.reportAdd?.let { Add(it, config.states.keys.toList()) }
        }
    }

    /** [pages] are the scenarios' own pages, one per row; [screens] the page of each screen. */
    class Built(val index: File, val pages: List<File>, val rows: List<Site.Row>, val screens: List<File> = emptyList()) {
        val failed get() = rows.count { it.kind == Site.Kind.FAILED }
        val recordFailed get() = rows.count { it.recordFailed }
        /** `실패 2 (녹화 실패 1) · 안 돌림 1 · 통과 7` */
        fun counts(): String = Site.Kind.entries.mapNotNull { k ->
            rows.count { it.kind == k }.let { n ->
                if (n == 0 && k != Site.Kind.PASSED) null
                else "${k.label} $n" + (if (k == Site.Kind.FAILED && recordFailed > 0) " (녹화 실패 $recordFailed)" else "")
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

    /** Where the pages being built send a new scenario ([Options.add]). */
    private var addTo: Add? = null

    /** The screens of [rows], remembered for the links the pages draw. */
    private fun plant(rows: List<Site.Row>): List<Site.Screen> {
        known = rows.flatMap { r -> listOf(Mentions.norm(r.result.feature)) + r.timeline.mentions + r.timeline.tests.flatMap { it.mentions } }.toSet()
        return Site.screens(rows).also { all -> tree = all.associateBy { Mentions.norm(it.feature) }; known = known + tree.keys }
    }

    fun build(runDir: File, out: File, opts: Options = Options()): Built {
        val run = Site.load(runDir)
        val rows = Site.classify(run)
        val screens = plant(rows)
        addTo = opts.add
        out.mkdirs()
        val frames = rows.associate { it.id to (it.recordTimeline?.let { rec -> copyRecordFrames(rec, out, opts) } ?: RecordFrames.NONE) }
        val pages = rows.map { row -> renderDetail(run, row, rows, out, opts, frames.getValue(row.id)) }
        val links = Site.links(screens)
        // a part and a tab are read on the page of the screen they belong to: only a root and a screen opened from another have one
        val screenPages = Site.pages(screens).map { s -> renderScreen(run, s, screens, links, out, opts, entryFrame(s, out, opts)) }
        val index = File(out, "index.html").apply { writeText(renderHome(run, rows, opts, frames)) }
        return Built(index, pages, rows, screenPages)
    }

    // ------------------------------------------------------------------ helpers

    private fun esc(s: String) = escapeHtml(s)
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
    /** The scenario's own page under [out]: `<feature>/<name>.<state>.html`. */
    fun pageFile(out: File, r: ResultJson.Result) = File(out, pageOf(r))
    private fun chip(kind: Site.Kind, text: String = kind.label) = "<span class=\"chip ${kind.cls}\">${esc(text)}</span>"
    private fun avatar(owner: String?) = owner?.let { "<span class=owner><span class=avatar>${esc(it.take(1).uppercase())}</span>${esc(it)}</span>" } ?: ""
    private fun nn(n: Int) = n.toString().padStart(2, '0')
    private fun cls(status: String) = when (status) { "PASSED" -> "passed"; "FAILED" -> "failed"; else -> "skipped" }
    /** One cell per step, coloured by its status — the scenario's shape at a glance. */
    private fun strip(steps: List<ResultJson.Step>) =
        "<span class=\"strip wide\">" + steps.joinToString("") { "<i class=\"${cls(it.status)}\" title=\"${it.n}. ${attr(it.text)}\"></i>" } + "</span>"
    /** A step's number as the scenario writes it: counted within its section, through the whole scenario without sections. */
    private fun noOf(r: ResultJson.Result, s: ResultJson.Step) = r.sectionOf(s.n)?.let { s.n - it.from + 1 } ?: s.n
    /** How many steps [s] is counted among: its section's, or the scenario's. */
    private fun outOf(r: ResultJson.Result, s: ResultJson.Step) = r.sectionOf(s.n)?.let { it.to - it.from + 1 } ?: r.steps.size
    /** `3/7`, or `팔로우 추가 1/2` in a scenario with sections — where a step stands. */
    private fun at(r: ResultJson.Result, s: ResultJson.Step) = (r.sectionOf(s.n)?.let { "${it.name} " } ?: "") + "${noOf(r, s)}/${outOf(r, s)}"
    /** `7스텝 중 3에서 멈춤` / `팔로우 추가 1/2에서 멈춤` */
    private fun stoppedAt(r: ResultJson.Result) = r.failedStepOf?.takeIf { r.sections.isNotEmpty() }?.let { "${at(r, it)}에서 멈춤" }
        ?: "${r.steps.size}스텝 중 ${r.failedStep ?: r.steps.size}에서 멈춤"
    /** `PASSED · 4/4`, `FAILED · 3/7` — by sections when the scenario has them: `PASSED · 구간 1/2`, `FAILED · 팔로우 추가 1/2`. */
    private fun verdict(r: ResultJson.Result): String = when (r.status) {
        "PASSED" -> if (r.sections.isEmpty()) "PASSED · ${r.steps.count { it.status == "PASSED" }}/${r.steps.size}"
                    else "PASSED · 구간 ${r.tests.count { it.status == "PASSED" }}/${r.tests.size}"
        "FAILED" -> "FAILED · ${r.failedStepOf?.let { at(r, it) } ?: "${r.failedStep}/${r.steps.size}"}"
        "SKIPPED_SETUP" -> "SETUP · 안 돌림"
        else -> "안 돌림 · ${r.reason ?: r.status}"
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
        Regex("^replay broken: evidence not on screen: (.+)$").find(it)?.let { m -> "녹화 때 있던 것이 화면에 없음: ${m.groupValues[1]}" } ?: it
    } ?: "failed"
    private fun icon(status: String) = "<i class=\"ic ${cls(status)}\">${when (status) { "PASSED" -> "✓"; "FAILED" -> "✕"; else -> "–" }}</i>"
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
            return "<span class=dl>${icon(statusOf(rows))}<span>$text${if (n > 1) " <span class=dk>확인 $n</span>" else ""}</span></span>"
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
                slot.tabs.forEach { child(it, "탭") }
            }
            if (tabsAt < 0) own(s, path)
            s.opens.filter { it.only != null }.forEach { whole(it, "여기서 열리는 화면", path, u + screenPageOf(it.feature)) }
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
        sb.append("<div class=modeline><span>한 화면이 ${modes.size}가지 모드로 동작합니다.</span><span class=seg role=group aria-label=\"모드\"><button type=button data-set=all aria-pressed=true>전체</button>")
        modes.forEachIndexed { i, m -> sb.append("<button type=button data-set=$i aria-pressed=false>${esc(m)}</button>") }
        sb.append("</span></div><div class=sums><span class=sum>모드 공통 <b>${common.sumOf { it.own.size } + (seen[null] ?: 0)}</b></span>")
        modes.forEachIndexed { i, m -> sb.append("<span class=\"sum m${i % 4}\">${esc(m)}에서만 <b>${rows.filter { it.mode == m }.sumOf { it.own.size } + (seen[m] ?: 0)}</b></span>") }
        // a line without a mark is the same rule in every mode: nothing of modes is said on it, here or on the line
        sb.append("</div><span class=legend>표시가 없는 줄은 모드와 상관없이 같은 동작입니다. ")
        sb.append(modes.joinToString("") { modeChip(modes, it) } + " 표시가 있는 줄과 묶음만 그 모드에서 다르게 동작합니다.")
        // the same behaviour on each mode's data is one line too: what it was run on is said under it, quietly
        if (all.any { it.ranIn != null }) sb.append(" 줄 아래 회색 글은 같은 동작을 모드마다 어떤 데이터로 돌려 봤는지입니다.")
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
        if (lines.isEmpty()) { sb.append("<section class=blk><h3>모드별 차이</h3><p class=dnote>모드마다 다른 확인이 없습니다.</p></section>"); return }
        sb.append("<details class=mdf><summary><h3>모드별 차이</h3><span class=hn>${lines.size}곳</span></summary>")
        sb.append("<div class=dw><table class=diff><thead><tr><th>자리</th>${modes.joinToString("") { "<th>${modeChip(modes, it)}</th>" }}</tr></thead><tbody>")
        for (d in lines) {
            sb.append("<tr><td>${if (d.place.isNotEmpty()) "<span class=pl>${esc(d.place)}</span>" else ""}<a class=dn href=\"${attr(d.href)}\">${esc(d.name)}</a></td>")
            modes.forEachIndexed { i, m -> sb.append("<td class=\"dc dc$i\">${d.cells[m] ?: "<span class=no0>—</span>"}</td>") }
            sb.append("</tr>")
        }
        sb.append("</tbody></table></div><p class=dnote>이 표에 없는 확인 ${common}개는 모드마다 같습니다.</p></details>")
    }
    /** `시나리오 3 · 확인 8 · 전부 통과` of what is read on [screens]: a failure is a scenario's there, or a check another screen's scenario came there to see. */
    private fun tally(screens: List<Site.Screen>): String {
        val rows = Site.specs(Site.rowsOf(screens))
        val (p, n) = passedOn(screens)
        val failed = rows.count { it.here == Site.Kind.FAILED } + screens.sumOf { s -> s.seen.count { it.status == "FAILED" } }
        return "시나리오 ${rows.count { !it.isEntry }} · 확인 $n · ${if (failed > 0) "<b class=bad>실패 $failed</b>" else if (p == n) "전부 통과" else "통과 $p"}"
    }
    /** A screen's own page under [out]: `<feature>/_screen.html`. */
    fun screenFile(out: File, feature: String) = File(out, screenPageOf(feature))
    /** The account state a scenario starts from: its `setup`'s, else its `states:` variant. */
    private fun stateOf(r: ResultJson.Result) = r.setup?.appState ?: r.state ?: ""
    private fun entryLine(e: Site.Entry) = "<span class=entry><code class=e>${esc(e.entry)}</code>" +
        e.states.entries.joinToString("") { (state, n) -> "<span>${esc(state)} $n</span>" } + "</span>"
    /** `통과 24/25`: the checks read on [screens] that passed, of all. */
    private fun passedOn(screens: List<Site.Screen>) = Site.checksOn(screens).let { c -> c.count { it.status == "PASSED" } to c.size }
    /** Why a failed scenario none of whose checks failed did: its preparation, or a recording that left no steps. */
    private fun orphanFailure(row: Site.Row): String? {
        if (row.kind != Site.Kind.FAILED || row.checks.any { it.status == "FAILED" }) return null
        val t = row.timeline
        return t.failedStepOf?.let { f -> "${t.sectionOf(f.n)?.name ?: "실패"} — ${noOf(t, f)}. ${f.text} · ${humanReason(f.reason)}" } ?: row.recordFailure ?: t.reason ?: "failed"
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
    private const val FIND = "화면·시나리오·이벤트 id 찾기"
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
            failed.isNotEmpty() -> "failed" to "실패 ${failed.size}"
            setup.isNotEmpty() -> "setup" to "안 돌림 ${setup.size}"
            else -> "passed" to "전부 통과"
        }
        sb.append("<header class=\"gate $tone\"><div class=kicker>${esc(app)}${build?.let { " ${esc(it)}" } ?: ""} · ${esc(run.date)} ${esc(hm(run.summary?.startedAt ?: run.results.firstOrNull()?.startedAt))}</div>")
        sb.append("<div class=grow><h1>$verdict</h1><div class=chips>")
        if (failed.isNotEmpty() && setup.isNotEmpty()) sb.append("<span class=\"chip big setup\">안 돌림 ${setup.size}</span>")
        sb.append("<span class=\"chip big passed\">통과 ${passed.size}</span>")
        val recFailed = rows.count { it.recordFailed }
        if (recFailed > 0) sb.append("<span class=\"chip big failed\">녹화 실패 $recFailed</span>")
        sb.append("</div></div>")
        sb.append("<div class=gsum>확인 ${total}개 중 ${ok}개 통과 · 시나리오 ${rows.count { !it.isEntry }} · 화면 ${screens.size} · 총 소요 ${esc(humanDuration(wall))}</div>")
        sb.append("<div class=gcells>${screens.joinToString("") { cells(it.onPage) }}</div></header>")
        run.record?.let { rec ->
            val l = dev.nate.uiagent.agent.LlmStats.sum(rec.scenarios.map { it.llm })
            sb.append("<p class=dim>LLM 녹화 ${esc(hm(rec.startedAt))} · ${esc(humanDuration(rec.durationMs))} · ${rec.scenarios.count { it.status == "PASSED" }}/${rec.scenarios.size} 녹화됨" +
                (l?.let { " · 모델 ${it.calls} calls ${esc(humanDuration(it.durationMs))}" } ?: "") + " → 그 trace를 LLM 없이 재생한 결과가 아래다.</p>")
        }

        // ---- what has to be looked at
        // a scenario that was not run because its screen's way in failed is told by that failure, not as a line of its own
        val todo = failed + setup.filterNot { it.waitsForEntry }
        sb.append("<section><div class=sh><h2>봐야 할 것</h2><span class=dim>${todo.size}건${if (failed.isNotEmpty()) " · 멈춘 스텝과 이유" else ""}</span></div>")
        if (todo.isEmpty()) sb.append("<p class=dim>전부 통과 ${passed.size} — ${if (run.record != null) "오늘 녹화되고 " else ""}끝까지 재생됨.</p>")
        else {
            sb.append("<div class=todo>")
            for (row in failed) failureRow(sb, row, frames[row.id] ?: RecordFrames.NONE, if (row.isEntry) rows.count { Site.waitsFor(it, row.result.feature) } else 0)
            for (row in setup.filterNot { it.waitsForEntry }) setupRow(sb, row)
            sb.append("</div>")
        }
        sb.append("</section>")

        // ---- the whole run, by screen
        sb.append("<section><div class=sh><h2>전체</h2><span class=dim>화면 ${screens.size} · 시나리오 ${rows.count { !it.isEntry }} · 화면을 누르면 시나리오와 확인이 펼쳐진다</span>")
        sb.append("<span class=tools><input type=search id=q placeholder=\"$FIND\" aria-label=\"$FIND\">")
        if (failed.isNotEmpty()) sb.append("<button type=button id=onlyfail class=tog aria-pressed=false>실패만</button>")
        sb.append("</span></div><div class=tw><table class=scr><thead><tr><th>화면</th><th>진입</th><th class=r>시나리오</th><th class=r>확인</th><th>상태</th><th class=r title=\"다른 화면의 확인이 이 화면을 말한 줄\">다른 화면에서</th><th class=r title=\"이 화면의 확인이 다른 화면을 말한 줄\">다른 화면으로</th><th class=r>소요</th></tr></thead>")
        for (s in screens) {
            val on = Site.rowsOf(s.onPage)
            val kind = Site.kindOn(s.onPage)
            val (p, n) = passedOn(s.onPage)
            // the search finds a screen by its name — then all of it shows — or a scenario by its own line (scenarioRow)
            val q = (s.name + " " + s.onPage.joinToString(" ") { it.label }).lowercase()
            // a run of a few screens (one scenario, a feature branch) is read open
            sb.append("<tbody class=\"g ${kind.cls}${if (screens.size <= 3) " open" else ""}\" data-q=\"${attr(q)}\"><tr class=srow><td>${if (s.parent != null) "<span class=sub2>↳</span>" else ""}<a href=\"${attr(screenPageOf(s.feature))}\">${esc(pathName(s.feature))}</a></td>")
            // the screen's own way in when it has one — the address, and that there are steps after it — else where its scenarios start
            val way = s.entry?.let { e -> e.result.setup?.entry?.let { a -> "<code class=e>${esc(a)}</code>" + if (e.timeline.steps.any { st -> !verifies(st.text) }) " <span class=dim>→ 진입</span>" else "" } }
                ?: s.entries.firstOrNull()?.let { e -> "<code class=e>${esc(e.entry)}</code>" + if (s.entries.size > 1) " <span class=dim>외 ${s.entries.size - 1}</span>" else "" }
            sb.append("<td>${way ?: "<span class=dim>–</span>"}</td>")
            sb.append("<td class=r>${on.count { !it.isEntry }}</td><td class=r>${if (p < n) "<b class=\"${if (kind == Site.Kind.FAILED) "bad" else "dim"}\">$p/$n</b>" else "$n"}</td>")
            val here = s.onPage.map { Mentions.norm(it.feature) }.toSet()
            val from = links.filter { it.to in here && it.from.page !== s }
            val to = links.count { it.from.page === s && it.to !in here }
            val fromFailed = from.count { it.status == "FAILED" }
            sb.append("<td>${cells(s.onPage)}</td><td class=r>${if (from.isEmpty()) "<span class=dim>–</span>" else "${from.size}" + if (fromFailed > 0) " <b class=bad>· 실패 $fromFailed</b>" else ""}</td>")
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
        if (thumb != null) sb.append("<a class=shot href=\"${attr(pageOf(r))}\"><img src=\"${attr(thumb)}\" alt=\"실패 시점 스크린샷\" loading=lazy></a>")
        else sb.append("<div class=\"shot empty\"></div>")
        sb.append("<div class=body><div class=path>${chip(Site.Kind.FAILED, if (row.recordFailed) "녹화 실패" else "FAILED")}<a href=\"${attr(scenarioHref(r))}\">${esc(pathName(r.feature))}</a><span>›</span><a class=title href=\"${attr(pageOf(r))}\">${titleOf(row)}</a>")
        step?.let { t.sectionOf(it.n) }?.let { sec ->
            sb.append("<span>›</span><span>${esc(sec.name)}</span>")
            // the screens the failed check is about: the failure shows on their pages too
            sec.mentions.forEach { sb.append("<span class=to>→ ${esc(leaf(it))}</span>") }
        }
        sb.append("</div>")
        if (waiting > 0) sb.append("<div class=reason>이 화면의 진입이 실패해 시나리오 ${waiting}개를 돌리지 못했다.</div>")
        val replayLine = if (row.replayed) "커밋 trace 재생 · ${esc(if (r.failed) verdict(r).replace(" · ", " ") else r.status)}" else "재생 없음 · ${esc(r.reason ?: "no trace")}"
        when {
            rec != null -> {
                sb.append("<div class=progress>${strip(rec.steps)}<span class=dim>${esc(stoppedAt(rec))}</span></div>")
                if (step != null) sb.append("<div class=mono>${noOf(rec, step)}. ${stepText(step.text)}</div><div class=reason>${esc(humanReason(step.reason))}</div>")
                sb.append("<div class=dim>$replayLine</div>")
            }
            row.recordFailed -> sb.append("<div class=reason>LLM 녹화: ${esc(row.recordFailure ?: "failed")}</div><div class=dim>$replayLine</div>")
            step != null -> sb.append("<div class=mono>${noOf(r, step)}. ${stepText(step.text)}</div><div class=reason>${esc(humanReason(step.reason))}</div>")
        }
        val when_ = if (rec != null) "녹화 ${esc(hm(t.startedAt))} · ${esc(humanDuration(t.durationMs))}"
                    else if (row.replayed || row.record == null) "${esc(hm(r.startedAt))} · ${esc(humanDuration(r.durationMs))}"
                    else "녹화 ${esc(humanDuration(row.record.durationMs))}"
        sb.append("</div><div class=side>${r.setup?.entry?.let { "<code class=e>${esc(it)}</code>" } ?: ""}<span>${esc(listOf(stateOf(r), when_).filter { it.isNotEmpty() }.joinToString(" · "))}</span>${avatar(r.owner)}<a class=more href=\"${attr(pageOf(r))}\">스텝·영상 ›</a></div></article>")
    }

    /** A scenario that never ran (its setup failed, or it has no trace): not a verdict on the app. */
    private fun setupRow(sb: StringBuilder, row: Site.Row) {
        val r = row.result
        sb.append("<article class=frow><div class=\"shot none\"></div><div class=body><div class=path>${chip(Site.Kind.SETUP)}<a href=\"${attr(scenarioHref(r))}\">${esc(pathName(r.feature))}</a><span>›</span><a class=title href=\"${attr(pageOf(r))}\">${titleOf(row)}</a></div>")
        sb.append("<div class=note>${esc(r.reason ?: "setup failed")} — 앱 판정이 아니라 환경 문제입니다.</div></div><div class=side><span>${esc(stateOf(r))}</span></div></article>")
    }

    /** One scenario under its screen's row: its name, the state it starts from, what it confirms — each check with its sentence. */
    private fun scenarioRow(sb: StringBuilder, row: Site.Row, within: String = "") {
        val r = row.result
        // what the search finds it by: its name and the names of the events it sends — and an event's id, typed whole
        val q = listOf(row.title, r.title, r.name, evNames(listOf(row))).joinToString(" ").lowercase()
        sb.append("<tr class=\"sub ${row.here.cls}\" data-q=\"${attr(q)}\" data-ev=\"${attr(evIds(listOf(row)))}\"><td><i class=\"dot ${row.here.cls}\"></i>${if (within.isEmpty()) "" else "<span class=dim>${esc(within)}</span>"}<a href=\"${attr(pageOf(r))}\">${titleOf(row)}</a>")
        if (row.recordFailed) sb.append(" ${chip(Site.Kind.FAILED, "녹화 실패")}") else if (row.kind == Site.Kind.SETUP) sb.append(" ${chip(Site.Kind.SETUP)}")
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
        "${placeOf(row, c, u) ?: esc(c.name ?: "")}의 확인이 실패" + if (row.own.any { it.status != "PASSED" }) " — 뒤는 돌지 않음" else ""

    /**
     * A check another screen's scenario came to this screen to see ([Site.Screen.seen]), under this screen's row:
     * the scenario it is a section of — a link to its steps — and what it says.
     */
    private fun seenRow(sb: StringBuilder, l: Site.Link, within: String) {
        val r = l.row.result
        val k = when (l.status) { "PASSED" -> Site.Kind.PASSED; "FAILED" -> Site.Kind.FAILED; else -> Site.Kind.SETUP }.cls
        val q = listOf(l.row.title, r.title, r.name, l.check?.title ?: "").joinToString(" ").lowercase()
        sb.append("<tr class=\"sub $k\" data-q=\"${attr(q)}\" data-ev=\"  \"><td><i class=\"dot $k\"></i>${if (within.isEmpty()) "" else "<span class=dim>${esc(within)}</span>"}<a href=\"${attr(pageOf(r))}\">${esc(fromPath(l))}</a></td>")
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
        sb.append("<nav class=snav aria-label=\"화면\"><input type=search id=q placeholder=\"$FIND\" aria-label=\"$FIND\">")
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
        if (frame != null) sb.append("<img src=\"${attr(frame)}\" alt=\"진입 직후 화면\">")
        sb.append("<div class=b><span class=eyebrow>화면</span><h1>${esc(if (screen.parent == null) screen.name else screen.label)}</h1>")
        // without a way in of its own, where its scenarios start is all there is to say about getting here
        if (screen.entry == null && screen.entries.isNotEmpty()) sb.append("<div class=ents>${screen.entries.joinToString("") { entryLine(it) }}</div>")
        val nested = listOfNotNull(
            screen.parts.size.takeIf { it > 0 }?.let { "부분 $it" }, screen.tabs.size.takeIf { it > 0 }?.let { "탭 $it" },
            screen.opens.size.takeIf { it > 0 }?.let { "여기서 열리는 화면 $it" },
        ).joinToString("") { " · $it" }
        sb.append("<span class=dim>${tally(screen.onPage)} · ${esc(humanDuration(on.sumOf { it.timeline.durationMs }))}$nested</span>")
        if (screen.modes.isNotEmpty()) modeHead(sb, screen)
        sb.append(addButton(screen, "+ 시나리오"))
        sb.append("</div></header>")

        if (screen.modes.isNotEmpty()) diffTable(sb, screen, u)
        screenBody(sb, screen, u, pages, links)

        sb.append("</div><script>").append(SCREEN_JS).append("</script>")
        addTo?.let { addForm(sb, it, run, screens) }
        sb.append("</main><footer class=dim>generated by simul $AGENT_VERSION</footer></body></html>\n")
        val file = screenFile(out, screen.feature)
        file.parentFile?.mkdirs()
        file.writeText(sb.toString())
        return file
    }

    /**
     * How a new scenario of [place] would start, as the form says it and the file is written by it. A place with a way
     * in at or above it (`_entry.md`) starts from that — the file says nothing, and `ways` is the way in of each mode
     * with its account and what it says of itself. Where the run has no such row but the place's scenarios started
     * from one (`via`), from that one. Otherwise as most of the place's scenarios start: their address and account,
     * which the file then names (`setup`). Null when nothing ran there that says how — such a place has no `+`.
     */
    private fun startOf(place: Site.Screen): JsonObject? {
        val up = generateSequence(place) { it.parent }.toList()
        up.firstOrNull { it.ways.isNotEmpty() }?.let { holder ->
            return buildJsonObject {
                put("via", holder.feature)
                put("ways", buildJsonArray {
                    for (w in holder.ways) add(buildJsonObject { w.mode?.let { put("mode", it) }; put("account", stateOf(w.result)); put("how", plain(w.timeline.description)) })
                })
            }
        }
        val its = up.map { s -> s.scenarios.filter { it.result.setup != null } }.firstOrNull { it.isNotEmpty() } ?: return null
        fun <K> most(keys: List<K>): K? = keys.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        most(its.mapNotNull { r -> r.result.setup?.via?.let { Modes.screenOf(it) to stateOf(r.result) } })?.let { (via, account) ->
            return buildJsonObject { put("via", via); put("ways", buildJsonArray { add(buildJsonObject { put("account", account); put("how", "") }) }) }
        }
        val (deeplink, account) = most(its.mapNotNull { r -> r.result.setup?.takeIf { it.deeplink != null || it.launch }?.let { it.deeplink to stateOf(r.result) } }) ?: return null
        return buildJsonObject { put("setup", buildJsonObject { deeplink?.let { put("deeplink", it) }; put("account", account) }) }
    }

    /**
     * The `+` of [place] ([Add]): what the form needs of the place rides on the button — where its files go (`at`),
     * how a scenario of it starts ([startOf]), the modes it can be of (none for a place one mode alone has: the place
     * says the mode) and the file names taken there. Nothing without somewhere to send to, or a known start.
     */
    private fun addButton(place: Site.Screen, label: String = "+"): String {
        if (addTo == null) return ""
        val start = startOf(place) ?: return ""
        val json = buildJsonObject {
            put("at", place.feature)
            start.forEach { (k, v) -> put(k, v) }
            put("modes", buildJsonArray { if (place.only == null) place.modes.forEach { add(it) } })
            place.only?.let { put("only", it) }
            put("taken", buildJsonArray { place.rows.map { it.result.name }.distinct().forEach { add(it) } })
        }
        val what = "${pathName(place.feature)}에 시나리오 추가"
        return "<button type=button class=addb data-add=\"${attr(json.toString())}\" title=\"${attr(what)}\" aria-label=\"${attr(what)}\">${esc(label)}</button>"
    }

    /** The form the `+`s of a screen's page open ([Add]) and what it sends to: one a page, filled for the place whose `+` was clicked. */
    private fun addForm(sb: StringBuilder, to: Add, run: Site.Run, screens: List<Site.Screen>) {
        val config = buildJsonObject {
            put("url", to.url)
            put("app", run.app ?: "")
            put("states", buildJsonArray { to.states.ifEmpty { Site.rowsOf(screens).map { stateOf(it.result) }.filter { it.isNotEmpty() }.distinct() }.forEach { add(it) } })
        }
        sb.append(ADD_FORM)
        sb.append("<script>var ADD=").append(config.toString().replace("</", "<\\/")).append(";").append(ADD_JS).append("</script>")
    }

    private val ADD_FORM = """
        <dialog id=addd class=addd aria-labelledby=addt><form id=addf novalidate>
        <h2 id=addt><span class=eyebrow>시나리오 추가</span><span id=addat></span></h2>
        <div class=addw>
        <div class=addr><span class=k>시작</span><span id=addfrom></span></div>
        <div class=addr><span class=k>계정</span><span><select id=adda aria-label="계정"></select></span></div>
        <div class=addr id=addmrow hidden><span class=k>모드</span><span class=addm id=addm role=radiogroup aria-label="모드"></span></div>
        </div>
        <label class=addl><span class=k>이름</span><input id=addn autocomplete=off maxlength=80><small>파일 이름이 되고, 보고서에서 이 이름으로 불린다.</small></label>
        <label class=addl><span class=k>설명</span><input id=addp autocomplete=off placeholder="누르면 저장되고 안내가 뜬다."><small>무엇이 일어나는지 한 줄. 보고서에 그대로 나온다.</small></label>
        <div class=addl role=group aria-labelledby=addstk><span class=k id=addstk>스텝</span><ol id=addst class=addsteps></ol><button type=button class=addmore id=addmore>+ 스텝</button><small>한 칸에 한 동작, Enter로 다음 스텝. 누를 것과 볼 것은 화면에 보이는 문구를 따옴표 안에 적는다.</small></div>
        <label class=addl><span class=k>작성자</span><input id=addo autocomplete=off maxlength=40></label>
        <details class=addpv><summary>보낼 파일</summary><div class=addpp><code id=addpath></code><button type=button class=btn id=addcp>복사</button></div><pre id=addmd></pre></details>
        <p id=addmsg class=addmsg role=status></p>
        <div class=addbt><button type=button class=btn id=addx>닫기</button><button type=submit class="btn primary" id=addgo>보내기</button></div>
        </form></dialog>
    """.trimIndent().replace("\n", "")

    /**
     * The form of a screen page's `+` ([Add]): opened for the place whose button was clicked, it shows how a scenario
     * there starts and takes a name, a sentence and the steps. The steps are a numbered list, a box a step, so what is
     * typed reads as the file will: Enter starts the next step (cutting the one it is in at the caret; an empty one already waiting below is used), Backspace at
     * the head of a step joins it to the one before, the arrows walk the list, and several lines pasted become several
     * steps — numbers and bullets they came with dropped. From those
     * it writes the file as it will be sent, shown on demand: `<place>/<name>.md` (`<name>@<mode>.md` for one mode's),
     * a frontmatter only for what the place does not already say (an account other than the way in's; the address,
     * where there is no way in to inherit), the sentence, the numbered steps. What is typed is kept in the browser
     * by place until it is sent, so closing the form or a failed send loses nothing.
     */
    private val ADD_JS = """
        (function(){
          var d=document.getElementById('addd');if(!d||!d.showModal)return;
          function el(id){return document.getElementById(id)}
          var f=el('addf'),nm=el('addn'),ds=el('addp'),list=el('addst'),ow=el('addo'),ac=el('adda'),msg=el('addmsg'),go=el('addgo'),cur=null,touched=false;
          function get(k){try{return localStorage.getItem(k)}catch(e){return null}}
          function put(k,v){try{if(v==null)localStorage.removeItem(k);else localStorage.setItem(k,v)}catch(e){}}
          function key(){return 'simul-add:'+ADD.app+':'+cur.at}
          function radios(){return [].slice.call(d.querySelectorAll('input[name=addmode]'))}
          function mode(){var r=radios().filter(function(r){return r.checked})[0];return r&&r.value?r.value:null}
          function way(){var w=cur.ways||[],m=mode()||cur.only||null;return w.filter(function(x){return (x.mode||null)===m})[0]||w[0]||null}
          function account(){var w=way();return w?w.account:cur.setup?cur.setup.account:''}
          function name(){return nm.value.trim().replace(/\.md$/,'').normalize('NFC')}
          var HINTS=['"저장"을 누른다','"저장했어요"가 보이는지 확인한다'];
          function bare(s){return s.replace(/^\s*(\d+[.)]|[-*•])\s+/,'').trim()}
          function boxes(){return [].slice.call(list.querySelectorAll('textarea'))}
          function steps(){return boxes().map(function(t){return bare(t.value)}).filter(Boolean)}
          function fit(t){t.style.height='auto';t.style.height=t.scrollHeight+'px'}
          function renum(){boxes().forEach(function(t,i){t.setAttribute('aria-label','스텝 '+(i+1));t.placeholder=HINTS[i]||''})}
          function row(text,after){
            var li=document.createElement('li'),t=document.createElement('textarea'),x=document.createElement('button');
            t.rows=1;t.value=text||'';x.type='button';x.className='rm';x.textContent='×';x.title='이 스텝 지우기';x.setAttribute('aria-label','이 스텝 지우기');
            li.appendChild(t);li.appendChild(x);list.insertBefore(li,after?after.parentNode.nextSibling:null);renum();fit(t);return t;
          }
          function drop(t){var all=boxes();if(all.length<2){t.value='';fit(t);return t}var i=all.indexOf(t);list.removeChild(t.parentNode);renum();return all[i>0?i-1:1]}
          function fill(lines){list.textContent='';lines=lines.filter(Boolean);while(lines.length<2)lines.push('');lines.forEach(function(l){row(l)})}
          function at(t,pos){t.focus();t.setSelectionRange(pos,pos)}
          function changed(){preview();save();say('')}
          function path(){var n=name();return n?(cur.at?cur.at+'/':'')+n+(mode()?'@'+mode():'')+'.md':''}
          function md(){
            var front=[],o=ow.value.trim(),a=ac.value,s=cur.setup;
            if(o)front.push('owner: '+o);
            if(s){front.push('setup:');if(a)front.push('  appState: '+a);front.push(s.deeplink?'  deeplink: '+s.deeplink:'  launch: true')}
            else if(a&&a!==account())front.push('setup:','  appState: '+a);
            return (front.length?'---\n'+front.join('\n')+'\n---\n\n':'')+ds.value.trim()+'\n\n'+steps().map(function(s,i){return (i+1)+'. '+s}).join('\n')+'\n';
          }
          function check(){
            var n=name();
            if(!n)return '이름을 적어 주세요.';
            if(/[\/\\@]/.test(n)||/^[._]/.test(n))return '이름에는 / \\ @ 를 쓸 수 없고, . 이나 _ 로 시작할 수 없습니다.';
            var stem=n+(mode()?'@'+mode():'');
            if((cur.taken||[]).some(function(t){return t.normalize('NFC')===stem}))return '이 자리에 같은 이름의 시나리오가 이미 있습니다.';
            if(!ds.value.trim())return '설명을 한 줄 적어 주세요.';
            if(!steps().length)return '스텝을 한 줄 이상 적어 주세요.';
            return '';
          }
          function say(text,bad,url){
            msg.textContent=text;msg.classList.toggle('bad',!!bad);
            if(url){var a=document.createElement('a');a.href=url;a.target='_blank';a.rel='noopener';a.textContent='열기 ›';msg.appendChild(a)}
          }
          function accounts(v){
            var def=account(),all=(ADD.states||[]).slice();if(all.indexOf(def)<0)all.unshift(def);
            ac.textContent='';all.forEach(function(s){var o=document.createElement('option');o.value=s;o.textContent=s||'계정 없음';ac.appendChild(o)});
            ac.value=v!=null&&all.indexOf(v)>=0?v:def;ac.disabled=all.length<2;
          }
          function start(){
            var w=way(),only=cur.only?' · '+cur.only+' 모드':'';
            el('addfrom').textContent=cur.setup?(cur.setup.deeplink||'앱 실행'):((cur.via?cur.via.split('/').join(' › ')+' ':'')+'진입 뒤'+only+(w&&w.how?' — '+w.how:''));
          }
          function preview(){el('addpath').textContent=path()||'—';el('addmd').textContent=md()}
          function save(){
            put(key(),JSON.stringify({n:nm.value,p:ds.value,s:steps().join('\n'),m:mode()||'',a:touched?ac.value:null}));
            put('simul-add-owner',ow.value.trim()||null);
          }
          function open(b){
            cur=JSON.parse(b.getAttribute('data-add'));
            el('addat').textContent=cur.at?cur.at.split('/').join(' › '):ADD.app;
            var ms=cur.modes||[],box=el('addm');box.textContent='';el('addmrow').hidden=!ms.length;
            if(ms.length)[''].concat(ms).forEach(function(m,i){
              var l=document.createElement('label'),r=document.createElement('input');r.type='radio';r.name='addmode';r.value=m;r.checked=i===0;
              l.appendChild(r);l.appendChild(document.createTextNode(m?m+'만':'공통'));box.appendChild(l);
            });
            var dr={};try{dr=JSON.parse(get(key())||'{}')||{}}catch(e){}
            nm.value=dr.n||'';ds.value=dr.p||'';fill((dr.s||'').split('\n'));ow.value=get('simul-add-owner')||'';
            radios().forEach(function(r){if(dr.m&&r.value===dr.m)r.checked=true});
            touched=dr.a!=null;accounts(dr.a);
            start();preview();say('');go.disabled=false;
            d.showModal();boxes().forEach(fit);nm.focus();
          }
          document.addEventListener('click',function(e){var b=e.target.closest&&e.target.closest('[data-add]');if(b){e.preventDefault();open(b)}});
          f.addEventListener('input',function(e){
            if(e.target===ac)touched=true;else if(e.target.name==='addmode'&&!touched)accounts(null);
            if(e.target.parentNode&&e.target.parentNode.parentNode===list)fit(e.target);
            start();changed();
          });
          list.addEventListener('keydown',function(e){
            var t=e.target;if(t.tagName!=='TEXTAREA'||e.isComposing||e.keyCode===229)return;
            var all=boxes(),i=all.indexOf(t),a=t.selectionStart,b=t.selectionEnd;
            if(e.key==='Enter'&&!e.shiftKey){
              e.preventDefault();var rest=t.value.slice(b),nx=all[i+1];t.value=t.value.slice(0,a);fit(t);at(!rest&&nx&&!nx.value?nx:row(rest,t),0);changed();
            }else if(e.key==='Backspace'&&a===0&&b===0&&i>0){
              e.preventDefault();var p=all[i-1],n=p.value.length;p.value+=t.value;drop(t);fit(p);at(p,n);changed();
            }else if(e.key==='ArrowUp'&&a===0&&b===0&&i>0){e.preventDefault();at(all[i-1],all[i-1].value.length)}
            else if(e.key==='ArrowDown'&&a===t.value.length&&b===a&&i<all.length-1){e.preventDefault();at(all[i+1],0)}
          });
          list.addEventListener('paste',function(e){
            var t=e.target,text=(e.clipboardData||window.clipboardData).getData('text');
            if(t.tagName!=='TEXTAREA'||!/\n/.test(text))return;
            e.preventDefault();
            var lines=text.split(/\r?\n/).map(bare).filter(Boolean);if(!lines.length)return;
            var tail=t.value.slice(t.selectionEnd);t.value=t.value.slice(0,t.selectionStart)+lines[0];fit(t);
            var last=t;lines.slice(1).forEach(function(l){last=row(l,last)});
            var n=last.value.length;last.value+=tail;fit(last);at(last,n);changed();
          });
          list.addEventListener('click',function(e){var x=e.target.closest('.rm');if(!x)return;var t=drop(x.parentNode.querySelector('textarea'));at(t,t.value.length);changed()});
          el('addmore').addEventListener('click',function(){var all=boxes();at(row('',all[all.length-1]),0)});
          el('addx').addEventListener('click',function(){d.close()});
          el('addcp').addEventListener('click',function(){
            try{navigator.clipboard.writeText(md()).then(function(){say('복사했습니다.')},function(){say('복사하지 못했습니다.',true)})}catch(e){say('복사하지 못했습니다.',true)}
          });
          f.addEventListener('submit',function(e){
            e.preventDefault();
            var bad=check();if(bad){say(bad,true);return}
            go.disabled=true;say('보내는 중…');
            var body={id:Date.now().toString(36)+Math.random().toString(36).slice(2,8),app:ADD.app,path:path(),content:md(),owner:ow.value.trim(),page:location.href.split('#')[0]};
            fetch(ADD.url,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})
              .then(function(r){return r.text().then(function(t){var j={};try{j=JSON.parse(t)||{}}catch(e){}if(!r.ok)throw new Error(j.message||('HTTP '+r.status));return j})})
              .then(function(j){
                put(key(),null);nm.value=ds.value='';fill([]);preview();go.disabled=false;
                say(j.message||'보냈습니다.',false,/^https?:\/\//.test(j.url||'')?j.url:null);
              })
              .catch(function(e){say('보내지 못했습니다 ('+((e&&e.message)||e)+'). 적은 내용은 그대로 있습니다.',true);go.disabled=false});
          });
        })();
    """.trimIndent()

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
            sb.append("<div class=tg><span class=tgl>탭</span>")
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
            val own = when (screen.place) { Site.Place.TAB -> "이 탭에서"; Site.Place.PART -> null; else -> "이 화면에서" }
            for ((state, rows) in byState.entries.sortedBy { it.key != main }) {
                val title = if (state == main) own else "다른 계정으로 보면 <code class=e>${esc(state.ifEmpty { "계정 없음" })}</code>"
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
                        val what = when { bunch.mode != null -> modeChip(screen.modes, bunch.mode, "${bunch.mode}만"); bunch.differs -> "모드마다 다르게"; else -> "공통" }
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
                val mark = part.only?.takeIf { screen.only == null }?.let { modeChip(part.modes, it, "${it}만") } ?: ""
                sb.append("<section class=part id=\"${attr(sid(part))}\"${modeAttr(part.modes, part.only)}><div class=ph><h2>${esc(part.label)}</h2>$mark<span class=dim>${tally(part.onPage)}</span>${addButton(part)}</div>")
                screenBody(sb, part, u, pages, links)
                sb.append("</section>")
                continue
            }
            val tabs = slot.tabs
            val open = tabs.firstOrNull { Site.kindOn(it.onPage) == Site.Kind.FAILED } ?: tabs.first()
            sb.append("<section class=\"part tabpart\"><div class=ph><span class=pk>탭</span><h2>${tabs.joinToString(" / ") { esc(it.label) }}</h2><span class=dim>${tally(tabs.flatMap { it.onPage })}</span></div>")
            sb.append("<div class=tabrow role=tablist aria-label=\"${attr(screen.label)}의 탭\">")
            for (t in tabs) {
                val (p, n) = passedOn(t.onPage)
                sb.append("<button type=button role=tab class=\"${Site.kindOn(t.onPage).cls}\" id=\"${attr("tab-" + sid(t))}\" aria-controls=\"${attr(sid(t))}\" aria-selected=${t === open}${modeAttr(t.modes, t.only)}><span class=tn>${esc(t.label)}</span>${t.only?.let { modeChip(t.modes, it, "${it}만") } ?: ""}<span class=tc>$p/$n</span></button>")
            }
            sb.append("</div>")
            for (t in tabs) {
                sb.append("<div role=tabpanel id=\"${attr(sid(t))}\" aria-labelledby=\"${attr("tab-" + sid(t))}\"${modeAttr(t.modes, t.only)}${if (t === open) "" else " hidden"}><div class=tphead><b>${esc(t.label)}</b>${t.only?.let { modeChip(t.modes, it, "$it 모드에만 있는 탭") } ?: ""}<span class=dim>${tally(t.onPage)}</span>${addButton(t)}</div>")
                screenBody(sb, t, u, pages, links)
                sb.append("</div>")
            }
            sb.append("</section>")
        }
        if (tabsAt < 0) ownScenarios()

        // ---- the screens that open from it: each has a page of its own
        val opens = screen.opens
        if (opens.isNotEmpty()) {
            sb.append("<section class=blk><h3>여기서 열리는 화면</h3><div class=opens>")
            for (o in opens) {
                val kind = Site.kindOn(o.subtree)
                val (p, n) = passedOn(o.subtree)
                val status = when (kind) { Site.Kind.FAILED -> "FAILED"; Site.Kind.PASSED -> "PASSED"; Site.Kind.SETUP -> "NONE" }
                // how it opens is what its way in says of itself
                val how = o.entry?.timeline?.description?.takeIf { it.isNotEmpty() }?.let { "<span class=oh>${esc(plain(it))}</span>" } ?: ""
                val what = Site.rowsOf(o.onPage).filterNot { it.isEntry }.joinToString(" · ") { esc(it.title) }
                val mark = o.only?.let { "<span class=oh>${modeChip(o.modes, it, "${it}만")}</span>" } ?: ""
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
            sb.append("<section class=blk>${blockHead("들어오는 길", ways)}<div class=ways>").append(own)
            for (l in ways) linkRow(sb, l, u, pages, here)
            sb.append("</div></section>")
        }
    }

    /** A block's heading on a screen's page: how many of the lines from other screens failed, and a note. */
    private fun blockHead(title: String, links: List<Site.Link>, note: String? = null): String {
        val failed = links.count { it.status == "FAILED" }
        val hn = listOfNotNull(if (failed > 0) "<b class=bad>실패 $failed</b>" else null, note).joinToString(" · ")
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
        val addr = r.setup?.entry?.let { "<code class=e>${esc(it)}</code>" } ?: ""
        val more = " <a class=more href=\"${attr(u + pageOf(r))}\">스텝·영상 ›</a>"
        // a way in that is one mode's: marked with it, and gone when the page shows another mode
        val dm = modeAttr(screen.modes, row.mode)
        val mc = modeChip(screen.modes, row.mode)
        if (t.steps.isEmpty()) {
            sb.append("<div class=\"in skipped\"$dm>${icon("NONE")}<span class=ip>${mc}진입</span><span class=it>$addr <span class=st2>${esc(r.reason ?: "돌지 않음")}</span></span></div>")
            return
        }
        val status = if (row.kind == Site.Kind.PASSED) "PASSED" else "FAILED"
        // a part has no way in of its own: its scenarios start from this one too
        val here = Mentions.norm(screen.feature)
        val under = screen.subtree.flatMap { it.scenarios }
        val waiting = under.count { Site.waitsFor(it, here, row.mode) }
        val from = under.count { it.result.setup?.via?.let(Mentions::norm) == here && (row.mode == null || it.result.setup?.mode == row.mode) } + waiting
        val note = if (from > 0) "<span class=st2>이 화면의 시나리오 ${from}개가 여기서 시작한다</span>" else ""
        val why = if (status != "FAILED") "" else
            "<br><span class=reason>${esc(t.failedStepOf?.let { f -> "${noOf(t, f)}. ${f.text} · ${humanReason(f.reason)}" } ?: row.recordFailure ?: t.reason ?: "failed")}" +
                (if (waiting > 0) " — 시나리오 ${waiting}개를 돌리지 못했다" else "") + "</span>"
        val moves = t.steps.filterNot { verifies(it.text) }
        if (moves.isEmpty()) {
            sb.append("<div class=\"in ${cls(status)}\"$dm>${icon(status)}<span class=ip>${mc}딥링크</span><span class=it>$addr<span class=st2>이 주소가 바로 연다</span>$note$more$why</span></div>")
        } else {
            sb.append("<div class=\"in skipped\"$dm><i class=\"ic none\">–</i><span class=ip>${mc}딥링크</span><span class=it>없음</span></div>")
            sb.append("<div class=\"in ${cls(status)}\"$dm>${icon(status)}<span class=ip>${mc}진입</span><span class=it>$addr 를 열고 ${moves.joinToString(" / ") { stepText(it.text) }}$note$more$why</span></div>")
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
        sb.append("<section class=\"blk chg\"${modeAttr(screen.modes, one)}><h3><span class=cgt>$CHANGES</span><span class=hn>${seen.size}${if (failed > 0) " · <b class=bad>실패 $failed</b>" else ""}</span></h3><div class=ways>")
        for (l in seen) {
            val mode = modeOf(l)
            sb.append("<div class=\"in ${cls(l.status)}\"${modeAttr(screen.modes, mode)}>${icon(l.status)}<a class=ip href=\"${attr(u + scenarioHref(l.row.result))}\" title=\"이 변경을 하는 시나리오\">${changeAt(l, screen).let { (at, what) -> "${esc(at)} › <b>${esc(what)}</b>" }}</a>")
            // what the check was handed to look for, after its sentence: `작품 치이카와`
            val given = l.check?.given.orEmpty().entries.joinToString("") { (k, v) -> "<span class=cgv>${esc(k)} ${esc(v)}</span>" }
            sb.append("<span class=it>${modeChip(screen.modes, mode)}${mentions(l.text, u, pages, here)}$given${l.check?.appState?.let { " <span class=to>${esc(it)} 계정으로</span>" } ?: ""}")
            if (l.status == "FAILED") (l.check?.let { whyNot(l.row, it) } ?: orphanFailure(l.row))?.let { sb.append("<br><span class=reason>${esc(it)}</span>") }
            sb.append("</span></div>")
        }
        sb.append("</div></section>")
    }
    /** What the pages call the checks of a change made on another screen: on the place they show (its block) and on the scenario that makes the change (its count). */
    private const val CHANGES = "변경 확인"

    /** What a scenario of several checks says ahead of them: its prose, its preparation, and why it did not run or failed outside a check. */
    private fun scenarioNotes(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>) {
        val r = row.result
        val t = row.timeline
        if (row.checks.any { it.title != null } && t.description.isNotEmpty()) sb.append("<p class=spd>${mentions(t.description, u, pages)}</p>")
        t.sections.firstOrNull { it.preparation }?.let { prep ->
            sb.append("<p class=prep>준비 · ${t.steps.filter { it.n in prep.from..prep.to }.joinToString(" / ") { stepText(it.text) }}</p>")
        }
        if (row.kind == Site.Kind.SETUP) sb.append("<p class=dim>${esc(r.reason ?: "돌지 않음")}</p>")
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
            val at = (c.deeplink?.let { " <code class=\"e dl\">${esc(it)}</code>" } ?: c.entry?.let { " <span class=to>${esc(leaf(it))}의 진입으로 연다</span>" } ?: "") +
                (c.appState?.let { " <span class=to>${esc(it)} 계정으로</span>" } ?: "")
            val why = whyNot(row, c)?.takeIf { c.status == "FAILED" && c.steps.none { st -> st.status == "FAILED" } }?.let { "<br><span class=reason>${esc(it)}</span>" } ?: ""
            sb.append("<details class=\"ft ${cls(c.status)}\"${if (c.status == "FAILED") " open" else ""}><summary>${icon(c.status)}<b class=fn><span class=no>${i + 1}</span>${esc(c.name ?: row.title)}</b>")
            sb.append("<span class=fs>${mentions(c.description, u, pages)}$at$why</span><span class=ckn>${if (c.steps.isEmpty()) "" else "${c.steps.size}스텝"}</span></summary><div class=fb>")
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
        return "<span class=\"flm${if (failed > 0) " failed" else ""}\">$CHANGES <b>${cs.size}</b>${if (failed > 0) " · 실패 $failed" else ""}</span>"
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
        val mark = if (row.recordFailed && row.failedAway == null) chip(Site.Kind.FAILED, "녹화 실패") else if (row.kind == Site.Kind.SETUP) chip(Site.Kind.SETUP) else ""
        val flow = runs(row).joinToString("<i class=flr aria-hidden=true>→</i>") { (away, cs) ->
            if (away) awayChip(cs) else "<span class=\"fla ${cls(cs[0].status)}\">${esc(cs[0].title ?: row.title)}</span>"
        }
        val open = row.here != Site.Kind.PASSED || row.away.any { it.status == "FAILED" }
        sb.append("<details class=\"ft chg ${row.here.cls}\" id=\"${attr(anchorOf(row.result))}\"${modeAttr(modes, row.mode)}${if (open) " open" else ""}><summary>${icon(status)}<b class=fn>${esc(row.title)}</b>")
        sb.append("<span class=fs>${if (chip) modeChip(modes, row.mode) else ""}<span class=flw>$flow</span>$mark</span><span class=ckn>확인 ${row.own.size}</span></summary><div class=fb>")
        scenarioNotes(sb, row, u, pages)
        checkLines(sb, row, u, pages)
        sb.append("${scenarioMeta(row, u)}</div></details>")
    }

    /** The account a scenario ran as, how long it took, and the way to its steps and video. */
    private fun scenarioMeta(row: Site.Row, u: String): String =
        "<span class=fm>${esc(listOf(stateOf(row.result), humanDuration(row.timeline.durationMs)).filter { it.isNotEmpty() }.joinToString(" · "))} · <a class=more href=\"${attr(u + pageOf(row.result))}\">스텝·영상 ›</a></span>"

    /** `확인 3 · 실패 1` of one scenario. */
    private fun checkTally(row: Site.Row): String {
        val (p, n) = row.own.let { c -> c.count { it.status == "PASSED" } to c.size }
        val failed = row.own.count { it.status == "FAILED" }
        return "확인 $n · ${if (failed > 0) "<b class=bad>실패 $failed</b>" else if (p == n) "전부 통과" else "통과 $p"}"
    }

    /**
     * A scenario of several checks (`##` sections) on its screen's page: a block of its own — its name and how its
     * checks stand, its prose, then every check as a line, read without opening anything. A check opens to its steps.
     */
    private fun scenarioGroup(sb: StringBuilder, row: Site.Row, u: String, pages: Map<String, String>, chip: Boolean = true) {
        val modes = modesOf(row)
        val status = when (row.here) { Site.Kind.FAILED -> "FAILED"; Site.Kind.PASSED -> "PASSED"; Site.Kind.SETUP -> "NONE" }
        val mark = if (row.recordFailed && row.failedAway == null) " " + chip(Site.Kind.FAILED, "녹화 실패") else if (row.kind == Site.Kind.SETUP) " " + chip(Site.Kind.SETUP) else ""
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
        val mark = if (row.recordFailed) chip(Site.Kind.FAILED, "녹화 실패") else if (row.kind == Site.Kind.SETUP) chip(Site.Kind.SETUP) else ""
        sb.append("<details class=\"ft ${row.kind.cls}$pair\" id=\"${attr(anchorOf(r))}\"${modeAttr(modes, row.mode)}${if (row.kind != Site.Kind.PASSED) " open" else ""}><summary>${icon(status)}<b class=fn>${esc(row.title)}</b>")
        sb.append("<span class=fs>${if (chip) modeChip(modes, row.mode) else ""}${mentions(c.description, u, pages)}$mark</span><span class=ckn>${if (c.steps.isEmpty()) "" else "${c.steps.size}스텝"}</span></summary><div class=fb>")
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
                val not = if (i > 0) null else when (r.kind) { Site.Kind.FAILED -> "bad" to " 실패"; Site.Kind.SETUP -> "off" to " 안 돌림"; Site.Kind.PASSED -> null }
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
        val mark = if (g.any { it.recordFailed }) chip(Site.Kind.FAILED, "녹화 실패") else if (kind == Site.Kind.SETUP) chip(Site.Kind.SETUP) else ""
        val steps = g.maxOf { it.checks[0].steps.size }
        sb.append("<details class=\"ft ${kind.cls}\" id=\"${attr(anchorOf(row.result))}\"${if (kind != Site.Kind.PASSED) " open" else ""}><summary>${icon(statusOf(g))}<b class=fn>${esc(row.title)}</b>")
        sb.append("<span class=fs>${anchors(g)}${mentions(c.description, u, pages)}$mark${ranLine(g)}</span><span class=ckn>${if (steps == 0) "" else "${steps}스텝"}</span></summary><div class=fb>")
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
        val mark = if (g.any { it.recordFailed && it.failedAway == null }) " " + chip(Site.Kind.FAILED, "녹화 실패") else if (row.kind == Site.Kind.SETUP) " " + chip(Site.Kind.SETUP) else ""
        val status = when (row.here) { Site.Kind.FAILED -> "FAILED"; Site.Kind.PASSED -> "PASSED"; Site.Kind.SETUP -> "NONE" }
        sb.append("<div class=\"grp ${row.here.cls}\" id=\"${attr(anchorOf(g[0].result))}\">${anchors(g)}<div class=gh>${icon(status)}<b class=fn>${esc(row.title)}</b><span class=gt>${checkTally(row)}</span>$mark</div>${ranLine(g)}")
        scenarioNotes(sb, row, u, pages)
        checkLines(sb, row, u, pages)
        sb.append("<span class=fm>" + g.joinToString(" · ") { r -> "<span${modeAttr(modes, r.ranIn)}>${esc(r.runLabel ?: "")} <a class=more href=\"${attr(u + pageOf(r.result))}\">스텝·영상 ›</a></span>" } + "</span></div>")
    }

    /** A check's steps: the ones that check set apart from the ones that get there, the failed one with why. */
    private fun stepList(sb: StringBuilder, steps: List<ResultJson.Step>) {
        sb.append("<ol class=st>")
        for (s in steps) {
            sb.append("<li class=\"${cls(s.status)}${if (s.status == "PASSED" && verifies(s.text)) " v" else ""}\">${stepText(s.text)}")
            if (s.status == "FAILED") sb.append("<br><span class=why>${esc(humanReason(s.reason))}</span>")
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
        if (rec != null) sb.append(chip(Site.Kind.FAILED, "녹화 실패 · ${rec.failedStepOf?.let { at(rec, it) } ?: "${rec.failedStep ?: rec.steps.size}/${rec.steps.size}"}"))
        else {
            sb.append(chip(row.kind, replayStatus))
            if (row.recordFailed) sb.append(chip(Site.Kind.FAILED, "녹화 실패"))
        }

        sb.append("<span class=right>${avatar(r.owner)}${if (r.owner != null) " · " else ""}${esc(hm(t.startedAt))} · ${esc(humanDuration(t.durationMs))}</span></div>")
        if (r.description.isNotEmpty()) sb.append("<p class=desc>${esc(plain(r.description))}</p>")
        // a trace replayed on another OS version than it was recorded on: said once, small — screens that are not the app's differ
        if (rec == null) r.recordedOnOtherOs?.let { sb.append("<div class=osnote>녹화한 기기는 ${esc(it)}, 재생한 기기는 ${esc(r.os ?: "")} — 공유 시트·브라우저처럼 앱 밖의 화면은 다를 수 있음</div>") }
        if (rec != null) {
            val f = rec.failedStepOf
            sb.append("<div class=reason>LLM 녹화 ${esc(hm(rec.startedAt))} · ${esc(humanDuration(rec.durationMs))} — ${esc(stoppedAt(rec))}${f?.reason?.let { " · ${esc(it)}" } ?: ""} — 아래가 그 타임라인</div>")
        } else row.record?.let { recSummary ->
            val then = when {
                !row.recordFailed -> " — 아래는 그 trace의 재생"
                row.replayed -> " — trace는 커밋본 그대로, 아래는 그 재생"
                else -> " — 커밋된 trace가 없어 재생하지 않음"
            }
            sb.append("<div class=\"${if (row.recordFailed) "reason" else "dim"}\">LLM 녹화: ${esc(row.recordFailure ?: "${recSummary.status} · ${humanDuration(recSummary.durationMs)}")}$then</div>")
            // the recording left no directory: what record.json kept of the step the agent gave up on
            recSummary.failedStep?.takeIf { row.recordFailed }?.let { f ->
                sb.append("<div class=\"step failed static\"><div class=line><span class=icon>✕</span><div class=text><div class=mono><span class=n>녹화 ${f.index}.</span> ${stepText(f.text)}</div><div class=meta>${esc(f.reason ?: "failed")}</div></div></div>")
                if (f.screen.isNotEmpty()) sb.append("<div class=fail><div><h4>그때 화면</h4><div class=mono>${f.screen.take(12).joinToString("<br>") { "<span class=dim>· ${esc(it)}</span>" }}</div></div></div>")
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
        val heading = if (rec != null) "오늘 녹화 (LLM)" else "STEPS"
        val hint = if (video != null) "스텝이나 막대를 클릭하면 영상이 그 스텝으로 이동" else "스텝을 클릭하면 그 스텝이 끝난 화면"
        val download = if (video != null) "<div class=btns><a class=btn href=\"${attr(video)}\" download>mp4 다운로드</a></div>" else ""
        if (t.sections.isEmpty()) {
            sb.append("<div class=cols data-scope><section class=steps><h2>$heading</h2>")
            if (t.steps.isEmpty()) sb.append("<p class=dim>재생 없음 — ${esc(t.reason ?: t.status)}</p>")
            setupRow(sb, t)
            timeline(sb, t, filmAt = rec?.failedStep, film = frames.actions)
            sb.append("</section><aside class=replay><h2>${if (rec != null) "녹화" else "REPLAY"} · ${esc(hm(t.startedAt))}</h2>")
            player(sb, t, t.steps, video, thumbs, footer = "<div class=dim>$hint</div>$download")
            sb.append("</aside></div>")
        } else {
            sb.append("<section class=\"steps grouped\"><h2>$heading<span class=hint>구간마다 그 구간의 영상 · $hint</span></h2>")
            flowStrip(sb, t, playable = video != null)
            setupRow(sb, t)
            timeline(sb, t, filmAt = rec?.failedStep, film = frames.actions, players = Players(video, thumbs))
            if (video != null) sb.append("<div class=whole><span class=dim>영상 파일은 하나입니다 — 구간마다 그 구간만 재생합니다.</span><a class=btn href=\"${attr(video)}\" download>전체 mp4 다운로드</a></div>")
            sb.append("</section>")
        }

        // ---- under a failed recording: what the replay of the committed trace did, folded
        if (rec != null) {
            if (!row.replayed) sb.append("<p class=dim>커밋된 trace가 없어 재생하지 않음 — ${esc(r.reason ?: "no trace")}</p>")
            else {
                sb.append("<details class=replaysec><summary>커밋된 trace의 재생 · ${esc(replayStatus)}<span class=dim> — 오늘 실패와 별개 (trace는 커밋본 그대로)</span></summary><div class=steps>")
                timeline(sb, r, interactive = false)
                if (replayVideo != null) sb.append("<div class=btns><a class=btn href=\"${attr(replayVideo)}\" download>재생 mp4 다운로드</a></div>")
                sb.append("</div></details>")
            }
        }

        // ---- the step timeline for the player
        sb.append("<script>const STEPS=").append(stepsJson(t, thumbs)).append(";").append(JS).append("</script>")
        sb.append("</main><footer class=dim>generated by simul $AGENT_VERSION</footer></body></html>\n")
        val file = pageFile(out, r)
        file.parentFile?.mkdirs()
        file.writeText(sb.toString())
        return file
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
            sb.append(if (first != null) "<img class=still src=\"${attr(first)}\" alt=\"스텝 화면\">" else "<span class=dim>녹화 없음 (--video)</span>")
        }
        // the current step's line sits under the frame, not over it: laid over the video it hid the app's bottom bar
        sb.append("</div><div class=caption>${executed.firstOrNull()?.let { "${noOf(t, it)}/${outOf(t, it)} · ${esc(it.text)}" } ?: ""}</div>")
        sb.append("<div class=controls>")
        if (video != null) sb.append("<button type=button class=play aria-label=\"재생\">▶</button>")
        // one part per step, all the same width: sized by duration, a one-second step was a sliver next to a long one
        sb.append("<span class=segments>")
        for (s in steps) sb.append("<i class=\"${cls(s.status)}\" data-step=${s.n} title=\"${noOf(t, s)}. ${attr(s.text)}\"></i>")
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
    private fun flowStrip(sb: StringBuilder, r: ResultJson.Result, playable: Boolean) {
        if (r.sections.size < 2) return
        var order = 0
        sb.append("<nav class=flow aria-label=\"구간 흐름\">")
        r.sections.forEachIndexed { i, sec ->
            if (i > 0) sb.append("<i>→</i>")
            val took = if (sec.status == "SKIPPED") "" else "<span>${"%.1fs".format(r.steps.filter { it.n in sec.from..sec.to }.sumOf { it.durationMs } / 1000.0)}</span>"
            sb.append("<a class=\"${cls(sec.status)}${if (sec.preparation) " prep" else ""}\" href=\"#sec-$i\">${if (sec.preparation) "" else "<b>${++order}</b>"}${esc(sec.name)}$took</a>")
        }
        if (playable) sb.append("<button type=button class=\"btn chain\">▶ 이어 재생</button>")
        sb.append("</nav>")
    }

    /**
     * Where a section started, as the runner does it: the first at the scenario's way in; every one after it with
     * the app stopped and opened again there — what the sections before it changed is kept, the screen they ended
     * on is not; one with a `setup:` of its own at its place and as its account.
     */
    private fun startOf(r: ResultJson.Result, sec: ResultJson.Section): String {
        val where = sec.deeplink?.let { "<code class=e>${esc(it)}</code>" } ?: sec.entry?.let { "${esc(leaf(it))}의 진입" }
            ?: r.setup?.via?.let { "${esc(leaf(it))}의 진입" } ?: r.setup?.deeplink?.let { "<code class=e>${esc(it)}</code>" } ?: "첫 화면"
        val account = sec.appState?.let { " · ${esc(it)} 계정으로" } ?: ""
        return if (sec === r.tests.firstOrNull()) "${where}에서 시작$account"
        else "앱을 다시 열어 ${where}에서 시작$account" + if (sec.appState == null) " · 앞 구간이 바꾼 것은 그대로" else ""
    }

    /**
     * The steps of a run. A scenario with sections gets one block per section, in the order they ran: its number
     * in that order, title, status, how long, its prose, then its steps numbered as the scenario numbers them.
     * The preparation (`setup: ensure`) stands ahead of them unnumbered — it tests nothing — with what the model found or
     * did, folded when there was nothing to do. A section an earlier failure kept from running is folded too.
     */
    private fun timeline(sb: StringBuilder, r: ResultJson.Result, interactive: Boolean = true, filmAt: Int? = null, film: List<Frame> = emptyList(), players: Players? = null) {
        if (r.sections.isEmpty()) { r.steps.forEach { s -> stepRow(sb, r, s, interactive, if (s.n == filmAt) film else emptyList()) }; return }
        var order = 0
        // With players every section is a block of the page's full width, one under the other: its steps with the
        // room to read them — the Firebase events under a step are long lines — and its video beside them. Side by
        // side, three or four to a row, the events could not be read (nate, 2026-11-18).
        if (players != null) sb.append("<div class=secgrid>")
        for (sec in r.sections) {
            val steps = r.steps.filter { it.n in sec.from..sec.to }
            val ran = sec.status != "SKIPPED"
            val did = steps.sumOf { it.actions.size }
            val (kind, label) = when {
                sec.status == "FAILED" -> Site.Kind.FAILED to if (sec.preparation) "준비 실패" else "실패"
                !ran -> Site.Kind.SETUP to "안 돌림"
                sec.preparation -> Site.Kind.SETUP to "준비됨"
                else -> Site.Kind.PASSED to "통과"
            }
            val took = "%.1fs".format(steps.sumOf { it.durationMs } / 1000.0)
            val open = ran && !(sec.preparation && sec.status == "PASSED" && did == 0)
            sb.append("<details class=\"sec ${cls(sec.status)}${if (sec.preparation) " prep" else ""}\"${if (players != null) " id=sec-${r.sections.indexOf(sec)} data-scope" else ""}${if (open) " open" else ""}><summary>")
            sb.append("<span class=ord>${if (sec.preparation) "⚙" else (++order).toString()}</span><span class=stitle>${esc(sec.name)}</span>${chip(kind, label)}")
            sb.append("<span class=sinfo>" + when {
                !ran -> "앞에서 실패해 돌지 않음"
                sec.preparation -> "모델이 준비 · ${if (did == 0) "한 일 없음" else "조작 ${did}번"} · $took"
                else -> "${steps.size}스텝 · $took"
            } + "</span></summary><div class=sbody>")
            // the section's own player with its steps; a section that did not run has nothing to play. Its sentence
            // heads the steps, not the block: beside the player it does not push the video down
            val playing = players?.takeIf { ran }
            if (playing != null) sb.append("<div class=scols><div class=ssteps>")
            if (sec.description.isNotEmpty()) sb.append("<p class=sdesc>${esc(plain(sec.description))}</p>")
            if (ran && !sec.preparation) sb.append("<div class=sfrom>${startOf(r, sec)}</div>")
            if (sec.preparation) sb.append("<div class=snote>테스트가 아니라 준비입니다. 지난 실행이 남긴 상태가 무엇이든 아래 구간이 같은 상태에서 시작하도록, 재생에서도 모델이 화면을 보고 필요한 만큼만 조작합니다.</div>")
            for (s in steps) stepRow(sb, r, s, interactive, if (s.n == filmAt) film else emptyList(), prep = sec.preparation)
            if (playing != null) {
                sb.append("</div>")
                player(sb, r, steps, playing.video, playing.thumbs, clip = true)
                sb.append("</div>")
            }
            sb.append("</div></details>")
        }
        if (players != null) sb.append("</div>")
    }

    /**
     * One step. A failed one is expanded: expected vs actual evidence, what the agent did there (a recording: the
     * actions in order and the frame after each, [film]) and logcat around the failing moment. [interactive] rows
     * drive the player; the folded replay under a failed recording is static.
     */
    private fun stepRow(sb: StringBuilder, r: ResultJson.Result, s: ResultJson.Step, interactive: Boolean = true, film: List<Frame> = emptyList(), prep: Boolean = false) {
        val icon = when (s.status) { "PASSED" -> "✓"; "FAILED" -> "✕"; else -> "–" }
        val target = s.actions.lastOrNull()?.let { it.target ?: it.tool }?.let { "→ ${esc(it)} · " } ?: ""
        val attrs = if (interactive) " data-step=${s.n}${s.videoMs?.let { " data-video-ms=$it" } ?: ""}" else ""
        sb.append("<div class=\"step ${cls(s.status)}${if (interactive) "" else " static"}\"$attrs><div class=line><span class=icon>$icon</span><div class=text><div class=mono><span class=n>${noOf(r, s)}.</span> ${stepText(s.text)}")
        s.criterion?.let { sb.append("<br><span class=criterion>:: ${esc(it)}</span>") }
        sb.append("</div><div class=meta>")
        sb.append(when {
            // a preparation step has no evidence to show: what the model did, and what it said of the state
            prep && s.status == "PASSED" -> (s.actions.takeIf { it.isNotEmpty() }?.joinToString(" → ") { esc(it.target?.let { t -> "${it.tool} $t" } ?: it.tool) } ?: "한 일 없음") +
                (s.reason?.let { " · ${esc(it)}" } ?: "") + " · " + "%.1fs".format(s.durationMs / 1000.0)
            else -> when (s.status) {
            "PASSED" -> target + (s.found.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "+ ") ?: "evidence 없음") + " · " + "%.1fs".format(s.durationMs / 1000.0)
            "FAILED" -> target + "FAILED · ${esc(s.reason ?: "")}"
            else -> "SKIPPED"
            }
        })
        sb.append("</div></div></div>")
        eventsBlock(sb, s.events, s.startedMs)
        if (s.status == "FAILED") {
            val missing = s.expected - s.found.toSet()
            if (prep) sb.append("<div class=fail><div><h4>그때 화면</h4><div class=\"mono screen\">${s.screen.take(8).joinToString("<br>") { "<span class=dim>· ${esc(it)}</span>" }.ifEmpty { "<span class=dim>-</span>" }}</div></div>")
            else {
            sb.append("<div class=fail><div class=cols2><div><h4>기대 (${if (s.mode == "llm") "시나리오" else "trace"})</h4><div class=mono>")
            sb.append(if (s.expected.isEmpty()) "<span class=dim>evidence 없음</span>" else s.expected.joinToString("<br>") { "+ ${esc(it)}" })
            sb.append("</div></div><div><h4>실제</h4><div class=\"mono actual\">")
            val actual = s.found.map { "+ ${esc(it)}" } + missing.map { "<span class=miss>· ${esc(it)} 없음</span>" } +
                s.screen.take(6).map { "<span class=dim>· ${esc(it)}</span>" }
            sb.append(if (actual.isEmpty()) "<span class=dim>-</span>" else actual.joinToString("<br>"))
            sb.append("</div></div></div>")
            }
            // a recording: the gestures the agent tried on this step, in order, and what each left on screen
            if (s.actions.isNotEmpty() || film.isNotEmpty()) {
                sb.append("<div><h4>에이전트가 한 일</h4>")
                if (s.actions.isNotEmpty()) sb.append("<div class=mono>${s.actions.joinToString(" → ") { esc(it.target?.let { t -> "${it.tool} ${t}" } ?: it.tool) }}</div>")
                if (film.isNotEmpty()) sb.append("<div class=film>${film.joinToString("") { "<figure><img src=\"${attr(it.src)}\" alt=\"${attr(it.caption)}\" loading=lazy><figcaption>${esc(it.caption)}</figcaption></figure>" }}</div>")
                sb.append("</div>")
            }
            // logcat around the failing moment: the last gesture of the step, else its start
            val at = r.startedAtMs + (s.actions.lastOrNull()?.atMs ?: s.startedMs)
            val lines = Site.logcatWindow(File(r.dir, "logcat.txt"), at - 2000, at + 2000)
            if (lines.isNotEmpty()) sb.append("<div><h4>logcat (탭 전후 2초)</h4><pre class=log>${esc(lines.joinToString("\n") { it.replaceFirst(Regex("^\\d+\\.\\d+\\s+\\d+\\s+\\d+\\s+"), "") })}</pre></div>")
            sb.append("</div>")
        }
        sb.append("</div>")
    }

    /** The app's launch events — what Firebase saw between setup and the first step — as a static row ahead of the steps. */
    private fun setupRow(sb: StringBuilder, r: ResultJson.Result) {
        if (r.setupEvents.isEmpty()) return
        sb.append("<div class=\"step static setup\"><div class=line><span class=icon>⚙</span><div class=text><div class=mono><span class=n>setup</span> 앱 시작 — 첫 스텝 전</div><div class=meta>${esc(humanDuration(r.steps.firstOrNull { it.status != "SKIPPED" }?.startedMs ?: 0))}</div></div></div>")
        eventsBlock(sb, r.setupEvents, 0)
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
            })
        }
    }.toString()

    // ------------------------------------------------------------------ page chrome

    private fun head(sb: StringBuilder, title: String, up: String) {
        sb.append("<!doctype html><html lang=\"ko\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>").append(esc(title)).append("</title>")
        sb.append("<link rel=\"stylesheet\" href=\"https://fonts.googleapis.com/css2?family=IBM+Plex+Sans+KR:wght@400;500;600&family=IBM+Plex+Mono:wght@400;500&display=swap\">")
        sb.append("<style>").append(CSS).append("</style></head><body>")
    }

    /**
     * One player per `[data-scope]` — the page, or each section of a scenario that has them: the scope's step rows and
     * its player's bar seek its video, which plays only its own window of the mp4 (`data-from`/`data-to`, ms) and
     * shows its time from there (the metadata may be in before this runs — a local file's usually is — so the window
     * is applied either way). Starting one pauses the others. `.chain` plays the scopes through: from the first, each
     * to the end of its window and on to the next one that is open, the page scrolling to it; anything the reader
     * does to a player or a step ends that. The strip marks the section that is playing.
     */
    private val JS = """
        (function(){
          function byN(n){for(var i=0;i<STEPS.length;i++)if(STEPS[i].n==n)return STEPS[i];return null}
          function fmt(ms){ms=Math.max(0,ms|0);return Math.floor(ms/60000)+':'+('0'+Math.floor(ms/1000)%60).slice(-2)}
          var videos=[],clips=[],chain=false,chainBtn=document.querySelector('.chain');
          function chained(on){chain=on;if(chainBtn)chainBtn.textContent=on?'❚❚ 멈춤':'▶ 이어 재생'}
          function next(c){var i=clips.indexOf(c)+1;while(i<clips.length&&clips[i].sc.open===false)i++;if(i<clips.length)clips[i].start();else chained(false)}
          function strip(sc,on){var a=sc.id?document.querySelector('.flow a[href="#'+sc.id+'"]'):null;if(a)a.classList.toggle('on',on)}
          [].slice.call(document.querySelectorAll('[data-scope]')).forEach(function(sc){
            var pl=sc.querySelector('.player');if(!pl)return;
            var v=pl.querySelector('video'),cap=pl.querySelector('.caption'),still=pl.querySelector('img.still'),time=pl.querySelector('.time'),play=pl.querySelector('.play');
            var rows=[].slice.call(sc.querySelectorAll('.step[data-step]')),segs=[].slice.call(pl.querySelectorAll('.segments i[data-step]'));
            var mine=rows.map(function(r){return byN(+r.dataset.step)}).filter(Boolean);
            var from=pl.dataset.from?+pl.dataset.from:0,to=pl.dataset.to?+pl.dataset.to:null;
            function mark(n){rows.forEach(function(r){r.classList.toggle('on',r.dataset.step==n)});segs.forEach(function(s){s.classList.toggle('on',s.dataset.step==n)});var s=byN(n);if(s&&cap)cap.textContent=s.no+'/'+s.total+' · '+s.text;if(s&&still&&s.thumb)still.src=s.thumb}
            function seek(ms){v.currentTime=ms/1000;v.play().catch(function(){})}
            function go(n){var s=byN(n);if(!s)return;mark(n);if(!v||s.videoMs==null)return;if(v.readyState>=1)seek(s.videoMs);else v.addEventListener('loadedmetadata',function(){seek(s.videoMs)},{once:true})}
            rows.forEach(function(r){r.addEventListener('click',function(e){var x=e.target.closest('a,details,code,pre');if(x&&r.contains(x))return;chained(false);go(+r.dataset.step)})});
            segs.forEach(function(s){s.addEventListener('click',function(){chained(false);go(+s.dataset.step)})});
            if(mine.length)mark(mine[0].n);
            if(!v)return;
            videos.push(v);
            var clip={sc:sc,start:function(){sc.scrollIntoView({behavior:'smooth',block:'start'});if(v.readyState>=1)seek(from);else v.addEventListener('loadedmetadata',function(){seek(from)},{once:true})}};
            clips.push(clip);
            function end(){return to!=null?to:(v.duration*1000||0)}
            function shown(){if(time)time.textContent=fmt(v.currentTime*1000-from)+' / '+fmt(end()-from)}
            function ready(){if(v.currentTime*1000<from)v.currentTime=from/1000;shown()}
            if(v.readyState>=1)ready();else v.addEventListener('loadedmetadata',ready,{once:true});
            v.addEventListener('timeupdate',function(){var t=v.currentTime*1000,cur=null;if(to!=null&&t>=to&&!v.paused){var on=chain;v.pause();if(on)next(clip)}for(var i=0;i<mine.length;i++){if(mine[i].videoMs!=null&&mine[i].videoMs<=t+50)cur=mine[i]}if(cur)mark(cur.n);shown()});
            v.addEventListener('play',function(){play.textContent='❚❚';strip(sc,true);videos.forEach(function(o){if(o!==v)o.pause()})});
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
        .ic{flex-shrink:0;width:18px;height:18px;border-radius:50%;display:inline-flex;align-items:center;justify-content:center;font-size:11px;font-weight:700;font-style:normal;background:var(--okbg);color:var(--okfg)}.ic.failed{background:var(--fail);color:var(--onfail)}.ic.skipped{background:var(--chipbg);color:var(--faint)}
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
        ol.st{margin:4px 0 10px 28px;padding:10px 12px 10px 34px;background:var(--panel);border-radius:8px;font-size:13px;color:var(--dim);display:flex;flex-direction:column;gap:3px}ol.st li.v{color:var(--fg);font-weight:500}ol.st li.failed{color:var(--failfg)}ol.st li.skipped{color:var(--faint)}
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
        .addb{font:inherit;font-size:13px;line-height:18px;min-width:26px;padding:2px 7px;border:1px solid var(--line2);border-radius:6px;background:none;color:var(--dim);cursor:pointer;white-space:nowrap}
        .addb:hover{color:var(--fg);border-color:var(--dim)}.addb:focus-visible{outline:2px solid var(--info);outline-offset:2px}.shead .addb{align-self:flex-start;margin-top:4px}.tphead .addb{margin-left:auto}
        dialog.addd{width:min(560px,calc(100vw - 32px));max-height:calc(100vh - 32px);padding:0;border:1px solid var(--line2);border-radius:12px;background:var(--card);color:var(--fg)}
        dialog.addd::backdrop{background:color-mix(in srgb,var(--logbg) 60%,transparent)}.addd form{display:flex;flex-direction:column;gap:14px;padding:20px}.addd h2{display:flex;flex-direction:column;gap:2px;font-size:19px}
        .addw{display:flex;flex-direction:column;gap:6px;padding:10px 12px;background:var(--panel);border-radius:8px;font-size:13px;color:var(--ink2)}.addr{display:grid;grid-template-columns:40px minmax(0,1fr);gap:10px;align-items:baseline}.addr[hidden]{display:none}
        .addd .k{font-size:12px;font-weight:600;color:var(--faint)}.addm{display:flex;flex-wrap:wrap;gap:4px 14px}.addm label{display:inline-flex;align-items:center;gap:5px;cursor:pointer}
        .addl{display:flex;flex-direction:column;gap:4px}.addl small{font-size:12px;color:var(--faint)}
        .addl input,.addl textarea,.addd select{font:inherit;border:1px solid var(--line2);border-radius:6px;background:var(--bg);color:var(--fg)}.addl input,.addl textarea{width:100%;padding:7px 10px}.addl textarea{display:block;resize:none;overflow:hidden;line-height:1.5;min-height:36px}
        .addsteps{list-style:none;margin:0;padding:0;display:flex;flex-direction:column;gap:6px;counter-reset:addst}.addsteps li{counter-increment:addst;display:grid;grid-template-columns:22px minmax(0,1fr) 22px;gap:8px;align-items:start}
        .addsteps li::before{content:counter(addst);margin-top:8px;height:20px;line-height:20px;border-radius:10px;background:var(--chipbg);color:var(--ink2);font-size:11.5px;font-weight:600;text-align:center;font-variant-numeric:tabular-nums}
        .addsteps li:focus-within::before{background:var(--fg);color:var(--onfg)}.addsteps .rm{margin-top:7px;width:22px;height:22px;padding:0;border:0;border-radius:4px;background:none;color:var(--faint);font-size:16px;line-height:1;cursor:pointer}
        .addsteps .rm:hover{color:var(--fg);background:var(--chipbg)}.addsteps .rm:focus-visible,.addmore:focus-visible{outline:2px solid var(--info);outline-offset:1px}.addsteps li:only-child .rm{visibility:hidden}
        .addmore{align-self:flex-start;margin-left:30px;padding:2px 0;border:0;background:none;font:inherit;font-size:12.5px;color:var(--dim);cursor:pointer}.addmore:hover{color:var(--fg)}.addd select{padding:2px 6px;font-size:13px}
        .addl input:focus-visible,.addl textarea:focus-visible,.addd select:focus-visible{outline:2px solid var(--info);outline-offset:1px}.addl ::placeholder{color:var(--faint)}
        .addpv{font-size:12.5px;color:var(--dim)}.addpv summary{cursor:pointer}.addpp{display:flex;align-items:center;gap:10px;margin-top:8px}.addpp code{flex:1;min-width:0;overflow-wrap:anywhere}.addpp .btn,.addbt .btn{flex:0 0 auto}
        .addpv pre{margin:8px 0 0;padding:10px 12px;background:var(--code);border-radius:6px;white-space:pre-wrap;overflow-wrap:anywhere;max-height:200px;overflow:auto;color:var(--ink2)}
        .addmsg{margin:0;min-height:20px;font-size:13px;color:var(--dim)}.addmsg.bad{color:var(--failfg)}.addmsg a{margin-left:8px}.addbt{display:flex;justify-content:flex-end;gap:8px}.addbt .btn:disabled{opacity:.5;cursor:default}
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
