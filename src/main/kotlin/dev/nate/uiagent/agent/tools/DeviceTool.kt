package dev.nate.uiagent.agent.tools

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import ai.koog.serialization.JSONObject
import ai.koog.serialization.JSONPrimitive
import ai.koog.serialization.JSONSerializer
import ai.koog.serialization.TypeToken
import ai.koog.serialization.typeToken
import dev.nate.uiagent.agent.ANSWERED_IN_TEXT
import dev.nate.uiagent.agent.StepGate
import dev.nate.uiagent.agent.TurnLog
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.DeviceCost
import dev.nate.uiagent.secs

internal class ToolContext(val controller: DeviceController, val gate: StepGate, val log: TurnLog)

private class MissingParameter(val name: String) : RuntimeException(name)

private class ToolOutcome(val result: String, val logNote: String = "")

private const val LOGGED_ARG_MAX_CHARS = 24
private val FLAGGED_RESULTS = listOf("ERROR", "AMBIGUOUS", "NOT_FOUND")

internal abstract class DeviceTool<A>(
    descriptor: ToolDescriptor,
    argsType: TypeToken,
    private val ctx: ToolContext,
) : Tool<A, String>(argsType = argsType, resultType = typeToken<String>(), descriptor = descriptor) {

    protected val controller: DeviceController get() = ctx.controller

    protected abstract fun decode(raw: JSONObject): A
    protected abstract fun encode(args: A): JSONObject
    protected abstract fun loggedArg(args: A): String?
    protected abstract fun run(args: A): String
    protected open val isVerdict: Boolean = false

    final override fun decodeArgs(rawArgs: JSONObject, serializer: JSONSerializer): A = try {
        decode(rawArgs)
    } catch (e: MissingParameter) {
        throw IllegalArgumentException("tool '$name' requires parameter '${e.name}'")
    }

    final override fun encodeArgs(args: A, serializer: JSONSerializer): JSONObject = encode(args)
    final override fun encodeResultToString(result: String, serializer: JSONSerializer): String = result

    final override suspend fun execute(args: A): String {
        if (ctx.gate.answeringInText) return ANSWERED_IN_TEXT.also { ctx.log.tool(describe(args) + " ← not run") }
        val startedAt = System.currentTimeMillis()
        val costBefore = ctx.controller.meter.cost
        val outcome = runUnderStepContract(args)
        val elapsed = secs(System.currentTimeMillis() - startedAt)
        ctx.log.tool(describe(args) + " " + elapsed + deviceCostSince(costBefore) + resultFlag(outcome.result) + outcome.logNote)
        return outcome.result
    }

    private fun runUnderStepContract(args: A): ToolOutcome {
        val owedCriterion = ctx.gate.pendingCriterion ?: return ToolOutcome(run(args))
        if (isVerdict) {
            ctx.gate.pendingCriterion = null
            return ToolOutcome(StepGate.reportDeflection(owedCriterion), " (deflected → judge criterion first)")
        }
        val result = run(args)
        ctx.gate.pendingCriterion = null
        return ToolOutcome(result + StepGate.expectedResult(owedCriterion), " +criterion")
    }

    private fun deviceCostSince(before: DeviceCost): String =
        (ctx.controller.meter.cost - before).brief().takeIf { it.isNotEmpty() }?.joinToString(", ", " [", "]") ?: ""

    private fun describe(args: A): String {
        val arg = loggedArg(args)?.let { if (it.length > LOGGED_ARG_MAX_CHARS) it.take(LOGGED_ARG_MAX_CHARS) + "…" else it }
        return if (arg == null) "$name()" else "$name($arg)"
    }

    private fun resultFlag(result: String): String {
        val firstLine = result.lineSequence().first()
        return FLAGGED_RESULTS.firstOrNull { firstLine.startsWith(it) }?.let { " ← $it" } ?: ""
    }

    protected fun JSONObject.optional(name: String): String? = (entries[name] as? JSONPrimitive)?.contentOrNull
    protected fun JSONObject.required(name: String): String = optional(name) ?: throw MissingParameter(name)
    protected fun json(vararg fields: Pair<String, String>): JSONObject =
        JSONObject(fields.associate { (k, v) -> k to JSONPrimitive(v) })
}

internal fun param(name: String, description: String) = ToolParameterDescriptor(name, description, ToolParameterType.String)

internal abstract class NoArgsTool(descriptor: ToolDescriptor, ctx: ToolContext) :
    DeviceTool<Unit>(descriptor, typeToken<Unit>(), ctx) {
    final override fun decode(raw: JSONObject) = Unit
    final override fun encode(args: Unit) = JSONObject(emptyMap())
    final override fun loggedArg(args: Unit): String? = null
}
