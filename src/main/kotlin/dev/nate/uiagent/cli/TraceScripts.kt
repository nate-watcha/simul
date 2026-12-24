package dev.nate.uiagent.cli

import dev.nate.uiagent.ProcessFailure
import dev.nate.uiagent.ProcessTimeout
import dev.nate.uiagent.runProcess
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

data class TraceCommands(val dir: String? = null, val before: String? = null, val after: String? = null) {
    companion object {
        const val BEFORE = "traces.before"
        const val AFTER = "traces.after"

        fun fromYaml(y: Map<String, Any>): TraceCommands = TraceCommands(
            dir = MiniYaml.string(y, "traces", "dir")?.trim()?.ifEmpty { null },
            before = MiniYaml.string(y, "traces", "before")?.trim()?.ifEmpty { null },
            after = MiniYaml.string(y, "traces", "after")?.trim()?.ifEmpty { null },
        )
    }
}

internal object TraceScripts {
    private const val TIMEOUT_MS = 180_000L
    private val ranBefore: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val recordedInEachApp = ConcurrentHashMap<String, MutableList<File>>()

    fun beforeARun(project: SimulProject, log: (String) -> Unit) {
        val command = project.config.traces.before ?: return
        val firstRunOfThisProcess = ranBefore.add(project.appRoot.absolutePath)
        if (firstRunOfThisProcess) run(TraceCommands.BEFORE, command, emptyList(), project, log)
    }

    fun recorded(project: SimulProject, trace: File) {
        recordedInEachApp.getOrPut(project.appRoot.absolutePath) { CopyOnWriteArrayList() } += trace
    }

    fun afterRecording(project: SimulProject, log: (String) -> Unit) {
        val recorded = recordedInEachApp.remove(project.appRoot.absolutePath).orEmpty().distinct()
        val command = project.config.traces.after ?: return
        if (recorded.isNotEmpty()) run(TraceCommands.AFTER, command, recorded.map(project::sourceOf), project, log)
    }

    private fun run(key: String, command: String, traces: List<String>, project: SimulProject, log: (String) -> Unit) {
        val commandThenTraces = listOf("sh", "-c", "$command \"\$@\"", key) + traces
        try {
            runProcess(commandThenTraces, TIMEOUT_MS, dir = project.appRoot).lineSequence().filter { it.isNotBlank() }.forEach { log("traces: $it") }
        } catch (e: ProcessFailure) {
            log("warning: $key (`$command`) failed — ${e.stderr.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: "it said nothing"}")
        } catch (e: ProcessTimeout) {
            log("warning: $key (`$command`) did not end within ${e.timeoutMs / 1000}s")
        }
    }
}
