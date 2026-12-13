package dev.hossain.codematex.runtime

import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.util.TokenEstimator
import timber.log.Timber

/**
 * Result of selecting which history messages can be seeded into a fresh conversation.
 *
 * @property messages The messages to restore, in chronological order.
 * @property droppedMessageCount Number of older messages that did not fit the budget.
 * @property truncatedNewestMessage `true` when the newest turn had to be shortened to fit.
 */
data class HistoryRestorePlan(
    val messages: List<ChatMessage>,
    val droppedMessageCount: Int,
    val truncatedNewestMessage: Boolean = false,
)

/**
 * Chooses the newest portion of a chat history that fits inside the model's context window.
 *
 * Restoring history seeds a brand-new native conversation, so no native token count exists yet.
 * The only available measurement is [TokenEstimator], which is accurate enough for budgeting
 * because the reserve below covers the estimation error.
 *
 * Budget rules:
 * - Keep newest turns first and stop when the budget is reached.
 * - Never keep an assistant message without the user message it answers.
 * - Always keep the newest user turn; shorten its text if it alone exceeds the budget.
 * - Leave 40% of the window free for the system prompt, wrapper text, and the next response.
 */
object HistoryBudgeter {
    /** Fraction of the context window available for restored history. */
    const val DEFAULT_BUDGET_RATIO = 0.6f

    const val RESTORE_HEADER =
        "Here is the prior conversation context. Do not respond to this message, just acknowledge it internally:\n\n"
    const val SUMMARY_HEADER = "Summary of earlier conversation:\n"
    const val RESTORE_FOOTER = "--- End of prior conversation ---"

    /** Format template for the "(N earlier messages omitted)" prompt line. */
    private const val OMITTED_LINE_TEMPLATE = "(%d earlier messages omitted)\n\n"

    /**
     * Returns the prompt line telling the model that earlier turns were dropped.
     */
    fun omittedLine(droppedMessageCount: Int): String = OMITTED_LINE_TEMPLATE.format(droppedMessageCount)

    /**
     * Selects the newest messages that fit within [maxTokens] times [budgetRatio].
     *
     * @param systemPrompt System instruction already attached to the conversation, if any.
     * @param messages Full chat history in chronological order.
     * @param maxTokens The engine's `maxNumTokens`; `0` or negative means "unknown" and disables
     *   budgeting so existing behavior is preserved.
     */
    fun selectForRestore(
        systemPrompt: String?,
        messages: List<ChatMessage>,
        maxTokens: Int,
        budgetRatio: Float = DEFAULT_BUDGET_RATIO,
        priorSummary: String? = null,
    ): HistoryRestorePlan {
        val conversation = messages.filter { it is ChatMessage.User || it is ChatMessage.Agent }
        if (conversation.isEmpty()) return HistoryRestorePlan(emptyList(), 0)
        // Unknown context window: budgeting is disabled, so keep the legacy full-history behavior.
        if (maxTokens <= 0) return HistoryRestorePlan(conversation, 0)

        // Group before the fit check so the pairing rule applies to both paths. A leading assistant
        // message has no question to pair with and is dropped even when everything fits.
        val units = groupIntoUnits(conversation)
        val pairedMessages = units.flatten()
        val orphanedCount = conversation.size - pairedMessages.size
        if (units.isEmpty()) return HistoryRestorePlan(emptyList(), conversation.size)

        val budget = (maxTokens * budgetRatio).toInt()
        // Reserve the omitted line against the full history size. That is an upper bound, so the
        // budget stays conservative even when fewer messages are eventually dropped.
        val overheadTokens =
            estimateRestoreOverhead(systemPrompt = systemPrompt, priorSummary = priorSummary) +
                TokenEstimator.estimateTokens(OMITTED_LINE_TEMPLATE.format(conversation.size))

        val totalTokens = overheadTokens + pairedMessages.sumOf { estimateMessageTokens(it) }
        if (totalTokens <= budget) {
            return HistoryRestorePlan(pairedMessages, orphanedCount)
        }

        val kept = ArrayDeque<List<ChatMessage>>()
        var usedTokens = overheadTokens
        var truncated = false

        for (index in units.indices.reversed()) {
            val unit = units[index]
            val unitTokens = unit.sumOf { estimateMessageTokens(it) }
            val isNewestUnit = kept.isEmpty()

            if (isNewestUnit && usedTokens + unitTokens > budget) {
                // Always keep the newest turn, shrinking it if it alone is too large.
                val trim = trimUnitToBudget(unit, availableTokens = budget - usedTokens)
                if (trim.messages.isNotEmpty()) {
                    kept.addFirst(trim.messages)
                    truncated = trim.didTruncate
                }
                break
            }

            if (usedTokens + unitTokens > budget) break

            kept.addFirst(unit)
            usedTokens += unitTokens
        }

        if (kept.isEmpty()) {
            // Nothing fit (e.g. zero budget); keep nothing rather than sending a partial orphan.
            return HistoryRestorePlan(emptyList(), conversation.size)
        }

        val selected = kept.flatten()
        return HistoryRestorePlan(
            messages = selected,
            droppedMessageCount = conversation.size - selected.size,
            truncatedNewestMessage = truncated,
        )
    }

    /**
     * Groups messages into turns. Each unit starts at a user message and includes the assistant
     * messages that follow it, so a reply is never kept without its question.
     */
    private fun groupIntoUnits(conversation: List<ChatMessage>): List<List<ChatMessage>> {
        val units = mutableListOf<List<ChatMessage>>()
        var current = mutableListOf<ChatMessage>()
        for (message in conversation) {
            when (message) {
                is ChatMessage.User -> {
                    if (current.isNotEmpty()) units.add(current)
                    current = mutableListOf(message)
                }

                is ChatMessage.Agent -> {
                    // A leading assistant message has no question to pair with; skip it.
                    if (current.isNotEmpty()) current.add(message)
                }

                else -> {
                    // System/Error messages are not seeded into the model context.
                }
            }
        }
        if (current.isNotEmpty()) units.add(current)
        return units
    }

    /**
     * Shortens the newest unit to [availableTokens]. Earlier messages in the unit (usually the
     * user question) are kept intact and the newest message (usually the assistant answer) is
     * shortened, so the seeded context still contains what was asked. Messages that do not fit at
     * all are omitted.
     */
    private fun trimUnitToBudget(
        unit: List<ChatMessage>,
        availableTokens: Int,
    ): TrimmedUnit {
        var remainingTokens = availableTokens.coerceAtLeast(0)
        val trimmed = mutableListOf<ChatMessage>()
        var didTruncate = false

        for (message in unit) {
            val messageTokens = estimateMessageTokens(message)
            if (messageTokens <= remainingTokens) {
                trimmed.add(message)
                remainingTokens -= messageTokens
                continue
            }

            val contentBudgetTokens = remainingTokens - rolePrefixTokens(message)
            if (contentBudgetTokens <= 0) break
            val maxChars = (contentBudgetTokens * TokenEstimator.CHARACTERS_PER_TOKEN).toInt()
            if (maxChars <= 0) break

            trimmed.add(message.truncateContent(maxChars))
            didTruncate = true
            remainingTokens = 0
        }

        return TrimmedUnit(trimmed, didTruncate)
    }

    /** Messages kept from a trimmed unit, plus whether any message text was actually shortened. */
    private data class TrimmedUnit(
        val messages: List<ChatMessage>,
        val didTruncate: Boolean,
    )

    private fun ChatMessage.truncateContent(maxChars: Int): ChatMessage =
        when (this) {
            is ChatMessage.User -> copy(content = content.take(maxChars))
            is ChatMessage.Agent -> copy(content = content.take(maxChars))
            else -> this
        }

    /**
     * Returns only the messages that appear after [afterMessageId], or all [messages] if
     * [afterMessageId] is `null` or not present.
     */
    fun messagesAfter(
        messages: List<ChatMessage>,
        afterMessageId: String?,
    ): List<ChatMessage> {
        if (afterMessageId.isNullOrBlank()) return messages
        val index = messages.indexOfLast { it.id == afterMessageId }
        if (index < 0) {
            Timber.w("HistoryBudgeter: Boundary message id '%s' not found; falling back to full history", afterMessageId)
            return messages
        }
        return messages.drop(index + 1)
    }

    private fun estimateRestoreOverhead(
        systemPrompt: String?,
        priorSummary: String? = null,
    ): Int {
        val summaryTokens =
            priorSummary
                ?.takeIf { it.isNotBlank() }
                ?.let { TokenEstimator.estimateTokens(SUMMARY_HEADER) + TokenEstimator.estimateTokens("$it\n\n") }
                ?: 0
        return TokenEstimator.estimateTokens(RESTORE_HEADER) +
            TokenEstimator.estimateTokens(RESTORE_FOOTER) +
            TokenEstimator.estimateTokens(systemPrompt ?: "") +
            summaryTokens
    }

    private fun estimateMessageTokens(message: ChatMessage): Int =
        rolePrefixTokens(message) + TokenEstimator.estimateTokens(contentOf(message))

    private fun contentOf(message: ChatMessage): String =
        when (message) {
            is ChatMessage.User -> message.content
            is ChatMessage.Agent -> message.content
            else -> ""
        }

    private fun rolePrefixTokens(message: ChatMessage): Int =
        when (message) {
            is ChatMessage.User -> TokenEstimator.estimateTokens("User: ")
            is ChatMessage.Agent -> TokenEstimator.estimateTokens("Assistant: ")
            else -> 0
        }
}
