package dev.hossain.codematex.ui.screens.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.retain.RetainObserver
import androidx.compose.runtime.setValue
import com.slack.circuit.codegen.annotations.CircuitInject
import com.slack.circuit.retained.rememberRetained
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import dev.hossain.codematex.data.ChatInferenceEvent
import dev.hossain.codematex.data.ChatInferenceOrchestrator
import dev.hossain.codematex.data.ContextWindowUsage
import dev.hossain.codematex.data.ThroughputTracker
import dev.hossain.codematex.data.TopicPromptProvider
import dev.hossain.codematex.data.model.AiModel
import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.data.model.DownloadStatus
import dev.hossain.codematex.data.model.ModelConfig
import dev.hossain.codematex.data.model.TutorPersona
import dev.hossain.codematex.data.model.formattedSize
import dev.hossain.codematex.data.repository.ChatSessionRepository
import dev.hossain.codematex.data.repository.ModelConfigStore
import dev.hossain.codematex.data.repository.ModelRepository
import dev.hossain.codematex.data.repository.UserPreferencesStore
import dev.hossain.codematex.domain.compaction.CompactionOutcome
import dev.hossain.codematex.domain.compaction.SummarizationContextCompactor
import dev.hossain.codematex.system.ContextUsageStats
import dev.hossain.codematex.ui.screens.aimodels.ModelPickerScreen
import dev.hossain.codematex.ui.screens.lessons.ChapterScreen
import dev.hossain.codematex.util.TokenEstimator
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber
import kotlin.coroutines.CoroutineContext

/**
 * A [RememberObserver] that maintains a [CoroutineScope] across configuration changes and
 * recompositions when held by [rememberRetained].
 *
 * It captures the composition's dispatcher (from `rememberCoroutineScope().coroutineContext.minusKey(Job)`),
 * which corresponds to [Dispatchers.Main.immediate] in Android runtime and the active test dispatcher
 * in unit test harnesses. The captured dispatcher remains valid across configuration changes because
 * Android main dispatchers are process-level singletons.
 *
 * When the retained entry is forgotten (such as when the presenter is permanently removed from the
 * backstack) or abandoned, [scope] is cancelled. [getOrCreateScope] defensively restores an active
 * scope in the event the parent job was previously cancelled, ensuring subsequent message launches succeed.
 */
private class RetainedCoroutineScope(
    private val coroutineContext: CoroutineContext,
) : RememberObserver,
    RetainObserver {
    private var parentJob = SupervisorJob()
    var scope: CoroutineScope = CoroutineScope(parentJob + coroutineContext)
        private set

    fun getOrCreateScope(): CoroutineScope {
        if (!parentJob.isActive) {
            parentJob = SupervisorJob()
            scope = CoroutineScope(parentJob + coroutineContext)
        }
        return scope
    }

    override fun onRemembered() {}

    override fun onForgotten() {
        scope.cancel()
    }

    override fun onAbandoned() {
        scope.cancel()
    }

    override fun onRetained() = onRemembered()

    override fun onEnteredComposition() = Unit

    override fun onExitedComposition() = Unit

    override fun onRetired() = onForgotten()

    override fun onUnused() = onAbandoned()
}

@AssistedInject
class ChatPresenter(
    @Assisted private val navigator: Navigator,
    @Assisted private val screen: ChatScreen,
    private val modelRepository: ModelRepository,
    private val sessionRepository: ChatSessionRepository,
    private val configStore: ModelConfigStore,
    private val userPreferencesStore: UserPreferencesStore,
    private val chatInferenceOrchestrator: ChatInferenceOrchestrator,
    private val topicPromptProvider: TopicPromptProvider,
) : Presenter<ChatScreen.State> {
    @Composable
    override fun present(): ChatScreen.State {
        val coroutineContext = rememberCoroutineScope().coroutineContext.minusKey(Job)
        val retainedScope = rememberRetained { RetainedCoroutineScope(coroutineContext) }

        var messages by rememberRetained { mutableStateOf<List<ChatMessage>>(emptyList()) }
        var currentSessionId by rememberRetained { mutableStateOf(screen.sessionId) }
        var isGenerating by rememberRetained { mutableStateOf(false) }
        var isPreparing by rememberRetained { mutableStateOf(false) }
        var isRestoringHistory by rememberRetained { mutableStateOf(false) }
        var isCompacting by rememberRetained { mutableStateOf(false) }
        var persona by rememberRetained { mutableStateOf(TutorPersona.SENIOR_ENGINEER) }
        var modelConfig by rememberRetained { mutableStateOf(configStore.config) }
        var errorMessage by rememberRetained { mutableStateOf<String?>(null) }
        var saveErrorMessage by rememberRetained { mutableStateOf<String?>(null) }
        var initTrigger by rememberRetained { mutableIntStateOf(0) }
        var throughputInfo by rememberRetained { mutableStateOf<String?>(null) }
        var availableModels by rememberRetained { mutableStateOf<List<AiModel>>(emptyList()) }
        // Initialize activeModel directly on frame 0 to prevent the asynchronous null -> initial -> selected
        // mutation cycle that triggers unnecessary LaunchedEffect cancellations and in-flight restarts (fixes #285).
        var activeModel by rememberRetained { mutableStateOf(modelRepository.getSelectedModel()) }
        var isModelInitialized by rememberRetained { mutableStateOf(false) }
        var lastInitializedModelId by rememberRetained { mutableStateOf<String?>(null) }
        var lastInitializedModelConfig by rememberRetained { mutableStateOf<ModelConfig?>(null) }
        var lastHandledInitTrigger by rememberRetained { mutableIntStateOf(-1) }
        var hasSentInitialPrompt by rememberRetained(screen.initialPrompt) { mutableStateOf(false) }
        var inferenceJob by rememberRetained { mutableStateOf<Job?>(null) }
        var contextWindowUsage by rememberRetained { mutableStateOf<ContextWindowUsage?>(null) }
        var estimatedContextTokens by rememberRetained { mutableIntStateOf(0) }

        val estimateTokens: () -> Int = {
            val systemPrompt = topicPromptProvider.buildSystemPrompt(screen.topic, persona)
            TokenEstimator.estimateConversationTokens(systemPrompt, messages)
        }

        // Runs only at turn boundaries. The engine read cannot suspend and returns the cached value
        // while inference holds its lock, so this is one short native getter per boundary at most.
        // The fallback estimate is computed here as well, keeping TokenEstimator off the streaming
        // composition path. The authoritative post-turn snapshot arrives via `ContextUsageUpdated`.
        val refreshContextUsage = {
            contextWindowUsage = chatInferenceOrchestrator.getContextWindowUsage()
            estimatedContextTokens = estimateTokens()
        }

        LaunchedEffect(Unit) {
            // Defensively clear any stale streaming state only if generation is NOT active
            if (!isGenerating) {
                val lastAgent = messages.lastOrNull() as? ChatMessage.Agent
                if (lastAgent != null && lastAgent.isStreaming) {
                    messages = messages.dropLast(1) + lastAgent.copy(isStreaming = false)
                }
            }
            launch {
                modelRepository.getAvailableModels().collect { models ->
                    availableModels = models
                    val selected = modelRepository.getSelectedModel()
                    if (selected?.id != activeModel?.id || selected?.localPath != activeModel?.localPath) {
                        activeModel = selected
                    }
                }
            }
            launch {
                userPreferencesStore.selectedPersonaFlow.collect { storedPersona ->
                    persona = storedPersona
                }
            }
        }

        LaunchedEffect(activeModel?.id, activeModel?.contextWindow) {
            val model = activeModel
            if (model != null) {
                configStore
                    .getConfigFlow(model.id, ModelConfig.defaultFor(model.contextWindow))
                    .collect { currentConfig ->
                        modelConfig = currentConfig
                    }
            } else {
                configStore.configFlow.collect { currentConfig ->
                    modelConfig = currentConfig
                }
            }
        }

        // Instantly load messages from disk into UI state so the user sees their conversation immediately.
        LaunchedEffect(screen.sessionId) {
            if (screen.sessionId != null && messages.isEmpty() && !isGenerating) {
                Timber.d("ChatPresenter: Instantly loading messages for session=${screen.sessionId}")
                val loaded = sessionRepository.getMessages(screen.sessionId)
                val sanitized =
                    if (loaded.isNotEmpty() && (loaded.last() as? ChatMessage.Agent)?.isStreaming == true) {
                        val lastAgent = loaded.last() as ChatMessage.Agent
                        loaded.dropLast(1) + lastAgent.copy(isStreaming = false)
                    } else {
                        loaded
                    }
                messages = sanitized
            }
        }

        LaunchedEffect(activeModel?.id, activeModel?.localPath, modelConfig, initTrigger) {
            val model = activeModel
            if (model == null) {
                Timber.w("ChatPresenter: No model selected")
                isModelInitialized = false
                lastInitializedModelId = null
                lastInitializedModelConfig = null
                return@LaunchedEffect
            }
            val modelPath = model.localPath
            val isModelAlreadyLoaded = modelPath != null && chatInferenceOrchestrator.isModelLoaded(modelPath)
            if (isModelInitialized &&
                model.id == lastInitializedModelId &&
                modelConfig == lastInitializedModelConfig &&
                initTrigger == lastHandledInitTrigger &&
                isModelAlreadyLoaded
            ) {
                return@LaunchedEffect
            }
            if (isGenerating) {
                Timber.d("ChatPresenter: Active inference in flight; skipping model re-initialization on config or model change.")
                return@LaunchedEffect
            }
            lastHandledInitTrigger = initTrigger
            Timber.d("ChatPresenter: Initializing model=${model.name}, path=${model.localPath}, persona=${persona.name}")
            val hasHistoryToRestore = currentSessionId != null || messages.isNotEmpty()
            isRestoringHistory = isModelAlreadyLoaded && hasHistoryToRestore
            isPreparing = true
            isModelInitialized = false
            errorMessage = null
            try {
                val result =
                    chatInferenceOrchestrator.initialize(
                        model = model,
                        topic = screen.topic,
                        sessionId = currentSessionId,
                        existingMessages = messages,
                        persona = persona,
                    )
                result
                    .onSuccess { loadedMessages ->
                        if (loadedMessages.isNotEmpty()) {
                            val sanitized =
                                if ((loadedMessages.last() as? ChatMessage.Agent)?.isStreaming == true) {
                                    val lastAgent = loadedMessages.last() as ChatMessage.Agent
                                    loadedMessages.dropLast(1) + lastAgent.copy(isStreaming = false)
                                } else {
                                    loadedMessages
                                }
                            messages = sanitized
                        }
                        isModelInitialized = true
                        lastInitializedModelId = model.id
                        lastInitializedModelConfig = modelConfig
                        refreshContextUsage()
                        Timber.d("ChatPresenter: Model initialized successfully")
                    }.onFailure { error ->
                        Timber.e(error, "ChatPresenter: Model initialization failed")
                        isModelInitialized = false
                        lastInitializedModelId = null
                        lastInitializedModelConfig = null
                        errorMessage = error.message
                    }
            } catch (e: CancellationException) {
                Timber.d("ChatPresenter: Model initialization cancelled")
                throw e
            } finally {
                isPreparing = false
                isRestoringHistory = false
            }
        }

        val scope = rememberCoroutineScope()

        val requestReinitIfConfigChanged = {
            val currentModel = activeModel
            if (currentModel != null &&
                (modelConfig != lastInitializedModelConfig || currentModel.id != lastInitializedModelId)
            ) {
                initTrigger++
            }
        }

        val stopInference = {
            if (isGenerating) {
                Timber.d("ChatPresenter: Stopping LLM engine...")
                inferenceJob?.cancel()
                inferenceJob = null
                chatInferenceOrchestrator.stop()
                isGenerating = false
                refreshContextUsage()
                val lastAgent = messages.lastOrNull() as? ChatMessage.Agent
                if (lastAgent != null && lastAgent.isStreaming) {
                    messages = messages.dropLast(1) + lastAgent.copy(isStreaming = false)
                }
                requestReinitIfConfigChanged()
            }
        }

        val eventSink: (ChatScreen.Event) -> Unit = { event ->
            when (event) {
                is ChatScreen.Event.SendMessage -> {
                    if (!isGenerating && !isPreparing && event.text.isNotBlank()) {
                        isGenerating = true
                        saveErrorMessage = null
                        val input = event.text
                        Timber.d("ChatPresenter: Starting inference. Input: '${input.take(100)}' (length: ${input.length})")

                        val priorMessages = messages
                        messages = priorMessages + ChatMessage.User(input)
                        messages = messages + ChatMessage.Agent(content = "", isStreaming = true)
                        throughputInfo = "Prefilling..."

                        inferenceJob?.cancel()
                        val job =
                            retainedScope.getOrCreateScope().launch {
                                // Capture the active model at inference start so the saved session
                                // is tagged with the model that actually generated the response.
                                val currentModel = activeModel
                                val modelName = currentModel?.name ?: "Unknown"

                                val throughputTracker = ThroughputTracker()
                                var turnCompletedNormally = false
                                try {
                                    chatInferenceOrchestrator.sendMessage(input, priorMessages).collect { inferenceEvent ->
                                        when (inferenceEvent) {
                                            is ChatInferenceEvent.Token -> {
                                                val isFirstToken =
                                                    throughputTracker.currentTokenCount == 0 &&
                                                        inferenceEvent.partialToken.isNotEmpty()
                                                val lastAgent = messages.lastOrNull() as? ChatMessage.Agent
                                                if (lastAgent != null) {
                                                    messages =
                                                        messages.dropLast(1) +
                                                        lastAgent.copy(
                                                            content = lastAgent.content + inferenceEvent.partialToken,
                                                            isStreaming = true,
                                                        )
                                                }
                                                throughputInfo = throughputTracker.recordToken(inferenceEvent.partialToken)
                                                if (isFirstToken) {
                                                    val ttftText = throughputTracker.ttftMs?.let { "${it}ms" } ?: "--"
                                                    Timber.d(
                                                        "ChatPresenter: First token received (TTFT: $ttftText). Streaming response started...",
                                                    )
                                                }
                                            }

                                            ChatInferenceEvent.Done -> {
                                                turnCompletedNormally = true
                                                val lastAgent = messages.lastOrNull() as? ChatMessage.Agent
                                                if (lastAgent != null) {
                                                    messages =
                                                        messages.dropLast(1) +
                                                        lastAgent.copy(
                                                            content = lastAgent.content,
                                                            isStreaming = false,
                                                        )
                                                }
                                                val finalThroughput = throughputTracker.finalize()
                                                throughputInfo = finalThroughput
                                                isGenerating = false
                                                // Block new turns across saveSession + post-turn compaction.
                                                isPreparing = true
                                                Timber.d(
                                                    "ChatPresenter: Inference completed. $finalThroughput (total tokens: ${throughputTracker.currentTokenCount})",
                                                )

                                                if (screen.saveToHistory) {
                                                    // Save session message history in an independent try-catch block
                                                    // so persistence failures do not discard or overwrite the generated response.
                                                    Timber.d("ChatPresenter: Saving session message history...")
                                                    try {
                                                        val (summary, afterId) = chatInferenceOrchestrator.getCompactionMetadata()
                                                        currentSessionId =
                                                            sessionRepository.saveSession(
                                                                topic = screen.topic,
                                                                messages = messages,
                                                                sessionId = currentSessionId,
                                                                modelUsed = modelName,
                                                                compactedSummary = summary,
                                                                compactedAfterMessageId = afterId,
                                                            )
                                                        Timber.d(
                                                            "ChatPresenter: Message history saved for session '%s' (%d messages)",
                                                            currentSessionId,
                                                            messages.size,
                                                        )
                                                        saveErrorMessage = null
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        Timber.e(e, "ChatPresenter: Failed to save session history")
                                                        saveErrorMessage = e.message ?: "Failed to save conversation"
                                                    }
                                                } else {
                                                    Timber.d("ChatPresenter: Ephemeral session active, skipping persistence.")
                                                    saveErrorMessage = null
                                                }
                                            }

                                            is ChatInferenceEvent.ContextUsageUpdated -> {
                                                // Post-turn snapshot emitted after the engine lock is
                                                // released, so this is never a mid-stream read.
                                                contextWindowUsage = inferenceEvent.usage
                                            }

                                            is ChatInferenceEvent.BackendFailed -> {
                                                Timber.w(
                                                    "ChatPresenter: Backend ${inferenceEvent.backend} failed, clearing partial output for fallback",
                                                )
                                                val lastAgent = messages.lastOrNull() as? ChatMessage.Agent
                                                if (lastAgent != null && lastAgent.isStreaming) {
                                                    messages =
                                                        messages.dropLast(1) +
                                                        lastAgent.copy(
                                                            content = "",
                                                            isStreaming = true,
                                                        )
                                                }
                                                throughputInfo = "Falling back from ${inferenceEvent.backend}..."
                                            }
                                        }
                                    }
                                } catch (e: CancellationException) {
                                    turnCompletedNormally = false
                                    if (isGenerating) {
                                        isGenerating = false
                                        chatInferenceOrchestrator.stop()
                                    }
                                    isPreparing = false
                                    isCompacting = false
                                    refreshContextUsage()
                                    val lastAgent = messages.lastOrNull() as? ChatMessage.Agent
                                    if (lastAgent != null && lastAgent.isStreaming) {
                                        messages = messages.dropLast(1) + lastAgent.copy(isStreaming = false)
                                    }
                                    throw e
                                } catch (e: Throwable) {
                                    turnCompletedNormally = false
                                    Timber.e(
                                        e,
                                        "ChatPresenter: Inference failed after ${throughputTracker.currentTokenCount} tokens",
                                    )
                                    isGenerating = false
                                    isPreparing = false
                                    isCompacting = false
                                    chatInferenceOrchestrator.stop()
                                    refreshContextUsage()
                                    throughputInfo = "Error: ${e.message}"
                                    messages = messages.dropLast(1) + ChatMessage.Error(e.message ?: "Inference failed")
                                    initTrigger++
                                }

                                if (turnCompletedNormally) {
                                    isPreparing = true
                                    isCompacting = true
                                    try {
                                        when (val outcome = chatInferenceOrchestrator.compactIfNeeded(messages)) {
                                            is CompactionOutcome.Summarized -> {
                                                val dividerText = SummarizationContextCompactor.COMPACTION_DIVIDER_TEXT
                                                if ((messages.lastOrNull() as? ChatMessage.System)?.info != dividerText) {
                                                    messages = messages + ChatMessage.System(dividerText)
                                                }
                                                refreshContextUsage()
                                                if (screen.saveToHistory) {
                                                    try {
                                                        val (summary, afterId) = chatInferenceOrchestrator.getCompactionMetadata()
                                                        currentSessionId =
                                                            sessionRepository.saveSession(
                                                                topic = screen.topic,
                                                                messages = messages,
                                                                sessionId = currentSessionId,
                                                                modelUsed = modelName,
                                                                compactedSummary = summary,
                                                                compactedAfterMessageId = afterId,
                                                            )
                                                        saveErrorMessage = null
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        Timber.e(e, "ChatPresenter: Failed to save compacted session")
                                                        saveErrorMessage = e.message ?: "Failed to save conversation"
                                                    }
                                                }
                                            }

                                            is CompactionOutcome.Truncated -> {
                                                refreshContextUsage()
                                                if (screen.saveToHistory && outcome.compactedAfterMessageId != null) {
                                                    try {
                                                        val (summary, afterId) = chatInferenceOrchestrator.getCompactionMetadata()
                                                        currentSessionId =
                                                            sessionRepository.saveSession(
                                                                topic = screen.topic,
                                                                messages = messages,
                                                                sessionId = currentSessionId,
                                                                modelUsed = modelName,
                                                                compactedSummary = summary,
                                                                compactedAfterMessageId = afterId,
                                                            )
                                                        saveErrorMessage = null
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        Timber.e(e, "ChatPresenter: Failed to save truncated session")
                                                        saveErrorMessage = e.message ?: "Failed to save conversation"
                                                    }
                                                }
                                            }

                                            CompactionOutcome.NotNeeded,
                                            is CompactionOutcome.Failed,
                                            -> {
                                                // No UI update required
                                            }
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        Timber.e(e, "ChatPresenter: Post-turn compaction failed")
                                    } finally {
                                        isPreparing = false
                                        isCompacting = false
                                    }
                                    // Defer any pending config-change reinit until after compaction completes.
                                    requestReinitIfConfigChanged()
                                }
                            }
                        inferenceJob = job
                        if (job.isCancelled) {
                            isGenerating = false
                            val lastAgent = messages.lastOrNull() as? ChatMessage.Agent
                            if (lastAgent != null && lastAgent.isStreaming) {
                                messages = messages.dropLast(1) + lastAgent.copy(isStreaming = false)
                            }
                        }
                    }
                }

                is ChatScreen.Event.SelectPersona -> {
                    if (!isGenerating && !isPreparing && persona != event.persona) {
                        Timber.d("ChatPresenter: Switching persona to ${event.persona.name}")
                        val newPersona = event.persona
                        persona = newPersona
                        val notice =
                            ChatMessage.System("Switched tutor persona to ${newPersona.iconGlyph} ${newPersona.displayName}")
                        val updatedMessages = messages + notice
                        messages = updatedMessages
                        scope.launch {
                            userPreferencesStore.setSelectedPersona(newPersona)
                            isPreparing = true
                            isRestoringHistory = updatedMessages.isNotEmpty()
                            try {
                                chatInferenceOrchestrator.switchPersona(screen.topic, newPersona, updatedMessages)
                                refreshContextUsage()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.e(e, "ChatPresenter: Error switching persona")
                            } finally {
                                isPreparing = false
                                isRestoringHistory = false
                            }
                        }
                    }
                }

                ChatScreen.Event.StopGeneration -> {
                    stopInference()
                }

                ChatScreen.Event.ResetSession -> {
                    if (!isGenerating && !isPreparing) {
                        Timber.d("ChatPresenter: ResetSession event received. Clearing message history and resetting engine...")
                        messages = emptyList()
                        currentSessionId = null
                        saveErrorMessage = null
                        throughputInfo = null
                        scope.launch {
                            isPreparing = true
                            try {
                                chatInferenceOrchestrator.resetConversation(screen.topic, persona)
                                refreshContextUsage()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.e(e, "ChatPresenter: Error resetting conversation")
                            } finally {
                                isPreparing = false
                            }
                        }
                    }
                }

                ChatScreen.Event.Retry -> {
                    initTrigger++
                }

                ChatScreen.Event.RetrySave -> {
                    if (saveErrorMessage != null && !isGenerating && !isPreparing) {
                        scope.launch {
                            try {
                                val (summary, afterId) = chatInferenceOrchestrator.getCompactionMetadata()
                                currentSessionId =
                                    sessionRepository.saveSession(
                                        topic = screen.topic,
                                        messages = messages,
                                        sessionId = currentSessionId,
                                        modelUsed = activeModel?.name ?: "Unknown",
                                        compactedSummary = summary,
                                        compactedAfterMessageId = afterId,
                                    )
                                saveErrorMessage = null
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.e(e, "ChatPresenter: Retry save failed")
                                saveErrorMessage = e.message ?: "Failed to save conversation"
                            }
                        }
                    }
                }

                is ChatScreen.Event.CopyMessage -> {}

                ChatScreen.Event.OpenModelPicker -> {
                    navigator.goTo(ModelPickerScreen)
                }

                is ChatScreen.Event.OpenCourse -> {
                    navigator.goTo(ChapterScreen(event.courseId))
                }

                ChatScreen.Event.Back -> {
                    // Leaving the screen pops the navigator; stop in-flight inference to prevent
                    // native engine resource leaks and background battery drain when user exits.
                    stopInference()
                    navigator.pop()
                }
            }
        }

        LaunchedEffect(isPreparing, isModelInitialized, activeModel, screen.initialPrompt) {
            val prompt = screen.initialPrompt
            if (prompt != null &&
                !hasSentInitialPrompt &&
                !isPreparing &&
                isModelInitialized &&
                activeModel?.downloadStatus == DownloadStatus.DOWNLOADED &&
                messages.isEmpty()
            ) {
                hasSentInitialPrompt = true
                eventSink(ChatScreen.Event.SendMessage(prompt))
            }
        }

        return when {
            errorMessage != null -> {
                ChatScreen.State.Error(errorMessage!!, screen.topic, eventSink)
            }

            activeModel == null -> {
                val hasDownloadedModels =
                    availableModels.any { it.downloadStatus == DownloadStatus.DOWNLOADED }
                ChatScreen.State.NoModelSelected(
                    hasDownloadedModels = hasDownloadedModels,
                    topic = screen.topic,
                    eventSink = eventSink,
                )
            }

            else -> {
                val model =
                    activeModel
                        ?: return@present ChatScreen.State.Error(
                            "No model available",
                            screen.topic,
                            eventSink,
                        )
                val sizeText = model.formattedSize
                val memoryText = "Requires ${model.minDeviceMemoryInGb}GB RAM"
                val configText = "Temp: ${modelConfig.temperature}, Top-K: ${modelConfig.topK}, Top-P: ${modelConfig.topP}"

                // `messages` is part of the key because the estimate depends on the full history.
                // That means the fallback estimate recomputes while a response streams, but only
                // until the native count becomes available; with a native count present no
                // TokenEstimator work runs at all.
                val contextStats =
                    remember(contextWindowUsage, messages, persona, screen.topic, model.contextWindow) {
                        val engineMaxTokens = contextWindowUsage?.maxTokens?.takeIf { it > 0 }
                        val maxTokens = engineMaxTokens ?: model.contextWindow
                        val nativeUsedTokens = contextWindowUsage?.usedTokens
                        when {
                            maxTokens <= 0 -> {
                                null
                            }

                            nativeUsedTokens != null -> {
                                ContextUsageStats(
                                    usedTokens = nativeUsedTokens,
                                    maxTokens = maxTokens,
                                    isEstimated = false,
                                )
                            }

                            else -> {
                                // Native count unavailable: fall back to the character estimate.
                                val systemPrompt = topicPromptProvider.buildSystemPrompt(screen.topic, persona)
                                ContextUsageStats(
                                    usedTokens = TokenEstimator.estimateConversationTokens(systemPrompt, messages),
                                    maxTokens = maxTokens,
                                    isEstimated = true,
                                )
                            }
                        }
                    }

                ChatScreen.State.Active(
                    messages = messages,
                    isGenerating = isGenerating,
                    isPreparing = isPreparing,
                    isRestoringHistory = isRestoringHistory,
                    isCompacting = isCompacting,
                    modelName = model.displayName,
                    persona = persona,
                    activeBackend = chatInferenceOrchestrator.getActiveBackend()?.name,
                    modelSize = sizeText,
                    modelMemory = memoryText,
                    configInfo = configText,
                    throughputInfo = throughputInfo,
                    contextStats = contextStats,
                    saveErrorMessage = saveErrorMessage,
                    topic = screen.topic,
                    saveToHistory = screen.saveToHistory,
                    sessionId = screen.sessionId,
                    showCourseBanner = screen.showCourseBanner,
                    eventSink = eventSink,
                )
            }
        }
    }

    @CircuitInject(ChatScreen::class, AppScope::class)
    @AssistedFactory
    interface Factory {
        fun create(
            navigator: Navigator,
            screen: ChatScreen,
        ): ChatPresenter
    }
}
