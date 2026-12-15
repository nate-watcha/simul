package dev.nate.uiagent.device

import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.device.DeviceController.Resolution

class RemoteController internal constructor(private val screen: DeviceController, private val device: Device) {
    private var keysPressedByThisTool = 0

    fun focus(target: String, direction: String? = null): String =
        screen.toolCall("focus", listOfNotNull("target" to target, direction?.let { "direction" to it })) {
            val toward = direction?.let { Arrow.named(it) ?: return@toolCall unknownDirection(it) }
            val before = screen.lastSeen
            keysPressedByThisTool = 0
            val element = when (val onScreen = screen.resolve(target).orAfterMoving(toward, target)) {
                is Resolution.Match -> onScreen.element
                is Resolution.Ambiguous -> return@toolCall severalMatch(target, onScreen.candidates, toward)
                is Resolution.NotFound -> return@toolCall notOnScreen(target, toward)
            }
            screen.rememberGrounded(element)
            whyTheFocusDidNotReach(element)?.let { whyNot -> return@toolCall whyNot + diffIfAnyKeyWasPressed(before, target) }
            if (keysPressedByThisTool == 0) "'${handleOf(element)}' already has the focus."
            else "Focused '${handleOf(element)}'.\n" + screen.settleAndDiff("focus $target", since = before)
        }

    fun press(key: String, times: String = "1"): String = screen.toolCall("press", listOf("key" to key, "times" to times)) {
        val name = key.trim().lowercase()
        val keycode = KEYCODES[name] ?: return@toolCall "ERROR: unknown key '$key'. The keys are ${KEYCODES.keys.joinToString(", ")}."
        val presses = times.trim().toIntOrNull()?.takeIf { it in 1..MOST_PRESSES_OF_ONE_KEY }
            ?: return@toolCall "ERROR: times must be a number from 1 to $MOST_PRESSES_OF_ONE_KEY."
        val before = screen.lastSeen
        screen.gesture { device.pressKeys(List(presses) { keycode }) }
        "Pressed $name" + (if (presses > 1) " $presses times" else "") + ".\n" + screen.settleAndDiff("press $name $presses", since = before)
    }

    fun type(target: String, text: String): String = screen.toolCall("type", listOf("target" to target, "text" to text)) {
        val field = when (val named = screen.fieldNamed(target)) {
            is DeviceController.Field.Refused -> return@toolCall named.why
            is DeviceController.Field.Found -> named.element
        }
        val before = screen.lastSeen
        keysPressedByThisTool = 0
        screen.rememberGrounded(field)
        whyTheFocusDidNotReach(field)?.let { whyNot -> return@toolCall whyNot + diffIfAnyKeyWasPressed(before, target) }
        screen.typeInto(field, text)?.let { whyNot -> return@toolCall whyNot }
        "Typed \"$text\" into '${handleOf(field)}'.\n" + screen.settleAndDiff("type $target", since = before)
    }

    private fun Resolution.orAfterMoving(toward: Arrow?, target: String): Resolution {
        if (this !is Resolution.NotFound || toward == null) return this
        repeat(MOST_PRESSES_TO_BRING_ON_SCREEN) {
            val before = screen.currentElements
            pressAndSettle(toward.keycode)
            val now = screen.resolve(target)
            if (now !is Resolution.NotFound) return now
            if (screen.alike(before, screen.currentElements)) return Resolution.NotFound
        }
        return Resolution.NotFound
    }

    private fun whyTheFocusDidNotReach(element: LogicalElement): String? {
        FocusMap(screen.currentElements).elementTakingFocusFor(element)
            ?: return "ERROR: '${handleOf(element)}' cannot take the focus; the remote cannot reach it."
        val walk = FocusWalk(
            elementsNow = { screen.currentElements },
            pressAndSettle = { arrow -> pressAndSettle(arrow.keycode) },
            alike = screen::alike,
        )
        return when (val end = walk.to(element)) {
            is FocusWalk.End.Arrived -> null
            is FocusWalk.End.Lost -> "$refusedOrGaveUp: could not bring the focus to '${handleOf(element)}': ${end.why}."
        }
    }

    private val refusedOrGaveUp: String get() = if (keysPressedByThisTool == 0) "ERROR" else "NOT_REACHED"

    private fun severalMatch(target: String, candidates: List<LogicalElement>, toward: Arrow?): String {
        val asked = screen.ambiguousMsg(target, candidates)
        return if (keysPressedByThisTool == 0) asked else "FOUND after moving the focus ${toward?.direction}, but $asked"
    }

    private fun pressAndSettle(keycode: String) {
        keysPressedByThisTool++
        screen.gesture { device.pressKeys(listOf(keycode)) }
        screen.observeSettled()
    }

    private fun diffIfAnyKeyWasPressed(before: dev.nate.uiagent.LogicalLayout?, target: String): String =
        if (keysPressedByThisTool == 0) "" else "\n" + screen.settleAndDiff("focus $target", since = before)

    private fun notOnScreen(target: String, toward: Arrow?): String =
        if (toward == null) {
            "ERROR: no element matching '$target' on the current screen. " +
                "If it is further along a list, call focus again with the direction to look in, or layout() to re-observe."
        } else {
            "NOT_FOUND: '$target' did not come on screen moving the focus ${toward.direction}. " +
                "Try another direction once, or report FAILED."
        }

    private fun unknownDirection(direction: String) =
        "ERROR: unknown direction '$direction'. The directions are ${Arrow.entries.joinToString(", ") { it.direction }}."

    private companion object {
        val KEYCODES = linkedMapOf(
            "ok" to OK_KEYCODE,
            "back" to "KEYCODE_BACK",
            "up" to Arrow.UP.keycode,
            "down" to Arrow.DOWN.keycode,
            "left" to Arrow.LEFT.keycode,
            "right" to Arrow.RIGHT.keycode,
        )
        const val MOST_PRESSES_OF_ONE_KEY = 10
        const val MOST_PRESSES_TO_BRING_ON_SCREEN = 12
    }
}
