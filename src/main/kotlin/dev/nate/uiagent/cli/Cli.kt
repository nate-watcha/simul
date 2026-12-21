package dev.nate.uiagent.cli

import dev.nate.uiagent.device.AdbOps
import java.io.File
import kotlin.system.exitProcess

internal const val EXIT_OK = 0
internal const val EXIT_FAILED = 1
internal const val EXIT_ERROR = 2

internal const val NO_SCENARIOS = "no scenarios — write one under a module's src/simulTest/ (see .claude/skills/simul-scenarios/SKILL.md)"

fun main(argv: Array<String>) {
    exitProcess(cliMain(argv, workingDirectory()))
}

internal fun workingDirectory(): File = File(".").absoluteFile.parentFile

fun cliMain(argv: Array<String>, cwd: File): Int = try {
    dispatch(argv, cwd)
} catch (e: SimulProject.Misplaced) {
    err(e.message ?: "the scenario trees cannot be read")
}

private fun dispatch(argv: Array<String>, cwd: File): Int = when (argv.firstOrNull()) {
    null -> interactiveModeOrUsage(cwd)
    "--help", "-h" -> {
        printUsage()
        EXIT_OK
    }
    "--version", "-v" -> {
        println(versionLine())
        EXIT_OK
    }
    "run" -> runCommand(argv.drop(1), cwd)
    "report" -> reportCommand(argv.drop(1), cwd)
    "list" -> listCommand(cwd)
    "status" -> statusCommand(cwd)
    "init" -> initCommand(argv.drop(1), cwd)
    "state" -> stateCommand(argv.drop(1), cwd)
    else -> adhocCommand(argv, cwd)
}

private fun interactiveModeOrUsage(cwd: File): Int {
    val project = SimulProject.find(cwd)
    val onTerminal = System.console() != null
    if (project != null && onTerminal) {
        TraceScripts.beforeARun(project, ::println)
        return Tui(project).run()
    }
    printUsage()
    return EXIT_ERROR
}

private fun statusCommand(cwd: File): Int = exitCodeOf {
    val project = projectFrom(cwd)
    project.versionWarning()?.let { println(it) }
    TraceScripts.beforeARun(project, ::println)
    println(renderStatus(collectStatus(project), color = System.console() != null))
    EXIT_OK
}

private fun printUsage() {
    println(
        """
        simul $AGENT_VERSION — natural-language UI test runner

        usage:
          simul                               interactive mode — scenarios, runs, recording, states, ad-hoc REPL (TTY + .simul/)
          simul init [--app <package>]        set up .simul/ + the scenario-authoring guide (a skill for coding agents)
          simul "<natural-language command>"  ad-hoc single command, no .simul/ needed
          simul run <scenario.md> --mode both record a scenario with the model, then replay the recording without it
          simul state save <name>             snapshot the app's data (a signed-in account) for `setup.appState: <name>`
          simul --version                     print the version and the commit it was built from (which simul is on the runner)

        the model: `llm.url` in .simul/config.yaml — by default a llama-server on http://localhost:8080

        continuous runs (wired into the app repo's CI — see docs/ci.md):
          simul report                        re-record every scenario with the LLM, replay the recordings without it,
                                              write build/reports/simul/mobile/ (index.html + record.json + run.json);
                                              the screens of a TV have a report of their own, build/reports/simul/tv/
          simul report <report>/record.json <report>/run.json --format md|junit [--check]   # job summary / trace PR body / gate
          simul report <scenario.md>...       the same record → replay → HTML for those scenarios only; prints their pages
                                              (<report>/<feature>/<name>.<state>.html) — the try-out of a newly written scenario
          simul report <trace.json>...        replay → HTML of those traces as they are, no recording and no LLM —
                                              the report of the scenarios a feature branch changed
        """.trimIndent()
    )
}

private fun stateCommand(args: List<String>, cwd: File): Int = exitCodeOf {
    if (args.getOrNull(0) != "save" || args.size != 2) fail("usage: simul state save <name>")
    val name = args[1]
    val project = projectFrom(cwd)
    print("saving app data → ${project.statesDir.relativeTo(project.appRoot)}/$name.tar … ")
    saveAppState(project, name).fold(
        onSuccess = { savedState ->
            println("done (${savedState.length() / 1024}KB)")
            println("use it in a scenario:  setup:\n                         appState: $name\n                         launch: true")
            EXIT_OK
        },
        onFailure = { err(it.message ?: "state save failed") },
    )
}

internal fun saveAppState(project: SimulProject, name: String): Result<File> {
    if (!Scenario.isValidStateName(name)) return Result.failure(IllegalArgumentException("state name must be [A-Za-z0-9._-]+"))
    val app = project.config.app ?: return Result.failure(IllegalStateException("config.yaml needs `app:` to save app state"))
    val savedState = File(project.statesDir, "$name.tar")
    return if (AdbOps().saveState(app, savedState)) Result.success(savedState)
    else Result.failure(IllegalStateException("state save failed — see the error above"))
}

private fun listCommand(cwd: File): Int = exitCodeOf {
    val project = projectFrom(cwd)
    project.versionWarning()?.let { println(it) }
    TraceScripts.beforeARun(project, ::println)
    val treesWithScenarios = project.ofEveryForm.filter { it.scenarios().isNotEmpty() }
    if (treesWithScenarios.isEmpty()) println(NO_SCENARIOS) else treesWithScenarios.forEach(::printScenarios)
    EXIT_OK
}

private fun printScenarios(project: SimulProject) {
    for ((md, scenario) in project.scenarioVariants { file, why -> println("${project.shown(project.relOf(file))}  ERROR: $why") }) {
        val tags = if (scenario.tags.isEmpty()) "" else "  tags=${scenario.tags.joinToString(",")}"
        val trace = project.traceState(md, scenario).name.lowercase()
        println("${scenarioPath(project, md, scenario)}  steps=${scenario.steps.size}  trace=$trace$tags")
    }
    project.strayTracesNote()?.let { println(); println(it) }
}

internal fun projectFrom(cwd: File): SimulProject =
    SimulProject.find(cwd) ?: fail("no .simul/ directory found from $cwd upwards")

internal class CommandError(override val message: String) : Exception(message)

internal fun fail(message: String): Nothing = throw CommandError(message)

internal inline fun exitCodeOf(command: () -> Int): Int = try {
    command()
} catch (e: CommandError) {
    err(e.message)
}

internal fun err(msg: String): Int {
    System.err.println("error: $msg")
    return EXIT_ERROR
}

internal class Arguments(private val args: List<String>) {
    private var position = 0

    fun next(): String? = args.getOrNull(position++)

    fun valueOf(option: String, needs: String = "a value"): String = next() ?: fail("$option needs $needs")
}
