package com.example.ai

data class LlmToolDefinition(
    val name: String,
    val openApiJson: String
)

data class LlmToolCall(
    val name: String,
    val arguments: Map<String, Any?>
)

data class LlmToolResponse(
    val name: String,
    val responseJson: String
)

data class LlmHistoryMessage(
    val isUser: Boolean,
    val text: String
)

data class LlmResponse(
    val text: String,
    val toolCalls: List<LlmToolCall> = emptyList(),
    val finishReason: String? = null
)

class ContextWindowFullException(
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)

interface LocalLlmSession : AutoCloseable {
    suspend fun sendUserMessage(text: String, enableThinking: Boolean = false): LlmResponse
    suspend fun sendToolResponses(
        responses: List<LlmToolResponse>,
        enableThinking: Boolean = false
    ): LlmResponse

    fun cancelCurrent()
}

interface LocalLlmRuntime : AutoCloseable {
    val isLoaded: Boolean
    val loadedModelId: String?
    val activeBackendLabel: String?

    suspend fun loadModel(
        spec: LocalModelSpec,
        modelFilePath: String,
        preferCpuOnly: Boolean = false
    )

    suspend fun createSession(
        systemInstruction: String,
        tools: List<LlmToolDefinition>,
        initialHistory: List<LlmHistoryMessage> = emptyList(),
        maxOutputTokens: Int = 512
    ): LocalLlmSession

    fun unload()
}
