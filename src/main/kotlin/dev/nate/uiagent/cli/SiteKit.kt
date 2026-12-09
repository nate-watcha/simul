package dev.nate.uiagent.cli

/**
 * What the pages of one report are drawn with — [SitePages.build] makes one for a run: the words they speak ([tx]),
 * the run's screens, which a link to a screen or to a scenario is made from, and the pieces more than one page uses:
 * escaping, where a page is, the marks of a status, where a step stands, what a check says, its Firebase events, a
 * page's head.
 *
 * The pages themselves are functions of this kit, a file each: the first page in SiteHome.kt; a screen's in
 * SiteScreen.kt, with its modes in SiteModes.kt and its scenarios' lines in SiteScenarios.kt; a scenario's in
 * SiteDetail.kt, with its step rows and player in SiteSteps.kt. What they copy beside themselves is SiteFiles.kt,
 * their stylesheet and scripts SiteAssets.kt.
 */
internal class SiteKit(val tx: ReportText, rows: List<Site.Row>) {

    /** The screens a mention in this run's prose can name, before the run's own are added ([known]). */
    private val mentioned: Set<String> = rows.flatMap { r -> listOf(Mentions.norm(r.result.feature)) + r.timeline.mentions + r.timeline.tests.flatMap { it.mentions } }.toSet()

    /** The run's screens, each knowing where it is nested ([Site.screens]). */
    val screens: List<Site.Screen> = Site.screens(rows)

    /** The run's screens by name — what a link to a screen or to a scenario is made from. */
    val tree: Map<String, Site.Screen> = screens.associateBy { Mentions.norm(it.feature) }

    /** The screens a mention in this run's prose can name: the run's own and those its results say they mention (where a mention ends is not in the text, see [Mentions]). */
    val known: Set<String> = mentioned + tree.keys

    /** Every mention among the run's scenarios ([Site.links]): what one screen's page shows of another's. */
    val links: List<Site.Link> = Site.links(screens)

    /** Why a step was UNVERIFIABLE as the recording's model said it, by scenario id and step: a replay only repeats that the recording could not tell. */
    private val unsureWhy: Map<Pair<String, Int>, String> =
        rows.flatMap { row -> row.recording?.steps.orEmpty().filter { it.status == "UNVERIFIABLE" && it.reason != null }.map { (row.id to it.n) to it.reason!! } }.toMap()
    fun whyUnsure(r: ResultJson.Result, s: ResultJson.Step) = unsureWhy[r.id to s.n] ?: s.reason ?: ""

    /** What the recording's model pointed at as why a step passed — a replayed step has it from its trace. */
    fun pointsOf(s: ResultJson.Step): List<ResultJson.Point> = if (s.status == "PASSED") s.points else emptyList()
    /** The chip of one of [pointsOf]: a button where the frame can show it ([boxed]), told apart from the rest of the evidence by its label. */
    fun whyChip(p: ResultJson.Point, boxed: Boolean): String {
        val a = " data-k=\"${attr(tx.because)}\"" + if (p.inside > 0) " title=\"${attr(tx.groupOf(p.inside))}\"" else ""
        return if (boxed) "<button type=button class=\"ev why\"$a>${esc(p.text)}</button>" else "<span class=\"ev why\"$a>${esc(p.text)}</span>"
    }

    // ------------------------------------------------------------------ words

    fun esc(s: String) = escapeHtml(s)
    fun attr(s: String) = esc(s).replace("'", "&#39;")
    /** A section by its name — the preparation by the pages' word for it (the runner calls it [ScenarioMd.PREPARATION]). */
    fun secName(sec: ResultJson.Section) = if (sec.preparation) tx.preparation else sec.name
    /** A way in's address as the pages show it: the deeplink, or the pages' word for a plain launch. */
    fun addr(entry: String) = esc(if (entry == ResultJson.Setup.LAUNCH) tx.appLaunch else entry)

    /**
     * A step's sentence with what it quotes set apart: `"작품" 탭을 누른다` — the quotes are the words on the screen the step
     * taps, types or looks for, and read on their own they are the path the scenario takes. Steps only: a description's
     * quote is a sentence's quote, and the spec reads as prose.
     */
    fun stepText(text: String): String {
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
    fun hm(iso: String?): String = iso?.takeIf { it.length >= 16 }?.substring(11, 16) ?: ""

    // ------------------------------------------------------------------ where a page is, and the links between them

    /** From a page of [feature] back to the run's root: `../` a directory. */
    fun up(feature: String) = if (feature.isEmpty()) "" else "../".repeat(feature.count { it == '/' } + 1)
    fun pageOf(r: ResultJson.Result) = SitePages.pageOf(r)
    fun screenPageOf(feature: String) = SitePages.screenPageOf(feature)

    /**
     * The page of a check that is read apart from its scenario ([apart]) — the [section]th of the run's sections —
     * next to the scenario's own, whose frames and video it plays: `<feature>/<name>.<state>.check2.html`.
     */
    fun checkPageOf(r: ResultJson.Result, section: Int) = "${r.id}.check$section.html"

    /** The page of a way in's restore check ([ResultJson.Restore]), next to the way in's own: `<feature>/_entry.restore.html`. */
    fun restorePageOf(r: ResultJson.Result) = "${r.id}.restore.html"

    /**
     * A check of [row] that has a page of its own: one that is another screen's — it opened that screen to see what
     * the scenario changed ([Site.Row.away]), or is a file of that screen the scenario handed over to. The scenario
     * runs it between its own sections; it is read by itself, after the change it came to see.
     */
    fun apart(row: Site.Row, c: Site.Check) = c in row.away || c.handed

    /** The check of [row] that [sec] of its timeline [t] is; null for the preparation, or a run that is not the one the row is told by. */
    fun checkAt(row: Site.Row, t: ResultJson.Result, sec: ResultJson.Section): Site.Check? =
        if (t === row.timeline) t.tests.indexOf(sec).takeIf { it >= 0 }?.let(row.checks::getOrNull) else null

    /** [sectionOf] the other way: the section of [row]'s timeline that its check [c] is. */
    fun sectionAt(row: Site.Row, c: Site.Check): Int? {
        val t = row.timeline
        return row.checks.indexOf(c).takeIf { it >= 0 }?.let(t.tests::getOrNull)?.let(t.sections::indexOf)?.takeIf { it >= 0 }
    }

    /** Where a check another screen's scenario left on a place ([Site.Link]) is read with its steps: its own page — the scenario's, for one without. */
    fun checkHref(l: Site.Link): String =
        l.check?.takeIf { apart(l.row, it) }?.let { sectionAt(l.row, it) }?.let { checkPageOf(l.row.result, it) } ?: pageOf(l.row.result)

    /** A screen's place on the page it shares with the screen it is a part or a tab of: `s:프로필_헤더`, `s:활동`. */
    fun sid(s: Site.Screen) = "s:" + s.feature.removePrefix(s.page.feature).trimStart('/').replace(' ', '_')

    /** Where a screen is read, from the run's root: its page — and on a page it shares, its place there. */
    fun screenHref(feature: String): String {
        val s = tree[Mentions.norm(feature)] ?: return screenPageOf(feature)
        return screenPageOf(s.page.feature) + if (s.page === s) "" else "#" + sid(s)
    }

    /** A scenario's line on its screen's page: its key, under its part or tab when the page is another screen's (two tabs may each hold an `empty`). */
    fun anchorOf(r: ResultJson.Result): String {
        val s = tree[Mentions.norm(r.feature)]
        return if (s == null || s.page === s) r.key else sid(s).removePrefix("s:") + "/" + r.key
    }

    fun scenarioHref(r: ResultJson.Result) = screenPageOf(tree[Mentions.norm(r.feature)]?.page?.feature ?: r.feature) + "#" + anchorOf(r)

    /** A screen's name as a path is read: `나의 왓챠 › 활동`. */
    fun pathName(feature: String) = feature.ifEmpty { "(root)" }.replace("/", " › ")
    /** A screen's own name, without the screens above it. */
    fun leaf(feature: String) = feature.substringAfterLast('/')

    // ------------------------------------------------------------------ marks

    fun chip(kind: Site.Kind, text: String = tx.kind(kind)) = "<span class=\"chip ${kind.cls}\">${esc(text)}</span>"
    fun avatar(owner: String?) = owner?.let { "<span class=owner><span class=avatar>${esc(it.take(1).uppercase())}</span>${esc(it)}</span>" } ?: ""
    fun cls(status: String) = when (status) { "PASSED" -> "passed"; "FAILED" -> "failed"; "UNVERIFIABLE" -> "unsure"; else -> "skipped" }
    fun icon(status: String) = "<i class=\"ic ${cls(status)}\">${when (status) { "PASSED" -> "✓"; "FAILED" -> "✕"; "UNVERIFIABLE" -> "?"; else -> "–" }}</i>"
    fun statusOf(rows: List<Site.Row>) = when (Site.kindOf(rows)) { Site.Kind.FAILED -> "FAILED"; Site.Kind.PASSED -> "PASSED"; Site.Kind.SETUP -> "NONE" }

    // ------------------------------------------------------------------ where a step stands, and how a run went

    /** A step's number as the scenario writes it: counted within its section, through the whole scenario without sections. */
    fun noOf(r: ResultJson.Result, s: ResultJson.Step) = if (s.mode == ResultJson.Restore.STEP_MODE) 1 else r.sectionOf(s.n)?.let { s.n - it.from + 1 } ?: s.n
    /** How many steps [s] is counted among: its section's, or the scenario's. */
    fun outOf(r: ResultJson.Result, s: ResultJson.Step) = if (s.mode == ResultJson.Restore.STEP_MODE) 1 else r.sectionOf(s.n)?.let { it.to - it.from + 1 } ?: r.steps.count { it.mode != ResultJson.Restore.STEP_MODE }

    /** `3/7`, or `팔로우 추가 1/2` in a scenario with sections — where a step stands. */
    fun at(r: ResultJson.Result, s: ResultJson.Step) = (r.sectionOf(s.n)?.let { "${secName(it)} " } ?: "") + "${noOf(r, s)}/${outOf(r, s)}"
    /** `7스텝 중 3에서 멈춤` / `팔로우 추가 1/2에서 멈춤` */
    fun stoppedAt(r: ResultJson.Result) = r.failedStepOf?.takeIf { r.sections.isNotEmpty() }?.let { tx.stoppedAt(at(r, it)) }
        ?: tx.stoppedAtStep(r.failedStep ?: r.steps.size, r.steps.size)

    /** `PASSED · 4/4`, `FAILED · 3/7` — by sections when the scenario has them: `PASSED · 구간 1/2`, `FAILED · 팔로우 추가 1/2`. */
    fun verdict(r: ResultJson.Result): String = when (r.status) {
        "PASSED" -> if (r.sections.isEmpty()) "PASSED · ${r.steps.count { it.status == "PASSED" }}/${r.steps.size}"
                    else "PASSED · ${tx.sections} ${r.tests.count { it.status == "PASSED" }}/${r.tests.size}"
        "FAILED" -> "FAILED · ${r.failedStepOf?.let { at(r, it) } ?: "${r.failedStep}/${r.steps.size}"}"
        "SKIPPED_SETUP" -> "SETUP · ${tx.notRun}"
        else -> "${tx.notRun} · ${r.reason ?: r.status}"
    }

    /** A replay's `replay broken: evidence not on screen: toast` in words; any other reason as it is. */
    fun humanReason(reason: String?): String = reason?.let {
        Regex("^replay broken: evidence not on screen: (.+)$").find(it)?.let { m -> tx.evidenceGone(m.groupValues[1]) } ?: it
    } ?: "failed"

    // ------------------------------------------------------------------ what a check says

    /** The account state a scenario starts from: its `setup`'s, else its `states:` variant. */
    fun stateOf(r: ResultJson.Result) = r.setup?.appState ?: r.state ?: ""

    /** `통과 24/25`: the checks read on [screens] that passed, of all. */
    fun passedOn(screens: List<Site.Screen>) = Site.checksOn(screens).let { c -> c.count { it.status == "PASSED" } to c.size }

    /** Why a failed scenario none of whose checks failed did: its preparation, or a recording that left no steps. */
    fun orphanFailure(row: Site.Row): String? {
        if (row.kind != Site.Kind.FAILED || row.checks.any { it.status == "FAILED" }) return null
        val t = row.timeline
        return t.failedStepOf?.let { f -> "${t.sectionOf(f.n)?.let(::secName) ?: tx.failed} — ${noOf(t, f)}. ${f.text} · ${humanReason(f.reason)}" } ?: row.recordFailure ?: t.reason ?: "failed"
    }

    /** Why a check is not a pass: its failed step's reason (a scenario may have more than one failed check), or why the scenario never ran. */
    fun whyNot(row: Site.Row, c: Site.Check): String? = when (c.status) {
        "FAILED" -> c.steps.firstOrNull { it.status == "FAILED" }?.let { humanReason(it.reason) } ?: row.recordFailure ?: row.timeline.reason
        "NONE" -> row.result.reason
        else -> null
    }

    /** A step that checks is what the scenario is there to confirm; the others get there. */
    fun verifies(text: String) = text.endsWith("확인한다") || text.startsWith("Verify", ignoreCase = true)
    /** Prose with each `@화면` mention as the screen's name alone, where it is not drawn as a link. */
    fun plain(text: String): String = Mentions.parts(text, known).joinToString("") { (t, screen) -> if (screen == null) t else leaf(t) }

    /**
     * What a scenario did that [c], one of its looks at another screen, came to see: the nearest of its own checks
     * ahead of the look — `평가` for `평가 뒤 활동 탭`. Null when the look is its first section.
     */
    fun changeOf(row: Site.Row, c: Site.Check): String? =
        row.checks.take(row.checks.indexOf(c).coerceAtLeast(0)).lastOrNull { it !in row.away && it.title != null }?.title

    /**
     * Where a check of [row] that is another screen's ([Site.Row.away]) is read: `프로필 › 활동 › 평가`, a link to
     * that place on its page.
     */
    fun placeOf(row: Site.Row, c: Site.Check, u: String): String? {
        val own = tree[Mentions.norm(row.result.feature)]
        val to = c.mentions.firstNotNullOfOrNull { m -> tree[m]?.takeIf { it !== own } } ?: return null
        return "<a href=\"${attr(u + screenHref(to.feature))}\">${esc(pathName(to.feature))}</a>"
    }

    // ------------------------------------------------------------------ firebase events

    /**
     * Firebase events, each by the app's id for it (its name where the app sends none, [Site.Fired]), the name and
     * how many times on hover. An id is a link to the first page's search for it — every scenario that sends that
     * event.
     */
    fun eventIds(events: List<Site.Fired>, u: String) = events.joinToString("") { e ->
        val find = java.net.URLEncoder.encode(e.key, "UTF-8").replace("+", "%20")
        "<a class=evid href=\"${attr("${u}index.html#q=$find")}\" data-ev=\"${attr(e.key.lowercase())}\" data-name=\"${attr(e.name.lowercase())}\" " +
            "title=\"${attr(e.name + if (e.count > 1) " ×${e.count}" else "")}\">${esc(e.key)}</a>"
    }

    /** What a search finds [rows] by among their events: an id typed whole (` 530 115 `, so `53` is not `530`). */
    fun evIds(rows: List<Site.Row>) = rows.flatMap { it.events }.map { it.key.lowercase() }.distinct().joinToString(" ", " ", " ")
    /** The names of the events [rows] sent, for a search by a part of one (`view`). */
    fun evNames(rows: List<Site.Row>) = rows.flatMap { it.events }.map { it.name.lowercase() }.distinct().joinToString(" ")

    // ------------------------------------------------------------------ page chrome

    fun head(sb: StringBuilder, title: String, up: String) {
        sb.append("<!doctype html><html lang=\"${tx.code}\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>").append(esc(title)).append("</title>")
        sb.append("<link rel=\"stylesheet\" href=\"https://fonts.googleapis.com/css2?family=IBM+Plex+Sans+KR:wght@400;500;600&family=IBM+Plex+Mono:wght@400;500&display=swap\">")
        sb.append("<style>").append(SiteAssets.CSS).append("</style></head><body>")
    }
}
