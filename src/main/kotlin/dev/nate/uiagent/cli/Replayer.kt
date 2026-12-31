package dev.nate.uiagent.cli

import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.Point
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.DeviceController.Resolution
import dev.nate.uiagent.device.syntheticHandle

private const val MAX_DISTANCE_FROM_RECORDED_PX = 200

private const val RECORDED_WITH_A_REMOTE = "the trace was recorded on a TV with a remote; this device is not a TV"

class Replayer(
    private val controller: DeviceController,
    private val log: (String) -> Unit = {},
) {

    data class Broken(val atAction: Int?, val why: String)

    data class StepReplay(
        val broken: Broken?,
        val coordUpdates: Map<Int, Point>,
        val missing: List<String> = emptyList(),
    )

    fun replayStep(step: TraceStep): StepReplay {
        val coordUpdates = mutableMapOf<Int, Point>()
        val screenBeforeItActed = if (step.actions.isEmpty()) null else controller.currentElements
        step.actions.forEachIndexed { i, action ->
            val broken = replayAction(i, action, coordUpdates)
            if (broken != null) return StepReplay(broken, coordUpdates)
        }

        var missing = missingEvidence(step, screenBeforeItActed)
        if (missing.isNotEmpty()) {
            log("  evidence not on the fast frame (${missing.joinToString(", ")}) — waiting for it…")
            controller.waitUntil { missingEvidence(step, screenBeforeItActed).isEmpty() }
            missing = missingEvidence(step, screenBeforeItActed)
        }
        if (missing.isNotEmpty()) {
            return StepReplay(Broken(null, "evidence not on screen: ${missing.joinToString(", ")}"), coordUpdates, missing)
        }
        notComparedWithWhatWasTapped(step).forEach { log("  $it — held by its id alone in this run: what was tapped has no such part, or the part reads nothing") }
        return StepReplay(null, coordUpdates)
    }

    private fun missingEvidence(step: TraceStep, screenBeforeItActed: List<LogicalElement>?): List<String> {
        val screen = controller.currentElements
        val pointedAtWhole = step.pointedAt.filter { it.state == null }.groupBy { it.ref }
        fun notWhereItWas(name: String): List<String> {
            val pointed = pointedAtWhole[name] ?: return if (labelPresent(screen, name)) emptyList() else listOf(name)
            return pointed.mapNotNull { whatIsMissingOf(it, screen, screenBeforeItActed) }
        }
        val notTakenAway = step.gone.filter { wasGone ->
            val wasThereBeforeTheStep = screenBeforeItActed == null || labelPresent(screenBeforeItActed, wasGone)
            !wasThereBeforeTheStep || labelPresent(screen, wasGone)
        }.map(::asGone)
        return step.evidence.flatMap(::notWhereItWas) + step.stateEvidence.filterNot { statePresent(screen, it) }.map { it.whereItIs } + notTakenAway
    }

    private fun whatIsMissingOf(pointed: PointedElement, screen: List<LogicalElement>, screenBeforeItActed: List<LogicalElement>?): String? {
        val thereNow = whereToLook(pointed.item, screen)?.filter(pointed::isNamedBy).orEmpty()
        val heldSomethingWhenRecorded = pointed.inside > 0
        val readsAsBeforeTheStep =
            pointed.changedByTheStep && screenBeforeItActed != null && !readsOtherwiseThanBefore(pointed, screenBeforeItActed, screen)
        val readsSomethingElseThanWasTapped = whatWasTappedReads(pointed)?.let { tapped -> thereNow.none { it.words.any(tapped::contains) } } == true
        val readsOtherWords = pointed.reads?.let { words -> thereNow.none { readsIt(it, screen, words) } } == true
        return when {
            thereNow.isEmpty() || readsAsBeforeTheStep || readsSomethingElseThanWasTapped || readsOtherWords -> pointed.heldAs
            heldSomethingWhenRecorded && thereNow.none { holdsSomething(it, screen) } -> "$SOMETHING_IN ${pointed.whereItIs}"
            else -> null
        }
    }

    private fun whatWasTappedReads(pointed: PointedElement): Set<String>? =
        pointed.readsOfTheTapped?.let { part -> controller.whatWasLastTapped?.wordsOf(part) }

    private fun notComparedWithWhatWasTapped(step: TraceStep): List<String> =
        step.pointedAt.filter { it.readsOfTheTapped != null && controller.whatWasLastTapped != null && whatWasTappedReads(it) == null }.map { it.heldAs }

    private fun replayAction(index: Int, action: TraceAction, coordUpdates: MutableMap<Int, Point>): Broken? {
        replayActionOnce(index, action, coordUpdates) ?: return null
        log("  action ${index + 1} (${action.tool}) missed on the fast frame — waiting for its target…")
        controller.waitUntil { targetIsOnScreen(action) }
        return replayActionOnce(index, action, coordUpdates)
    }

    private fun targetIsOnScreen(action: TraceAction): Boolean = when (action.tool) {
        TraceTool.TAP, TraceTool.TYPE -> action.target?.let { ground(it) } != null
        TraceTool.FOCUS -> action.target?.let { ground(it) } != null || action.args["direction"] != null
        TraceTool.SCROLL, TraceTool.SCROLL_TO_FIND -> resolvesToAScrollable(action.args["scrollable"] ?: "")
        else -> true
    }

    private fun resolvesToAScrollable(handle: String): Boolean =
        (controller.resolve(handle) as? Resolution.Match)?.element?.interactions?.contains("scrollable") == true

    private fun replayActionOnce(index: Int, action: TraceAction, coordUpdates: MutableMap<Int, Point>): Broken? {
        fun brokenIfRejected(toolResult: String): Broken? =
            if (rejectedBeforeAnyGesture(toolResult)) Broken(index, toolResult.lineSequence().first()) else null

        return when (action.tool) {
            TraceTool.TAP, TraceTool.TYPE -> {
                val target = action.target ?: return Broken(index, "trace action has no target")
                val grounded = ground(target)?.let { whereItComesToRest(target, it) }
                    ?: return Broken(index, "cannot re-ground target (${describeMiss(target)})")
                if (grounded.usedCoords) coordUpdates[index] = grounded.element.center
                val handle = syntheticHandle(grounded.element)
                val remote = controller.remote
                brokenIfRejected(
                    when {
                        action.tool == TraceTool.TAP -> controller.tap(handle)
                        remote != null -> remote.type(handle, action.text ?: "")
                        else -> controller.type(handle, action.text ?: "")
                    }
                )
            }
            TraceTool.FOCUS -> {
                val remote = controller.remote ?: return Broken(index, RECORDED_WITH_A_REMOTE)
                val target = action.target ?: return Broken(index, "trace action has no target")
                val onScreen = ground(target)
                val directionToLookIn = action.args["direction"]
                when {
                    onScreen != null -> brokenIfRejected(remote.focus(syntheticHandle(onScreen.element)))
                    directionToLookIn != null && target.label != null -> brokenIfRejected(remote.focus(target.label, directionToLookIn))
                    else -> Broken(index, "cannot re-ground target (${describeMiss(target)})")
                }
            }
            TraceTool.PRESS -> {
                val remote = controller.remote ?: return Broken(index, RECORDED_WITH_A_REMOTE)
                brokenIfRejected(remote.press(action.args["key"] ?: "", action.args["times"] ?: "1"))
            }
            TraceTool.SCROLL -> brokenIfRejected(
                controller.scroll(action.args["scrollable"] ?: "", action.args["direction"] ?: "")
            )
            TraceTool.SCROLL_TO_FIND -> brokenIfRejected(
                controller.scrollToFind(
                    action.args["scrollable"] ?: "",
                    action.args["target"] ?: "",
                    action.args["direction"] ?: "",
                )
            )
            TraceTool.BACK -> brokenIfRejected(controller.back())
            else -> Broken(index, "unknown tool '${action.tool}' in trace")
        }
    }

    private fun whereItComesToRest(target: TraceTarget, firstSeen: Grounded): Grounded? {
        val recordedAt = target.lastCoords ?: return firstSeen
        if (firstSeen.element.center == recordedAt) return firstSeen
        var lastSeen: Grounded? = firstSeen
        controller.waitUntil {
            val now = ground(target)
            val atRest = now != null && (now.element.center == recordedAt || now.element.center == lastSeen?.element?.center)
            lastSeen = now
            atRest
        }
        return lastSeen
    }

    private class Grounded(val element: LogicalElement, val usedCoords: Boolean)

    private fun ground(target: TraceTarget): Grounded? {
        val id = target.resourceId
        val placeAmongItsKind = target.nth
        if (id != null && placeAmongItsKind != null) {
            val sharingTheId = controller.sharing(id)
            if (sharingTheId.isNotEmpty()) return sharingTheId.getOrNull(placeAmongItsKind)?.let { Grounded(it, usedCoords = false) }
        } else if (id != null) {
            (controller.resolveNamedInFull(id) as? Resolution.Match)?.let { return Grounded(it.element, usedCoords = false) }
        }
        return if (target.label != null) groundByLabel(target.label, target.labelIsWhole, target.lastCoords)
        else target.lastCoords?.let(::groundNearestTo)
    }

    private fun groundByLabel(label: String, isWhole: Boolean, recordedAt: Point?): Grounded? =
        when (val found = if (isWhole) controller.resolveNamedInFull(label) else controller.resolve(label)) {
            is Resolution.Match -> Grounded(found.element, usedCoords = false)
            is Resolution.Ambiguous -> recordedAt
                ?.let { nearestWithinTolerance(found.candidates, it) }
                ?.let { Grounded(it, usedCoords = true) }
            is Resolution.NotFound -> null
        }

    private fun nearestWithinTolerance(candidates: List<LogicalElement>, recordedAt: Point): LogicalElement? =
        candidates.minByOrNull { it.center.squaredDistanceTo(recordedAt) }
            ?.takeIf { it.center.squaredDistanceTo(recordedAt) <= MAX_DISTANCE_FROM_RECORDED_PX * MAX_DISTANCE_FROM_RECORDED_PX }

    private fun groundNearestTo(recordedAt: Point): Grounded? =
        (controller.resolve(syntheticHandle(recordedAt)) as? Resolution.Match)
            ?.let { Grounded(it.element, usedCoords = it.element.center != recordedAt) }

    private fun describeMiss(target: TraceTarget): String {
        val id = target.resourceId
        val placeAmongItsKind = target.nth
        if (id != null && placeAmongItsKind != null) {
            val onScreen = controller.sharing(id).size
            if (onScreen in 1..placeAmongItsKind) {
                return "resourceId=$id: no ${ordinal(placeAmongItsKind + 1)} one on screen, $onScreen there"
            }
        }
        val readingMoreThanTheLabel = target.label?.takeIf { target.labelIsWhole }?.let { label ->
            controller.currentElements.firstOrNull { it.matchesLoose(label) }?.label
        }
        return "resourceId=$id, label=${target.label}" +
            (readingMoreThanTheLabel?.let { "; the screen has \"$it\", which is another label" } ?: "")
    }

    private fun ordinal(n: Int) = "$n" + when {
        n % 100 in 11..13 -> "th"
        n % 10 == 1 -> "st"
        n % 10 == 2 -> "nd"
        n % 10 == 3 -> "rd"
        else -> "th"
    }
}
