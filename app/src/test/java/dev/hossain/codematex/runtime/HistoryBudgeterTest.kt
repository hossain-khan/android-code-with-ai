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

        assertThat(plan.messages.first()).isInstanceOf(ChatMessage.User::class.java)
        plan.messages.forEachIndexed { index, message ->
            if (message is ChatMessage.Agent) {
                assertThat(plan.messages[index - 1]).isInstanceOf(ChatMessage.User::class.java)
            }
        }
    }

    @Test
    fun `newest user question is kept intact while its oversized answer is shortened`() {
        val question = user("How do coroutines suspend?")
        val hugeAnswer = agent("a".repeat(20_000))

        val plan = HistoryBudgeter.selectForRestore(systemPrompt = null, messages = listOf(question, hugeAnswer), maxTokens = 512)

        assertThat(plan.truncatedNewestMessage).isTrue()
        assertThat(plan.messages).hasSize(2)
        val keptQuestion = plan.messages[0] as ChatMessage.User
        val keptAnswer = plan.messages[1] as ChatMessage.Agent
        assertThat(keptQuestion.content).isEqualTo(question.content)
        assertThat(keptAnswer.content.length).isLessThan(hugeAnswer.content.length)
    }

    @Test
    fun `unusable budget returns an empty plan without claiming truncation`() {
        val messages = listOf(user("hello"))

        val plan = HistoryBudgeter.selectForRestore(systemPrompt = null, messages = messages, maxTokens = 1)

        assertThat(plan.messages).isEmpty()
        assertThat(plan.droppedMessageCount).isEqualTo(1)
        assertThat(plan.truncatedNewestMessage).isFalse()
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
    fun `leading assistant message is dropped even when the history fits the budget`() {
        val messages = listOf(agent("Welcome!"), user("hi"), agent("hello"))

        val plan = HistoryBudgeter.selectForRestore(systemPrompt = null, messages = messages, maxTokens = 8192)

        assertThat(plan.messages).containsExactly(messages[1], messages[2]).inOrder()
        assertThat(plan.droppedMessageCount).isEqualTo(1)
        assertThat(plan.truncatedNewestMessage).isFalse()
    }

    @Test
    fun `omitted line reports the dropped count`() {
        assertThat(HistoryBudgeter.omittedLine(7)).isEqualTo("(7 earlier messages omitted)\n\n")
    }

    @Test
    fun `messagesAfter returns full list when afterMessageId is unknown or null`() {
        val m1 = user("one")
        val m2 = agent("two")
        val messages = listOf(m1, m2)

        assertThat(HistoryBudgeter.messagesAfter(messages, null)).containsExactly(m1, m2).inOrder()
        assertThat(HistoryBudgeter.messagesAfter(messages, "missing-id")).containsExactly(m1, m2).inOrder()
        assertThat(HistoryBudgeter.messagesAfter(messages, m1.id)).containsExactly(m2)
    }

    @Test
    fun `selectForRestore accounts for priorSummary token overhead`() {
        val messages =
            listOf(
                user("A".repeat(400)),
                agent("B".repeat(400)),
                user("C".repeat(100)),
                agent("D".repeat(100)),
            )

        val withoutSummary = HistoryBudgeter.selectForRestore(systemPrompt = null, messages = messages, maxTokens = 800)
        val withSummary =
            HistoryBudgeter.selectForRestore(
                systemPrompt = null,
                messages = messages,
                maxTokens = 800,
                priorSummary = "S".repeat(1200),
            )

        assertThat(withoutSummary.messages).hasSize(4)
        assertThat(withSummary.messages.size).isLessThan(withoutSummary.messages.size)
    }
}
