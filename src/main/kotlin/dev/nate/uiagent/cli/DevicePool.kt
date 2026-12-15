package dev.nate.uiagent.cli

import dev.nate.uiagent.device.AdbOps
import dev.nate.uiagent.device.DeviceOps
import dev.nate.uiagent.device.DeviceSettings
import dev.nate.uiagent.runProcess
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal object Devices {
    val ADB_PICKS: List<String?> = listOf(null)

    private const val ADB_DEVICES_HEADER_LINES = 1
    private const val ADB_STATE_ONLINE = "device"

    fun parseOnline(adbDevicesOutput: String): List<String> = adbDevicesOutput.lineSequence().drop(ADB_DEVICES_HEADER_LINES)
        .map { it.trim().split(Regex("\\s+")) }
        .filter { fields -> fields.size >= 2 && fields[1] == ADB_STATE_ONLINE }
        .map { fields -> fields[0] }
        .toList()

    fun forRun(
        app: String?,
        env: (String) -> String? = System::getenv,
        online: () -> List<String> = { parseOnline(runProcess(listOf("adb", "devices"))) },
        dedicated: (String) -> Boolean = { AdbOps(serial = it).isDedicatedToSimul() },
        installed: (String, String) -> Boolean = { serial, pkg -> AdbOps(serial = serial).installed(pkg) },
        note: (String) -> Unit = ::println,
    ): List<String?> {
        if (!env("ANDROID_SERIAL").isNullOrBlank()) return ADB_PICKS
        val serials = runCatching(online).getOrDefault(emptyList())
        if (serials.size <= 1) return ADB_PICKS
        val dedicatedToSimul = serials.filter(dedicated).ifEmpty {
            error("${serials.size} devices online (${serials.joinToString(", ")}) and none is an emulator or marked for simul — " +
                "name one with ANDROID_SERIAL. ${DeviceSettings.NOT_DEDICATED.replaceFirstChar(Char::uppercase)}.")
        }
        if (app == null) return dedicatedToSimul
        val (withApp, withoutApp) = dedicatedToSimul.partition { installed(it, app) }
        if (withApp.isEmpty()) error("${dedicatedToSimul.size} devices online (${dedicatedToSimul.joinToString(", ")}) and none has $app installed — install the build under test on the devices to run on, or name one with ANDROID_SERIAL.")
        withoutApp.forEach { note("devices: $it left out — $app is not installed on it") }
        return withApp
    }
}

internal fun runOverDevices(
    project: SimulProject,
    runs: List<Pair<File, Scenario>>,
    devices: List<DeviceOps>,
    mode: RunMode,
    llm: LlmConfig,
    video: Boolean,
    runsDir: File?,
    out: (String) -> Unit = ::println,
    pause: (Long) -> Unit = Thread::sleep,
    thenReplay: Boolean = false,
    runOne: (BatchSession, File, Scenario, RunMode, (String) -> Unit) -> BatchResult =
        { session, md, scenario, m, log -> session.run(md, scenario, m, llm, video, scenarioLog = log) },
): List<BatchResult> {
    val (waysIn, rest) = runs.indices.partition { SimulProject.isEntry(runs[it].first) }
    val results = arrayOfNulls<List<BatchResult>>(runs.size)
    val failedWaysIn = ConcurrentHashMap<String, String>()
    val printLock = Any()

    fun notRun(index: Int, why: String): BatchResult {
        val (md, scenario) = runs[index]
        return BatchResult(outcomeWithout(project, md, scenario, OutcomeStatus.CRASH, why), null)
    }

    class Device(ops: DeviceOps) : PoolWorker {
        override val name = ops.serial ?: "device"
        @Volatile var linesOfRunningScenario: MutableList<String>? = null
        val log: (String) -> Unit = { line ->
            val scenarioLines = linesOfRunningScenario
            if (scenarioLines != null) scenarioLines.add(line) else synchronized(printLock) { out("[$name] $line") }
        }
        val session = BatchSession(project, ops, log, runsDir, pause, failedWaysIn = failedWaysIn)

        override fun start() = session.pin()
        override val alive get() = session.deviceDown == null

        override fun run(index: Int): Boolean {
            val (md, scenario) = runs[index]
            val scenarioLines = mutableListOf<String>().also { linesOfRunningScenario = it }
            try {
                fun runIn(runMode: RunMode) = try {
                    runOne(session, md, scenario, runMode, log)
                } catch (t: Throwable) {
                    log("CRASH ${scenario.name}: $t")
                    notRun(index, t.toString())
                }
                val result = runIn(mode)
                if (result.deviceGone) {
                    log("  ${scenario.name} goes back to be run on another device")
                    return false
                }
                val replayWhatWasRecorded = thenReplay && result.outcome.passed
                results[index] = if (replayWhatWasRecorded) listOf(result, runIn(RunMode.REPLAY).asVerificationOfRecording()) else listOf(result)
                return true
            } finally {
                linesOfRunningScenario = null
                synchronized(printLock) { scenarioLines.forEach(out) }
            }
        }
    }

    val pool = devices.map(::Device)
    try {
        val untaken = handOut(
            first = waysIn.map { listOf(it) },
            then = rest.groupBy { project.screenOf(runs[it].first) }.values.sortedByDescending { it.size },
            workers = pool,
            onStopped = { worker, e -> synchronized(printLock) { out("[${worker.name}] stopped: $e") } },
        )
        val sessionOfGoneDevice = pool.firstOrNull { !it.alive }?.session
        for (index in untaken) {
            val (md, scenario) = runs[index]
            results[index] = listOf(sessionOfGoneDevice?.run(md, scenario, mode, llm, video) ?: notRun(index, "not run — no device took it"))
        }
    } finally {
        pool.forEach { runCatching { it.session.close() } }
    }
    return results.flatMapIndexed { index, ofRun -> ofRun ?: listOf(notRun(index, "not run — the runner stopped while it ran")) }
}

internal interface PoolWorker {
    val name: String
    fun start() {}
    val alive: Boolean
    fun run(index: Int): Boolean
}

internal fun <W : PoolWorker> handOut(
    first: List<List<Int>>,
    then: List<List<Int>>,
    workers: List<W>,
    onStopped: (W, Throwable) -> Unit = { _, _ -> },
): List<Int> {
    val queue = WorkQueue(first, then)
    workers.map { worker ->
        Thread({
            try {
                worker.start()
                while (worker.alive) {
                    val taken = queue.take() ?: break
                    var left = taken.piece
                    try {
                        while (left.isNotEmpty() && worker.alive) {
                            val index = left.first()
                            left = left.drop(1)
                            val couldStart = worker.run(index)
                            if (!couldStart) {
                                left = listOf(index) + left
                                break
                            }
                        }
                    } finally {
                        queue.done(taken, left)
                    }
                    val wouldTakeTheSamePieceAgain = left.isNotEmpty() && worker.alive
                    if (wouldTakeTheSamePieceAgain) break
                }
            } catch (t: Throwable) {
                onStopped(worker, t)
            }
        }, "simul-${worker.name}").apply { start() }
    }.forEach(Thread::join)
    return queue.remaining()
}

private class WorkQueue(first: List<List<Int>>, then: List<List<Int>>) {
    class Taken(val piece: List<Int>, val isFirst: Boolean)

    private val first = ArrayDeque(first)
    private val then = ArrayDeque(then)
    private var firstRunning = 0
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = Object()

    fun take(): Taken? = synchronized(lock) {
        val taken: Taken?
        while (true) {
            val piece = first.removeFirstOrNull()
            if (piece != null) { firstRunning++; taken = Taken(piece, isFirst = true); break }
            if (firstRunning == 0) { taken = then.removeFirstOrNull()?.let { Taken(it, isFirst = false) }; break }
            lock.wait()
        }
        taken
    }

    fun done(taken: Taken, left: List<Int>) = synchronized(lock) {
        if (left.isNotEmpty()) (if (taken.isFirst) first else then).addFirst(left)
        if (taken.isFirst) firstRunning--
        lock.notifyAll()
    }

    fun remaining(): List<Int> = synchronized(lock) { (first + then).flatten().also { first.clear(); then.clear() } }
}
