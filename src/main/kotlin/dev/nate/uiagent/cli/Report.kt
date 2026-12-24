package dev.nate.uiagent.cli

import dev.nate.uiagent.agent.LlmStats
import dev.nate.uiagent.device.AdbOps
import dev.nate.uiagent.device.DeviceTools
import dev.nate.uiagent.humanDuration
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

private const val DEFAULT_TITLE = "simul report"
private const val SCENARIO_SUFFIX = ".md"
private const val LLM_MODE = "llm"

private enum class ReportFormat {
    MD, SLACK, JUNIT, HTML;

    companion object {
        fun of(name: String?): ReportFormat? = entries.firstOrNull { it.name.lowercase() == name }
    }
}

private class ReportOptions {
    var format: ReportFormat? = null
    var title: String? = null
    var out: String? = null
    var runs: String? = null
    var check = false
    val links = mutableListOf<Pair<String, String>>()
    val summaryFiles = mutableListOf<String>()

    fun parse(args: List<String>) {
        val arguments = Arguments(args)
        while (true) {
            when (val arg = arguments.next() ?: break) {
                "--format" -> format = ReportFormat.of(arguments.next()) ?: fail("invalid --format (use md|slack|junit|html)")
                "--title" -> title = arguments.valueOf(arg)
                "--out" -> out = arguments.valueOf(arg, needs = "a path")
                "--runs" -> runs = arguments.valueOf(arg, needs = "a directory")
                "--check" -> check = true
                "--link" -> links += linkOf(arguments.valueOf(arg, needs = "Name=URL"))
                else -> if (arg.startsWith("--")) fail("unknown option $arg") else summaryFiles += arg
            }
        }
    }

    private fun linkOf(nameAndUrl: String): Pair<String, String> {
        val separator = nameAndUrl.indexOf('=')
        if (separator <= 0) fail("--link needs Name=URL, got '$nameAndUrl'")
        return nameAndUrl.substring(0, separator) to nameAndUrl.substring(separator + 1)
    }
}

internal fun reportCommand(args: List<String>, cwd: File): Int = exitCodeOf {
    if (args.isEmpty()) return recordReplayAndReport(cwd, scenarios = emptyList(), record = true)
    args.firstOrNull(::looksQuotedByGit)?.let {
        fail("$it looks like a path quoted by git (core.quotePath) — list paths with `git -c core.quotePath=false …` and pass them unquoted, one argument each")
    }
    val pathsOnly = args.none { it.startsWith("--") }
    if (pathsOnly && args.any { it.endsWith(SCENARIO_SUFFIX) }) {
        if (!args.all { it.endsWith(SCENARIO_SUFFIX) }) fail("`simul report <scenario.md>...` takes scenario files only (no summary.json, no trace — traces alone are replayed without recording)")
        return recordReplayAndReport(cwd, scenarios = args, record = true)
    }
    if (pathsOnly && args.any { it.endsWith(SimulProject.TRACE_SUFFIX) }) {
        if (!args.all { it.endsWith(SimulProject.TRACE_SUFFIX) }) fail("`simul report <trace.json>...` takes trace files only (no summary.json)")
        return recordReplayAndReport(cwd, scenarios = args, record = false)
    }

    val options = ReportOptions().apply { parse(args) }
    options.runs?.let { return runsReport(cwd, resolvePath(cwd, it).absoluteFile, options) }
    if (options.format == ReportFormat.HTML) fail("--format html is the report of a runs directory: simul report --runs runs/<date> --out report.html")
    if (options.summaryFiles.isEmpty()) fail("nothing to report: `simul report` alone replays the traces and writes the HTML; or give summary.json files / --runs <dir>")

    val summaries = options.summaryFiles.map { path ->
        val file = resolvePath(cwd, path)
        if (!file.isFile) fail("summary not found: $path")
        runCatching { RunSummaryJson.read(file) }.getOrElse { fail("cannot parse $path: ${it.message}") }
    }
    val report = PipelineReport.build(options.title ?: DEFAULT_TITLE, summaries, options.links)
    val outFile = options.out?.let { resolvePath(cwd, it).absoluteFile }
    val text = when (options.format ?: ReportFormat.MD) {
        ReportFormat.MD -> renderMarkdown(report)
        ReportFormat.SLACK -> renderSlack(report)
        else -> renderJunit(report)
    }
    if (outFile != null) {
        outFile.parentFile?.mkdirs()
        outFile.writeText(text)
        System.err.println("report: ${outFile.relativeToOrSelf(cwd.absoluteFile).path} — ${report.headline()}")
    } else {
        print(text)
    }
    if (options.check && report.overall == Severity.FAIL) EXIT_FAILED else EXIT_OK
}

private fun looksQuotedByGit(arg: String): Boolean = arg.length > 1 && arg.startsWith('"') && arg.endsWith('"')

private fun recordReplayAndReport(cwd: File, scenarios: List<String>, record: Boolean): Int {
    val project = projectFrom(cwd)
    TraceScripts.beforeARun(project, ::println)
    val askedOfEachTree = pathsOfEachTree(project, cwd, scenarios)
    if (askedOfEachTree.isEmpty()) fail("no scenarios to report — they are read from `<module>/src/${Form.TOUCH.moduleDir}/` and `<module>/src/${Form.TV.moduleDir}/`")
    DeviceTools.missing()?.let { fail(it) }
    val serials = try {
        Devices.forRun(project.config.app)
    } catch (e: IllegalStateException) {
        fail(e.message ?: "no device")
    }
    val formsAttached = serials.map { formOf(AdbOps(statesDir = project.statesDir, serial = it)) }.toSet()
    val (reported, leftOut) = askedOfEachTree.entries.partition { (tree, _) -> tree.form in formsAttached }
    for ((tree, _) in leftOut) println("${tree.form.reportName}: not run — no ${tree.form.device} is attached, and no report is written for it")
    if (reported.isEmpty()) return EXIT_ERROR
    val exitCodes = reported.map { (tree, asked) ->
        if (reported.size > 1) println("══ ${tree.form.reportName}: the scenarios of a ${tree.form.device} ══")
        reportOfOneForm(tree, cwd, asked, record).also { if (reported.size > 1) println() }
    }
    return exitCodes.firstOrNull { it != EXIT_OK } ?: EXIT_OK
}

private fun reportOfOneForm(tree: SimulProject, cwd: File, scenarios: List<String>, record: Boolean): Int {
    val dir = tree.reportDir
    dir.deleteRecursively()
    dir.mkdirs()
    val scope = scenarios.ifEmpty { listOf("--all") }
    val what = if (scenarios.isEmpty()) "every scenario" else scenarios.joinToString(", ")
    fun exitCodeOfPhase(name: String, args: List<String>): Int = runCatching { runCommand(scope + args, cwd, only = tree.form) }.getOrElse { e ->
        System.err.println("error: the $name run died: $e")
        e.printStackTrace()
        EXIT_FAILED
    }
    val recordExit = if (!record) EXIT_OK else {
        println("── record: $what with the LLM ──")
        exitCodeOfPhase("record", listOf("--mode", "llm", "--video", "--summary", File(dir, "record.json").path, "--label", "record", "--runs", File(dir, Site.RECORD_DIR).path))
            .also { println() }
    }
    println(if (record) "── replay: what was just recorded, no LLM ──" else "── replay: $what as recorded, no LLM ──")
    val replayExit = exitCodeOfPhase("replay", listOf("--mode", "replay", "--video", "--runs", dir.path))
    val index = File(dir, "index.html")
    if (!index.isFile) return if (replayExit == EXIT_OK) err("no report written under ${dir.relativeToOrSelf(cwd)}") else replayExit
    println()
    val triesOutNamedScenarios = record && scenarios.isNotEmpty()
    val pages = if (!triesOutNamedScenarios) listOf(index)
                else Site.load(dir).results.map { SitePages.pageFile(dir, it) }.filter { it.isFile }.ifEmpty { listOf(index) }
    pages.forEach { println("open ${it.relativeToOrSelf(cwd).path}") }
    return if (recordExit != EXIT_OK || replayExit != EXIT_OK) EXIT_FAILED else EXIT_OK
}

private fun runsReport(cwd: File, runsDir: File, options: ReportOptions): Int {
    if (!runsDir.isDirectory) fail("runs directory not found: $runsDir")
    if ((options.format ?: ReportFormat.HTML) != ReportFormat.HTML) fail("--runs produces the HTML report only (drop --format)")
    val outDir = options.out?.let { resolvePath(cwd, it).absoluteFile } ?: runsDir
    val appName = options.title
    val built = SitePages.build(runsDir, outDir, SitePages.Options(appName = appName, text = SimulProject.find(cwd)?.config?.reportText ?: ReportText.En))
    System.err.println("report: ${built.index.relativeToOrSelf(cwd.absoluteFile).path} (${built.pages.size} pages) — ${built.counts()}")
    return if (options.check && (built.failed > 0 || built.notRestored > 0)) EXIT_FAILED else EXIT_OK
}

enum class Severity { OK, FAIL }

enum class VerdictKind(val emoji: String, val severity: Severity, val title: String, val advice: String) {
    CRASH("💥", Severity.FAIL, "harness crash", "the runner died — see the crash log; not an app verdict"),
    REGRESSION("❌", Severity.FAIL, "regression suspected",
        "the agent could not complete the scenario on today's app — inspect the record screenshots/agent.jsonl before touching the scenario; the committed trace was left untouched"),
    TRACE_FLAKE("⚠️", Severity.FAIL, "fresh trace does not replay",
        "recorded fine but the replay of that recording failed — evidence is non-deterministic (dynamic label?) or the app is unstable"),
    FAIL("❌", Severity.FAIL, "failed", "replay broke — screen diverged from the committed trace: app regression or a legitimate change needing re-record"),
    NOT_RESTORED("❌", Severity.FAIL, "not restored after a kill",
        "the way in replayed, but killed in the background and reopened the app was not back on this screen — see the screen's restore page"),
    SKIPPED("⏭", Severity.OK, "skipped", "nothing ran"),
    STABLE("✅", Severity.OK, "stable", ""),
    PASS("✅", Severity.OK, "passed", ""),
}

enum class Role { RECORD, VERIFY, OTHER }

data class Phase(val label: String, val mode: String, val role: Role, val summary: RunSummary) {
    val heading get() = "$label (${if (mode == LLM_MODE) "llm" else "replay"})"
}

data class ScenarioRow(
    val path: String,
    val outcomes: List<ScenarioOutcome?>,
    val verdict: VerdictKind,
)

class PipelineReport(
    val title: String,
    val phases: List<Phase>,
    val rows: List<ScenarioRow>,
    val links: List<Pair<String, String>>,
) {
    val overall: Severity = rows.maxOfOrNull { it.verdict.severity } ?: Severity.OK
    val attention: List<ScenarioRow> = rows.filter { it.verdict.severity != Severity.OK }.sortedBy { it.verdict }
    private val verdictCounts: Map<VerdictKind, Int> = rows.groupingBy { it.verdict }.eachCount()

    fun envParts(withStart: Boolean = true): List<String> = listOfNotNull(
        phases.firstNotNullOfOrNull { it.summary.appVersionName }?.let { "app $it" },
        phases.firstNotNullOfOrNull { it.summary.device }?.let { "device $it" },
        phases.firstNotNullOfOrNull { it.summary.agentVersion.ifEmpty { null } }?.let { "simul $it" },
        phases.firstNotNullOfOrNull { it.summary.androidCli }?.let { "android CLI $it" },
        phases.firstNotNullOfOrNull { it.summary.startedAt.ifEmpty { null } }?.takeIf { withStart }?.let { "started $it" },
    )

    fun llmUsageLines(): List<String> = phases.mapNotNull { phase ->
        val scenarios = phase.summary.scenarios
        val llm = LlmStats.sum(scenarios.map { it.llm }) ?: return@mapNotNull null
        val wall = scenarios.sumOf { it.durationMs }
        val tokens = if (!llm.tokensReported) ""
            else " · prompt ${LlmStats.tokens(llm.promptTokens)} tok (peak ${LlmStats.tokens(llm.peakPromptTokens)}) · completion ${LlmStats.tokens(llm.completionTokens)} tok"
        "${phase.heading}: model ${humanDuration(llm.durationMs)} of ${humanDuration(wall)} wall · ${llm.calls} calls$tokens"
    }

    fun countsLine(): String = buildString {
        append("${rows.size} scenario${if (rows.size == 1) "" else "s"}")
        VerdictKind.entries.sortedByDescending { it.severity }.forEach { kind ->
            verdictCounts[kind]?.let { append(" · ${kind.emoji} $it ${kind.title}") }
        }
    }

    fun headline(): String = when (overall) {
        Severity.FAIL -> "${attention.size} failing"
        Severity.OK -> "all ${rows.size} stable"
    }

    val overallEmoji get() = when (overall) { Severity.FAIL -> "❌"; Severity.OK -> "✅" }

    companion object {
        fun build(title: String, summaries: List<RunSummary>, links: List<Pair<String, String>> = emptyList()): PipelineReport {
            val phases = assignRoles(summaries)
            val pathsAsFirstSeen = phases.flatMap { phase -> phase.summary.scenarios.map { it.path } }.distinct()
            val rows = pathsAsFirstSeen.map { path ->
                val outcomes = phases.map { phase -> phase.summary.scenarios.firstOrNull { it.path == path } }
                ScenarioRow(path, outcomes, judge(phases, outcomes))
            }
            return PipelineReport(title, phases, rows, links)
        }

        private fun assignRoles(summaries: List<RunSummary>): List<Phase> {
            val recordIndex = summaries.indexOfFirst { it.mode == LLM_MODE }
            val firstReplayAfterRecord = if (recordIndex < 0) -1
                else (recordIndex + 1 until summaries.size).firstOrNull { summaries[it].mode != LLM_MODE } ?: -1
            val timesLabelSeen = mutableMapOf<String, Int>()
            return summaries.mapIndexed { i, summary ->
                val role = when (i) {
                    recordIndex -> Role.RECORD
                    firstReplayAfterRecord -> Role.VERIFY
                    else -> Role.OTHER
                }
                val occurrence = (timesLabelSeen[summary.label] ?: 0) + 1
                timesLabelSeen[summary.label] = occurrence
                val columnLabel = if (occurrence == 1) summary.label else "${summary.label}#$occurrence"
                Phase(columnLabel, summary.mode, role, summary)
            }
        }

        private fun judge(phases: List<Phase>, outcomes: List<ScenarioOutcome?>): VerdictKind {
            fun outcomeIn(role: Role) = phases.indices.firstOrNull { phases[it].role == role }?.let { outcomes[it] }
            val present = outcomes.filterNotNull()
            if (present.any { it.crashed }) return VerdictKind.CRASH
            if (present.all { it.skipped }) return VerdictKind.SKIPPED

            val passOrFail = when {
                present.any { it.failed } -> VerdictKind.FAIL
                present.any { it.screenDidNotComeBack } -> VerdictKind.NOT_RESTORED
                else -> VerdictKind.PASS
            }
            val record = outcomeIn(Role.RECORD) ?: return passOrFail
            val verify = outcomeIn(Role.VERIFY)
            return when {
                record.failed -> VerdictKind.REGRESSION
                record.skipped -> passOrFail
                verify?.failed == true -> VerdictKind.TRACE_FLAKE
                present.any { it.screenDidNotComeBack } -> VerdictKind.NOT_RESTORED
                else -> VerdictKind.STABLE
            }
        }
    }
}

fun cell(o: ScenarioOutcome?): String = when {
    o == null -> "–"
    o.screenDidNotComeBack -> "✅ ${humanDuration(o.durationMs)} · ❌ not restored"
    o.passed -> "✅ ${humanDuration(o.durationMs)}"
    o.crashed -> "💥 crash"
    o.skipped -> "⏭ ${o.reason ?: "skipped"}"
    else -> "❌ " + (o.failedStep?.let { f -> if (f.isSetup) "setup" else "step ${f.index}" } ?: "failed")
}

private fun failureLine(o: ScenarioOutcome): String? = when {
    o.failed -> o.failedStep?.let { f ->
        val where = if (f.isSetup) "setup" else "step ${f.index} `${f.text}`"
        "$where — ${f.reason ?: "failed"}"
    } ?: "failed"
    o.crashed -> "crash — ${o.reason ?: ""}".trim()
    o.screenDidNotComeBack -> "after a kill — ${o.restore?.reason ?: "the screen did not come back"}"
    else -> null
}

fun renderMarkdown(r: PipelineReport): String = buildString {
    appendLine("## ${r.overallEmoji} ${r.title}")
    appendLine()
    appendLine("**${r.countsLine()}**")
    val env = r.envParts()
    if (env.isNotEmpty()) appendLine("<sub>${env.joinToString(" · ")}</sub>")
    if (r.links.isNotEmpty()) {
        appendLine()
        appendLine(r.links.joinToString(" · ") { (name, url) -> "[$name]($url)" })
    }
    appendLine()
    appendLine("| Scenario | " + r.phases.joinToString(" | ") { it.heading } + " | Verdict |")
    appendLine("|---|" + r.phases.joinToString("") { "---|" } + "---|")
    for (row in r.rows) {
        appendLine("| `${row.path}` | " + row.outcomes.joinToString(" | ") { cell(it) } +
            " | ${row.verdict.emoji} ${row.verdict.title} |")
    }
    r.llmUsageLines().forEach { appendLine(); appendLine("<sub>$it</sub>") }
    appendScenariosToRewrite(r)
    appendNeedsAttention(r)
}

private fun StringBuilder.appendScenariosToRewrite(r: PipelineReport) {
    val unverifiableStepsByPath = r.rows.mapNotNull { row ->
        row.outcomes.filterNotNull().maxOfOrNull { it.unverifiableSteps }?.takeIf { it > 0 }?.let { row.path to it }
    }
    if (unverifiableStepsByPath.isEmpty()) return
    appendLine()
    appendLine("### Scenarios to rewrite")
    appendLine("A step asks what the screen does not say, so it was neither passed nor failed — it checks nothing as written.")
    for ((path, steps) in unverifiableStepsByPath) appendLine("- `$path` — $steps step${if (steps == 1) "" else "s"} unverifiable")
}

private fun StringBuilder.appendNeedsAttention(r: PipelineReport) {
    if (r.attention.isEmpty()) return
    appendLine()
    appendLine("### Needs attention")
    for (row in r.attention) {
        appendLine()
        appendLine("#### ${row.verdict.emoji} `${row.path}` — ${row.verdict.title}")
        if (row.verdict.advice.isNotEmpty()) appendLine(row.verdict.advice)
        for ((i, o) in row.outcomes.withIndex()) {
            if (o == null) continue
            val line = failureLine(o) ?: continue
            appendLine("- **${r.phases[i].label}** $line")
            o.failedStep?.screenshot?.let { appendLine("  - screenshot: `$it`") }
            o.failedStep?.screen?.takeIf { it.isNotEmpty() }?.let { appendLine("  - on screen: " + it.joinToString(" · ") { label -> "`$label`" }) }
            o.reportDir?.let { appendLine("  - report: `$it`") }
            o.video?.let { appendLine("  - video: `$it`") }
        }
        row.outcomes.filterNotNull().firstOrNull { it.traceUpdated }?.let {
            appendLine("- trace updated by **${r.phases[row.outcomes.indexOf(it)].label}** — see the diff of its trace, `${traceRelPath(it.path)}`")
        }
    }
}

private fun slackEscape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private const val SLACK_NAMES_PER_KIND = 8
private const val SLACK_SECTION_TEXT_LIMIT = 2900
private const val SLACK_HEADER_TEXT_LIMIT = 150

fun renderSlack(r: PipelineReport): String {
    val blocks = mutableListOf<JsonObject>()
    fun section(mrkdwn: String) = buildJsonObject {
        put("type", "section")
        put("text", buildJsonObject { put("type", "mrkdwn"); put("text", mrkdwn.take(SLACK_SECTION_TEXT_LIMIT)) })
    }
    blocks += buildJsonObject {
        put("type", "header")
        put("text", buildJsonObject { put("type", "plain_text"); put("text", "${r.overallEmoji} ${r.title} — ${r.headline()}".take(SLACK_HEADER_TEXT_LIMIT)) })
    }
    val env = r.envParts(withStart = false)
    blocks += section("*${slackEscape(r.countsLine())}*" + (if (env.isEmpty()) "" else "\n_${slackEscape(env.joinToString(" · "))}_") +
        r.llmUsageLines().joinToString("") { "\n_${slackEscape(it)}_" })
    val attentionByKind = r.attention.groupBy { it.verdict }
    if (attentionByKind.isNotEmpty()) {
        blocks += section(attentionByKind.entries.joinToString("\n") { (kind, rows) ->
            val names = rows.take(SLACK_NAMES_PER_KIND).joinToString(", ") { "`${slackEscape(it.path)}`" }
            val more = rows.size - SLACK_NAMES_PER_KIND
            "${kind.emoji} ${kind.title}: $names" + (if (more > 0) " +$more more" else "")
        })
    }
    if (r.links.isNotEmpty()) {
        blocks += buildJsonObject {
            put("type", "context")
            put("elements", buildJsonArray {
                r.links.forEach { (name, url) ->
                    add(buildJsonObject { put("type", "mrkdwn"); put("text", "<$url|${slackEscape(name)}>") })
                }
            })
        }
    }
    val payload = buildJsonObject {
        put("text", "${r.overallEmoji} ${r.title}: ${r.headline()} — ${r.countsLine()}")
        put("blocks", buildJsonArray { blocks.forEach { add(it) } })
    }
    return payload.toString() + "\n"
}

internal fun escapeHtml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

fun renderJunit(r: PipelineReport): String = buildString {
    appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
    appendLine("""<testsuites name="${escapeHtml(r.title)}">""")
    for ((i, phase) in r.phases.withIndex()) {
        val outcomes = r.rows.mapNotNull { it.outcomes[i] }
        val failures = outcomes.count { it.failed || it.crashed || it.screenDidNotComeBack }
        val skipped = outcomes.count { it.skipped }
        appendLine("""  <testsuite name="${escapeHtml(phase.heading)}" tests="${outcomes.size}" failures="$failures" errors="0" skipped="$skipped" time="${phase.summary.durationMs / 1000.0}">""")
        for (o in outcomes) {
            append("""    <testcase classname="${escapeHtml(phase.label)}" name="${escapeHtml(o.path)}" time="${o.durationMs / 1000.0}"""")
            when {
                o.passed && !o.screenDidNotComeBack -> appendLine("/>")
                o.skipped -> appendLine("><skipped message=\"${escapeHtml(o.reason ?: "")}\"/></testcase>")
                else -> {
                    val message = failureLine(o) ?: o.status
                    appendLine(">")
                    appendLine("      <failure message=\"${escapeHtml(message.take(200))}\">${escapeHtml(message)}${o.reportDir?.let { "\nreport: $it" } ?: ""}</failure>")
                    appendLine("    </testcase>")
                }
            }
        }
        appendLine("  </testsuite>")
    }
    appendLine("</testsuites>")
}
