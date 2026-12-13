package dev.hossain.codematex.runtime

import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.LiteRtLmJniException
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.data.model.ModelConfig
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Sentinel path used in dev mode to skip loading the real LiteRT-LM engine.
 */
internal const val DEV_STUB_MODEL_PATH = "/dev/null"

/**
 * Implementation of [LlmEngine] that orchestrates on-device LLM inference using Google's LiteRT-LM.
 *
 * LiteRT (formerly TensorFlow Lite) is optimized for edge AI workloads.
 * For hardware acceleration details and performance optimization guidelines, see:
 * - Google AI Edge LiteRT: https://ai.google.dev/edge/litert
 * - TensorFlow Lite GPU Delegate: https://www.tensorflow.org/lite/performance/gpu#android
 * - Google AI Edge LiteRT-LM: https://github.com/google-ai-edge/LiteRT-LM
 *
 * @param llmEngineFactory Factory responsible for creating the native engine session with
 * hardware backend fallback. Consolidating fallback logic in the factory keeps this class
 * focused on inference orchestration and prevents duplication across initialization,
 * inference, and history restoration.
 */
class LlmEngineImpl(
    private val llmEngineFactory: LlmEngineFactory,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : LlmEngine {
    @Volatile
    private var engine: InferenceEngine? = null

    @Volatile
    private var conversation: InferenceConversation? = null
    private var currentModelPath: String = ""
    private var currentSystemInstruction: String? = null
    private var currentConfig: ModelConfig = ModelConfig()

    @Volatile
    private var activeBackend: LlmEngine.Backend? = null
    private var activeCallback: MessageCallback? = null

    @Volatile
    private var isConversationCancelled = false
    private val isExecutingInference = AtomicBoolean(false)

    /** Last successfully read native token count, used when [engineMutex] is busy. */
    @Volatile
    private var lastKnownTokenCount: Int? = null

    /** `maxNumTokens` the active engine was created with, or `null` when unloaded. */
    @Volatile
    private var currentMaxTokens: Int? = null

    /**
     * Serializes all engine operations. LiteRT-LM does not support concurrent
     * [sendMessageAsync] calls on the same [com.google.ai.edge.litertlm.Conversation];
     * this mutex prevents interleaving initialization, inference, reset, and history
     * restoration from multiple coroutines.
     */
    private val engineMutex = Mutex()

    override fun getActiveBackend(): LlmEngine.Backend? = activeBackend

    override fun currentTokenCount(): Int? {
        // A cancelled conversation may still be unwinding native streaming; reading it now would
        // violate the "no reads mid-stream" contract. Serve the cached value until it is recreated.
        if (isConversationCancelled) return lastKnownTokenCount
        if (!engineMutex.tryLock()) {
            // Another operation owns the lock (streaming, reset, or cleanup); never block a UI
            // caller and never read native state that cleanup may be freeing right now.
            return lastKnownTokenCount
        }
        return try {
            // Re-check after acquiring the lock: cancellation can be signalled while this caller
            // was waiting for the mutex, and the conversation may still be unwinding.
            if (isConversationCancelled) {
                lastKnownTokenCount
            } else {
                // A failed read must not erase a previously successful value.
                readTokenCountLocked() ?: lastKnownTokenCount
            }
        } finally {
            engineMutex.unlock()
        }
    }

    override fun cachedTokenCount(): Int? = lastKnownTokenCount

    override fun maxContextTokens(): Int? = currentMaxTokens.takeIf { engine != null }

    override fun isInitialized(): Boolean = engine != null

    override fun needsHistoryRestoration(): Boolean = isConversationCancelled || conversation == null

    override fun isModelLoaded(modelPath: String): Boolean = engine != null && currentModelPath == modelPath

    /**
     * Initializes the LiteRT LLM engine.
     *
     * Hardware backend fallback is delegated to [llmEngineFactory], which tries the preferred
     * backend and falls back through NPU -> GPU -> CPU as needed.
     */
    override suspend fun initialize(
        modelPath: String,
        backend: LlmEngine.Backend,
        systemInstruction: String?,
        config: ModelConfig,
    ) = engineMutex.withLock {
        if (modelPath == DEV_STUB_MODEL_PATH) {
            Timber.w("LlmEngineImpl: Stub model detected - skipping LiteRT-LM initialization")
            return@withLock
        }

        // If the model is already loaded in memory, reuse the compiled engine and only reset the conversation.
        // This avoids reloading multi-gigabyte model weights from disk and recompiling delegates (~5ms vs ~5000ms).
        if (engine != null && currentModelPath == modelPath) {
            Timber.d("LlmEngineImpl [IN_MEMORY_REUSE]: Reusing already loaded in-memory engine for modelPath=$modelPath")
            currentSystemInstruction = systemInstruction
            currentConfig = config
            // The engine was already created with its original maxNumTokens. Reusing it does not
            // resize the native context, so keep reporting the original limit.
            resetConversationLocked(systemInstruction, config)
            return@withLock
        }

        if (engine != null) {
            Timber.d(
                "LlmEngineImpl [MODEL_SWITCH]: Switching model from '%s' to '%s'. Cleaning up previous native engine from RAM...",
                currentModelPath,
                modelPath,
            )
        } else {
            Timber.d(
                "LlmEngineImpl [INIT]: Initializing model at '%s' with preferredBackend=%s",
                modelPath,
                backend,
            )
        }

        cleanupLocked()
        currentModelPath = modelPath
        currentSystemInstruction = systemInstruction
        currentConfig = config
        currentMaxTokens = config.maxTokens

        var session: LlmEngineSession? = null
        try {
            session =
                llmEngineFactory.createSession(
                    modelPath = modelPath,
                    preferredBackend = backend,
                    systemInstruction = systemInstruction,
                    config = config,
                )

            currentCoroutineContext().ensureActive()

            engine = session.engine
            conversation = session.conversation
            activeBackend = session.backend
            currentMaxTokens = config.maxTokens
            lastKnownTokenCount = null
            Timber.d(
                "LlmEngineImpl [INIT_COMPLETE]: Successfully initialized model '%s' with activeBackend=%s",
                modelPath,
                activeBackend,
            )
        } catch (e: CancellationException) {
            Timber.i("LlmEngineImpl [INIT_CANCELLED]: Model initialization was cancelled for '%s'", modelPath)
            session?.close()
            cleanupLocked()
            throw e
        }
    }

    override suspend fun runInference(
        input: String,
        onToken: (partialResult: String, done: Boolean) -> Unit,
    ) = engineMutex.withLock {
        if (engine == null) {
            throw IllegalStateException("LLM engine is not initialized. Please wait for model initialization to complete.")
        }

        if (isConversationCancelled || conversation == null) {
            Timber.d("LlmEngineImpl [RECREATE_CONVERSATION]: Recreating native conversation handle following cancellation")
            resetConversationLocked(currentSystemInstruction, currentConfig)
        }

        try {
            executeInference(input, onToken)
            // Side effect only: a transient failure must not clear the last known value.
            readTokenCountLocked()
            return@withLock
        } catch (e: CancellationException) {
            isConversationCancelled = true
            Timber.d("LlmEngineImpl: Inference was cancelled by user")
            throw e
        } catch (e: java.util.concurrent.CancellationException) {
            isConversationCancelled = true
            Timber.d("LlmEngineImpl: Inference was cancelled by user (Java CancellationException)")
            throw e
        } catch (e: BackendFailureException) {
            if (e.failedBackend != LlmEngine.Backend.CPU) {
                Timber.w(
                    e,
                    "LlmEngineImpl: Inference failed on ${e.failedBackend}. Creating fallback session...",
                )
                recreateSessionAfterFailure(e.failedBackend)
            }
            // Re-throw so the orchestrator can signal the presenter to discard partial output
            // before retrying on the newly-created fallback session.
            throw e
        }
    }

    override suspend fun runInferenceIsolated(
        input: String,
        systemInstruction: String?,
        config: ModelConfig,
        onToken: (partialResult: String, done: Boolean) -> Unit,
    ) = engineMutex.withLock {
        check(engine != null) {
            "LLM engine is not initialized. Please wait for model initialization to complete."
        }

        // Create a conversation that is separate from the active chat conversation so that
        // summary prompts and responses cannot pollute the user's live context. The loaded
        // engine is reused, so no second model is loaded. A failure here intentionally does
        // NOT fall back to CPU and does NOT touch the active chat session.
        val isolatedConversation =
            createConversationLocked(systemInstruction, config)
                ?: throw IllegalStateException("Failed to create isolated conversation")

        try {
            executeInferenceOnConversation(
                input = input,
                conv = isolatedConversation,
                onToken = onToken,
                backend = activeBackend ?: LlmEngine.Backend.CPU,
            )
        } finally {
            closeQuietly(isolatedConversation)
        }
    }

    private suspend fun recreateSessionAfterFailure(failedBackend: LlmEngine.Backend) {
        val engineToClose = engine
        val conversationToClose = conversation
        // Immediately release the failed hardware engine and conversation before allocating
        // the fallback session so memory-constrained devices do not spike to 2x model RAM.
        engine = null
        conversation = null
        activeBackend = null
        // The attached conversation is gone; its count must not survive a failed fallback.
        lastKnownTokenCount = null
        closeQuietly(conversationToClose)
        closeQuietly(engineToClose)

        try {
            val session =
                llmEngineFactory.createFallbackSession(
                    modelPath = currentModelPath,
                    failedBackend = failedBackend,
                    systemInstruction = currentSystemInstruction,
                    config = currentConfig,
                )
            engine = session.engine
            conversation = session.conversation
            activeBackend = session.backend
            // The fallback engine is created with the currently configured limit.
            currentMaxTokens = currentConfig.maxTokens
        } catch (e: Throwable) {
            engine = null
            conversation = null
            activeBackend = null
            lastKnownTokenCount = null
            throw e
        }
    }

    private suspend fun executeInference(
        input: String,
        onToken: (partialResult: String, done: Boolean) -> Unit,
    ) {
        val conv =
            conversation
                ?: throw IllegalStateException("Engine not initialized. Call initialize() first.")
        executeInferenceOnConversation(input, conv, onToken)
    }

    private suspend fun executeInferenceOnConversation(
        input: String,
        conv: InferenceConversation,
        onToken: (partialResult: String, done: Boolean) -> Unit,
        backend: LlmEngine.Backend = activeBackend ?: LlmEngine.Backend.CPU,
    ) {
        withContext(dispatcher) {
            isExecutingInference.set(true)
            Timber.d(
                "LlmEngineImpl [INFERENCE_START]: model='%s', backend=%s, inputChars=%d",
                currentModelPath,
                backend,
                input.length,
            )
            try {
                suspendCancellableCoroutine<Unit> { cont ->
                    val callback =
                        SafeCallback(
                            cont = cont,
                            backend = backend,
                            onContent = { text -> onToken(text, false) },
                            onTerminal = { onToken("", true) },
                        )
                    activeCallback = callback
                    conv.sendMessageAsync(input, callback)
                    cont.invokeOnCancellation {
                        callback.cancel()
                        cancelNativeProcess(conv)
                    }
                }
            } finally {
                isExecutingInference.set(false)
                Timber.d(
                    "LlmEngineImpl [INFERENCE_END]: model='%s', cancelled=%s",
                    currentModelPath,
                    isConversationCancelled,
                )
            }
        }
    }

    override fun stop() {
        if (isExecutingInference.get()) {
            isConversationCancelled = true
            Timber.d("LlmEngineImpl [STOP]: Cancelling in-flight inference for model='%s'", currentModelPath)
        } else {
            Timber.d("LlmEngineImpl [STOP]: No in-flight inference for model='%s'", currentModelPath)
        }
        try {
            conversation?.cancelProcess()
        } catch (throwable: Throwable) {
            logCallbackFailure(throwable, "LlmEngineImpl: Error cancelling process on conversation")
        }
    }

    override suspend fun resetConversation(
        systemInstruction: String?,
        config: ModelConfig,
    ) = engineMutex.withLock {
        resetConversationLocked(systemInstruction, config)
    }

    /**
     * Reads the live native token count while the caller holds [engineMutex]. Returns `null`
     * when no conversation exists or the runtime cannot report a count.
     */
    private fun readTokenCountLocked(): Int? {
        val conv = conversation ?: return null
        return try {
            conv.getTokenCount().takeIf { it >= 0 }?.also { lastKnownTokenCount = it }
        } catch (e: Exception) {
            // The runtime cannot report a count (unsupported model, JNI failure). Never let this
            // escape: callers use it for telemetry, not for control flow.
            Timber.w(e, "LlmEngineImpl: Unable to read native token count")
            null
        }
    }

    /**
     * Internal version of [resetConversation] that must be called while already
     * holding [engineMutex]. Used by [initialize] when reusing an in-memory engine.
     */
    private fun resetConversationLocked(
        systemInstruction: String?,
        config: ModelConfig,
    ) {
        currentSystemInstruction = systemInstruction
        currentConfig = config
        val oldConversation = conversation
        // Clear the field before closing so that a Throwable escaping close() (closeQuietly only
        // catches Exception) cannot leave a dangling reference. If recreation subsequently throws,
        // the conversation remains null and will be recreated on the next request.
        conversation = null
        // Detaching the old conversation invalidates its count. Clear it before closing and before
        // recreating so a failed recreation cannot leave a stale value behind.
        lastKnownTokenCount = null
        closeQuietly(oldConversation)
        conversation = createConversationLocked(systemInstruction, config)
        isConversationCancelled = false
    }

    /**
     * Creates a new [InferenceConversation] from the currently loaded engine. Must be called
     * while holding [engineMutex]. Returns `null` if no engine is loaded.
     */
    private fun createConversationLocked(
        systemInstruction: String?,
        config: ModelConfig,
    ): InferenceConversation? {
        val loadedEngine = engine ?: return null

        val samplerConfig =
            SamplerConfig(
                topK = config.topK,
                topP = config.topP.toDouble(),
                temperature = config.temperature.toDouble(),
            )

        val conversationConfig =
            ConversationConfig(
                systemInstruction =
                    systemInstruction?.let {
                        Contents.of(
                            Content
                                .Text(it),
                        )
                    },
                samplerConfig = samplerConfig,
            )

        return loadedEngine.createConversation(conversationConfig)
    }

    override suspend fun restoreHistory(
        messages: List<ChatMessage>,
        priorSummary: String?,
    ): HistoryRestoreResult =
        engineMutex.withLock {
            if (engine == null) return@withLock HistoryRestoreResult(0, 0)

            if (isConversationCancelled || conversation == null) {
                Timber.d(
                    "LlmEngineImpl [RECREATE_CONVERSATION]: Recreating native conversation handle following cancellation before history restore",
                )
                resetConversationLocked(currentSystemInstruction, currentConfig)
            }

            // HistoryBudgeter owns the User/Agent filtering rule; pass the raw history through.
            val plan =
                HistoryBudgeter.selectForRestore(
                    systemPrompt = currentSystemInstruction,
                    messages = messages,
                    maxTokens = currentMaxTokens ?: 0,
                    priorSummary = priorSummary,
                )
            if (plan.droppedMessageCount > 0) {
                Timber.w(
                    "LlmEngineImpl [HISTORY_RESTORE_BUDGET]: Dropped %d of %d messages to fit %d tokens" +
                        if (plan.truncatedNewestMessage) " (newest message truncated)" else "",
                    plan.droppedMessageCount,
                    plan.messages.size + plan.droppedMessageCount,
                    currentMaxTokens ?: 0,
                )
            }
            if (plan.messages.isEmpty() && priorSummary.isNullOrBlank()) {
                return@withLock HistoryRestoreResult(0, plan.droppedMessageCount)
            }

            return@withLock restoreWithFallback(plan, priorSummary)
        }

    /**
     * Seeds the conversation with [plan], retrying on a new backend when the current one fails.
     * Must be called while holding [engineMutex].
     */
    private suspend fun restoreWithFallback(
        plan: HistoryRestorePlan,
        priorSummary: String? = null,
    ): HistoryRestoreResult {
        while (true) {
            try {
                executeRestoreHistory(plan.messages, plan.droppedMessageCount, priorSummary)
                // Side effect only: a transient failure must not clear the last known value.
                readTokenCountLocked()
                return HistoryRestoreResult(plan.messages.size, plan.droppedMessageCount)
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: BackendFailureException) {
                if (e.failedBackend == LlmEngine.Backend.CPU) {
                    isConversationCancelled = true
                    throw e
                }
                Timber.w(
                    e,
                    "LlmEngineImpl: History restoration failed on ${e.failedBackend}. Creating fallback session...",
                )
                recreateSessionAfterFailure(e.failedBackend)
            } catch (e: Throwable) {
                isConversationCancelled = true
                throw e
            }
        }
    }

    private suspend fun executeRestoreHistory(
        priorMessages: List<ChatMessage>,
        droppedMessageCount: Int,
        priorSummary: String? = null,
    ) {
        val conv = conversation ?: return
        executeRestoreHistoryOnConversation(priorMessages, droppedMessageCount, conv, priorSummary)
    }

    private suspend fun executeRestoreHistoryOnConversation(
        priorMessages: List<ChatMessage>,
        droppedMessageCount: Int,
        conv: InferenceConversation,
        priorSummary: String? = null,
    ) {
        Timber.d("LlmEngineImpl: Restoring ${priorMessages.size} prior messages to conversation context")

        val contextPrompt =
            buildString {
                append(HistoryBudgeter.RESTORE_HEADER)
                if (!priorSummary.isNullOrBlank()) {
                    append(HistoryBudgeter.SUMMARY_HEADER)
                    append(priorSummary.trim())
                    append("\n\n")
                }
                if (droppedMessageCount > 0) {
                    append(HistoryBudgeter.omittedLine(droppedMessageCount))
                }
                priorMessages.forEach { msg ->
                    val (role, text) =
                        when (msg) {
                            is ChatMessage.User -> "User" to msg.content
                            is ChatMessage.Agent -> "Assistant" to msg.content
                            else -> return@forEach
                        }
                    append("$role: $text\n\n")
                }
                append(HistoryBudgeter.RESTORE_FOOTER)
            }

        withContext(dispatcher) {
            isExecutingInference.set(true)
            Timber.d(
                "LlmEngineImpl [HISTORY_RESTORE_START]: restoring %d messages on backend=%s",
                priorMessages.size,
                activeBackend ?: LlmEngine.Backend.CPU,
            )
            try {
                suspendCancellableCoroutine<Unit> { cont ->
                    val callback =
                        SafeCallback(
                            cont = cont,
                            backend = activeBackend ?: LlmEngine.Backend.CPU,
                            onContent = { },
                            onTerminal = { Timber.d("LlmEngineImpl: Context restoration complete") },
                            onError = { throwable -> Timber.w(throwable, "LlmEngineImpl: Context restoration failed") },
                        )
                    activeCallback = callback
                    conv.sendMessageAsync(contextPrompt, callback)
                    cont.invokeOnCancellation {
                        callback.cancel()
                        cancelNativeProcess(conv)
                    }
                }
            } finally {
                isExecutingInference.set(false)
                Timber.d("LlmEngineImpl [HISTORY_RESTORE_END]: context restoration finished")
            }
        }
    }

    private fun cancelNativeProcess(conversation: InferenceConversation) {
        isConversationCancelled = true
        try {
            conversation.cancelProcess()
        } catch (throwable: Throwable) {
            logCallbackFailure(throwable, "LlmEngineImpl: Error cancelling native inference")
        }
    }

    /**
     * Cancels any in-flight inference, then closes native handles while holding [engineMutex].
     *
     * Closing the native conversation/engine without the lock could free them while [runInference]
     * is still executing `sendMessageAsync` on another thread (this is reachable from
     * `onTrimMemory` on the main thread), causing a native use-after-free. Cancelling first lets the
     * in-flight inference unwind and release the mutex so the close happens safely. See issue #307.
     */
    override suspend fun cleanup() {
        stop()
        engineMutex.withLock {
            cleanupLocked()
        }
    }

    /**
     * Closes and clears native handles. Must be called while holding [engineMutex] (either via
     * [cleanup] or from another already-locked engine operation such as [initialize]).
     */
    private fun cleanupLocked() {
        val hadEngine = engine != null
        val hadConversation = conversation != null
        val previousPath = currentModelPath
        val previousBackend = activeBackend

        if (hadEngine || hadConversation) {
            Timber.d(
                "LlmEngineImpl [CLEANUP]: Freeing native engine & conversation resources from RAM (previousModel='%s', backend=%s)",
                previousPath,
                previousBackend,
            )
        }
        closeQuietly(conversation)
        closeQuietly(engine)
        conversation = null
        engine = null
        currentModelPath = ""
        activeBackend = null
        activeCallback = null
        isConversationCancelled = false
        isExecutingInference.set(false)
        lastKnownTokenCount = null
        currentMaxTokens = null
    }

    /**
     * Closes a native [InferenceConversation], swallowing any exception so that cleanup does not
     * mask the original failure that triggered it.
     */
    private fun closeQuietly(conversation: InferenceConversation?) {
        if (conversation == null) return
        try {
            Timber.d("LlmEngineImpl [NATIVE_FREE]: Closing native InferenceConversation and freeing context/KV-cache")
            conversation.close()
        } catch (e: Exception) {
            Timber.w(e, "LlmEngineImpl: Error closing conversation")
        }
    }

    /**
     * Closes a native [InferenceEngine], swallowing any exception so that cleanup does not
     * mask the original failure that triggered it.
     */
    private fun closeQuietly(engine: InferenceEngine?) {
        if (engine == null) return
        try {
            Timber.d("LlmEngineImpl [NATIVE_FREE]: Closing native InferenceEngine and unmapping model weights")
            engine.close()
        } catch (e: Exception) {
            Timber.w(e, "LlmEngineImpl: Error closing engine")
        }
    }

    /**
     * Combines an idempotent continuation with a terminal guard so that the entire callback
     * (including token dispatch) is ignored after the first terminal signal.
     */
    private inner class SafeCallback(
        private val cont: CancellableContinuation<Unit>,
        private val backend: LlmEngine.Backend,
        private val onContent: (String) -> Unit,
        private val onTerminal: () -> Unit,
        private val onError: ((Throwable) -> Unit)? = null,
    ) : MessageCallback {
        private val resumed = AtomicBoolean(false)
        private val terminal = AtomicBoolean(false)

        override fun onMessage(message: Message) {
            if (terminal.get()) return
            try {
                val text =
                    message.contents.contents.joinToString("") { content ->
                        when (content) {
                            is Content.Text -> content.text
                            else -> ""
                        }
                    }
                onContent(text)
            } catch (throwable: Throwable) {
                logCallbackFailure(throwable, "LlmEngineImpl: Error processing incoming JNI token message")
            }
        }

        override fun onDone() {
            if (!terminal.compareAndSet(false, true)) return
            Timber.d("LlmEngineImpl: Native inference completed successfully (onDone)")
            notifyTerminal()
            completeSuccessfully()
        }

        override fun onError(throwable: Throwable) {
            if (!terminal.compareAndSet(false, true)) return
            runNoThrow("LlmEngineImpl: Error notifying callback observer") {
                onError?.invoke(throwable)
            }

            if (isCancellation(throwable)) {
                isConversationCancelled = true
                runNoThrow("LlmEngineImpl: Error logging native cancellation") {
                    Timber.d("LlmEngineImpl: LiteRT-LM reported task cancellation")
                }
                notifyTerminal()
                completeSuccessfully()
            } else {
                val exceptionToResume =
                    if (throwable is LiteRtLmJniException) {
                        BackendFailureException(backend, throwable)
                    } else {
                        throwable
                    }
                completeWithException(exceptionToResume)
            }
        }

        fun cancel() {
            terminal.compareAndSet(false, true)
            resumed.compareAndSet(false, true)
        }

        private fun notifyTerminal() {
            runNoThrow("LlmEngineImpl: Error notifying terminal callback") {
                onTerminal()
            }
        }

        private fun completeSuccessfully() {
            if (!resumed.compareAndSet(false, true)) return
            runNoThrow("LlmEngineImpl: Error completing inference continuation") {
                cont.resume(Unit)
            }
        }

        private fun completeWithException(throwable: Throwable) {
            if (!resumed.compareAndSet(false, true)) return
            runNoThrow("LlmEngineImpl: Error completing inference continuation exceptionally") {
                cont.resumeWithException(throwable)
            }
        }

        private inline fun runNoThrow(
            logMessage: String,
            block: () -> Unit,
        ) {
            try {
                block()
            } catch (throwable: Throwable) {
                logCallbackFailure(throwable, logMessage)
            }
        }
    }
}

private fun isCancellation(throwable: Throwable): Boolean =
    throwable is java.util.concurrent.CancellationException ||
        throwable is CancellationException ||
        throwable.message?.contains("cancel", ignoreCase = true) == true

private fun logCallbackFailure(
    throwable: Throwable,
    message: String,
) {
    try {
        Timber.e(throwable, message)
    } catch (_: Throwable) {
        // JNI callbacks must never throw into native code, including when logging fails.
    }
}
