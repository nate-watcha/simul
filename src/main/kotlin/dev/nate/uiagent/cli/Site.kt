package dev.nate.uiagent.cli

import java.io.File

object Site {

    const val RECORD_DIR = "record"

    const val WAY_IN_FAILED = "not run — the way in to"

    const val NEVER_RAN = "NONE"

    private val RECORD_FAILED_STATUSES = setOf("FAILED", "CRASH")

    private val LOGCAT_EPOCH_STAMP = Regex("^\\s*(\\d+)\\.(\\d{1,3})\\s")

    enum class Kind(val cls: String, val status: String) {
        FAILED("failed", "FAILED"),
        NOT_RUN("setup", NEVER_RAN),
        PASSED("passed", "PASSED"),
    }

    class Run(
        val dir: File, val summary: RunSummary?, val results: List<ResultJson.Result>, val record: RunSummary? = null,
        val recordings: Map<String, ResultJson.Result> = emptyMap(),
    ) {
        val date: String get() = dir.name
        val app: String? get() = summary?.app ?: record?.app
    }

    class Check(
        val title: String?, val description: String, val status: String, val steps: List<ResultJson.Step>,
        val deeplink: String? = null,
        val entry: String? = null,
        val appState: String? = null,
        val mentions: List<String> = emptyList(),
        val given: Map<String, String> = emptyMap(),
        val name: String? = title,
        val handed: Boolean = false,
    ) {
        val opened: Boolean get() = deeplink != null || entry != null
    }

    class Link(val from: Screen, val row: Row, val check: Check?, val to: String, val text: String, val status: String, val look: Boolean, val mode: String? = null)

    fun links(screens: List<Screen>): List<Link> {
        val byKey = screens.associateBy { it.key }
        fun modeOpenedIn(check: Check): String? {
            val entryKey = check.entry?.let(Mentions::norm) ?: return null
            val place = byKey[entryKey] ?: return Modes.modeOf(entryKey)
            return place.onlyMode ?: place.modes.firstOrNull()
        }
        return screens.flatMap { screen ->
            specs(screen.scenarios).flatMap { row ->
                val t = row.timeline
                val fromProse = t.mentions.map { Link(screen, row, null, it, t.description, row.kind.status, look = false, mode = row.mode) }
                val fromSections = row.checks.filter { it.title != null }.flatMap { c ->
                    c.mentions.map { Link(screen, row, c, it, c.description, c.status, c.opened, if (c.opened) modeOpenedIn(c) else row.mode) }
                }
                fromProse + fromSections
            }
        }
    }

    class Fired(val key: String, val name: String, val count: Int)

    fun fired(sent: List<ResultJson.Event>): List<Fired> =
        sent.filter { it.sentByApp }.groupBy { it.id ?: it.name }
            .map { (key, of) -> Fired(key, of.map { it.name }.distinct().joinToString(" / "), of.size) }

    class Entry(val entry: String, val states: Map<String, Int>)

    enum class Place { ROOT, PART, TAB, OPENS }

    class Screen(val feature: String, val rows: List<Row>) {
        val key: String get() = Mentions.norm(feature)
        val name: String get() = feature.ifEmpty { "(root)" }
        val label: String get() = feature.substringAfterLast('/').ifEmpty { "(root)" }
        var parent: Screen? = null
            internal set
        var place: Place = Place.ROOT
            internal set
        var children: List<Screen> = emptyList()
            internal set
        var slots: List<Slot> = emptyList()
            internal set
        var modes: List<String> = emptyList()
            internal set
        var seen: List<Link> = emptyList()
            internal set
        val parts: List<Screen> get() = children.filter { it.place == Place.PART }
        val tabs: List<Screen> get() = children.filter { it.place == Place.TAB }
        val opens: List<Screen> get() = children.filter { it.place == Place.OPENS }
        private val isDrawnOnParent: Boolean get() = place == Place.PART || place == Place.TAB
        val page: Screen get() = parent?.takeIf { isDrawnOnParent }?.page ?: this
        val onPage: List<Screen> get() = listOf(this) + children.filter { it.isDrawnOnParent }.flatMap { it.onPage }
        val subtree: List<Screen> get() = listOf(this) + children.flatMap { it.subtree }
        val root: Screen get() = parent?.root ?: this
        val entry: Row? get() = ways.firstOrNull()
        val ways: List<Row> get() = rows.filter { it.isEntry }.sortedBy { r -> modes.indexOf(r.mode).let { if (it < 0) Int.MAX_VALUE else it } }
        val onlyMode: String? get() {
            if (modes.isEmpty()) return null
            val rowsWithResult = rowsOf(subtree).filter { it.result.setup != null }
            val mode = rowsWithResult.map { it.mode }.distinct().singleOrNull() ?: return null
            val isOfThatModeByPlace = ways.isNotEmpty() || rowsWithResult.any { Modes.of(it.result.name) == null }
            return mode.takeIf { isOfThatModeByPlace }
        }
        val isInsidePlaceOfOneMode: Boolean get() = generateSequence(this) { it.parent }.any { it.onlyMode != null }
        val hasOwnWayIn: Boolean get() = entry != null || rows.any { it.startsFrom(key) }
        val scenarios: List<Row> get() = rows.filterNot { it.isEntry }
        val kind: Kind get() = worstOn(listOf(this))
        val entries: List<Entry> get() = rows.mapNotNull { r -> r.result.setup?.let { s -> s.entry?.let { it to (s.appState ?: r.result.state ?: "") } } }
            .groupBy({ it.first }, { it.second })
            .map { (entry, states) -> Entry(entry, states.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()) }
            .sortedByDescending { it.states.values.sum() }
    }

    class Slot(val part: Screen? = null, val tabs: List<Screen> = emptyList())

    fun worstOf(rows: List<Row>): Kind = rows.minOfOrNull { it.kind } ?: Kind.PASSED

    fun worstOn(screens: List<Screen>): Kind {
        val rows = rowsOf(screens)
        val checkSeenHereFailed = screens.any { s -> s.seen.any { it.status == "FAILED" } }
        val screenDidNotComeBack = rows.any { it.restoreCheck?.status == "FAILED" }
        return if (checkSeenHereFailed || screenDidNotComeBack) Kind.FAILED else rows.minOfOrNull { it.here } ?: Kind.PASSED
    }

    fun checksOn(screens: List<Screen>): List<Check> {
        val rows = rowsOf(screens)
        return specs(rows).flatMap { it.own } + screens.flatMap { s -> s.seen.mapNotNull { it.check } } + rows.mapNotNull { it.restoreCheck }
    }

    fun specs(rows: List<Row>): List<Row> = lines(rows).map { runsOfOneFile -> runsOfOneFile.minBy { it.kind } }

    fun lines(rows: List<Row>): List<List<Row>> =
        rows.groupBy { if (it.ranIn != null) it.result.feature + "/" + it.result.name else it.id }.values.toList()

    fun byMode(lines: List<List<Row>>, modes: List<String>, among: List<Row> = lines.flatten()): List<List<Row>> =
        bunches(lines, modes, among).flatMap { it.lines }

    class Bunch(val mode: String?, val differs: Boolean, val lines: List<List<Row>>) {
        val nameCount: Int get() = if (differs) lines.map { it[0].base }.distinct().size else lines.size
    }

    fun bunches(lines: List<List<Row>>, modes: List<String>, among: List<Row> = lines.flatten()): List<Bunch> {
        if (modes.isEmpty()) return listOf(Bunch(null, false, lines))
        fun modeOrder(line: List<Row>) = modes.indexOf(line[0].mode).let { if (it < 0) modes.size else it }
        val modeCountByName = among.filter { it.mode != null }.groupBy({ it.base }, { it.mode }).mapValues { it.value.distinct().size }
        val (common, ofOneMode) = lines.partition { it[0].mode == null }
        val (writtenPerMode, inOneModeOnly) = ofOneMode.partition { (modeCountByName[it[0].base] ?: 1) > 1 }
        val namesInOrder = writtenPerMode.map { it[0].base }.distinct()
        val sharedBunches = listOf(
            Bunch(null, false, common),
            Bunch(null, true, writtenPerMode.sortedWith(compareBy({ namesInOrder.indexOf(it[0].base) }, ::modeOrder))),
        ).filter { it.lines.isNotEmpty() }
        return sharedBunches + inOneModeOnly.sortedBy(::modeOrder).groupBy { it[0].mode }.map { (mode, its) -> Bunch(mode, false, its) }
    }

    fun rowsOf(screens: List<Screen>): List<Row> = screens.flatMap { it.rows }

    fun screens(rows: List<Row>): List<Screen> {
        val byKey = LinkedHashMap<String, Screen>()
        rows.groupBy { it.result.feature }.forEach { (feature, its) -> byKey[Mentions.norm(feature)] = Screen(feature, its) }
        addScreensThatOnlyHoldOthers(byKey)
        val layouts = rows.flatMap { it.result.screens.entries }.associate { (screen, layout) -> Mentions.norm(screen) to layout }
        inheritModes(byKey, layouts)
        nest(byKey, layouts)
        moveLooksToThePlaceTheyLookedAt(byKey)
        return byKey.values.sortedWith(compareBy({ it.kind.ordinal }, { it.feature }))
    }

    private fun addScreensThatOnlyHoldOthers(byKey: MutableMap<String, Screen>) {
        for (feature in byKey.values.map { it.feature }) {
            var above = feature
            while ('/' in above) {
                above = above.substringBeforeLast('/')
                byKey.getOrPut(Mentions.norm(above)) { Screen(above, emptyList()) }
            }
        }
    }

    private fun inheritModes(byKey: Map<String, Screen>, layouts: Map<String, ScreenLayout>) {
        val upperScreensFirst = byKey.values.sortedBy { it.feature.count { c -> c == '/' } }
        for (screen in upperScreensFirst) {
            screen.modes = layouts[screen.key]?.modes?.takeIf { it.isNotEmpty() }
                ?: byKey[Mentions.norm(screen.feature.substringBeforeLast('/', ""))]?.modes.orEmpty()
        }
    }

    private fun nest(byKey: Map<String, Screen>, layouts: Map<String, ScreenLayout>) {
        val childrenOf = byKey.values.filter { '/' in it.feature }.groupBy { byKey.getValue(Mentions.norm(it.feature.substringBeforeLast('/'))) }
        for (screen in byKey.values) {
            val children = childrenOf[screen].orEmpty()
            val layoutOfParts = layouts[screen.key]?.takeIf { it.slots.isNotEmpty() }
            if (children.isEmpty() && layoutOfParts == null) continue
            for (child in children) {
                child.parent = screen
                val name = Mentions.norm(child.label)
                child.place = when {
                    layoutOfParts != null -> if (name in layoutOfParts.tabs) Place.TAB else if (name in layoutOfParts.parts) Place.PART else Place.OPENS
                    child.hasOwnWayIn -> Place.OPENS
                    else -> Place.PART
                }
            }
            screen.slots = layoutOfParts?.let { slotsThatRan(it, children) }
                ?: children.filter { it.place == Place.PART }.sortedBy { it.feature }.map { Slot(part = it) }
            screen.children = screen.slots.flatMap { listOfNotNull(it.part) + it.tabs } + children.filter { it.place == Place.OPENS }.sortedBy { it.feature }
        }
    }

    private fun slotsThatRan(layout: ScreenLayout, children: List<Screen>): List<Slot> {
        val childByName = children.associateBy { Mentions.norm(it.label) }
        return layout.slots.mapNotNull { slot ->
            if (slot.part != null) childByName[slot.part]?.let { Slot(part = it) }
            else slot.tabs.mapNotNull(childByName::get).takeIf { it.isNotEmpty() }?.let { Slot(tabs = it) }
        }
    }

    private fun moveLooksToThePlaceTheyLookedAt(byKey: Map<String, Screen>) {
        for (screen in byKey.values) for (row in screen.scenarios) {
            row.away = row.checks.filter { c -> c.title != null && c.opened && c.mentions.any { m -> byKey[m].let { it != null && it !== screen } } }.toSet()
        }
        val alreadyPlaced = HashSet<Check>()
        for (link in links(byKey.values.toList())) {
            val check = link.check ?: continue
            val place = byKey[link.to] ?: continue
            if (check in link.row.away && place !== link.from && alreadyPlaced.add(check)) place.seen += link
        }
    }

    fun pages(screens: List<Screen>): List<Screen> {
        fun withScreensOpenedFrom(s: Screen): List<Screen> = listOf(s) + s.onPage.flatMap { it.opens }.flatMap(::withScreensOpenedFrom)
        return screens.filter { it.parent == null }
            .sortedWith(compareBy({ worstOn(it.subtree).ordinal }, { it.feature }))
            .flatMap(::withScreensOpenedFrom)
    }

    fun waitsFor(row: Row, screen: String, mode: String? = null): Boolean =
        row.waitsForEntry && row.result.reason?.let(Mentions::norm)?.contains("'${Mentions.norm(Modes.key(screen, mode))}'") == true

    class Row(
        val result: ResultJson.Result, val kind: Kind, val record: ScenarioOutcome? = null, val recording: ResultJson.Result? = null,
        private val entryTitle: String = ReportText.En.entry,
    ) {
        val id get() = result.id
        val isEntry get() = SimulProject.isEntryStem(result.name)
        val mode: String? get() = result.screenMode.takeUnless { result.perMode }
        val ranIn: String? get() = result.screenMode.takeIf { result.perMode }
        val data: Map<String, String> get() = result.modeData
        val runLabel: String? get() = ranIn?.let { data.values.singleOrNull() ?: it }
        val base: String get() = Modes.base(result.name)
        val title: String get() = if (isEntry && !hasTitleOfItsOwn) entryTitle else result.title
        private val hasTitleOfItsOwn: Boolean
            get() = result.title != result.name && result.title != SimulProject.ENTRY_STEM && !SimulProject.isEntryName(result.title, result.feature, mode)
        val waitsForEntry get() = kind == Kind.NOT_RUN && result.reason?.startsWith(WAY_IN_FAILED) == true
        val timeline: ResultJson.Result get() = recordTimeline ?: result
        val checks: List<Check> by lazy {
            val t = timeline
            if (t.tests.isEmpty()) listOf(Check(null, t.description, kind.status, t.steps, mentions = t.mentions))
            else t.tests.map { sec ->
                val status = if (kind == Kind.NOT_RUN) NEVER_RAN else sec.status
                Check(sec.title, sec.description, status, t.stepsOf(sec), sec.deeplink, sec.entry, sec.appState, sec.mentions, sec.given, sec.name, handed = sec.file != null)
            }
        }
        val restoreCheck: Check? by lazy { result.restore?.let { Check(null, "", it.checkStatus, emptyList()) } }
        var away: Set<Check> = emptySet()
            internal set
        val own: List<Check> get() = if (away.isEmpty()) checks else checks.filterNot { it in away }
        val failedAway: Check? get() = if (kind == Kind.FAILED && own.none { it.status == "FAILED" }) away.firstOrNull { it.status == "FAILED" } else null
        val here: Kind get() = if (failedAway == null) kind else if (own.all { it.status == "PASSED" }) Kind.PASSED else Kind.NOT_RUN
        val events: List<Fired> by lazy { fired(timeline.setupEvents + timeline.steps.flatMap { it.events }) }
        fun eventsOf(c: Check): List<Fired> {
            val launchEvents = if (c === checks.firstOrNull()) timeline.setupEvents else emptyList()
            return fired(launchEvents + c.steps.flatMap { it.events })
        }
        val replayed get() = result.steps.isNotEmpty()
        val recordFailed get() = recordFailed(record, recording)
        val recordTimeline: ResultJson.Result? get() = recording?.takeIf { recordFailed && it.steps.isNotEmpty() }
        val recordFailure: String? get() {
            if (!recordFailed) return null
            recordTimeline?.failedStepOf?.let { return stoppedOn(it.n, it.text, it.reason) }
            if (record == null) return recording?.reason ?: "failed"
            return record.failedStep?.let { stoppedOn(it.index, it.text, it.reason) } ?: "${record.status.lowercase()} — ${record.reason ?: ""}".trim()
        }
        fun startsFrom(screenKey: String): Boolean = result.setup?.via?.let(Mentions::norm) == screenKey

        private fun stoppedOn(step: Int, text: String, reason: String?) = "step $step `$text` — ${reason ?: "failed"}"
    }

    private fun recordFailed(record: ScenarioOutcome?, recording: ResultJson.Result?): Boolean =
        (record?.status ?: recording?.status) in RECORD_FAILED_STATUSES

    fun idOf(o: ScenarioOutcome): String {
        val feature = areaOf(o.path)
        val (name, state) = fileAndRunOf(o)
        return (if (feature.isEmpty()) "" else "$feature/") + name + (state?.let { ".$it" } ?: "")
    }

    private fun fileAndRunOf(o: ScenarioOutcome): Pair<String, String?> {
        val file = o.path.substringAfterLast('/')
        val runInPath = file.indexOf(".md@")
        return if (runInPath >= 0) file.substring(0, runInPath) to file.substring(runInPath + ".md@".length)
        else file.removeSuffix(".md") to o.name.substringAfter('@', "").ifEmpty { null }
    }

    private fun placeholder(dir: File, summary: RunSummary, o: ScenarioOutcome): ResultJson.Result {
        val (name, state) = fileAndRunOf(o)
        return ResultJson.Result(
            dir = File(dir, idOf(o)), scenario = o.name, title = o.name,
            feature = areaOf(o.path), name = name, state = state,
            file = o.path, owner = null, description = o.description, traceRecordedAt = null,
            status = o.status, failedStep = null, reason = o.reason, mode = o.mode ?: summary.mode,
            startedAt = summary.startedAt, startedAtMs = 0, durationMs = o.durationMs, layoutHash = "",
            appVersion = summary.appVersionName, device = summary.device, video = null, llm = null, steps = emptyList(),
        )
    }

    private fun resultsUnder(dir: File, skip: File? = null): List<ResultJson.Result> =
        dir.walkTopDown().onEnter { it != skip && !File(it.parentFile, ResultJson.FILE).isFile }
            .filter { it.isFile && it.name == ResultJson.FILE }
            .mapNotNull(ResultJson::read)
            .toList()

    private fun readSummary(file: File): RunSummary? = file.takeIf { it.isFile }?.let { runCatching { RunSummaryJson.read(it) }.getOrNull() }

    fun load(dir: File): Run {
        val summary = readSummary(File(dir, "run.json"))
        val record = readSummary(File(dir, "record.json"))
        val recordDir = File(dir, RECORD_DIR)
        val onDisk = resultsUnder(dir, skip = recordDir)
        val idsOnDisk = onDisk.map { it.id }.toSet()
        val withoutDirectory = if (summary == null) emptyList() else summary.scenarios.filter { idOf(it) !in idsOnDisk }.map { placeholder(dir, summary, it) }
        val perModeRuns = onDisk.filter { it.perMode }.associateBy { it.feature to it.name }
        val placeholders = withoutDirectory.map { p -> perModeRuns[p.feature to p.name]?.let { ran -> p.asRunOfTheSameFileAs(ran) } ?: p }
        val results = (onDisk + placeholders).sortedWith(compareBy({ it.feature }, { it.name }, { it.state ?: "" }))
        val recordings = if (recordDir.isDirectory) resultsUnder(recordDir).associateBy { it.id } else emptyMap()
        return Run(dir, summary, results, record, recordings)
    }

    private fun ResultJson.Result.asRunOfTheSameFileAs(ran: ResultJson.Result) =
        copy(title = ran.title, description = ran.description, screenMode = state, perMode = true, screens = ran.screens)

    fun classify(run: Run, entryTitle: String = ReportText.En.entry): List<Row> = run.results.map { r ->
        val record = run.record?.scenarios?.firstOrNull { idOf(it) == r.id }
        val recording = run.recordings[r.id]
        val kind = when {
            r.status == "FAILED" || r.status == "CRASH" || recordFailed(record, recording) -> Kind.FAILED
            r.status == "PASSED" -> Kind.PASSED
            else -> Kind.NOT_RUN
        }
        Row(r, kind, record, recording, entryTitle)
    }

    fun logcatWindow(logcat: File, fromMs: Long, toMs: Long, cap: Int = 60): List<String> {
        if (!logcat.isFile) return emptyList()
        val lines = ArrayList<String>()
        logcat.useLines { seq ->
            for (line in seq) {
                val stamp = LOGCAT_EPOCH_STAMP.find(line) ?: continue
                val atMs = stamp.groupValues[1].toLong() * 1000 + stamp.groupValues[2].padEnd(3, '0').toLong()
                if (atMs < fromMs) continue
                if (atMs > toMs) break
                lines += line.trim()
            }
        }
        return if (lines.size <= cap) lines else lines.takeLast(cap)
    }
}

internal val ResultJson.Event.sentByApp: Boolean get() = origin == "app"

internal val ResultJson.Restore.checkStatus: String get() = if (status == "PASSED" || status == "FAILED") status else Site.NEVER_RAN

internal fun ResultJson.Result.stepsOf(section: ResultJson.Section): List<ResultJson.Step> = steps.filter { it.n in section.from..section.to }
