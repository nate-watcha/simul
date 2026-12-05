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

/** The two evidence channels replay checks: label presence and label+state presence. */
data class Evidence(val appeared: List<String>, val states: List<StateEvidence>)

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
    val states = (gained + quotedStates)
        .distinct()
        .filterNot { it.ref in volatileKeys }
        .take(2)

    val newIds = if (scrolled) emptyList() else computeDiff(before, after, volatileKeys).added
        .mapNotNull { it.resourceId }
        .distinct()
        .take(3)
    return Evidence((quotedPresent.take(3) + newIds).distinct(), states)
}

/**
 * The evidence of a step that only looked: what the model named as what it judged by ([seen], report()'s `seen`).
 *
 * Such a step changes nothing, so [extractEvidence] finds nothing new on the screen, and unless its sentence quotes
 * a label it had no evidence at all: "목록이 리스트로 보이는지 확인한다" passed on the model's word when recorded,
 * and a replay then checked nothing at that step — the list's id (`activity_list`) was the evidence of the tap
 * before it, and the report had nothing to show for the check (stone 활동상세/목록/보기 전환, nightly 2026-12-05).
 *
 * The model's word is taken only for what the screen bears out, and only as far as it stays true on another day:
 * an element of [screen] that has a resourceId — named by that id, or by its label — and the stable state it is in
 * when the name picks out one element (`like_button=checked`: that the button is there says nothing of whether it
 * is on). A label of an element without an id is content, and is left out as [extractEvidence] leaves it out.
 */
fun Evidence.withSeen(seen: List<String>, screen: List<LogicalElement>, volatileKeys: Set<String>): Evidence {
    val cited = seen.mapNotNull { ref ->
        val named = screen.filter { it.resourceId != null && (it.resourceId.equals(ref, ignoreCase = true) || it.label?.equals(ref, ignoreCase = true) == true) }
        named.firstOrNull()?.let { it to (named.size == 1) }
    }.distinctBy { it.first.resourceId }.filterNot { it.first.resourceId in volatileKeys }.take(3)
    val ids = cited.map { it.first.resourceId!! }
    val held = cited.filter { it.second }.flatMap { (e, _) -> e.state.filter { it in STABLE_STATES }.map { StateEvidence(e.resourceId!!, it) } }
    return Evidence((appeared + ids).distinct(), (states + held).distinct().take(2))
}

/** Does an element matching [se]'s ref (resourceId or label) currently carry its state? */
fun statePresent(elements: List<LogicalElement>, se: StateEvidence): Boolean =
    elements.any { it.matchesExact(se.ref) && se.state in it.state }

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
