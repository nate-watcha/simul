package dev.nate.uiagent.agent

import ai.koog.prompt.executor.clients.openai.OpenAIChatParams
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.clients.retry.RetryConfig
import ai.koog.prompt.executor.clients.retry.RetryablePattern
import ai.koog.prompt.executor.clients.retry.RetryingLLMClient
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.time.Duration.Companion.seconds

object SimulLlm {
    init {
        KotlinLoggingConfiguration.logStartupMessage = false
    }

    const val DEFAULT_MODEL = "qwen"

    fun model(id: String = DEFAULT_MODEL): LLModel = LLModel(
        // Never OpenAILLMProvider directly: touching the subclass first trips Koog's class-init cycle and leaves this null.
        provider = LLMProvider.OpenAI,
        id = id,
        capabilities = listOf(
            LLMCapability.Completion,
            LLMCapability.Tools,
            LLMCapability.Temperature,
            LLMCapability.OpenAIEndpoint.Completions,
        ),
    )

    const val THINKING_BY_DEFAULT = true

    fun params(thinking: Boolean = THINKING_BY_DEFAULT): OpenAIChatParams = OpenAIChatParams(
        temperature = 0.0,
        additionalProperties = mapOf(
            "chat_template_kwargs" to buildJsonObject { put("enable_thinking", JsonPrimitive(thinking)) },
        ),
    )

    fun executor(baseUrl: String, apiKey: String? = null, onThrottled: () -> Unit = {}): PromptExecutor {
        val client = OpenAILLMClient(
            apiKey = apiKey ?: "",
            settings = OpenAIClientSettings(
                baseUrl = baseUrl.trimEnd('/'),
            )
        )
        return MultiLLMPromptExecutor(RetryingLLMClient(client, askAgainOnlyAfter429(onThrottled)))
    }

    private val STATUS_429 = Regex("Status code: 429\\b")

    private fun askAgainOnlyAfter429(onThrottled: () -> Unit): RetryConfig {
        val throttled = RetryablePattern.Custom { error -> STATUS_429.containsMatchIn(error).also { if (it) onThrottled() } }
        return RetryConfig(maxAttempts = 6, initialDelay = 1.seconds, maxDelay = 8.seconds, retryablePatterns = listOf(throttled), retryAfterExtractor = null)
    }
}
