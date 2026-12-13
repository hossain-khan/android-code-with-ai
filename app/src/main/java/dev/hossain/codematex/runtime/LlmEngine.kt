package dev.hossain.codematex.runtime

import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.data.model.ModelConfig

/**
 * High-level on-device Large Language Model execution engine.
 *
 * Interfaces with the LiteRT-LM runtime to manage model initialization, hardware acceleration,
 * conversation session resets, history restoration, and token streaming.
 */
interface LlmEngine {
    /**
     * Initializes the LLM engine for the model at [modelPath] using [backend] acceleration.
     */
    suspend fun initialize(
        modelPath: String,
        backend: Backend = Backend.CPU,
        systemInstruction: String? = null,
        config: ModelConfig = ModelConfig(),
    )

    /**
     * Streams inference tokens for [input] on the active conversation session.
     */
    suspend fun runInference(
        input: String,
        onToken: (partialResult: String, done: Boolean) -> Unit,
    )

    /**
     * Runs inference on a temporary conversation that is isolated from the active chat
     * conversation. The loaded engine is reused, so no second model is loaded. The temporary
     * conversation is closed before this method returns.
     */
    suspend fun runInferenceIsolated(
        input: String,
        systemInstruction: String? = null,
        config: ModelConfig = ModelConfig(),
        onToken: (partialResult: String, done: Boolean) -> Unit,
    )

    /**
     * Cancels any currently active token generation process.
     */
    fun stop()

    /**
     * Replaces the active conversation with a new conversation session using [systemInstruction] and [config].
     */
    suspend fun resetConversation(
        systemInstruction: String? = null,
        config: ModelConfig = ModelConfig(),
    )

    /**
     * Replays prior [messages] into the model's KV-cache context, keeping only the newest turns
     * that fit within the engine's context window.
     *
     * @param messages Prior conversation messages in chronological order.
     * @param priorSummary Optional compaction summary seeded ahead of [messages] and counted
     *   against the context budget.
     * @return how many messages were restored and how many older messages were dropped.
     */
    suspend fun restoreHistory(
        messages: List<ChatMessage>,
        priorSummary: String? = null,
    ): HistoryRestoreResult

    /**
     * Returns the currently active execution [Backend] (CPU, GPU, or NPU), or `null` if uninitialized.
     */
    fun getActiveBackend(): Backend?

    /**
     * Returns `true` if a model engine session is currently initialized and residing in memory.
     */
    fun isInitialized(): Boolean = getActiveBackend() != null

    /**
     * Returns `true` if the conversation handle was cancelled or invalid and needs
     * history to be restored via [restoreHistory] before running subsequent inference.
     */
    fun needsHistoryRestoration(): Boolean

    /**
     * Returns `true` if the specific model at [modelPath] is currently loaded in memory.
     * When `true`, subsequent initializations can reuse the compiled in-memory engine without
     * allocating additional device RAM.
     */
    fun isModelLoaded(modelPath: String): Boolean = isInitialized()

    /**
     * Closes active conversations and releases native C++ memory allocations and engine handles.
     *
     * Suspends because it first cancels any in-flight inference and then closes the native handles
     * while holding the engine's serialization lock, so it can never free native memory out from
     * under a running `sendMessageAsync` call (see issue #307).
     */
    suspend fun cleanup()

    /**
     * Returns the number of tokens currently held in the active conversation's context, or
     * `null` when there is no conversation or the native count is unavailable.
     *
     * This reads the native conversation and therefore acquires [engineMutex] with `tryLock`.
     * If another operation currently owns the lock (streaming inference, reset, or cleanup), the
     * last known count is returned instead of blocking the caller. This keeps the read from
     * racing [cleanup] and freeing native memory mid-read.
     */
    fun currentTokenCount(): Int?

    /**
     * Returns the last successfully read token count without touching native state. Use this for
     * post-turn snapshots where [currentTokenCount] already ran under the engine lock.
     */
    fun cachedTokenCount(): Int? = currentTokenCount()

    /**
     * Returns the context window size (`maxNumTokens`) the active engine was created with, or
     * `null` when no engine is initialized.
     */
    fun maxContextTokens(): Int?

    /**
     * Hardware execution acceleration backends supported by the on-device runtime.
     */
    enum class Backend {
        CPU,
        GPU,
        NPU,
    }
}

/**
 * Outcome of [LlmEngine.restoreHistory].
 *
 * @property restoredMessageCount Messages seeded into the new conversation.
 * @property droppedMessageCount Older messages that no longer fit the context window.
 */
data class HistoryRestoreResult(
    val restoredMessageCount: Int,
    val droppedMessageCount: Int,
)
