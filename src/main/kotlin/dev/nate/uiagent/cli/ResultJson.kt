package dev.nate.uiagent.cli

import dev.nate.uiagent.agent.LlmStats
import dev.nate.uiagent.agent.llmFromJson
import dev.nate.uiagent.agent.llmJson
import dev.nate.uiagent.arr
import dev.nate.uiagent.bool
import dev.nate.uiagent.device.TappedPart
import dev.nate.uiagent.device.WayBack
import dev.nate.uiagent.int
import dev.nate.uiagent.json
import dev.nate.uiagent.long
import dev.nate.uiagent.obj
import dev.nate.uiagent.prettyJson
import dev.nate.uiagent.str
import dev.nate.uiagent.strList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File

internal val RestoreReport.writtenStatus: String
    get() = if (status == StepStatus.UNVERIFIABLE) ResultJson.Restore.NOT_TRIED else status.name

object ResultJson {
    const val FILE = "result.json"

    private const val LOGCAT_FILE = "logcat.txt"
    private const val SETUP_FAILED_STATUS = "SKIPPED_SETUP"
    private const val PASSED = "PASSED"
    private const val FAILED = "FAILED"
    private const val SKIPPED = "SKIPPED"
    private const val REPLAY_MODE = "replay"

    private const val BEFORE_FIRST_STEP = 0

    data class Env(val appVersionName: String?, val device: String?, val androidCli: String?, val os: String? = null)

    data class Meta(
        val feature: String,
        val name: String,
        val state: String?,
        val file: String,
        val title: String,
        val owner: String?,
        val description: String,
        val traceRecordedAt: String?,
        val env: Env,
        val traceOs: String? = null,
        val setup: Setup? = null,
        val mentions: List<String> = emptyList(),
        val screens: Map<String, ScreenLayout> = emptyMap(),
        val screenMode: String? = null,
        val modeData: Map<String, String> = emptyMap(),
        val perMode: Boolean = false,
        val source: String? = null,
        val sources: Map<String, String> = emptyMap(),
    )

    data class Setup(val deeplink: String?, val launch: Boolean, val appState: String?, val via: String? = null, val mode: String? = null) {
        val entry: String? get() = deeplink ?: if (launch) LAUNCH else null

        companion object { const val LAUNCH = "app launch" }
    }

    private class RunClock(val startedAtMs: Long, private val videoStartedAtMs: Long?) {
        fun sinceStart(epochMs: Long): Long = epochMs - startedAtMs
        fun epochOf(msSinceStart: Long): Long = startedAtMs + msSinceStart
        fun videoMs(epochMs: Long): Long? = videoStartedAtMs?.let { (epochMs - it).coerceAtLeast(0) }
    }

    fun write(r: ScenarioRunResult, mode: String, meta: Meta, dir: File) {
        dir.mkdirs()
        val layouts = r.steps.map { s -> s.layout?.let { LayoutJson.read(File(dir, it)) } ?: emptyList() }
        val clock = RunClock(r.startedAtMs, r.video?.startedAtMs)
        val eventsByStep = AnalyticsEvents.bucket(
            AnalyticsEvents.read(File(dir, LOGCAT_FILE)),
            r.steps.filter { it.status != StepStatus.SKIPPED }.map { it.index to clock.epochOf(it.startedMs) },
        )
        val result = buildJsonObject {
            put("scenario", r.scenario)
            put("title", meta.title)
            put("feature", meta.feature)
            put("name", meta.name)
            put("state", meta.state)
            put("file", meta.file)
            meta.source?.let { put("source", it) }
            put("owner", meta.owner)
            put("description", meta.description)
            if (meta.mentions.isNotEmpty()) put("mentions", jsonStrings(meta.mentions))
            if (meta.screens.isNotEmpty()) put("screens", JsonObject(meta.screens.mapValues { slotsJson(it.value) }))
            val screensWithModes = meta.screens.filterValues { it.modes.isNotEmpty() }
            if (screensWithModes.isNotEmpty()) put("modes", JsonObject(screensWithModes.mapValues { jsonStrings(it.value.modes) }))
            meta.screenMode?.let { put("screen_mode", it) }
            if (meta.modeData.isNotEmpty()) put("mode_data", jsonStringMap(meta.modeData))
            if (meta.perMode) put("per_mode", true)
            meta.setup?.let { put("setup", setupJson(it)) }
            if (r.values.isNotEmpty()) put("values", jsonStringMap(r.values))
            put("trace_recorded_at", meta.traceRecordedAt)
            meta.traceOs?.let { put("trace_os", it) }
            put("status", if (r.setupFailed) SETUP_FAILED_STATUS else r.status.name)
            put("failed_step", r.steps.firstOrNull { it.status == StepStatus.FAILED }?.index)
            if (r.setupFailed) put("reason", r.steps.firstNotNullOfOrNull { it.reason } ?: "setup failed")
            put("mode", mode)
            put("started_at", RunSummaryJson.stamp(r.startedAtMs))
            put("started_at_ms", r.startedAtMs)
            put("duration_ms", r.durationMs)
            put("layout_hash", LayoutJson.hash(layouts))
            put("env", envJson(meta.env))
            put("video", r.video?.let { videoJson(it, dir) } ?: JsonNull)
            r.llm?.let { put("llm", llmJson(it)) }
            r.restore?.let { put("restore", restoreJson(it, r.startedAtMs, dir)) }
            eventsByStep[BEFORE_FIRST_STEP]?.let { put("setup_events", eventsJson(it, clock)) }
            if (r.sections.isNotEmpty()) put("sections", JsonArray(r.sections.map { sectionJson(it, r.values, meta) }))
            put("steps", JsonArray(r.steps.map { stepJson(it, eventsByStep[it.index], clock) }))
        }
        File(dir, FILE).writeText(prettyJson.encodeToString(JsonObject.serializer(), result) + "\n")
    }

    private fun jsonStringMap(values: Map<String, String>): JsonObject = JsonObject(values.mapValues { JsonPrimitive(it.value) })

    private fun slotsJson(layout: ScreenLayout): JsonArray =
        JsonArray(layout.slots.map { slot -> slot.part?.let(::JsonPrimitive) ?: jsonStrings(slot.tabs) })

    private fun setupJson(setup: Setup): JsonObject = buildJsonObject {
        setup.deeplink?.let { put("deeplink", it) }
        if (setup.launch) put("launch", true)
        setup.appState?.let { put("app_state", it) }
        setup.via?.let { put("via", it) }
        setup.mode?.let { put("mode", it) }
    }

    private fun envJson(env: Env): JsonObject = buildJsonObject {
        put("agent_version", AGENT_VERSION)
        put("app_version", env.appVersionName)
        put("device", env.device)
        put("android_cli", env.androidCli)
        env.os?.let { put("os", it) }
    }

    private fun videoJson(video: VideoInfo, dir: File): JsonObject = buildJsonObject {
        put("file", video.file.relativeToOrSelf(dir).path)
        put("duration_ms", video.durationMs)
    }

    private fun restoreJson(restore: RestoreReport, runStartedAtMs: Long, dir: File): JsonObject = buildJsonObject {
        val clock = RunClock(runStartedAtMs, restore.video?.startedAtMs)
        put("status", restore.writtenStatus)
        restore.reason?.let { put("reason", it) }
        if (restore.back == WayBack.TASK) put("back", Restore.BACK_BY_TASK)
        put("started_ms", restore.startedMs)
        put("duration_ms", restore.durationMs)
        put("video_ms", clock.videoMs(clock.epochOf(restore.startedMs)))
        restore.video?.let { put("video", videoJson(it, dir)) }
        put("evidence_expected", jsonStrings(restore.expected))
        if (restore.missing.isNotEmpty()) put("evidence_missing", jsonStrings(restore.missing))
        restore.screenshot?.let { put("screenshot", it) }
        if (restore.screenInstead.isNotEmpty()) put("screen", jsonStrings(restore.screenInstead))
    }

    private fun eventsJson(events: List<AnalyticsEvents.Logged>, clock: RunClock): JsonArray = JsonArray(events.map { e ->
        buildJsonObject {
            put("at_ms", clock.sinceStart(e.atEpochMs))
            put("video_ms", clock.videoMs(e.atEpochMs))
            put("origin", e.origin)
            put("name", e.name)
            put("params", jsonStringMap(e.params))
        }
    })

    private fun sectionJson(section: SectionReport, pickedValues: Map<String, String>, meta: Meta): JsonObject = buildJsonObject {
        put("title", section.title)
        put("description", ModeData.plain(fillValues(section.description, pickedValues), meta.modeData.keys))
        if (section.preparation) put("preparation", true)
        if (section.mentions.isNotEmpty()) put("mentions", jsonStrings(section.mentions))
        section.checkFile?.let { checkFile ->
            put("file", checkFile)
            meta.sources[checkFile]?.let { put("source", it) }
        }
        if (section.given.isNotEmpty()) put("given", jsonStringMap(section.given.mapValues { fillValues(it.value, pickedValues) }))
        section.open?.deeplink?.let { put("deeplink", it) }
        section.open?.entry?.let { put("entry", it) }
        section.open?.appState?.let { put("app_state", it) }
        put("status", section.status.name)
        put("from", section.steps.first)
        put("to", section.steps.last)
    }

    private fun stepJson(step: StepReport, events: List<AnalyticsEvents.Logged>?, clock: RunClock): JsonObject = buildJsonObject {
        val spec = StepSpec.parse(step.text)
        put("n", step.index)
        put("text", spec.command)
        put("criterion", spec.criterion)
        put("status", step.status.name)
        put("mode", step.ranBy)
        put("reason", step.reason)
        step.pointedLines?.let { put("point_lines", JsonArray(it.map(::JsonPrimitive))) }
        if (step.pointedAt.isNotEmpty()) put("points", JsonArray(step.pointedAt.map(::pointJson)))
        if (step.answeredWithWhatIsNotOnScreen.isNotEmpty()) put("answer_not_on_screen", jsonStrings(step.answeredWithWhatIsNotOnScreen))
        if (step.whatHoldsItWasNotAnswered) put("why_unanswered", true)
        put("started_ms", step.startedMs)
        put("duration_ms", step.durationMs)
        if (step.status != StepStatus.SKIPPED) put("video_ms", clock.videoMs(clock.epochOf(step.startedMs)))
        put("evidence_expected", jsonStrings(step.expectedEvidence))
        put("evidence_found", jsonStrings(heldBy(step.evidence, step.stateEvidence, step.pointedAt, step.gone)))
        put("screenshot", step.screenshots.lastOrNull())
        put("layout", step.layout)
        put("actions", JsonArray(step.actionMarks.map { actionJson(it, clock) }))
        events?.let { put("events", eventsJson(it, clock)) }
        step.llm?.let { put("llm", llmJson(it)) }
        if (step.screenshots.size > 1) put("screenshots", jsonStrings(step.screenshots))
        if (step.screenWhenFailed.isNotEmpty()) put("screen", jsonStrings(step.screenWhenFailed))
        step.appCrash?.let { put("crash", jsonStrings(it.stack)) }
    }

    private fun pointJson(point: PointedElement): JsonObject = buildJsonObject {
        put("handle", point.ref)
        point.state?.let { put("state", it) }
        point.item?.let { put("in", buildJsonObject { put("id", it.id); put("nth", it.nth) }) }
        put("inside", point.inside)
        if (point.changedByTheStep) put("changed", true)
        point.readsOfTheTapped?.let { part -> put("tapped", buildJsonObject { part.id?.let { put("part", it) } }) }
        point.reads?.let { put("reads", it) }
        point.bounds?.let { put("bounds", it.cornersJson()) }
    }

    private fun actionJson(mark: ActionMark, clock: RunClock): JsonObject = buildJsonObject {
        put("tool", mark.tool)
        put("target", mark.target)
        put("at_ms", clock.sinceStart(mark.atMs))
        put("video_ms", clock.videoMs(mark.atMs))
    }

    data class Result(
        val dir: File,
        val scenario: String,
        val title: String,
        val feature: String,
        val name: String,
        val state: String?,
        val file: String,
        val owner: String?,
        val description: String,
        val source: String? = null,
        val mentions: List<String> = emptyList(),
        val screens: Map<String, ScreenLayout> = emptyMap(),
        val screenMode: String? = null,
        val modeData: Map<String, String> = emptyMap(),
        val perMode: Boolean = false,
        val traceRecordedAt: String?,
        val status: String,
        val failedStep: Int?,
        val reason: String?,
        val mode: String,
        val startedAt: String,
        val startedAtMs: Long,
        val durationMs: Long,
        val layoutHash: String,
        val appVersion: String?,
        val device: String?,
        val video: Video?,
        val llm: LlmStats?,
        val steps: List<Step>,
        val setupEvents: List<Event> = emptyList(),
        val sections: List<Section> = emptyList(),
        val setup: Setup? = null,
        val os: String? = null,
        val traceOs: String? = null,
        val restore: Restore? = null,
    ) {
        val recordedOnOtherOs: String? get() = traceOs?.takeIf { mode == REPLAY_MODE && os != null && it != os }
        val key: String get() = name + (state?.let { ".$it" } ?: "")
        val id: String get() = (if (feature.isEmpty()) "" else "$feature/") + key
        val passed get() = status == PASSED
        val failed get() = status == FAILED
        val failedStepOf: Step? get() = failedStep?.let { n -> steps.firstOrNull { it.n == n } }
        fun sectionOf(n: Int): Section? = sections.firstOrNull { n in it.from..it.to }
        val tests: List<Section> get() = sections.filterNot { it.preparation }
    }

    data class Restore(
        val status: String, val reason: String?, val videoMs: Long?, val durationMs: Long,
        val expected: List<String> = emptyList(), val missing: List<String> = emptyList(),
        val screenshot: String? = null, val screen: List<String> = emptyList(),
        val startedMs: Long = 0,
        val video: Video? = null,
        val backByTask: Boolean = false,
    ) {
        val failed get() = status == FAILED
        companion object {
            const val NOT_TRIED = "NOT_TRIED"
            const val BACK_BY_TASK = "task"
            const val STEP_MODE = "restore"
        }
    }

    data class Section(
        val title: String, val description: String, val preparation: Boolean, val status: String, val from: Int, val to: Int,
        val deeplink: String? = null,
        val entry: String? = null,
        val appState: String? = null,
        val mentions: List<String> = emptyList(),
        val given: Map<String, String> = emptyMap(),
        val file: String? = null,
        val source: String? = null,
    ) {
        val name: String get() = if (file != null) title.replace("/", " › ") else title

        val opened: Boolean get() = deeplink != null || entry != null
    }

    data class Video(val file: String, val durationMs: Long?)

    data class Step(
        val n: Int,
        val text: String,
        val criterion: String?,
        val status: String,
        val mode: String?,
        val reason: String?,
        val startedMs: Long,
        val durationMs: Long,
        val videoMs: Long?,
        val expected: List<String>,
        val found: List<String>,
        val screenshot: String?,
        val layout: String?,
        val actions: List<Action>,
        val screen: List<String>,
        val screenshots: List<String> = listOfNotNull(screenshot),
        val events: List<Event> = emptyList(),
        val points: List<Point> = emptyList(),
        val crash: List<String> = emptyList(),
        val answerNotOnScreen: List<String> = emptyList(),
        val whyUnanswered: Boolean = false,
    )

    data class Point(
        val handle: String,
        val bounds: List<Int>,
        val inside: Int,
        val state: String? = null,
        val item: InItem? = null,
        val changedByTheStep: Boolean = false,
        val readsOfTheTapped: TappedPart? = null,
        val reads: String? = null,
    ) {
        private val whatItIs: String get() = when { state == null -> handle; state.startsWith("≠") -> handle + state; else -> "$handle=$state" }
        private val whereItIs: String get() = item?.holding(whatItIs) ?: whatItIs
        val text: String get() = PointedElement.heldAs(whereItIs, changedByTheStep, readsOfTheTapped, reads)
    }

    data class Action(val tool: String, val target: String?, val atMs: Long, val videoMs: Long?)

    data class Event(val atMs: Long, val videoMs: Long?, val origin: String, val name: String, val params: Map<String, String>) {
        val id: String? get() = params.entries.firstOrNull { (key, _) -> isAppEventIdParam(key) }
            ?.value?.takeIf { it.isNotBlank() && it != "null" }

        private fun isAppEventIdParam(key: String): Boolean =
            !key.startsWith("ga_") && (key.equals("event_id", true) || key.endsWith("_event_id", true))
    }

    fun read(file: File): Result? {
        val o = readObject(file) ?: return null
        val env = o.obj("env")
        return Result(
            dir = file.absoluteFile.parentFile,
            scenario = o.str("scenario") ?: return null,
            title = o.str("title") ?: o.str("scenario") ?: "",
            feature = o.str("feature") ?: "",
            name = o.str("name") ?: o.str("scenario") ?: "",
            state = o.str("state"),
            file = o.str("file") ?: "",
            source = o.str("source"),
            owner = o.str("owner"),
            description = o.str("description") ?: "",
            mentions = o.strList("mentions"),
            screenMode = o.str("screen_mode"),
            modeData = o.obj("mode_data")?.entries?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty(),
            perMode = o.bool("per_mode") == true,
            screens = readScreens(o),
            traceRecordedAt = o.str("trace_recorded_at"),
            status = o.str("status") ?: FAILED,
            failedStep = o.int("failed_step"),
            reason = o.str("reason"),
            mode = o.str("mode") ?: REPLAY_MODE,
            startedAt = o.str("started_at") ?: "",
            startedAtMs = o.long("started_at_ms") ?: 0,
            durationMs = o.long("duration_ms") ?: 0,
            layoutHash = o.str("layout_hash") ?: "",
            appVersion = env?.str("app_version"),
            device = env?.str("device"),
            os = env?.str("os"),
            traceOs = o.str("trace_os"),
            video = readVideo(o),
            llm = llmFromJson(o.obj("llm")),
            steps = o.objects("steps").map(::readStep),
            setupEvents = readEvents(o, "setup_events"),
            restore = o.obj("restore")?.let(::readRestore),
            setup = o.obj("setup")?.let { s -> Setup(s.str("deeplink"), s.bool("launch") == true, s.str("app_state"), s.str("via"), s.str("mode")) },
            sections = o.objects("sections").mapNotNull(::readSection),
        )
    }

    private fun readObject(file: File): JsonObject? =
        runCatching { json.parseToJsonElement(file.readText()).jsonObject }.getOrNull()

    private fun JsonObject.objects(key: String): List<JsonObject> = arr(key)?.mapNotNull { it as? JsonObject } ?: emptyList()

    private fun readScreens(o: JsonObject): Map<String, ScreenLayout> = o.obj("screens")?.mapNotNull { (screen, slots) ->
        if (slots !is JsonArray) return@mapNotNull null
        val modes = (o.obj("modes")?.get(screen) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        screen to ScreenLayout(slots.mapNotNull(::readSlot), modes = modes)
    }?.toMap() ?: emptyMap()

    private fun readSlot(slot: JsonElement): ScreenLayout.Slot? = when (slot) {
        is JsonArray -> ScreenLayout.Slot(tabs = slot.mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
        is JsonPrimitive -> slot.contentOrNull?.let { ScreenLayout.Slot(part = it) }
        else -> null
    }

    private fun readStep(s: JsonObject): Step = Step(
        n = s.int("n") ?: 0,
        text = s.str("text") ?: "",
        criterion = s.str("criterion"),
        status = s.str("status") ?: FAILED,
        mode = s.str("mode"),
        reason = s.str("reason"),
        startedMs = s.long("started_ms") ?: 0,
        durationMs = s.long("duration_ms") ?: 0,
        videoMs = s.long("video_ms"),
        expected = s.strList("evidence_expected"),
        found = s.strList("evidence_found"),
        screenshot = s.str("screenshot"),
        layout = s.str("layout"),
        actions = s.objects("actions").map { Action(it.str("tool") ?: "", it.str("target"), it.long("at_ms") ?: 0, it.long("video_ms")) },
        screen = s.strList("screen"),
        screenshots = s.strList("screenshots").ifEmpty { listOfNotNull(s.str("screenshot")) },
        events = readEvents(s, "events"),
        points = s.objectsOrSingleObject("points", "point").mapNotNull(::readPoint),
        crash = s.strList("crash"),
        answerNotOnScreen = s.strList("answer_not_on_screen"),
        whyUnanswered = s.bool("why_unanswered") == true,
    )

    private fun readPoint(p: JsonObject): Point? {
        val handle = p.str("handle") ?: return null
        val item = p.obj("in")?.let { InItem(it.str("id") ?: return@let null, it.int("nth") ?: return@let null) }
        return Point(handle, p.ints("bounds") ?: emptyList(), p.int("inside") ?: 0, p.str("state"), item, p.bool("changed") == true, p.obj("tapped")?.let { TappedPart(it.str("part")) }, p.str("reads"))
    }

    private fun readEvents(o: JsonObject, key: String): List<Event> = o.objects(key).mapNotNull { e ->
        val name = e.str("name") ?: return@mapNotNull null
        val params = e.obj("params")?.entries?.associate { (k, v) -> k to ((v as? JsonPrimitive)?.content ?: v.toString()) } ?: emptyMap()
        Event(e.long("at_ms") ?: 0, e.long("video_ms"), e.str("origin") ?: "app", name, params)
    }

    private fun readRestore(o: JsonObject): Restore = Restore(
        status = o.str("status") ?: Restore.NOT_TRIED,
        reason = o.str("reason"),
        videoMs = o.long("video_ms"),
        durationMs = o.long("duration_ms") ?: 0,
        expected = o.strList("evidence_expected"),
        missing = o.strList("evidence_missing"),
        screenshot = o.str("screenshot"),
        screen = o.strList("screen"),
        startedMs = o.long("started_ms") ?: 0,
        video = readVideo(o),
        backByTask = o.str("back") == Restore.BACK_BY_TASK,
    )

    private fun readVideo(o: JsonObject): Video? = o.obj("video")?.let { v -> v.str("file")?.let { Video(it, v.long("duration_ms")) } }

    private fun readSection(o: JsonObject): Section? {
        val title = o.str("title") ?: return null
        return Section(
            title = title,
            description = o.str("description") ?: "",
            preparation = o.bool("preparation") == true,
            status = o.str("status") ?: SKIPPED,
            from = o.int("from") ?: 0,
            to = o.int("to") ?: 0,
            deeplink = o.str("deeplink"),
            entry = o.str("entry"),
            appState = o.str("app_state"),
            mentions = o.strList("mentions"),
            given = o.obj("given")?.entries?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty(),
            file = o.str("file"),
            source = o.str("source"),
        )
    }

    fun readLastRun(file: File): LastRun? {
        val r = read(file) ?: return null
        return LastRun(passed = r.passed, mode = r.mode, at = file.lastModified(), durationMs = r.durationMs)
    }
}
