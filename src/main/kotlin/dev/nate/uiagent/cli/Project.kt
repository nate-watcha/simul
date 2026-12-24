package dev.nate.uiagent.cli

import dev.nate.uiagent.device.DevicePins
import java.io.File
import java.util.Properties

private val buildInfo = Properties().apply {
    SimulProject::class.java.getResourceAsStream("/simul/build.properties")?.use(::load)
        ?: throw IllegalStateException("packaging error: /simul/build.properties missing")
}

val AGENT_VERSION: String = buildInfo.getProperty("version")

val AGENT_COMMIT: String = buildInfo.getProperty("commit", "")

fun versionLine(version: String = AGENT_VERSION, commit: String = AGENT_COMMIT): String =
    "simul $version" + if (commit.isEmpty()) "" else " ($commit)"

enum class Form(val moduleDir: String, val shownUnder: String, val device: String, val reportName: String) {
    TOUCH("simulTest", "", "phone or tablet", "mobile"),
    TV("simulTestTv", "TV/", "TV", "tv"),
}

class SimulProject(val appRoot: File, val form: Form = Form.TOUCH) {
    val dir = File(appRoot, PROJECT_DIR)
    val reportDir = File(appRoot, "$REPORTS_DIR/${form.reportName}")
    val runsDir = File(appRoot, "$REPORTS_DIR/runs/${form.reportName}")
    val statesDir = File(dir, "states")
    val config: SimulConfig = SimulConfig.load(File(dir, "config.yaml")).on(form)

    val onTv: SimulProject by lazy { if (form == Form.TV) this else SimulProject(appRoot, Form.TV) }

    val ofEveryForm: List<SimulProject> get() = listOf(this, onTv).distinct()

    fun owns(file: File): Boolean = roots.any { pathUnder(it, file) != null }

    fun shown(relPath: String): String = form.shownUnder + relPath

    fun inThisTree(pathAsShownOrAsWritten: String): String = pathAsShownOrAsWritten.removePrefix(form.shownUnder)

    private class ScenarioTrees(val roots: List<File>, val topScreenDirs: Map<String, File>)

    private val trees: ScenarioTrees by lazy { findTrees() }

    val roots: List<File> get() = trees.roots

    private fun findTrees(): ScenarioTrees {
        refuseScenariosInProjectDir()
        val roots = moduleTrees()
        val topLevel = LinkedHashMap<String, File>()
        for (root in roots) for (f in root.listFiles { f -> f.isDirectory || f.extension == "md" }.orEmpty().sortedBy { it.name }) {
            if (f.isDirectory && (isTracesDirOf(root, f) || holdsNoScenario(f))) continue
            val other = topLevel.put(Mentions.norm(f.name), f) ?: continue
            throw Misplaced("'${f.name}' is in two places: ${other.parentFile.relativeTo(appRoot).path}/ and ${root.relativeTo(appRoot).path}/ — a screen is in one, with everything under it")
        }
        return ScenarioTrees(roots, topLevel.filterValues { it.isDirectory })
    }

    private fun isTracesDirOf(root: File, dir: File): Boolean = dir.absoluteFile == moduleTraces(root).absoluteFile

    private fun holdsNoScenario(dir: File): Boolean = dir.walkTopDown().none(::isMarkdownFile)

    private fun refuseScenariosInProjectDir() {
        val scenariosDir = File(dir, "scenarios")
        if (holdsNoScenario(scenariosDir)) return
        throw ScenariosInProjectDir("${scenariosDir.relativeTo(appRoot).path}/ still holds scenarios, and scenarios are not read from there any more — " +
            "move each screen to the module that has its code, `<module>/src/${form.moduleDir}/<screen>/` (the app module for what no one module owns), " +
            "and its traces to `<module>/src/${form.moduleDir}/$MODULE_TRACES/<screen>/`")
    }

    open class Misplaced(message: String) : IllegalArgumentException(message)

    class ScenariosInProjectDir(message: String) : Misplaced(message)

    private fun moduleTrees(): List<File> {
        val found = mutableListOf<File>()
        fun look(dir: File, depth: Int) {
            for (d in dir.listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }) {
                when {
                    d.name.startsWith(".") || d.name == "build" || d.name == "node_modules" -> continue
                    d.name == "src" -> File(d, form.moduleDir).takeIf { it.isDirectory }?.let { found += it }
                    depth < MODULE_SEARCH_DEPTH -> look(d, depth + 1)
                }
            }
        }
        look(appRoot, 1)
        return found
    }

    private val oneDirOfTraces: File? = config.traces.dir?.let { resolvePath(appRoot, it) }

    private fun moduleTraces(root: File): File {
        val allTraces = oneDirOfTraces ?: return File(root, MODULE_TRACES)
        val module = root.absoluteFile.parentFile.parentFile.relativeTo(appRoot.absoluteFile).invariantSeparatorsPath
        return File(allTraces, listOf(module, root.name).filter { it.isNotEmpty() }.joinToString("/"))
    }

    private fun rootOf(file: File): File = roots.firstOrNull { pathUnder(it, file) != null } ?: appRoot

    fun relOf(file: File): String =
        roots.firstNotNullOfOrNull { pathUnder(it, file) } ?: sourceOf(file)

    fun fileAt(rel: String): File {
        roots.map { File(it, rel) }.firstOrNull { it.exists() }?.let { return it }
        val treeOfItsScreen = trees.topScreenDirs[Mentions.norm(rel.substringBefore('/'))]?.parentFile
        return File(treeOfItsScreen ?: roots.firstOrNull() ?: File(appRoot, "app/src/${form.moduleDir}"), rel)
    }

    fun sourceOf(file: File): String = file.absoluteFile.relativeToOrSelf(appRoot.absoluteFile).invariantSeparatorsPath

    private val traceDirs: List<File> get() = roots.map(::moduleTraces)

    fun traceAt(rel: String): File? = traceDirs.map { File(it, rel) }.firstOrNull { it.isFile }
        ?: oneDirOfTraces?.let { File(it, rel) }?.takeIf { it.isFile && traceDirs.any { ofThisForm -> pathUnder(ofThisForm, it) != null } }

    fun traceShown(trace: File): String = sourceOf(trace)

    fun scenarios(): List<File> =
        roots.flatMap { root ->
            val traces = moduleTraces(root).absoluteFile
            root.walkTopDown().onEnter { it.absoluteFile != traces }.filter { isMarkdownFile(it) && it.name != ScreenMd.FILE }
        }
            .sortedWith(compareBy({ relOf(it.parentFile) }, { !isEntry(it) }, { it.name }))

    fun screenOf(md: File): String = Mentions.norm(areaOf(relOf(md)))

    fun entryFileOf(md: File): File? {
        if (isEntry(md) || screenOf(md).isEmpty()) return null
        return entryFileIn(md.absoluteFile.parentFile, modeOf(md))
    }

    private fun dirsUpToTree(from: File): Sequence<File> {
        val tree = rootOf(from).absoluteFile
        return generateSequence(from.absoluteFile) { it.parentFile }.takeWhile { it != tree }
    }

    private fun entryFileIn(dir: File, mode: String?): File? {
        for (d in dirsUpToTree(dir)) {
            val forEveryMode = File(d, ENTRY_FILE).takeIf { it.isFile }
            val byMode = modeEntriesIn(d)
            if (forEveryMode == null && byMode.isEmpty()) continue
            val screen = screenOfDir(d)
            if (mode != null) return byMode[mode] ?: forEveryMode
                ?: throw IllegalArgumentException("'$screen' has no way in for the mode '$mode' (${byMode.values.joinToString(", ") { it.name }}) — a scenario of that mode cannot be under it")
            return forEveryMode ?: modesOf(screen).firstNotNullOfOrNull { byMode[it] } ?: byMode.values.first()
        }
        return null
    }

    private fun modeEntriesIn(dir: File): Map<String, File> =
        dir.listFiles { f -> f.isFile && f.name != ENTRY_FILE && isEntry(f) }.orEmpty().sortedBy { it.name }
            .associateBy { entry ->
                val mode = requireNotNull(Modes.of(entry.nameWithoutExtension)) { "${relOf(entry)}: `@` in a way in's name is followed by a mode of its screen — `$ENTRY_STEM@<mode>.md`" }
                Mentions.norm(mode)
            }

    private fun screenOfDir(dir: File): String = Mentions.norm(relOf(dir))

    private fun screenAndAbove(screen: String): Sequence<String> =
        generateSequence(Mentions.norm(screen).ifEmpty { null }) { at -> at.substringBeforeLast('/', "").ifEmpty { null } }

    private fun nearestLayoutWithModes(screen: String): ScreenLayout? =
        screenAndAbove(screen).firstNotNullOfOrNull { at -> layoutOf(at)?.takeIf { it.modes.isNotEmpty() } }

    fun modesOf(screen: String): List<String> = nearestLayoutWithModes(screen)?.modes.orEmpty()

    fun modeDataOf(screen: String): Map<String, Map<String, String>> = nearestLayoutWithModes(screen)?.data.orEmpty()

    private fun valueNamesOf(modeData: Map<String, Map<String, String>>): Set<String> = modeData.values.firstOrNull()?.keys.orEmpty()

    fun modeOf(md: File): String? {
        val mode = Modes.of(md.nameWithoutExtension)?.let(Mentions::norm) ?: return null
        val modes = modesOf(screenOf(md))
        val where = relOf(md)
        require(modes.isNotEmpty()) { "$where: `@$mode` in a file's name is a mode of its screen — no ${ScreenMd.FILE} at or above it has a `modes:` line" }
        require(mode in modes) { "$where: `@$mode` is not a mode of its screen (modes: ${modes.joinToString(", ")})" }
        return mode
    }

    private fun onlyModeOfPlace(md: File): String? {
        for (d in dirsUpToTree(md.absoluteFile.parentFile)) {
            val byMode = modeEntriesIn(d)
            if (File(d, ENTRY_FILE).isFile) return null
            if (byMode.isNotEmpty()) return byMode.keys.singleOrNull()
        }
        return null
    }

    fun entryKeyOf(entry: File): String = Modes.key(screenOf(entry), Modes.of(entry.nameWithoutExtension)?.let(Mentions::norm))

    fun screens(): List<String> = scenarios().map(::screenOf).filter { it.isNotEmpty() }
        .flatMap { path -> path.split('/').let { seg -> seg.indices.map { i -> seg.subList(0, i + 1).joinToString("/") } } }.distinct()

    fun layoutOf(screen: String): ScreenLayout? {
        val dir = dirOf(screen) ?: return null
        val file = File(dir, ScreenMd.FILE).takeIf { it.isFile } ?: return null
        val where = relOf(file)
        val layout = ScreenMd.parse(file.readText(), where) ?: return null
        val dirsUnder = dir.listFiles { f -> f.isDirectory }?.map { Mentions.norm(it.name) }.orEmpty().toSet()
        val missing = layout.names.toSet() - dirsUnder
        if (missing.isNotEmpty()) {
            val scenarioFilesUnder = dir.listFiles(::isMarkdownFile)?.map { Mentions.norm(it.nameWithoutExtension) }.orEmpty().toSet()
            val partsThatAreFiles = (missing intersect scenarioFilesUnder).takeIf { it.isNotEmpty() }
            val hint = partsThatAreFiles
                ?.let { " — ${it.joinToString(", ") { n -> "$n.md" }} is a scenario: a part is a directory, put it in one (${it.first()}/…)" } ?: ""
            throw IllegalArgumentException("$where: parts ${missing.joinToString(", ")} — a part or a tab is a directory under this screen's (there: ${dirsUnder.joinToString(", ").ifEmpty { "none" }})$hint")
        }
        return layout
    }

    fun isATabOfItsScreen(md: File): Boolean {
        val place = screenOf(md)
        val screenItIsIn = place.substringBeforeLast('/', "").ifEmpty { return false }
        return place.substringAfterLast('/') in layoutOf(screenItIsIn)?.tabs.orEmpty()
    }

    fun layoutsFor(screen: String): Map<String, ScreenLayout> =
        screenAndAbove(screen).mapNotNull { at -> layoutOf(at)?.let { at to it } }.toMap()

    private fun childDirNamed(dir: File, name: String): File? =
        dir.listFiles { f -> f.isDirectory && Mentions.norm(f.name) == Mentions.norm(name) }?.firstOrNull()

    private fun dirOf(screen: String): File? {
        val names = screen.split('/')
        return names.drop(1).fold(trees.topScreenDirs[Mentions.norm(names.first())]) { dir, name -> dir?.let { childDirNamed(it, name) } }
    }

    fun load(md: File): Scenario {
        require(md.name != ScreenMd.FILE) { "${ScreenMd.FILE} says what a screen is made of — it is not a scenario and is not run" }
        refuseLayoutNamingNoDirectory(md)
        val mode = modeOf(md)
        val modeData = modeDataOf(screenOf(md))
        val modeValueNames = valueNamesOf(modeData)
        val parsed = withHandedChecks(md, withMentions(ScenarioMd.parse(md, modeValueNames)))
        if (isEntry(md)) return entryLoaded(md, parsed, mode, modeData)

        val scenario = parsed.copy(mode = mode ?: onlyModeOfPlace(md))
        givers()[keyOf(md)]?.let { handedBy -> return scenario.copy(handedBy = handedBy.map { relOf(it.host) }.distinct()) }
        val entryKey = scenario.setup?.entry ?: if (opensAppItself(scenario)) null else entryFileOf(md)?.let(::entryKeyOf)
        val usedModeValues = scenario.written.flatMap { ModeData.used(it, modeValueNames) }.distinct()
        if (usedModeValues.isEmpty()) return startedFrom(scenario, entryKey)
        return withModeValues(md, scenario, entryKey, modeData, usedModeValues)
    }

    private fun opensAppItself(scenario: Scenario): Boolean = scenario.setup?.deeplink != null || scenario.setup?.launch == true

    private fun withModeValues(md: File, scenario: Scenario, entryKey: String?, modeData: Map<String, Map<String, String>>, used: List<String>): Scenario {
        val name = "scenario '${scenario.name}'"
        val own = scenario.setup
        val shared = scenario.values.keys intersect valueNamesOf(modeData)
        require(shared.isEmpty()) { "$name: ${shared.joinToString(", ") { "\$$it" }} is a value of its screen's modes (${ScreenMd.FILE}) — its `values:` cannot name it too" }
        val modeNamedByEntry = own?.entry?.takeIf { dirOf(it) == null }?.let(Modes::modeOf)
        val itsOneMode = scenario.mode ?: modeNamedByEntry
        if (itsOneMode != null) {
            val started = startedFrom(scenario, entryKey)
            val values = modeData[itsOneMode]
                ?: throw IllegalArgumentException("$name: setup.entry '${own?.entry}' — '$itsOneMode' is not a mode of its screen (modes: ${modeData.keys.joinToString(", ")})")
            return started.filled(values.filterKeys { it in used })
        }

        val written = used.joinToString(", ") { "\$$it" }
        require(scenario.states.isEmpty()) { "$name: it names $written, so it runs once in each mode — `states:` would run each of those again; write the states as files of their own" }
        require(!opensAppItself(scenario)) { "$name: it names $written, so it runs once in each mode, from that mode's way in — it cannot open the app itself (setup.deeplink, setup.launch)" }
        val dir = md.absoluteFile.parentFile
        val inModes = modeData.map { (mode, values) ->
            val entryKeyInMode = own?.entry?.let { entryKeyIn(mode, it) } ?: entryFileIn(dir, mode)?.let(::entryKeyOf)
                ?: throw IllegalArgumentException("$name: it names $written, so it runs once in each mode — its screen has no way in ($ENTRY_STEM@$mode.md) to start the mode '$mode' from")
            val started = startedFrom(scenario, entryKeyInMode)
            val sections = scenario.sections.map { section ->
                section.open?.entry?.let { section.copy(open = section.open.copy(entry = entryKeyIn(mode, it))) } ?: section
            }
            Scenario.InMode(mode, values.filterKeys { it in used }, started.entryKey, started.setup, sections)
        }
        return startedFrom(scenario, entryKey).copy(runsPerMode = inModes)
    }

    private fun refuseLayoutNamingNoDirectory(md: File) {
        layoutsFor(screenOf(md))
    }

    private fun entryLoaded(md: File, parsed: Scenario, mode: String?, modeData: Map<String, Map<String, String>>): Scenario {
        val entry = parsed.copy(mode = mode).also(::checkEntry).filled(mode?.let(modeData::get).orEmpty())
        val unnamed = entry.name == Modes.base(md.nameWithoutExtension)
        return if (unnamed) entry.copy(name = entryName(screenOf(md), mode)) else entry
    }

    private fun keyOf(md: File): String = Mentions.norm(relOf(md))

    class Giver(val host: File, val section: String)

    private data class FileStamp(val path: String, val lastModified: Long, val length: Long)

    private class GiversRead(val stamps: List<FileStamp>, val givers: Map<String, List<Giver>>)

    private var giversRead: GiversRead? = null

    fun givers(): Map<String, List<Giver>> {
        val files = scenarios().filterNot(::isEntry)
        val stamps = files.map { FileStamp(it.path, it.lastModified(), it.length()) }
        giversRead?.takeIf { it.stamps == stamps }?.let { return it.givers }
        val found = LinkedHashMap<String, MutableList<Giver>>()
        for (file in files) {
            val mayHandOver = file.readLines().any { it.startsWith("@") || it.trim() == Scenario.Hand.BLOCK }
            if (!mayHandOver) continue
            val scenario = runCatching { ScenarioMd.parse(file, valueNamesOf(modeDataOf(screenOf(file)))) }.getOrNull() ?: continue
            for (section in scenario.sections) for (hand in section.hands) {
                val check = scenarioFile(hand.ref) ?: continue
                found.getOrPut(keyOf(check)) { mutableListOf() } += Giver(file, section.title)
            }
        }
        return found.also { giversRead = GiversRead(stamps, it) }
    }

    private class HandedCheck(val section: Scenario.Section, val steps: List<Scenario.StepDef>)

    private fun withHandedChecks(md: File, host: Scenario): Scenario {
        if (host.sections.none { it.hands.isNotEmpty() }) return host
        val name = "scenario '${host.name}'"
        val steps = mutableListOf<Scenario.StepDef>()
        val sections = mutableListOf<Scenario.Section>()
        for (section in host.sections) {
            sections += section.copy(first = steps.size)
            steps += host.stepDefs.subList(section.first, section.first + section.size)
            for (hand in section.hands) {
                val where = "$name: section '${section.title}'"
                val line = hand.written
                val checkFile = scenarioFile(hand.ref)
                    ?: throw IllegalArgumentException("$where: `$line` — there is no scenario '${hand.ref}.md' (a path from the screen's name). Under a section's steps, `${Scenario.Hand.BLOCK}` and indented under it `Screen/…/file: value` hand over to a check of another screen")
                require(checkFile.absoluteFile != md.absoluteFile) { "$where: `$line` hands over to the scenario itself" }
                val check = handedCheck(checkFile, hand, "$where: `$line`")
                sections += check.section.copy(first = steps.size)
                steps += check.steps
            }
        }
        val titles = sections.map { it.title }
        require(titles.distinct().size == titles.size) { "$name: it hands over to one check twice, or a section is called as a check's file is (${titles.joinToString(", ")})" }
        return host.copy(stepDefs = steps, steps = steps.map { it.render(null) }, sections = sections)
    }

    private fun handedCheck(file: File, hand: Scenario.Hand, where: String): HandedCheck {
        require(!isEntry(file)) { "$where — a way in ($ENTRY_FILE) is not a check" }
        val modeValueNames = valueNamesOf(modeDataOf(screenOf(file)))
        val check = withMentions(ScenarioMd.parse(file, modeValueNames))
        val its = "'${hand.ref}.md'"
        require(check.sections.isEmpty() && check.ensure == null) { "$where — $its is one check, started at its place: it takes no `##` sections and no `setup: ensure`" }
        require(check.states.isEmpty() && check.values.isEmpty()) { "$where — $its is handed what it looks for: it takes no `states:` or `values:` of its own" }
        require(check.setup?.launch != true && check.setup?.clearData != true) { "$where — $its is run in the account the change was made in, at its place: drop setup.launch/clearData" }
        val modeUsed = check.written.flatMap { ModeData.used(it, modeValueNames) }.distinct()
        require(modeUsed.isEmpty()) { "$where — $its names a value of its screen's modes (${modeUsed.joinToString(", ") { "\$$it" }}); what it looks for is what it is handed" }
        val values = valuesHanded(hand, check, where, its)
        val open = whereCheckOpens(file, check, where, its)
        fun fill(text: String) = Handed.into(text, values)
        val titleInHost = keyOf(file).removeSuffix(".md")
        val section = Scenario.Section(
            titleInHost, fill(check.description), 0, check.stepDefs.size, open = open,
            mentions = (listOf(screenOf(file)) + check.mentions).distinct(), checkFile = relOf(file), given = values,
        )
        return HandedCheck(section, check.stepDefs.map { it.mapText(::fill) })
    }

    private fun valuesHanded(hand: Scenario.Hand, check: Scenario, where: String, its: String): Map<String, String> {
        val values = hand.value?.let { value ->
            val named = Handed.named(check.written)
            require(named.isNotEmpty()) { "$where — $its names nothing (`\$name`) for what it is handed to go in" }
            require(named.size == 1) { "$where — $its names ${named.joinToString(", ") { "\$$it" }}: a check is handed one thing, and names it once" }
            mapOf(named.single() to value)
        } ?: hand.values
        if (values.isEmpty()) {
            val named = Handed.named(check.written)
            require(named.isEmpty()) { "$where — $its names ${named.joinToString(", ") { "\$$it" }} and is handed nothing: write what it is to look for after the path, `${hand.ref}: value`" }
        }
        val unused = values.keys.filter { n -> check.written.none { n in ModeData.used(it, listOf(n)) } }
        require(unused.isEmpty()) { "$where — $its names no ${unused.joinToString(", ") { "\$$it" }}" }
        return values
    }

    private fun whereCheckOpens(file: File, check: Scenario, where: String, its: String): Scenario.Open {
        val setup = check.setup
        if (setup?.deeplink != null) return Scenario.Open(deeplink = setup.deeplink, appState = setup.appState)
        val entryKey = setup?.entry ?: entryFileOf(file)?.let(::entryKeyOf)
            ?: throw IllegalArgumentException("$where — the place of $its has no way in ($ENTRY_FILE at or above it) to open it at")
        return Scenario.Open(entry = entryKey, appState = setup?.appState)
    }

    private fun scenarioFile(ref: String): File? {
        val parts = ref.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val dirs = if (parts.size == 1) roots else listOfNotNull(dirOf(parts.dropLast(1).joinToString("/")))
        return dirs.firstNotNullOfOrNull { dir ->
            dir.listFiles { f -> isMarkdownFile(f) && Mentions.norm(f.nameWithoutExtension) == Mentions.norm(parts.last()) }?.firstOrNull()
        }
    }

    private fun startedFrom(scenario: Scenario, entryKey: String?): Scenario {
        if (entryKey == null) return scenario
        val own = scenario.setup
        val entry = entryOf(entryKey) ?: throw IllegalArgumentException("scenario '${scenario.name}': setup.entry '$entryKey' — that screen has no $ENTRY_FILE, nor has a screen above it")
        val hasOwnAccount = own?.appState != null || own?.clearData == true || scenario.states.isNotEmpty()
        return scenario.copy(
            entryKey = entry.key,
            setup = Scenario.Setup(
                deeplink = entry.setup.deeplink, launch = entry.setup.launch,
                clearData = if (hasOwnAccount) own?.clearData == true else entry.setup.clearData,
                appState = if (hasOwnAccount) own?.appState else entry.setup.appState,
                device = own?.device?.takeIf { it != DevicePins.NONE } ?: entry.setup.device,
            ),
        )
    }

    private fun entryKeyIn(mode: String, entryKey: String): String {
        val dir = dirOf(entryKey) ?: return entryKey
        if (mode !in modesOf(entryKey)) return entryKey
        val hasEntryForMode = runCatching { entryFileIn(dir, mode) }.getOrNull() != null
        return if (hasEntryForMode) Modes.key(Mentions.norm(entryKey), mode) else entryKey
    }

    private fun withMentions(scenario: Scenario): Scenario {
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

    fun entryOf(screen: String): ScreenEntry? {
        val dirOfWholeKey = dirOf(screen)
        val dir = dirOfWholeKey ?: dirOf(Modes.screenOf(screen)) ?: return null
        val mode = if (dirOfWholeKey != null) null else Modes.modeOf(screen)?.let(Mentions::norm)
        val md = entryFileIn(dir, mode) ?: return null
        val entry = load(md)
        val trace = traceFileFor(md).takeIf { it.isFile }?.let { runCatching { TraceJson.read(it) }.getOrNull() }
        return ScreenEntry(entryKeyOf(md), entry.setup!!, entry.steps, entry.precondition, trace, relOf(md))
    }

    fun traceFileFor(md: File, run: String? = null): File {
        val name = md.nameWithoutExtension + (run?.let { "@$it" } ?: "") + TRACE_SUFFIX
        val scenarioDir = md.absoluteFile.parentFile
        return roots.firstNotNullOfOrNull { root -> pathUnder(root, scenarioDir)?.let { File(File(moduleTraces(root), it), name) } }
            ?: File(md.parentFile, name)
    }

    fun traceFileFor(md: File, scenario: Scenario): File = traceFileFor(md, scenario.run)

    fun keepTrace(md: File, scenario: Scenario, trace: TraceFile): File {
        val to = traceFileFor(md, scenario.run)
        to.parentFile.mkdirs()
        TraceJson.write(trace, to)
        return to
    }

    private fun pathUnder(base: File, file: File): String? =
        file.absoluteFile.relativeToOrNull(base.absoluteFile)?.invariantSeparatorsPath?.takeUnless { it == ".." || it.startsWith("../") }

    fun traceState(md: File, scenario: Scenario): TraceState = TraceState.of(scenario, traceFileFor(md, scenario))

    fun scenarioOfTrace(trace: File): Pair<File, String?> {
        val stem = trace.name.removeSuffix(TRACE_SUFFIX)
        val traceDir = trace.absoluteFile.parentFile
        val scenarioDir = roots.firstNotNullOfOrNull { root -> pathUnder(moduleTraces(root), traceDir)?.let { dirAt(root, it) } } ?: traceDir
        File(scenarioDir, "$stem.md").takeIf(File::isFile)?.let { fileNamedAsWholeStem -> return fileNamedAsWholeStem to null }
        val run = stem.substringAfterLast('@', "").ifEmpty { null }
        return File(scenarioDir, stem.substringBeforeLast('@') + ".md") to run
    }

    private fun dirAt(root: File, path: String): File =
        path.split('/').filter { it.isNotEmpty() }.fold(root.absoluteFile) { dir, name -> childDirNamed(dir, name) ?: File(dir, name) }

    fun strayTraces(): List<File> =
        traceDirs.flatMap { d -> d.walkTopDown().filter { it.isFile && it.name.endsWith(TRACE_SUFFIX) && !scenarioOfTrace(it).first.isFile } }
            .sortedBy { it.path }

    fun strayTracesNote(): String? = strayTraces().takeIf { it.isNotEmpty() }?.let { stray ->
        "traces with no scenario at their path — move each with its scenario, or delete it:\n" +
            stray.joinToString("\n") { "  ${traceShown(it)}" }
    }

    fun scenarioVariants(onError: (File, String) -> Unit = { _, _ -> }): List<Pair<File, Scenario>> =
        scenarios().flatMap { md ->
            runCatching {
                val scenario = load(md)
                val runsOnlyInsideItsGivers = scenario.handedBy.isNotEmpty()
                if (runsOnlyInsideItsGivers) emptyList() else scenario.variants().map { md to it }
            }.getOrElse { onError(md, it.message ?: it.toString()); emptyList() }
        }

    fun versionWarning(): String? {
        val spec = config.agentVersion ?: return null
        val min = spec.removePrefix(">=").trim()
        if (compareVersions(AGENT_VERSION, min) < 0)
            return "warning: config requires agentVersion $spec but this is $AGENT_VERSION"
        return null
    }

    companion object {
        const val TRACE_SUFFIX = ".trace.json"
        const val MODULE_DIR = "simulTest"
        const val MODULE_TRACES = "traces"
        const val ENTRY_FILE = "_entry.md"
        const val ENTRY_STEM = "_entry"

        private const val PROJECT_DIR = ".simul"
        const val REPORTS_DIR = "build/reports/simul"
        private const val MODULE_SEARCH_DEPTH = 4
        private const val ENTRY_NAME_WORD = " entry"
        private const val ENTRY_NAME_WORD_IN_KOREAN_RESULTS = " 진입"

        private fun isMarkdownFile(file: File): Boolean = file.isFile && file.extension == "md"

        fun isEntry(file: File): Boolean = isEntryStem(file.name.removeSuffix(".md")) && file.name.endsWith(".md")

        fun isEntryStem(stem: String): Boolean = stem == ENTRY_STEM || stem.startsWith("$ENTRY_STEM${Modes.SEP}")

        private fun entryName(screen: String, mode: String?, word: String = ENTRY_NAME_WORD): String =
            screen.replace('/', ' ').ifEmpty { "root" } + (mode?.let { " $it" } ?: "") + word

        fun isEntryName(title: String, screen: String, mode: String?): Boolean =
            listOf(ENTRY_NAME_WORD, ENTRY_NAME_WORD_IN_KOREAN_RESULTS).any { word ->
                title == entryName(screen, null, word) || title == entryName(screen, mode, word)
            }

        fun find(from: File): SimulProject? =
            generateSequence(from.absoluteFile) { it.parentFile }
                .firstOrNull { File(it, PROJECT_DIR).isDirectory }
                ?.let(::SimulProject)

        private fun compareVersions(a: String, b: String): Int {
            val partsA = a.split('.').map { it.toIntOrNull() ?: 0 }
            val partsB = b.split('.').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(partsA.size, partsB.size)) {
                val difference = (partsA.getOrNull(i) ?: 0) - (partsB.getOrNull(i) ?: 0)
                if (difference != 0) return difference
            }
            return 0
        }
    }
}

internal object Handed {
    private val PARTICLE_PAIRS = listOf("으로" to "로", "을" to "를", "이" to "가", "은" to "는", "과" to "와")
    private val LEADING_PARTICLE = Regex("""^(["”’']?)(으로|로|을|를|이|가|은|는|과|와)(?=\s|$)""")
    private val VALUE_NAME = Regex("""\$([A-Za-z_][A-Za-z0-9_]*|[\p{L}\p{N}_]+)""")

    private const val FINALS_PER_HANGUL_SYLLABLE = 28
    private const val NO_FINAL_CONSONANT = 0
    private const val FINAL_RIEUL = 8

    fun named(written: List<String>): List<String> {
        val all = written.flatMap { text -> VALUE_NAME.findAll(Mentions.norm(text)).map { it.groupValues[1] } }.distinct()
        return all.filter { name -> all.none { it != name && name.startsWith(it) } }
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
                val textAfterValue = parts.getOrNull(i)?.takeIf { it.second == null } ?: continue
                append(withParticleFor(value, textAfterValue.first))
                i++
            }
        }
    }

    private fun withParticleFor(value: String, rest: String): String {
        val match = LEADING_PARTICLE.find(rest) ?: return rest
        val lastSyllable = value.lastOrNull()?.takeIf { it in '가'..'힣' } ?: return rest
        val (closingQuote, particle) = match.destructured
        val finalConsonant = (lastSyllable - '가') % FINALS_PER_HANGUL_SYLLABLE
        val (afterConsonant, afterVowel) = PARTICLE_PAIRS.first { particle == it.first || particle == it.second }
        val takesVowelForm = finalConsonant == NO_FINAL_CONSONANT || (afterConsonant == "으로" && finalConsonant == FINAL_RIEUL)
        val fitting = if (takesVowelForm) afterVowel else afterConsonant
        return closingQuote + fitting + rest.substring(match.range.last + 1)
    }
}

fun resolvePath(base: File, path: String): File = File(path).takeIf { it.isAbsolute } ?: File(base, path)

class ScreenEntry(
    val key: String,
    val setup: Scenario.Setup,
    val steps: List<String>,
    val precondition: String?,
    val trace: TraceFile?,
    val file: String,
)
