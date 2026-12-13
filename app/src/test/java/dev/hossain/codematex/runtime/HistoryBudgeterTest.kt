package dev.hossain.codematex.runtime

import com.google.common.truth.Truth.assertThat
import dev.hossain.codematex.data.model.ChatMessage
import org.junit.Test

class HistoryBudgeterTest {
    private fun user(text: String) = ChatMessage.User(text)

    private fun agent(text: String) = ChatMessage.Agent(text)

    @Test
    fun `empty history returns an empty plan`() {
        val plan = HistoryBudgeter.selectForRestore(systemPrompt = null, messages = emptyList(), maxTokens = 2048)

        assertThat(plan.messages).isEmpty()
        assertThat(plan.droppedMessageCount).isEqualTo(0)
        assertThat(plan.truncatedNewestMessage).isFalse()
    }

    @Test
    fun `history that fits the budget is kept in full`() {
        val messages = listOf(user("Hi"), agent("Hello"), user("Explain coroutines"), agent("Sure"))

        val plan = HistoryBudgeter.selectForRestore(systemPrompt = "You are a tutor", messages = messages, maxTokens = 8192)

        assertThat(plan.messages).containsExactlyElementsIn(messages).inOrder()
        assertThat(plan.droppedMessageCount).isEqualTo(0)
    }

    @Test
    fun `overflow drops the oldest turns and keeps the newest ones`() {
        val messages =
            (1..40).flatMap { index ->
                listOf(user("question $index " + "x".repeat(100)), agent("answer $index " + "y".repeat(100)))
            }

        val plan = HistoryBudgeter.selectForRestore(systemPrompt = null, messages = messages, maxTokens = 512)

        assertThat(plan.messages).isNotEmpty()
        assertThat(plan.droppedMessageCount).isGreaterThan(0)
        assertThat(plan.messages.size + plan.droppedMessageCount).isEqualTo(messages.size)
        // The newest turn is always kept.
        assertThat(plan.messages.last()).isEqualTo(messages.last())
    }

    @Test
    fun `assistant messages are never kept without their user message`() {
        val messages =
            (1..20).flatMap { index ->
                listOf(user("question $index " + "x".repeat(80)), agent("answer $index " + "y".repeat(80)))
            }

        val plan = HistoryBudgeter.selectForRestore(systemPrompt = null, messages = messages, maxTokens = 400)

        val firstKept = plan.messages.first()
        assertThat(firstKept).isInstanceOf(ChatMessage.User::class.java)
        plan.messages.forEachIndexed { index, message ->
            if (message is ChatMessage.Agent && index == 0) {
                error("Plan started with an assistant message")
            }
        }
        // Every assistant message is preceded by a user message.
        plan.messages.forEachIndexed { index, message ->
            if (message is ChatMessage.Agent) {
                assertThat(plan.messages[index - 1]).isInstanceOf(ChatMessage.User::class.java)
            }
        }
    }

    @Test
    fun `a single oversized newest message is truncated instead of dropped`() {
        val oversized = "z".repeat(20_000)
        val messages = listOf(user(oversized))

        val plan = HistoryBudgeter.selectForRestore(systemPrompt = null, messages = messages, maxTokens = 512)

        assertThat(plan.messages).hasSize(1)
        assertThat(plan.truncatedNewestMessage).isTrue()
        val kept = plan.messages.single() as ChatMessage.User
        assertThat(kept.content.length).isLessThan(oversized.length)
        assertThat(oversized.startsWith(kept.content)).isTrue()
    }

    @Test
    fun `unknown context limit disables budgeting`() {
        val messages = listOf(user("a".repeat(10_000)), agent("b".repeat(10_000)))

        val plan = HistoryBudgeter.selectForRestore(systemPrompt = null, messages = messages, maxTokens = 0)

        assertThat(plan.messages).hasSize(2)
        assertThat(plan.droppedMessageCount).isEqualTo(0)
    }

    @Test
    fun `omitted line reports the dropped count`() {
        assertThat(HistoryBudgeter.omittedLine(7)).isEqualTo("(7 earlier messages omitted)\n\n")
    }
}
