package dev.nate.uiagent.cli

import dev.nate.uiagent.device.DevicePins
import java.io.File

/** What the build wrote down about itself (`buildInfo` in build.gradle.kts). */
private val buildInfo = java.util.Properties().apply {
    SimulProject::class.java.getResourceAsStream("/simul/build.properties")?.use(::load)
        ?: throw IllegalStateException("packaging error: /simul/build.properties missing")
}

/** Version of this tool, written into traces and checked against config `agentVersion` — `version` in gradle.properties. */
val AGENT_VERSION: String = buildInfo.getProperty("version")

/** The commit this binary was built from: `abc1234`, `abc1234-dirty` with uncommitted changes, empty outside a git checkout. */
val AGENT_COMMIT: String = buildInfo.getProperty("commit", "")

/** `simul --version`: `simul 0.3.0 (abc1234)` — the version says which release, the commit which build. */
fun versionLine(version: String = AGENT_VERSION, commit: String = AGENT_COMMIT): String =
    "simul $version" + if (commit.isEmpty()) "" else " ($commit)"

/**
 * The `.simul/` convention: an app repo opts in by carrying `.simul/config.yaml`; the agent code itself lives in
 * this repo and is distributed as an installDist binary. `.simul/` holds the config, the account states and the
 * CLI's reports.
 *
 * A screen's scenarios are beside the code of the screen: under `src/simulTest/` of a Gradle module ([roots]) — the
 * app module for what no other module owns — with their traces in that tree's own `traces/`, at the same path
 * ([traceFileFor]): what people write and read, and what the runner writes for a replay to follow, both in the
 * module. Wherever its directory is, a screen is named, mentioned, traced and reported by its path from the tree it
 * is in — the trees are read as one.
 *
 * Before December 2026 the scenarios were under `.simul/scenarios/` and their traces under `.simul/traces/` (or beside
 * them). Those are still read, as one more tree: a project laid out that way runs as it did.
 */
class SimulProject(val appRoot: File) {
    val dir = File(appRoot, ".simul")
    val scenariosDir = File(dir, "scenarios")

    /**
     * The trees the scenarios are in: `.simul/scenarios/`, and the `src/simulTest/` of every module under the app's
     * root — found by itself (hidden directories and `build` are not looked into, nor is a `src` past its
     * `simulTest`). A screen — a directory at the top of a tree, with everything under it — is in one tree: the same
     * name at the top of two is refused ([Misplaced]), since a part of a screen starts from the way in above it and
     * that is looked for in its own tree.
     */
    val roots: List<File> by lazy { trees.first }

    /** The screens at the top of the trees, by name in one Unicode form: each one's directory, in the tree that has it. */
    private val tops: Map<String, File> get() = trees.second

    private val trees: Pair<List<File>, Map<String, File>> by lazy {
        val found = listOf(scenariosDir) + moduleRoots()
        val at = LinkedHashMap<String, File>()
        for (root in found) for (f in root.listFiles { f -> f.isDirectory || f.extension == "md" }.orEmpty().sortedBy { it.name }) {
            // a module's `traces/` is where its traces are, never a screen
            if (f.isDirectory && f.absoluteFile == moduleTraces(root)?.absoluteFile) continue
            // a directory with no scenario under it is no screen: what a move leaves behind (git keeps a directory that still
            // holds an ignored file, a file manager its own) must not stand in the way of the tree the screen went to
            if (f.isDirectory && f.walkTopDown().none { it.isFile && it.extension == "md" }) continue
            val other = at.put(Mentions.norm(f.name), f) ?: continue
            throw Misplaced("'${f.name}' is in two places: ${other.parentFile.relativeTo(appRoot).path}/ and ${root.relativeTo(appRoot).path}/ — a screen is in one, with everything under it")
        }
        found to at.filterValues { it.isDirectory }
    }

    /** The scenario trees cannot be read as one ([roots]). */
    class Misplaced(message: String) : IllegalArgumentException(message)

    private fun moduleRoots(): List<File> {
        val found = mutableListOf<File>()
        fun look(dir: File, depth: Int) {
            for (d in dir.listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }) {
                if (d.name.startsWith(".") || d.name == "build" || d.name == "node_modules") continue
                if (d.name == "src") { File(d, MODULE_DIR).takeIf { it.isDirectory }?.let { found += it }; continue }
                if (depth < MODULE_DEPTH) look(d, depth + 1)
            }
        }
        look(appRoot, 1)
        return found
    }

    /** The directory the traces of the scenarios in [root] are under, when [root] is a module's tree: its own `traces/`. */
    private fun moduleTraces(root: File): File? =
        File(root, MODULE_TRACES).takeUnless { root.absoluteFile == scenariosDir.absoluteFile }

    /** The tree [file] is in ([roots]); `.simul/scenarios/` for a file in none. */
    private fun rootOf(file: File): File = roots.firstOrNull { pathUnder(it, file) != null } ?: scenariosDir

    /**
     * [file]'s path from the tree it is in (`프로필/홈/헤더.md`) — what a scenario is called everywhere: in a run's
     * arguments, a summary, a result, a hand-over, and under `traces/`.
     */
    fun relOf(file: File): String =
        roots.firstNotNullOfOrNull { pathUnder(it, file) } ?: file.absoluteFile.relativeToOrSelf(scenariosDir.absoluteFile).path

    /** [relOf] inverted: the file of that path, in the tree that has it; under `.simul/scenarios/` when none has. */
    fun fileAt(rel: String): File = roots.map { File(it, rel) }.firstOrNull { it.exists() } ?: File(scenariosDir, rel)

    /** [file] as it is found from the app's root (`feature/my/src/simulTest/프로필/홈/헤더.md`) — where to open it. */
    fun sourceOf(file: File): String = file.absoluteFile.relativeToOrSelf(appRoot.absoluteFile).invariantSeparatorsPath
    /** The committed traces, apart from the scenarios: `traces/<screen>/<name>.trace.json` for `scenarios/<screen>/<name>.md`. */
    val tracesDir = File(dir, "traces")

    /** Every directory traces are committed under: `.simul/traces/`, and the `traces/` of each module's tree. */
    private val traceDirs: List<File> get() = listOf(tracesDir) + roots.mapNotNull(::moduleTraces)

    /** The trace at [rel] under a directory of traces (`프로필/홈/헤더.trace.json`), where it is; null when no such file is. */
    fun traceAt(rel: String): File? = traceDirs.map { File(it, rel) }.firstOrNull { it.isFile }

    /** A trace as a command names it: from `.simul/` when it is under it (`traces/…`), else from the app's root. */
    fun traceShown(trace: File): String = pathUnder(dir, trace) ?: sourceOf(trace)
    val reportsDir = File(dir, "reports")
    /** App-data snapshots for `setup.appState` (created by `simul state save <name>`). */
    val statesDir = File(dir, "states")
    val config: SimulConfig = SimulConfig.load(File(dir, "config.yaml"))

    /** All scenario markdown files, sorted for stable ordering — a screen's way in (`_entry.md`, or one per mode) ahead of the scenarios that start from it. */
    fun scenarios(): List<File> =
        roots.flatMap { root ->
            val traces = moduleTraces(root)?.absoluteFile
            root.walkTopDown().onEnter { it.absoluteFile != traces }.filter { it.isFile && it.extension == "md" && it.name != ScreenMd.FILE }
        }
            .sortedWith(compareBy({ relOf(it.parentFile) }, { !isEntry(it) }, { it.name }))

    /**
     * The screen a scenario file belongs to: its directory under `scenarios/`, as a path ("" for a file at the root).
     * Screens nest as directories do — `나의 왓챠/활동` is the 활동 of 나의 왓챠 — and that path is the screen's name
     * everywhere: in a mention, in `setup.entry`, in the report.
     */
    fun screenOf(md: File): String = Mentions.norm(areaOf(relOf(md)))

    /**
     * The file that says how [md]'s screen is entered, when [md] is not that file: the `_entry.md` of its own
     * directory, else of the nearest directory above that has one — a part of a screen is there as soon as the
     * screen is open, so it has no way in to write and starts from the screen's. Where the ways in are one per
     * mode ([Modes]) it is the one of [md]'s mode, and for a file common to the modes the first mode's.
     */
    fun entryFileOf(md: File): File? {
        if (isEntry(md) || screenOf(md).isEmpty()) return null
        return entryFileIn(md.absoluteFile.parentFile, modeOf(md))
    }

    /**
     * The way in a scenario of [mode] in [dir] starts from: of the nearest directory, [dir] or above, that has one.
     * There a plain `_entry.md` serves every mode; where the ways in are one per mode it is [mode]'s — a place that
     * has none for it is not there in that mode, and a scenario of that mode cannot be under it — and without a
     * mode (a file common to the modes) the first of the screen's modes that has one.
     */
    private fun entryFileIn(dir: File, mode: String?): File? {
        val top = rootOf(dir).absoluteFile
        for (d in generateSequence(dir.absoluteFile) { it.parentFile }.takeWhile { it != top }) {
            val plain = File(d, ENTRY_FILE).takeIf { it.isFile }
            val byMode = modeEntriesIn(d)
            if (plain == null && byMode.isEmpty()) continue
            val here = screenOfDir(d)
            if (mode != null) return byMode[mode] ?: plain
                ?: throw IllegalArgumentException("'$here' has no way in for the mode '$mode' (${byMode.values.joinToString(", ") { it.name }}) — a scenario of that mode cannot be under it")
            return plain ?: modesOf(here).firstNotNullOfOrNull { byMode[it] } ?: byMode.values.first()
        }
        return null
    }

    /** The ways in of [dir] that are one mode's (`_entry@타인.md`), by mode. */
    private fun modeEntriesIn(dir: File): Map<String, File> =
        dir.listFiles { f -> f.isFile && f.name != ENTRY_FILE && isEntry(f) }.orEmpty().sortedBy { it.name }
            .associateBy { Mentions.norm(Modes.of(it.nameWithoutExtension)!!) }

    private fun screenOfDir(dir: File): String = Mentions.norm(relOf(dir))

    /**
     * The modes of [screen]: the `modes:` line of its `_screen.md`, or of the nearest screen above that has one —
     * a tab of a screen with modes is in those modes too. Empty for a screen that is one screen.
     */
    fun modesOf(screen: String): List<String> =
        generateSequence(Mentions.norm(screen).ifEmpty { null }) { at -> at.substringBeforeLast('/', "").ifEmpty { null } }
            .firstNotNullOfOrNull { at -> layoutOf(at)?.modes?.takeIf { it.isNotEmpty() } }.orEmpty()

    /** The values of each mode of [screen] ([ScreenLayout.data]), from the same `_screen.md` its modes are named in. */
    fun modeDataOf(screen: String): Map<String, Map<String, String>> =
        generateSequence(Mentions.norm(screen).ifEmpty { null }) { at -> at.substringBeforeLast('/', "").ifEmpty { null } }
            .firstNotNullOfOrNull { at -> layoutOf(at)?.takeIf { it.modes.isNotEmpty() } }?.data.orEmpty()

    /**
     * The mode [md]'s name says it is of (`헤더@타인.md` → `타인`), one of its screen's `modes:`; null for a file
     * common to the modes, and for every file of a screen without modes.
     */
    fun modeOf(md: File): String? {
        val mode = Modes.of(md.nameWithoutExtension)?.let(Mentions::norm) ?: return null
        val modes = modesOf(screenOf(md))
        val where = relOf(md)
        require(modes.isNotEmpty()) { "$where: `@$mode` in a file's name is a mode of its screen — no ${ScreenMd.FILE} at or above it has a `modes:` line" }
        require(mode in modes) { "$where: `@$mode` is not a mode of its screen (modes: ${modes.joinToString(", ")})" }
        return mode
    }

    /**
     * The mode of the place [md] is in when only one mode has that place: the nearest directory with a way in has
     * it for that mode alone (a tab only the owner sees). Null where the place is there in every mode.
     */
    private fun placeModeOf(md: File): String? {
        val top = rootOf(md).absoluteFile
        for (d in generateSequence(md.absoluteFile.parentFile) { it.parentFile }.takeWhile { it != top }) {
            val byMode = modeEntriesIn(d)
            if (File(d, ENTRY_FILE).isFile) return null
            if (byMode.isNotEmpty()) return byMode.keys.singleOrNull()
        }
        return null
    }

    /** What a scenario that starts from the way in [entry] names it by ([Modes.key]). */
    fun entryKeyOf(entry: File): String = Modes.key(screenOf(entry), Modes.of(entry.nameWithoutExtension)?.let(Mentions::norm))

    /** Every screen of the project: the directories that hold a scenario, in themselves or below, named as [screenOf] names them. */
    fun screens(): List<String> = scenarios().map(::screenOf).filter { it.isNotEmpty() }
        .flatMap { path -> path.split('/').let { seg -> seg.indices.map { i -> seg.subList(0, i + 1).joinToString("/") } } }.distinct()

    /**
     * What [screen] is made of, as its `_screen.md` says ([ScreenLayout]); null when its directory has none. A part
     * or a tab it names is a directory under the screen's: a directory is a place — a screen, a piece of one — and
     * a file in it a scenario. A piece with one check is still a directory, with that one scenario in it.
     */
    fun layoutOf(screen: String): ScreenLayout? {
        val dir = dirOf(screen) ?: return null
        val file = File(dir, ScreenMd.FILE).takeIf { it.isFile } ?: return null
        val where = relOf(file)
        val layout = ScreenMd.parse(file.readText(), where) ?: return null
        val under = dir.listFiles { f -> f.isDirectory }?.map { Mentions.norm(it.name) }.orEmpty().toSet()
        val missing = layout.names.toSet() - under
        if (missing.isNotEmpty()) {
            // a scenario file of that name is the likeliest slip: say where it goes
            val files = dir.listFiles { f -> f.isFile && f.extension == "md" }?.map { Mentions.norm(it.nameWithoutExtension) }.orEmpty().toSet()
            val hint = (missing intersect files).takeIf { it.isNotEmpty() }
                ?.let { " — ${it.joinToString(", ") { n -> "$n.md" }} is a scenario: a part is a directory, put it in one (${it.first()}/…)" } ?: ""
            throw IllegalArgumentException("$where: parts ${missing.joinToString(", ")} — a part or a tab is a directory under this screen's (there: ${under.joinToString(", ").ifEmpty { "none" }})$hint")
        }
        return layout
    }

    /** The layouts of [screen] and of every screen above it that has one, by screen — what a result carries for the report. */
    fun layoutsFor(screen: String): Map<String, ScreenLayout> =
        generateSequence(Mentions.norm(screen).ifEmpty { null }) { at -> at.substringBeforeLast('/', "").ifEmpty { null } }
            .mapNotNull { at -> layoutOf(at)?.let { at to it } }.toMap()

    /** The directory of [screen] (a path of directory names, compared in one Unicode form), in the tree that has it; null when there is none. */
    private fun dirOf(screen: String): File? {
        fun under(dir: File, name: String) = dir.listFiles { f -> f.isDirectory && Mentions.norm(f.name) == Mentions.norm(name) }?.firstOrNull()
        val names = screen.split('/')
        return names.drop(1).fold(tops[Mentions.norm(names.first())]) { dir, name -> dir?.let { under(it, name) } }
    }

    /**
     * [md] as it runs. A screen's directory may hold `_entry.md` — where the app is opened to get to that
     * screen and the steps from there (none when the address opens it). A scenario starts from a screen's way
     * in when its `setup` says `entry: <화면>`, or when it opens nothing itself (no `setup.deeplink`, no
     * `setup.launch`) and its own directory has one: it takes the entry's setup — keeping an account of its
     * own when it names one — and the runner plays the entry's steps from the entry's trace before the
     * scenario's first step. A scenario with its own address runs as it always did.
     *
     * Its `@화면` mentions are resolved here, against the project's screens — a part of a screen is one, being a
     * directory: one that names none is refused.
     *
     * A section that hands over to a check of another screen ([Scenario.Hand]) gets that check as the section
     * after it ([handingOver]). The file handed to is not a run of its own ([Scenario.handedBy]).
     */
    fun load(md: File): Scenario {
        require(md.name != ScreenMd.FILE) { "${ScreenMd.FILE} says what a screen is made of — it is not a scenario and is not run" }
        layoutsFor(screenOf(md)) // read here so a line that names no directory is refused with the scenario, not found in the report
        val mode = modeOf(md)
        val data = modeDataOf(screenOf(md))
        val names = data.values.firstOrNull()?.keys.orEmpty()
        val parsed = handingOver(md, mentioned(ScenarioMd.parse(md, names)))
        // every screen's way in is the same file name: unnamed, it is called by its screen in logs, summaries and report directories
        if (isEntry(md)) return parsed.copy(mode = mode).also(::checkEntry).filled(mode?.let(data::get).orEmpty())
            .let { if (it.name == Modes.base(md.nameWithoutExtension)) it.copy(name = entryName(screenOf(md), mode)) else it }
        val scenario = parsed.copy(mode = mode ?: placeModeOf(md))
        val own = scenario.setup
        givers()[keyOf(md)]?.let { gs -> return scenario.copy(handedBy = gs.map { relOf(it.host) }.distinct()) }
        val key = own?.entry ?: (if (own?.deeplink == null && own?.launch != true) entryFileOf(md)?.let(::entryKeyOf) else null)
        val used = scenario.written.flatMap { ModeData.used(it, names) }.distinct()
        if (used.isEmpty()) return startedFrom(scenario, key)
        val name = "scenario '${scenario.name}'"
        val shared = scenario.values.keys intersect names
        require(shared.isEmpty()) { "$name: ${shared.joinToString(", ") { "\$$it" }} is a value of its screen's modes (${ScreenMd.FILE}) — its `values:` cannot name it too" }
        // of one mode — its file's, its place's, or the one its `setup.entry` names: that mode's values, one run
        (scenario.mode ?: own?.entry?.takeIf { dirOf(it) == null }?.let(Modes::modeOf))?.let { one ->
            return startedFrom(scenario, key).filled(data[one]?.filterKeys { it in used } ?: throw IllegalArgumentException("$name: setup.entry '${own?.entry}' — '$one' is not a mode of its screen (modes: ${data.keys.joinToString(", ")})"))
        }
        // common to the modes: the same behaviour on each mode's data — it runs in each, from that mode's way in
        val written = used.joinToString(", ") { "\$$it" }
        require(scenario.states.isEmpty()) { "$name: it names $written, so it runs once in each mode — `states:` would run each of those again; write the states as files of their own" }
        require(own?.deeplink == null && own?.launch != true) { "$name: it names $written, so it runs once in each mode, from that mode's way in — it cannot open the app itself (setup.deeplink, setup.launch)" }
        val dir = md.absoluteFile.parentFile
        val inModes = data.map { (m, its) ->
            val from = own?.entry?.let { inMode(it, m) } ?: entryFileIn(dir, m)?.let(::entryKeyOf)
                ?: throw IllegalArgumentException("$name: it names $written, so it runs once in each mode — its screen has no way in ($ENTRY_STEM@$m.md) to start the mode '$m' from")
            val started = startedFrom(scenario, from)
            Scenario.InMode(m, its.filterKeys { it in used }, started.via, started.setup, scenario.sections.map { sec -> sec.open?.screen?.let { sec.copy(open = sec.open.copy(screen = inMode(it, m))) } ?: sec })
        }
        return startedFrom(scenario, key).copy(inModes = inModes)
    }

    /** A file as the hand-overs name it: its path from its tree ([relOf]), in one Unicode form. */
    private fun keyOf(md: File): String = Mentions.norm(relOf(md))

    /** One hand-over as the project has it: the section [section] of the scenario [host] hands over to a check. */
    class Giver(val host: File, val section: String)

    private var handsRead: Pair<List<Triple<String, Long, Long>>, Map<String, List<Giver>>>? = null

    /**
     * Every hand-over written in the project ([Scenario.Hand]), by the file handed to ([keyOf]) — in the order of
     * the files and, in a file, of its lines. Read from the files as they are now; a file that does not parse hands
     * nothing over here and says why when it is loaded.
     */
    fun givers(): Map<String, List<Giver>> {
        val files = scenarios().filterNot(::isEntry)
        val print = files.map { Triple(it.path, it.lastModified(), it.length()) }
        handsRead?.takeIf { it.first == print }?.let { return it.second }
        val found = LinkedHashMap<String, MutableList<Giver>>()
        for (f in files) {
            if (f.readLines().none { it.startsWith("@") || it.trim() == Scenario.Hand.BLOCK }) continue
            val written = runCatching { ScenarioMd.parse(f, modeDataOf(screenOf(f)).values.firstOrNull()?.keys.orEmpty()) }.getOrNull() ?: continue
            for (sec in written.sections) for (hand in sec.hands) {
                val to = scenarioFile(hand.ref) ?: continue
                found.getOrPut(keyOf(to)) { mutableListOf() } += Giver(f, sec.title)
            }
        }
        return found.also { handsRead = print to it }
    }

    /** What the section that is the check [to] handed over to is called in the scenario that hands over: the check's path, as the hand-over names it. */
    private fun handedTitle(to: File): String = keyOf(to).removeSuffix(".md")

    /**
     * [host] with the checks its sections hand over to ([Scenario.Hand]): each is a section of the run right after
     * the one that hands over — the check's sentence and steps, with what it was handed in place of the `$이름`s,
     * opened at the check's own place (the way in of its directory) as a look at another screen is. So it is run,
     * traced and reported with the scenario that made the change, once for each scenario that hands over to it.
     */
    private fun handingOver(md: File, host: Scenario): Scenario {
        if (host.sections.none { it.hands.isNotEmpty() }) return host
        val name = "scenario '${host.name}'"
        val defs = mutableListOf<Scenario.StepDef>()
        val sections = mutableListOf<Scenario.Section>()
        for (sec in host.sections) {
            sections += sec.copy(first = defs.size)
            defs += host.stepDefs.subList(sec.first, sec.first + sec.size)
            for (hand in sec.hands) {
                val where = "$name: section '${sec.title}'"
                val line = hand.written
                require(!sec.preparation) { "$where: a preparation hands nothing over" }
                val to = scenarioFile(hand.ref)
                    ?: throw IllegalArgumentException("$where: `$line` — there is no scenario '${hand.ref}.md' (a path from the screen's name). Under a section's steps, `${Scenario.Hand.BLOCK}` and indented under it `Screen/…/file: value` hand over to a check of another screen")
                require(to.absoluteFile != md.absoluteFile) { "$where: `$line` hands over to the scenario itself" }
                val check = handedTo(to, hand, "$where: `$line`")
                sections += check.first.copy(first = defs.size)
                defs += check.second
            }
        }
        val titles = sections.map { it.title }
        require(titles.distinct().size == titles.size) { "$name: it hands over to one check twice, or a section is called as a check's file is (${titles.joinToString(", ")})" }
        return host.copy(stepDefs = defs, steps = defs.map { it.render(null) }, sections = sections)
    }

    /** The check [to] as the section of a scenario that hands [hand] over to it, and its steps. */
    private fun handedTo(to: File, hand: Scenario.Hand, where: String): Pair<Scenario.Section, List<Scenario.StepDef>> {
        require(!isEntry(to)) { "$where — a way in ($ENTRY_FILE) is not a check" }
        val modeNames = modeDataOf(screenOf(to)).values.firstOrNull()?.keys.orEmpty()
        val check = mentioned(ScenarioMd.parse(to, modeNames))
        val its = "'${hand.ref}.md'"
        require(check.sections.isEmpty() && check.ensure == null) { "$where — $its is one check, started at its place: it takes no `##` sections and no `setup: ensure`" }
        require(check.states.isEmpty() && check.values.isEmpty()) { "$where — $its is handed what it looks for: it takes no `states:` or `values:` of its own" }
        require(check.setup?.launch != true && check.setup?.clearData != true) { "$where — $its is run in the account the change was made in, at its place: drop setup.launch/clearData" }
        val modeUsed = check.written.flatMap { ModeData.used(it, modeNames) }.distinct()
        require(modeUsed.isEmpty()) { "$where — $its names a value of its screen's modes (${modeUsed.joinToString(", ") { "\$$it" }}); what it looks for is what it is handed" }
        // what a `shows:` line hands has no name of its own: it is the one thing the check names
        val values = hand.value?.let { value ->
            val named = Handed.named(check.written)
            require(named.isNotEmpty()) { "$where — $its names nothing (`\$name`) for what it is handed to go in" }
            require(named.size == 1) { "$where — $its names ${named.joinToString(", ") { "\$$it" }}: a check is handed one thing, and names it once" }
            mapOf(named.single() to value)
        } ?: hand.values
        if (values.isEmpty()) Handed.named(check.written).let { named ->
            require(named.isEmpty()) { "$where — $its names ${named.joinToString(", ") { "\$$it" }} and is handed nothing: write what it is to look for after the path, `${hand.ref}: value`" }
        }
        val unused = values.keys.filter { n -> check.written.none { n in ModeData.used(it, listOf(n)) } }
        require(unused.isEmpty()) { "$where — $its names no ${unused.joinToString(", ") { "\$$it" }}" }
        fun fill(text: String) = Handed.into(text, values)
        val open = check.setup?.deeplink?.let { Scenario.Open(deeplink = it, appState = check.setup.appState) }
            ?: Scenario.Open(
                screen = check.setup?.entry ?: entryFileOf(to)?.let(::entryKeyOf)
                    ?: throw IllegalArgumentException("$where — the place of $its has no way in ($ENTRY_FILE at or above it) to open it at"),
                appState = check.setup?.appState,
            )
        val section = Scenario.Section(
            handedTitle(to), fill(check.description), 0, check.stepDefs.size, open = open,
            mentions = (listOf(screenOf(to)) + check.mentions).distinct(), from = relOf(to), given = values,
        )
        return section to check.stepDefs.map { d -> d.copy(command = fill(d.command), criteria = d.criteria.map { it.copy(text = fill(it.text)) }) }
    }

    /** The scenario file [ref] names — a path under the scenarios directory without `.md`, compared in one Unicode form; null when there is none. */
    private fun scenarioFile(ref: String): File? {
        val parts = ref.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val dirs = if (parts.size == 1) roots else listOfNotNull(dirOf(parts.dropLast(1).joinToString("/")))
        return dirs.firstNotNullOfOrNull { dir ->
            dir.listFiles { f -> f.isFile && f.extension == "md" && Mentions.norm(f.nameWithoutExtension) == Mentions.norm(parts.last()) }?.firstOrNull()
        }
    }

    /** [scenario] as it starts from the way in [key] names ([Modes.key]) — the entry's address, and its account unless the scenario has its own; itself when [key] is null. */
    private fun startedFrom(scenario: Scenario, key: String?): Scenario {
        if (key == null) return scenario
        val own = scenario.setup
        val way = entryOf(key) ?: throw IllegalArgumentException("scenario '${scenario.name}': setup.entry '$key' — that screen has no $ENTRY_FILE, nor has a screen above it")
        val entry = way.setup
        val ownAccount = own?.appState != null || own?.clearData == true || scenario.states.isNotEmpty()
        return scenario.copy(
            via = way.screen,
            setup = Scenario.Setup(
                deeplink = entry.deeplink, launch = entry.launch,
                clearData = if (ownAccount) own?.clearData == true else entry.clearData,
                appState = if (ownAccount) own?.appState else entry.appState,
                device = own?.device?.takeIf { it != DevicePins.NONE } ?: entry.device,
            ),
        )
    }

    /** The way in [key] names as a run in [mode] takes it: that mode's, where the screen has one per mode and [key] names none. */
    private fun inMode(key: String, mode: String): String {
        val dir = dirOf(key) ?: return key
        if (mode !in modesOf(key)) return key
        return runCatching { entryFileIn(dir, mode) }.getOrNull()?.let { Modes.key(Mentions.norm(key), mode) } ?: key
    }

    /** [scenario] with the screens its prose and its sections' sentences mention. */
    private fun mentioned(scenario: Scenario): Scenario {
        val written = listOf(scenario.description) + scenario.sections.map { it.description }
        if (written.none(Mentions::has)) return scenario
        val screens = screens()
        val unknown = written.flatMap { Mentions.unknown(it, screens) }.distinct()
        require(unknown.isEmpty()) {
            "scenario '${scenario.name}': ${unknown.joinToString(", ") { "@$it" }} names no screen (screens: ${screens.joinToString(", ")})"
        }
        return scenario.copy(
            mentions = Mentions.of(scenario.description, screens),
            sections = scenario.sections.map { it.copy(mentions = Mentions.of(it.description, screens)) },
        )
    }

    private fun checkEntry(entry: Scenario) {
        val name = "$ENTRY_FILE '${entry.name}'"
        require(entry.setup?.deeplink != null || entry.setup?.launch == true) { "$name: a way in opens the app — give it `setup.deeplink` or `setup.launch: true`" }
        require(entry.sections.isEmpty() && entry.values.isEmpty() && entry.states.isEmpty()) { "$name: a way in is plain steps — no `##` sections, `values:` or `states:`" }
    }

    /**
     * The way in of [screen] with the trace that plays it (null until it is recorded): its own `_entry.md`, or — for a
     * part of a screen, which has none — that of the nearest screen above ([ScreenEntry.screen] is the one whose file
     * it is). Null when there is no such screen, or no way in on the way up. [screen] is a key ([Modes]): with a
     * mode after it (`프로필/홈@타인`) the way in is that mode's, without one the first mode's where there are several.
     */
    fun entryOf(screen: String): ScreenEntry? {
        val whole = dirOf(screen)
        val dir = whole ?: dirOf(Modes.screenOf(screen)) ?: return null
        val mode = if (whole != null) null else Modes.modeOf(screen)?.let(Mentions::norm)
        val md = entryFileIn(dir, mode) ?: return null
        val entry = load(md)
        val trace = traceFileFor(md).takeIf { it.isFile }?.let { runCatching { TraceJson.read(it) }.getOrNull() }
        return ScreenEntry(entryKeyOf(md), entry.setup!!, entry.steps, entry.precondition, trace, relOf(md))
    }

    /**
     * The committed trace of a scenario is at the scenario's path under `traces/`: `traces/<screen>/<name>.trace.json`
     * for `scenarios/<screen>/<name>.md` — or, for a scenario that declares `states:`, one per state:
     * `<name>@<state>.trace.json`, and for one that runs in each mode ([Scenario.inModes]) one per mode:
     * `<name>@<mode>.trace.json`. A file of one mode carries the mode in its own name, and so does its trace:
     * `헤더@타인.trace.json`.
     *
     * The `traces/` is that of the tree the scenario is in: `.simul/traces/` for `.simul/scenarios/`, and for a
     * module's `src/simulTest/<screen>/<name>.md` the module's own `src/simulTest/traces/<screen>/<name>.trace.json`.
     *
     * A trace that is where traces were before is read from there — under `.simul/traces/` for a scenario of a
     * module, and (until 2026-12) next to its scenario: this is the trace of [md]'s [run] where it is, and where a
     * recording puts it ([traceTargetFor]) when there is none.
     */
    fun traceFileFor(md: File, run: String? = null): File =
        tracePlaces(md, run).firstOrNull { it.isFile } ?: traceTargetFor(md, run)

    fun traceFileFor(md: File, scenario: Scenario): File = traceFileFor(md, scenario.run)

    /**
     * Where a recording of [md]'s [run] writes its trace: under `traces/` — except in a project that has not moved
     * its traces ([tracesBeside]), where it stays next to the scenario as every other trace of the project does.
     */
    fun traceTargetFor(md: File, run: String? = null): File {
        val places = tracePlaces(md, run)
        // only `.simul/scenarios/` ever had traces beside its scenarios: a module's tree holds what people wrote
        return if (tracesBeside && pathUnder(scenariosDir, md) != null) places.last() else places.first()
    }

    /**
     * [trace] kept as the trace of [md]'s run of [scenario]: written where a recording writes ([traceTargetFor]),
     * and the one left where traces were before — under `.simul/traces/` for a module's scenario, next to the
     * scenario — is taken away: a run has one trace.
     */
    fun keepTrace(md: File, scenario: Scenario, trace: TraceFile): File {
        val to = traceTargetFor(md, scenario.run)
        to.parentFile.mkdirs()
        TraceJson.write(trace, to)
        tracePlaces(md, scenario.run).filter { it.absoluteFile != to.absoluteFile }.forEach { it.delete() }
        return to
    }

    /**
     * The places the trace of [md]'s [run] can be, the one a recording writes first: under the `traces/` of its
     * tree, under `.simul/traces/` (where a module's were until they went to the module), and next to the scenario
     * — that alone for a file in no tree.
     */
    private fun tracePlaces(md: File, run: String?): List<File> {
        val name = md.nameWithoutExtension + (run?.let { "@$it" } ?: "") + TRACE_SUFFIX
        val beside = File(md.parentFile, name)
        val root = roots.firstOrNull { pathUnder(it, md.absoluteFile.parentFile) != null } ?: return listOf(beside)
        val rel = pathUnder(root, md.absoluteFile.parentFile)!!
        return listOfNotNull(moduleTraces(root)?.let { File(File(it, rel), name) }, File(File(tracesDir, rel), name), beside)
    }

    /** [file]'s path under [base] ("" for [base] itself); null when it is not under it. */
    private fun pathUnder(base: File, file: File): String? =
        file.absoluteFile.relativeToOrNull(base.absoluteFile)?.invariantSeparatorsPath?.takeUnless { it == ".." || it.startsWith("../") }

    /**
     * The project keeps its traces next to its scenarios, as every project did until 2026-12: it has no `traces/`
     * and has a trace beside a scenario. There a recording writes where the others are, so what the project's
     * pipeline commits (the traces under `scenarios/`) stays whole until the project moves them — all at once, with
     * `git mv`. Asked once: a run does not change which of the two a project is.
     */
    private val tracesBeside: Boolean by lazy {
        !tracesDir.isDirectory && scenariosDir.walkTopDown().any { it.isFile && it.name.endsWith(TRACE_SUFFIX) }
    }

    /** Whether the trace of [scenario] is there and newer than what it plays: its file, and the files of the checks it hands over to. */
    fun traceState(md: File, scenario: Scenario): TraceState {
        val trace = traceFileFor(md, scenario)
        val own = TraceState.of(md, trace)
        if (own != TraceState.OK) return own
        val handed = scenario.sections.mapNotNull { it.from }.maxOfOrNull { fileAt(it).lastModified() } ?: return own
        return if (trace.lastModified() < handed) TraceState.STALE else own
    }

    /**
     * [traceFileFor] inverted: the scenario file a trace is the trace of — at the trace's path in the tree its
     * `traces/` is of (any tree, for `.simul/traces/`), or next to a trace that is still beside its scenario — and
     * the run of it — a state, a mode — it is the trace of (null = the file's one run).
     */
    fun scenarioOfTrace(trace: File): Pair<File, String?> {
        val base = trace.name.removeSuffix(TRACE_SUFFIX)
        val at = trace.absoluteFile.parentFile
        val under = pathUnder(tracesDir, at)
        // a module's traces are of the scenarios in that module's tree: a screen that went elsewhere left them behind
        val inModule = if (under != null) null else roots.firstNotNullOfOrNull { root -> moduleTraces(root)?.let { pathUnder(it, at) }?.let { root to it } }
        // the directory is found by name in one Unicode form, as a screen is: the two trees are named by different hands
        fun down(from: File, rel: String) = rel.split('/').filter { it.isNotEmpty() }.fold(from.absoluteFile) { dir, name ->
            dir.listFiles { f -> f.isDirectory && Mentions.norm(f.name) == Mentions.norm(name) }?.firstOrNull() ?: File(dir, name)
        }
        val dirs = when {
            inModule != null -> listOf(down(inModule.first, inModule.second))
            under == null -> listOf(at)
            under.isEmpty() -> roots.map { it.absoluteFile }
            else -> listOf(dirOf(under)?.absoluteFile ?: File(scenariosDir.absoluteFile, under))
        }
        // `헤더@타인` is the file of a mode; a state comes after the file's name, whatever is in it
        dirs.firstNotNullOfOrNull { File(it, "$base.md").takeIf(File::isFile) }?.let { return it to null }
        val stem = base.substringBeforeLast('@') + ".md"
        return (dirs.firstNotNullOfOrNull { File(it, stem).takeIf(File::isFile) } ?: File(dirs.first(), stem)) to base.substringAfterLast('@', "").ifEmpty { null }
    }

    /**
     * The traces under a `traces/` that are no scenario's: the scenario was renamed, moved or deleted, and its trace
     * was not. A scenario and its trace are in two trees, so one moves without the other — the scenario then has
     * no trace, and this is where it went.
     */
    fun strayTraces(): List<File> =
        traceDirs.flatMap { d -> d.walkTopDown().filter { it.isFile && it.name.endsWith(TRACE_SUFFIX) && !scenarioOfTrace(it).first.isFile } }
            .sortedBy { it.path }

    /** What a command says of [strayTraces]; null when there are none. */
    fun strayTracesNote(): String? = strayTraces().takeIf { it.isNotEmpty() }?.let { stray ->
        "traces with no scenario at their path — move each with its scenario, or delete it:\n" +
            stray.joinToString("\n") { "  ${traceShown(it)}" }
    }

    /**
     * Every runnable scenario — each `states:` scenario expanded to its variants — paired with
     * its markdown file; a check that is handed over to ([Scenario.handedBy]) is run with the scenarios that do. A file that fails to parse is reported, not thrown, so one authoring
     * mistake cannot take a whole `--all` batch down with it.
     */
    fun scenarioVariants(onError: (File, String) -> Unit = { _, _ -> }): List<Pair<File, Scenario>> =
        scenarios().flatMap { md ->
            // a check handed over to is run inside the run of each scenario that hands over to it — not listed as one
            runCatching { load(md).takeIf { it.handedBy.isEmpty() }?.variants().orEmpty().map { md to it } }
                .getOrElse { onError(md, it.message ?: it.toString()); emptyList() }
        }

    /** Warning if this binary does not satisfy the config's `agentVersion` requirement. */
    fun versionWarning(): String? {
        val spec = config.agentVersion ?: return null
        val min = spec.removePrefix(">=").trim()
        if (compareVersions(AGENT_VERSION, min) < 0)
            return "warning: config requires agentVersion $spec but this is $AGENT_VERSION"
        return null
    }

    companion object {
        const val TRACE_SUFFIX = ".trace.json"

        /** A module's scenario tree, under its `src/` — the name its test suite would have ([roots]). */
        const val MODULE_DIR = "simulTest"

        /** In a module's tree, the directory its traces are under: beside its screens, and never one of them. */
        const val MODULE_TRACES = "traces"

        /** How many directories down from the app's root a module is looked for (`feature/my` is two). */
        private const val MODULE_DEPTH = 4

        /** A screen's way in, in its directory (see [load]). */
        const val ENTRY_FILE = "_entry.md"

        /** The stem of a way in's file name: `_entry.md`, and `_entry@타인.md` for one mode's. */
        const val ENTRY_STEM = "_entry"

        /** [file] is a screen's way in: `_entry.md`, or one mode's `_entry@<mode>.md`. */
        fun isEntry(file: File): Boolean = isEntryStem(file.name.removeSuffix(".md")) && file.name.endsWith(".md")

        /** `_entry` or `_entry@<mode>` — a way in's file name without `.md`, which is what a result calls it. */
        fun isEntryStem(stem: String): Boolean = stem == ENTRY_STEM || stem.startsWith("$ENTRY_STEM${Modes.SEP}")

        /** What an unnamed way in is called in logs and summaries: `Edit profile entry`, and in a mode `Profile visitor entry`. */
        fun entryName(screen: String, mode: String? = null): String = entryName(screen, mode, " entry")

        private fun entryName(screen: String, mode: String?, word: String): String =
            screen.replace('/', ' ').ifEmpty { "root" } + (mode?.let { " $it" } ?: "") + word

        /** [title] is the name an unnamed way in of [screen] was given — today's, or the Korean one that results written before 2026-12 carry. */
        fun isEntryName(title: String, screen: String, mode: String?): Boolean =
            listOf(" entry", " 진입").any { w -> title == entryName(screen, null, w) || title == entryName(screen, mode, w) }

        /** Walk up from [from] looking for a `.simul/` directory. */
        fun find(from: File): SimulProject? {
            var dir: File? = from.absoluteFile
            while (dir != null) {
                if (File(dir, ".simul").isDirectory) return SimulProject(dir)
                dir = dir.parentFile
            }
            return null
        }

        fun compareVersions(a: String, b: String): Int {
            val pa = a.split('.').map { it.toIntOrNull() ?: 0 }
            val pb = b.split('.').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val d = (pa.getOrNull(i) ?: 0) - (pb.getOrNull(i) ?: 0)
                if (d != 0) return d
            }
            return 0
        }
    }
}

/**
 * What a check was handed, put into its text. The check names it (`"$작품"을 찾는다`) and is written before anyone
 * knows what it will be: the particle after the name is the one the name takes, and what is handed may take the
 * other — so a particle that follows the name, closing quote or not, becomes the one the value takes
 * (`"치이카와"를 찾는다`). Only the pairs that turn on the last sound, and only where the particle is a word's end;
 * a value that does not end in Hangul keeps what was written.
 */
internal object Handed {
    private val PAIRS = listOf("으로" to "로", "을" to "를", "이" to "가", "은" to "는", "과" to "와")
    private val PARTICLE = Regex("""^(["”’']?)(으로|로|을|를|이|가|은|는|과|와)(?=\s|$)""")
    private val NAME = Regex("""\$([A-Za-z_][A-Za-z0-9_]*|[\p{L}\p{N}_]+)""")

    /**
     * What a check names for what it is handed, read off its text ([written]) — a `shows:` line hands a value
     * without saying what the check calls it. A name is the letters after `$`; one written without quotes runs
     * into its particle (`$작품은`), so of two that start alike the shorter is the name (`"$작품"`).
     */
    fun named(written: List<String>): List<String> {
        val all = written.flatMap { t -> NAME.findAll(Mentions.norm(t)).map { it.groupValues[1] } }.distinct()
        return all.filter { n -> all.none { it != n && n.startsWith(it) } }
    }

    fun into(text: String, values: Map<String, String>): String {
        if (values.isEmpty() || '$' !in text) return text
        val parts = ModeData.parts(text, values.keys)
        return buildString {
            var i = 0
            while (i < parts.size) {
                val (written, name) = parts[i++]
                if (name == null) { append(written); continue }
                val value = values.getValue(name)
                append(value)
                parts.getOrNull(i)?.takeIf { it.second == null }?.let { append(fit(value, it.first)); i++ }
            }
        }
    }

    /** [rest], the text after a value, with the particle it starts with as [value] takes it. */
    private fun fit(value: String, rest: String): String {
        val m = PARTICLE.find(rest) ?: return rest
        val last = value.lastOrNull()?.takeIf { it in '가'..'힣' } ?: return rest
        val final = (last - '가') % 28
        val (closed, open) = PAIRS.first { m.groupValues[2] == it.first || m.groupValues[2] == it.second }
        // 로 after a vowel and after ㄹ (서울로), 으로 after any other final consonant
        val fits = if (closed == "으로") (if (final == 0 || final == 8) open else closed) else if (final == 0) open else closed
        return m.groupValues[1] + fits + rest.substring(m.range.last + 1)
    }
}

/** [path] as given when absolute, else relative to [base] — how every CLI argument names a file. */
fun resolvePath(base: File, path: String): File = File(path).takeIf { it.isAbsolute } ?: File(base, path)

/**
 * A screen's way in as the runner plays it: open the app as [setup] says, then the [steps] from [trace] —
 * without the model. [precondition] is the account it was recorded in: under another one the labels a step
 * saw are that account's data and are not asked for again.
 */
class ScreenEntry(
    val screen: String,
    val setup: Scenario.Setup,
    val steps: List<String>,
    val precondition: String?,
    val trace: TraceFile?,
    /** The entry's file under `scenarios/`, for the message that says what to record. */
    val file: String,
)
