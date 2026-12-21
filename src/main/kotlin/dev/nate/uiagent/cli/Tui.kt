package dev.nate.uiagent.cli

import dev.nate.uiagent.ago
import dev.nate.uiagent.agent.ScenarioSession
import dev.nate.uiagent.cli.TuiText.bold
import dev.nate.uiagent.cli.TuiText.cyan
import dev.nate.uiagent.cli.TuiText.dim
import dev.nate.uiagent.cli.TuiText.green
import dev.nate.uiagent.cli.TuiText.pad
import dev.nate.uiagent.cli.TuiText.plain
import dev.nate.uiagent.cli.TuiText.red
import dev.nate.uiagent.cli.TuiText.reverseVideo
import dev.nate.uiagent.cli.TuiText.yellow
import dev.nate.uiagent.device.AdbOps
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.DeviceTools
import dev.nate.uiagent.device.syntheticHandle
import dev.nate.uiagent.runProcess
import dev.nate.uiagent.secs
import dev.nate.uiagent.web.DeviceStack
import org.jline.reader.LineReaderBuilder
import org.jline.terminal.Attributes
import org.jline.terminal.Terminal
import org.jline.terminal.TerminalBuilder
import org.jline.utils.InfoCmp
import org.jline.utils.NonBlockingReader
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class Tui(private val project: SimulProject) {

    private val terminal: Terminal = TerminalBuilder.builder().system(true).build()
    private val reader: NonBlockingReader get() = terminal.reader()
    private var cookedAttributes: Attributes? = null
    private var selected = 0
    private var status = collectStatus(project)
    private var items: List<ScenarioStatus> = status.scenarios
    private var message: String? = null
    private var scrollTop = 0
    private var listHeight = 10

    private val lastItem get() = items.lastIndex.coerceAtLeast(0)

    fun run(): Int {
        val cooked = terminal.enterRawMode()
        cookedAttributes = cooked
        enterAltScreen()
        try {
            var paintedSize = NOT_PAINTED
            while (true) {
                val size = terminal.width to terminal.height
                if (size != paintedSize) {
                    render()
                    paintedSize = size
                }
                try {
                    val event = readEvent(LIST_TICK_MS)
                    if (event == Ev.Tick) continue
                    paintedSize = NOT_PAINTED
                    val quit = handle(event)
                    if (quit) return EXIT_OK
                } catch (t: Throwable) {
                    val crashLog = runCatching { writeCrashLog(project.runsDir, "tui", t) }.getOrNull()
                    message = red("crash: ${t.javaClass.simpleName}: ${(t.message ?: "").take(60)}") +
                        (crashLog?.let { dim("  → ${it.name}") } ?: "")
                }
            }
        } finally {
            exitAltScreen()
            terminal.attributes = cooked
            terminal.flush()
        }
    }

    private fun handle(event: Ev): Boolean {
        when (event) {
            Ev.Up -> moveSelection(-1)
            Ev.Down -> moveSelection(+1)
            Ev.PgUp -> moveSelection(-listHeight)
            Ev.PgDn -> moveSelection(+listHeight)
            Ev.Home -> selected = 0
            Ev.End -> selected = lastItem
            is Ev.Wheel -> wheelList(event.down)
            is Ev.Click -> clickList(event.row)
            Ev.Enter -> runSelected(RunMode.REPLAY)
            Ev.Quit -> return true
            is Ev.Char -> when (event.c) {
                'q' -> return true
                'j' -> moveSelection(+1)
                'k' -> moveSelection(-1)
                'r' -> runSelected(RunMode.LLM)
                'v' -> runSelected(RunMode.REPLAY, video = true)
                'x' -> runGroup()
                'a' -> adhocRepl()
                's' -> saveState()
                'o' -> openReport()
                'g' -> refresh()
                else -> {}
            }
            else -> {}
        }
        return false
    }

    private fun moveSelection(by: Int) {
        selected = (selected + by).coerceIn(0, lastItem)
    }

    private sealed interface Row {
        class AreaHeader(val area: String) : Row
        class Item(val index: Int) : Row
    }

    private fun areaLabel(s: ScenarioStatus) = areaOf(s.relPath).ifEmpty { "(root)" }

    private fun rows(): List<Row> = buildList {
        var lastArea: String? = null
        items.forEachIndexed { i, s ->
            val area = areaLabel(s)
            if (area != lastArea) {
                add(Row.AreaHeader(area))
                lastArea = area
            }
            add(Row.Item(i))
        }
    }

    private fun rowOfSelected(rows: List<Row>) = rows.indexOfFirst { it is Row.Item && it.index == selected }

    private fun width() = terminal.width.takeIf { it > 20 } ?: 100
    private fun height() = terminal.height.takeIf { it > 8 } ?: 40

    private fun render() {
        val w = width()
        val f = TuiText.Frame(w, height())
        renderTitle(f, w)
        f.rule()
        renderList(f, w)
        f.rule()
        f.line(detailLine())
        f.line(dim(" states: ") + if (status.states.isEmpty()) dim("(none)")
               else status.states.joinToString("  ") { "${it.name} " + dim("(${it.sizeBytes / 1024 / 1024}MB)") })
        message?.let { f.line(" $it") }
        f.rule()
        val allKeys = keys(
            "↑↓" to "move", "⏎" to "replay", "v" to "replay+video", "r" to "record", "x" to "run group", "a" to "ad-hoc",
            "s" to "save state", "o" to "report", "g" to "refresh", "q" to "quit",
        )
        f.line(if (TuiText.width(allKeys) <= w) allKeys else keys(
            "⏎" to "replay", "v" to "video", "r" to "rec", "x" to "group", "a" to "adhoc", "s" to "state", "o" to "report", "g" to "refresh", "q" to "quit",
        ))
        paint(f)
    }

    private fun renderTitle(f: TuiText.Frame, w: Int) {
        val config = project.config
        val title = bold(" simul") + dim(" · ") + bold(project.appRoot.name)
        val facts = listOf(
            "app: ${config.app ?: "?"}", "display: ${config.display?.let { "on" } ?: "off"}",
            "llm: ${config.llm.url.removePrefix("http://").removePrefix("https://")}${if (config.llm.apiKey != null) " (key)" else ""}",
        )
        val firstFactAlone = dim(facts[0] + " ")
        val leadingFactsThatFit = (facts.size downTo 1).asSequence().map { n -> dim(facts.take(n).joinToString("  ·  ") + " ") }
            .first { TuiText.width(it) + TuiText.width(title) + 2 <= w || it == firstFactAlone }
        f.split(title, leadingFactsThatFit)
    }

    private fun renderList(f: TuiText.Frame, w: Int) {
        val rowsBelowList = ROWS_BELOW_LIST + (if (message != null) 1 else 0)
        val chipWidth = items.maxOfOrNull { TuiText.width(it.precondition?.let { p -> "[$p]" } ?: NO_STATE_CHIP) } ?: 8
        val nameWidth = (items.maxOfOrNull { TuiText.width(name(it)) } ?: 8).coerceIn(8, (w - COLUMNS_BESIDE_NAME - chipWidth).coerceAtLeast(8))
        f.line(dim("    " + pad("SCENARIO", nameWidth) + "  " + pad("STEPS", 6) + pad("TRACE", 9) + pad("LAST RUN", 19) + "STATE"))
        listHeight = f.remaining(after = rowsBelowList)
        if (items.isEmpty()) {
            f.line(dim("  $NO_SCENARIOS"))
            repeat(listHeight - 1) { f.line() }
            return
        }
        val rows = rows()
        keepSelectionVisible(rows)
        val scrollbar = TuiText.scrollbar(rows.size, scrollTop, listHeight)
        for (r in 0 until listHeight) {
            val row = rows.getOrNull(scrollTop + r)
            val isSelected = row is Row.Item && row.index == selected
            val text = when (row) {
                null -> ""
                is Row.AreaHeader -> " " + bold("◆ ${row.area}") + dim(" (${items.count { areaLabel(it) == row.area }})")
                is Row.Item -> scenarioLine(items[row.index], nameWidth).let { if (isSelected) "  ▸ " + plain(it).drop(4) else it }
            }
            val padded = pad(text, w - 1)
            f.line((if (isSelected) reverseVideo(padded) else padded) + scrollbar[r])
        }
    }

    private fun keepSelectionVisible(rows: List<Row>) {
        val selectedRow = rowOfSelected(rows)
        if (selectedRow < scrollTop) scrollTop = selectedRow
        if (selectedRow >= scrollTop + listHeight) scrollTop = selectedRow - listHeight + 1
        scrollTop = scrollTop.coerceIn(0, (rows.size - listHeight).coerceAtLeast(0))
    }

    private fun scenarioLine(s: ScenarioStatus, nameWidth: Int): String {
        val trace = when (s.trace) {
            TraceState.OK -> green("● ok")
            TraceState.STALE -> yellow("● stale")
            TraceState.NONE -> dim("○ none")
        }
        val lastRun = s.lastRun?.let {
            (if (it.passed) green("✓ PASSED") else red("✗ FAILED")) + dim(" " + ago(System.currentTimeMillis() - it.at))
        } ?: dim("never run")
        val stateChip = s.precondition?.let { dim("[$it]") } ?: yellow(NO_STATE_CHIP)
        return "    " + pad(name(s), nameWidth) + "  " + pad("${s.steps}", 6) + pad(trace, 9) + pad(lastRun, 19) + stateChip
    }

    private fun name(s: ScenarioStatus) = s.relPath.substringAfterLast('/').removeSuffix(".md") + (s.state?.let { "@$it" } ?: "")

    private fun detailLine(): String {
        val s = items.getOrNull(selected) ?: return ""
        val parts = mutableListOf(cyan(s.relPath))
        if (s.tags.isNotEmpty()) parts += dim("tags: ") + s.tags.joinToString(", ")
        s.lastRun?.let { parts += dim("last run: ") + "${it.mode}, ${it.durationMs?.let(::secs) ?: "?"}, ${ago(System.currentTimeMillis() - it.at)}" }
        parts += dim("steps: ") + "${s.steps}"
        return " " + parts.joinToString(dim("  ·  "))
    }

    private fun keys(vararg k: Pair<String, String>) =
        " " + k.joinToString("  ") { (key, label) -> bold(key) + dim(" $label") }

    private fun paint(f: TuiText.Frame) {
        terminal.writer().print(f.render())
        terminal.flush()
    }

    private fun wheelList(down: Boolean) {
        val rows = rows()
        scrollTop = (scrollTop + if (down) WHEEL_ROWS else -WHEEL_ROWS).coerceIn(0, (rows.size - listHeight).coerceAtLeast(0))
        val selectedRow = rowOfSelected(rows)
        val draggedIntoView = when {
            selectedRow < scrollTop -> rows.drop(scrollTop).filterIsInstance<Row.Item>().firstOrNull()?.index
            selectedRow >= scrollTop + listHeight -> rows.take(scrollTop + listHeight).filterIsInstance<Row.Item>().lastOrNull()?.index
            else -> null
        }
        draggedIntoView?.let { selected = it }
    }

    private fun clickList(terminalRow: Int) {
        val clicked = rows().getOrNull(scrollTop + (terminalRow - LIST_FIRST_TERMINAL_ROW))
        if (clicked is Row.Item) selected = clicked.index
    }

    private sealed class Ev {
        object Up : Ev(); object Down : Ev(); object PgUp : Ev(); object PgDn : Ev()
        object Home : Ev(); object End : Ev(); object Enter : Ev(); object Esc : Ev()
        object Quit : Ev(); object Tick : Ev(); object None : Ev()
        data class Char(val c: kotlin.Char) : Ev()
        data class Wheel(val down: Boolean) : Ev()
        data class Click(val row: Int) : Ev()
    }

    private fun readEvent(timeoutMs: Long): Ev {
        val c = reader.read(timeoutMs)
        return when (c) {
            NonBlockingReader.READ_EXPIRED -> Ev.Tick
            NonBlockingReader.EOF, CTRL_C -> Ev.Quit
            '\r'.code, '\n'.code -> Ev.Enter
            ESCAPE -> readEscapeSequence()
            else -> Ev.Char(c.toChar())
        }
    }

    private fun readEscapeSequence(): Ev {
        val introducer = reader.read(ESCAPE_SEQUENCE_TIMEOUT_MS)
        if (introducer == 'O'.code) return when (reader.read(ESCAPE_SEQUENCE_TIMEOUT_MS)) {
            'A'.code -> Ev.Up; 'B'.code -> Ev.Down; 'H'.code -> Ev.Home; 'F'.code -> Ev.End; else -> Ev.None
        }
        if (introducer != '['.code) return Ev.Esc
        val params = StringBuilder()
        val finalByte: kotlin.Char
        while (true) {
            val x = reader.read(ESCAPE_SEQUENCE_TIMEOUT_MS)
            if (x < 0) return Ev.None
            if (x.toChar() in '@'..'~') { finalByte = x.toChar(); break }
            params.append(x.toChar())
        }
        val p = params.toString()
        return when (finalByte) {
            'A' -> Ev.Up
            'B' -> Ev.Down
            'H' -> Ev.Home
            'F' -> Ev.End
            '~' -> when (p) { "5" -> Ev.PgUp; "6" -> Ev.PgDn; "1", "7" -> Ev.Home; "4", "8" -> Ev.End; else -> Ev.None }
            'M', 'm' -> sgrMouseEvent(p, pressed = finalByte == 'M')
            else -> Ev.None
        }
    }

    private fun sgrMouseEvent(params: String, pressed: Boolean): Ev {
        if (!params.startsWith("<")) return Ev.None
        val fields = params.drop(1).split(';').mapNotNull { it.toIntOrNull() }
        if (fields.size != 3) return Ev.None
        val (button, _, row) = fields
        return when {
            (button and MOUSE_WHEEL) != 0 -> Ev.Wheel(down = (button and MOUSE_WHEEL_DOWN) == 1)
            pressed && (button and MOUSE_BUTTON_MASK) == MOUSE_LEFT_BUTTON -> Ev.Click(row)
            else -> Ev.None
        }
    }

    private fun refresh() {
        status = collectStatus(project)
        items = status.scenarios
        selected = selected.coerceIn(0, lastItem)
        message = null
    }

    private fun runSelected(mode: RunMode, video: Boolean = false) {
        val s = items.getOrNull(selected) ?: return
        runScenariosWithPanel(listOf(s), mode, s.relPath, video)
    }

    private fun saveState() {
        if (project.config.app == null) { message = red("config.yaml needs `app:` to save state"); return }
        onNormalScreen {
            val lineReader = LineReaderBuilder.builder().terminal(terminal).build()
            val name = runCatching { lineReader.readLine("state name: ").trim() }.getOrDefault("")
            saveAppState(project, name).fold(
                onSuccess = { savedState -> message = green("state '$name' saved (${savedState.length() / 1024}KB)") },
                onFailure = { message = red(it.message ?: "state save failed"); waitForAnyKey() },
            )
        }
        val outcomeOfSave = message
        refresh()
        message = outcomeOfSave
    }

    private fun runGroup() {
        val s = items.getOrNull(selected) ?: return
        val area = areaOf(s.relPath)
        runScenariosWithPanel(items.filter { areaOf(it.relPath) == area }, RunMode.REPLAY, "group: ${areaLabel(s)}")
    }

    private class RunProgress {
        val log: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val index = AtomicInteger(0)
        val current = AtomicReference<Scenario?>(null)
        val done = AtomicBoolean(false)
        val outcomes: MutableList<ScenarioOutcome> = Collections.synchronizedList(mutableListOf())
        val videos: MutableList<File> = Collections.synchronizedList(mutableListOf())
    }

    private fun runScenariosWithPanel(targets: List<ScenarioStatus>, mode: RunMode, title: String, video: Boolean = false) {
        if (targets.isEmpty()) return
        DeviceTools.missingLine()?.let { message = red(it); return }
        val ops = AdbOps(statesDir = project.statesDir)
        project.config.app?.let { ops.notInstalled(it) }?.let { message = red(it.lineSequence().first()); return }
        val progress = RunProgress()

        val worker = Thread {
            try {
                BatchSession(project, ops, progress.log::add).use { batch ->
                    batch.pin()
                    targets.forEachIndexed { i, target ->
                        progress.index.set(i)
                        val md = project.fileAt(target.relPath)
                        val scenario = project.load(md).variant(target.state)
                        progress.current.set(scenario)
                        val result = batch.run(md, scenario, mode, project.config.llm, video, progress.log::add)
                        progress.outcomes.add(result.outcome)
                        result.result?.video?.let { progress.videos.add(it.file) }
                    }
                }
                if (mode == RunMode.LLM) TraceScripts.afterRecording(project, progress.log::add)
            } finally {
                progress.done.set(true)
            }
        }
        worker.isDaemon = true
        worker.start()

        val panel = RunPanel(title, mode, targets.size, System.currentTimeMillis(), video)
        while (true) {
            val current = progress.current.get()
            val finished = progress.done.get()
            panel.render(
                progress.index.get(), current?.name.orEmpty(), current?.description.orEmpty(),
                synchronized(progress.log) { progress.log.toList() }, synchronized(progress.outcomes) { progress.outcomes.toList() },
                running = !finished,
            )
            when (val event = readEvent(PANEL_TICK_MS)) {
                Ev.Up -> panel.scroll(-1)
                Ev.Down -> panel.scroll(+1)
                is Ev.Wheel -> panel.scroll(if (event.down) WHEEL_ROWS else -WHEEL_ROWS)
                Ev.PgUp -> panel.scroll(-panel.bodyHeight)
                Ev.PgDn -> panel.scroll(+panel.bodyHeight)
                Ev.Home -> panel.toTop()
                Ev.End -> panel.follow = true
                is Ev.Char -> when (event.c) {
                    'k' -> panel.scroll(-1)
                    'j' -> panel.scroll(+1)
                    'G' -> panel.follow = true
                    'q' -> if (finished) break
                }
                Ev.Enter, Ev.Esc, Ev.Quit -> if (finished) break
                else -> {}
            }
        }
        refresh()
        synchronized(progress.videos) { progress.videos.toList() }.takeIf { it.isNotEmpty() }?.let { videos ->
            message = green("video: ") + videos.joinToString("  ") { it.relativeToOrSelf(project.appRoot).path } + dim("  (o opens the report)")
        }
    }

    private inner class RunPanel(val title: String, val mode: RunMode, val total: Int, val startedAt: Long, val recording: Boolean) {
        var follow = true
        var top = 0
        var bodyHeight = 10
        private var rowCount = 0

        private val maxTop get() = (rowCount - bodyHeight).coerceAtLeast(0)

        fun scroll(delta: Int) {
            if (delta < 0) follow = false
            top = (top + delta).coerceIn(0, maxTop)
            if (top >= maxTop) follow = true
        }

        fun toTop() {
            follow = false
            top = 0
        }

        fun render(index: Int, currentName: String, currentDescription: String, log: List<String>, outcomes: List<ScenarioOutcome>, running: Boolean) {
            val w = width()
            val f = TuiText.Frame(w, height())
            val modeLabel = (if (mode == RunMode.LLM) yellow("● REC (llm)") else green("▶ replay")) +
                if (recording) red(" ● rec") else ""
            val passed = outcomes.count { it.passed }
            val skipped = outcomes.count { it.skipped }
            val failed = outcomes.size - passed - skipped
            val tally = listOfNotNull(
                green("✓$passed").takeIf { passed > 0 }, red("✗$failed").takeIf { failed > 0 }, yellow("⊘$skipped").takeIf { skipped > 0 },
            ).joinToString(" ")
            val elapsedSec = (System.currentTimeMillis() - startedAt) / 1000
            f.split(
                bold(" $title"),
                "$modeLabel  " + dim("${(index + 1).coerceAtMost(total)}/$total") + (if (tally.isNotEmpty()) "  $tally" else "") +
                    dim("  %d:%02d ".format(elapsedSec / 60, elapsedSec % 60)),
            )
            f.rule()
            if (currentName.isNotEmpty()) {
                f.line(" " + bold(currentName) + if (running) dim("  …") else "")
                if (currentDescription.isNotEmpty()) TuiText.wrap(currentDescription, w - 4).take(2).forEach { f.line(dim("   $it")) }
                f.line()
            }
            bodyHeight = f.remaining(after = ROWS_BELOW_LOG)
            val rows = log.flatMap { styledRows(it, w - 2) }
            rowCount = rows.size
            top = if (follow) maxTop else top.coerceIn(0, maxTop)
            val scrollbar = TuiText.scrollbar(rowCount, top, bodyHeight)
            for (r in 0 until bodyHeight) f.line(pad(rows.getOrNull(top + r) ?: "", w - 1) + scrollbar[r])
            f.rule()
            val rowsBelowView = rowCount - (top + bodyHeight).coerceAtMost(rowCount)
            val scrollHint = if (!follow) yellow(" ↓$rowsBelowView more") + dim(" (End follows)  ") else ""
            f.line(
                if (running) scrollHint + dim("running…  ") + keys("↑↓/wheel" to "scroll", "PgUp/PgDn" to "page")
                else scrollHint + bold(" done ") + dim("— $passed/${outcomes.size} passed  ") + keys("q/⏎" to "back to list", "↑↓/wheel" to "scroll"),
            )
            paint(f)
        }
    }

    private fun styledRows(line: String, cols: Int): List<String> {
        val t = line.trimStart()
        val verdictOfStep = STEP_VERDICT.find(t)?.groupValues?.get(1)
        val style: (String) -> String = when {
            line.startsWith("──") || t.startsWith("setup") || t.startsWith("observing") -> TuiText::dim
            t.startsWith("warning") -> TuiText::yellow
            t.startsWith("llm ") || t.startsWith("video:") -> TuiText::cyan
            t.startsWith("CRASH") || t.startsWith("FAILED") || verdictOfStep == "FAILED" -> TuiText::red
            t.startsWith("PASSED") || verdictOfStep == "PASSED" || t.startsWith("trace ") -> TuiText::green
            t.startsWith("SKIPPED") || verdictOfStep == "SKIPPED" -> TuiText::yellow
            else -> { s -> s }
        }
        return TuiText.wrap(line, cols, indent = 6).mapIndexed { i, piece ->
            if (i == 0 && STEP_HEAD.containsMatchIn(piece)) STEP_HEAD.replace(piece) { cyan(bold(it.value)) }
            else style(piece)
        }
    }

    private fun openReport() {
        val s = items.getOrNull(selected) ?: return
        val dir = ReportDirs.latest(project.runsDir, s.name)
        message = if (dir == null) dim("no report for ${s.name}")
        else { runCatching { runProcess(listOf("open", dir.path)) }; dim("opened ${dir.name}") }
    }

    private fun adhocRepl() {
        project.config.llm.keyProblem()?.let { message = red(it); return }
        DeviceTools.missingLine()?.let { message = red(it); return }
        onNormalScreen { adhocLoop() }
    }

    private fun adhocLoop() {
        val config = project.config
        DeviceStack(config.app, scrollLimit = config.scrollLimit).use { stack ->
            val controller = stack.controller
            val session = ScenarioSession(config.llm.client(), controller, config.maxTurns, model = config.llm.llmModel(), appContext = config.context, thinking = config.llm.thinking)
            val lineReader = LineReaderBuilder.builder().terminal(terminal).build()
            println("ad-hoc — natural-language commands against the live device. :labels = current screen, :q = back")
            var observed = false
            while (true) {
                val line = runCatching { lineReader.readLine("simul> ") }.getOrNull()?.trim() ?: break
                when {
                    line.isEmpty() -> {}
                    line == ":q" -> break
                    line == ":labels" -> printLabels(controller)
                    else -> {
                        val initialLayout = if (observed) null else { println("observing…"); controller.fullLayout() }
                        observed = true
                        val verdict = session.runStep(line, initialLayout)
                        println((if (verdict.passed) green("PASSED") else red("FAILED")) + ": ${verdict.reason}")
                    }
                }
            }
        }
    }

    private fun printLabels(controller: DeviceController) {
        if (controller.currentElements.isEmpty()) {
            println("observing…")
            controller.fullLayout()
        }
        controller.currentElements.forEach { e ->
            val kind = if (e.interactions.isNotEmpty()) e.interactions.joinToString(",") else "label"
            val state = if (e.state.isNotEmpty()) " [${e.state.joinToString(",")}]" else ""
            println("  ${pad(e.label ?: syntheticHandle(e), 48)} ${e.resourceId?.let { "#$it " } ?: ""}($kind)$state")
        }
    }

    private fun enterAltScreen() {
        terminal.puts(InfoCmp.Capability.enter_ca_mode)
        terminal.puts(InfoCmp.Capability.cursor_invisible)
        terminal.writer().print(ENABLE_SGR_MOUSE_REPORTING)
        terminal.flush()
    }

    private fun exitAltScreen() {
        terminal.writer().print(DISABLE_SGR_MOUSE_REPORTING)
        terminal.puts(InfoCmp.Capability.cursor_normal)
        terminal.puts(InfoCmp.Capability.exit_ca_mode)
        terminal.flush()
    }

    private fun onNormalScreen(body: () -> Unit) {
        exitAltScreen()
        cookedAttributes?.let { terminal.attributes = it }
        try {
            body()
        } finally {
            terminal.enterRawMode()
            enterAltScreen()
        }
    }

    private fun waitForAnyKey() {
        terminal.writer().print(dim("\n[press any key to return]"))
        terminal.flush()
        terminal.enterRawMode()
        terminal.reader().read()
    }

    private companion object {
        val NOT_PAINTED = 0 to 0
        const val LIST_TICK_MS = 300L
        const val PANEL_TICK_MS = 120L
        const val ESCAPE_SEQUENCE_TIMEOUT_MS = 60L
        const val WHEEL_ROWS = 3

        const val LIST_FIRST_TERMINAL_ROW = 4
        const val ROWS_BELOW_LIST = 5
        const val ROWS_BELOW_LOG = 2
        const val COLUMNS_BESIDE_NAME = 42
        const val NO_STATE_CHIP = "[state?]"

        const val CTRL_C = 3
        const val ESCAPE = 27
        const val MOUSE_WHEEL = 64
        const val MOUSE_WHEEL_DOWN = 1
        const val MOUSE_BUTTON_MASK = 3
        const val MOUSE_LEFT_BUTTON = 0
        const val ENABLE_SGR_MOUSE_REPORTING = "\u001B[?1000h\u001B[?1006h"
        const val DISABLE_SGR_MOUSE_REPORTING = "\u001B[?1006l\u001B[?1000l"

        val STEP_HEAD = Regex("^(\\s*step \\d+/\\d+:)")
        val STEP_VERDICT = Regex("^step \\d+: (FAILED|PASSED|SKIPPED)")
    }
}
