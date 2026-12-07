package dev.nate.uiagent.device

import dev.nate.uiagent.Defaults
import dev.nate.uiagent.Origin
import dev.nate.uiagent.ProcessFailure
import dev.nate.uiagent.Trace
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.LogicalLayout
import kotlin.math.abs

/**
 * The harness core. Owns the grounding map (label -> element -> coordinates), executes
 * gestures through [Device], and answers every action with the LAYOUT DIFF it caused — the
 * tool result IS the verification data.
 *
 * Guards live here, not in the prompt: unknown labels return errors without acting,
 * ambiguous labels return candidates without acting, scroll rounds are capped.
 */
class DeviceController(
    private val device: Device,
    private val trace: Trace = Trace.DISABLED,
    private val settleIntervalMs: Long = 400,
    private val maxSettlePolls: Int = 7,
    private val maxScrollRounds: Int = Defaults.SCROLL_LIMIT,
    private val listener: ActionListener? = null,
    /** Package of the app under test; null = unknown (every screen then counts as the app's). */
    private val app: String? = null,
    /** Where the device time of this controller's run is accounted (see [DeviceCost]). */
    val meter: DeviceMeter = DeviceMeter(),
) {
    private var grounding: LogicalLayout? = null

    /** One observation, timed: [fast] is the dump without the CLI's idle wait ([Device.observeFast]). */
    private fun dump(fast: Boolean = false): LogicalLayout =
        meter.timed(meter::dump) { if (fast) device.observeFast() else device.observe() }

    private fun pause(ms: Long) = meter.timed(meter::waited) { device.sleep(ms) }

    private fun gesture(act: () -> Unit) = meter.timed(meter::gesture, act)

    /**
     * Single-dump observations: skip the "two identical consecutive observations" settle
     * confirmation, saving one ~1s `android layout` per action. Only the replay happy path
     * turns this on — an observation may then catch a mid-transition frame, so replay polls
     * with [waitUntil] for the screen it expects (target groundable, evidence present) before
     * declaring a failure. LLM mode keeps full stabilization (diff quality depends on it).
     */
    var fastObserve: Boolean = false

    /** Keys seen changing on their own during settle polling, and how often. ≥2 = volatile. */
    private val churnCounts = mutableMapOf<String, Int>()
    val volatileKeys: Set<String> get() = churnCounts.filterValues { it >= 2 }.keys

    /** Elements of the last observation — the harness-side view of the current screen. */
    val currentElements: List<LogicalElement> get() = grounding?.elements ?: emptyList()

    var verdict: Verdict? = null
        private set

    /**
     * Drop the grounding: the app was started over (a scenario's next section), so the last observation
     * is of a screen that is gone and the next step has to look first.
     */
    fun forget() {
        grounding = null
    }

    /** Clear the verdict so the same controller can execute another isolated step. */
    fun resetVerdict() {
        verdict = null
        unverifiableAsked = false
    }

    /** Whether this step's first UNVERIFIABLE was already sent back ([report]). */
    private var unverifiableAsked = false

    data class Verdict(val status: String, val reason: String)

    // ---------------------------------------------------------------- observation

    /** Full model-facing layout; also (re)establishes the grounding map. */
    fun fullLayout(): String {
        val l = stabilize()
        grounding = l
        trace.event("observe") { it["elements"] = l.elements.size.toString() }
        return renderFullLayout(l.elements) + noteSuffix(l)
    }

    /** Web-channel annotation (e.g. "WebView present but not inspectable") for tool results. */
    private fun noteSuffix(l: LogicalLayout): String = l.webNote?.let { "\nNOTE: $it" } ?: ""

    /**
     * Poll until two consecutive observations look identical (screen settled), up to
     * [maxSettlePolls]. Keys that keep changing between polls with no action in between are
     * auto-changing content (carousels) and get suppressed from future diffs.
     */
    private fun stabilize(): LogicalLayout {
        if (fastObserve) return dump(fast = true)
        val t0 = System.currentTimeMillis()
        var prev = dump()
        repeat(maxSettlePolls) { poll ->
            pause(settleIntervalMs)
            val next = dump()
            if (signature(next.elements) == signature(prev.elements)) return next.also { settled(poll + 2, t0, true) }
            val churn = computeDiff(prev.elements, next.elements)
            (churn.added + churn.removed + churn.changed).forEach { e ->
                churnCounts.merge(diffKey(e), 1, Int::plus)
            }
            prev = next
        }
        // the frame handed on is one of a screen still changing — and the loop cost every poll it had
        meter.unsettled()
        settled(maxSettlePolls + 1, t0, false)
        return prev
    }

    private fun settled(dumps: Int, t0: Long, settled: Boolean) = trace.event("settle") {
        it["dumps"] = dumps.toString()
        it["ms"] = (System.currentTimeMillis() - t0).toString()
        it["settled"] = settled.toString()
    }

    /** Settle after an action, diff against the previous grounding, advance the grounding. */
    private fun settleAndDiff(action: String): String {
        val before = grounding ?: return fullLayout()
        val after = stabilize()
        grounding = after
        val diff = computeDiff(before.elements, after.elements, volatileKeys)
        // SPA re-renders churn identity-less elements, so diffs on web-merged observations are
        // noise; return the full merged observation instead. An empty diff is not
        // noise though: it is the NO CHANGE sentinel the prompt rules key on (a tap on a page
        // title went unanswered and the model never learned it was a no-op, 실측 결제 페이지).
        if ((before.hasWeb || after.hasWeb) && !diff.isEmpty) {
            trace.event("webObserve") { it["action"] = action; it["elements"] = after.elements.size.toString() }
            return "(web content: full observation)\n" + renderFullLayout(after.elements) + noteSuffix(after)
        }
        val rendered = renderDiff(diff)
        trace.event("diff") {
            it["action"] = action
            it["added"] = diff.added.size.toString()
            it["removed"] = diff.removed.size.toString()
            it["changed"] = diff.changed.size.toString()
        }
        return rendered + noteSuffix(after)
    }

    // ---------------------------------------------------------------- resolution

    sealed interface Resolution {
        data class Match(val element: LogicalElement) : Resolution
        data class Ambiguous(val candidates: List<LogicalElement>) : Resolution
        data object NotFound : Resolution
    }

    /** Resolve a model-provided handle against the current grounding map. */
    fun resolve(target: String): Resolution {
        val elements = (grounding ?: return Resolution.NotFound).elements
        val t = target.trim()

        parseSyntheticHandle(t)?.let { p ->
            elements.firstOrNull { it.center == p }?.let { return Resolution.Match(it) }
            // handle from a stale observation: accept the nearest element within a small radius
            elements.minByOrNull { it.center.dist2(p) }
                ?.takeIf { it.center.dist2(p) <= 50 * 50 }
                ?.let { return Resolution.Match(it) }
            return Resolution.NotFound
        }

        val matches = elements.filter { it.matchesExact(t) }.ifEmpty { elements.filter { it.matchesLoose(t) } }
        return when {
            matches.isEmpty() -> Resolution.NotFound
            matches.size == 1 -> Resolution.Match(matches[0])
            // duplicate labels: a single clickable among them is the intended target
            matches.count { "clickable" in it.interactions } == 1 ->
                Resolution.Match(matches.first { "clickable" in it.interactions })
            else -> Resolution.Ambiguous(matches)
        }
    }

    /** The card a tap on [e] lands on when [e] is no control itself: its nearest clickable or checkable ancestor. */
    private fun hostOf(e: LogicalElement, all: List<LogicalElement>): LogicalElement? {
        val byId = all.associateBy { it.id }
        return generateSequence(e.parentId?.let(byId::get)) { it.parentId?.let(byId::get) }
            .firstOrNull { p -> p.interactions.any { it == "clickable" || it == "checkable" } }
    }

    private fun notFoundMsg(target: String): String {
        val webHint = if (grounding?.hasWeb == true)
            " If it is web content, it may be inside a cross-origin iframe (not observable)." else ""
        return "ERROR: no element matching '$target' on the current screen.$webHint " +
            "Use scrollToFind to search for it, or layout() to re-observe."
    }

    private fun ambiguousMsg(target: String, candidates: List<LogicalElement>) = buildString {
        append("AMBIGUOUS: ${candidates.size} elements match '$target'. Repeat the action with one of:\n")
        candidates.take(8).forEach { append("- ").append(syntheticHandle(it)).append(' ').append(elementJson(it)).append('\n') }
    }.trimEnd()

    /**
     * scrollToFind result when several elements match. A search is complete once the target is on
     * screen, so this is FOUND, not AMBIGUOUS: the tap-oriented "Repeat the action with one of" wording
     * read as an instruction to tap a handle and made find-only steps overreach (실측, 패키지 셀 2개).
     */
    private fun foundMsg(how: String, target: String, candidates: List<LogicalElement>) = buildString {
        append("FOUND $how")
        if (candidates.size == 1) {
            append(":\n").append(elementJson(candidates.single()))
        } else {
            append(": ${candidates.size} elements match '$target', in screen order:\n")
            candidates.take(8).forEach { append("- ").append(syntheticHandle(it)).append(' ').append(elementJson(it)).append('\n') }
        }
    }.trimEnd()

    // ---------------------------------------------------------------- actions

    fun tap(target: String): String = traced("tap", "target" to target) {
        when (val r = resolve(target)) {
            is Resolution.NotFound -> notFoundMsg(target)
            is Resolution.Ambiguous -> ambiguousMsg(target, r.candidates)
            is Resolution.Match -> {
                if (!fastObserve) plainTextGuard(r.element)?.let { return@traced it }
                lastResolved = r.element
                lastAmong = amongOf(r.element)
                userTap(r.element)
                "Tapped '${handleOf(r.element)}'.\n" + settleAndDiff("tap $target")
            }
        }
    }

    /**
     * A tap on a window of another package than the app under test (Google Play's purchase
     * sheet, a system dialog) is injected with no automation client attached
     * ([Device.releaseAutomation]): Play drops its "Subscribe" tap while the `android layout`
     * server holds a UiAutomation connection — the same `input tap` lands once the server is
     * stopped (실측 2026-10-19, kloud billing-subscribe-declined; other taps on that sheet were
     * fine). In-app taps keep the server warm; a foreign tap costs the next dump its restart.
     */
    private fun userTap(e: LogicalElement) {
        val pkgs = grounding?.packages
        gesture {
            if (app != null && pkgs != null && pkgs.isNotEmpty() && app !in pkgs) device.releaseAutomation()
            device.tap(e.center.x, e.center.y)
        }
    }

    /**
     * Plain text is not a control. A text with no interactions and no clickable/checkable ancestor
     * (a page title, a heading, a price) is refused without acting — the model otherwise taps
     * whatever label shares a word with the command, gets NO CHANGE, and tries the next one
     * (실측: 결제 페이지, 5회 연속). A text nested in a clickable card or
     * button is fine: the tap lands on its host. Replay (fastObserve) skips the guard and
     * reproduces whatever worked when it was recorded.
     */
    private fun plainTextGuard(e: LogicalElement): String? {
        if (e.interactions.isNotEmpty()) return null
        val all = grounding?.elements ?: return null
        val byId = all.associateBy { it.id }
        var p = e.parentId?.let(byId::get)
        while (p != null) {
            if (p.interactions.any { it == "clickable" || it == "checkable" }) return null
            p = p.parentId?.let(byId::get)
        }
        // The fact alone. What to do next (scroll, another element, FAILED) is the model's call
        // under the prompt rules; a harness-side "scroll down" nudge was tried and dropped — it
        // reads as an instruction on every screen, including ones where the control is simply
        // named differently.
        return "ERROR: '${handleOf(e)}' is plain text (no interactions); tapping it does nothing."
    }

    /**
     * Tap the field, then set its text through the device ([Device.inputText]) — the tap gives it
     * focus and is the fallback target when the field has no resource-id. A refused input
     * (not editable, gone before the set) is a tool error the model sees, not a crashed step.
     *
     * A field is named by its accessible name, and that name is not always on the editable node:
     * a Compose text field holding a value is labelled by the value, and its contentDescription
     * is a text node inside it — beside the heading above the field, which carries the same word
     * (실측 2026-11-12, stone 프로필 수정 "링크": two labels matched, neither takes input). So a
     * name that lands on text goes to the field that text sits in, and of several elements
     * sharing the name the one field is the target. An empty field needs none of this: the
     * adapter gives it the name.
     */
    fun type(target: String, text: String): String = traced("type", "target" to target, "text" to text) {
        val field = when (val r = resolve(target)) {
            is Resolution.NotFound -> return@traced notFoundMsg(target)
            is Resolution.Ambiguous -> r.candidates.mapNotNull(::fieldOf).distinctBy { it.id }.singleOrNull()
                ?: return@traced ambiguousMsg(target, r.candidates)
            is Resolution.Match -> when {
                "focusable" in r.element.interactions -> r.element
                else -> fieldOf(r.element) ?: return@traced when (r.element.kind) {
                    // the fact alone, as in [plainTextGuard]: where the field is is the model's call
                    "label" -> "ERROR: '${handleOf(r.element)}' is text, not an input field, and is not inside one; " +
                        "no input field with that name is on the current screen."
                    else -> "ERROR: '${handleOf(r.element)}' is not focusable; cannot type into it."
                }
            }
        }
        lastResolved = field
        lastAmong = amongOf(field)
        userTap(field)
        pause(300)
        try {
            gesture { device.inputText(text, field.resourceId.takeIf { field.origin == Origin.NATIVE }) }
        } catch (ex: ProcessFailure) {
            val why = ex.stderr.trim().lineSequence().firstOrNull { it.isNotBlank() } ?: "input failed"
            return@traced "ERROR: could not type into '${handleOf(field)}': $why"
        }
        "Typed \"$text\" into '${handleOf(field)}'.\n" + settleAndDiff("type $target")
    }

    /** The editable [e] is, or the nearest one it sits inside; null when it is neither. */
    private fun fieldOf(e: LogicalElement): LogicalElement? {
        val byId = grounding?.elements.orEmpty().associateBy { it.id }
        var at: LogicalElement? = e
        while (at != null) {
            if ("editable" in at.interactions) return at
            at = at.parentId?.let(byId::get)
        }
        return null
    }

    fun scroll(scrollable: String, direction: String): String =
        traced("scroll", "scrollable" to scrollable, "direction" to direction) {
        scrollOnce(scrollable, direction)?.let { return@traced it } // guard error
        "Scrolled $direction.\n" + settleAndDiff("scroll $scrollable $direction")
    }

    /**
     * A scroll container is handed over by its centre (`@x360y684`), and a container moves: a
     * collapsing header leaves the tab content taller on one run than on another, so the centre
     * a recording wrote is nowhere near any element on replay (실측 2026-11-12, stone 나의 왓챠 활동
     * 탭 빈 계정: recorded at 684 with the header collapsed, 988 on replay, 50px radius, replay
     * broken at the first scroll). What the handle meant is "the scrollable here", so unless
     * an element sits exactly at the point the nearest scrollable is the container — a named
     * target resolves as before.
     *
     * Nearest among the scrollables, not among everything: a header a few pixels from the point
     * was taken for the container when the container itself had moved a few pixels more (실측
     * 2026-11-27, stone 타인 프로필 홈: recorded at y831, the container at 821 and the "취향분석
     * 전체 보기" row at 828 on replay — "is not scrollable", no swipe; at 813 and 811 it passed).
     * The element exactly at the point is still the one meant — a handle the model read off this
     * very screen — and is told so when it does not scroll.
     */
    private fun resolveScrollable(scrollable: String): Resolution {
        val p = parseSyntheticHandle(scrollable.trim()) ?: return resolve(scrollable)
        val elements = grounding?.elements ?: return Resolution.NotFound
        val here = elements.filter { it.center == p }
        (here.firstOrNull { "scrollable" in it.interactions } ?: here.firstOrNull())?.let { return Resolution.Match(it) }
        return elements.filter { "scrollable" in it.interactions }
            .minByOrNull { it.center.dist2(p) }
            ?.let { Resolution.Match(it) } ?: Resolution.NotFound
    }

    /** Perform one scroll gesture. Returns an error message, or null on success. */
    private fun scrollOnce(scrollable: String, direction: String): String? {
        if (direction !in setOf("up", "down", "left", "right"))
            return "ERROR: invalid direction '$direction' (use up|down|left|right)."
        return when (val r = resolveScrollable(scrollable)) {
            is Resolution.NotFound -> notFoundMsg(scrollable)
            is Resolution.Ambiguous -> ambiguousMsg(scrollable, r.candidates)
            is Resolution.Match -> {
                if ("scrollable" !in r.element.interactions)
                    return "ERROR: '${handleOf(r.element)}' is not scrollable."
                val all = grounding?.elements ?: emptyList()
                val c = SwipeGeometry.swipeCoords(r.element, direction, all)
                gesture { device.swipe(c[0], c[1], c[2], c[3], SwipeGeometry.SWIPE_DURATION_MS) }
                null
            }
        }
    }

    /**
     * Scroll until [target] is on screen. An element the scroll container still cuts at the edge
     * the scroll brings content in from is not there yet: a dump clips bounds to the container,
     * so one that ends exactly on that edge is partly below (beside) the fold, and what belongs
     * with it is wholly out of view — the heading of a text field showing 15px at the bottom,
     * the field under it not on screen, answered "FOUND without scrolling" and the type that
     * followed had nothing to type into (실측 2026-11-12, stone 프로필 수정 "링크"). When the
     * container cannot scroll further, the cut element is all there is and it is found.
     *
     * A found target is then brought on to the middle of the scroll area ([centre]), so that what
     * the next step acts on — the target, or what sits under it — is on screen too.
     */
    fun scrollToFind(scrollable: String, target: String, direction: String): String =
        traced("scrollToFind", "scrollable" to scrollable, "target" to target, "direction" to direction) {
            fun seen(): List<LogicalElement>? = when (val r = resolve(target)) {
                is Resolution.Match -> listOf(r.element)
                is Resolution.Ambiguous -> r.candidates
                is Resolution.NotFound -> null
            }
            fun inView(found: List<LogicalElement>): Boolean {
                val box = boxOf(scrollable)
                return found.any { !cutOff(it, box, direction) }
            }
            fun after(rounds: Int) = if (rounds == 0) "without scrolling" else "after $rounds scroll(s) $direction"

            /** [found] brought to the middle, as it is on screen now. */
            fun settled(found: List<LogicalElement>): List<LogicalElement> {
                centre(scrollable, direction, ::seen)
                return seen() ?: found
            }

            var found = seen()
            if (found != null && inView(found)) return@traced foundMsg(after(0), target, settled(found))
            var rounds = 0
            var stalled = false
            while (rounds < maxScrollRounds) {
                val before = grounding?.elements ?: emptyList()
                scrollOnce(scrollable, direction)?.let { return@traced it } // guard error
                val after = stabilize()
                grounding = after
                if (signature(after.elements) == signature(before)) {
                    stalled = true
                    break
                }
                rounds++
                found = seen()
                if (found != null && inView(found)) return@traced foundMsg(after(rounds), target, settled(found))
            }
            found?.let { return@traced foundMsg(after(rounds), target, it) }
            val why = if (stalled) "the layout stopped changing (end reached)" else "scroll limit reached"
            "NOT_FOUND: '$target' did not appear scrolling $direction in '$scrollable' — $why. " +
                "Try a different direction or scrollable once, or report FAILED."
        }

    private fun boxOf(scrollable: String): LogicalElement? = (resolveScrollable(scrollable) as? Resolution.Match)?.element

    /** Is [e] inside the scroll container [box] — does scrolling [box] move it? */
    private fun inside(e: LogicalElement, box: LogicalElement): Boolean {
        val byId = grounding?.elements.orEmpty().associateBy { it.id }
        return generateSequence(e.parentId?.let(byId::get)) { it.parentId?.let(byId::get) }.any { it.id == box.id }
    }

    /**
     * Drag the scroll area until [target] sits in its middle. A search ends the moment the
     * target clears the edge, and that is where the next step found it: at the bottom with the
     * row it heads still below the fold, or under a bar pinned over the top — the dump clips an
     * element to its scroll container and knows nothing of what is drawn over it, so a tap went
     * to the bar. Scenarios worked around it by searching for the *next* row to push the one they
     * wanted into view (stone 나의 왓챠, 2026-11: 19 of 35 searches before a tap looked for
     * something other than what was tapped). The middle is the one place a row has room on both
     * sides and no bar reaches.
     *
     * The drag is slow enough to end without a fling ([SwipeGeometry.DRAG_PX_PER_SEC]: within
     * 10px of the distance asked, emulator 2026-11-27), so one is enough; a second covers a
     * list that grew under the first. A target already near the middle is left where it is, as
     * is one the area cannot move there (the list ends first). Of several matches ([seen]) the
     * first inside the area is the one: a tab chip of the same name pinned above the list does
     * not move, the heading in the list does.
     *
     * The drag only carries on the way the search was going — a target that is already past the
     * middle is not pulled back. Pulling a list down that is at its top is another gesture
     * altogether: it closed the bottom sheet the list was in (stone 필터 시트, emulator
     * 2026-11-27), and it is how a pull-to-refresh starts.
     */
    private fun centre(scrollable: String, direction: String, seen: () -> List<LogicalElement>?) {
        val vertical = direction == "up" || direction == "down"
        repeat(CENTRE_DRAGS) {
            val box = boxOf(scrollable) ?: return
            val movable = seen()?.filter { inside(it, box) } ?: return
            val e = movable.firstOrNull { !cutOff(it, box, direction) } ?: movable.firstOrNull() ?: return
            val before = grounding?.elements ?: return
            val region = SwipeGeometry.region(box, vertical, before)
            val off = if (vertical) e.center.y - region.centerY else e.center.x - region.centerX
            val onward = if (direction == "down" || direction == "left") off > 0 else off < 0
            if (!onward || abs(off) <= (if (vertical) region.height else region.width) / CENTRE_SLACK) return
            val c = SwipeGeometry.dragCoords(region, vertical, off)
            gesture { device.swipe(c[0], c[1], c[2], c[3], SwipeGeometry.dragDurationMs(off)) }
            val after = stabilize()
            grounding = after
            trace.event("centre") { it["off"] = off.toString() }
            if (signature(after.elements) == signature(before)) return // the list ends here
        }
    }

    /**
     * Is [e] cut by the edge of the scroll container [box] that scrolling [direction] brings
     * content in from? Only an element inside [box] with nothing nested in it: a card or a
     * pager that fills the container reaches its edge without being cut.
     */
    private fun cutOff(e: LogicalElement, box: LogicalElement?, direction: String): Boolean {
        val b = e.bounds ?: return false
        val s = box?.bounds ?: return false
        val all = grounding?.elements.orEmpty()
        if (all.any { it.parentId == e.id }) return false
        if (!inside(e, box)) return false
        return when (direction) {
            "down" -> b.y1 >= s.y1
            "up" -> b.y0 <= s.y0
            "left" -> b.x1 >= s.x1   // "left" reveals what is to the right
            "right" -> b.x0 <= s.x0
            else -> false
        }
    }

    fun back(): String = traced("back") {
        gesture { device.keyBack() }
        "Pressed back.\n" + settleAndDiff("back")
    }

    fun waitForChange(): String = traced("waitForChange") {
        val before = grounding ?: return@traced fullLayout()
        for (i in 1..maxSettlePolls) {
            pause(settleIntervalMs)
            val now = dump()
            if (signature(now.elements) != signature(before.elements)) {
                val settled = stabilize()
                grounding = settled
                if (before.hasWeb || settled.hasWeb) {
                    return@traced "(web content: full observation)\n" +
                        renderFullLayout(settled.elements) + noteSuffix(settled)
                }
                val diff = computeDiff(before.elements, settled.elements, volatileKeys)
                return@traced renderDiff(diff) + noteSuffix(settled)
            }
        }
        "NO CHANGE — the screen did not change while waiting."
    }

    /**
     * Re-observe (single dumps, [settleIntervalMs] apart, at most [maxSettlePolls]) until
     * [condition] holds on the current screen, advancing the grounding with every poll. The
     * replay wait: replay knows what the next screen must contain (the target to ground, the
     * step's evidence), so it continues on the first frame that has it instead of paying for
     * a "two identical frames" settle — and a slow load that never settles within the dump's
     * own idle window still passes as soon as the content lands. Returns whether the condition
     * held before the budget ran out; the grounding is the last frame either way.
     */
    fun waitUntil(condition: (List<LogicalElement>) -> Boolean): Boolean {
        var polls = 0
        var met = false
        while (polls < maxSettlePolls && !met) {
            pause(settleIntervalMs)
            polls++
            val now = dump(fast = fastObserve)
            grounding = now
            met = condition(now.elements)
        }
        trace.event("waitUntil") {
            it["polls"] = polls.toString()
            it["met"] = met.toString()
            it["elements"] = (grounding?.elements?.size ?: 0).toString()
        }
        return met
    }

    /** The layout() tool: same as [fullLayout] but recorded as a tool call in the trace. */
    fun layoutTool(): String = traced("layout") { fullLayout() }

    fun report(status: String, reason: String): String = traced("report", "status" to status, "reason" to reason) {
        val s = status.trim().uppercase()
        if (s != "PASSED" && s != "FAILED" && s != UNVERIFIABLE)
            return@traced "ERROR: status must be PASSED, FAILED or $UNVERIFIABLE."
        // The third answer is taken the second time it is given. Once it exists a model that is merely unsure reaches
        // for it — stone's `화면에 보이는 작품이 내 별점이 높은 것부터 놓였는지 확인한다` came back UNVERIFIABLE "4.0, 3.5,
        // 3.5 is descending, but the whole list cannot be confirmed", eight judgments of ten, whatever the rules said —
        // so the first one is answered with what it is for, where the model reads it: right after its own call.
        if (s == UNVERIFIABLE && !unverifiableAsked) {
            unverifiableAsked = true
            return@traced UNVERIFIABLE_ASK
        }
        verdict = Verdict(s, reason)
        "Verdict recorded: $s."
    }

    companion object {
        /**
         * The third answer of report(): the step asks what the screen does not say (whether a title is a film), so
         * neither PASSED nor FAILED would be about the app. It is the scenario that has to change.
         */
        const val UNVERIFIABLE = "UNVERIFIABLE"

        /** What the first UNVERIFIABLE of a step is answered with, instead of being recorded. */
        const val UNVERIFIABLE_ASK = "Not recorded yet. UNVERIFIABLE is only for a fact that no text and no state on this screen carries. " +
            "A check is about what is shown now: if the values it asks about are on the screen — even only the first few items of a list — " +
            "judge those and report PASSED or FAILED. If nothing on the screen carries the fact, report UNVERIFIABLE again."

        /** Drags [centre] spends on one target. */
        private const val CENTRE_DRAGS = 2
        /** A target within this fraction (1/n) of the scroll area's size from its middle is in the middle. */
        private const val CENTRE_SLACK = 8
    }

    // ---------------------------------------------------------------- plumbing

    /** Set by tap/type when resolution succeeds, so the listener sees what was grounded. */
    private var lastResolved: LogicalElement? = null

    private inline fun traced(tool: String, vararg args: Pair<String, String>, body: () -> String): String {
        trace.event("toolCall") { it["tool"] = tool; it["args"] = args.joinToString("|") { p -> p.second } }
        listener?.before(tool, args.toList())
        lastResolved = null
        lastAmong = null
        val result = body()
        trace.event("toolResult") { it["tool"] = tool; it["result"] = result.take(2000) }
        listener?.after(tool, args.toList(), lastResolved, result, lastAmong)
        return result
    }

    private var lastAmong: Among? = null

    /**
     * The id a tap on [e] answers to and which of the elements carrying it that one is, on the screen
     * the tap was grounded against: [e]'s own id, or — for text with no interactions, whose tap lands
     * on the card it sits in ([plainTextGuard]) — that card's. Null when neither has an id.
     */
    private fun amongOf(e: LogicalElement): Among? {
        val all = grounding?.elements ?: return null
        val carrier = when {
            e.resourceId != null -> e
            e.interactions.isNotEmpty() -> return null
            else -> hostOf(e, all)?.takeIf { it.resourceId != null } ?: return null
        }
        return Among(carrier.resourceId!!, sharing(carrier.resourceId).indexOfFirst { it.id == carrier.id })
    }

    /** The elements on screen carrying [resourceId], in screen order — what [Among.nth] counts. */
    fun sharing(resourceId: String): List<LogicalElement> =
        currentElements.filter { it.resourceId.equals(resourceId, ignoreCase = true) }
}

/**
 * Where a tapped element stands among its kind: the [resourceId] the tap answers to and which of
 * the elements on screen carrying it this was, in screen order (0 = the first). The cells of a list
 * share one id, so this — not what a cell shows — is what says which one was tapped.
 */
data class Among(val resourceId: String, val nth: Int)

/**
 * Harness-side observer of tool executions (record & replay, screenshots). Sees every tool
 * call the controller executes with its structured args; [after] additionally gets the element
 * that tap/type grounded to (null for other tools, guard errors, and ambiguity) and where it stood
 * [among] the elements sharing its id on the screen it was grounded against.
 */
interface ActionListener {
    fun before(tool: String, args: List<Pair<String, String>>) {}
    fun after(tool: String, args: List<Pair<String, String>>, resolved: LogicalElement?, result: String, among: Among? = null) {}
}
