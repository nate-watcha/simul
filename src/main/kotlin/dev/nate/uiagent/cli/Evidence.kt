package dev.nate.uiagent.cli

import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.device.computeDiff

/**
 * Deterministic step evidence — the content-independent signals a replay re-checks without a
 * model: quoted labels, structural resourceIds and stable states. Record-time judgment of every
 * step, assertions included, is the model's; this file only decides what replay will gate on.
 */

/** The labels a scenario could reference on the current screen, deduplicated and capped. */
fun screenLabels(elements: List<LogicalElement>, cap: Int = 30): List<String> =
    elements.mapNotNull { it.label ?: it.resourceId }.map { it.replace("\r\n", " ").replace('\n', ' ').trim() }
        .filter { it.isNotEmpty() }.distinct().take(cap)

private val quotedRegex = Regex("[\"“‘']([^\"“”‘’']+)[\"”’']")

/** Does [label] name an element in [elements]? The same matching family as `DeviceController.resolve`. */
fun labelPresent(elements: List<LogicalElement>, label: String): Boolean =
    elements.any { it.matchesExact(label) || it.matchesLoose(label) }

/**
 * The two evidence channels replay checks: label presence and label+state presence.
 * [newIds] is the part of [appeared] the step's diff gave — the resourceIds it made appear.
 */
data class Evidence(
    val appeared: List<String>, val states: List<StateEvidence>, val newIds: List<String> = emptyList(),
    /** The part of [appeared] and of [states] the step's sentence asked for: its quoted labels, and the state of what it quotes. */
    val quoted: List<String> = emptyList(), val quotedStates: List<StateEvidence> = emptyList(),
    /** Every stable state the step turned off on an element that is still there — what a pointed element may have lost. */
    val lost: List<StateEvidence> = emptyList(),
)

/** The stable states [e] carries now, by the ref a replay looks it up by; none for an element with no name. */
fun stableStatesOf(e: LogicalElement): List<StateEvidence> =
    (e.resourceId ?: e.label)?.let { ref -> e.state.filter { it in STABLE_STATES }.map { StateEvidence(ref, it) } } ?: emptyList()

/** States that survive across observations — worth asserting. (focused is IME-transient.) */
private val STABLE_STATES = setOf("selected", "checked")

/**
 * Deterministic step-completion evidence. Free-text labels are NEVER auto-harvested — a
 * screen change surfaces dynamic content (rotating banner titles, page indicators) right next
 * to the stable chrome, and one volatile label in the evidence breaks every future replay.
 * Only content-independent signals qualify:
 *
 * 1. Quoted labels from the step text that are present afterwards — the author's explicit
 *    assertion.
 * 2. resourceIds of newly appeared nodes — a view id names the view, not its content, so the
 *    set {btn_play, tv_title, …} is a stable structural signature of the destination screen
 *    (recycled cells keep their ids whatever they display). Not on a step that [scrolled]: what a
 *    scroll brings into view depends on where the fling stopped, and that differs by tens of px
 *    between runs — a header clipped to 54px at the top edge when recorded was scrolled past on
 *    three replays out of three (stone owner-topbar-scroll 2026-11-05; the same scrollToFind left
 *    its target at y=578…624 across runs). The quoted scroll target is that step's evidence.
 * 3. Stable states (selected/checked) gained during the step, keyed by resourceId when the
 *    element has one — "tab_library=selected" is the real proof of a tab switch.
 * 4. Stable states lost during the step: the element is still there and no longer carries the
 *    state — "textLike≠selected" is the proof that a like pressed again was taken back (stone
 *    인물상세/like 2026-12-07: the step that cancels was held by the word 좋아요 alone and replayed
 *    green whether the tap did anything or not). Not a state that moved — the tab before, the chip
 *    before: the element that got it says so — and not on a step that [scrolled], for the reason
 *    of 2: which cells are in view differs by run.
 *    A step that only looks at an element the action before it turned off ([turnedOff]) and quotes
 *    it is held by the same.
 *
 * Replay passes only when everything resolves on screen (labelPresent matches ids too).
 */
fun extractEvidence(
    stepText: String,
    before: List<LogicalElement>,
    after: List<LogicalElement>,
    volatileKeys: Set<String>,
    /** Did the step move a scroll container (scroll/scrollToFind among its actions)? */
    scrolled: Boolean = false,
    /** What the action before a step that only looks turned off ([StateEvidence.on] false); empty for any other step. */
    turnedOff: List<StateEvidence> = emptyList(),
): Evidence {
    // Compare state ownership directly — computeDiff's `changed` picks an arbitrary element
    // among same-key duplicates, which can hide the state carrier.
    fun stableStates(els: List<LogicalElement>): Set<StateEvidence> = els
        .filter { it.label != null || it.resourceId != null }
        .flatMap { e -> e.state.filter { it in STABLE_STATES }.map { StateEvidence(e.resourceId ?: e.label!!, it) } }
        .toSet()

    val quotedPresent = quotedLabels(stepText).filter { labelPresent(after, it) }

    // States GAINED during the step, plus the current stable state of any quoted element —
    // "Tap the 구독 tab" asserts 구독=selected even when 구독 was already the launch tab.
    val gained = stableStates(after) - stableStates(before)
    val quotedStates = quotedPresent.flatMap { q ->
        after.filter { it.label?.equals(q, ignoreCase = true) == true || it.resourceId?.equals(q, ignoreCase = true) == true }
            .flatMap { e -> e.state.filter { it in STABLE_STATES }.map { StateEvidence(e.resourceId ?: e.label!!, it) } }
    }
    // States LOST: a toggle turned off. The element has to be there still — a state that left with its
    // screen says nothing of this one — and nothing else got the state: that is a state that moved.
    val lost = if (scrolled) emptyList() else (stableStates(before) - stableStates(after))
        .filter { l -> gained.none { it.state == l.state } }
        .map { it.copy(on = false) }.filter { statePresent(after, it) }
    // …and the quoted element the action before turned off, while it stays off
    val quotedOff = turnedOff.filter { se ->
        statePresent(after, se) && quotedPresent.any { q ->
            after.any { (it.label?.equals(q, ignoreCase = true) == true || it.resourceId?.equals(q, ignoreCase = true) == true) && (it.resourceId ?: it.label) == se.ref }
        }
    }
    val states = (gained + quotedStates + lost + quotedOff)
        .distinct()
        .filterNot { it.ref in volatileKeys }
        .take(2)

    val newIds = if (scrolled) emptyList() else computeDiff(before, after, volatileKeys).added
        .mapNotNull { it.resourceId }
        .distinct()
        .take(3)
    return Evidence((quotedPresent.take(3) + newIds).distinct(), states, newIds,
        quoted = quotedPresent.take(3), quotedStates = (quotedStates + quotedOff).distinct().filterNot { it.ref in volatileKeys }.take(2),
        lost = lost.filterNot { it.ref in volatileKeys })
}

/**
 * The evidence of a step that only looked and has none of its own: what the action before it made appear
 * ([leftByAction], that step's [Evidence.newIds]) and is still on [screen].
 *
 * Such a step changes nothing, so its own diff is empty, and unless its sentence quotes a label it had no
 * evidence at all: "목록이 리스트로 보이는지 확인한다" passed on the model's word when recorded, a replay looked for
 * nothing at that step, and the report had nothing to show for it (stone 활동상세/목록/보기 전환, nightly
 * 2026-12-05 — two of 236 such steps, the two whose sentence quotes nothing). A check reads the screen the action
 * before it left, so what that action's diff says of the screen is what there is to say of the check — ids only,
 * as in any diff: the list's `activity_list`. It is not the model's pick of what it looked at (tried, simul#39):
 * the diff already had it, and a recording should not differ from the one before it by what the model chose to name.
 * The same of what that action turned off ([turnedOff]) and is off still: "필터가 풀렸는지 확인한다".
 */
fun Evidence.orLeftBy(leftByAction: List<String>, screen: List<LogicalElement>, turnedOff: List<StateEvidence> = emptyList()): Evidence =
    if (appeared.isNotEmpty() || states.isNotEmpty()) this
    else copy(appeared = leftByAction.filter { id -> screen.any { it.resourceId == id } }, states = turnedOff.filter { statePresent(screen, it) })

/**
 * Does the screen say what [se] says: an element matching its ref (resourceId or label) carries the state — or,
 * for a state that was turned off, such an element is there and none of them carries it?
 */
fun statePresent(elements: List<LogicalElement>, se: StateEvidence): Boolean {
    val named = elements.filter { it.matchesExact(se.ref) }
    return if (se.on) named.any { se.state in it.state } else named.isNotEmpty() && named.none { se.state in it.state }
}

// ------------------------------------------------------- step anchors

/** The quoted labels of a step sentence — the author-chosen anchors. */
fun quotedLabels(text: String): List<String> = quotedRegex.findAll(text)
    .map { it.groupValues[1].trim() }
    .filter { it.isNotEmpty() }
    .distinct()
    .toList()

private val negationRegex = Regex("""\bnot\b|\bno longer\b|n't\b""", RegexOption.IGNORE_CASE)

/** Does the sentence assert absence rather than presence? (a negated criterion's anchors are not gated) */
fun isNegated(text: String): Boolean = negationRegex.containsMatchIn(text)
