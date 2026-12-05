package dev.nate.uiagent.agent.tools

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import ai.koog.serialization.JSONArray
import ai.koog.serialization.JSONObject
import ai.koog.serialization.JSONPrimitive
import ai.koog.serialization.typeToken

internal class ReportTool(ctx: ToolContext) : DeviceTool<ReportTool.Args>(DESCRIPTOR, typeToken<Args>(), ctx) {
    /**
     * [status] stays a string: the controller validates PASSED/FAILED and answers the model in its own words.
     * [seen] is what a check of the screen was judged by (see [DESCRIPTOR]) — a list, though a model that sends
     * one string with commas is read the same.
     */
    data class Args(val status: String, val reason: String, val seen: List<String> = emptyList())

    override val isVerdict = true
    override fun decode(raw: JSONObject) = Args(status = raw.required("status"), reason = raw.optional("reason") ?: "", seen = raw.seen())
    override fun encode(args: Args) = JSONObject(buildMap {
        put("status", JSONPrimitive(args.status))
        put("reason", JSONPrimitive(args.reason))
        if (args.seen.isNotEmpty()) put("seen", JSONArray(args.seen.map { JSONPrimitive(it) }))
    })
    override fun primaryArg(args: Args) = args.status
    override fun run(args: Args) = controller.report(args.status, args.reason, args.seen)

    private fun JSONObject.seen(): List<String> = when (val e = entries["seen"]) {
        is JSONArray -> e.elements.mapNotNull { (it as? JSONPrimitive)?.contentOrNull }
        is JSONPrimitive -> e.contentOrNull?.split(',') ?: emptyList()
        else -> emptyList()
    }.map { it.trim() }.filter { it.isNotEmpty() }

    companion object {
        val DESCRIPTOR = ToolDescriptor(
            name = "report",
            description = "Finish the command with the final verdict. Call this exactly once, as your last action. " +
                "PASSED only if the layout diff evidence shows the command succeeded.",
            requiredParameters = listOf(
                param("status", "PASSED or FAILED"),
                param("reason", "short reason, under 15 words"),
            ),
            optionalParameters = listOf(
                ToolParameterDescriptor(
                    "seen",
                    "Only when the command checked the screen without acting and PASSED: the resourceId of each element " +
                        "the verdict rests on (at most 3). Leave it out when none of them has a resourceId.",
                    ToolParameterType.List(ToolParameterType.String),
                ),
            ),
        )
    }
}
