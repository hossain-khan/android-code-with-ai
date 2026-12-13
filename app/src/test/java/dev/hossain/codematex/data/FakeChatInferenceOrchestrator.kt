package dev.hossain.codematex.data

import dev.hossain.codematex.data.ChatInferenceEvent
import dev.hossain.codematex.data.ChatInferenceOrchestrator
import dev.hossain.codematex.data.model.AiModel
import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.data.model.CodingTopic
import dev.hossain.codematex.data.model.TutorPersona
import dev.hossain.codematex.domain.compaction.CompactionOutcome
import dev.hossain.codematex.runtime.LlmEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * In-memory fake of [dev.hossain.codematex.data.ChatInferenceOrchestrator] for unit tests.
 */
class FakeChatInferenceOrchestrator : ChatInferenceOrchestrator {
    var initializeResult: Result<List<ChatMessage>> = Result.success(emptyList())
    var messageEvents: List<ChatInferenceEvent> = emptyList()
    var messageFlow: Flow<ChatInferenceEvent>? = null
    var activeBackendValue: LlmEngine.Backend? = null

    var initializeCalls = mutableListOf<InitializeCall>()
    var stopCalls = 0
    var resetConversationTopics = mutableListOf<CodingTopic>()
    var resetConversationPersonas = mutableListOf<TutorPersona>()
    var sendMessageInputs = mutableListOf<String>()

    data class InitializeCall(
        val model: AiModel,
        val topic: CodingTopic,
        val sessionId: String?,
        val existingMessages: List<ChatMessage>,
        val persona: TutorPersona = TutorPersona.SENIOR_ENGINEER,
    )

    var onInitialize: (suspend () -> Unit)? = null

    override suspend fun initialize(
        model: AiModel,
        topic: CodingTopic,
        sessionId: String?,
        existingMessages: List<ChatMessage>,
        persona: TutorPersona,
    ): Result<List<ChatMessage>> {
        initializeCalls += InitializeCall(model, topic, sessionId, existingMessages, persona)
        onInitialize?.invoke()
        if (initializeResult.isSuccess) {
            isModelLoadedValue = true
        }
        return initializeResult
    }

    var switchPersonaCalls = mutableListOf<SwitchPersonaCall>()

    data class SwitchPersonaCall(
        val topic: CodingTopic,
        val persona: TutorPersona,
        val messages: List<ChatMessage>,
    )

    override fun stop() {
        stopCalls++
    }

    override suspend fun resetConversation(
        topic: CodingTopic,
        persona: TutorPersona,
    ) {
        resetConversationTopics += topic
        resetConversationPersonas += persona
    }

    override suspend fun switchPersona(
        topic: CodingTopic,
        persona: TutorPersona,
        messages: List<ChatMessage>,
    ) {
        switchPersonaCalls += SwitchPersonaCall(topic, persona, messages)
        resetConversationTopics += topic
        resetConversationPersonas += persona
    }

    var isModelLoadedValue: Boolean = false

    override fun isModelLoaded(modelPath: String): Boolean = isModelLoadedValue

    override fun getActiveBackend(): LlmEngine.Backend? = activeBackendValue

    var contextWindowUsageValue: ContextWindowUsage? = null

    override fun getContextWindowUsage(): ContextWindowUsage? = contextWindowUsageValue

    var compactionOutcome: CompactionOutcome = CompactionOutcome.NotNeeded
    var compactionCalls = 0
    var onCompact: (suspend () -> Unit)? = null
    var compactionMetadataValue: Pair<String?, String?> = null to null

    override suspend fun compactIfNeeded(messages: List<ChatMessage>): CompactionOutcome {
        compactionCalls++
        onCompact?.invoke()
        if (compactionOutcome is CompactionOutcome.Summarized) {
            val summarized = compactionOutcome as CompactionOutcome.Summarized
            compactionMetadataValue = summarized.summary to summarized.compactedAfterMessageId
        }
        return compactionOutcome
    }

    override fun getCompactionMetadata(): Pair<String?, String?> = compactionMetadataValue

    override suspend fun sendMessage(
        input: String,
        existingMessages: List<ChatMessage>,
    ): Flow<ChatInferenceEvent> {
        sendMessageInputs += input
        return messageFlow ?: flow { messageEvents.forEach { emit(it) } }
    }
}
