package dev.nate.uiagent.cli

import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.device.WhatWasTapped
import dev.nate.uiagent.device.computeDiff
import dev.nate.uiagent.device.diffKey

private const val MAX_SCREEN_LABELS = 30
private const val MAX_QUOTED_EVIDENCE = 3
private const val MAX_NEW_ID_EVIDENCE = 3
private const val MAX_STATE_EVIDENCE = 2

private val STABLE_STATES = setOf("selected", "checked")
private const val TURNED_OFF_PREFIX = "≠"

private val quotedRegex = Regex("[\"“‘']([^\"“”‘’']+)[\"”’']")
private val negationRegex = Regex("""\bnot\b|\bno longer\b|n't\b""", RegexOption.IGNORE_CASE)

fun screenLabels(elements: List<LogicalElement>): List<String> =
    elements.mapNotNull { it.label ?: it.resourceId }.map { it.replace("\r\n", " ").replace('\n', ' ').trim() }
        .filter { it.isNotEmpty() }.distinct().take(MAX_SCREEN_LABELS)

fun labelPresent(elements: List<LogicalElement>, label: String): Boolean =
    elements.any { it.matchesExact(label) || it.matchesLoose(label) }

fun statePresent(elements: List<LogicalElement>, evidence: StateEvidence): Boolean {
    val named = (whereToLook(evidence.item, elements) ?: return false).filter { it.matchesExact(evidence.ref) }
    return if (evidence.on) named.any { evidence.state in it.state }
    else named.isNotEmpty() && named.none { evidence.state in it.state }
}

fun quotedLabels(text: String): List<String> = quotedRegex.findAll(text)
    .map { it.groupValues[1].trim() }
    .filter { it.isNotEmpty() }
    .distinct()
    .toList()

fun isNegated(text: String): Boolean = negationRegex.containsMatchIn(text)

data class Evidence(
    val appeared: List<String>,
    val states: List<StateEvidence>,
    val quoted: List<String> = emptyList(),
    val quotedStates: List<StateEvidence> = emptyList(),
    val turnedOff: List<StateEvidence> = emptyList(),
)

private fun stableStatesOf(element: LogicalElement, screen: List<LogicalElement>): List<StateEvidence> {
    val ref = element.resourceId ?: element.label ?: return emptyList()
    val stable = element.state.filter { it in STABLE_STATES }.ifEmpty { return emptyList() }
    val item = itemHolding(element, ref, screen)
    return stable.map { StateEvidence(ref, it, item = item) }
}

private fun stableStatesOn(screen: List<LogicalElement>): Set<StateEvidence> = screen.flatMap { stableStatesOf(it, screen) }.toSet()

internal fun itemHolding(element: LogicalElement, namedBy: String, screen: List<LogicalElement>): InItem? {
    val severalAreNamedSo = screen.count { it.matchesExact(namedBy) } > 1
    if (!severalAreNamedSo) return null
    val item = selfAndAncestors(element, screen).drop(1).firstOrNull { around -> around.resourceId?.let { sharing(it, screen).size > 1 } == true } ?: return null
    val id = item.resourceId ?: return null
    return InItem(id, sharing(id, screen).indexOfFirst { it.id == item.id })
}

internal const val SOMETHING_IN = "something in"

internal fun holdsSomething(element: LogicalElement, screen: List<LogicalElement>): Boolean = screen.any { it.parentId == element.id }

internal fun whereToLook(item: InItem?, screen: List<LogicalElement>): List<LogicalElement>? {
    if (item == null) return screen
    val theItem = sharing(item.id, screen).getOrNull(item.nth) ?: return null
    return descendantsOf(theItem, screen)
}

internal fun whyItDoesNotSayWhich(evidence: StateEvidence, screen: List<LogicalElement>): String? {
    val sharingItsId = (whereToLook(evidence.item, screen) ?: return null).count { it.resourceId == evidence.ref }
    if (sharingItsId < 2) return null
    val where = evidence.item?.let { "in ${it.id} #${it.nth + 1}" } ?: "on screen"
    val whatPasses = if (evidence.on) "any one of them ${evidence.state} passes" else "it fails while any one of them is ${evidence.state}"
    return "${evidence.whereItIs} does not say which: $sharingItsId $where share the id ${evidence.ref}, so $whatPasses. " +
        "Give each its own testTag, or the cell each is in one."
}

private fun sharing(resourceId: String, screen: List<LogicalElement>): List<LogicalElement> = screen.filter { it.resourceId == resourceId }

private fun LogicalElement.isNamed(quoted: String): Boolean =
    label?.equals(quoted, ignoreCase = true) == true || resourceId?.equals(quoted, ignoreCase = true) == true

fun extractEvidence(
    stepText: String,
    before: List<LogicalElement>,
    after: List<LogicalElement>,
    volatileKeys: Set<String>,
    scrolled: Boolean = false,
    turnedOffByLastAction: List<StateEvidence> = emptyList(),
): Evidence {
    val quotedOnScreen = quotedLabels(stepText).filter { labelPresent(after, it) }
    val volatileRefs = volatileRefsOn(before + after, volatileKeys)

    val gained = stableStatesOn(after) - stableStatesOn(before)
    val quotedStates = quotedOnScreen.flatMap { quoted -> after.filter { it.isNamed(quoted) }.flatMap { stableStatesOf(it, after) } }
    val turnedOff = if (scrolled) emptyList() else (stableStatesOn(before) - stableStatesOn(after))
        .filter { lost -> gained.none { it.state == lost.state } }
        .map { it.copy(on = false) }
        .filter { statePresent(after, it) }
    val quotedStillOff = turnedOffByLastAction.filter { off ->
        statePresent(after, off) && quotedOnScreen.any { quoted ->
            after.any { it.isNamed(quoted) && (it.resourceId ?: it.label) == off.ref }
        }
    }
    val states = (gained + quotedStates + turnedOff + quotedStillOff)
        .distinct()
        .filterNot { it.ref in volatileRefs }
        .take(MAX_STATE_EVIDENCE)

    val newIds = if (scrolled) emptyList() else computeDiff(before, after, volatileKeys).added
        .mapNotNull { it.resourceId }
        .distinct()
        .take(MAX_NEW_ID_EVIDENCE)
    val quoted = quotedOnScreen.take(MAX_QUOTED_EVIDENCE)
    return Evidence(
        appeared = (quoted + newIds).distinct(),
        states = states,
        quoted = quoted,
        quotedStates = (quotedStates + quotedStillOff).distinct().filterNot { it.ref in volatileRefs }.take(MAX_STATE_EVIDENCE),
        turnedOff = turnedOff.filterNot { it.ref in volatileRefs },
    )
}

internal fun volatileRefsOn(screen: List<LogicalElement>, volatileKeys: Set<String>): Set<String> =
    volatileKeys + screen.filter { diffKey(it) in volatileKeys }.flatMap { listOfNotNull(it.resourceId, it.label) }

internal fun replayEvidenceOf(
    pointed: LogicalElement,
    screen: List<LogicalElement>,
    screenBefore: List<LogicalElement>,
    turnedOff: List<StateEvidence>,
    tapped: WhatWasTapped? = null,
): List<PointedElement> {
    fun because(ref: String, element: LogicalElement, state: String? = null) =
        PointedElement(ref, element.bounds, descendantsOf(element, screen).size, state, itemHolding(element, ref, screen))

    val ref = pointed.resourceId ?: pointed.label
    val itsItem = ref?.let { itemHolding(pointed, it, screen) }
    val states = stableStatesOf(pointed, screen).map { it.state } +
        turnedOff.filter { it.ref == ref && it.item == itsItem }.map { TURNED_OFF_PREFIX + it.state }
    if (ref != null && states.isNotEmpty()) return states.map { because(ref, pointed, it) }

    val byItsOwnId = pointed.resourceId?.takeIf { pointed.label != null }?.let { because(it, pointed) }
    val partOfTheTappedItReads = tapped?.partReadBy(pointed)
    val readSoBeforeTheTap = byItsOwnId != null && tapped != null && elementsAt(byItsOwnId, tapped.screenBeforeTheTap).any { it.words.any(pointed.words::contains) }
    if (byItsOwnId != null && partOfTheTappedItReads != null && !readSoBeforeTheTap) return listOf(byItsOwnId.copy(readsOfTheTapped = partOfTheTappedItReads))

    val idsAroundInnermostFirst = selfAndAncestors(pointed, screen).mapNotNull { element -> element.resourceId?.let { it to element } }
    val idsBefore = screenBefore.mapNotNull { it.resourceId }.toSet()
    idsAroundInnermostFirst.lastOrNull { (id, _) -> id !in idsBefore }?.let { (id, element) -> return listOf(because(id, element)) }

    val wordsItCameToRead = pointed.label?.takeIf { words -> pointed.resourceId != null && screenBefore.none { it.label == words } }
    if (wordsItCameToRead != null) return listOf(because(wordsItCameToRead, pointed))

    if (byItsOwnId != null && readsOtherwiseThanBefore(byItsOwnId, screenBefore, screen)) return listOf(byItsOwnId.copy(changedByTheStep = true))

    val ownIdOrNearestAround = idsAroundInnermostFirst.firstOrNull() ?: pointed.label?.let { it to pointed }
    return listOfNotNull(ownIdOrNearestAround?.let { (name, element) -> because(name, element) })
}

internal fun readsOtherwiseThanBefore(pointed: PointedElement, before: List<LogicalElement>, now: List<LogicalElement>): Boolean =
    whatIsReadAt(pointed, before) != whatIsReadAt(pointed, now)

private fun whatIsReadAt(pointed: PointedElement, screen: List<LogicalElement>): Set<String> =
    elementsAt(pointed, screen).mapNotNull { it.label }.toSet()

internal fun elementsAt(pointed: PointedElement, screen: List<LogicalElement>): List<LogicalElement> =
    whereToLook(pointed.item, screen).orEmpty().filter { it.resourceId == pointed.ref }

internal fun PointedElement.wasThereBefore(before: List<LogicalElement>): Boolean =
    state == null && !changedByTheStep && readsOfTheTapped == null && whereToLook(item, before).orEmpty().any { it.matchesExact(ref) }

internal fun notOfTheStep(pointedAt: List<String>): String =
    "not held by ${pointedAt.joinToString(", ")}: on screen before the step and reading the same, so a replay would pass had the step " +
        "done nothing. Give what the step opens or changes a testTag of its own."

internal fun answerNotOnScreen(named: List<String>): String =
    "the model answered ${named.joinToString(", ") { "`$it`" }}: no element on screen has that as its label or its id, so the step is not held by it. " +
        "The step keeps its quotes and what else the model named."

internal const val WHAT_HOLDS_IT_WAS_NOT_ANSWERED =
    "the model gave no answer to what holds the step: the step keeps its quotes alone."

internal fun PointedElement.asStateEvidence(): StateEvidence? =
    state?.let { StateEvidence(ref, it.removePrefix(TURNED_OFF_PREFIX), on = !it.startsWith(TURNED_OFF_PREFIX), item = item) }

private fun selfAndAncestors(element: LogicalElement, screen: List<LogicalElement>): List<LogicalElement> =
    generateSequence(element) { inner -> inner.parentId?.let { parentId -> screen.firstOrNull { it.id == parentId } } }.toList()

private fun descendantsOf(element: LogicalElement, screen: List<LogicalElement>): List<LogicalElement> =
    generateSequence(listOf(element)) { parents -> parents.map { it.id }.let { ids -> screen.filter { it.parentId in ids } }.ifEmpty { null } }
        .drop(1)
        .flatten()
        .toList()
