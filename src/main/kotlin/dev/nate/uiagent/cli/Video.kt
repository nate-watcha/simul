package dev.nate.uiagent.cli

import dev.nate.uiagent.ProcessTimeout
import dev.nate.uiagent.Spawned
import dev.nate.uiagent.device.adbCommand
import dev.nate.uiagent.runProcess
import dev.nate.uiagent.spawnProcess
import java.io.File
import java.io.RandomAccessFile

/**
 * Records the device screen for the duration of a scenario with `adb shell screenrecord`.
 *
 * screenrecord caps one recording at 180s on most Android versions, so the recorder runs it
 * in segments on a background thread: when a segment ends by itself the next one starts, and
 * [stop] stitches the segments back together (ffmpeg concat — without ffmpeg the parts are
 * kept side by side). Stopping means SIGINT to the recorder *on the device*: killing the local
 * adb client would leave an mp4 without its moov atom, unreadable by anything.
 *
 * The recording is a timeline the report seeks into (click a step → the video jumps there),
 * so [stop] also returns where the mp4's t=0 sits on the wall clock. screenrecord says so itself:
 * it writes every frame's time on the device's elapsed-realtime clock into the mp4
 * ([firstFrameElapsedMs]), and the device is asked what that clock reads now ([clockOffsetMs]).
 * Without either — an Android from before that metadata, a device that does not answer — the
 * start is guessed from the end, `stoppedAt − duration`, or is the spawn time. That guess was the
 * only anchor once and was off by up to a second either way: the length an mp4 states ends one
 * made-up frame interval after its last frame (the muxer gives the last frame the length of the
 * one before), and a screen that stood still before the interrupt left no frame to say so — so a
 * step's last frame in the report was the next step's (stone, 2026-12-08: 13 replays, −0.97s…+0.47s).
 */
class ScreenRecorder(
    private val adbBin: String = "adb",
    private val ffmpegBin: String = "ffmpeg",
    private val ffprobeBin: String = "ffprobe",
    private val segmentSec: Int = 180,
    private val bitRate: String = "4M",
    private val spawn: (List<String>) -> Spawned = ::spawnProcess,
    private val run: (List<String>, Long) -> String = { argv, timeout -> runProcess(argv, timeout) },
    private val clock: () -> Long = System::currentTimeMillis,
    /** The device recorded, when the run is over several (see [adbCommand]). */
    private val serial: String? = null,
) {
    private fun adb(vararg args: String): List<String> = adbCommand(adbBin, serial, *args)

    private val stamp = System.currentTimeMillis()
    private val remotes = mutableListOf<String>()
    @Volatile private var stopping = false
    @Volatile private var thread: Thread? = null
    @Volatile private var current: Spawned? = null
    @Volatile private var spawnedAt = 0L

    /** Why recording stopped early or produced nothing, for the run log; null when all went well. */
    @Volatile var problem: String? = null
        private set

    /** What a finished recording is: the files, and where its t=0 lies on the wall clock. */
    class Recording(val files: List<File>, val startedAtMs: Long, val durationMs: Long?) {
        /** The one playable file when the segments were joined (or there was only one). */
        val file: File? get() = files.singleOrNull()
    }

    fun start() {
        check(thread == null) { "recorder already started" }
        spawnedAt = clock()
        thread = Thread(::loop, "simul-screenrecord").apply { isDaemon = true; start() }
    }

    private fun loop() {
        var n = 0
        while (!stopping) {
            val remote = "/sdcard/simul-rec-$stamp-${n++}.mp4"
            val p = try {
                spawn(adb("shell", "screenrecord", "--time-limit", "$segmentSec", "--bit-rate", bitRate, remote))
            } catch (e: Exception) {
                problem = "could not start screenrecord: ${e.message}"
                return
            }
            synchronized(remotes) { remotes += remote }
            current = p
            while (!p.waitFor(1000)) { /* a segment runs until its time limit or our SIGINT */ }
            if (p.exitCode() != 0 && !stopping) {
                problem = "screenrecord exited with ${p.exitCode()} (not supported on this device?)"
                return
            }
        }
    }

    /**
     * Stop recording and pull the result into [dest] (`replay.mp4`). The recording's files are
     * normally just [dest]; the numbered parts when several segments could not be joined; empty
     * when nothing was recorded (see [problem]).
     */
    fun stop(dest: File): Recording {
        val t = thread ?: return Recording(emptyList(), spawnedAt, null)
        stopping = true
        // The recorder may be between two segments, so keep signalling until the thread is
        // done; each attempt is cheap and the loop above exits right after the segment does.
        var tries = 0
        var unanswered = 0
        while (t.isAlive && tries++ < 15 && unanswered < 2) {
            val sent = runCatching { run(adb("shell", "kill -2 \$(pidof screenrecord)"), 5_000) }
            if (sent.exceptionOrNull() is ProcessTimeout) unanswered++ else unanswered = 0
            t.join(1000)
        }
        val stoppedAt = clock()
        if (t.isAlive) {
            current?.destroy()
            t.join(3000)
        }
        // adb itself is gone: every further signal, pull and rm would only sit out its time limit
        if (unanswered >= 2) {
            problem = "the device stopped answering — the recording was left on it"
            return Recording(emptyList(), spawnedAt, null)
        }

        val clockOffset = clockOffsetMs()
        dest.parentFile?.mkdirs()
        val segments = synchronized(remotes) { remotes.toList() }
        val parts = mutableListOf<File>()
        for ((i, remote) in segments.withIndex()) {
            val local = if (segments.size == 1) dest else File(dest.parentFile, "${dest.nameWithoutExtension}-${i + 1}.mp4")
            val pulled = runCatching { run(adb("pull", remote, local.path), 120_000) }.isSuccess && local.length() > 0
            runCatching { run(adb("shell", "rm", "-f", remote), 5_000) }
            if (pulled) parts += local else local.delete()
        }
        if (parts.isEmpty()) {
            if (problem == null) problem = "nothing was recorded"
            return Recording(emptyList(), spawnedAt, null)
        }
        val firstFrame = firstFrameElapsedMs(parts.first())
        val files = when {
            parts.size == 1 -> { if (parts[0] != dest) parts[0].renameTo(dest); listOf(dest) }
            else -> concat(parts, dest)
        }
        val duration = files.singleOrNull()?.let(::probeDurationMs)
        // the first frame's own time, when the file and the device tell it — and it lies inside the recording
        val told = firstFrame?.let { at -> clockOffset?.let { at + it } }?.takeIf { it in spawnedAt..stoppedAt }
        val startedAt = told ?: if (duration != null) stoppedAt - duration else spawnedAt
        return Recording(files, startedAt, duration)
    }

    /**
     * Host wall clock minus the device's elapsed-realtime clock, in ms: `/proc/uptime` is that clock (boot time,
     * sleep included, to 10ms). The answer is placed in the middle of its round trip, and of a few the quickest
     * is kept — half of it is all the placing can be off by. Null when the device does not say.
     */
    private fun clockOffsetMs(): Long? = (1..3).mapNotNull {
        val asked = clock()
        val up = runCatching { run(adb("shell", "cat", "/proc/uptime"), 5_000) }.getOrNull()
            ?.trim()?.substringBefore(' ')?.toDoubleOrNull() ?: return@mapNotNull null
        val answered = clock()
        (answered - asked) to ((asked + answered) / 2 - (up * 1000).toLong())
    }.minByOrNull { it.first }?.second

    /** The playable length of [mp4] via ffprobe; null without ffprobe or when it cannot read the file. */
    fun probeDurationMs(mp4: File): Long? = runCatching {
        run(listOf(ffprobeBin, "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", mp4.path), 30_000)
            .trim().toDoubleOrNull()?.let { (it * 1000).toLong() }
    }.getOrNull()

    /** Join [parts] into [dest] losslessly (same encoder settings); keep the parts if ffmpeg is unavailable. */
    private fun concat(parts: List<File>, dest: File): List<File> {
        val list = File(dest.parentFile, "${dest.nameWithoutExtension}-parts.txt")
        list.writeText(parts.joinToString("\n") { "file '${it.absolutePath.replace("'", "'\\''")}'" } + "\n")
        val joined = runCatching {
            run(listOf(ffmpegBin, "-y", "-loglevel", "error", "-f", "concat", "-safe", "0", "-i", list.path, "-c", "copy", dest.path), 120_000)
        }.isSuccess && dest.length() > 0
        list.delete()
        if (!joined) {
            problem = "ffmpeg could not join ${parts.size} segments — kept as parts"
            dest.delete()
            return parts
        }
        parts.forEach { it.delete() }
        return listOf(dest)
    }
}

/**
 * When the first frame of a screenrecord [mp4] was taken, in ms on the device's elapsed-realtime clock — read out
 * of the file. screenrecord writes the time of every frame into a track of its own, for Winscope to line the
 * video up with its traces: `#VV1NSC0PET1ME2#`, a version (4 bytes), an offset to the wall clock (8), the frame
 * count (4), then each frame in ns; and, on every Android that has either, the older `#VV1NSC0PET1ME!#`, the
 * frame count (4), then each frame in µs. All little endian. Null when the file carries neither.
 */
internal fun firstFrameElapsedMs(mp4: File): Long? = runCatching {
    val magic = "#VV1NSC0PET1ME".toByteArray(Charsets.US_ASCII)
    RandomAccessFile(mp4, "r").use { f ->
        fun le(bytes: Int): Long { var v = 0L; for (i in 0 until bytes) v = v or (f.read().toLong() and 0xff shl (8 * i)); return v }
        val buf = ByteArray(1 shl 20)
        var base = 0L
        while (base < f.length()) {
            f.seek(base)
            val n = f.read(buf)
            if (n < magic.size) break
            var i = 0
            while (i <= n - magic.size) {
                if (buf[i] == magic[0] && magic.indices.all { buf[i + it] == magic[it] }) {
                    f.seek(base + i + magic.size)
                    val kind = f.read().toChar()
                    f.read() // the closing '#'
                    val perMs = when (kind) {
                        '2' -> { f.skipBytes(12); 1_000_000L }
                        '!' -> 1_000L
                        else -> 0L
                    }
                    if (perMs > 0 && le(4) > 0) return@runCatching le(8) / perMs
                }
                i++
            }
            // a mark that straddles two reads is found on the next one
            base += (n - magic.size + 1).coerceAtLeast(1)
        }
        null
    }
}.getOrNull()

