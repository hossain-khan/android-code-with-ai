package dev.hossain.codematex.domain.compaction

import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.data.model.ModelConfig

/**
 * Result of running [ContextCompactor.compactIfNeeded] after a completed inference turn.
 */
sealed interface CompactionOutcome {
    /** Token usage is below the compaction threshold, or the engine is not ready. */
    data object NotNeeded : CompactionOutcome

    /**
     * Conversation was summarized, the native session was reset, and the summary plus newest
     * turns were seeded into the fresh conversation.
     */
    data class Summarized(
        val summary: String,
        val compactedAfterMessageId: String?,
        val retainedMessageCount: Int,
        val droppedMessageCount: Int,
    ) : CompactionOutcome

    /**
     * Headroom was too small to summarize or summarization failed; the conversation was reset and
     * restored using budget-aware truncation instead.
     */
    data class Truncated(
        val retainedMessageCount: Int,
        val droppedMessageCount: Int,
        val compactedAfterMessageId: String? = null,
    ) : CompactionOutcome

    /** Compaction could not complete because resetting or reseeding the engine failed. */
    data class Failed(
        val reason: String,
    ) : CompactionOutcome
}

/**
 * Compacts long chat conversations when native token usage approaches the model's context limit.
 */
interface ContextCompactor {
    /**
     * Checks current token usage and compacts the active conversation if it exceeds the threshold.
     */
    suspend fun compactIfNeeded(
        messages: List<ChatMessage>,
        systemInstruction: String?,
        modelConfig: ModelConfig,
        priorSummary: String? = null,
        compactedAfterMessageId: String? = null,
    ): CompactionOutcome
}
