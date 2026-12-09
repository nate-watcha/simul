package dev.nate.uiagent.cli

import java.io.File

/**
 * The HTML report of one run as pages (docs/ci.md): what the builder reads from a runs
 * directory and how it groups each scenario — by screen (its group directory), each scenario counted by
 * what it confirms ([Check]). Rendering starts in SitePages.kt.
 *
 * ```
 * .simul/reports/<stamp>/                  one `simul report`
 *   record.json                            the LLM re-recording that preceded the replay (RunSummary), when there was one
 *   record/<feature>/<name>.<state>/       that recording of one scenario (ResultJson, every step and action frame)
 *   run.json                               the replay batch (RunSummary)
 *   <feature>/<name>.<state>/result.json   one replayed scenario (ResultJson)
 * ```
 *
 * A failed recording is told by its own run: the steps the agent got through, the one it stopped on and what it did
 * there — not by the replay, which (when a trace was committed earlier) replays yesterday's trace and says nothing
 * about tonight's failure. record.json alone (one line per scenario, the failed step's frame) is the fallback when
 * the recording left no directory (a crash, an older layout).
 *
 * Every scenario of the batch is a row, not only those with a result.json: a scenario the replay skipped
 * (no trace, because tonight's recording failed and nothing was ever committed) has no directory, and it is
 * exactly the one the report must show (run 39395891887: 7 failed recordings, index empty).
 *
 * Nothing is judged here — a scenario failed when its recording failed (the agent could not perform it
 * on tonight's app) or its replay did (result.json says so).
 */
object Site {

    /** Where the recording's per-scenario directories sit under the report dir. */
    const val RECORD_DIR = "record"

    /** The file name of a screen's way in (`_entry.md`), as a result names it — one mode's is `_entry@<mode>`. */
    const val ENTRY_NAME = SimulProject.ENTRY_STEM

    /** How the reason of a scenario begins that was not run because its screen's way in had failed (see BatchSession.run). */
    const val WAY_IN_FAILED = "not run — the way in to"

    /** Where a scenario stands, in the order the report shows them. */
    enum class Kind(val cls: String) {
        FAILED("failed"),
        SETUP("setup"),
        PASSED("passed"),
    }

    /** One run directory, loaded. */
    class Run(
        val dir: File, val summary: RunSummary?, val results: List<ResultJson.Result>, val record: RunSummary? = null,
        /** The recording of each scenario (by id) that left a directory under `record/`. */
        val recordings: Map<String, ResultJson.Result> = emptyMap(),
    ) {
        /** `2026-10-19` — the directory name. */
        val date: String get() = dir.name
        val app: String? get() = summary?.app ?: record?.app
    }

    /**
     * One thing a scenario confirms — what the report counts and reads as a line of spec: a `## title` section with
     * its sentence, or the scenario itself (its prose) when it has no sections. [status] is PASSED, FAILED, SKIPPED
     * (an earlier one failed) or NONE (the scenario never ran).
     */
    class Check(
        val title: String?, val description: String, val status: String, val steps: List<ResultJson.Step>,
        /** The address the check's section was opened at instead of the scenario's entry. */
        val deeplink: String? = null,
        /** The screen whose way in the check's section started from instead of the scenario's entry. */
        val entry: String? = null,
        /** The account state the check's section ran as instead of the scenario's. */
        val appState: String? = null,
        /** The screens [description] mentions (`@화면`). */
        val mentions: List<String> = emptyList(),
        /** What the check was handed to look for, when it is another screen's check a section handed over to — by name. */
        val given: Map<String, String> = emptyMap(),
        /** What the check is called where it is read ([ResultJson.Section.name]): its title, a check of another screen's file by its path. */
        val name: String? = title,
        /** The check is a file of another screen's, which a section of the scenario handed over to ([ResultJson.Section.file]). */
        val handed: Boolean = false,
    ) {
        /** The check started somewhere of its own: it went to look at a place rather than walk there. */
        val opened: Boolean get() = deeplink != null || entry != null
    }

    /**
     * A check that says something about another screen: its sentence — or its scenario's prose, for all the
     * scenario's checks ([check] null) — mentions [to] (`@화면`). It is written and run in a scenario of the screen
     * [from]. [look] tells the two kinds apart by how the check got there: on foot, it is a way to [to] — read and
     * counted on [from], shown on [to]'s page too; opened at a place of its own, it looked at what a change made on
     * [from] left on [to] — it is [to]'s check, read and counted there and not on [from] ([Screen.seen], [Row.away]).
     * [mode] is the mode of [to] it was seen in, where [to] is a screen with modes: the one the look was opened in
     * (the `@mode` of its `setup.entry`, else the first the place has — what the runner opens), or for a walk the
     * mode the scenario is of. Null when it is of no one mode, or was opened at an address.
     */
    class Link(val from: Screen, val row: Row, val check: Check?, val to: String, val text: String, val status: String, val look: Boolean, val mode: String? = null)

    /** Every mention among [screens]' scenarios, in the screens' order. A screen's way in mentions nothing: it is that screen's. */
    fun links(screens: List<Screen>): List<Link> {
        val by = screens.associateBy { Mentions.norm(it.feature) }
        // the mode a look was opened in: its entry says it (`프로필/홈@타인`), else it is the first mode that place has
        fun openedIn(c: Check): String? {
            val key = c.entry?.let(Mentions::norm) ?: return null
            val place = by[key] ?: return Modes.modeOf(key)
            return place.only ?: place.modes.firstOrNull()
        }
        return screens.flatMap { screen ->
            // the runs of one file in each mode say one thing about the other screen, once
            specs(screen.scenarios).flatMap { row ->
                val t = row.timeline
                val whole = when (row.kind) { Kind.FAILED -> "FAILED"; Kind.PASSED -> "PASSED"; Kind.SETUP -> "NONE" }
                t.mentions.map { Link(screen, row, null, it, t.description, whole, look = false, mode = row.mode) } +
                    row.checks.filter { it.title != null }.flatMap { c ->
                        c.mentions.map { Link(screen, row, c, it, c.description, c.status, c.opened, if (c.opened) openedIn(c) else row.mode) }
                    }
            }
        }
    }

    /**
     * One Firebase event a scenario sent, [count] times: [key] is what the report shows and finds it by — the app's
     * id for it (ResultJson.Event.id), or its [name] where the app sends none.
     */
    class Fired(val key: String, val name: String, val count: Int)

    /**
     * Of what was [sent], the app's events, one per event ([Fired]) in the order each was first sent. Firebase's own
     * (`auto`: screen_view, user_engagement) are not the app's.
     */
    fun fired(sent: List<ResultJson.Event>): List<Fired> =
        sent.filter { it.origin == "app" }.groupBy { it.id ?: it.name }
            .map { (key, of) -> Fired(key, of.map { it.name }.distinct().joinToString(" / "), of.size) }

    /** One way into a screen — a deeplink or `앱 실행` — with the account states its scenarios start from and how many each. */
    class Entry(val entry: String, val states: Map<String, Int>)

    /**
     * What a nested screen is to the one its directory is in. The upper screen's `_screen.md` says what it is made of,
     * top to bottom ([ScreenLayout]): a name there is a [PART] of it, a name in the bracketed row a [TAB], and a
     * directory it does not name a screen that [OPENS] from it. Where the upper screen has no such file the files are
     * read instead: a screen with a way in of its own (`_entry.md`) opens from it, one without is a part of it, by
     * name. A screen with nothing above it is a [ROOT].
     */
    enum class Place { ROOT, PART, TAB, OPENS }

    /**
     * The scenarios of one group directory: a screen of the app (or an issue), which is what the report is organised
     * by — the first page lists screens, and each has a page that reads as its spec. Screens nest as their directories
     * do ([children], [place]): a part and a tab are drawn on the page of the screen they belong to, a screen that
     * opens from another has a page of its own under it.
     */
    class Screen(val feature: String, val rows: List<Row>) {
        val name: String get() = feature.ifEmpty { "(root)" }
        /** Its own name, without the screens above it: `활동` of `나의 왓챠/활동`. */
        val label: String get() = feature.substringAfterLast('/').ifEmpty { "(root)" }
        var parent: Screen? = null
            internal set
        var place: Place = Place.ROOT
            internal set
        /** The screens nested in this one: those drawn on it in the order they are drawn, then the ones that open from it by name. */
        var children: List<Screen> = emptyList()
            internal set
        /** What is drawn on this screen, top to bottom: a part, or the row of tabs ([Slot]). */
        var slots: List<Slot> = emptyList()
            internal set
        val parts: List<Screen> get() = children.filter { it.place == Place.PART }
        val tabs: List<Screen> get() = children.filter { it.place == Place.TAB }
        val opens: List<Screen> get() = children.filter { it.place == Place.OPENS }
        /** The screen whose page this one is read on: itself, or the one it is a part or a tab of. */
        val page: Screen get() = if (place == Place.ROOT || place == Place.OPENS) this else parent!!.page
        /** The screens drawn on this one's page: itself, its parts and tabs, and theirs. */
        val onPage: List<Screen> get() = listOf(this) + children.filter { it.place == Place.PART || it.place == Place.TAB }.flatMap { it.onPage }
        /** This screen and every one nested in it. */
        val subtree: List<Screen> get() = listOf(this) + children.flatMap { it.subtree }
        /** The topmost screen it is nested in (itself for a root). */
        val root: Screen get() = parent?.root ?: this
        /** The screen's way in (`_entry.md`), when its directory has one and it ran — the first mode's, where each mode has one. */
        val entry: Row? get() = ways.firstOrNull()
        /** The screen's ways in: the one, or one per mode in the modes' order. */
        val ways: List<Row> get() = rows.filter { it.isEntry }.sortedBy { r -> modes.indexOf(r.mode).let { if (it < 0) Int.MAX_VALUE else it } }
        /**
         * The modes of the screen ([ScreenLayout.modes]): its own, or those of the screen it is nested in — a tab of
         * a screen with modes is in those modes. Empty for a screen that is one screen.
         */
        var modes: List<String> = emptyList()
            internal set
        /**
         * The one mode that has this place — a tab only the owner sees: everything in it and under it is of that mode,
         * and it is so by where it is (its way in is that mode's alone, or a scenario in it says no mode of its own).
         * A place both modes have whose checks so far are all one mode's files is not one. Null for a place every
         * mode has, or a screen without modes.
         */
        val only: String? get() {
            if (modes.isEmpty()) return null
            // a scenario the replay left no directory for (it was not run) says nothing of its mode: it does not make
            // the place every mode's
            val all = rowsOf(subtree).filter { it.result.setup != null }
            val mode = all.map { it.mode }.distinct().singleOrNull() ?: return null
            return mode.takeIf { ways.isNotEmpty() || all.any { Modes.of(it.result.name) == null } }
        }
        /** It is entered by a way of its own: its directory has one, or a scenario of it says it started from it. */
        val hasOwnWayIn: Boolean get() = entry != null || rows.any { r -> r.result.setup?.via?.let(Mentions::norm) == Mentions.norm(feature) }
        /** The scenarios that test the screen: all but its way in. */
        val scenarios: List<Row> get() = rows.filterNot { it.isEntry }
        /**
         * The checks of other screens' scenarios that opened this place to see what a change made there left here
         * (`작품상세`'s 평가 뒤 활동 탭, on `프로필/활동/평가`): they are this place's — read and counted here, and
         * nowhere on the screen whose scenario they are a section of ([Row.away]).
         */
        var seen: List<Link> = emptyList()
            internal set
        /** The worst of what is read here: its scenarios, and what other screens' came here to see. */
        val kind: Kind get() = kindOn(listOf(this))
        val durationMs: Long get() = rows.sumOf { it.timeline.durationMs }
        /** The ways in its scenarios declare (`setup:`), most used first; empty for results that recorded none. */
        val entries: List<Entry> get() = rows.mapNotNull { r -> r.result.setup?.let { s -> s.entry?.let { it to (s.appState ?: r.result.state ?: "") } } }
            .groupBy({ it.first }, { it.second })
            .map { (entry, states) -> Entry(entry, states.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()) }
            .sortedByDescending { it.states.values.sum() }
    }

    /** One place down a screen's page: a [part] of it, or the row of its [tabs]. */
    class Slot(val part: Screen? = null, val tabs: List<Screen> = emptyList())

    /** The worst of [rows]; a screen that only holds other screens has none and nothing against it. */
    fun kindOf(rows: List<Row>): Kind = rows.minOfOrNull { it.kind } ?: Kind.PASSED

    /**
     * The worst of what is read on [screens]: their scenarios as they stand there ([Row.here]), and the checks other
     * screens' scenarios came there to see ([Screen.seen]) — one of those that failed is that place's failure.
     */
    fun kindOn(screens: List<Screen>): Kind = minOf(
        rowsOf(screens).minOfOrNull { it.here } ?: Kind.PASSED,
        if (screens.any { s -> s.seen.any { it.status == "FAILED" } }) Kind.FAILED else Kind.PASSED,
        // a screen that did not come back after the app was killed: its way in passed, the screen did not
        if (rowsOf(screens).any { it.restoreCheck?.status == "FAILED" }) Kind.FAILED else Kind.PASSED,
    )

    /** The checks read on [screens]: their scenarios' own ([Row.own]) and what other screens' came there to see. */
    fun checksOn(screens: List<Screen>): List<Check> =
        specs(rowsOf(screens)).flatMap { it.own } + screens.flatMap { s -> s.seen.mapNotNull { it.check } } +
            // and, once per way in, whether the screen came back after the app was killed in the background
            rowsOf(screens).mapNotNull { it.restoreCheck }

    /**
     * [rows] as the lines of spec they are: the runs of one file in each mode ([Row.ranIn]) are one line — told by
     * the worst of them — and every other row its own.
     */
    fun specs(rows: List<Row>): List<Row> = lines(rows).map { g -> g.minBy { it.kind } }

    /** [rows] with the runs of one file in each mode together, in the rows' order. */
    fun lines(rows: List<Row>): List<List<Row>> =
        rows.groupBy { if (it.ranIn != null) it.result.feature + "/" + it.result.name else it.id }.values.toList()

    /**
     * [lines] of one place in the order a screen with [modes] is read: what every mode does the same, then what each
     * mode does its own way — the files of one name (`헤더@본인`, `헤더@타인`) next to each other, in the modes' order —
     * then what only one mode has, a mode's after the one before it. Within each, the order they came in. Which names
     * several modes have is asked of [among] — the place's scenarios, of which [lines] may be one account's.
     */
    fun byMode(lines: List<List<Row>>, modes: List<String>, among: List<Row> = lines.flatten()): List<List<Row>> =
        bunches(lines, modes, among).flatMap { it.lines }

    /**
     * What [byMode] puts together, as the page names it: the lines every mode shares ([mode] null, not [differs]),
     * the ones each mode does its own way ([differs]), and one mode's own ([mode]). [names] is how many checks it
     * holds as they are read — the files of one name are one.
     */
    class Bunch(val mode: String?, val differs: Boolean, val lines: List<List<Row>>) {
        val names: Int get() = if (differs) lines.map { it[0].base }.distinct().size else lines.size
    }

    /** [lines] in [byMode]'s order, a [Bunch] each kind: one of everything for a screen without modes. */
    fun bunches(lines: List<List<Row>>, modes: List<String>, among: List<Row> = lines.flatten()): List<Bunch> {
        if (modes.isEmpty()) return listOf(Bunch(null, false, lines))
        fun at(g: List<Row>) = modes.indexOf(g[0].mode).let { if (it < 0) modes.size else it }
        val written = among.filter { it.mode != null }.groupBy({ it.base }, { it.mode }).mapValues { it.value.distinct().size }
        val (common, own) = lines.partition { it[0].mode == null }
        val (differs, only) = own.partition { (written[it[0].base] ?: 1) > 1 }
        val first = differs.map { it[0].base }.distinct()
        return listOf(Bunch(null, false, common), Bunch(null, true, differs.sortedWith(compareBy({ first.indexOf(it[0].base) }, ::at)))).filter { it.lines.isNotEmpty() } +
            only.sortedBy(::at).groupBy { it[0].mode }.map { (mode, its) -> Bunch(mode, false, its) }
    }

    /** The rows of [screens] together. */
    fun rowsOf(screens: List<Screen>): List<Row> = screens.flatMap { it.rows }

    /**
     * Every screen of a run, those with a failure first, then by name — each knowing the screen it is nested in and
     * what it is to it ([Place]). A directory that holds only other screens' directories is a screen too: the one
     * they are parts of.
     */
    fun screens(rows: List<Row>): List<Screen> {
        val by = LinkedHashMap<String, Screen>()
        rows.groupBy { it.result.feature }.forEach { (feature, its) -> by[Mentions.norm(feature)] = Screen(feature, its) }
        for (feature in by.values.map { it.feature }) {
            var up = feature
            while ('/' in up) { up = up.substringBeforeLast('/'); by.getOrPut(Mentions.norm(up)) { Screen(up, emptyList()) } }
        }
        // what each screen is made of, as any of the run's results carries it
        val layouts = rows.flatMap { it.result.screens.entries }.associate { (screen, layout) -> Mentions.norm(screen) to layout }
        // a screen's modes are those of every screen nested in it: shortest paths first, so an upper screen's are set before a lower one asks
        for (screen in by.values.sortedBy { it.feature.count { c -> c == '/' } }) {
            screen.modes = layouts[Mentions.norm(screen.feature)]?.modes?.takeIf { it.isNotEmpty() }
                ?: by[Mentions.norm(screen.feature.substringBeforeLast('/', ""))]?.modes.orEmpty()
        }
        val kids = by.values.filter { '/' in it.feature }.groupBy { by.getValue(Mentions.norm(it.feature.substringBeforeLast('/'))) }
        for (screen in by.values) {
            val children = kids[screen].orEmpty()
            // a file that only names the screen's modes says nothing of what it is made of
            val layout = layouts[Mentions.norm(screen.feature)]?.takeIf { it.slots.isNotEmpty() }
            if (children.isEmpty() && layout == null) continue
            val under = children.associateBy { Mentions.norm(it.label) }
            for (c in children) {
                c.parent = screen
                val name = Mentions.norm(c.label)
                c.place = when {
                    layout != null -> if (name in layout.tabs) Place.TAB else if (name in layout.parts) Place.PART else Place.OPENS
                    c.hasOwnWayIn -> Place.OPENS
                    else -> Place.PART
                }
            }
            // a named directory none of whose scenarios ran tonight is not there to draw
            screen.slots = layout?.slots?.mapNotNull { slot ->
                if (slot.part != null) under[slot.part]?.let { Slot(part = it) }
                else slot.tabs.mapNotNull(under::get).takeIf { it.isNotEmpty() }?.let { Slot(tabs = it) }
            } ?: children.filter { it.place == Place.PART }.sortedBy { it.feature }.map { Slot(part = it) }
            screen.children = screen.slots.flatMap { listOfNotNull(it.part) + it.tabs } + children.filter { it.place == Place.OPENS }.sortedBy { it.feature }
        }
        // a section that opened another screen to see what the scenario changed is that screen's check: it leaves the
        // scenario's own screen for the place it looked at — the first it names, where it names several
        for (s in by.values) for (row in s.scenarios) {
            row.away = row.checks.filter { c -> c.title != null && c.opened && c.mentions.any { m -> by[m].let { it != null && it !== s } } }.toSet()
        }
        val placed = HashSet<Check>()
        for (l in links(by.values.toList())) {
            val c = l.check ?: continue
            val to = by[l.to] ?: continue
            if (c in l.row.away && to !== l.from && placed.add(c)) to.seen += l
        }
        return by.values.sortedWith(compareBy({ it.kind.ordinal }, { it.feature }))
    }

    /**
     * The screens that have a page, in the order the report lists them: the roots — one with a failure anywhere in it
     * first, then by name — each followed by the screens that open from it, and from those.
     */
    fun pages(screens: List<Screen>): List<Screen> {
        fun under(s: Screen): List<Screen> = listOf(s) + s.onPage.flatMap { it.opens }.flatMap(::under)
        return screens.filter { it.parent == null }
            .sortedWith(compareBy({ kindOn(it.subtree).ordinal }, { it.feature }))
            .flatMap(::under)
    }

    /** [row] was not run because the way in of [screen] had failed — the one of [mode], where the screen has one per mode. */
    fun waitsFor(row: Row, screen: String, mode: String? = null): Boolean =
        row.waitsForEntry && row.result.reason?.let(Mentions::norm)?.contains("'${Mentions.norm(Modes.key(screen, mode))}'") == true

    class Row(
        val result: ResultJson.Result, val kind: Kind, val record: ScenarioOutcome? = null, val recording: ResultJson.Result? = null,
        /** What the pages call a way in that was given no title of its own ([ReportText.entry]). */
        private val entryTitle: String = ReportText.En.entry,
    ) {
        val id get() = result.id
        /** This row is its screen's way in (`_entry.md`, or one mode's `_entry@<mode>.md`), not a scenario of it. */
        val isEntry get() = SimulProject.isEntryStem(result.name)
        /**
         * The mode of its screen the scenario is of ([Scenario.mode]); null when it is common to the modes — one that
         * runs in each mode on that mode's data ([ranIn]) is common: the same behaviour, told as one line.
         */
        val mode: String? get() = result.screenMode.takeUnless { result.perMode }
        /** The mode this run was in, for one of the runs of a file that runs in each ([Scenario.perMode]); null otherwise. */
        val ranIn: String? get() = result.screenMode.takeIf { result.perMode }
        /** The values of its mode the scenario names, by name ([Scenario.data]). */
        val data: Map<String, String> get() = result.modeData
        /** What tells this run from the file's other ones in a word: the value it ran on (`WATCHA`), the mode where it names several. */
        val runLabel: String? get() = ranIn?.let { data.values.singleOrNull() ?: it }
        /** The name the modes' files of one check share: `헤더` of `헤더@타인`. */
        val base: String get() = Modes.base(result.name)
        /** What the pages call it: its title — `진입` for a way in that was given none. */
        val title: String get() = if (isEntry && (result.title == result.name || result.title == ENTRY_NAME ||
                SimulProject.isEntryName(result.title, result.feature, mode))) entryTitle else result.title
        /** It was not run because its screen's way in had failed: the entry's failure is the one to read. */
        val waitsForEntry get() = kind == Kind.SETUP && result.reason?.startsWith(WAY_IN_FAILED) == true
        /** The run the pages tell this scenario by: tonight's recording when it failed and left its steps, else the replay. */
        val timeline: ResultJson.Result get() = recordTimeline ?: result
        /** What this scenario confirms, in file order (see [Check]) — every section it ran, wherever each is read. */
        val checks: List<Check> by lazy {
            val t = timeline
            if (t.tests.isNotEmpty()) t.tests.map { sec ->
                Check(sec.title, sec.description, if (kind == Kind.SETUP) "NONE" else sec.status, t.steps.filter { it.n in sec.from..sec.to }, sec.deeplink, sec.entry, sec.appState, sec.mentions, sec.given, sec.name, sec.file != null)
            }
            else listOf(Check(null, t.description, when (kind) { Kind.FAILED -> "FAILED"; Kind.PASSED -> "PASSED"; Kind.SETUP -> "NONE" }, t.steps, mentions = t.mentions))
        }
        /**
         * A way in's restore check ([ResultJson.Restore]) as a check of its screen, counted with the screen's own:
         * passed, failed, or — not tried — one that did not run. Not among [checks]: the way in is told by its steps.
         */
        val restoreCheck: Check? by lazy {
            result.restore?.let { rs -> Check(null, "", when (rs.status) { "PASSED" -> "PASSED"; "FAILED" -> "FAILED"; else -> "NONE" }, emptyList()) }
        }
        /**
         * Its checks that are another screen's: the sections that opened that screen to see what this scenario
         * changed ([Screen.seen]). The scenario is one flow and runs as one — 평가, the look at each place, 삭제 —
         * but its screen's page reads only what happens on that screen.
         */
        var away: Set<Check> = emptySet()
            internal set
        /** What the scenario confirms on its own screen: all but the checks that are another screen's ([away]). */
        val own: List<Check> get() = if (away.isEmpty()) checks else checks.filterNot { it in away }
        /** The first of its checks on another screen that failed, when none of its own did: the failure is that place's. */
        val failedAway: Check? get() = if (kind == Kind.FAILED && own.none { it.status == "FAILED" }) away.firstOrNull { it.status == "FAILED" } else null
        /**
         * Where the scenario stands on its own screen: one whose only failure is a check on another screen
         * ([failedAway]) did not fail here — it passed what it does here, or left what came after the failure not run.
         */
        val here: Kind get() = if (failedAway == null) kind else if (own.all { it.status == "PASSED" }) Kind.PASSED else Kind.SETUP
        /** The Firebase events the app sent over this scenario — its launch and its steps ([fired]). */
        val events: List<Fired> by lazy { fired(timeline.setupEvents + timeline.steps.flatMap { it.events }) }
        /** The events the app sent over the steps of one of the scenario's checks — the first's with the launch's. */
        fun eventsOf(c: Check): List<Fired> =
            fired((if (c === checks.firstOrNull()) timeline.setupEvents else emptyList()) + c.steps.flatMap { it.events })
        /** The replay never ran this scenario (no trace, no steps) — there is nothing of it but the summary line. */
        val replayed get() = result.steps.isNotEmpty()
        /** The LLM could not re-record this scenario tonight (the replay then ran the committed trace, if any). */
        val recordFailed get() = (record?.status ?: recording?.status) in setOf("FAILED", "CRASH")
        /** The recording's steps when it failed and left them — the timeline the page shows instead of the replay's. */
        val recordTimeline: ResultJson.Result? get() = recording?.takeIf { recordFailed && it.steps.isNotEmpty() }
        /** `step 2 `Tap …` — agent error: …` / `crash — OutOfMemoryError` */
        val recordFailure: String? get() = when {
            !recordFailed -> null
            recordTimeline?.failedStepOf != null -> recordTimeline!!.failedStepOf!!.let { f -> "step ${f.n} `${f.text}` — ${f.reason ?: "failed"}" }
            else -> record?.let { o ->
                o.failedStep?.let { f -> "step ${f.index} `${f.text}` — ${f.reason ?: "failed"}" } ?: "${o.status.lowercase()} — ${o.reason ?: ""}".trim()
            } ?: recording?.reason ?: "failed"
        }
    }

    /**
     * `billing/coupon.member` — a summary line's identity in the run directory's terms (ResultJson.Result.id):
     * feature and name from the md path, state from the `name@state` variant name. Not the scenario's `name`
     * (frontmatter, e.g. `auth-email-login`), which result.json keeps apart from its file name.
     */
    fun idOf(o: ScenarioOutcome): String {
        val feature = areaOf(o.path)
        val (name, state) = runOf(o)
        return (if (feature.isEmpty()) "" else "$feature/") + name + (state?.let { ".$it" } ?: "")
    }

    /**
     * The file's name and the run of it a summary line is: its path says both — `play.md@member`, the run after the
     * file ([scenarioPath]) — and a line written without the run in its path says it in its `name@state`.
     */
    private fun runOf(o: ScenarioOutcome): Pair<String, String?> {
        val file = o.path.substringAfterLast('/')
        val at = file.indexOf(".md@")
        return if (at >= 0) file.substring(0, at) to file.substring(at + ".md@".length)
        else file.removeSuffix(".md") to o.name.substringAfter('@', "").ifEmpty { null }
    }

    /** A result for a summary line the replay left no directory for: the summary's status and reason, no steps. */
    private fun placeholder(dir: File, summary: RunSummary, o: ScenarioOutcome): ResultJson.Result {
        val id = idOf(o)
        return ResultJson.Result(
            dir = File(dir, id), scenario = o.name, title = o.name,
            feature = areaOf(o.path), name = runOf(o).first, state = runOf(o).second,
            file = o.path, owner = null, description = o.description, traceRecordedAt = null,
            status = o.status, failedStep = null, reason = o.reason, mode = o.mode ?: summary.mode,
            startedAt = summary.startedAt, startedAtMs = 0, durationMs = o.durationMs, layoutHash = "",
            appVersion = summary.appVersionName, device = summary.device, video = null, llm = null, steps = emptyList(),
        )
    }

    /** Every result.json under [dir] (`record/` aside): `<screen>/<scenario>/result.json`, the screen a path of nested directories. */
    private fun resultsUnder(dir: File, skip: File? = null): List<ResultJson.Result> =
        dir.walkTopDown().onEnter { it != skip && !File(it.parentFile, ResultJson.FILE).isFile }
            .filter { it.isFile && it.name == ResultJson.FILE }
            .mapNotNull(ResultJson::read)
            .toList()

    /** The replay's results plus a placeholder for each run.json scenario without one, and the recordings under `record/`. */
    fun load(dir: File): Run {
        val summary = File(dir, "run.json").takeIf { it.isFile }?.let { runCatching { RunSummaryJson.read(it) }.getOrNull() }
        val record = File(dir, "record.json").takeIf { it.isFile }?.let { runCatching { RunSummaryJson.read(it) }.getOrNull() }
        val recordDir = File(dir, RECORD_DIR)
        val onDisk = resultsUnder(dir, skip = recordDir)
        val ids = onDisk.map { it.id }.toSet()
        val missing = summary?.scenarios.orEmpty().filter { idOf(it) !in ids }.map { placeholder(dir, summary!!, it) }
        // a run the replay left no directory for knows only its name: it is one of a file's runs in each mode when another of them says so
        val perMode = onDisk.filter { it.perMode }.associateBy { it.feature to it.name }
        val results = (onDisk + missing.map { m -> perMode[m.feature to m.name]?.let { m.copy(title = it.title, description = it.description, screenMode = m.state, perMode = true, screens = it.screens) } ?: m })
            .sortedWith(compareBy({ it.feature }, { it.name }, { it.state ?: "" }))
        val recordings = if (recordDir.isDirectory) resultsUnder(recordDir).associateBy { it.id } else emptyMap()
        return Run(dir, summary, results, record, recordings)
    }

    /** FAILED when the recording or the replay failed; PASSED when the replay passed; anything else never ran (setup, no trace). */
    fun classify(run: Run, entryTitle: String = ReportText.En.entry): List<Row> = run.results.map { r ->
        val rec = run.record?.scenarios?.firstOrNull { idOf(it) == r.id }
        val row = Row(r, Kind.PASSED, rec, run.recordings[r.id], entryTitle)
        Row(r, when {
            r.status == "FAILED" || r.status == "CRASH" || row.recordFailed -> Kind.FAILED
            r.status == "PASSED" -> Kind.PASSED
            else -> Kind.SETUP
        }, rec, row.recording, entryTitle)
    }

    /** The lines of `logcat.txt` (threadtime+epoch) within [fromMs, toMs] of the device clock, capped. */
    fun logcatWindow(logcat: File, fromMs: Long, toMs: Long, cap: Int = 60): List<String> {
        if (!logcat.isFile) return emptyList()
        val stamp = Regex("^\\s*(\\d+)\\.(\\d{1,3})\\s")
        val lines = ArrayList<String>()
        logcat.useLines { seq ->
            for (line in seq) {
                val m = stamp.find(line) ?: continue
                val t = m.groupValues[1].toLong() * 1000 + m.groupValues[2].padEnd(3, '0').toLong()
                if (t < fromMs) continue
                if (t > toMs) break
                lines += line.trim()
            }
        }
        return if (lines.size <= cap) lines else lines.takeLast(cap)
    }
}
