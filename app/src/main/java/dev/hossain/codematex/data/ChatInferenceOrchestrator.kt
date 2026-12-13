package dev.hossain.codematex.data

import dev.hossain.codematex.data.model.AiModel
import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.data.model.CodingTopic
import dev.hossain.codematex.data.model.ModelConfig
import dev.hossain.codematex.data.model.TutorPersona
import dev.hossain.codematex.data.repository.ChatSessionRepository
import dev.hossain.codematex.data.repository.ModelConfigStore
import dev.hossain.codematex.data.repository.UserPreferencesStore
import dev.hossain.codematex.domain.compaction.CompactionOutcome
import dev.hossain.codematex.domain.compaction.ContextCompactor
import dev.hossain.codematex.runtime.BackendFailureException
import dev.hossain.codematex.runtime.DEV_STUB_MODEL_PATH
import dev.hossain.codematex.runtime.HistoryBudgeter
import dev.hossain.codematex.runtime.LlmEngine
import dev.hossain.codematex.runtime.LlmEngine.Backend
import dev.hossain.codematex.runtime.LowMemoryException
import dev.hossain.codematex.system.MemoryHeadroomResult
import dev.hossain.codematex.system.SystemMemoryManager
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * Native context-window usage of the active conversation.
 *
 * @property usedTokens Native token count, or `null` when the runtime cannot report one yet.
 * @property maxTokens `maxNumTokens` the active engine was created with.
 */
data class ContextWindowUsage(
    val usedTokens: Int?,
    val maxTokens: Int?,
)

/**
 * Events emitted by [ChatInferenceOrchestrator.sendMessage].
 */
sealed interface ChatInferenceEvent {
    /**
     * A partial token produced by the LLM.
     */
    data class Token(
        val partialToken: String,
    ) : ChatInferenceEvent

    /**
     * Emitted when the LLM finishes generating the response.
     */
    data object Done : ChatInferenceEvent

    /**
     * Emitted when inference failed on a hardware backend and a fallback attempt is about to start.
     * The presenter should discard any partial output from the failed backend.
     */
    data class BackendFailed(
        val backend: LlmEngine.Backend,
    ) : ChatInferenceEvent

    /**
     * Emitted after a turn completes, once the engine released its inference lock, with the
     * refreshed native context usage. The presenter gets an authoritative snapshot instead of
     * reading a value that is still cached from the previous turn.
     */
    data class ContextUsageUpdated(
        val usage: ContextWindowUsage?,
    ) : ChatInferenceEvent
}

/**
 * Abstraction over the LLM inference lifecycle for a chat session.
 *
 * Encapsulates model initialization, history restoration, inference streaming,
 * stop/reset, and retry coordination so that [dev.hossain.codematex.ui.screens.chat.ChatPresenter] can focus on UI
 * state management.
 */
interface ChatInferenceOrchestrator {
    /**
     * Initializes the LLM for [model] and restores history for [sessionId] when
     * provided.
     *
     * @param existingMessages messages already loaded in the UI; used to avoid
     *        reloading from disk when possible.
     * @return [Result.success] containing the messages that should be displayed
     *         (loaded from disk if [existingMessages] was empty) when
     *         initialization and history restoration complete, or
     *         [Result.failure] otherwise.
     */
    suspend fun initialize(
        model: AiModel,
        topic: CodingTopic,
        sessionId: String?,
        existingMessages: List<ChatMessage>,
        persona: TutorPersona = TutorPersona.SENIOR_ENGINEER,
    ): Result<List<ChatMessage>>

    /**
     * Stops an ongoing inference.
     */
    fun stop()

    /**
     * Resets the conversation using the system prompt for [topic] and [persona].
     */
    suspend fun resetConversation(
        topic: CodingTopic,
        persona: TutorPersona = TutorPersona.SENIOR_ENGINEER,
    )

    /**
     * Switches the persona by resetting the conversation with the new persona's system prompt
     * and restoring the given [messages].
     */
    suspend fun switchPersona(
        topic: CodingTopic,
        persona: TutorPersona,
        messages: List<ChatMessage>,
    )

    /**
     * Returns the currently active backend, or null if the engine is not
     * initialized.
     */
    fun getActiveBackend(): Backend?

    /**
     * Returns native context-window usage for the active conversation, or `null` when no engine
     * is loaded. `usedTokens` may still be null if the runtime has not reported a count yet.
     */
    fun getContextWindowUsage(): ContextWindowUsage? = null

    /**
     * Returns true if the model at [modelPath] is already loaded in RAM.
     */
    fun isModelLoaded(modelPath: String): Boolean = false

    /**
     * Checks context-window usage after a completed turn and summarizes/compacts older turns if
     * auto-summarization is enabled and usage exceeds the threshold.
     */
    suspend fun compactIfNeeded(messages: List<ChatMessage>): CompactionOutcome = CompactionOutcome.NotNeeded

    /**
     * Returns the current `(compactedSummary, compactedAfterMessageId)` metadata for persistence.
     */
    fun getCompactionMetadata(): Pair<String?, String?> = null to null

    /**
     * Sends [input] to the LLM and returns a [Flow] of inference events.
     *
     * The flow emits [ChatInferenceEvent.Token] for each partial token,
     * [ChatInferenceEvent.BackendFailed] when a hardware backend fails and a
     * fallback attempt is starting, and [ChatInferenceEvent.Done] once generation
     * completes. Errors terminate the flow with an exception.
     *
     * @param existingMessages prior messages in the conversation to restore into fallback
     *        sessions if hardware failure triggers engine fallback.
     */
    suspend fun sendMessage(
        input: String,
        existingMessages: List<ChatMessage> = emptyList(),
    ): Flow<ChatInferenceEvent>
}

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class DefaultChatInferenceOrchestrator(
    private val llmEngine: LlmEngine,
    private val sessionRepository: ChatSessionRepository,
    private val configStore: ModelConfigStore,
    private val topicPromptProvider: TopicPromptProvider,
    private val systemMemoryManager: SystemMemoryManager,
    private val userPreferencesStore: UserPreferencesStore,
    private val contextCompactor: ContextCompactor,
) : ChatInferenceOrchestrator {
    @Volatile
    private var activeModel: AiModel? = null

    @Volatile
    private var activeTopic: CodingTopic? = null

    @Volatile
    private var activePersona: TutorPersona = TutorPersona.SENIOR_ENGINEER

    @Volatile
    private var activeSessionId: String? = null

    @Volatile
    private var activeMessages: List<ChatMessage> = emptyList()

    @Volatile
    private var activeCompactedSummary: String? = null

    @Volatile
    private var activeCompactedAfterMessageId: String? = null

    private val reloadMutex = Mutex()

    override fun isModelLoaded(modelPath: String): Boolean = llmEngine.isModelLoaded(modelPath)

    private suspend fun loadModelAndRestoreHistory(
        model: AiModel,
        topic: CodingTopic,
        persona: TutorPersona,
        messages: List<ChatMessage>,
        compactedSummary: String? = null,
        compactedAfterMessageId: String? = null,
    ) {
        // Pre-flight memory headroom check:
        // If model is a real downloaded model (not a stub), verify the device has sufficient available RAM.
        // If the model is ALREADY resident in memory, skip this check because LlmEngine reuses the compiled
        // in-memory engine (requiring 0 MB of additional RAM). Running the check when already resident would
        // result in a false-positive OOM error since the loaded model already occupies RAM (fixes #285).
        // On-device LLMs allocate 1.5GB-3.5GB of physical RAM across native C++ and GPU buffers.
        // Failing to validate available RAM before fresh loading can trigger kernel Low Memory Killer (LMK) kills.
        // See: https://developer.android.com/topic/performance/memory/manage-app-memory#CheckMemory
        val modelPath = model.localPath
        val isAlreadyLoaded = modelPath != null && llmEngine.isModelLoaded(modelPath)
        if (isAlreadyLoaded) {
            Timber.d(
                "ChatInferenceOrchestrator [IN_MEMORY_REUSE]: Model at '%s' is already loaded in RAM. Bypassing pre-flight headroom check.",
                modelPath,
            )
        } else if (modelPath != null && modelPath != DEV_STUB_MODEL_PATH) {
            // If a different model was currently loaded in RAM, clean it up before checking headroom
            // so its memory is returned to the OS before evaluating headroom for the new model.
            if (llmEngine.isInitialized()) {
                Timber.d(
                    "ChatInferenceOrchestrator [MODEL_SWITCH]: Releasing previously loaded model from RAM before memory headroom check for '%s'",
                    model.name,
                )
                llmEngine.cleanup()
            }
            val headroomResult = systemMemoryManager.checkMemoryHeadroom()
            if (headroomResult is MemoryHeadroomResult.Constrained) {
                Timber.w(
                    "ChatInferenceOrchestrator [PRE_FLIGHT_OOM_GUARD]: Blocking model load due to memory pressure " +
                        "(available=%d bytes, required=%d bytes)",
                    headroomResult.availMemBytes,
                    headroomResult.requiredBytes,
                )
                throw LowMemoryException(
                    availMemBytes = headroomResult.availMemBytes,
                    requiredBytes = headroomResult.requiredBytes,
                )
            }
        }

        Timber.d(
            "ChatInferenceOrchestrator: Initializing model=%s, path=%s, persona=%s",
            model.name,
            model.localPath,
            persona.name,
        )
        val modelConfig = configStore.getConfig(model.id, ModelConfig.defaultFor(model.contextWindow))
        val devProfile = userPreferencesStore.getDeveloperProfile()
        llmEngine.initialize(
            modelPath = model.localPath ?: "",
            backend = model.preferredBackend,
            systemInstruction = topicPromptProvider.buildSystemPrompt(topic, persona, devProfile),
            config = modelConfig,
        )
        Timber.d("ChatInferenceOrchestrator: Model initialized successfully")

        val turnsToRestore = HistoryBudgeter.messagesAfter(messages, compactedAfterMessageId)
        if (turnsToRestore.isNotEmpty() || !compactedSummary.isNullOrBlank()) {
            Timber.d(
                "ChatInferenceOrchestrator: Restoring %d messages (hasSummary=%b) to conversation context",
                turnsToRestore.size,
                !compactedSummary.isNullOrBlank(),
            )
            llmEngine.restoreHistory(turnsToRestore, priorSummary = compactedSummary)
        }
    }

    override suspend fun initialize(
        model: AiModel,
        topic: CodingTopic,
        sessionId: String?,
        existingMessages: List<ChatMessage>,
        persona: TutorPersona,
    ): Result<List<ChatMessage>> =
        try {
            val rawMessages =
                if (sessionId != null) {
                    existingMessages.ifEmpty {
                        sessionRepository.getMessages(sessionId)
                    }
                } else {
                    existingMessages
                }
            val messagesToDisplay =
                if (rawMessages.isNotEmpty() && (rawMessages.last() as? ChatMessage.Agent)?.isStreaming == true) {
                    val lastAgent = rawMessages.last() as ChatMessage.Agent
                    rawMessages.dropLast(1) + lastAgent.copy(isStreaming = false)
                } else {
                    rawMessages
                }

            val persistedSession =
                sessionId?.let { id ->
                    try {
                        sessionRepository.getSession(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(e, "ChatInferenceOrchestrator: Failed to load compaction metadata for session '%s'", id)
                        null
                    }
                }
            val isReinitializingUnsavedChat = sessionId == null && existingMessages.isNotEmpty() && activeSessionId == null
            val sessionCompactedSummary =
                if (isReinitializingUnsavedChat) activeCompactedSummary else persistedSession?.compactedSummary
            val sessionCompactedAfterMessageId =
                if (isReinitializingUnsavedChat) activeCompactedAfterMessageId else persistedSession?.compactedAfterMessageId

            loadModelAndRestoreHistory(
                model = model,
                topic = topic,
                persona = persona,
                messages = messagesToDisplay,
                compactedSummary = sessionCompactedSummary,
                compactedAfterMessageId = sessionCompactedAfterMessageId,
            )

            activeModel = model
            activeTopic = topic
            activePersona = persona
            activeSessionId = sessionId
            activeMessages = messagesToDisplay
            activeCompactedSummary = sessionCompactedSummary
            activeCompactedAfterMessageId = sessionCompactedAfterMessageId

            Result.success(messagesToDisplay)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "ChatInferenceOrchestrator: Model initialization failed")
            Result.failure(e)
        }

    override fun stop() {
        Timber.d("ChatInferenceOrchestrator: Stopping LLM engine")
        llmEngine.stop()
    }

    override suspend fun resetConversation(
        topic: CodingTopic,
        persona: TutorPersona,
    ) {
        Timber.d("ChatInferenceOrchestrator: Resetting conversation with persona=${persona.name}")
        activeTopic = topic
        activePersona = persona
        activeMessages = emptyList()
        activeSessionId = null
        activeCompactedSummary = null
        activeCompactedAfterMessageId = null
        val devProfile = userPreferencesStore.getDeveloperProfile()
        llmEngine.resetConversation(
            topicPromptProvider.buildSystemPrompt(topic, persona, devProfile),
            configStore.config,
        )
    }

    override suspend fun switchPersona(
        topic: CodingTopic,
        persona: TutorPersona,
        messages: List<ChatMessage>,
    ) {
        Timber.d("ChatInferenceOrchestrator: Switching persona to ${persona.name} and restoring ${messages.size} messages")
        activeTopic = topic
        activePersona = persona
        activeMessages = messages
        val devProfile = userPreferencesStore.getDeveloperProfile()
        llmEngine.resetConversation(
            topicPromptProvider.buildSystemPrompt(topic, persona, devProfile),
            configStore.config,
        )
        val turnsToRestore = HistoryBudgeter.messagesAfter(messages, activeCompactedAfterMessageId)
        if (turnsToRestore.isNotEmpty() || !activeCompactedSummary.isNullOrBlank()) {
            llmEngine.restoreHistory(turnsToRestore, priorSummary = activeCompactedSummary)
        }
    }

    override fun getActiveBackend(): Backend? = llmEngine.getActiveBackend()

    override fun getContextWindowUsage(): ContextWindowUsage? {
        if (!llmEngine.isInitialized()) return null
        return ContextWindowUsage(
            usedTokens = llmEngine.currentTokenCount(),
            maxTokens = llmEngine.maxContextTokens(),
        )
    }

    override suspend fun compactIfNeeded(messages: List<ChatMessage>): CompactionOutcome {
        if (!userPreferencesStore.isAutoSummarizeEnabled()) {
            return CompactionOutcome.NotNeeded
        }
        val currentModel = activeModel ?: return CompactionOutcome.NotNeeded
        val currentTopic = activeTopic ?: return CompactionOutcome.NotNeeded
        val devProfile = userPreferencesStore.getDeveloperProfile()
        val systemInstruction = topicPromptProvider.buildSystemPrompt(currentTopic, activePersona, devProfile)
        val modelConfig = configStore.getConfig(currentModel.id, ModelConfig.defaultFor(currentModel.contextWindow))

        val outcome =
            contextCompactor.compactIfNeeded(
                messages = messages,
                systemInstruction = systemInstruction,
                modelConfig = modelConfig,
                priorSummary = activeCompactedSummary,
                compactedAfterMessageId = activeCompactedAfterMessageId,
            )
        when (outcome) {
            is CompactionOutcome.Summarized -> {
                activeCompactedSummary = outcome.summary
                activeCompactedAfterMessageId = outcome.compactedAfterMessageId
                activeMessages = messages
            }

            is CompactionOutcome.Truncated -> {
                if (outcome.compactedAfterMessageId != null) {
                    activeCompactedAfterMessageId = outcome.compactedAfterMessageId
                }
                activeMessages = messages
            }

            CompactionOutcome.NotNeeded,
            is CompactionOutcome.Failed,
            -> {
                // Keep existing metadata unchanged.
            }
        }
        return outcome
    }

    override fun getCompactionMetadata(): Pair<String?, String?> = activeCompactedSummary to activeCompactedAfterMessageId

    override suspend fun sendMessage(
        input: String,
        existingMessages: List<ChatMessage>,
    ): Flow<ChatInferenceEvent> =
        callbackFlow {
            Timber.d("ChatInferenceOrchestrator: Starting inference. Input: '${input.take(100)}' (length: ${input.length})")

            val historyToRestore =
                existingMessages.ifEmpty {
                    activeMessages.ifEmpty {
                        activeSessionId?.let { sessionRepository.getMessages(it) } ?: emptyList()
                    }
                }

            // If the engine was evicted from memory (e.g., via SystemMemoryManager trim/timeout),
            // lazily re-initialize it and replay history before dispatching the prompt (fixes #411).
            if (!llmEngine.isInitialized()) {
                reloadMutex.withLock {
                    if (!llmEngine.isInitialized()) {
                        val currentModel = activeModel
                        val currentTopic = activeTopic
                        if (currentModel != null &&
                            currentTopic != null &&
                            currentModel.localPath != null &&
                            currentModel.localPath != DEV_STUB_MODEL_PATH
                        ) {
                            Timber.i(
                                "ChatInferenceOrchestrator [LAZY_RELOAD]: LLM engine was evicted from RAM. Reloading model=%s before inference.",
                                currentModel.name,
                            )
                            loadModelAndRestoreHistory(
                                model = currentModel,
                                topic = currentTopic,
                                persona = activePersona,
                                messages = historyToRestore,
                                compactedSummary = activeCompactedSummary,
                                compactedAfterMessageId = activeCompactedAfterMessageId,
                            )
                        }
                    }
                }
            } else if (llmEngine.needsHistoryRestoration()) {
                reloadMutex.withLock {
                    if (llmEngine.needsHistoryRestoration()) {
                        val turnsToRestore = HistoryBudgeter.messagesAfter(historyToRestore, activeCompactedAfterMessageId)
                        if (turnsToRestore.isNotEmpty() || !activeCompactedSummary.isNullOrBlank()) {
                            Timber.i(
                                "ChatInferenceOrchestrator [RESTORE_AFTER_CANCEL]: Conversation was cancelled or reset. Restoring %d messages before inference.",
                                turnsToRestore.size,
                            )
                            llmEngine.restoreHistory(turnsToRestore, priorSummary = activeCompactedSummary)
                        }
                    }
                }
            }

            suspend fun runAndEmit(input: String) {
                llmEngine.runInference(input) { partialToken, done ->
                    if (partialToken.isNotEmpty()) {
                        trySend(ChatInferenceEvent.Token(partialToken))
                    }
                    if (done) {
                        trySend(ChatInferenceEvent.Done)
                    }
                }
                // `runInference` already read the count under the lock, so publish that cached
                // value instead of issuing a second native read after the turn.
                trySend(
                    ChatInferenceEvent.ContextUsageUpdated(
                        if (!llmEngine.isInitialized()) {
                            null
                        } else {
                            ContextWindowUsage(
                                usedTokens = llmEngine.cachedTokenCount(),
                                maxTokens = llmEngine.maxContextTokens(),
                            )
                        },
                    ),
                )
                close()
            }

            val failedBackends = mutableSetOf<LlmEngine.Backend>()
            while (true) {
                try {
                    runAndEmit(input)
                    break
                } catch (e: BackendFailureException) {
                    if (e.failedBackend == LlmEngine.Backend.CPU || !failedBackends.add(e.failedBackend)) {
                        // CPU and repeated backend failures are terminal.
                        throw e
                    }
                    Timber.w(e, "ChatInferenceOrchestrator: Backend ${e.failedBackend} failed, signaling retry boundary")
                    send(ChatInferenceEvent.BackendFailed(e.failedBackend))

                    val fallbackTurns = HistoryBudgeter.messagesAfter(historyToRestore, activeCompactedAfterMessageId)
                    if (fallbackTurns.isNotEmpty() || !activeCompactedSummary.isNullOrBlank()) {
                        Timber.d(
                            "ChatInferenceOrchestrator: Restoring ${fallbackTurns.size} messages to fallback session before retry",
                        )
                        llmEngine.restoreHistory(fallbackTurns, priorSummary = activeCompactedSummary)
                    }
                }
            }

            awaitClose {
                // No explicit cleanup needed; the engine handles cancellation
                // via stop() when the presenter leaves the composition.
            }
        }
}
