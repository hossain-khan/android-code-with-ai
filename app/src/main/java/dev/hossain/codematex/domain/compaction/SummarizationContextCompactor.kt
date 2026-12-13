package dev.hossain.codematex.domain.compaction

import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.data.model.ModelConfig
import dev.hossain.codematex.runtime.HistoryBudgeter
import dev.hossain.codematex.runtime.LlmEngine
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * [ContextCompactor] implementation that summarizes older conversation turns when native token
 * usage reaches [TOKEN_LIMIT_THRESHOLD_RATIO] of `maxContextTokens`, resets the native session,
 * and reseeds it with the summary plus the newest turns. Falls back to budget-aware truncation
 * when remaining headroom is too small or summarization fails.
 */
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class SummarizationContextCompactor(
    private val llmEngine: LlmEngine,
) : ContextCompactor {
    private val compactionMutex = Mutex()

    override suspend fun compactIfNeeded(
        messages: List<ChatMessage>,
        systemInstruction: String?,
        modelConfig: ModelConfig,
        priorSummary: String?,
        compactedAfterMessageId: String?,
    ): CompactionOutcome =
        compactionMutex.withLock {
            if (!llmEngine.isInitialized()) return@withLock CompactionOutcome.NotNeeded

            val currentTokens = llmEngine.currentTokenCount() ?: return@withLock CompactionOutcome.NotNeeded
            val maxTokens = llmEngine.maxContextTokens() ?: return@withLock CompactionOutcome.NotNeeded
            if (maxTokens <= 0) return@withLock CompactionOutcome.NotNeeded

            val threshold = (maxTokens * TOKEN_LIMIT_THRESHOLD_RATIO).toInt()
            if (currentTokens < threshold) {
                return@withLock CompactionOutcome.NotNeeded
            }

            val tokensLeft = (maxTokens - currentTokens).coerceAtLeast(0)
            val availableSummaryTokens =
                (tokensLeft - SUMMARY_PROMPT_OVERHEAD_TOKENS).coerceAtMost(MAX_SUMMARY_OUTPUT_TOKENS)

            if (tokensLeft < MIN_TOKENS_LEFT_FOR_SUMMARIZATION || availableSummaryTokens < MIN_SUMMARY_OUTPUT_TOKENS) {
                Timber.i(
                    "SummarizationContextCompactor: Low headroom (tokensLeft=%d), falling back to truncation",
                    tokensLeft,
                )
                return@withLock fallbackToTruncation(
                    messages = messages,
                    systemInstruction = systemInstruction,
                    modelConfig = modelConfig,
                    priorSummary = priorSummary,
                    compactedAfterMessageId = compactedAfterMessageId,
                )
            }

            val wordLimit =
                (availableSummaryTokens * WORD_TO_TOKEN_RATIO)
                    .toInt()
                    .coerceIn(MIN_SUMMARY_WORD_LIMIT, MAX_SUMMARY_WORD_LIMIT)

            val summary =
                try {
                    val builder = StringBuilder()
                    llmEngine.runInference(buildSummaryPrompt(wordLimit)) { partialToken, _ ->
                        builder.append(partialToken)
                    }
                    builder.toString().trim()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "SummarizationContextCompactor: Summarization failed, falling back to truncation")
                    ""
                }

            if (summary.isBlank()) {
                return@withLock fallbackToTruncation(
                    messages = messages,
                    systemInstruction = systemInstruction,
                    modelConfig = modelConfig,
                    priorSummary = priorSummary,
                    compactedAfterMessageId = compactedAfterMessageId,
                )
            }

            val candidates = HistoryBudgeter.messagesAfter(messages, compactedAfterMessageId)
            val retainPlan =
                HistoryBudgeter.selectForRestore(
                    systemPrompt = systemInstruction,
                    messages = candidates,
                    maxTokens = maxTokens,
                    budgetRatio = RETAIN_BUDGET_RATIO,
                    priorSummary = summary,
                )
            val conversationMessages = messages.filter { it is ChatMessage.User || it is ChatMessage.Agent }
            val newCompactedAfterMessageId =
                resolveCompactedBoundaryId(
                    conversationMessages = conversationMessages,
                    retainedMessages = retainPlan.messages,
                    previousBoundaryId = compactedAfterMessageId,
                )

            return@withLock try {
                llmEngine.resetConversation(systemInstruction, modelConfig)
                val restoreResult = llmEngine.restoreHistory(retainPlan.messages, priorSummary = summary)
                Timber.i(
                    "SummarizationContextCompactor: Compacted conversation (summaryChars=%d, retained=%d, dropped=%d)",
                    summary.length,
                    restoreResult.restoredMessageCount,
                    conversationMessages.size - restoreResult.restoredMessageCount,
                )
                CompactionOutcome.Summarized(
                    summary = summary,
                    compactedAfterMessageId = newCompactedAfterMessageId,
                    retainedMessageCount = restoreResult.restoredMessageCount,
                    droppedMessageCount = (conversationMessages.size - restoreResult.restoredMessageCount).coerceAtLeast(0),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "SummarizationContextCompactor: Reset/reseed failed after summary, falling back to truncation")
                fallbackToTruncation(
                    messages = messages,
                    systemInstruction = systemInstruction,
                    modelConfig = modelConfig,
                    priorSummary = priorSummary,
                    compactedAfterMessageId = compactedAfterMessageId,
                )
            }
        }

    private suspend fun fallbackToTruncation(
        messages: List<ChatMessage>,
        systemInstruction: String?,
        modelConfig: ModelConfig,
        priorSummary: String?,
        compactedAfterMessageId: String?,
    ): CompactionOutcome =
        try {
            llmEngine.resetConversation(systemInstruction, modelConfig)
            val turnsToRestore = HistoryBudgeter.messagesAfter(messages, compactedAfterMessageId)
            val restoreResult = llmEngine.restoreHistory(turnsToRestore, priorSummary = priorSummary)
            val updatedBoundaryId =
                if (restoreResult.droppedMessageCount > 0) {
                    val conversationTurns = turnsToRestore.filter { it is ChatMessage.User || it is ChatMessage.Agent }
                    conversationTurns.dropLast(restoreResult.restoredMessageCount).lastOrNull()?.id
                        ?: compactedAfterMessageId
                } else {
                    compactedAfterMessageId
                }
            CompactionOutcome.Truncated(
                retainedMessageCount = restoreResult.restoredMessageCount,
                droppedMessageCount = restoreResult.droppedMessageCount,
                compactedAfterMessageId = updatedBoundaryId,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "SummarizationContextCompactor: Fallback truncation failed")
            CompactionOutcome.Failed(e.message ?: "Failed to truncate conversation")
        }

    private fun resolveCompactedBoundaryId(
        conversationMessages: List<ChatMessage>,
        retainedMessages: List<ChatMessage>,
        previousBoundaryId: String?,
    ): String? {
        if (retainedMessages.isEmpty()) return conversationMessages.lastOrNull()?.id
        val firstRetainedId = retainedMessages.first().id
        val firstRetainedIndex = conversationMessages.indexOfFirst { it.id == firstRetainedId }
        return if (firstRetainedIndex > 0) {
            conversationMessages[firstRetainedIndex - 1].id
        } else {
            previousBoundaryId
        }
    }

    private fun buildSummaryPrompt(wordLimit: Int): String =
        "Summarize the key points, code snippets, and technical decisions from this tutoring conversation " +
            "in at most $wordLimit words. Preserve variable names, error details, and any open questions " +
            "so the tutoring session can continue seamlessly."

    companion object {
        const val TOKEN_LIMIT_THRESHOLD_RATIO = 0.75f
        const val WORD_TO_TOKEN_RATIO = 0.75
        const val MIN_SUMMARY_WORD_LIMIT = 50
        const val MAX_SUMMARY_WORD_LIMIT = 1000
        const val SUMMARY_PROMPT_OVERHEAD_TOKENS = 64
        const val MIN_SUMMARY_OUTPUT_TOKENS = 64
        const val MAX_SUMMARY_OUTPUT_TOKENS = 1350
        const val MIN_TOKENS_LEFT_FOR_SUMMARIZATION = SUMMARY_PROMPT_OVERHEAD_TOKENS + MIN_SUMMARY_OUTPUT_TOKENS
        const val RETAIN_BUDGET_RATIO = 0.35f
        const val COMPACTION_DIVIDER_TEXT = "Earlier conversation summarized to free up memory"
    }
}
