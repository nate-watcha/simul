package dev.nate.uiagent.cli

import dev.nate.uiagent.runProcess
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

internal object SiteFiles {

    private const val STEP_FRAMES_DIR = "steps"
    private const val RECORD_FRAMES_DIR = "record"
    private const val RESTORE_FRAME = "restore.jpg"
    private const val REPLAY_VIDEO = "replay.mp4"
    private const val RESTORE_VIDEO = "restore.mp4"
    private const val FFMPEG_TIMEOUT_MS = 30_000L

    private val FRAME_AFTER_ACTION = Regex("step\\d+-(\\d+)-(\\w+)-after\\.png$")

    class Frame(val caption: String, val src: String)

    class RecordFrames(val steps: Map<Int, String>, val actions: List<Frame>) {
        companion object { val NONE = RecordFrames(emptyMap(), emptyList()) }
    }

    fun frameNumber(step: Int) = step.toString().padStart(2, '0')

    fun stepFrame(r: ResultJson.Result, step: Int) = "${r.id}/$STEP_FRAMES_DIR/${frameNumber(step)}.jpg"

    fun writeJpeg(png: File, dest: File, width: Int): Boolean = runCatching {
        val src = ImageIO.read(png) ?: return false
        val height = (src.height.toLong() * width / src.width).toInt().coerceAtLeast(1)
        val scaled = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        scaled.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(src, 0, 0, width, height, null)
            dispose()
        }
        dest.parentFile?.mkdirs()
        ImageIO.write(scaled, "jpg", dest)
    }.getOrDefault(false)

    fun copyStepFrames(r: ResultJson.Result, out: File, opts: SitePages.Options, sub: String = STEP_FRAMES_DIR): Map<Int, String> {
        val dir = File(out, r.id)
        val thumbByStep = LinkedHashMap<Int, String>()
        for (s in r.steps) {
            val png = s.screenshot?.let { File(r.dir, it) }?.takeIf { it.isFile } ?: continue
            val jpg = "$sub/${frameNumber(s.n)}.jpg"
            if (writeJpeg(png, File(dir, jpg), opts.thumbWidth)) thumbByStep[s.n] = "${r.key}/$jpg"
        }
        r.restore?.screenshot?.let { File(r.dir, it) }?.takeIf { it.isFile }?.let { writeJpeg(it, File(dir, "$sub/$RESTORE_FRAME"), opts.thumbWidth) }
        return thumbByStep
    }

    fun restoreFrame(r: ResultJson.Result): String? = r.restore?.screenshot?.let { "${r.id}/$STEP_FRAMES_DIR/$RESTORE_FRAME" }

    fun copyVideo(r: ResultJson.Result, out: File): String? = copyRecording(r, r.video, out, REPLAY_VIDEO)

    fun copyRestoreVideo(r: ResultJson.Result, out: File): String? = copyRecording(r, r.restore?.video, out, RESTORE_VIDEO)

    private fun copyRecording(r: ResultJson.Result, video: ResultJson.Video?, out: File, name: String): String? {
        val src = video?.let { File(r.dir, it.file) }?.takeIf { it.isFile } ?: return null
        val dest = File(out, "${r.id}/$name")
        val builtInsideRunDir = dest.absoluteFile == src.absoluteFile
        if (!builtInsideRunDir) {
            dest.parentFile?.mkdirs()
            src.copyTo(dest, overwrite = true)
        }
        return "${r.key}/$name"
    }

    fun recordVideo(rec: ResultJson.Result, out: File): String? {
        val src = rec.video?.let { File(rec.dir, it.file) }?.takeIf { it.isFile } ?: return null
        val liesUnderThePages = src.absoluteFile.startsWith(out.absoluteFile)
        if (liesUnderThePages) {
            val pageDir = File(out, rec.feature).absoluteFile
            return pageDir.toPath().relativize(src.absoluteFile.toPath()).toString().replace(File.separatorChar, '/')
        }
        val dest = File(out, "${rec.id}/$RECORD_FRAMES_DIR/replay.mp4")
        dest.parentFile?.mkdirs()
        src.copyTo(dest, overwrite = true)
        return "${rec.key}/$RECORD_FRAMES_DIR/replay.mp4"
    }

    fun copyRecordFrames(rec: ResultJson.Result, out: File, opts: SitePages.Options): RecordFrames {
        val steps = copyStepFrames(rec, out, opts, sub = RECORD_FRAMES_DIR)
        val failed = rec.failedStepOf ?: return RecordFrames(steps, emptyList())
        val afterEachAction = failed.screenshots.mapNotNull { shot ->
            val (actionNumber, tool) = FRAME_AFTER_ACTION.find(shot)?.destructured ?: return@mapNotNull null
            val png = File(rec.dir, shot).takeIf { it.isFile } ?: return@mapNotNull null
            val jpg = "$RECORD_FRAMES_DIR/${frameNumber(failed.n)}-$actionNumber.jpg"
            if (writeJpeg(png, File(out, "${rec.id}/$jpg"), opts.thumbWidth)) Frame("$actionNumber $tool", "${rec.key}/$jpg") else null
        }
        return RecordFrames(steps, afterEachAction)
    }

    fun entryFrame(screen: Site.Screen, out: File, opts: SitePages.Options): String? {
        val rows = Site.rowsOf(screen.onPage)
        val scenariosThenWaysIn = rows.filterNot { it.isEntry } + rows.filter { it.isEntry }
        val (mp4, firstStepAtMs) = scenariosThenWaysIn.firstNotNullOfOrNull { row ->
            val t = row.timeline
            val recording = t.video?.let { File(t.dir, it.file) }?.takeIf { it.isFile }
            val firstStepAtMs = t.steps.firstOrNull { it.videoMs != null }?.videoMs
            if (recording != null && firstStepAtMs != null) recording to firstStepAtMs else null
        } ?: return null
        val dest = File(out, (if (screen.feature.isEmpty()) "" else "${screen.feature}/") + "_screen.jpg")
        dest.parentFile?.mkdirs()
        return runCatching {
            runProcess(listOf(opts.ffmpeg, "-y", "-loglevel", "error", "-ss", "%.3f".format(firstStepAtMs / 1000.0), "-i", mp4.path,
                "-frames:v", "1", "-vf", "scale=${opts.thumbWidth}:-2", "-q:v", "4", dest.path), FFMPEG_TIMEOUT_MS)
            "_screen.jpg".takeIf { dest.isFile && dest.length() > 0 }
        }.getOrNull()
    }
}
