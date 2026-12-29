package dev.nate.uiagent.agent.tools

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.serialization.JSONObject
import ai.koog.serialization.typeToken
import dev.nate.uiagent.device.RemoteController

internal class FocusTool(ctx: ToolContext, private val remote: RemoteController) :
    DeviceTool<FocusTool.Args>(DESCRIPTOR, typeToken<Args>(), ctx) {
    data class Args(val target: String, val direction: String?)

    override fun decode(raw: JSONObject) = Args(target = raw.required("target"), direction = raw.optional("direction")?.ifBlank { null })
    override fun encode(args: Args) = json(*listOfNotNull("target" to args.target, args.direction?.let { "direction" to it }).toTypedArray())
    override fun loggedArg(args: Args) = args.target + (args.direction?.let { " $it" } ?: "")
    override fun run(args: Args) = remote.focus(args.target, args.direction)

    companion object {
        val DESCRIPTOR = ToolDescriptor(
            name = "focus",
            description = "Move the focus to the element matching the target. It does not press OK. Returns the screen after the move, with what changed marked. " +
                "If multiple elements match, the focus does not move and the candidates are returned instead.",
            requiredParameters = listOf(
                param("target", "visible label, resourceId, or @x..y.. handle of the element"),
            ),
            optionalParameters = listOf(
                param("direction", "only when the target is not on screen: up, down, left or right, the way to move the focus until it shows"),
            ),
        )
    }
}

internal class PressTool(ctx: ToolContext, private val remote: RemoteController) :
    DeviceTool<PressTool.Args>(DESCRIPTOR, typeToken<Args>(), ctx) {
    data class Args(val key: String, val times: String)

    override fun decode(raw: JSONObject) = Args(key = raw.required("key"), times = raw.optional("times")?.ifBlank { null } ?: "1")
    override fun encode(args: Args) = json("key" to args.key, "times" to args.times)
    override fun loggedArg(args: Args) = args.key + (if (args.times == "1") "" else " ×${args.times}")
    override fun run(args: Args) = remote.press(args.key, args.times)

    companion object {
        val DESCRIPTOR = ToolDescriptor(
            name = "press",
            description = "Press a key of the remote. OK acts on the element that has the focus. Returns the screen after the press, with what changed marked.",
            requiredParameters = listOf(
                param("key", "ok, back, up, down, left or right"),
            ),
            optionalParameters = listOf(
                param("times", "how many presses, 1 to 10; 1 when left out"),
            ),
        )
    }
}

internal class RemoteTypeTool(ctx: ToolContext, private val remote: RemoteController) :
    DeviceTool<RemoteTypeTool.Args>(DESCRIPTOR, typeToken<Args>(), ctx) {
    data class Args(val target: String, val text: String)

    override fun decode(raw: JSONObject) = Args(target = raw.required("target"), text = raw.required("text"))
    override fun encode(args: Args) = json("target" to args.target, "text" to args.text)
    override fun loggedArg(args: Args) = args.target
    override fun run(args: Args) = remote.type(args.target, args.text)

    companion object {
        val DESCRIPTOR = ToolDescriptor(
            name = "type",
            description = "Move the focus to the input field matching the target and type text into it. Replaces existing text. " +
                "Returns the screen after it, with what changed marked.",
            requiredParameters = listOf(
                param("target", "label or resourceId of the input field"),
                param("text", "text to type, in any language"),
            ),
        )
    }
}
