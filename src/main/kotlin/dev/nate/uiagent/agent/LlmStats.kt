package dev.nate.uiagent.agent

import ai.koog.prompt.message.ResponseMetaInfo
import dev.nate.uiagent.long
import dev.nate.uiagent.secs
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class LlmStats(
    val calls: Int,
    val durationMs: Long,
    val promptTokens: Long,
    val completionTokens: Long,
    val peakPromptTokens: Long,
) {
    operator fun plus(o: LlmStats) = LlmStats(
        calls + o.calls, durationMs + o.durationMs, promptTokens + o.promptTokens,
        completionTokens + o.completionTokens, maxOf(peakPromptTokens, o.peakPromptTokens),
    )

    val tokensReported get() = promptTokens > 0 || completionTokens > 0

    fun summary(totalMs: Long? = null): String = buildString {
        append("llm $calls call").append(if (calls == 1) "" else "s")
        append(" · ").append(secs(durationMs))
        if (totalMs != null && totalMs > 0) append(" (${durationMs * 100 / totalMs}% of ${secs(totalMs)})")
        if (tokensReported) {
            append(" · prompt ${tokens(promptTokens)} tok (peak ${tokens(peakPromptTokens)})")
            append(" · completion ${tokens(completionTokens)} tok")
        } else append(" · tokens not reported by the endpoint")
    }

    companion object {
        fun sum(parts: Iterable<LlmStats?>): LlmStats? = parts.filterNotNull().takeIf { it.isNotEmpty() }?.reduce { a, b -> a + b }

        fun tokens(n: Long): String = when {
            n < 1_000 -> n.toString()
            n < 1_000_000 -> "%.1fk".format(n / 1000.0)
            else -> "%.1fM".format(n / 1_000_000.0)
        }
    }
}

internal class TurnLog(private val sink: (String) -> Unit) {
    var turns: Int = 0
        private set
    private var llmStartedAt = 0L
    private var lastLlmMs = 0L
    private var turnAwaitsFlush = false
    private val toolParts = mutableListOf<String>()
    private var lastTurnTokens: String? = null
    private var llmMsTotal = 0L
    private var promptTokens = 0L
    private var completionTokens = 0L
    private var peakPromptTokens = 0L

    val stats: LlmStats get() = LlmStats(turns, llmMsTotal, promptTokens, completionTokens, peakPromptTokens)

    fun reset() {
        turns = 0
        turnAwaitsFlush = false
        toolParts.clear()
        llmMsTotal = 0
        promptTokens = 0
        completionTokens = 0
        peakPromptTokens = 0
        lastTurnTokens = null
        lastLlmMs = 0
        llmStartedAt = 0
    }

    fun llmStarted() {
        flush()
        llmStartedAt = System.currentTimeMillis()
    }

    fun llmCompleted(toolCalls: Int, usage: ResponseMetaInfo?) {
        turns++
        lastLlmMs = System.currentTimeMillis() - llmStartedAt
        llmMsTotal += lastLlmMs
        turnAwaitsFlush = true
        val prompt = usage?.inputTokensCount?.toLong()
        val completion = usage?.outputTokensCount?.toLong()
        if (prompt != null) {
            promptTokens += prompt
            peakPromptTokens = maxOf(peakPromptTokens, prompt)
        }
        if (completion != null) completionTokens += completion
        val usageReported = prompt != null || completion != null
        lastTurnTokens = if (usageReported) "${LlmStats.tokens(prompt ?: 0)}→${LlmStats.tokens(completion ?: 0)} tok" else null
        if (toolCalls == 0) toolParts += "text reply, no tool call"
    }

    fun tool(part: String) {
        toolParts += part
    }

    fun toolFailed(toolName: String) = tool("$toolName() ← ERROR")

    fun flush() {
        if (!turnAwaitsFlush) return
        val tokens = lastTurnTokens?.let { " [$it]" } ?: ""
        sink("turn $turns: llm ${secs(lastLlmMs)}$tokens → ${toolParts.joinToString(", ")}")
        toolParts.clear()
        turnAwaitsFlush = false
    }
}

fun llmJson(l: LlmStats): JsonObject = buildJsonObject {
    put("calls", l.calls)
    put("durationMs", l.durationMs)
    put("promptTokens", l.promptTokens)
    put("completionTokens", l.completionTokens)
    put("peakPromptTokens", l.peakPromptTokens)
}

fun llmFromJson(o: JsonObject?): LlmStats? {
    o ?: return null
    fun count(key: String) = o.long(key) ?: 0L
    return LlmStats(count("calls").toInt(), count("durationMs"), count("promptTokens"), count("completionTokens"), count("peakPromptTokens"))
}
