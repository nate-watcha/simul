package dev.nate.uiagent

import java.io.File
import java.util.concurrent.TimeUnit

sealed class ProcessError(message: String) : RuntimeException(message) {
    abstract val brief: String
}

class ProcessFailure(argv: List<String>, exitCode: Int, val stderr: String) :
    ProcessError("command failed ($exitCode): ${argv.joinToString(" ")}\n${stderr.trim()}") {
    override val brief = "${argv.joinToString(" ")} exited $exitCode" +
        (stderr.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.let { ": $it" } ?: "")
}

class ProcessTimeout(argv: List<String>, val timeoutMs: Long) :
    ProcessError("timeout after ${timeoutMs}ms: ${argv.joinToString(" ")}") {
    override val brief = "no answer within ${timeoutMs / 1000}s: ${argv.joinToString(" ")}"
}

private const val WAIT_FOR_KILLED_PROCESS_SECONDS = 2L

// Output goes to files, not pipes: a pipe a grandchild keeps open blocks the read past the time limit.
fun runProcess(argv: List<String>, timeoutMs: Long = 20_000, dir: File? = null): String {
    val stdout = tempFile(".out")
    val stderr = tempFile(".err")
    try {
        val process = ProcessBuilder(argv).directory(dir).redirectOutput(stdout).redirectError(stderr).start()
        awaitOrKill(process, argv, timeoutMs)
        if (process.exitValue() != 0) throw ProcessFailure(argv, process.exitValue(), stderr.readText())
        return stdout.readText()
    } finally {
        stdout.delete()
        stderr.delete()
    }
}

private fun tempFile(suffix: String): File = File.createTempFile("simul-", suffix)

private fun awaitOrKill(process: Process, argv: List<String>, timeoutMs: Long) {
    if (process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) return
    process.descendants().forEach { it.destroyForcibly() }
    process.destroyForcibly()
    process.waitFor(WAIT_FOR_KILLED_PROCESS_SECONDS, TimeUnit.SECONDS)
    throw ProcessTimeout(argv, timeoutMs)
}

interface Spawned {
    fun waitFor(timeoutMs: Long): Boolean
    fun exitCode(): Int
    fun destroy()
}

internal fun spawnProcess(argv: List<String>): Spawned {
    val process = ProcessBuilder(argv).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    return object : Spawned {
        override fun waitFor(timeoutMs: Long) = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        override fun exitCode() = process.exitValue()
        override fun destroy() { process.destroyForcibly() }
    }
}

internal fun runToFile(argv: List<String>, dest: File, timeoutMs: Long = 30_000): String? {
    dest.parentFile?.mkdirs()
    val stderr = tempFile(".err")
    val failure = try {
        val process = ProcessBuilder(argv).redirectOutput(dest).redirectError(stderr).start()
        awaitOrKill(process, argv, timeoutMs)
        val wroteOutput = process.exitValue() == 0 && dest.length() > 0
        if (wroteOutput) null else stderr.readText().trim().ifEmpty { "exit ${process.exitValue()}" }
    } catch (e: Exception) {
        (e as? ProcessError)?.brief ?: e.message ?: e.toString()
    } finally {
        stderr.delete()
    }
    if (failure != null) dest.delete()
    return failure
}
