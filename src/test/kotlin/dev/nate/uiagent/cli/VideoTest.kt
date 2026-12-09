package dev.nate.uiagent.cli

import dev.nate.uiagent.ProcessTimeout
import dev.nate.uiagent.Spawned
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeScreenrecord : Spawned {
    val done = CountDownLatch(1)
    var exit = 0
    override fun waitFor(timeoutMs: Long) = done.await(timeoutMs, TimeUnit.MILLISECONDS)
    override fun exitCode() = exit
    override fun destroy() { done.countDown() }
    fun finish(code: Int = 0) { exit = code; done.countDown() }
}

private class FakeShell {
    val spawned = mutableListOf<List<String>>()
    val segments = mutableListOf<FakeScreenrecord>()
    val ran = mutableListOf<List<String>>()
    var hasFfmpeg = true
    var ffprobeAnswer: String? = null
    var adbTimesOut = false
    var pulledMp4: ByteArray? = null
    var procUptime: String? = null

    fun spawn(argv: List<String>): Spawned {
        spawned += argv
        return FakeScreenrecord().also { segments += it }
    }

    fun run(argv: List<String>, timeout: Long): String {
        ran += argv
        if (adbTimesOut && argv[0] == "adb") throw ProcessTimeout(argv, timeout)
        when {
            argv[0] == "adb" && argv[1] == "shell" && argv[2].startsWith("kill -2") ->
                segments.lastOrNull()?.takeIf { it.done.count > 0 }?.finish(0)
            argv[0] == "adb" && argv[1] == "pull" -> pulledMp4?.let { File(argv[3]).writeBytes(it) } ?: File(argv[3]).writeText("mp4:" + argv[2])
            argv[0] == "adb" && argv.takeLast(2) == listOf("cat", "/proc/uptime") -> return procUptime ?: ""
            argv[0] == "ffmpeg" -> {
                if (!hasFfmpeg) throw IOException("ffmpeg: No such file or directory")
                File(argv.last()).writeText("joined")
            }
            argv[0] == "ffprobe" -> return ffprobeAnswer ?: throw IOException("ffprobe: No such file or directory")
        }
        return ""
    }
}

private const val SPAWNED_AT = 1_000_000L
private const val STOPPED_AT = 1_020_000L
private const val SCAN_WINDOW_BYTES = 1 shl 20

class VideoTest {

    private var now = SPAWNED_AT
    private val dir = createTempDirectory("simul-video").toFile()

    @AfterTest
    fun deleteDir() {
        dir.deleteRecursively()
    }

    private fun startedRecorder(shell: FakeShell): ScreenRecorder {
        val recorder = ScreenRecorder(spawn = shell::spawn, run = shell::run, clock = { now })
        recorder.start()
        waitForSegments(shell, 1)
        return recorder
    }

    private fun waitForSegments(shell: FakeShell, n: Int) {
        val deadline = System.currentTimeMillis() + 5000
        while (shell.segments.size < n && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(n, shell.segments.size, "segments started")
    }

    private fun mp4WithFrameTimes(firstFrameElapsedUs: Long, nanosTrack: Boolean = true, microsTrack: Boolean = true, bytesBefore: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        fun littleEndian(value: Long, bytes: Int) = repeat(bytes) { out.write((value shr (8 * it)).toInt() and 0xff) }
        val firstByteOfTheMagic = '#'.code.toByte()
        val frameCount = 2L
        val secondFrameElapsedUs = firstFrameElapsedUs + 16_000
        out.write(ByteArray(bytesBefore) { firstByteOfTheMagic })
        if (microsTrack) {
            out.write("#VV1NSC0PET1ME!#".toByteArray())
            littleEndian(frameCount, 4)
            littleEndian(firstFrameElapsedUs, 8)
            littleEndian(secondFrameElapsedUs, 8)
        }
        if (nanosTrack) {
            val version = 2L
            val wallClockOffsetNs = 1_796_000_000_000_000_000L
            out.write("#VV1NSC0PET1ME2#".toByteArray())
            littleEndian(version, 4)
            littleEndian(wallClockOffsetNs, 8)
            littleEndian(frameCount, 4)
            littleEndian(firstFrameElapsedUs * 1000, 8)
            littleEndian(secondFrameElapsedUs * 1000, 8)
        }
        out.write("moov".toByteArray())
        return out.toByteArray()
    }

    @Test
    fun `records one segment, stops it with SIGINT on the device, pulls and cleans up`() {
        val shell = FakeShell()
        val recorder = startedRecorder(shell)
        val dest = File(dir, "run.mp4")

        val recording = recorder.stop(dest)

        assertEquals(listOf(dest), recording.files)
        assertEquals(dest, recording.file)
        assertNull(recorder.problem)
        assertEquals(SPAWNED_AT, recording.startedAtMs, "without ffprobe the spawn time is the best anchor")
        assertNull(recording.durationMs)
        val argv = shell.spawned.single()
        assertEquals(listOf("adb", "shell", "screenrecord", "--time-limit", "180", "--bit-rate", "4M"), argv.dropLast(1))
        val remote = argv.last()
        assertTrue(remote.startsWith("/sdcard/simul-rec-") && remote.endsWith("-0.mp4"), remote)
        assertTrue(shell.ran.any { it == listOf("adb", "shell", "kill -2 \$(pidof screenrecord)") }, "SIGINT sent")
        assertTrue(shell.ran.any { it == listOf("adb", "pull", remote, dest.path) }, "pulled")
        assertTrue(shell.ran.any { it == listOf("adb", "shell", "rm", "-f", remote) }, "remote removed")
        assertEquals("mp4:$remote", dest.readText())
    }

    @Test
    fun `a device that stopped answering is not signalled fifteen times nor pulled from`() {
        val shell = FakeShell().apply { adbTimesOut = true }
        val recorder = startedRecorder(shell)

        val recording = recorder.stop(File(dir, "run.mp4"))

        assertTrue(recording.files.isEmpty())
        assertTrue(recorder.problem!!.contains("stopped answering"), recorder.problem)
        assertEquals(2, shell.ran.size, "two unanswered signals, then nothing more: ${shell.ran}")
    }

    @Test
    fun `without ffmpeg the segments are kept as numbered parts`() {
        val shell = FakeShell().apply { hasFfmpeg = false }
        val recorder = startedRecorder(shell)
        shell.segments[0].finish(0)
        waitForSegments(shell, 2)

        val files = recorder.stop(File(dir, "run.mp4")).files

        assertEquals(listOf("run-1.mp4", "run-2.mp4"), files.map { it.name })
        assertTrue(recorder.problem!!.contains("join"), recorder.problem)
        assertEquals(setOf("run-1.mp4", "run-2.mp4"), dir.list()!!.toSet())
    }

    @Test
    fun `the recording's start is anchored from its end, so a step can be seeked to`() {
        val shell = FakeShell().apply { ffprobeAnswer = "12.500\n" }
        val recorder = startedRecorder(shell)
        now = STOPPED_AT

        val recording = recorder.stop(File(dir, "replay.mp4"))

        assertEquals(12_500L, recording.durationMs)
        assertEquals(STOPPED_AT - 12_500L, recording.startedAtMs, "t=0 of the mp4 = the moment it was interrupted minus its length")
    }

    @Test
    fun `the time of the first frame is read out of the mp4 — either mark, wherever it lies`() {
        fun firstFrameMs(bytes: ByteArray) = firstFrameElapsedMs(File(dir, "v.mp4").apply { writeBytes(bytes) })
        val pastTheFirstWindow = SCAN_WINDOW_BYTES + 77
        val straddlingTheWindowEnd = SCAN_WINDOW_BYTES - 5

        assertEquals(2_627_511L, firstFrameMs(mp4WithFrameTimes(2_627_511_917L)))
        assertEquals(2_627_511L, firstFrameMs(mp4WithFrameTimes(2_627_511_917L, microsTrack = false)), "the newer mark alone, in ns")
        assertEquals(2_627_511L, firstFrameMs(mp4WithFrameTimes(2_627_511_917L, nanosTrack = false)), "the older one alone, in µs")
        assertEquals(42L, firstFrameMs(mp4WithFrameTimes(42_000L, bytesBefore = pastTheFirstWindow)))
        assertEquals(42L, firstFrameMs(mp4WithFrameTimes(42_000L, bytesBefore = straddlingTheWindowEnd)))
        assertEquals(null, firstFrameMs("mp4 without the track".toByteArray()))
        assertEquals(null, firstFrameElapsedMs(File(dir, "missing.mp4")))
    }

    @Test
    fun `the recording's start is its first frame's own time — the device's clock placed on this one`() {
        val firstFrameAfterBootUs = 2_627_500_000L
        val deviceUptimeAtStop = "2640.00 1234.56\n"
        val firstFrameBeforeStopMs = 12_500L
        val shell = FakeShell().apply { ffprobeAnswer = "12.500\n"; pulledMp4 = mp4WithFrameTimes(firstFrameAfterBootUs); procUptime = deviceUptimeAtStop }
        val recorder = startedRecorder(shell)
        now = STOPPED_AT

        val recording = recorder.stop(File(dir, "replay.mp4"))

        assertEquals(STOPPED_AT - firstFrameBeforeStopMs, recording.startedAtMs)

        val claimingNineSeconds = FakeShell().apply { ffprobeAnswer = "9.000\n"; pulledMp4 = mp4WithFrameTimes(firstFrameAfterBootUs); procUptime = deviceUptimeAtStop }
        now = SPAWNED_AT
        val otherRecorder = startedRecorder(claimingNineSeconds)
        now = STOPPED_AT
        assertEquals(STOPPED_AT - firstFrameBeforeStopMs, otherRecorder.stop(File(dir, "other/replay.mp4")).startedAtMs,
            "the length the file states is no part of it: it starts where its first frame says")
    }

    @Test
    fun `a first frame that would lie outside the recording is not believed — the start is guessed from the end as before`() {
        val frameBeforeRecorderStartedUs = 1_000_000L
        val shell = FakeShell().apply { ffprobeAnswer = "12.500\n"; pulledMp4 = mp4WithFrameTimes(frameBeforeRecorderStartedUs); procUptime = "2640.00 1234.56\n" }
        val recorder = startedRecorder(shell)
        now = STOPPED_AT

        assertEquals(STOPPED_AT - 12_500L, recorder.stop(File(dir, "replay.mp4")).startedAtMs)
        assertTrue(shell.ran.any { it.takeLast(2) == listOf("cat", "/proc/uptime") })
    }
}
