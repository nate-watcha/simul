package dev.nate.uiagent.agent

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.prompt.Prompt
import ai.koog.prompt.dsl.ModerationResult
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.prompt.streaming.StreamFrame
import ai.koog.utils.time.KoogClock
import dev.nate.uiagent.Point
import dev.nate.uiagent.StaticDevice
import dev.nate.uiagent.cli.SessionStepExecutor
import dev.nate.uiagent.cli.WhatHoldsTheStep
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.el
import dev.nate.uiagent.layout
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionTest {

    private class FakeExecutor(vararg replies: Message.Assistant) : PromptExecutor() {
        private val scripted = ArrayDeque(replies.toList())
        val requests = mutableListOf<List<Message>>()
        override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Message.Assistant {
            requests += prompt.messages
            return scripted.removeFirst()
        }
        override fun executeStreaming(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Flow<StreamFrame> = emptyFlow()
        override suspend fun moderate(prompt: Prompt, model: LLModel): ModerationResult = throw UnsupportedOperationException()
        override fun close() {}
    }

    private val meta get() = ResponseMetaInfo.create(KoogClock.System)

    private fun call(tool: String, args: String, id: String) =
        Message.Assistant(parts = listOf(MessagePart.Tool.Call(id = id, tool = tool, args = args)), metaInfo = meta)

    private fun tapCall(target: String, id: String = "c1") = call("tap", """{"target":"$target"}""", id)

    private fun reportCall(status: String = "PASSED", id: String = "c9") =
        call("report", """{"status":"$status","reason":"ok"}""", id)

    private fun text(content: String) = Message.Assistant(content = content, metaInfo = meta)

    private fun wireRole(m: Message): String =
        if (m is Message.User && m.parts.any { it is MessagePart.Tool.Result }) "tool" else m.role.name.lowercase()

    private fun toolResults(m: Message) = m.parts.filterIsInstance<MessagePart.Tool.Result>()
    private fun lastToolResult(request: List<Message>) = toolResults(request.last { wireRole(it) == "tool" }).last()

    private val dev = StaticDevice(layout(
        el("웹툰", interactions = listOf("clickable"), center = Point(360, 1176)),
        el("찾기", interactions = listOf("clickable"), center = Point(500, 1176)),
    ))

    private fun controller() = DeviceController(dev, settleIntervalMs = 0).also { it.fullLayout() }

    @Test
    fun `steps share one growing conversation - later steps send the bare command`() {
        val llm = FakeExecutor(tapCall("웹툰"), reportCall(), tapCall("찾기", "c2"), reportCall(id = "c10"))
        val session = ScenarioSession(llm, controller())

        val v1 = session.runStep("Tap the \"웹툰\" tab", "[LAYOUT]")
        val v2 = session.runStep("Tap the \"찾기\" tab", null)

        assertTrue(v1.passed && v2.passed)
        assertEquals(listOf("tap 360 1176", "tap 500 1176"), dev.gestures)
        assertEquals(4, llm.requests.size, "report() ends the step — no closing text turn")

        val r1 = llm.requests[0]
        assertEquals(listOf("system", "user"), r1.map(::wireRole))
        assertEquals(SYSTEM_PROMPT, r1[0].textContent())
        assertTrue(r1[1].textContent().startsWith("COMMAND: ") && "INITIAL LAYOUT:\n[LAYOUT]" in r1[1].textContent())
        val r3 = llm.requests[2]
        assertEquals(listOf("system", "user", "assistant", "tool", "assistant", "tool", "user"), r3.map(::wireRole))
        assertEquals(r1[1], r3[1], "earlier messages must be identical (prefix cache)")
        assertEquals("COMMAND: Tap the \"찾기\" tab", r3.last().textContent())
        assertEquals("c1", toolResults(r3[3]).single().id, "a tool result answers the call it belongs to")
    }

    @Test
    fun `what holds a passed step is asked in the same conversation, after everything the model already read`() {
        val llm = FakeExecutor(tapCall("웹툰"), reportCall(), text("웹툰\n\"찾기\""))
        val session = ScenarioSession(llm, controller())
        session.runStep("Tap the \"웹툰\" tab", "[LAYOUT]")

        val names = session.askWhatHoldsTheLastStep()

        assertEquals(listOf("웹툰", "찾기"), names)
        val asked = llm.requests[2]
        assertEquals(listOf("system", "user", "assistant", "tool", "assistant", "tool", "user"), asked.map(::wireRole))
        assertEquals(llm.requests[1].dropLast(1), asked.take(3), "the step's messages are the prefix, untouched")
        assertEquals(WHAT_HOLDS_THE_STEP, asked.last().textContent())
    }

    @Test
    fun `a tool called in answer to what holds the step is not run, and the step has no answer`() {
        val llm = FakeExecutor(tapCall("웹툰"), reportCall(), tapCall("찾기", "c2"))
        val session = ScenarioSession(llm, controller())
        session.runStep("Tap the \"웹툰\" tab", "[LAYOUT]")

        assertNull(session.askWhatHoldsTheLastStep())
        assertEquals(listOf("tap 360 1176"), dev.gestures, "the screen the step ended on is left as it is")

        val llmNext = FakeExecutor(tapCall("찾기"), reportCall())
        val next = ScenarioSession(llmNext, controller())
        assertTrue(next.runStep("Tap the \"찾기\" tab", "[LAYOUT]").passed, "tools run again in the next step")
    }

    @Test
    fun `a name the model answered is the element of the step among those that read the same, and a name of nothing on the screen is kept as it was answered`() {
        val screen = layout(el("2"), el("2"), el(resourceId = "feed_list"), el("웹툰"), el("웹툰", resourceId = "toolbarTitle")).elements
        fun answerTo(answer: String, ofTheStep: Set<Int> = emptySet()): WhatHoldsTheStep? {
            val steps = SessionStepExecutor(controller(), { FakeExecutor(tapCall("웹툰"), reportCall(), text(answer)) })
            steps.runStep("Tap the \"웹툰\" tab", "[LAYOUT]")
            return steps.whatHoldsTheLastStep("Tap the \"웹툰\" tab", screen, ofTheStep)
        }
        fun linesFor(answer: String, ofTheStep: Set<Int> = emptySet()): List<Int>? = answerTo(answer, ofTheStep)?.lines

        assertEquals(listOf(2), linesFor("2", ofTheStep = setOf(1)), "of two that read the same, the one the step brought")
        assertEquals(listOf(1), linesFor("2"), "the first of them where the step brought neither")
        assertEquals(listOf(3, 4), linesFor("feed_list\n웹툰\n없는 것"), "an element without a text is named by its id")
        assertEquals(listOf(5), linesFor("toolbarTitle: 웹툰"), "the model tells two that read the same apart by the id, written before the text")
        assertEquals(emptyList(), linesFor("NONE"))
        assertEquals(emptyList(), answerTo("NONE")?.namedButNotOnScreen)
        assertEquals(emptyList(), answerTo("""{"label":"NONE"}""")?.namedButNotOnScreen, "nothing shows it, said as a line: not a name that is missing from the screen")
        assertEquals(listOf("없는 것"), answerTo("feed_list\n웹툰\n없는 것")?.namedButNotOnScreen)
        val aLineOfNothingOnTheScreen = """{"label":"웹툰","resourceId":"bottomTab"}"""
        assertEquals(emptyList(), linesFor(aLineOfNothingOnTheScreen))
        assertEquals(listOf(aLineOfNothingOnTheScreen), answerTo(aLineOfNothingOnTheScreen)?.namedButNotOnScreen)
    }

    @Test
    fun `an answer that copies what names a line is that line - a label with its id, an item by its number, a group by its name`() {
        val screen = layout(
            el("웹툰"),
            el("웹툰", resourceId = "toolbarTitle"),
            el(resourceId = "feed_list", interactions = listOf("scrollable")),
            el(resourceId = "feed_item", parentId = 2),
            el("나의 집은 어디인가", resourceId = "title", parentId = 3),
            el("러브레터", resourceId = "feed_item", parentId = 2),
            el("러브레터", resourceId = "title", parentId = 5),
        ).elements
        fun answerTo(answer: String, ofTheStep: Set<Int> = emptySet()): WhatHoldsTheStep? {
            val steps = SessionStepExecutor(controller(), { FakeExecutor(tapCall("웹툰"), reportCall(), text(answer)) })
            steps.runStep("Tap the \"웹툰\" tab", "[LAYOUT]")
            return steps.whatHoldsTheLastStep("Tap the \"웹툰\" tab", screen, ofTheStep)
        }

        assertEquals(listOf(2), answerTo("""{"label":"웹툰","resourceId":"toolbarTitle"}""")?.lines, "of two that read the same, the one with that id")
        assertEquals(listOf(1), answerTo("""{"label":"웹툰"}""")?.lines)
        assertEquals(listOf(2), answerTo("""{"label":"웹툰"}""", ofTheStep = setOf(1))?.lines, "the one the step brought")
        assertEquals(listOf(4, 6), answerTo("{\"item\":\"feed_item\",\"nth\":1}\n{\"item\":\"feed_item\",\"nth\":2}")?.lines)
        assertEquals(listOf(6), answerTo("""{"label":"러브레터","resourceId":"feed_item"}""")?.lines, "an item that reads as one thing, by what it reads")
        assertEquals(listOf(7), answerTo("""{"label":"러브레터","resourceId":"title","kind":"label"}""")?.lines, "the rest of the line copied along changes nothing")
        assertEquals(listOf(3), answerTo("""{"list":"feed_list"}""")?.lines)

        val aThirdItemOfTwo = """{"item":"feed_item","nth":3}"""
        assertEquals(emptyList(), answerTo(aThirdItemOfTwo)?.lines)
        assertEquals(listOf(aThirdItemOfTwo), answerTo(aThirdItemOfTwo)?.namedButNotOnScreen)
        val anItemOfAnIdThatIsNotRepeated = """{"item":"feed_list","nth":1}"""
        assertEquals(listOf(anItemOfAnIdThatIsNotRepeated), answerTo(anItemOfAnIdThatIsNotRepeated)?.namedButNotOnScreen)
    }

    @Test
    fun `a name that is not on the screen now and was on the one before the step is what the step took away`() {
        val before = layout(el("검색"), el(resourceId = "home_content", interactions = listOf("scrollable")), el("최근에 본 작품", parentId = 1)).elements
        val now = layout(el("검색"), el(resourceId = "history_list")).elements
        fun answerTo(answer: String): WhatHoldsTheStep? {
            val steps = SessionStepExecutor(controller(), { FakeExecutor(tapCall("웹툰"), reportCall(), text(answer)) })
            steps.runStep("Tap the search field", "[LAYOUT]")
            return steps.whatHoldsTheLastStep("Tap the search field", now, emptySet(), before)
        }

        val appearedAndGone = answerTo("{\"label\":\"history_list\",\"resourceId\":\"history_list\"}\n{\"list\":\"home_content\"}\n{\"label\":\"없는 것\"}")
        assertEquals(listOf(2), appearedAndGone?.lines)
        assertEquals(listOf("home_content"), appearedAndGone?.gone?.map { it.resourceId })
        assertEquals(listOf("""{"label":"없는 것"}"""), appearedAndGone?.namedButNotOnScreen, "on neither screen: still an answer that names nothing")
        assertEquals(listOf("최근에 본 작품"), answerTo("""{"label":"최근에 본 작품"}""")?.gone?.map { it.label })
        assertEquals(emptyList(), answerTo("""{"label":"검색"}""")?.gone, "on the screen now: not gone")
    }

    @Test
    fun `a line answered as a list or a group that is no holder is found by the id it was answered with`() {
        val screen = layout(el("검색"), el(resourceId = "history_list")).elements
        fun linesFor(answer: String): List<Int>? {
            val steps = SessionStepExecutor(controller(), { FakeExecutor(tapCall("웹툰"), reportCall(), text(answer)) })
            steps.runStep("Tap the search field", "[LAYOUT]")
            return steps.whatHoldsTheLastStep("Tap the search field", screen, emptySet())?.lines
        }

        assertEquals(listOf(2), linesFor("""{"list":"history_list","resourceId":"history_list"}"""))
        assertEquals(listOf(2), linesFor("""{"group":"history_list"}"""))
        assertEquals(emptyList(), linesFor("""{"list":"@x360y395"}"""))
    }

    @Test
    fun `app context and account state ride on the system prompt after the fixed rules`() {
        val llm = FakeExecutor(tapCall("웹툰"), reportCall())
        val session = ScenarioSession(llm, controller(), appContext = "A subscription OTT app.", accountState = "guest — not signed in")
        session.runStep("Tap the \"웹툰\" tab", "[LAYOUT]")

        val system = llm.requests[0][0].textContent()
        assertTrue(system.startsWith(SYSTEM_PROMPT), "the eval-fixed rules stay a byte-identical prefix")
        assertTrue("APP UNDER TEST" in system && "A subscription OTT app." in system, system)
        assertTrue(system.endsWith("ACCOUNT STATE of this session: guest — not signed in"), system)
        assertEquals(SYSTEM_PROMPT, systemPrompt(), "no config → the bare rules")
    }

    @Test
    fun `the question whether a state holds runs under its own rules, the test rules untouched`() {
        val llm = FakeExecutor(reportCall())
        val session = ScenarioSession(llm, controller(), accountState = "member", preparation = true)
        val v = session.runStep("이 유저를 팔로우하고 있다", "[LAYOUT]")

        assertTrue(v.passed, v.reason)
        assertTrue(dev.gestures.isEmpty())
        val system = llm.requests[0][0].textContent()
        assertTrue(system.startsWith(PREPARATION_PROMPT) && system.endsWith("ACCOUNT STATE of this session: member"), system)
        assertTrue("Change nothing" in PREPARATION_PROMPT && "Change nothing" !in SYSTEM_PROMPT)
    }

    @Test
    fun `a text reply where report was due is asked for once more, and a second one fails the step with the conversation intact`() {
        val llm = FakeExecutor(text("I think I am done"), text("Still done"), reportCall())
        val session = ScenarioSession(llm, controller())
        val v = session.runStep("Tap \"웹툰\"", "[L]")
        assertTrue(!v.passed && "no report()" in v.reason && "Still done" in v.reason, v.reason)
        assertEquals(listOf("system", "user", "assistant", "user"), llm.requests[1].map(::wireRole))
        assertEquals(NO_REPORT, llm.requests[1].last().textContent(), "asked once, in the same conversation")

        val v2 = session.runStep("Verify \"웹툰\"", null)
        assertTrue(v2.passed)
        assertEquals(listOf("system", "user", "assistant", "user", "assistant", "user"), llm.requests[2].map(::wireRole),
            "the failed step's exchange stays in the conversation")
    }

    @Test
    fun `report takes a third answer for a check the screen cannot settle`() {
        val llm = FakeExecutor(reportCall("UNVERIFIABLE"), reportCall("UNVERIFIABLE", id = "c8"), reportCall("MAYBE"), reportCall("FAILED", id = "c10"),
            reportCall("UNVERIFIABLE", id = "c11"), reportCall("PASSED", id = "c12"))
        val session = ScenarioSession(llm, controller())
        val v = session.runStep("Verify every title is a webtoon", "[L]")
        assertTrue(!v.passed && v.unverifiable, v.toString())
        assertEquals(2, llm.requests.size, "the first UNVERIFIABLE is sent back, the second stands")

        val v2 = session.runStep("Verify \"웹툰\"", null)
        assertTrue(!v2.passed && !v2.unverifiable, v2.toString())

        val v3 = session.runStep("Verify the list is in descending order", null)
        assertTrue(v3.passed && !v3.unverifiable, v3.toString())
    }

    @Test
    fun `a verdict given in text becomes a report when asked for it`() {
        val llm = FakeExecutor(text("\"웹툰\" is present in the initial layout."), reportCall())
        val session = ScenarioSession(llm, controller())
        val v = session.runStep("Verify \"웹툰\"", "[L]")
        assertTrue(v.passed, v.reason)
        assertEquals(2, llm.requests.size)
        assertTrue(dev.gestures.isEmpty())
    }

    @Test
    fun `turn cap per step`() {
        val llm = FakeExecutor(tapCall("웹툰", "a"), tapCall("찾기", "b"), tapCall("웹툰", "c"))
        val session = ScenarioSession(llm, controller(), maxTurnsPerStep = 3)
        val v = session.runStep("loop forever", "[L]")
        assertTrue(!v.passed && "3 turns" in v.reason, v.reason)
        assertEquals(3, llm.requests.size)
    }

    @Test
    fun `criterion is withheld from the command and appended to the first tool result`() {
        val llm = FakeExecutor(tapCall("웹툰"), reportCall())
        val session = ScenarioSession(llm, controller())

        val v = session.runStep("Tap the \"웹툰\" tab", "[L]", criterion = "the \"웹툰 홈\" screen should appear")

        assertTrue(v.passed)
        val command = llm.requests[0].last()
        assertEquals("user", wireRole(command))
        assertTrue("웹툰 홈" !in command.textContent(), "criterion must not leak into the COMMAND (blind action)")
        val toolResult = lastToolResult(llm.requests[1]).output
        assertTrue("EXPECTED RESULT: the \"웹툰 홈\" screen should appear" in toolResult, toolResult)
        assertTrue("do not take extra actions" in toolResult)
        assertTrue(!toolResult.startsWith("\"") && "\\n" !in toolResult,
            "tool results reach the model as plain text, not JSON-quoted: $toolResult")
    }

    @Test
    fun `report before any action is deflected once with the criterion, then accepted`() {
        val llm = FakeExecutor(reportCall(id = "early"), reportCall(status = "FAILED", id = "again"))
        val session = ScenarioSession(llm, controller())

        val v = session.runStep("Tap the \"웹툰\" tab", "[L]", criterion = "something should appear")

        assertTrue(!v.passed, "the second (informed) report decides")
        val gate = lastToolResult(llm.requests[1]).output
        assertTrue("EXPECTED RESULT: something should appear" in gate, gate)
        assertTrue(dev.gestures.isEmpty(), "deflection must not touch the device")
    }

    @Test
    fun `missing tool argument produces an error tool result, not a crash`() {
        val llm = FakeExecutor(call("tap", """{"label":"웹툰"}""", "x"), reportCall(status = "FAILED"))
        val session = ScenarioSession(llm, controller())
        session.runStep("Tap", "[L]")
        val toolResult = lastToolResult(llm.requests[1])
        assertTrue(toolResult.isError && "tool 'tap' requires parameter 'target'" in toolResult.output, toolResult.output)
        assertTrue(dev.gestures.isEmpty())
    }

    @Test
    fun `bad tool arguments produce an error tool result, not a crash`() {
        val llm = FakeExecutor(call("tap", "not-json", "x"), reportCall(status = "FAILED"))
        val session = ScenarioSession(llm, controller())
        val v = session.runStep("Tap", "[L]")
        assertTrue(!v.passed && "agent error" !in v.reason, v.reason)
        val toolResult = lastToolResult(llm.requests[1])
        assertTrue(toolResult.isError, "koog marks the unparsable call as an error result: ${toolResult.output}")
        assertTrue(dev.gestures.isEmpty())
    }
}
