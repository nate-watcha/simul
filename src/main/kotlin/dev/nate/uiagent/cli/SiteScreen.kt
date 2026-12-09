package dev.nate.uiagent.cli

import dev.nate.uiagent.humanDuration
import java.io.File

internal fun SiteKit.renderScreen(run: Site.Run, screen: Site.Screen, out: File, opts: SitePages.Options, entryFrame: String?): File {
    val app = opts.appName ?: run.app ?: "app"
    val toRoot = pathToRoot(screen.feature)
    val heading = if (screen.parent == null) screen.name else screen.label
    val screensAbove = generateSequence(screen.parent) { it.parent }.toList().reversed()
        .joinToString("") { "<a href=\"${attr(toRoot + screenHref(it))}\">${esc(it.label)}</a><span>/</span>" }
    val hasModes = screen.modes.isNotEmpty()
    val sb = StringBuilder()
    head(sb, "${screen.name} · $app")
    crumbsBar(sb, toRoot, app, "$screensAbove<b>${esc(heading)}</b>", run.date)
    sb.append("<main class=screen>")
    listOfScreens(sb, screen, toRoot)
    sb.append("<div class=doc${if (hasModes) " data-mode=all" else ""}>")
    screenHeader(sb, screen, heading, entryFrame)
    if (hasModes) modeDifferenceTable(sb, screen, toRoot)
    screenBody(sb, screen, toRoot)
    sb.append("</div><script>").append(SiteAssets.SCREEN_JS).append("</script>")
    foot(sb)
    val file = SitePages.screenFile(out, screen.feature)
    file.parentFile?.mkdirs()
    file.writeText(sb.toString())
    return file
}

private fun SiteKit.listOfScreens(sb: StringBuilder, current: Site.Screen, toRoot: String) {
    sb.append("<nav class=snav aria-label=\"${tx.screen}\"><input type=search id=q placeholder=\"${tx.find}\" aria-label=\"${tx.find}\">")
    for (root in Site.pages(screens).filter { it.parent == null }) {
        val foundByNames = root.name + " " + root.subtree.joinToString(" ") { it.label }
        sb.append(screenListLink(root, root.name, foundByNames, if (root === current) " class=on" else "", toRoot + screenPageOf(root.feature)))
        if (root === current.root && root.hasNestedScreens) nestedScreenLinks(sb, root, current, toRoot)
    }
    sb.append("</nav>")
}

private val Site.Screen.hasNestedScreens: Boolean get() = children.isNotEmpty() || slots.isNotEmpty()

private fun SiteKit.screenListLink(s: Site.Screen, name: String, foundByNames: String, classAttr: String, href: String): String {
    val rows = Site.rowsOf(s.subtree)
    val kind = Site.worstOn(s.subtree)
    val (passed, checks) = passedOn(s.subtree)
    val foundBy = (foundByNames + " " + rows.joinToString(" ") { it.title } + " " + eventNamesToSearch(rows)).lowercase()
    return "<a$classAttr href=\"${attr(href)}\" data-q=\"${attr(foundBy)}\" data-ev=\"${attr(eventIdsToSearchWhole(rows))}\"><i class=\"dot ${kind.cls}\"></i><span class=nm>${esc(name)}</span><span class=\"${counterCls(kind)}\">$passed/$checks</span></a>"
}

private fun SiteKit.nestedScreenLinks(sb: StringBuilder, parent: Site.Screen, current: Site.Screen, toRoot: String) {
    fun link(nested: Site.Screen, placeCls: String) {
        val classAttr = " class=\"k$placeCls${if (nested === current) " cur" else ""}\""
        sb.append(screenListLink(nested, nested.label, nested.label, classAttr, toRoot + screenHref(nested)))
        val isOnThePathToCurrent = nested.place != Site.Place.OPENS || nested.subtree.contains(current)
        if (nested.hasNestedScreens && isOnThePathToCurrent) nestedScreenLinks(sb, nested, current, toRoot)
    }
    sb.append("<div class=kids>")
    for (slot in parent.slots) {
        if (slot.part != null) {
            link(slot.part, "")
            continue
        }
        sb.append("<div class=tg><span class=tgl>${tx.tabs}</span>")
        for (tab in slot.tabs) link(tab, " tab")
        sb.append("</div>")
    }
    for (opened in parent.opens) link(opened, " open")
    sb.append("</div>")
}

private fun SiteKit.screenHeader(sb: StringBuilder, screen: Site.Screen, heading: String, entryFrame: String?) {
    val tookMs = Site.rowsOf(screen.onPage).sumOf { it.timeline.durationMs }
    val nestedCounts = listOfNotNull(
        screen.parts.size.takeIf { it > 0 }?.let { "${tx.parts} $it" }, screen.tabs.size.takeIf { it > 0 }?.let { "${tx.tabCount} $it" },
        screen.opens.size.takeIf { it > 0 }?.let { "${tx.opensHere} $it" },
    ).joinToString("") { " · $it" }
    sb.append("<header class=shead>")
    if (entryFrame != null) sb.append("<img src=\"${attr(entryFrame)}\" alt=\"${tx.entryShot}\">")
    sb.append("<div class=b><span class=eyebrow>${tx.screen}</span><h1>${esc(heading)}</h1>")
    val hasNoWayInOfItsOwn = screen.entry == null
    if (hasNoWayInOfItsOwn && screen.entries.isNotEmpty()) sb.append("<div class=ents>${screen.entries.joinToString("") { whereScenariosStart(it) }}</div>")
    sb.append("<span class=dim>${tally(screen.onPage)} · ${esc(humanDuration(tookMs))}$nestedCounts</span>")
    if (screen.modes.isNotEmpty()) modeHead(sb, screen)
    sb.append("</div></header>")
}

private fun SiteKit.screenBody(sb: StringBuilder, screen: Site.Screen, toRoot: String) {
    waysInBlock(sb, screen, toRoot)
    changeChecksBlock(sb, screen, toRoot)
    val tabRowAt = screen.slots.indexOfFirst { it.tabs.isNotEmpty() }
    for ((i, slot) in screen.slots.withIndex()) {
        if (i == tabRowAt) ownScenarios(sb, screen, toRoot)
        if (slot.part != null) partSection(sb, screen, slot.part, toRoot) else tabsSection(sb, screen, slot.tabs, toRoot)
    }
    if (tabRowAt < 0) ownScenarios(sb, screen, toRoot)
    if (screen.opens.isNotEmpty()) openedScreensBlock(sb, screen.opens, toRoot)
}

private fun SiteKit.ownScenarios(sb: StringBuilder, screen: Site.Screen, toRoot: String) {
    val byAccount = screen.scenarios.groupBy { stateOf(it.result) }
    val mainAccount = screen.entry?.let { stateOf(it.result) }?.takeIf { it in byAccount } ?: byAccount.maxByOrNull { it.value.size }?.key
    val headingOfMainAccount = when (screen.place) { Site.Place.TAB -> tx.inThisTab; Site.Place.PART -> null; else -> tx.onThisScreen }
    val placeIsOfOneMode = screen.onlyMode != null
    for ((account, rows) in byAccount.entries.sortedBy { it.key != mainAccount }) {
        val heading = if (account == mainAccount) headingOfMainAccount else "${tx.asOtherAccount} <code class=e>${esc(account.ifEmpty { tx.noAccount })}</code>"
        sb.append("<section class=blk>${heading?.let { "<h3>$it</h3>" } ?: ""}<div class=fl>")
        val bunches = Site.bunches(Site.lines(rows), screen.modes, screen.scenarios)
        val bunchesAreHeaded = !placeIsOfOneMode && bunches.any { it.differs || it.mode != null }
        for (bunch in bunches) {
            val headingNamesTheMode = bunchesAreHeaded && bunch.mode != null
            if (bunchesAreHeaded) {
                val what = when { bunch.mode != null -> modeChip(screen.modes, bunch.mode, tx.only(bunch.mode)); bunch.differs -> tx.differsByMode; else -> tx.common }
                sb.append("<div class=gb${modeAttr(screen.modes, bunch.mode)}><div class=gl>$what<span class=gn>${bunch.nameCount}</span></div>")
            }
            val lines = bunch.lines
            lines.forEachIndexed { i, line ->
                if (line[0].ranIn != null) lineOfFileRunInEachMode(sb, line, toRoot)
                else {
                    val continuesPrevious = isOneCheckWrittenPerMode(lines.getOrNull(i - 1), line)
                    val leadsNext = isOneCheckWrittenPerMode(line, lines.getOrNull(i + 1))
                    scenarioLine(sb, line[0], toRoot, showModeChip = !placeIsOfOneMode && !headingNamesTheMode,
                        pairCls = (if (continuesPrevious) " cont" else "") + (if (leadsNext) " lead" else ""))
                }
            }
            if (bunchesAreHeaded) sb.append("</div>")
        }
        sb.append("</div></section>")
    }
}

private fun isOneCheckWrittenPerMode(a: List<Site.Row>?, b: List<Site.Row>?) = a != null && b != null && a.size == 1 && b.size == 1 &&
    a[0].mode != null && b[0].mode != null && a[0].base == b[0].base && confirmsOneThing(a[0]) && confirmsOneThing(b[0])

private fun SiteKit.partSection(sb: StringBuilder, screen: Site.Screen, part: Site.Screen, toRoot: String) {
    val partsOnlyMode = part.onlyMode
    val onlyModeMark = partsOnlyMode?.takeIf { screen.onlyMode == null }?.let { modeChip(part.modes, it, tx.only(it)) } ?: ""
    sb.append("<section class=part id=\"${attr(placeId(part))}\"${modeAttr(part.modes, partsOnlyMode)}><div class=ph><h2>${esc(part.label)}</h2>$onlyModeMark<span class=dim>${tally(part.onPage)}</span></div>")
    screenBody(sb, part, toRoot)
    sb.append("</section>")
}

private fun SiteKit.tabsSection(sb: StringBuilder, screen: Site.Screen, tabs: List<Site.Screen>, toRoot: String) {
    val openTab = tabs.firstOrNull { Site.worstOn(it.onPage) == Site.Kind.FAILED } ?: tabs.first()
    sb.append("<section class=\"part tabpart\"><div class=ph><span class=pk>${tx.tabs}</span><h2>${tabs.joinToString(" / ") { esc(it.label) }}</h2><span class=dim>${tally(tabs.flatMap { it.onPage })}</span></div>")
    sb.append("<div class=tabrow role=tablist aria-label=\"${attr(tx.tabsOf(screen.label))}\">")
    for (tab in tabs) {
        val (passed, checks) = passedOn(tab.onPage)
        val onlyMode = tab.onlyMode
        sb.append("<button type=button role=tab class=\"${Site.worstOn(tab.onPage).cls}\" id=\"${attr("tab-" + placeId(tab))}\" aria-controls=\"${attr(placeId(tab))}\" aria-selected=${tab === openTab}${modeAttr(tab.modes, onlyMode)}><span class=tn>${esc(tab.label)}</span>${onlyMode?.let { modeChip(tab.modes, it, tx.only(it)) } ?: ""}<span class=tc>$passed/$checks</span></button>")
    }
    sb.append("</div>")
    for (tab in tabs) {
        val onlyMode = tab.onlyMode
        sb.append("<div role=tabpanel id=\"${attr(placeId(tab))}\" aria-labelledby=\"${attr("tab-" + placeId(tab))}\"${modeAttr(tab.modes, onlyMode)}${if (tab === openTab) "" else " hidden"}><div class=tphead><b>${esc(tab.label)}</b>${onlyMode?.let { modeChip(tab.modes, it, tx.tabOnlyInMode(it)) } ?: ""}<span class=dim>${tally(tab.onPage)}</span></div>")
        screenBody(sb, tab, toRoot)
        sb.append("</div>")
    }
    sb.append("</section>")
}

private fun SiteKit.openedScreensBlock(sb: StringBuilder, opened: List<Site.Screen>, toRoot: String) {
    sb.append("<section class=blk><h3>${tx.opensHere}</h3><div class=opens>")
    for (screen in opened) {
        val kind = Site.worstOn(screen.subtree)
        val (passed, checks) = passedOn(screen.subtree)
        val onlyMode = screen.onlyMode
        val howItOpens = screen.entry?.timeline?.description?.takeIf { it.isNotEmpty() }?.let { "<span class=oh>${esc(withoutMentionMarks(it))}</span>" } ?: ""
        val scenarioTitles = Site.rowsOf(screen.onPage).filterNot { it.isEntry }.joinToString(" · ") { esc(it.title) }
        val onlyModeMark = onlyMode?.let { "<span class=oh>${modeChip(screen.modes, it, tx.only(it))}</span>" } ?: ""
        sb.append("<a class=\"oc ${kind.cls}\" href=\"${attr(toRoot + screenPageOf(screen.feature))}\"${modeAttr(screen.modes, onlyMode)}>${icon(kind.status)}<b>${esc(screen.label)}</b><span class=\"${counterCls(kind)}\">$passed/$checks</span>$onlyModeMark$howItOpens<span class=on>$scenarioTitles</span></a>")
    }
    sb.append("</div></section>")
}

private fun SiteKit.waysInBlock(sb: StringBuilder, screen: Site.Screen, toRoot: String) {
    val ownWaysIn = StringBuilder().also { own -> screen.ways.forEach { wayInRows(own, screen, it, toRoot) } }
    val walksFromOtherScreens = links.filter { it.to == screen.key && it.from !== screen && !it.look }
    if (ownWaysIn.isEmpty() && walksFromOtherScreens.isEmpty()) return
    val failed = walksFromOtherScreens.count { it.status == "FAILED" }
    val failedNote = if (failed > 0) " <span class=hn><b class=bad>${tx.failed} $failed</b></span>" else ""
    sb.append("<section class=blk><h3>${tx.waysIn}$failedNote</h3><div class=ways>").append(ownWaysIn)
    for (link in walksFromOtherScreens) walkFromOtherScreenRow(sb, link, screen, toRoot)
    sb.append("</div></section>")
}

private fun SiteKit.wayInRows(sb: StringBuilder, screen: Site.Screen, row: Site.Row, toRoot: String) {
    val r = row.result
    val t = row.timeline
    val address = entryAddressCode(r)
    val modeAttribute = modeAttr(screen.modes, row.mode)
    val modeMark = modeChip(screen.modes, row.mode)
    if (t.steps.isEmpty()) {
        sb.append("<div class=\"in skipped\"$modeAttribute>${icon(Site.NEVER_RAN)}<span class=ip>$modeMark${tx.entry}</span><span class=it>$address <span class=st2>${esc(r.reason ?: tx.didNotRun)}</span></span></div>")
        return
    }
    val status = if (row.kind == Site.Kind.PASSED) "PASSED" else "FAILED"
    val scenariosUnder = screen.subtree.flatMap { it.scenarios }
    val waiting = scenariosUnder.count { Site.waitsFor(it, screen.key, row.mode) }
    val startingHere = scenariosUnder.count { it.startsFrom(screen.key) && (row.mode == null || it.result.setup?.mode == row.mode) } + waiting
    val startHereNote = if (startingHere > 0) "<span class=st2>${tx.startHere(startingHere)}</span>" else ""
    val stepsVideo = " <a class=more href=\"${attr(toRoot + pageOf(r))}\">${tx.stepsVideo}</a>"
    val whyFailed = if (status != "FAILED") "" else
        "<br><span class=reason>${esc(t.failedStepOf?.let { failedStepLine(t, it) } ?: row.recordFailure ?: t.reason ?: "failed")}" +
            (if (waiting > 0) tx.couldNotRun(waiting) else "") + "</span>"
    val stepsThatMove = t.steps.filterNot { verifies(it.text) }
    if (stepsThatMove.isEmpty()) {
        sb.append("<div class=\"in ${cls(status)}\"$modeAttribute>${icon(status)}<span class=ip>$modeMark${tx.deeplink}</span><span class=it>$address<span class=st2>${tx.opensDirectly}</span>$startHereNote$stepsVideo$whyFailed</span></div>")
    } else {
        sb.append("<div class=\"in skipped\"$modeAttribute><i class=\"ic none\">–</i><span class=ip>$modeMark${tx.deeplink}</span><span class=it>${tx.none}</span></div>")
        sb.append("<div class=\"in ${cls(status)}\"$modeAttribute>${icon(status)}<span class=ip>$modeMark${tx.entry}</span><span class=it>${tx.openThen(address, stepsThatMove.joinToString(" / ") { stepText(it.text) })}$startHereNote$stepsVideo$whyFailed</span></div>")
    }
    r.restore?.let { restoreRow(sb, it, modeAttribute, modeMark, " <a class=more href=\"${attr(toRoot + restorePageOf(r))}\">${tx.stepsVideo}</a>") }
}

private fun SiteKit.restoreRow(sb: StringBuilder, restore: ResultJson.Restore, modeAttribute: String, modeMark: String, stepsVideo: String) {
    val status = restore.checkStatus
    val detail = when (status) {
        "PASSED" -> stepsVideo
        "FAILED" -> "$stepsVideo<br><span class=reason>${esc(tx.didNotComeBack(restore.missing))}</span>"
        else -> " <span class=st2>${restoreNotTried(restore.reason)}</span>"
    }
    sb.append("<div class=\"in ${cls(status)}\"$modeAttribute>${icon(status)}<span class=ip>$modeMark${tx.restore}</span><span class=it>$comesBackSentence$detail</span></div>")
}

private fun SiteKit.whereScenariosStart(e: Site.Entry) = "<span class=entry><code class=e>${address(e.entry)}</code>" +
    e.states.entries.joinToString("") { (account, scenarios) -> "<span>${esc(account)} $scenarios</span>" } + "</span>"

private fun SiteKit.walkFromOtherScreenRow(sb: StringBuilder, link: Site.Link, here: Site.Screen, toRoot: String) {
    val writtenAt = listOfNotNull(pathName(link.from.feature), link.row.title, link.check?.name).joinToString(" › ") { esc(it) }
    val modeMark = if (here.isInsidePlaceOfOneMode) "" else modeChip(here.modes, link.mode)
    sb.append("<div class=\"in ${cls(link.status)}\"${modeAttr(here.modes, link.mode)}>${icon(link.status)}<a class=ip href=\"${attr(toRoot + scenarioHref(link.row.result))}\">$writtenAt</a><span class=it>$modeMark${mentions(link.text, toRoot, here.key)}")
    whyLinkFailed(link)?.let { sb.append("<br><span class=reason>${esc(it)}</span>") }
    sb.append("</span></div>")
}

private fun SiteKit.changeChecksBlock(sb: StringBuilder, screen: Site.Screen, toRoot: String) {
    val seen = screen.seen
    if (seen.isEmpty()) return
    val linesNameTheirMode = !screen.isInsidePlaceOfOneMode
    fun modeSeenIn(link: Site.Link) = link.mode?.takeIf { linesNameTheirMode && it in screen.modes }
    val modeEveryLineWasSeenIn = seen.map { modeSeenIn(it) }.distinct().singleOrNull()
    sb.append("<section class=\"blk chg\"${modeAttr(screen.modes, modeEveryLineWasSeenIn)}><h3><span class=cgt>${tx.changes}</span><span class=hn>${seen.size}${failedCount(seen.count { it.status == "FAILED" })}</span></h3><div class=ways>")
    for (link in seen) {
        val mode = modeSeenIn(link)
        val changedOn = nameOnPageOf(screen, link.from.feature)
        val change = link.check?.let { changeSeenBy(link.row, it) } ?: link.row.title
        val asAccount = link.check?.appState?.let { " <span class=to>${tx.asAccount(esc(it))}</span>" } ?: ""
        sb.append("<div class=\"in ${cls(link.status)}\"${modeAttr(screen.modes, mode)}>${icon(link.status)}<a class=ip href=\"${attr(toRoot + checkHref(link))}\" title=\"${tx.checkStepsVideo}\">${esc(changedOn)} › <b>${esc(change)}</b></a>")
        sb.append("<span class=it>${modeChip(screen.modes, mode)}${mentions(link.text, toRoot, screen.key)}${givenChips(link.check)}$asAccount")
        whyLinkFailed(link)?.let { sb.append("<br><span class=reason>${esc(it)}</span>") }
        sb.append("</span></div>")
    }
    sb.append("</div></section>")
}

private fun SiteKit.nameOnPageOf(screen: Site.Screen, feature: String) = pathName(feature.removePrefix("${screen.page.feature}/"))

private fun SiteKit.tally(screens: List<Site.Screen>): String {
    val runs = Site.rowsOf(screens)
    val scenarios = Site.specs(runs)
    val (passed, checks) = passedOn(screens)
    val failed = scenarios.count { it.here == Site.Kind.FAILED } + screens.sumOf { s -> s.seen.count { it.status == "FAILED" } } +
        runs.count { it.restoreCheck?.status == "FAILED" }
    return "${tx.scenarios} ${scenarios.count { !it.isEntry }} · ${tx.checks} $checks · ${howChecksWent(failed, passed, checks)}"
}

internal fun SiteKit.mentions(text: String, toRoot: String, here: String? = null): String =
    Mentions.parts(text, mentionableScreens).joinToString("") { (part, screenKey) ->
        if (screenKey == null) return@joinToString esc(part)
        val name = esc(leaf(part))
        val screen = screenByKey[screenKey]
        when {
            screenKey == here -> "<b class=\"mn here\">$name</b>"
            screen != null -> "<a class=mn href=\"${attr(toRoot + screenHref(screen))}\">$name</a>"
            else -> "<span class=mn>$name</span>"
        }
    }
