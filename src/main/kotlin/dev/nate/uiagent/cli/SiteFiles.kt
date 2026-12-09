package dev.nate.uiagent.cli

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * What the pages keep beside them on disk ([SitePages]): each step's frame as a downscaled JPEG, the recordings, the
 * frame a screen is entered on. Nothing here writes HTML.
 */
internal object SiteFiles {

    /** One picture of a recording beside its page, with what to call it. */
    class Frame(val caption: String, val src: String)

    /**
     * A failed recording's pictures, copied as `<id>/record/…jpg`: the frame each step ended on (by step number) and,
     * for the step it stopped on, the frame after each action the agent took there.
     */
    class RecordFrames(val steps: Map<Int, String>, val actions: List<Frame>) {
        companion object { val NONE = RecordFrames(emptyMap(), emptyList()) }
    }

    /** `07`: a step's number as its frame's file is named. */
    fun nn(n: Int) = n.toString().padStart(2, '0')

    /** Downscale a PNG screenshot to a JPEG of [width] px; false when unreadable. */
    fun writeJpeg(png: File, dest: File, width: Int): Boolean = runCatching {
        val src = ImageIO.read(png) ?: return false
        val h = (src.height.toLong() * width / src.width).toInt().coerceAtLeast(1)
        val dst = BufferedImage(width, h, BufferedImage.TYPE_INT_RGB)
        dst.createGraphics().apply {
            setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(src, 0, 0, width, h, null)
            dispose()
        }
        dest.parentFile?.mkdirs()
        ImageIO.write(dst, "jpg", dest)
    }.getOrDefault(false)

    /** Copy a result's step frames next to its page as `<out>/<id>/<sub>/NN.jpg`; returns the relative thumbnail per step n. */
    fun copyAssets(r: ResultJson.Result, out: File, opts: SitePages.Options, sub: String = "steps"): Map<Int, String> {
        val dir = File(out, r.id)
        val thumbs = LinkedHashMap<Int, String>()
        for (s in r.steps) {
            val png = s.screenshot?.let { File(r.dir, it) }?.takeIf { it.isFile } ?: continue
            val rel = "${r.key}/$sub/${nn(s.n)}.jpg"
            if (writeJpeg(png, File(dir, "$sub/${nn(s.n)}.jpg"), opts.thumbWidth)) thumbs[s.n] = rel
        }
        // a way in's screen as it was once the app had been killed and reopened ([restoreFrame])
        r.restore?.screenshot?.let { File(r.dir, it) }?.takeIf { it.isFile }?.let { writeJpeg(it, File(dir, "$sub/restore.jpg"), opts.thumbWidth) }
        return thumbs
    }

    /** Where [copyAssets] puts the frame of [r]'s restore check, from the report's root; null when the run took none. */
    fun restoreFrame(r: ResultJson.Result): String? = r.restore?.screenshot?.let { "${r.id}/steps/restore.jpg" }

    fun copyVideo(r: ResultJson.Result, out: File): String? {
        val src = r.video?.let { File(r.dir, it.file) }?.takeIf { it.isFile } ?: return null
        val dest = File(out, "${r.id}/replay.mp4")
        if (dest.absoluteFile != src.absoluteFile) {   // built inside the run directory: already there
            dest.parentFile?.mkdirs()
            src.copyTo(dest, overwrite = true)
        }
        return "${r.key}/replay.mp4"
    }

    /**
     * A failed recording's mp4 for its page: left where it lies and linked relatively when the pages are built inside the
     * run directory (`../record/<id>/replay.mp4` — minutes of LLM run are not copied twice into the artifact), copied to
     * `<id>/record/replay.mp4` otherwise.
     */
    fun recordVideo(rec: ResultJson.Result, out: File): String? {
        val src = rec.video?.let { File(rec.dir, it.file) }?.takeIf { it.isFile } ?: return null
        val pageDir = File(out, rec.feature).absoluteFile
        if (src.absoluteFile.startsWith(out.absoluteFile)) return pageDir.toPath().relativize(src.absoluteFile.toPath()).toString().replace(File.separatorChar, '/')
        val dest = File(out, "${rec.id}/record/replay.mp4")
        dest.parentFile?.mkdirs()
        src.copyTo(dest, overwrite = true)
        return "${rec.key}/record/replay.mp4"
    }

    private val ACTION_FRAME = Regex("step\\d+-(\\d+)-(\\w+)-after\\.png$")

    /** The frames of a failed recording (see [RecordFrames]): `record/NN.jpg` per step, `record/NN-k.jpg` per action of the failed step. */
    fun copyRecordFrames(rec: ResultJson.Result, out: File, opts: SitePages.Options): RecordFrames {
        val steps = copyAssets(rec, out, opts, sub = "record")
        val failed = rec.failedStepOf ?: return RecordFrames(steps, emptyList())
        val actions = failed.screenshots.mapNotNull { shot ->
            val m = ACTION_FRAME.find(shot) ?: return@mapNotNull null
            val png = File(rec.dir, shot).takeIf { it.isFile } ?: return@mapNotNull null
            val name = "record/${nn(failed.n)}-${m.groupValues[1]}.jpg"
            if (writeJpeg(png, File(out, "${rec.id}/$name"), opts.thumbWidth)) Frame("${m.groupValues[1]} ${m.groupValues[2]}", "${rec.key}/$name") else null
        }
        return RecordFrames(steps, actions)
    }

    /**
     * The frame a screen is entered on — cut from a recording of one of its scenarios at the moment its first step
     * began (the recording starts when setup is done) — as `<feature>/_screen.jpg`; null without a recording or ffmpeg.
     */
    fun entryFrame(screen: Site.Screen, out: File, opts: SitePages.Options): String? {
        // a scenario's recording starts on the screen; the way in's starts where the app was opened, before it got there
        // a screen that only holds its parts is seen through the first of them that was recorded
        val its = Site.rowsOf(screen.onPage)
        for (row in its.filterNot { it.isEntry } + its.filter { it.isEntry }) {
            val t = row.timeline
            val mp4 = t.video?.let { File(t.dir, it.file) }?.takeIf { it.isFile } ?: continue
            val at = t.steps.firstOrNull { it.videoMs != null }?.videoMs ?: continue
            val dest = File(out, (if (screen.feature.isEmpty()) "" else "${screen.feature}/") + "_screen.jpg")
            dest.parentFile?.mkdirs()
            // one try: without ffmpeg, or with a file it cannot read, the other scenarios would fail the same way
            return runCatching {
                dev.nate.uiagent.runProcess(listOf(opts.ffmpeg, "-y", "-loglevel", "error", "-ss", "%.3f".format(at / 1000.0), "-i", mp4.path,
                    "-frames:v", "1", "-vf", "scale=${opts.thumbWidth}:-2", "-q:v", "4", dest.path), 30_000)
                "_screen.jpg".takeIf { dest.isFile && dest.length() > 0 }
            }.getOrNull()
        }
        return null
    }
}
