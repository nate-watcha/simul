package dev.nate.uiagent.cli

import dev.nate.uiagent.ProcessTimeout
import dev.nate.uiagent.Spawned
import dev.nate.uiagent.device.adbCommand
import dev.nate.uiagent.runProcess
import dev.nate.uiagent.spawnProcess
import java.io.File
import java.io.RandomAccessFile

private const val ADB = "adb"
private const val FFMPEG = "ffmpeg"
private const val FFPROBE = "ffprobe"
private const val SCREENRECORD_MAX_SECONDS = 180
private const val BIT_RATE = "4M"
private const val MAX_INTERRUPTS = 15
private const val MAX_UNANSWERED_INTERRUPTS = 2
private const val CLOCK_SAMPLES = 3

class ScreenRecorder(
    private val spawn: (List<String>) -> Spawned = ::spawnProcess,
    private val run: (List<String>, Long) -> String = { argv, timeout -> runProcess(argv, timeout) },
    private val clock: () -> Long = System::currentTimeMillis,
    private val serial: String? = null,
) {
    private fun adb(vararg args: String): List<String> = adbCommand(ADB, serial, *args)

    private val remoteNameStamp = System.currentTimeMillis()
    private val remoteSegments = mutableListOf<String>()
    @Volatile private var stopping = false
    @Volatile private var thread: Thread? = null
    @Volatile private var currentSegment: Spawned? = null
    @Volatile private var spawnedAt = 0L

    @Volatile var problem: String? = null
        private set

    class Recording(val files: List<File>, val startedAtMs: Long, val durationMs: Long?) {
        val file: File? get() = files.singleOrNull()
    }

    fun start() {
        check(thread == null) { "recorder already started" }
        spawnedAt = clock()
        thread = Thread(::recordSegments, "simul-screenrecord").apply { isDaemon = true; start() }
    }

    private fun recordSegments() {
        var segmentIndex = 0
        while (!stopping) {
            val remote = "/sdcard/simul-rec-$remoteNameStamp-${segmentIndex++}.mp4"
            val segment = try {
                spawn(adb("shell", "screenrecord", "--time-limit", "$SCREENRECORD_MAX_SECONDS", "--bit-rate", BIT_RATE, remote))
            } catch (e: Exception) {
                problem = "could not start screenrecord: ${e.message}"
                return
            }
            synchronized(remoteSegments) { remoteSegments += remote }
            currentSegment = segment
            do {
                val exited = segment.waitFor(1000)
            } while (!exited)
            if (segment.exitCode() != 0 && !stopping) {
                problem = "screenrecord exited with ${segment.exitCode()} (not supported on this device?)"
                return
            }
        }
    }

    fun stop(dest: File): Recording {
        val recorder = thread ?: return nothingRecorded()
        stopping = true
        val deviceAnswers = interruptScreenrecordOnDevice(recorder)
        val stoppedAt = clock()
        if (recorder.isAlive) {
            currentSegment?.destroy()
            recorder.join(3000)
        }
        if (!deviceAnswers) {
            problem = "the device stopped answering — the recording was left on it"
            return nothingRecorded()
        }

        val hostMinusDeviceClock = hostMinusDeviceElapsedRealtimeMs()
        val parts = pullSegments(dest)
        if (parts.isEmpty()) {
            if (problem == null) problem = "nothing was recorded"
            return nothingRecorded()
        }
        val firstFrameOnDeviceClock = firstFrameElapsedMs(parts.first())
        val files = if (parts.size == 1) {
            if (parts[0] != dest) parts[0].renameTo(dest)
            listOf(dest)
        } else {
            concat(parts, dest)
        }
        val duration = files.singleOrNull()?.let(::probeDurationMs)
        val firstFrameAt = firstFrameOnDeviceClock
            ?.let { onDevice -> hostMinusDeviceClock?.let { onDevice + it } }
            ?.takeIf { it in spawnedAt..stoppedAt }
        val startedAt = firstFrameAt ?: if (duration != null) stoppedAt - duration else spawnedAt
        return Recording(files, startedAt, duration)
    }

    private fun nothingRecorded() = Recording(emptyList(), spawnedAt, null)

    // SIGINT to screenrecord on the device makes it finish the mp4 (the moov atom); killing the local adb client leaves an unreadable file
    private fun interruptScreenrecordOnDevice(recorder: Thread): Boolean {
        var tries = 0
        var unanswered = 0
        while (recorder.isAlive && tries++ < MAX_INTERRUPTS && unanswered < MAX_UNANSWERED_INTERRUPTS) {
            val sent = runCatching { run(adb("shell", "kill -2 \$(pidof screenrecord)"), 5_000) }
            if (sent.exceptionOrNull() is ProcessTimeout) unanswered++ else unanswered = 0
            recorder.join(1000)
        }
        return unanswered < MAX_UNANSWERED_INTERRUPTS
    }

    private fun pullSegments(dest: File): List<File> {
        dest.parentFile?.mkdirs()
        val remotes = synchronized(remoteSegments) { remoteSegments.toList() }
        val pulledParts = mutableListOf<File>()
        for ((i, remote) in remotes.withIndex()) {
            val local = if (remotes.size == 1) dest else File(dest.parentFile, "${dest.nameWithoutExtension}-${i + 1}.mp4")
            val pulled = runCatching { run(adb("pull", remote, local.path), 120_000) }.isSuccess && local.length() > 0
            runCatching { run(adb("shell", "rm", "-f", remote), 5_000) }
            if (pulled) pulledParts += local else local.delete()
        }
        return pulledParts
    }

    private fun hostMinusDeviceElapsedRealtimeMs(): Long? = (1..CLOCK_SAMPLES).mapNotNull {
        val asked = clock()
        val deviceElapsedSec = runCatching { run(adb("shell", "cat", "/proc/uptime"), 5_000) }.getOrNull()
            ?.trim()?.substringBefore(' ')?.toDoubleOrNull() ?: return@mapNotNull null
        val answered = clock()
        val roundTripMs = answered - asked
        val midpointOfRoundTrip = (asked + answered) / 2
        roundTripMs to midpointOfRoundTrip - (deviceElapsedSec * 1000).toLong()
    }.minByOrNull { (roundTripMs, _) -> roundTripMs }?.second

    private fun probeDurationMs(mp4: File): Long? = runCatching {
        run(listOf(FFPROBE, "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", mp4.path), 30_000)
            .trim().toDoubleOrNull()?.let { (it * 1000).toLong() }
    }.getOrNull()

    private fun concat(parts: List<File>, dest: File): List<File> {
        val partsList = File(dest.parentFile, "${dest.nameWithoutExtension}-parts.txt")
        partsList.writeText(parts.joinToString("\n") { "file '${it.absolutePath.replace("'", "'\\''")}'" } + "\n")
        val joined = runCatching {
            run(listOf(FFMPEG, "-y", "-loglevel", "error", "-f", "concat", "-safe", "0", "-i", partsList.path, "-c", "copy", dest.path), 120_000)
        }.isSuccess && dest.length() > 0
        partsList.delete()
        if (!joined) {
            problem = "ffmpeg could not join ${parts.size} segments — kept as parts"
            dest.delete()
            return parts
        }
        parts.forEach { it.delete() }
        return listOf(dest)
    }
}

private val FRAME_TIMES_MAGIC = "#VV1NSC0PET1ME".toByteArray(Charsets.US_ASCII)
private const val FRAME_TIMES_IN_NANOS = '2'
private const val FRAME_TIMES_IN_MICROS = '!'
private const val MAGIC_CLOSING_BYTES = 1
private const val VERSION_AND_WALL_CLOCK_OFFSET_BYTES = 12
private const val FRAME_COUNT_BYTES = 4
private const val FRAME_TIME_BYTES = 8
private const val SCAN_WINDOW_BYTES = 1 shl 20

// screenrecord writes each frame's elapsed-realtime into the mp4 for Winscope: the magic, the unit's mark, '#', then the fields named above
internal fun firstFrameElapsedMs(mp4: File): Long? = runCatching {
    RandomAccessFile(mp4, "r").use { file ->
        val window = ByteArray(SCAN_WINDOW_BYTES)
        val overlapForStraddlingMagic = FRAME_TIMES_MAGIC.size - 1
        var windowStart = 0L
        while (windowStart < file.length()) {
            file.seek(windowStart)
            val read = file.read(window)
            if (read < FRAME_TIMES_MAGIC.size) break
            for (i in 0..read - FRAME_TIMES_MAGIC.size) {
                if (!window.hasFrameTimesMagicAt(i)) continue
                file.seek(windowStart + i + FRAME_TIMES_MAGIC.size)
                file.firstFrameMsAfterMagic()?.let { return@runCatching it }
            }
            windowStart += (read - overlapForStraddlingMagic).coerceAtLeast(1)
        }
        null
    }
}.getOrNull()

private fun ByteArray.hasFrameTimesMagicAt(index: Int): Boolean =
    FRAME_TIMES_MAGIC.indices.all { this[index + it] == FRAME_TIMES_MAGIC[it] }

private fun RandomAccessFile.firstFrameMsAfterMagic(): Long? {
    val unit = read().toChar()
    skipBytes(MAGIC_CLOSING_BYTES)
    val unitsPerMs = when (unit) {
        FRAME_TIMES_IN_NANOS -> {
            skipBytes(VERSION_AND_WALL_CLOCK_OFFSET_BYTES)
            1_000_000L
        }
        FRAME_TIMES_IN_MICROS -> 1_000L
        else -> return null
    }
    val frameCount = readLittleEndian(FRAME_COUNT_BYTES)
    return if (frameCount > 0) readLittleEndian(FRAME_TIME_BYTES) / unitsPerMs else null
}

private fun RandomAccessFile.readLittleEndian(bytes: Int): Long {
    var value = 0L
    for (i in 0 until bytes) value = value or ((read().toLong() and 0xff) shl (8 * i))
    return value
}
