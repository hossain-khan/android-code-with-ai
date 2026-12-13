package dev.hossain.codematex.domain.compaction

import com.google.common.truth.Truth.assertThat
import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.data.model.ModelConfig
import dev.hossain.codematex.runtime.FakeLlmEngine
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SummarizationContextCompactorTest {
    private val sampleMessages =
        listOf(
            ChatMessage.User("What is a Kotlin coroutine?", id = "u1"),
            ChatMessage.Agent("A coroutine is a suspendable computation.", id = "a1"),
            ChatMessage.User("How does Dispatchers.IO work?", id = "u2"),
            ChatMessage.Agent("It offloads blocking I/O to a shared thread pool.", id = "a2"),
            ChatMessage.User("What about structured concurrency?", id = "u3"),
            ChatMessage.Agent("CoroutineScope ties child jobs to a parent lifecycle.", id = "a3"),
        )

    @Test
    fun `below threshold returns NotNeeded without resetting or summarizing`() =
        runTest {
            val fakeEngine =
                FakeLlmEngine().apply {
                    isInitializedValue = true
                    maxContextTokensValue = 2000
                    currentTokenCountValue = 1400 // 70% < 75%
                }
            val compactor = SummarizationContextCompactor(fakeEngine)

            val outcome = compactor.compactIfNeeded(sampleMessages, "System", ModelConfig())

            assertThat(outcome).isEqualTo(CompactionOutcome.NotNeeded)
            assertThat(fakeEngine.runInferenceCalls).isEqualTo(0)
            assertThat(fakeEngine.resetCalls).isEqualTo(0)
            assertThat(fakeEngine.restoreHistoryCalls).isEqualTo(0)
        }

    @Test
    fun `uninitialized engine returns NotNeeded`() =
        runTest {
            val fakeEngine =
                FakeLlmEngine().apply {
                    isInitializedValue = false
                    maxContextTokensValue = 2000
                    currentTokenCountValue = 1900
                }
            val compactor = SummarizationContextCompactor(fakeEngine)

            val outcome = compactor.compactIfNeeded(sampleMessages, "System", ModelConfig())

            assertThat(outcome).isEqualTo(CompactionOutcome.NotNeeded)
        }

    @Test
    fun `above threshold with headroom summarizes resets and reseeds summary plus newest turns`() =
        runTest {
            val fakeEngine =
                FakeLlmEngine().apply {
                    isInitializedValue = true
                    maxContextTokensValue = 2000
                    currentTokenCountValue = 1600 // 80% >= 75%, 400 tokens left
                    responseTokens = listOf("Discussed Kotlin coroutines, ", "Dispatchers.IO, and structured concurrency.")
                }
            val compactor = SummarizationContextCompactor(fakeEngine)

            val outcome = compactor.compactIfNeeded(sampleMessages, "System", ModelConfig())

            assertThat(outcome).isInstanceOf(CompactionOutcome.Summarized::class.java)
            val summarized = outcome as CompactionOutcome.Summarized
            assertThat(summarized.summary).isEqualTo("Discussed Kotlin coroutines, Dispatchers.IO, and structured concurrency.")
            assertThat(fakeEngine.runInferenceCalls).isEqualTo(1)
            assertThat(fakeEngine.resetCalls).isEqualTo(1)
            assertThat(fakeEngine.restoreHistoryCalls).isEqualTo(1)
            assertThat(fakeEngine.restoredSummaries.single()).isEqualTo(summarized.summary)
        }

    @Test
    fun `low headroom skips summarization and falls back to truncation`() =
        runTest {
            val fakeEngine =
                FakeLlmEngine().apply {
                    isInitializedValue = true
                    maxContextTokensValue = 2000
                    currentTokenCountValue = 1920 // only 80 tokens left < 128
                    restoreMessageLimit = 2
                }
            val compactor = SummarizationContextCompactor(fakeEngine)

            val outcome = compactor.compactIfNeeded(sampleMessages, "System", ModelConfig())

            assertThat(outcome).isEqualTo(
                CompactionOutcome.Truncated(
                    retainedMessageCount = 2,
                    droppedMessageCount = 4,
                    compactedAfterMessageId = "a2",
                ),
            )
            assertThat(fakeEngine.runInferenceCalls).isEqualTo(0)
            assertThat(fakeEngine.resetCalls).isEqualTo(1)
            assertThat(fakeEngine.restoreHistoryCalls).isEqualTo(1)
            assertThat(fakeEngine.restoredSummaries.single()).isNull()
        }

    @Test
    fun `summarization exception falls back to truncation`() =
        runTest {
            val fakeEngine =
                FakeLlmEngine().apply {
                    isInitializedValue = true
                    maxContextTokensValue = 2000
                    currentTokenCountValue = 1600
                    shouldThrow = RuntimeException("Native inference failed")
                    restoreMessageLimit = 4
                }
            val compactor = SummarizationContextCompactor(fakeEngine)

            val outcome = compactor.compactIfNeeded(sampleMessages, "System", ModelConfig())

            assertThat(outcome).isEqualTo(
                CompactionOutcome.Truncated(
                    retainedMessageCount = 4,
                    droppedMessageCount = 2,
                    compactedAfterMessageId = "a1",
                ),
            )
            assertThat(fakeEngine.runInferenceCalls).isEqualTo(1)
            assertThat(fakeEngine.resetCalls).isEqualTo(1)
            assertThat(fakeEngine.restoreHistoryCalls).isEqualTo(1)
        }

    @Test
    fun `blank summary falls back to truncation`() =
        runTest {
            val fakeEngine =
                FakeLlmEngine().apply {
                    isInitializedValue = true
                    maxContextTokensValue = 2000
                    currentTokenCountValue = 1600
                    responseTokens = listOf("   ")
                    restoreMessageLimit = 4
                }
            val compactor = SummarizationContextCompactor(fakeEngine)

            val outcome = compactor.compactIfNeeded(sampleMessages, "System", ModelConfig())

            assertThat(outcome).isEqualTo(
                CompactionOutcome.Truncated(
                    retainedMessageCount = 4,
                    droppedMessageCount = 2,
                    compactedAfterMessageId = "a1",
                ),
            )
            assertThat(fakeEngine.resetCalls).isEqualTo(1)
            assertThat(fakeEngine.restoreHistoryCalls).isEqualTo(1)
        }

    @Test
    fun `when all retained messages fit compactedAfterMessageId is null`() =
        runTest {
            val fakeEngine =
                FakeLlmEngine().apply {
                    isInitializedValue = true
                    maxContextTokensValue = 4000
                    currentTokenCountValue = 3200 // 80% >= 75%
                    responseTokens = listOf("Brief summary.")
                }
            val compactor = SummarizationContextCompactor(fakeEngine)

            val outcome = compactor.compactIfNeeded(sampleMessages, "System", ModelConfig()) as CompactionOutcome.Summarized

            assertThat(outcome.compactedAfterMessageId).isNull()
        }

    @Test
    fun `low headroom truncation preserves priorSummary and slices after compactedAfterMessageId`() =
        runTest {
            val fakeEngine =
                FakeLlmEngine().apply {
                    isInitializedValue = true
                    maxContextTokensValue = 2000
                    currentTokenCountValue = 1920 // low headroom -> fallbackToTruncation
                }
            val compactor = SummarizationContextCompactor(fakeEngine)

            val outcome =
                compactor.compactIfNeeded(
                    messages = sampleMessages,
                    systemInstruction = "System",
                    modelConfig = ModelConfig(),
                    priorSummary = "Earlier summary",
                    compactedAfterMessageId = "a1",
                )

            assertThat(outcome).isEqualTo(
                CompactionOutcome.Truncated(
                    retainedMessageCount = 4,
                    droppedMessageCount = 0,
                    compactedAfterMessageId = "a1",
                ),
            )
            assertThat(fakeEngine.restoredSummaries.single()).isEqualTo("Earlier summary")
            assertThat(fakeEngine.restoredMessages.single().map { it.id }).containsExactly("u2", "a2", "u3", "a3").inOrder()
        }

    @Test
    fun `restore failure after reset returns Failed and leaves needsHistoryRestoration true`() =
        runTest {
            val fakeEngine =
                FakeLlmEngine().apply {
                    isInitializedValue = true
                    maxContextTokensValue = 2000
                    currentTokenCountValue = 1600
                    responseTokens = listOf("Summary")
                    restoreHistoryThrows = RuntimeException("Restore failed")
                }
            val compactor = SummarizationContextCompactor(fakeEngine)

            val outcome = compactor.compactIfNeeded(sampleMessages, "System", ModelConfig())

            assertThat(outcome).isInstanceOf(CompactionOutcome.Failed::class.java)
            assertThat(fakeEngine.needsHistoryRestoration()).isTrue()
        }

    @Test
    fun `second compaction slices retain candidates after previous boundary`() =
        runTest {
            val fakeEngine =
                FakeLlmEngine().apply {
                    isInitializedValue = true
                    maxContextTokensValue = 4000
                    currentTokenCountValue = 3200
                    responseTokens = listOf("Updated summary")
                }
            val compactor = SummarizationContextCompactor(fakeEngine)

            val outcome =
                compactor.compactIfNeeded(
                    messages = sampleMessages,
                    systemInstruction = "System",
                    modelConfig = ModelConfig(),
                    priorSummary = "First summary",
                    compactedAfterMessageId = "a1",
                ) as CompactionOutcome.Summarized

            assertThat(fakeEngine.restoredMessages.single().map { it.id }).containsExactly("u2", "a2", "u3", "a3").inOrder()
            assertThat(outcome.compactedAfterMessageId).isEqualTo("a1")
        }
}
