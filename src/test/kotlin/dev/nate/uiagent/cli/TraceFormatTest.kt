package dev.nate.uiagent.cli

import dev.nate.uiagent.Point
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun traceOf(vararg steps: TraceStep) = TraceFile("s", "v", null, steps.toList())

private fun roundTrip(trace: TraceFile): TraceFile = TraceJson.parse(TraceJson.render(trace))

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
        assertEquals(sample, roundTrip(sample))
    }

    @Test
    fun `what a step took away is written under its evidence as gone, and only when there is any`() {
        val folds = sample.copy(steps = listOf(TraceStep("공지를 접는다", listOf(TraceAction("back")), emptyList(), gone = listOf("본문"))))
        assertEquals(folds, roundTrip(folds))
        assertTrue(TraceJson.render(folds).contains("\"gone\": ["), TraceJson.render(folds))
        assertTrue(!TraceJson.render(sample).contains("\"gone\""))
    }

    @Test
    fun `a target's place among the elements sharing its id is written beside the id, and only when it has one`() {
        assertFalse("\"nth\"" in TraceJson.render(sample), "a target without a place writes no key — old traces read back as they were")

        val cell = TraceTarget("liked_collection_card", "문화다양성 주간", Point(172, 352), nth = 2, labelIsWhole = true)
        val t = sample.copy(steps = listOf(TraceStep("첫 번째 컬렉션 카드를 누른다", listOf(TraceAction("tap", target = cell)), emptyList())))
        val text = TraceJson.render(t)

        assertTrue(text.indexOf("\"resourceId\"") < text.indexOf("\"nth\": 2") && text.indexOf("\"nth\": 2") < text.indexOf("\"label\""))
        assertEquals(t, TraceJson.parse(text))
    }

    private fun tapOn(label: String, labelIsWhole: Boolean = false) =
        TraceAction("tap", target = TraceTarget(null, label, Point(360, 1119), labelIsWhole = labelIsWhole))

    @Test
    fun `a label the step quotes says whether it is the whole label, and one it does not quote always is`() {
        val quotedInFull = traceOf(TraceStep("시트의 \"차단\"을 누른다", listOf(tapOn("차단", labelIsWhole = true)), emptyList()))
        assertTrue("\"wholeLabel\": true" in TraceJson.render(quotedInFull))
        assertEquals(quotedInFull, roundTrip(quotedInFull))

        val quotedInPart = traceOf(TraceStep("\"개 보기\"를 누른다", listOf(tapOn("개 보기")), emptyList()))
        assertFalse("wholeLabel" in TraceJson.render(quotedInPart))
        assertEquals(quotedInPart, roundTrip(quotedInPart), "a quote recorded before traces said so is still read as a part")

        val notQuoted = traceOf(TraceStep("시트의 차단을 누른다", listOf(tapOn("차단", labelIsWhole = true)), emptyList()))
        assertFalse("wholeLabel" in TraceJson.render(notQuoted), "the element's own label is whole without a key")
        assertEquals(notQuoted, roundTrip(notQuoted))

        val recordedBeforeTracesSaidSo = traceOf(TraceStep("시트의 차단을 누른다", listOf(tapOn("차단")), emptyList()))
        assertEquals(notQuoted, roundTrip(recordedBeforeTracesSaidSo))
        assertEquals(TraceJson.render(recordedBeforeTracesSaidSo), TraceJson.render(roundTrip(recordedBeforeTracesSaidSo)), "and is written back as it was")
    }

    @Test
    fun `rendering is deterministic and diff-friendly`() {
        val rendered = TraceJson.render(sample)
        assertEquals(rendered, TraceJson.render(sample))
        assertTrue(rendered.endsWith("\n"))
        assertTrue("  \"scenario\"" in rendered, "2-space indent expected")
        fun comesBefore(key: String, laterKey: String) = rendered.indexOf("\"$key\"") < rendered.indexOf("\"$laterKey\"")
        assertTrue(comesBefore("scenario", "recordedWith"))
        assertTrue(comesBefore("recordedWith", "steps"))
        assertTrue(comesBefore("text", "actions"))
    }

    @Test
    fun `no volatile values in the trace`() {
        val rendered = TraceJson.render(sample)
        for (banned in listOf("durationMs", "\"ts\"", "timestamp", "startedAt")) {
            assertFalse(banned in rendered, "volatile field '$banned' must not be in the trace")
        }
    }

    @Test
    fun `null resourceId and lastCoords are serialized explicitly`() {
        val rendered = TraceJson.render(sample)
        assertTrue("\"resourceId\": null" in rendered)
        assertTrue("\"lastCoords\": [" in rendered)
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
        val turnedOn = StateEvidence("구독", "selected")
        val turnedOff = StateEvidence("textLike", "selected", on = false)
        val step = TraceStep("t", emptyList(), listOf("구독"), stateEvidence = listOf(turnedOn))
        assertEquals(listOf(turnedOn), roundTrip(traceOf(step)).steps[0].stateEvidence)
        assertTrue("\"off\"" !in TraceJson.render(traceOf(step)), "a state that is on is written as it was")

        val onAndOff = TraceJson.render(traceOf(step.copy(stateEvidence = listOf(turnedOn, turnedOff))))
        val statesList = onAndOff.substringAfter("\"states\"").substringBefore("\"off\"")
        val offList = onAndOff.substringAfter("\"off\"")
        assertTrue("textLike" !in statesList && "textLike" in offList, onAndOff)
        assertEquals(listOf(turnedOn, turnedOff), TraceJson.parse(onAndOff).steps[0].stateEvidence)
        assertEquals(listOf(turnedOff), roundTrip(traceOf(step.copy(stateEvidence = listOf(turnedOff)))).steps[0].stateEvidence)

        val withoutStateEvidence = TraceJson.render(traceOf(TraceStep("t", emptyList(), listOf("a"))))
        assertEquals(false, withoutStateEvidence.contains("states"))
        val traceWithoutStatesKey = TraceJson.parse(
            """{"scenario":"s","recordedWith":{"agentVersion":"v"},"steps":[
                 {"text":"t","actions":[],"evidence":{"appeared":["a"]}}]}"""
        )
        assertEquals(emptyList(), traceWithoutStatesKey.steps[0].stateEvidence)
    }

    @Test
    fun `trace display stamp round-trips and stays optional`() {
        val stamped = TraceFile("s", "0.2.0", "1.0", emptyList(), display = "720x1280@320")
        assertEquals("720x1280@320", roundTrip(stamped).display)

        val traceWithoutDisplayKey = TraceJson.parse("""{"scenario":"s","recordedWith":{"agentVersion":"v"},"steps":[]}""")
        assertNull(traceWithoutDisplayKey.display)
        assertEquals(false, TraceJson.render(traceOf()).contains("display"))
    }

    @Test
    fun `a step's section round-trips and stays optional`() {
        val inSection = traceOf(TraceStep("t", emptyList(), listOf("a"), section = "팔로우 취소"))
        assertEquals("팔로우 취소", roundTrip(inSection).steps.single().section)
        assertEquals(false, TraceJson.render(traceOf(TraceStep("t", emptyList(), listOf("a")))).contains("section"))
    }
}
