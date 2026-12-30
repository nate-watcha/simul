package dev.nate.uiagent.device

import dev.nate.uiagent.Defaults
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.LogicalLayout
import dev.nate.uiagent.Origin
import dev.nate.uiagent.Point
import dev.nate.uiagent.ProcessFailure
import dev.nate.uiagent.Trace
import kotlin.math.abs

class DeviceController(
    private val device: Device,
    private val trace: Trace = Trace.DISABLED,
    private val settleIntervalMs: Long = 400,
    private val maxSettlePolls: Int = 7,
    private val maxScrollRounds: Int = Defaults.MAX_SCROLL_ROUNDS,
    private val listener: ActionListener? = null,
    private val app: String? = null,
    val meter: DeviceMeter = DeviceMeter(),
) {
    private var grounding: LogicalLayout? = null
    private val rolling = Rolling()
    private var settledWithNothingDoneSince: SettledFrame? = null
    private var groundedByThisTool: Grounded? = null
    private var unverifiableSentBack = false

    var replaying: Boolean = false

    var whatWasLastTapped: WhatWasTapped? = null
        private set

    val remote: RemoteController? by lazy { if (device.isTv) RemoteController(this, device) else null }

    internal val lastSeen: LogicalLayout? get() = grounding

    val volatileKeys: Set<String> get() = rolling.volatileKeys

    val currentElements: List<LogicalElement> get() = grounding?.elements ?: emptyList()

    var verdict: Verdict? = null
        private set

    data class Verdict(val status: String, val reason: String)

    sealed interface Resolution {
        data class Match(val element: LogicalElement) : Resolution
        data class Ambiguous(val candidates: List<LogicalElement>) : Resolution
        data object NotFound : Resolution
    }

    private data class Grounded(val element: LogicalElement, val among: Among?)

    fun forget() {
        grounding = null
        settledWithNothingDoneSince = null
    }

    fun forgetWhatWasTapped() {
        whatWasLastTapped = null
    }

    fun resetVerdict() {
        verdict = null
        unverifiableSentBack = false
    }

    fun fullLayout(): String {
        val layout = observeSettled()
        trace.event("observe") { it["elements"] = layout.elements.size.toString() }
        return renderFullLayout(layout.elements) + webNoteLine(layout)
    }

    fun layoutTool(): String = traced("layout") { fullLayout() }

    fun resolve(target: String): Resolution = resolve(target, orNamedInPart = true)

    fun resolveNamedInFull(target: String): Resolution = resolve(target, orNamedInPart = false)

    private fun resolve(target: String, orNamedInPart: Boolean): Resolution {
        val elements = (grounding ?: return Resolution.NotFound).elements
        val name = target.trim()

        parseSyntheticHandle(name)?.let { point ->
            return elementAtOrNear(point, elements)?.let { Resolution.Match(it) } ?: Resolution.NotFound
        }

        val namedInFull = elements.filter { it.matchesExact(name) }
        val matches = if (orNamedInPart) namedInFull.ifEmpty { elements.filter { it.matchesLoose(name) } } else namedInFull
        val clickableMatches = matches.filter { "clickable" in it.interactions }
        return when {
            matches.isEmpty() -> Resolution.NotFound
            matches.size == 1 -> Resolution.Match(matches.single())
            clickableMatches.size == 1 -> Resolution.Match(clickableMatches.single())
            else -> Resolution.Ambiguous(matches)
        }
    }

    fun sharing(resourceId: String): List<LogicalElement> =
        currentElements.filter { it.resourceId.equals(resourceId, ignoreCase = true) }

    fun tap(target: String): String = traced("tap", "target" to target) {
        when (val r = resolve(target)) {
            is Resolution.NotFound -> notFoundMsg(target)
            is Resolution.Ambiguous -> ambiguousMsg(target, r.candidates)
            is Resolution.Match -> {
                if (!replaying && isPlainText(r.element)) {
                    return@traced "ERROR: '${handleOf(r.element)}' is plain text (no interactions); tapping it does nothing."
                }
                rememberGrounded(r.element)
                val tapped = WhatWasTapped(r.element, currentElements)
                userTap(r.element)
                whatWasLastTapped = tapped
                "Tapped '${handleOf(r.element)}'.\n" + settleAndDiff("tap $target")
            }
        }
    }

    fun type(target: String, text: String): String = traced("type", "target" to target, "text" to text) {
        val field = when (val named = fieldNamed(target)) {
            is Field.Refused -> return@traced named.why
            is Field.Found -> named.element
        }
        rememberGrounded(field)
        userTap(field)
        typeInto(field, text)?.let { whyNot -> return@traced whyNot }
        putTheKeyboardDown()
        "Typed \"$text\" into '${handleOf(field)}'.\n" + settleAndDiff("type $target")
    }

    internal sealed interface Field {
        data class Found(val element: LogicalElement) : Field
        data class Refused(val why: String) : Field
    }

    internal fun fieldNamed(target: String): Field = when (val r = resolve(target)) {
        is Resolution.NotFound -> Field.Refused(notFoundMsg(target))
        is Resolution.Ambiguous -> theOneFieldAmong(r.candidates)?.let(Field::Found) ?: Field.Refused(ambiguousMsg(target, r.candidates))
        is Resolution.Match -> when {
            "focusable" in r.element.interactions -> Field.Found(r.element)
            else -> fieldOf(r.element)?.let(Field::Found) ?: Field.Refused(notAnInputFieldError(r.element))
        }
    }

    internal fun typeInto(field: LogicalElement, text: String): String? {
        pause(AFTER_FOCUS_TAP_MS)
        return try {
            val androidResourceId = field.resourceId.takeIf { field.origin == Origin.NATIVE }
            gesture { device.inputText(text, androidResourceId) }
            null
        } catch (ex: ProcessFailure) {
            val why = ex.stderr.trim().lineSequence().firstOrNull { it.isNotBlank() } ?: "input failed"
            "ERROR: could not type into '${handleOf(field)}': $why"
        }
    }

    private fun putTheKeyboardDown() {
        if (device.keyboardTakesRoomFromTheApp()) gesture { device.keyBack() }
    }

    fun scroll(scrollable: String, direction: String): String =
        traced("scroll", "scrollable" to scrollable, "direction" to direction) {
            scrollOnce(scrollable, direction)?.let { guardError -> return@traced guardError }
            "Scrolled $direction.\n" + settleAndDiff("scroll $scrollable $direction")
        }

    fun scrollToFind(scrollable: String, target: String, direction: String): String =
        traced("scrollToFind", "scrollable" to scrollable, "target" to target, "direction" to direction) {
            invalidDirectionError(direction)?.let { return@traced it }
            fun matchesOnScreen(): List<LogicalElement>? = when (val r = resolve(target)) {
                is Resolution.Match -> listOf(r.element)
                is Resolution.Ambiguous -> r.candidates
                is Resolution.NotFound -> null
            }
            fun anyInView(matches: List<LogicalElement>): Boolean {
                val box = scrollBoxOf(scrollable)
                return matches.any { !cutAtIncomingEdge(it, box, direction) }
            }
            fun found(rounds: Int, matches: List<LogicalElement>): String =
                foundMsg(if (rounds == 0) "without scrolling" else "after $rounds scroll(s) $direction", target, matches)
            fun broughtToMiddle(matches: List<LogicalElement>): List<LogicalElement> {
                centre(scrollable, direction, ::matchesOnScreen)
                return matchesOnScreen() ?: matches
            }

            var matches = matchesOnScreen()
            if (matches != null && anyInView(matches)) return@traced found(rounds = 0, broughtToMiddle(matches))
            var rounds = 0
            var endReached = false
            while (rounds < maxScrollRounds) {
                val before = currentElements
                scrollOnce(scrollable, direction)?.let { guardError -> return@traced guardError }
                val after = observeSettled()
                if (rolling.alikeApartFromWhatRolls(after.elements, before)) {
                    endReached = true
                    break
                }
                rounds++
                matches = matchesOnScreen()
                if (matches != null && anyInView(matches)) return@traced found(rounds, broughtToMiddle(matches))
            }
            matches?.let { stillCutAtTheEdge -> return@traced found(rounds, stillCutAtTheEdge) }
            val why = if (endReached) "the layout stopped changing (end reached)" else "scroll limit reached"
            "NOT_FOUND: '$target' did not appear scrolling $direction in '$scrollable' — $why. " +
                "Try a different direction or scrollable once, or report FAILED."
        }

    fun back(): String = traced("back") {
        gesture { device.keyBack() }
        "Pressed back.\n" + settleAndDiff("back")
    }

    fun waitUntil(condition: (List<LogicalElement>) -> Boolean): Boolean {
        var polls = 0
        var met = false
        while (polls < maxSettlePolls && !met) {
            pause(settleIntervalMs)
            polls++
            val now = dump(skipIdleWait = replaying)
            grounding = now
            settledWithNothingDoneSince = null
            met = condition(now.elements)
        }
        trace.event("waitUntil") {
            it["polls"] = polls.toString()
            it["met"] = met.toString()
            it["elements"] = currentElements.size.toString()
        }
        return met
    }

    fun report(status: String, reason: String): String = traced("report", "status" to status, "reason" to reason) {
        val answer = status.trim().uppercase()
        if (answer != "PASSED" && answer != "FAILED" && answer != UNVERIFIABLE) {
            return@traced "ERROR: status must be PASSED, FAILED or $UNVERIFIABLE."
        }
        val firstUnverifiableOfTheStep = answer == UNVERIFIABLE && !unverifiableSentBack
        if (firstUnverifiableOfTheStep) {
            unverifiableSentBack = true
            return@traced UNVERIFIABLE_ASK
        }
        verdict = Verdict(answer, reason)
        "Verdict recorded: $answer."
    }

    private fun dump(skipIdleWait: Boolean = false): LogicalLayout {
        val layout = meter.timed(meter::dump) { if (skipIdleWait) device.observeWithoutIdleWait() else device.observe() }
        return if (remote != null) focusedSiblingInScreenOrder(layout) else layout
    }

    private fun pause(ms: Long) = meter.timed(meter::waited) { device.sleep(ms) }

    internal fun gesture(act: () -> Unit) {
        settledWithNothingDoneSince = null
        whatWasLastTapped = null
        meter.timed(meter::gesture, act)
    }

    private fun swipe(stroke: Stroke, durationMs: Int) =
        gesture { device.swipe(stroke.x1, stroke.y1, stroke.x2, stroke.y2, durationMs) }

    internal fun observeSettled(): LogicalLayout {
        val nextActionStartsFromWhereTheFocusRests = remote != null
        val layout = if (replaying && !nextActionStartsFromWhereTheFocusRests) dumpWithoutSettling() else dumpUntilTwoAlike()
        grounding = layout
        return layout
    }

    private fun dumpWithoutSettling(): LogicalLayout {
        settledWithNothingDoneSince = null
        return dump(skipIdleWait = true)
    }

    private fun dumpUntilTwoAlike(): LogicalLayout {
        val startedAt = System.currentTimeMillis()
        val turnsThisSettle = mutableMapOf<Rolling.ScrollArea, Int>()
        val textChangesThisSettle = mutableMapOf<Rolling.TextPlace, Int>()
        val alreadySettledOn = settledWithNothingDoneSince
        settledWithNothingDoneSince = null
        var previous = alreadySettledOn?.layout ?: dump()
        var dumps = if (alreadySettledOn == null) 1 else 0
        var changedInTheLastPair = emptyList<LogicalElement>()
        var pauseBeforeNextDumpMs = alreadySettledOn?.let { (settleIntervalMs - (startedAt - it.atMs)).coerceAtLeast(0) } ?: settleIntervalMs
        repeat(maxSettlePolls) {
            pause(pauseBeforeNextDumpMs)
            pauseBeforeNextDumpMs = settleIntervalMs
            val next = dump()
            dumps++
            if (!rolling.alikeApartFromWhatRolls(previous.elements, next.elements)) learnWhatRolls(previous, next, turnsThisSettle, textChangesThisSettle)
            if (rolling.alikeApartFromWhatRolls(previous.elements, next.elements)) {
                traceSettle(dumps, startedAt, settled = true)
                settledWithNothingDoneSince = SettledFrame(next, atMs = System.currentTimeMillis())
                return next
            }
            changedInTheLastPair = rolling.changedApartFromWhatRolls(previous.elements, next.elements)
            previous = next
        }
        val stillChanging = changedInTheLastPair.map(::handleOf).distinct().take(STILL_CHANGING_NAMED)
        meter.unsettled(stillChanging)
        traceSettle(dumps, startedAt, settled = false, stillChanging)
        return previous
    }

    private fun learnWhatRolls(
        previous: LogicalLayout,
        next: LogicalLayout,
        turnsThisSettle: MutableMap<Rolling.ScrollArea, Int>,
        textChangesThisSettle: MutableMap<Rolling.TextPlace, Int>,
    ) {
        val churn = computeDiff(previous.elements, next.elements)
        val keysChangedBetweenTheTwoFrames = (churn.added + churn.removed + churn.changed).map(::diffKey).toSet()
        keysChangedBetweenTheTwoFrames.forEach(rolling::changedByItself)
        val webRerendersLookLikeTurns = previous.hasWeb || next.hasWeb
        if (webRerendersLookLikeTurns) return
        Rolling.areasTurnedOver(previous.elements, next.elements).forEach { area ->
            val turns = turnsThisSettle.merge(area, 1, Int::plus)
            if (turns == TURNS_IN_ONE_SETTLE_UNTIL_ROLLING && rolling.keepsTurning(area)) trace.event("rolling") {
                it["area"] = area.key
                it["bounds"] = area.bounds.run { "$x0,$y0,$x1,$y1" }
            }
        }
        rolling.textsChangedInPlaceOutsideTurningAreas(previous.elements, next.elements).forEach { (place, nowReads) ->
            val sameAsEarlierThisSettle = textChangesThisSettle.keys.firstOrNull { it.isWhere(place) } ?: place
            val changes = textChangesThisSettle.merge(sameAsEarlierThisSettle, 1, Int::plus)
            if (changes == TEXT_CHANGES_IN_ONE_SETTLE_UNTIL_LEFT_OUT && rolling.textKeepsChangingAt(place)) trace.event("changingText") {
                it["reads"] = nowReads
                it["bounds"] = place.bounds.run { "$x0,$y0,$x1,$y1" }
            }
        }
    }

    private fun diffApartFromWhatRolls(before: LogicalLayout, after: LogicalLayout): LayoutDiff =
        rolling.withoutWhatRolls(computeDiff(before.elements, after.elements, volatileKeys), before.elements, after.elements)

    private fun traceSettle(dumps: Int, startedAt: Long, settled: Boolean, stillChanging: List<String> = emptyList()) = trace.event("settle") {
        it["dumps"] = dumps.toString()
        it["ms"] = (System.currentTimeMillis() - startedAt).toString()
        it["settled"] = settled.toString()
        if (stillChanging.isNotEmpty()) it["stillChanging"] = stillChanging.joinToString(" · ")
    }

    internal fun settleAndDiff(action: String, since: LogicalLayout? = grounding): String {
        val before = since ?: return fullLayout()
        val after = observeSettled()
        val diff = diffApartFromWhatRolls(before, after)
        val diffIsWebRerenderNoise = (before.hasWeb || after.hasWeb) && !diff.isEmpty
        if (diffIsWebRerenderNoise) {
            trace.event("webObserve") { it["action"] = action; it["elements"] = after.elements.size.toString() }
            return webObservation(after)
        }
        trace.event("diff") {
            it["action"] = action
            it["added"] = diff.added.size.toString()
            it["removed"] = diff.removed.size.toString()
            it["changed"] = diff.changed.size.toString()
        }
        return renderScreenAfter(diff, before.elements, after.elements) + webNoteLine(after)
    }

    private fun webObservation(layout: LogicalLayout): String =
        "(web content: full observation)\n" + renderFullLayout(layout.elements) + webNoteLine(layout)

    private fun webNoteLine(layout: LogicalLayout): String = layout.webNote?.let { "\nNOTE: $it" } ?: ""

    private fun elementAtOrNear(point: Point, elements: List<LogicalElement>): LogicalElement? =
        elements.firstOrNull { it.center == point }
            ?: elements.minByOrNull { it.center.squaredDistanceTo(point) }
                ?.takeIf { it.center.squaredDistanceTo(point) <= STALE_HANDLE_RADIUS_PX * STALE_HANDLE_RADIUS_PX }

    private fun resolveScrollable(scrollable: String): Resolution {
        val point = parseSyntheticHandle(scrollable.trim()) ?: return resolve(scrollable)
        val elements = grounding?.elements ?: return Resolution.NotFound
        val exactlyAtPoint = elements.filter { it.center == point }
        val meant = exactlyAtPoint.firstOrNull { it.scrolls }
            ?: exactlyAtPoint.firstOrNull()
            ?: elements.filter { it.scrolls }.minByOrNull { it.center.squaredDistanceTo(point) }
        return meant?.let { Resolution.Match(it) } ?: Resolution.NotFound
    }

    private fun scrollBoxOf(scrollable: String): LogicalElement? = (resolveScrollable(scrollable) as? Resolution.Match)?.element

    private fun ancestorsOf(e: LogicalElement): Sequence<LogicalElement> {
        val byId = currentElements.associateBy { it.id }
        return generateSequence(e.parentId?.let(byId::get)) { it.parentId?.let(byId::get) }
    }

    private fun isInside(e: LogicalElement, box: LogicalElement): Boolean = ancestorsOf(e).any { it.id == box.id }

    private fun controlHosting(e: LogicalElement): LogicalElement? = ancestorsOf(e).firstOrNull { it.isControl }

    private fun isPlainText(e: LogicalElement): Boolean = e.interactions.isEmpty() && controlHosting(e) == null

    private fun fieldOf(e: LogicalElement): LogicalElement? =
        (sequenceOf(e) + ancestorsOf(e)).firstOrNull { "editable" in it.interactions }

    private fun theOneFieldAmong(candidates: List<LogicalElement>): LogicalElement? =
        candidates.mapNotNull(::fieldOf).distinctBy { it.id }.singleOrNull()

    private fun amongOf(e: LogicalElement): Among? {
        val idCarrier = when {
            e.resourceId != null -> e
            e.interactions.isEmpty() -> controlHosting(e)
            else -> null
        }
        val resourceId = idCarrier?.resourceId ?: return null
        return Among(resourceId, sharing(resourceId).indexOfFirst { it.id == idCarrier.id })
    }

    internal fun rememberGrounded(e: LogicalElement) {
        groundedByThisTool = Grounded(e, amongOf(e))
    }

    private fun userTap(e: LogicalElement) {
        val onAnotherPackagesWindow = screenIsAnotherPackages()
        gesture {
            // Google Play's purchase sheet ignores a tap while a UiAutomation client is attached.
            if (onAnotherPackagesWindow) device.releaseAutomation()
            device.tap(e.center.x, e.center.y)
        }
    }

    private fun screenIsAnotherPackages(): Boolean {
        val packagesOnScreen = grounding?.packages.orEmpty()
        return app != null && packagesOnScreen.isNotEmpty() && app !in packagesOnScreen
    }

    private fun invalidDirectionError(direction: String): String? =
        if (direction in DIRECTIONS) null else "ERROR: invalid direction '$direction' (use up|down|left|right)."

    private fun scrollOnce(scrollable: String, direction: String): String? {
        invalidDirectionError(direction)?.let { return it }
        return when (val r = resolveScrollable(scrollable)) {
            is Resolution.NotFound -> notFoundMsg(scrollable)
            is Resolution.Ambiguous -> ambiguousMsg(scrollable, r.candidates)
            is Resolution.Match -> {
                if (!r.element.scrolls) return "ERROR: '${handleOf(r.element)}' is not scrollable."
                swipe(SwipeGeometry.scrollStroke(r.element, direction, currentElements), SwipeGeometry.SWIPE_DURATION_MS)
                null
            }
        }
    }

    private fun centre(scrollable: String, direction: String, matchesOnScreen: () -> List<LogicalElement>?) {
        val vertical = SwipeGeometry.isVertical(direction)
        repeat(CENTRE_DRAGS) {
            val box = scrollBoxOf(scrollable) ?: return
            val movable = matchesOnScreen()?.filter { isInside(it, box) } ?: return
            val target = movable.firstOrNull { !cutAtIncomingEdge(it, box, direction) } ?: movable.firstOrNull() ?: return
            val before = grounding?.elements ?: return
            val region = SwipeGeometry.region(box, vertical, before)
            val offMiddlePx = if (vertical) target.center.y - region.centerY else target.center.x - region.centerX
            val areaLength = if (vertical) region.height else region.width
            val shortOfMiddle = if (SwipeGeometry.fingerTravelsTowardOrigin(direction)) offMiddlePx > 0 else offMiddlePx < 0
            val nearMiddle = abs(offMiddlePx) <= areaLength / CENTRE_SLACK_FRACTION
            // Dragging back the other way would close a bottom sheet or start a pull-to-refresh.
            if (!shortOfMiddle || nearMiddle) return
            swipe(SwipeGeometry.dragStroke(region, vertical, towardOriginPx = offMiddlePx), SwipeGeometry.dragDurationMs(offMiddlePx))
            val after = observeSettled()
            trace.event("centre") { it["off"] = offMiddlePx.toString() }
            val listEndsHere = rolling.alikeApartFromWhatRolls(after.elements, before)
            if (listEndsHere) return
        }
    }

    private fun cutAtIncomingEdge(e: LogicalElement, box: LogicalElement?, direction: String): Boolean {
        val bounds = e.bounds ?: return false
        val boxBounds = box?.bounds ?: return false
        val isLeaf = currentElements.none { it.parentId == e.id }
        if (!isLeaf || !isInside(e, box)) return false
        // `android layout` clips bounds to the scroll container: an element ending exactly on the edge goes on beyond it.
        return when (direction) {
            "down" -> bounds.y1 >= boxBounds.y1
            "up" -> bounds.y0 <= boxBounds.y0
            "left" -> bounds.x1 >= boxBounds.x1
            "right" -> bounds.x0 <= boxBounds.x0
            else -> false
        }
    }

    private fun notFoundMsg(target: String): String {
        val webHint = if (grounding?.hasWeb == true)
            " If it is web content, it may be inside a cross-origin iframe (not observable)." else ""
        return "ERROR: no element matching '$target' on the current screen.$webHint " +
            "Use scrollToFind to search for it, or layout() to re-observe."
    }

    internal fun ambiguousMsg(target: String, candidates: List<LogicalElement>) = buildString {
        append("AMBIGUOUS: ${candidates.size} elements match '$target'. Repeat the action with one of:\n")
        appendHandles(candidates)
    }.trimEnd()

    private fun foundMsg(how: String, target: String, candidates: List<LogicalElement>) = buildString {
        append("FOUND $how")
        if (candidates.size == 1) {
            append(":\n").append(elementJson(candidates.single()))
        } else {
            append(": ${candidates.size} elements match '$target', in screen order:\n")
            appendHandles(candidates)
        }
    }.trimEnd()

    private fun StringBuilder.appendHandles(candidates: List<LogicalElement>) {
        candidates.take(MAX_LISTED_CANDIDATES).forEach {
            append("- ").append(syntheticHandle(it)).append(' ').append(elementJson(it)).append('\n')
        }
    }

    private fun notAnInputFieldError(e: LogicalElement): String = when (e.kind) {
        "label" -> "ERROR: '${handleOf(e)}' is text, not an input field, and is not inside one; " +
            "no input field with that name is on the current screen."
        else -> "ERROR: '${handleOf(e)}' is not focusable; cannot type into it."
    }

    internal fun alike(a: List<LogicalElement>, b: List<LogicalElement>): Boolean = rolling.alikeApartFromWhatRolls(a, b)

    internal fun toolCall(tool: String, args: List<Pair<String, String>>, body: () -> String): String =
        traced(tool, *args.toTypedArray(), body = body)

    private inline fun traced(tool: String, vararg args: Pair<String, String>, body: () -> String): String {
        trace.event("toolCall") { it["tool"] = tool; it["args"] = args.joinToString("|") { p -> p.second } }
        listener?.before(tool, args.toList())
        groundedByThisTool = null
        val result = body()
        trace.event("toolResult") { it["tool"] = tool; it["result"] = result.take(TRACED_RESULT_CHARS) }
        listener?.after(tool, args.toList(), groundedByThisTool?.element, result, groundedByThisTool?.among)
        return result
    }

    companion object {
        const val UNVERIFIABLE = "UNVERIFIABLE"

        const val UNVERIFIABLE_ASK = "Not recorded yet. UNVERIFIABLE is only for a fact that no text and no state on this screen carries. " +
            "A check is about what is shown now: if the values it asks about are on the screen — even only the first few items of a list — " +
            "judge those and report PASSED or FAILED. If nothing on the screen carries the fact, report UNVERIFIABLE again."

        private val DIRECTIONS = setOf("up", "down", "left", "right")
        private const val TURNS_IN_ONE_SETTLE_UNTIL_ROLLING = 2
        private const val TEXT_CHANGES_IN_ONE_SETTLE_UNTIL_LEFT_OUT = 2
        private const val STILL_CHANGING_NAMED = 3
        private const val STALE_HANDLE_RADIUS_PX = 50
        private const val AFTER_FOCUS_TAP_MS = 300L
        private const val CENTRE_DRAGS = 2
        private const val CENTRE_SLACK_FRACTION = 8
        private const val MAX_LISTED_CANDIDATES = 8
        private const val TRACED_RESULT_CHARS = 2000
    }
}

private class SettledFrame(val layout: LogicalLayout, val atMs: Long)

private val LogicalElement.scrolls: Boolean get() = "scrollable" in interactions

private val LogicalElement.isControl: Boolean get() = interactions.any { it == "clickable" || it == "checkable" }

data class Among(val resourceId: String, val nth: Int)

interface ActionListener {
    fun before(tool: String, args: List<Pair<String, String>>) {}
    fun after(tool: String, args: List<Pair<String, String>>, resolved: LogicalElement?, result: String, among: Among? = null) {}
}
