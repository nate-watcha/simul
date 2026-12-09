package dev.nate.uiagent.cli

import dev.nate.uiagent.agent.ScenarioSession
import dev.nate.uiagent.device.DevicePins
import dev.nate.uiagent.device.DeviceSetting
import dev.nate.uiagent.device.DeviceOps
import dev.nate.uiagent.FakeDevice
import dev.nate.uiagent.StaticDevice
import dev.nate.uiagent.layout
import dev.nate.uiagent.el
import dev.nate.uiagent.tempDir
import dev.nate.uiagent.Point
import dev.nate.uiagent.agent.LlmStats
import dev.nate.uiagent.LogicalLayout
import dev.nate.uiagent.ProcessTimeout
import dev.nate.uiagent.device.Device
import dev.nate.uiagent.device.DeviceController
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunnerTest {

    private val tabA = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176), id = 0)
    private val home = el("웹툰 홈", id = 1, center = Point(360, 300), bounds = dev.nate.uiagent.Bounds(0, 250, 720, 350))
    private val screenA = layout(tabA)
    private val screenB = layout(tabA.copy(state = listOf("selected")), home)

    private class Harness(dev: Device, behavior: (DeviceController, String) -> ScenarioSession.Verdict) {
        val listener = SwitchableListener()
        val controller = DeviceController(dev, settleIntervalMs = 0, listener = listener)
        val executor = ScriptedExecutor { text -> behavior(controller, text) }
        val ops = FakeOps()
        val reportDir = tempDir()
        val runner = ScenarioRunner(controller, listener, ops, executor, reportDir, app = "com.example")
    }

    private val scenario = Scenario(
        name = "webtoon-tab",
        tags = listOf("smoke"),
        setup = Scenario.Setup(deeplink = "app://home", launch = false),
        steps = listOf("Tap the \"웹툰\" tab", "Verify \"웹툰 홈\" is shown"),
    )

    // ------------------------------------------------------------------ values

    @Test
    fun `a scenario value is picked off what the screen shows, typed, and kept in the trace by its name`() {
        fun screen(name: String) =
            layout(el(name, resourceId = "name_field", interactions = listOf("clickable", "focusable"), center = Point(360, 400)))
        val shown = StaticDevice(screen("노을")) // the name the last run saved
        val dev = object : Device by shown {
            override fun inputText(text: String, resourceId: String?) { shown.layout = screen(text) }
        }
        val commands = mutableListOf<String>()
        val h = Harness(dev) { c, command ->
            commands += command
            c.type("name_field", quotedLabels(command).last())
            ScenarioSession.Verdict(true, "ok")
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
        val step = recorded.updatedTrace!!.steps.single()
        assertEquals(rename.steps.single(), step.text)
        assertEquals("\$name", step.actions.single().text, "a trace must not change with the value a run happened to pick")
        assertTrue("\$name" in step.evidence && "바다" !in step.evidence, step.evidence.toString())

        // the next run finds "바다" saved, so it takes the other candidate — typed and gated on without a model
        val replayed = h.runner.run(rename, trace = recorded.updatedTrace, mode = RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, replayed.status, replayed.steps.first().reason)
        assertEquals(mapOf("name" to "노을"), replayed.values)
        assertEquals("노을", shown.layout.elements.single().label)
        assertEquals(1, h.executor.calls, "replay never consults the model")
    }

    // ------------------------------------------------------------------ sections

    /** An app whose follow button toggles a state that outlives the app's restart — the server's. */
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

    /** The same two sections behind the state they start from: following, whatever the last run left. */
    private val prepared = follow.copy(
        steps = listOf("이 유저를 팔로우하고 있다") + follow.steps,
        sections = listOf(Scenario.Section(ScenarioMd.PREPARATION, "", 0, 1, preparation = true)) + follow.sections.map { it.copy(first = it.first + 1) },
        ensure = Scenario.Ensure("이 유저를 팔로우하고 있다", listOf("\"팔로우\"를 누른다")),
    )

    /**
     * Taps what a "누른다" step quotes; a step passes when what it quotes is (or was, for a tap) on screen.
     * The state's sentence quotes nothing: it is answered from the screen, and nothing is tapped for it.
     */
    private fun followHarness(app: FollowApp) = Harness(app.device) { c, command ->
        val label = quotedLabels(command).firstOrNull()
            ?: return@Harness c.currentElements.any { it.matchesExact("팔로우 취소") }.let { ScenarioSession.Verdict(it, if (it) "following" else "not following") }
        val there = c.currentElements.any { it.matchesExact(label) }
        if (there && "누른다" in command) c.tap(label)
        ScenarioSession.Verdict(there, if (there) "ok" else "\"$label\" is not on screen")
    }

    @Test
    fun `sections run in file order, each from a fresh setup and conversation, and replay the same way`() {
        val app = FollowApp(following = true)
        val h = followHarness(app)

        val recorded = h.runner.run(follow, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, recorded.status, recorded.steps.firstOrNull { it.status == StepStatus.FAILED }?.reason)
        assertEquals(listOf(StepStatus.PASSED, StepStatus.PASSED), recorded.sections.map { it.status })
        assertEquals(listOf(1..2, 3..4), recorded.sections.map { it.steps })
        assertEquals(1, h.ops.setups.size, "the account state is restored once, for the scenario")
        assertEquals(listOf("com.example|false|app://users/1"), h.ops.reopens, "the second section starts the app over, its data kept")
        assertEquals(listOf(false, false), h.executor.sessions, "and the model's conversation with it")
        assertEquals(true, app.following, "both directions ran, so the account is where it started")
        assertEquals(listOf("팔로우 취소", "팔로우 취소", "팔로우 추가", "팔로우 추가"), recorded.updatedTrace!!.steps.map { it.section })

        val replayed = h.runner.run(follow, trace = recorded.updatedTrace, mode = RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, replayed.status, replayed.steps.firstOrNull { it.status == StepStatus.FAILED }?.reason)
        assertEquals(4, h.executor.calls, "replay never consults the model")
        assertEquals(2, h.ops.setups.size)
        assertEquals(2, h.ops.reopens.size)
    }

    @Test
    fun `the preparation is the model's in a replay too, and what follows it replays without one`() {
        val app = FollowApp(following = false) // the last run stopped halfway: unfollowed, not followed back
        val h = followHarness(app)

        val recorded = h.runner.run(prepared, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, recorded.status, recorded.steps.firstOrNull { it.status == StepStatus.FAILED }?.reason)
        assertEquals(listOf(true, false, false), recorded.sections.map { it.preparation })
        assertEquals(listOf(true, false, true, false, false), h.executor.sessions, "asked, `by` done, asked again — each a conversation of its own — then the sections'")
        assertEquals(2, h.ops.reopens.size, "the app is started over after `by`, where the question is asked again and the first section begins; then for the second")
        assertEquals(follow.steps, recorded.updatedTrace!!.steps.map { it.text }, "neither the state nor its `by` steps are traced")

        // flipped again at replay: only the preparation asks the model, and both directions still run
        app.following = false
        val replayed = h.runner.run(prepared, trace = recorded.updatedTrace, mode = RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, replayed.status, replayed.steps.firstOrNull { it.status == StepStatus.FAILED }?.reason)
        assertEquals(listOf("llm", "replay", "replay", "replay", "replay"), replayed.steps.map { it.mode })
        assertEquals(10, h.executor.calls, "7 of the recording (asked, `by`, asked, 4 steps), 3 for the replay's state")
        assertEquals("following — after `by` ×1", replayed.steps[0].reason, "the report says what the model found, and that the app was changed")
        assertEquals(listOf("tap"), replayed.steps[0].actions.map { it.tool })
        assertEquals(true, app.following)

        // already as it should be: one question, nothing touched, and the app is not started over for the first section
        val reopens = h.ops.reopens.size
        val again = h.runner.run(prepared, trace = recorded.updatedTrace, mode = RunMode.REPLAY)
        assertEquals(StepStatus.PASSED, again.status)
        assertTrue(again.steps[0].actions.isEmpty())
        assertEquals("following", again.steps[0].reason)
        assertEquals(11, h.executor.calls)
        assertEquals(reopens + 1, h.ops.reopens.size, "only the second section's")
        // result.json carries the sections for the report
        val read = ResultJson.read(writeResult(again, "replay", h.ops, h.reportDir))!!
        assertEquals(listOf("팔로우 취소", "팔로우 추가"), read.tests.map { it.title })
        assertEquals(ScenarioMd.PREPARATION, read.sectionOf(1)?.title)
    }

    @Test
    fun `a replay without a model FAILED at the preparation instead of crashing`() {
        val h = followHarness(FollowApp(following = true))
        val trace = h.runner.run(prepared, trace = null, mode = RunMode.LLM).updatedTrace!!
        h.executor.problem = "llm.apiKey references \$SIMUL_LLM_API_KEY but it is not set in the environment"

        val result = h.runner.run(prepared, trace = trace, mode = RunMode.REPLAY)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals(StepStatus.FAILED, result.steps[0].status)
        assertTrue("the preparation needs the model" in result.steps[0].reason!!, result.steps[0].reason)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED, StepStatus.SKIPPED), result.sections.map { it.status })
        assertEquals(5, h.executor.calls, "nothing was asked of a model that is not there")
    }

    /** A list of records and one "삭제" that removes the first: the state "기록이 없다" takes a round of `by` for each. */
    private class Records(var count: Int, val deletes: Boolean = true) {
        private fun screen() = layout(*(if (count == 0) arrayOf(el("기록이 없어요", center = Point(360, 300)))
            else arrayOf(el("기록 ${count}개", center = Point(360, 300)), el("삭제", interactions = listOf("clickable"), center = Point(360, 600)))))
        private val shown = StaticDevice(screen())
        val device = object : Device by shown {
            override fun tap(x: Int, y: Int) { if (deletes && count > 0) { count--; shown.layout = screen() } }
        }
        val harness = Harness(device) { c, command ->
            val label = quotedLabels(command).firstOrNull()
                ?: return@Harness c.currentElements.none { it.matchesExact("삭제") }.let { ScenarioSession.Verdict(it, if (it) "no records" else "records are listed") }
            val there = c.currentElements.any { it.matchesExact(label) }
            if (there) c.tap(label)
            ScenarioSession.Verdict(there, if (there) "ok" else "\"$label\" is not on screen")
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
        val app = Records(count = 3)

        val result = app.harness.runner.run(app.scenario(), trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status, result.steps.firstOrNull { it.status == StepStatus.FAILED }?.reason)
        assertEquals(0, app.count)
        assertEquals("no records — after `by` ×3", result.steps[0].reason)
        assertEquals(listOf("tap", "tap", "tap"), result.steps[0].actions.map { it.tool })
    }

    @Test
    fun `a state the by steps do not bring about is given up on, and the sections do not run`() {
        val stuck = Records(count = 1, deletes = false)
        val result = stuck.harness.runner.run(stuck.scenario(), trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals("still not so after `by` ×5: records are listed", result.steps[0].reason)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED), result.sections.map { it.status })

        // a `by` step that cannot be done ends it at once: the next round would only fail the same way
        val wrong = Records(count = 1)
        val named = wrong.harness.runner.run(wrong.scenario(by = listOf("\"지우기\"를 누른다")), trace = null, mode = RunMode.LLM)
        assertEquals(StepStatus.FAILED, named.status)
        assertEquals("by 1 (\"지우기\"를 누른다): \"지우기\" is not on screen", named.steps[0].reason)
        assertEquals(1, wrong.count)
    }

    // ------------------------------------------------------------------ a step the screen cannot answer

    @Test
    fun `a check the model cannot judge from the screen is neither passed nor failed — the scenario goes on, and a replay says the same`() {
        val asks = scenario.copy(steps = listOf("Tap the \"웹툰\" tab", "Verify every title in the list is a webtoon", "Verify \"웹툰 홈\" is shown"))
        val h = Harness(FakeDevice(screenA, screenA, screenB, screenB)) { c, text ->
            when {
                text.startsWith("Tap") -> { c.tap("웹툰"); ScenarioSession.Verdict(true, "ok") }
                "webtoon" in text -> ScenarioSession.Verdict(false, "the screen does not say what kind a title is", unverifiable = true)
                else -> ScenarioSession.Verdict(true, "ok")
            }
        }

        val recorded = h.runner.run(asks, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, recorded.status, "the app did nothing wrong")
        assertEquals(listOf(StepStatus.PASSED, StepStatus.UNVERIFIABLE, StepStatus.PASSED), recorded.steps.map { it.status })
        assertEquals("the screen does not say what kind a title is", recorded.steps[1].reason)
        val trace = assertNotNull(recorded.updatedTrace)
        assertEquals(listOf(false, true, false), trace.steps.map { it.unverifiable })
        assertTrue(trace.steps[1].evidence.isEmpty() && trace.steps[1].stateEvidence.isEmpty(), "nothing was seen that a replay could hold it by")

        val again = Harness(FakeDevice(screenA, screenA, screenB, screenB)) { _, _ -> error("a replay asks no model") }
        val replayed = again.runner.run(asks, trace = trace, mode = RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, replayed.status)
        assertEquals(listOf(StepStatus.PASSED, StepStatus.UNVERIFIABLE, StepStatus.PASSED), replayed.steps.map { it.status })
        assertEquals(UNVERIFIABLE_IN_RECORDING, replayed.steps[1].reason)
        assertNull(replayed.updatedTrace, "a replay writes no trace")
    }

    // ------------------------------------------------------------------ why a step passed

    /** A feed that opens under the tab: the list has an id, the title in it is content, and a banner comes up beside it. */
    private val feedTitle = el("오늘의 웹툰", id = 2, center = Point(360, 420), bounds = dev.nate.uiagent.Bounds(0, 400, 720, 440), parentId = 1)
    private val feedOpen = layout(
        tabA.copy(state = listOf("selected")),
        el(null, resourceId = "feed_list", interactions = listOf("scrollable"), id = 1, center = Point(360, 700), bounds = dev.nate.uiagent.Bounds(0, 380, 720, 1100)),
        feedTitle,
        el("이벤트", resourceId = "promo_banner", id = 3, center = Point(360, 200)),
    )
    private val feedScenario = Scenario("feed", emptyList(), Scenario.Setup(deeplink = "app://home", launch = false),
        listOf("Tap the webtoon tab", "Verify the feed shows"))
    private fun lineOf(numbered: String, what: String) = numbered.lines().indexOfFirst { what in it } + 1

    @Test
    fun `a passed step is held by what the model pointed at, asked once the last step is done — a state for what carries one, the component's id for what is inside one`() {
        val order = mutableListOf<String>()
        val h = Harness(FakeDevice(screenA, screenA, feedOpen, feedOpen)) { c, text ->
            order += "step"
            if (text.startsWith("Tap")) c.tap("웹툰")
            ScenarioSession.Verdict(true, "ok")
        }
        val screens = mutableListOf<String>()
        // the tap: the tab that became selected and the title in the feed; the check: the title
        h.executor.pointer = { step, numbered ->
            order += "why"; screens += numbered
            if (step.startsWith("Tap")) listOf(lineOf(numbered, "\"웹툰\""), lineOf(numbered, "오늘의 웹툰")) else listOf(lineOf(numbered, "오늘의 웹툰"))
        }

        val recorded = h.runner.run(feedScenario, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, recorded.status)
        // not between two steps: the question is a prompt of its own, and a server holding the scenario's conversation would drop it for it
        assertEquals(listOf("step", "step", "why", "why"), order)
        assertTrue(screens[0].lines().any { it.trimStart().startsWith("2 +") }, "the lines are numbered and what appeared in the step is marked: ${screens[0]}")
        val trace = assertNotNull(recorded.updatedTrace)
        // the tab by its state, the title by the list it is in — and the banner that came up beside them, which nobody pointed at, is no evidence
        assertEquals(listOf(Because("웹툰", tabA.bounds, 0, "selected"), Because("feed_list", dev.nate.uiagent.Bounds(0, 380, 720, 1100), 1)), trace.steps[0].because)
        assertEquals(listOf("feed_list"), trace.steps[0].evidence)
        assertEquals(listOf(StateEvidence("웹툰", "selected")), trace.steps[0].stateEvidence)
        assertEquals(listOf("feed_list"), trace.steps[1].evidence, "a step that only looked is held by what it was shown by")
        assertEquals(recorded.steps.map { it.evidence }, trace.steps.map { it.evidence }, "the report shows what the trace holds")
        // through the file and back
        val reread = TraceJson.parse(TraceJson.render(trace))
        assertEquals(trace.steps, reread.steps)

        // a replay asks nothing: it holds the steps by that evidence and reports what the trace pointed at
        val again = Harness(FakeDevice(screenA, screenA, feedOpen, feedOpen)) { _, _ -> error("a replay asks no model") }
        again.executor.pointer = { _, _ -> error("a replay asks no model") }
        val replayed = again.runner.run(feedScenario, trace = reread, mode = RunMode.REPLAY)
        assertEquals(StepStatus.PASSED, replayed.status)
        assertEquals(trace.steps.map { it.because }, replayed.steps.map { it.points })
        assertEquals(listOf<List<Int>?>(null, null), replayed.steps.map { it.pointLines })
        // …and breaks when the list is not there, though the tab is selected and the banner is up
        val noFeed = layout(tabA.copy(state = listOf("selected")), el("이벤트", resourceId = "promo_banner", id = 1, center = Point(360, 200)))
        val broken = Harness(FakeDevice(screenA, screenA, noFeed, noFeed)) { _, _ -> error("a replay asks no model") }
        assertEquals(StepStatus.FAILED, broken.runner.run(feedScenario, trace = reread, mode = RunMode.REPLAY).status)
    }

    @Test
    fun `a question that is not answered leaves the step what the diff gave it, and one answered with nothing leaves it what its sentence quotes`() {
        fun record(answer: List<Int>?): TraceFile {
            val h = Harness(FakeDevice(screenA, screenA, feedOpen, feedOpen)) { c, text ->
                if (text.startsWith("Tap")) c.tap("웹툰")
                ScenarioSession.Verdict(true, "ok")
            }
            h.executor.pointer = { _, _ -> answer }
            return assertNotNull(h.runner.run(feedScenario, trace = null, mode = RunMode.LLM).updatedTrace)
        }
        val unanswered = record(null)
        assertEquals(listOf("feed_list", "promo_banner"), unanswered.steps[0].evidence)
        assertEquals(listOf(StateEvidence("웹툰", "selected")), unanswered.steps[0].stateEvidence)
        assertTrue(unanswered.steps.all { it.because.isEmpty() })

        val nothing = record(emptyList())
        assertTrue(nothing.steps.all { it.evidence.isEmpty() && it.stateEvidence.isEmpty() && it.because.isEmpty() }, "nothing on screen shows it, and the sentences quote nothing")
    }

    @Test
    fun `a pointed button that kept its id and changed its words is held by the words, and a text in a list that was there by the list`() {
        fun screen(button: String, rating: String) = layout(
            el(button, resourceId = "follow_button", interactions = listOf("clickable"), id = 0, center = Point(360, 300)),
            el(null, resourceId = "feed_list", interactions = listOf("scrollable"), id = 1, center = Point(360, 700)),
            el(rating, id = 2, center = Point(360, 420), parentId = 1),
        )
        val unfollow = Scenario("f", emptyList(), null, listOf("Tap Unfollow"))
        val h = Harness(FakeDevice(screen("Unfollow", "3.5"), screen("Unfollow", "3.5"), screen("Follow", "4.0"), screen("Follow", "4.0"))) { c, _ ->
            c.tap("Unfollow"); ScenarioSession.Verdict(true, "ok")
        }
        h.executor.pointer = { _, numbered -> listOf(lineOf(numbered, "\"Follow\""), lineOf(numbered, "4.0")) }
        val trace = assertNotNull(h.runner.run(unfollow, trace = null, mode = RunMode.LLM).updatedTrace)
        // the id was there before the tap and says nothing of it; the rating is content, and the list it is in was there too
        assertEquals(listOf("Follow", "feed_list"), trace.steps[0].evidence)
        // the words are looked for whole: a button that still reads "Unfollow" does not show "Follow"
        val stuck = Harness(FakeDevice(screen("Unfollow", "3.5"))) { _, _ -> error("a replay asks no model") }
        assertEquals(StepStatus.FAILED, stuck.runner.run(unfollow, trace = trace, mode = RunMode.REPLAY).status)
        val works = Harness(FakeDevice(screen("Unfollow", "3.5"), screen("Unfollow", "3.5"), screen("Follow", "4.0"), screen("Follow", "4.0"))) { _, _ -> error("a replay asks no model") }
        assertEquals(StepStatus.PASSED, works.runner.run(unfollow, trace = trace, mode = RunMode.REPLAY).status)
    }

    @Test
    fun `the answer to the question is read as line numbers — in range, each once, three at most, 0 for nothing`() {
        assertEquals(listOf(3, 17), dev.nate.uiagent.agent.pointsIn("3, 17", 20))
        assertEquals(listOf(3), dev.nate.uiagent.agent.pointsIn("3 3 99", 20))
        assertEquals(listOf(1, 2, 3), dev.nate.uiagent.agent.pointsIn("1,2,3,4", 20))
        assertEquals(emptyList(), dev.nate.uiagent.agent.pointsIn("0", 20))
        assertNull(dev.nate.uiagent.agent.pointsIn("the list", 20))
    }

    @Test
    fun `a trace from when a step had one pointed element is read, and one with none replays the same`() {
        val one = """{"scenario":"t","recordedWith":{"agentVersion":"0"},"steps":[{"text":"Tap the tab","because":{"ref":"웹툰 홈","bounds":[0,250,720,350],"inside":2},"actions":[],"evidence":{"appeared":["웹툰 홈"]}}]}"""
        assertEquals(listOf(Because("웹툰 홈", dev.nate.uiagent.Bounds(0, 250, 720, 350), 2)), TraceJson.parse(one).steps[0].because)
        val none = TraceFile("t", AGENT_VERSION, null, listOf(TraceStep("Verify \"웹툰\" is shown", emptyList(), listOf("웹툰"))))
        assertTrue("because" !in TraceJson.render(none))
        val old = Harness(FakeDevice(screenA)) { _, _ -> error("a replay asks no model") }
        val plain = old.runner.run(Scenario("t", emptyList(), null, listOf("Verify \"웹툰\" is shown")), trace = none, mode = RunMode.REPLAY)
        assertEquals(StepStatus.PASSED, plain.status)
        assertTrue(plain.steps.all { it.points.isEmpty() })
    }

    // ------------------------------------------------------------------ device settings

    @Test
    fun `scenario device settings are pinned before setup and restored when the scenario ends`() {
        val dev = FakeDevice(screenA, screenA, screenB, screenB)
        val h = Harness(dev) { c, _ -> c.tap("웹툰"); ScenarioSession.Verdict(true, "ok") }
        h.ops.settings["secure.credential_service"] = ""  // the config baseline
        val pinned = scenario.copy(setup = Scenario.Setup(deeplink = "app://home", launch = false,
            device = DevicePins(settings = listOf(DeviceSetting("secure", "credential_service", "com.google/.Pw")))))

        val result = h.runner.run(pinned, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(listOf("put secure.credential_service=com.google/.Pw", "put secure.credential_service="), h.ops.settingLog)
        assertEquals("", h.ops.settings["secure.credential_service"], "next scenario starts from the baseline")
    }

    @Test
    fun `a scenario without a network runs in airplane mode and gives the network back when it ends`() {
        val dev = FakeDevice(screenA, screenA, screenB, screenB)
        var airplaneDuringStep: Boolean? = null
        lateinit var h: Harness
        h = Harness(dev) { c, _ -> airplaneDuringStep = h.ops.airplane; c.tap("웹툰"); ScenarioSession.Verdict(true, "ok") }
        val offline = scenario.copy(setup = Scenario.Setup(deeplink = "app://home", launch = false, device = DevicePins(network = false)))

        val result = h.runner.run(offline, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(true, airplaneDuringStep)
        assertEquals(listOf("airplane on", "airplane off"), h.ops.airplaneLog)
        assertEquals(false, h.ops.airplane, "the next scenario has a network again")
        assertEquals(listOf("com.example|null|false|false|app://home"), h.ops.setups, "the app was opened after the network went away")
    }

    @Test
    fun `taking the network away is refused on a person's phone and over wireless adb - the scenario fails at setup, untouched`() {
        val offline = scenario.copy(setup = Scenario.Setup(deeplink = "app://home", launch = false, device = DevicePins(network = false)))
        for (prepare in listOf<(FakeOps) -> Unit>({ it.emulator = false }, { it.wireless = true })) {
            val h = Harness(FakeDevice(screenA)) { _, _ -> ScenarioSession.Verdict(true, "ok") }
            prepare(h.ops)

            val result = h.runner.run(offline, trace = null, mode = RunMode.LLM)

            assertEquals(StepStatus.FAILED, result.status)
            assertTrue(result.setupFailed)
            assertTrue(result.steps[0].reason!!.startsWith("setup failed: network: off"), result.steps[0].reason)
            assertTrue("airplane on" !in h.ops.airplaneLog && h.ops.setups.isEmpty(), "${h.ops.airplaneLog} ${h.ops.setups}")
        }
    }

    @Test
    fun `device settings are restored even when setup fails, and a physical device is left alone`() {
        val dev = FakeDevice(screenA)
        val failing = object : DeviceOps by FakeOps() {
            val inner = FakeOps()
            override fun isEmulator() = true
            override fun settingGet(namespace: String, key: String) = inner.settingGet(namespace, key)
            override fun settingPut(namespace: String, key: String, value: String) = inner.settingPut(namespace, key, value)
            override fun settingDelete(namespace: String, key: String) = inner.settingDelete(namespace, key)
            override fun setup(app: String?, appState: String?, clearData: Boolean, launch: Boolean, deeplink: String?, locale: String?): String? = throw RuntimeException("adb shell am start failed")
        }
        val listener = SwitchableListener()
        val controller = DeviceController(dev, settleIntervalMs = 0, listener = listener)
        val reportDir = tempDir()
        val runner = ScenarioRunner(controller, listener, failing, neverCalledExecutor, reportDir, "com.example")
        val pinned = scenario.copy(setup = Scenario.Setup(deeplink = "app://home", launch = false,
            device = DevicePins(settings = listOf(DeviceSetting("secure", "autofill_service", "com.x/.Af")))))

        val result = runner.run(pinned, trace = null, mode = RunMode.REPLAY)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals(listOf("put secure.autofill_service=com.x/.Af", "delete secure.autofill_service"), failing.inner.settingLog)

        val phone = Harness(FakeDevice(screenA)) { _, _ -> ScenarioSession.Verdict(true, "ok") }
        phone.ops.emulator = false
        phone.runner.run(pinned, trace = null, mode = RunMode.LLM)
        assertTrue(phone.ops.settingLog.isEmpty(), "never rewrite a person's phone settings")
    }

    @Test
    fun `app locale is set inside setup after the clear that wipes it, a scenario override wins, and the prior locale comes back`() {
        val dev = FakeDevice(screenA, screenA, screenB, screenB)
        val h = Harness(dev) { c, _ -> c.tap("웹툰"); ScenarioSession.Verdict(true, "ok") }
        // a developer's emulator where the app happens to be in English
        h.ops.appLocale = "en-US"
        val runner = ScenarioRunner(h.controller, h.listener, h.ops, h.executor, h.reportDir, app = "com.example", locale = "ko-KR")
        val guest = scenario.copy(setup = Scenario.Setup(deeplink = null, launch = true, clearData = true))

        assertEquals(StepStatus.PASSED, runner.run(guest, trace = null, mode = RunMode.LLM).status)
        assertEquals(listOf("locale ko-KR", "locale en-US"), h.ops.localeLog, "set once by setup (after the clear), restored once at the end")
        assertEquals("en-US", h.ops.appLocale)

        h.ops.localeLog.clear()
        val english = guest.copy(setup = guest.setup!!.copy(device = DevicePins(locale = "en-US")))
        runner.run(english, trace = null, mode = RunMode.LLM)
        assertEquals(listOf("locale en-US"), h.ops.localeLog, "the scenario's own locale beats the config baseline; nothing to restore when it already matched")

        h.ops.localeLog.clear()
        val noSetup = scenario.copy(setup = null)
        runner.run(noSetup, trace = null, mode = RunMode.LLM)
        assertTrue(h.ops.localeLog.isEmpty(), "no setup, no launch — the app's language is left alone")
    }

    // ------------------------------------------------------------------ llm / record

    @Test
    fun `llm steps carry the model's time and tokens into the result and report json`() {
        val dev = FakeDevice(screenA, screenA, screenB, screenB)
        val cost = LlmStats(calls = 3, durationMs = 1200, promptTokens = 20_000, completionTokens = 300, peakPromptTokens = 9_000)
        val h = Harness(dev) { c, text ->
            if (text.startsWith("Tap")) c.tap("웹툰")
            ScenarioSession.Verdict(true, "ok", llm = cost)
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
        val dev = FakeDevice(screenA, screenA, screenB, screenB)
        val listener = SwitchableListener()
        val controller = DeviceController(dev, settleIntervalMs = 0, listener = listener)
        val log = mutableListOf<String>()
        val executor = ScriptedExecutor { text ->
            if (text.startsWith("Tap")) controller.tap("웹툰")
            ScenarioSession.Verdict(true, "ok")
        }
        val runner = ScenarioRunner(controller, listener, FakeOps(), executor, tempDir(), app = "com.example", log = log::add)

        val result = runner.run(scenario, trace = null, mode = RunMode.LLM)

        assertEquals(4, result.device.dumps, "first observation (2) + the tap's settle (2)")
        assertEquals(1, result.device.gestures)
        assertTrue(log.any { it.trim().startsWith("first observation") && "2 dumps" in it }, log.joinToString("\n"))
        assertTrue(log.any { "step 1: PASSED" in it && "observe" in it && "4 dumps" in it }, log.joinToString("\n"))
        // one line for the whole run: every measured part, and the remainder so the parts add up
        val line = timeLine(10_000, listOf(result.copy(setupMs = 2_000, wallMs = 9_000, durationMs = 8_000)))
        assertTrue(line.startsWith("time 10.0s = setup 20% 2.0s") && "4 dumps" in line && "wrap-up 10% 1.0s" in line && "other" in line, line)
    }

    @Test
    fun `llm mode records a trace when all steps pass`() {
        val dev = FakeDevice(screenA, screenA, screenB, screenB)
        val h = Harness(dev) { c, text ->
            if (text.startsWith("Tap")) {
                c.tap("웹툰")
                ScenarioSession.Verdict(true, "tab selected")
            } else {
                ScenarioSession.Verdict(true, "shown")
            }
        }

        val result = h.runner.run(scenario, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(listOf("llm", "llm"), result.steps.map { it.mode })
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
        assertEquals(listOf("웹툰"), trace.steps[0].evidence, "quoted label is the whole evidence")
        assertTrue(File(h.reportDir, "logcat.txt").exists().not(), "the fake dumps no logcat; nothing else is written by the runner itself")
    }

    @Test
    fun `failed step skips the rest and records no trace`() {
        val dev = FakeDevice(screenA, screenA)
        val h = Harness(dev) { _, text ->
            if (text.startsWith("Tap")) ScenarioSession.Verdict(false, "element not found") else ScenarioSession.Verdict(true, "unreachable")
        }

        val result = h.runner.run(scenario, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED), result.steps.map { it.status })
        assertNull(result.steps[1].mode)
        assertNull(result.updatedTrace)
        assertEquals(1, h.executor.calls, "skipped steps must not reach the LLM")
    }

    // ------------------------------------------------------------------ verify / criterion

    @Test
    fun `a Verify step is judged by the model like any other step`() {
        val dev = FakeDevice(screenB)
        val h = Harness(dev) { _, _ -> ScenarioSession.Verdict(true, "judged by llm") }
        val result = h.runner.run(
            scenario.copy(steps = listOf("Verify \"웹툰 홈\" is shown")),
            trace = null, mode = RunMode.LLM,
        )
        assertEquals(StepStatus.PASSED, result.status)
        assertEquals("llm", result.steps[0].mode)
        assertEquals(1, h.executor.calls)
    }

    @Test
    fun `a step that only looked and quotes nothing keeps what the action before it made appear`() {
        // one list drawn as a grid, then as a list: the container's id is what differs, a cell is the same in both
        fun toggle(to: String) = el(to, interactions = listOf("clickable"), center = Point(673, 404))
        val cell = el("왓챠", resourceId = "activity_cell")
        val grid = layout(toggle("리스트로 보기"), el(resourceId = "activity_grid"), cell)
        val list = layout(toggle("그리드로 보기"), el(resourceId = "activity_list"), cell)
        val view = Scenario("view", emptyList(), Scenario.Setup(deeplink = "app://activity", launch = false), listOf(
            "\"리스트로 보기\"를 누른다",
            "목록이 리스트로 보이는지 확인한다",
            "\"그리드로 보기\"가 보이는지 확인한다",
        ))
        val h = Harness(FakeDevice(grid, grid, list, list)) { c, text ->
            if (text.endsWith("누른다")) c.tap("리스트로 보기")
            ScenarioSession.Verdict(true, "ok")
        }

        val steps = assertNotNull(h.runner.run(view, trace = null, mode = RunMode.LLM).updatedTrace).steps

        assertEquals(listOf("activity_list"), steps[0].evidence, "the tap: the id its diff brought — the cell was there before")
        assertTrue(steps[1].actions.isEmpty())
        assertEquals(listOf("activity_list"), steps[1].evidence, "the look that quotes nothing: the screen the tap left")
        assertEquals(listOf("그리드로 보기"), steps[2].evidence, "a look with evidence of its own keeps that, and only that")
    }

    @Test
    fun `a like pressed again is recorded as the state it turned off, and the look after it is held by the same`() {
        fun like(vararg state: String) = el("좋아요", resourceId = "textLike", interactions = listOf("clickable"), state = state.toList(), center = Point(360, 428))
        val liked = layout(like("selected"))
        val plain = layout(like())
        val cancel = Scenario("like", emptyList(), Scenario.Setup(deeplink = "app://person", launch = false), listOf(
            "\"좋아요\"를 누른다",
            "\"좋아요\"가 selected 상태가 아닌지 확인한다",
        ))
        val h = Harness(FakeDevice(liked, liked, plain, plain)) { c, text ->
            if (text.endsWith("누른다")) c.tap("좋아요")
            ScenarioSession.Verdict(true, "ok")
        }

        val steps = assertNotNull(h.runner.run(cancel, trace = null, mode = RunMode.LLM).updatedTrace).steps

        val off = listOf(StateEvidence("textLike", "selected", on = false))
        assertEquals(off, steps[0].stateEvidence, "the tap: the element is there without the state it had")
        assertTrue(steps[1].actions.isEmpty())
        assertEquals(off, steps[1].stateEvidence, "the look: what the tap turned off, named by the quote")
    }

    @Test
    fun `nothing is left for a look when no action came before it, when it failed, or when what appeared is gone`() {
        val asList = layout(el(resourceId = "activity_list"))
        val look = Scenario("view", emptyList(), Scenario.Setup(deeplink = "app://activity", launch = false), listOf("목록이 리스트로 보이는지 확인한다"))
        // the first step of a scenario: the screen is the way in's, no action of this conversation made it
        val first = Harness(FakeDevice(asList)) { _, _ -> ScenarioSession.Verdict(true, "ok") }.runner.run(look, trace = null, mode = RunMode.LLM)
        assertTrue(assertNotNull(first.updatedTrace).steps.single().evidence.isEmpty())

        // a look that failed, after a tap that brought the list
        val tab = el("리스트로 보기", interactions = listOf("clickable"), center = Point(673, 404))
        val failed = Harness(FakeDevice(layout(tab), layout(tab), layout(tab, el(resourceId = "activity_list")))) { c, text ->
            if (text.endsWith("누른다")) { c.tap("리스트로 보기"); ScenarioSession.Verdict(true, "ok") } else ScenarioSession.Verdict(false, "drawn as a grid")
        }.runner.run(look.copy(steps = listOf("\"리스트로 보기\"를 누른다") + look.steps), trace = null, mode = RunMode.LLM)
        assertEquals(listOf(StepStatus.PASSED, StepStatus.FAILED), failed.steps.map { it.status })
        assertEquals(listOf("리스트로 보기", "activity_list"), failed.steps[0].evidence)
        assertTrue(failed.steps[1].evidence.isEmpty())

        val none = Evidence(emptyList(), emptyList())
        assertEquals(listOf("activity_list"), none.orLeftBy(listOf("activity_list", "activity_sheet"), asList.elements).appeared, "only what is still on screen")
        val own = Evidence(listOf("정렬"), emptyList())
        assertEquals(own, own.orLeftBy(listOf("activity_list"), asList.elements))
        val state = Evidence(emptyList(), listOf(StateEvidence("tab", "selected")))
        assertEquals(state, state.orLeftBy(listOf("activity_list"), asList.elements), "a state is evidence of its own too")
    }

    @Test
    fun `criterion is split from the command and passed separately, full text stays in the trace`() {
        val dev = FakeDevice(screenA, screenA, screenB, screenB)
        val h = Harness(dev) { c, text ->
            assertEquals("Tap the \"웹툰\" tab", text, "criterion must not reach the COMMAND")
            c.tap("웹툰")
            ScenarioSession.Verdict(true, "ok")
        }
        val step = "Tap the \"웹툰\" tab :: the \"웹툰 홈\" screen should appear"
        val result = h.runner.run(scenario.copy(steps = listOf(step)), trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(listOf<String?>("the \"웹툰 홈\" screen should appear"), h.executor.criteria)
        val ts = assertNotNull(result.updatedTrace).steps.single()
        assertEquals(step, ts.text, "trace keeps the full step text (replay matches on it)")
        assertTrue("웹툰 홈" in ts.evidence, "criterion anchor must be harvested as evidence: ${ts.evidence}")
    }

    @Test
    fun `criterion anchor missing on screen fails the step even when the LLM passed it`() {
        val dev = FakeDevice(screenA, screenA, screenB, screenB)
        val h = Harness(dev) { c, _ ->
            c.tap("웹툰")
            ScenarioSession.Verdict(true, "looks fine to me")
        }
        val step = "Tap the \"웹툰\" tab :: the \"없는화면\" title should appear"
        val result = h.runner.run(scenario.copy(steps = listOf(step)), trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.FAILED, result.status)
        assertTrue("criterion anchor not on screen" in result.steps[0].reason!!, "${result.steps[0].reason}")
        assertNull(result.updatedTrace, "an unverifiable criterion must not be committed to a trace")
    }

    // ------------------------------------------------------------------ replay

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

    @Test
    fun `replay passes with zero LLM calls and no trace rewrite`() {
        val dev = FakeDevice(screenA, screenA, screenB, screenB)
        val listener = SwitchableListener()
        val controller = DeviceController(dev, settleIntervalMs = 0, listener = listener)
        val reportDir = tempDir()
        val runner = ScenarioRunner(controller, listener, FakeOps(), neverCalledExecutor, reportDir, "com.example")

        val result = runner.run(scenario, goodTrace, RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(listOf("replay", "replay"), result.steps.map { it.mode })
        assertNull(result.updatedTrace, "clean replay must not rewrite the trace")
    }

    // ------------------------------------------------------------------ restore after a kill in the background

    /** A device whose app is killed in the background and reopened by [FakeOps.evictAndReturn]: it then shows [after]. */
    private class Killable(private val dev: StaticDevice, private val after: dev.nate.uiagent.LogicalLayout?, private val notTried: String? = null, private val fake: FakeOps = FakeOps()) : DeviceOps by fake {
        val killed = mutableListOf<String>()
        override fun evictAndReturn(app: String): String? {
            killed += app
            after?.let { dev.layout = it }
            return notTried
        }
    }

    private fun wayIn(ops: DeviceOps, dev: StaticDevice, log: MutableList<String> = mutableListOf(), wayIn: Boolean = true): ScenarioRunner {
        val listener = SwitchableListener()
        val controller = DeviceController(object : dev.nate.uiagent.device.Device by dev {
            override fun tap(x: Int, y: Int) { dev.layout = screenB }
        }, settleIntervalMs = 0, listener = listener)
        return ScenarioRunner(controller, listener, ops, neverCalledExecutor, tempDir(), "com.example", log = log::add, wayIn = wayIn)
    }

    @Test
    fun `a way in's replay ends by killing the app in the background - the screen has come back when the last step's evidence is there again`() {
        val dev = StaticDevice(screenA)
        // the new process restored the tab and drew its content again
        val ops = Killable(dev, after = screenB)
        val log = mutableListOf<String>()

        val result = wayIn(ops, dev, log).run(scenario, goodTrace, RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, result.status)
        assertEquals(listOf("com.example"), ops.killed)
        assertEquals(StepStatus.PASSED, result.restore?.status, result.restore?.reason)
        assertEquals(listOf("웹툰 홈"), result.restore?.expected, "what the way in's last step was held by")
        assertNull(result.updatedTrace, "nothing of it goes to the trace")
        assertEquals(2, result.steps.size, "nor among the steps")
        assertTrue(log.any { it.trim().startsWith("restore: PASSED") }, log.joinToString("\n"))
    }

    @Test
    fun `a screen that is not there after the kill has not come back - the way in still passed, and the result says what was missing and what was there`() {
        val dev = StaticDevice(screenA)
        // the new process started over on the app's first screen
        val ops = Killable(dev, after = screenA)

        val result = wayIn(ops, dev).run(scenario, goodTrace, RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, result.status, "the way in works: the scenarios that start from it run")
        val restore = assertNotNull(result.restore)
        assertEquals(StepStatus.FAILED, restore.status)
        assertEquals(listOf("웹툰 홈"), restore.missing)
        assertTrue("웹툰 홈" in restore.reason!!, restore.reason)
        assertTrue(restore.screen.any { "웹툰" in it }, "what the app showed instead: ${restore.screen}")
    }

    @Test
    fun `a kill that did not happen is not the app's failure - the check was not tried, with why`() {
        val dev = StaticDevice(screenA)
        val ops = Killable(dev, after = null, notTried = "its process was still running after `am kill` in the background (pid 4448)")

        val restore = assertNotNull(wayIn(ops, dev).run(scenario, goodTrace, RunMode.REPLAY).restore)

        assertEquals(StepStatus.UNVERIFIABLE, restore.status)
        assertTrue("still running" in restore.reason!!)
    }

    @Test
    fun `the app is killed only at the end of a way in that replayed and passed`() {
        // a scenario that is not a way in
        StaticDevice(screenA).let { dev ->
            val ops = Killable(dev, after = screenB)
            assertNull(wayIn(ops, dev, wayIn = false).run(scenario, goodTrace, RunMode.REPLAY).restore)
            assertTrue(ops.killed.isEmpty())
        }
        // a way in that broke: there is no screen to come back to
        StaticDevice(screenA).let { dev ->
            val ops = Killable(dev, after = screenB)
            val broken = goodTrace.copy(steps = listOf(goodTrace.steps[0].copy(evidence = listOf("없는 화면")), goodTrace.steps[1]))
            val result = wayIn(ops, dev).run(scenario, broken, RunMode.REPLAY)
            assertEquals(StepStatus.FAILED, result.status)
            assertNull(result.restore)
            assertTrue(ops.killed.isEmpty())
        }
        // a last step held by nothing: nothing to know the screen by, so the app is left alone
        StaticDevice(screenA).let { dev ->
            val ops = Killable(dev, after = screenB)
            val bare = goodTrace.copy(steps = listOf(goodTrace.steps[0], goodTrace.steps[1].copy(evidence = emptyList())))
            val restore = assertNotNull(wayIn(ops, dev).run(scenario, bare, RunMode.REPLAY).restore)
            assertEquals(StepStatus.UNVERIFIABLE, restore.status)
            assertTrue(ops.killed.isEmpty())
        }
    }

    @Test
    fun `broken replay step FAILS without any LLM fallback`() {
        val brokenTrace = goodTrace.copy(
            steps = listOf(
                // label was hand-edited to something wrong
                goodTrace.steps[0].copy(
                    actions = listOf(TraceAction("tap", target = TraceTarget(null, "틀린라벨", Point(360, 1176)))),
                ),
                goodTrace.steps[1],
            ),
        )
        val dev = FakeDevice(screenA)
        val listener = SwitchableListener()
        val controller = DeviceController(dev, settleIntervalMs = 0, listener = listener)
        val runner = ScenarioRunner(controller, listener, FakeOps(), neverCalledExecutor,
            tempDir(), "com.example")

        val result = runner.run(scenario, brokenTrace, RunMode.REPLAY)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED), result.steps.map { it.status })
        assertTrue(result.steps[0].reason!!.startsWith("replay broken:"), "${result.steps[0].reason}")
        assertNull(result.updatedTrace)
        assertTrue(dev.gestures.isEmpty(), "no blind tap on a vanished target")
    }

    @Test
    fun `stale trace step text FAILS without LLM too`() {
        val stale = goodTrace.copy(
            steps = listOf(goodTrace.steps[0].copy(text = "완전 다른 옛날 스텝"), goodTrace.steps[1]),
        )
        val dev = FakeDevice(screenA)
        val listener = SwitchableListener()
        val controller = DeviceController(dev, settleIntervalMs = 0, listener = listener)
        val runner = ScenarioRunner(controller, listener, FakeOps(), neverCalledExecutor,
            tempDir(), "com.example")

        val result = runner.run(scenario, stale, RunMode.REPLAY)

        assertEquals(StepStatus.FAILED, result.status)
        assertTrue("trace missing/stale" in result.steps[0].reason!!, "${result.steps[0].reason}")
    }

    // ------------------------------------------------------------------ display profile

    @Test
    fun `recording stamps the current display into the trace`() {
        val dev = FakeDevice(screenA, screenA, screenB, screenB)
        val h = Harness(dev) { c, text ->
            if (text.startsWith("Tap")) c.tap("웹툰")
            ScenarioSession.Verdict(true, "ok")
        }
        h.ops.display = "720x1280@320"

        val result = h.runner.run(scenario, trace = null, mode = RunMode.LLM)

        assertEquals("720x1280@320", assertNotNull(result.updatedTrace).display)
    }

    // ------------------------------------------------------------------ robustness / logging

    @Test
    fun `broken setup fails the scenario without killing the process`() {
        val dev = FakeDevice(screenA)
        val listener = SwitchableListener()
        val controller = DeviceController(dev, settleIntervalMs = 0, listener = listener)
        val throwingOps = object : DeviceOps by FakeOps() {
            override fun setup(app: String?, appState: String?, clearData: Boolean, launch: Boolean, deeplink: String?, locale: String?): String? =
                throw RuntimeException("adb shell am start failed\n/system/bin/sh: syntax error")
        }
        val logged = mutableListOf<String>()
        val runner = ScenarioRunner(controller, listener, throwingOps, neverCalledExecutor,
            tempDir(), "com.example", log = logged::add)

        val result = runner.run(scenario, goodTrace, RunMode.REPLAY) // must not throw

        assertEquals(StepStatus.FAILED, result.status)
        assertTrue(result.steps.all { it.status == StepStatus.SKIPPED })
        assertTrue(result.steps[0].reason!!.startsWith("setup failed: adb shell am start failed"))
        assertTrue(logged.any { "setup failed" in it })
    }

    @Test
    fun `a device command that fails ends the step as FAILED and the scenario still has a result`() {
        val dev = object : Device by FakeDevice(screenA) {
            override fun observe(): LogicalLayout = throw ProcessTimeout(listOf("android", "layout"), 20_000)
            override fun observeFast(): LogicalLayout = observe()
        }
        val listener = SwitchableListener()
        val controller = DeviceController(dev, settleIntervalMs = 0, listener = listener)
        val runner = ScenarioRunner(controller, listener, FakeOps(), neverCalledExecutor, tempDir(), "com.example")

        val result = runner.run(scenario, goodTrace, RunMode.REPLAY) // must not throw: a CRASH leaves no result.json

        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED), result.steps.map { it.status })
        assertEquals("device command failed: no answer within 20s: android layout", result.steps[0].reason)
    }


    // ------------------------------------------------------------------ a screen's way in, a section's own start

    private fun webtoonEntry(trace: TraceFile?, account: String? = null) =
        ScreenEntry("웹툰", Scenario.Setup(deeplink = "app://home", launch = false), listOf("Tap the \"웹툰\" tab"), account, trace, "웹툰/_entry.md")

    /** [scenario]'s check alone, started from the 웹툰 screen's way in — its tap is the entry's, not the scenario's. */
    private val inside = scenario.copy(steps = listOf("Verify \"웹툰 홈\" is shown"), via = "웹툰")
    private val insideTrace = goodTrace.copy(steps = goodTrace.steps.drop(1))

    private fun replayInside(entry: ScreenEntry, dev: FakeDevice = FakeDevice(screenA, screenA, screenB, screenB)): Pair<ScenarioRunResult, FakeDevice> {
        val listener = SwitchableListener()
        val controller = DeviceController(dev, settleIntervalMs = 0, listener = listener)
        val runner = ScenarioRunner(controller, listener, FakeOps(), neverCalledExecutor, tempDir(), "com.example",
            entries = { name -> entry.takeIf { name == "웹툰" } })
        return runner.run(inside, insideTrace, RunMode.REPLAY) to dev
    }

    @Test
    fun `a scenario that starts from its screen's way in is walked there from the entry's trace - no model, nothing of it among its steps`() {
        val (result, dev) = replayInside(webtoonEntry(goodTrace.copy(steps = goodTrace.steps.take(1))))

        assertEquals(StepStatus.PASSED, result.status, result.steps.firstOrNull()?.reason)
        assertEquals(listOf("Verify \"웹툰 홈\" is shown"), result.steps.map { it.text })
        assertEquals(listOf("tap 360 1176"), dev.gestures.filter { it.startsWith("tap") }, "the way in was played")
    }

    @Test
    fun `a way in that is not recorded or no longer plays is a failed setup that says so`() {
        val (missing, _) = replayInside(webtoonEntry(null))
        assertTrue(missing.setupFailed)
        assertTrue("run 웹툰/_entry.md with --mode llm" in missing.steps[0].reason!!, missing.steps[0].reason)

        val gone = goodTrace.steps[0].copy(actions = listOf(TraceAction("tap", target = TraceTarget(null, "틀린라벨", Point(360, 1176)))))
        val (broken, dev) = replayInside(webtoonEntry(goodTrace.copy(steps = listOf(gone))), FakeDevice(screenA))
        assertTrue(broken.setupFailed)
        assertTrue(broken.steps[0].reason!!.startsWith("setup failed: the way in to '웹툰' broke at its step 1"), broken.steps[0].reason)
        assertTrue(dev.gestures.none { it.startsWith("tap") })
    }

    @Test
    fun `in another account than the way in was recorded in, its labels are not asked for`() {
        // the entry saw a label of the account it was recorded in; this account's screen does not have it
        val seen = goodTrace.steps[0].copy(evidence = listOf("member의 작품"))
        val (same, _) = replayInside(webtoonEntry(goodTrace.copy(steps = listOf(seen)), account = null))
        assertTrue(same.setupFailed, "the same account: the way in is held to everything it recorded")
        val (other, dev) = replayInside(webtoonEntry(goodTrace.copy(steps = listOf(seen)), account = "member"))
        assertEquals(StepStatus.PASSED, other.status, other.steps.firstOrNull()?.reason)
        assertEquals(1, dev.gestures.count { it.startsWith("tap") })
    }

    @Test
    fun `a failed look at another screen does not skip the sections after it, and a section with a place of its own starts there`() {
        // not following: "팔로우 취소" is not there to tap, so the first section fails
        val looking = follow.copy(sections = listOf(
            Scenario.Section("팔로우 취소", "@다른 화면에서도 취소로 보인다.", 0, 2, open = Scenario.Open(deeplink = "app://elsewhere"), mentions = listOf("다른 화면")),
            Scenario.Section("팔로우 추가", "", 2, 2),
        ))
        val h = followHarness(FollowApp(following = false))

        val result = h.runner.run(looking, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.FAILED, result.status)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.PASSED), result.sections.map { it.status }, "the section after the look ran")
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED, StepStatus.PASSED, StepStatus.PASSED), result.steps.map { it.status })
        assertEquals(listOf("com.example|false|app://elsewhere", "com.example|false|app://users/1"), h.ops.reopens, "the first section is opened at its own address, the next at the scenario's")
        assertEquals(Scenario.Open(deeplink = "app://elsewhere"), result.sections[0].open)
        assertEquals(listOf("다른 화면"), result.sections[0].mentions)
        assertNull(result.updatedTrace, "a failed scenario records no trace")

        // a section the others build on still ends the scenario there
        val plain = followHarness(FollowApp(following = false)).runner.run(follow, trace = null, mode = RunMode.LLM)
        assertEquals(listOf(StepStatus.FAILED, StepStatus.SKIPPED), plain.sections.map { it.status })
    }

    @Test
    fun `a section with an account of its own is restored as it, and the scenario's account is restored for the section after`() {
        val asOther = follow.copy(
            setup = follow.setup!!.copy(appState = "member"),
            steps = follow.steps + "\"팔로우 취소\"가 보이는지 확인한다",
            sections = listOf(
                Scenario.Section("팔로우 취소", "", 0, 2),
                // as another account, at the scenario's own place
                Scenario.Section("남이 보면", "", 2, 2, open = Scenario.Open(appState = "member-empty")),
                Scenario.Section("다시 나로", "", 4, 1),
            ),
        )
        val h = followHarness(FollowApp(following = true))

        val result = h.runner.run(asOther, trace = null, mode = RunMode.LLM)

        assertEquals(StepStatus.PASSED, result.status, result.steps.firstOrNull { it.status == StepStatus.FAILED }?.reason)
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
    private val tabA = el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176), id = 0)
    private val gate = layout(el("로그인", id = 5, interactions = listOf("clickable")), el(resourceId = "close", id = 6))

    @Test
    fun `a broken replay step records the labels on screen and takes a screenshot`() {
        val dev = FakeDevice(gate, gate)
        val listener = SwitchableListener()
        val controller = DeviceController(dev, settleIntervalMs = 0, listener = listener)
        val reportDir = tempDir()
        val ops = object : DeviceOps by FakeOps() {
            override fun screenshot(dest: File): Boolean { dest.parentFile.mkdirs(); dest.writeText("png"); return true }
        }
        val runner = ScenarioRunner(controller, listener, ops, neverCalledExecutor, reportDir, app = "com.example")
        val scenario = Scenario("t", emptyList(), null, listOf("Tap the \"웹툰\" tab"))
        val trace = TraceFile("t", AGENT_VERSION, null, listOf(
            TraceStep("Tap the \"웹툰\" tab", listOf(TraceAction("tap", target = TraceTarget(null, "웹툰", tabA.center))), listOf("웹툰")),
        ))

        val result = runner.run(scenario, trace, RunMode.REPLAY)

        val step = result.steps.single()
        assertEquals(StepStatus.FAILED, step.status)
        assertEquals(listOf("로그인", "close"), step.screen, "labels then resourceIds of what was actually on screen")
        assertEquals(listOf("steps/01.png"), step.screenshots, "replay keeps one frame per step: the screen when it ended")
        assertTrue("\"screen\"" in writeResult(result, "replay", ops, reportDir).readText())
    }
}

class AndroidCliMismatchTest {
    @Test
    fun `replay warns when the trace was recorded under another android CLI version`() {
        val screen = layout(el("로그인", id = 1, interactions = listOf("clickable")))
        val dev = FakeDevice(screen, screen)
        val listener = SwitchableListener()
        val controller = DeviceController(dev, settleIntervalMs = 0, listener = listener)
        val ops = FakeOps().apply { androidCli = "1.0.16261425" }
        val reportDir = tempDir()
        val lines = mutableListOf<String>()
        val runner = ScenarioRunner(controller, listener, ops, neverCalledExecutor, reportDir, app = "com.example", log = lines::add)
        val trace = TraceFile("t", AGENT_VERSION, null, listOf(TraceStep("Verify \"로그인\" is shown", emptyList(), listOf("로그인"))), androidCli = "1.0.15498356")

        val result = runner.run(Scenario("t", emptyList(), null, listOf("Verify \"로그인\" is shown")), trace, RunMode.REPLAY)

        assertEquals(StepStatus.PASSED, result.status)
        assertTrue(lines.any { "android CLI 1.0.15498356" in it && "1.0.16261425" in it }, lines.joinToString("\n"))
        assertTrue("\"android_cli\": \"1.0.16261425\"" in writeResult(result, "replay", ops, reportDir).readText())
    }

    private fun replayOn(deviceOs: String?, traceOs: String?): Pair<List<String>, ResultJson.Result> {
        val screen = layout(el("로그인", id = 1, interactions = listOf("clickable")))
        val listener = SwitchableListener()
        val controller = DeviceController(FakeDevice(screen, screen), settleIntervalMs = 0, listener = listener)
        val ops = FakeOps().apply { os = deviceOs }
        val reportDir = tempDir()
        val lines = mutableListOf<String>()
        val runner = ScenarioRunner(controller, listener, ops, neverCalledExecutor, reportDir, app = "com.example", log = lines::add)
        val trace = TraceFile("t", AGENT_VERSION, null, listOf(TraceStep("Verify \"로그인\" is shown", emptyList(), listOf("로그인"))), os = traceOs)
        val result = runner.run(Scenario("t", emptyList(), null, listOf("Verify \"로그인\" is shown")), trace, RunMode.REPLAY)
        assertEquals(StepStatus.PASSED, result.status)
        return lines to ResultJson.read(writeResult(result, "replay", ops, reportDir, traceOs = traceOs))!!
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
