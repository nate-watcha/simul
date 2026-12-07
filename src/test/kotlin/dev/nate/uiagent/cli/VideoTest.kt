package dev.nate.uiagent.cli

import dev.nate.uiagent.ProcessTimeout
import dev.nate.uiagent.Spawned

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A scripted `adb shell screenrecord`: blocks until the fake device gets SIGINT (or the test ends it). */
private class FakeSegment : Spawned {
    val done = CountDownLatch(1)
    var exit = 0
    override fun waitFor(timeoutMs: Long) = done.await(timeoutMs, TimeUnit.MILLISECONDS)
    override fun exitCode() = exit
    override fun destroy() { done.countDown() }
    fun finish(code: Int = 0) { exit = code; done.countDown() }
}

/** adb + ffmpeg as the recorder sees them: every argv is logged; pulls and joins create files. */
private class FakeShell {
    val spawned = mutableListOf<List<String>>()
    val segments = mutableListOf<FakeSegment>()
    val ran = mutableListOf<List<String>>()
    var ffmpeg = true
    /** What ffprobe answers for a duration query; null = no ffprobe on this machine. */
    var probe: String? = null

    fun spawn(argv: List<String>): Spawned {
        spawned += argv
        return FakeSegment().also { segments += it }
    }

    /** adb no longer answers: every command runs into its time limit. */
    var deviceGone = false
    /** What a pulled mp4 holds; null = a few bytes that are no video. */
    var mp4: ByteArray? = null
    /** What the device's `/proc/uptime` reads; null = it does not say. */
    var uptime: String? = null

    fun run(argv: List<String>, timeout: Long): String {
        ran += argv
        if (deviceGone && argv[0] == "adb") throw ProcessTimeout(argv, timeout)
        when {
            argv[0] == "adb" && argv[1] == "shell" && argv[2].startsWith("kill -2") ->
                segments.lastOrNull()?.takeIf { it.done.count > 0 }?.finish(0)
            argv[0] == "adb" && argv[1] == "pull" -> mp4?.let { File(argv[3]).writeBytes(it) } ?: File(argv[3]).writeText("mp4:" + argv[2])
            argv[0] == "adb" && argv.takeLast(2) == listOf("cat", "/proc/uptime") -> return uptime ?: ""
            argv[0] == "ffmpeg" -> {
                if (!ffmpeg) throw java.io.IOException("ffmpeg: No such file or directory")
                File(argv.last()).writeText("joined")
            }
            argv[0] == "ffprobe" -> return probe ?: throw java.io.IOException("ffprobe: No such file or directory")
        }
        return ""
    }
}

class VideoTest {

    private var now = 1_000_000L
    private fun recorder(shell: FakeShell, segmentSec: Int = 180) =
        ScreenRecorder(spawn = shell::spawn, run = shell::run, segmentSec = segmentSec, clock = { now })

    private fun waitForSegments(shell: FakeShell, n: Int) {
        val deadline = System.currentTimeMillis() + 5000
        while (shell.segments.size < n && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(n, shell.segments.size, "segments started")
    }

    @Test
    fun `records one segment, stops it with SIGINT on the device, pulls and cleans up`() {
        val shell = FakeShell()
        val rec = recorder(shell)
        rec.start()
        waitForSegments(shell, 1)
        val dir = kotlin.io.path.createTempDirectory("simul-video").toFile()
        val dest = File(dir, "run.mp4")

        val rec1 = rec.stop(dest)

        assertEquals(listOf(dest), rec1.files)
        assertEquals(dest, rec1.file)
        assertNull(rec.problem)
        assertEquals(1_000_000L, rec1.startedAtMs, "without ffprobe the spawn time is the best anchor")
        assertNull(rec1.durationMs)
        val argv = shell.spawned.single()
        assertEquals(listOf("adb", "shell", "screenrecord", "--time-limit", "180", "--bit-rate", "4M"), argv.dropLast(1))
        val remote = argv.last()
        assertTrue(remote.startsWith("/sdcard/simul-rec-") && remote.endsWith("-0.mp4"), remote)
        // the recorder on the device is interrupted (so the mp4 is finalised), not the adb client
        assertTrue(shell.ran.any { it == listOf("adb", "shell", "kill -2 \$(pidof screenrecord)") }, "SIGINT sent")
        assertTrue(shell.ran.any { it == listOf("adb", "pull", remote, dest.path) }, "pulled")
        assertTrue(shell.ran.any { it == listOf("adb", "shell", "rm", "-f", remote) }, "remote removed")
        assertEquals("mp4:$remote", dest.readText())
        dir.deleteRecursively()
    }

    @Test
    fun `a device that stopped answering is not signalled fifteen times nor pulled from`() {
        val shell = FakeShell().apply { deviceGone = true }
        val rec = recorder(shell)
        rec.start()
        waitForSegments(shell, 1)
        val dir = kotlin.io.path.createTempDirectory("simul-video").toFile()

        val r = rec.stop(File(dir, "run.mp4"))

        assertTrue(r.files.isEmpty())
        assertTrue(rec.problem!!.contains("stopped answering"), rec.problem)
        assertEquals(2, shell.ran.size, "two unanswered signals, then nothing more: ${shell.ran}")
        dir.deleteRecursively()
    }

    @Test
    fun `without ffmpeg the segments are kept as numbered parts`() {
        val shell = FakeShell().apply { ffmpeg = false }
        val rec = recorder(shell)
        rec.start()
        waitForSegments(shell, 1)
        shell.segments[0].finish(0)
        waitForSegments(shell, 2)
        val dir = kotlin.io.path.createTempDirectory("simul-video").toFile()

        val files = rec.stop(File(dir, "run.mp4")).files

        assertEquals(listOf("run-1.mp4", "run-2.mp4"), files.map { it.name })
        assertTrue(rec.problem!!.contains("join"), rec.problem)
        assertEquals(setOf("run-1.mp4", "run-2.mp4"), dir.list()!!.toSet())
        dir.deleteRecursively()
    }

    @Test
    fun `the recording's start is anchored from its end, so a step can be seeked to`() {
        val shell = FakeShell().apply { probe = "12.500\n" }
        val rec = recorder(shell)
        rec.start()
        waitForSegments(shell, 1)
        now = 1_020_000L // the scenario ran 20s; screenrecord took a moment to begin
        val dir = kotlin.io.path.createTempDirectory("simul-video").toFile()

        val r = rec.stop(File(dir, "replay.mp4"))

        assertEquals(12_500L, r.durationMs)
        assertEquals(1_020_000L - 12_500L, r.startedAtMs, "t=0 of the mp4 = the moment it was interrupted minus its length")
        dir.deleteRecursively()
    }

    /** A file as screenrecord writes it, as far as the frame times go: [before] bytes of video, then the marks. */
    private fun winscope(firstFrameElapsedUs: Long, v2: Boolean = true, legacy: Boolean = true, before: Int = 0): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun le(v: Long, bytes: Int) = repeat(bytes) { out.write((v shr (8 * it)).toInt() and 0xff) }
        out.write(ByteArray(before) { 0x23 }) // '#', the mark's own first byte, all the way up to it
        if (legacy) { out.write("#VV1NSC0PET1ME!#".toByteArray()); le(2, 4); le(firstFrameElapsedUs, 8); le(firstFrameElapsedUs + 16_000, 8) }
        if (v2) { out.write("#VV1NSC0PET1ME2#".toByteArray()); le(2, 4); le(1_796_000_000_000_000_000L, 8); le(2, 4); le(firstFrameElapsedUs * 1000, 8); le((firstFrameElapsedUs + 16_000) * 1000, 8) }
        out.write("moov".toByteArray())
        return out.toByteArray()
    }

    @Test
    fun `the time of the first frame is read out of the mp4 — either mark, wherever it lies`() {
        val dir = kotlin.io.path.createTempDirectory("simul-video").toFile()
        fun at(bytes: ByteArray) = firstFrameElapsedMs(File(dir, "v.mp4").apply { writeBytes(bytes) })

        assertEquals(2_627_511L, at(winscope(2_627_511_917L)))
        assertEquals(2_627_511L, at(winscope(2_627_511_917L, legacy = false)), "the newer mark alone, in ns")
        assertEquals(2_627_511L, at(winscope(2_627_511_917L, v2 = false)), "the older one alone, in µs")
        // past the first read, and straddling the end of it
        assertEquals(42L, at(winscope(42_000L, before = (1 shl 20) + 77)))
        assertEquals(42L, at(winscope(42_000L, before = (1 shl 20) - 5)))
        assertEquals(null, at("mp4 without the track".toByteArray()))
        assertEquals(null, firstFrameElapsedMs(File(dir, "missing.mp4")))
        dir.deleteRecursively()
    }

    @Test
    fun `the recording's start is its first frame's own time — the device's clock placed on this one`() {
        // the first frame was taken 2 627.5s after the device booted; the device now reads 2 640.0s, and here it is 1 020 000
        val shell = FakeShell().apply { probe = "12.500\n"; mp4 = winscope(2_627_500_000L); uptime = "2640.00 1234.56\n" }
        val rec = recorder(shell)
        rec.start()
        waitForSegments(shell, 1)
        now = 1_020_000L
        val dir = kotlin.io.path.createTempDirectory("simul-video").toFile()

        val r = rec.stop(File(dir, "replay.mp4"))

        // 12.5s before now on the device's clock — not `now − 12.5s of video`, which only happens to agree here
        assertEquals(1_020_000L - 12_500L, r.startedAtMs)
        dir.deleteRecursively()

        // the length the file states is no part of it: a file that claims 9s starts where its first frame says
        val other = FakeShell().apply { probe = "9.000\n"; mp4 = winscope(2_627_500_000L); uptime = "2640.00 1234.56\n" }
        val rec2 = recorder(other)
        now = 1_000_000L
        rec2.start()
        waitForSegments(other, 1)
        now = 1_020_000L
        val dir2 = kotlin.io.path.createTempDirectory("simul-video").toFile()
        assertEquals(1_020_000L - 12_500L, rec2.stop(File(dir2, "replay.mp4")).startedAtMs)
        dir2.deleteRecursively()
    }

    @Test
    fun `a first frame that would lie outside the recording is not believed — the start is guessed from the end as before`() {
        // the device's clock puts the first frame before the recorder was even started
        val shell = FakeShell().apply { probe = "12.500\n"; mp4 = winscope(1_000_000L); uptime = "2640.00 1234.56\n" }
        val rec = recorder(shell)
        rec.start()
        waitForSegments(shell, 1)
        now = 1_020_000L
        val dir = kotlin.io.path.createTempDirectory("simul-video").toFile()

        assertEquals(1_020_000L - 12_500L + 0, rec.stop(File(dir, "replay.mp4")).startedAtMs)
        assertTrue(shell.ran.any { it.takeLast(2) == listOf("cat", "/proc/uptime") })
        dir.deleteRecursively()
    }
}
