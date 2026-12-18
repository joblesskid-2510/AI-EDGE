package com.example.ai

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LiteRtLmJniException
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class LiteRtLmRuntime(
    private val context: Context
) : LocalLlmRuntime {

    private val mutex = Mutex()
    private var engine: Engine? = null
    private var currentSpec: LocalModelSpec? = null
    private var backendLabel: String? = null

    override val isLoaded: Boolean
        get() = engine != null

    override val loadedModelId: String?
        get() = currentSpec?.id

    override val activeBackendLabel: String?
        get() = backendLabel

    override suspend fun loadModel(
        spec: LocalModelSpec,
        modelFilePath: String,
        preferCpuOnly: Boolean
    ) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                unloadLocked()
                val file = File(modelFilePath)
                require(file.exists() && file.length() > 0L) {
                    "Model file not found at $modelFilePath"
                }

                Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
                val cacheDir = File(context.cacheDir, "litertlm_cache").apply {
                    if (!exists()) mkdirs()
                }.absolutePath

                val tryGpu = spec.preferredBackend == PreferredBackend.GPU_WITH_CPU_FALLBACK && !preferCpuOnly
                var initializedEngine: Engine? = null
                var resolvedBackend = "CPU"

                if (tryGpu) {
                    val gpuAttempt = runCatching {
                        val gpuEngine = Engine(
                            EngineConfig(
                                modelPath = file.absolutePath,
                                backend = Backend.GPU(),
                                maxNumTokens = spec.maxContextTokens,
                                cacheDir = cacheDir
                            )
                        )
                        gpuEngine.initialize()
                        gpuEngine
                    }
                    if (gpuAttempt.isSuccess) {
                        initializedEngine = gpuAttempt.getOrNull()
                        resolvedBackend = "GPU"
                    }
                }

                if (initializedEngine == null) {
                    val cpuEngine = Engine(
                        EngineConfig(
                            modelPath = file.absolutePath,
                            backend = Backend.CPU(),
                            maxNumTokens = spec.maxContextTokens,
                            cacheDir = cacheDir
                        )
                    )
                    try {
                        cpuEngine.initialize()
                        initializedEngine = cpuEngine
                        resolvedBackend = "CPU"
                    } catch (t: Throwable) {
                        runCatching { cpuEngine.close() }
                        throw t
                    }
                }

                engine = initializedEngine
                currentSpec = spec
                backendLabel = resolvedBackend
            }
        }
    }

    override suspend fun createSession(
        systemInstruction: String,
        tools: List<LlmToolDefinition>,
        initialHistory: List<LlmHistoryMessage>,
        maxOutputTokens: Int
    ): LocalLlmSession = withContext(Dispatchers.IO) {
        mutex.withLock {
            val activeEngine = engine ?: throw IllegalStateException("Local AI model is not loaded.")
            val toolProviders = tools.map { def ->
                tool(object : OpenApiTool {
                    override fun getToolDescriptionJsonString(): String = def.openApiJson
                    override fun execute(paramsJsonString: String): String = "{}"
                })
            }
            val historyMessages = initialHistory.map { msg ->
                if (msg.isUser) Message.user(msg.text) else Message.model(msg.text)
            }
            val config = ConversationConfig(
                systemInstruction = Contents.of(systemInstruction),
                initialMessages = historyMessages,
                tools = toolProviders,
                samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.2),
                automaticToolCalling = false,
                maxOutputToken = maxOutputTokens,
                thinkingConfig = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 256),
                extraContext = mapOf("enable_thinking" to false)
            )
            val conversation = activeEngine.createConversation(config)
            LiteRtConversationSession(conversation, mutex, currentSpec?.supportsThinking == true)
        }
    }

    override fun unload() {
        runCatching {
            val eng = engine
            engine = null
            currentSpec = null
            backendLabel = null
            eng?.close()
        }
    }

    private fun unloadLocked() {
        runCatching { engine?.close() }
        engine = null
        currentSpec = null
        backendLabel = null
    }

    override fun close() {
        unload()
    }
}

private class LiteRtConversationSession(
    private val conversation: Conversation,
    private val mutex: Mutex,
    private val supportsThinking: Boolean
) : LocalLlmSession {

    override suspend fun sendUserMessage(text: String, enableThinking: Boolean): LlmResponse =
        sendInternal(Message.user(text), enableThinking)

    override suspend fun sendToolResponses(
        responses: List<LlmToolResponse>,
        enableThinking: Boolean
    ): LlmResponse {
        val contents = Contents.of(
            responses.map { Content.ToolResponse(it.name, it.responseJson) }
        )
        return sendInternal(Message.tool(contents), enableThinking)
    }

    private suspend fun sendInternal(message: Message, enableThinking: Boolean): LlmResponse =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    val useThinking = supportsThinking && enableThinking
                    val thinkingCfg = if (supportsThinking) {
                        ThinkingConfig(
                            enableThinking = useThinking,
                            thinkingTokenBudget = if (useThinking) 256 else -1
                        )
                    } else {
                        null
                    }
                    val reply = conversation.sendMessage(
                        message = message,
                        extraContext = mapOf("enable_thinking" to useThinking),
                        thinkingConfig = thinkingCfg
                    )
                    val calls = reply.toolCalls.map { tc ->
                        LlmToolCall(name = tc.name, arguments = tc.arguments)
                    }
                    LlmResponse(
                        text = reply.toString(),
                        toolCalls = calls,
                        finishReason = reply.finishReason
                    )
                } catch (e: LiteRtLmJniException) {
                    val msg = e.message.orEmpty()
                    if (msg.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
                        msg.contains("max_tokens", ignoreCase = true) ||
                        msg.contains("context", ignoreCase = true) ||
                        msg.contains("kv", ignoreCase = true)
                    ) {
                        throw ContextWindowFullException(
                            msg.ifBlank { "Context window full" },
                            e
                        )
                    }
                    throw e
                }
            }
        }

    override fun cancelCurrent() {
        runCatching { conversation.cancelProcess() }
    }

    override fun close() {
        runCatching { conversation.close() }
    }
}
