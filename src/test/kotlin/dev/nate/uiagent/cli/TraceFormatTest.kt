package dev.nate.uiagent.cli

import dev.nate.uiagent.Point
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TraceFormatTest {

    private val sample = TraceFile(
        scenario = "browse-greenbook",
        agentVersion = "0.2.0",
        appVersionName = "5.4.0",
        steps = listOf(
            TraceStep(
                text = "구독 탭에서 \"그린북\" 콘텐츠를 찾아 클릭해",
                actions = listOf(
                    TraceAction(
                        "scrollToFind",
                        args = linkedMapOf("scrollable" to "recycler_view", "target" to "그린북", "direction" to "down"),
                    ),
                    TraceAction("tap", target = TraceTarget(null, "그린북", Point(360, 815))),
                ),
                evidence = listOf("재생하기"),
            ),
            TraceStep("\"재생하기\"를 눌러", listOf(TraceAction("back")), emptyList()),
        ),
    )

    @Test
    fun `round-trips through json`() {
        assertEquals(sample, TraceJson.parse(TraceJson.render(sample)))
    }

    @Test
    fun `a target's place among the elements sharing its id is written beside the id, and only when it has one`() {
        assertFalse("\"nth\"" in TraceJson.render(sample), "a target without a place writes no key — old traces read back as they were")

        val cell = TraceTarget("liked_collection_card", "문화다양성 주간", Point(172, 352), nth = 2)
        val t = sample.copy(steps = listOf(TraceStep("첫 번째 컬렉션 카드를 누른다", listOf(TraceAction("tap", target = cell)), emptyList())))
        val text = TraceJson.render(t)

        assertTrue(text.indexOf("\"resourceId\"") < text.indexOf("\"nth\": 2") && text.indexOf("\"nth\": 2") < text.indexOf("\"label\""))
        assertEquals(t, TraceJson.parse(text))
    }

    @Test
    fun `rendering is deterministic and diff-friendly`() {
        val a = TraceJson.render(sample)
        val b = TraceJson.render(sample)
        assertEquals(a, b)
        assertTrue(a.endsWith("\n"))
        assertTrue("  \"scenario\"" in a, "2-space indent expected")
        // fixed key order: scenario < recordedWith < steps; text < actions < evidence
        assertTrue(a.indexOf("\"scenario\"") < a.indexOf("\"recordedWith\""))
        assertTrue(a.indexOf("\"recordedWith\"") < a.indexOf("\"steps\""))
        assertTrue(a.indexOf("\"text\"") < a.indexOf("\"actions\""))
    }

    @Test
    fun `no volatile values in the trace`() {
        val a = TraceJson.render(sample)
        for (banned in listOf("durationMs", "\"ts\"", "timestamp", "startedAt")) {
            assertFalse(banned in a, "volatile field '$banned' must not be in the trace")
        }
    }

    @Test
    fun `null resourceId and lastCoords are serialized explicitly`() {
        val a = TraceJson.render(sample)
        assertTrue("\"resourceId\": null" in a)
        assertTrue("\"lastCoords\": [" in a)
    }
}

class TraceAndroidCliStampTest {
    @Test
    fun `android CLI version is stamped when known and omitted otherwise`() {
        val with = TraceFile("s", AGENT_VERSION, null, emptyList(), display = "720x1280@320", androidCli = "1.0.16261425")
        val text = TraceJson.render(with)
        assertTrue("\"androidCli\": \"1.0.16261425\"" in text, text)
        assertEquals(with, TraceJson.parse(text))

        val without = TraceJson.render(TraceFile("s", AGENT_VERSION, null, emptyList()))
        assertTrue("androidCli" !in without, "absent → omitted, old traces stay byte-identical")
        assertEquals(null, TraceJson.parse(without).androidCli)
    }

    @Test
    fun `the OS the recording ran on is stamped when known and omitted otherwise`() {
        val with = TraceFile("s", AGENT_VERSION, null, emptyList(), display = "720x1280@320", androidCli = "1.1.1", os = "API 37")
        val text = TraceJson.render(with)
        assertTrue("\"androidCli\": \"1.1.1\",\n    \"os\": \"API 37\"" in text, text)
        assertEquals(with, TraceJson.parse(text))

        val without = TraceJson.render(TraceFile("s", AGENT_VERSION, null, emptyList(), androidCli = "1.1.1"))
        assertTrue("\"os\"" !in without, "a trace recorded before this stays byte-identical")
        assertEquals(null, TraceJson.parse(without).os)
    }

    @Test
    fun `state evidence round-trips through trace json and stays optional`() {
        val step = TraceStep("t", emptyList(), listOf("구독"),
            stateEvidence = listOf(StateEvidence("구독", "selected")))
        val t = TraceFile("s", "v", null, listOf(step))
        val parsed = TraceJson.parse(TraceJson.render(t))
        assertEquals(listOf(StateEvidence("구독", "selected")), parsed.steps[0].stateEvidence)
        assertTrue("\"off\"" !in TraceJson.render(t), "a state that is on is written as it was")

        // states turned off are a list of their own, so a runner from before them does not read them as on
        val both = listOf(StateEvidence("구독", "selected"), StateEvidence("textLike", "selected", on = false))
        val off = TraceJson.render(TraceFile("s", "v", null, listOf(step.copy(stateEvidence = both))))
        assertTrue("textLike" !in off.substringAfter("\"states\"").substringBefore("\"off\"") && "textLike" in off.substringAfter("\"off\""), off)
        assertEquals(both, TraceJson.parse(off).steps[0].stateEvidence)
        assertEquals(both.drop(1), TraceJson.parse(TraceJson.render(TraceFile("s", "v", null, listOf(step.copy(stateEvidence = both.drop(1)))))).steps[0].stateEvidence)

        // steps without state evidence emit no "states" field; old traces parse to empty
        val plain = TraceJson.render(TraceFile("s", "v", null, listOf(TraceStep("t", emptyList(), listOf("a")))))
        assertEquals(false, plain.contains("states"))
        val legacy = TraceJson.parse(
            """{"scenario":"s","recordedWith":{"agentVersion":"v"},"steps":[
                 {"text":"t","actions":[],"evidence":{"appeared":["a"]}}]}"""
        )
        assertEquals(emptyList(), legacy.steps[0].stateEvidence)
    }

    @Test
    fun `trace display stamp round-trips and stays optional`() {
        val stamped = TraceFile("s", "0.2.0", "1.0", emptyList(), display = "720x1280@320")
        val parsed = TraceJson.parse(TraceJson.render(stamped))
        assertEquals("720x1280@320", parsed.display)

        // pre-display traces keep parsing, and rendering without a stamp emits no field
        val legacy = TraceJson.parse("""{"scenario":"s","recordedWith":{"agentVersion":"v"},"steps":[]}""")
        assertNull(legacy.display)
        assertEquals(false, TraceJson.render(TraceFile("s", "v", null, emptyList())).contains("display"))
    }

    @Test
    fun `a step's section round-trips and stays optional`() {
        val t = TraceFile("s", "v", null, listOf(TraceStep("t", emptyList(), listOf("a"), section = "팔로우 취소")))
        assertEquals("팔로우 취소", TraceJson.parse(TraceJson.render(t)).steps.single().section)
        assertEquals(false, TraceJson.render(TraceFile("s", "v", null, listOf(TraceStep("t", emptyList(), listOf("a"))))).contains("section"))
    }
}
