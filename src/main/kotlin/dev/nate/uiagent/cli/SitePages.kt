package dev.nate.uiagent.cli

import java.io.File

/**
 * Renders a loaded run (see [Site]) as pages — the HTML report of docs/ci.md:
 *
 *  1. Home: `index.html` — a checklist: the verdict with every check as a cell, the failures as rows (where it
 *     is, the step it stopped on, why, its frame), then the run as a table of screens that opens to each screen's
 *     scenarios and what they confirm. A screen is a group directory; a check is a `## title` section, or the
 *     scenario itself without sections ([Site.Check]).
 *  2. Screen: `<feature>/_screen.html` — the screen's spec: the frame it is entered on (`_screen.jpg`, cut from a
 *     recording) and its ways in (`setup`), then each scenario's prose and its checks as sentences with a verdict,
 *     opening to their steps.
 *  3. Scenario detail: `<feature>/<name>.<state>.html` — the md prose, the states, the steps (the failed
 *     one expanded with expected/found evidence and logcat) beside the replay: a `<video>` of replay.mp4
 *     with a step-coloured progress bar; clicking a step or a segment seeks the video to that step's
 *     `video_ms`. Without a recording the frame shows the step's screenshot instead. When tonight's LLM
 *     recording failed, the page is about *that* timeline (the agent's steps, the failed one with its
 *     actions and their frames, `record/NN.jpg`) with the recording's own mp4, and the replay of the committed
 *     trace is folded under it. A scenario with `## title` sections shows its steps under them — one foldable,
 *     numbered block per section in the order they ran, with its prose and status, the preparation (`setup: ensure`) ahead
 *     of them with what the model found or did; each block has a player of its own, playing that section's part
 *     of the run's one recording.
 *
 * Pages are self-contained apart from their assets beside them: `<name>.<state>/replay.mp4`,
 * `steps/NN.jpg` and `record/NN.jpg` (downscaled screenshots). Built inside the run directory itself
 * (`simul run --runs` does this; the page's asset directory *is* the scenario's directory) nothing is copied but the JPEGs.
 *
 * This is the way in. The pages are drawn by the functions of a [SiteKit] — what they share — a file each:
 * SiteHome.kt, SiteScreen.kt (with SiteModes.kt and SiteScenarios.kt) and SiteDetail.kt (with SiteSteps.kt); the
 * files beside the pages are [SiteFiles], the stylesheet and the scripts [SiteAssets].
 */
object SitePages {

    class Options(
        /** What the pages call the app (`--title`); default the package name from run.json. */
        val appName: String? = null,
        val thumbWidth: Int = 360,
        /** The language the pages speak of their own (config.yaml `report.lang`). */
        val text: ReportText = ReportText.En,
        /** Cuts a screen's entry frame out of a recording; the pages do without when it is not installed. */
        val ffmpeg: String = "ffmpeg",
    )

    /** [pages] are the scenarios' own pages, one per row; [screens] the page of each screen. */
    class Built(val index: File, val pages: List<File>, val rows: List<Site.Row>, val screens: List<File> = emptyList(), val text: ReportText = ReportText.En) {
        val failed get() = rows.count { it.kind == Site.Kind.FAILED }
        val recordFailed get() = rows.count { it.recordFailed }
        /** `실패 2 (녹화 실패 1) · 안 돌림 1 · 통과 7` */
        fun counts(): String = Site.Kind.entries.mapNotNull { k ->
            rows.count { it.kind == k }.let { n ->
                if (n == 0 && k != Site.Kind.PASSED) null
                else "${text.kind(k)} $n" + (if (k == Site.Kind.FAILED && recordFailed > 0) " (${text.recordFailed} $recordFailed)" else "")
            }
        }.joinToString(" · ")
    }

    /** Reads the run in [runDir] and writes its pages under [out]: every scenario's, every screen's, then the first page. */
    fun build(runDir: File, out: File, opts: Options = Options()): Built {
        val run = Site.load(runDir)
        val rows = Site.classify(run, opts.text.entry)
        val kit = SiteKit(opts.text, rows)
        out.mkdirs()
        val frames = rows.associate { it.id to (it.recordTimeline?.let { rec -> SiteFiles.copyRecordFrames(rec, out, opts) } ?: SiteFiles.RecordFrames.NONE) }
        val pages = rows.map { row -> kit.renderDetail(run, row, rows, out, opts, frames.getValue(row.id)) }
        // a part and a tab are read on the page of the screen they belong to: only a root and a screen opened from another have one
        val screenPages = Site.pages(kit.screens).map { s -> kit.renderScreen(run, s, out, opts, SiteFiles.entryFrame(s, out, opts)) }
        val index = File(out, "index.html").apply { writeText(kit.renderHome(run, rows, opts, frames)) }
        return Built(index, pages, rows, screenPages, opts.text)
    }

    /** The scenario's own page under [out]: `<feature>/<name>.<state>.html`. */
    fun pageFile(out: File, r: ResultJson.Result) = File(out, pageOf(r))

    /** A screen's own page under [out]: `<feature>/_screen.html`. */
    fun screenFile(out: File, feature: String) = File(out, screenPageOf(feature))

    /** A scenario's page and a screen's, from the run's root. */
    internal fun pageOf(r: ResultJson.Result) = r.id + ".html"
    internal fun screenPageOf(feature: String) = (if (feature.isEmpty()) "" else "$feature/") + "_screen.html"
}
