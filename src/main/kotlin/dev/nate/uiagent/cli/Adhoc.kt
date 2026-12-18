package dev.nate.uiagent.cli

import dev.nate.uiagent.Defaults
import dev.nate.uiagent.LayoutAdapter
import dev.nate.uiagent.LogicalLayout
import dev.nate.uiagent.Trace
import dev.nate.uiagent.agent.ScenarioSession
import dev.nate.uiagent.agent.SimulLlm
import dev.nate.uiagent.device.Device
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.DeviceTools
import dev.nate.uiagent.web.DeviceStack
import java.io.File
import kotlin.system.exitProcess

fun main(argv: Array<String>) {
    exitProcess(adhocCommand(argv, workingDirectory()))
}

private class LayoutFileDevice(private val path: String) : Device {
    override fun observe(): LogicalLayout = LayoutAdapter.adapt(File(path).readText())
    override fun tap(x: Int, y: Int) = println("  [dry] tap $x $y")
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) = println("  [dry] swipe $x1,$y1 -> $x2,$y2")
    override fun inputText(text: String, resourceId: String?) = println("  [dry] text $text into ${resourceId ?: "<focused>"}")
    override fun keyBack() = println("  [dry] back")
    override fun sleep(ms: Long) {}
}

private class AdhocOptions(llm: LlmConfig, projectApp: String?) {
    var url = llm.url
    var model = llm.model
    val thinking = llm.thinking
    var apiKey: String? = null
    var maxIterations = Defaults.MAX_TURNS_PER_STEP
    var layoutFile: String? = null
    var appId: String? = projectApp
    var traceDir: String? = "traces"
    var dumpLayout = false
    val commandWords = mutableListOf<String>()

    fun parse(argv: Array<String>) {
        val arguments = Arguments(argv.toList())
        while (true) {
            when (val arg = arguments.next() ?: break) {
                "--url" -> url = arguments.valueOf(arg)
                "--model" -> model = arguments.valueOf(arg)
                "--api-key" -> apiKey = arguments.valueOf(arg)
                "--max-iterations" -> maxIterations = arguments.next()?.toIntOrNull() ?: fail("--max-iterations needs a number")
                "--layout-file" -> layoutFile = arguments.valueOf(arg, needs = "a path")
                "--app" -> appId = arguments.valueOf(arg)
                "--trace-dir" -> traceDir = arguments.valueOf(arg, needs = "a path")
                "--no-trace" -> traceDir = null
                "--dump-layout" -> dumpLayout = true
                else -> commandWords += arg
            }
        }
    }
}

private val RULE = "─".repeat(60)

internal fun adhocCommand(argv: Array<String>, cwd: File): Int = exitCodeOf {
    val project = SimulProject.find(cwd)
    val llm = project?.config?.llm ?: LlmConfig.fromYaml(emptyMap())
    val options = AdhocOptions(llm, project?.config?.app).apply { parse(argv) }
    val layoutFile = options.layoutFile

    if (layoutFile == null) DeviceTools.missing()?.let { return err(it) }
    val trace = options.traceDir?.let { Trace.inDir(File(it)) } ?: Trace.DISABLED
    DeviceStack(options.appId, trace, device = layoutFile?.let(::LayoutFileDevice)).use { stack ->
        val controller = stack.controller
        if (options.dumpLayout) return dumpLayout(controller)
        if (options.commandWords.isEmpty()) return err("missing COMMAND")
        val key = options.apiKey ?: run { llm.keyProblem()?.let { return err(it) }; llm.apiKey }
        llm.copy(url = options.url).unreachable()?.let { return err(it) }
        val spec = StepSpec.parse(options.commandWords.joinToString(" "))

        println("command : ${spec.command}${spec.criterion?.let { " :: $it" } ?: ""}")
        println("url     : ${options.url}  (model ${options.model}${if (key != null) ", api key set" else ""})")
        println("device  : ${if (layoutFile != null) "file($layoutFile, dry gestures)" else "adb/emulator"}")
        println(RULE)

        trace.event("command") { it["text"] = spec.command }
        val startedAt = System.currentTimeMillis()
        val initialLayout = controller.fullLayout()
        val session = ScenarioSession(SimulLlm.executor(options.url, key), controller, options.maxIterations,
            log = { println("  $it") }, model = SimulLlm.model(options.model), appContext = project?.config?.context, thinking = options.thinking)
        val verdict = session.runStep(spec.command, initialLayout, spec.criterion)
        val elapsed = System.currentTimeMillis() - startedAt

        println(RULE)
        val status = if (verdict.passed) "PASSED" else "FAILED"
        trace.event("verdict") {
            it["status"] = status
            it["reason"] = verdict.reason
        }
        println("$status: ${verdict.reason}  (${elapsed}ms)")
        verdict.llm?.let { println(it.summary(totalMs = elapsed)) }
        controller.meter.cost.parts().takeIf { it.isNotEmpty() }?.let { println("device ${it.joinToString(" · ")}") }
        if (verdict.passed) EXIT_OK else EXIT_FAILED
    }
}

private fun dumpLayout(controller: DeviceController): Int {
    println(controller.fullLayout())
    controller.meter.cost.observed()?.let { System.err.println(it) }
    return EXIT_OK
}
