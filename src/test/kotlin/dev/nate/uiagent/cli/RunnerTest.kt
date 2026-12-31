package dev.nate.uiagent.cli

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.FakeDevice
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.LogicalLayout
import dev.nate.uiagent.Point
import dev.nate.uiagent.ProcessTimeout
import dev.nate.uiagent.StaticDevice
import dev.nate.uiagent.agent.LlmStats
import dev.nate.uiagent.agent.ScenarioSession.Verdict
import dev.nate.uiagent.agent.namesIn
import dev.nate.uiagent.device.Device
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.DeviceOps
import dev.nate.uiagent.device.DevicePins
import dev.nate.uiagent.device.TappedPart
import dev.nate.uiagent.device.DeviceSetting
import dev.nate.uiagent.device.WayBack
import dev.nate.uiagent.device.syntheticHandle
import dev.nate.uiagent.el
import dev.nate.uiagent.layout
import dev.nate.uiagent.tempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val APP = "com.example"
private val OK = Verdict(true, "ok")

private class Harness(
    device: Device,
    locale: String? = null,
    log: (String) -> Unit = {},
    onStepsDone: () -> Unit = {},
    behavior: (DeviceController, String) -> Verdict,
) {
    val listener = SwitchableListener()
    val controller = DeviceController(device, settleIntervalMs = 0, listener = listener)
    val executor = ScriptedExecutor { text -> behavior(controller, text) }
    val ops = FakeOps()
    val reportDir = tempDir()
    val runner = ScenarioRunner(controller, listener, ops, executor, reportDir, app = APP, locale = locale, log = log, onStepsDone = onStepsDone)
}

private fun replayRunner(
    device: Device,
    ops: DeviceOps = FakeOps(),
    reportDir: File = tempDir(),
    log: (String) -> Unit = {},
    entries: (String) -> ScreenEntry? = { null },
    wayIn: Boolean = false,
    onRestoreCheckStarts: () -> Unit = {},
): ScenarioRunner {
    val listener = SwitchableListener()
    val controller = DeviceController(device, settleIntervalMs = 0, listener = listener)
    return ScenarioRunner(controller, listener, ops, neverCalledExecutor, reportDir, APP, log = log, entries = entries, checksRestoreAfterKill = wayIn,
        onRestoreCheckStarts = onRestoreCheckStarts)
}

private val ScenarioRunResult.failure: String? get() = steps.firstOrNull { it.status == StepStatus.FAILED }?.reason

class RunnerTest {

    private val tab = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176), id = 0)
    private val home = el("웹툰 홈", id = 1, center = Point(360, 300), bounds = Bounds(0, 250, 720, 350))
    private val tabScreen = layout(tab)
    private val homeScreen = layout(tab.copy(state = listOf("selected")), home)

    private fun tabThenHome() = FakeDevice(tabScreen, tabScreen, homeScreen, homeScreen)

    private val tapsTheTabWhenToldTo: (DeviceController, String) -> Verdict = { c, text ->
        if (text.startsWith("Tap")) c.tap("웹툰")
        OK
    }
    private val alwaysTapsTheTab: (DeviceController, String) -> Verdict = { c, _ ->
        c.tap("웹툰")
        OK
    }

    private val scenario = Scenario(
        name = "webtoon-tab",
        tags = listOf("smoke"),
        setup = Scenario.Setup(deeplink = "app://home", launch = false),
        steps = listOf("Tap the \"웹툰\" tab", "Verify \"웹툰 홈\" is shown"),
    )

    @Test
    fun `a scenario value is picked off what the screen shows, typed, and kept in the trace by its name`() {
        fun screen(name: String) =
            layout(el(name, resourceId = "name_field", interactions = listOf("clickable", "focusable"), center = Point(360, 400)))
        val nameSavedByLastRun = "노을"
        val shown = StaticDevice(screen(nameSavedByLastRun))
        val dev = object : Device by shown {
            override fun inputText(text: String, resourceId: String?) { shown.layout = screen(text) }
        }
        val commands = mutableListOf<String>()
        val h = Harness(dev) { c, command ->
            commands += command
            c.type("name_field", quotedLabels(command).last())
            OK
        }
        val rename = Scenario(
            name = "rename", tags = emptyList(), setup = null,
            steps = listOf("\"name_field\" 필드에 \"\$name\"을 입력한다 :: \"\$name\"이 보인다"),
            values = mapOf("name" to listOf("노을", "바다")),
        )

        h.ops.os = "API 37"
        val recorded = h.runner.run(rename, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, recorded.status, recorded.steps.first().reason)
        assertEquals("API 37", recorded.updatedTrace?.os, "a recording says which OS it ran on")
        assertEquals(listOf("\"name_field\" 필드에 \"바다\"을 입력한다"), commands, "the model is given the value, and not the one already on screen")
        assertEquals(mapOf("name" to "바다"), recorded.values)
        assertTrue("\"바다\"" in recorded.steps.first().text, "the report reads with the value in place")
        val step = assertNotNull(recorded.updatedTrace).steps.single()
        assertEquals(rename.steps.single(), step.text)
        assertEquals("\$name", step.actions.single().text, "a trace must not change with the value a run happened to pick")
        assertTrue("\$name" in step.evidence && "바다" !in step.evidence, step.evidence.toString())

        val replayedWithTheOtherCandidate = h.runner.run(rename, trace = recorded.updatedTrace, mode = RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, replayedWithTheOtherCandidate.status, replayedWithTheOtherCandidate.steps.first().reason)
        assertEquals(mapOf("name" to "노을"), replayedWithTheOtherCandidate.values)
        assertEquals("노을", shown.layout.elements.single().label)
        assertEquals(1, h.executor.calls, "replay never consults the model")
    }

    private class FollowApp(following: Boolean?) {
        private fun screen(following: Boolean?) = when (following) {
            null -> layout(el("프로필", center = Point(360, 300)))
            else -> layout(el(if (following) "팔로우 취소" else "팔로우", resourceId = "my_follow_button",
                interactions = listOf("clickable"), center = Point(360, 1094)))
        }
        private val shown = StaticDevice(screen(following))
        var following: Boolean? = following
            set(value) { field = value; shown.layout = screen(value) }
        val device = object : Device by shown {
            override fun tap(x: Int, y: Int) { this@FollowApp.following = this@FollowApp.following?.not() }
        }
    }

    private val follow = Scenario(
        name = "follow", tags = emptyList(), setup = Scenario.Setup(deeplink = "app://users/1", launch = false),
        steps = listOf("\"팔로우 취소\"를 누른다", "\"팔로우\"가 보이는지 확인한다", "\"팔로우\"를 누른다", "\"팔로우 취소\"가 보이는지 확인한다"),
        sections = listOf(
            Scenario.Section("팔로우 취소", "팔로우를 취소할 수 있다.", 0, 2),
            Scenario.Section("팔로우 추가", "", 2, 2),
        ),
    )

    private val followOnceFollowing = follow.copy(
        steps = listOf("이 유저를 팔로우하고 있다") + follow.steps,
        sections = listOf(Scenario.Section(ScenarioMd.PREPARATION, "", 0, 1, preparation = true)) + follow.sections.map { it.copy(first = it.first + 1) },
        ensure = Scenario.Ensure("이 유저를 팔로우하고 있다", listOf("\"팔로우\"를 누른다")),
    )

    private fun followHarness(app: FollowApp) = Harness(app.device) { c, command ->
        val quoted = quotedLabels(command).firstOrNull()
        if (quoted == null) {
            val following = c.currentElements.any { it.matchesExact("팔로우 취소") }
            Verdict(following, if (following) "following" else "not following")
        } else {
            val onScreen = c.currentElements.any { it.matchesExact(quoted) }
            if (onScreen && "누른다" in command) c.tap(quoted)
            Verdict(onScreen, if (onScreen) "ok" else "\"$quoted\" is not on screen")
        }
    }

    @Test
    fun `sections run in file order, each from a fresh setup and conversation, and replay the same way`() {
        val app = FollowApp(following = true)
        val h = followHarness(app)

        val recorded = h.runner.run(follow, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, recorded.status, recorded.failure)
        assertEquals(listOf(StepStatus.PASSED, StepStatus.PASSED), recorded.sections.map { it.status })
        assertEquals(listOf(1..2, 3..4), recorded.sections.map { it.steps })
        assertEquals(1, h.ops.setups.size, "the account state is restored once, for the scenario")
        assertEquals(listOf("com.example|false|app://users/1"), h.ops.reopens, "the second section starts the app over, its data kept")
        assertEquals(listOf(false, false), h.executor.sessions, "and the model's conversation with it")
        assertEquals(true, app.following, "both directions ran, so the account is where it started")
        val trace = assertNotNull(recorded.updatedTrace)
        assertEquals(listOf("팔로우 취소", "팔로우 취소", "팔로우 추가", "팔로우 추가"), trace.steps.map { it.section })

        val replayed = h.runner.run(follow, trace = trace, mode = RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, replayed.status, replayed.failure)
        assertEquals(4, h.executor.calls, "replay never consults the model")
        assertEquals(2, h.ops.setups.size)
        assertEquals(2, h.ops.reopens.size)
    }

    @Test
    fun `the preparation is the model's in a replay too, and what follows it replays without one`() {
        val app = FollowApp(following = false)
        val h = followHarness(app)

        val recorded = h.runner.run(followOnceFollowing, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, recorded.status, recorded.failure)
        assertEquals(listOf(true, false, false), recorded.sections.map { it.preparation })
        assertEquals(listOf(true, false, true, false, false), h.executor.sessions, "asked, `by` done, asked again — each a conversation of its own — then the sections'")
        assertEquals(2, h.ops.reopens.size, "the app is started over after `by`, where the question is asked again and the first section begins; then for the second")
        val trace = assertNotNull(recorded.updatedTrace)
        assertEquals(follow.steps, trace.steps.map { it.text }, "neither the state nor its `by` steps are traced")

        app.following = false
        val replayed = h.runner.run(followOnceFollowing, trace = trace, mode = RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, replayed.status, replayed.failure)
        assertEquals(listOf("llm", "replay", "replay", "replay", "replay"), replayed.steps.map { it.ranBy })
        assertEquals(10, h.executor.calls, "7 of the recording (asked, `by`, asked, 4 steps), 3 for the replay's state")
        assertEquals("following — after `by` ×1", replayed.steps[0].reason, "the report says what the model found, and that the app was changed")
        assertEquals(listOf("tap"), replayed.steps[0].actions.map { it.tool })
        assertEquals(true, app.following)

        val reopensBefore = h.ops.reopens.size
        val alreadyFollowing = h.runner.run(followOnceFollowing, trace = trace, mode = RunMode.REPLAY)
        assertEquals(StepStatus.PASSED, alreadyFollowing.status)
        assertTrue(alreadyFollowing.steps[0].actions.isEmpty())
        assertEquals("following", alreadyFollowing.steps[0].reason)
        assertEquals(11, h.executor.calls)
        assertEquals(reopensBefore + 1, h.ops.reopens.size, "only the second section's")
        val resultJson = assertNotNull(ResultJson.read(writeResult(alreadyFollowing, "replay", h.ops, h.reportDir)))
        assertEquals(listOf("팔로우 취소", "팔로우 추가"), resultJson.tests.map { it.title })
        assertEquals(ScenarioMd.PREPARATION, resultJson.sectionOf(1)?.title)
    }

    @Test
    fun `a replay without a model FAILED at the preparation instead of crashing`() {
        val h = followHarness(FollowApp(following = true))
        val trace = assertNotNull(h.runner.run(followOnceFollowing, trace = null, mode = RunMode.LLM).updatedTrace)
        h.executor.problem = "llm.apiKey references \$SIMUL_LLM_API_KEY but it is not set in the environment"

        val result = h.runner.run(followOnceFollowing, trace = trace, mode = RunMode.REPLAY)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals(StepStatus.FAILED, result.steps[0].status)
        assertTrue("the preparation needs the model" in assertNotNull(result.steps[0].reason), result.steps[0].reason)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED, StepStatus.SKIPPED), result.sections.map { it.status })
        assertEquals(5, h.executor.calls, "nothing was asked of a model that is not there")
    }

    private class RecordsApp(var count: Int, val deletes: Boolean = true) {
        private fun screen() = layout(*(if (count == 0) arrayOf(el("기록이 없어요", center = Point(360, 300)))
            else arrayOf(el("기록 ${count}개", center = Point(360, 300)), el("삭제", interactions = listOf("clickable"), center = Point(360, 600)))))
        private val shown = StaticDevice(screen())
        val device = object : Device by shown {
            override fun tap(x: Int, y: Int) { if (deletes && count > 0) { count--; shown.layout = screen() } }
        }
        val harness = Harness(device) { c, command ->
            val quoted = quotedLabels(command).firstOrNull()
            if (quoted == null) {
                val noRecords = c.currentElements.none { it.matchesExact("삭제") }
                Verdict(noRecords, if (noRecords) "no records" else "records are listed")
            } else {
                val onScreen = c.currentElements.any { it.matchesExact(quoted) }
                if (onScreen) c.tap(quoted)
                Verdict(onScreen, if (onScreen) "ok" else "\"$quoted\" is not on screen")
            }
        }
        fun scenario(by: List<String> = listOf("\"삭제\"를 누른다")) = Scenario(
            name = "records", tags = emptyList(), setup = Scenario.Setup(deeplink = "app://calendar", launch = false),
            steps = listOf("오늘 기록이 없다", "\"기록이 없어요\"가 보이는지 확인한다"),
            sections = listOf(Scenario.Section(ScenarioMd.PREPARATION, "", 0, 1, preparation = true), Scenario.Section("빈 날", "", 1, 1)),
            ensure = Scenario.Ensure("오늘 기록이 없다", by),
        )
    }

    @Test
    fun `the by steps are done again until the state holds — one round for each thing to remove`() {
        val app = RecordsApp(count = 3)

        val result = app.harness.runner.run(app.scenario(), trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status, result.failure)
        assertEquals(0, app.count)
        assertEquals("no records — after `by` ×3", result.steps[0].reason)
        assertEquals(listOf("tap", "tap", "tap"), result.steps[0].actions.map { it.tool })
    }

    @Test
    fun `a state the by steps do not bring about is given up on, and the sections do not run`() {
        val neverDeletes = RecordsApp(count = 1, deletes = false)
        val result = neverDeletes.harness.runner.run(neverDeletes.scenario(), trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals("still not so after `by` ×5: records are listed", result.steps[0].reason)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED), result.sections.map { it.status })

        val app = RecordsApp(count = 1)
        val byThatCannotBeDone = app.harness.runner.run(app.scenario(by = listOf("\"지우기\"를 누른다")), trace = null, mode = RunMode.LLM)
        assertEquals(StepStatus.FAILED, byThatCannotBeDone.status)
        assertEquals("by 1 (\"지우기\"를 누른다): \"지우기\" is not on screen", byThatCannotBeDone.steps[0].reason)
        assertEquals(1, app.count)
    }

    @Test
    fun `a check the model cannot judge from the screen is neither passed nor failed — the scenario goes on, and a replay says the same`() {
        val asks = scenario.copy(steps = listOf("Tap the \"웹툰\" tab", "Verify every title in the list is a webtoon", "Verify \"웹툰 홈\" is shown"))
        val h = Harness(tabThenHome()) { c, text ->
            when {
                text.startsWith("Tap") -> { c.tap("웹툰"); OK }
                "webtoon" in text -> Verdict(false, "the screen does not say what kind a title is", unverifiable = true)
                else -> OK
            }
        }

        val recorded = h.runner.run(asks, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, recorded.status, "the app did nothing wrong")
        assertEquals(listOf(StepStatus.PASSED, StepStatus.UNVERIFIABLE, StepStatus.PASSED), recorded.steps.map { it.status })
        assertEquals("the screen does not say what kind a title is", recorded.steps[1].reason)
        val trace = assertNotNull(recorded.updatedTrace)
        assertEquals(listOf(false, true, false), trace.steps.map { it.unverifiable })
        assertTrue(trace.steps[1].evidence.isEmpty() && trace.steps[1].stateEvidence.isEmpty(), "nothing was seen that a replay could hold it by")

        val replayed = replayRunner(tabThenHome()).run(asks, trace = trace, mode = RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, replayed.status)
        assertEquals(listOf(StepStatus.PASSED, StepStatus.UNVERIFIABLE, StepStatus.PASSED), replayed.steps.map { it.status })
        assertEquals(UNVERIFIABLE_IN_RECORDING, replayed.steps[1].reason)
        assertNull(replayed.updatedTrace, "a replay writes no trace")
    }

    private val feedListBounds = Bounds(0, 380, 720, 1100)
    private val feedOpen = layout(
        tab.copy(state = listOf("selected")),
        el(null, resourceId = "feed_list", interactions = listOf("scrollable"), id = 1, center = Point(360, 700), bounds = feedListBounds),
        el("오늘의 웹툰", id = 2, center = Point(360, 420), bounds = Bounds(0, 400, 720, 440), parentId = 1),
        el("이벤트", resourceId = "promo_banner", id = 3, center = Point(360, 200)),
    )
    private val feedScenario = Scenario("feed", emptyList(), Scenario.Setup(deeplink = "app://home", launch = false),
        listOf("Tap the webtoon tab", "Verify the feed shows"))

    private fun tabThenFeed() = FakeDevice(tabScreen, tabScreen, feedOpen, feedOpen)
    private fun lineOf(numbered: String, what: String) = numbered.lines().indexOfFirst { what in it } + 1

    @Test
    fun `a passed step is held by what the model pointed at, asked as soon as the step passed — a state for what carries one, the component's id for what is inside one`() {
        val order = mutableListOf<String>()
        val h = Harness(tabThenFeed(), onStepsDone = { order += "steps done" }) { c, text ->
            order += "step"
            tapsTheTabWhenToldTo(c, text)
        }
        h.executor.pointer = { step, numbered ->
            order += "why"
            val feedTitle = lineOf(numbered, "오늘의 웹툰")
            if (step.startsWith("Tap")) listOf(lineOf(numbered, "\"웹툰\""), feedTitle) else listOf(feedTitle)
        }

        val recorded = h.runner.run(feedScenario, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, recorded.status)
        assertEquals(listOf("step", "why", "step", "why", "steps done"), order, "each step is asked about while its conversation is the last thing the model read")
        val trace = assertNotNull(recorded.updatedTrace)
        assertEquals(listOf(PointedElement("웹툰", tab.bounds, 0, "selected"), PointedElement("feed_list", feedListBounds, 1)), trace.steps[0].pointedAt)
        assertEquals(listOf("feed_list"), trace.steps[0].evidence)
        assertEquals(listOf(StateEvidence("웹툰", "selected")), trace.steps[0].stateEvidence)
        assertEquals(listOf("feed_list"), trace.steps[1].evidence, "a step that only looked is held by what it was shown by")
        assertEquals(recorded.steps.map { it.evidence }, trace.steps.map { it.evidence }, "the report shows what the trace holds")
        val reread = TraceJson.parse(TraceJson.render(trace))
        assertEquals(trace.steps, reread.steps)

        val replay = Harness(tabThenFeed()) { _, _ -> error("a replay asks no model") }
        replay.executor.pointer = { _, _ -> error("a replay asks no model") }
        val replayed = replay.runner.run(feedScenario, trace = reread, mode = RunMode.REPLAY)
        assertEquals(StepStatus.PASSED, replayed.status)
        assertEquals(trace.steps.map { it.pointedAt }, replayed.steps.map { it.pointedAt })
        assertEquals(listOf<List<Int>?>(null, null), replayed.steps.map { it.pointedLines })

        val tabSelectedAndBannerUpButNoFeed = layout(tab.copy(state = listOf("selected")), el("이벤트", resourceId = "promo_banner", id = 1, center = Point(360, 200)))
        val withoutFeed = replayRunner(FakeDevice(tabScreen, tabScreen, tabSelectedAndBannerUpButNoFeed, tabSelectedAndBannerUpButNoFeed))
        assertEquals(StepStatus.FAILED, withoutFeed.run(feedScenario, trace = reread, mode = RunMode.REPLAY).status)
    }

    @Test
    fun `a question that is not answered leaves the step held by nothing, as one answered with nothing does`() {
        fun record(answer: List<Int>?): TraceFile {
            val h = Harness(tabThenFeed(), behavior = tapsTheTabWhenToldTo)
            h.executor.pointer = { _, _ -> answer }
            return assertNotNull(h.runner.run(feedScenario, trace = null, mode = RunMode.LLM).updatedTrace)
        }
        fun heldByNothing(trace: TraceFile) = trace.steps.all { it.evidence.isEmpty() && it.stateEvidence.isEmpty() && it.pointedAt.isEmpty() }
        assertTrue(heldByNothing(record(null)), "what the tap brought (feed_list, promo_banner, 웹툰=selected) is not taken in the answer's place")
        assertTrue(heldByNothing(record(emptyList())), "nothing on screen shows it")
    }

    @Test
    fun `an element whose words the step says is held by its id reading those words, quoted or not, and a replay fails when it reads otherwise`() {
        fun ranking(title: String) = layout(
            el(title, resourceId = "toolbarTitle", id = 0, center = Point(200, 100)),
            el(null, resourceId = "ranking_list", interactions = listOf("scrollable"), id = 1, center = Point(360, 700)),
        )
        fun recorded(step: String): TraceFile {
            val h = Harness(FakeDevice(ranking("Films"))) { _, _ -> OK }
            h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "toolbarTitle")) }
            return assertNotNull(h.runner.run(Scenario("r", emptyList(), null, listOf(step)), trace = null, mode = RunMode.LLM).updatedTrace)
        }
        val sayingTheWords = "Verify the title of the top bar is Films"
        val trace = recorded(sayingTheWords)

        assertEquals(listOf("toolbarTitle reading \"Films\""), trace.steps[0].pointedAt.map { it.heldAs })
        assertEquals(listOf("toolbarTitle"), trace.steps[0].evidence)
        assertEquals(trace.steps[0].pointedAt, recorded("Verify the title of the top bar is \"Films\"").steps[0].pointedAt, "quotes change nothing")
        assertEquals(listOf("toolbarTitle"), recorded("Verify the top bar has a title").steps[0].pointedAt.map { it.heldAs }, "words the step does not say are not kept")

        val reread = TraceJson.parse(TraceJson.render(trace))
        assertEquals(trace.steps, reread.steps)
        val scenario = Scenario("r", emptyList(), null, listOf(sayingTheWords))
        assertEquals(StepStatus.PASSED, replayRunner(FakeDevice(ranking("Films"))).run(scenario, trace = reread, mode = RunMode.REPLAY).status)
        val readingOtherwise = replayRunner(FakeDevice(ranking("Series"))).run(scenario, trace = reread, mode = RunMode.REPLAY)
        assertEquals("replay broken: evidence not on screen: toolbarTitle reading \"Films\"", readingOtherwise.failure)
    }

    @Test
    fun `words of a scenario value that an element reads are kept in the trace by the value's name`() {
        fun screen(name: String) =
            layout(el(name, resourceId = "name_field", interactions = listOf("clickable", "focusable"), center = Point(360, 400)))
        val shown = StaticDevice(screen("노을"))
        val dev = object : Device by shown {
            override fun inputText(text: String, resourceId: String?) { shown.layout = screen(text) }
        }
        val h = Harness(dev) { c, command ->
            if ("입력한다" in command) c.type("name_field", quotedLabels(command).last())
            OK
        }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "name_field")) }
        val rename = Scenario(
            name = "rename", tags = emptyList(), setup = null,
            steps = listOf("\"name_field\" 필드에 \"\$name\"을 입력한다", "이름 칸이 \$name 인지 확인한다"),
            values = mapOf("name" to listOf("노을", "바다")),
        )

        val trace = assertNotNull(h.runner.run(rename, trace = null, mode = RunMode.LLM).updatedTrace)

        assertEquals(listOf("name_field reading \"\$name\""), trace.steps[1].pointedAt.map { it.heldAs })
    }

    @Test
    fun `a part of a label that the step quotes holds the step by that part, and without the quotes it is the whole label`() {
        fun notice(written: String) = layout(el(written, id = 0, center = Point(360, 400)))
        fun recorded(step: String): Pair<Scenario, TraceFile> {
            val h = Harness(FakeDevice(notice("Not enough ratings yet"))) { _, _ -> OK }
            h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "Not enough ratings yet")) }
            val scenario = Scenario("n", emptyList(), null, listOf(step))
            val trace = assertNotNull(h.runner.run(scenario, trace = null, mode = RunMode.LLM).updatedTrace)
            return scenario to TraceJson.parse(TraceJson.render(trace)).also { assertEquals(trace.steps, it.steps) }
        }
        fun replayed(recording: Pair<Scenario, TraceFile>, written: String) =
            replayRunner(FakeDevice(notice(written))).run(recording.first, trace = recording.second, mode = RunMode.REPLAY).status

        val quotingAPart = recorded("Verify \"Not enough ratings\" is shown")
        assertEquals(listOf("Not enough ratings"), quotingAPart.second.steps[0].evidence)
        assertEquals(StepStatus.PASSED, replayed(quotingAPart, "Not enough ratings: rate five more"))
        assertEquals(StepStatus.FAILED, replayed(quotingAPart, "Rate five more"))

        val quotingNothing = recorded("Verify the notice of too few ratings is shown")
        assertEquals(listOf("Not enough ratings yet"), quotingNothing.second.steps[0].evidence)
        assertEquals(StepStatus.FAILED, replayed(quotingNothing, "Not enough ratings: rate five more"))
    }

    @Test
    fun `a step that scrolled to find something is held by what it found, when the step says its words`() {
        val list = el(null, resourceId = "info_list", interactions = listOf("scrollable"), id = 0, center = Point(360, 700), bounds = Bounds(0, 200, 720, 1200))
        val atTheTop = layout(list, el("Year", id = 1, center = Point(360, 300), bounds = Bounds(0, 280, 720, 320), parentId = 0))
        val furtherDown = layout(list, el("Age rating", id = 1, center = Point(360, 700), bounds = Bounds(0, 680, 720, 720), parentId = 0))
        fun recorded(step: String): TraceStep {
            val h = Harness(DeviceWhoseSwipeChangesTheScreen(atTheTop, furtherDown)) { c, _ ->
                c.scrollToFind("info_list", "Age rating", "down")
                OK
            }
            h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "Age rating")) }
            return assertNotNull(h.runner.run(Scenario("s", emptyList(), null, listOf(step)), trace = null, mode = RunMode.LLM).updatedTrace).steps[0]
        }

        assertEquals(listOf("info_list reading \"Age rating\""), recorded("Scroll down to find Age rating").pointedAt.map { it.heldAs })
        assertTrue(recorded("Scroll down to the next block").pointedAt.isEmpty(), "what came into view by the scroll alone is not kept")
    }

    @Test
    fun `an answer that names nothing on the screen is said under the step, and so is a question that got no answer`() {
        val theLineAsItWasShown = """{"label":"웹툰","resourceId":"tab_webtoon"}"""
        fun record(answer: List<Int>?): Pair<ScenarioRunResult, List<String>> {
            val said = mutableListOf<String>()
            val h = Harness(tabThenFeed(), log = { said += it }, behavior = tapsTheTabWhenToldTo)
            h.executor.pointer = { _, _ -> answer }
            h.executor.namedButNotOnScreen = { step -> if (step.startsWith("Tap")) listOf(theLineAsItWasShown) else emptyList() }
            return h.runner.run(feedScenario, trace = null, mode = RunMode.LLM) to said
        }

        val (namedWhatIsNotThere, said) = record(emptyList())
        assertEquals(listOf(listOf(theLineAsItWasShown), emptyList()), namedWhatIsNotThere.steps.map { it.answeredWithWhatIsNotOnScreen })
        assertTrue(namedWhatIsNotThere.steps.none { it.whatHoldsItWasNotAnswered })
        assertTrue(namedWhatIsNotThere.steps[0].evidence.isEmpty() && namedWhatIsNotThere.steps[0].stateEvidence.isEmpty())
        assertTrue(said.any { "2 passed steps asked, 0 pointed at the screen, 1 answer not on the screen" in it }, said.joinToString("\n"))
        assertTrue(said.any { it.trim() == answerNotOnScreen(listOf(theLineAsItWasShown)) }, said.joinToString("\n"))

        val (unanswered, saidOfIt) = record(null)
        assertTrue(unanswered.steps.all { it.whatHoldsItWasNotAnswered && it.answeredWithWhatIsNotOnScreen.isEmpty() })
        assertTrue(saidOfIt.any { "0 pointed at the screen, 2 not answered" in it }, saidOfIt.joinToString("\n"))
        assertEquals(2, saidOfIt.count { it.trim() == WHAT_HOLDS_IT_WAS_NOT_ANSWERED })
    }

    @Test
    fun `a pointed button that kept its id and changed its words is held by the words, and a text in a list that was there by the list`() {
        fun screen(button: String, rating: String) = layout(
            el(button, resourceId = "follow_button", interactions = listOf("clickable"), id = 0, center = Point(360, 300)),
            el(null, resourceId = "feed_list", interactions = listOf("scrollable"), id = 1, center = Point(360, 700)),
            el(rating, id = 2, center = Point(360, 420), parentId = 1),
        )
        fun unfollowThenFollow() = FakeDevice(screen("Unfollow", "3.5"), screen("Unfollow", "3.5"), screen("Follow", "4.0"), screen("Follow", "4.0"))
        val unfollow = Scenario("f", emptyList(), null, listOf("Tap Unfollow"))
        val h = Harness(unfollowThenFollow()) { c, _ ->
            c.tap("Unfollow")
            OK
        }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "\"Follow\""), lineOf(numbered, "4.0")) }
        val trace = assertNotNull(h.runner.run(unfollow, trace = null, mode = RunMode.LLM).updatedTrace)
        assertEquals(listOf("Follow", "feed_list"), trace.steps[0].evidence)

        val stillReadsUnfollow = replayRunner(FakeDevice(screen("Unfollow", "3.5")))
        assertEquals(StepStatus.FAILED, stillReadsUnfollow.run(unfollow, trace = trace, mode = RunMode.REPLAY).status)
        assertEquals(StepStatus.PASSED, replayRunner(unfollowThenFollow()).run(unfollow, trace = trace, mode = RunMode.REPLAY).status)
    }

    private fun listOfCollections(vararg names: String) = layout(
        el("Collections", resourceId = "toolbarTitle", id = 0, center = Point(250, 104)),
        el(null, resourceId = "list", interactions = listOf("scrollable"), id = 1, center = Point(360, 641)),
        *names.mapIndexed { i, name ->
            el(name, resourceId = "collection_item", interactions = listOf("clickable"), id = 2 + i, center = Point(360, 236 + 110 * i), parentId = 1)
        }.toTypedArray(),
    )

    private fun filmsOf(collection: String) = layout(
        el(collection, resourceId = "toolbarTitle", id = 0, center = Point(250, 104)),
        el(null, resourceId = "list", interactions = listOf("scrollable"), id = 1, center = Point(360, 641)),
        el("Dune", id = 2, center = Point(136, 435), parentId = 1),
    )

    private val openTheFirstCollection = Scenario("c", emptyList(), null, listOf("Tap the first collection"))

    private fun pageOf(title: String, comingNext: String) = layout(
        el(title, resourceId = "toolbarTitle", id = 0, center = Point(250, 104)),
        el("Next", resourceId = "next", interactions = listOf("clickable"), id = 1, center = Point(600, 104)),
        el(comingNext, resourceId = "coming_next", id = 2, center = Point(360, 400)),
    )

    private val goToTheNextPage = Scenario("n", emptyList(), null, listOf("Tap Next"))

    @Test
    fun `a pointed element that kept its id and came to read what was already on screen is held as changed by the step, against the screen before it in each run`() {
        val recordedOn = pageOf("Top rated", comingNext = "Classics")
        val h = Harness(FakeDevice(recordedOn, recordedOn, pageOf("Classics", comingNext = "Dramas"), pageOf("Classics", comingNext = "Dramas"))) { c, _ ->
            c.tap("Next")
            OK
        }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "toolbarTitle")) }
        val trace = assertNotNull(h.runner.run(goToTheNextPage, trace = null, mode = RunMode.LLM).updatedTrace)

        assertEquals(listOf(PointedElement("toolbarTitle", changedByTheStep = true)), trace.steps[0].pointedAt.map { it.copy(bounds = null) })
        assertEquals(trace.steps[0].pointedAt, TraceJson.parse(TraceJson.render(trace)).steps[0].pointedAt)

        val onAnotherDaysData = pageOf("Westerns", comingNext = "Noir")
        val otherPagesThatDay = replayRunner(FakeDevice(onAnotherDaysData, onAnotherDaysData, pageOf("Noir", comingNext = "Epics")))
        assertEquals(StepStatus.PASSED, otherPagesThatDay.run(goToTheNextPage, trace = trace, mode = RunMode.REPLAY).status)

        val theTapDidNothing = replayRunner(FakeDevice(recordedOn)).run(goToTheNextPage, trace = trace, mode = RunMode.REPLAY)
        assertEquals(StepStatus.FAILED, theTapDidNothing.status)
        assertEquals("replay broken: evidence not on screen: a change of toolbarTitle", theTapDidNothing.steps[0].reason)
    }

    @Test
    fun `a pointed element that came to read what the tap read is held as reading what was tapped, against what the tap of each run read`() {
        val recordedOn = listOfCollections("Top rated", "Classics")
        val h = Harness(FakeDevice(recordedOn, recordedOn, filmsOf("Top rated"), filmsOf("Top rated"))) { c, _ ->
            c.tap("Top rated")
            OK
        }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "toolbarTitle")) }
        val trace = assertNotNull(h.runner.run(openTheFirstCollection, trace = null, mode = RunMode.LLM).updatedTrace)

        assertEquals(listOf(PointedElement("toolbarTitle", readsOfTheTapped = TappedPart.ITSELF)), trace.steps[0].pointedAt.map { it.copy(bounds = null) })
        assertEquals(listOf("toolbarTitle reading what was tapped"), heldBy(trace.steps[0].evidence, trace.steps[0].stateEvidence, trace.steps[0].pointedAt))
        assertEquals(trace.steps[0].pointedAt, TraceJson.parse(TraceJson.render(trace)).steps[0].pointedAt)

        val onAnotherDaysData = listOfCollections("Classics", "Top rated")
        val anotherCollectionIsFirst = replayRunner(FakeDevice(onAnotherDaysData, onAnotherDaysData, filmsOf("Classics")))
        assertEquals(StepStatus.PASSED, anotherCollectionIsFirst.run(openTheFirstCollection, trace = trace, mode = RunMode.REPLAY).status)

        val anotherOnesScreenOpened = replayRunner(FakeDevice(recordedOn, recordedOn, filmsOf("Classics")))
            .run(openTheFirstCollection, trace = trace, mode = RunMode.REPLAY)
        assertEquals(StepStatus.FAILED, anotherOnesScreenOpened.status)
        assertEquals("replay broken: evidence not on screen: toolbarTitle reading what was tapped", anotherOnesScreenOpened.steps[0].reason)

        assertEquals(StepStatus.FAILED, replayRunner(FakeDevice(recordedOn)).run(openTheFirstCollection, trace = trace, mode = RunMode.REPLAY).status)
    }

    private fun friends(vararg names: String, nameIs: String = "friend_name", alsoReadsTheName: String? = null) = layout(
        el("Friends", resourceId = "toolbarTitle", id = 0, center = Point(250, 104)),
        *names.flatMapIndexed { i, name ->
            val row = 1 + i * 10
            listOfNotNull(
                el(null, resourceId = "friend_item", interactions = listOf("clickable"), id = row, center = Point(360, 236 + 110 * i)),
                el(name, resourceId = nameIs, id = row + 1, center = Point(200, 226 + 110 * i), parentId = row),
                el("Rated 4.5", resourceId = "friend_meta", id = row + 2, center = Point(200, 256 + 110 * i), parentId = row),
                alsoReadsTheName?.let { el(name, resourceId = it, id = row + 3, center = Point(600, 236 + 110 * i), parentId = row) },
            )
        }.toTypedArray(),
    )

    private fun profileOf(name: String) = layout(
        el(name, resourceId = "profile_name", id = 0, center = Point(100, 660)),
        el("Followers", resourceId = "followers", interactions = listOf("clickable"), id = 1, center = Point(73, 716)),
    )

    private val openAFriendsProfile = Scenario(
        "f", emptyList(), null,
        listOf("Tap the first friend", "Verify the name of the friend just tapped is shown on the profile that opened"),
    )

    private fun recordedOpeningAFriendsProfile(friendsList: LogicalLayout): TraceFile {
        val h = Harness(FakeDevice(friendsList, friendsList, profileOf("Ann"), profileOf("Ann"))) { c, step ->
            if (step.startsWith("Tap")) c.tap(syntheticHandle(friendsList.elements.first { it.resourceId == "friend_item" }))
            OK
        }
        h.executor.pointer = { step, numbered -> listOf(lineOf(numbered, if (step.startsWith("Tap")) "followers" else "profile_name")) }
        return assertNotNull(h.runner.run(openAFriendsProfile, trace = null, mode = RunMode.LLM).updatedTrace)
    }

    @Test
    fun `a check of the row just tapped is held by the part of the row the element reads - another one's screen fails it in a replay`() {
        val recordedOn = friends("Ann", "Bob")
        val trace = recordedOpeningAFriendsProfile(recordedOn)

        assertEquals(listOf("followers"), trace.steps[0].pointedAt.map { it.heldAs })
        assertEquals(listOf("profile_name reading friend_name of what was tapped"), trace.steps[1].pointedAt.map { it.heldAs })
        assertEquals(trace.steps[1].pointedAt, TraceJson.parse(TraceJson.render(trace)).steps[1].pointedAt)

        val onAnotherDaysData = friends("Bob", "Ann")
        val anotherFriendIsFirst = replayRunner(FakeDevice(onAnotherDaysData, onAnotherDaysData, profileOf("Bob")))
        assertEquals(StepStatus.PASSED, anotherFriendIsFirst.run(openAFriendsProfile, trace = trace, mode = RunMode.REPLAY).status)

        val anotherOnesProfileOpened = replayRunner(FakeDevice(recordedOn, recordedOn, profileOf("Bob"))).run(openAFriendsProfile, trace = trace, mode = RunMode.REPLAY)
        assertEquals(listOf(StepStatus.PASSED, StepStatus.FAILED), anotherOnesProfileOpened.steps.map { it.status })
        assertEquals("replay broken: evidence not on screen: profile_name reading friend_name of what was tapped", anotherOnesProfileOpened.steps[1].reason)
    }

    @Test
    fun `what the row tapped reads in two places, or in a place with no id, is not written down as read off it`() {
        val twoPartsReadTheName = recordedOpeningAFriendsProfile(friends("Ann", "Bob", alsoReadsTheName = "friend_initials"))
        assertEquals(listOf("profile_name"), twoPartsReadTheName.steps[1].pointedAt.map { it.heldAs })

        val everyRowHoldsTwoOfThatId = recordedOpeningAFriendsProfile(friends("Ann", "Bob", alsoReadsTheName = "friend_name"))
        assertEquals(listOf("profile_name"), everyRowHoldsTwoOfThatId.steps[1].pointedAt.map { it.heldAs })
    }

    @Test
    fun `a row that has no such part in a replay is not compared - the step is held by the id alone and the run says so`() {
        val trace = recordedOpeningAFriendsProfile(friends("Ann", "Bob"))
        val said = mutableListOf<String>()
        val theNameIsTaggedOtherwiseNow = friends("Ann", "Bob", nameIs = "friend_title")
        val replayed = replayRunner(FakeDevice(theNameIsTaggedOtherwiseNow, theNameIsTaggedOtherwiseNow, profileOf("Bob")), log = { said += it })
            .run(openAFriendsProfile, trace = trace, mode = RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, replayed.status)
        assertTrue(said.any { "profile_name reading friend_name of what was tapped — held by its id alone in this run" in it }, said.joinToString("\n"))
    }

    @Test
    fun `what was tapped is read off only until something else is done - a check after going back is held as before`() {
        val friendsList = friends("Ann", "Bob")
        val scenario = Scenario("s", emptyList(), null, listOf("Tap the first friend", "Go back", "Verify the name is shown"))
        val h = Harness(FakeDevice(friendsList, friendsList, profileOf("Ann"), profileOf("Ann"))) { c, step ->
            if (step.startsWith("Tap")) c.tap(syntheticHandle(friendsList.elements.first { it.resourceId == "friend_item" }))
            if (step.startsWith("Go")) c.back()
            OK
        }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "profile_name")) }
        val trace = assertNotNull(h.runner.run(scenario, trace = null, mode = RunMode.LLM).updatedTrace)

        assertEquals("profile_name reading friend_name of what was tapped", trace.steps[0].pointedAt.single().heldAs)
        assertEquals(listOf("profile_name"), trace.steps[2].pointedAt.map { it.heldAs })
    }

    @Test
    fun `a step that acted is not held by what it left as it was - the recording says so and the trace holds it by nothing`() {
        val said = mutableListOf<String>()
        val recordedOn = listOfCollections("Top rated", "Classics")
        val h = Harness(FakeDevice(recordedOn, recordedOn, filmsOf("Collections"), filmsOf("Collections")), log = { said += it }) { c, _ ->
            c.tap("Top rated")
            OK
        }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "toolbarTitle"), lineOf(numbered, "\"list\"")) }
        val trace = assertNotNull(h.runner.run(openTheFirstCollection, trace = null, mode = RunMode.LLM).updatedTrace)

        assertTrue(trace.steps[0].pointedAt.isEmpty() && trace.steps[0].evidence.isEmpty())
        assertTrue(said.any { it.trim().startsWith("not held by toolbarTitle, list: on screen before the step and reading the same") }, said.joinToString("\n"))
    }

    @Test
    fun `a row that only took the focus when it was tapped does not hold the step - its words were there before the tap`() {
        val said = mutableListOf<String>()
        fun notices(firstHasTheFocus: Boolean, bodyIsOpen: Boolean) = layout(
            *listOfNotNull(
                el("Notice of the day", interactions = listOf("clickable"), state = if (firstHasTheFocus) listOf("focused") else emptyList(), id = 0, center = Point(360, 200)),
                el("The body of the notice", id = 1, center = Point(360, 400)).takeIf { bodyIsOpen },
                el("Terms changed", interactions = listOf("clickable"), id = 2, center = Point(360, 600)),
            ).toTypedArray(),
        )
        val open = notices(firstHasTheFocus = false, bodyIsOpen = true)
        val folded = notices(firstHasTheFocus = true, bodyIsOpen = false)
        val h = Harness(FakeDevice(open, open, folded, folded), log = { said += it }) { c, _ ->
            c.tap("Notice of the day")
            OK
        }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "Notice of the day")) }
        val foldTheFirstNotice = Scenario("n", emptyList(), null, listOf("Tap the first notice"))
        val trace = assertNotNull(h.runner.run(foldTheFirstNotice, trace = null, mode = RunMode.LLM).updatedTrace)

        assertTrue(trace.steps[0].pointedAt.isEmpty() && trace.steps[0].evidence.isEmpty(), "held by ${trace.steps[0].evidence}")
        assertTrue(said.any { it.trim().startsWith("not held by Notice of the day: on screen before the step and reading the same") }, said.joinToString("\n"))
    }

    private fun notices(bodyIsOpen: Boolean) = layout(
        *listOfNotNull(
            el("Notice of the day", interactions = listOf("clickable"), id = 0, center = Point(360, 200)),
            el("The body of the notice", id = 1, center = Point(360, 400)).takeIf { bodyIsOpen },
            el("Terms changed", interactions = listOf("clickable"), id = 2, center = Point(360, 600)),
        ).toTypedArray(),
    )

    private val foldTheFirstNotice = Scenario("n", emptyList(), null, listOf("Tap the first notice"))

    @Test
    fun `a step that only took something away is held by what is gone, and its replay fails while that is still on screen`() {
        val said = mutableListOf<String>()
        val open = notices(bodyIsOpen = true)
        val folded = notices(bodyIsOpen = false)
        val h = Harness(FakeDevice(open, open, folded, folded), log = { said += it }) { c, _ ->
            c.tap("Notice of the day")
            OK
        }
        h.executor.pointer = { _, _ -> emptyList() }
        h.executor.namedOfWhatIsGone = { _, before -> before.filter { it.label == "The body of the notice" } }
        val trace = assertNotNull(h.runner.run(foldTheFirstNotice, trace = null, mode = RunMode.LLM).updatedTrace)

        assertEquals(listOf("The body of the notice"), trace.steps[0].gone)
        assertEquals(trace.steps[0].gone, TraceJson.parse(TraceJson.render(trace)).steps[0].gone)
        assertTrue(said.any { it.trim() == "step 1 held by: The body of the notice gone" }, said.joinToString("\n"))
        assertTrue(said.none { it.contains("not held by") }, said.joinToString("\n"))

        assertEquals(StepStatus.PASSED, replayRunner(FakeDevice(open, open, folded)).run(foldTheFirstNotice, trace = trace, mode = RunMode.REPLAY).status)
        val theTapDidNothing = replayRunner(FakeDevice(open)).run(foldTheFirstNotice, trace = trace, mode = RunMode.REPLAY)
        assertEquals(StepStatus.FAILED, theTapDidNothing.status)
        assertEquals("replay broken: evidence not on screen: The body of the notice gone", theTapDidNothing.steps[0].reason)

        val foldedToBeginWith = replayRunner(FakeDevice(folded)).run(foldTheFirstNotice, trace = trace, mode = RunMode.REPLAY)
        assertEquals(StepStatus.FAILED, foldedToBeginWith.status, "it was not there to be taken away")
        assertEquals("replay broken: evidence not on screen: The body of the notice gone", foldedToBeginWith.steps[0].reason)
    }

    @Test
    fun `what the model named as gone is not taken when it is still on the screen, nor for a step that only looked`() {
        val open = notices(bodyIsOpen = true)
        val stillOpen = Harness(FakeDevice(open, open, open, open)) { c, _ ->
            c.tap("Terms changed")
            OK
        }
        stillOpen.executor.pointer = { _, _ -> emptyList() }
        stillOpen.executor.namedOfWhatIsGone = { _, before -> before.filter { it.label == "The body of the notice" } }
        val tapped = Scenario("t", emptyList(), null, listOf("Tap the second notice"))
        assertEquals(emptyList(), assertNotNull(stillOpen.runner.run(tapped, trace = null, mode = RunMode.LLM).updatedTrace).steps[0].gone)

        val folded = notices(bodyIsOpen = false)
        val onlyLooked = Harness(FakeDevice(folded)) { _, _ -> OK }
        onlyLooked.executor.pointer = { _, _ -> emptyList() }
        onlyLooked.executor.namedOfWhatIsGone = { _, _ -> open.elements.filter { it.label == "The body of the notice" } }
        val look = Scenario("l", emptyList(), null, listOf("Verify the body of the first notice is not shown"))
        assertEquals(emptyList(), assertNotNull(onlyLooked.runner.run(look, trace = null, mode = RunMode.LLM).updatedTrace).steps[0].gone)
    }

    @Test
    fun `a check is held by what was there before it, as it is what a check looks at`() {
        val h = Harness(FakeDevice(filmsOf("Top rated"))) { _, _ -> OK }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "toolbarTitle")) }
        val look = Scenario("c", emptyList(), null, listOf("Verify the title of the collection is visible"))
        val trace = assertNotNull(h.runner.run(look, trace = null, mode = RunMode.LLM).updatedTrace)

        assertEquals(listOf(PointedElement("toolbarTitle", trace.steps[0].pointedAt.single().bounds)), trace.steps[0].pointedAt)
    }

    @Test
    fun `a pointed element that was there before the step is held by its own id, one with no id by the nearest id around it — not by what wraps the screen`() {
        fun ranking(vararg inTheList: LogicalElement) = layout(
            el(null, resourceId = "refresh_layout", id = 0, center = Point(360, 700)),
            el(null, resourceId = "ranking_list", interactions = listOf("scrollable"), id = 1, center = Point(360, 700), parentId = 0),
            *inTheList,
        )
        val cell = el(null, resourceId = "ranking_item", id = 2, center = Point(360, 420), parentId = 1)
        val title = el("Dune", id = 3, center = Point(400, 420), parentId = 2)
        val withRankNumbers = ranking(cell, title, el("1", resourceId = "ranking_number", id = 4, center = Point(60, 420), parentId = 2))
        val look = Scenario("r", emptyList(), null, listOf("Verify the first film shows its rank and its title"))

        val h = Harness(FakeDevice(withRankNumbers)) { _, _ -> OK }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "ranking_number"), lineOf(numbered, "Dune")) }
        val trace = assertNotNull(h.runner.run(look, trace = null, mode = RunMode.LLM).updatedTrace)
        assertEquals(listOf("ranking_number", "ranking_item"), trace.steps[0].evidence)

        assertEquals(StepStatus.PASSED, replayRunner(FakeDevice(withRankNumbers)).run(look, trace = trace, mode = RunMode.REPLAY).status)
        val listStillThereWithoutRankNumbers = replayRunner(FakeDevice(ranking(cell, title)))
        assertEquals(StepStatus.FAILED, listStillThereWithoutRankNumbers.run(look, trace = trace, mode = RunMode.REPLAY).status)
    }

    @Test
    fun `the answer to the question is read as one name a line — each once, without what was put around it, NONE for nothing`() {
        assertEquals(listOf("오늘의 웹툰", "feed_list"), namesIn("오늘의 웹툰\nfeed_list\n"))
        assertEquals(listOf("평가함"), namesIn("- \"평가함\"\n- `평가함`"))
        assertEquals(emptyList(), namesIn("NONE"))
        assertEquals(emptyList(), namesIn("""{"label":"NONE"}"""), "the word for nothing, put into the line an element is answered as")
        assertEquals(listOf("저장"), namesIn("{\"label\":\"none\"}\n저장"))
        val anElementThatReadsNone = """{"label":"NONE","resourceId":"sort"}"""
        assertEquals(listOf(anElementThatReadsNone), namesIn(anElementThatReadsNone))
        assertNull(namesIn("  \n"))
    }

    @Test
    fun `a trace from when a step had one pointed element is read, and one with none replays the same`() {
        val withOnePointedElement = """{"scenario":"t","recordedWith":{"agentVersion":"0"},"steps":[{"text":"Tap the tab","because":{"ref":"웹툰 홈","bounds":[0,250,720,350],"inside":2},"actions":[],"evidence":{"appeared":["웹툰 홈"]}}]}"""
        assertEquals(listOf(PointedElement("웹툰 홈", Bounds(0, 250, 720, 350), 2)), TraceJson.parse(withOnePointedElement).steps[0].pointedAt)
        val withNone = TraceFile("t", AGENT_VERSION, null, listOf(TraceStep("Verify \"웹툰\" is shown", emptyList(), listOf("웹툰"))))
        assertTrue("because" !in TraceJson.render(withNone))
        val replayed = replayRunner(FakeDevice(tabScreen))
            .run(Scenario("t", emptyList(), null, listOf("Verify \"웹툰\" is shown")), trace = withNone, mode = RunMode.REPLAY)
        assertEquals(StepStatus.PASSED, replayed.status)
        assertTrue(replayed.steps.all { it.pointedAt.isEmpty() })
    }

    @Test
    fun `scenario device settings are pinned before setup and restored when the scenario ends`() {
        val h = Harness(tabThenHome(), behavior = alwaysTapsTheTab)
        val configBaseline = ""
        h.ops.settings["secure.credential_service"] = configBaseline
        val pinned = scenario.copy(setup = Scenario.Setup(deeplink = "app://home", launch = false,
            device = DevicePins(settings = listOf(DeviceSetting("secure", "credential_service", "com.google/.Pw")))))

        val result = h.runner.run(pinned, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(listOf("put secure.credential_service=com.google/.Pw", "put secure.credential_service="), h.ops.settingLog)
        assertEquals(configBaseline, h.ops.settings["secure.credential_service"], "next scenario starts from the baseline")
    }

    private val offline = scenario.copy(setup = Scenario.Setup(deeplink = "app://home", launch = false, device = DevicePins(network = false)))

    @Test
    fun `a scenario without a network runs in airplane mode and gives the network back when it ends`() {
        var airplaneDuringStep: Boolean? = null
        lateinit var h: Harness
        h = Harness(tabThenHome()) { c, text ->
            airplaneDuringStep = h.ops.airplane
            alwaysTapsTheTab(c, text)
        }

        val result = h.runner.run(offline, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(true, airplaneDuringStep)
        assertEquals(listOf("airplane on", "airplane off"), h.ops.airplaneLog)
        assertEquals(false, h.ops.airplane, "the next scenario has a network again")
        assertEquals(listOf("com.example|null|false|false|app://home"), h.ops.setups, "the app was opened after the network went away")
    }

    @Test
    fun `taking the network away is refused on a person's phone and over wireless adb - the scenario fails at setup, untouched`() {
        for (prepare in listOf<(FakeOps) -> Unit>({ it.emulator = false }, { it.wireless = true })) {
            val h = Harness(FakeDevice(tabScreen)) { _, _ -> OK }
            prepare(h.ops)

            val result = h.runner.run(offline, trace = null, mode = RunMode.LLM)

            assertEquals(StepStatus.FAILED, result.status)
            assertTrue(result.setupFailed)
            assertTrue(assertNotNull(result.steps[0].reason).startsWith("setup failed: network: off"), result.steps[0].reason)
            assertTrue("airplane on" !in h.ops.airplaneLog && h.ops.setups.isEmpty(), "${h.ops.airplaneLog} ${h.ops.setups}")
        }
    }

    @Test
    fun `device settings are restored even when setup fails, and a physical device is left alone`() {
        val settings = FakeOps()
        val setupFails = object : DeviceOps by settings {
            override fun setup(app: String?, appState: String?, clearData: Boolean, launch: Boolean, deeplink: String?, locale: String?): String? = throw RuntimeException("adb shell am start failed")
        }
        val pinned = scenario.copy(setup = Scenario.Setup(deeplink = "app://home", launch = false,
            device = DevicePins(settings = listOf(DeviceSetting("secure", "autofill_service", "com.x/.Af")))))

        val result = replayRunner(FakeDevice(tabScreen), setupFails).run(pinned, trace = null, mode = RunMode.REPLAY)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals(listOf("put secure.autofill_service=com.x/.Af", "delete secure.autofill_service"), settings.settingLog)

        val phone = Harness(FakeDevice(tabScreen)) { _, _ -> OK }
        phone.ops.emulator = false
        phone.runner.run(pinned, trace = null, mode = RunMode.LLM)
        assertTrue(phone.ops.settingLog.isEmpty(), "never rewrite a person's phone settings")
    }

    @Test
    fun `app locale is set inside setup after the clear that wipes it, a scenario override wins, and the prior locale comes back`() {
        val h = Harness(tabThenHome(), locale = "ko-KR", behavior = alwaysTapsTheTab)
        h.ops.appLocale = "en-US"
        val guest = scenario.copy(setup = Scenario.Setup(deeplink = null, launch = true, clearData = true))

        assertEquals(StepStatus.PASSED, h.runner.run(guest, trace = null, mode = RunMode.LLM).status)
        assertEquals(listOf("locale ko-KR", "locale en-US"), h.ops.localeLog, "set once by setup (after the clear), restored once at the end")
        assertEquals("en-US", h.ops.appLocale)

        h.ops.localeLog.clear()
        val english = guest.copy(setup = guest.setup?.copy(device = DevicePins(locale = "en-US")))
        h.runner.run(english, trace = null, mode = RunMode.LLM)
        assertEquals(listOf("locale en-US"), h.ops.localeLog, "the scenario's own locale beats the config baseline; nothing to restore when it already matched")

        h.ops.localeLog.clear()
        val noSetup = scenario.copy(setup = null)
        h.runner.run(noSetup, trace = null, mode = RunMode.LLM)
        assertTrue(h.ops.localeLog.isEmpty(), "no setup, no launch — the app's language is left alone")
    }

    @Test
    fun `llm steps carry the model's time and tokens into the result and report json`() {
        val cost = LlmStats(calls = 3, durationMs = 1200, promptTokens = 20_000, completionTokens = 300, peakPromptTokens = 9_000)
        val h = Harness(tabThenHome()) { c, text ->
            if (text.startsWith("Tap")) c.tap("웹툰")
            Verdict(true, "ok", llm = cost)
        }

        val result = h.runner.run(scenario, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(cost, result.steps[0].llm, "each llm step keeps its own stats")
        assertEquals(cost, result.steps[1].llm, "the Verify step is the model's too")
        assertEquals(LlmStats.sum(listOf(cost, cost)), result.llm, "scenario stats = sum over llm steps")

        val json = writeResult(result, "llm", h.ops, h.reportDir).readText()
        assertTrue("\"llm\": {" in json && "\"peakPromptTokens\": 9000" in json, json)
        assertEquals(3, Regex("\"llm\": \\{").findAll(json).count(), "scenario-level + one per step\n$json")
    }

    @Test
    fun `the result accounts for the device time of its steps and the log says what the first observation cost`() {
        val log = mutableListOf<String>()
        val h = Harness(tabThenHome(), log = log::add, behavior = tapsTheTabWhenToldTo)

        val result = h.runner.run(scenario, trace = null, mode = RunMode.LLM)

        assertEquals(4, result.deviceCost.dumps, "first observation (2) + the tap's settle (2)")
        assertEquals(1, result.deviceCost.gestures)
        assertTrue(log.any { it.trim().startsWith("first observation") && "2 dumps" in it }, log.joinToString("\n"))
        assertTrue(log.any { "step 1: PASSED" in it && "observe" in it && "4 dumps" in it }, log.joinToString("\n"))
        val line = timeLine(10_000, listOf(result.copy(setupMs = 2_000, wallMs = 9_000, durationMs = 8_000)))
        assertTrue(line.startsWith("time 10.0s = setup 20% 2.0s") && "4 dumps" in line && "wrap-up 10% 1.0s" in line && "other" in line, line)
    }

    @Test
    fun `llm mode records a trace when all steps pass`() {
        val h = Harness(tabThenHome()) { c, text ->
            if (text.startsWith("Tap")) {
                c.tap("웹툰")
                Verdict(true, "tab selected")
            } else {
                Verdict(true, "shown")
            }
        }

        val result = h.runner.run(scenario, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(listOf("llm", "llm"), result.steps.map { it.ranBy })
        assertEquals(2, h.executor.calls, "every step is the model's, the Verify step included")
        assertEquals(1, h.ops.setups.size, "setup must run once, by the runner not the model")

        val trace = assertNotNull(result.updatedTrace)
        assertEquals("webtoon-tab", trace.scenario)
        assertEquals("5.4.0", trace.appVersionName)
        assertEquals(2, trace.steps.size)
        val tap = trace.steps[0].actions.single()
        assertEquals("tap", tap.tool)
        assertEquals("웹툰", tap.target?.label)
        assertEquals(Point(360, 1176), tap.target?.lastCoords)
        assertTrue(trace.steps.all { it.evidence.isEmpty() && it.stateEvidence.isEmpty() }, "what a step quotes is no evidence of its own")
        assertTrue(File(h.reportDir, "logcat.txt").exists().not(), "the fake dumps no logcat; nothing else is written by the runner itself")
    }

    @Test
    fun `failed step skips the rest and records no trace`() {
        val h = Harness(FakeDevice(tabScreen, tabScreen)) { _, text ->
            if (text.startsWith("Tap")) Verdict(false, "element not found") else Verdict(true, "unreachable")
        }

        val result = h.runner.run(scenario, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED), result.steps.map { it.status })
        assertNull(result.steps[1].ranBy)
        assertNull(result.updatedTrace)
        assertEquals(1, h.executor.calls, "skipped steps must not reach the LLM")
    }

    @Test
    fun `a Verify step is judged by the model like any other step`() {
        val h = Harness(FakeDevice(homeScreen)) { _, _ -> Verdict(true, "judged by llm") }
        val result = h.runner.run(
            scenario.copy(steps = listOf("Verify \"웹툰 홈\" is shown")),
            trace = null, mode = RunMode.LLM,
        )
        assertEquals(StepStatus.PASSED, result.status)
        assertEquals("llm", result.steps[0].ranBy)
        assertEquals(1, h.executor.calls)
    }

    @Test
    fun `a like pressed again is recorded as the state it turned off, and the look after it is held by the same`() {
        fun like(vararg state: String) = el("좋아요", resourceId = "textLike", interactions = listOf("clickable"), state = state.toList(), center = Point(360, 428))
        val liked = layout(like("selected"))
        val notLiked = layout(like())
        val cancel = Scenario("like", emptyList(), Scenario.Setup(deeplink = "app://person", launch = false), listOf(
            "\"좋아요\"를 누른다",
            "\"좋아요\"가 selected 상태가 아닌지 확인한다",
        ))
        val h = Harness(FakeDevice(liked, liked, notLiked, notLiked)) { c, text ->
            if (text.endsWith("누른다")) c.tap("좋아요")
            OK
        }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "textLike")) }

        val steps = assertNotNull(h.runner.run(cancel, trace = null, mode = RunMode.LLM).updatedTrace).steps

        val turnedOff = listOf(StateEvidence("textLike", "selected", on = false))
        assertEquals(turnedOff, steps[0].stateEvidence, "the tap: the element is there without the state it had")
        assertTrue(steps[1].actions.isEmpty())
        assertEquals(turnedOff, steps[1].stateEvidence, "the look: what the tap turned off, named by the quote")
    }

    private val firstFilm = InItem("upcoming_item", 0)
    private val wishOfFirstFilm = Point(600, 300)

    private fun films(firstWished: Boolean, secondWished: Boolean): LogicalLayout {
        fun wish(on: Boolean, at: Point, cell: Int) = el("보고싶어요", resourceId = "btnWish", interactions = listOf("clickable"),
            state = if (on) listOf("checked") else emptyList(), center = at, parentId = cell)
        return layout(
            el(null, resourceId = "list", interactions = listOf("scrollable"), center = Point(360, 600)),
            el(null, resourceId = "upcoming_item", center = Point(360, 300), parentId = 0),
            wish(firstWished, wishOfFirstFilm, cell = 1),
            el(null, resourceId = "upcoming_item", center = Point(360, 500), parentId = 0),
            wish(secondWished, Point(600, 500), cell = 3),
        )
    }

    private class DeviceWhoseSwipeChangesTheScreen(first: LogicalLayout, private val afterSwipe: LogicalLayout) : Device {
        private val shown = StaticDevice(first)
        override fun observe(): LogicalLayout = shown.layout
        override fun tap(x: Int, y: Int) {}
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) { shown.layout = afterSwipe }
        override fun inputText(text: String, resourceId: String?) {}
        override fun keyBack() {}
        override fun sleep(ms: Long) {}
    }

    private class DeviceWhoseTapChangesTheScreen(first: LogicalLayout, private val afterTap: (LogicalLayout) -> LogicalLayout) : Device {
        private val shown = StaticDevice(first)
        override fun observe(): LogicalLayout = shown.layout
        override fun tap(x: Int, y: Int) { shown.layout = afterTap(shown.layout) }
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) {}
        override fun inputText(text: String, resourceId: String?) {}
        override fun keyBack() {}
        override fun sleep(ms: Long) {}
    }

    private fun firstFilmIsWished(screen: LogicalLayout) = "checked" in screen.elements[2].state
    private fun filmsWhereTheTapTogglesTheFirst() =
        DeviceWhoseTapChangesTheScreen(films(firstWished = false, secondWished = true)) { films(!firstFilmIsWished(it), secondWished = true) }

    private val wishThenUnwish = Scenario("wish", emptyList(), Scenario.Setup(deeplink = "app://upcoming", launch = false), listOf(
        "Tap the first film's wish button",
        "Verify the first film's wish button is checked",
        "Tap the first film's wish button",
        "Verify the first film's wish button is not checked",
    ))

    @Test
    fun `the button of one row is held by the row it is in — another row's neither passes for it nor fails it, and the look after a turn-off keeps the state turned off`() {
        val h = Harness(filmsWhereTheTapTogglesTheFirst()) { c, text ->
            if (text.startsWith("Tap")) c.tap(syntheticHandle(wishOfFirstFilm))
            OK
        }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "btnWish")) }

        val trace = assertNotNull(h.runner.run(wishThenUnwish, trace = null, mode = RunMode.LLM).updatedTrace)

        val wished = listOf(StateEvidence("btnWish", "checked", item = firstFilm))
        val notWished = listOf(StateEvidence("btnWish", "checked", on = false, item = firstFilm))
        assertEquals(listOf(wished, wished, notWished, notWished), trace.steps.map { it.stateEvidence }, "the second film is wished all along")
        assertEquals("upcoming_item #1 › btnWish≠checked", notWished.single().whereItIs)
        val reread = TraceJson.parse(TraceJson.render(trace))
        assertEquals(trace.steps, reread.steps)

        assertEquals(StepStatus.PASSED, replayRunner(filmsWhereTheTapTogglesTheFirst()).run(wishThenUnwish, trace = reread, mode = RunMode.REPLAY).status)
        val tapThatDoesNothing = replayRunner(DeviceWhoseTapChangesTheScreen(films(firstWished = false, secondWished = true)) { it })
            .run(wishThenUnwish, trace = reread, mode = RunMode.REPLAY)
        assertEquals("replay broken: evidence not on screen: upcoming_item #1 › btnWish=checked", tapThatDoesNothing.failure)
    }

    @Test
    fun `an id pointed at inside a row is looked for in that row`() {
        fun ranking(firstHasItsNumber: Boolean) = layout(
            el(null, resourceId = "ranking_item", center = Point(360, 300)),
            if (firstHasItsNumber) el("1", resourceId = "ranking_number", center = Point(60, 300), parentId = 0) else el("Dune", center = Point(60, 300), parentId = 0),
            el(null, resourceId = "ranking_item", center = Point(360, 500)),
            el("2", resourceId = "ranking_number", center = Point(60, 500), parentId = 2),
        )
        val look = Scenario("r", emptyList(), null, listOf("Verify the first film shows its rank"))
        val h = Harness(FakeDevice(ranking(firstHasItsNumber = true))) { _, _ -> OK }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "ranking_number")) }

        val trace = assertNotNull(h.runner.run(look, trace = null, mode = RunMode.LLM).updatedTrace)

        assertEquals(listOf("ranking_number"), trace.steps[0].evidence)
        assertEquals(listOf(InItem("ranking_item", 0)), trace.steps[0].pointedAt.map { it.item })
        assertEquals(StepStatus.PASSED, replayRunner(FakeDevice(ranking(firstHasItsNumber = true))).run(look, trace = trace, mode = RunMode.REPLAY).status)
        val onlyTheSecondHasOne = replayRunner(FakeDevice(ranking(firstHasItsNumber = false))).run(look, trace = trace, mode = RunMode.REPLAY)
        assertEquals("replay broken: evidence not on screen: ranking_item #1 › ranking_number", onlyTheSecondHasOne.failure)
    }

    @Test
    fun `a state on an id that several share is recorded by the words the step says, and as it is when the step does not say them`() {
        fun tabs(selected: Int) = layout(
            el("Films", resourceId = "text1", interactions = listOf("clickable"), state = if (selected == 0) listOf("selected") else emptyList(), center = Point(120, 100)),
            el("Books", resourceId = "text1", interactions = listOf("clickable"), state = if (selected == 1) listOf("selected") else emptyList(), center = Point(360, 100)),
        )
        val log = mutableListOf<String>()
        val h = Harness(DeviceWhoseTapChangesTheScreen(tabs(selected = 0)) { tabs(selected = 1) }, log = { log += it }) { c, _ ->
            c.tap("Books")
            OK
        }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "\"Books\"")) }

        fun recorded(step: String) = assertNotNull(h.runner.run(Scenario("t", emptyList(), null, listOf(step)), trace = null, mode = RunMode.LLM).updatedTrace)

        assertEquals(listOf(StateEvidence("Books", "selected")), recorded("Tap the Books tab").steps[0].stateEvidence)
        assertTrue(log.none { "does not say which" in it }, log.joinToString("\n"))

        assertEquals(listOf(StateEvidence("text1", "selected")), recorded("Tap the second tab").steps[0].stateEvidence)
        assertTrue(log.any { "text1=selected does not say which: 2 on screen share the id text1, so any one of them selected passes" in it }, log.joinToString("\n"))
    }

    @Test
    fun `a look has no evidence when it was not answered or when it failed, and neither has the tap before it`() {
        val asList = layout(el(resourceId = "activity_list"))
        val look = Scenario("view", emptyList(), Scenario.Setup(deeplink = "app://activity", launch = false), listOf("목록이 리스트로 보이는지 확인한다"))
        val lookAsFirstStep = Harness(FakeDevice(asList)) { _, _ -> OK }.runner.run(look, trace = null, mode = RunMode.LLM)
        assertTrue(assertNotNull(lookAsFirstStep.updatedTrace).steps.single().evidence.isEmpty())

        val toggle = el("리스트로 보기", interactions = listOf("clickable"), center = Point(673, 404))
        val failedLookAfterTap = Harness(FakeDevice(layout(toggle), layout(toggle), layout(toggle, el(resourceId = "activity_list")))) { c, text ->
            if (text.endsWith("누른다")) {
                c.tap("리스트로 보기")
                OK
            } else {
                Verdict(false, "drawn as a grid")
            }
        }.runner.run(look.copy(steps = listOf("\"리스트로 보기\"를 누른다") + look.steps), trace = null, mode = RunMode.LLM)
        assertEquals(listOf(StepStatus.PASSED, StepStatus.FAILED), failedLookAfterTap.steps.map { it.status })
        assertTrue(failedLookAfterTap.steps[0].evidence.isEmpty(), "neither the words the step quotes nor the id the tap brought")
        assertTrue(failedLookAfterTap.steps[1].evidence.isEmpty())
    }

    @Test
    fun `criterion is split from the command and passed separately, full text stays in the trace`() {
        val h = Harness(tabThenHome()) { c, text ->
            assertEquals("Tap the \"웹툰\" tab", text, "criterion must not reach the COMMAND")
            c.tap("웹툰")
            OK
        }
        val step = "Tap the \"웹툰\" tab :: the \"웹툰 홈\" screen should appear"
        val result = h.runner.run(scenario.copy(steps = listOf(step)), trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(listOf<String?>("the \"웹툰 홈\" screen should appear"), h.executor.criteria)
        val traceStep = assertNotNull(result.updatedTrace).steps.single()
        assertEquals(step, traceStep.text, "trace keeps the full step text (replay matches on it)")
        assertTrue("웹툰 홈" in traceStep.evidence, "criterion anchor must be harvested as evidence: ${traceStep.evidence}")
    }

    @Test
    fun `criterion anchor missing on screen fails the step even when the LLM passed it`() {
        val h = Harness(tabThenHome()) { c, _ ->
            c.tap("웹툰")
            Verdict(true, "looks fine to me")
        }
        val step = "Tap the \"웹툰\" tab :: the \"없는화면\" title should appear"
        val result = h.runner.run(scenario.copy(steps = listOf(step)), trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.FAILED, result.status)
        assertTrue("criterion anchor not on screen" in assertNotNull(result.steps[0].reason), "${result.steps[0].reason}")
        assertNull(result.updatedTrace, "an unverifiable criterion must not be committed to a trace")
    }

    private val goodTrace = TraceFile(
        scenario = "webtoon-tab",
        agentVersion = AGENT_VERSION,
        appVersionName = "5.4.0",
        steps = listOf(
            TraceStep(
                "Tap the \"웹툰\" tab",
                listOf(TraceAction("tap", target = TraceTarget(null, "웹툰", Point(360, 1176)))),
                listOf("웹툰 홈"),
            ),
            TraceStep("Verify \"웹툰 홈\" is shown", emptyList(), listOf("웹툰 홈")),
        ),
    )

    private val tapOnALabelThatIsNotThere = TraceAction("tap", target = TraceTarget(null, "틀린라벨", Point(360, 1176)))

    @Test
    fun `replay passes with zero LLM calls and no trace rewrite`() {
        val result = replayRunner(tabThenHome()).run(scenario, goodTrace, RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(listOf("replay", "replay"), result.steps.map { it.ranBy })
        assertNull(result.updatedTrace, "clean replay must not rewrite the trace")
    }

    private class KillableApp(
        private val dev: StaticDevice,
        private val shownAfterKill: LogicalLayout?,
        private val notTried: String? = null,
        private val fake: FakeOps = FakeOps(),
    ) : DeviceOps by fake {
        val killed = mutableListOf<String>()
        val broughtBackBy = mutableListOf<WayBack>()
        override fun evictAndReturn(app: String, back: WayBack): String? {
            killed += app
            broughtBackBy += back
            shownAfterKill?.let { dev.layout = it }
            return notTried
        }
    }

    private fun wayInRunner(ops: DeviceOps, dev: StaticDevice, log: MutableList<String> = mutableListOf(), wayIn: Boolean = true, onRestoreCheckStarts: () -> Unit = {}): ScenarioRunner {
        val tapOpensHome = object : Device by dev {
            override fun tap(x: Int, y: Int) { dev.layout = homeScreen }
        }
        return replayRunner(tapOpensHome, ops, log = log::add, wayIn = wayIn, onRestoreCheckStarts = onRestoreCheckStarts)
    }

    @Test
    fun `the caller is told when the kill is about to happen, once the way in's steps are over - and not when there will be no kill`() {
        StaticDevice(tabScreen).let { dev ->
            val ops = KillableApp(dev, shownAfterKill = homeScreen)
            val killedWhenTold = mutableListOf<Int>()
            val log = mutableListOf<String>()
            wayInRunner(ops, dev, log, onRestoreCheckStarts = { killedWhenTold += ops.killed.size; log += "told" }).run(scenario, goodTrace, RunMode.REPLAY)
            assertEquals(listOf(0), killedWhenTold, "once, before the kill")
            assertTrue(log.indexOf("told") > log.indexOfLast { it.trim().startsWith("step 2") }, log.joinToString("\n"))
        }
        StaticDevice(tabScreen).let { dev ->
            var told = 0
            val lastStepHeldByNothing = goodTrace.copy(steps = listOf(goodTrace.steps[0], goodTrace.steps[1].copy(evidence = emptyList())))
            wayInRunner(KillableApp(dev, shownAfterKill = homeScreen), dev, onRestoreCheckStarts = { told++ }).run(scenario, lastStepHeldByNothing, RunMode.REPLAY)
            wayInRunner(KillableApp(dev, shownAfterKill = homeScreen), dev, wayIn = false, onRestoreCheckStarts = { told++ }).run(scenario, goodTrace, RunMode.REPLAY)
            assertEquals(0, told)
        }
    }

    @Test
    fun `a way in's replay ends by killing the app in the background - the screen has come back when the last step's evidence is there again`() {
        val dev = StaticDevice(tabScreen)
        val ops = KillableApp(dev, shownAfterKill = homeScreen)
        val log = mutableListOf<String>()

        val result = wayInRunner(ops, dev, log).run(scenario, goodTrace, RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(listOf("com.example"), ops.killed)
        assertEquals(listOf(WayBack.RECENT_APPS), ops.broughtBackBy)
        assertEquals(StepStatus.PASSED, result.restore?.status, result.restore?.reason)
        assertEquals(listOf("웹툰 홈"), result.restore?.expected, "what the way in's last step was held by")
        assertNull(result.updatedTrace, "nothing of it goes to the trace")
        assertEquals(2, result.steps.size, "nor among the steps")
        assertTrue(log.any { it.trim().startsWith("restore: PASSED") }, log.joinToString("\n"))
    }

    @Test
    fun `a TV has no recent apps - the app is brought back by its task, and the result says so`() {
        val dev = StaticDevice(tabScreen)
        val ops = KillableApp(dev, shownAfterKill = homeScreen)
        val log = mutableListOf<String>()
        val tv = object : Device by dev {
            override val isTv = true
            override fun tap(x: Int, y: Int) { dev.layout = homeScreen }
        }

        val restore = assertNotNull(replayRunner(tv, ops, log = log::add, wayIn = true).run(scenario, goodTrace, RunMode.REPLAY).restore)

        assertEquals(StepStatus.PASSED, restore.status, restore.reason)
        assertEquals(listOf(WayBack.TASK), ops.broughtBackBy)
        assertEquals(WayBack.TASK, restore.back)
        assertTrue(log.any { "its task brought back to the front" in it } && log.none { "recent apps" in it }, log.joinToString("\n"))
    }

    @Test
    fun `a screen that is not there after the kill has not come back - the way in still passed, and the result says what was missing and what was there`() {
        val dev = StaticDevice(tabScreen)
        val ops = KillableApp(dev, shownAfterKill = tabScreen)

        val result = wayInRunner(ops, dev).run(scenario, goodTrace, RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, result.status, "the way in works: the scenarios that start from it run")
        val restore = assertNotNull(result.restore)
        assertEquals(StepStatus.FAILED, restore.status)
        assertEquals(listOf("웹툰 홈"), restore.missing)
        assertTrue("웹툰 홈" in assertNotNull(restore.reason), restore.reason)
        assertTrue(restore.screenInstead.any { "웹툰" in it }, "what the app showed instead: ${restore.screenInstead}")
    }

    @Test
    fun `a kill that did not happen is not the app's failure - the check was not tried, with why`() {
        val dev = StaticDevice(tabScreen)
        val ops = KillableApp(dev, shownAfterKill = null, notTried = "its process was still running after `am kill` in the background (pid 4448)")

        val restore = assertNotNull(wayInRunner(ops, dev).run(scenario, goodTrace, RunMode.REPLAY).restore)

        assertEquals(StepStatus.UNVERIFIABLE, restore.status)
        assertTrue("still running" in assertNotNull(restore.reason))
    }

    @Test
    fun `the app is killed only at the end of a way in that replayed and passed`() {
        StaticDevice(tabScreen).let { dev ->
            val ops = KillableApp(dev, shownAfterKill = homeScreen)
            assertNull(wayInRunner(ops, dev, wayIn = false).run(scenario, goodTrace, RunMode.REPLAY).restore)
            assertTrue(ops.killed.isEmpty())
        }
        StaticDevice(tabScreen).let { dev ->
            val ops = KillableApp(dev, shownAfterKill = homeScreen)
            val brokenWayIn = goodTrace.copy(steps = listOf(goodTrace.steps[0].copy(evidence = listOf("없는 화면")), goodTrace.steps[1]))
            val result = wayInRunner(ops, dev).run(scenario, brokenWayIn, RunMode.REPLAY)
            assertEquals(StepStatus.FAILED, result.status)
            assertNull(result.restore)
            assertTrue(ops.killed.isEmpty())
        }
        StaticDevice(tabScreen).let { dev ->
            val ops = KillableApp(dev, shownAfterKill = homeScreen)
            val lastStepHeldByNothing = goodTrace.copy(steps = listOf(goodTrace.steps[0], goodTrace.steps[1].copy(evidence = emptyList())))
            val restore = assertNotNull(wayInRunner(ops, dev).run(scenario, lastStepHeldByNothing, RunMode.REPLAY).restore)
            assertEquals(StepStatus.UNVERIFIABLE, restore.status)
            assertTrue(ops.killed.isEmpty())
        }
    }

    private class AppThatCrashed(private val ops: DeviceOps = FakeOps()) : DeviceOps by ops {
        var timesRead = 0
        override fun crashLog(): String {
            timesRead++
            return """
                12-11 03:10:00.100  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main
                12-11 03:10:00.100  4321  4321 E AndroidRuntime: Process: $APP, PID: 4321
                12-11 03:10:00.100  4321  4321 E AndroidRuntime: java.lang.IllegalStateException: no webtoon tab
                12-11 03:10:00.100  4321  4321 E AndroidRuntime:     at com.example.Home.onTab(Home.kt:42)
            """.trimIndent()
        }
    }

    @Test
    fun `a step that fails after the app crashed says so, with the exception and where it was thrown`() {
        val handEditedTrace = goodTrace.copy(
            steps = listOf(goodTrace.steps[0].copy(actions = listOf(tapOnALabelThatIsNotThere)), goodTrace.steps[1]),
        )
        val logged = mutableListOf<String>()

        val result = replayRunner(FakeDevice(tabScreen), AppThatCrashed(), log = logged::add).run(scenario, handEditedTrace, RunMode.REPLAY)

        val failed = result.steps[0]
        val reason = assertNotNull(failed.reason)
        assertTrue(reason.startsWith("the app crashed: java.lang.IllegalStateException: no webtoon tab at com.example.Home.onTab(Home.kt:42) — replay broken:"), reason)
        assertEquals(listOf("java.lang.IllegalStateException: no webtoon tab", "at com.example.Home.onTab(Home.kt:42)"), failed.appCrash?.stack)
        assertTrue(logged.any { it == "    crash: at com.example.Home.onTab(Home.kt:42)" }, logged.joinToString("\n"))
    }

    @Test
    fun `a screen that did not come back because the app crashed on the way back says so`() {
        val dev = StaticDevice(tabScreen)
        val logged = mutableListOf<String>()

        val result = wayInRunner(AppThatCrashed(KillableApp(dev, shownAfterKill = tabScreen)), dev, logged).run(scenario, goodTrace, RunMode.REPLAY)

        val restore = assertNotNull(result.restore)
        assertEquals(StepStatus.FAILED, restore.status)
        assertTrue(assertNotNull(restore.reason).startsWith("the app crashed: java.lang.IllegalStateException: no webtoon tab at com.example.Home.onTab(Home.kt:42) — the screen did not come back:"), restore.reason)
        assertTrue(logged.any { it == "    crash: java.lang.IllegalStateException: no webtoon tab" }, logged.joinToString("\n"))
    }

    @Test
    fun `a crash is told once - the section after it fails for its own reason`() {
        val neitherSectionOpens = object : DeviceOps by AppThatCrashed() {
            override fun reopen(app: String?, launch: Boolean, deeplink: String?): String? =
                throw RuntimeException("deeplink not handled by app: $deeplink")
        }
        val twoScreens = Scenario(
            "two-screens", emptyList(), setup = null, steps = listOf("Tap the \"웹툰\" tab", "Tap the \"웹툰\" tab"),
            sections = listOf(
                Scenario.Section("여기", "", 0, 1, open = Scenario.Open(deeplink = "app://here"), checkFile = "여기/확인.md"),
                Scenario.Section("저기", "", 1, 1, open = Scenario.Open(deeplink = "app://there")),
            ),
        )

        val result = replayRunner(FakeDevice(tabScreen), neitherSectionOpens).run(twoScreens, TraceFile("two-screens", AGENT_VERSION, null, emptyList()), RunMode.REPLAY)

        assertEquals(
            listOf(
                "setup failed: deeplink not handled by app: app://here — the app crashed: java.lang.IllegalStateException: no webtoon tab at com.example.Home.onTab(Home.kt:42)",
                "setup failed: deeplink not handled by app: app://there",
            ),
            result.steps.map { it.reason },
        )
        assertEquals(listOf(true, false), result.steps.map { it.appCrash != null })
    }

    @Test
    fun `the crash log is not read while steps pass`() {
        val ops = AppThatCrashed()

        val result = replayRunner(tabThenHome(), ops).run(scenario, goodTrace, RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(0, ops.timesRead)
        assertTrue(result.steps.all { it.appCrash == null })
    }

    @Test
    fun `a setup that fails after the app crashed is still a setup failure, with the crash after it`() {
        val setupThrows = object : DeviceOps by AppThatCrashed() {
            override fun setup(app: String?, appState: String?, clearData: Boolean, launch: Boolean, deeplink: String?, locale: String?): String? =
                throw RuntimeException("deeplink not handled by app: app://home")
        }

        val result = replayRunner(FakeDevice(tabScreen), setupThrows).run(scenario, goodTrace, RunMode.REPLAY)

        assertTrue(result.setupFailed)
        assertEquals(
            "setup failed: deeplink not handled by app: app://home — the app crashed: java.lang.IllegalStateException: no webtoon tab at com.example.Home.onTab(Home.kt:42)",
            result.steps[0].reason,
        )
        assertNotNull(result.steps[0].appCrash)
        assertNull(result.steps[1].appCrash)
    }

    @Test
    fun `broken replay step FAILS without any LLM fallback`() {
        val handEditedTrace = goodTrace.copy(
            steps = listOf(goodTrace.steps[0].copy(actions = listOf(tapOnALabelThatIsNotThere)), goodTrace.steps[1]),
        )
        val dev = FakeDevice(tabScreen)

        val result = replayRunner(dev).run(scenario, handEditedTrace, RunMode.REPLAY)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED), result.steps.map { it.status })
        assertTrue(assertNotNull(result.steps[0].reason).startsWith("replay broken:"), "${result.steps[0].reason}")
        assertNull(result.updatedTrace)
        assertTrue(dev.gestures.isEmpty(), "no blind tap on a vanished target")
    }

    @Test
    fun `stale trace step text FAILS without LLM too`() {
        val stale = goodTrace.copy(
            steps = listOf(goodTrace.steps[0].copy(text = "완전 다른 옛날 스텝"), goodTrace.steps[1]),
        )

        val result = replayRunner(FakeDevice(tabScreen)).run(scenario, stale, RunMode.REPLAY)

        assertEquals(StepStatus.FAILED, result.status)
        assertTrue("trace missing/stale" in assertNotNull(result.steps[0].reason), "${result.steps[0].reason}")
    }

    @Test
    fun `recording stamps the current display into the trace`() {
        val h = Harness(tabThenHome(), behavior = tapsTheTabWhenToldTo)
        h.ops.display = "720x1280@320"

        val result = h.runner.run(scenario, trace = null, mode = RunMode.LLM)

        assertEquals("720x1280@320", assertNotNull(result.updatedTrace).display)
    }

    @Test
    fun `broken setup fails the scenario without killing the process`() {
        val setupThrows = object : DeviceOps by FakeOps() {
            override fun setup(app: String?, appState: String?, clearData: Boolean, launch: Boolean, deeplink: String?, locale: String?): String? =
                throw RuntimeException("adb shell am start failed\n/system/bin/sh: syntax error")
        }
        val logged = mutableListOf<String>()

        val result = replayRunner(FakeDevice(tabScreen), setupThrows, log = logged::add).run(scenario, goodTrace, RunMode.REPLAY)

        assertEquals(StepStatus.FAILED, result.status)
        assertTrue(result.steps.all { it.status == StepStatus.SKIPPED })
        assertTrue(assertNotNull(result.steps[0].reason).startsWith("setup failed: adb shell am start failed"))
        assertTrue(logged.any { "setup failed" in it })
    }

    @Test
    fun `a device command that fails ends the step as FAILED and the scenario still has a result`() {
        val observationTimesOut = object : Device by FakeDevice(tabScreen) {
            override fun observe(): LogicalLayout = throw ProcessTimeout(listOf("android", "layout"), 20_000)
            override fun observeWithoutIdleWait(): LogicalLayout = observe()
        }

        val result = replayRunner(observationTimesOut).run(scenario, goodTrace, RunMode.REPLAY)

        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED), result.steps.map { it.status })
        assertEquals("device command failed: no answer within 20s: android layout", result.steps[0].reason)
    }

    private fun webtoonEntry(trace: TraceFile?, account: String? = null) =
        ScreenEntry("웹툰", Scenario.Setup(deeplink = "app://home", launch = false), listOf("Tap the \"웹툰\" tab"), account, trace, "웹툰/_entry.md")

    private val checkInsideWebtoon = scenario.copy(steps = listOf("Verify \"웹툰 홈\" is shown"), entryKey = "웹툰")
    private val checkInsideWebtoonTrace = goodTrace.copy(steps = goodTrace.steps.drop(1))

    private fun replayInsideWebtoon(entry: ScreenEntry, dev: FakeDevice = tabThenHome()): Pair<ScenarioRunResult, FakeDevice> {
        val runner = replayRunner(dev, entries = { name -> entry.takeIf { name == "웹툰" } })
        return runner.run(checkInsideWebtoon, checkInsideWebtoonTrace, RunMode.REPLAY) to dev
    }

    @Test
    fun `a scenario that starts from its screen's way in is walked there from the entry's trace - no model, nothing of it among its steps`() {
        val (result, dev) = replayInsideWebtoon(webtoonEntry(goodTrace.copy(steps = goodTrace.steps.take(1))))

        assertEquals(StepStatus.PASSED, result.status, result.steps.firstOrNull()?.reason)
        assertEquals(listOf("Verify \"웹툰 홈\" is shown"), result.steps.map { it.text })
        assertEquals(listOf("tap 360 1176"), dev.gestures.filter { it.startsWith("tap") }, "the way in was played")
    }

    @Test
    fun `a way in that is not recorded or no longer plays is a failed setup that says so`() {
        val (notRecorded, _) = replayInsideWebtoon(webtoonEntry(null))
        assertTrue(notRecorded.setupFailed)
        assertTrue("run 웹툰/_entry.md with --mode llm" in assertNotNull(notRecorded.steps[0].reason), notRecorded.steps[0].reason)

        val noLongerPlays = goodTrace.steps[0].copy(actions = listOf(tapOnALabelThatIsNotThere))
        val (broken, dev) = replayInsideWebtoon(webtoonEntry(goodTrace.copy(steps = listOf(noLongerPlays))), FakeDevice(tabScreen))
        assertTrue(broken.setupFailed)
        assertTrue(assertNotNull(broken.steps[0].reason).startsWith("setup failed: the way in to '웹툰' broke at its step 1"), broken.steps[0].reason)
        assertTrue(dev.gestures.none { it.startsWith("tap") })
    }

    @Test
    fun `in another account than the way in was recorded in, its labels are not asked for`() {
        val sawALabelOfItsAccount = goodTrace.copy(steps = listOf(goodTrace.steps[0].copy(evidence = listOf("member의 작품"))))
        val (sameAccount, _) = replayInsideWebtoon(webtoonEntry(sawALabelOfItsAccount, account = null))
        assertTrue(sameAccount.setupFailed, "the same account: the way in is held to everything it recorded")
        val (otherAccount, dev) = replayInsideWebtoon(webtoonEntry(sawALabelOfItsAccount, account = "member"))
        assertEquals(StepStatus.PASSED, otherAccount.status, otherAccount.steps.firstOrNull()?.reason)
        assertEquals(1, dev.gestures.count { it.startsWith("tap") })
    }

    @Test
    fun `a failed check that was handed over does not skip the sections after it, and a failed section with a place of its own does`() {
        fun startingElsewhere(checkFile: String?) = follow.copy(sections = listOf(
            Scenario.Section(
                "팔로우 취소", "@다른 화면에서도 취소로 보인다.", 0, 2,
                open = Scenario.Open(deeplink = "app://elsewhere"), mentions = listOf("다른 화면"), checkFile = checkFile,
            ),
            Scenario.Section("팔로우 추가", "", 2, 2),
        ))
        val h = followHarness(FollowApp(following = false))

        val result = h.runner.run(startingElsewhere(checkFile = "다른 화면/취소.md"), trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.PASSED), result.sections.map { it.status }, "the section after the check ran")
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED, StepStatus.PASSED, StepStatus.PASSED), result.steps.map { it.status })
        assertEquals(listOf("com.example|false|app://elsewhere", "com.example|false|app://users/1"), h.ops.reopens, "the first section is opened at its own address, the next at the scenario's")
        assertEquals(Scenario.Open(deeplink = "app://elsewhere"), result.sections[0].open)
        assertEquals(listOf("다른 화면"), result.sections[0].mentions)
        assertNull(result.updatedTrace, "a failed scenario records no trace")

        val aStageOfTheFlowHeldSomewhereElse = followHarness(FollowApp(following = false)).runner.run(startingElsewhere(checkFile = null), trace = null, mode = RunMode.LLM)
        assertEquals(
            listOf(StepStatus.FAILED, StepStatus.SKIPPED), aStageOfTheFlowHeldSomewhereElse.sections.map { it.status },
            "its own start and the screen it mentions do not make it a look: the next section stands on what it was to change",
        )

        val sectionsThatBuildOnEachOther = followHarness(FollowApp(following = false)).runner.run(follow, trace = null, mode = RunMode.LLM)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED), sectionsThatBuildOnEachOther.sections.map { it.status })
    }

    @Test
    fun `a section with an account of its own is restored as it, and the scenario's account is restored for the section after`() {
        val asOther = follow.copy(
            setup = follow.setup?.copy(appState = "member"),
            steps = follow.steps + "\"팔로우 취소\"가 보이는지 확인한다",
            sections = listOf(
                Scenario.Section("팔로우 취소", "", 0, 2),
                Scenario.Section("남이 보면", "", 2, 2, open = Scenario.Open(appState = "member-empty")),
                Scenario.Section("다시 나로", "", 4, 1),
            ),
        )
        val h = followHarness(FollowApp(following = true))

        val result = h.runner.run(asOther, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status, result.failure)
        assertEquals(
            listOf("com.example|member|false|false|app://users/1", "com.example|member-empty|false|false|app://users/1", "com.example|member|false|false|app://users/1"),
            h.ops.setups, "the scenario's account, the section's, and the scenario's again — each a restore",
        )
        assertTrue(h.ops.reopens.isEmpty(), "no section here starts in the account the one before it left")
        assertEquals(listOf(null, "member-empty", null), h.executor.accounts, "the model is told whom the section runs as")
        assertEquals(Scenario.Open(appState = "member-empty"), result.sections[1].open)
    }
}

class FailedStepScreenTest {
    private val tab = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176), id = 0)
    private val loginGate = layout(el("로그인", id = 5, interactions = listOf("clickable")), el(resourceId = "close", id = 6))

    @Test
    fun `a broken replay step records the labels on screen and takes a screenshot`() {
        val reportDir = tempDir()
        val ops = object : DeviceOps by FakeOps() {
            override fun screenshot(dest: File): Boolean { dest.parentFile.mkdirs(); dest.writeText("png"); return true }
        }
        val scenario = Scenario("t", emptyList(), null, listOf("Tap the \"웹툰\" tab"))
        val trace = TraceFile("t", AGENT_VERSION, null, listOf(
            TraceStep("Tap the \"웹툰\" tab", listOf(TraceAction("tap", target = TraceTarget(null, "웹툰", tab.center))), listOf("웹툰")),
        ))

        val result = replayRunner(FakeDevice(loginGate, loginGate), ops, reportDir).run(scenario, trace, RunMode.REPLAY)

        val step = result.steps.single()
        assertEquals(StepStatus.FAILED, step.status)
        assertEquals(listOf("로그인", "close"), step.screenWhenFailed, "labels then resourceIds of what was actually on screen")
        assertEquals(listOf("steps/01.png"), step.screenshots, "replay keeps one frame per step: the screen when it ended")
        assertTrue("\"screen\"" in writeResult(result, "replay", ops, reportDir).readText())
    }
}

class AndroidCliMismatchTest {
    private val loginScreen = layout(el("로그인", id = 1, interactions = listOf("clickable")))
    private val verifyLogin = Scenario("t", emptyList(), null, listOf("Verify \"로그인\" is shown"))

    private fun traceOfVerifyLogin(androidCli: String? = null, os: String? = null) =
        TraceFile("t", AGENT_VERSION, null, listOf(TraceStep("Verify \"로그인\" is shown", emptyList(), listOf("로그인"))), androidCli = androidCli, os = os)

    @Test
    fun `replay warns when the trace was recorded under another android CLI version`() {
        val ops = FakeOps().apply { androidCli = "1.0.16261425" }
        val reportDir = tempDir()
        val lines = mutableListOf<String>()

        val result = replayRunner(FakeDevice(loginScreen, loginScreen), ops, reportDir, log = lines::add)
            .run(verifyLogin, traceOfVerifyLogin(androidCli = "1.0.15498356"), RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, result.status)
        assertTrue(lines.any { "android CLI 1.0.15498356" in it && "1.0.16261425" in it }, lines.joinToString("\n"))
        assertTrue("\"android_cli\": \"1.0.16261425\"" in writeResult(result, "replay", ops, reportDir).readText())
    }

    private fun replayOn(deviceOs: String?, traceOs: String?): Pair<List<String>, ResultJson.Result> {
        val ops = FakeOps().apply { os = deviceOs }
        val reportDir = tempDir()
        val lines = mutableListOf<String>()
        val result = replayRunner(FakeDevice(loginScreen, loginScreen), ops, reportDir, log = lines::add)
            .run(verifyLogin, traceOfVerifyLogin(os = traceOs), RunMode.REPLAY)
        assertEquals(StepStatus.PASSED, result.status)
        return lines to assertNotNull(ResultJson.read(writeResult(result, "replay", ops, reportDir, traceOs = traceOs)))
    }

    @Test
    fun `replay on another OS version than the recording warns, and the result keeps both`() {
        val (lines, result) = replayOn(deviceOs = "API 35", traceOs = "API 37")

        assertTrue(lines.any { "recorded on API 37" in it && "API 35" in it }, lines.joinToString("\n"))
        assertEquals("API 35" to "API 37", result.os to result.traceOs)
        assertEquals("API 37", result.recordedOnOtherOs)
    }

    @Test
    fun `the same OS version, or a trace that does not say, is no warning`() {
        for (traceOs in listOf("API 35", null)) {
            val (lines, result) = replayOn(deviceOs = "API 35", traceOs = traceOs)
            assertTrue(lines.none { "recorded on" in it }, lines.joinToString("\n"))
            assertEquals(null, result.recordedOnOtherOs)
        }
    }
}
