package dev.nate.uiagent.cli

import java.net.URLEncoder

internal class SiteKit(val tx: ReportText, rows: List<Site.Row>) {

    private val screensNamedInProse: Set<String> =
        rows.flatMap { r -> listOf(Mentions.norm(r.result.feature)) + r.timeline.mentions + r.timeline.tests.flatMap { it.mentions } }.toSet()

    val screens: List<Site.Screen> = Site.screens(rows)

    val screenByKey: Map<String, Site.Screen> = screens.associateBy { it.key }

    val mentionableScreens: Set<String> = screensNamedInProse + screenByKey.keys

    val links: List<Site.Link> = Site.links(screens)

    private val recordingsReasonForUnverifiable: Map<Pair<String, Int>, String> =
        rows.flatMap { row -> row.recording?.steps.orEmpty().filter { it.status == "UNVERIFIABLE" }.mapNotNull { s -> s.reason?.let { (row.id to s.n) to it } } }.toMap()

    fun whyUnverifiable(r: ResultJson.Result, s: ResultJson.Step) = recordingsReasonForUnverifiable[r.id to s.n] ?: s.reason ?: ""

    fun elementsModelPointedAt(s: ResultJson.Step): List<ResultJson.Point> = if (s.status == "PASSED") s.points else emptyList()

    fun pointedElementChip(p: ResultJson.Point, clickable: Boolean): String {
        val attrs = " data-k=\"${attr(tx.because)}\"" + if (p.inside > 0) " title=\"${attr(tx.groupOf(p.inside))}\"" else ""
        return if (clickable) "<button type=button class=\"ev why\"$attrs>${esc(p.text)}</button>" else "<span class=\"ev why\"$attrs>${esc(p.text)}</span>"
    }

    fun esc(s: String) = escapeHtml(s)
    fun attr(s: String) = esc(s).replace("'", "&#39;")
    fun sectionName(sec: ResultJson.Section) = if (sec.preparation) tx.preparation else sec.name
    fun address(entry: String) = esc(if (entry == ResultJson.Setup.LAUNCH) tx.appLaunch else entry)
    fun entryAddressCode(r: ResultJson.Result) = r.setup?.entry?.let { "<code class=e>${address(it)}</code>" } ?: ""

    fun stepText(text: String): String {
        val sb = StringBuilder()
        var at = 0
        for (quoted in QUOTED_WORDS.findAll(text)) {
            sb.append(esc(text.substring(at, quoted.range.first))).append("<span class=q>").append(esc(quoted.value)).append("</span>")
            at = quoted.range.last + 1
        }
        return sb.append(esc(text.substring(at))).toString()
    }

    fun hourMinute(isoStamp: String?): String = isoStamp?.takeIf { it.length >= 16 }?.substring(11, 16) ?: ""

    fun pathToRoot(feature: String) = if (feature.isEmpty()) "" else "../".repeat(feature.count { it == '/' } + 1)
    fun pageOf(r: ResultJson.Result) = SitePages.pageOf(r)
    fun screenPageOf(feature: String) = SitePages.screenPageOf(feature)
    fun checkPageOf(r: ResultJson.Result, sectionIndex: Int) = "${r.id}.check$sectionIndex.html"
    fun restorePageOf(r: ResultJson.Result) = "${r.id}.restore.html"

    fun screenOf(r: ResultJson.Result): Site.Screen? = screenByKey[Mentions.norm(r.feature)]

    fun hasOwnPage(row: Site.Row, c: Site.Check) = c in row.away || c.handed

    fun checkOfSection(row: Site.Row, t: ResultJson.Result, sec: ResultJson.Section): Site.Check? =
        if (t === row.timeline) t.tests.indexOf(sec).takeIf { it >= 0 }?.let(row.checks::getOrNull) else null

    fun sectionIndexOf(row: Site.Row, c: Site.Check): Int? {
        val t = row.timeline
        return row.checks.indexOf(c).takeIf { it >= 0 }?.let(t.tests::getOrNull)?.let(t.sections::indexOf)?.takeIf { it >= 0 }
    }

    fun checkHref(l: Site.Link): String =
        l.check?.takeIf { hasOwnPage(l.row, it) }?.let { sectionIndexOf(l.row, it) }?.let { checkPageOf(l.row.result, it) } ?: pageOf(l.row.result)

    fun placeId(s: Site.Screen) = "s:" + s.feature.removePrefix(s.page.feature).trimStart('/').replace(' ', '_')

    fun screenHref(s: Site.Screen): String = screenPageOf(s.page.feature) + if (s.page === s) "" else "#" + placeId(s)

    fun anchorOf(r: ResultJson.Result): String {
        val s = screenOf(r)
        return if (s == null || s.page === s) r.key else placeId(s).removePrefix("s:") + "/" + r.key
    }

    fun scenarioHref(r: ResultJson.Result) = screenPageOf(screenOf(r)?.page?.feature ?: r.feature) + "#" + anchorOf(r)

    fun pathName(feature: String) = feature.ifEmpty { "(root)" }.replace("/", " › ")
    fun leaf(feature: String) = feature.substringAfterLast('/')

    fun chip(kind: Site.Kind, text: String = tx.kind(kind)) = "<span class=\"chip ${kind.cls}\">${esc(text)}</span>"
    fun avatar(owner: String?) = owner?.let { "<span class=owner><span class=avatar>${esc(it.take(1).uppercase())}</span>${esc(it)}</span>" } ?: ""
    fun cls(status: String) = when (status) { "PASSED" -> "passed"; "FAILED" -> "failed"; "UNVERIFIABLE" -> "unsure"; else -> "skipped" }
    fun icon(status: String) = "<i class=\"ic ${cls(status)}\">${when (status) { "PASSED" -> "✓"; "FAILED" -> "✕"; "UNVERIFIABLE" -> "?"; else -> "–" }}</i>"
    fun statusOf(rows: List<Site.Row>) = Site.worstOf(rows).status
    fun counterCls(kind: Site.Kind) = "c${if (kind == Site.Kind.FAILED) " bad" else ""}"

    fun numberInSection(r: ResultJson.Result, s: ResultJson.Step) = if (s.isRestoreCheck) 1 else r.sectionOf(s.n)?.let { s.n - it.from + 1 } ?: s.n
    fun stepsInSection(r: ResultJson.Result, s: ResultJson.Step) =
        if (s.isRestoreCheck) 1 else r.sectionOf(s.n)?.let { it.to - it.from + 1 } ?: r.steps.count { !it.isRestoreCheck }

    fun position(r: ResultJson.Result, s: ResultJson.Step) = (r.sectionOf(s.n)?.let { "${sectionName(it)} " } ?: "") + "${numberInSection(r, s)}/${stepsInSection(r, s)}"
    fun stoppedAt(r: ResultJson.Result) = r.failedStepOf?.takeIf { r.sections.isNotEmpty() }?.let { tx.stoppedAt(position(r, it)) }
        ?: tx.stoppedAtStep(r.failedStep ?: r.steps.size, r.steps.size)

    fun verdict(r: ResultJson.Result): String = when (r.status) {
        "PASSED" -> if (r.sections.isEmpty()) "PASSED · ${r.steps.count { it.status == "PASSED" }}/${r.steps.size}"
                    else "PASSED · ${tx.sections} ${r.tests.count { it.status == "PASSED" }}/${r.tests.size}"
        "FAILED" -> "FAILED · ${r.failedStepOf?.let { position(r, it) } ?: "${r.failedStep}/${r.steps.size}"}"
        "SKIPPED_SETUP" -> "SETUP · ${tx.notRun}"
        else -> "${tx.notRun} · ${r.reason ?: r.status}"
    }

    fun humanReason(reason: String?): String = reason?.let {
        REPLAY_EVIDENCE_GONE.find(it)?.let { m -> tx.evidenceGone(m.groupValues[1]) } ?: it
    } ?: "failed"

    fun failedStepLine(t: ResultJson.Result, failed: ResultJson.Step) = "${numberInSection(t, failed)}. ${failed.text} · ${humanReason(failed.reason)}"

    fun stateOf(r: ResultJson.Result) = r.setup?.appState ?: r.state ?: ""

    fun passedOn(screens: List<Site.Screen>) = Site.checksOn(screens).let { c -> c.count { it.status == "PASSED" } to c.size }

    fun failureOutsideChecks(row: Site.Row): String? {
        if (row.kind != Site.Kind.FAILED || row.checks.any { it.status == "FAILED" }) return null
        val t = row.timeline
        return t.failedStepOf?.let { f -> "${t.sectionOf(f.n)?.let(::sectionName) ?: tx.failed} — ${failedStepLine(t, f)}" } ?: row.recordFailure ?: t.reason ?: "failed"
    }

    fun whyNotPassed(row: Site.Row, c: Site.Check): String? = when (c.status) {
        "FAILED" -> c.steps.firstOrNull { it.status == "FAILED" }?.let { humanReason(it.reason) } ?: row.recordFailure ?: row.timeline.reason
        Site.NEVER_RAN -> row.result.reason
        else -> null
    }

    fun whyLinkFailed(l: Site.Link): String? =
        if (l.status == "FAILED") l.check?.let { whyNotPassed(l.row, it) } ?: failureOutsideChecks(l.row) else null

    fun verifies(stepText: String) = stepText.endsWith("확인한다") || stepText.startsWith("Verify", ignoreCase = true)

    fun withoutMentionMarks(text: String): String =
        Mentions.parts(text, mentionableScreens).joinToString("") { (part, screen) -> if (screen == null) part else leaf(part) }

    fun changeSeenBy(row: Site.Row, look: Site.Check): String? =
        row.checks.take(row.checks.indexOf(look).coerceAtLeast(0)).lastOrNull { it !in row.away && it.title != null }?.title

    fun otherScreenOf(row: Site.Row, c: Site.Check): Site.Screen? {
        val own = screenOf(row.result)
        return c.mentions.firstNotNullOfOrNull { m -> screenByKey[m]?.takeIf { it !== own } }
    }

    fun placeLink(row: Site.Row, c: Site.Check, toRoot: String): String? =
        otherScreenOf(row, c)?.let { "<a href=\"${attr(toRoot + screenHref(it))}\">${esc(pathName(it.feature))}</a>" }

    fun givenChips(c: Site.Check?) = c?.given.orEmpty().entries.joinToString("") { (name, value) -> "<span class=cgv>${esc(name)} ${esc(value)}</span>" }

    fun asAccountNote(appState: String?) = appState?.let { " <span class=to>${tx.asAccount(esc(it))}</span>" } ?: ""

    fun failedCount(failed: Int) = if (failed > 0) " · <b class=bad>${tx.failed} $failed</b>" else ""

    fun howChecksWent(failed: Int, passed: Int, checks: Int) =
        if (failed > 0) "<b class=bad>${tx.failed} $failed</b>" else if (passed == checks) tx.allPassed else "${tx.passed} $passed"

    fun eventIds(events: List<Site.Fired>, toRoot: String) = events.joinToString("") { e ->
        "<a class=evid href=\"${attr("${toRoot}index.html#q=${encodedForUrlFragment(e.key)}")}\" data-ev=\"${attr(e.key.lowercase())}\" data-name=\"${attr(e.name.lowercase())}\" " +
            "title=\"${attr(e.name + if (e.count > 1) " ×${e.count}" else "")}\">${esc(e.key)}</a>"
    }

    fun eventIdsToSearchWhole(rows: List<Site.Row>) = rows.flatMap { it.events }.map { it.key.lowercase() }.distinct().joinToString(" ", " ", " ")
    fun eventNamesToSearch(rows: List<Site.Row>) = rows.flatMap { it.events }.map { it.name.lowercase() }.distinct().joinToString(" ")

    val comesBackSentence: String get() = tx.comesBack.replaceFirstChar { it.uppercase() }

    fun restoreNotTried(reason: String?) = "${tx.restoreNotTried}${reason?.let { " — ${esc(it)}" } ?: ""}"

    fun sourceOf(r: ResultJson.Result) = r.source ?: ".simul/scenarios/${r.file}"

    fun head(sb: StringBuilder, title: String) {
        sb.append("<!doctype html><html lang=\"${tx.code}\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>").append(esc(title)).append("</title>")
        sb.append("<link rel=\"stylesheet\" href=\"https://fonts.googleapis.com/css2?family=IBM+Plex+Sans+KR:wght@400;500;600&family=IBM+Plex+Mono:wght@400;500&display=swap\">")
        sb.append("<style>").append(SiteAssets.CSS).append("</style></head><body>")
    }

    fun crumbsBar(sb: StringBuilder, toRoot: String, app: String, crumbsUnderApp: String, date: String) {
        sb.append("<div class=topbar><div class=inner><span class=brand>simul</span><nav class=crumbs><a href=\"${toRoot}index.html\">${esc(app)}</a><span>/</span>$crumbsUnderApp</nav><span class=right>${esc(date)}</span></div></div>")
    }

    fun foot(sb: StringBuilder) {
        sb.append("</main><footer class=dim>generated by simul $AGENT_VERSION</footer></body></html>\n")
    }

    private companion object {
        val QUOTED_WORDS = Regex("\"[^\"]+\"")
        val REPLAY_EVIDENCE_GONE = Regex("^replay broken: evidence not on screen: (.+)$")
    }
}

private fun encodedForUrlFragment(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

internal val ResultJson.Step.isRestoreCheck: Boolean get() = mode == ResultJson.Restore.STEP_MODE

internal fun seconds(ms: Long): String = "%.1fs".format(ms / 1000.0)
