package dev.hossain.codematex.runtime

import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.data.model.ModelConfig
import dev.hossain.codematex.runtime.LlmEngine

class FakeLlmEngine : LlmEngine {
    var responseTokens: List<String> = listOf("test response")
    var initializeCalls = 0
    var resetCalls = 0
    var stopCalls = 0
    var cleanupCalls = 0
    var restoreHistoryCalls = 0
    var isolatedInferenceCalls = 0
    var runInferenceCalls = 0
    var lastInput: String? = null
    var lastConfig: ModelConfig? = null
    var shouldThrow: Exception? = null
    var backendFailureBackend: LlmEngine.Backend? = null
    var backendFailureBackends: List<LlmEngine.Backend> = emptyList()
    var lastSystemInstruction: String? = null
    var needsHistoryRestorationValue: Boolean = false

    override fun needsHistoryRestoration(): Boolean = needsHistoryRestorationValue

    override suspend fun initialize(
        modelPath: String,
        backend: LlmEngine.Backend,
        systemInstruction: String?,
        config: ModelConfig,
    ) {
        if (shouldThrow != null) throw shouldThrow!!
        initializeCalls++
        lastConfig = config
        lastSystemInstruction = systemInstruction
        needsHistoryRestorationValue = false
        if (modelPath == DEV_STUB_MODEL_PATH) {
            isInitializedValue = false
            return
        }
        isInitializedValue = true
        loadedModelPath = modelPath
        activeBackendValue = backend
    }

    override suspend fun runInference(
        input: String,
        onToken: (partialResult: String, done: Boolean) -> Unit,
    ) {
        lastInput = input
        runInferenceCalls++
        if (shouldThrow != null) throw shouldThrow!!

        val failingBackend =
            backendFailureBackends.getOrNull(runInferenceCalls - 1)
                ?: backendFailureBackend?.takeIf { runInferenceCalls == 1 }
        if (failingBackend != null) {
            throw BackendFailureException(failingBackend, RuntimeException("Backend $failingBackend failed"))
        }

        responseTokens.forEachIndexed { index, token ->
            onToken(token, index == responseTokens.lastIndex)
        }
    }

    var lastIsolatedConfig: ModelConfig? = null

    override suspend fun runInferenceIsolated(
        input: String,
        systemInstruction: String?,
        config: ModelConfig,
        onToken: (partialResult: String, done: Boolean) -> Unit,
    ) {
        isolatedInferenceCalls++
        lastIsolatedConfig = config
        runInference(input, onToken)
    }

    override fun stop() {
        stopCalls++
        needsHistoryRestorationValue = true
    }

    override suspend fun resetConversation(
        systemInstruction: String?,
        config: ModelConfig,
    ) {
        resetCalls++
        lastSystemInstruction = systemInstruction
        needsHistoryRestorationValue = false
    }

    var restoredMessages = mutableListOf<List<ChatMessage>>()
        private set

    var restoredSummaries = mutableListOf<String?>()
        private set

    var restoreHistoryThrows: Exception? = null

    override suspend fun restoreHistory(
        messages: List<ChatMessage>,
        priorSummary: String?,
    ): HistoryRestoreResult {
        restoreHistoryCalls++
        restoreHistoryThrows?.let {
            needsHistoryRestorationValue = true
            throw it
        }
        val restored =
            if (messages.size > restoreMessageLimit) {
                messages.takeLast(restoreMessageLimit)
            } else {
                messages
            }
        restoredMessages.add(restored)
        restoredSummaries.add(priorSummary)
        needsHistoryRestorationValue = false
        return HistoryRestoreResult(
            restoredMessageCount = restored.size,
            droppedMessageCount = messages.size - restored.size,
        )
    }

    /** Simulates a bounded context window so callers can observe dropped messages. */
    var restoreMessageLimit: Int = Int.MAX_VALUE

    var activeBackendValue: LlmEngine.Backend? = LlmEngine.Backend.CPU

    override fun getActiveBackend(): LlmEngine.Backend? = activeBackendValue

    var currentTokenCountValue: Int? = null
    var maxContextTokensValue: Int? = null

    override fun currentTokenCount(): Int? = currentTokenCountValue

    override fun cachedTokenCount(): Int? = currentTokenCountValue

    override fun maxContextTokens(): Int? = maxContextTokensValue

    var isInitializedValue: Boolean = true
    var loadedModelPath: String? = null

    override fun isInitialized(): Boolean = isInitializedValue

    override fun isModelLoaded(modelPath: String): Boolean = isInitializedValue && (loadedModelPath == modelPath)

    var cleanupThrows: Exception? = null

    override suspend fun cleanup() {
        if (cleanupThrows != null) throw cleanupThrows!!
        cleanupCalls++
        isInitializedValue = false
        loadedModelPath = null
    }
}
