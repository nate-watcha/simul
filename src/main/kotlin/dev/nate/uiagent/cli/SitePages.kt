package dev.nate.uiagent.cli

import java.io.File

object SitePages {

    class Options(
        val appName: String? = null,
        val thumbWidth: Int = 360,
        val text: ReportText = ReportText.En,
        val ffmpeg: String = "ffmpeg",
    )

    class Built(val index: File, val pages: List<File>, val rows: List<Site.Row>, val screens: List<File> = emptyList(), val text: ReportText = ReportText.En) {
        val failed get() = rows.count { it.kind == Site.Kind.FAILED }
        val recordFailed get() = rows.count { it.recordFailed }
        val notRestored get() = rows.count { it.restoreCheck?.status == OutcomeStatus.FAILED }

        fun counts(): String = Site.Kind.entries.mapNotNull { kind ->
            val count = rows.count { it.kind == kind }
            val ofWhichRecordings = if (kind == Site.Kind.FAILED && recordFailed > 0) " (${text.recordFailed} $recordFailed)" else ""
            if (count == 0 && kind != Site.Kind.PASSED) null else "${text.kind(kind)} $count$ofWhichRecordings"
        }.plus(listOfNotNull("${text.restoreFailed} $notRestored".takeIf { notRestored > 0 })).joinToString(" · ")
    }

    fun build(runDir: File, out: File, opts: Options = Options()): Built {
        val run = Site.load(runDir)
        val rows = Site.classify(run, opts.text.entry)
        val kit = SiteKit(opts.text, rows)
        out.mkdirs()
        val recordFrames = rows.associate { it.id to (it.recordTimeline?.let { rec -> SiteFiles.copyRecordFrames(rec, out, opts) } ?: SiteFiles.RecordFrames.NONE) }
        val scenarioPages = rows.map { row -> kit.renderDetail(run, row, rows, out, opts, recordFrames.getValue(row.id)) }
        val screenPages = Site.pages(kit.screens).map { screen -> kit.renderScreen(run, screen, out, opts, SiteFiles.entryFrame(screen, out, opts)) }
        val index = File(out, "index.html").apply { writeText(kit.renderHome(run, rows, opts, recordFrames)) }
        return Built(index, scenarioPages, rows, screenPages, opts.text)
    }

    fun pageFile(out: File, r: ResultJson.Result) = File(out, pageOf(r))

    fun screenFile(out: File, feature: String) = File(out, screenPageOf(feature))

    internal fun pageOf(r: ResultJson.Result) = r.id + ".html"
    internal fun screenPageOf(feature: String) = (if (feature.isEmpty()) "" else "$feature/") + "_screen.html"
}
