package dev.nate.uiagent.cli

import dev.nate.uiagent.tempDir
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DevicePoolTest {

    private fun sharedLog(): MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Test
    fun `adb devices - only the ones online count`() {
        val out = """
            List of devices attached
            emulator-5554	device
            emulator-5556	offline
            R58M12ABCDE	unauthorized
            emulator-5558          device product:sdk_gphone64_x86_64 model:sdk_gphone64_x86_64 transport_id:3

        """.trimIndent()
        assertEquals(listOf("emulator-5554", "emulator-5558"), Devices.parseOnline(out))
    }

    @Test
    fun `one device, or ANDROID_SERIAL, is adb's pick as before`() {
        assertEquals(Devices.ADB_PICKS, Devices.forRun("com.x", env = { null }, online = { listOf("emulator-5554") }, dedicated = { error("not asked") }))
        assertEquals(Devices.ADB_PICKS, Devices.forRun("com.x", env = { null }, online = { emptyList() }, dedicated = { error("not asked") }))
        assertEquals(Devices.ADB_PICKS, Devices.forRun("com.x", env = { "emulator-5556" }, online = { error("not asked") }, dedicated = { error("not asked") }))
        assertEquals(Devices.ADB_PICKS, Devices.forRun("com.x", env = { null }, online = { error("adb: not found") }, dedicated = { error("not asked") }))
    }

    @Test
    fun `several devices - the emulators and the phones marked for simul, never a person's phone`() {
        val online = listOf("emulator-5554", "PERSONAL", "emulator-5556", "PLACED")
        assertEquals(
            listOf("emulator-5554", "emulator-5556", "PLACED"),
            Devices.forRun("com.x", env = { null }, online = { online }, dedicated = { it != "PERSONAL" }, installed = { _, _ -> true }),
        )
        val e = assertFailsWith<IllegalStateException> {
            Devices.forRun("com.x", env = { null }, online = { listOf("A", "B") }, dedicated = { false })
        }
        assertTrue("ANDROID_SERIAL" in e.message!! && "simul_device" in e.message!!, e.message)
    }

    @Test
    fun `several devices - only the ones with the app under test, so another app's emulator on the same host is left out`() {
        val anotherAppsEmulator = "emulator-5556"
        val online = listOf("emulator-5554", anotherAppsEmulator, "emulator-5558")
        val notes = mutableListOf<String>()
        assertEquals(
            listOf("emulator-5554", "emulator-5558"),
            Devices.forRun("com.frograms.watcha.dev", env = { null }, online = { online }, dedicated = { true },
                installed = { serial, app -> app == "com.frograms.watcha.dev" && serial != anotherAppsEmulator }, note = notes::add),
        )
        assertEquals(listOf("devices: emulator-5556 left out — com.frograms.watcha.dev is not installed on it"), notes)

        val e = assertFailsWith<IllegalStateException> {
            Devices.forRun("com.x", env = { null }, online = { online }, dedicated = { true }, installed = { _, _ -> false })
        }
        assertTrue("none has com.x installed" in e.message!!, e.message)
        assertEquals(online, Devices.forRun(null, env = { null }, online = { online }, dedicated = { true }, installed = { _, _ -> error("not asked") }),
            "a project without `app:` has nothing to look for")
    }

    private class Worker(
        override val name: String,
        val log: MutableList<String> = Collections.synchronizedList(mutableListOf()),
        val onRun: (Worker, Int) -> Unit = { _, _ -> },
    ) : PoolWorker {
        @Volatile override var alive = true
        val ran: MutableList<Int> = Collections.synchronizedList(mutableListOf())
        var cannotStart: Set<Int> = emptySet()

        override fun run(index: Int): Boolean {
            if (index in cannotStart) { alive = false; return false }
            log += "$name start $index"
            onRun(this, index)
            ran += index
            log += "$name end $index"
            return true
        }
    }

    private fun opensWhenStopped(worker: Worker): CountDownLatch {
        val stopped = CountDownLatch(1)
        Thread { while (worker.alive) Thread.sleep(5); stopped.countDown() }.apply { isDaemon = true }.start()
        return stopped
    }

    @Test
    fun `every way in is over before anything else is handed out`() {
        val log = sharedLog()
        val slowWayIn = 0
        val workers = listOf("a", "b").map { Worker(it, log) { _, i -> if (i == slowWayIn) Thread.sleep(150) } }
        val left = handOut(first = listOf(listOf(slowWayIn), listOf(1)), then = listOf(listOf(2, 3), listOf(4)), workers = workers)
        assertTrue(left.isEmpty())
        val firstScreen = log.indexOfFirst { it.endsWith("start 2") || it.endsWith("start 4") }
        assertTrue(log.indexOfFirst { it.endsWith("end 0") } < firstScreen && log.indexOfFirst { it.endsWith("end 1") } < firstScreen, "$log")
        assertEquals(setOf(0, 1, 2, 3, 4), workers.flatMap { it.ran }.toSet())
    }

    @Test
    fun `a screen's scenarios run on one device, in order, while another device runs another screen`() {
        val bothScreensRunning = CountDownLatch(2)
        val firstOfEachScreen = setOf(0, 3)
        val workers = listOf("a", "b").map {
            Worker(it) { _, i -> if (i in firstOfEachScreen) { bothScreensRunning.countDown(); bothScreensRunning.await(2, TimeUnit.SECONDS) } }
        }
        handOut(first = emptyList(), then = listOf(listOf(0, 1, 2), listOf(3, 4)), workers = workers)
        assertEquals(setOf(listOf(0, 1, 2), listOf(3, 4)), workers.map { it.ran.toList() }.toSet())
        assertEquals(0L, bothScreensRunning.count, "both screens were running at once")
    }

    @Test
    fun `what a device that stopped had left goes to the others`() {
        val stopsAfterItsFirst = Worker("a") { w, i -> if (i == 0) w.alive = false }
        val firstHasStopped = opensWhenStopped(stopsAfterItsFirst)
        val other = object : PoolWorker {
            override val name = "b"
            override val alive = true
            val ran = mutableListOf<Int>()
            override fun start() { firstHasStopped.await(2, TimeUnit.SECONDS) }
            override fun run(index: Int): Boolean { ran += index; return true }
        }
        val left = handOut(first = emptyList(), then = listOf(listOf(0, 1, 2)), workers = listOf(stopsAfterItsFirst, other))
        assertTrue(left.isEmpty())
        assertEquals(listOf(0), stopsAfterItsFirst.ran.toList())
        assertEquals(listOf(1, 2), other.ran)
    }

    @Test
    fun `with no device left, what nobody ran is returned - and a waiting device is not left waiting`() {
        val workers = listOf("a", "b").map { Worker(it) { w, _ -> w.alive = false } }
        val left = handOut(first = listOf(listOf(0), listOf(1), listOf(2)), then = listOf(listOf(3, 4)), workers = workers)
        assertEquals(listOf(2, 3, 4), left.sorted())
    }

    @Test
    fun `a device that throws stops, and the rest of its piece is run by another`() {
        val stopped = sharedLog()
        val throwsOnItsFirst = Worker("a") { _, i -> if (i == 0) throw IllegalStateException("boom") }
        val other = Worker("b")
        val firstHasThrown = CountDownLatch(1)
        val otherAfterTheThrow = object : PoolWorker by other { override fun start() { firstHasThrown.await(2, TimeUnit.SECONDS) } }
        val left = handOut(first = emptyList(), then = listOf(listOf(0, 1)), workers = listOf(throwsOnItsFirst, otherAfterTheThrow),
            onStopped = { w, e -> stopped += "${w.name}: ${e.message}"; firstHasThrown.countDown() })
        assertTrue(left.isEmpty())
        assertEquals(listOf("a: boom"), stopped.toList())
        assertEquals(listOf(1), other.ran.toList())
    }

    @Test
    fun `a scenario a device could not start goes to another device with the rest of its piece`() {
        val stopsAtItsSecond = Worker("a").apply { cannotStart = setOf(1) }
        val firstHasStopped = opensWhenStopped(stopsAtItsSecond)
        val other = object : PoolWorker by Worker("b") {
            val ran = mutableListOf<Int>()
            override fun start() { firstHasStopped.await(2, TimeUnit.SECONDS) }
            override fun run(index: Int): Boolean { ran += index; return true }
        }
        val left = handOut(first = emptyList(), then = listOf(listOf(0, 1, 2)), workers = listOf(stopsAtItsSecond, other))
        assertTrue(left.isEmpty())
        assertEquals(listOf(0), stopsAtItsSecond.ran.toList())
        assertEquals(listOf(1, 2), other.ran, "the one it could not start first, then what came after it")
    }

    @Test
    fun `a way in a device could not start is handed out again before the screens`() {
        val log = sharedLog()
        val a = Worker("a", log).apply { cannotStart = setOf(0) }
        val b = Worker("b", log)
        val left = handOut(first = listOf(listOf(0)), then = listOf(listOf(1, 2)), workers = listOf(a, b))
        assertTrue(left.isEmpty())
        assertEquals(listOf(0, 1, 2), b.ran.toList(), "$log")
    }

    private fun project(): SimulProject {
        val root = tempDir()
        File(root, ".simul/config.yaml").apply { parentFile.mkdirs() }.writeText(
            "app: com.example.app\nllm:\n  url: http://localhost:8080\ndisplay:\n  size: 720x1280\n  density: 320\n"
        )
        for (name in listOf("홈/a", "홈/b", "검색/c")) {
            File(root, "app/src/simulTest/$name.md").apply { parentFile.mkdirs() }
                .writeText("---\nname: ${name.substringAfter('/')}\nsetup:\n  launch: true\n---\n1. \"홈\" 탭을 누른다\n")
        }
        return SimulProject.find(root)!!
    }

    private fun devices(vararg serials: String, setUp: FakeOps.() -> Unit = {}) = serials.map { FakeOps().apply { named = it; setUp() } }

    @Test
    fun `every device is pinned and put back, and the results come in the order of the runs`() {
        val p = project()
        val unrecordedRuns = p.scenarioVariants()
        val devices = devices("emulator-5554", "emulator-5556") { display = "1080x2400@420" }
        val out = sharedLog()

        val results = runOverDevices(p, unrecordedRuns, devices, RunMode.REPLAY, p.config.llm, video = false, runsDir = null, out = out::add)

        assertEquals(unrecordedRuns.map { it.second.name }, results.map { it.outcome.name })
        assertTrue(results.all { it.outcome.status == "SKIPPED" }, "$out")
        assertTrue(devices.all { it.woken == 1 && it.display == "1080x2400@420" && it.setups.isEmpty() }, "pinned for the run, as they were after it")
        for (serial in listOf("emulator-5554", "emulator-5556")) {
            assertTrue(out.any { it.startsWith("[$serial] display: forced to 720x1280@320") }, "$out")
        }
    }

    @Test
    fun `when no device answers every scenario is a row that says so`() {
        val p = project()
        val runs = p.scenarioVariants()
        val devices = devices("emulator-5554", "emulator-5556") { down = "adb shell does not answer" }

        val results = runOverDevices(p, runs, devices, RunMode.LLM, p.config.llm, video = false, runsDir = null, out = {})

        assertEquals(3, results.size)
        assertTrue(results.all { it.outcome.status == "CRASH" && it.outcome.reason == "not run — device not responding: adb shell does not answer" },
            results.joinToString { "${it.outcome.status} ${it.outcome.reason}" })
        assertTrue(devices.all { it.setups.isEmpty() && it.display == null })
    }

    @Test
    fun `when no device has a network every scenario is a row that says so, and none was run`() {
        val p = project()
        val runs = p.scenarioVariants()
        val devices = devices("emulator-5554", "emulator-5556") { offline = true }
        val out = sharedLog()

        val results = runOverDevices(p, runs, devices, RunMode.LLM, p.config.llm, video = false, runsDir = null, out = out::add, pause = {})

        assertEquals(runs.map { it.second.name }, results.map { it.outcome.name })
        assertTrue(results.all { it.outcome.status == "CRASH" && it.outcome.reason!!.startsWith("not run — device has no network") },
            results.joinToString { "${it.outcome.status} ${it.outcome.reason}" })
        assertTrue(devices.all { it.setups.isEmpty() }, "no scenario was started on a device without a network")
        assertTrue(devices.all { it.airplaneLog == listOf("airplane on", "airplane off") }, "each was given one chance to come back")
        assertTrue(out.any { "goes back to be run on another device" in it }, "$out")
    }

    private fun projectOfTwoScreensWithWaysIn(): SimulProject {
        val root = tempDir()
        File(root, ".simul/config.yaml").apply { parentFile.mkdirs() }.writeText("app: com.example.app\nllm:\n  url: http://localhost:8080\n")
        fun md(path: String, front: String, step: String) =
            File(root, "app/src/simulTest/$path.md").apply { parentFile.mkdirs() }.writeText("---\n$front---\n1. $step\n")
        md("홈/_entry", "setup:\n  launch: true\n", "\"홈\"이 보이는지 확인한다")
        md("검색/_entry", "setup:\n  deeplink: app://search\n", "\"검색\"이 보이는지 확인한다")
        for (name in listOf("홈/a", "홈/b", "검색/c")) md(name, "name: ${name.substringAfter('/')}\n", "\"열기\"를 누른다")
        return SimulProject.find(root)!!
    }

    private class RunsInsteadOfDevices(val project: SimulProject, val failing: Set<String> = emptySet(), val slow: Set<String> = emptySet()) {
        val log: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val runOne: (BatchSession, File, Scenario, RunMode, (String) -> Unit) -> BatchResult = { _, md, scenario, mode, say ->
            val device = Thread.currentThread().name.removePrefix("simul-")
            log += "$device start ${scenario.name} ${mode.name.lowercase()}"
            if (scenario.name in slow) Thread.sleep(150)
            say("ran ${scenario.name}")
            log += "$device end ${scenario.name} ${mode.name.lowercase()}"
            BatchResult(outcomeWithout(project, md, scenario, if (scenario.name in failing) "FAILED" else "PASSED", ""), null)
        }
    }

    @Test
    fun `a recording runs over the devices - every way in is recorded before a scenario that starts from one`() {
        val p = projectOfTwoScreensWithWaysIn()
        val runs = withEntries(p, p.scenarioVariants(), RunMode.LLM)
        val waysIn = runs.filter { it.first.name == SimulProject.ENTRY_FILE }.map { it.second.name }
        assertEquals(2, waysIn.size, "${runs.map { it.second.name }}")
        val fake = RunsInsteadOfDevices(p, slow = setOf(waysIn[0]))

        val results = runOverDevices(p, runs, devices("emulator-5554", "emulator-5558"), RunMode.LLM, p.config.llm, video = false, runsDir = null, out = {}, runOne = fake.runOne)

        assertEquals(runs.map { it.second.name }, results.map { it.outcome.name })
        assertTrue(results.all { it.outcome.passed })
        val firstScenario = fake.log.indexOfFirst { it.contains(" start ") && waysIn.none { wayIn -> " $wayIn " in it } }
        assertTrue(waysIn.all { wayIn -> fake.log.indexOfFirst { it.contains(" end $wayIn ") } in 0 until firstScenario }, "${fake.log}")
        assertEquals(2, fake.log.filter { it.contains(" start ") && waysIn.any { wayIn -> " $wayIn " in it } }.map { it.substringBefore(' ') }.toSet().size,
            "the ways in were recorded side by side, one on each device: ${fake.log}")
        assertTrue(fake.log.all { it.endsWith(" llm") })
    }

    @Test
    fun `with replay after, a recording that passed is replayed on the device that recorded it before it takes anything else`() {
        val p = projectOfTwoScreensWithWaysIn()
        val runs = withEntries(p, p.scenarioVariants(), RunMode.LLM)
        val fake = RunsInsteadOfDevices(p, failing = setOf("b"))

        val results = runOverDevices(p, runs, devices("emulator-5554", "emulator-5558"), RunMode.LLM, p.config.llm, video = false, runsDir = null, out = {},
            thenReplay = true, runOne = fake.runOne)

        val recordingsEachWithItsReplay = runs.flatMap { (_, scenario) -> if (scenario.name == "b") listOf(scenario.name) else listOf(scenario.name, scenario.name) }
        assertEquals(recordingsEachWithItsReplay, results.map { it.outcome.name })
        assertEquals(1, results.count { it.outcome.status == "FAILED" })
        assertTrue(fake.log.none { " b replay" in it }, "${fake.log}")
        for ((_, scenario) in runs.filter { it.second.name != "b" }) {
            val device = fake.log.first { " start ${scenario.name} llm" in it }.substringBefore(' ')
            val onThatDevice = fake.log.filter { it.startsWith("$device ") }
            val recordingEnded = onThatDevice.indexOf("$device end ${scenario.name} llm")
            assertEquals("$device start ${scenario.name} replay", onThatDevice[recordingEnded + 1], "${fake.log}")
        }
    }

    @Test
    fun `a replay of a recording that did not pass fails the batch, skipped included - a replay asked for by itself fails it only when it failed`() {
        val p = projectOfTwoScreensWithWaysIn()
        val (md, scenario) = p.scenarioVariants().first()
        val skipped = BatchResult(outcomeWithout(p, md, scenario, "SKIPPED", "no trace"), null)

        assertTrue(!skipped.failsTheBatch)
        assertTrue(skipped.asVerificationOfRecording().failsTheBatch, "the recording was not verified")
        assertTrue(BatchResult(outcomeWithout(p, md, scenario, "FAILED", ""), null).failsTheBatch)
        assertTrue(!BatchResult(outcomeWithout(p, md, scenario, "PASSED", ""), null).asVerificationOfRecording().failsTheBatch)
        val wayInWhoseScreenDidNotComeBack = outcomeWithout(p, md, scenario, "PASSED", "").copy(restore = RestoreOutcome("FAILED", "list not on screen"))
        assertTrue(BatchResult(wayInWhoseScreenDidNotComeBack, null).failsTheBatch)
    }

    @Test
    fun `over several devices the replay of a recording is marked as its verification`() {
        val p = projectOfTwoScreensWithWaysIn()
        val runs = withEntries(p, p.scenarioVariants(), RunMode.LLM)
        val fake = RunsInsteadOfDevices(p)

        val results = runOverDevices(p, runs, devices("emulator-5554", "emulator-5558"), RunMode.LLM, p.config.llm, video = false, runsDir = null, out = {},
            thenReplay = true, runOne = fake.runOne)

        assertEquals(runs.flatMap { listOf(false, true) }, results.map { it.verifiesRecording })
    }

    @Test
    fun `the last --mode decides - both followed by replay does not replay twice`() {
        fun parsed(vararg args: String) = RunOptions().apply { parse(args.toList()) }

        assertTrue(parsed("--mode", "both").let { it.mode == RunMode.LLM && it.replayAfterRecording })
        assertTrue(parsed("--mode", "both", "--mode", "replay").let { it.mode == RunMode.REPLAY && !it.replayAfterRecording })
        assertTrue(parsed("--mode", "replay", "--mode", "both").let { it.mode == RunMode.LLM && it.replayAfterRecording })
    }
}
