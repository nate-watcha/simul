package dev.nate.uiagent.cli

import dev.nate.uiagent.device.DevicePins
import dev.nate.uiagent.device.GUEST_STATE
import java.io.File
import java.text.Normalizer

internal const val QUOTE_CHARS = "\"“”‘’'"

data class Scenario(
    val name: String,
    val tags: List<String>,
    val setup: Setup?,
    val steps: List<String>,
    val description: String = "",
    val states: List<String> = emptyList(),
    val state: String? = null,
    val stepDefs: List<StepDef> = steps.map { StepDef.parse(it) },
    val title: String? = null,
    val owner: String? = null,
    val values: Map<String, List<String>> = emptyMap(),
    val sections: List<Section> = emptyList(),
    val ensure: Ensure? = null,
    val entryKey: String? = null,
    val mentions: List<String> = emptyList(),
    val mode: String? = null,
    val modeValues: Map<String, String> = emptyMap(),
    val runsPerMode: List<InMode> = emptyList(),
    val perMode: Boolean = false,
    val handedBy: List<String> = emptyList(),
) {
    val precondition: String? get() = setup?.appState ?: if (setup?.clearData == true) GUEST_STATE else null

    fun variants(): List<Scenario> = when {
        runsPerMode.isNotEmpty() -> runsPerMode.map(::forMode)
        states.isEmpty() -> listOf(this)
        else -> states.map(::forState)
    }

    fun variant(run: String?): Scenario = when {
        run == null -> this
        runsPerMode.isNotEmpty() -> forMode(
            runsPerMode.firstOrNull { it.mode == run }
                ?: throw IllegalArgumentException("scenario '$name' runs in no mode '$run' (modes: ${runsPerMode.map { it.mode }})")
        )
        states.isEmpty() -> this
        else -> forState(run)
    }

    val run: String? get() = state ?: mode.takeIf { perMode }

    data class InMode(val mode: String, val data: Map<String, String>, val via: String?, val setup: Setup?, val sections: List<Section>)

    private fun forMode(m: InMode): Scenario = filled(m.data).copy(
        name = "$name@${m.mode}", mode = m.mode, perMode = true, entryKey = m.via, setup = m.setup, sections = m.sections, runsPerMode = emptyList(),
    )

    fun filled(data: Map<String, String>): Scenario = if (data.isEmpty()) this else copy(
        modeValues = data,
        steps = steps.map { ModeData.fill(it, data) },
        stepDefs = stepDefs.map { it.mapText { text -> ModeData.fill(text, data) } },
    )

    val written: List<String> get() = listOf(description) + sections.map { it.description } + stepDefs.flatMap { it.texts }

    private fun forState(state: String): Scenario {
        require(state in states) { "scenario '$name' declares no state '$state' (states: $states)" }
        val base = setup ?: Setup(deeplink = null, launch = false)
        return copy(
            name = "$name@$state",
            state = state,
            steps = stepDefs.map { it.render(state) },
            setup = base.copy(appState = state),
        )
    }

    data class Setup(
        val deeplink: String?,
        val launch: Boolean,
        val clearData: Boolean = false,
        val appState: String? = null,
        val device: DevicePins = DevicePins.NONE,
        val entry: String? = null,
    )

    data class Hand(val ref: String, val value: String? = null, val values: Map<String, String> = emptyMap(), val written: String = ref) {
        companion object {
            const val BLOCK = "shows:"
            private val NAMED_VALUES_LINE = Regex("""^@(.+?)(?:\s*\((.*)\))?\s*$""")
            private val LINE_NAMING_A_VALUE = Regex("""^@\S.*\(\s*[^\s:()]+\s*:.*\)\s*$""")
            private val PATH_VALUE_SEPARATOR = Regex(""":\s+""")

            fun looksLikeHandOver(line: String): Boolean = line.trim() == BLOCK || LINE_NAMING_A_VALUE.matches(line.trim())

            fun parseShowsLine(line: String, where: String): Hand {
                val text = line.trim()
                val shape = "under `$BLOCK` a check is written `Screen/…/file: value`, or the path alone"
                require(!text.startsWith("@")) { "$where: `$text` — $shape (no `@`, no parentheses)" }
                require(!text.endsWith(":")) { "$where: `$text` hands nothing after the `:` — $shape" }
                val separator = PATH_VALUE_SEPARATOR.find(text)
                val ref = (if (separator == null) text else text.substring(0, separator.range.first)).trim().removeSuffix(".md")
                val value = separator?.let { text.substring(it.range.last + 1).trim() }
                require(ref.isNotEmpty()) { "$where: `$text` names no check — $shape" }
                require(value == null || value.none { it in QUOTE_CHARS }) { "$where: `$text` — what is handed is written without quotes" }
                return Hand(ref, value = value, written = text)
            }

            fun parseNamedValuesLine(line: String, where: String): Hand {
                val match = NAMED_VALUES_LINE.matchEntire(line.trim())
                    ?: throw IllegalArgumentException("$where: `$line` — a hand-over is `@Screen/…/file (name: value)`")
                val ref = match.groupValues[1].trim().removeSuffix(".md")
                val values = LinkedHashMap<String, String>()
                for (pair in match.groupValues[2].split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                    val colon = pair.indexOf(':')
                    require(colon > 0 && pair.substring(colon + 1).isNotBlank()) { "$where: `$line` — what is handed over is written `name: value` (got `$pair`)" }
                    val name = pair.substring(0, colon).trim()
                    val value = pair.substring(colon + 1).trim()
                    require(name.none { it.isWhitespace() || it in QUOTE_CHARS + "$@" }) { "$where: `$line` — the name `$name` is one word, without quotes or \$" }
                    require(value.none { it in QUOTE_CHARS }) { "$where: `$line` — the value of `$name` is written without quotes" }
                    require(values.put(name, value) == null) { "$where: `$line` names `$name` twice" }
                }
                return Hand(ref, values = values, written = line.trim())
            }
        }
    }

    data class StepDef(val command: String, val criteria: List<Criterion> = emptyList()) {
        val texts: List<String> get() = listOf(command) + criteria.map { it.text }

        fun mapText(transform: (String) -> String): StepDef =
            copy(command = transform(command), criteria = criteria.map { it.copy(text = transform(it.text)) })

        fun render(state: String?): String {
            val boundToState = if (state == null) emptyList() else criteria.filter { it.state == state }
            val applicable = boundToState.ifEmpty { criteria.filter { it.state == null } }
            return if (applicable.isEmpty()) command
            else command + StepSpec.SEPARATOR + applicable.joinToString("; ") { it.text }
        }

        companion object {
            fun parse(text: String): StepDef {
                val spec = StepSpec.parse(text)
                return StepDef(spec.command, listOfNotNull(spec.criterion?.let { Criterion(null, it) }))
            }
        }
    }

    data class Criterion(val state: String?, val text: String)

    data class Ensure(val state: String, val by: List<String>)

    data class Section(
        val title: String, val description: String, val first: Int, val size: Int, val preparation: Boolean = false,
        val open: Open? = null,
        val mentions: List<String> = emptyList(),
        val hands: List<Hand> = emptyList(),
        val checkFile: String? = null,
        val given: Map<String, String> = emptyMap(),
    ) {
        val steps: IntRange get() = first until first + size

        val looksElsewhere: Boolean get() = open != null || Mentions.has(description)
    }

    data class Open(val deeplink: String? = null, val entry: String? = null, val appState: String? = null) {
        val elsewhere: Boolean get() = deeplink != null || entry != null
    }

    companion object {
        private val STATE_NAME = Regex("[A-Za-z0-9._-]+")
        fun isValidStateName(s: String): Boolean = STATE_NAME.matches(s)

        private val VALUE_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
        fun isValidValueName(s: String): Boolean = VALUE_NAME.matches(s)
    }
}

object ScenarioMd {
    const val PREPARATION = "Preparation"

    private const val SETUP_BLOCK = "setup:"
    private val FILE_SETUP_KEYS = listOf("ensure", "by")
    private val SECTION_SETUP_KEYS = listOf("entry", "deeplink", "appState")

    private val NUMBERED_STEP = Regex("""^\s*\d+[.)]\s+(.+)$""")
    private val SECTION_HEADING = Regex("""^##\s+(\S.*)$""")
    private val INDENTED_KEY_VALUE = Regex("""^\s+([A-Za-z]+):\s*(.*)$""")
    private val INDENTED_LIST_ITEM = Regex("""^\s+-\s+(\S.*)$""")
    private val CRITERION_LINE = Regex("""^\s*::\s*(.*)$""")
    private val STATE_BOUND_CRITERION = Regex("""^([A-Za-z0-9._-]+)\s*(?:→|->)\s*(.*)$""")

    private val REFUSED_PREPARATION_HEADINGS = listOf("준비", "Preparation")
    private val REFUSED_SECTION_SETUP_OUTSIDE_BLOCK = Regex("""^(deeplink|entry|appState):\s*\S.*$""")
    private val REFUSED_BRACKETED_MENTION = Regex("""\[\[([^\[\]]+)]]""")

    fun parse(file: File, screenValueNames: Collection<String> = emptyList()): Scenario = parse(file.readText(), file, screenValueNames)

    fun parse(text: String, file: File? = null, screenValueNames: Collection<String> = emptyList()): Scenario {
        val (front, bodyText) = splitFrontmatter(text)
        val yaml = if (front != null) MiniYaml.parse(front) else emptyMap()
        val name = MiniYaml.string(yaml, "name") ?: file?.nameWithoutExtension?.let(Modes::base) ?: "scenario"
        val states = MiniYaml.list(yaml, "states")
        require(states.distinct().size == states.size) { "scenario '$name': duplicate entries in states: $states" }
        require(states.all(Scenario::isValidStateName)) { "scenario '$name': state names must be [A-Za-z0-9._-]+ (states: $states)" }
        require(yaml["tabs"] == null) { "scenario '$name': a screen's tabs are the bracketed row of `parts:` in its ${ScreenMd.FILE} — `parts: [Top bar, [Home, Activity]]`" }

        val body = BodyReader(name, states).read(bodyText)
        val setup = (yaml["setup"] as? Map<*, *>)?.let { parseSetup(it, name) }
        require(setup?.entry == null || (setup.deeplink == null && !setup.launch)) {
            "scenario '$name': setup takes one of `entry`, `deeplink`, `launch` — `entry: ${setup?.entry}` already says where it starts"
        }
        val setupSelectsAppState = setup?.appState != null || setup?.clearData == true
        require(states.isEmpty() || !setupSelectsAppState) {
            "scenario '$name': `states:` already selects the app state — drop setup.appState/clearData"
        }
        val values = parseValues(yaml["values"], name)
        if (values.isNotEmpty()) {
            val written = body.steps.flatMap { it.texts } + body.description + body.sections.map { it.description }
            val undeclared = written.flatMap(::valueRefs).distinct() - values.keys - screenValueNames.toSet()
            require(undeclared.isEmpty()) {
                "scenario '$name': ${undeclared.joinToString(", ") { "\$$it" }} is not in `values:` (declared: ${values.keys.joinToString(", ")})"
            }
        }
        return Scenario(
            name = name,
            tags = MiniYaml.list(yaml, "tags"),
            title = MiniYaml.string(yaml, "title")?.takeIf { it.isNotBlank() },
            owner = MiniYaml.string(yaml, "owner")?.takeIf { it.isNotBlank() },
            setup = setup,
            steps = body.steps.map { it.render(null) },
            description = body.description,
            states = states,
            stepDefs = body.steps,
            values = values,
            sections = body.sections,
            ensure = body.ensure,
        )
    }

    private fun parseSetup(setup: Map<*, *>, scenario: String): Scenario.Setup {
        fun isTrue(key: String) = (setup[key] as? String)?.equals("true", ignoreCase = true) == true
        return Scenario.Setup(
            deeplink = setup["deeplink"] as? String,
            launch = isTrue("launch"),
            clearData = isTrue("clearData"),
            appState = setup["appState"] as? String,
            device = DevicePins.parse(setup["device"], "scenario '$scenario' setup"),
            entry = (setup["entry"] as? String)?.let(Mentions::norm)?.takeIf { it.isNotEmpty() },
        )
    }

    private fun parseValues(raw: Any?, scenario: String): Map<String, List<String>> {
        if (raw == null) return emptyMap()
        val map = raw as? Map<*, *> ?: throw IllegalArgumentException("scenario '$scenario': `values:` must be `name: [a, b, …]` entries")
        return map.entries.associate { (k, v) ->
            val key = k as String
            require(Scenario.isValidValueName(key)) { "scenario '$scenario': value name '$key' must be [A-Za-z_][A-Za-z0-9_]*" }
            val candidates = (v as? List<*>)?.filterIsInstance<String>()?.distinct() ?: emptyList()
            require(candidates.size >= 2) { "scenario '$scenario': values.$key needs at least two candidates, as `$key: [a, b]`" }
            require(candidates.none { c -> c.any { it in QUOTE_CHARS + "$" } }) { "scenario '$scenario': values.$key candidates cannot contain quotes or \$" }
            key to candidates
        }
    }

    private class Body(val steps: List<Scenario.StepDef>, val description: String, val sections: List<Scenario.Section>, val ensure: Scenario.Ensure? = null)

    private class OpenSection(val title: String, val firstStep: Int) {
        val prose = mutableListOf<String>()
        var setup: MutableMap<String, String>? = null
        val hands = mutableListOf<Scenario.Hand>()
    }

    private interface IndentedBlock {
        fun takes(line: String): Boolean
        fun end() {}
    }

    private class BodyReader(private val name: String, private val states: List<String>) {
        private val steps = mutableListOf<Scenario.StepDef>()
        private val prose = mutableListOf<String>()
        private val sections = mutableListOf<OpenSection>()
        private var ensureBlock: EnsureBlock? = null
        private var blockBeingRead: IndentedBlock? = null

        fun read(body: String): Body {
            body.lines().forEach(::readLine)
            endBlock()
            refuseBracketedMentions()
            val finished = finishedSections()
            val titles = finished.map { it.title }
            require(titles.distinct().size == titles.size) { "scenario '$name': two sections share a title (${titles.joinToString(", ")})" }
            val description = prose.joinToString(" ")
            val ensure = ensureBlock?.let { ensureOf(it, finished) } ?: return Body(steps, description, finished)
            return Body(
                steps = listOf(Scenario.StepDef(ensure.state)) + steps,
                description = description,
                sections = listOf(Scenario.Section(PREPARATION, "", 0, 1, preparation = true)) + finished.map { it.copy(first = it.first + 1) },
                ensure = ensure,
            )
        }

        private fun readLine(line: String) {
            if (blockBeingRead?.takes(line) == true) return
            endBlock()
            val heading = SECTION_HEADING.matchEntire(line)
            val step = NUMBERED_STEP.matchEntire(line)
            val criterion = CRITERION_LINE.matchEntire(line)
            when {
                heading != null -> openSection(heading.groupValues[1].trim())
                step != null -> addStep(step.groupValues[1].trim())
                criterion != null -> attachCriterion(criterion.groupValues[1].trim())
                else -> readText(line.trim())
            }
        }

        private fun endBlock() {
            blockBeingRead?.end()
            blockBeingRead = null
        }

        private fun openSection(title: String) {
            require(sections.isNotEmpty() || steps.isEmpty()) { "scenario '$name': steps ahead of the first `##` section belong to no section — give them a heading" }
            sections += OpenSection(title, firstStep = steps.size)
        }

        private fun addStep(text: String) {
            val spec = StepSpec.parse(text)
            steps += Scenario.StepDef(spec.command)
            spec.criterion?.let(::attachCriterion)
        }

        private fun attachCriterion(raw: String) {
            require(steps.isNotEmpty()) { "scenario '$name': `:: $raw` must follow a numbered step" }
            val criterion = criterionOf(raw) ?: return
            steps[steps.lastIndex] = steps.last().let { it.copy(criteria = it.criteria + criterion) }
        }

        private fun criterionOf(raw: String): Scenario.Criterion? {
            if (raw.isEmpty()) return null
            val bound = STATE_BOUND_CRITERION.matchEntire(raw) ?: return Scenario.Criterion(null, raw)
            val (state, text) = bound.destructured
            require(states.isNotEmpty()) { "scenario '$name': `:: $state →` needs `states:` in the frontmatter" }
            require(state in states) { "scenario '$name': unknown state '$state' in `:: $raw` (states: $states)" }
            return text.trim().takeIf { it.isNotEmpty() }?.let { Scenario.Criterion(state, it) }
        }

        private fun readText(text: String) {
            if (text.isEmpty() || text.startsWith("#")) return
            val section = sections.lastOrNull()
            val underSectionSteps = section != null && steps.size > section.firstStep
            require(text != Scenario.Hand.BLOCK || underSectionSteps) { handOverOutsideSectionSteps(text) }
            when {
                section == null -> readTextOutsideSections(text)
                !underSectionSteps -> readTextAboveSteps(section, text)
                text == Scenario.Hand.BLOCK -> blockBeingRead = ShowsBlock(section)
                text.startsWith("@") -> section.hands += Scenario.Hand.parseNamedValuesLine(text, "scenario '$name': section '${section.title}'")
            }
        }

        private fun handOverOutsideSectionSteps(text: String) =
            "scenario '$name': `$text` hands over to a check of another screen — it goes under the steps of a `##` section, the one that makes the change"

        private fun readTextOutsideSections(text: String) {
            when {
                steps.isNotEmpty() -> require(!Scenario.Hand.looksLikeHandOver(text)) { handOverOutsideSectionSteps(text) }
                text == SETUP_BLOCK -> {
                    require(ensureBlock == null) { "scenario '$name': two `setup:` blocks ahead of the sections" }
                    ensureBlock = EnsureBlock().also { blockBeingRead = it }
                }
                else -> prose += text
            }
        }

        private fun readTextAboveSteps(section: OpenSection, text: String) {
            val firstLineUnderHeading = section.prose.isEmpty() && section.setup == null
            if (firstLineUnderHeading && text == SETUP_BLOCK) {
                val setup = mutableMapOf<String, String>()
                section.setup = setup
                blockBeingRead = SectionSetupBlock(section, setup)
                return
            }
            require(!(firstLineUnderHeading && REFUSED_SECTION_SETUP_OUTSIDE_BLOCK.matches(text))) {
                "scenario '$name': section '${section.title}': `$text` goes in a `setup:` block under the heading — `setup:` and, indented under it, `$text`"
            }
            section.prose += text
        }

        private inner class EnsureBlock : IndentedBlock {
            val entries = mutableMapOf<String, MutableList<String>>()
            private var keyTakingListItems: String? = null

            override fun takes(line: String): Boolean {
                val keyValue = INDENTED_KEY_VALUE.matchEntire(line)
                if (keyValue != null) {
                    val (key, value) = keyValue.destructured
                    require(key in FILE_SETUP_KEYS) { "scenario '$name': the `setup:` block ahead of the sections takes ${FILE_SETUP_KEYS.joinToString(" and ") { "`$it`" }} — `$key` is the frontmatter's" }
                    val values = mutableListOf<String>()
                    require(entries.put(key, values) == null) { "scenario '$name': setup names `$key` twice" }
                    if (value.isNotBlank()) values += value.trim()
                    keyTakingListItems = key.takeIf { value.isBlank() }
                    return true
                }
                val item = INDENTED_LIST_ITEM.matchEntire(line) ?: return false
                val listKey = keyTakingListItems ?: return false
                entries.getValue(listKey) += item.groupValues[1].trim()
                return true
            }
        }

        private inner class SectionSetupBlock(private val section: OpenSection, private val entries: MutableMap<String, String>) : IndentedBlock {
            override fun takes(line: String): Boolean {
                val (key, value) = INDENTED_KEY_VALUE.matchEntire(line)?.destructured ?: return false
                require(key in SECTION_SETUP_KEYS) { "scenario '$name': section '${section.title}' setup takes ${SECTION_SETUP_KEYS.joinToString(", ")} — `$key` is the file's (frontmatter)" }
                require(value.isNotBlank()) { "scenario '$name': section '${section.title}' setup: `$key:` has no value" }
                require(entries.put(key, value.trim()) == null) { "scenario '$name': section '${section.title}' setup names `$key` twice" }
                return true
            }
        }

        private inner class ShowsBlock(private val section: OpenSection) : IndentedBlock {
            private val handsBefore = section.hands.size

            override fun takes(line: String): Boolean {
                val indented = line.isNotBlank() && line.first().isWhitespace()
                if (indented) section.hands += Scenario.Hand.parseShowsLine(line, "scenario '$name': section '${section.title}'")
                return indented
            }

            override fun end() = require(section.hands.size > handsBefore) {
                "scenario '$name': section '${section.title}': `${Scenario.Hand.BLOCK}` is empty — the checks it hands over to go indented under it, `Screen/…/file: value`"
            }
        }

        private fun refuseBracketedMentions() {
            val bracketed = (prose + sections.flatMap { it.prose }).firstNotNullOfOrNull { REFUSED_BRACKETED_MENTION.find(it) } ?: return
            throw IllegalArgumentException("scenario '$name': a mention is written `@${bracketed.groupValues[1].trim()}`, not `${bracketed.value}`")
        }

        private fun finishedSections(): List<Scenario.Section> = sections.mapIndexed { i, section ->
            val size = (sections.getOrNull(i + 1)?.firstStep ?: steps.size) - section.firstStep
            require(size > 0) { "scenario '$name': section '${section.title}' has no steps" }
            require(REFUSED_PREPARATION_HEADINGS.none { it.equals(section.title, ignoreCase = true) }) {
                "scenario '$name': `## ${section.title}` — the state a scenario starts from is not a section: write it in a `setup:` block ahead of the first heading, " +
                    "`ensure:` the state in one sentence and `by:` the step(s) to do when it does not hold"
            }
            val open = section.setup?.let { openOf(section.title, it) }
            Scenario.Section(section.title, section.prose.joinToString(" "), section.firstStep, size, open = open, hands = section.hands.toList())
        }

        private fun openOf(section: String, setup: Map<String, String>): Scenario.Open {
            require(setup.isNotEmpty()) { "scenario '$name': section '$section' setup is empty — ${SECTION_SETUP_KEYS.joinToString(", ")} go indented under it" }
            require(setup["entry"] == null || setup["deeplink"] == null) { "scenario '$name': section '$section' setup takes `entry` or `deeplink`, not both" }
            setup["appState"]?.let { require(Scenario.isValidStateName(it)) { "scenario '$name': section '$section' setup: appState '$it' must be [A-Za-z0-9._-]+" } }
            return Scenario.Open(deeplink = setup["deeplink"], entry = setup["entry"]?.let(Mentions::norm), appState = setup["appState"])
        }

        private fun ensureOf(block: EnsureBlock, sections: List<Scenario.Section>): Scenario.Ensure {
            val state = block.entries["ensure"]?.singleOrNull()
            require(state != null) { "scenario '$name': setup needs `ensure:` — the state the sections start from, in one sentence" }
            val by = block.entries["by"].orEmpty()
            require(by.isNotEmpty()) { "scenario '$name': setup needs `by:` — what to do when `ensure` does not hold: one step after it, or `- ` lines under it" }
            require(sections.isNotEmpty()) { "scenario '$name': `setup: ensure` is the state `##` sections start from — give the steps a heading" }
            return Scenario.Ensure(state, by)
        }
    }

    private fun splitFrontmatter(text: String): Pair<String?, String> {
        val lines = text.lines()
        if (lines.firstOrNull()?.trim() != "---") return null to text
        val end = lines.drop(1).indexOfFirst { it.trim() == "---" }
        if (end < 0) return null to text
        val front = lines.subList(1, end + 1).joinToString("\n")
        val body = lines.subList(end + 2, lines.size).joinToString("\n")
        return front to body
    }
}

object Mentions {
    private val MENTION_AT = Regex("""(?<![\p{L}\p{N}_.@])@(?=\S)""")

    fun has(text: String): Boolean = MENTION_AT.containsMatchIn(text)

    fun parts(text: String, screens: Collection<String>): List<Pair<String, String?>> = buildList {
        val t = norm(text)
        val longestFirst = screens.map(::norm).filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }
        var plainStart = 0
        for (at in MENTION_AT.findAll(t).map { it.range.first }) {
            if (at < plainStart) continue
            val screen = longestFirst.firstOrNull { t.startsWith(it, at + 1) } ?: continue
            if (at > plainStart) add(t.substring(plainStart, at) to null)
            add(screen to screen)
            plainStart = at + 1 + screen.length
        }
        if (plainStart < t.length) add(t.substring(plainStart) to null)
    }

    fun of(text: String, screens: Collection<String>): List<String> = parts(text, screens).mapNotNull { it.second }.distinct()

    fun unknown(text: String, screens: Collection<String>): List<String> {
        val t = norm(text)
        val names = screens.map(::norm).filter { it.isNotEmpty() }
        fun upToWhitespace(from: Int) = t.substring(from).takeWhile { !it.isWhitespace() }
        return MENTION_AT.findAll(t).mapNotNull { mention ->
            val nameStart = mention.range.first + 1
            val screen = names.filter { t.startsWith(it, nameStart) }.maxByOrNull { it.length }
            when {
                screen == null -> upToWhitespace(nameStart)
                t.getOrNull(nameStart + screen.length) == '/' -> screen + upToWhitespace(nameStart + screen.length)
                else -> null
            }
        }.toList()
    }

    // macOS lists file names decomposed (NFD); a name typed in a file is composed (NFC).
    fun norm(name: String): String = Normalizer.normalize(name.trim(), Normalizer.Form.NFC)
}
