package dev.nate.uiagent.agent

import dev.nate.uiagent.StaticDevice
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
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.LogicalLayout
import dev.nate.uiagent.Point
import dev.nate.uiagent.device.DeviceController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SessionTest {

    /** Scripted Koog executor: pops one reply per call, records every request's message list. */
    private class FakeExecutor(vararg replies: Message.Assistant) : PromptExecutor() {
        val queue = ArrayDeque(replies.toList())
        val requests = mutableListOf<List<Message>>()
        override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Message.Assistant {
            requests += prompt.messages
            return queue.removeFirst()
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

    /** Role as the OpenAI wire sees it: Koog carries tool results as user-side parts. */
    private fun kind(m: Message): String =
        if (m is Message.User && m.parts.any { it is MessagePart.Tool.Result }) "tool" else m.role.name.lowercase()

    private fun toolResults(m: Message) = m.parts.filterIsInstance<MessagePart.Tool.Result>()
    private fun lastToolResult(request: List<Message>) = toolResults(request.last { kind(it) == "tool" }).last()

    private fun screen() = LogicalLayout(listOf(
        LogicalElement(0, "웹툰", null, listOf("clickable"), emptyList(), null, Point(360, 1176), null),
        LogicalElement(1, "찾기", null, listOf("clickable"), emptyList(), null, Point(500, 1176), null),
    ))

    private fun controller(dev: StaticDevice) = DeviceController(dev, settleIntervalMs = 0).also { it.fullLayout() }

    @Test
    fun `steps share one growing conversation - later steps send the bare command`() {
        val dev = StaticDevice(screen())
        val llm = FakeExecutor(tapCall("웹툰"), reportCall(), tapCall("찾기", "c2"), reportCall(id = "c10"))
        val session = ScenarioSession(llm, controller(dev))

        val v1 = session.runStep("Tap the \"웹툰\" tab", "[LAYOUT]")
        val v2 = session.runStep("Tap the \"찾기\" tab", null)

        assertTrue(v1.passed && v2.passed)
        assertEquals(listOf("tap 360 1176", "tap 500 1176"), dev.gestures)
        assertEquals(4, llm.requests.size, "report() ends the step — no closing text turn")

        // request 1: system + first user (command + layout)
        val r1 = llm.requests[0]
        assertEquals(listOf("system", "user"), r1.map(::kind))
        assertEquals(SYSTEM_PROMPT, r1[0].textContent())
        assertTrue(r1[1].textContent().startsWith("COMMAND: ") && "INITIAL LAYOUT:\n[LAYOUT]" in r1[1].textContent())
        // request 3 (step 2 opening): FULL history (ChatMemory) + new bare command — append-only growth
        val r3 = llm.requests[2]
        assertEquals(listOf("system", "user", "assistant", "tool", "assistant", "tool", "user"), r3.map(::kind))
        assertEquals(r1[1], r3[1], "earlier messages must be identical (prefix cache)")
        assertEquals("COMMAND: Tap the \"찾기\" tab", r3.last().textContent())
        // tool result answers the right call id
        assertEquals("c1", toolResults(r3[3]).single().id)
    }

    @Test
    fun `app context and account state ride on the system prompt after the fixed rules`() {
        val dev = StaticDevice(screen())
        val llm = FakeExecutor(tapCall("웹툰"), reportCall())
        val session = ScenarioSession(llm, controller(dev), appContext = "A subscription OTT app.", accountState = "guest — not signed in")
        session.runStep("Tap the \"웹툰\" tab", "[LAYOUT]")

        val system = llm.requests[0][0].textContent()
        assertTrue(system.startsWith(SYSTEM_PROMPT), "the eval-fixed rules stay a byte-identical prefix")
        assertTrue("APP UNDER TEST" in system && "A subscription OTT app." in system, system)
        assertTrue(system.endsWith("ACCOUNT STATE of this session: guest — not signed in"), system)
        assertEquals(SYSTEM_PROMPT, systemPrompt(), "no config → the bare rules")
    }

    @Test
    fun `the question whether a state holds runs under its own rules, the test rules untouched`() {
        val dev = StaticDevice(screen())
        val llm = FakeExecutor(reportCall())
        val session = ScenarioSession(llm, controller(dev), accountState = "member", preparation = true)
        // an answer is all that is asked: a report with no action before it is dispatched, not deflected
        val v = session.runStep("이 유저를 팔로우하고 있다", "[LAYOUT]")

        assertTrue(v.passed, v.reason)
        assertTrue(dev.gestures.isEmpty())
        val system = llm.requests[0][0].textContent()
        assertTrue(system.startsWith(PREPARATION_PROMPT) && system.endsWith("ACCOUNT STATE of this session: member"), system)
        assertTrue("Change nothing" in PREPARATION_PROMPT && "Change nothing" !in SYSTEM_PROMPT)
    }

    @Test
    fun `a text reply where report was due is asked for once more, and a second one fails the step with the conversation intact`() {
        val dev = StaticDevice(screen())
        val llm = FakeExecutor(text("I think I am done"), text("Still done"), reportCall())
        val session = ScenarioSession(llm, controller(dev))
        val v = session.runStep("Tap \"웹툰\"", "[L]")
        assertTrue(!v.passed && "no report()" in v.reason && "Still done" in v.reason, v.reason)
        assertEquals(listOf("system", "user", "assistant", "user"), llm.requests[1].map(::kind))
        assertEquals(NO_REPORT, llm.requests[1].last().textContent(), "asked once, in the same conversation")

        val v2 = session.runStep("Verify \"웹툰\"", null)
        assertTrue(v2.passed)
        assertEquals(listOf("system", "user", "assistant", "user", "assistant", "user"), llm.requests[2].map(::kind),
            "the failed step's exchange stays in the conversation")
    }

    @Test
    fun `report takes a third answer for a check the screen cannot settle`() {
        val dev = StaticDevice(screen())
        val llm = FakeExecutor(reportCall("UNVERIFIABLE"), reportCall("UNVERIFIABLE", id = "c8"), reportCall("MAYBE"), reportCall("FAILED", id = "c10"),
            reportCall("UNVERIFIABLE", id = "c11"), reportCall("PASSED", id = "c12"))
        val session = ScenarioSession(llm, controller(dev))
        // the first one is sent back with what it is for; given again, it stands
        val v = session.runStep("Verify every title is a webtoon", "[L]")
        assertTrue(!v.passed && v.unverifiable, v.toString())
        assertEquals(2, llm.requests.size)

        // any other word is still refused, and the model answers again
        val v2 = session.runStep("Verify \"웹툰\"", null)
        assertTrue(!v2.passed && !v2.unverifiable, v2.toString())

        // a model that was only unsure judges what is shown when asked, and that is the verdict
        val v3 = session.runStep("Verify the list is in descending order", null)
        assertTrue(v3.passed && !v3.unverifiable, v3.toString())
    }

    @Test
    fun `a verdict given in text becomes a report when asked for it`() {
        val dev = StaticDevice(screen())
        val llm = FakeExecutor(text("\"웹툰\" is present in the initial layout."), reportCall())
        val session = ScenarioSession(llm, controller(dev))
        val v = session.runStep("Verify \"웹툰\"", "[L]")
        assertTrue(v.passed, v.reason)
        assertEquals(2, llm.requests.size)
        assertTrue(dev.gestures.isEmpty())
    }

    @Test
    fun `turn cap per step`() {
        val dev = StaticDevice(screen())
        val llm = FakeExecutor(tapCall("웹툰", "a"), tapCall("찾기", "b"), tapCall("웹툰", "c"))
        val session = ScenarioSession(llm, controller(dev), maxTurnsPerStep = 3)
        val v = session.runStep("loop forever", "[L]")
        assertTrue(!v.passed && "3 turns" in v.reason, v.reason)
        assertEquals(3, llm.requests.size)
    }

    @Test
    fun `criterion is withheld from the command and appended to the first tool result`() {
        val dev = StaticDevice(screen())
        val llm = FakeExecutor(tapCall("웹툰"), reportCall())
        val session = ScenarioSession(llm, controller(dev))

        val v = session.runStep("Tap the \"웹툰\" tab", "[L]", criterion = "the \"웹툰 홈\" screen should appear")

        assertTrue(v.passed)
        val command = llm.requests[0].last()
        assertEquals("user", kind(command))
        assertTrue("웹툰 홈" !in command.textContent(), "criterion must not leak into the COMMAND (blind action)")
        val toolResult = lastToolResult(llm.requests[1]).output
        assertTrue("EXPECTED RESULT: the \"웹툰 홈\" screen should appear" in toolResult, toolResult)
        assertTrue("do not take extra actions" in toolResult)
        assertTrue(!toolResult.startsWith("\"") && "\\n" !in toolResult,
            "tool results reach the model as plain text, not JSON-quoted: $toolResult")
    }

    @Test
    fun `report before any action is deflected once with the criterion, then accepted`() {
        val dev = StaticDevice(screen())
        val llm = FakeExecutor(reportCall(id = "early"), reportCall(status = "FAILED", id = "again"))
        val session = ScenarioSession(llm, controller(dev))

        val v = session.runStep("Tap the \"웹툰\" tab", "[L]", criterion = "something should appear")

        assertTrue(!v.passed, "the second (informed) report decides")
        val gate = lastToolResult(llm.requests[1]).output
        assertTrue("EXPECTED RESULT: something should appear" in gate, gate)
        assertTrue(dev.gestures.isEmpty(), "deflection must not touch the device")
    }

    @Test
    fun `missing tool argument produces an error tool result, not a crash`() {
        val dev = StaticDevice(screen())
        val llm = FakeExecutor(call("tap", """{"label":"웹툰"}""", "x"), reportCall(status = "FAILED"))
        val session = ScenarioSession(llm, controller(dev))
        session.runStep("Tap", "[L]")
        val toolResult = lastToolResult(llm.requests[1])
        assertTrue(toolResult.isError && "tool 'tap' requires parameter 'target'" in toolResult.output, toolResult.output)
        assertTrue(dev.gestures.isEmpty())
    }

    @Test
    fun `bad tool arguments produce an error tool result, not a crash`() {
        val dev = StaticDevice(screen())
        val llm = FakeExecutor(call("tap", "not-json", "x"), reportCall(status = "FAILED"))
        val session = ScenarioSession(llm, controller(dev))
        val v = session.runStep("Tap", "[L]")
        assertTrue(!v.passed && "agent error" !in v.reason, v.reason)
        val toolResult = lastToolResult(llm.requests[1])
        assertTrue(toolResult.isError, "koog marks the unparsable call as an error result: ${toolResult.output}")
        assertTrue(dev.gestures.isEmpty())
    }
}
